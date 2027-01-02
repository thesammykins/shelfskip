#[path = "../../../desktop/windows/library/navigation.rs"]
mod navigation;

use navigation::{Navigation, SORT, Sidebar};
use serde_json::json;
use std::{io, path::PathBuf};

const IDS: [&str; 8] = [
    "home",
    "resume",
    "watchlist",
    "downloads",
    "lib:films",
    "lib:tv",
    "lib:b:tv",
    "favorites",
];

fn main() -> io::Result<()> {
    let root = PathBuf::from(std::env::args_os().nth(1).unwrap());
    let mut run = 0;
    let mut viewer = 0;
    let mut nav = Navigation::default();
    let mut reset = None;
    for line in io::stdin().lines() {
        let op = line?;
        let mut moved = None;
        if op == "reset" {
            run += 1;
            viewer = 0;
        }
        let data = root.join(run.to_string());
        if op == "switch" {
            viewer ^= 1;
        }
        if op == "unknown" {
            std::fs::create_dir_all(&data)?;
            std::fs::write(
                data.join(format!("navigation-Plex{viewer}.sorts.json")),
                br#"{"films":"Unknown","tv":"Newest"}"#,
            )?;
        }
        match op.as_str() {
            "reset" | "restart" | "switch" | "unknown" | "restart-denied" => {
                let mut connected = json!({"scope":format!("Plex/{viewer}")});
                if op == "restart-denied" {
                    connected["denied"] = true.into();
                }
                nav = Navigation::open(&data, &connected);
                reset = None;
            }
            "hide" => nav.set_shown("lib:films", false),
            "restore" => nav.set_shown("lib:films", true),
            "hide-home" => nav.set_shown("home", false),
            "reset-sidebar" => {
                reset = Some(nav.sidebar.clone());
                nav.set_sidebar(Sidebar::default());
            }
            "undo-reset" => {
                if let Some(prior) = reset.take() {
                    nav.set_sidebar(prior);
                }
            }
            "move" | "move-past-hidden" | "boundary" => {
                let mut ids = IDS;
                ids.sort_by_key(|id| nav.sidebar.rank(id));
                let (from, to) = match op.as_str() {
                    "move" => ("lib:tv", "lib:films"),
                    "move-past-hidden" => ("lib:b:tv", "lib:tv"),
                    _ => ("lib:films", "downloads"),
                };
                moved = Some(nav.move_shortcut(&ids, from, to, false));
            }
            _ if op.starts_with("sync:") => {
                let page = op.trim_start_matches("sync:");
                nav.progress_changed = true;
                let reads = [true, false, false].map(|busy| nav.take_progress_refresh(page, busy));
                println!("{}", serde_json::to_string(&reads)?);
                continue;
            }
            _ if op.starts_with('{') => {
                // The second page is current and the palette has just reopened.
                let accepted = nav.accepts_catalogue(&serde_json::from_str(&op)?, 2, "");
                println!("{accepted}:{}", nav.denied);
                continue;
            }
            _ => {
                let (library, tag) = op.split_once(':').unwrap();
                nav.set_sort(
                    library,
                    SORT.iter().position(|(name, _)| *name == tag).unwrap(),
                );
            }
        }
        let mut sidebar = IDS;
        sidebar.sort_by_key(|id| nav.sidebar.rank(id));
        let visible: Vec<_> = sidebar
            .iter()
            .copied()
            .filter(|id| nav.sidebar.shown(id, false))
            .collect();
        println!(
            "{}",
            json!({
                "films": SORT[nav.sort("films")].0,
                "tv": SORT[nav.sort("tv")].0,
                "sidebar": sidebar,
                "visible": visible,
                "denied": nav.denied,
                "moved": moved,
            })
        );
    }
    Ok(())
}
