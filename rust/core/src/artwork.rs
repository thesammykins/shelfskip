//! Shared image sizing and storage. Call the blocking loaders on artwork workers.
use crate::{
    Item, RequestError, Server, atomic_write,
    cache::hash,
    identity::{REQUEST_TIMEOUT, id, send},
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use base64::{Engine, engine::general_purpose::STANDARD};
use reqwest::Method;
use std::{
    fs::{self, File},
    io::{Read, Seek, Write},
    path::{Path, PathBuf},
    time::{Duration, Instant},
};

const WIDTHS: [u32; 10] = [160, 240, 320, 480, 720, 960, 1280, 1920, 2560, 3840];
const MAX_IMAGE: u64 = 8 * 1024 * 1024;
const BUDGET: u64 = 512 * 1024 * 1024;
const RESERVE: u64 = 512 * 1024 * 1024;

pub(crate) fn retry_artwork<T>(get: impl Fn(Duration) -> Result<T>) -> Result<T> {
    let started = Instant::now();
    let backoff = Duration::from_millis(160);
    let result = get(REQUEST_TIMEOUT);
    if matches!(
        result.as_ref().err().and_then(|e| e.downcast_ref()),
        Some(RequestError::Unavailable | RequestError::Http(408 | 500..=599))
    ) && let Some(remaining) = REQUEST_TIMEOUT.checked_sub(started.elapsed() + backoff)
        && !remaining.is_zero()
    {
        // A brief interruption should not become a missing image in a host's memory cache.
        // Try once within the request's timeout budget; don't retry rate limits.
        std::thread::sleep(backoff);
        return get(remaining.min(Duration::from_secs(5)));
    }
    result
}

#[derive(Clone, Copy)]
pub enum Artwork<'a> {
    Poster {
        id: &'a str,
        item: Option<&'a Item>,
    },
    Backdrop {
        id: &'a str,
        item: Option<&'a Item>,
    },
    Logo(&'a Item),
    Portrait(&'a str),
    Chapter {
        id: &'a str,
        index: usize,
        revision: &'a str,
    },
}

fn shape(wide: bool, logo: bool) -> (u32, u32) {
    if logo {
        (720, 224)
    } else if wide {
        (16, 9)
    } else {
        (2, 3)
    }
}

/// Android's ArtworkSizer.enoughFor, in physical pixels. Tall crops need extra width.
/// Use the result for coalescing; pass the original dimensions to the loaders.
pub fn artwork_width(wide: bool, logo: bool, width: u32, height: u32) -> u32 {
    let (w, h) = shape(wide, logo);
    let drawn = (width as f32).max((height as f32 * w as f32 / h as f32).ceil());
    let target = (drawn * 1.5)
        .min(960f32.max(drawn * 1.1))
        .min(1280f32.max(drawn));
    WIDTHS
        .into_iter()
        .find(|&n| n as f32 >= target)
        .unwrap_or(3840)
}

impl Artwork<'_> {
    fn size(self, width: u32, height: u32) -> (u32, u32) {
        let wide = matches!(self, Self::Backdrop { .. } | Self::Chapter { .. });
        let logo = matches!(self, Self::Logo(_));
        let width = artwork_width(wide, logo, width, height);
        let (w, h) = shape(wide, logo);
        (width, (width * h).div_ceil(w))
    }

    fn revision(&self) -> Option<&str> {
        match *self {
            Self::Poster { id, item: Some(i) } if id == i.poster.as_deref().unwrap_or(&i.id) => {
                i.poster_revision.as_deref()
            }
            Self::Backdrop { id, item: Some(i) } if id == i.id => i.backdrop_revision.as_deref(),
            Self::Logo(i) => i.logo.as_deref(),
            Self::Portrait(key) => Some(key),
            Self::Chapter { revision, .. } => Some(revision),
            _ => None,
        }
    }

    fn family(self, logo: Option<&str>) -> String {
        match self {
            Self::Poster { id, .. } => hash(&format!(
                "poster:{id}:{}",
                self.revision().unwrap_or_default()
            )),
            Self::Backdrop { id, .. } => hash(&format!(
                "backdrop:{id}:{}",
                self.revision().unwrap_or_default()
            )),
            Self::Logo(i) => match logo.or(i.logo.as_deref()) {
                Some(key) => hash(&format!("logo:{key}")),
                None => hash(&format!(
                    "missing-logo:{}",
                    i.series.as_ref().unwrap_or(&i.id)
                )),
            },
            Self::Portrait(key) => hash(&format!("portrait:{key}")),
            Self::Chapter {
                id,
                index,
                revision,
            } => hash(&format!("chapter:{id}:{index}:{revision}")),
        }
    }
}

// A read-only or full volume must not block a host that can decode the response directly.
pub enum Image {
    Saved(PathBuf),
    Transient(Vec<u8>, anyhow::Error),
}

impl Image {
    pub fn inline(bytes: &[u8]) -> String {
        STANDARD.encode(bytes)
    }
    pub fn decode_inline(data: &str) -> Option<Vec<u8>> {
        STANDARD.decode(data).ok()
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub enum SavedArtwork {
    #[default]
    Library,
    Home,
    None,
}

/// Capture the generation before starting a request, including queued work.
#[derive(Clone, Copy)]
pub struct ArtworkPolicy {
    generation: u64,
    limit: u64,
    ahead: bool,
}

impl ArtworkPolicy {
    pub fn new(root: &Path, choice: SavedArtwork, home: bool, ahead: bool) -> Self {
        let limit = match choice {
            SavedArtwork::Library => BUDGET,
            SavedArtwork::Home if home && !ahead => BUDGET / 8,
            _ => 0,
        };
        Self {
            generation: generation(root),
            limit,
            ahead,
        }
    }

    pub fn has_room(self, root: &Path) -> bool {
        self.limit > 0
            && generation(root) == self.generation
            && artwork_bytes(root) < self.limit * 7 / 8
            && fs2::available_space(root).is_ok_and(|free| free >= RESERVE + MAX_IMAGE)
    }

    pub fn stamp(self) -> [u8; 8] {
        self.generation.to_le_bytes()
    }
}

fn generation(root: &Path) -> u64 {
    fs::read(root.join("art.generation"))
        .ok()
        .and_then(|v| v.try_into().ok())
        .map(u64::from_le_bytes)
        .unwrap_or(0)
}

pub fn artwork_bytes(root: &Path) -> u64 {
    let mut bytes = [0; 8];
    File::open(root.join("art.bytes"))
        .and_then(|mut f| f.read_exact(&mut bytes))
        .map(|_| u64::from_le_bytes(bytes))
        .unwrap_or(0)
}

impl Server {
    /// A memory key, not a filename. Never queries the server or waits for a logo lookup.
    pub fn image_cache_key(&self, art: Artwork<'_>, width: u32, height: u32) -> String {
        let (width, _) = art.size(width, height);
        hash(&format!("{}/{}/{width}", self.scope(), art.family(None)))
    }

    /// Returns the actual file, which can be a larger variant or an offline fallback.
    /// Hosts should open it promptly. An absent logo is not a broken image.
    pub fn cached_image_path(
        &self,
        root: &Path,
        art: Artwork<'_>,
        width: u32,
        height: u32,
    ) -> Result<Option<PathBuf>> {
        match self.load_image(
            root,
            art,
            width,
            height,
            ArtworkPolicy::new(root, SavedArtwork::Library, false, false),
        )? {
            Some(Image::Saved(path)) => Ok(Some(path)),
            Some(Image::Transient(_, error)) => Err(error),
            None => Ok(None),
        }
    }

    pub fn cached_image(
        &self,
        root: &Path,
        art: Artwork<'_>,
        width: u32,
        height: u32,
    ) -> Result<Option<Vec<u8>>> {
        match self.load_image(
            root,
            art,
            width,
            height,
            ArtworkPolicy::new(root, SavedArtwork::Library, false, false),
        )? {
            Some(Image::Saved(path)) => image_bytes(File::open(path)?).map(Some),
            Some(Image::Transient(bytes, _)) => Ok(Some(bytes)),
            None => Ok(None),
        }
    }

    pub fn load_image(
        &self,
        root: &Path,
        art: Artwork<'_>,
        width: u32,
        height: u32,
        policy: ArtworkPolicy,
    ) -> Result<Option<Image>> {
        let logo = if let Artwork::Logo(item) = art {
            let Some(key) = self.logo_key(item)? else {
                return Ok(None);
            };
            Some(key)
        } else {
            None
        };
        let dir = root.join(self.scope()).join("art");
        let family = art.family(logo.as_deref());
        let path = |n: u32| dir.join(format!("{family}-{n}"));
        let (width, height) = art.size(width, height);
        let mut stale = None;
        for n in WIDTHS.into_iter().filter(|&n| n >= width) {
            let p = path(n);
            if let Some(info) = cached_file(&p) {
                if logo.is_some()
                    || art.revision().is_some()
                    || info
                        .modified()?
                        .elapsed()
                        .is_ok_and(|age| age < Duration::from_secs(86400))
                {
                    return Ok(Some(Image::Saved(p)));
                }
                stale = Some(p);
            }
        }
        match retry_artwork(|timeout| {
            self.fetch_image(art, logo.as_deref(), width, height, timeout)
        }) {
            Ok(bytes) => {
                let target = path(width);
                Ok(Some(match save(root, &target, &bytes, policy) {
                    Ok(()) => Image::Saved(target),
                    Err(error) => Image::Transient(bytes, error),
                }))
            }
            Err(error) => {
                if matches!(
                    error.downcast_ref(),
                    Some(
                        RequestError::Http(401 | 403 | 498)
                            | RequestError::ViewerChanged
                            | RequestError::LinkRequired
                    )
                ) {
                    return Err(error);
                }
                // Do not relabel a stale, soft or pre-migration file as current and full size.
                let legacy = match art {
                    Artwork::Poster { id, .. } => Some(format!("{}-false", hash(id))),
                    Artwork::Backdrop { id, .. } => Some(format!("{}-true", hash(id))),
                    Artwork::Logo(_) => logo.map(|key| format!("logo-{}", hash(&key))),
                    Artwork::Portrait(_) | Artwork::Chapter { .. } => None,
                };
                stale
                    .into_iter()
                    .chain(WIDTHS.into_iter().rev().filter(|&n| n < width).map(path))
                    .chain(legacy.map(|name| dir.join(name)))
                    .find(|p| cached_file(p).is_some())
                    .map(|p| Some(Image::Saved(p)))
                    .ok_or(error)
            }
        }
    }

    fn fetch_image(
        &self,
        art: Artwork<'_>,
        logo: Option<&str>,
        width: u32,
        height: u32,
        timeout: Duration,
    ) -> Result<Vec<u8>> {
        let request = match (self.provider(), art) {
            (Provider::Plex, Artwork::Logo(_)) => self.plex_logo(logo.context("Missing logo")?)?,
            (Provider::Jellyfin, Artwork::Logo(_)) => {
                self.jellyfin_logo(logo.context("Missing logo")?)?
            }
            (Provider::Plex, Artwork::Portrait(key)) => self.plex_portrait(key)?,
            (Provider::Jellyfin, Artwork::Portrait(key)) => {
                let (person, tag) = key.split_once(':').context("Invalid portrait")?;
                self.request(
                    Method::GET,
                    &format!("Items/{}/Images/Primary", id(person)?),
                )?
                .query(&[("tag", id(tag)?), ("format", "Jpg")])
            }
            (
                Provider::Jellyfin,
                Artwork::Chapter {
                    id: key,
                    index,
                    revision,
                },
            ) => self
                .request(
                    Method::GET,
                    &format!("Items/{}/Images/Chapter/{index}", id(key)?),
                )?
                .query(&[("tag", id(revision)?), ("format", "Jpg")]),
            (Provider::Plex, Artwork::Chapter { .. }) => anyhow::bail!("No chapter picture"),
            (provider, Artwork::Poster { id: key, .. } | Artwork::Backdrop { id: key, .. }) => {
                id(key)?;
                let wide = matches!(art, Artwork::Backdrop { .. });
                match provider {
                    Provider::Plex => {
                        let kind = if wide { "art" } else { "thumb" };
                        let default = format!("/library/metadata/{key}/{kind}");
                        let source = art
                            .revision()
                            .filter(|s| {
                                s.starts_with("/library/metadata/") && crate::plex::local_image(s)
                            })
                            .unwrap_or(&default);
                        self.request(
                            Method::GET,
                            "photo/:/transcode?minSize=1&upscale=0&format=jpeg",
                        )?
                        .query(&[("url", source)])
                    }
                    Provider::Jellyfin => {
                        let kind = if wide { "Backdrop/0" } else { "Primary" };
                        self.request(
                            Method::GET,
                            &format!("Items/{key}/Images/{kind}?format=Jpg"),
                        )?
                        .query(&[("tag", art.revision())])
                    }
                }
            }
        };
        let sizes = match self.provider() {
            Provider::Plex => [("width", width), ("height", height)],
            Provider::Jellyfin => [("maxWidth", width), ("maxHeight", height)],
        };
        let response = send(request.query(&sizes).timeout(timeout))?;
        image_bytes(response).map_err(|e| {
            if e.is::<std::io::Error>() {
                e.context(RequestError::Unavailable)
            } else {
                e
            }
        })
    }

    pub fn artwork(&self, item: &str, wide: bool) -> Result<Vec<u8>> {
        if wide {
            self.fetch_image(
                Artwork::Backdrop {
                    id: item,
                    item: None,
                },
                None,
                1080,
                540,
                REQUEST_TIMEOUT,
            )
        } else {
            self.fetch_image(
                Artwork::Poster {
                    id: item,
                    item: None,
                },
                None,
                368,
                552,
                REQUEST_TIMEOUT,
            )
        }
    }

    pub fn portrait(&self, key: &str) -> Result<Vec<u8>> {
        self.fetch_image(Artwork::Portrait(key), None, 240, 360, REQUEST_TIMEOUT)
    }

    pub fn cached_logo(&self, root: &Path, item: &Item) -> Result<Option<Vec<u8>>> {
        self.cached_image(root, Artwork::Logo(item), 720, 224)
    }

    pub fn cached_artwork(&self, root: &Path, id: &str, wide: bool) -> Result<Vec<u8>> {
        let result = if wide {
            self.cached_image(root, Artwork::Backdrop { id, item: None }, 1080, 540)
        } else {
            self.cached_image(root, Artwork::Poster { id, item: None }, 368, 552)
        };
        result?.context("Missing artwork")
    }
}

fn image_header(b: &[u8]) -> bool {
    b.starts_with(&[0xff, 0xd8, 0xff])
        || b.starts_with(b"\x89PNG\r\n\x1a\n")
        || (b.starts_with(b"RIFF") && b.get(8..12) == Some(b"WEBP"))
}

fn image_bytes(input: impl Read) -> Result<Vec<u8>> {
    let mut bytes = Vec::new();
    input.take(MAX_IMAGE + 1).read_to_end(&mut bytes)?;
    ensure!(
        bytes.len() as u64 <= MAX_IMAGE && bytes.len() >= 12 && image_header(&bytes),
        "Invalid artwork"
    );
    Ok(bytes)
}

fn cached_file(path: &Path) -> Option<fs::Metadata> {
    let info = path.symlink_metadata().ok()?;
    if !info.is_file() || !(12..=MAX_IMAGE).contains(&info.len()) {
        return None;
    }
    let mut header = [0; 12];
    File::open(path).ok()?.read_exact(&mut header).ok()?;
    image_header(&header).then_some(info)
}

// Reserve space before publishing. The shared counter avoids walking the library for each
// poster. A failed write can only overcount; the next trim measures the files again.
fn locked_usage(root: &Path) -> Result<File> {
    fs::create_dir_all(root)?;
    let usage = File::options()
        .create(true)
        .truncate(false)
        .read(true)
        .write(true)
        .open(root.join("art.bytes"))?;
    usage.lock()?;
    Ok(usage)
}

pub fn clear_artwork(root: &Path) -> Result<()> {
    resize_artwork(root, 0)
}

impl SavedArtwork {
    pub fn apply(self, root: &Path) -> Result<()> {
        resize_artwork(
            root,
            match self {
                Self::Library => BUDGET,
                Self::Home => BUDGET / 8,
                Self::None => 0,
            },
        )
    }
}

fn resize_artwork(root: &Path, limit: u64) -> Result<()> {
    let mut usage = locked_usage(root)?;
    atomic_write(
        &root.join("art.generation"),
        &generation(root).wrapping_add(1).to_le_bytes(),
    )?;
    let mut files = artwork_files(root)?;
    let mut remaining: u64 = files.iter().map(|f| f.2).sum();
    files.sort_unstable();
    for (_, file, len) in files {
        if remaining <= limit {
            break;
        }
        if fs::remove_file(file).is_ok() {
            remaining -= len;
        }
    }
    usage.write_all(&remaining.to_le_bytes())?;
    ensure!(
        remaining <= limit,
        "Some saved artwork could not be removed"
    );
    Ok(())
}

fn save(root: &Path, path: &Path, bytes: &[u8], policy: ArtworkPolicy) -> Result<()> {
    let limit = policy.limit;
    ensure!(limit > 0, "Display only");
    let mut usage = locked_usage(root)?;
    ensure!(generation(root) == policy.generation, "Artwork cleared");
    let mut count = [0; 8];
    let mut used = if usage.read_exact(&mut count).is_ok() {
        u64::from_le_bytes(count)
    } else {
        u64::MAX
    };
    let add = bytes.len() as u64;
    let free = fs2::available_space(root)?;
    if policy.ahead && used != u64::MAX {
        ensure!(
            used.saturating_add(add) <= limit * 7 / 8 && free >= RESERVE + add,
            "Prefetch budget reached"
        );
    }
    if used.saturating_add(add) > limit || free < RESERVE + add {
        let mut files = artwork_files(root)?;
        used = files.iter().map(|f| f.2).sum();
        if used.saturating_add(add) > limit || free < RESERVE + add {
            ensure!(!policy.ahead, "Prefetch budget reached");
            let target =
                (limit - limit / 8).min(used.saturating_sub((RESERVE + add).saturating_sub(free)));
            files.sort_unstable();
            for (_, file, len) in files {
                if used <= target {
                    break;
                }
                if fs::remove_file(file).is_ok() {
                    used -= len;
                }
            }
        }
        ensure!(
            used.saturating_add(add) <= limit && fs2::available_space(root)? >= RESERVE + add,
            "Artwork cache is full"
        );
    }
    let previous = path
        .symlink_metadata()
        .ok()
        .filter(|m| m.is_file())
        .map_or(0, |m| m.len());
    usage.rewind()?;
    usage.write_all(&(used.saturating_sub(previous) + add).to_le_bytes())?;
    atomic_write(path, bytes)
}

fn artwork_files(root: &Path) -> Result<Vec<(std::time::SystemTime, PathBuf, u64)>> {
    let mut files = Vec::new();
    for provider in ["Jellyfin", "Plex"] {
        let dir = root.join(provider);
        if !dir.exists() {
            continue;
        }
        ensure!(dir.symlink_metadata()?.is_dir(), "Invalid cache directory");
        for scope in fs::read_dir(dir)? {
            let scope = scope?;
            if !scope.file_type()?.is_dir() || !is_digest(&scope.file_name().to_string_lossy()) {
                continue;
            }
            let art = scope.path().join("art");
            if !art.exists() || !art.symlink_metadata()?.is_dir() {
                continue;
            }
            for entry in fs::read_dir(art)? {
                let entry = entry?;
                let name = entry.file_name();
                let name = name.to_string_lossy();
                let Some((prefix, suffix)) = name.split_once('-') else {
                    continue;
                };
                if !(is_digest(prefix)
                    && (matches!(suffix, "true" | "false")
                        || suffix.parse::<u32>().is_ok_and(|n| WIDTHS.contains(&n)))
                    || prefix == "logo" && is_digest(suffix))
                {
                    continue;
                }
                let info = entry.metadata()?;
                if !info.is_file() {
                    continue;
                }
                files.push((info.modified()?, entry.path(), info.len()));
            }
        }
    }
    Ok(files)
}

fn is_digest(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit())
}
