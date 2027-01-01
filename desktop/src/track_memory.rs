//! Track choices belong to one signed-in viewer on one server.
use anyhow::Result;
use serde::{Deserialize, Serialize};
use shelfskip_core::{Server, atomic_write, profiles::Subtitles};
use std::{collections::BTreeMap, io::ErrorKind, path::Path, sync::Mutex};

#[derive(Clone, Debug, PartialEq, Eq, Deserialize, Serialize)]
pub(crate) struct AudioTrack {
    pub id: i64,
    pub language: Option<String>,
    pub codec: Option<String>,
    pub channels: Option<String>,
    pub label: Option<String>,
    pub roles: [bool; 4],
}

#[derive(Default, Deserialize, Serialize)]
#[serde(default)]
pub(crate) struct TrackMemory {
    pub titles: BTreeMap<String, AudioTrack>,
    pub series_audio: BTreeMap<String, String>,
    pub series_subtitles: BTreeMap<String, Subtitles>,
}

impl TrackMemory {
    pub fn read(data: &Path, server: &Server) -> Result<Self> {
        let path = data
            .join("track-choices")
            .join(server.scope())
            .with_extension("json");
        match std::fs::read(path) {
            Ok(bytes) => Ok(serde_json::from_slice(&bytes)?),
            Err(e) if e.kind() == ErrorKind::NotFound => Ok(Self::default()),
            Err(e) => Err(e.into()),
        }
    }

    pub fn change(data: &Path, server: &Server, edit: impl FnOnce(&mut Self)) -> Result<()> {
        // The two server workers can share the same data directory.
        static WRITES: Mutex<()> = Mutex::new(());
        let _guard = WRITES.lock().unwrap();
        let mut remembered = Self::read(data, server)?;
        edit(&mut remembered);
        let path = data
            .join("track-choices")
            .join(server.scope())
            .with_extension("json");
        atomic_write(&path, &serde_json::to_vec(&remembered)?)
    }
}
