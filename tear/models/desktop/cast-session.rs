use anyhow::{Context, Result, bail, ensure};
use mdns_sd::{ServiceDaemon, ServiceInfo};
use serde_json::json;
use shelfskip_core::{Device, Journal, Server, State, cast};
use shelfskip_desktop::{
    session::{Command, Control, Session, Start, Update, Video},
    syncplay,
};
use std::{
    fs,
    path::Path,
    thread::sleep,
    time::{Duration, Instant},
};

const REMOTE: u64 = 123_500;
const PERIODIC: u64 = 83_250;
const GROUP: &str = "aa000000-0000-0000-0000-000000000001";

fn wait(mut check: impl FnMut() -> Result<bool>, label: &str) -> Result<()> {
    let deadline = Instant::now() + Duration::from_secs(15);
    while Instant::now() < deadline {
        if check()? {
            return Ok(());
        }
        sleep(Duration::from_millis(10));
    }
    bail!("Timed out waiting for {label}")
}

fn main() -> Result<()> {
    let args: Vec<_> = std::env::args().collect();
    ensure!(args.len() == 6, "expected base dir provider case cast-port");
    let (base, dir, provider, case) = (&args[1], Path::new(&args[2]), &args[3], &args[4]);
    let plex = provider == "Plex";
    let id = if plex { "101" } else { "film" };
    let device = Device::open(dir)?;
    let server = device.restore(&serde_json::to_vec(&json!({
        "provider": provider, "base": base, "name": "Fixture", "device": device.id(),
        "machine": "server", "account": "viewer", "viewer": "viewer",
        "token": "fixture-token", "plex": plex.then(|| json!({"token":"fixture-token"}))
    }))?)?;
    let session = Session::start(server.clone(), Video::default(), dir, dir)?;
    if case == "local-control" {
        session.send(Command::Open(Start::item(id.into()), Default::default()));
        return wait(
            || match session.next() {
                Some(Update::Error(message)) => bail!("Local control missed mpv: {message}"),
                _ => Ok(false),
            },
            "local mpv sentinel",
        );
    }

    let da = ServiceDaemon::new()?;
    da.register(ServiceInfo::new(
        "_googlecast._tcp.local.",
        "Shelfskip Cast Check",
        "shelfskip-castcheck.local.",
        "10.23.45.1",
        args[5].parse()?,
        &[("id", "castcheck"), ("fn", "Cast Check"), ("ca", "1")][..],
    )?)?;
    let receiver = cast::discover()?
        .into_iter()
        .find(|r| r.id == "castcheck")
        .context("Missing isolated mDNS receiver")?;
    let mut start = Start::item(id.into());
    if case == "explicit" {
        start.position = Some(90_500);
    }
    if case == "late-join" {
        session.send(Command::Group(syncplay::Action::Join(GROUP.into())));
        wait(|| Ok(dir.join("join").is_file()), "pending SyncPlay Join")?;
    }
    session.send(Command::Cast(start, receiver.clone()));
    let idle = || -> Result<()> {
        if let Some(update) = session.next() {
            match update {
                Update::Error(message) | Update::CastFailed(_, message) => bail!("{message}"),
                _ => bail!("Published an update before the receiver accepted LOAD"),
            }
        }
        let status = session.status();
        ensure!(
            !status.casting && status.ticket == 0,
            "Published an early player"
        );
        Ok(())
    };
    wait(
        || {
            idle()?;
            Ok(dir.join("load").is_file())
        },
        "Cast LOAD and relay bytes",
    )?;
    if case == "late-join" {
        fs::write(dir.join("join-reply"), [])?;
        // Leave is sent by the retired room after it consumes the delayed Join.
        wait(
            || {
                idle()?;
                Ok(dir.join("left").is_file())
            },
            "retired SyncPlay room leaving after Join",
        )?;
    }
    idle()?;
    fs::write(dir.join("reply"), [])?;

    if case == "refuse" {
        wait(
            || match session.next() {
                Some(Update::CastFailed(item, message)) => {
                    ensure!(item == id && !message.trim().is_empty());
                    ensure!(!message.contains("http") && !message.contains("fixture-token"));
                    Ok(true)
                }
                Some(_) => bail!("Expected only the item-scoped CastFailed update"),
                None => Ok(false),
            },
            "CastFailed after LOAD refusal",
        )?;
        let deadline = Instant::now() + Duration::from_millis(250);
        while Instant::now() < deadline {
            idle()?;
            sleep(Duration::from_millis(10));
        }
        ensure!(Journal::new(dir).pending(&server)?.is_empty());
        return Ok(());
    }

    let checkpoint = matches!(case.as_str(), "checkpoint" | "timeline");
    if checkpoint {
        wait(|| Ok(session.status().casting), "initial accepted Cast")?;
        fs::write(dir.join("advance"), [])?;
    }
    let position = if checkpoint { PERIODIC } else { REMOTE };
    let ticket = remote(&session, id, position)?;

    // Leave Opening/Ready queued until Close has been applied, as if the UI
    // hadn't drained its worker events when the user cancelled the start.
    if case == "cancel-undrained" {
        session.send(Command::Close);
        wait(
            || Ok(session.status().ticket == 0),
            "cancellation before event drain",
        )?;
    }
    opened(&session, id, ticket)?;

    if checkpoint {
        wait(
            || {
                let mut details = server.details(id, None)?;
                Journal::new(dir).apply(&server, &mut details);
                Ok(details.item.resume == position && session.status().casting)
            },
            "Plex receiver checkpoint on disk before Stop",
        )?;
        if case == "timeline" {
            wait(
                || Ok(dir.join("playing").is_file()),
                "Plex playing timeline before Stop",
            )?;
        }
        fs::write(dir.join("checkpoint-seen"), [])?;
    }

    if case == "failed-play-here" {
        session.send(Command::Control(ticket, Control::PlayHere));
        wait(
            || match session.next() {
                Some(Update::Error(message)) => {
                    ensure!(
                        message == "Cannot create mpv",
                        "Unexpected attach failure: {message}"
                    );
                    Ok(true)
                }
                Some(Update::Saved(item)) if item == id => Ok(false),
                Some(_) => bail!("Unexpected update after failed Play here"),
                None => Ok(false),
            },
            "intentional local attach failure",
        )?;
        ensure!(session.status().casting && session.status().ticket == ticket);
        session.send(Command::Control(
            ticket,
            Control::Finish(shelfskip_desktop::hold::Action::Stop),
        ));
    } else if case != "cancel-undrained" {
        session.send(Command::Close);
    }
    stopped(&session, &server, dir, id, 1)?;

    if case == "failed-play-here" {
        session.send(Command::Cast(Start::item("next".into()), receiver));
        let next_ticket = remote(&session, "next", REMOTE)?;
        ensure!(next_ticket != ticket);
        opened(&session, "next", next_ticket)?;
        session.send(Command::Close);
        stopped(&session, &server, dir, "next", 2)?;
    }
    Ok(())
}

fn remote(session: &Session, id: &str, position: u64) -> Result<u64> {
    let mut ticket = 0;
    wait(
        || {
            let status = session.status();
            ticket = status.ticket;
            Ok(ticket != 0
                && status.casting
                && status.snapshot.item_id.as_deref() == Some(id)
                && status.snapshot.position_ms == position
                && !status.snapshot.buffering)
        },
        "receiver-backed status",
    )?;
    Ok(ticket)
}

fn opened(session: &Session, id: &str, ticket: u64) -> Result<()> {
    let mut opening = false;
    wait(
        || match session.next() {
            Some(Update::Opening(key, item)) => {
                ensure!(!opening && key == ticket && item == id);
                opening = true;
                Ok(false)
            }
            Some(Update::Ready {
                ticket: key, item, ..
            }) => {
                ensure!(opening && key == ticket && item.id == id);
                Ok(true)
            }
            Some(Update::Error(message) | Update::CastFailed(_, message)) => bail!("{message}"),
            Some(_) => bail!("Unexpected update before Cast Ready"),
            None => Ok(false),
        },
        "ordered Opening and Ready",
    )
}

fn stopped(session: &Session, server: &Server, dir: &Path, id: &str, load: usize) -> Result<()> {
    let mut closed = false;
    wait(
        || {
            while let Some(update) = session.next() {
                match update {
                    Update::Closed(State::Stopped) => {
                        ensure!(!closed, "Closed twice");
                        closed = true;
                    }
                    Update::Saved(item) => ensure!(item == id),
                    Update::Error(message) | Update::CastFailed(_, message) => bail!("{message}"),
                    _ => bail!("Unexpected update on closing Cast"),
                }
            }
            Ok(closed
                && !session.status().casting
                && session.status().ticket == 0
                && dir.join(format!("saved-{id}")).is_file()
                && dir.join(format!("receiver-stopped-{load}")).is_file()
                && Journal::new(dir).pending(server)?.is_empty())
        },
        "close, receiver STOP, and acknowledged server bookmark",
    )
}
