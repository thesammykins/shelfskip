//! One player thread per signed-in server. Opening an original, sending progress
//! and waiting on the group clock cannot block the desktop event loop.
use crate::{
    hold,
    mpv::{Notice, Output, Player, VideoInfo},
    syncplay::{self, Room},
};
use anyhow::{Result, ensure};
use shelfskip_core::{
    Details, Downloads, Item, Journal, Playback, Report, RequestError, Server, State, Transfers,
    cast,
    party::{self, Party},
    profiles::{Profile, Shader, Store, Subtitles, Track},
    syncplay::{Event, Snapshot},
};
use std::{
    collections::VecDeque,
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex,
        atomic::{AtomicU64, Ordering},
        mpsc::{self, Receiver, RecvTimeoutError, Sender},
    },
    thread,
    time::{Duration, Instant},
};

#[derive(Clone, Copy, Default)]
pub struct Video {
    pub window: Option<i64>,
    pub output: Output,
    pub passthrough: bool,
}

// The audio level belongs to the installation, not a server or a library.
// Only explicit local controls write it. Receiver status must never become a starting level.
#[derive(serde::Serialize)]
struct Audio {
    volume: u8,
    muted: bool,
}

impl Audio {
    fn read(data: &Path) -> Self {
        let saved: serde_json::Value = std::fs::read(data.join("audio.json"))
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        Self {
            volume: saved["volume"]
                .as_u64()
                .filter(|v| *v <= u64::from(crate::MAX_VOLUME))
                .unwrap_or(50)
                .min(100) as u8,
            muted: saved["muted"].as_bool().unwrap_or(false),
        }
    }

    fn save(&self, data: &Path) -> Result<()> {
        shelfskip_core::atomic_write(&data.join("audio.json"), &serde_json::to_vec(self)?)
    }
}

// Both the settings UI and the two playback workers update the same profile file.
pub(crate) static PROFILE_WRITES: Mutex<()> = Mutex::new(());

pub struct Start {
    pub id: String,
    pub details: Option<Box<Details>>,
    pub version: Option<String>,
    pub position: Option<u64>,
}

pub(crate) fn quality(v: &shelfskip_core::Version) -> impl Ord + use<> {
    std::cmp::Reverse((
        v.duration > 0,
        v.height,
        v.width,
        v.hdr == Some(true),
        v.bitrate_bps,
    ))
}

impl Start {
    pub fn item(id: String) -> Self {
        Self {
            id,
            details: None,
            version: None,
            position: None,
        }
    }

    fn resolve(self, server: &Server, data: &Path) -> Result<Playback> {
        let mut details = match self.details {
            Some(d) if d.fresh_for(server) && d.item.id == self.id => *d,
            // Re-read the bookmark, but don't rediscover the same library
            // on a new connection when the viewer hasn't changed.
            Some(d) if d.belongs_to(server) && d.item.id == self.id => {
                server.details(&self.id, d.item.library.as_deref())?
            }
            _ => server.details(&self.id, None)?,
        };
        Journal::new(data).apply(server, &mut details);
        details.versions.sort_by_key(quality);
        server.prepare(&details, self.version.as_deref(), self.position)
    }
}

pub enum Command {
    Open(Start, VecDeque<String>),
    Offline(String, VecDeque<String>),
    Tune(shelfskip_core::Channel),
    Output(Output, bool),
    Group(syncplay::Action),
    Party {
        endpoint: String,
        invite: Option<String>,
    },
    PartyAction(i32, party::Action),
    LeaveParty,
    Control(u64, Control),
    Close,
}

pub enum Control {
    Cast(cast::Receiver),
    PlayHere,
    Pause(bool),
    Seek(u64),
    Next,
    Finish(hold::Action),
    Audio(i64),
    Subtitles(i64),
    Volume(u8),
    Mute(bool),
    Speed(f64),
    Shader(Shader),
    Overlay(String),
    Binding(&'static [&'static str]),
}

pub enum Update {
    Opening(u64, String),
    Ready {
        ticket: u64,
        item: Box<Item>,
        tracks: Vec<(Track, String)>,
        intro: Option<(u64, u64)>,
        credits: Option<(u64, u64)>,
    },
    Tracks(u64, Vec<(Track, String)>),
    Closed(State),
    Saved(String),
    Pending(String),
    Group(syncplay::Update),
    Error(String),
}

#[derive(Clone, Default)]
pub struct Status {
    pub ticket: u64,
    pub snapshot: Snapshot,
    pub duration: u64,
    pub audio: Option<i64>,
    pub subtitles: Option<i64>,
    pub volume: f64,
    pub muted: bool,
    pub speed: f64,
    pub shader: Shader,
    pub video: VideoInfo,
    pub has_next: bool,
    pub casting: bool,
}

#[derive(Clone)]
pub struct PartyStatus {
    pub invite: Option<String>,
    pub timeline: Option<party::Timeline>,
}

pub struct Session {
    #[cfg(unix)]
    pub(crate) renderer: Option<crate::mpv::render::Renderer>,
    pub transfers: Transfers,
    commands: Sender<Command>,
    events: Receiver<Update>,
    status: Arc<Mutex<Status>>,
    party: Arc<Mutex<Option<PartyStatus>>>,
    worker: Option<thread::JoinHandle<()>>,
}

impl Session {
    /// The host must keep the video surface alive until this session is dropped.
    pub fn start(server: Server, video: Video, data: &Path, cache: &Path) -> Result<Self> {
        let transfers = Transfers::start(Downloads::new(&server, data))?;
        let data = data.to_owned();
        let cache = cache.to_owned();
        let (commands, rx) = mpsc::channel();
        #[cfg(unix)]
        let (display, renderer) = crate::mpv::render::channel();
        let (events_tx, events) = mpsc::channel();
        let status = Arc::new(Mutex::new(Status::default()));
        let (reports, network) = mpsc::channel::<(Report, bool)>();
        let out = events_tx.clone();
        thread::Builder::new()
            .name("progress".into())
            .spawn(move || {
                for (report, recovery) in network {
                    let id = report.item().to_owned();
                    let update = match report.send() {
                        Ok(()) => Update::Saved(id),
                        // Recovery already has a durable checkpoint. An unreachable
                        // server does not turn successful local playback into an error.
                        Err(_) if recovery => Update::Pending(id),
                        // The progress journal already holds the checkpoint. A failed
                        // heartbeat is independent of the video socket and buffer.
                        Err(error)
                            if error
                                .downcast_ref::<RequestError>()
                                .is_some_and(RequestError::transient) =>
                        {
                            continue;
                        }
                        Err(error) => Update::Error(error.to_string()),
                    };
                    if out.send(update).is_err() {
                        break;
                    }
                }
            })?;
        let latest = status.clone();
        let party = Arc::new(Mutex::new(None));
        let party_status = party.clone();
        let worker = thread::Builder::new()
            .name("player".into())
            .spawn(move || {
                #[cfg(unix)]
                crate::mpv::render::preload();
                let mut engine = Engine {
                    #[cfg(unix)]
                    display,
                    server,
                    video,
                    journal: Journal::new(&data),
                    data,
                    cache,
                    events: events_tx,
                    reports,
                    latest,
                    queue: VecDeque::new(),
                    ticket: 0,
                    loading: None,
                    current: None,
                    room: None,
                    joined: false,
                    party: None,
                    party_status,
                    party_index: 0,
                    matched_series: None,
                };
                match engine.journal.pending(&engine.server) {
                    Ok(pending) => {
                        for report in pending {
                            let _ = engine.reports.send((report, true));
                        }
                    }
                    Err(error) => engine.error(error),
                }
                loop {
                    let timeout = if engine.current.is_some() || engine.loading.is_some() {
                        16
                    } else {
                        80
                    };
                    match rx.recv_timeout(Duration::from_millis(timeout)) {
                        Ok(command) => {
                            if let Err(e) = engine.command(command) {
                                engine.error(e)
                            }
                        }
                        Err(RecvTimeoutError::Timeout) => {}
                        Err(RecvTimeoutError::Disconnected) => break,
                    }
                    if let Err(e) = engine.tick() {
                        engine.error(e);
                        engine.stop(State::Interrupted);
                    }
                }
                // Progress completion must not depend on video teardown.
                if let Err(e) = engine.report(State::Stopped) {
                    engine.error(e);
                }
                drop(engine.reports);
                drop(engine.events);
            })?;
        Ok(Self {
            #[cfg(unix)]
            renderer: Some(renderer),
            transfers,
            commands,
            events,
            status,
            party,
            worker: Some(worker),
        })
    }
    pub fn send(&self, command: Command) {
        let _ = self.commands.send(command);
    }
    pub fn next(&self) -> Option<Update> {
        self.events.try_recv().ok().or_else(|| {
            self.transfers
                .failures
                .try_recv()
                .ok()
                .map(|e| Update::Error(e.to_string()))
        })
    }
    pub fn status(&self) -> Status {
        self.status.lock().unwrap().clone()
    }
    pub fn party(&self) -> Option<PartyStatus> {
        self.party.lock().unwrap().clone()
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        let deadline = Instant::now() + Duration::from_secs(2);
        drop(std::mem::replace(&mut self.commands, mpsc::channel().0));
        // Release the render context and any pending worker requests
        // while the window's GL context is still current. Never join on Cocoa.
        #[cfg(unix)]
        drop(self.renderer.take());
        if !cfg!(target_os = "macos")
            && let Some(worker) = self.worker.take()
        {
            #[cfg(windows)]
            {
                use std::os::windows::io::AsRawHandle;
                use windows_sys::Win32::UI::WindowsAndMessaging::*;
                // mpv's child HWND sends synchronous messages to its parent
                // during teardown. A blocking join on the owner would deadlock.
                // Service sent messages only, leaving queued input to winit.
                let handle = worker.as_raw_handle();
                let mut msg = MSG::default();
                unsafe {
                    while MsgWaitForMultipleObjectsEx(
                        1,
                        &handle,
                        u32::MAX,
                        QS_SENDMESSAGE,
                        MWMO_INPUTAVAILABLE,
                    ) == 1
                    {
                        PeekMessageW(&mut msg, std::ptr::null_mut(), 0, 0, PM_QS_SENDMESSAGE);
                    }
                }
            }
            let _ = worker.join();
        }
        // Unsent progress stays on disk.
        while let Some(left) = deadline.checked_duration_since(Instant::now()) {
            if self.events.recv_timeout(left).is_err() {
                break;
            }
        }
    }
}

struct Active {
    play: Playback,
    player: Player,
    sound: Audio,
    cast: Option<cast::Cast>,
    remote: bool,
    profile: Profile,
    video: VideoInfo,
    save_shader: bool,
    restarted: bool,
    ready: bool,
    last: Snapshot,
    last_report: Instant,
    last_sample: Instant,
    seeking: bool,
    sequence: i32,
    drift_since: Option<Instant>,
}

struct Engine {
    #[cfg(unix)]
    display: Sender<crate::mpv::render::Request>,
    server: Server,
    video: Video,
    data: PathBuf,
    cache: PathBuf,
    events: Sender<Update>,
    latest: Arc<Mutex<Status>>,
    journal: Journal,
    reports: Sender<(Report, bool)>,
    queue: VecDeque<String>,
    ticket: u64,
    loading: Option<Receiver<Result<Playback>>>,
    current: Option<Active>,
    room: Option<Room>,
    joined: bool,
    party: Option<Party>,
    party_status: Arc<Mutex<Option<PartyStatus>>>,
    party_index: u32,
    matched_series: Option<(String, String)>,
}

impl Engine {
    fn error(&self, e: anyhow::Error) {
        let _ = self.events.send(Update::Error(e.to_string()));
    }

    fn load(&mut self, start: Start) {
        self.begin(start.id.clone(), move |server, data| {
            start.resolve(server, data)
        });
    }

    fn offline(&mut self, key: String) {
        self.begin(key.clone(), move |server, data| {
            shelfskip_core::Downloads::new(server, data).open(&key, None)
        });
    }

    fn begin(
        &mut self,
        id: String,
        open: impl FnOnce(&Server, &Path) -> Result<Playback> + Send + 'static,
    ) {
        self.stop(State::Stopped);
        // A control for a previous server must never affect the new player.
        static NEXT_TICKET: AtomicU64 = AtomicU64::new(1);
        self.ticket = NEXT_TICKET.fetch_add(1, Ordering::Relaxed);
        let _ = self.events.send(Update::Opening(self.ticket, id));
        let (tx, rx) = mpsc::channel();
        self.loading = Some(rx);
        let data = self.data.clone();
        let server = self.server.clone();
        thread::spawn(move || {
            let _ = tx.send(open(&server, &data));
        });
    }

    fn attach(&mut self, mut play: Playback) -> Result<()> {
        if let Some(party) = &mut self.party {
            party.select(&play)?;
            let timeline = party.timeline().unwrap();
            self.party_index = timeline.index;
            if !party.host() {
                self.matched_series = timeline
                    .item
                    .as_ref()
                    .and_then(|i| i.series.clone())
                    .zip(play.item.series.clone());
                play.start = party.clock().unwrap().0.min(play.duration - 1);
            }
        }
        let mut profile = Profile::default();
        if let Some(library) = &play.item.library {
            match Store::open(self.data.join("profiles.json")) {
                Ok(store) => profile = store.get(&self.server.library_key(library)),
                Err(error) => self.error(error.into()),
            }
        }
        let sound = Audio::read(&self.data);
        // Encoded passthrough bypasses software gain. Start decoded whenever
        // the remembered level or mute requires attenuation.
        let passthrough = self.video.passthrough && sound.volume == 100 && !sound.muted;
        let mut player = Player::create(self.video.window, self.video.output, passthrough)?;
        player.set("volume", &sound.volume.to_string())?;
        player.set("mute", if sound.muted { "yes" } else { "no" })?;
        if std::env::var_os("SHELFSKIP_VIDEO_DIAGNOSTICS").is_some() {
            eprintln!(
                "Shelfskip before load: {}",
                serde_json::json!({
                    "volume":player.get("volume").and_then(|v| v.parse::<f64>().ok()),
                    "muted":player.get("mute").map(|m| m == "yes"),
                    "passthrough":passthrough,
                })
            );
        }
        #[cfg(unix)]
        if self.video.window.is_none() {
            player.attach(&self.display)?;
        }
        let video = player.load(&play, &profile, &self.cache)?;
        let now = Instant::now();
        self.current = Some(Active {
            play,
            player,
            sound,
            cast: None,
            remote: false,
            profile,
            video,
            save_shader: false,
            restarted: false,
            ready: false,
            last: Snapshot::default(),
            last_report: now,
            last_sample: now,
            seeking: false,
            sequence: -1,
            drift_since: None,
        });
        Ok(())
    }

    fn report(&mut self, state: State) -> Result<()> {
        let Some(active) = &mut self.current else {
            return Ok(());
        };
        if !active.ready {
            return Ok(());
        }
        active.last_report = Instant::now();
        if !state.terminal() {
            active.player.report_tracks(&mut active.play);
        }
        let position = active.last.position_ms;
        if let Some(report) = self.journal.checkpoint(&active.play, state, position)? {
            self.reports
                .send((report, active.play.offline()))
                .map_err(|_| anyhow::anyhow!("Progress worker unavailable"))?;
        }
        Ok(())
    }

    fn stop(&mut self, state: State) {
        if self.loading.take().is_none() && self.current.is_none() {
            return;
        }
        if let Err(e) = self.report(state) {
            self.error(e);
        }
        if let Some(party) = &mut self.party
            && let Some(timeline) = party.timeline()
        {
            let _ = party.ready(timeline.sequence, false);
        }
        self.current = None;
        *self.latest.lock().unwrap() = Status::default();
        if let Some(room) = &self.room {
            room.sample(Snapshot::default());
        }
        let _ = self.events.send(Update::Closed(state));
    }

    fn advance(&mut self, state: State) {
        let offline = self.current.as_ref().is_some_and(|a| a.play.offline());
        self.stop(state);
        if self.party.as_ref().is_some_and(|p| !p.host()) {
            return;
        }
        if self.joined {
            if state != State::Ended
                && let Some(room) = &self.room
            {
                room.send(syncplay::Action::Next);
            }
        } else if let Some(id) = self.queue.pop_front() {
            if offline {
                self.offline(id)
            } else {
                self.load(Start::item(id))
            }
        }
    }

    fn leave(&mut self) {
        self.party = None;
        *self.party_status.lock().unwrap() = None;
        self.matched_series = None;
        self.party_index = 0;
        if self.joined
            && let Some(room) = &self.room
        {
            room.send(syncplay::Action::Leave);
        }
        self.joined = false;
    }

    fn command(&mut self, cmd: Command) -> Result<()> {
        match cmd {
            Command::Output(output, passthrough) => {
                self.video.output = output;
                self.video.passthrough = passthrough;
            }
            Command::Offline(key, queue) => {
                ensure!(
                    !self.joined && self.party.is_none(),
                    "Leave the group before playing a saved copy"
                );
                self.queue = queue;
                self.offline(key);
            }
            Command::Tune(channel) => {
                ensure!(
                    !self.joined && self.party.is_none(),
                    "Leave the group before watching live TV"
                );
                self.queue.clear();
                self.begin(channel.name.clone(), move |server, _| server.tune(&channel));
            }
            Command::Open(start, queue) => {
                if self.joined
                    && let Some(room) = &self.room
                {
                    let position = start
                        .position
                        .or_else(|| start.details.as_ref().map(|d| d.item.resume))
                        .unwrap_or(0);
                    room.send(syncplay::Action::Queue(
                        std::iter::once(start.id).chain(queue).collect(),
                        0,
                        position,
                    ));
                } else {
                    self.queue = queue;
                    self.load(start);
                }
            }
            Command::Close => {
                self.leave();
                self.stop(State::Stopped);
            }
            Command::Party { endpoint, invite } => {
                ensure!(
                    !self.joined
                        && self.party.is_none()
                        && self.current.is_none()
                        && self.loading.is_none(),
                    "Start a party from the library"
                );
                self.room = None;
                self.party = Some(Party::connect(&endpoint, invite.as_deref())?);
            }
            Command::PartyAction(sequence, action) => {
                if let Some(party) = &mut self.party {
                    party.control(sequence, action)?;
                }
            }
            Command::LeaveParty => {
                if self.party.is_some() {
                    self.leave();
                    self.stop(State::Stopped);
                }
            }
            Command::Group(action) => {
                ensure!(
                    self.party.is_none()
                        && self.current.as_ref().is_none_or(|a| a.cast.is_none()
                            && !a.play.offline()
                            && !a.play.media.live()),
                    "Return to solo playback before joining SyncPlay"
                );
                if self.room.is_none() {
                    self.room = Some(Room::start(&self.server)?);
                }
                if let Some(room) = &self.room {
                    room.send(action);
                }
            }
            Command::Control(ticket, control) => {
                let Some(active) = &mut self.current else {
                    return Ok(());
                };
                if ticket != self.ticket || !active.ready {
                    return Ok(());
                }
                if let Some(party) = &mut self.party {
                    let sequence = active.sequence;
                    match control {
                        Control::Cast(_) | Control::Speed(_) => {
                            anyhow::bail!("Unavailable in a party")
                        }
                        Control::Seek(ms) => {
                            return party.control(sequence, party::Action::Seek(ms));
                        }
                        Control::Pause(paused) => {
                            return party.control(
                                sequence,
                                if !paused {
                                    party::Action::Play
                                } else if party.host() {
                                    party::Action::Pause
                                } else {
                                    party::Action::RequestPause
                                },
                            );
                        }
                        Control::Next | Control::Finish(hold::Action::WatchedNext)
                            if !party.host() =>
                        {
                            anyhow::bail!("Only the host can skip")
                        }
                        _ => {}
                    }
                }
                if let Some(cast) = &active.cast {
                    match control {
                        Control::PlayHere => return cast.send(cast::Control::Return),
                        Control::Finish(_) | Control::Overlay(_) | Control::Next => {}
                        Control::Seek(ms) if active.remote => {
                            return cast.send(cast::Control::Seek(ms));
                        }
                        Control::Pause(p) if active.remote => {
                            return cast.send(cast::Control::Pause(p));
                        }
                        Control::Volume(n) if active.remote => {
                            return cast.send(cast::Control::Volume(n.min(100)));
                        }
                        Control::Mute(m) if active.remote => {
                            return cast.send(cast::Control::Mute(m));
                        }
                        _ => anyhow::bail!("Return to local playback to change this"),
                    }
                }
                if active.play.media.live()
                    && matches!(
                        control,
                        Control::Seek(_)
                            | Control::Next
                            | Control::Finish(
                                hold::Action::WatchedNext | hold::Action::UnwatchedStop
                            )
                    )
                {
                    return Ok(());
                }
                let player = &active.player;
                match control {
                    Control::Cast(receiver) => {
                        ensure!(!self.joined && !active.seeking, "Cast from solo playback");
                        ensure!(
                            player.get("aid").as_deref() == Some("1")
                                && player.get("sid").as_deref() == Some("no"),
                            "This track selection needs server conversion"
                        );
                        player.report_tracks(&mut active.play);
                        active.cast = Some(cast::Cast::start(
                            receiver,
                            &active.play,
                            active.last.position_ms,
                            active.last.paused,
                        )?);
                    }
                    Control::PlayHere => {}
                    Control::Binding(command) => {
                        if matches!(
                            command,
                            ["add", "chapter", _] | ["frame-step" | "frame-back-step" | "ab-loop"]
                        ) {
                            ensure!(
                                !self.joined && self.party.is_none() && !active.play.media.live(),
                                "Use the shared playback controls"
                            );
                        }
                        player.command(command)?;
                        if matches!(command, ["cycle", "sub", ..]) {
                            active.profile.subtitles = Subtitles::Auto;
                        }
                    }
                    Control::Overlay(text) => {
                        if text.is_empty() {
                            player.command(&["osd-overlay", "1", "none", ""])?;
                        } else {
                            player.command(&[
                                "osd-overlay",
                                "1",
                                "ass-events",
                                &text,
                                "0",
                                "720",
                            ])?;
                        }
                    }
                    Control::Finish(hold::Action::WatchedNext) => self.advance(State::Watched),
                    Control::Finish(action) => {
                        self.leave();
                        self.stop(if action == hold::Action::Stop {
                            State::Stopped
                        } else {
                            State::Unwatched
                        });
                    }
                    Control::Next => self.advance(State::Stopped),
                    Control::Pause(paused) => {
                        if self.joined
                            && let Some(room) = &self.room
                        {
                            room.send(if paused {
                                syncplay::Action::Pause
                            } else {
                                syncplay::Action::Play
                            });
                        } else {
                            player.set("pause", if paused { "yes" } else { "no" })?;
                        }
                    }
                    Control::Seek(ms) => {
                        let target = ms.min(active.play.duration.saturating_sub(1));
                        if self.joined
                            && let Some(room) = &self.room
                        {
                            room.send(syncplay::Action::Seek(target));
                        } else {
                            player.seek(target)?;
                            active.seeking = true;
                        }
                    }
                    Control::Audio(id) => player.set("aid", &id.to_string())?,
                    Control::Subtitles(id) => {
                        player.set("sid", &if id == 0 { "no".into() } else { id.to_string() })?;
                        // A pending language choice loses to a manual selection, even Off.
                        active.profile.subtitles = Subtitles::Auto;
                    }
                    Control::Volume(n) => {
                        player.set("volume", &n.min(crate::MAX_VOLUME).to_string())?;
                        active.sound.volume = n.min(100);
                        active.sound.save(&self.data)?;
                    }
                    Control::Mute(muted) => {
                        player.set("mute", if muted { "yes" } else { "no" })?;
                        active.sound.muted = muted;
                        active.sound.save(&self.data)?;
                    }
                    Control::Speed(speed) => {
                        ensure!(
                            !self.joined && (0.25..=4.0).contains(&speed),
                            "Speed unavailable"
                        );
                        player.set("speed", &speed.to_string())?;
                    }
                    Control::Shader(shader) => {
                        active.save_shader = false;
                        active.video = player.shader(shader, &self.cache)?;
                        active.save_shader = true;
                        active.last_sample = Instant::now() - Duration::from_millis(50);
                    }
                }
            }
        }
        Ok(())
    }

    fn group(&mut self, update: syncplay::Update) -> Result<()> {
        if let syncplay::Update::Group(event) = &update {
            match event {
                Event::Joined(_) => {
                    self.joined = true;
                    self.queue.clear();
                }
                Event::Left => self.joined = false,
                Event::Queue(ids) if ids.is_empty() => self.stop(State::Stopped),
                Event::Load {
                    item_id,
                    position_ms,
                } if self.joined => {
                    let mut start = Start::item(item_id.clone());
                    start.position = Some(*position_ms);
                    self.load(start);
                }
                _ => {
                    if self.joined
                        && let Some(active) = &mut self.current
                    {
                        syncplay::apply(&active.player, event)?;
                        if matches!(event, Event::Seek(_)) {
                            active.seeking = true;
                        }
                    }
                }
            }
        }
        let _ = self.events.send(Update::Group(update));
        Ok(())
    }

    fn receiver(&mut self) -> Result<bool> {
        let Some(active) = &mut self.current else {
            return Ok(false);
        };
        let Some(event) = active.cast.as_ref().and_then(cast::Cast::next) else {
            return Ok(active.remote);
        };
        match event {
            cast::Update::Remote {
                position,
                paused,
                buffering,
                volume,
                muted,
            } => {
                if !active.remote {
                    active.player.set("pause", "yes")?;
                    active.remote = true;
                }
                let checkpoint = !buffering
                    && (paused != active.last.paused
                        || position.abs_diff(active.last.position_ms) > 1500
                        || active.last_report.elapsed() >= Duration::from_secs(10));
                if !buffering {
                    active.last.paused = paused;
                    active.last.position_ms = position;
                }
                {
                    let mut status = self.latest.lock().unwrap();
                    status.casting = true;
                    status.snapshot = active.last.clone();
                    status.snapshot.buffering = buffering;
                    status.volume = f64::from(volume) * 100.;
                    status.muted = muted;
                }
                if checkpoint {
                    self.report(if paused {
                        State::Paused
                    } else {
                        State::Playing
                    })?;
                }
                Ok(true)
            }
            cast::Update::Finished => {
                active.last.position_ms = active.play.duration;
                self.advance(State::Ended);
                Ok(true)
            }
            cast::Update::Returned | cast::Update::Failed => {
                active.cast = None;
                if active.remote {
                    active.remote = false;
                    active.seeking = true;
                    active
                        .player
                        .seek(active.last.position_ms.min(active.play.duration - 1))?;
                    active
                        .player
                        .set("pause", if active.last.paused { "yes" } else { "no" })?;
                }
                if matches!(event, cast::Update::Failed) {
                    self.error(anyhow::anyhow!("Receiver unavailable. Playing locally."));
                }
                Ok(false)
            }
        }
    }

    fn party_tick(&mut self) -> Result<()> {
        let Some(party) = &mut self.party else {
            return Ok(());
        };
        if let Err(e) = party.poll() {
            self.leave();
            self.stop(State::Stopped);
            return Err(e);
        }
        let timeline = party.timeline();
        *self.party_status.lock().unwrap() = Some(PartyStatus {
            invite: party.invite().map(str::to_owned),
            timeline: timeline.cloned(),
        });
        let Some(state) = timeline else {
            if let Some(active) = &self.current
                && !active.last.paused
            {
                active.player.set("pause", "yes")?;
            }
            return Ok(());
        };
        if party.host() || state.index == self.party_index {
            return Ok(());
        }
        self.party_index = state.index;
        let next = state.item.clone();
        self.stop(State::Stopped);
        // Follow only a series this guest has explicitly matched. No search or
        // catalogue metadata is sent to the room, even if an episode is missing.
        if let Some(wanted) = next
            && let Some((name, series)) = &self.matched_series
            && wanted.series.as_ref() == Some(name)
        {
            let series = series.clone();
            self.begin(wanted.name, move |server, _| {
                let mut q = shelfskip_core::Query::new(shelfskip_core::Browse::Episodes(series));
                let mut found = None;
                loop {
                    let page = server.browse(&q)?;
                    for item in page
                        .items
                        .into_iter()
                        .filter(|i| i.season == wanted.season && i.number == wanted.episode)
                    {
                        ensure!(found.is_none(), "Choose a matching episode");
                        found = Some(item.id);
                    }
                    let Some(next) = page.next else { break };
                    ensure!(next > q.offset && next <= 100_000, "Invalid episode page");
                    q.offset = next;
                }
                let details = server.details(
                    &found.ok_or_else(|| anyhow::anyhow!("Episode unavailable"))?,
                    None,
                )?;
                ensure!(details.versions.len() == 1, "Choose a matching copy");
                server.prepare(&details, None, Some(0))
            });
        }
        Ok(())
    }

    fn tick(&mut self) -> Result<()> {
        self.party_tick()?;
        while let Some(event) = self.room.as_ref().and_then(Room::next) {
            self.group(event)?;
        }
        if self.receiver()? {
            return Ok(());
        }
        if let Some(rx) = &self.loading {
            match rx.try_recv() {
                Ok(play) => {
                    self.attach(play?)?;
                    self.loading = None;
                }
                Err(mpsc::TryRecvError::Empty) => return Ok(()),
                Err(_) => anyhow::bail!("Could not open this video"),
            }
        }
        let Some(active) = &mut self.current else {
            return Ok(());
        };
        let mut sought = false;
        while let Some(event) = active.player.poll() {
            match event {
                Notice::Loaded => {
                    active.player.add_subtitles(&active.play);
                    active.player.select(&active.profile)?;
                    active.profile.audio = None;
                }
                Notice::Frame if !active.restarted => {
                    ensure!(
                        active.player.get("current-vo").is_some(),
                        "Video output unavailable"
                    );
                    if !self.joined && self.party.is_none() {
                        active.player.set("pause", "no")?;
                    }
                    active.restarted = true;
                }
                Notice::Frame => sought = std::mem::take(&mut active.seeking) || sought,
                Notice::ShaderError => active.video.reject(&active.player)?,
                Notice::End if active.ready => {
                    self.advance(State::Ended);
                    return Ok(());
                }
                Notice::Stopped => {
                    self.stop(State::Stopped);
                    return Ok(());
                }
                _ => anyhow::bail!("Video interrupted. Check your connection and try again."),
            }
        }
        if active.ready && !sought && active.last_sample.elapsed() < Duration::from_millis(50) {
            return Ok(());
        }
        active.last_sample = Instant::now();
        let p = &active.player;
        if active.restarted && p.add_subtitles(&active.play) {
            p.select(&active.profile)?;
            if active.ready {
                let _ = self.events.send(Update::Tracks(self.ticket, p.tracks()));
            }
        }
        // MPV_EVENT_PLAYBACK_RESTART can arrive before the GL thread draws,
        // or while a resume seek has no stable position yet.
        let presented = active.restarted;
        #[cfg(unix)]
        let presented = presented && p.frames() != Some(0);
        let snapshot = syncplay::sample(p, &active.play.item.id, presented);
        if let Some(room) = &self.room {
            room.sample(snapshot.clone());
        }
        if !presented {
            return Ok(());
        }
        if let Some(party) = &mut self.party
            && let Some(t) = party.timeline()
            && let Some((target, playing)) = party.clock()
        {
            let sequence = t.sequence;
            let changed = active.sequence != sequence;
            active.sequence = sequence;
            let diff = target.abs_diff(snapshot.position_ms);
            let drift = if diff > 250 {
                !playing
                    || active
                        .drift_since
                        .get_or_insert_with(Instant::now)
                        .elapsed()
                        >= Duration::from_millis(500)
            } else {
                active.drift_since = None;
                false
            };
            if !active.seeking && (changed && diff > 30 || drift) && target < active.play.duration {
                p.seek(target)?;
                active.seeking = true;
                active.drift_since = None;
            }
            party.ready(sequence, !active.seeking && !snapshot.buffering)?;
            let run = playing && !active.seeking && !snapshot.buffering;
            if snapshot.paused == run {
                p.set("pause", if run { "no" } else { "yes" })?;
            }
        }
        let stable = !snapshot.buffering && !active.seeking;
        let start = !active.ready;
        if start && !stable {
            return Ok(());
        }
        active.ready = true;
        let changed = active.last.paused != snapshot.paused;
        let checkpoint =
            !snapshot.paused && active.last_report.elapsed() >= Duration::from_secs(10);
        let paused = snapshot.paused;
        if stable {
            active.last = snapshot.clone();
        }
        active.video.inspect(p, &active.play, paused);
        if active.save_shader
            && let Some(result) = active.video.applied_shader()
        {
            active.save_shader = false;
            // A player override to audio/subtitles is not a library preference.
            // Merge into the latest settings, never the profile copied at open.
            let saved = result.and_then(|shader| {
                if let Some(library) = &active.play.item.library {
                    let _guard = PROFILE_WRITES.lock().unwrap();
                    let key = self.server.library_key(library);
                    let mut store = Store::open(self.data.join("profiles.json"))?;
                    let mut profile = store.get(&key);
                    profile.shader = shader;
                    store.set(key, profile)?;
                }
                Ok(())
            });
            if let Err(error) = saved {
                let _ = self
                    .events
                    .send(Update::Error(format!("Shader not saved: {error}")));
            }
        }
        *self.latest.lock().unwrap() = Status {
            ticket: self.ticket,
            snapshot,
            duration: active.play.duration,
            audio: p.get("aid").and_then(|s| s.parse().ok()),
            subtitles: p.get("sid").and_then(|s| s.parse().ok()),
            volume: p
                .get("volume")
                .and_then(|s| s.parse().ok())
                .unwrap_or(f64::from(active.sound.volume)),
            muted: p.get("mute").map_or(active.sound.muted, |v| v == "yes"),
            speed: p.get("speed").and_then(|s| s.parse().ok()).unwrap_or(1.),
            shader: active.video.configured(),
            video: active.video.clone(),
            has_next: self.joined || !self.queue.is_empty(),
            casting: false,
        };
        if start {
            let _ = self.events.send(Update::Ready {
                ticket: self.ticket,
                item: Box::new(active.play.item.clone()),
                tracks: p.tracks(),
                intro: active.play.intro,
                credits: active.play.credits,
            });
            self.report(State::Started)?;
        } else if stable && (changed || sought || checkpoint) {
            self.report(if paused {
                State::Paused
            } else {
                State::Playing
            })?;
        }
        Ok(())
    }
}
