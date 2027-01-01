//! Library defaults. A manual playback choice never changes the saved profile.
mod tracks;
mod video;

pub use tracks::{Kind, Selection, Track, subtitle_language};
pub use video::{Shader, VideoPlan};

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::io::{self, ErrorKind, Write};
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
pub enum Provider {
    Plex,
    Jellyfin,
}

/// Opaque stable IDs, never tokens, server addresses or display names.
#[derive(Debug, Clone, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct LibraryKey {
    pub provider: Provider,
    pub account: String,
    pub server: String,
    pub library: String,
}

#[derive(Debug, Default, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum Subtitles {
    #[default]
    Auto,
    Off,
    Language(String),
}

#[derive(Debug, Default, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Profile {
    pub shader: Shader,
    pub audio: Option<String>,
    pub subtitles: Subtitles,
}

fn valid(key: &LibraryKey, profile: &Profile) -> bool {
    [&key.account, &key.server, &key.library]
        .iter()
        .all(|id| !id.is_empty() && id.trim() == **id && !id.contains(char::is_control))
        && profile.audio.iter().all(|s| tracks::language(s).is_some())
        && !matches!(&profile.subtitles, Subtitles::Language(s) if tracks::language(s).is_none())
}

/// One writer per preferences file. Open once and share across accounts.
#[derive(Debug)]
pub struct Store {
    path: PathBuf,
    entries: BTreeMap<LibraryKey, Profile>,
}

impl Store {
    pub fn open(path: impl AsRef<Path>) -> io::Result<Self> {
        let path = path.as_ref().to_owned();
        let rows: Vec<(LibraryKey, Profile)> = match std::fs::read(&path) {
            Ok(bytes) => serde_json::from_slice(&bytes)?,
            Err(e) if e.kind() == ErrorKind::NotFound => Vec::new(),
            Err(e) => return Err(e),
        };
        let mut entries = BTreeMap::new();
        for (key, profile) in rows {
            if !valid(&key, &profile) || entries.insert(key, profile).is_some() {
                return Err(io::Error::new(
                    ErrorKind::InvalidData,
                    "Invalid or duplicate library profile",
                ));
            }
        }
        Ok(Self { path, entries })
    }

    pub fn get(&self, key: &LibraryKey) -> Profile {
        self.entries.get(key).cloned().unwrap_or_default()
    }

    /// Saving the default removes only this library's entry.
    pub fn set(&mut self, key: LibraryKey, profile: Profile) -> io::Result<()> {
        if !valid(&key, &profile) {
            return Err(io::Error::new(
                ErrorKind::InvalidInput,
                "Invalid library ID or language",
            ));
        }
        let mut next = self.entries.clone();
        if profile == Profile::default() {
            next.remove(&key);
        } else {
            next.insert(key, profile);
        }
        replace(
            &self.path,
            &serde_json::to_vec(&next.iter().collect::<Vec<_>>())?,
        )?;
        self.entries = next;
        Ok(())
    }
}

fn replace(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let parent = path.parent().ok_or(ErrorKind::InvalidInput)?;
    std::fs::create_dir_all(parent)?;
    let mut file = tempfile::NamedTempFile::new_in(parent)?;
    file.write_all(bytes)?;
    file.as_file().sync_all()?;
    file.persist(path)?;
    Ok(())
}
