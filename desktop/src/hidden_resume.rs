//! Device-local Jellyfin Continue Watching removals, scoped to a server and viewer.
use shelfskip_core::Item;
use std::{collections::BTreeMap, path::Path};

const FILE: &str = "hidden-resume.json";
const MAX_REMOVED: usize = 100;

// A vector preserves removal order, including when a card is removed again.
type Removals = Vec<(String, i64)>;

#[derive(Default, serde::Serialize, serde::Deserialize)]
struct Saved {
    viewers: BTreeMap<String, Removals>,
}

/// Use `Server::scope()` for `viewer`. Pass the same data directory used by desktop settings.
/// Read errors other than a missing file are returned rather than overwriting saved removals.
pub struct HiddenResume;

impl HiddenResume {
    fn read(data: &Path) -> anyhow::Result<Saved> {
        match std::fs::read(data.join(FILE)) {
            Ok(bytes) => Ok(serde_json::from_slice(&bytes)?),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(Saved::default()),
            Err(e) => Err(e.into()),
        }
    }

    /// Filter only a Continue Watching list; other Home lists must not be passed here.
    pub fn kept(data: &Path, viewer: &str, items: &mut Vec<Item>) -> anyhow::Result<()> {
        let saved = Self::read(data)?;
        if let Some(removed) = saved.viewers.get(viewer).filter(|r| !r.is_empty()) {
            items.retain(|item| keeps(Some(removed), item));
        }
        Ok(())
    }

    /// Hide an item at its current last-played timestamp, retaining the latest 100 removals.
    pub fn without(data: &Path, viewer: &str, id: &str, last_played: i64) -> anyhow::Result<()> {
        let mut saved = Self::read(data)?;
        let removed = saved.viewers.entry(viewer.to_owned()).or_default();
        removed.retain(|(key, _)| key != id);
        removed.push((id.to_owned(), last_played));
        if removed.len() > MAX_REMOVED {
            removed.drain(..removed.len() - MAX_REMOVED);
        }
        shelfskip_core::atomic_write(&data.join(FILE), &serde_json::to_vec(&saved)?)
    }

    /// Explicitly restore an item, regardless of its last-played timestamp.
    pub fn with(data: &Path, viewer: &str, id: &str) -> anyhow::Result<()> {
        let mut saved = Self::read(data)?;
        if let Some(removed) = saved.viewers.get_mut(viewer) {
            removed.retain(|(key, _)| key != id);
        }
        shelfskip_core::atomic_write(&data.join(FILE), &serde_json::to_vec(&saved)?)
    }
}

fn keeps(removed: Option<&Removals>, item: &Item) -> bool {
    removed
        .and_then(|entries| entries.iter().find(|(id, _)| id == &item.id))
        .is_none_or(|(_, at)| item.last_played.unwrap_or(0) > *at)
}
