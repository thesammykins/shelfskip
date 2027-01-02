//! One player thread per signed-in server. Opening an original, sending progress
//! and waiting on the group clock cannot block the desktop event loop.
use crate::{
    hold,
    mpv::{Notice, OUTAGE, Output, Player, VideoInfo},
    settings::{DialogueBoost, MarkerMode, PictureSize, Settings, SubtitleStyle},
    syncplay::{self, Room},
    track_memory::{AudioTrack, TrackMemory},
    up_next::{self, UpNext},
};
use anyhow::{Context, Result, ensure};
use shelfskip_core::{
    Chapter, Details, Downloads, Item, Journal, Playback, RefusalReporter, Report, RequestError,
    Server, State, Transfers, cast,
    conversion::{ConversionOptions, ConversionProfile, StreamQuality},
    party::{self, Party},
    profiles::{Kind, Profile, Shader, Store, Subtitles, Track},
    syncplay::{Event, Snapshot},
};
use std::{
    collections::{HashSet, VecDeque},
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc::{self, Receiver, RecvTimeoutError, Sender},
    },
    thread,
    time::{Duration, Instant},
};

pub const SLEEP_TIMERS: &[(u8, &str)] = &[
    (0, "Off"),
    (1, "End of title"),
    (15, "15 min"),
    (30, "30 min"),
    (45, "45 min"),
    (60, "60 min"),
    (90, "90 min"),
];

#[derive(Clone, Copy, Default)]
pub struct Video {
    pub window: Option<i64>,
    pub output: Output,
    pub passthrough: bool,
    /// The current display's peak in nits, or None when it has no HDR headroom.
    #[cfg(unix)]
    pub peak: Option<u32>,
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
    pub find_subtitles: bool,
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
            find_subtitles: false,
        }
    }

    pub fn resolve(self, server: &Server, data: &Path) -> Result<Playback> {
        self.resolve_for(server, data, false, true)
    }

    fn resolve_for(self, server: &Server, data: &Path, cast: bool, solo: bool) -> Result<Playback> {
        let mut details = match self.details {
            Some(d) if d.fresh_for(server) && d.item.id == self.id => *d,
            // Re-read the bookmark, but don't rediscover the same library
            // on a new connection when the viewer hasn't changed.
            Some(d) if d.belongs_to(server) && d.item.id == self.id => {
                server.details(&self.id, d.item.library.as_deref())?
            }
            _ => server.details(&self.id, None)?,
        };
        let journal = Journal::new(data);
        if !cast
            && (details.jellyfin_split()
                || self.position != Some(0) && journal.has_jellyfin_resume(server, &details))
        {
            ensure!(solo, "Jellyfin split films require solo playback");
            return journal.prepare_jellyfin_split(
                server,
                &details,
                self.version.as_deref(),
                self.position,
            );
        }
        journal.apply(server, &mut details);
        details.versions.sort_by_key(quality);
        let version = self.version.as_deref();
        if cast {
            let profile = match details.item.library.as_deref() {
                Some(library) => {
                    Store::open(data.join("profiles.json"))?.get(&server.library_key(library))
                }
                None => Profile::default(),
            };
            server.prepare_cast(&details, version, self.position, &profile)
        } else {
            server.prepare(&details, version, self.position)
        }
    }
}

pub enum Command {
    Open(Start, VecDeque<String>),
    LibraryQueue(Vec<Item>, bool, bool, RefusalReporter),
    Cast(Start, cast::Receiver),
    Extra(String),
    Offline(String, VecDeque<String>),
    Tune(shelfskip_core::Channel),
    Output(Output, bool),
    Settings(Settings),
    #[cfg(unix)]
    Display(Option<u32>),
    Group(syncplay::Action, Option<String>),
    Party {
        endpoint: Option<String>,
        invite: Option<String>,
        start: Option<Start>,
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
    Sleep(u8),
    GoLive,
    Next,
    /// Close the Up Next offer. Nothing starts by itself after this episode.
    CancelNext,
    /// False in picture-in-picture, where the offer can't be seen. It waits.
    OfferNext(bool),
    /// The viewer is here. Any other control counts too.
    Active,
    Finish(hold::Action),
    Audio(i64),
    SeriesAudio(bool),
    Subtitles(i64),
    /// Temporary bottom clearance as a percentage of the player height.
    SubtitleInset(u8),
    SubtitleStyle(usize, usize),
    PictureSize(PictureSize),
    FindSubtitles(String, bool),
    UseSubtitle(usize),
    DialogueBoost(DialogueBoost),
    Volume(u8),
    Mute(bool),
    Speed(f64),
    Shader(Shader),
    /// None plays the original.
    Quality(Option<StreamQuality>),
    Overlay(String),
    Binding(&'static [&'static str]),
}

pub enum Update {
    Opening(u64, String),
    CastFailed(String, String),
    Ready {
        ticket: u64,
        item: Box<Item>,
        tracks: Vec<(Track, String)>,
        intro: Option<(u64, u64)>,
        credits: Option<(u64, u64)>,
        chapters: Vec<Chapter>,
        qualities: Vec<StreamQuality>,
        online_subtitles: bool,
        stremio_subtitles: bool,
        subtitle_websites: Option<Vec<(&'static str, String)>>,
        find_subtitles: bool,
    },
    SubtitleSearch(u64, Vec<String>, &'static str),
    Tracks(u64, Vec<(Track, String)>),
    Next(u64, Box<Item>),
    Closed(State),
    Saved(String),
    Pending(String),
    Group(syncplay::Update),
    /// Playback carries on. Say so briefly, without a dialog.
    Notice(String),
    Error(String),
}

#[derive(Clone, Default)]
pub struct Status {
    pub ticket: u64,
    pub snapshot: Snapshot,
    pub duration: u64,
    pub live_window: Option<(u64, u64)>,
    pub audio: Option<i64>,
    pub subtitles: Option<i64>,
    pub series_audio_available: bool,
    pub series_audio_saved: bool,
    pub subtitle_style: SubtitleStyle,
    pub picture_size: PictureSize,
    pub dialogue_boost: DialogueBoost,
    pub dialogue_available: bool,
    pub skip_intro_to: Option<u64>,
    pub skip_credits_to: Option<u64>,
    pub volume: f64,
    pub muted: bool,
    pub speed: f64,
    pub shader: Shader,
    pub video: VideoInfo,
    pub has_next: bool,
    pub up_next: Option<up_next::Offer>,
    pub sleep_timer: u8,
    /// The last frame has played and the offer is still open.
    pub ended: bool,
    pub casting: bool,
    pub quality: Option<StreamQuality>,
    pub switching: bool,
    /// The buffer ran out while the server is away. Playback resumes by itself.
    pub reconnecting: bool,
}

/// Native shells share the same retained window, in tune-relative milliseconds.
pub fn seek_bounds(status: &serde_json::Value) -> Option<(u64, u64)> {
    let (first, end) = if let (Some(first), Some(end)) = (
        status["live_window"][0].as_u64(),
        status["live_window"][1].as_u64(),
    ) {
        (first, end)
    } else {
        (0, status["duration"].as_u64()?)
    };
    (first < end).then_some((first, end))
}

#[derive(Clone)]
pub struct PartyStatus {
    pub host: bool,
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
    _tuner_recovery: Sender<()>,
}

impl Session {
    /// The host must keep the video surface alive until this session is dropped.
    pub fn start(server: Server, video: Video, data: &Path, cache: &Path) -> Result<Self> {
        let transfers = Transfers::start(Downloads::new(&server, data))?;
        let tuner_recovery = server.recover_tuner()?;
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
                let settings = Settings::read(&data);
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
                    library_loading: false,
                    settings,
                    up_next: UpNext::default(),
                    skipped_markers: HashSet::new(),
                    final_credits_skipped: false,
                    sleep_timer: None,
                    offers: true,
                    upcoming: None,
                    epoch: Instant::now(),
                    input: Instant::now(),
                    ticket: 0,
                    silent: 0,
                    loading: None,
                    find_subtitles: false,
                    direct: None,
                    current: None,
                    room: None,
                    joined: false,
                    party: None,
                    party_status,
                    party_index: 0,
                    matched_series: None,
                    season_group_seed: None,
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
                            let joining = matches!(
                                command,
                                Command::Group(
                                    syncplay::Action::Join(_) | syncplay::Action::Create(_),
                                    _
                                )
                            );
                            if let Err(e) = engine.command(command) {
                                if joining {
                                    let _ =
                                        engine.events.send(Update::Group(syncplay::Update::Error));
                                } else {
                                    engine.error(e)
                                }
                            }
                        }
                        Err(RecvTimeoutError::Timeout) => {}
                        Err(RecvTimeoutError::Disconnected) => break,
                    }
                    if let Err(e) = engine.tick() {
                        let refused = engine.party.is_some()
                            && matches!(
                                e.downcast_ref::<RequestError>(),
                                Some(
                                    RequestError::Http(401 | 403 | 498)
                                        | RequestError::ViewerChanged
                                        | RequestError::LinkRequired
                                )
                            );
                        engine.error(e);
                        if refused {
                            engine.leave();
                        }
                        if refused || !engine.revert() {
                            engine.stop(State::Interrupted);
                        }
                    }
                }
                // Progress completion must not depend on video teardown.
                if let Err(e) = engine.report(State::Stopped) {
                    engine.error(e);
                }
                engine.server.await_tuner_release();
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
            _tuner_recovery: tuner_recovery,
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

// What a quality change carries from the player it replaces.
struct Resume {
    paused: bool,
    chosen_position: u64,
    speed: Option<String>,
    volume: Option<String>,
    subtitle_style: SubtitleStyle,
    subtitle_nudge: i16,
    picture_size: PictureSize,
    dialogue_boost: DialogueBoost,
    profile: Profile,
    aid: Option<String>,
    sid: Option<String>,
    conversion: Option<ConversionOptions>,
    previous: Option<(Box<Playback>, Option<ConversionOptions>)>,
}

struct Switch {
    conversion: Option<ConversionOptions>,
    // Replaces a conversion the server dropped, not one the viewer changed.
    reconnect: bool,
    cancelled: Arc<AtomicBool>,
    result: Receiver<Result<Playback>>,
}

impl Drop for Switch {
    fn drop(&mut self) {
        self.cancelled.store(true, Ordering::Release);
    }
}

const NO_PICTURE: &str =
    "Video output unavailable. Check this computer’s graphics driver and try again.";

struct Active {
    conversion: Option<ConversionOptions>,
    // The original's audio track, for returning from a single-track conversion.
    aid: Option<String>,
    // An embedded subtitle that a conversion burned into the picture.
    sid: Option<String>,
    switch: Option<Switch>,
    previous: Option<(Box<Playback>, Option<ConversionOptions>)>,
    opened: Instant,
    start_paused: bool,
    chosen_position: u64,
    play: Playback,
    player: Player,
    subtitle_inset: u8,
    subtitle_style: SubtitleStyle,
    subtitle_nudge: i16,
    picture_size: PictureSize,
    subtitle_matches: Vec<shelfskip_core::OnlineSubtitle>,
    subtitle_job: Option<mpsc::Receiver<Result<SubtitleReply>>>,
    dialogue_boost: DialogueBoost,
    dialogue_filter: Option<(DialogueBoost, bool)>,
    sound: Audio,
    cast: Option<cast::Cast>,
    remote: bool,
    profile: Profile,
    remembered_audio: Option<AudioTrack>,
    series_audio: Option<String>,
    video: VideoInfo,
    save_shader: bool,
    restarted: bool,
    ready: bool,
    ended: bool,
    last: Snapshot,
    last_report: Instant,
    last_sample: Instant,
    seeking: bool,
    sequence: i32,
    drift_since: Option<Instant>,
    #[cfg(unix)]
    wrong_colours: Option<Instant>,
    #[cfg(unix)]
    warned: bool,
}

enum SubtitleReply {
    Matches(Vec<shelfskip_core::OnlineSubtitle>),
    Download(shelfskip_core::OnlineSubtitle, Vec<u8>),
}

impl Active {
    fn dialogue(&mut self, desired: Option<(DialogueBoost, bool)>) -> Result<()> {
        if self.dialogue_filter != desired {
            if self.dialogue_filter.take().is_some() {
                self.player
                    .command(&["af", "remove", "@shelfskip-dialogue"])?;
            }
            if let Some((boost, stereo)) = desired {
                let (threshold, gain, centre) = match boost {
                    DialogueBoost::Low => (0.445, 2, 1.25),
                    DialogueBoost::High => (0.2225, 4, 1.6),
                    DialogueBoost::Off => return Ok(()),
                };
                let middle = if stereo {
                    format!("stereotools=mlev={centre},")
                } else {
                    String::new()
                };
                self.player.command(&["af", "add", &format!("@shelfskip-dialogue:lavfi=[{middle}acompressor=threshold={threshold}:makeup={gain}:ratio=20:knee=1:attack=0.1:release=400:detection=peak:link=maximum,alimiter=limit=0.99:attack=1:level=false:latency=true]")])?;
                self.dialogue_filter = desired;
            }
        }
        Ok(())
    }

    fn place_subtitles(&self) -> Result<()> {
        let position = self.subtitle_style.position();
        // The bottom limit must hold even after changing presets or nudging down.
        let bottom = if self.subtitle_inset == 0 {
            100
        } else {
            100 - i16::from(self.subtitle_inset)
        };
        let target =
            (position + self.subtitle_nudge - i16::from(self.subtitle_inset)).clamp(0, bottom);
        self.player.set("sub-pos", &target.to_string())
    }

    /// The conversions a server can make of this title, best first.
    fn qualities(&self) -> Vec<StreamQuality> {
        if self.play.offline() || self.play.media.live() || self.play.split_film() {
            return vec![];
        }
        let [width, height] = self.play.source_dimensions().unwrap_or_default();
        [StreamQuality::FullHd, StreamQuality::Hd, StreamQuality::Sd]
            .into_iter()
            .filter(|q| q.reduces(width, height, None))
            .collect()
    }

    fn resume(&self, conversion: Option<ConversionOptions>) -> Resume {
        // Carry the languages playing now, not the library's defaults. A burned
        // subtitle is already part of the picture.
        let tracks = self.player.tracks();
        let playing = |property: &str| {
            let id = self.player.get(property)?.parse::<i64>().ok()?;
            tracks
                .iter()
                .find(|(t, _)| t.id == id && (t.kind == Kind::Audio) == (property == "aid"))?
                .0
                .language
                .clone()
        };
        let burned = |options: Option<ConversionOptions>| {
            options.is_some_and(|options| options.subtitle.is_some())
        };
        let subtitles = if !self.ready {
            self.profile.subtitles.clone()
        } else if burned(conversion) || self.player.get("sid").as_deref() == Some("no") {
            Subtitles::Off
        } else {
            playing("sid").map_or(Subtitles::Auto, Subtitles::Language)
        };
        Resume {
            chosen_position: self.chosen_position,
            paused: if self.ready {
                self.last.paused
            } else {
                self.start_paused
            },
            speed: self.player.get("speed"),
            volume: self.player.get("volume"),
            subtitle_style: self.subtitle_style,
            subtitle_nudge: self.subtitle_nudge,
            picture_size: self.picture_size,
            dialogue_boost: self.dialogue_boost,
            profile: Profile {
                shader: self.video.configured(),
                audio: playing("aid"),
                subtitles,
            },
            aid: if self.conversion.is_none() {
                self.player
                    .get("aid")
                    .filter(|id| id.parse::<i64>().is_ok())
            } else {
                self.aid.clone()
            },
            sid: if self.conversion.is_none() {
                burned(conversion)
                    .then(|| self.player.get("sid"))
                    .flatten()
                    .filter(|id| id.parse::<i64>().is_ok())
            } else {
                self.sid.clone()
            },
            conversion,
            previous: if self.ready {
                Some((Box::new(self.play.clone()), self.conversion))
            } else {
                self.previous.clone()
            },
        }
    }
}

fn quality_of(conversion: Option<ConversionOptions>) -> Option<StreamQuality> {
    match conversion?.profile {
        ConversionProfile::Limit(quality) => Some(quality),
        ConversionProfile::DirectStream { .. } => None,
    }
}

// A title-page start never owns a local player, even while the receiver loads.
enum Direct {
    Preparing(String, cast::Receiver, Receiver<Result<Playback>>),
    Connected {
        play: Box<Playback>,
        cast: cast::Cast,
        since: Instant,
        last_report: Option<Instant>,
    },
}

static NEXT_TICKET: AtomicU64 = AtomicU64::new(1);

fn remote_control(cast: &cast::Cast, control: Control) -> Result<()> {
    cast.send(match control {
        Control::Seek(ms) => cast::Control::Seek(ms),
        Control::Pause(p) => cast::Control::Pause(p),
        Control::Volume(n) => cast::Control::Volume(n.min(100)),
        Control::Mute(m) => cast::Control::Mute(m),
        _ => anyhow::bail!("Return to local playback to change this"),
    })
}

struct QueueTitle {
    id: String,
    // A show is resolved when playback reaches it, not while filling the queue.
    show_unwatched: Option<bool>,
    from_start: bool,
    refusals: Option<Arc<RefusalReporter>>,
}

impl From<String> for QueueTitle {
    fn from(id: String) -> Self {
        Self { id, show_unwatched: None, from_start: false, refusals: None }
    }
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
    queue: VecDeque<QueueTitle>,
    library_loading: bool,
    settings: Settings,
    up_next: UpNext,
    skipped_markers: HashSet<(bool, u64, u64)>,
    final_credits_skipped: bool,
    // One for end of title; timed choices carry their wall-clock deadline.
    sleep_timer: Option<(u8, Option<Instant>)>,
    offers: bool,
    upcoming: Option<Receiver<Result<Details>>>,
    epoch: Instant,
    input: Instant,
    ticket: u64,
    // The last ticket told that it plays without a sound device.
    silent: u64,
    loading: Option<Receiver<Result<Playback>>>,
    find_subtitles: bool,
    direct: Option<Direct>,
    current: Option<Active>,
    room: Option<Room>,
    joined: bool,
    party: Option<Party>,
    party_status: Arc<Mutex<Option<PartyStatus>>>,
    party_index: u32,
    matched_series: Option<(String, String)>,
    season_group_seed: Option<String>,
}

impl Engine {
    fn error(&self, e: anyhow::Error) {
        let _ = self.events.send(Update::Error(e.to_string()));
    }

    fn load(&mut self, start: Start) {
        let solo = !self.joined && self.party.is_none();
        let find_subtitles = start.find_subtitles;
        self.begin(start.id.clone(), move |server, data| {
            start.resolve_for(server, data, false, solo)
        });
        self.find_subtitles = find_subtitles;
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
        self.library_loading = false;
        self.find_subtitles = false;
        self.up_next = UpNext::default();
        self.skipped_markers.clear();
        self.final_credits_skipped = false;
        self.offers = true;
        self.upcoming = None;
        // A control for a previous server must never affect the new player.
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

    fn attach(&mut self, mut play: Playback, resume: Option<Resume>) -> Result<()> {
        let part = play.jellyfin_part();
        ensure!(
            part.is_none() || !self.joined && self.party.is_none(),
            "Jellyfin split films require solo playback"
        );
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
        if let Some(resume) = &resume {
            profile = resume.profile.clone();
        } else if let Some(library) = &play.item.library {
            match Store::open(self.data.join("profiles.json")) {
                Ok(store) => profile = store.get(&self.server.library_key(library)),
                Err(error) => self.error(error.into()),
            }
        }
        let mut remembered_audio = None;
        let mut series_audio = None;
        if !play.media.live() && play.item.kind != shelfskip_core::Kind::Clip {
            match TrackMemory::read(&self.data, &self.server) {
                Ok(mut memory) => {
                    if let Some(series) = &play.item.series {
                        series_audio = memory.series_audio.remove(series);
                        if resume.is_none() && let Some(subtitles) = memory.series_subtitles.remove(series) {
                            profile.subtitles = subtitles;
                        }
                    }
                    if resume.is_none() {
                        remembered_audio = memory.titles.remove(&play.item.id);
                    }
                }
                Err(error) => self.error(error.context("Couldn’t read saved track choices")),
            }
        }
        let sound = Audio::read(&self.data);
        // Encoded passthrough bypasses software gain. Start decoded whenever
        // the remembered level or mute requires attenuation.
        let passthrough = self.video.passthrough && sound.volume == 100 && !sound.muted;
        let mut player = Player::create(self.video.window, self.video.output, passthrough)?;
        let picture_size = resume
            .as_ref()
            .map_or(self.settings.picture_size, |r| r.picture_size);
        picture_size.apply(&player)?;
        let dialogue_boost = resume
            .as_ref()
            .map_or(self.settings.dialogue_boost, |r| r.dialogue_boost);
        player.set("demuxer-max-bytes", &self.settings.buffer_bytes())?;
        player.set("volume", &sound.volume.to_string())?;
        player.set("mute", if sound.muted { "yes" } else { "no" })?;
        let (subtitle_style, subtitle_nudge) =
            resume.as_ref().map_or((self.settings.subtitles, 0), |r| {
                (r.subtitle_style, r.subtitle_nudge)
            });
        subtitle_style.paint(&player)?;
        player.set("sub-scale", &subtitle_style.scale().to_string())?;
        player.set(
            "sub-pos",
            &(subtitle_style.position() + subtitle_nudge)
                .clamp(0, 100)
                .to_string(),
        )?;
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
        if resume.is_none() && !self.joined && self.party.is_none() && !play.media.live() {
            player.set(
                "speed",
                &(f64::from(self.settings.default_speed) / 100.).to_string(),
            )?;
        }
        if let Some(resume) = &resume {
            for (name, value) in [("speed", &resume.speed), ("volume", &resume.volume)] {
                if let Some(value) = value {
                    player.set(name, value)?;
                }
            }
        }
        let video = player.load(&play, &profile, &self.cache)?;
        let now = Instant::now();
        let resume = resume.unwrap_or(Resume {
            paused: self.find_subtitles,
            chosen_position: play.start,
            speed: None,
            volume: None,
            subtitle_style,
            subtitle_nudge,
            picture_size,
            dialogue_boost,
            profile: Profile::default(),
            aid: None,
            sid: None,
            conversion: None,
            previous: None,
        });
        self.current = Some(Active {
            conversion: resume.conversion,
            aid: resume.aid,
            sid: resume.sid,
            switch: None,
            previous: resume.previous,
            opened: now,
            start_paused: resume.paused,
            chosen_position: resume.chosen_position,
            play,
            player,
            subtitle_inset: 0,
            subtitle_style,
            subtitle_nudge,
            picture_size,
            subtitle_matches: vec![],
            subtitle_job: None,
            dialogue_boost,
            dialogue_filter: None,
            sound,
            cast: None,
            remote: false,
            profile,
            remembered_audio,
            series_audio,
            video,
            save_shader: false,
            restarted: false,
            ready: false,
            ended: false,
            last: Snapshot::default(),
            last_report: now,
            last_sample: now,
            seeking: false,
            sequence: -1,
            drift_since: None,
            #[cfg(unix)]
            wrong_colours: None,
            #[cfg(unix)]
            warned: false,
        });
        Ok(())
    }

    /// Ask the server while the current picture keeps playing. A refusal changes nothing.
    fn prepare_quality(&mut self, quality: Option<StreamQuality>) -> Result<()> {
        ensure!(
            !self.joined && self.party.is_none(),
            "Change the quality from solo playback"
        );
        let Some(active) = &mut self.current else {
            return Ok(());
        };
        ensure!(
            !active.play.split_film(),
            "Split films cannot change quality"
        );
        ensure!(
            !active.play.offline() && !active.play.media.live(),
            "Only an online title can change quality"
        );
        let playing = active.conversion.map(|c| c.profile);
        let wanted = quality.map(ConversionProfile::Limit);
        if playing == wanted {
            active.switch = None;
            return Ok(());
        }
        // A conversion has one audio track and any burned subtitle. Keep the
        // tracks chosen on the original when moving between two limits.
        let conversion = quality.map(|quality| match active.conversion {
            Some(options) => ConversionOptions {
                profile: ConversionProfile::Limit(quality),
                ..options
            },
            None => {
                active.player.report_tracks(&mut active.play);
                active.play.conversion(quality)
            }
        });
        let (tx, result) = mpsc::channel();
        active.switch = Some(Switch {
            conversion,
            reconnect: false,
            cancelled: Default::default(),
            result,
        });
        let play = active.play.clone();
        let position = active.last.position_ms;
        let server = self.server.clone();
        thread::spawn(move || {
            let open = || {
                if let Some(options) = &conversion {
                    return play.convert_at(position, options);
                }
                let details = server.details(&play.item.id, play.item.library.as_deref())?;
                server.prepare(&details, Some(play.source_id()), Some(position))
            };
            let _ = tx.send(open());
        });
        Ok(())
    }

    /// The server forgets a conversion when it restarts. Keep asking for a new
    /// one while the buffer plays, then carry on from the same place.
    fn restore_conversion(&mut self) {
        let Some(active) = &mut self.current else {
            return;
        };
        let Some(options) = active.conversion else {
            return;
        };
        if !active.ready
            || active.switch.is_some()
            || active.cast.is_some()
            || !active.play.media.lost()
        {
            return;
        }
        let (tx, result) = mpsc::channel();
        let cancelled = Arc::new(AtomicBool::new(false));
        active.switch = Some(Switch {
            conversion: Some(options),
            reconnect: true,
            cancelled: cancelled.clone(),
            result,
        });
        let play = active.play.clone();
        let position = active.last.position_ms;
        thread::spawn(move || {
            let started = Instant::now();
            let mut refused = None;
            while !cancelled.load(Ordering::Acquire) {
                let opened = play.convert_at(position, &options);
                // A server that is still starting can refuse what it will serve soon.
                let give_up = match &opened {
                    Err(error)
                        if error
                            .downcast_ref::<RequestError>()
                            .is_some_and(RequestError::transient) =>
                    {
                        refused = None;
                        started.elapsed() >= OUTAGE
                    }
                    Err(_) => {
                        refused.get_or_insert_with(Instant::now).elapsed()
                            >= Duration::from_secs(60)
                    }
                    Ok(_) => true,
                };
                if give_up {
                    let _ = tx.send(opened);
                    return;
                }
                thread::sleep(Duration::from_secs(2));
            }
        });
    }

    fn switch_quality(&mut self) -> Result<()> {
        let Some(active) = &mut self.current else {
            return Ok(());
        };
        let Some(switch) = &active.switch else {
            return Ok(());
        };
        let reconnect = switch.reconnect;
        if !active.ready || active.seeking && !reconnect {
            return Ok(());
        }
        let mut play = match switch.result.try_recv() {
            Err(mpsc::TryRecvError::Empty) => return Ok(()),
            result => {
                let conversion = switch.conversion;
                active.switch = None;
                match result.map_err(anyhow::Error::from).flatten() {
                    Ok(play) => (play, conversion),
                    Err(error) if reconnect => return Err(error),
                    Err(error) => {
                        self.error(error);
                        return Ok(());
                    }
                }
            }
        };
        play.0.start = active.last.position_ms.min(play.0.duration - 1);
        self.report(State::Stopped)?;
        let active = self.current.take().unwrap();
        // A server with tone mapping off converts profile 5 with the same wrong
        // colours, and nothing in its reply says so.
        #[cfg(unix)]
        if play.1.is_some() && active.wrong_colours.is_some() {
            let _ = self.events.send(Update::Error(
                "Your server is converting this Dolby Vision title. If its colours look wrong, turn on tone mapping on the server.".into(),
            ));
        }
        let mut resume = active.resume(play.1);
        if reconnect {
            // There is no working stream to go back to.
            resume.previous = None;
        }
        // Release the picture before the replacement draws into the same surface.
        drop(active);
        self.replace(play.0, resume)
    }

    fn replace(&mut self, play: Playback, resume: Resume) -> Result<()> {
        {
            let mut status = self.latest.lock().unwrap();
            status.snapshot.buffering = true;
            status.switching = true;
        }
        self.attach(play, Some(resume))
    }

    /// A stream that never drew leaves the viewer where they were.
    fn revert(&mut self) -> bool {
        let Some(active) = self.current.take_if(|a| !a.ready && a.previous.is_some()) else {
            return false;
        };
        let position = active.play.start;
        let mut resume = active.resume(None);
        let (mut play, conversion) = resume.previous.take().unwrap();
        resume.conversion = conversion;
        drop(active);
        play.start = position;
        if let Err(error) = self.replace(*play, resume) {
            self.error(error);
            return false;
        }
        true
    }

    fn report(&mut self, state: State) -> Result<()> {
        let (play, position) = if let Some(Direct::Connected {
            play,
            last_report: Some(last),
            ..
        }) = &mut self.direct
        {
            *last = Instant::now();
            (&**play, self.latest.lock().unwrap().snapshot.position_ms)
        } else if let Some(active) = self.current.as_mut().filter(|a| {
            a.ready
                || (state.terminal()
                    && (a.play.media.live() || self.latest.lock().unwrap().casting))
        }) {
            active.last_report = Instant::now();
            if !state.terminal() {
                active.player.report_tracks(&mut active.play);
            }
            // The journal ignores unopened sessions. Between Play here and
            // the first local frame, the last remote bookmark still owns it.
            let position = if active.ready {
                if state == State::Ended && active.play.jellyfin_part().is_some() {
                    active.player.position().unwrap_or(active.last.position_ms)
                } else {
                    active.last.position_ms
                }
            } else {
                active.play.start
            };
            (&active.play, position)
        } else {
            return Ok(());
        };
        let casting = self.latest.lock().unwrap().casting;
        if let Some(report) = self.journal.checkpoint(play, state, position, casting)? {
            self.reports
                .send((report, play.offline() || play.jellyfin_part().is_some()))
                .map_err(|_| anyhow::anyhow!("Progress worker unavailable"))?;
        }
        Ok(())
    }

    fn stop(&mut self, state: State) {
        // A failed quality change can leave a viewing open without a player.
        if self.loading.take().is_none()
            && self.current.is_none()
            && self.direct.is_none()
            && self.latest.lock().unwrap().ticket == 0
        {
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
        self.direct = None;
        self.sleep_timer = None;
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
        } else {
            self.next_title(offline);
        }
    }

    fn next_title(&mut self, offline: bool) {
        let Some(entry) = self.queue.pop_front() else { return };
        if offline {
            self.offline(entry.id);
        } else if let Some(refusals) = entry.refusals {
            self.begin(entry.id.clone(), move |server, data| {
                let resolve = || {
                    let id = match entry.show_unwatched {
                        Some(unwatched) => server.library_episode(&entry.id, unwatched)?.id,
                        None => entry.id,
                    };
                    let mut start = Start::item(id);
                    start.position = entry.from_start.then_some(0);
                    start.resolve(server, data)
                };
                resolve().inspect_err(|error| refusals.report(None, error))
            });
            self.library_loading = true;
        } else {
            self.load(Start::item(entry.id));
        }
    }

    /// Keep the finished episode open while the viewer can answer the offer.
    /// Its end is already recorded, so closing later can't undo it.
    fn finish(&mut self) -> Result<()> {
        if let Some(active) = self.current.as_ref().filter(|a| a.play.has_jellyfin_next()) {
            let part = active.play.clone();
            let id = part.jellyfin_main().unwrap().to_owned();
            self.report(State::Ended)?;
            // The next file is still the same title. Keep the original deadline.
            let timer = self.sleep_timer;
            self.begin(id, move |_, _| part.open_jellyfin_next());
            self.sleep_timer = timer;
            return Ok(());
        }
        if self.sleep_timer.is_some() {
            self.stop(State::Ended);
        } else if self.joined || self.party.is_some() {
            self.advance(State::Ended);
        } else if self.queue.is_empty() || self.up_next.cancelled() {
            self.stop(State::Ended);
        } else {
            self.report(State::Ended)?;
            if let Some(active) = &mut self.current {
                active.switch = None;
                active.ended = true;
            }
        }
        Ok(())
    }

    /// True when the offer started or closed a playback.
    fn offer_next(&mut self) -> bool {
        let Some(active) = self.current.as_ref().filter(|a| a.ready) else {
            return false;
        };
        let solo = !self.joined && self.party.is_none();
        if active.ended && (!solo || self.queue.is_empty() || self.up_next.cancelled()) {
            self.stop(State::Ended);
            return true;
        }
        let due = solo
            && self.sleep_timer.is_none()
            && self.offers
            && !self.queue.is_empty()
            && (active.ended
                || active.play.jellyfin_part().is_none()
                    && active
                        .play
                        .final_credits
                        .is_some_and(|at| active.last.position_ms >= at));
        let running =
            active.ended || !active.last.paused && !active.last.buffering && !active.seeking;
        let mut settings = self.settings;
        if self.final_credits_skipped {
            settings.next_after = 0;
        }
        if self.up_next.sample(
            self.epoch.elapsed(),
            due,
            running,
            self.input.elapsed(),
            settings,
        ) {
            self.advance(State::Stopped);
            return true;
        }
        let mut status = self.latest.lock().unwrap();
        status.up_next = self.up_next.offer();
        if active.ended {
            status.ended = true;
            status.casting = false;
            status.switching = false;
            status.snapshot.position_ms = active.play.duration;
            status.snapshot.paused = true;
            status.snapshot.buffering = false;
        }
        false
    }

    /// Name the next episode before its offer appears. Playback never waits for it.
    fn look_ahead(&mut self) {
        match &self.upcoming {
            None if !self.joined && self.party.is_none() => {
                let Some(title) = self.queue.front() else {
                    return;
                };
                let id = title.id.clone();
                let refusals = title.refusals.clone();
                let (tx, rx) = mpsc::channel();
                self.upcoming = Some(rx);
                let server = self.server.clone();
                thread::spawn(move || {
                    let result = server.details(&id, None).inspect_err(|error| {
                        if let Some(refusals) = refusals {
                            refusals.report(None, error);
                        }
                    });
                    let _ = tx.send(result);
                });
            }
            Some(rx) => {
                if let Ok(Ok(details)) = rx.try_recv() {
                    let _ = self
                        .events
                        .send(Update::Next(self.ticket, Box::new(details.item)));
                }
            }
            None => {}
        }
    }

    fn leave(&mut self) {
        self.party = None;
        *self.party_status.lock().unwrap() = None;
        self.matched_series = None;
        self.season_group_seed = None;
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
            Command::Settings(settings) => {
                self.settings = settings;
                if let Some(active) = &self.current {
                    active
                        .player
                        .set("demuxer-max-bytes", &settings.buffer_bytes())?;
                }
            }
            #[cfg(unix)]
            Command::Display(peak) => self.video.peak = peak,
            Command::Offline(key, queue) => {
                self.input = Instant::now();
                ensure!(
                    !self.joined && self.party.is_none(),
                    "Leave the group before playing a saved copy"
                );
                self.queue = queue.into_iter().map(QueueTitle::from).collect();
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
            Command::Cast(start, receiver) => {
                if self.joined || self.party.is_some() {
                    let _ = self.events.send(Update::CastFailed(
                        start.id,
                        "Leave the group before casting.".into(),
                    ));
                    return Ok(());
                }
                // Retire an idle discovery socket, including queued SyncPlay
                // events, before it can replace the receiver with a local Load.
                self.room = None;
                self.stop(State::Stopped);
                self.queue.clear();
                self.ticket = NEXT_TICKET.fetch_add(1, Ordering::Relaxed);
                let (tx, rx) = mpsc::channel();
                self.direct = Some(Direct::Preparing(start.id.clone(), receiver, rx));
                let server = self.server.clone();
                let data = self.data.clone();
                thread::spawn(move || {
                    let _ = tx.send(start.resolve_for(&server, &data, true, true));
                });
            }
            Command::Extra(id) => {
                ensure!(
                    !self.joined && self.party.is_none(),
                    "Play extras outside the group"
                );
                self.input = Instant::now();
                self.queue.clear();
                self.begin(id.clone(), move |server, _| server.open_extra(&id));
            }
            Command::Open(start, queue) => {
                self.input = Instant::now();
                if self.joined
                    && let Some(room) = &self.room
                {
                    ensure!(
                        !start.details.as_ref().is_some_and(|d| d.jellyfin_split()),
                        "Jellyfin split films require solo playback"
                    );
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
                    self.queue = queue.into_iter().map(QueueTitle::from).collect();
                    self.load(start);
                }
            }
            Command::LibraryQueue(items, shuffle, unwatched, refusals) => {
                ensure!(
                    !self.joined && self.party.is_none(),
                    "Leave the group before playing a library"
                );
                self.input = Instant::now();
                let refusals = Arc::new(refusals);
                self.queue = items
                    .into_iter()
                    .map(|item| QueueTitle {
                        id: item.id,
                        show_unwatched: (item.kind == shelfskip_core::Kind::Series)
                            .then_some(unwatched),
                        from_start: shuffle,
                        refusals: Some(refusals.clone()),
                    })
                    .collect();
                self.next_title(false);
            }
            Command::Close => {
                self.leave();
                self.stop(State::Stopped);
            }
            Command::Party {
                endpoint,
                invite,
                start,
            } => {
                ensure!(
                    !self.joined
                        && self.party.is_none()
                        && self.current.is_none()
                        && self.direct.is_none()
                        && self.loading.is_none(),
                    "Start a party from the library"
                );
                self.room = None;
                self.party = Some(match endpoint {
                    Some(endpoint) => Party::connect(&endpoint, invite.as_deref())?,
                    None => Party::direct(invite.as_deref())?,
                });
                if let Some(start) = start {
                    self.queue.clear();
                    self.load(start);
                }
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
            Command::Group(action, seed) => {
                ensure!(
                    self.party.is_none()
                        && self.direct.is_none()
                        && self.current.as_ref().is_none_or(|a| a.cast.is_none()
                            && !a.play.offline()
                            && !a.play.media.live()
                            && a.play.jellyfin_part().is_none()),
                    "Return to solo playback before joining SyncPlay"
                );
                if self.room.is_none() {
                    self.room = Some(Room::start(&self.server)?);
                }
                if let Some(room) = &self.room {
                    if matches!(
                        action,
                        syncplay::Action::Create(_)
                            | syncplay::Action::Join(_)
                            | syncplay::Action::Leave
                    ) {
                        self.season_group_seed = seed;
                    }
                    room.send(action);
                }
            }
            Command::Control(ticket, control) => {
                if let Some(Direct::Connected {
                    cast,
                    play,
                    last_report: Some(_),
                    ..
                }) = &self.direct
                {
                    if ticket != self.ticket {
                        return Ok(());
                    }
                    match control {
                        Control::Finish(action) => self.stop(match action {
                            hold::Action::Stop => State::Stopped,
                            hold::Action::WatchedNext => State::Watched,
                            hold::Action::UnwatchedStop => State::Unwatched,
                        }),
                        Control::PlayHere => {
                            let mut play = play.as_ref().clone();
                            let snapshot = self.latest.lock().unwrap().snapshot.clone();
                            play.start = snapshot.position_ms.min(play.duration - 1);
                            self.attach(play, None)?;
                            self.direct = None;
                            self.current.as_mut().unwrap().start_paused = snapshot.paused;
                        }
                        Control::Active
                        | Control::Overlay(_)
                        | Control::OfferNext(_)
                        | Control::SubtitleInset(_) => {}
                        _ => return remote_control(cast, control),
                    }
                    return Ok(());
                }
                let Some(active) = &mut self.current else {
                    return Ok(());
                };
                if ticket != self.ticket || !active.ready {
                    return Ok(());
                }
                if let Control::SubtitleInset(inset) = control {
                    active.subtitle_inset = inset;
                    return active.place_subtitles();
                }
                // Windows redraws its overlay without the viewer.
                if !matches!(control, Control::Overlay(_) | Control::OfferNext(_)) {
                    self.input = Instant::now();
                }
                if matches!(control, Control::Active) {
                    return Ok(());
                }
                // Only the last frame is left, and its finish is saved.
                if active.ended {
                    match control {
                        Control::Next
                        | Control::CancelNext
                        | Control::OfferNext(_)
                        | Control::Overlay(_) => {}
                        Control::Volume(_) | Control::Mute(_) => {}
                        Control::Finish(hold::Action::Stop | hold::Action::WatchedNext) => {}
                        Control::Finish(hold::Action::UnwatchedStop) => anyhow::bail!(
                            "This episode has finished. Mark it unwatched from its page."
                        ),
                        _ => return Ok(()),
                    }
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
                        Control::Finish(hold::Action::UnwatchedStop) if !party.host() => {
                            anyhow::bail!("Only the host controls playback")
                        }
                        _ => {}
                    }
                }
                if let Some(cast) = &active.cast {
                    match control {
                        Control::PlayHere => return cast.send(cast::Control::Return),
                        Control::Finish(_) | Control::Overlay(_) | Control::Next => {}
                        _ if active.remote => return remote_control(cast, control),
                        _ => anyhow::bail!("Return to local playback to change this"),
                    }
                }
                if active.play.media.live()
                    && matches!(
                        control,
                        Control::Next
                            | Control::Finish(
                                hold::Action::WatchedNext | hold::Action::UnwatchedStop
                            )
                    )
                {
                    return Ok(());
                }
                let player = &active.player;
                if active.play.jellyfin_part().is_some() && !active.ended {
                    ensure!(
                        !matches!(
                            control,
                            Control::Next
                                | Control::Finish(
                                    hold::Action::WatchedNext | hold::Action::UnwatchedStop
                                )
                        ),
                        "A split film only advances at the end of its file"
                    );
                }
                match control {
                    Control::Cast(receiver) => {
                        ensure!(
                            active.play.item.kind != shelfskip_core::Kind::Clip,
                            "Play extras on this device"
                        );
                        ensure!(!self.joined && !active.seeking, "Cast from solo playback");
                        ensure!(!active.play.split_film(), "Split films cannot be cast");
                        active.switch = None;
                        player.report_tracks(&mut active.play);
                        let (position, paused) = (active.last.position_ms, active.last.paused);
                        active.cast = Some(match &active.conversion {
                            // Keep the chosen limit and any subtitle burned into it.
                            Some(options) => cast::Cast::start_with_options(
                                receiver,
                                &active.play,
                                position,
                                paused,
                                options,
                            ),
                            None => {
                                cast::Cast::start_auto(receiver, &active.play, position, paused)
                            }
                        }?);
                    }
                    Control::PlayHere | Control::Active | Control::SubtitleInset(_) => {}
                    Control::Sleep(minutes) => {
                        ensure!(
                            !self.joined && self.party.is_none() && !active.play.media.live(),
                            "Sleep timer is available in solo playback"
                        );
                        self.sleep_timer = (minutes != 0).then(|| {
                            (
                                minutes,
                                (minutes > 1).then(|| {
                                    Instant::now() + Duration::from_secs(u64::from(minutes) * 60)
                                }),
                            )
                        });
                        self.latest.lock().unwrap().sleep_timer = minutes;
                    }
                    Control::CancelNext => self.up_next.cancel(),
                    Control::OfferNext(visible) => self.offers = visible,
                    Control::Quality(quality) => self.prepare_quality(quality)?,
                    Control::Binding(command) => {
                        if let ["add", "sub-pos", step] = command {
                            let position = active.subtitle_style.position();
                            let delta = if *step == "1" { 1 } else { -1 };
                            active.subtitle_nudge =
                                (active.subtitle_nudge + delta).clamp(-position, 100 - position);
                            return active.place_subtitles();
                        }
                        if matches!(
                            command,
                            ["add", "chapter", _] | ["frame-step" | "frame-back-step" | "ab-loop"]
                        ) {
                            ensure!(
                                !self.joined && self.party.is_none() && !active.play.media.live(),
                                "Use the shared playback controls"
                            );
                        }
                        if matches!(command, ["cycle", "audio", ..]) {
                            active.dialogue(None)?;
                        }
                        active.player.command(command)?;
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
                            if !paused
                                && let Some((first, _)) = player.live_window()
                                && active.last.position_ms < first
                            {
                                active.seeking |= player.seek_live(first)?;
                            } else if !paused
                                && !self.joined
                                && !active.seeking
                                && !active.play.media.live()
                                && player.get("pause").as_deref() == Some("yes")
                            {
                                let position = active.last.position_ms;
                                let rewind = position
                                    .saturating_sub(u64::from(self.settings.resume_rewind) * 1000)
                                    .max(active.chosen_position);
                                if rewind < position {
                                    player.seek(rewind)?;
                                    active.seeking = true;
                                }
                            }
                            player.set("pause", if paused { "yes" } else { "no" })?;
                        }
                    }
                    Control::GoLive => {
                        if active.play.media.live() && player.seek_live(u64::MAX)? {
                            active.seeking = true;
                            player.set("pause", "no")?;
                        }
                    }
                    Control::Seek(ms) => {
                        if active.play.media.live() {
                            active.seeking |= player.seek_live(ms)?;
                            return Ok(());
                        }
                        let target = ms.min(active.play.duration.saturating_sub(1));
                        if self.joined
                            && let Some(room) = &self.room
                        {
                            room.send(syncplay::Action::Seek(target));
                        } else {
                            player.seek(target)?;
                            active.chosen_position = target;
                            active.seeking = true;
                        }
                    }
                    Control::Audio(id) => {
                        let track = player.audio_identity(id).context("Audio track unavailable")?;
                        active.dialogue(None)?;
                        active.player.set("aid", &id.to_string())?;
                        if active.conversion.is_none() && !active.play.media.live()
                            && active.play.item.kind != shelfskip_core::Kind::Clip
                        {
                            TrackMemory::change(&self.data, &self.server, |memory| {
                                memory.titles.insert(active.play.item.id.clone(), track);
                            }).context("Couldn’t remember audio for this title")?;
                        }
                    }
                    Control::SeriesAudio(save) => {
                        let series = active.play.item.series.as_ref().context("No series for this title")?;
                        ensure!(active.conversion.is_none(), "Use an original audio track");
                        let language = if save {
                            let language = player.get("aid").and_then(|v| v.parse().ok())
                                .and_then(|id| player.audio_identity(id)?.language)
                                .filter(|lang| shelfskip_core::profiles::subtitle_language(lang).is_some())
                                .context("Choose an audio track with a language first")?;
                            Some(language)
                        } else { None };
                        TrackMemory::change(&self.data, &self.server, |memory| {
                            if let Some(lang) = &language {
                                memory.series_audio.insert(series.clone(), lang.clone());
                            } else {
                                memory.series_audio.remove(series);
                            }
                        }).context("Couldn’t save series audio")?;
                        active.series_audio = language;
                    }
                    Control::Subtitles(id) => {
                        let choice = if id == 0 {
                            Subtitles::Off
                        } else {
                            let track = player.tracks().into_iter().find(|(t, _)| t.kind == Kind::Subtitle && t.id == id)
                                .context("Subtitle track unavailable")?.0;
                            track.language.filter(|lang| shelfskip_core::profiles::subtitle_language(lang).is_some())
                                .map_or(Subtitles::Auto, Subtitles::Language)
                        };
                        player.set("sid", &if id == 0 { "no".into() } else { id.to_string() })?;
                        // A pending language choice loses to a manual selection, even Off.
                        active.profile.subtitles = Subtitles::Auto;
                        if active.conversion.is_none() && !active.play.media.live() && let Some(series) = &active.play.item.series {
                            TrackMemory::change(&self.data, &self.server, |memory| {
                                if choice == Subtitles::Auto {
                                    memory.series_subtitles.remove(series);
                                } else {
                                    memory.series_subtitles.insert(series.clone(), choice);
                                }
                            }).context("Couldn’t save series subtitles")?;
                        }
                    }
                    Control::SubtitleStyle(field, choice) => {
                        active.subtitle_style.change(field, choice);
                        match field {
                            0 => player
                                .set("sub-scale", &active.subtitle_style.scale().to_string())?,
                            3 => {
                                active.subtitle_nudge = 0;
                                active.place_subtitles()?;
                            }
                            _ => active.subtitle_style.paint(player)?,
                        }
                    }
                    Control::FindSubtitles(language, stremio) => {
                        if active.subtitle_job.is_none() {
                            let play = active.play.clone();
                            let (tx, rx) = mpsc::channel();
                            active.subtitle_matches.clear();
                            active.subtitle_job = Some(rx);
                            let _ = self.events.send(Update::SubtitleSearch(ticket, vec![], "Searching…"));
                            std::thread::spawn(move || {
                                let result = if stremio { play.search_stremio(&language) } else { play.search_subtitles(&language) };
                                let _ = tx.send(result.map(SubtitleReply::Matches));
                            });
                        }
                    }
                    Control::UseSubtitle(index) => {
                        if active.subtitle_job.is_none() && let Some(track) = active.subtitle_matches.get(index).cloned() {
                            let play = active.play.clone();
                            let (tx, rx) = mpsc::channel();
                            active.subtitle_job = Some(rx);
                            let _ = self.events.send(Update::SubtitleSearch(ticket, vec![], "Downloading…"));
                            std::thread::spawn(move || {
                                let _ = tx.send(play.download_subtitle(&track).map(|bytes| SubtitleReply::Download(track, bytes)));
                            });
                        }
                    }
                    Control::Volume(n) => {
                        player.set("volume", &n.min(crate::MAX_VOLUME).to_string())?;
                        active.sound.volume = n.min(100);
                        active.sound.save(&self.data)?;
                    }
                    Control::PictureSize(size) => {
                        size.apply(player)?;
                        active.picture_size = size;
                    }
                    Control::DialogueBoost(boost) => active.dialogue_boost = boost,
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
                        active.save_shader = shader != Shader::RtxVsr || active.video.configured() == shader;
                        active.last_sample = Instant::now() - Duration::from_millis(50);
                    }
                }
            }
        }
        Ok(())
    }

    fn group(&mut self, update: syncplay::Update) -> Result<()> {
        if matches!(update, syncplay::Update::Error) {
            self.season_group_seed = None;
        }
        if let syncplay::Update::Group(event) = &update {
            match event {
                Event::Joined(_) => {
                    if self
                        .current
                        .as_ref()
                        .is_some_and(|a| a.play.jellyfin_part().is_some())
                    {
                        self.leave();
                        self.error(anyhow::anyhow!(
                            "Jellyfin split films require solo playback"
                        ));
                        return Ok(());
                    }
                    self.joined = true;
                    self.queue.clear();
                    if let (Some(id), Some(room)) =
                        (self.season_group_seed.take(), self.room.as_ref())
                    {
                        room.send(syncplay::Action::Queue(vec![id], 0, 0));
                    }
                }
                Event::Left => {
                    self.joined = false;
                    self.season_group_seed = None;
                }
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

    fn direct_tick(&mut self) -> Result<()> {
        if let Some(Direct::Preparing(id, receiver, rx)) = &self.direct {
            let play = match rx.try_recv() {
                Err(mpsc::TryRecvError::Empty) => return Ok(()),
                result => result.ok().and_then(Result::ok),
            };
            let connected = play.and_then(|play| {
                let cast =
                    cast::Cast::start_auto(receiver.clone(), &play, play.start, false).ok()?;
                Some(Direct::Connected {
                    play: Box::new(play),
                    cast,
                    since: Instant::now(),
                    last_report: None,
                })
            });
            if connected.is_none() {
                let _ = self.events.send(Update::CastFailed(
                    id.clone(),
                    "Couldn’t prepare this copy for Cast.".into(),
                ));
            }
            self.direct = connected;
            return Ok(());
        }
        let Some(Direct::Connected {
            play,
            cast,
            since,
            last_report,
        }) = &mut self.direct
        else {
            return Ok(());
        };
        let first = last_report.is_none();
        let event = if first && since.elapsed() >= Duration::from_secs(45) {
            cast::Update::Failed
        } else if let Some(event) = cast.next() {
            event
        } else {
            return Ok(());
        };
        match event {
            cast::Update::Remote {
                position,
                paused,
                buffering,
                volume,
                muted,
            } => {
                // A receiver may buffer briefly before rejecting the copy. Don't
                // open the player or overwrite a bookmark with that provisional time.
                if first && buffering {
                    return Ok(());
                }
                let mut status = self.latest.lock().unwrap();
                let checkpoint = paused != status.snapshot.paused
                    || position.abs_diff(status.snapshot.position_ms) > 1500
                    || last_report.is_some_and(|last| last.elapsed() >= Duration::from_secs(10));
                if !buffering {
                    status.snapshot.position_ms = position;
                    status.snapshot.paused = paused;
                }
                status.snapshot.buffering = buffering;
                status.volume = f64::from(volume) * 100.;
                status.muted = muted;
                if first {
                    status.ticket = self.ticket;
                    status.snapshot.item_id = Some(play.item.id.clone());
                    status.duration = play.duration;
                    status.casting = true;
                    status.speed = 1.;
                    *last_report = Some(Instant::now());
                    let _ = self
                        .events
                        .send(Update::Opening(self.ticket, play.item.id.clone()));
                    let _ = self.events.send(Update::Ready {
                        ticket: self.ticket,
                        item: Box::new(play.item.clone()),
                        tracks: vec![],
                        intro: play.intro,
                        credits: play.credits.iter().map(|c| (c.start, c.end)).min(),
                        chapters: vec![],
                        qualities: vec![],
                        online_subtitles: false,
                        stremio_subtitles: false,
                        subtitle_websites: None,
                        find_subtitles: false,
                    });
                }
                drop(status);
                if first {
                    self.report(State::Started)?;
                }
                if !buffering && (if first { paused } else { checkpoint }) {
                    self.report(if paused {
                        State::Paused
                    } else {
                        State::Playing
                    })?;
                }
            }
            _ if first => {
                let _ = self.events.send(Update::CastFailed(
                    play.item.id.clone(),
                    "Couldn’t play this title on that device.".into(),
                ));
                self.direct = None;
            }
            cast::Update::Finished => {
                self.latest.lock().unwrap().snapshot.position_ms = play.duration;
                self.stop(State::Ended);
            }
            cast::Update::Returned => self.stop(State::Stopped),
            cast::Update::Failed => {
                self.stop(State::Interrupted);
                self.error(anyhow::anyhow!("Lost connection to the Cast device."));
            }
        }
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
                active.cast = None;
                active.remote = false;
                self.finish()?;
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
            host: party.host(),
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
        if self.sleep_timer.is_some()
            && (self.joined
                || self.party.is_some()
                || self.current.as_ref().is_some_and(|a| a.cast.is_some()))
        {
            self.sleep_timer = None;
            self.latest.lock().unwrap().sleep_timer = 0;
        } else if self
            .sleep_timer
            .is_some_and(|(_, end)| end.is_some_and(|at| Instant::now() >= at))
        {
            if let Some(active) = self
                .current
                .as_mut()
                .filter(|a| a.ready && !a.remote && a.cast.is_none())
            {
                active.player.set("pause", "yes")?;
                active.last = syncplay::sample(&active.player, &active.play.item.id, true);
                self.report(State::Paused)?;
                self.latest.lock().unwrap().snapshot.paused = true;
            }
            self.sleep_timer = None;
            self.latest.lock().unwrap().sleep_timer = 0;
        }
        if self.direct.is_some() {
            return self.direct_tick();
        }
        if self.receiver()? {
            return Ok(());
        }
        if let Some(rx) = &self.loading {
            // A local episode can resolve before the relay assigns the host a seat.
            // Keep polling the room and leave the result cancellable until then.
            if self.party.as_ref().is_some_and(|p| p.host() && p.timeline().is_none()) {
                return Ok(());
            }
            match rx.try_recv() {
                Ok(Err(error)) if self.library_loading && !self.queue.is_empty()
                    && !matches!(error.downcast_ref::<RequestError>(), Some(RequestError::Http(401 | 403) | RequestError::ViewerChanged)) => {
                    self.next_title(false);
                    return Ok(());
                }
                Ok(play) => {
                    let play = play?;
                    let part = play.jellyfin_part();
                    self.attach(play, None).map_err(|error| match part {
                        Some(n) => error.context(format!("Jellyfin part {n} could not start")),
                        None => error,
                    })?;
                    self.loading = None;
                    self.library_loading = false;
                }
                Err(mpsc::TryRecvError::Empty) => return Ok(()),
                Err(_) => anyhow::bail!("Could not open this video"),
            }
        }
        if let Some(active) = self.current.as_mut().filter(|a| {
            a.ready
                && !a.ended
                && !a.remote
                && a.cast.is_none()
                && !a.play.media.live()
                && !a.last.paused
                && !a.last.buffering
                && !a.seeking
                && !self.joined
                && self.party.is_none()
        }) {
            let play = &active.play;
            let position = active.last.position_ms;
            let auto = play
                .intro
                .into_iter()
                .filter(|_| self.settings.skip_intros == MarkerMode::Automatic)
                .map(|(start, end)| (false, start, end, false))
                .chain(
                    play.credits
                        .iter()
                        .filter(|_| self.settings.skip_credits == MarkerMode::Automatic)
                        .map(|c| (true, c.start, c.end, c.final_roll || c.end >= play.duration)),
                )
                .find(|&(credits, start, end, _)| {
                    (start..end.min(play.duration).saturating_sub(1000)).contains(&position)
                        && !self.skipped_markers.contains(&(credits, start, end))
                });
            if let Some((credits, start, end, final_roll)) = auto {
                let target = end.min(play.duration.saturating_sub(1));
                active.player.seek(target)?;
                active.chosen_position = target;
                active.seeking = true;
                self.skipped_markers.insert((credits, start, end));
                if final_roll {
                    self.final_credits_skipped = true;
                }
                return Ok(());
            }
        }
        if self.offer_next() || self.current.as_ref().is_some_and(|a| a.ended) {
            return Ok(());
        }
        self.restore_conversion();
        self.switch_quality()?;
        let Some(active) = &mut self.current else {
            return Ok(());
        };
        if let Some(result) = active.subtitle_job.as_ref().and_then(|job| job.try_recv().ok()) {
            active.subtitle_job = None;
            let mut message = "";
            match result {
                Ok(SubtitleReply::Matches(rows)) => {
                    active.subtitle_matches = rows;
                    if active.subtitle_matches.is_empty() { message = "No subtitles found"; }
                }
                Ok(SubtitleReply::Download(track, bytes)) => {
                    if active.remote || active.cast.is_some() {
                        message = "Return to local playback to use this subtitle";
                    } else if active.player.add_online_subtitle(&track, bytes).is_ok() {
                        active.profile.subtitles = Subtitles::Auto;
                        let _ = self.events.send(Update::Tracks(self.ticket, active.player.tracks()));
                        message = "Subtitle selected";
                    } else {
                        message = "Couldn’t load this subtitle";
                    }
                }
                Err(error) => {
                    message = if !active.subtitle_matches.is_empty() {
                        "Subtitle download failed"
                    } else if matches!(error.downcast_ref::<shelfskip_core::RequestError>(), Some(shelfskip_core::RequestError::Http(401 | 403) | shelfskip_core::RequestError::ViewerChanged)) {
                        "The server refused subtitle search"
                    } else {
                        "Subtitle search failed"
                    };
                }
            }
            let labels = active.subtitle_matches.iter().map(|r| r.label.clone()).collect();
            let _ = self.events.send(Update::SubtitleSearch(self.ticket, labels, message));
        }
        ensure!(
            active.ready
                || active.previous.is_none()
                || active.opened.elapsed() < Duration::from_secs(45),
            "The new quality didn’t start"
        );
        let mut sought = false;
        while let Some(event) = active.player.poll() {
            match event {
                Notice::Loaded => {
                    active.player.add_subtitles(&active.play);
                    let remembered = active.remembered_audio.take();
                    if active.conversion.is_none() {
                        active.player.select(&active.profile, remembered.as_ref(), active.series_audio.as_deref())?;
                    } else {
                        active.player.select(&active.profile, None, None)?;
                    }
                    active.profile.audio = None;
                    if active.conversion.is_none() {
                        if let Some(aid) = active.aid.take() {
                            active.player.set("aid", &aid)?;
                        }
                        if let Some(sid) = active.sid.take() {
                            active.player.set("sid", &sid)?;
                            active.profile.subtitles = Subtitles::Auto;
                        }
                    }
                }
                Notice::Frame if !active.restarted => {
                    ensure!(active.player.get("current-vo").is_some(), NO_PICTURE);
                    #[cfg(unix)]
                    if active.player.wrong_colours() {
                        let _ = active.player.correct_dolby_vision();
                    }
                    if !self.joined && self.party.is_none() && !active.start_paused {
                        active.player.set("pause", "no")?;
                    }
                    active.restarted = true;
                }
                Notice::Frame => sought = std::mem::take(&mut active.seeking) || sought,
                Notice::ShaderError => active.video.reject(&active.player)?,
                Notice::End | Notice::Interrupted(_) if active.play.jellyfin_part().is_some() => {
                    let n = active.play.jellyfin_part().unwrap();
                    let duration = active.play.duration;
                    let earliest = duration - (duration / 2).min(250);
                    if matches!(event, Notice::End)
                        && active.player.get("pause").as_deref() == Some("yes")
                    {
                        return Ok(());
                    }
                    ensure!(
                        matches!(event, Notice::End)
                            && active.ready
                            && active.player.position().is_some_and(|ms| ms >= earliest),
                        "Jellyfin part {n} {}",
                        active.player.part_failure()
                    );
                    return self.finish();
                }
                // A dead HLS connection looks like the end of the film. Never
                // mark a title watched because its conversion stopped early.
                Notice::End
                    if active.ready
                        && (!active.play.converted()
                            || active.last.position_ms.saturating_add(15_000)
                                >= active.play.duration) =>
                {
                    return self.finish();
                }
                Notice::Stopped => {
                    self.stop(State::Stopped);
                    return Ok(());
                }
                // AO_INIT_FAILED. Normally mpv carries on without sound instead.
                Notice::Interrupted(-14) => anyhow::bail!(
                    "Sound output unavailable. Check this computer’s sound device and try again."
                ),
                // VO_INIT_FAILED, or NOTHING_TO_PLAY when the title has no sound either.
                Notice::Interrupted(-15 | -16) => anyhow::bail!(NO_PICTURE),
                _ => anyhow::bail!("Video interrupted. Check your connection and try again."),
            }
        }
        if active.ready && !sought && active.last_sample.elapsed() < Duration::from_millis(50) {
            return Ok(());
        }
        active.last_sample = Instant::now();
        let dialogue_available = active.restarted
            && active
                .player
                .get("audio-params/format")
                .is_some_and(|format| !format.starts_with("spdif"));
        let dialogue =
            (dialogue_available && active.dialogue_boost != DialogueBoost::Off).then(|| {
                let stereo =
                    active.player.get("audio-params/channel-count").as_deref() == Some("2");
                (active.dialogue_boost, stereo)
            });
        if let Err(error) = active.dialogue(dialogue) {
            active.dialogue_boost = DialogueBoost::Off;
            let _ = self.events.send(Update::Notice(format!(
                "Dialogue boost unavailable: {error}"
            )));
        }
        let p = &active.player;
        // Also follows a display change or a new Output setting mid-title.
        #[cfg(unix)]
        if active.restarted {
            let peak = match self.video.output {
                Output::Sdr => None,
                Output::Auto => self.video.peak,
                Output::Hdr => Some(self.video.peak.unwrap_or(1000)),
            };
            p.fit_display(peak)?;
        }
        if active.restarted && p.add_subtitles(&active.play) {
            p.select(&active.profile, None, None)?;
            if active.ready {
                let _ = self.events.send(Update::Tracks(self.ticket, p.tracks()));
            }
        }
        // MPV_EVENT_PLAYBACK_RESTART can arrive before the GL thread draws,
        // or while a resume seek has no stable position yet.
        let presented = active.restarted;
        #[cfg(unix)]
        let presented = presented && p.frames() != Some(0);
        let mut snapshot = syncplay::sample(p, &active.play.item.id, presented);
        let live_window = p.live_window();
        if let Some((_, edge)) = live_window {
            snapshot.position_ms = if active.seeking {
                active.last.position_ms
            } else {
                p.live_position(snapshot.position_ms).min(edge)
            };
        }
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
        #[cfg(unix)]
        let wrong_colours = if p.wrong_colours() {
            // Give the local renderer time to correct the picture. Only the viewer can request a lower quality.
            let waited = active.wrong_colours.get_or_insert_with(Instant::now);
            let failed = waited.elapsed() >= Duration::from_secs(3);
            if start && !failed {
                return Ok(());
            }
            failed && active.switch.is_none() && !active.warned
        } else {
            active.wrong_colours = None;
            false
        };
        active.ready = true;
        active.previous = None;
        let changed = active.last.paused != snapshot.paused;
        let held = snapshot.buffering;
        let checkpoint =
            !snapshot.paused && active.last_report.elapsed() >= Duration::from_secs(10);
        let paused = snapshot.paused;
        if stable {
            active.last = snapshot.clone();
        }
        active.video.inspect(p, &active.play, paused);
        if self.silent != self.ticket && p.get("current-ao").as_deref() == Some("null") {
            self.silent = self.ticket;
            let _ = self.events.send(Update::Notice(
                "No sound device found. Playing without sound.".into(),
            ));
        }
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
        let in_marker = |start: u64, end: u64| {
            (start..end.min(active.play.duration).saturating_sub(1000))
                .contains(&snapshot.position_ms)
        };
        let skip_intro_to = active
            .play
            .intro
            .filter(|&(start, end)| {
                self.settings.skip_intros == MarkerMode::Manual && in_marker(start, end)
            })
            .map(|(_, end)| end);
        let skip_credits_to = active
            .play
            .credits
            .iter()
            .filter(|c| {
                self.settings.skip_credits == MarkerMode::Manual && in_marker(c.start, c.end)
            })
            .min_by_key(|c| c.start)
            .map(|c| c.end);
        *self.latest.lock().unwrap() = Status {
            ticket: self.ticket,
            snapshot,
            duration: active.play.duration,
            live_window,
            audio: p.get("aid").and_then(|s| s.parse().ok()),
            subtitles: p.get("sid").and_then(|s| s.parse().ok()),
            series_audio_available: active.play.item.series.is_some() && active.conversion.is_none(),
            series_audio_saved: active.series_audio.is_some(),
            subtitle_style: active.subtitle_style,
            picture_size: active.picture_size,
            dialogue_boost: active.dialogue_boost,
            dialogue_available,
            skip_intro_to,
            skip_credits_to,
            volume: p
                .get("volume")
                .and_then(|s| s.parse().ok())
                .unwrap_or(f64::from(active.sound.volume)),
            muted: p.get("mute").map_or(active.sound.muted, |v| v == "yes"),
            speed: p.get("speed").and_then(|s| s.parse().ok()).unwrap_or(1.),
            shader: active.video.configured(),
            video: active.video.clone(),
            has_next: self.joined
                || active.play.jellyfin_part().is_none() && !self.queue.is_empty(),
            up_next: self.up_next.offer(),
            sleep_timer: self.sleep_timer.map_or(0, |(choice, _)| choice),
            ended: false,
            casting: false,
            quality: quality_of(active.conversion),
            switching: active.switch.as_ref().is_some_and(|s| !s.reconnect),
            reconnecting: p.offline() && (held || active.seeking),
        };
        if start {
            self.journal.arm_jellyfin_part(&active.play)?;
            let qualities = if self.joined || self.party.is_some() {
                vec![]
            } else {
                active.qualities()
            };
            let _ = self.events.send(Update::Ready {
                ticket: self.ticket,
                item: Box::new(active.play.item.clone()),
                tracks: p.tracks(),
                intro: active.play.intro,
                credits: active.play.credits.iter().map(|c| (c.start, c.end)).min(),
                chapters: active.play.chapters.clone(),
                qualities,
                online_subtitles: active.play.can_search_subtitles(),
                stremio_subtitles: active.play.can_search_stremio(),
                subtitle_websites: active.play.subtitle_websites(),
                find_subtitles: std::mem::take(&mut self.find_subtitles),
            });
            self.report(State::Started)?;
            // A quality change can start paused. The server assumes playing.
            if paused {
                self.report(State::Paused)?;
            }
        } else if stable && (changed || sought || checkpoint) {
            self.report(if paused {
                State::Paused
            } else {
                State::Playing
            })?;
        }
        #[cfg(unix)]
        if wrong_colours && let Some(active) = &mut self.current {
            active.warned = true;
            let _ = self.events.send(Update::Error(
                "This title’s Dolby Vision colours can’t be shown correctly here.".into(),
            ));
        }
        self.look_ahead();
        Ok(())
    }
}
