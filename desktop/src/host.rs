//! One host per native window. A new viewer gets a new mailbox, so results
//! in flight can never be delivered to the next person using this window.
mod art;
mod libraries;
mod playback;

use crate::{
    session::{Command, Session, Start, Video},
    vault::Vault,
};
use anyhow::{Context, Result, bail, ensure};
use serde_json::{Value, json};
use shelfskip_core::{
    Booking, Browse, Catalog, Channel, Content, Details, Device, Downloads, HomeUser, Item,
    Journal, Order, Plan, PlexLink, PlexServer, Programme, Query, QuickConnect, Read, RequestError,
    Response, Server, cast, profiles::Store,
};
use std::{
    collections::{HashMap, VecDeque},
    path::PathBuf,
    sync::mpsc,
    thread,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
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

enum Login {
    Out,
    Denied(String, anyhow::Error),
    Link(PlexLink),
    Quick(QuickConnect),
    Servers(Vec<PlexServer>),
    Users(Vec<HomeUser>),
    Connected(Box<Server>),
    Sources(Box<Server>, Vec<Item>, Vec<Item>),
    Restored(
        Box<Server>,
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
    video: Video,
    device: Device,
    viewer: Option<Viewer>,
    sources: libraries::Sources,
    pairing: bool,
    auth: Option<AuthJob>,
    remember: bool,
    step: Login,
    next_code_poll: Instant,
    events: VecDeque<Value>,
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
            data,
            cache,
            device,
            video: Video {
                window,
                ..Default::default()
            },
            viewer: None,
            sources: Default::default(),
            pairing: false,
            auth: None,
            remember: true,
            step: Login::Out,
            next_code_poll: Instant::now(),
            events: VecDeque::new(),
        };
        host.send(json!({"action":"restore"}));
        Ok(host)
    }

    pub fn session(&mut self) -> Option<&mut Session> {
        let v = self.viewer.as_mut()?;
        Some(&mut self.sources.active(v).player.session)
    }

    pub fn send(&mut self, message: Value) {
        let action = message["action"].as_str().unwrap_or_default();
        if let Err(e) = self.dispatch(action, &message) {
            self.events.push_back(error(action, &message["request"], e));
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
        let server = || {
            self.viewer
                .as_ref()
                .map(|v| v.server.clone())
                .context("Connect a server first")
        };
        match action {
            "restore" => self.login(action, |d| {
                Ok(match Vault::open(&d)?.read(&d)? {
                    Some(s) => {
                        let link=libraries::Link::read(&d,&s);
                        let warning=link.as_ref().err().map(|_|"Couldn’t restore the second server. Connect it again in Preferences.".into());
                        Login::Restored(Box::new(s),true,warning,link.ok().flatten())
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
                            )))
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
                let s = servers.get(index(m)?).context("Select a server")?.clone();
                self.login(action, move |_| {
                    Ok(Login::Connected(Box::new(s.connect()?)))
                });
            }
            "cancel_auth" => {
                self.pairing=false;
                self.auth = None;
                self.step = Login::Out;
            }
            "sources"=>{
                let other=self.sources.server()?.clone();let primary=server()?;
                let cache = self.cache.clone();
                self.login(action,move |_|libraries::choices(primary,Box::new(other), &cache));
            }
            "set_pairs"|"unpair"=>{
                let primary=server()?;
                let link=if action=="unpair"{None}else{
                    let Login::Sources(second,left,right)=&self.step else{bail!("Choose libraries first")};
                    Some(Box::new(libraries::Link::new(*second.clone(),left,right,&m["pairs"])?))
                };
                let remember=self.remember;
                self.login(action,move|d|{
                    if remember{libraries::Link::write(&d,&primary,link.as_deref())?;}
                    Ok(Login::Restored(Box::new(primary),remember,None,link))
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
            "output" => {
                self.video.output = serde_json::from_value(m["output"].clone())?;
                self.video.passthrough = m["passthrough"] == true;
                for v in self.viewer.iter().chain(&self.sources.other) {
                    v.player
                        .session
                        .send(Command::Output(self.video.output, self.video.passthrough));
                }
            }
            _ => {
                let viewer=self.viewer.as_mut().context("Connect a server first")?;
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
                self.sources = Default::default();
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
                    .chain(&mut self.sources.other)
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
                json!({"event":"servers","names":rows.iter().map(PlexServer::name).collect::<Vec<_>>()})
            }
            Login::Users(rows) => {
                json!({"event":"users","users":rows.iter().map(|u|json!({"title":u.title,"protected":u.protected})).collect::<Vec<_>>()})
            }
            Login::Sources(other, primary, secondary) => {
                json!({"event":"sources","provider":other.provider(),"name":other.name(),"primary":primary,"secondary":secondary,"pairs":self.sources.rules})
            }
            Login::Connected(_) => {
                let Login::Connected(s) = login else {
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
                self.login("connect",move |d| {
                    if remember && let Err(e)=Vault::open(&d).and_then(|v|v.save(&s)) {
                        if switching {return Err(e)}
                        return Ok(Login::Restored(s,false,Some("Signed in for this session. Unlock the keyring to remember this account.".into()),None))
                    }
                    if remember&&switching{libraries::Link::forget(&d)?}
                    Ok(Login::Restored(s,remember,None,None))
                });
                return Ok(());
            }
            Login::Restored(s, remember, warning, link) => {
                let v = Viewer::new(
                    *s.clone(),
                    self.video,
                    self.data.clone(),
                    self.cache.clone(),
                )?;
                self.sources =
                    libraries::Sources::open(link.as_deref(), self.video, &self.data, &self.cache)?;
                let denied = v.denied && self.sources.other.as_ref().is_none_or(|s| s.denied);
                self.viewer = Some(v);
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

    pub fn poll(&mut self) -> Option<Value> {
        if let Some(mut event) = self.events.pop_front() {
            art::publish(&mut event);
            return Some(event);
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
                            .map(|s| Login::Connected(Box::new(s)))
                            .unwrap_or(Login::Quick(q)))
                    });
                }
                _ => {}
            }
        }
        let mut event = self
            .events
            .pop_front()
            .or_else(|| self.sources.poll(self.viewer.as_mut()?, &mut self.events))?;
        art::publish(&mut event);
        Some(event)
    }
}

enum Reply {
    Event(Value),
    Queue(Start, VecDeque<String>),
    Plan(Plan),
    Channels(Vec<Channel>),
    Guide(usize, Vec<Programme>),
    Bookings(Vec<Booking>),
    Receivers(Vec<cast::Receiver>),
}

struct Viewer {
    server: Server,
    data: PathBuf,
    catalog: Catalog,
    read: (String, Value),
    items: HashMap<String, Item>,
    watchlist: Vec<Item>,
    denied: bool,
    details: Option<Box<Details>>,
    images: art::Images,
    player: playback::Player,
    jobs: HashMap<String, mpsc::Receiver<Result<Reply>>>,
    plan: Option<Plan>,
    channels: Vec<Channel>,
    guide: Vec<Programme>,
    bookings: Vec<Booking>,
}

impl Viewer {
    fn new(server: Server, video: Video, data: PathBuf, cache: PathBuf) -> Result<Self> {
        let dir = data.join(server.scope());
        let denied = dir.join("catalog-denied").try_exists().unwrap_or(true);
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
            read: Default::default(),
            items: watchlist
                .iter()
                .map(|i| (i.id.clone(), i.clone()))
                .collect(),
            watchlist,
            denied,
            details: None,
            images: art::Images::new(server.clone(), cache.clone()),
            player: playback::Player::new(Session::start(server.clone(), video, &data, &cache)?),
            server,
            data,
            jobs: HashMap::new(),
            plan: None,
            channels: vec![],
            guide: vec![],
            bookings: vec![],
        })
    }

    fn deny(&mut self) {
        // The watchlist is local data, not part of the replaceable catalogue
        // cache. Restoring a credential does not authorize showing it again.
        let marker = self.data.join(self.server.scope()).join("catalog-denied");
        if shelfskip_core::atomic_write(&marker, b"").is_err() {
            eprintln!("Could not persist the catalogue access change");
        }
        self.denied = true;
        self.catalog = Catalog::new(self.server.clone(), &self.images.cache, &self.data);
        self.details = None;
        self.images.cancel_pending();
        self.plan = None;
        self.jobs.remove("plan");
        self.jobs.remove("play_queue");
    }

    fn job(&mut self, action: &str, task: impl FnOnce(Server) -> Result<Reply> + Send + 'static) {
        let (tx, rx) = mpsc::channel();
        self.jobs.insert(action.to_owned(), rx);
        let server = self.server.clone();
        thread::spawn(move || {
            let _ = tx.send(task(server));
        });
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
        query.order = match m["order"].as_str() {
            Some("Newest") => Order::Newest,
            Some("ReleaseDate") => Order::ReleaseDate,
            Some("Year") => Order::Year,
            Some("Reverse") => Order::Reverse,
            _ => Order::Title,
        };
        query.unwatched = m["unwatched"] == true;
        query.offset = usize::try_from(m["offset"].as_u64().unwrap_or(0))?;
        ensure!(query.offset < usize::MAX - 100, "Invalid page");
        Ok(query)
    }

    fn dispatch(&mut self, action: &str, m: &Value) -> Result<Option<Value>> {
        let version = m["version"].as_str().map(str::to_owned);
        let copies = Downloads::new(&self.server, &self.data);
        if self.denied
            && (matches!(
                action,
                "play" | "play_queue" | "plan" | "watchlist" | "favorite" | "watched"
            ) || action == "page" && m["kind"] == "watchlist")
        {
            return Err(RequestError::Http(403).into());
        }
        match action {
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
            "page" if m["kind"] == "watchlist" => {
                self.catalog = Catalog::new(self.server.clone(), &self.images.cache, &self.data);
                return Ok(Some(
                    json!({"event":"page","request":m["request"],"cached":false,"data":{"items":self.watchlist,"next":null}}),
                ));
            }
            "home" | "page" | "details" => {
                let read = match action {
                    "home" => Read::Home,
                    "page" => Read::Page(self.query(m)?),
                    _ => Read::Details(
                        field(m, "id")?.into(),
                        m["library"]
                            .as_str()
                            .map(str::to_owned)
                            .or_else(|| self.item(m).ok()?.library),
                    ),
                };
                self.catalog.read(read);
                self.read = (action.to_owned(), m["request"].clone());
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
                self.job(action, move |s| {
                    let mut ids = s.play_queue(&item)?.into_iter().map(|entry| entry.id);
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
            "play" => {
                self.jobs.remove("play_queue");
                let mut start = Start::item(field(m, "id")?.to_owned());
                start.details = self
                    .details
                    .as_ref()
                    .filter(|d| d.item.id == start.id)
                    .cloned();
                start.version = version;
                start.position = m["position"].as_u64();
                let queue = if m["queue"].is_null() {
                    VecDeque::new()
                } else {
                    serde_json::from_value(m["queue"].clone())?
                };
                self.player.session.send(Command::Open(start, queue));
            }
            "stop" => {
                self.jobs.remove("play_queue");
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
                self.job(action, move |_| {
                    Ok(Reply::Plan(copies.plan(&item, version.as_deref(), None)?))
                });
            }
            "downloads" | "download" | "pause_download" | "remove_download" => {
                let transfers = &self.player.session.transfers;
                match action {
                    "download" => {
                        let count =
                            usize::try_from(m["count"].as_u64().context("Choose a quantity")?)?;
                        transfers.queue(
                            self.plan.take().context("Choose a download first")?,
                            count,
                            None,
                        )?;
                    }
                    "pause_download" => transfers.pause(
                        field(m, "key")?,
                        m["value"].as_bool().context("Choose pause or resume")?,
                    )?,
                    "remove_download" => copies.remove(field(m, "key")?)?,
                    _ => {}
                }
                self.job("downloads",move |_| {
                    let items:Vec<_>=copies.list()?.into_iter().map(|r|json!({"key":r.key,"state":format!("{:?}",r.state),"item":r.item,"bytes":r.bytes,"size":r.size})).collect();
                    Ok(Reply::Event(json!({"event":"downloads","items":items})))
                });
            }
            "channels" => self.job(action, |s| Ok(Reply::Channels(s.channels()?))),
            "preview" => {
                let i = index(m)?;
                let channel = self.channels.get(i).context("Choose a channel")?.clone();
                // Background guide rows must never change the selected
                // channel's record handles, or trigger a bookings lookup.
                let key = format!("preview:{i}");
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
                        let now = SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs() as i64;
                        let shows = s.programmes(&channel, now, now + 21600);
                        Ok(Reply::Event(json!({"event":"preview","index":i,"programmes":shows.ok().map(|rows|rows.iter().map(show).collect::<Vec<_>>())})))
                    });
                }
            }
            "guide" => {
                let i = index(m)?;
                let channel = self.channels.get(i).context("Choose a channel")?.clone();
                self.guide.clear();
                self.job(action, move |s| {
                    let now = SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs() as i64;
                    Ok(Reply::Guide(i, s.programmes(&channel, now, now + 21600)?))
                });
            }
            "tune" => self.player.session.send(Command::Tune(
                self.channels
                    .get(index(m)?)
                    .context("Choose a channel")?
                    .clone(),
            )),
            "record" => {
                let p = self
                    .guide
                    .get(index(m)?)
                    .context("Select a programme")?
                    .clone();
                self.job(action, move |s| {
                    s.record(&p)?;
                    Ok(Reply::Bookings(s.bookings()?))
                });
            }
            "bookings" => self.job(action, |s| Ok(Reply::Bookings(s.bookings()?))),
            "cancel_booking" => {
                let b = self
                    .bookings
                    .get(index(m)?)
                    .context("Select a recording")?
                    .clone();
                self.job(action, move |s| {
                    s.cancel_booking(&b)?;
                    Ok(Reply::Bookings(s.bookings()?))
                });
            }
            "receivers" => self.job(action, |_| Ok(Reply::Receivers(cast::discover()?))),
            _ => return self.player.dispatch(action, m),
        }
        Ok(None)
    }

    fn reply(&mut self, reply: Reply) -> Result<Value> {
        Ok(match reply {
            Reply::Event(value) => value,
            Reply::Plan(plan) => {
                let event = json!({"event":"plan","count":plan.count(),"skipped":plan.skipped,"fits":plan.fits,"bytes":plan.bytes,"free":plan.free});
                self.plan = Some(plan);
                event
            }
            Reply::Queue(first, queue) => {
                let event = json!({"event":"queue","id":first.id});
                self.player.session.send(Command::Open(first, queue));
                event
            }
            Reply::Channels(rows) => {
                self.channels = rows;
                self.guide.clear();
                self.jobs
                    .retain(|k, _| k != "guide" && !k.starts_with("preview:"));
                json!({"event":"channels","channels":self.channels.iter().map(|c|json!({"name":c.name,"number":c.number})).collect::<Vec<_>>()})
            }
            Reply::Guide(i, rows) => {
                self.guide = rows;
                json!({"event":"guide","index":i,"programmes":self.guide.iter().map(show).collect::<Vec<_>>()})
            }
            Reply::Bookings(rows) => {
                self.bookings = rows;
                json!({"event":"bookings","items":self.bookings.iter().map(|b|show(&b.programme)).collect::<Vec<_>>()})
            }
            Reply::Receivers(rows) => {
                self.player.receivers = rows;
                json!({"event":"receivers","receivers":self.player.receivers.iter().map(|r|json!({"id":r.id,"name":r.name})).collect::<Vec<_>>()})
            }
        })
    }

    fn poll(&mut self) -> Option<Value> {
        if let Some(response) = self.catalog.poll() {
            let cached = matches!(response, Response::Cached(_));
            let content = match response {
                Response::Cached(_) if self.denied => return None,
                Response::Cached(c) => c,
                Response::Fresh(Ok(c)) => {
                    if self.denied {
                        let marker = self.data.join(self.server.scope()).join("catalog-denied");
                        let _ = std::fs::remove_file(marker);
                        self.denied = false;
                    }
                    c
                }
                Response::Fresh(Err(e)) => {
                    if matches!(
                        e.downcast_ref::<RequestError>(),
                        Some(RequestError::Http(403) | RequestError::ViewerChanged)
                    ) {
                        self.deny();
                    }
                    return Some(error(&self.read.0, &self.read.1, e));
                }
            };
            let mut remember = |item: &Item| {
                let mut entry = item.clone();
                if entry.library.is_none()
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
                Content::Home(h) => {
                    h.libraries
                        .iter()
                        .chain(&h.resume)
                        .chain(&h.recent)
                        .chain(&h.next_up)
                        .for_each(remember);
                    let mut data = json!(h);
                    data["watchlist"] = json!(self.watchlist);
                    data
                }
                Content::Page(p) => {
                    p.items.iter().for_each(remember);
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
                    for v in data["versions"].as_array_mut().unwrap() {
                        v["provider"] = json!(self.server.provider());
                        v["playable"] = json!(v["duration"].as_u64().is_some_and(|d| d > 0))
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
            return Some(result.and_then(|r| self.reply(r)).unwrap_or_else(|e| {
                error(key.split(':').next().unwrap_or_default(), &Value::Null, e)
            }));
        }
        self.player.poll().or_else(|| self.images.poll())
    }
}

fn show(p: &Programme) -> Value {
    json!({"title":p.title,"start":p.start,"end":p.end})
}
