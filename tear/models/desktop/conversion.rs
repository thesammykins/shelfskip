//! Drive real conversion and offline I/O against disposable provider fixtures.
use anyhow::{Context, Result, ensure};
use shelfskip_core::{
    CopyState, Device, Downloads, Server, Transfers,
    conversion::{ConversionOptions, ConversionProfile, DownloadQuality, StreamQuality},
};
use std::{
    io::{self, BufRead, Read},
    path::Path,
    process::Command,
    thread,
    time::{Duration, Instant},
};

fn main() -> Result<()> {
    let mut args = std::env::args().skip(1);
    let url = args.next().context("Missing fixture")?;
    let root = args.next().context("Missing fixture directory")?;
    let root = Path::new(&root);
    let device = Device::open(root)?;
    let mut saved: serde_json::Value = serde_json::from_slice(
        &device
            .password(&url, false, "viewer", "fixture")?
            .credentials()?,
    )?;
    saved["provider"] = "Plex".into();
    saved["plex"] = serde_json::json!({"token":"fixture","key":null});
    let plex = device.restore(&serde_json::to_vec(&saved)?)?;
    saved["provider"] = "Jellyfin".into();
    saved["plex"] = serde_json::Value::Null;
    let jellyfin = device.restore(&serde_json::to_vec(&saved)?)?;
    let mut run = 0;
    let mut input = io::stdin().lock();
    let mut line = String::new();
    loop {
        line.clear();
        if input.read_line(&mut line)? == 0 {
            break;
        }
        let line = line.trim_end();
        let (provider, action) = line.split_once(':').context("Missing action")?;
        let (server, item, source) = if provider == "plex" {
            (&plex, "101", "77")
        } else {
            (&jellyfin, "film", "film")
        };
        run += 1;
        let result = if matches!(action, "download" | "cancel" | "truncate") {
            download(
                server,
                item,
                source,
                &root.join(run.to_string()),
                action,
                &mut input,
            )
        } else {
            stream(server, item, source, action)
        };
        match result {
            Ok(result) => println!("{result}"),
            Err(error) => println!("unexpected:{error:#}"),
        }
    }
    Ok(())
}

fn stream(server: &Server, item: &str, source: &str, action: &str) -> Result<String> {
    let original = server.open(item, Some(source), Some(1100))?;
    ensure!(
        original.converted_url().is_none(),
        "Original unexpectedly converted"
    );
    if action == "original" {
        let (length, bytes) = original.media.range(1)?;
        ensure!(length == 16 && bytes.bytes().next().transpose()? == Some(b'r'));
        return Ok("original:1100".into());
    }
    let audio = if item == "101" { 42 } else { 4 };
    let options = ConversionOptions {
        profile: ConversionProfile::Limit(StreamQuality::Hd),
        audio: Some(audio),
        subtitle: None,
    };
    let result = original.convert_at(9300, &options);
    if matches!(action, "refuse" | "unsafe") {
        ensure!(result.is_err(), "Accepted a substituted or unsafe stream");
        ensure!(original.media.range(1)?.0 == 16, "Lost the previous source");
        return Ok("preserved-original".into());
    }
    let play = result?;
    let url = play.converted_url().context("Missing relay")?;
    ensure!(
        play.start == 9300 && play.audio_index == Some(audio) && play.subtitle_index == Some(-1)
    );
    ensure!(
        play.subtitle(0)?.starts_with(b"1\n"),
        "Missing local text subtitle"
    );
    let client = reqwest::blocking::Client::builder()
        .timeout(Duration::from_secs(1))
        .build()?;
    let manifest = client.get(&url).send()?.error_for_status()?.text()?;
    ensure!(manifest.contains("#EXTINF:4.000000,\n2.ts\n") && !manifest.contains("secret"));
    ensure!(
        client
            .get(format!("{url}/../not-a-segment"))
            .send()?
            .status()
            == 404
    );
    if action == "seek" {
        let output = Command::new("ffmpeg")
            .args([
                "-nostdin",
                "-v",
                "error",
                "-ss",
                "9.3",
                "-i",
                &url,
                "-map",
                "0:v",
                "-frames:v",
                "1",
                "-f",
                "framemd5",
                "-",
            ])
            .output()?;
        ensure!(
            output.status.success()
                && String::from_utf8(output.stdout)?
                    .lines()
                    .any(|l| l.starts_with("0,")),
            "Seek did not decode a frame: {}",
            String::from_utf8_lossy(&output.stderr)
        );
    }
    let media = play.media.clone();
    drop(play);
    ensure!(
        client.get(&url).send()?.status().is_success(),
        "Player owner lost its relay"
    );
    drop(media);
    let deadline = Instant::now() + Duration::from_secs(2);
    while client.get(&url).send().is_ok() {
        ensure!(
            Instant::now() < deadline,
            "Closed playlist remained readable"
        );
        thread::sleep(Duration::from_millis(10));
    }
    Ok("converted:9300:closed".into())
}

fn download(
    server: &Server,
    key: &str,
    source: &str,
    root: &Path,
    action: &str,
    input: &mut impl BufRead,
) -> Result<String> {
    let store = Downloads::new(server, root);
    let mut worker = Transfers::start(store.clone())?;
    let info = server.details(key, Some("movies"))?;
    let plan = store.plan_with_quality(&info.item, Some(source), None, DownloadQuality::Hd)?;
    let id = worker.queue(plan, 1, None)?.remove(0);
    let deadline = Instant::now() + Duration::from_secs(8);
    if action == "cancel" {
        if key == "101" {
            println!("wait-cancel");
            let mut ack = String::new();
            input.read_line(&mut ack)?;
            ensure!(ack.trim_end() == "cancel-ready");
        } else {
            while store.list()?[0].bytes == 0 {
                if let Ok(error) = worker.failures.try_recv() {
                    return Err(error);
                }
                ensure!(Instant::now() < deadline, "No bytes to pause");
                thread::sleep(Duration::from_millis(10));
            }
        }
        worker.pause(&id, true)?;
        println!("release");
        drop(worker);
        worker = Transfers::start(store.clone())?;
        ensure!(store.list()?[0].state == CopyState::Paused && store.open(&id, None).is_err());
        worker.pause(&id, false)?;
    }
    loop {
        if let Ok(error) = worker.failures.try_recv() {
            if action == "truncate" {
                ensure!(store.open(&id, None).is_err());
                return Ok("partial-refused".into());
            }
            return Err(error);
        }
        if store.list()?[0].state == CopyState::Ready {
            break;
        }
        ensure!(Instant::now() < deadline, "Download did not settle");
        thread::sleep(Duration::from_millis(10));
    }
    ensure!(action != "truncate", "Accepted a short video");
    println!("offline");
    let mut ack = String::new();
    input.read_line(&mut ack)?;
    ensure!(ack.trim_end() == "offline-ready");
    let play = store.open(&id, Some(9300))?;
    ensure!(play.offline() && play.start == 9300 && play.subtitle(0)?.starts_with(b"1\n"));
    let (size, reader) = play.media.range(7)?;
    ensure!(
        reader
            .bytes()
            .take(3)
            .collect::<std::io::Result<Vec<_>>>()?
            .len()
            == 3
    );
    Ok(format!("saved:{size}:9300"))
}
