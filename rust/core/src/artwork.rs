//! Shared image sizing and storage. Call the blocking loaders on artwork workers.
use crate::{
    Item, RequestError, Server, atomic_write,
    cache::hash,
    identity::{id, send},
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use reqwest::Method;
use std::{
    fs::{self, File},
    io::{Read, Seek, Write},
    path::{Path, PathBuf},
    time::Duration,
};

const WIDTHS: [u32; 10] = [160, 240, 320, 480, 720, 960, 1280, 1920, 2560, 3840];
const MAX_IMAGE: u64 = 8 * 1024 * 1024;
const BUDGET: u64 = 512 * 1024 * 1024;
const RESERVE: u64 = 512 * 1024 * 1024;

#[derive(Clone, Copy)]
pub enum Artwork<'a> {
    Poster { id: &'a str, item: Option<&'a Item> },
    Backdrop { id: &'a str, item: Option<&'a Item> },
    Logo(&'a Item),
    Portrait(&'a str),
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
        let wide = matches!(self, Self::Backdrop { .. });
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
        }
    }
}

// A read-only or full volume must not block a host that can decode the response directly.
enum Image {
    Saved(PathBuf),
    Transient(Vec<u8>, anyhow::Error),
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
        match self.load_image(root, art, width, height)? {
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
        match self.load_image(root, art, width, height)? {
            Some(Image::Saved(path)) => image_bytes(File::open(path)?).map(Some),
            Some(Image::Transient(bytes, _)) => Ok(Some(bytes)),
            None => Ok(None),
        }
    }

    fn load_image(
        &self,
        root: &Path,
        art: Artwork<'_>,
        width: u32,
        height: u32,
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
        match self.fetch_image(art, logo.as_deref(), width, height) {
            Ok(bytes) => {
                let target = path(width);
                Ok(Some(match save(root, &target, &bytes) {
                    Ok(()) => Image::Saved(target),
                    Err(error) => Image::Transient(bytes, error),
                }))
            }
            Err(error) => {
                if matches!(
                    error.downcast_ref(),
                    Some(RequestError::Http(401 | 403 | 498))
                ) {
                    return Err(error);
                }
                // Do not relabel a stale, soft or pre-migration file as current and full size.
                let legacy = match art {
                    Artwork::Poster { id, .. } => Some(format!("{}-false", hash(id))),
                    Artwork::Backdrop { id, .. } => Some(format!("{}-true", hash(id))),
                    Artwork::Logo(_) => logo.map(|key| format!("logo-{}", hash(&key))),
                    Artwork::Portrait(_) => None,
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
        image_bytes(send(request.query(&sizes))?)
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
            )
        }
    }

    pub fn portrait(&self, key: &str) -> Result<Vec<u8>> {
        self.fetch_image(Artwork::Portrait(key), None, 240, 360)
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
fn save(root: &Path, path: &Path, bytes: &[u8]) -> Result<()> {
    fs::create_dir_all(root)?;
    let mut usage = File::options()
        .create(true)
        .truncate(false)
        .read(true)
        .write(true)
        .open(root.join("art.bytes"))?;
    usage.lock()?;
    let mut count = [0; 8];
    let mut used = if usage.read_exact(&mut count).is_ok() {
        u64::from_le_bytes(count)
    } else {
        u64::MAX
    };
    let add = bytes.len() as u64;
    let free = fs2::available_space(root)?;
    if used.saturating_add(add) > BUDGET || free < RESERVE + add {
        let mut files = Vec::new();
        used = 0;
        for provider in ["Jellyfin", "Plex"] {
            let dir = root.join(provider);
            if !dir.exists() {
                continue;
            }
            ensure!(dir.symlink_metadata()?.is_dir(), "Invalid cache directory");
            for scope in fs::read_dir(dir)? {
                let scope = scope?;
                if !scope.file_type()?.is_dir() || !is_digest(&scope.file_name().to_string_lossy())
                {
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
                    used = used.saturating_add(info.len());
                }
            }
        }
        if used.saturating_add(add) > BUDGET || free < RESERVE + add {
            // Evict in batches, oldest first. Never touch snapshots, downloads or other files.
            let target = (BUDGET - BUDGET / 8)
                .min(used.saturating_sub((RESERVE + add).saturating_sub(free)));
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
            used.saturating_add(add) <= BUDGET && fs2::available_space(root)? >= RESERVE + add,
            "Artwork cache is full"
        );
    }
    usage.rewind()?;
    usage.write_all(&(used + add).to_le_bytes())?;
    atomic_write(path, bytes)
}

fn is_digest(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit())
}
