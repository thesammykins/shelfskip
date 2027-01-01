//! Replacing a read drops late results, except access refusals from that viewer.
use crate::{
    Browse, Details, Home, HomeOrder, Item, Journal, Kind, Page, Query, RequestError, Server,
    artwork::retry_artwork, atomic_write, profiles::Provider,
};
use anyhow::Result;
use ring::digest::{SHA256, digest};
use serde::{Deserialize, Serialize};
use std::{
    collections::{BTreeMap, HashMap},
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
    sync::{
        Arc, LazyLock, Mutex, Weak,
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc::{self, Receiver, Sender},
    },
    time::{Duration, Instant},
};
use uuid::Uuid;

pub(crate) fn hash(value: &str) -> String {
    digest(&SHA256, value.as_bytes())
        .as_ref()
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

fn home_snapshot(name: &str) -> bool {
    name == "home.json" || name.strip_prefix("home-").and_then(|key| key.strip_suffix(".json"))
        .is_some_and(|key| key.len() == 64 && key.bytes().all(|b| b.is_ascii_hexdigit()))
}

#[derive(Clone, Debug)]
pub enum Read {
    Home(BTreeMap<String, HomeOrder>, bool, Vec<(String, crate::PinnedLibraryView)>),
    Page(Query),
    Details(String, Option<String>),
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub enum Content {
    Home(Home),
    Page(Page),
    Details(Box<Details>),
}

pub enum Response {
    /// Display-only snapshot, from disk or from memory while optional metadata is in flight.
    /// It has no live playback grant. Only a completed read replaces the disk snapshot.
    Cached(Content),
    Fresh(Result<Content>),
    Revoked {
        error: anyhow::Error,
        persisted: bool,
    },
}

struct Refusal {
    ticket: Option<u64>,
    error: anyhow::Error,
    persisted: bool,
}

#[derive(Clone)]
pub struct RefusalReporter {
    server: Server,
    cache: PathBuf,
    marker: PathBuf,
    replies: Sender<Refusal>,
}

impl RefusalReporter {
    pub fn report(&self, query: Option<(&Query, bool)>, error: &anyhow::Error) {
        let error = match error.downcast_ref::<RequestError>() {
            Some(RequestError::Http(403)) => RequestError::Http(403),
            Some(RequestError::ViewerChanged) => RequestError::ViewerChanged,
            _ => return,
        };
        let error = error.into();
        let _ = self.server.invalidate_denied_catalog(&self.cache, &error);
        let check = query.and_then(|(query, random)| {
            let mut check = LibraryCheck::from_query(query)?;
            check.random = random;
            Some(check)
        });
        let persisted = record_denial(&self.marker, check, false).is_ok();
        let _ = self.replies.send(Refusal {
            ticket: None,
            error,
            persisted,
        });
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub(crate) struct LibraryCheck {
    item: Box<Item>,
    offset: usize,
    order: crate::Order,
    #[serde(default)]
    direction: Option<crate::Direction>,
    unwatched: bool,
    #[serde(default)]
    filters: crate::LibraryFilters,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    random: bool,
}

impl LibraryCheck {
    pub(crate) fn from_query(q: &Query) -> Option<Self> {
        match &q.browse {
            Browse::Children(item) if item.kind == Kind::Library => Some(Self {
                item: item.clone(),
                offset: q.offset,
                order: q.order,
                direction: q.direction,
                unwatched: q.unwatched,
                filters: q.filters.clone(),
                random: false,
            }),
            _ => None,
        }
    }

    fn same_read(&self, other: &Self) -> bool {
        self.item.id == other.item.id
            && self.offset == other.offset
            && self.order == other.order
            && self.direction == other.direction
            && self.unwatched == other.unwatched
            && self.filters == other.filters
            && self.random == other.random
    }

    fn query(&self) -> Result<Query> {
        anyhow::ensure!(
            self.item.kind == Kind::Library && self.offset < usize::MAX - 100,
            "Invalid saved library access check"
        );
        Ok(Query {
            browse: Browse::Children(self.item.clone()),
            offset: self.offset,
            order: self.order,
            direction: self.direction,
            unwatched: self.unwatched,
            filters: self.filters.clone(),
        })
    }
}

#[derive(Debug)]
pub(crate) struct HomeDeniedLibraries(pub(crate) Vec<LibraryCheck>);

impl std::fmt::Display for HomeDeniedLibraries {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Home library access refused")
    }
}

impl std::error::Error for HomeDeniedLibraries {}

fn require_home_confirmation() -> bool {
    true
}

#[derive(Serialize, Deserialize)]
struct Denial {
    revision: String,
    libraries: Vec<LibraryCheck>,
    // Older markers did not record which Home row refused access.
    #[serde(default = "require_home_confirmation")]
    home: bool,
}

impl Denial {
    fn decode(bytes: &[u8]) -> Result<Self> {
        if bytes.is_empty() {
            return Ok(Self {
                revision: String::new(),
                libraries: vec![],
                home: true,
            });
        }
        Ok(serde_json::from_slice(bytes)?)
    }
}

static DENIAL_WRITE: Mutex<()> = Mutex::new(());

fn record_denial(
    path: &Path,
    checks: impl IntoIterator<Item = LibraryCheck>,
    home: bool,
) -> Result<()> {
    let _write = DENIAL_WRITE.lock().unwrap();
    let mut denial = match fs::read(path) {
        Ok(bytes) => Denial::decode(&bytes)?,
        Err(error) if error.kind() == ErrorKind::NotFound => Denial {
            revision: String::new(),
            libraries: vec![],
            home,
        },
        Err(error) => return Err(error.into()),
    };
    denial.revision = Uuid::new_v4().to_string();
    denial.home |= home;
    for check in checks {
        if !denial.libraries.iter().any(|prior| prior.same_read(&check)) {
            denial.libraries.push(check);
        }
    }
    atomic_write(path, &serde_json::to_vec(&denial)?)
}

pub(crate) fn denied(error: &anyhow::Error) -> bool {
    matches!(
        error.downcast_ref(),
        Some(RequestError::Http(403) | RequestError::ViewerChanged)
    )
}

fn optional_extras(result: Option<Result<Vec<crate::Extra>>>) -> Result<Vec<crate::Extra>> {
    match result {
        Some(Err(error)) if denied(&error) => Err(error),
        Some(Ok(extras)) => Ok(extras),
        _ => Ok(vec![]),
    }
}

// Keep existing offline snapshots until the first denial. A read can populate only
// the directory it started in, even when another process revokes access mid-write.
fn snapshots(scope: &Path) -> Result<PathBuf> {
    match fs::read(scope.join("catalog-id")) {
        Ok(bytes) => Ok(scope.join(format!("catalog-{}", Uuid::from_slice(&bytes)?))),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(scope.to_owned()),
        Err(e) => Err(e.into()),
    }
}

// Keep the pre-direction filename for default sorts, including offline upgrades.
fn page_snapshot(q: &Query) -> String {
    let key = if q.direction.is_none() && q.filters.is_empty() {
        format!(
            "Query {{ browse: {:?}, offset: {:?}, order: {:?}, unwatched: {:?} }}",
            q.browse, q.offset, q.order, q.unwatched
        )
    } else {
        format!("{q:?}")
    };
    format!("page-{}.json", hash(&key))
}

impl Server {
    /// For recovery workers receiving a denial outside Catalog::read, e.g. Plex
    /// reporting a changed viewer. Pass the same cache root as Catalog::new.
    pub fn invalidate_denied_catalog(&self, cache: &Path, error: &anyhow::Error) -> Result<()> {
        if !denied(error) {
            return Ok(());
        }
        self.first_libraries.lock().unwrap().take();
        self.show_logos.lock().unwrap().clear();
        self.library_lookups.clear();
        let scope = cache.join(self.scope());
        let old = snapshots(&scope);
        let rotated = atomic_write(&scope.join("catalog-id"), Uuid::new_v4().as_bytes());
        // Also try to remove the old files if the disk was too full for a new ID.
        let Ok(dir) = old else { return rotated };
        if dir != scope {
            let _ = fs::remove_dir_all(dir);
        } else if let Ok(entries) = fs::read_dir(dir) {
            // The original folder shares space with artwork and other host data.
            for entry in entries.flatten() {
                let name = entry.file_name();
                let name = name.to_string_lossy();
                let key = name
                    .strip_prefix("page-")
                    .or_else(|| name.strip_prefix("details-"));
                if home_snapshot(&name)
                    || key
                        .and_then(|s| s.strip_suffix(".json"))
                        .is_some_and(|s| s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit()))
                {
                    let _ = fs::remove_file(entry.path());
                }
            }
        }
        rotated
    }
}

pub struct Catalog {
    server: Server,
    cache: PathBuf,
    data: PathBuf,
    generation: Arc<AtomicU64>,
    stop_retries: Arc<AtomicBool>,
    resume_revision: Arc<AtomicU64>,
    rx: Receiver<Response>,
    refusals: (Sender<Refusal>, Receiver<Refusal>),
}

// Keep a cancelled read from recreating a snapshot after removal.
static SNAPSHOT_WRITE: std::sync::Mutex<()> = std::sync::Mutex::new(());
// A pending removal can outlive its catalogue, even if the same viewer reconnects.
static RESUME_REVISIONS: LazyLock<Mutex<HashMap<PathBuf, Weak<AtomicU64>>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

impl Catalog {
    pub fn new(server: Server, cache: &Path, data: &Path) -> Self {
        let scope = cache.join(server.scope());
        let mut revisions = RESUME_REVISIONS.lock().unwrap();
        revisions.retain(|_, revision| revision.strong_count() != 0);
        let resume_revision = revisions
            .get(&scope)
            .and_then(Weak::upgrade)
            .unwrap_or_else(|| {
                let revision = Arc::new(AtomicU64::new(0));
                revisions.insert(scope, Arc::downgrade(&revision));
                revision
            });
        Self {
            cache: cache.to_owned(),
            data: data.to_owned(),
            server,
            generation: Arc::default(),
            stop_retries: Arc::default(),
            resume_revision,
            rx: mpsc::channel().1,
            refusals: mpsc::channel(),
        }
    }

    pub fn cancel(&mut self) {
        self.generation.fetch_add(1, Ordering::AcqRel);
        self.rx = mpsc::channel().1;
    }

    pub fn record_denial(&self) -> Result<()> {
        record_denial(
            &self.data.join(self.server.scope()).join("catalog-denied"),
            None,
            false,
        )
    }

    pub fn refusal_reporter(&self) -> RefusalReporter {
        RefusalReporter {
            server: self.server.clone(),
            cache: self.cache.clone(),
            marker: self.data.join(self.server.scope()).join("catalog-denied"),
            replies: self.refusals.0.clone(),
        }
    }

    pub fn library_refusal(&self, item: Item) -> impl FnOnce(anyhow::Error) + use<> {
        let report = self.refusal_reporter();
        let query = Query::new(Browse::Children(Box::new(item)));
        move |error| report.report(Some((&query, false)), &error)
    }

    pub fn inherit_refusals(&mut self, previous: &mut Self) {
        if self.server.scope() == previous.server.scope() {
            previous.cancel();
            self.generation = previous.generation.clone();
            std::mem::swap(&mut self.refusals, &mut previous.refusals);
        }
    }

    pub fn stop_retries(&self) {
        self.stop_retries.store(true, Ordering::Release);
    }

    pub fn resume_invalidator(&self) -> impl FnOnce() + use<> {
        let scope = self.cache.join(self.server.scope());
        let revision = self.resume_revision.clone();
        move || {
            let _guard = SNAPSHOT_WRITE.lock().unwrap();
            revision.fetch_add(1, Ordering::AcqRel);
            if let Ok(dir) = snapshots(&scope) {
                if let Ok(entries) = fs::read_dir(&dir) {
                    for entry in entries.flatten().filter(|entry| home_snapshot(&entry.file_name().to_string_lossy())) {
                        let _ = fs::remove_file(entry.path());
                    }
                }
                // macOS also snapshots the Unwatched version of this shelf.
                let mut q = Query::new(Browse::Resume);
                for unwatched in [false, true] {
                    q.unwatched = unwatched;
                    let _ = fs::remove_file(dir.join(page_snapshot(&q)));
                }
            }
        }
    }

    pub fn read(&mut self, request: Read) {
        self.read_scoped(request, false);
    }

    pub fn read_scoped(&mut self, request: Read, paired: bool) {
        let generation = self.generation.clone();
        let ticket = generation.fetch_add(1, Ordering::AcqRel) + 1;
        self.stop_retries = Arc::default();
        let stop_retries = self.stop_retries.clone();
        let resume = matches!(
            &request,
            Read::Home(..)
                | Read::Page(Query {
                    browse: Browse::Resume,
                    ..
                })
        )
        .then(|| {
            (
                self.resume_revision.clone(),
                self.resume_revision.load(Ordering::Acquire),
            )
        });
        let (tx, rx) = mpsc::channel();
        self.rx = rx;
        let cache = self.cache.clone();
        let data = self.data.clone();
        let refusals = self.refusals.0.clone();
        let server = self.server.clone();
        std::thread::spawn(move || {
            let active = || {
                generation.load(Ordering::Acquire) == ticket
                    && resume.as_ref().is_none_or(|(revision, started)| {
                        revision.load(Ordering::Acquire) == *started
                    })
            };
            let marker = data.join(server.scope()).join("catalog-denied");
            let home_read = matches!(&request, Read::Home(..));
            let mut check = match &request {
                Read::Page(q) => LibraryCheck::from_query(q),
                _ => None,
            };
            let name = match &request {
                Read::Home(orders, _, views) if orders.is_empty() && views.is_empty() => Some("home.json".to_owned()),
                Read::Home(orders, _, views) if views.is_empty() => Some(format!("home-{}.json", hash(&format!("{orders:?}")))),
                Read::Home(orders, _, views) => Some(format!("home-{}.json", hash(&format!("{orders:?}/{views:?}")))),
                Read::Details(key, _) => Some(format!("details-{}.json", hash(key))),
                Read::Page(q) if matches!(q.browse, Browse::Search(_) | Browse::SearchAll(_)) => {
                    std::thread::sleep(Duration::from_millis(160));
                    None
                }
                Read::Page(q) if q.offset == 0 => Some(page_snapshot(q)),
                _ => None,
            };
            if !active() {
                return;
            }
            let scope = cache.join(server.scope());
            let dir = snapshots(&scope).ok();
            let current = || snapshots(&scope).ok() == dir;
            let path = dir.as_ref().zip(name).map(|(dir, name)| dir.join(name));
            let cached = path
                .as_ref()
                .and_then(|p| serde_json::from_slice(&fs::read(p).ok()?).ok())
                .filter(|value| match (&request, value) {
                    (Read::Home(..), Content::Home(_)) | (Read::Page(_), Content::Page(_)) => true,
                    (Read::Details(key, _), Content::Details(d)) => d.item.id == *key,
                    _ => false,
                });
            let previous_views = if let Some(Content::Home(home)) = &cached {
                home.rows.iter().filter(|row| row.id.starts_with("view.")).cloned().collect::<Vec<_>>()
            } else { vec![] };
            let preview = cached.is_none();
            if let Some(mut value) = cached {
                if let Content::Details(details) = &mut value {
                    // A rewind or finish may have happened after this page was saved.
                    Journal::new(&data).apply(&server, details);
                }
                if active() && current() {
                    let _ = tx.send(Response::Cached(value));
                }
            }
            let denial_before = fs::read(&marker);
            let fresh = match request {
                Read::Home(orders, channels, views) => server
                    .home(&orders, channels, &views)
                    .and_then(|mut home| {
                        if !home.rows.iter().any(|row| row.failed) || !active() {
                            return Ok(home);
                        }
                        let preserve_views = |home: &mut Home| {
                            for row in home.rows.iter_mut().filter(|row| row.failed && row.id.starts_with("view.")) {
                                if let Some(previous) = previous_views.iter().find(|candidate| candidate.id == row.id) {
                                    row.items.clone_from(&previous.items);
                                }
                            }
                        };
                        preserve_views(&mut home);
                        if current() {
                            let _ = tx.send(Response::Cached(Content::Home(home.clone())));
                        }
                        for _ in 0..10 {
                            if !active() {
                                return Ok(home);
                            }
                            std::thread::sleep(Duration::from_millis(200));
                        }
                        server.home(&orders, channels, &views).map(|mut fresh| {
                            preserve_views(&mut fresh);
                            fresh
                        })
                    })
                    .map(Content::Home),
                Read::Page(q) => {
                    let show = match &q.browse {
                        Browse::Children(parent) if parent.kind == Kind::Series => {
                            Some(parent.id.as_str())
                        }
                        Browse::Episodes(id) => Some(id.as_str()),
                        _ => None,
                    };
                    let keep_reading = q.offset > 0
                        && matches!(&q.browse, Browse::Children(parent) if parent.kind == Kind::Library);
                    let mut delays = [4, 8, 16].into_iter();
                    if let Some(show) = show {
                        std::thread::scope(|scope| {
                            let details = scope.spawn(|| server.details(show, None));
                            let extras = scope.spawn(|| server.extras(show));
                            let page = server.browse(&q);
                            let ratings = match details.join().unwrap() {
                                Err(error) if denied(&error) => return Err(error),
                                Ok(details) => details.ratings,
                                _ => Vec::new(),
                            };
                            let extras = optional_extras(Some(extras.join().unwrap()))?;
                            page.map(|mut page| {
                                page.ratings = ratings;
                                page.extras = extras;
                                Content::Page(page)
                            })
                        })
                    } else {
                        loop {
                            let result = server.browse(&q).and_then(|mut page| {
                                if paired
                                    && active()
                                    && matches!(q.browse, Browse::Search(_) | Browse::SearchAll(_))
                                {
                                    match server.provider() {
                                        Provider::Jellyfin => {
                                            server.jellyfin_search_libraries(&mut page, active)?
                                        }
                                        Provider::Plex => {
                                            match server.browse(&Query::new(Browse::Libraries)) {
                                                Ok(libraries) => {
                                                    page.search_libraries = libraries.items
                                                }
                                                Err(error) if denied(&error) => return Err(error),
                                                Err(_) => {}
                                            }
                                        }
                                    }
                                }
                                Ok(Content::Page(page))
                            });
                            if !keep_reading
                                || !result.as_ref().is_err_and(|error| {
                                    error
                                        .downcast_ref::<RequestError>()
                                        .is_some_and(RequestError::transient)
                                })
                            {
                                break result;
                            }
                            let Some(wait) = delays.next() else {
                                break result;
                            };
                            for _ in 0..wait {
                                if !active() {
                                    return;
                                }
                                if stop_retries.load(Ordering::Acquire) {
                                    return;
                                }
                                std::thread::sleep(Duration::from_millis(250));
                            }
                            if stop_retries.load(Ordering::Acquire) {
                                return;
                            }
                        }
                    }
                }
                Read::Details(key, library) => {
                    let journal = Journal::new(&data);
                    let display = |mut details: Details| {
                        journal.apply(&server, &mut details);
                        Content::Details(Box::new(details))
                    };
                    let show = |details| {
                        if active() && current() {
                            let _ = tx.send(Response::Cached(display(details)));
                        }
                    };
                    std::thread::scope(|scope| {
                        let extras = scope.spawn(|| server.extras(&key));
                        let details =
                            server.read_details(&key, library.as_deref(), preview.then_some(&show));
                        let extras = optional_extras(Some(extras.join().unwrap()))?;
                        details.map(|mut details| {
                            details.extras = extras;
                            display(details)
                        })
                    })
                }
            };
            // Home can list a library even though reading its titles was refused.
            let fresh = fresh.and_then(|content| {
                if !active() {
                    return Ok(content);
                }
                let bytes = match denial_before {
                    Ok(bytes) => bytes,
                    Err(error) if error.kind() == ErrorKind::NotFound => return Ok(content),
                    Err(error) => return Err(error.into()),
                };
                let denial = Denial::decode(&bytes)?;
                for probe in denial.libraries {
                    if !check.as_ref().is_some_and(|read| read.same_read(&probe))
                        && let Err(error) = server.browse_page(&probe.query()?, probe.random)
                    {
                        check = Some(probe);
                        return Err(error);
                    }
                }
                // Partial Home is useful display content, not confirmation that
                // every previously refused row is readable. A different page
                // cannot confirm a Home refusal either.
                let home_confirmed = match &content {
                    Content::Home(home) => !home.rows.iter().any(|row| row.failed),
                    _ if denial.home => !server
                        .home(&BTreeMap::new(), false, &[])?
                        .rows
                        .iter()
                        .any(|row| row.failed),
                    _ => true,
                };
                if !home_confirmed {
                    return Ok(content);
                }
                let _write = DENIAL_WRITE.lock().unwrap();
                if active() && fs::read(&marker).as_deref().ok() == Some(&bytes) {
                    fs::remove_file(&marker)?;
                }
                Ok(content)
            });
            // Leaving the screen cancels delivery, not a refusal from the server.
            let fresh = match fresh {
                Err(error) if denied(&error) => {
                    let _ = server.invalidate_denied_catalog(&cache, &error);
                    let mut checks = error
                        .downcast_ref::<HomeDeniedLibraries>()
                        .map(|home| home.0.clone())
                        .unwrap_or_default();
                    checks.extend(check);
                    let persisted = record_denial(&marker, checks, home_read).is_ok();
                    let _ = refusals.send(Refusal {
                        ticket: Some(ticket),
                        error,
                        persisted,
                    });
                    return;
                }
                result => result,
            };
            if !active() {
                return;
            }
            if let (Some(path), Ok(value)) = (path, &fresh)
                && current()
                && !matches!(value, Content::Home(home) if home.rows.iter().any(|row| row.failed))
                && let Ok(bytes) = serde_json::to_vec(value)
            {
                let _guard = SNAPSHOT_WRITE.lock().unwrap();
                if active() && current() {
                    let _ = atomic_write(&path, &bytes);
                }
            }
            // Check after the write, too. A new ID means a refusal, whereas a
            // missing or unreadable cache alone must not reject a live reply.
            if fresh.is_ok()
                && let Ok(now) = snapshots(&scope)
                && now != scope
                && Some(&now) != dir.as_ref()
            {
                let _ = tx.send(Response::Fresh(Err(RequestError::Http(403).into())));
                return;
            }
            if active() {
                let _ = tx.send(Response::Fresh(fresh));
            }
        });
    }

    pub fn poll(&self) -> Option<Response> {
        if let Ok(Refusal {
            ticket,
            error,
            persisted,
        }) = self.refusals.1.try_recv()
        {
            return Some(if ticket == Some(self.generation.load(Ordering::Acquire)) {
                Response::Fresh(Err(error))
            } else {
                Response::Revoked { error, persisted }
            });
        }
        self.rx.try_recv().ok()
    }
}

impl Drop for Catalog {
    fn drop(&mut self) {
        self.generation.fetch_add(1, Ordering::Release);
    }
}

pub(crate) struct ShowLogo {
    checked: Instant,
    key: Option<String>,
}

// Owned by one signed-in Server. Only workers looking up the same show wait on one another.
type Slot = Arc<Mutex<Option<ShowLogo>>>;
pub(crate) type ShowLogos = Mutex<HashMap<String, Slot>>;

impl Server {
    fn logo_index(&self) -> std::sync::MutexGuard<'_, HashMap<String, Slot>> {
        let mut index = self.show_logos.lock().unwrap();
        // A very long browse must not retain the entire library. Eviction costs a lookup only.
        if index.len() >= 4096 {
            index.clear();
        }
        index
    }

    pub(crate) fn remember_logos(&self, items: &[Item]) {
        let mut index = self.logo_index();
        // Partial rows must not discard a known logo or a recent verified absence.
        for show in items
            .iter()
            .filter(|i| i.kind == Kind::Series && i.logo.is_some())
        {
            let logo = ShowLogo {
                checked: Instant::now(),
                key: show.logo.clone(),
            };
            index.insert(show.id.clone(), Arc::new(Mutex::new(Some(logo))));
        }
    }

    /// Run on an artwork worker, never as a blocking dependency of Details or playback.
    pub(crate) fn logo_key(&self, item: &Item) -> Result<Option<String>> {
        if let Some(key) = &item.logo {
            Ok(Some(key.clone()))
        } else if matches!(item.kind, Kind::Episode | Kind::Season)
            && let Some(show) = &item.series
        {
            let entry = self.logo_index().entry(show.clone()).or_default().clone();
            let mut slot = entry.lock().unwrap();
            if slot
                .as_ref()
                .is_none_or(|s| s.checked.elapsed() >= Duration::from_secs(300))
            {
                let lookup = retry_artwork(|timeout| match self.provider() {
                    Provider::Plex => self.plex_show_logo(show, timeout),
                    Provider::Jellyfin => self.jellyfin_show_logo(show, timeout),
                });
                let key = match lookup {
                    Ok(key) => key,
                    Err(error)
                        if error
                            .downcast_ref::<RequestError>()
                            .is_some_and(RequestError::transient) =>
                    {
                        // Keep the known owner/revision when offline, but don't refresh its TTL.
                        return slot
                            .as_ref()
                            .and_then(|s| s.key.clone())
                            .map(Some)
                            .ok_or(error);
                    }
                    Err(error) => {
                        *slot = None;
                        return Err(error);
                    }
                };
                *slot = Some(ShowLogo {
                    checked: Instant::now(),
                    key,
                });
            }
            Ok(slot.as_ref().and_then(|s| s.key.clone()))
        } else {
            Ok(None)
        }
    }
}
