//! A read owns its receiver. Replacing the read makes late replies unreachable.
use crate::{
    Browse, Details, Home, Item, Journal, Kind, Page, Query, RequestError, Server, atomic_write,
    profiles::Provider,
};
use anyhow::Result;
use ring::digest::{SHA256, digest};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashMap,
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex,
        atomic::{AtomicU64, Ordering},
        mpsc::{self, Receiver},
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

#[derive(Clone, Debug)]
pub enum Read {
    Home,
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
}

pub(crate) fn denied(error: &anyhow::Error) -> bool {
    matches!(
        error.downcast_ref(),
        Some(RequestError::Http(403) | RequestError::ViewerChanged)
    )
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

impl Server {
    /// For recovery workers receiving a denial outside Catalog::read, e.g. Plex
    /// reporting a changed viewer. Pass the same cache root as Catalog::new.
    pub fn invalidate_denied_catalog(&self, cache: &Path, error: &anyhow::Error) -> Result<()> {
        if !denied(error) {
            return Ok(());
        }
        self.first_libraries.lock().unwrap().take();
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
                if name == "home.json"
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
    rx: Receiver<Response>,
}

impl Catalog {
    pub fn new(server: Server, cache: &Path, data: &Path) -> Self {
        Self {
            cache: cache.to_owned(),
            data: data.to_owned(),
            server,
            generation: Arc::default(),
            rx: mpsc::channel().1,
        }
    }

    pub fn read(&mut self, request: Read) {
        let generation = self.generation.clone();
        let ticket = generation.fetch_add(1, Ordering::AcqRel) + 1;
        let (tx, rx) = mpsc::channel();
        self.rx = rx;
        let cache = self.cache.clone();
        let data = self.data.clone();
        let server = self.server.clone();
        std::thread::spawn(move || {
            let active = || generation.load(Ordering::Acquire) == ticket;
            let name = match &request {
                Read::Home => Some("home.json".to_owned()),
                Read::Details(key, _) => Some(format!("details-{}.json", hash(key))),
                Read::Page(q) if matches!(q.browse, Browse::Search(_)) => {
                    std::thread::sleep(Duration::from_millis(160));
                    None
                }
                Read::Page(q) if q.offset == 0 => {
                    Some(format!("page-{}.json", hash(&format!("{q:?}"))))
                }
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
                    (Read::Home, Content::Home(_)) | (Read::Page(_), Content::Page(_)) => true,
                    (Read::Details(key, _), Content::Details(d)) => d.item.id == *key,
                    _ => false,
                });
            let preview = cached.is_none();
            if let Some(mut value) = cached {
                if let Content::Details(details) = &mut value {
                    // A rewind or finish may have happened after this page was saved.
                    Journal::new(&data).apply(&server, details);
                }
                if current() {
                    let _ = tx.send(Response::Cached(value));
                }
            }
            let fresh = match request {
                Read::Home => server.home().map(Content::Home),
                Read::Page(q) => server.browse(&q).map(Content::Page),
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
                    server
                        .read_details(&key, library.as_deref(), preview.then_some(&show))
                        .map(display)
                }
            };
            // Leaving the screen cancels delivery, not a refusal from the server.
            if let Err(error) = &fresh {
                let _ = server.invalidate_denied_catalog(&cache, error);
            }
            if !active() {
                return;
            }
            if let (Some(path), Ok(value)) = (path, &fresh)
                && current()
                && let Ok(bytes) = serde_json::to_vec(value)
            {
                let _ = atomic_write(&path, &bytes);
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
            let _ = tx.send(Response::Fresh(fresh));
        });
    }

    pub fn poll(&self) -> Option<Response> {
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
        for show in items.iter().filter(|i| i.kind == Kind::Series) {
            if show.logo.is_none() {
                // A partial listing is not authority for absence. Recheck on the artwork worker.
                index.remove(&show.id);
                continue;
            }
            let logo = ShowLogo {
                checked: Instant::now(),
                key: show.logo.clone(),
            };
            index.insert(show.id.clone(), Arc::new(Mutex::new(Some(logo))));
        }
    }

    /// Run on an artwork worker. A cold episode needs at most one show lookup,
    /// never a blocking dependency of Details or playback.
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
                let key = match self.provider() {
                    Provider::Plex => self.plex_show_logo(show)?,
                    Provider::Jellyfin => self.jellyfin_show_logo(show)?,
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
