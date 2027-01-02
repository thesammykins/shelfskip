use anyhow::{Context, Result, bail, ensure};
use serde_json::{Value, json};
use shelfskip_core::Device;
use shelfskip_desktop::host::Host;
use std::{
    io::{self, BufRead, Write},
    path::PathBuf,
    thread::sleep,
    time::{Duration, Instant},
};

pub fn run() -> Result<()> {
    let a: Vec<_> = std::env::args().skip(2).collect();
    let dir = PathBuf::from(a.first().context("expected state directory")?);
    if a.len() >= 2 {
        let device = Device::open(&dir)?;
        let credential = |provider: &str, base: &str| {
            json!({
                "provider":provider,"base":base,"name":if a.get(3).is_some_and(|v| v.starts_with("--libraries")) {
                    if provider == "Plex" { "Oak" } else { "Pine" }
                } else { provider },"device":device.id(),"machine":provider,
                "viewer":"viewer","account":"viewer","token":"fixture-token",
                "plex":(provider == "Plex").then(|| json!({"token":"fixture-token"}))
            })
        };
        let reversed = a.get(3).is_some_and(|arg| arg == "--libraries-reversed");
        let primary = credential(
            if reversed || a.get(2).is_some_and(|a| a == "--jellyfin") {
                "Jellyfin"
            } else {
                "Plex"
            },
            &a[1],
        );
        let server = device.restore(&serde_json::to_vec(&primary)?)?;
        keyring::Entry::new("com.sammykins.shelfskip", device.id())?
            .set_secret(&serde_json::to_vec(&primary)?)?;
        if let Some(base) = a.get(2).filter(|a| *a != "--jellyfin") {
            let rules = if reversed {
                json!([{"primary":"j3","secondary":"3","prefer":"Jellyfin"}])
            } else if a.get(3).is_some_and(|arg| arg == "--libraries") {
                json!([{"primary":"3","secondary":"j3","prefer":"Jellyfin"}])
            } else {
                json!([{"primary":"1","secondary":"jlib","prefer":"Jellyfin"}])
            };
            keyring::Entry::new("com.sammykins.shelfskip.pair", device.id())?.set_secret(&serde_json::to_vec(&json!({
                "scope":server.scope(),"credential":credential(if reversed { "Plex" } else { "Jellyfin" }, base),"rules":rules
            }))?)?;
        }
        return Ok(());
    }
    let mut host = Host::new(dir.clone(), dir.join("cache"), None)?;
    let mut output = io::stdout().lock();
    for line in io::stdin().lock().lines() {
        let request: Value = serde_json::from_str(&line?)?;
        if request["action"] != "restore" {
            host.send(request.clone());
        }
        let want = request["until"].as_str().context("expected event")?;
        if want.is_empty() {
            continue;
        }
        let deadline = Instant::now() + Duration::from_secs(8);
        loop {
            ensure!(Instant::now() < deadline, "timed out waiting for {want}");
            let Some(event) = host.poll() else {
                sleep(Duration::from_millis(4));
                continue;
            };
            if event["event"] == "error"
                && event["status"] == 403
                && (want == "details" || (want == "opening" && event["action"] == "page"))
            {
                // The host invalidates the refused half before publishing the surviving one.
                eprintln!("Refusal: {event}");
                continue;
            }
            if event["event"] == "error" && want != "error" && want != "catalogue" && want != "pair_result" {
                bail!("{event}");
            }
            if (event["event"] == want && event["cached"] != true)
                || want == "pair_result" && matches!(event["event"].as_str(), Some("connected" | "error"))
                || want == "cached_details" && event["event"] == "details" && event["cached"] == true
                || want == "catalogue"
                    && matches!(event["event"].as_str(), Some("home" | "page" | "error"))
            {
                writeln!(output, "{event}")?;
                output.flush()?;
                break;
            }
        }
    }
    Ok(())
}
