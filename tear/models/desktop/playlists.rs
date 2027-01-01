//! Exercise the real server playlist API against a loopback fixture.
use anyhow::{Context, Result};
use serde_json::{Value, json};
use shelfskip_core::{Device, Item};
use std::{
    io::{self, BufRead},
    path::Path,
};

fn main() -> Result<()> {
    let [base, root] = std::env::args()
        .skip(1)
        .collect::<Vec<_>>()
        .try_into()
        .unwrap();
    let device = Device::open(Path::new(&root))?;
    let server = device.restore(&serde_json::to_vec(&json!({
        "provider":"Jellyfin", "name":"Fixture", "machine":"fixture", "viewer":"first",
        "device":device.id(), "base":base, "token":"fixture", "account":"first"
    }))?)?;
    let plex = device.restore(&serde_json::to_vec(&json!({
        "provider":"Plex", "name":"Fixture", "machine":"fixture", "viewer":"first",
        "device":device.id(), "base":base, "token":"fixture", "account":"first", "plex_owned":true,
        "plex":{"token":"fixture","key":null}
    }))?)?;
    let item: Item = serde_json::from_value(json!({
        "id":"movie", "title":"Film", "kind":"Movie", "duration":0, "resume":0,
        "watched":false, "favorite":false
    }))?;
    let mut version = None::<String>;
    let collection: Item = serde_json::from_value(json!({
        "id":"41", "title":"Fixture Collection", "kind":"Collection", "library":"7",
        "added_at":100000, "duration":0, "resume":0, "watched":false, "favorite":false
    }))?;
    let mut collection_version = None::<String>;
    for line in io::stdin().lock().lines() {
        let line = line?;
        let args: Vec<_> = line.split_whitespace().collect();
        let reply = (|| -> Result<Value> {
            Ok(match args[0] {
                "list" => json!(server.playlist_entries(args[1])?),
                "move" => json!(server.move_playlist_entry(
                    args[1],
                    args[2],
                    args[3],
                    args[4] == "down"
                )?),
                "remove" => json!(server.remove_playlist_entry(args[1], args[2])?),
                "add" => {
                    server.add_playlist_title(args[1], &item)?;
                    json!("ok")
                }
                "create" => {
                    server.create_playlist("New", &item)?;
                    json!("ok")
                }
                "version" => {
                    version = server.playlist_delete_version(args[1])?;
                    json!(version.is_some())
                }
                "delete" => {
                    server.delete_playlist(
                        args[1],
                        version.as_deref().context("No delete version")?,
                    )?;
                    json!("ok")
                }
                "collection-version" => {
                    collection_version = plex.collection_delete_version(&collection)?;
                    json!(collection_version.is_some())
                }
                "collection-delete" => {
                    plex.delete_collection(
                        &collection,
                        collection_version.as_deref().context("No collection delete version")?,
                    )?;
                    json!("ok")
                }
                "jellyfin-collection-delete" => {
                    server.delete_collection(&collection, "7:100:Fixture Collection")?;
                    json!("ok")
                }
                _ => unreachable!(),
            })
        })()
        .unwrap_or_else(|e| json!({"error":e.to_string()}));
        println!("{reply}");
    }
    Ok(())
}
