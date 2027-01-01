use serde_json::Value;
use shelfskip_core::atomic_write;
use std::{
    collections::BTreeMap,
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

#[derive(Default)]
pub(super) struct Navigation {
    file: PathBuf,
    pub(super) order: Vec<String>,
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
        let order = std::fs::read(&file)
            .ok()
            .and_then(|v| serde_json::from_slice(&v).ok())
            .unwrap_or_default();
        // Keep the existing sidebar file readable by older builds.
        let sorts = std::fs::read(file.with_extension("sorts.json"))
            .ok()
            .and_then(|v| serde_json::from_slice(&v).ok())
            .unwrap_or_default();
        Self {
            file,
            order,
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

    pub(super) fn reorder(&mut self, order: Vec<String>) {
        self.order = order;
        let _ = atomic_write(&self.file, &serde_json::to_vec(&self.order).unwrap());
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
