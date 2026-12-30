use crate::{
    Server,
    identity::{id, send},
    profiles::Provider,
};
use anyhow::{Result, ensure};
use reqwest::Method;
use serde::{Deserialize, Serialize};
use std::sync::{
    Arc,
    atomic::{AtomicU64, Ordering},
};

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub enum Kind {
    Library,
    Movie,
    Series,
    Season,
    Episode,
    Collection,
    Playlist,
    Channel,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Item {
    pub id: String,
    /// Compare only within the same kind. Never use these as local playback or progress keys.
    #[serde(default)]
    pub work_ids: Vec<String>,
    pub edition: Option<String>,
    pub title: String,
    pub kind: Kind,
    pub library: Option<String>,
    pub series: Option<String>,
    pub series_title: Option<String>,
    pub season: Option<u64>,
    pub number: Option<u64>,
    pub episode_end: Option<u64>,
    pub last_played: Option<i64>,
    pub year: Option<u64>,
    /// Calendar date at the supplied precision: YYYY, YYYY-MM or YYYY-MM-DD.
    pub release_date: Option<String>,
    /// Series and seasons only. Missing counts are not zero.
    pub unwatched_episodes: Option<u64>,
    pub total_episodes: Option<u64>,
    pub duration: u64,
    pub resume: u64,
    pub watched: bool,
    pub favorite: bool,
    pub poster: Option<String>,
    /// Opaque server revisions. Older snapshots have only the item IDs.
    #[serde(default)]
    pub poster_revision: Option<String>,
    #[serde(default)]
    pub backdrop_revision: Option<String>,
    /// Opaque, revisioned artwork key. A missing key can still resolve to the owning show.
    #[serde(default)]
    pub logo: Option<String>,
}

pub(crate) fn release_date(value: &serde_json::Value, year: Option<u64>) -> Option<String> {
    use chrono::{DateTime, NaiveDate};

    let date = value.as_str().unwrap_or_default().trim();
    let iso = date.bytes().take(10).enumerate().all(|(i, c)| match i {
        4 | 7 => c == b'-',
        _ => c.is_ascii_digit(),
    });
    if iso && !date.starts_with("0000") {
        match date.len() {
            4 => return Some(date.into()),
            7 if ("01"..="12").contains(&&date[5..]) => return Some(date.into()),
            10 if NaiveDate::parse_from_str(date, "%Y-%m-%d").is_ok() => return Some(date.into()),
            // Jellyfin sends a timestamp. Converting to the viewer's zone can change the day.
            11.. if let Ok(at) = DateTime::parse_from_rfc3339(date) => {
                return Some(at.date_naive().to_string());
            }
            _ => {}
        }
    }
    year.filter(|y| (1..=9999).contains(y))
        .map(|y| format!("{y:04}"))
}

/// Only explicitly supplied film and series IDs can link two servers. An ambiguous
/// record cannot be the bridge between two otherwise unrelated copies.
pub(crate) fn work_ids<'a>(
    kind: &Kind,
    ids: impl Iterator<Item = (&'a str, &'a str)>,
) -> Vec<String> {
    if !matches!(kind, Kind::Movie | Kind::Series) {
        return vec![];
    }
    let mut tmdb = None;
    let mut imdb = None;
    for (provider, raw) in ids {
        let value = raw.trim();
        let (slot, digits) = if provider.eq_ignore_ascii_case("tmdb") {
            (&mut tmdb, value)
        } else if provider.eq_ignore_ascii_case("imdb") && value.starts_with("tt") {
            (&mut imdb, &value[2..])
        } else {
            continue;
        };
        if !digits.bytes().all(|c| c.is_ascii_digit()) || digits.parse::<u64>().unwrap_or(0) == 0 {
            continue;
        }
        if slot.replace(value).is_some_and(|old| old != value) {
            return vec![];
        }
    }
    tmdb.into_iter()
        .map(|n| format!("tmdb:{n}"))
        .chain(imdb.map(|n| format!("imdb:{n}")))
        .collect()
}

impl Item {
    pub fn playable(&self) -> bool {
        matches!(self.kind, Kind::Movie | Kind::Episode)
    }
    pub fn label(&self) -> String {
        match (&self.series_title, self.season, self.number) {
            (Some(show), Some(s), Some(n)) if self.kind == Kind::Episode => {
                format!("{show} · S{s:02} E{n:02} · {}", self.title)
            }
            _ => self.title.clone(),
        }
    }
}

#[derive(Clone, Debug)]
pub enum Browse {
    Libraries,
    Resume,
    Recent,
    NextUp,
    Favorites,
    Playlists,
    Collections,
    Children(Box<Item>),
    Episodes(String),
    Person(String),
    Search(String),
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Order {
    #[default]
    Title,
    Newest,
    Year,
    Reverse,
    ReleaseDate,
}

#[derive(Clone, Debug)]
pub struct Query {
    pub browse: Browse,
    pub offset: usize,
    pub order: Order,
    pub unwatched: bool,
}
impl Query {
    pub fn new(browse: Browse) -> Self {
        Self {
            browse,
            offset: 0,
            order: Order::Title,
            unwatched: false,
        }
    }
}
pub(crate) const PAGE: usize = 60;

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Page {
    pub items: Vec<Item>,
    pub next: Option<usize>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Home {
    pub libraries: Vec<Item>,
    pub resume: Vec<Item>,
    pub recent: Vec<Item>,
    pub next_up: Vec<Item>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum HdrFormat {
    Sdr,
    Hdr,
    Hdr10,
    Hdr10Plus,
    Hlg,
    DolbyVision,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioFormat {
    pub codec: Option<String>,
    pub channels: Option<u32>,
    /// A count of six does not distinguish 5.1 from 6.0.
    pub layout: Option<String>,
    pub atmos: Option<bool>,
    pub dts_x: Option<bool>,
}

/// Codec and container fields are short identifiers, never file paths or display titles.
pub(crate) fn format_id(value: &serde_json::Value) -> Option<String> {
    let name = value.as_str()?.trim();
    (name.len() <= 32 && id(name).is_ok()).then(|| name.to_ascii_lowercase())
}

pub(crate) fn file_size(value: &serde_json::Value) -> Option<u64> {
    value.as_i64().filter(|n| *n > 0).map(|n| n as u64)
}

pub(crate) fn version_label(
    height: Option<u64>,
    codec: Option<&str>,
    extra: Option<&str>,
) -> String {
    let mut parts: Vec<_> = height.map(|h| format!("{h}p")).into_iter().collect();
    parts.extend(
        [codec, extra]
            .into_iter()
            .flatten()
            .map(str::to_ascii_uppercase),
    );
    if parts.is_empty() {
        "Original".into()
    } else {
        parts.join(" · ")
    }
}

impl AudioFormat {
    pub(crate) fn from_stream(
        codec: &serde_json::Value,
        channels: &serde_json::Value,
        layout: &serde_json::Value,
        profile: &serde_json::Value,
    ) -> Self {
        // Plex reports profiles such as "Dolby TrueHD + Dolby Atmos". Never inspect titles.
        let mut audio = Self {
            codec: format_id(codec),
            channels: channels
                .as_u64()
                .and_then(|n| u32::try_from(n).ok())
                .filter(|n| *n > 0),
            layout: layout
                .as_str()
                .map(str::trim)
                .filter(|s| {
                    !s.is_empty()
                        && s.len() <= 64
                        && s.bytes()
                            .all(|b| b.is_ascii_alphanumeric() || b".()+- _".contains(&b))
                })
                .map(str::to_owned),
            atmos: None,
            dts_x: None,
        };
        if let Some(profile) = profile.as_str() {
            for part in profile.split('+') {
                match part.trim().to_ascii_lowercase().as_str() {
                    "atmos" | "dolby atmos" | "dolbyatmos" => audio.atmos = Some(true),
                    "dts:x" | "dtsx" | "dts:x imax" => audio.dts_x = Some(true),
                    _ => {}
                }
            }
        }
        audio
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Version {
    pub id: String,
    pub label: String,
    pub duration: u64,
    pub width: Option<u64>,
    pub height: Option<u64>,
    pub codec: Option<String>,
    pub bitrate_bps: Option<u64>,
    pub container: Option<String>,
    /// Display metadata, independent of the permission to download this version.
    pub size_bytes: Option<u64>,
    #[serde(default)]
    pub audio: Vec<AudioFormat>,
    /// Missing transfer metadata is not evidence of SDR.
    pub hdr: Option<bool>,
    pub hdr_format: Option<HdrFormat>,
    pub dolby_vision_profile: Option<u8>,
    #[serde(skip)]
    pub(crate) original: Option<crate::downloads::Original>,
    #[serde(skip)]
    pub(crate) path: String,
    #[serde(skip)]
    pub(crate) subtitles: Vec<Sidecar>,
}

impl Version {
    pub(crate) fn dimensions(&self) -> Option<[u64; 2]> {
        Some([self.width?, self.height?])
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Sidecar {
    #[serde(skip)]
    pub(crate) path: String,
    pub language: String,
    pub title: String,
    pub index: Option<i64>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Details {
    #[serde(skip)]
    pub(crate) snapshot: Option<(Arc<AtomicU64>, u64)>,
    pub item: Item,
    pub summary: String,
    pub genres: Vec<String>,
    pub people: Vec<String>,
    #[serde(default)]
    pub cast: Vec<Person>,
    pub versions: Vec<Version>,
    pub guid: String,
    pub edition: Option<String>,
    pub play_count: u64,
    pub credits: Vec<Credits>,
    pub intro: Option<(u64, u64)>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Person {
    /// Opaque key for Browse::Person on this server. Names are not identities.
    pub id: Option<String>,
    pub name: String,
    pub role: Option<String>,
    pub director: bool,
    pub portrait: Option<String>,
}

pub(crate) fn billing(people: impl Iterator<Item = Person>) -> Vec<Person> {
    let (directors, mut actors): (Vec<_>, Vec<_>) = people.partition(|p| p.director);
    let after_leads = actors.len().min(3);
    actors.splice(after_leads..after_leads, directors);
    actors
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Credits {
    pub start: u64,
    pub end: u64,
    pub final_roll: bool,
}

impl Details {
    pub fn belongs_to(&self, server: &Server) -> bool {
        self.snapshot
            .as_ref()
            .is_some_and(|(connection, _)| Arc::ptr_eq(connection, &server.progress_revision))
    }

    pub fn fresh_for(&self, server: &Server) -> bool {
        // A saved page, another sign-in or a page from before the last
        // checkpoint cannot dictate where the next play starts.
        self.belongs_to(server)
            && self
                .snapshot
                .as_ref()
                .is_some_and(|(connection, revision)| {
                    connection.load(Ordering::Acquire) == *revision
                })
    }
}

impl Server {
    pub fn browse(&self, q: &Query) -> Result<Page> {
        if let Browse::Children(parent) = &q.browse {
            id(&parent.id)?;
        }
        let page = match self.provider() {
            Provider::Plex => self.plex_page(q),
            Provider::Jellyfin => self.jellyfin_page(q),
        }?;
        self.remember_logos(&page.items);
        Ok(page)
    }

    /// Resolve Play on a show or a folder off the player thread. Keep explicit
    /// playlist repeats. Never infer a series queue for the end of a playlist.
    pub fn play_queue(&self, item: &Item) -> Result<Vec<Item>> {
        const LIMIT: usize = 200;
        let episodes = matches!(item.kind, Kind::Series | Kind::Episode | Kind::Season);
        let query = match item.kind {
            Kind::Movie => return Ok(vec![item.clone()]),
            Kind::Series => Browse::Episodes(item.id.clone()),
            Kind::Episode => match &item.series {
                Some(id) => Browse::Episodes(id.clone()),
                None => return Ok(vec![item.clone()]),
            },
            _ => Browse::Children(Box::new(item.clone())),
        };
        let mut request = Query::new(query);
        let mut titles = Vec::new();
        loop {
            let page = self.browse(&request)?;
            titles.extend(page.items.into_iter().filter(Item::playable));
            let Some(next) = page.next else { break };
            if !episodes && titles.len() >= LIMIT {
                break;
            }
            ensure!(
                next > request.offset && next <= 100_000,
                "Invalid catalogue page"
            );
            request.offset = next;
        }
        if episodes {
            titles.sort_by_key(|e| (e.season, e.number));
            let latest = titles
                .iter()
                .enumerate()
                .filter(|(_, e)| e.watched || e.resume > 0 || e.last_played.is_some())
                .max_by_key(|(i, e)| (e.last_played, *i));
            let resumed = latest.filter(|(_, e)| (1..e.duration).contains(&e.resume));
            let start = if item.kind == Kind::Episode {
                let Some(i) = titles.iter().position(|e| e.id == item.id) else {
                    return Ok(vec![item.clone()]);
                };
                i
            } else if let Some((i, _)) = resumed {
                i
            } else {
                let regular = titles.iter().any(|e| e.season != Some(0));
                let wanted = |e: &Item| !regular || e.season != Some(0);
                let from = titles
                    .iter()
                    .enumerate()
                    .filter(|(_, e)| {
                        wanted(e) && (e.watched || e.resume > 0 || e.last_played.is_some())
                    })
                    .max_by_key(|(i, e)| (e.last_played, *i))
                    .map_or(0, |(i, _)| i);
                let mut covered = None;
                let mut first_gap = None;
                let mut next = None;
                for (i, e) in titles.iter().enumerate().filter(|(_, e)| wanted(e)) {
                    if e.watched {
                        covered = covered.max(e.season.zip(e.episode_end));
                    } else if e
                        .season
                        .zip(e.number)
                        .is_none_or(|slot| Some(slot) > covered)
                    {
                        first_gap.get_or_insert(i);
                        if i >= from {
                            next = Some(i);
                            break;
                        }
                    }
                }
                next.or(first_gap)
                    .or_else(|| titles.iter().position(wanted))
                    .unwrap_or(0)
            };
            titles.drain(..start);
            let specials = titles.first().is_some_and(|e| e.season == Some(0));
            let mut through = None;
            titles.retain(|e| {
                if (e.season == Some(0)) != specials {
                    return false;
                }
                if let Some(slot) = e.season.zip(e.number) {
                    if through.is_some_and(|last| slot <= last) {
                        return false;
                    }
                    through = Some((slot.0, slot.1.max(e.episode_end.unwrap_or(slot.1))));
                }
                true
            });
        }
        titles.truncate(LIMIT);
        Ok(titles)
    }

    pub fn home(&self) -> Result<Home> {
        let (tx, rx) = std::sync::mpsc::channel();
        for browse in [
            Browse::Libraries,
            Browse::Resume,
            Browse::Recent,
            Browse::NextUp,
        ] {
            let client = self.clone();
            let tx = tx.clone();
            std::thread::spawn(move || {
                let result = client.browse(&Query::new(browse.clone()));
                let _ = tx.send((browse, result));
            });
        }
        drop(tx);
        let mut home = Home {
            libraries: vec![],
            resume: vec![],
            recent: vec![],
            next_up: vec![],
        };
        // A quick outage on one shelf must not hide a denial on another.
        let mut failure = None;
        for (query, page) in rx {
            let page = match page {
                Ok(page) => page,
                Err(error) if crate::cache::denied(&error) => return Err(error),
                Err(error) => {
                    failure.get_or_insert(error);
                    continue;
                }
            };
            match query {
                Browse::Libraries => home.libraries = page.items,
                Browse::Resume => home.resume = page.items,
                Browse::Recent => home.recent = page.items,
                Browse::NextUp => home.next_up = page.items,
                _ => unreachable!(),
            }
        }
        failure.map_or(Ok(home), Err)
    }

    pub fn details(&self, item: &str, library: Option<&str>) -> Result<Details> {
        self.read_details(item, library, None)
    }

    pub(crate) fn read_details(
        &self,
        item: &str,
        library: Option<&str>,
        preview: Option<&dyn Fn(Details)>,
    ) -> Result<Details> {
        id(item)?;
        let revision = self.progress_revision.load(Ordering::Acquire);
        let mut details = match self.provider() {
            Provider::Plex => self.plex_details(item),
            Provider::Jellyfin => self.jellyfin_details(item, library, preview),
        }?;
        details.snapshot = Some((self.progress_revision.clone(), revision));
        if details.item.library.is_none() {
            details.item.library = library.map(str::to_owned);
        }
        self.remember_logos(std::slice::from_ref(&details.item));
        Ok(details)
    }

    pub(crate) fn mark(&self, item: &str, watched: bool) -> Result<()> {
        id(item)?;
        let (method, path) = match self.provider() {
            Provider::Plex => (
                Method::PUT,
                format!(
                    ":/{}scrobble?identifier=com.plexapp.plugins.library&key={item}",
                    if watched { "" } else { "un" }
                ),
            ),
            Provider::Jellyfin => (
                if watched {
                    Method::POST
                } else {
                    Method::DELETE
                },
                format!("UserPlayedItems/{item}?userId={}", self.auth.viewer),
            ),
        };
        send(self.request(method, &path)?)?;
        Ok(())
    }
}
