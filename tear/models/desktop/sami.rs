//! Drive the real Jellyfin catalogue, playback and subtitle readers against a fixture.
use anyhow::Result;
use shelfskip_core::Device;
use std::{
    io::{self, BufRead, Write},
    path::PathBuf,
};

fn main() -> Result<()> {
    let args: Vec<_> = std::env::args().collect();
    let device = Device::open(&PathBuf::from(&args[2]))?;
    let server = device.password(&args[1], false, "viewer", "fixture")?;
    let mut saved: serde_json::Value = serde_json::from_slice(&server.credentials()?)?;
    saved["provider"] = "Plex".into();
    saved["plex"] = serde_json::json!({"token":"fixture","key":null});
    let plex = device.restore(&serde_json::to_vec(&saved)?)?;
    for line in io::stdin().lock().lines() {
        let operation = line?;
        let result = (|| -> Result<String> {
            let (server, id) = if operation == "plex" {
                (&plex, "101")
            } else {
                (&server, "film")
            };
            let details = server.details(id, None)?;
            let play = server.prepare(&details, None, None)?;
            Ok(String::from_utf8(play.subtitle(0)?)?)
        })();
        println!("{}", serde_json::to_string(&result.ok())?);
        io::stdout().flush()?;
    }
    Ok(())
}
