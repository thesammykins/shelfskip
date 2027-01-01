use crate::{
    Kind, Playback, RequestError,
    identity::{id, json, rows, send},
    playback::subtitle_bytes,
    profiles::Provider,
    stremio_subtitles,
};
use anyhow::{Context, Result, ensure};
use reqwest::Method;
use std::time::Duration;

#[derive(Clone)]
pub struct OnlineSubtitle {
    pub label: String,
    pub language: String,
    format: &'static str,
    locator: Locator,
}

#[derive(Clone)]
enum Locator {
    Plex { key: String, stream: u64 },
    Jellyfin(String),
    Stremio(stremio_subtitles::Subtitle),
}

fn format(codec: &str) -> Option<&'static str> {
    match codec.to_ascii_lowercase().as_str() {
        "srt" | "subrip" => Some("srt"),
        "vtt" | "webvtt" => Some("vtt"),
        _ => None,
    }
}

fn label(name: Option<&str>, provider: Option<&str>, fallback: &str) -> String {
    [
        Some(name.filter(|n| !n.is_empty()).unwrap_or(fallback)),
        provider,
    ]
    .into_iter()
    .flatten()
    .filter(|s| !s.is_empty())
    .map(|s| {
        s.chars()
            .filter(|c| !c.is_control())
            .take(150)
            .collect::<String>()
    })
    .collect::<Vec<_>>()
    .join(" · ")
}

impl Playback {
    pub fn can_search_subtitles(&self) -> bool {
        self.item.playable() && !self.offline() && !self.media.live()
    }

    pub fn can_search_stremio(&self) -> bool {
        self.can_search_subtitles()
            && self.server().provider() == Provider::Plex
            && !self.media.split()
            && matches!(self.item.kind, Kind::Movie | Kind::Episode)
    }

    pub fn search_stremio(&self, language: &str) -> Result<Vec<OnlineSubtitle>> {
        ensure!(
            self.can_search_stremio(),
            "Stremio needs an online Plex movie or episode"
        );
        let s = self.server();
        let key = id(&self.item.id)?;
        let reply = s.get(&format!("library/metadata/{key}?includeGuids=1"))?;
        let [item] = rows(&reply["MediaContainer"], "Metadata") else {
            return Ok(vec![]);
        };
        let is_key = |value: &serde_json::Value, key: &str| {
            value.as_str() == Some(key) || value.as_u64().is_some_and(|n| n.to_string() == key)
        };
        let kind = if self.item.kind == Kind::Episode {
            "episode"
        } else {
            "movie"
        };
        if !is_key(&item["ratingKey"], key)
            || item["type"] != kind
            || (self.guid != key && item["guid"] != self.guid)
        {
            return Ok(vec![]);
        }
        let show;
        let (owner, episode) = if self.item.kind == Kind::Episode {
            let number = |field: &str| {
                item[field]
                    .as_i64()
                    .and_then(|n| i32::try_from(n).ok())
                    .or_else(|| item[field].as_str()?.parse().ok())
                    .filter(|n| *n >= 0)
            };
            let (Some(season), Some(number)) = (number("parentIndex"), number("index")) else {
                return Ok(vec![]);
            };
            let Some(parent) = self.item.series.as_deref() else {
                return Ok(vec![]);
            };
            if !is_key(&item["grandparentRatingKey"], parent)
                || self.item.season != Some(season as u64)
                || self.item.number != Some(number as u64)
            {
                return Ok(vec![]);
            }
            let parent = id(parent)?;
            show = s.get(&format!("library/metadata/{parent}?includeGuids=1"))?;
            let [owner] = rows(&show["MediaContainer"], "Metadata") else {
                return Ok(vec![]);
            };
            if !is_key(&owner["ratingKey"], parent)
                || owner["type"] != "show"
                || item["grandparentGuid"]
                    .as_str()
                    .is_some_and(|guid| owner["guid"] != guid)
            {
                return Ok(vec![]);
            }
            (owner, Some((season, number)))
        } else {
            (item, None)
        };
        let mut ids = owner["guid"]
            .as_str()
            .into_iter()
            .chain(
                rows(owner, "Guid")
                    .iter()
                    .filter_map(|row| row["id"].as_str()),
            )
            .filter_map(|guid| guid.strip_prefix("imdb://"))
            .filter(|id| stremio_subtitles::valid_imdb(id));
        let Some(imdb) = ids.next() else {
            return Ok(vec![]);
        };
        if ids.any(|other| other != imdb)
            || (episode.is_none()
                && self
                    .item
                    .work_ids
                    .iter()
                    .any(|id| id.strip_prefix("imdb:").is_some_and(|id| id != imdb)))
        {
            return Ok(vec![]);
        }
        Ok(stremio_subtitles::search(imdb, episode, language)?
            .into_iter()
            .take(50)
            .map(|track| OnlineSubtitle {
                label: label(
                    Some(&track.label),
                    Some("OpenSubtitles via Stremio"),
                    "Subtitle",
                ),
                language: track.language.clone(),
                format: track.format,
                locator: Locator::Stremio(track),
            })
            .collect())
    }

    pub fn search_subtitles(&self, language: &str) -> Result<Vec<OnlineSubtitle>> {
        ensure!(
            self.can_search_subtitles(),
            "Subtitle search needs an online video"
        );
        let (short, wide) =
            crate::profiles::subtitle_language(language).context("Choose a subtitle language")?;
        let s = self.server();
        let result = match s.provider() {
            Provider::Plex => {
                let path = format!("library/metadata/{}/subtitles", id(&self.item.id)?);
                let reply = json(
                    s.request(Method::GET, &path)?
                        .query(&[
                            ("language", short),
                            ("hearingImpaired", "0"),
                            ("forced", "0"),
                        ])
                        .timeout(Duration::from_secs(30)),
                )?;
                let c = &reply["MediaContainer"];
                if c["size"] == 0 && c.get("Stream").is_none() {
                    return Ok(vec![]);
                }
                c["Stream"]
                    .as_array()
                    .context("Invalid subtitle results")?
                    .iter()
                    .filter_map(|r| {
                        let key = r["key"]
                            .as_str()
                            .filter(|key| !key.is_empty() && key.len() <= 4096)?;
                        let stream = r["id"]
                            .as_u64()
                            .or_else(|| r["id"].as_str()?.parse().ok())
                            .filter(|n| *n > 0)?;
                        Some(OnlineSubtitle {
                            label: label(
                                r["title"].as_str().or_else(|| r["displayTitle"].as_str()),
                                r["providerTitle"].as_str(),
                                key.rsplit('/').next().unwrap_or("Subtitle"),
                            ),
                            language: short.into(),
                            format: format(r["codec"].as_str()?)?,
                            locator: Locator::Plex {
                                key: key.into(),
                                stream,
                            },
                        })
                    })
                    .take(50)
                    .collect()
            }
            Provider::Jellyfin => {
                let viewer = s.get("Users/Me")?;
                ensure!(viewer["Id"] == s.auth.viewer, RequestError::ViewerChanged);
                let policy = &viewer["Policy"];
                ensure!(
                    policy["IsAdministrator"] == true || policy["EnableSubtitleManagement"] == true,
                    RequestError::Http(403)
                );
                let path = format!(
                    "Items/{}/RemoteSearch/Subtitles/{wide}",
                    id(self.source_id())?
                );
                let reply = json(
                    s.request(Method::GET, &path)?
                        .timeout(Duration::from_secs(30)),
                )?;
                reply
                    .as_array()
                    .context("Invalid subtitle results")?
                    .iter()
                    .filter_map(|r| {
                        let key = r["Id"]
                            .as_str()
                            .filter(|key| !matches!(*key, "" | "." | "..") && key.len() <= 4096)?;
                        Some(OnlineSubtitle {
                            label: label(
                                r["Name"].as_str(),
                                r["ProviderName"].as_str(),
                                "Subtitle",
                            ),
                            language: short.into(),
                            format: format(r["Format"].as_str()?)?,
                            locator: Locator::Jellyfin(key.into()),
                        })
                    })
                    .take(50)
                    .collect()
            }
        };
        Ok(result)
    }

    pub fn download_subtitle(&self, selected: &OnlineSubtitle) -> Result<Vec<u8>> {
        ensure!(
            self.can_search_subtitles(),
            "Subtitle search needs an online video"
        );
        let s = self.server();
        match (&selected.locator, s.provider()) {
            (Locator::Stremio(track), Provider::Plex) if self.can_search_stremio() => {
                track.download()
            }
            (Locator::Plex { key, stream }, Provider::Plex) => {
                let endpoint = format!("library/metadata/{}/subtitles", id(&self.item.id)?);
                send(s.request(Method::PUT, &endpoint)?.query(&[("key", key)]))?;
                let path = format!(
                    "library/streams/{stream}.{}?encoding=utf-8",
                    selected.format
                );
                for delay in [0, 250, 500, 1000, 2000, 4000] {
                    std::thread::sleep(Duration::from_millis(delay));
                    match send(
                        s.request(Method::GET, &path)?
                            .timeout(Duration::from_secs(4))
                            .header("Accept", "*/*"),
                    ) {
                        Ok(response) => return subtitle_bytes(response),
                        Err(e)
                            if e.downcast_ref::<RequestError>()
                                .is_some_and(|e| matches!(e, RequestError::Http(404))) => {}
                        Err(e) => return Err(e),
                    }
                }
                anyhow::bail!("Subtitle unavailable")
            }
            (Locator::Jellyfin(key), Provider::Jellyfin) => {
                let mut url = s.base.join("Providers/Subtitles/Subtitles/")?;
                url.path_segments_mut().unwrap().pop_if_empty().push(key);
                subtitle_bytes(send(
                    s.request(Method::GET, url.as_str())?
                        .timeout(Duration::from_secs(30))
                        .header("Accept", "*/*"),
                )?)
            }
            _ => anyhow::bail!("Search for subtitles on this server"),
        }
    }
}
