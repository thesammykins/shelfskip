use crate::{
    Server,
    identity::{RequestError, id, send},
    profiles::Provider,
};
use anyhow::{Result, ensure};
use reqwest::Method;
use serde::{Deserialize, Serialize};
use std::{
    collections::BTreeMap,
    sync::{
        Arc,
        atomic::{AtomicU64, Ordering},
    },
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
    Clip,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub enum LibraryType {
    Movies,
    Shows,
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
    /// Explicit provider classification only. Mixed and unknown folders stay unclassified.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub library_type: Option<LibraryType>,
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
    /// Server creation time in Unix milliseconds, when supplied.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub added_at: Option<i64>,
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

    pub fn same_work(&self, other: &Self) -> bool {
        self.kind == other.kind
            && self.work_ids.iter().any(|id| other.work_ids.contains(id))
            && !self.work_ids.iter().any(|id| {
                other.work_ids.iter().any(|candidate| {
                    id != candidate && id.split(':').next() == candidate.split(':').next()
                })
            })
    }

    pub fn same_cut(&self, other: &Self) -> bool {
        self.edition
            .as_deref()
            .unwrap_or_default()
            .trim()
            .eq_ignore_ascii_case(other.edition.as_deref().unwrap_or_default().trim())
            && self.duration.abs_diff(other.duration) <= 5000
    }

    pub fn alternate_cut(&self, other: &Self) -> bool {
        self.kind == Kind::Movie
            && self.library.is_some()
            && self.library == other.library
            && self.same_work(other)
            && !self.same_cut(other)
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
    SearchAll(String),
    Tagged(SearchKind, String),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SearchKind {
    PersonSearch,
    Collection,
    Genre,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct SearchGroup {
    pub id: String,
    pub title: String,
    pub kind: SearchKind,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub item: Option<Item>,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum Order {
    #[default]
    Title,
    Newest,
    Year,
    Reverse,
    ReleaseDate,
    Rating,
    LastWatched,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Direction {
    Ascending,
    Descending,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HomeOrder {
    #[default]
    Added,
    Released,
    Unwatched,
    Title,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct PinnedLibraryView {
    pub library: String,
    pub order: Order,
    pub direction: Direction,
    pub unwatched: bool,
    pub filters: crate::LibraryFilters,
}

impl PinnedLibraryView {
    pub fn from_query(query: Query) -> Result<Self> {
        let direction = if query.descending() { Direction::Descending } else { Direction::Ascending };
        let Browse::Children(library) = query.browse else { anyhow::bail!("Choose a library view") };
        ensure!(library.kind == Kind::Library, "Choose a library view");
        query.filters.validate()?;
        ensure!(query.unwatched || !query.filters.is_empty(), "Choose a library filter first");
        Ok(Self {
            library: library.id,
            order: if query.order == Order::Reverse { Order::Title } else { query.order },
            direction,
            unwatched: query.unwatched,
            filters: query.filters,
        })
    }

    pub fn row_id(&self, scope: &str) -> String {
        let key = serde_json::to_string(&(scope, self)).expect("library view contains serializable fields");
        format!("view.{}", crate::cache::hash(&key))
    }

    pub fn valid(&self) -> bool {
        id(&self.library).is_ok() && self.filters.validate().is_ok()
            && (self.unwatched || !self.filters.is_empty())
    }
}

#[derive(Clone, Debug)]
pub struct Query {
    pub browse: Browse,
    pub offset: usize,
    pub order: Order,
    pub direction: Option<Direction>,
    pub unwatched: bool,
    pub filters: crate::LibraryFilters,
}
impl Query {
    pub fn new(browse: Browse) -> Self {
        Self {
            browse,
            offset: 0,
            order: Order::Title,
            direction: None,
            unwatched: false,
            filters: Default::default(),
        }
    }

    pub fn descending(&self) -> bool {
        self.direction
            .map_or(self.order != Order::Title, |direction| {
                direction == Direction::Descending
            })
    }
}
pub(crate) const PAGE: usize = 60;
pub(crate) const QUEUE_LIMIT: usize = 200;

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Page {
    pub items: Vec<Item>,
    pub next: Option<usize>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub groups: Vec<SearchGroup>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub search_libraries: Vec<Item>,
    #[serde(default)]
    pub ratings: Vec<TitleRating>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub extras: Vec<Extra>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Extra {
    pub id: String,
    pub title: String,
    pub kind: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Home {
    pub libraries: Vec<Item>,
    pub resume: Vec<Item>,
    pub recent: Vec<Item>,
    pub next_up: Vec<Item>,
    #[serde(default)]
    pub rows: Vec<HomeRow>,
    #[serde(skip)]
    pub channels: Vec<crate::Channel>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct HomeRow {
    pub id: String,
    pub title: String,
    pub items: Vec<Item>,
    pub failed: bool,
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

/// One subtitle track for File details. Titles stay out, as people type them.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SubtitleFormat {
    pub codec: Option<String>,
    pub language: Option<String>,
    pub forced: bool,
    /// A separate file beside the video.
    pub external: bool,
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

#[derive(Clone, Debug)]
pub(crate) enum VersionMedia {
    Single(String),
    Split(Arc<[Part]>),
}

#[derive(Debug)]
pub(crate) struct Part {
    pub path: String,
    pub duration: u64,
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
    #[serde(default)]
    pub subtitle_tracks: Vec<SubtitleFormat>,
    /// Missing transfer metadata is not evidence of SDR.
    pub hdr: Option<bool>,
    pub hdr_format: Option<HdrFormat>,
    pub dolby_vision_profile: Option<u8>,
    #[serde(skip)]
    pub(crate) original: Option<crate::downloads::Original>,
    #[serde(skip)]
    pub(crate) media: Option<VersionMedia>,
    #[serde(skip)]
    pub(crate) jellyfin_revision: Option<String>,
    #[serde(skip)]
    pub(crate) subtitles: Vec<Sidecar>,
    #[serde(skip)]
    pub(crate) plex_tracks: [Vec<i64>; 2],
    #[cfg(feature = "cast")]
    #[serde(skip)]
    pub(crate) cast_tracks: crate::cast::tracks::CastTracks,
}

impl Version {
    pub(crate) fn dimensions(&self) -> Option<[u64; 2]> {
        Some([self.width?, self.height?])
    }

    pub fn format_resolution(&self) -> Option<&'static str> {
        let (w, h) = (self.width.unwrap_or(0), self.height.unwrap_or(0));
        match (w, h) {
            (3840.., _) | (_, 2160..) => Some("4K"),
            (1920.., _) | (_, 1080..) => Some("1080p"),
            (1280.., _) | (_, 720..) => Some("720p"),
            (0, 0) => None,
            _ => Some("SD"),
        }
    }

    /// The same resolution, range and first audio track that Android describes.
    pub fn format_badges(&self) -> Vec<String> {
        let range = match self.hdr_format {
            Some(HdrFormat::DolbyVision) => Some("Dolby Vision"),
            Some(HdrFormat::Hdr10Plus) => Some("HDR10+"),
            Some(HdrFormat::Hdr10) => Some("HDR10"),
            Some(HdrFormat::Hlg) => Some("HLG"),
            Some(HdrFormat::Hdr) => Some("HDR"),
            _ => None,
        };
        let audio = self.audio.first().and_then(|track| {
            if track.atmos == Some(true) {
                return Some("Dolby Atmos".into());
            }
            Some(match track.codec.as_deref()? {
                "truehd" => "TrueHD".into(),
                "eac3" => "Dolby Digital+".into(),
                "ac3" => "Dolby Digital".into(),
                "dts" | "dca" => "DTS".into(),
                codec => codec.to_ascii_uppercase(),
            })
        });
        self.format_resolution()
            .into_iter()
            .chain(range)
            .map(str::to_owned)
            .chain(audio)
            .collect()
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Sidecar {
    #[serde(skip)]
    pub(crate) path: String,
    #[serde(skip)]
    pub(crate) sami: bool,
    pub language: String,
    pub title: String,
    pub index: Option<i64>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Chapter {
    pub start: u64,
    pub name: Option<String>,
    /// Jellyfin's chapter index and image revision, when a picture exists.
    pub image: Option<(usize, String)>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Details {
    #[serde(skip)]
    pub(crate) snapshot: Option<(Arc<AtomicU64>, u64)>,
    #[serde(skip)]
    pub(crate) jellyfin_part_count: Option<u64>,
    pub item: Item,
    pub summary: String,
    pub genres: Vec<String>,
    pub people: Vec<String>,
    #[serde(default)]
    pub cast: Vec<Person>,
    #[serde(default)]
    pub ratings: Vec<TitleRating>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub extras: Vec<Extra>,
    pub versions: Vec<Version>,
    pub guid: String,
    pub edition: Option<String>,
    pub play_count: u64,
    pub credits: Vec<Credits>,
    pub intro: Option<(u64, u64)>,
    #[serde(default)]
    pub chapters: Vec<Chapter>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct TitleRating {
    pub source: String,
    pub score: String,
    pub label: String,
    pub review_url: Option<String>,
}

impl TitleRating {
    pub(crate) fn new(
        source: &str,
        value: f64,
        audience: bool,
        review_url: Option<String>,
    ) -> Option<Self> {
        if !(0.0..=10.0).contains(&value) {
            return None;
        }
        let (name, score) = match source {
            "imdb" => ("IMDb", format!("{value:.1}")),
            "tmdb" | "themoviedb" => ("TMDB", format!("{}%", (value * 10.0).round())),
            "rottentomatoes" => (
                if audience {
                    "Rotten Tomatoes audience"
                } else {
                    "Rotten Tomatoes critics"
                },
                format!("{}%", (value * 10.0).round()),
            ),
            "audience" => ("Audience", format!("{}%", (value * 10.0).round())),
            "critic" | "critics" => ("Critics", format!("{}%", (value * 10.0).round())),
            _ => ("Rating", format!("{}%", (value * 10.0).round())),
        };
        Some(Self {
            source: source.to_owned(),
            label: format!("{name} {score}"),
            score,
            review_url,
        })
    }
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
    pub fn jellyfin_split(&self) -> bool {
        self.jellyfin_part_count.is_some()
    }

    pub(crate) fn final_credits(&self, duration: u64) -> Option<u64> {
        self.credits
            .iter()
            .filter(|c| c.start < c.end && c.end <= duration)
            .max_by_key(|c| c.start)
            .filter(|c| c.final_roll)
            .map(|c| c.start)
    }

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
        self.browse_page(q, false)
    }

    pub(crate) fn browse_page(&self, q: &Query, random: bool) -> Result<Page> {
        if !q.filters.is_empty() {
            ensure!(
                matches!(&q.browse, Browse::Children(item) if item.kind == Kind::Library),
                "Choose a library to filter"
            );
            q.filters.validate()?;
            ensure!(
                !q.unwatched || q.filters.status.is_none(),
                "Choose either Unwatched or a watch status"
            );
            ensure!(
                q.filters.status.as_deref() != Some("progress")
                    || !matches!(&q.browse, Browse::Children(item) if item.series.is_some()),
                "In-progress filtering for show libraries requires episode progress and is not available"
            );
        }
        if let Browse::Children(parent) = &q.browse {
            id(&parent.id)?;
        }
        let mut page = match self.provider() {
            Provider::Plex => self.plex_page(q, random),
            Provider::Jellyfin => self.jellyfin_page(q, random),
        }?;
        // Keep the provider's raw continuation, including on an empty filtered
        // page. Offsets must never be derived from the number of matching rows.
        page.items.retain(|item| q.filters.matches_item(item));
        self.remember_logos(&page.items);
        Ok(page)
    }

    pub fn library_queue(
        &self,
        mut query: Query,
        shuffle: bool,
        refusals: &crate::RefusalReporter,
    ) -> Result<Vec<Item>> {
        let Browse::Children(library) = &query.browse else {
            anyhow::bail!("Choose a library to play");
        };
        ensure!(library.kind == Kind::Library, "Choose a library to play");
        query.filters.validate()?;
        ensure!(
            shuffle || library.series.is_none(),
            "Choose Shuffle for a show library"
        );
        ensure!(
            library.series.is_none()
                || (query.filters.duration.is_none()
                    && query.filters.status.as_deref() != Some("progress")),
            "Play a filtered movie library: show playback cannot yet preserve these episode filters"
        );
        query.offset = 0;
        // A fresh server-random order per page can miss every matching title.
        // Scan a stable order for local predicates, then shuffle the matching
        // queue, never an unfiltered fallback.
        let random = shuffle && !query.filters.has_item_filter();
        let mut seen = std::collections::HashSet::new();
        let mut titles: Vec<Item> = Vec::new();
        loop {
            let page = self
                .browse_page(&query, random)
                .inspect_err(|error| refusals.report(Some((&query, random)), error))?;
            for item in page.items.into_iter().filter(|item| {
                (item.playable() || shuffle && item.kind == Kind::Series)
                    && seen.insert(item.id.clone())
            }) {
                if let Some(prior) = titles.iter_mut().find(|prior| item.alternate_cut(prior)) {
                    if (item.resume > 0, item.last_played) > (prior.resume > 0, prior.last_played) {
                        *prior = item;
                    }
                } else {
                    titles.push(item);
                }
            }
            let Some(next) = page.next else { break };
            // A new random order on every request can repeat the same titles.
            // Read another sample only if Jellyfin filtered out local rows.
            if titles.len() >= QUEUE_LIMIT || random && self.provider() == Provider::Plex {
                break;
            }
            ensure!(
                next > query.offset && next <= 100_000,
                "Invalid catalogue page"
            );
            query.offset = next;
        }
        titles.truncate(QUEUE_LIMIT);
        ensure!(!titles.is_empty(), "No playable titles match these filters");
        if shuffle && !random {
            titles.sort_by_cached_key(|_| uuid::Uuid::new_v4());
        }
        Ok(titles)
    }

    pub fn library_episode(&self, show: &str, unwatched: bool) -> Result<Item> {
        let mut query = Query::new(Browse::Episodes(show.into()));
        let mut episodes = Vec::new();
        loop {
            let page = self.browse(&query)?;
            episodes.extend(
                page.items
                    .into_iter()
                    .filter(|item| item.kind == Kind::Episode && (!unwatched || !item.watched)),
            );
            let Some(next) = page.next else { break };
            ensure!(
                next > query.offset && next <= 100_000,
                "Invalid catalogue page"
            );
            query.offset = next;
        }
        if episodes.iter().any(|episode| episode.season != Some(0)) {
            episodes.retain(|episode| episode.season != Some(0));
        }
        ensure!(!episodes.is_empty(), "No eligible episodes");
        let seed = uuid::Uuid::new_v4().as_u128();
        Ok(episodes.swap_remove((seed % episodes.len() as u128) as usize))
    }

    pub fn shuffle_group(&self, item: &Item) -> Result<Vec<Item>> {
        use ring::rand::{SystemRandom, generate};
        ensure!(matches!(item.kind, Kind::Playlist | Kind::Collection), "Choose a playlist or collection to shuffle");
        let mut titles = self.play_queue(item)?;
        let rng = SystemRandom::new();
        for i in (1..titles.len()).rev() {
            let bound = i as u64 + 1;
            let slot = loop {
                let bytes = generate::<[u8; 8]>(&rng)
                    .map_err(|_| anyhow::anyhow!("Could not shuffle the playlist"))?
                    .expose();
                let n = u64::from_ne_bytes(bytes);
                if n < u64::MAX - u64::MAX % bound {
                    break (n % bound) as usize;
                }
            };
            titles.swap(i, slot);
        }
        Ok(titles)
    }

    /// Keep explicit playlist repeats. Never infer a series queue at the end.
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

    pub fn home(&self, orders: &BTreeMap<String, HomeOrder>, read_channels: bool, views: &[(String, PinnedLibraryView)]) -> Result<Home> {
        std::thread::scope(|scope| {
            let mut first_error = None;
            let mut fatal_error = None;
            let mut denied_libraries = vec![];
            let stop_shelves = std::cell::Cell::new(false);
            let mut row = |id: String, title: String, result: Result<Page>| -> HomeRow {
                let (items, failed) = match result {
                    Ok(page) => (page.items, false),
                    Err(error)
                        if crate::cache::denied(&error)
                            || matches!(
                                error.downcast_ref::<RequestError>(),
                                Some(RequestError::Http(401 | 498) | RequestError::LinkRequired)
                            ) =>
                    {
                        if let Some(checks) =
                            error.downcast_ref::<crate::cache::HomeDeniedLibraries>()
                        {
                            denied_libraries.extend(checks.0.iter().cloned());
                        }
                        // Join every row: an authentication failure must not hide a
                        // concurrent access refusal or changed viewer.
                        if fatal_error.is_none() || crate::cache::denied(&error) {
                            fatal_error = Some(error);
                        }
                        stop_shelves.set(true);
                        (vec![], true)
                    }
                    Err(error) => {
                        if first_error.is_none() {
                            first_error = Some(error);
                        }
                        (vec![], true)
                    }
                };
                HomeRow {
                    id,
                    title,
                    items,
                    failed,
                }
            };
            let libraries = scope.spawn(|| self.browse(&Query::new(Browse::Libraries)));
            let resume = scope.spawn(|| self.browse(&Query::new(Browse::Resume)));
            let jellyfin = self.provider() == Provider::Jellyfin;
            let next_up =
                jellyfin.then(|| scope.spawn(|| self.browse(&Query::new(Browse::NextUp))));
            let promoted = (!jellyfin).then(|| scope.spawn(|| self.plex_home_rows()));
            let channels = read_channels.then(|| scope.spawn(|| self.channels().unwrap_or_default()));
            let libraries = row(
                "libraries".into(),
                "Libraries".into(),
                libraries.join().unwrap(),
            );
            let resume = row(
                "resume".into(),
                "Continue Watching".into(),
                resume.join().unwrap(),
            );
            let mut rows = vec![resume.clone()];
            let mut upcoming = vec![];
            if let Some(next_up) = next_up {
                let next_up = row("next_up".into(), "Next Up".into(), next_up.join().unwrap());
                upcoming.clone_from(&next_up.items);
                rows.push(next_up);
            }
            for (id, view) in views {
                if stop_shelves.get() { break; }
                let Some(library) = libraries.items.iter().find(|library| library.id == view.library) else { continue };
                let query = Query { browse: Browse::Children(Box::new(library.clone())), order: view.order,
                    direction: Some(view.direction), unwatched: view.unwatched, filters: view.filters.clone(), offset: 0 };
                let mut label = vec![library.title.clone()];
                label.extend([&view.filters.genre, &view.filters.resolution, &view.filters.collection].into_iter().flatten().cloned());
                label.extend(view.filters.year.map(|year| year.to_string()));
                if view.filters.hdr { label.push("HDR".into()); }
                if view.unwatched { label.push("Unwatched".into()); }
                if let Some(duration) = view.filters.duration.as_deref() {
                    label.push(match duration {
                        "short" => "Under an hour",
                        "medium" => "1–2 hours",
                        _ => "Over 2 hours",
                    }.into());
                }
                if let Some(status) = view.filters.status.as_deref() {
                    label.push(if status == "watched" { "Watched" } else { "In progress" }.into());
                }
                let titles = self.browse(&query);
                if titles.as_ref().is_err_and(|error| error.downcast_ref::<RequestError>().is_some_and(|error| matches!(error, RequestError::Http(404 | 410)))) {
                    continue;
                }
                let mut shelf = row(id.clone(), label.join(" · "), titles.map_err(|error| {
                    if crate::cache::denied(&error) {
                        error.context(crate::cache::HomeDeniedLibraries(crate::cache::LibraryCheck::from_query(&query).into_iter().collect()))
                    } else { error }
                }));
                shelf.items.truncate(20);
                rows.push(shelf);
            }
            if jellyfin {
                if !libraries.failed {
                    // Keep the order UserViews returns. Limit concurrent server requests.
                    for batch in libraries.items.chunks(4) {
                        if stop_shelves.get() {
                            break;
                        }
                        let requests: Vec<_> = batch
                            .iter()
                            .map(|library| {
                                let library = library.clone();
                                scope.spawn(move || {
                                    let order =
                                        orders.get(&library.id).copied().unwrap_or_default();
                                    let mut query = Query::new(Browse::Children(Box::new(library)));
                                    query.order = match order {
                                        HomeOrder::Added | HomeOrder::Unwatched => Order::Newest,
                                        HomeOrder::Released => Order::ReleaseDate,
                                        HomeOrder::Title => Order::Title,
                                    };
                                    query.unwatched = order == HomeOrder::Unwatched;
                                    self.browse(&query).map_err(|error| {
                                        if crate::cache::denied(&error) {
                                            error.context(crate::cache::HomeDeniedLibraries(
                                                crate::cache::LibraryCheck::from_query(&query)
                                                    .into_iter()
                                                    .collect(),
                                            ))
                                        } else {
                                            error
                                        }
                                    })
                                })
                            })
                            .collect();
                        for (library, request) in batch.iter().zip(requests) {
                            let mut shelf = row(
                                format!("library:{}", library.id),
                                library.title.clone(),
                                request.join().unwrap(),
                            );
                            shelf.items.truncate(20);
                            rows.push(shelf);
                        }
                    }
                }
            }
            let mut promoted_succeeded = false;
            if let Some(promoted) = promoted {
                match promoted.join().unwrap() {
                    Ok(shelves) => {
                        promoted_succeeded = true;
                        rows.extend(shelves);
                    }
                    Err(error) => {
                        rows.push(row("promoted".into(), "Plex Home rows".into(), Err(error)))
                    }
                }
            }
            if let Some(error) = fatal_error {
                return Err(if denied_libraries.is_empty() {
                    error
                } else {
                    error.context(crate::cache::HomeDeniedLibraries(denied_libraries))
                });
            }
            if libraries.failed {
                rows.push(libraries.clone());
            }
            if !promoted_succeeded
                && libraries.failed
                && rows.iter().all(|row| row.failed)
                && let Some(error) = first_error.take()
            {
                return Err(error);
            }
            let recent = rows
                .iter()
                .filter(|r| !matches!(r.id.as_str(), "resume" | "next_up") && !r.id.starts_with("view."))
                .flat_map(|r| &r.items)
                .take(PAGE)
                .cloned()
                .collect();
            Ok(Home {
                libraries: libraries.items,
                resume: resume.items,
                recent,
                next_up: upcoming,
                rows,
                channels: channels.map(|job| job.join().unwrap()).unwrap_or_default(),
            })
        })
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
