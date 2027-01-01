//! Local library choices shared by the GTK and Windows views.
use serde_json::Value;
use std::collections::HashSet;

pub const DURATION: &[(&str, &str)] = &[
    ("short", "Under an hour"),
    ("medium", "1–2 hours"),
    ("long", "Over 2 hours"),
];

pub const STATUS: &[(&str, &str)] = &[
    ("unwatched", "Unwatched"),
    ("watched", "Watched"),
    ("downloaded", "Downloaded"),
    ("progress", "In progress"),
];

pub fn ready_ids(copies: &[Value]) -> HashSet<String> {
    copies
        .iter()
        .filter(|c| c["state"] == "Ready")
        .flat_map(|c| [c["item"]["id"].as_str(), c["item"]["series"].as_str()])
        .flatten()
        .map(str::to_owned)
        .collect()
}
