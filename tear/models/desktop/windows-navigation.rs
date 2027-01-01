#[path = "../../../desktop/windows/library/navigation.rs"]
mod navigation;

use navigation::{Navigation, SORT};
use std::{io, path::PathBuf};

fn main() -> io::Result<()> {
    let root = PathBuf::from(std::env::args_os().nth(1).unwrap());
    let mut run = 0;
    let mut viewer = 0;
    let mut nav = Navigation::default();
    for line in io::stdin().lines() {
        let op = line?;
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
                let mut connected = serde_json::json!({"scope":format!("Plex/{viewer}")});
                if op == "restart-denied" {
                    connected["denied"] = true.into();
                }
                nav = Navigation::open(&data, &connected);
            }
            "move" => nav.reorder(vec!["tv".into(), "films".into()]),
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
        println!(
            "{}:{}:{}:{}",
            SORT[nav.sort("films")].0,
            SORT[nav.sort("tv")].0,
            nav.order.join(","),
            nav.denied
        );
    }
    Ok(())
}
