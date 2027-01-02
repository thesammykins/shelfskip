use serde::{Deserialize, Serialize};
use serde_json::Value;
use shelfskip_core::atomic_write;
use std::{
    collections::{BTreeMap, BTreeSet},
    path::{Path, PathBuf},
};

pub(super) const SORT: [(&str, &str); 12] = [
    ("Title", "Title A–Z"),
    ("Reverse", "Title Z–A"),
    ("Newest", "Date added ↓"),
    ("Year", "Year ↓"),
    ("ReleaseDate", "Release date ↓"),
    ("Newest:ascending", "Date added ↑"),
    ("Year:ascending", "Year ↑"),
    ("ReleaseDate:ascending", "Release date ↑"),
    ("Rating", "Rating ↓"),
    ("Rating:ascending", "Rating ↑"),
    ("LastWatched", "Last watched ↓"),
    ("LastWatched:ascending", "Last watched ↑"),
];

#[derive(Clone, Debug, Default, Deserialize, PartialEq, Serialize)]
#[serde(default)]
pub(super) struct Sidebar {
    pub(super) order: Vec<String>,
    hidden: BTreeSet<String>,
}

impl Sidebar {
    pub(super) fn group(id: &str) -> u8 {
        match id {
            "home" => 0,
            "resume" | "watchlist" | "downloads" | "live" | "together" => 1,
            id if id.starts_with("lib:") => 2,
            _ => 3,
        }
    }

    pub(super) fn rank(&self, id: &str) -> (u8, usize) {
        (
            Self::group(id),
            self.order
                .iter()
                .position(|key| key == id)
                .unwrap_or(usize::MAX),
        )
    }

    pub(super) fn shown(&self, id: &str, watchlist: bool) -> bool {
        match id {
            "home" => true,
            "watchlist" => watchlist,
            _ => !self.hidden.contains(id),
        }
    }
}

#[derive(Default)]
pub(super) struct Navigation {
    file: PathBuf,
    pub(super) sidebar: Sidebar,
    sorts: BTreeMap<String, Value>,
    pub(super) denied: bool,
    pub(super) replacement: Option<u64>,
    pub(super) progress_changed: bool,
}

impl Navigation {
    pub(super) fn open(data: &Path, viewer: &Value) -> Self {
        let scope = viewer["scope"].as_str().unwrap_or_default();
        let file = data.join(format!(
            "navigation-{}.json",
            scope
                .chars()
                .filter(char::is_ascii_alphanumeric)
                .take(100)
                .collect::<String>()
        ));
        let sidebar = std::fs::read(file.with_extension("sidebar.json"))
            .ok()
            .and_then(|v| serde_json::from_slice(&v).ok())
            .unwrap_or_else(|| Sidebar {
                // Import the original order on the first customization. Do not rewrite it.
                order: std::fs::read(&file)
                    .ok()
                    .and_then(|v| serde_json::from_slice(&v).ok())
                    .unwrap_or_default(),
                ..Sidebar::default()
            });
        let sorts = std::fs::read(file.with_extension("sorts.json"))
            .ok()
            .and_then(|v| serde_json::from_slice(&v).ok())
            .unwrap_or_default();
        Self {
            file,
            sidebar,
            sorts,
            denied: viewer["denied"] == true,
            replacement: None,
            progress_changed: false,
        }
    }

    pub(super) fn take_progress_refresh(&mut self, page: &str, busy: bool) -> bool {
        !busy
            && std::mem::take(&mut self.progress_changed)
            && !self.denied
            && matches!(page, "home" | "resume" | "next_up" | "details")
    }

    pub(super) fn accepts_catalogue(
        &mut self,
        event: &Value,
        request: u64,
        commands: &str,
    ) -> bool {
        // The host only delivers the current viewer's reads. A refusal still
        // applies if Ctrl+K was closed and reopened while the read was in flight.
        if event["status"] == 403 || event["reason"] == "viewer_changed" {
            self.denied = true;
            self.replacement = event["replacement_request"]
                .as_u64()
                .filter(|r| *r == request);
        } else if event["request"] != request && event["request"] != commands {
            return false;
        } else if event["cached"] == false
            && (event["event"] == "home"
                || event["replacement"] == true
                    && self.replacement.is_some()
                    && event["request"].as_u64() == self.replacement)
        {
            self.replacement = None;
            self.denied = false;
        }
        !self.denied
    }

    pub(super) fn set_sidebar(&mut self, sidebar: Sidebar) {
        self.sidebar = sidebar;
        let _ = atomic_write(
            &self.file.with_extension("sidebar.json"),
            &serde_json::to_vec(&self.sidebar).unwrap(),
        );
    }

    pub(super) fn set_shown(&mut self, id: &str, shown: bool) {
        if matches!(id, "home" | "watchlist") {
            return;
        }
        let mut sidebar = self.sidebar.clone();
        if shown {
            sidebar.hidden.remove(id);
        } else {
            sidebar.hidden.insert(id.to_owned());
        }
        if sidebar != self.sidebar {
            self.set_sidebar(sidebar);
        }
    }

    pub(super) fn move_shortcut(
        &mut self,
        ids: &[&str],
        id: &str,
        target: &str,
        watchlist: bool,
    ) -> bool {
        let group = Sidebar::group(id);
        if group == 0 || group != Sidebar::group(target) || id == target {
            return false;
        }
        let mut sidebar = self.sidebar.clone();
        // Reorder just the visible members, leaving hidden shortcuts and IDs
        // absent from this server response where they were.
        let mut order: Vec<_> = ids.iter().map(|id| (*id).to_owned()).collect();
        for (index, key) in sidebar.order.iter().enumerate() {
            if !ids.contains(&key.as_str()) {
                order.insert(index.min(order.len()), key.clone());
            }
        }
        let slots: Vec<_> = order
            .iter()
            .enumerate()
            .filter(|(_, key)| {
                Sidebar::group(key) == group
                    && ids.contains(&key.as_str())
                    && sidebar.shown(key, watchlist)
            })
            .map(|(index, _)| index)
            .collect();
        let mut keys: Vec<_> = slots.iter().map(|&index| order[index].clone()).collect();
        let (Some(from), Some(to)) = (
            keys.iter().position(|key| key == id),
            keys.iter().position(|key| key == target),
        ) else {
            return false;
        };
        let key = keys.remove(from);
        keys.insert(to, key);
        for (slot, key) in slots.into_iter().zip(keys) {
            order[slot] = key;
        }
        sidebar.order = order;
        self.set_sidebar(sidebar);
        true
    }

    pub(super) fn sort(&self, library: &str) -> usize {
        self.sorts
            .get(library)
            .and_then(|tag| SORT.iter().position(|(name, _)| tag == *name))
            .unwrap_or_default()
    }

    pub(super) fn set_sort(&mut self, library: &str, index: usize) {
        self.sorts.insert(library.into(), SORT[index].0.into());
        let _ = atomic_write(
            &self.file.with_extension("sorts.json"),
            &serde_json::to_vec(&self.sorts).unwrap(),
        );
    }
}
