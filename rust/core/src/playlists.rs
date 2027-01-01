//! Writes to static video playlists. Entry IDs are never title IDs.
use crate::{
    Browse, Item, Kind, Query, RequestError, Server,
    identity::{id, json, rows, send},
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use reqwest::Method;
use serde::Serialize;
use serde_json::Value;
use std::collections::HashSet;

#[derive(Serialize)]
pub struct PlaylistEntry {
    pub id: String,
    pub title: String,
    #[serde(skip)]
    item: String,
}

fn key(row: &Value, field: &str) -> Result<String> {
    let value = row[field]
        .as_str()
        .map(str::to_owned)
        .or_else(|| row[field].as_u64().map(|n| n.to_string()))
        .context("The server did not identify this playlist entry")?;
    id(&value)?;
    Ok(value)
}

impl Server {
    pub fn create_playlist(&self, name: &str, item: &Item) -> Result<()> {
        let name = name.trim();
        ensure!(!name.is_empty() && name.chars().count() <= 128 && !name.chars().any(char::is_control), "Enter a playlist name (up to 128 characters)");
        ensure!(matches!(item.kind, Kind::Movie | Kind::Episode | Kind::Series), "Choose a video title");
        let item_id = id(&item.id)?;
        let (reply, provider) = match self.provider() {
            Provider::Plex => {
                let uri = format!("server://{}/com.plexapp.plugins.library/library/metadata/{}", self.auth.machine, item_id.parse::<u64>().context("Invalid Plex title")?);
                (json(self.request(Method::POST, "playlists")?.query(&[("type", "video"), ("title", name), ("smart", "0"), ("uri", &uri)])), Provider::Plex)
            }
            Provider::Jellyfin => (json(self.request(Method::POST, "Playlists")?.json(&serde_json::json!({"Name":name,"Ids":[item_id],"UserId":self.auth.viewer,"MediaType":"Video","IsPublic":false}))), Provider::Jellyfin),
        };
        let reply = reply.context("Could not confirm playlist creation. Check Playlists before trying again.")?;
        let created = match provider {
            Provider::Plex => rows(&reply["MediaContainer"], "Metadata").first().and_then(|row| key(row, "ratingKey").ok()),
            Provider::Jellyfin => key(&reply, "Id").ok(),
        }.context("Could not confirm playlist creation. Check Playlists before trying again.")?;
        self.check_playlist(&created)
            .map(|_| ())
            .context("Playlist was created but could not be opened. Check Playlists before trying again.")
    }

    pub fn playlist_delete_version(&self, playlist: &str) -> Result<Option<String>> {
        self.check_playlist(playlist)
    }

    pub fn delete_playlist(&self, playlist: &str, version: &str) -> Result<()> {
        let current = self.check_playlist(playlist)?.context("This playlist cannot be deleted")?;
        ensure!(current == version, "The playlist changed. Open it again before deleting.");
        let path = match self.provider() {
            Provider::Plex => format!("playlists/{playlist}"),
            // check_playlist just verified this ID is a video playlist, never a film.
            Provider::Jellyfin => format!("Items/{playlist}"),
        };
        send(self.request(Method::DELETE, &path)?)?;
        Ok(())
    }

    fn check_playlist(&self, playlist: &str) -> Result<Option<String>> {
        id(playlist)?;
        match self.provider() {
            Provider::Plex => {
                let reply = self.get(&format!("playlists/{playlist}"))?;
                let [row] = rows(&reply["MediaContainer"], "Metadata") else {
                    anyhow::bail!("Playlist not found or not editable");
                };
                let unset = |name: &str| {
                    matches!(row[name].as_str(), Some("0" | "false"))
                        || row[name].is_null()
                        || row[name] == false
                        || row[name] == 0
                };
                ensure!(
                    key(row, "ratingKey")? == playlist
                        && row["playlistType"] == "video"
                        && unset("smart")
                        && unset("readOnly"),
                    "Playlist is not editable"
                );
                Ok(row["addedAt"].as_u64().or_else(|| row["addedAt"].as_str()?.parse().ok()).map(|date| date.to_string()))
            }
            Provider::Jellyfin => {
                let user = &self.auth.viewer;
                let grant = self.get(&format!("Playlists/{playlist}/Users/{user}"))?;
                ensure!(grant["CanEdit"] == true, "Playlist is not editable");
                // Read identifying metadata last to narrow the gap before a delete.
                let row = self.get(&format!("Items/{playlist}?userId={user}"))?;
                ensure!(
                    row["Id"] == playlist
                        && row["Type"] == "Playlist"
                        && row["MediaType"] == "Video",
                    "Choose a video playlist"
                );
                // Jellyfin can reuse an ID if a playlist with the same name replaces it.
                Ok(row["DateCreated"].as_str()
                    .filter(|created| !created.is_empty() && row["CanDelete"] == true)
                    .map(|created| serde_json::json!([created, row["Etag"]]).to_string()))
            }
        }
    }

    pub fn editable_playlists(&self) -> Result<Vec<Item>> {
        let mut query = Query::new(Browse::Playlists);
        let mut choices = Vec::new();
        loop {
            let page = self.browse(&query)?;
            for item in page.items {
                if item.kind == Kind::Playlist && self.check_playlist(&item.id).is_ok() {
                    choices.push(item);
                }
            }
            let Some(next) = page.next else {
                return Ok(choices);
            };
            query.offset = next;
        }
    }

    pub fn playlist_entries(&self, playlist: &str) -> Result<Vec<PlaylistEntry>> {
        self.check_playlist(playlist)?;
        self.read_playlist_entries(playlist)
    }

    fn read_playlist_entries(&self, playlist: &str) -> Result<Vec<PlaylistEntry>> {
        let mut entries = Vec::new();
        let mut seen = HashSet::new();
        let plex = self.provider() == Provider::Plex;
        let path = if plex {
            format!("playlists/{playlist}/items")
        } else {
            format!("Playlists/{playlist}/Items")
        };
        loop {
            const SIZE: usize = 60;
            let offset = entries.len();
            let request = self.request(Method::GET, &path)?;
            let reply = json(if plex {
                request.query(&[
                    ("X-Plex-Container-Start", offset),
                    ("X-Plex-Container-Size", SIZE),
                ])
            } else {
                request
                    .query(&[("userId", &self.auth.viewer)])
                    .query(&[("startIndex", offset), ("limit", SIZE)])
            })?;
            let (container, list, total, entry, item, title) = if plex {
                (
                    &reply["MediaContainer"],
                    "Metadata",
                    "totalSize",
                    "playlistItemID",
                    "ratingKey",
                    "title",
                )
            } else {
                (
                    &reply,
                    "Items",
                    "TotalRecordCount",
                    "PlaylistItemId",
                    "Id",
                    "Name",
                )
            };
            let records = rows(container, list);
            ensure!(
                container[list].is_array() || plex && container["size"] == 0,
                "Invalid playlist response"
            );
            for row in records {
                let entry_id = key(row, entry)?;
                ensure!(
                    seen.insert(entry_id.clone()),
                    "The server did not distinguish repeated playlist entries"
                );
                entries.push(PlaylistEntry {
                    id: entry_id,
                    item: key(row, item)?,
                    title: row[title].as_str().unwrap_or("Unavailable title").into(),
                });
            }
            let more = container[total]
                .as_u64()
                .map_or(records.len() == SIZE, |n| n > entries.len() as u64);
            if !more {
                return Ok(entries);
            }
            ensure!(
                !records.is_empty(),
                "The server returned an incomplete playlist"
            );
        }
    }

    pub fn add_playlist_title(&self, playlist: &str, item: &Item) -> Result<()> {
        ensure!(
            matches!(item.kind, Kind::Movie | Kind::Episode | Kind::Series),
            "Choose a video title"
        );
        let key = id(&item.id)?;
        let before = self.playlist_entries(playlist)?;
        let request = match self.provider() {
            Provider::Plex => self
                .request(Method::PUT, &format!("playlists/{playlist}/items"))?
                .query(&[(
                    "uri",
                    format!(
                        "server://{}/com.plexapp.plugins.library/library/metadata/{}",
                        self.auth.machine,
                        key.parse::<u64>().context("Invalid Plex title")?
                    ),
                )]),
            Provider::Jellyfin => self
                .request(Method::POST, &format!("Playlists/{playlist}/Items"))?
                .query(&[("ids", key), ("userId", self.auth.viewer.as_str())]),
        };
        let write = send(request);
        let after = self.read_playlist_entries(playlist);
        if write.as_ref().is_ok() && item.kind == Kind::Series {
            return after
                .map(|_| ())
                .context("Could not confirm the playlist update; reopen it before trying again");
        }
        let confirmed = after.as_ref().is_ok_and(|after| {
            after.iter().filter(|e| e.item == key).count()
                > before.iter().filter(|e| e.item == key).count()
        });
        // A dropped reply is not a cue to submit Add again.
        if confirmed
            && (write.is_ok()
                || matches!(
                    write
                        .as_ref()
                        .err()
                        .and_then(|e| e.downcast_ref::<RequestError>()),
                    Some(RequestError::Unavailable)
                ))
        {
            return Ok(());
        }
        write?;
        ensure!(
            confirmed,
            "Could not confirm the playlist update; reopen it before trying again"
        );
        Ok(())
    }

    pub fn remove_playlist_entry(&self, playlist: &str, entry: &str) -> Result<Vec<PlaylistEntry>> {
        id(entry)?;
        let before = self.playlist_entries(playlist)?;
        ensure!(
            before.iter().any(|e| e.id == entry),
            "This playlist changed. Open it again before editing."
        );
        let request = match self.provider() {
            Provider::Plex => self.request(
                Method::DELETE,
                &format!("playlists/{playlist}/items/{entry}"),
            )?,
            Provider::Jellyfin => self
                .request(Method::DELETE, &format!("Playlists/{playlist}/Items"))?
                .query(&[("entryIds", entry)]),
        };
        let write = send(request);
        let after = self.read_playlist_entries(playlist);
        if let Err(e) = write
            && (!matches!(
                e.downcast_ref::<RequestError>(),
                Some(RequestError::Unavailable)
            ) || !after
                .as_ref()
                .is_ok_and(|rows| rows.iter().all(|e| e.id != entry)))
        {
            return Err(e);
        }
        let after = after
            .context("Could not confirm the playlist update; reopen it before trying again")?;
        ensure!(
            after.iter().all(|e| e.id != entry),
            "The server kept the playlist entry"
        );
        Ok(after)
    }

    pub fn move_playlist_entry(
        &self,
        playlist: &str,
        entry: &str,
        neighbor: &str,
        down: bool,
    ) -> Result<Vec<PlaylistEntry>> {
        id(entry)?;
        id(neighbor)?;
        let mut before = self.playlist_entries(playlist)?;
        let from = before
            .iter()
            .position(|e| e.id == entry)
            .context("This playlist changed. Open it again before editing.")?;
        let to = if down {
            from.checked_add(1)
        } else {
            from.checked_sub(1)
        };
        let to = to
            .filter(|&i| before.get(i).is_some_and(|e| e.id == neighbor))
            .context("This playlist changed. Open it again before editing.")?;
        before.swap(from, to);
        let request = match self.provider() {
            Provider::Plex => {
                let request = self.request(
                    Method::PUT,
                    &format!("playlists/{playlist}/items/{entry}/move"),
                )?;
                if to == 0 {
                    request
                } else {
                    request.query(&[("after", &before[to - 1].id)])
                }
            }
            Provider::Jellyfin => self.request(
                Method::POST,
                &format!("Playlists/{playlist}/Items/{entry}/Move/{to}"),
            )?,
        };
        let write = send(request);
        let after = self.read_playlist_entries(playlist);
        let matches =
            |after: &[PlaylistEntry]| after.iter().map(|e| &e.id).eq(before.iter().map(|e| &e.id));
        if let Err(error) = write
            && (!matches!(
                error.downcast_ref::<RequestError>(),
                Some(RequestError::Unavailable)
            ) || !after.as_ref().is_ok_and(|rows| matches(rows)))
        {
            return Err(error);
        }
        let after = after
            .context("Could not confirm the playlist order. Reopen it before trying again.")?;
        ensure!(
            matches(&after),
            "Could not confirm the playlist order. Reopen it before trying again."
        );
        Ok(after)
    }
}
