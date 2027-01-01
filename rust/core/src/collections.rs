//! Collection membership uses title IDs, never playlist entry IDs.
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
pub struct CollectionEntry {
    /// The member title's server ID, not a playlist entry ID.
    pub id: String,
    pub title: String,
}

fn key(row: &Value, field: &str) -> Result<String> {
    let value = row[field]
        .as_str()
        .map(str::to_owned)
        .or_else(|| row[field].as_u64().map(|n| n.to_string()))
        .context("The server did not identify this title")?;
    id(&value)?;
    Ok(value)
}

impl Server {
    fn collection_grant(&self) -> Result<()> {
        let allowed = match self.provider() {
            Provider::Plex => self.owns_plex_server()?,
            Provider::Jellyfin => {
                let user = self.get("Users/Me")?;
                user["Id"] == self.auth.viewer
                    && (user["Policy"]["IsAdministrator"] == true
                        || user["Policy"]["EnableCollectionManagement"] == true)
            }
        };
        ensure!(allowed, "Collection management is not permitted");
        Ok(())
    }

    fn plex_collection_metadata(&self, collection: &str) -> Result<Value> {
        let reply = self.get(&format!("library/metadata/{collection}"))?;
        let [row] = rows(&reply["MediaContainer"], "Metadata") else {
            anyhow::bail!("Collection not found")
        };
        let unset = |field: &str| {
            row[field].is_null()
                || row[field] == false
                || row[field] == 0
                || matches!(row[field].as_str(), Some("0" | "false"))
        };
        ensure!(
            key(row, "ratingKey")? == collection
                && row["type"] == "collection"
                && unset("smart")
                && unset("readOnly"),
            "Collection is not editable"
        );
        let mut row = row.clone();
        if row["librarySectionID"].is_null() {
            row["librarySectionID"] = reply["MediaContainer"]["librarySectionID"].clone();
        }
        Ok(row)
    }

    fn check_collection(&self, collection: &str) -> Result<Value> {
        id(collection)?;
        self.collection_grant()?;
        match self.provider() {
            Provider::Plex => self.plex_collection_metadata(collection),
            Provider::Jellyfin => {
                let row = self.get(&format!("Items/{collection}?userId={}", self.auth.viewer))?;
                ensure!(
                    row["Id"] == collection && row["Type"] == "BoxSet",
                    "Choose an editable collection"
                );
                Ok(row)
            }
        }
    }

    pub fn collection_editable(&self, item: &Item) -> bool {
        match item.kind {
            Kind::Collection => self.check_collection(&item.id).is_ok(),
            Kind::Movie | Kind::Series => self.collection_grant().is_ok(),
            _ => false,
        }
    }

    pub fn collection_delete_version(&self, collection: &Item) -> Result<Option<String>> {
        if self.provider() == Provider::Jellyfin {
            // The server may rewrite the reported path of a physical BoxSet.
            // Its generic item deletion can recursively delete that directory.
            return Ok(None);
        }
        let row = self.check_collection(&collection.id)?;
        let section = key(&row, "librarySectionID")?.parse::<u64>()?;
        let created = row["addedAt"]
            .as_i64()
            .or_else(|| row["addedAt"].as_str()?.parse().ok())
            .context("Missing collection creation time")?;
        let title = row["title"].as_str().context("Missing collection title")?;
        if collection.kind != Kind::Collection
            || title != collection.title
            || collection
                .library
                .as_deref()
                .is_some_and(|id| id.parse() != Ok(section))
            || collection
                .added_at
                .is_some_and(|time| created.checked_mul(1000) != Some(time))
        {
            return Ok(None);
        }
        Ok(Some(format!("{section}:{created}:{title}")))
    }

    pub fn delete_collection(&self, collection: &Item, version: &str) -> Result<()> {
        let current = self
            .collection_delete_version(collection)?
            .context("This collection cannot be deleted. Refresh it and try again.")?;
        ensure!(
            current == version,
            "The collection changed. Open it again before deleting."
        );
        let (section, _) = current
            .split_once(':')
            .context("Missing collection section")?;
        let id = collection.id.parse::<u64>()?;
        send(self.request(
            Method::DELETE,
            &format!("library/sections/{section}/collection/{id}"),
        )?)?;
        Ok(())
    }

    pub fn create_collection(&self, name: &str, item: &Item) -> Result<()> {
        let name = name.trim();
        ensure!(
            !name.is_empty() && name.chars().count() <= 128 && !name.chars().any(char::is_control),
            "Enter a collection name (up to 128 characters)"
        );
        ensure!(
            matches!(item.kind, Kind::Movie | Kind::Series),
            "Choose a movie or series"
        );
        let item_id = id(&item.id)?;
        self.collection_grant()?;
        let reply = match self.provider() {
            Provider::Plex => {
                let (_, section) = self.plex_collection_member(item, None)?;
                let uri = format!(
                    "server://{}/com.plexapp.plugins.library/library/metadata/{}",
                    self.auth.machine,
                    item_id.parse::<u64>().context("Invalid Plex title")?
                );
                json(self.request(Method::POST, "library/collections")?.query(&[
                    ("type", if item.kind == Kind::Movie { "1" } else { "2" }),
                    ("title", name),
                    ("smart", "0"),
                    ("sectionId", &section),
                    ("uri", &uri),
                ]))
            }
            Provider::Jellyfin => {
                self.check_jellyfin_member(item)?;
                json(
                    self.request(Method::POST, "Collections")?
                        .query(&[("name", name), ("ids", item_id)]),
                )
            }
        }
        .context("Could not confirm collection creation. Check Collections before trying again.")?;
        let created = match self.provider() {
            Provider::Plex => rows(&reply["MediaContainer"], "Metadata")
                .first()
                .and_then(|r| key(r, "ratingKey").ok()),
            Provider::Jellyfin => key(&reply, "Id").ok(),
        }
        .context("Could not confirm collection creation. Check Collections before trying again.")?;
        self.check_collection(&created).context("Collection was created but could not be opened. Check Collections before trying again.")?;
        let members = self.read_collection_entries(&created).context(
            "Could not confirm collection contents. Check Collections before trying again.",
        )?;
        ensure!(
            members.iter().any(|entry| entry.id == item_id),
            "Could not confirm collection contents. Check Collections before trying again."
        );
        Ok(())
    }

    pub fn editable_collections(&self, title: &Item) -> Result<Vec<Item>> {
        self.collection_grant()?;
        let plex = self.provider() == Provider::Plex;
        let source_library = if plex {
            self.plex_collection_member(title, None)?.1
        } else {
            String::new()
        };
        let mut query = Query::new(Browse::Collections);
        let mut choices = Vec::new();
        loop {
            let page = self.browse(&query)?;
            for item in page.items {
                if item.kind != Kind::Collection {
                    continue;
                }
                let editable = if plex {
                    self.plex_collection_metadata(&item.id).is_ok_and(|row| {
                        key(&row, "librarySectionID").is_ok_and(|section| section == source_library)
                            && row["subtype"]
                                == if title.kind == Kind::Movie {
                                    "movie"
                                } else {
                                    "show"
                                }
                    })
                } else {
                    true
                };
                if editable {
                    choices.push(item);
                }
            }
            let Some(next) = page.next else {
                return Ok(choices);
            };
            query.offset = next;
        }
    }

    pub fn collection_entries(&self, collection: &str) -> Result<Vec<CollectionEntry>> {
        self.check_collection(collection)?;
        self.read_collection_entries(collection)
    }

    fn plex_collection_member(
        &self,
        title: &Item,
        expected_library: Option<&str>,
    ) -> Result<(String, String)> {
        let item = id(&title.id)?;
        let reply = self.get(&format!("library/metadata/{item}"))?;
        let container = &reply["MediaContainer"];
        let [row] = rows(container, "Metadata") else {
            anyhow::bail!("Title not found")
        };
        let kind = if title.kind == Kind::Movie {
            "movie"
        } else {
            "show"
        };
        ensure!(
            key(row, "ratingKey")? == item && row["type"] == kind,
            "Title changed"
        );
        let section =
            key(row, "librarySectionID").or_else(|_| key(container, "librarySectionID"))?;
        ensure!(
            expected_library.is_none_or(|library| library == section),
            "Choose a title from this collection's library"
        );
        Ok((item.into(), section))
    }

    fn check_jellyfin_member(&self, title: &Item) -> Result<()> {
        let key = id(&title.id)?;
        let row = self.get(&format!("Items/{key}?userId={}", self.auth.viewer))?;
        let kind = if title.kind == Kind::Movie {
            "Movie"
        } else {
            "Series"
        };
        ensure!(row["Id"] == key && row["Type"] == kind, "Title changed");
        Ok(())
    }

    fn read_collection_entries(&self, collection: &str) -> Result<Vec<CollectionEntry>> {
        let plex = self.provider() == Provider::Plex;
        let path = if plex {
            format!("library/collections/{collection}/items")
        } else {
            "Items".into()
        };
        let mut entries = Vec::new();
        let mut seen = HashSet::new();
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
                    .query(&[
                        ("userId", self.auth.viewer.as_str()),
                        ("parentId", collection),
                        ("recursive", "false"),
                    ])
                    .query(&[("startIndex", offset), ("limit", SIZE)])
            })?;
            let (container, list, total, field, title) = if plex {
                (
                    &reply["MediaContainer"],
                    "Metadata",
                    "totalSize",
                    "ratingKey",
                    "title",
                )
            } else {
                (&reply, "Items", "TotalRecordCount", "Id", "Name")
            };
            let records = rows(container, list);
            ensure!(
                container[list].is_array() || plex && container["size"] == 0,
                "Invalid collection response"
            );
            for row in records {
                let member = key(row, field)?;
                ensure!(
                    seen.insert(member.clone()),
                    "The server returned duplicate collection members"
                );
                entries.push(CollectionEntry {
                    id: member,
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
                "The server returned an incomplete collection"
            );
        }
    }

    pub fn add_collection_title(&self, collection: &str, item: &Item) -> Result<()> {
        ensure!(
            matches!(item.kind, Kind::Movie | Kind::Series),
            "Choose a movie or series"
        );
        let member = id(&item.id)?;
        let before = self.collection_entries(collection)?;
        ensure!(
            before.iter().all(|e| e.id != member),
            "Title is already in this collection"
        );
        let request = match self.provider() {
            Provider::Plex => {
                let group = self.plex_collection_metadata(collection)?;
                self.plex_collection_member(item, Some(&key(&group, "librarySectionID")?))?;
                let expected = if item.kind == Kind::Movie {
                    "movie"
                } else {
                    "show"
                };
                ensure!(
                    group["subtype"] == expected,
                    "Choose a title from this collection's library and type"
                );
                let uri = format!(
                    "server://{}/com.plexapp.plugins.library/library/metadata/{}",
                    self.auth.machine,
                    member.parse::<u64>().context("Invalid Plex title")?
                );
                self.request(
                    Method::PUT,
                    &format!("library/collections/{collection}/items"),
                )?
                .query(&[("uri", uri)])
            }
            Provider::Jellyfin => {
                self.check_jellyfin_member(item)?;
                self.request(Method::POST, &format!("Collections/{collection}/Items"))?
                    .query(&[("ids", member)])
            }
        };
        let write = send(request);
        let after = self.read_collection_entries(collection);
        let confirmed = after
            .as_ref()
            .is_ok_and(|rows| rows.iter().any(|e| e.id == member));
        if let Err(error) = write
            && (!matches!(
                error.downcast_ref::<RequestError>(),
                Some(RequestError::Unavailable)
            ) || !confirmed)
        {
            return Err(error);
        }
        ensure!(
            confirmed,
            "Could not confirm the collection update; reopen it before trying again"
        );
        Ok(())
    }

    pub fn remove_collection_title(
        &self,
        collection: &str,
        member: &str,
    ) -> Result<Vec<CollectionEntry>> {
        id(member)?;
        let before = self.collection_entries(collection)?;
        ensure!(
            before.iter().any(|e| e.id == member),
            "This collection changed. Open it again before editing."
        );
        let request = match self.provider() {
            Provider::Plex => self.request(
                Method::DELETE,
                &format!("library/collections/{collection}/items/{member}"),
            )?,
            Provider::Jellyfin => self
                .request(Method::DELETE, &format!("Collections/{collection}/Items"))?
                .query(&[("ids", member)]),
        };
        let write = send(request);
        let after = self.read_collection_entries(collection);
        if let Err(error) = write
            && (!matches!(
                error.downcast_ref::<RequestError>(),
                Some(RequestError::Unavailable)
            ) || !after
                .as_ref()
                .is_ok_and(|rows| rows.iter().all(|e| e.id != member)))
        {
            return Err(error);
        }
        let after = after
            .context("Could not confirm the collection update; reopen it before trying again")?;
        ensure!(
            after.iter().all(|e| e.id != member),
            "The server kept the collection member"
        );
        Ok(after)
    }

    pub fn move_collection_title(
        &self,
        collection: &str,
        member: &str,
        neighbor: &str,
        down: bool,
    ) -> Result<Vec<CollectionEntry>> {
        ensure!(
            self.provider() == Provider::Plex,
            "Collection ordering is not supported by this server"
        );
        id(member)?;
        id(neighbor)?;
        let mut before = self.collection_entries(collection)?;
        let from = before
            .iter()
            .position(|e| e.id == member)
            .context("This collection changed. Open it again before editing.")?;
        let to = if down {
            from.checked_add(1)
        } else {
            from.checked_sub(1)
        }
        .filter(|&i| before.get(i).is_some_and(|e| e.id == neighbor))
        .context("This collection changed. Open it again before editing.")?;
        before.swap(from, to);
        let metadata = self.plex_collection_metadata(collection)?;
        if metadata["collectionSort"] != "2" && metadata["collectionSort"] != 2 {
            send(
                self.request(Method::PUT, &format!("library/metadata/{collection}/prefs"))?
                    .query(&[("collectionSort", "2")]),
            )?;
            let current = self.read_collection_entries(collection)?;
            // Changing the sort can reveal a different stored custom order. Never apply a stale move.
            ensure!(
                current
                    .iter()
                    .map(|e| &e.id)
                    .eq(before.iter().enumerate().map(|(i, e)| if i == from {
                        &before[to].id
                    } else if i == to {
                        &before[from].id
                    } else {
                        &e.id
                    })),
                "Collection order changed. Open it again before editing."
            );
        }
        let request = self.request(
            Method::PUT,
            &format!("library/collections/{collection}/items/{member}/move"),
        )?;
        let request = if to == 0 {
            request
        } else {
            request.query(&[("after", &before[to - 1].id)])
        };
        let write = send(request);
        let after = self.read_collection_entries(collection);
        let matches =
            |rows: &[CollectionEntry]| rows.iter().map(|e| &e.id).eq(before.iter().map(|e| &e.id));
        if let Err(error) = write
            && (!matches!(
                error.downcast_ref::<RequestError>(),
                Some(RequestError::Unavailable)
            ) || !after.as_ref().is_ok_and(|rows| matches(rows)))
        {
            return Err(error);
        }
        let after = after
            .context("Could not confirm the collection order. Reopen it before trying again.")?;
        ensure!(
            matches(&after),
            "Could not confirm the collection order. Reopen it before trying again."
        );
        Ok(after)
    }
}
