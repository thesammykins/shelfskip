mod journal;
mod resume;

use anyhow::{Context, Result};
use serde_json::{Value, json};
use shelfskip_core::{
    Downloads, Journal, Playback, Server, State, cast, conversion::StreamQuality, profiles::Profile,
};
use shelfskip_desktop::session::{Command, Session, Start, Update, Video};
use std::{
    io::Read,
    path::Path,
    time::{Duration, Instant},
};

fn main() -> Result<()> {
    if std::env::args().nth(1).as_deref() == Some("--resume-probe") {
        return resume::run();
    }
    let mut receiver = None;
    let mut direct = None;
    let mut updates = Vec::new();
    let mut jellyfin = None;
    journal::run(
        |server, dir| {
            let pending = Journal::new(dir).pending(server)?;
            let session = Session::start(server.clone(), Video::default(), dir, dir)?;
            let deadline = Instant::now() + Duration::from_secs(5);
            let mut saved = false;
            for report in pending {
                loop {
                    anyhow::ensure!(Instant::now() < deadline, "No recovery result");
                    match session.next() {
                        Some(Update::Saved(id)) if id == report.item() => saved = true,
                        Some(Update::Pending(id)) if id == report.item() => (),
                        Some(_) => anyhow::bail!("Unexpected recovery result"),
                        None => {
                            std::thread::sleep(Duration::from_millis(1));
                            continue;
                        }
                    }
                    break;
                }
            }
            Ok(saved)
        },
        |op, server, dir| {
            match op {
                "split-probe" => println!("split:{}", split_probe(server, dir)?),
                op if op.starts_with("jf-") => {
                    println!("jf:{}", jellyfin_probe(op, server, dir, &mut jellyfin)?);
                }
                "cast-discover" => {
                    receiver = Some(
                        cast::discover()?
                            .into_iter()
                            .find(|r| r.id == "shelfskip-tear-progress")
                            .context("Missing loopback Cast advertisement")?,
                    );
                    println!("ok");
                }
                "cast-start" => {
                    updates.clear();
                    let session = Session::start(server.clone(), Video::default(), dir, dir)?;
                    session.send(Command::Cast(
                        Start::item("film".into()),
                        receiver.clone().context("Cast receiver not discovered")?,
                    ));
                    direct = Some(session);
                    println!("ok");
                }
                "cast-close" => {
                    let session = direct.as_ref().context("No direct Cast session")?;
                    session.send(Command::Close);
                    let deadline = Instant::now() + Duration::from_secs(5);
                    loop {
                        anyhow::ensure!(
                            Instant::now() < deadline,
                            "No Closed(Stopped) after cancelling Cast"
                        );
                        if let Some(update) = session.next() {
                            let closed = matches!(&update, Update::Closed(State::Stopped));
                            updates.push(cast_update(update));
                            if closed {
                                break;
                            }
                        }
                        std::thread::sleep(Duration::from_millis(1));
                    }
                    println!("ok");
                }
                "cast-refused" | "cast-cancelled" => {
                    let session = direct.take().context("No direct Cast session")?;
                    let mut deadline = Instant::now()
                        + if op == "cast-refused" {
                            Duration::from_secs(5)
                        } else {
                            Duration::from_millis(175)
                        };
                    while Instant::now() < deadline {
                        if let Some(update) = session.next() {
                            if op == "cast-refused" && updates.is_empty() {
                                deadline = Instant::now() + Duration::from_millis(175);
                            }
                            updates.push(cast_update(update));
                        } else {
                            std::thread::sleep(Duration::from_millis(1));
                        }
                    }
                    let status = session.status();
                    drop(session);
                    println!(
                        "cast:{}",
                        json!({ "updates": updates, "idle": status.ticket == 0 && !status.casting,
                            "pending": Journal::new(dir).pending(server)?.len() })
                    );
                }
                _ => return Ok(false),
            }
            Ok(true)
        },
    )
}

fn jellyfin_probe(
    op: &str,
    server: &Server,
    dir: &Path,
    active: &mut Option<Playback>,
) -> Result<Value> {
    let mut journal = Journal::new(dir);
    let describe = |p: &Playback| json!([p.item.id, p.start, p.duration, p.jellyfin_part()]);
    let load = |journal: &Journal,
                value: Result<Playback>,
                active: &mut Option<Playback>|
     -> Result<Value> {
        match value {
            Ok(play) => {
                journal.arm_jellyfin_part(&play)?;
                let result = describe(&play);
                *active = Some(play);
                Ok(result)
            }
            Err(error) => {
                *active = None;
                Ok(json!(error.to_string()))
            }
        }
    };
    match op {
        "jf-open" | "jf-start-over" | "jf-unpresented-start-over" | "jf-paired" | "jf-control" => {
            let mut start = Start::item(
                if op == "jf-control" {
                    "jf-one"
                } else {
                    "jf-main"
                }
                .into(),
            );
            start.position = match op {
                "jf-start-over" | "jf-unpresented-start-over" => Some(0),
                "jf-paired" => Some(3400),
                _ => None,
            };
            let play = start.resolve(server, dir);
            if op == "jf-unpresented-start-over" {
                // PlaybackInfo succeeded, but no frame was decoded. Drop the
                // playback before the engine's arm/Started boundary.
                return Ok(describe(&play?));
            }
            let result = load(&journal, play, active)?;
            if op == "jf-control" {
                let play = active
                    .as_ref()
                    .context("Single-file control failed to open")?;
                journal
                    .checkpoint(play, State::Started, play.start, false)?
                    .context("Missing single-file start")?
                    .send()?;
            }
            Ok(result)
        }
        "jf-pause" | "jf-stop" | "jf-eof" | "jf-lost-eof" => {
            let play = active.as_ref().context("No active fixture file")?;
            let (state, position) = match op {
                "jf-pause" => (State::Paused, play.duration - 200),
                "jf-stop" => (State::Stopped, 5_000),
                _ => (State::Ended, play.duration - 50),
            };
            let report = journal
                .checkpoint(play, state, position, false)?
                .context("Missing split checkpoint")?;
            if op == "jf-lost-eof" {
                anyhow::ensure!(report.send().is_err(), "Outage unexpectedly saved progress");
            } else if state == State::Ended && play.has_jellyfin_next() {
                // Resolving the next file does not wait for the report worker.
                let _ = report.send();
            } else {
                report.send()?;
            }
            if state == State::Ended {
                if play.has_jellyfin_next() {
                    let next = play.open_jellyfin_next();
                    return load(&journal, next, active);
                }
                *active = None;
            }
            if state == State::Stopped {
                *active = None;
            }
            Ok(json!(null))
        }
        "jf-recover" => {
            let pending = journal.pending(server)?;
            let count = pending.len();
            for report in pending {
                report.send()?;
            }
            Ok(json!(count))
        }
        "jf-block" => {
            let details = server.details("jf-main", None)?;
            Ok(json!({
                "cast": server.prepare_cast(&details, None, None, &Profile::default()).is_ok(),
                "generic": server.prepare(&details, None, None).is_ok(),
                "download": Downloads::new(server, dir).plan(&details.item, None, None)?.count(),
                "convert": active.as_ref().is_some_and(|p| p.convert_at(10, &p.conversion(StreamQuality::Sd)).is_ok()),
            }))
        }
        _ => anyhow::bail!("Unknown Jellyfin split probe"),
    }
}

fn split_probe(server: &Server, dir: &Path) -> Result<Value> {
    let details = server.details("split-case", None)?;
    let Ok(play) = server.prepare(&details, Some("edition"), None) else {
        return Ok(json!(null));
    };
    let sidecar = play.subtitles.len();
    let download = Downloads::new(server, dir)
        .plan(&details.item, Some("edition"), None)?
        .count();
    let read = |media: shelfskip_core::Media| -> Result<u8> {
        let (_, mut reader) = media.playback_range(1)?;
        let mut byte = [0];
        reader.read_exact(&mut byte)?;
        Ok(byte[0])
    };
    let (parts, cast, convert) = if let Some(parts) = play.media.split_parts() {
        let mut ordered = vec![];
        for (ms, media) in parts {
            ordered.push((ms, read(media)?));
        }
        let cast = server.prepare_cast(&details, Some("edition"), None, &Profile::default());
        let quality = play.conversion(StreamQuality::Sd);
        let convert = [
            server.prepare_converted(&details, "edition", None, &quality),
            play.convert_at(10_000, &quality),
        ];
        let rejection =
            |result: Result<shelfskip_core::Playback>| result.err().map(|e| e.to_string());
        (
            json!(ordered),
            rejection(cast),
            Some(convert.map(rejection)),
        )
    } else {
        (json!(read(play.media.clone())?), None, None)
    };
    let mut journal = Journal::new(dir);
    journal.checkpoint(&play, State::Started, play.start, false)?;
    journal
        .checkpoint(&play, State::Interrupted, 20_000, false)?
        .context("Missing interrupted bookmark")?
        .send()?;
    Ok(
        json!({ "id": play.item.id, "version": play.source_id(), "duration": play.duration,
        "start": play.start, "intro": play.intro, "parts": parts, "sidecar": sidecar,
        "download": download, "cast": cast, "convert": convert,
        "private": !serde_json::to_string(&details)?.contains("library/parts/") }),
    )
}

fn cast_update(update: Update) -> Value {
    match update {
        Update::CastFailed(id, message) => json!(["CastFailed", id, message]),
        Update::Opening(_, id) => json!(["Opening", id]),
        Update::Ready { item, .. } => json!(["Ready", item.id]),
        Update::Closed(State::Stopped) => json!(["Closed", "Stopped"]),
        Update::Saved(id) => json!(["Saved", id]),
        Update::Pending(id) => json!(["Pending", id]),
        Update::Error(message) => json!(["Error", message]),
        _ => json!(["Unexpected update"]),
    }
}
