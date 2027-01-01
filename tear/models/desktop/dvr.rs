//! Drive real guide, scheduling and tuner paths over the loopback fixture.
use anyhow::{Context, Result};
use serde_json::{Value, json};
use shelfskip_core::{
    Booking, Device, GuideWindow, Journal, LiveBuffer, Playback, Programme, RecordOutcome,
    RecordingRule, SavedRecording, State,
};
use std::{
    io::{self, BufRead},
    path::Path,
    sync::{Arc, atomic::AtomicBool},
    time::{Duration, Instant},
};

fn main() -> Result<()> {
    let [provider, base, root] = std::env::args()
        .skip(1)
        .collect::<Vec<_>>()
        .try_into()
        .unwrap();
    let device = Device::open(Path::new(&root))?;
    let server = |viewer: &str| {
        device.restore(&serde_json::to_vec(&json!({
            "provider": provider, "name": "DVR fixture", "machine": "fixture", "viewer": viewer,
            "device": device.id(), "base": base, "token": "fixture", "account": viewer,
            "plex": (provider == "Plex").then(|| json!({"token":"fixture", "key":null})),
        }))?)
    };
    let mut viewer = server("first")?;
    let _recovery = viewer.recover_tuner()?;
    let mut guide = Vec::<Programme>::new();
    let mut bookings = Vec::<Booking>::new();
    let mut conflicts = Vec::<Booking>::new();
    let mut live = None::<Playback>;
    let mut buffer = None::<Arc<LiveBuffer>>;
    let mut journal = Journal::new(Path::new(&root));
    let mut saved = Vec::<SavedRecording>::new();
    for line in io::stdin().lock().lines() {
        let line = line?;
        let args: Vec<_> = line.split_whitespace().collect();
        let reply = (|| -> Result<Value> {
            let index = |n: usize| args[n].parse::<usize>().unwrap();
            let p = |n: usize| guide.get(index(n)).context("No selected guide");
            let labels = |b: &[Booking]| {
                b.iter()
                    .map(|b| {
                        format!(
                            "{:?}:{}{}",
                            b.rule,
                            b.title,
                            if b.refused { ":refused" } else { "" }
                        )
                    })
                    .collect::<Vec<_>>()
            };
            Ok(match args[0] {
                "reset" => {
                    if let Some(buffer) = buffer.take() {
                        buffer.close();
                    }
                    viewer = server("first")?;
                    guide.clear();
                    bookings.clear();
                    conflicts.clear();
                    live = None;
                    saved.clear();
                    json!("ok")
                }
                "viewer" => {
                    viewer = server(args[1])?;
                    json!("ok")
                }
                "guide" => {
                    let start = args[1].parse()?;
                    guide.clear();
                    let channels = viewer.channels()?;
                    for channel in channels {
                        guide.extend(viewer.programmes(&channel, start, start + 10000)?);
                    }
                    json!(guide.iter().map(|p| p.title.as_str()).collect::<Vec<_>>())
                }
                "grid" | "tonight" => {
                    let window = if args[0] == "tonight" {
                        GuideWindow::upcoming()?[2]
                    } else {
                        GuideWindow { start: args[1].parse()?, end: args[2].parse()? }
                    };
                    let mut tracks = Vec::new();
                    for channel in viewer.channels()? {
                        let row = window.programmes(&viewer, &channel)?;
                        tracks.push(
                            row.iter()
                                .map(|p| {
                                    let (offset, duration) = window.span(p);
                                    json!([p.title, offset, duration])
                                })
                                .collect::<Vec<_>>(),
                        );
                    }
                    json!({"ticks":window.ticks().collect::<Vec<_>>(),"tracks":tracks})
                }
                "options" => {
                    let o = viewer.recording_options(p(1)?)?;
                    json!([o.can_record_once, o.can_record_series, o.booking.is_some()])
                }
                "list" => {
                    bookings = viewer.bookings()?;
                    json!(labels(&bookings))
                }
                "saved" => {
                    saved = viewer.saved_recordings()?.unwrap_or_default();
                    json!(
                        saved
                            .iter()
                            .map(|r| (&r.title, r.delete_key.is_some()))
                            .collect::<Vec<_>>()
                    )
                }
                "delete" => {
                    let remaining = viewer.delete_recording(&saved[index(1)])?;
                    json!(remaining.iter().map(|r| &r.title).collect::<Vec<_>>())
                }
                "once" | "series" => {
                    let rule = if args[0] == "once" {
                        RecordingRule::Once
                    } else {
                        RecordingRule::Series
                    };
                    let replace = (args.get(2) == Some(&"replace")).then(|| &conflicts[0]);
                    match viewer.record(p(1)?, rule, replace)? {
                        RecordOutcome::Scheduled => json!("scheduled"),
                        RecordOutcome::Conflicts(rows) => {
                            conflicts = rows;
                            json!(labels(&conflicts))
                        }
                    }
                }
                "cancel" => {
                    viewer.cancel_booking(&bookings[index(1)])?;
                    json!("cancelled")
                }
                "tune" => {
                    if let Some(buffer) = buffer.take() {
                        buffer.close();
                    }
                    drop(live.take());
                    live = Some(viewer.tune(&p(1)?.channel)?);
                    json!("playing")
                }
                "stop" => {
                    if let Some(buffer) = buffer.take() {
                        buffer.close();
                    }
                    let play = live.take().context("No tuner open")?;
                    journal.checkpoint(&play, State::Stopped, 0, false)?;
                    json!("stopped")
                }
                "progress" => {
                    let play = live.as_ref().context("No tuner open")?;
                    for position in 0..args[1].parse::<u64>()? {
                        journal.checkpoint(play, State::Paused, position, false)?;
                    }
                    json!("reported")
                }
                "rewind" => {
                    let kept = live
                        .as_ref()
                        .context("No tuner open")?
                        .media
                        .live_buffer(Path::new(&root))
                        .context("No live buffer")?;
                    let waited = Instant::now();
                    while !kept.window().is_some_and(|(_, edge)| edge >= 250)
                        && !kept.failed()
                        && waited.elapsed() < Duration::from_secs(4)
                    {
                        std::thread::sleep(Duration::from_millis(10));
                    }
                    let result = (|| -> Result<_> {
                        anyhow::ensure!(
                            kept.window().is_some_and(|(_, edge)| edge >= 250),
                            "No retained timeline"
                        );
                        let byte = |time| -> Result<char> {
                            let (_, mut cursor) = kept.cursor(time);
                            let mut bytes = [0];
                            kept.read(&mut cursor, &mut bytes, &AtomicBool::new(false))?;
                            Ok(bytes[0] as char)
                        };
                        Ok(json!([byte(0)?, byte(u64::MAX)?, byte(0)?]))
                    })();
                    buffer = Some(kept);
                    result?
                }
                _ => unreachable!(),
            })
        })()
        .unwrap_or_else(|e| json!({"error":e.to_string()}));
        println!("{reply}");
    }
    if let Some(buffer) = buffer {
        buffer.close();
    }
    drop(live);
    viewer.await_tuner_release();
    Ok(())
}
