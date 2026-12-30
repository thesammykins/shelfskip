//! Originals only. Never persist a credential, request URL or caller-supplied file name.
use crate::{
    Browse, Details, Item, Journal, Kind, Media, Playback, Query, Server, Sidecar,
    cache::hash,
    identity::{atomic_write, id},
    playback::Origin,
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use serde::{Deserialize, Serialize};
use std::{
    collections::HashSet,
    fs::{self, File, TryLockError},
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
        mpsc,
    },
};
use uuid::Uuid;

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub(crate) struct Original {
    size: u64,
    revision: Option<String>,
}

impl Original {
    pub(crate) fn new(size: u64, revision: Option<String>) -> Option<Self> {
        (1..=i64::MAX as u64).contains(&size).then(|| Self {
            size,
            revision: revision.filter(|s| !s.is_empty() && s.len() <= 256),
        })
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum CopyState {
    Queued,
    Downloading,
    Verifying,
    Paused,
    Interrupted,
    Removing,
    Ready,
}

#[derive(Clone, Debug)]
pub struct Download {
    pub key: String,
    pub item: Item,
    pub bytes: u64,
    pub size: u64,
    pub state: CopyState,
}

#[derive(Serialize, Deserialize)]
struct Manifest {
    scope: String,
    details: Details,
    version: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    source_dimensions: Option<[u64; 2]>,
    original: Original,
    completion: Option<u64>,
    subtitles: Vec<Sidecar>,
    queued: i64,
}

impl Manifest {
    fn key(&self) -> String {
        hash(&format!(
            "{}:{}:{}",
            self.scope, self.details.item.id, self.version
        ))
    }

    fn read(path: &Path) -> Result<Self> {
        ensure!(path.symlink_metadata()?.is_dir(), "Invalid download folder");
        let mut data = vec![];
        File::open(path.join("copy.json"))?
            .take(4 * 1024 * 1024)
            .read_to_end(&mut data)?;
        let copy: Self = serde_json::from_slice(&data)?;
        let item = &copy.details.item;
        id(&item.id)?;
        id(&copy.version)?;
        ensure!(
            path.file_name().is_some_and(|n| n == copy.key().as_str())
                && item.playable()
                && (1..=i64::MAX as u64 / 10000).contains(&item.duration)
                && (1..=i64::MAX as u64).contains(&copy.original.size)
                && copy.completion.is_none_or(|p| p > 0 && p <= item.duration),
            "Invalid download"
        );
        Ok(copy)
    }

    fn save(&self, path: &Path) -> Result<()> {
        atomic_write(&path.join("copy.json"), &serde_json::to_vec(self)?)
    }
}

pub struct Plan {
    copies: Vec<Manifest>,
    pub skipped: usize,
    pub fits: usize,
    pub bytes: u64,
    pub free: u64,
}

impl Plan {
    pub fn count(&self) -> usize {
        self.copies.len()
    }
}

#[derive(Clone)]
pub struct Downloads {
    server: Server,
    data: PathBuf,
    dir: PathBuf,
}

fn size(file: &Path) -> u64 {
    file.symlink_metadata()
        .ok()
        .filter(|s| s.is_file())
        .map_or(0, |s| s.len())
}

// An OS lock disappears on a crash. The marker remains, so a partial copy
// can be distinguished from a transfer still running in another window.
fn writing(dir: &Path) -> Result<bool> {
    let marker = match File::open(dir.join("started")) {
        Ok(file) => file,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(false),
        Err(e) => return Err(e.into()),
    };
    // Only a writer may block this probe. A concurrent status read must
    // never make the worker skip a queued retry.
    match marker.try_lock_shared() {
        Ok(()) => Ok(false),
        Err(TryLockError::WouldBlock) => Ok(true),
        Err(TryLockError::Error(e)) => Err(e.into()),
    }
}

impl Downloads {
    pub fn new(server: &Server, data: &Path) -> Self {
        Self {
            server: server.clone(),
            data: data.to_owned(),
            dir: data.join("downloads").join(server.scope()),
        }
    }

    fn lock(&self, path: PathBuf) -> Result<File> {
        fs::create_dir_all(&self.dir)?;
        let file = File::options()
            .create(true)
            .truncate(false)
            .read(true)
            .write(true)
            .open(path)?;
        file.lock()?;
        Ok(file)
    }

    fn reservations(&self) -> Result<File> {
        // Serialise reservations and ownership changes, never network I/O.
        self.lock(self.data.join("downloads/writer"))
    }

    fn read(&self, key: &str) -> Result<(PathBuf, Manifest)> {
        ensure!(
            key.len() == 64 && key.bytes().all(|b| b.is_ascii_hexdigit()),
            "Invalid download ID"
        );
        let path = self.dir.join(key);
        let copy = Manifest::read(&path)?;
        ensure!(
            copy.scope == self.server.scope(),
            "This copy belongs to a different viewer"
        );
        Ok((path, copy))
    }

    pub fn list(&self) -> Result<Vec<Download>> {
        if !self.dir.exists() {
            return Ok(vec![]);
        }
        let journal = Journal::new(&self.data);
        let mut result = vec![];
        for entry in fs::read_dir(&self.dir)? {
            let key = entry?.file_name().to_string_lossy().into_owned();
            let Ok((path, mut copy)) = self.read(&key) else {
                continue;
            };
            let total = copy.original.size;
            let bytes = size(&path.join("video.part"));
            let state = if path.join("removing").exists() {
                CopyState::Removing
            } else if size(&path.join("video")) == total {
                CopyState::Ready
            } else if path.join("paused").exists() {
                CopyState::Paused
            } else if writing(&path)? {
                if bytes == total {
                    CopyState::Verifying
                } else {
                    CopyState::Downloading
                }
            } else if path.join("started").exists() && !path.join("retry").exists() {
                CopyState::Interrupted
            } else {
                CopyState::Queued
            };
            journal.overlay(&self.server, &mut copy.details, true);
            result.push((
                copy.queued,
                Download {
                    key,
                    item: copy.details.item,
                    bytes: if state == CopyState::Ready {
                        total
                    } else {
                        bytes
                    },
                    size: total,
                    state,
                },
            ));
        }
        result.sort_by_key(|(time, _)| *time);
        Ok(result.into_iter().map(|(_, d)| d).collect())
    }

    /// Reserve room for already queued originals, even if another viewer queued them.
    fn free(&self, limit: Option<u64>) -> Result<u64> {
        fs::create_dir_all(&self.dir)?;
        let mut free = fs2::available_space(&self.dir)?;
        let mut allowed = limit.unwrap_or(u64::MAX);
        for provider in ["Jellyfin", "Plex"] {
            let root = self.data.join("downloads").join(provider);
            if !root.exists() {
                continue;
            }
            for viewer in fs::read_dir(root)? {
                let viewer = viewer?;
                if !viewer.file_type()?.is_dir() {
                    continue;
                }
                for entry in fs::read_dir(viewer.path())? {
                    let dir = entry?.path();
                    let Ok(m) = Manifest::read(&dir) else {
                        continue;
                    };
                    let bytes = size(&dir.join("video")).max(size(&dir.join("video.part")));
                    free = free.saturating_sub(m.original.size.saturating_sub(bytes));
                    allowed = allowed.saturating_sub(bytes.max(m.original.size));
                }
            }
        }
        Ok(free.min(allowed))
    }

    /// Batch selection starts at the beginning, independent of the Play queue's bookmark.
    pub fn plan(&self, item: &Item, version: Option<&str>, limit: Option<u64>) -> Result<Plan> {
        let mut items = vec![];
        if item.playable() {
            items.push(item.clone())
        } else {
            let mut q = Query::new(match item.kind {
                Kind::Series => Browse::Episodes(item.id.clone()),
                Kind::Season | Kind::Playlist | Kind::Collection => {
                    Browse::Children(Box::new(item.clone()))
                }
                _ => anyhow::bail!("Choose a title or collection"),
            });
            loop {
                let page = self.server.browse(&q)?;
                items.extend(page.items.into_iter().filter(|i| {
                    i.playable() && (item.kind != Kind::Series || i.season != Some(0))
                }));
                let Some(next) = page.next else { break };
                ensure!(next > q.offset && next <= 100_000, "Invalid download page");
                q.offset = next;
            }
            if matches!(item.kind, Kind::Series | Kind::Season) {
                items.sort_by_key(|i| (i.season, i.number))
            }
        }
        let free = self.free(limit)?;
        let mut plan = Plan {
            copies: vec![],
            skipped: 0,
            fits: 0,
            bytes: 0,
            free,
        };
        let mut seen = HashSet::new();
        for item in items {
            if !seen.insert(item.id.clone()) {
                continue;
            }
            let mut details = self.server.details(&item.id, item.library.as_deref())?;
            let Some(v) = details.versions.iter().find(|v| {
                version.is_none_or(|id| v.id == id)
                    && v.original.is_some()
                    && (1..=i64::MAX as u64 / 10000).contains(&v.duration)
            }) else {
                plan.skipped += 1;
                continue;
            };
            let original = v.original.clone().unwrap();
            let version = id(&v.id)?.to_owned();
            let source_dimensions = v.dimensions();
            let duration = v.duration;
            details.item.duration = duration;
            details.versions.clear();
            let completion = match self.server.provider() {
                Provider::Jellyfin => Some((duration * 9).div_ceil(10)),
                Provider::Plex => self.server.completion(duration, &details.credits),
            };
            let m = Manifest {
                scope: self.server.scope(),
                details,
                version,
                source_dimensions,
                original,
                completion,
                subtitles: vec![],
                queued: 0,
            };
            if self.dir.join(m.key()).exists() {
                plan.skipped += 1;
                continue;
            }
            plan.bytes = plan
                .bytes
                .checked_add(m.original.size)
                .context("Download too large")?;
            if plan.bytes <= free {
                plan.fits += 1;
            }
            plan.copies.push(m);
        }
        Ok(plan)
    }

    fn queue(&self, plan: Plan, count: usize, limit: Option<u64>) -> Result<Vec<String>> {
        let _lock = self.reservations()?;
        ensure!(
            count > 0 && count <= plan.fits,
            "Not enough space for these downloads"
        );
        let mut free = self.free(limit)?;
        for copy in plan.copies.iter().take(count) {
            ensure!(
                copy.scope == self.server.scope(),
                "Download belongs to another viewer"
            );
            if !self.dir.join(copy.key()).exists() {
                free = free
                    .checked_sub(copy.original.size)
                    .context("Not enough space")?;
            }
        }
        let mut result = vec![];
        let now = chrono::Utc::now().timestamp_micros();
        for (i, mut copy) in plan.copies.into_iter().take(count).enumerate() {
            let key = copy.key();
            let dir = self.dir.join(&key);
            if dir.exists() {
                continue;
            }
            copy.queued = now + i as i64;
            let staged = tempfile::tempdir_in(&self.dir)?;
            copy.save(staged.path())?;
            fs::rename(staged.path(), dir)?;
            result.push(key);
        }
        Ok(result)
    }

    /// An explicit pause persists across restarts. Losing the worker leaves an
    /// interrupted copy instead, eligible to resume the next time we sign in.
    fn transfer(&self, key: &str, stopped: &AtomicBool) -> Result<()> {
        let lock = self.reservations()?;
        let (dir, m) = self.read(key)?;
        if dir.join("removing").exists() {
            fs::remove_dir_all(dir)?;
            return Ok(());
        }
        if dir.join("paused").exists() || size(&dir.join("video")) == m.original.size {
            return Ok(());
        }
        let writer = self.lock(dir.join("started"))?;
        if dir.join("retry").try_exists()? {
            fs::remove_file(dir.join("retry"))?;
        }
        drop(lock);
        let result = self.save(&dir, m, stopped);
        let _lock = self.reservations()?;
        drop(writer);
        if dir.join("removing").exists() {
            fs::remove_dir_all(dir)?;
            return Ok(());
        }
        if result? && !dir.join("paused").exists() {
            let final_path = dir.join("video");
            if final_path.exists() {
                fs::remove_file(&final_path)?;
            }
            fs::rename(dir.join("video.part"), final_path)?;
        }
        Ok(())
    }

    fn save(&self, dir: &Path, mut m: Manifest, stopped: &AtomicBool) -> Result<bool> {
        let total = m.original.size;
        let paused = dir.join("paused");
        let removing = dir.join("removing");
        let cancel = || stopped.load(Ordering::Acquire) || paused.exists() || removing.exists();
        let fresh = self
            .server
            .details(&m.details.item.id, m.details.item.library.as_deref())?;
        ensure!(
            fresh.guid == m.details.guid,
            "Title changed. Remove this copy and try again."
        );
        let source = fresh
            .versions
            .iter()
            .find(|v| v.id == m.version)
            .context("Original no longer available")?;
        let original = source
            .original
            .as_ref()
            .context("This viewer cannot download this file")?;
        ensure!(
            original == &m.original,
            "Original changed. Remove this copy and try again."
        );
        m.source_dimensions = source.dimensions().or(m.source_dimensions);
        let path = match self.server.provider() {
            Provider::Jellyfin => format!("Items/{}/Download", fresh.item.id),
            Provider::Plex => format!("{}?download=1", source.path),
        };
        let media = Media {
            server: self.server.clone(),
            origin: Origin::Server(path),
        };
        let part = dir.join("video.part");
        let mut offset = size(&part);
        if original.revision.is_none() || offset > total {
            offset = 0
        }
        ensure!(
            fs2::available_space(dir)? >= total - offset,
            "Not enough space to finish this download"
        );
        if cancel() {
            return Ok(false);
        }
        if offset < total {
            let (length, mut body) = media.range(offset)?;
            ensure!(length == total, "Original size changed");
            let mut out = File::options()
                .create(true)
                .write(true)
                .truncate(offset == 0)
                .append(offset > 0)
                .open(&part)?;
            ensure!(out.metadata()?.len() == offset, "Partial file changed");
            let mut buf = vec![0; 128 * 1024];
            while offset < total {
                let n = body.read(&mut buf)?;
                ensure!(n != 0 && n as u64 <= total - offset, "Download interrupted");
                if cancel() {
                    out.sync_all()?;
                    return Ok(false);
                }
                out.write_all(&buf[..n])?;
                offset += n as u64;
            }
            out.sync_all()?;
        }
        ensure!(size(&part) == total, "Incomplete download");
        m.subtitles.clear();
        for sub in source.subtitles.iter().take(64) {
            if cancel() {
                return Ok(false);
            }
            if let Ok(bytes) = self.server.subtitle_bytes(sub)
                && bytes.len() <= 4 * 1024 * 1024
                && atomic_write(&dir.join(format!("sub-{}", m.subtitles.len())), &bytes).is_ok()
            {
                m.subtitles.push(sub.clone());
            }
        }
        if !cancel()
            && let Some(poster) = &fresh.item.poster
            && let Ok(bytes) = self.server.artwork(poster, false)
        {
            let _ = atomic_write(&dir.join("poster"), &bytes);
        }
        m.save(dir)?;
        Ok(!cancel())
    }

    pub fn poster(&self, key: &str) -> Result<Vec<u8>> {
        let (dir, _) = self.read(key)?;
        let poster = dir.join("poster");
        ensure!(
            (1..=8 * 1024 * 1024).contains(&size(&poster)),
            "Missing poster"
        );
        Ok(fs::read(poster)?)
    }

    pub fn open(&self, key: &str, position: Option<u64>) -> Result<Playback> {
        let (dir, mut m) = self.read(key)?;
        ensure!(
            !dir.join("removing").exists() && size(&dir.join("video")) == m.original.size,
            "Download is not ready"
        );
        Journal::new(&self.data).overlay(&self.server, &mut m.details, true);
        let item = m.details.item;
        let duration = item.duration;
        let start = position.unwrap_or(item.resume);
        Ok(Playback {
            item,
            duration,
            start: if start < duration { start } else { 0 },
            media: Media {
                server: self.server.clone(),
                origin: Origin::Local(dir, m.original.size),
            },
            subtitles: m.subtitles,
            intro: m.details.intro.filter(|(a, b)| a < b && *b < duration),
            credits: m
                .details
                .credits
                .iter()
                .filter(|c| c.start < c.end && c.end <= duration)
                .map(|c| (c.start, c.end))
                .min(),
            embedded_audio: vec![],
            embedded_subs: vec![],
            audio_index: None,
            subtitle_index: None,
            guid: m.details.guid,
            edition: m.details.edition,
            count: m.details.play_count,
            completion: m.completion,
            session: Uuid::new_v4().to_string(),
            source: m.version,
            source_dimensions: m.source_dimensions,
            container: String::new(),
        })
    }

    pub fn remove(&self, key: &str) -> Result<()> {
        let _lock = self.reservations()?;
        let (dir, _) = self.read(key)?;
        if writing(&dir)? {
            File::create(dir.join("removing"))?;
        } else {
            fs::remove_dir_all(dir)?;
        }
        Ok(())
    }
}

/// One FIFO per signed-in viewer. A failed row waits for an explicit retry
/// or the next sign-in. It never holds up the rest of a season.
pub struct Transfers {
    pub store: Downloads,
    requests: mpsc::SyncSender<()>,
    pub failures: mpsc::Receiver<anyhow::Error>,
    stopped: Arc<AtomicBool>,
}

impl Transfers {
    pub fn start(store: Downloads) -> Result<Self> {
        let (requests, batches) = mpsc::sync_channel(1);
        let (errors, failures) = mpsc::channel();
        let stopped = Arc::new(AtomicBool::new(false));
        let cancel = stopped.clone();
        let copies = store.clone();
        std::thread::Builder::new()
            .name("downloads".into())
            .spawn(move || {
                let mut recover = true;
                loop {
                    if cancel.load(Ordering::Acquire) {
                        break;
                    }
                    // A previous session may still be draining its final read.
                    // Claim the viewer's worker before taking the recovery snapshot.
                    let drain = || -> Result<()> {
                        let _worker = copies.lock(copies.dir.join("worker"))?;
                        for row in copies.list()? {
                            if cancel.load(Ordering::Acquire) {
                                break;
                            }
                            if (matches!(row.state, CopyState::Queued | CopyState::Removing)
                                || recover && row.state == CopyState::Interrupted)
                                && let Err(e) = copies.transfer(&row.key, &cancel)
                                && copies.dir.join(&row.key).exists()
                            {
                                let _ = errors
                                    .send(e.context(format!("Couldn’t save {}", row.item.label())));
                            }
                        }
                        Ok(())
                    };
                    if let Err(e) = drain() {
                        let _ = errors.send(e);
                    }
                    recover = false;
                    if batches.recv().is_err() {
                        break;
                    }
                }
            })?;
        Ok(Self {
            store,
            requests,
            failures,
            stopped,
        })
    }

    pub fn queue(&self, plan: Plan, count: usize, limit: Option<u64>) -> Result<Vec<String>> {
        let keys = self.store.queue(plan, count, limit)?;
        self.wake()?;
        Ok(keys)
    }

    fn wake(&self) -> Result<()> {
        // The durable queue is on disk. One pending scan covers any batch size.
        ensure!(
            !matches!(
                self.requests.try_send(()),
                Err(mpsc::TrySendError::Disconnected(_))
            ),
            "Download worker stopped"
        );
        Ok(())
    }

    pub fn pause(&self, key: &str, pause: bool) -> Result<()> {
        let _lock = self.store.reservations()?;
        let (dir, m) = self.store.read(key)?;
        ensure!(
            !dir.join("removing").exists() && size(&dir.join("video")) != m.original.size,
            "This copy is no longer queued"
        );
        let marker = dir.join("paused");
        if pause {
            File::create(marker)?;
        } else {
            File::create(dir.join("retry"))?;
            if marker.try_exists()? {
                fs::remove_file(marker)?;
            }
            self.wake()?;
        }
        Ok(())
    }
}

impl Drop for Transfers {
    fn drop(&mut self) {
        self.stopped.store(true, Ordering::Release);
    }
}
