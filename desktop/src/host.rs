//! One host per native window. A new viewer gets a new mailbox, so results
//! in flight can never be delivered to the next person using this window.
mod art;
mod describe;
mod home_shelves;
mod libraries;
mod playback;

use crate::{
    actions::{Change, Shortcuts, System},
    devices::{self, Devices},
    hidden_resume::HiddenResume,
    session::{Command, Session, Start, Video},
    settings::{self, Settings},
    updates::Check,
    vault::Vault,
};
use anyhow::{Context, Result, bail, ensure};
use serde_json::{Value, json};
use shelfskip_core::{
    Booking, Browse, Catalog, Channel, Content, Details, Device, Downloads, GuideWindow, HomeOrder, HomeUser,
    Item, Journal, Kind, Order, Plan, PlexLink, PlexServer, Programme, Query, QuickConnect, Read,
    RecordOutcome, RecordingOptions, RecordingRule, RequestError, Response, SavedRecording,
    SearchKind, Server, cast,
    conversion::DownloadQuality,
    profiles::{Provider, Store},
};
use std::{
    collections::{BTreeMap, HashMap, HashSet, VecDeque},
    path::PathBuf,
    sync::mpsc,
    thread,
    time::{Duration, Instant},
};

fn field<'a>(m: &'a Value, key: &str) -> Result<&'a str> {
    m[key]
        .as_str()
        .filter(|s| !s.trim().is_empty())
        .with_context(|| format!("Missing {key}"))
}

fn index(m: &Value) -> Result<usize> {
    Ok(usize::try_from(
        m["index"].as_u64().context("Select a row")?,
    )?)
}

fn error(action: &str, request: &Value, e: anyhow::Error) -> Value {
    let mut event =
        json!({"event":"error","action":action,"request":request,"message":e.to_string()});
    if let Some(reason) = e.downcast_ref::<RequestError>() {
        event["message"] = json!(reason.to_string());
        event["reason"] = json!(match reason {
            RequestError::Unavailable => "unavailable",
            RequestError::TimedOut => "timeout",
            RequestError::Http(status) => {
                event["status"] = json!(status);
                "http"
            }
            RequestError::ViewerChanged => "viewer_changed",
            RequestError::LinkRequired => "link_required",
        });
    }
    event
}

impl devices::Device for cast::Receiver {
    fn id(&self) -> &str {
        &self.id
    }
}

enum Login {
    Out,
    Denied(String, anyhow::Error),
    Link(PlexLink),
    Quick(QuickConnect),
    Servers(Vec<PlexServer>),
    Users(Vec<HomeUser>),
    Connected(Box<Server>, Vec<Server>, Option<String>),
    Sources(Box<Server>, Vec<Item>, Vec<Item>),
    Restored(
        Box<Server>,
        Vec<Server>,
        bool,
        Option<String>,
        Option<Box<libraries::Link>>,
    ),
}

impl Login {
    // Only use for reads on an existing source, never for a rejected PIN or
    // for an attempt to connect a different account or server.
    fn recovery_error(
        server: &Server,
        cache: &std::path::Path,
        error: anyhow::Error,
    ) -> Result<Self> {
        if !matches!(
            error.downcast_ref(),
            Some(RequestError::Http(403) | RequestError::ViewerChanged)
        ) {
            return Err(error);
        }
        if server.invalidate_denied_catalog(cache, &error).is_err() {
            eprintln!("Could not invalidate the catalogue cache");
        }
        Ok(Self::Denied(server.scope(), error))
    }
}

struct AuthJob {
    name: String,
    result: mpsc::Receiver<Result<Login>>,
}

pub struct Host {
    data: PathBuf,
    cache: PathBuf,
    artwork_job: Option<mpsc::Receiver<Result<bool>>>,
    unmetered: bool,
    video: Video,
    shortcuts: Shortcuts,
    epoch: Instant,
    devices: Devices<cast::Receiver>,
    search: Option<mpsc::Receiver<(Option<Vec<cast::Receiver>>, bool)>>,
    device: Device,
    viewer: Option<Viewer>,
    home_shelves: Option<home_shelves::HomeShelves>,
    sources: libraries::Sources,
    describe: describe::Describe,
    removals: HashMap<(String, String), mpsc::Receiver<Result<()>>>,
    undo_resume: Option<(u64, String, String)>,
    resume_serial: u64,
    pairing: bool,
    auth: Option<AuthJob>,
    remember: bool,
    step: Login,
    next_code_poll: Instant,
    events: VecDeque<Value>,
    updates: Check,
    spoiler_visit: Option<(Value, Value, bool)>,
}

impl Host {
    pub fn new(data: PathBuf, cache: PathBuf, window: Option<i64>) -> Result<Self> {
        ensure!(
            data.is_absolute() && cache.is_absolute(),
            "Use absolute application directories"
        );
        let device = Device::open(&data)?;
        // Use only the first label. Let the same validation used by SyncPlay
        // reject a malformed host name without preventing account restore.
        let fallback = match std::env::consts::OS {
            "windows" => "Windows",
            "macos" => "Mac",
            _ => "Linux",
        };
        let hostname = hostname::get().unwrap_or_default();
        let short = hostname
            .to_str()
            .and_then(|s| s.split('.').next())
            .unwrap_or(fallback);
        let version = env!("CARGO_PKG_VERSION");
        let device = device
            .clone()
            .with_jellyfin_identity(short, version)
            .or_else(|_| device.with_jellyfin_identity(fallback, version))?;
        let mut host = Self {
            shortcuts: Shortcuts::read(&data, System::HERE),
            epoch: Instant::now(),
            devices: Default::default(),
            search: None,
            artwork_job: None,
            unmetered: false,
            data,
            cache,
            device,
            video: Video {
                window,
                ..Default::default()
            },
            viewer: None,
            home_shelves: None,
            sources: Default::default(),
            describe: Default::default(),
            removals: Default::default(),
            undo_resume: None,
            resume_serial: 0,
            pairing: false,
            auth: None,
            remember: true,
            step: Login::Out,
            next_code_poll: Instant::now(),
            events: VecDeque::new(),
            updates: Check::default(),
            spoiler_visit: None,
        };
        host.send(json!({"action":"restore"}));
        Ok(host)
    }

    pub fn session(&mut self) -> Option<&mut Session> {
        let v = self.viewer.as_mut()?;
        Some(&mut self.sources.active(v).player.session)
    }

    pub fn shutdown(&mut self) {
        self.sources = Default::default();
        self.viewer = None;
        self.describe = Default::default();
    }

    pub fn shortcuts(&self) -> &Shortcuts {
        &self.shortcuts
    }

    pub fn updates(&self) -> Value {
        self.updates.event()
    }

    pub fn send(&mut self, message: Value) {
        let action = message["action"].as_str().unwrap_or_default();
        if let Err(e) = self.dispatch(action, &message) {
            let mut event = error(action, &message["request"], e);
            if action == "play" && message.get("receiver").is_some() {
                event["event"] = json!("cast_failed");
                event["id"] = message["id"].clone();
            }
            self.events.push_back(event);
        }
    }

    fn login(&mut self, name: &str, f: impl FnOnce(Device) -> Result<Login> + Send + 'static) {
        let (send, result) = mpsc::channel();
        let device = self.device.clone();
        thread::spawn(move || {
            let _ = send.send(f(device));
        });
        self.auth = Some(AuthJob {
            name: name.into(),
            result,
        });
    }

    fn dispatch(&mut self, action: &str, m: &Value) -> Result<()> {
        if self.season_together(action, m) {
            return Ok(());
        }
        if matches!(action, "home" | "page" | "details") {
            for v in self.viewer.iter_mut().chain(self.sources.additional_mut()) {
                v.images.home = action == "home";
            }
        }
        if matches!(action, "details" | "home" | "page") && m["kind"] != "search" {
            let route = (json!(action), json!([m["kind"], m["id"]]));
            if self
                .spoiler_visit
                .as_ref()
                .is_none_or(|(a, b, _)| a != &route.0 || b != &route.1)
            {
                self.spoiler_visit = Some((route.0, route.1, false));
            }
        }
        let server = || {
            self.viewer
                .as_ref()
                .map(|v| v.server.clone())
                .context("Connect a server first")
        };
        match action {
            "artwork_network" => {
                self.unmetered = m["unmetered"] == true;
                for v in self.viewer.iter_mut().chain(self.sources.additional_mut()) {
                    v.images.unmetered = self.unmetered && self.artwork_job.is_none();
                    if !v.denied { v.images.prefetch(); }
                }
            }
            "leave_spoilers" => self.spoiler_visit = None,
            "hide_spoilers" => {
                let path = self.data.join(server()?.scope()).join("hide-spoilers");
                let enabled = m["value"].as_bool().context("Choose on or off")?;
                shelfskip_core::atomic_write(&path, if enabled { b"yes" } else { b"no" })?;
                if let Some((_, _, revealed)) = &mut self.spoiler_visit { *revealed = false; }
            }
            "reveal_spoilers" => {
                if let Some((_, _, revealed)) = &mut self.spoiler_visit { *revealed = true; }
            }
            "restore" => self.login(action, |d| {
                Ok(match Vault::open(&d)?.read(&d)? {
                    Some((s, extra, missing)) => {
                        let link=libraries::Link::read(&d,&s);
                        let warning=if missing { Some("Some saved Plex servers could not be restored. Choose servers again.".into()) } else { link.as_ref().err().map(|_|"Couldn’t restore the second server. Connect it again in Preferences.".into()) };
                        Login::Restored(Box::new(s),extra,true,warning,link.ok().flatten())
                    }
                    None => Login::Out,
                })
            }),
            "password" | "quick" | "plex" => {
                self.pairing=m["pair"]==true;
                if self.pairing {
                    let primary=server()?;
                    ensure!((action=="plex")!=(primary.provider()==shelfskip_core::profiles::Provider::Plex),"Connect the other provider");
                }else{self.remember = m["remember"].as_bool().unwrap_or(true)}
                self.step = Login::Out;
                if action == "plex" {
                    self.login(action, |d| Ok(Login::Link(d.plex_link()?)));
                } else {
                    let url = field(m, "url")?.to_owned();
                    let http = m["http"] == true;
                    if action == "quick" {
                        self.login(action, move |d| {
                            Ok(Login::Quick(d.quick_connect(&url, http)?))
                        });
                    } else {
                        let user = field(m, "user")?.to_owned();
                        let password = m["password"].as_str().unwrap_or_default().to_owned();
                        self.login(action, move |d| {
                            Ok(Login::Connected(Box::new(
                                d.password(&url, http, &user, &password)?,
                            ), vec![], None))
                        });
                    }
                }
            }
            "servers" => {
                self.pairing=false;
                let s = server()?;
                let cache = self.cache.clone();
                self.login(action, move |_| s.plex_choices().map(Login::Servers).or_else(|error| Login::recovery_error(&s, &cache, error)));
            }
            "users" => {
                self.pairing=false;
                let s = server()?;
                self.login(action, move |_| Ok(Login::Users(s.home_users()?)));
            }
            "switch" => {
                let s = server()?;
                let Login::Users(users) = &self.step else {
                    bail!("Choose a Plex Home member")
                };
                let user = users.get(index(m)?).context("Select a member")?.clone();
                let pin = m["pin"].as_str().unwrap_or_default().to_owned();
                self.login(action, move |_| {
                    Ok(Login::Servers(s.switch_user(&user, &pin)?))
                });
            }
            "connect" => {
                let Login::Servers(servers) = &self.step else {
                    bail!("Choose a Plex server")
                };
                let mut ids = if let Some(rows) = m.get("indices") {
                    serde_json::from_value::<Vec<usize>>(rows.clone()).context("Select server rows")?
                } else {
                    vec![index(m)?]
                };
                ensure!(!ids.is_empty() && ids.len() <= servers.len() && (!self.pairing || ids.len() == 1), "Select Plex servers");
                let mut unique = HashSet::new();
                ensure!(ids.iter().all(|&i| i < servers.len() && unique.insert(i)), "Invalid or duplicate server selection");
                // Keep the established anchor while it remains selected. The
                // array order is not an instruction to reassign the primary.
                ids.sort_unstable();
                if let Some(primary) = self.viewer.as_ref()
                    && let Some(i) = ids.iter().position(|&i| servers[i].matches(&primary.server))
                {
                    ids[..=i].rotate_right(1);
                }
                let chosen: Vec<_> = ids.into_iter().map(|i| servers[i].clone()).collect();
                let previous: Vec<_> = self.viewer.iter().chain(self.sources.additional())
                    .map(|v| v.server.clone()).collect();
                let cache = self.cache.clone();
                let data = self.data.clone();
                self.login(action, move |_| {
                    let mut accepted = Vec::new();
                    let mut failed = Vec::new();
                    for row in chosen {
                        match row.connect() {
                            Ok(server) => accepted.push(server),
                            Err(error) => {
                                if let Some(old) = previous.iter().find(|s| row.matches(s))
                                    && matches!(error.downcast_ref(), Some(RequestError::Http(403) | RequestError::ViewerChanged))
                                {
                                    if old.invalidate_denied_catalog(&cache, &error).is_err()
                                        || Catalog::new(old.clone(), &cache, &data).record_denial().is_err()
                                    { eprintln!("Could not persist the catalogue access change"); }
                                }
                                failed.push(error);
                            }
                        }
                    }
                    if accepted.is_empty() { return Err(failed.remove(0)); }
                    let mut accepted = accepted.into_iter();
                    let primary = accepted.next().unwrap();
                    let extras = accepted.collect::<Vec<_>>();
                    Vault::validate(&primary, &extras)?;
                    let warning = (!failed.is_empty()).then(|| "Some selected Plex servers could not connect and were not enabled.".into());
                    Ok(Login::Connected(Box::new(primary), extras, warning))
                });
            }
            "cancel_auth" => {
                self.pairing=false;
                self.auth = None;
                self.step = Login::Out;
            }
            "sources"=>{
                self.step = Login::Out;
                let other=self.sources.server()?.clone();let primary=server()?;
                let cache = self.cache.clone();
                self.login(action,move |_|libraries::choices(primary,Box::new(other), &cache));
            }
            "set_pairs"|"unpair"=>{
                let primary=server()?;
                let extras=self.sources.extras().map(|v|v.server.clone()).collect();
                let link=if action=="unpair"{None}else{
                    let Login::Sources(second,left,right)=&self.step else{bail!("Choose libraries first")};
                    Some(Box::new(libraries::Link::new(*second.clone(),left,right,&m["pairs"])?))
                };
                let remember=self.remember;
                self.login(action,move|d|{
                    if remember{libraries::Link::write(&d,&primary,link.as_deref())?;}
                    Ok(Login::Restored(Box::new(primary),extras,remember,None,link))
                });
            }
            "sign_out" => {
                let remember = self.remember;
                self.step = Login::Out;
                self.login(action, move |d| {
                    if remember {
                        libraries::Link::forget(&d)?;
                        Vault::open(&d)?.forget()?;
                    }
                    Ok(Login::Out)
                });
            }
            "home_shelves" | "home_shelf_visibility" | "home_shelf_move" | "home_shelf_reorder" | "home_poster_width" | "home_shelf_style" | "home_shelf_limit" | "home_shelf_sort" | "reset_home_shelves" | "undo_home_shelf_reset" => {
                let shelves = self.home_shelves.as_mut().context("Connect a server first")?;
                self.events.push_back(shelves.edit(m)?);
            }
            "set_library_pin" => {
                let shelves = self.home_shelves.as_mut().context("Connect a server first")?;
                self.events.push_back(shelves.pin_library(m)?);
            }
            "pin_home_view" => {
                let primary = self.viewer.as_ref().context("Connect a server first")?;
                ensure!(m["scope"] == primary.server.scope(), "Home viewer changed");
                let routed = field(m, "id")?;
                let (source, raw) = self.sources.resume_owner(Some(primary), routed).context("Library is unavailable")?;
                ensure!(!source.denied, "Library is unavailable");
                let mut page = m.clone();
                page["id"] = json!(raw);
                page["kind"] = json!("children");
                page["offset"] = json!(0);
                let view = shelfskip_core::PinnedLibraryView::from_query(source.query(&page)?)?;
                let shelves = self.home_shelves.as_mut().context("Connect a server first")?;
                self.events.push_back(shelves.pin_view(source.server.scope(), view)?);
                self.events.push_back(json!({"event":"home_view_pinned","scope":m["scope"]}));
            }
            "unpin_home_view" => {
                let shelves = self.home_shelves.as_mut().context("Connect a server first")?;
                self.events.push_back(shelves.unpin_view(&m["scope"], field(m, "id")?)?);
            }
            "set_channel_pin" => {
                let viewer = self.viewer.as_ref().filter(|v| !v.denied).context("Live TV is unavailable")?;
                let shelves = self.home_shelves.as_mut().context("Connect a server first")?;
                let id = field(m, "id")?;
                let pinned = m["pinned"].as_bool().context("Choose whether to pin the channel")?;
                ensure!(!pinned && shelves.channels.iter().any(|key| key == id)
                    || viewer.channels.iter().any(|channel| channel.pin_id() == id), "Channel is unavailable");
                shelves.pin_channel(id.to_owned(), pinned)?;
                self.events.push_back(json!({"event":"channel_pin","id":id,"pinned":pinned}));
            }
            "player_settings" => {
                let clear = m["clear_artwork"] == true;
                ensure!(self.artwork_job.is_none() || (!clear && m.get("saved_artwork").is_none()), "Artwork storage is busy");
                if let Some(folder) = m.get("download_folder") {
                    let path = if folder.is_null() { None } else { Some(std::path::Path::new(field(m, "download_folder")?)) };
                    Downloads::set_folder(&self.data, path)?;
                }
                let old = Settings::read(&self.data);
                let settings = old.change(&self.data, m)?;
                if clear || settings.saved_artwork != old.saved_artwork {
                    let (tx, rx) = mpsc::channel();
                    self.artwork_job = Some(rx);
                    for v in self.viewer.iter_mut().chain(self.sources.additional_mut()) {
                        v.images.stop_prefetch();
                        v.images.unmetered = false;
                        v.images.choice = settings.saved_artwork;
                    }
                    let cache = self.cache.clone();
                    std::thread::spawn(move || {
                        let result = if clear { shelfskip_core::clear_artwork(&cache) } else { settings.saved_artwork.apply(&cache) };
                        let _ = tx.send(result.map(|()| !clear));
                    });
                }
                if settings != old {
                    for v in self.viewer.iter().chain(self.sources.additional()) {
                        v.player.session.send(Command::Settings(settings));
                    }
                }
                let mut event = serde_json::to_value(settings)?;
                event["event"] = json!("player_settings");
                event["rtx_vsr_supported"] = json!(crate::mpv::rtx_vsr_supported());
                event["artwork_bytes"] = json!(shelfskip_core::artwork_bytes(&self.cache));
                event["artwork_busy"] = json!(self.artwork_job.is_some());
                event["download_folder"] = json!(Downloads::folder(&self.data)?);
                event["buffers"] = json!(settings::buffers());
                event["skips"] = json!(settings::SKIPS);
                event["rewinds"] = json!(settings::REWINDS);
                event["sleep_timers"] = json!(crate::session::SLEEP_TIMERS.iter().map(|&(value, label)| json!({"value":value,"label":label})).collect::<Vec<_>>());
                event["download_limits"] = json!(settings::DOWNLOAD_LIMITS
                    .iter().map(|&(gb, label)| json!({"gb":gb,"label":label})).collect::<Vec<_>>());
                event["picture_sizes"] = json!(settings::PICTURE_SIZES);
                event["dialogue_levels"] = json!(settings::DIALOGUE_LEVELS);
                event["marker_modes"] = json!(settings::MARKER_MODES);
                event["default_speeds"] = json!(settings::DEFAULT_SPEEDS.map(|(value, label)| json!({"value":value,"label":label})));
                event["subtitle_choices"] = json!(settings::SUBTITLE_CHOICES.map(|(id, label, values)| {
                    json!({"id":id,"label":label,"values":values,"selected":event[id]})
                }));
                event["languages"] = json!(settings::LANGUAGES
                    .iter()
                    .map(|&(code, name)| json!({"code": code, "name": name}))
                    .collect::<Vec<_>>());
                self.events.push_back(event);
            }
            "updates" => self.events.push_back(self.updates()),
            "check_update" => {
                self.updates.start();
                self.events.push_back(self.updates());
            }
            "receivers" => self.devices.ask(),
            "watch_receivers" => self.devices.watch(m["value"] == true),
            "shortcuts" => self.events.push_back(self.shortcuts.event()),
            "set_shortcut" | "reset_shortcut" => {
                let take = m["move"] == true;
                let change = if action == "set_shortcut" {
                    self.shortcuts.set(field(m, "id")?, field(m, "key")?, take)?
                } else if m["id"].is_null() {
                    self.shortcuts.reset_all()?;
                    Change::Saved
                } else {
                    self.shortcuts.reset(field(m, "id")?, take)?
                };
                self.events.push_back(match change {
                    Change::Saved => {
                        for v in self.viewer.iter_mut().chain(self.sources.additional_mut()) {
                            v.player.rebound();
                        }
                        self.shortcuts.event()
                    }
                    Change::Clash(with) => json!({
                        "event":"shortcut_clash","request":m,
                        "with":with.iter().map(|a| json!({"id":a.id,"name":a.name})).collect::<Vec<_>>(),
                    }),
                });
            }
            "output" => {
                self.video.output = serde_json::from_value(m["output"].clone())?;
                self.video.passthrough = m["passthrough"] == true;
                for v in self.viewer.iter().chain(self.sources.additional()) {
                    v.player
                        .session
                        .send(Command::Output(self.video.output, self.video.passthrough));
                }
            }
            #[cfg(unix)]
            "display" => {
                self.video.peak = m["peak"]
                    .as_f64()
                    .filter(|peak| *peak > 0.)
                    .map(|peak| peak.clamp(100., 10_000.) as u32);
                for v in self.viewer.iter().chain(self.sources.additional()) {
                    v.player.session.send(Command::Display(self.video.peak));
                }
            }
            "remove_resume" => {
                let id = field(m, "id")?;
                let (viewer, id) = self.sources.resume_owner(self.viewer.as_ref(), id)
                    .context("Open the title on a selected server")?;
                ensure!(!viewer.denied, RequestError::Http(403));
                let item = viewer.items.get(id).context("Open the title again")?;
                ensure!(matches!(item.kind, Kind::Movie | Kind::Episode), "Open a playable title");
                let scope = viewer.server.scope();
                if viewer.server.provider() == Provider::Jellyfin {
                    let at = viewer.resume_played.get(id).copied().unwrap_or(0)
                        .max(item.last_played.unwrap_or(0));
                    HiddenResume::without(&self.data, &scope, id, at)
                        .context("Could not hide this title on this device")?;
                    self.resume_serial = self.resume_serial.wrapping_add(1);
                    self.undo_resume = Some((self.resume_serial, scope, id.to_owned()));
                    self.events.push_back(json!({"event":"changed","id":m["id"],"removed_from_resume":true,"undo_resume":self.resume_serial}));
                    return Ok(());
                }
                let key = (scope, id.to_owned());
                self.removals.entry(key).or_insert_with(|| {
                    let id = id.to_owned();
                    let server = viewer.server.clone();
                    let invalidate = viewer.catalog.resume_invalidator();
                    let (tx, rx) = mpsc::channel();
                    thread::spawn(move || {
                        let result = server.remove_from_continue_watching(&id).map(|()| invalidate());
                        let _ = tx.send(result);
                    });
                    rx
                });
            }
            "undo_resume" => {
                if let Some((serial, scope, id)) = &self.undo_resume
                    && m["undo"].as_u64() == Some(*serial)
                    && self.viewer.iter().chain(self.sources.additional())
                        .any(|viewer| !viewer.denied && viewer.server.scope() == *scope)
                {
                    HiddenResume::with(&self.data, scope, id)
                        .context("Could not restore this title on this device")?;
                    self.undo_resume = None;
                    self.events.push_back(json!({"event":"changed"}));
                }
            }
            "describe" => {
                let server = describe::source(self.viewer.as_ref(), &self.sources);
                if let Some(reply) = self.describe.send(server, m, &self.data) {
                    self.events.push_back(reply);
                }
            }
            _ => {
                let viewer=self.viewer.as_mut().context("Connect a server first")?;
                if action == "tune" && !m["pin"].is_null() {
                    let id = field(m, "pin")?;
                    ensure!(self.home_shelves.as_ref().is_some_and(|shelves| shelves.channels.iter().any(|key| key == id)), "Channel is not pinned");
                }
                if action == "home" {
                    viewer.read_home_channels = self.home_shelves.as_ref().is_some_and(|shelves| !shelves.channels.is_empty());
                    viewer.home_channels.clear();
                    let mut views = self.home_shelves.as_ref().map(|shelves| {
                        self.sources.home_views(viewer, &shelves.views)
                    }).unwrap_or_default();
                    for v in std::iter::once(&mut *viewer).chain(self.sources.additional_mut()) {
                        v.home_views = views.remove(&v.server.scope()).unwrap_or_default();
                    }
                }
                // A receiver belongs to the network, not to one of the servers.
                for v in std::iter::once(&mut *viewer).chain(self.sources.additional_mut()) {
                    v.player.receivers = self.devices.iter().cloned().collect();
                    if action == "home" {
                        v.home_orders = self.home_shelves.as_ref()
                            .map(|shelves| shelves.library_orders(&v.server.scope())).unwrap_or_default();
                    }
                }
                if let Some(reply) = self.sources.dispatch(viewer,action,m)?
                {
                    self.events.push_back(reply);
                }
            }
        }
        Ok(())
    }

    fn received_login(&mut self, login: Login) -> Result<()> {
        self.next_code_poll = Instant::now() + Duration::from_secs(2);
        let event = match &login {
            Login::Out => {
                self.viewer = None;
                self.home_shelves = None;
                self.sources = Default::default();
                self.describe = Default::default();
                self.undo_resume = None;
                self.pairing = false;
                json!({"event":"signed_out"})
            }
            Login::Denied(..) => {
                let Login::Denied(scope, reason) = login else {
                    unreachable!()
                };
                let Some(viewer) = self
                    .viewer
                    .iter_mut()
                    .chain(self.sources.additional_mut())
                    .find(|v| v.server.scope() == scope)
                else {
                    return Err(reason);
                };
                viewer.deny();
                self.step = Login::Out;
                self.events.push_back(self.sources.refused(reason));
                return Ok(());
            }
            Login::Link(code) => json!({"event":"code","provider":"Plex","code":code.code}),
            Login::Quick(code) => json!({"event":"code","provider":"Jellyfin","code":code.code}),
            Login::Servers(rows) => {
                let mut selected: Vec<_> = rows
                    .iter()
                    .enumerate()
                    .filter_map(|(i, row)| {
                        self.viewer
                            .iter()
                            .chain(self.sources.additional())
                            .any(|v| row.matches(&v.server))
                            .then_some(i)
                    })
                    .collect();
                if selected.is_empty() && !rows.is_empty() {
                    selected.push(0);
                }
                json!({"event":"servers","names":rows.iter().map(PlexServer::name).collect::<Vec<_>>(),"selected":selected,"multi":!self.pairing})
            }
            Login::Users(rows) => {
                json!({"event":"users","users":rows.iter().map(|u|json!({"title":u.title,"protected":u.protected})).collect::<Vec<_>>()})
            }
            Login::Sources(other, primary, secondary) => {
                let server = &self.viewer.as_ref().context("Connect a server first")?.server;
                let pairs: Vec<_> = self.sources.rules.iter().filter(|p| p.validate(primary, secondary).is_ok()).collect();
                json!({"event":"sources","primary_name":server.name(),"primary_provider":server.provider(),
                    "provider":other.provider(),"name":other.name(),"primary":primary,"secondary":secondary,"pairs":pairs})
            }
            Login::Connected(..) => {
                let Login::Connected(s, extra, warning) = login else {
                    unreachable!()
                };
                self.step = Login::Out;
                if self.pairing {
                    self.pairing = false;
                    let primary = self
                        .viewer
                        .as_ref()
                        .context("Connect a server first")?
                        .server
                        .clone();
                    let cache = self.cache.clone();
                    self.login("sources", move |_| libraries::choices(primary, s, &cache));
                    return Ok(());
                }
                let remember = self.remember;
                let switching = self.viewer.is_some();
                let keep_pairs = self
                    .viewer
                    .as_ref()
                    .is_some_and(|v| v.server.same_plex_viewer(&s));
                self.login("connect",move |d| {
                    let link=if keep_pairs && remember { libraries::Link::read(&d,&s)? } else { None };
                    if remember && let Err(e)=Vault::open(&d).and_then(|v|v.save(&s,&extra)) {
                        if switching {return Err(e)}
                        return Ok(Login::Restored(s,extra,false,Some("Signed in for this session. Unlock the keyring to remember this account.".into()),None))
                    }
                    if remember&&switching&&!keep_pairs{libraries::Link::forget(&d)?}
                    Ok(Login::Restored(s,extra,remember,warning,link))
                });
                return Ok(());
            }
            Login::Restored(s, extra, remember, warning, link) => {
                let mut v = Viewer::new(
                    *s.clone(),
                    self.video,
                    self.data.clone(),
                    self.cache.clone(),
                )?;
                let mut sources = libraries::Sources::open(
                    link.as_deref(),
                    extra,
                    self.video,
                    &self.data,
                    &self.cache,
                )?;
                for next in std::iter::once(&mut v).chain(sources.additional_mut()) {
                    next.images.choice = Settings::read(&self.data).saved_artwork;
                    next.images.unmetered = self.unmetered && self.artwork_job.is_none();
                    if let Some(previous) = self
                        .viewer
                        .iter_mut()
                        .chain(self.sources.additional_mut())
                        .find(|old| old.server.scope() == next.server.scope())
                    {
                        next.catalog.inherit_refusals(&mut previous.catalog);
                    }
                }
                let denied = v.denied && sources.additional().all(|s| s.denied);
                self.describe.check(describe::source(Some(&v), &sources));
                self.sources = sources;
                self.viewer = Some(v);
                self.home_shelves = Some(home_shelves::HomeShelves::open(self.data.clone(), s.scope()));
                self.remember = *remember;
                self.events.push_back(json!({"event":"connected","name":s.name(),"scope":s.scope(),"provider":s.provider(),"paired":link.is_some(),"denied":denied,"warning":warning}));
                self.step = Login::Out;
                return Ok(());
            }
        };
        self.step = login;
        self.events.push_back(event);
        Ok(())
    }

    /// Looks for Cast devices off this thread, for every server at once.
    fn search(&mut self) {
        let now = self.epoch.elapsed();
        if let Some(search) = &self.search {
            let (found, refused) = match search.try_recv() {
                Err(mpsc::TryRecvError::Empty) => return,
                result => result.unwrap_or_default(),
            };
            self.search = None;
            let outcome = self.devices.finish(now, found, refused);
            if outcome.changed || outcome.asked {
                let rows: Vec<_> = self
                    .devices
                    .iter()
                    .map(|r| json!({"id":r.id,"name":r.name}))
                    .collect();
                self.events.push_back(json!({
                    "event":"receivers","receivers":rows,
                    "asked":outcome.asked,"refused":self.devices.refused,
                }));
            }
        }
        if self.devices.start(now) {
            let (tx, rx) = mpsc::channel();
            self.search = Some(rx);
            thread::spawn(move || {
                let found = cast::discover().ok();
                let nothing = found.as_ref().is_none_or(Vec::is_empty);
                let _ = tx.send((found, nothing && cast::refused()));
            });
        }
    }

    pub fn poll(&mut self) -> Option<Value> {
        if let Some(job) = &self.artwork_job && let Ok(result) = job.try_recv() {
            self.artwork_job = None;
            for v in self.viewer.iter_mut().chain(self.sources.additional_mut()) {
                v.images.unmetered = self.unmetered;
                if matches!(result, Ok(true)) && !v.denied { v.images.prefetch(); }
            }
            self.send(json!({"action":"player_settings"}));
            if let Err(e) = result { return Some(error("player_settings", &Value::Null, e)); }
        }
        if let Some(mut event) = self.events.pop_front() {
            self.present_home(&mut event);
            art::publish(&mut event);
            return Some(event);
        }
        if self.updates.poll() {
            return Some(self.updates());
        }
        if let Some(job) = &self.auth
            && let Ok(result) = job.result.try_recv()
        {
            let name = job.name.clone();
            self.auth = None;
            if let Err(e) = result.and_then(|next| self.received_login(next)) {
                if name == "restore" {
                    self.events.push_back(json!({"event":"signed_out"}));
                }
                if matches!(self.step, Login::Link(_) | Login::Quick(_)) {
                    self.step = Login::Out;
                }
                self.events.push_back(error(&name, &Value::Null, e));
            }
        }
        if self.auth.is_none() && Instant::now() >= self.next_code_poll {
            match &self.step {
                Login::Link(l) => {
                    let l = l.clone();
                    self.login("plex", move |_| {
                        Ok(l.poll()?.map(Login::Servers).unwrap_or(Login::Link(l)))
                    });
                }
                Login::Quick(q) => {
                    let q = q.clone();
                    self.login("quick", move |_| {
                        Ok(q.poll()?
                            .map(|s| Login::Connected(Box::new(s), vec![], None))
                            .unwrap_or(Login::Quick(q)))
                    });
                }
                _ => {}
            }
        }
        self.search();
        // Replacing a viewer (for example, unpairing libraries) must not drop a
        // confirmed removal. Deliver it only to the same server and viewer.
        self.removals.retain(|(scope, id), reply| {
            let result = match reply.try_recv() {
                Ok(result) => result,
                Err(mpsc::TryRecvError::Empty) => return true,
                Err(mpsc::TryRecvError::Disconnected) => return false,
            };
            if let Some(id) = self.sources.resume_id(self.viewer.as_ref(), scope, id) {
                self.events.push_back(match result {
                    Ok(()) => json!({"event":"changed","id":id,"removed_from_resume":true}),
                    Err(e) => error("remove_resume", &Value::Null, e),
                });
            }
            false
        });
        let mut event = self
            .events
            .pop_front()
            .or_else(|| {
                self.describe
                    .poll(|| describe::source(self.viewer.as_ref(), &self.sources))
            })
            .or_else(|| self.sources.poll(self.viewer.as_mut()?, &mut self.events))?;
        if let Some(viewer) = &self.viewer
            && let Some((action, route, revealed)) = &self.spoiler_visit
            && event["event"] == *action
        {
            let data = &mut event["data"];
            let unseen = |item: &Value| {
                item["kind"] == "Episode"
                    && item["watched"] != true
                    && item["resume"].as_u64().unwrap_or(0) == 0
            };
            let enabled =
                std::fs::read(self.data.join(viewer.server.scope()).join("hide-spoilers"))
                    .as_deref()
                    .ok()
                    == Some(b"yes");
            let hide = enabled && !revealed;
            if action == "details" && data["item"]["kind"] == "Episode" {
                let hidden = hide && unseen(&data["item"]);
                data["hide_spoilers"] = json!(enabled);
                data["spoilers_hidden"] = json!(hidden);
                if hidden {
                    data["summary"] = json!("");
                    data["item"]["spoilers_hidden"] = json!(true);
                }
            } else if action == "page" && matches!(route[0].as_str(), Some("episodes" | "children"))
            {
                let mut hidden = false;
                if let Some(items) = data["items"].as_array_mut() {
                    for item in items {
                        if hide && unseen(item) {
                            item["spoilers_hidden"] = json!(true);
                            hidden = true;
                        }
                    }
                }
                if hidden
                    || route[0] == "episodes"
                    || data["items"]
                        .as_array()
                        .is_some_and(|items| items.iter().any(|item| item["kind"] == "Episode"))
                {
                    data["hide_spoilers"] = json!(enabled);
                    data["spoilers_hidden"] = json!(hidden);
                }
            }
        }
        self.present_home(&mut event);
        art::publish(&mut event);
        Some(event)
    }

    fn present_home(&mut self, event: &mut Value) {
        let Some(shelves) = &mut self.home_shelves else { return };
        if event["event"] == "home" {
            if let Some(viewer) = self.viewer.as_ref().filter(|viewer| !viewer.denied)
                && let Some(row) = shelves.live_row(&viewer.home_channels)
                && let Some(rows) = event["data"]["rows"].as_array_mut()
            {
                let index = rows.iter().position(|row| row["id"] == "resume").map_or(0, |i| i + 1);
                rows.insert(index, row);
            }
            if shelves.present(&mut event["data"])
                && let Some(viewer) = &self.viewer
            {
                self.sources.decorate(viewer, event);
            }
            self.sources.sidebar_labels(self.viewer.as_ref(), &mut event["data"]);
            shelves.present_navigation(&mut event["data"], |id| {
                let (viewer, raw) = self.sources.resume_owner(self.viewer.as_ref(), id)?;
                (!viewer.denied).then(|| format!("{}/{raw}", viewer.server.scope()))
            });
        } else if event["event"] == "channels" {
            for channel in event["channels"].as_array_mut().into_iter().flatten() {
                channel["pinned"] = json!(channel["id"].as_str().is_some_and(|id| shelves.channels.iter().any(|key| key == id)));
            }
        } else if event["event"] == "error"
            && matches!(event["action"].as_str(), Some("home" | "page" | "details"))
            && (event["status"] == 403 || event["reason"] == "viewer_changed")
        {
            shelves.clear_rows();
        }
    }
}

enum Reply {
    Event(Value),
    Watchlist(String, bool),
    Queue(Start, VecDeque<String>),
    LibraryQueue(Vec<Item>, bool, bool),
    Plan(Plan, DownloadQuality),
    Channels(Vec<Channel>),
    Guide(usize, usize, GuideWindow, Vec<Programme>),
    Bookings(Vec<Booking>),
    SavedRecordings(Option<Vec<SavedRecording>>),
    Booked(usize, usize, Vec<Booking>),
    Recording(usize, RecordingOptions),
    Conflicts(u64, usize, RecordingRule, Vec<Booking>),
}

struct Viewer {
    server: Server,
    data: PathBuf,
    catalog: Catalog,
    home_orders: BTreeMap<String, HomeOrder>,
    home_views: Vec<(String, shelfskip_core::PinnedLibraryView)>,
    read_home_channels: bool,
    home_channels: Vec<Channel>,
    read: (String, Value),
    paired_search: bool,
    reading_resume: bool,
    resume_played: HashMap<String, i64>,
    items: HashMap<String, Item>,
    watchlist: Vec<Item>,
    plex_watchlist: std::collections::HashSet<String>,
    denied: bool,
    denial_marker: PathBuf,
    details: Option<Box<Details>>,
    images: art::Images,
    player: playback::Player,
    jobs: HashMap<String, mpsc::Receiver<Result<Reply>>>,
    plan: Option<Plan>,
    channels: Vec<Channel>,
    guide_windows: Option<[GuideWindow; 3]>,
    guide: Vec<Programme>,
    guide_generation: u64,
    bookings: Vec<Booking>,
    saved_recordings: Vec<SavedRecording>,
    // The booking for a guide programme, and the one overlap the viewer may replace.
    booked: Option<(usize, Booking)>,
    overlap: Option<(usize, RecordingRule, Booking)>,
}

impl Viewer {
    fn new(server: Server, video: Video, data: PathBuf, cache: PathBuf) -> Result<Self> {
        let dir = data.join(server.scope());
        let denial_marker = dir.join("catalog-denied");
        let denied = denial_marker.try_exists().unwrap_or(true);
        let path = dir.join("watchlist.json");
        let watchlist: Vec<Item> = match std::fs::read(path) {
            Ok(bytes) => {
                serde_json::from_slice(&bytes).context("Cannot read this viewer’s watchlist")?
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => vec![],
            Err(e) => return Err(e.into()),
        };
        ensure!(
            watchlist.iter().all(|v| !v.id.is_empty()
                && v.id.len() <= 512
                && v.id
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b))),
            "Invalid watchlist item"
        );
        if server.provider() == shelfskip_core::profiles::Provider::Jellyfin {
            // Ordinary catalogue requests update Jellyfin's device record,
            // but not the current dashboard session. Never block cached Home
            // or discard a saved login if the server is offline.
            let session = server.clone();
            thread::spawn(move || {
                let _ = session.report_jellyfin_capabilities();
            });
        }
        Ok(Self {
            catalog: Catalog::new(server.clone(), &cache, &data),
            home_orders: BTreeMap::new(),
            home_views: vec![],
            read_home_channels: false,
            home_channels: vec![],
            read: Default::default(),
            paired_search: false,
            reading_resume: false,
            resume_played: Default::default(),
            items: watchlist
                .iter()
                .map(|i| (i.id.clone(), i.clone()))
                .collect(),
            watchlist,
            plex_watchlist: Default::default(),
            denied,
            denial_marker,
            details: None,
            images: art::Images::new(server.clone(), cache.clone()),
            player: playback::Player::new(Session::start(server.clone(), video, &data, &cache)?),
            server,
            data,
            jobs: HashMap::new(),
            plan: None,
            channels: vec![],
            guide_windows: None,
            guide: vec![],
            guide_generation: 0,
            bookings: vec![],
            saved_recordings: vec![],
            booked: None,
            overlap: None,
        })
    }

    fn deny(&mut self) {
        // The watchlist is local data, not part of the replaceable catalogue
        // cache. Restoring a credential does not authorize showing it again.
        if !self.denial_marker.exists() && self.catalog.record_denial().is_err() {
            eprintln!("Could not persist the catalogue access change");
        }
        self.denied = true;
        self.player.session.send(Command::LeaveParty);
        self.images.libraries(&[]);
        self.images.guide(&[]);
        self.plex_watchlist.clear();
        self.jobs.remove("plex_watchlist");
        self.channels.clear();
        self.home_channels.clear();
        self.jobs.remove("channels");
        self.catalog.cancel();
        self.details = None;
        self.items.clear();
        self.images.cancel_pending();
        self.plan = None;
        self.jobs.remove("plan");
        self.cancel_play_queue();
    }

    fn job(&mut self, action: &str, task: impl FnOnce(Server) -> Result<Reply> + Send + 'static) {
        let (tx, rx) = mpsc::channel();
        self.jobs.insert(action.to_owned(), rx);
        let server = self.server.clone();
        thread::spawn(move || {
            let _ = tx.send(task(server));
        });
    }

    fn clear_guide(&mut self) {
        self.guide_generation += 1;
        self.guide.clear();
        self.images.guide(&[]);
        self.booked = None;
        self.overlap = None;
        self.jobs.remove("recording");
        self.jobs.remove("guide_booked");
    }

    fn cancel_play_queue(&mut self) {
        self.jobs.remove("play_queue");
        self.jobs.remove("play_queue:library");
    }

    fn item(&self, m: &Value) -> Result<Item> {
        self.items
            .get(field(m, "id")?)
            .cloned()
            .context("Open the title again")
    }

    fn query(&self, m: &Value) -> Result<Query> {
        let browse = match field(m, "kind")? {
            "children" => Browse::Children(Box::new(self.item(m)?)),
            "episodes" => Browse::Episodes(field(m, "id")?.into()),
            "person" => Browse::Person(field(m, "id")?.into()),
            "person_search" => Browse::Tagged(SearchKind::PersonSearch, field(m, "id")?.into()),
            "genre" => Browse::Tagged(SearchKind::Genre, field(m, "id")?.into()),
            "search" if m["groups"] == true => Browse::SearchAll(field(m, "query")?.trim().into()),
            "search" => Browse::Search(field(m, "query")?.trim().into()),
            "libraries" => Browse::Libraries,
            "favorites" => Browse::Favorites,
            "recent" => Browse::Recent,
            "resume" => Browse::Resume,
            "next_up" => Browse::NextUp,
            "collections" => Browse::Collections,
            "playlists" => Browse::Playlists,
            _ => bail!("Unknown library view"),
        };
        let mut query = Query::new(browse);
        let value = m["order"].as_str().unwrap_or_default();
        let (order, suffix) = value.split_once(':').unwrap_or((value, ""));
        query.order = match order {
            "Newest" => Order::Newest,
            "ReleaseDate" => Order::ReleaseDate,
            "Year" => Order::Year,
            "Reverse" => Order::Reverse,
            "Rating" => Order::Rating,
            "LastWatched" => Order::LastWatched,
            _ => Order::Title,
        };
        query.direction = match m["direction"].as_str().unwrap_or(suffix) {
            "ascending" => Some(shelfskip_core::Direction::Ascending),
            "descending" => Some(shelfskip_core::Direction::Descending),
            _ => None,
        };
        query.unwatched = m["unwatched"] == true;
        if let Some(filters) = m.get("filters").filter(|v| !v.is_null()) {
            query.filters =
                serde_json::from_value(filters.clone()).context("Invalid library filters")?;
        }
        query.filters.validate()?;
        ensure!(
            !query.unwatched || query.filters.status.is_none(),
            "Choose either Unwatched or a watch status"
        );
        query.offset = usize::try_from(m["offset"].as_u64().unwrap_or(0))?;
        ensure!(query.offset < usize::MAX - 100, "Invalid page");
        Ok(query)
    }

    fn search_paired(&mut self, m: &Value) -> Result<()> {
        self.catalog.read_scoped(Read::Page(self.query(m)?), true);
        self.read = ("page".into(), m["request"].clone());
        self.paired_search = true;
        self.images.cancel_pending();
        Ok(())
    }

    fn dispatch(&mut self, action: &str, m: &Value) -> Result<Option<Value>> {
        let version = m["version"].as_str().map(str::to_owned);
        let copies = Downloads::new(&self.server, &self.data);
        if self.denied
            && (action.starts_with("playlist_")
                || action == "collection_access"
                || matches!(
                    action,
                    "play"
                        | "play_extra"
                        | "play_queue"
                        | "plan"
                        | "watchlist"
                        | "plex_watchlist"
                        | "favorite"
                        | "watched"
                        | "channels"
                        | "tune"
                )
                || action == "pause_download" && m["value"] != true
                || action == "page" && m["kind"] == "watchlist")
        {
            return Err(RequestError::Http(403).into());
        }
        match action {
            "collection_access" => {
                let item = self.item(m)?;
                let request = m["request"].clone();
                self.job(action, move |s| {
                    Ok(Reply::Event(json!({
                        "event":"collection_access", "request":request, "id":item.id,
                        "editable":s.collection_editable(&item)
                    })))
                });
            }
            "playlist_choices" | "playlist_entries" | "playlist_add" | "playlist_remove"
            | "playlist_move" | "playlist_create" | "playlist_delete" => {
                let item = self.item(m)?;
                let request = m["request"].clone();
                let scope = self.server.scope();
                let write = !matches!(action, "playlist_choices" | "playlist_entries");
                ensure!(
                    !write || m["scope"] == scope,
                    "The playlist viewer changed. Open it again."
                );
                ensure!(
                    !write
                        || ![
                            "playlist_add",
                            "playlist_remove",
                            "playlist_move",
                            "playlist_create",
                            "playlist_delete"
                        ]
                        .iter()
                        .any(|k| self.jobs.contains_key(*k)),
                    "A playlist edit is still pending"
                );
                let entry = m["entry"].as_str().unwrap_or_default().to_owned();
                let neighbor = m["neighbor"].as_str().unwrap_or_default().to_owned();
                let down = m["down"] == true;
                let playlist = m["playlist"].as_str().unwrap_or_default().to_owned();
                let name = m["name"].as_str().unwrap_or_default().to_owned();
                let delete_version = m["delete_version"].as_str().map(str::to_owned);
                let collection = item.kind == Kind::Collection || m["collection"] == true;
                let event = action.to_owned();
                self.job(action, move |s| {
                    let ordered = !collection || s.provider() == shelfskip_core::profiles::Provider::Plex;
                    let group = if collection { Kind::Collection } else { Kind::Playlist };
                    let editing = item.kind == group;
                    let editor = editing && matches!(event.as_str(), "playlist_entries" | "playlist_remove" | "playlist_move");
                    let read_version = || if collection { s.collection_delete_version(&item) } else { s.playlist_delete_version(&item.id) };
                    let before = if editor { read_version().ok().flatten() } else { None };
                    let items = match event.as_str() {
                        "playlist_choices" if collection => {
                            ensure!(matches!(item.kind, Kind::Movie | Kind::Series), "Choose a movie or series");
                            json!(s.editable_collections(&item)?)
                        }
                        "playlist_choices" => {
                            ensure!(
                                matches!(item.kind, Kind::Movie | Kind::Episode | Kind::Series),
                                "Choose a video title"
                            );
                            json!(s.editable_playlists()?)
                        }
                        "playlist_add" => {
                            if collection { s.add_collection_title(&playlist, &item)? } else { s.add_playlist_title(&playlist, &item)? }
                            Value::Null
                        }
                        "playlist_entries" if collection && editing => json!(s.collection_entries(&item.id)?),
                        "playlist_entries" if item.kind == Kind::Playlist => json!(s.playlist_entries(&item.id)?),
                        "playlist_create" => {
                            if collection { s.create_collection(&name, &item)? } else { s.create_playlist(&name, &item)? }
                            Value::Null
                        }
                        "playlist_remove" if collection && editing => json!(s.remove_collection_title(&item.id, &entry)?),
                        "playlist_remove" if item.kind == Kind::Playlist => json!(s.remove_playlist_entry(&item.id, &entry)?),
                        "playlist_move" if collection && editing => json!(s.move_collection_title(&item.id, &entry, &neighbor, down)?),
                        "playlist_move" if item.kind == Kind::Playlist => json!(s.move_playlist_entry(&item.id, &entry, &neighbor, down)?),
                        "playlist_delete" if editing => {
                            let version = delete_version.as_deref().context("Reopen it before deleting")?;
                            if collection { s.delete_collection(&item, version)? } else { s.delete_playlist(&item.id, version)? }
                            Value::Null
                        }
                        _ => bail!("Choose a video playlist or collection"),
                    };
                    // Only offer deletion when the rows and the version describe the same group.
                    let delete_version = before.filter(|version| {
                        read_version().is_ok_and(|after| after.as_ref() == Some(version))
                    });
                    Ok(Reply::Event(json!({"event":event,"request":request,"scope":scope,"items":items,"collection":collection,"ordered":ordered,"delete_version":delete_version,"title":item.title})))
                });
            }
            "plex_watchlist" => {
                let item = self.item(m)?;
                let listed = m["value"].as_bool().context("Choose add or remove")?;
                ensure!(
                    self.server.provider() == shelfskip_core::profiles::Provider::Plex,
                    "Choose a Plex title"
                );
                ensure!(
                    !self.jobs.contains_key(action),
                    "Wait for Plex Watchlist to update"
                );
                let cache = self.images.cache.clone();
                let data = self.data.clone();
                self.job(action, move |server| {
                    let result = server.set_plex_account_watchlist(&item, listed);
                    if let Err(error) = &result
                        && matches!(
                            error.downcast_ref(),
                            Some(RequestError::Http(403) | RequestError::ViewerChanged)
                        )
                    {
                        let _ = server.invalidate_denied_catalog(&cache, error);
                        let _ = Catalog::new(server, &cache, &data).record_denial();
                    }
                    result.map(|()| Reply::Watchlist(item.id, listed))
                });
            }
            "watchlist" => {
                let item = self.item(m)?;
                let mut list = self.watchlist.clone();
                list.retain(|i| i.id != item.id);
                if m["value"].as_bool().context("Choose on or off")? {
                    list.insert(0, item.clone())
                }
                shelfskip_core::atomic_write(
                    &self.data.join(self.server.scope()).join("watchlist.json"),
                    &serde_json::to_vec(&list)?,
                )?;
                self.watchlist = list;
                return Ok(Some(
                    json!({"event":"changed","id":item.id,"watchlist":self.watchlist}),
                ));
            }
            "library_choices" => {
                ensure!(!self.denied, RequestError::Http(403));
                let item = self.item(m)?;
                ensure!(item.kind == Kind::Library, "Choose a library to filter");
                let request = m["request"].clone();
                let marker = self.denial_marker.clone();
                let refused = self.catalog.library_refusal(item.clone());
                self.job(action, move |s| {
                    use shelfskip_core::LibraryFilter::*;
                    let denies = |e: &anyhow::Error| {
                        matches!(
                            e.downcast_ref::<RequestError>(),
                            Some(RequestError::Http(403) | RequestError::ViewerChanged)
                        )
                    };
                    if let Err(e) = s.browse(&Query::new(Browse::Children(Box::new(item.clone()))))
                    {
                        return Ok(Reply::Event(if denies(&e) {
                            refused(e);
                            Value::Null
                        } else {
                            error("library_choices", &request, e)
                        }));
                    }
                    let facets = [
                        (Genre, "genre"),
                        (Year, "year"),
                        (Resolution, "resolution"),
                        (Collection, "collection"),
                    ];
                    let result = thread::scope(|scope| {
                        let s = &s;
                        let item = &item;
                        let tasks = facets.map(|(filter, key)| {
                            (key, scope.spawn(move || s.library_choices(item, filter)))
                        });
                        let mut choices = serde_json::Map::new();
                        let mut failure = None;
                        for (key, task) in tasks {
                            match task.join().unwrap() {
                                Ok(values) => {
                                    choices.insert(key.into(), json!(values));
                                }
                                Err(e) if denies(&e) => return Err(e),
                                Err(e) => {
                                    failure.get_or_insert(e);
                                }
                            }
                        }
                        failure.map_or(Ok(choices), Err)
                    });
                    let reply = match result {
                        Ok(choices) if !marker.try_exists().unwrap_or(true) => {
                            json!({"event":"library_choices","request":request,"choices":choices})
                        }
                        Err(e) => error("library_choices", &request, e),
                        _ => error("library_choices", &request, RequestError::Http(403).into()),
                    };
                    Ok(Reply::Event(reply))
                });
            }
            "home" | "page" | "details" => {
                let read = match action {
                    "home" => Read::Home(self.home_orders.clone(), self.read_home_channels, self.home_views.clone()),
                    "page" => Read::Page(self.query(m)?),
                    _ => Read::Details(
                        field(m, "id")?.into(),
                        m["library"]
                            .as_str()
                            .map(str::to_owned)
                            .or_else(|| self.item(m).ok()?.library),
                    ),
                };
                self.reading_resume = matches!(
                    &read,
                    Read::Page(Query {
                        browse: Browse::Resume,
                        ..
                    })
                );
                self.catalog.read(read);
                self.read = (action.to_owned(), m["request"].clone());
                self.paired_search = false;
                self.images.cancel_pending();
            }
            "art" if self.denied => {
                return Ok(Some(
                    json!({"event":"art","request":m["request"],"id":m["id"],"wide":m["wide"],"path":null}),
                ));
            }
            "art" => self.images.request(m, &self.items)?,
            "profile" | "set_profile" => {
                let library = field(m, "library")?;
                let key = self.server.library_key(library);
                let _guard = crate::session::PROFILE_WRITES.lock().unwrap();
                let mut store = Store::open(self.data.join("profiles.json"))?;
                if action == "set_profile" {
                    store.set(key.clone(), serde_json::from_value(m["profile"].clone())?)?;
                }
                return Ok(Some(
                    json!({"event":"profile","library":library,"profile":store.get(&key)}),
                ));
            }
            "watched" | "favorite" => {
                let id = field(m, "id")?.to_owned();
                let enabled = m["value"].as_bool().context("Choose on or off")?;
                let journal = Journal::new(&self.data);
                let favorite = action == "favorite";
                self.job(&format!("{action}:{id}"), move |s| {
                    if favorite {
                        s.favorite(&id, enabled)?;
                    } else {
                        journal.mark(&s, &id, enabled)?;
                    }
                    Ok(Reply::Event(json!({"event":"changed","id":id})))
                });
            }
            "play_queue" => {
                let item = self.item(m)?;
                let position = m["position"].as_u64();
                let shuffle = m["shuffle"] == true;
                if m["kind"] == "children" {
                    ensure!(item.kind == Kind::Library, "Open the library again before playing it");
                    let query = self.query(m)?;
                    let unwatched = query.unwatched;
                    let refusals = self.catalog.refusal_reporter();
                    self.job("play_queue:library", move |s| {
                        Ok(Reply::LibraryQueue(s.library_queue(query, shuffle, &refusals)?, shuffle, unwatched))
                    });
                    return Ok(None);
                }
                ensure!(item.kind != Kind::Library, "Choose a library view to play");
                self.job(action, move |s| {
                    let titles = if shuffle {
                        s.shuffle_group(&item)?
                    } else {
                        s.play_queue(&item)?
                    };
                    let mut ids = titles.into_iter().map(|entry| entry.id);
                    let mut first = Start::item(ids.next().context("No playable titles")?);
                    // A season or playlist has no version of its own. Only an
                    // explicitly selected episode can supply its copy and offset.
                    if first.id == item.id {
                        first.version = version;
                        first.position = position;
                    }
                    Ok(Reply::Queue(first, ids.collect()))
                });
            }
            "play_extra" => {
                self.player
                    .session
                    .send(Command::Extra(field(m, "id")?.into()));
            }
            "play" => {
                let mut start = Start::item(field(m, "id")?.to_owned());
                start.details = self
                    .details
                    .as_ref()
                    .filter(|d| d.item.id == start.id)
                    .cloned();
                start.version = version;
                start.position = m["position"].as_u64();
                start.find_subtitles = m["find_subtitles"] == true;
                if let Some(id) = m.get("receiver") {
                    let receiver = self
                        .player
                        .receivers
                        .iter()
                        .find(|r| id == &r.id)
                        .context("That Cast device is no longer available.")?;
                    self.player.direct = true;
                    self.player
                        .session
                        .send(Command::Cast(start, receiver.clone()));
                    return Ok(None);
                }
                let queue = if m["queue"].is_null() {
                    VecDeque::new()
                } else {
                    serde_json::from_value(m["queue"].clone())?
                };
                self.player.session.send(Command::Open(start, queue));
            }
            "stop" => {
                self.player.season_party_pending = false;
                self.player.session.send(Command::Close);
            }
            "offline" => self
                .player
                .session
                .send(Command::Offline(field(m, "key")?.into(), VecDeque::new())),
            "cancel_plan" => {
                self.jobs.remove("plan");
                self.plan = None;
            }
            "plan" => {
                self.plan = None;
                let item = self.item(m)?;
                let limit = Settings::read(&self.data).download_limit();
                let quality = if m["quality"].is_null() {
                    Settings::read(&self.data).download_quality
                } else {
                    serde_json::from_value(m["quality"].clone()).context("Choose a quality")?
                };
                self.job(action, move |_| {
                    let plan =
                        copies.plan_with_quality(&item, version.as_deref(), limit, quality)?;
                    Ok(Reply::Plan(plan, quality))
                });
            }
            "downloads"
            | "download"
            | "pause_download"
            | "remove_download"
            | "remove_ready_downloads" => {
                let transfers = &self.player.session.transfers;
                let mut removal_error = None;
                match action {
                    "download" => {
                        let count =
                            usize::try_from(m["count"].as_u64().context("Choose a quantity")?)?;
                        transfers.queue(
                            self.plan.take().context("Choose a download first")?,
                            count,
                            Settings::read(&self.data).download_limit(),
                        )?;
                    }
                    "pause_download" => transfers.pause(
                        field(m, "key")?,
                        m["value"].as_bool().context("Choose pause or resume")?,
                    )?,
                    "remove_download" => {
                        removal_error = copies.remove(field(m, "key")?, field(m, "generation")?).err();
                    }
                    "remove_ready_downloads" => {
                        let keys: Vec<(String, String)> = serde_json::from_value(m["keys"].clone())
                            .context("Choose downloads to remove")?;
                        removal_error = copies.remove_ready(&keys).err();
                    }
                    _ => {}
                }
                let scope = self.server.scope();
                let provider = self.server.provider();
                self.job("downloads",move |_| {
                    let items:Vec<_>=copies.list()?.into_iter().map(|r|json!({"key":format!("download:{scope}:{}",r.key),"generation":r.generation,"provider":provider,"state":format!("{:?}",r.state),"item":r.item,"bytes":r.bytes,"size":r.size,"quality":r.quality})).collect();
                    Ok(Reply::Event(json!({"event":"downloads","items":items})))
                });
                if let Some(error) = removal_error {
                    return Err(error);
                }
            }
            "channels" => self.job(action, |s| Ok(Reply::Channels(s.channels()?))),
            "preview" | "guide" => {
                let i = index(m)?;
                let period =
                    usize::try_from(m["window"].as_u64().context("Choose a guide window")?)?;
                let channel = self.channels.get(i).context("Choose a channel")?.clone();
                let window = *self
                    .guide_windows
                    .as_ref()
                    .and_then(|windows| windows.get(period))
                    .context("Open the guide again")?;
                if action == "guide" {
                    self.clear_guide();
                    self.job(action, move |s| {
                        Ok(Reply::Guide(
                            i,
                            period,
                            window,
                            window.programmes(&s, &channel)?,
                        ))
                    });
                    return Ok(None);
                }
                // Background guide rows must never change the selected
                // channel's record handles, or trigger a bookings lookup.
                let key = format!("preview:{period}:{i}");
                if !self.jobs.contains_key(&key) {
                    ensure!(
                        self.jobs
                            .keys()
                            .filter(|k| k.starts_with("preview:"))
                            .count()
                            < 8,
                        "Wait for the guide to load"
                    );
                    self.job(&key, move |s| {
                        let shows = window.programmes(&s, &channel);
                        Ok(Reply::Event(json!({"event":"preview","index":i,"window":period,"programmes":shows.ok().map(|rows|rows.iter().map(|p| show(window, p)).collect::<Vec<_>>())})))
                    });
                }
            }
            "tune" => {
                let channel = if let Some(id) = m["pin"].as_str() {
                    self.home_channels.iter().find(|c| c.pin_id() == id)
                } else { self.channels.get(index(m)?) }.context("Choose a channel")?;
                self.player.session.send(Command::Tune(channel.clone()));
            }
            "recording" | "record" => {
                let i = index(m)?;
                let p = self.guide.get(i).context("Select a programme")?.clone();
                if action == "recording" {
                    self.booked = None;
                    self.overlap = None;
                    self.job(action, move |s| {
                        Ok(Reply::Recording(i, s.recording_options(&p)?))
                    });
                    return Ok(None);
                }
                ensure!(
                    !self.jobs.contains_key(action),
                    "Wait for the recording request to finish"
                );
                let generation = self.guide_generation;
                let rule = if m["series"] == true {
                    RecordingRule::Series
                } else {
                    RecordingRule::Once
                };
                let overlap = self.overlap.take();
                let replace = if m["replace"] == true {
                    let (at, kind, booking) = overlap.context("Check the recording again")?;
                    ensure!(at == i && kind == rule, "Check the recording again");
                    Some(booking)
                } else {
                    None
                };
                self.job(action, move |s| {
                    Ok(match s.record(&p, rule, replace.as_ref())? {
                        RecordOutcome::Scheduled => Reply::Bookings(s.bookings()?),
                        RecordOutcome::Conflicts(rows) => {
                            Reply::Conflicts(generation, i, rule, rows)
                        }
                    })
                });
            }
            "bookings" => self.job(action, |s| Ok(Reply::Bookings(s.bookings()?))),
            "delete_recording" => {
                ensure!(
                    !self.jobs.contains_key(action),
                    "Wait for the recording to be deleted"
                );
                let id = field(m, "id")?;
                let title = field(m, "title")?;
                let key = field(m, "delete_key")?;
                let row = self
                    .saved_recordings
                    .iter()
                    .find(|r| {
                        r.id == id && r.title == title && r.delete_key.as_deref() == Some(key)
                    })
                    .context("This recording has changed")?
                    .clone();
                self.jobs.remove("saved_recordings");
                self.job(action, move |s| {
                    Ok(Reply::SavedRecordings(Some(s.delete_recording(&row)?)))
                });
            }
            "cancel_booking" => {
                let b = if let Some(programme) = m["programme"].as_u64() {
                    self.booked
                        .as_ref()
                        .filter(|(i, _)| *i as u64 == programme)
                        .map(|(_, b)| b)
                } else {
                    self.bookings.get(index(m)?)
                }
                .context("Select a recording")?
                .clone();
                self.job(action, move |s| {
                    s.cancel_booking(&b)?;
                    Ok(Reply::Bookings(s.bookings()?))
                });
            }
            _ => return self.player.dispatch(action, m),
        }
        Ok(None)
    }

    /// Which programmes on the open guide will record.
    fn marks(&self, bookings: &[Booking]) -> Vec<usize> {
        (0..self.guide.len())
            .filter(|&i| {
                bookings
                    .iter()
                    .any(|b| !b.refused && b.covers(&self.guide[i]))
            })
            .collect()
    }

    fn reply(&mut self, reply: Reply) -> Result<Value> {
        Ok(match reply {
            Reply::Event(value) => value,
            Reply::Watchlist(id, listed) => {
                if listed {
                    self.plex_watchlist.insert(id.clone());
                } else {
                    self.plex_watchlist.remove(&id);
                }
                json!({"event":"changed","id":id,"plex_watchlist":true})
            }
            Reply::Plan(plan, quality) => {
                let event = json!({"event":"plan","quality":quality,"count":plan.count(),"skipped":plan.skipped,"fits":plan.fits,"bytes":plan.bytes,"free":plan.free,"limited":plan.limited});
                self.plan = Some(plan);
                event
            }
            Reply::Queue(first, queue) => {
                let event = json!({"event":"queue","id":first.id});
                self.player.session.send(Command::Open(first, queue));
                event
            }
            Reply::LibraryQueue(items, shuffle, unwatched) => {
                let event = json!({"event":"queue","id":items.first().map(|item| &item.id)});
                self.player.session.send(Command::LibraryQueue(items, shuffle, unwatched, self.catalog.refusal_reporter()));
                event
            }
            Reply::Channels(rows) => {
                let windows = GuideWindow::upcoming()?;
                self.guide_windows = Some(windows);
                self.channels = rows;
                self.clear_guide();
                self.jobs
                    .retain(|k, _| !k.starts_with("guide") && !k.starts_with("preview:"));
                json!({"event":"channels","channels":self.channels.iter().map(|c|json!({"id":c.pin_id(),"name":c.name,"number":c.number})).collect::<Vec<_>>(),"windows":windows.map(|w| json!({"start":w.start,"end":w.end,"ticks":w.ticks().collect::<Vec<_>>()}))})
            }
            Reply::Guide(i, period, window, rows) => {
                self.guide = rows;
                self.images.guide(&self.guide);
                // The guide never waits for this. A viewer who can't record has no marks.
                self.job("guide_booked", move |s| {
                    Ok(Reply::Booked(i, period, s.bookings().unwrap_or_default()))
                });
                json!({"event":"guide","index":i,"window":period,"programmes":self.guide.iter().map(|p| show(window, p)).collect::<Vec<_>>()})
            }
            Reply::Bookings(rows) => {
                let marks = self.marks(&rows);
                self.jobs.remove("guide_booked");
                self.bookings = rows;
                if !self.jobs.contains_key("delete_recording") {
                    self.job("saved_recordings", |s| {
                        Ok(Reply::SavedRecordings(s.saved_recordings()?))
                    });
                }
                json!({"event":"bookings","items":self.bookings.iter().map(booking).collect::<Vec<_>>(),"booked":marks})
            }
            Reply::SavedRecordings(rows) => {
                let items = rows.as_ref().map(|rows| {
                    rows.iter()
                        .map(|r| json!({"id":r.id,"title":r.title,"delete_key":r.delete_key}))
                        .collect::<Vec<_>>()
                });
                self.saved_recordings = rows.unwrap_or_default();
                json!({"event":"saved_recordings","items":items})
            }
            Reply::Booked(i, period, rows) => {
                json!({"event":"guide_booked","index":i,"window":period,"booked":self.marks(&rows)})
            }
            Reply::Recording(i, options) => {
                let event = json!({"event":"recording","index":i,"once":options.can_record_once,"series":options.can_record_series,"booked":options.booking.is_some()});
                self.booked = options.booking.map(|b| (i, b));
                event
            }
            Reply::Conflicts(generation, i, rule, rows) => {
                ensure!(
                    generation == self.guide_generation,
                    "Guide changed. Choose the programme again."
                );
                let event = json!({"event":"record_conflict","index":i,"series":rule==RecordingRule::Series,"replaceable":rows.len()==1,"items":rows.iter().map(booking).collect::<Vec<_>>()});
                self.overlap = match <[Booking; 1]>::try_from(rows) {
                    Ok([one]) => Some((i, rule, one)),
                    Err(_) => None,
                };
                event
            }
        })
    }

    fn poll(&mut self) -> Option<Value> {
        let response = loop {
            let response = self.catalog.poll();
            // A superseded recovery probe should not interrupt navigation if
            // the viewer is already denied and the probe saved its refusal.
            if self.denied
                && matches!(
                    response,
                    Some(Response::Revoked {
                        persisted: true,
                        ..
                    })
                )
            {
                continue;
            }
            break response;
        };
        let response = match response {
            // Settle the paired read even if a newer refusal superseded this
            // result after it was queued. The healthy half can then finish.
            Some(Response::Fresh(Ok(_))) if self.denial_marker.try_exists().unwrap_or(true) => {
                Some(Response::Fresh(Err(RequestError::Http(403).into())))
            }
            response => response,
        };
        // A disconnected receiver can still revoke this viewer. Check before
        // displaying content, including a success queued before that refusal.
        if !self.denied
            && matches!(response, None | Some(Response::Cached(_)))
            && self.denial_marker.try_exists().unwrap_or(true)
        {
            self.deny();
            let mut event = error("page", &Value::Null, RequestError::Http(403).into());
            event["revocation"] = json!(true);
            return Some(event);
        }
        if let Some(response) = response {
            let cached = matches!(response, Response::Cached(_));
            let content = match response {
                Response::Cached(_) if self.denied => return None,
                Response::Cached(c) => c,
                Response::Revoked { error: e, .. } => {
                    self.deny();
                    let mut event = error("page", &Value::Null, e);
                    event["revocation"] = json!(true);
                    return Some(event);
                }
                Response::Fresh(Ok(c)) => {
                    self.denied = false;
                    c
                }
                Response::Fresh(Err(e)) => {
                    let denied = matches!(
                        e.downcast_ref::<RequestError>(),
                        Some(RequestError::Http(403) | RequestError::ViewerChanged)
                    );
                    if denied {
                        self.deny();
                    }
                    let mut event = error(&self.read.0, &self.read.1, e);
                    if denied {
                        event["revocation"] = json!(true);
                    }
                    return Some(event);
                }
            };
            if self.server.provider() == Provider::Jellyfin {
                let resume = match &content {
                    Content::Home(home) => home.resume.as_slice(),
                    Content::Page(page) if self.reading_resume => page.items.as_slice(),
                    _ => &[],
                };
                // Opening older cached Details must not lower the timestamp the
                // viewer already saw in Continue Watching.
                for item in resume {
                    if let Some(at) = item.last_played {
                        let seen = self.resume_played.entry(item.id.clone()).or_insert(at);
                        *seen = (*seen).max(at);
                    }
                }
            }
            let mut remember = |item: &Item| {
                let mut entry = item.clone();
                if !self.paired_search
                    && entry.library.is_none()
                    && let Some(prev) = self.items.get(&item.id)
                    && prev.kind == item.kind
                {
                    entry.library.clone_from(&prev.library);
                }
                self.items.insert(item.id.clone(), entry);
                if let Some(saved) = self.watchlist.iter_mut().find(|i| i.id == item.id) {
                    *saved = item.clone()
                }
            };
            let data = match content {
                Content::Home(mut h) => {
                    if !cached {
                        self.images.libraries(&h.libraries);
                        self.home_channels = std::mem::take(&mut h.channels);
                    }
                    h.libraries
                        .iter()
                        .chain(&h.resume)
                        .chain(&h.recent)
                        .chain(&h.next_up)
                        .chain(h.rows.iter().flat_map(|row| &row.items))
                        .for_each(remember);
                    if self.server.provider() == Provider::Jellyfin {
                        let _ = HiddenResume::kept(&self.data, &self.server.scope(), &mut h.resume);
                        for row in h.rows.iter_mut().filter(|row| row.id == "resume") {
                            row.items.clone_from(&h.resume);
                        }
                    }
                    let mut data = json!(h);
                    let scope = self.server.scope();
                    let jellyfin = self.server.provider() == shelfskip_core::profiles::Provider::Jellyfin;
                    for row in data["rows"].as_array_mut().into_iter().flatten() {
                        if let Some(id) = row["id"].as_str() {
                            let library_sort = jellyfin && id.starts_with("library:");
                            row["layout_id"] = if matches!(id, "resume" | "next_up") || id.starts_with("view.") {
                                json!(id)
                            } else {
                                json!(format!("{scope}:{id}"))
                            };
                            row["library_sort"] = json!(library_sort);
                        }
                    }
                    data["watchlist"] = json!(self.watchlist);
                    data
                }
                Content::Page(mut p) => {
                    p.items
                        .iter()
                        .chain(&p.search_libraries)
                        .for_each(&mut remember);
                    p.groups
                        .iter()
                        .filter_map(|group| group.item.as_ref())
                        .for_each(remember);
                    if self.server.provider() == Provider::Jellyfin && self.reading_resume {
                        let _ = HiddenResume::kept(&self.data, &self.server.scope(), &mut p.items);
                    }
                    json!(p)
                }
                Content::Details(mut d) => {
                    remember(&d.item);
                    d.versions.sort_by_key(crate::session::quality);
                    let mut data = json!(d);
                    for person in data["cast"].as_array_mut().unwrap() {
                        if person["director"] == true {
                            person["role"] = json!("Director");
                        } else if person["role"].is_null() {
                            person["role"] = json!("");
                        }
                        if let Some(key) = person["portrait"].as_str() {
                            person["portrait"] = json!(format!("portrait:{key}"));
                        }
                    }
                    data["watchlisted"] = json!(self.watchlist.iter().any(|i| i.id == d.item.id));
                    for (v, copy) in data["versions"]
                        .as_array_mut()
                        .unwrap()
                        .iter_mut()
                        .zip(&d.versions)
                    {
                        v["provider"] = json!(self.server.provider());
                        v["playable"] = json!(copy.duration > 0);
                        v["format_resolution"] = json!(copy.format_resolution());
                        v["format_badges"] = json!(copy.format_badges());
                    }
                    // A disk snapshot or an early metadata response is for
                    // display only, including while choosing a SyncPlay queue.
                    self.details = (!cached).then_some(d);
                    data
                }
            };
            return Some(
                json!({"event":self.read.0,"request":self.read.1,"cached":cached,"data":data}),
            );
        }
        if let Some((key, result)) = self
            .jobs
            .iter()
            .find_map(|(key, rx)| rx.try_recv().ok().map(|r| (key.clone(), r)))
        {
            self.jobs.remove(&key);
            if matches!(key.as_str(), "library_choices" | "play_queue:library")
                && (self.denied || self.denial_marker.try_exists().unwrap_or(true))
            {
                return None;
            }
            return Some(result.and_then(|r| self.reply(r)).unwrap_or_else(|e| {
                error(key.split(':').next().unwrap_or_default(), &Value::Null, e)
            }));
        }
        if let Some(event) = self.player.poll() {
            if event["event"] == "ready"
                && event["chapters"].as_array().is_some_and(|chapters| {
                    chapters.iter().any(|chapter| chapter["image"].is_string())
                })
                && let Ok(item) = serde_json::from_value::<Item>(event["item"].clone())
            {
                self.items.entry(item.id.clone()).or_insert(item);
            }
            return Some(event);
        }
        self.images.poll()
    }
}

fn show(window: GuideWindow, p: &Programme) -> Value {
    let (offset, duration) = window.span(p);
    let art = p.artwork().as_ref().map(art::guide_id);
    json!({"title":p.title,"start":p.start,"end":p.end,"offset":offset,"duration":duration,"art":art})
}

fn booking(b: &Booking) -> Value {
    json!({"title":b.title,"start":b.start,"end":b.end,"series":b.rule==RecordingRule::Series,"refused":b.refused})
}
