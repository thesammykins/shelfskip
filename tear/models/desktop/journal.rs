//! Tear host: lose the network report after the real player journal writes to disk.
use anyhow::Result;
use shelfskip_core::{Catalog, Content, Device, Journal, Read, Response, Server, State};
use std::{
    io,
    path::{Path, PathBuf},
    time::{Duration, Instant},
};

pub fn run(
    connect: impl Fn(&Server, &Path) -> Result<bool> + Sync,
    mut command: impl FnMut(&str, &Server, &Path) -> Result<bool>,
) -> Result<()> {
    let url = std::env::args().nth(1).unwrap();
    let root = PathBuf::from(std::env::args().nth(2).unwrap());
    let device = Device::open(&root)?;
    let server = if std::env::args().nth(3).as_deref() == Some("plex") {
        device.restore(&serde_json::to_vec(&serde_json::json!({
            "provider": "Plex", "base": url, "name": "Fixture", "device": device.id(),
            "machine": "server", "account": "owner", "viewer": "viewer",
            "token": "fixture", "plex": {"token": "fixture"}
        }))?)?
    } else {
        device.password(&url, true, "viewer", "fixture")?
    };
    let mut run = 0;
    for line in io::stdin().lines() {
        let op = line?;
        let dir = root.join(run.to_string());
        if command(&op, &server, &dir)? {
            continue;
        }
        let mut refresh = false;
        match op.as_str() {
            "reset" => run += 1,
            "connect" => refresh = connect(&server, &dir)?,
            // Open the title after Plex counts a finish, but before its reply arrives.
            "slow" => {
                let plays = server.details("film", None)?.play_count;
                let resume = std::thread::scope(|scope| -> Result<u64> {
                    let sync = scope.spawn(|| connect(&server, &dir));
                    let mut details = server.details("film", None)?;
                    while details.play_count == plays && !sync.is_finished() {
                        std::thread::sleep(Duration::from_millis(5));
                        details = server.details("film", None)?;
                    }
                    Journal::new(&dir).apply(&server, &mut details);
                    sync.join().unwrap()?;
                    Ok(details.item.resume)
                })?;
                println!("{resume}");
                continue;
            }
            "pending" => {
                println!("{}", Journal::new(&dir).pending(&server)?.len());
                continue;
            }
            "clip" => {
                let mut journal = Journal::new(&dir);
                let clip = server.open_extra("extra")?;
                let pending = journal.pending(&server)?.len();
                for state in [State::Started, State::Playing, State::Ended] {
                    anyhow::ensure!(
                        journal.checkpoint(&clip, state, 7_000, false)?.is_none(),
                        "Clip reported viewing progress"
                    );
                }
                anyhow::ensure!(
                    journal.pending(&server)?.len() == pending,
                    "Clip changed pending progress"
                );
            }
            "details" => {
                let mut catalog = Catalog::new(server.clone(), &dir, &dir);
                catalog.read(Read::Details("film".into(), None));
                let deadline = Instant::now() + Duration::from_secs(5);
                loop {
                    anyhow::ensure!(Instant::now() < deadline, "Details never completed");
                    match catalog.poll() {
                        None => std::thread::sleep(Duration::from_millis(1)),
                        Some(Response::Cached(Content::Details(d))) => {
                            let playable = server.prepare(&d, None, None).is_ok();
                            println!("preview:{}:{playable}", d.item.resume);
                        }
                        Some(Response::Fresh(result)) => {
                            let Content::Details(d) = result? else {
                                unreachable!()
                            };
                            let play = server.prepare(&d, None, None)?;
                            println!("ready:{}:{}", play.start, play.intro.unwrap_or_default().1);
                            break;
                        }
                        _ => unreachable!(),
                    }
                }
                continue;
            }
            _ => {
                let mut journal = Journal::new(&dir);
                let details = server.details("film", None)?;
                let play = server.prepare(&details, None, None)?;
                if op != "cancel" && op != "first" {
                    journal.checkpoint(&play, State::Started, 0, false)?;
                }
                let (state, ms) = match op.as_str() {
                    "first" => (State::Started, 82_341),
                    "finish" => (State::Ended, 599_800),
                    "clear" => (State::Unwatched, 153_400),
                    "cancel" => (State::Stopped, 0),
                    _ => (State::Playing, op.parse()?),
                };
                // The process exits before the asynchronous HTTP worker sends the report.
                let report = journal.checkpoint(&play, state, ms, false)?;
                if op == "first" {
                    anyhow::ensure!(report.is_some() && journal.pending(&server)?.is_empty());
                    anyhow::ensure!(
                        journal
                            .checkpoint(&play, State::Started, 0, false)?
                            .is_none()
                    );
                }
                refresh = server.prepare(&details, None, None).is_err();
            }
        }
        println!("{}", if refresh { "refresh" } else { "ok" });
    }
    Ok(())
}
