//! Saved originals and verified conversions. Never persist a credential or request URL.
use crate::{
    Browse, Details, Item, Journal, Kind, Media, Playback, Query, Server, Sidecar,
    cache::hash,
    catalog::VersionMedia,
    conversion::{DownloadQuality, save_converted},
    identity::{atomic_write, id},
    playback::Origin,
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use serde::{Deserialize, Serialize};
use std::{
    cell::{Cell, RefCell},
    collections::HashSet,
    fs::{self, File, TryLockError},
    io::{self, Read, Write},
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
    Unavailable,
    Ready,
}

#[derive(Clone, Debug)]
pub struct Download {
    pub key: String,
    pub generation: String,
    pub item: Item,
    pub bytes: u64,
    pub size: u64,
    pub state: CopyState,
    pub quality: DownloadQuality,
}

#[derive(Serialize, Deserialize)]
struct Manifest {
    scope: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    generation: Option<Uuid>,
    details: Details,
    version: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    source_dimensions: Option<[u64; 2]>,
    original: Original,
    #[serde(default, skip_serializing_if = "is_original")]
    quality: DownloadQuality,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    converted_size: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    byte_limit: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    location: Option<Location>,
    completion: Option<u64>,
    subtitles: Vec<Sidecar>,
    queued: i64,
}

#[derive(Serialize, Deserialize)]
struct Location {
    folder: PathBuf,
    copy: Uuid,
}

impl Location {
    fn path(&self) -> Result<PathBuf> {
        check_folder(&self.folder)?;
        let path = self.folder.join(format!("Shelfskip-{}", self.copy));
        if let Some(metadata) = path.symlink_metadata().ok() {
            ensure!(
                metadata.is_dir(),
                "Download folder is unavailable. Reconnect it and try again."
            );
        }
        Ok(path)
    }
}

fn check_folder(folder: &Path) -> Result<()> {
    ensure!(
        folder.is_absolute() && folder.metadata().is_ok_and(|m| m.is_dir()),
        "Download folder is unavailable. Reconnect it and try again."
    );
    Ok(())
}

fn is_original(quality: &DownloadQuality) -> bool {
    *quality == DownloadQuality::Original
}

const MANIFEST_LIMIT: usize = 4 * 1024 * 1024;

impl Manifest {
    // Never rewrite a saved copy just to list it. New reservations always have
    // a UUID, so a legacy selection cannot match a replacement at the same key.
    fn generation(&self) -> String {
        self.generation
            .map_or_else(|| format!("legacy-{}", self.queued), |id| id.to_string())
    }

    fn files(&self, index: &Path) -> Result<PathBuf> {
        let Some(location) = &self.location else {
            return Ok(index.to_owned());
        };
        let files = location.path()?;
        ensure!(
            files.is_dir() || !index.join("started").exists(),
            "Download folder is unavailable. Reconnect it and try again."
        );
        Ok(files)
    }

    fn key(&self) -> String {
        let mut key = format!("{}:{}:{}", self.scope, self.details.item.id, self.version);
        if let Some(q) = self.quality.stream() {
            key.push_str(&format!(":{}", q.limits().1));
        }
        hash(&key)
    }

    fn size(&self) -> u64 {
        self.converted_size.unwrap_or_else(|| {
            self.quality.stream().map_or(self.original.size, |q| {
                self.details.item.duration.saturating_mul(q.limits().2) / 8
            })
        })
    }

    fn ready(&self, path: &Path) -> bool {
        (is_original(&self.quality) || self.converted_size.is_some())
            && size(&path.join("video")) == self.size()
    }

    fn read(path: &Path, key: &str) -> Result<Self> {
        ensure!(path.symlink_metadata()?.is_dir(), "Invalid download folder");
        let mut data = vec![];
        File::open(path.join("copy.json"))?
            .take(MANIFEST_LIMIT as u64)
            .read_to_end(&mut data)?;
        let copy: Self = serde_json::from_slice(&data)?;
        let item = &copy.details.item;
        id(&item.id)?;
        id(&copy.version)?;
        ensure!(
            key == copy.key()
                && item.playable()
                && (1..=i64::MAX as u64 / 10000).contains(&item.duration)
                && (1..=i64::MAX as u64).contains(&copy.original.size)
                && (1..=i64::MAX as u64).contains(&copy.size())
                && copy
                    .converted_size
                    .is_none_or(|_| !is_original(&copy.quality))
                && copy.completion.is_none_or(|p| p > 0 && p <= item.duration),
            "Invalid download"
        );
        Ok(copy)
    }

    fn save(&self, path: &Path) -> Result<()> {
        let bytes = serde_json::to_vec(self)?;
        ensure!(
            bytes.len() <= MANIFEST_LIMIT,
            "Download metadata is too large"
        );
        atomic_write(&path.join("copy.json"), &bytes)
    }
}

pub struct Plan {
    copies: Vec<Manifest>,
    folder: Option<PathBuf>,
    pub skipped: usize,
    pub fits: usize,
    pub bytes: u64,
    pub free: u64,
    pub limited: bool,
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

    fn internal_folder(data: &Path, folder: &Path) -> Result<bool> {
        let managed = data.join("downloads");
        Ok(managed.try_exists()? && folder.starts_with(managed.canonicalize()?))
    }

    pub fn folder(data: &Path) -> Result<Option<PathBuf>> {
        match fs::read(data.join("download-folder.json")) {
            Ok(bytes) => {
                let folder: Option<PathBuf> = serde_json::from_slice(&bytes)?;
                // Older builds could save a destination inside a removable index.
                // Existing copies keep their own location; new ones use the default.
                if let Some(path) = &folder
                    && Self::internal_folder(data, path)?
                {
                    return Ok(None);
                }
                Ok(folder)
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(None),
            Err(e) => Err(e.into()),
        }
    }

    pub fn set_folder(data: &Path, folder: Option<&Path>) -> Result<Option<PathBuf>> {
        let folder = folder
            .map(|folder| -> Result<_> {
                let opened = folder
                    .canonicalize()
                    .context("Download folder is unavailable")?;
                check_folder(&opened)?;
                ensure!(
                    !Self::internal_folder(data, &opened)?,
                    "Choose a folder outside Shelfskip’s internal downloads"
                );
                ensure!(
                    fs2::available_space(&opened)
                        .context("Cannot check free space in the download folder")?
                        > 0,
                    "Download folder is full"
                );
                tempfile::NamedTempFile::new_in(&opened)
                    .context("Cannot write to the download folder")?;
                Ok(opened)
            })
            .transpose()?;
        atomic_write(
            &data.join("download-folder.json"),
            &serde_json::to_vec(&folder)?,
        )?;
        Ok(folder)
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
        let copy = Manifest::read(&path, key)?;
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
            let total = copy.size();
            let files = copy.files(&path).ok();
            let bytes = files
                .as_ref()
                .map_or(0, |files| size(&files.join("video.part")));
            let state = if path.join("removing").exists() {
                CopyState::Removing
            } else if files.is_none() {
                CopyState::Unavailable
            } else if files.as_ref().is_some_and(|files| copy.ready(files)) {
                CopyState::Ready
            } else if path.join("paused").exists() {
                CopyState::Paused
            } else if writing(&path)? {
                if bytes == total && (is_original(&copy.quality) || copy.converted_size.is_some()) {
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
                    generation: copy.generation(),
                    item: copy.details.item,
                    bytes: if state == CopyState::Ready {
                        total
                    } else {
                        bytes
                    },
                    size: total,
                    state,
                    quality: copy.quality,
                },
            ));
        }
        result.sort_by_key(|(time, _)| *time);
        Ok(result.into_iter().map(|(_, d)| d).collect())
    }

    /// Reserve room for already queued originals, even if another viewer queued them.
    fn free(&self, limit: Option<u64>, folder: Option<&Path>) -> Result<(u64, bool)> {
        fs::create_dir_all(&self.dir)?;
        if let Some(folder) = folder {
            check_folder(folder)?;
        }
        let mut free = fs2::available_space(folder.unwrap_or(&self.dir))
            .context("Cannot check free space in the download folder")?;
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
                    let entry = entry?;
                    let dir = entry.path();
                    let Ok(m) = Manifest::read(&dir, &entry.file_name().to_string_lossy()) else {
                        continue;
                    };
                    let bytes = m.files(&dir).ok().map_or(0, |files| {
                        size(&files.join("video")).max(size(&files.join("video.part")))
                    });
                    free = free.saturating_sub(m.size().saturating_sub(bytes));
                    allowed = allowed.saturating_sub(bytes.max(m.size()));
                }
            }
        }
        Ok((free.min(allowed), allowed < free))
    }

    /// Batch selection starts at the beginning, independent of the Play queue's bookmark.
    pub fn plan(&self, item: &Item, version: Option<&str>, limit: Option<u64>) -> Result<Plan> {
        self.plan_with_quality(item, version, limit, DownloadQuality::Original)
    }

    pub fn plan_with_quality(
        &self,
        item: &Item,
        version: Option<&str>,
        limit: Option<u64>,
        quality: DownloadQuality,
    ) -> Result<Plan> {
        if quality.stream().is_some() {
            self.server.allow_conversion_download()?;
        }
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
        let folder = Self::folder(&self.data)?;
        let (free, limited) = self.free(limit, folder.as_deref())?;
        let mut plan = Plan {
            copies: vec![],
            folder,
            skipped: 0,
            fits: 0,
            bytes: 0,
            free,
            limited,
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
            let source_dimensions = if quality.stream().is_none() {
                v.dimensions()
            } else {
                None
            };
            let duration = v.duration;
            details.item.duration = duration;
            details.versions.clear();
            // Chapter pictures are online only; don't persist image revisions.
            for chapter in &mut details.chapters {
                chapter.image = None;
            }
            let completion = match self.server.provider() {
                Provider::Jellyfin => Some((duration * 9).div_ceil(10)),
                Provider::Plex => self.server.completion(duration, &details.credits),
            };
            let m = Manifest {
                scope: self.server.scope(),
                generation: Some(Uuid::new_v4()),
                details,
                version,
                source_dimensions,
                original,
                quality,
                converted_size: None,
                byte_limit: None,
                location: plan.folder.clone().map(|folder| Location {
                    folder,
                    copy: Uuid::new_v4(),
                }),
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
                .checked_add(m.size())
                .context("Download too large")?;
            if plan.bytes <= free {
                plan.fits += 1;
            }
            plan.copies.push(m);
        }
        Ok(plan)
    }

    fn queue(&self, mut plan: Plan, count: usize, limit: Option<u64>) -> Result<Vec<String>> {
        let _lock = self.reservations()?;
        ensure!(
            count > 0 && count <= plan.fits,
            "Not enough space for these downloads"
        );
        let folder = Self::folder(&self.data)?;
        ensure!(
            folder == plan.folder,
            "Download folder changed. Choose the download again."
        );
        let (mut free, limited) = self.free(limit, folder.as_deref())?;
        let now = chrono::Utc::now().timestamp_micros();
        for (i, copy) in plan.copies.iter_mut().take(count).enumerate() {
            ensure!(
                copy.scope == self.server.scope(),
                "Download belongs to another viewer"
            );
            copy.queued = now + i as i64;
            if !is_original(&copy.quality) {
                copy.byte_limit = limit;
            }
            ensure!(
                serde_json::to_vec(copy)?.len() <= 4 * 1024 * 1024,
                "Download metadata is too large"
            );
            if !self.dir.join(copy.key()).exists() {
                free = free.checked_sub(copy.size()).context(if limited {
                    "Not enough space under the download storage limit"
                } else {
                    "Not enough free space on disk"
                })?;
            }
        }
        let mut result = vec![];
        for copy in plan.copies.into_iter().take(count) {
            let key = copy.key();
            let dir = self.dir.join(&key);
            if dir.exists() {
                continue;
            }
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
            return self.retire(&dir, key);
        }
        let files = m.files(&dir)?;
        if dir.join("paused").exists() || m.ready(&files) {
            return Ok(());
        }
        if files != dir && !files.try_exists()? {
            fs::create_dir(&files).context("Cannot write to the download folder")?;
        }
        let writer = self.lock(dir.join("started"))?;
        if dir.join("retry").try_exists()? {
            fs::remove_file(dir.join("retry"))?;
        }
        // Resume removes `paused`, never this generation. Capture it while
        // holding the same OS reservation lock used by every pause writer.
        let pause_generation = dir.join("pause-generation");
        let generation = match fs::read(&pause_generation) {
            Ok(bytes) => bytes,
            Err(e) if e.kind() == io::ErrorKind::NotFound => vec![],
            Err(e) => return Err(e.into()),
        };
        drop(lock);
        let interrupted = Cell::new(false);
        let generation_error = RefCell::new(None);
        let cancel = || {
            let same_generation = match fs::read(&pause_generation) {
                Ok(bytes) => bytes == generation,
                Err(error) if error.kind() == io::ErrorKind::NotFound && generation.is_empty() => {
                    true
                }
                Err(error) => {
                    generation_error.borrow_mut().get_or_insert(error);
                    false
                }
            };
            if !same_generation {
                // Read failures stop I/O too, but remain errors after writeback.
                interrupted.set(true);
            }
            stopped.load(Ordering::Acquire)
                || interrupted.get()
                || dir.join("paused").exists()
                || dir.join("removing").exists()
        };
        let result = self.save(&dir, &files, m, &cancel);
        let _lock = self.reservations()?;
        drop(writer);
        if dir.join("removing").exists() {
            return self.retire(&dir, key);
        }
        // A pause can happen after save's last check but before this lock.
        let cancelled = cancel();
        let completed = match result {
            Ok(completed) => completed,
            Err(error) if error.is::<crate::playback::DownloadStopped>() => false,
            Err(error) => return Err(error),
        };
        if let Some(error) = generation_error.into_inner() {
            return Err(error).context("Cannot read download pause generation");
        }
        if completed && !cancelled {
            let final_path = files.join("video");
            if final_path.exists() {
                fs::remove_file(&final_path)?;
            }
            fs::rename(files.join("video.part"), final_path)?;
        }
        Ok(())
    }

    fn save(
        &self,
        dir: &Path,
        files: &Path,
        mut m: Manifest,
        cancel: &impl Fn() -> bool,
    ) -> Result<bool> {
        let total = m.original.size;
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
        if let Some(quality) = m.quality.stream() {
            // No Range or append: these bytes come from a new encoder session.
            let part = files.join("video.part");
            if part.try_exists()? {
                fs::remove_file(&part)?;
            }
            if cancel() {
                return Ok(false);
            }
            let budget = {
                let _lock = self.reservations()?;
                self.free(
                    m.byte_limit,
                    m.location
                        .as_ref()
                        .map(|location| location.folder.as_path()),
                )?
                .0
                .saturating_add(m.size())
                .min(fs2::available_space(files)?)
            };
            match save_converted(
                &self.server,
                &fresh.item.id,
                &m.version,
                quality,
                source.duration,
                &part,
                budget,
                cancel,
            ) {
                Ok(Some((bytes, dimensions))) => {
                    m.converted_size = Some(bytes);
                    m.source_dimensions = dimensions;
                }
                result => {
                    let _ = fs::remove_file(part);
                    return result.map(|_| false);
                }
            }
        } else {
            m.source_dimensions = source.dimensions().or(m.source_dimensions);
            let path = match self.server.provider() {
                Provider::Jellyfin => format!("Items/{}/Download", fresh.item.id),
                Provider::Plex => {
                    let Some(VersionMedia::Single(path)) = &source.media else {
                        anyhow::bail!("This copy is not a single file");
                    };
                    format!("{path}?download=1")
                }
            };
            let part = files.join("video.part");
            let unsynced = dir.join("video-unsynced");
            let partial = match part.symlink_metadata() {
                Ok(metadata) => {
                    ensure!(metadata.is_file(), "Invalid download partial file");
                    metadata.len()
                }
                Err(error) if error.kind() == io::ErrorKind::NotFound => {
                    // A missing volume is not an absent partial. Do not erase
                    // its checkpoint while the storage folder is unavailable.
                    ensure!(files.metadata()?.is_dir(), "Invalid download folder");
                    0
                }
                Err(error) => return Err(error.into()),
            };
            let checkpoint = match fs::read(&unsynced) {
                Ok(bytes) => Some(bytes),
                Err(error) if error.kind() == io::ErrorKind::NotFound => None,
                Err(error) => return Err(error.into()),
            };
            // The prefix was synced before this attempt began. A crash or
            // failed append invalidates only the tail, not that verified work.
            // Empty markers from the earlier format conservatively mean zero.
            let mut offset = checkpoint.as_ref().map_or(partial, |bytes| {
                bytes
                    .as_slice()
                    .try_into()
                    .ok()
                    .map(u64::from_le_bytes)
                    .filter(|offset| *offset <= partial)
                    .unwrap_or(0)
            });
            if original.revision.is_none() || offset > total {
                offset = 0
            }
            if offset < partial {
                let out = File::options().write(true).open(&part)?;
                out.set_len(offset)?;
                out.sync_all()?;
            }
            // Retain the checkpoint until the output is opened and a new one
            // is persisted below. A disconnected volume can report no partial
            // and reconnect before the space/cancellation checks; its old tail
            // must not become trusted if this attempt exits before opening it.
            if checkpoint.is_some() && offset == total {
                fs::remove_file(&unsynced)?;
            }
            // Reclaim the discarded tail before asking whether the remainder
            // fits. Otherwise a restart can reject space its own partial holds.
            if fs2::available_space(files)? < total - offset {
                return Err(io::Error::from(io::ErrorKind::StorageFull).into());
            }
            if cancel() {
                return Ok(false);
            }
            if offset < total {
                let (length, mut body) =
                    crate::playback::download_range(&self.server, &path, offset, &cancel)?;
                ensure!(length == total, "Original size changed");
                let mut out = File::options()
                    .create(true)
                    .write(true)
                    .truncate(offset == 0)
                    .append(offset > 0)
                    .open(&part)?;
                ensure!(out.metadata()?.len() == offset, "Partial file changed");
                // A failed write or writeback leaves the last verified offset
                // behind. No new bytes become a resume point until sync succeeds.
                atomic_write(&unsynced, &offset.to_le_bytes())?;
                #[cfg(unix)]
                File::open(dir)?.sync_all()?;
                let mut write_failed = false;
                let copied = (|| -> Result<bool> {
                    while offset < total {
                        let buf = match body.chunk(&cancel) {
                            Ok(buf) => buf,
                            Err(error) if error.is::<crate::playback::DownloadStopped>() => {
                                return Ok(false);
                            }
                            Err(error) => return Err(error),
                        };
                        let n = buf.len();
                        ensure!(n != 0 && n as u64 <= total - offset, "Download interrupted");
                        if cancel() {
                            return Ok(false);
                        }
                        if let Err(error) = out.write_all(&buf[..n]) {
                            write_failed = true;
                            return Err(error.into());
                        }
                        offset += n as u64;
                    }
                    Ok(true)
                })();
                // Stop transport before a possibly slow or failed writeback.
                drop(body);
                if write_failed {
                    return copied;
                }
                out.sync_all()?;
                fs::remove_file(&unsynced)?;
                if !copied? {
                    return Ok(false);
                }
            }
            ensure!(size(&part) == total, "Incomplete download");
        }
        m.subtitles.clear();
        for sub in source.subtitles.iter().take(64) {
            if cancel() {
                return Ok(false);
            }
            if let Ok(bytes) = self.server.subtitle_bytes(sub)
                && bytes.len() <= 4 * 1024 * 1024
                && atomic_write(&files.join(format!("sub-{}", m.subtitles.len())), &bytes).is_ok()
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
        let files = m.files(&dir)?;
        ensure!(
            !dir.join("removing").exists() && m.ready(&files),
            "Download is not ready"
        );
        Journal::new(&self.data).overlay(&self.server, &mut m.details, true);
        let size = m.size();
        let final_credits = m.details.final_credits(m.details.item.duration);
        let item = m.details.item;
        let duration = item.duration;
        let start = position.unwrap_or(item.resume);
        Ok(Playback {
            item,
            duration,
            start: if start < duration { start } else { 0 },
            media: Media {
                server: self.server.clone(),
                origin: Origin::Local(files, size),
            },
            subtitles: m.subtitles,
            intro: m.details.intro.filter(|(a, b)| a < b && *b < duration),
            chapters: m
                .details
                .chapters
                .iter()
                .filter(|chapter| chapter.start < duration)
                .cloned()
                .map(|mut chapter| {
                    chapter.image = None;
                    chapter
                })
                .collect(),
            credits: m
                .details
                .credits
                .into_iter()
                .filter(|c| c.start < c.end && c.end <= duration)
                .collect(),
            final_credits,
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
            direct_stream: false,
            jellyfin_split: None,
        })
    }

    pub fn remove(&self, key: &str, generation: &str) -> Result<()> {
        let _lock = self.reservations()?;
        let (dir, copy) = self.read(key)?;
        ensure!(copy.generation() == generation, "This download has changed");
        if writing(&dir)? {
            // Only the writer may retire its slot once it has stopped using it.
            File::create(dir.join("removing"))?.sync_all()?;
            #[cfg(unix)]
            File::open(dir)?.sync_all()?;
            return Ok(());
        }
        self.retire(&dir, key)
    }

    /// Remove only the ready copies included in a confirmed selection. The caller
    /// presents the selection first; newly completed downloads are not included.
    pub fn remove_ready(&self, keys: &[(String, String)]) -> Result<usize> {
        let mut removed = 0;
        let mut failed = 0;
        let mut changed = 0;
        let mut seen = HashSet::new();
        for (key, generation) in keys.iter().filter(|pair| seen.insert(*pair)) {
            let result = (|| -> Result<bool> {
                let _lock = self.reservations()?;
                let (dir, copy) = match self.read(key) {
                    Ok(copy) => copy,
                    Err(error)
                        if error
                            .downcast_ref::<io::Error>()
                            .is_some_and(|e| e.kind() == io::ErrorKind::NotFound) =>
                    {
                        return Ok(false);
                    }
                    Err(error) => return Err(error),
                };
                if copy.generation() != *generation {
                    return Ok(false);
                }
                let files = copy.files(&dir)?;
                if dir.join("removing").exists() || writing(&dir)? || !copy.ready(&files) {
                    return Ok(false);
                }
                self.retire(&dir, key)?;
                Ok(true)
            })();
            match result {
                Ok(true) => removed += 1,
                Ok(false) => changed += 1,
                Err(_) => failed += 1,
            }
        }
        ensure!(
            failed == 0 && changed == 0,
            "Removed: {removed}. Changed or gone: {changed}. Failed: {failed}. Check the folder and retry."
        );
        Ok(removed)
    }

    // One same-directory rename commits removal. Never delete files from a live
    // key, or look up that key during cleanup: it may already be in use again.
    fn retire(&self, dir: &Path, key: &str) -> Result<()> {
        // Older versions allowed a second download to be stored inside this one.
        // Even renaming the parent would make the other copy unreachable.
        for entry in fs::read_dir(dir)? {
            let entry = entry?;
            if !entry.file_type()?.is_dir() {
                continue;
            }
            // A crash after deleting the inner manifest can leave its empty
            // directory. Only rmdir can atomically check that nothing remains.
            let name = entry.file_name();
            ensure!(
                name.to_str()
                    .and_then(|s| s.strip_prefix("Shelfskip-"))
                    .is_some_and(|s| Uuid::parse_str(s).is_ok_and(|id| id.to_string() == s)),
                "This download contains another folder. Move it first."
            );
            fs::remove_dir(entry.path()).context("This folder still contains another download")?;
        }
        let retired = self.dir.join(format!(".removed-{}-{key}", Uuid::new_v4()));
        fs::rename(dir, &retired)?;
        self.cleanup(&retired, key).context(
            "Download removed. Reconnect the folder and restart Shelfskip to finish cleanup.",
        )
    }

    fn cleanup(&self, retired: &Path, key: &str) -> Result<()> {
        #[cfg(unix)]
        File::open(&self.dir)?.sync_all()?;
        ensure!(
            retired.symlink_metadata()?.is_dir(),
            "Invalid download folder"
        );
        // Once index cleanup has started the manifest may already be gone.
        let mut empty = None;
        if retired.join("copy.json").try_exists()? {
            let copy = Manifest::read(retired, key)?;
            ensure!(copy.scope == self.server.scope(), "Wrong download viewer");
            if let Some(location) = copy.location {
                let files = location.path()?;
                if retired.join("started").try_exists()? || files.try_exists()? {
                    // Enumerate instead of ignoring NotFound: an unplugged drive
                    // must not look like 66 successful unlinks. Leave foreign files.
                    let owned = || -> Result<Vec<PathBuf>> {
                        let mut paths = Vec::new();
                        for entry in fs::read_dir(&files)? {
                            let entry = entry?;
                            let name = entry.file_name();
                            let name = name.to_string_lossy();
                            if matches!(&*name, "video" | "video.part")
                                || name.strip_prefix("sub-").is_some_and(|s| {
                                    s.parse::<u8>().is_ok_and(|i| i < 64 && i.to_string() == s)
                                })
                            {
                                paths.push(entry.path());
                            }
                        }
                        Ok(paths)
                    };
                    for file in owned()? {
                        fs::remove_file(file)?;
                    }
                    ensure!(owned()?.is_empty(), "Download folder changed");
                    #[cfg(unix)]
                    File::open(&files)?.sync_all()?;
                    empty = Some(files);
                }
            }
        }
        for entry in fs::read_dir(retired)? {
            fs::remove_file(entry?.path())?;
        }
        fs::remove_dir(retired)?;
        if let Some(files) = empty {
            let _ = fs::remove_dir(files);
        }
        Ok(())
    }

    fn reap(&self) -> Result<()> {
        let _lock = self.reservations()?;
        for entry in fs::read_dir(&self.dir)? {
            let entry = entry?;
            let name = entry.file_name();
            if let Some((id, key)) = name
                .to_string_lossy()
                .strip_prefix(".removed-")
                .and_then(|s| s.rsplit_once('-'))
                && Uuid::parse_str(id).is_ok()
                && key.len() == 64
                && key.bytes().all(|b| b.is_ascii_hexdigit())
            {
                // A disconnected volume must not stall other downloads.
                let _ = self.cleanup(&entry.path(), key);
            }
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
                        if recover {
                            copies.reap()?;
                        }
                        for row in copies.list()? {
                            if cancel.load(Ordering::Acquire) {
                                break;
                            }
                            if (matches!(row.state, CopyState::Queued | CopyState::Removing)
                                || recover && row.state == CopyState::Interrupted)
                                && let Err(e) = copies.transfer(&row.key, &cancel)
                                && copies.dir.join(&row.key).exists()
                            {
                                let title = row.item.label();
                                let message = if e
                                    .downcast_ref::<io::Error>()
                                    .is_some_and(|error| error.kind() == io::ErrorKind::StorageFull)
                                {
                                    format!("Couldn’t save {title}: the download folder is full")
                                } else {
                                    format!("Couldn’t save {title}")
                                };
                                let _ = errors.send(e.context(message));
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
        // A later reservation can fail after the first is already on disk.
        let result = self.store.queue(plan, count, limit);
        let wake = self.wake();
        result.and_then(|keys| wake.map(|()| keys))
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
            !dir.join("removing").exists() && !m.ready(&m.files(&dir)?),
            "This copy is no longer queued"
        );
        let marker = dir.join("paused");
        if pause {
            atomic_write(&dir.join("pause-generation"), Uuid::new_v4().as_bytes())?;
            // Publish the durable interruption before the removable marker.
            // Another process may resume as soon as it sees `paused`.
            #[cfg(unix)]
            File::open(&dir)?.sync_all()?;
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
