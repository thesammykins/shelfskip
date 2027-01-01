use super::*;

const DISCOVER: &str = "https://discover.provider.plex.tv/";
const PAGE_SIZE: usize = 100;

pub(super) fn watchlist_guid(row: &Value) -> Option<(&str, &str)> {
    let guid = row["guid"].as_str()?;
    let prefix = match row["type"].as_str()? {
        "movie" => "plex://movie/",
        "show" => "plex://show/",
        _ => return None,
    };
    let key = guid.strip_prefix(prefix)?;
    (key.len() == 24
        && key
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)))
    .then_some((guid, key))
}

fn available(row: &Value) -> bool {
    if row["type"] == "show" {
        return scalar(row, "leafCount")
            .and_then(|n| n.parse::<u64>().ok())
            .is_some_and(|n| n > 0);
    }
    rows(row, "Media").iter().any(|media| {
        let parts = rows(media, "Part");
        !parts.is_empty()
            && parts.iter().all(|part| {
                part["key"]
                    .as_str()
                    .is_some_and(|key| !key.trim().is_empty())
                    && ["exists", "accessible"].into_iter().all(|key| {
                        part[key] != false
                            && part[key] != 0
                            && part[key] != "0"
                            && part[key] != "false"
                    })
            })
    })
}

impl Server {
    // The Discover credential is never the library grant. A saved connection
    // must still prove the account credential belongs to this viewer.
    pub(super) fn watchlist_identity(&self) -> Result<(&Account, Value)> {
        let account = self.account()?;
        let user = json(
            self.device
                .cloud(Method::GET, "user", Some(&account.token))?
                .timeout(Duration::from_secs(5)),
        )
        .map_err(|_| anyhow!("Could not verify your Plex account"))?;
        let viewer = scalar(&user, "uuid").or_else(|| scalar(&user, "id"));
        ensure!(
            viewer.as_deref() == Some(&self.auth.viewer),
            RequestError::ViewerChanged
        );
        Ok((account, user))
    }

    pub(super) fn discover(&self, account: &Account, method: Method, path: &str) -> Result<RequestBuilder> {
        Ok(self
            .device
            .http
            .request(method, format!("{DISCOVER}{path}"))
            .headers(self.device.headers(Provider::Plex, Some(&account.token))?)
            .timeout(Duration::from_secs(5)))
    }

    /// Watchlist entries playable on this viewer's server, in account order.
    /// Never present Discover-only entries in a server's playable catalogue.
    pub fn plex_account_watchlist(&self) -> Result<Vec<Item>> {
        let (account, _) = self.watchlist_identity()?;
        let mut order = Vec::new();
        let mut seen = HashSet::new();
        let mut start = 0;
        while start < 10_000 {
            let reply = json(
                self.discover(account, Method::GET, "library/sections/watchlist/all")?
                    .query(&[
                        ("X-Plex-Container-Start", start),
                        ("X-Plex-Container-Size", PAGE_SIZE),
                    ]),
            )
            .map_err(|_| anyhow!("Could not read Plex Watchlist"))?;
            let container = &reply["MediaContainer"];
            ensure!(container.is_object(), "Invalid Plex Watchlist");
            let records = rows(container, "Metadata");
            order.extend(
                records
                    .iter()
                    .filter_map(watchlist_guid)
                    .filter_map(|(guid, _)| seen.insert(guid.to_owned()).then(|| guid.to_owned())),
            );
            start += records.len();
            if records.is_empty()
                || scalar(container, "totalSize")
                    .and_then(|n| n.parse::<usize>().ok())
                    .map_or(records.len() < PAGE_SIZE, |n| start >= n)
            {
                break;
            }
        }

        let mut found = self.playable_guids(&order)?;
        Ok(order.iter().filter_map(|guid| found.remove(guid)).collect())
    }

    pub(super) fn playable_guids(&self, order: &[String]) -> Result<HashMap<String, Item>> {
        let mut found = HashMap::new();
        for (kind, prefix) in [("1", "plex://movie/"), ("2", "plex://show/")] {
            let guids: Vec<_> = order
                .iter()
                .filter(|guid| guid.starts_with(prefix))
                .cloned()
                .collect();
            for batch in guids.chunks(50) {
                let request = self
                    .request(Method::GET, "library/all")?
                    .timeout(Duration::from_secs(5))
                    .query(&[
                        ("type", kind),
                        ("guid", &batch.join(",")),
                        ("includeGuids", "1"),
                    ]);
                let mut start = 0;
                while start < 1_000 {
                    let reply = json(request.try_clone().context("Invalid Plex request")?.query(
                        &[
                            ("X-Plex-Container-Start", start),
                            ("X-Plex-Container-Size", PAGE_SIZE),
                        ],
                    ))?;
                    let container = &reply["MediaContainer"];
                    ensure!(container.is_object(), "Invalid Plex library");
                    let records = rows(container, "Metadata");
                    for row in records {
                        if let Some((guid, _)) = watchlist_guid(row)
                            && batch.iter().any(|wanted| wanted == guid)
                            && available(row)
                            && let Ok(card) = item(row, false, None, None)
                        {
                            found.entry(guid.to_owned()).or_insert(card);
                        }
                    }
                    start += records.len();
                    if records.is_empty()
                        || scalar(container, "totalSize")
                            .and_then(|n| n.parse::<usize>().ok())
                            .map_or(records.len() < PAGE_SIZE, |n| start >= n)
                    {
                        break;
                    }
                }
            }
        }
        Ok(found)
    }

    /// Resolve the current server copy before a deliberate add or removal.
    pub fn set_plex_account_watchlist(&self, item: &Item, listed: bool) -> Result<()> {
        let (account, _) = self.watchlist_identity()?;
        ensure!(
            matches!(item.kind, Kind::Movie | Kind::Series),
            "Choose a movie or series"
        );
        let reply = self.get(&format!(
            "library/metadata/{}?includeGuids=1",
            id(&item.id)?
        ))?;
        let [row] = rows(&reply["MediaContainer"], "Metadata") else {
            bail!("No matching title")
        };
        ensure!(
            scalar(row, "ratingKey").as_deref() == Some(&item.id)
                && row["type"]
                    == if item.kind == Kind::Movie {
                        "movie"
                    } else {
                        "show"
                    },
            "Plex returned a different item"
        );
        let (_, key) = watchlist_guid(row).context("Plex does not identify this title")?;
        self.change_watchlist(account, key, listed)
    }

    pub(super) fn change_watchlist(&self, account: &Account, key: &str, listed: bool) -> Result<()> {
        let action = if listed {
            "actions/addToWatchlist"
        } else {
            "actions/removeFromWatchlist"
        };
        send(
            self.discover(account, Method::PUT, action)?
                .query(&[("ratingKey", key)])
                .body(""),
        )
        .map_err(|_| {
            anyhow!("Could not confirm the Plex Watchlist change. Reopen Watchlist to check.")
        })?;
        let reply = json(self.discover(
            account,
            Method::GET,
            &format!("library/metadata/{key}/userState"),
        )?)
        .map_err(|_| {
            anyhow!("Could not confirm the Plex Watchlist change. Reopen Watchlist to check.")
        })?;
        let [state] = rows(&reply["MediaContainer"], "UserState") else {
            bail!("Plex did not confirm the Watchlist change")
        };
        ensure!(
            state["ratingKey"] == key
                && (state.get("watchlistedAt").is_some_and(|v| !v.is_null()) == listed),
            "Plex did not confirm the Watchlist change"
        );
        Ok(())
    }
}
