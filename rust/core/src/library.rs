//! Library refinements shared by the desktop catalogue and playback queues.
use crate::{Item, Kind, Server, identity::id, profiles::Provider};
use anyhow::{Result, ensure};
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, HashSet},
    sync::{
        Arc, Mutex,
        atomic::{AtomicU64, Ordering},
    },
    time::{Duration, Instant},
};

#[derive(Clone, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct LibraryFilters {
    pub genre: Option<String>,
    pub year: Option<u16>,
    pub resolution: Option<String>,
    pub collection: Option<String>,
    pub hdr: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub duration: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub status: Option<String>,
}

impl LibraryFilters {
    pub fn has_choice(&self) -> bool {
        self.genre.is_some()
            || self.year.is_some()
            || self.resolution.is_some()
            || self.collection.is_some()
    }

    pub fn is_empty(&self) -> bool {
        !self.has_choice() && !self.hdr && !self.has_item_filter()
    }

    /// Shared row predicates, unlike server-local genre and collection labels.
    pub fn has_item_filter(&self) -> bool {
        self.duration.is_some() || self.status.is_some()
    }

    pub fn validate(&self) -> Result<()> {
        for label in [&self.genre, &self.resolution, &self.collection]
            .into_iter()
            .flatten()
        {
            ensure!(
                !label.trim().is_empty() && label.len() <= 512,
                "Invalid library filter"
            );
        }
        ensure!(
            self.year.is_none_or(|year| (1..=9999).contains(&year)),
            "Invalid library year"
        );
        ensure!(
            matches!(
                self.duration.as_deref(),
                None | Some("short" | "medium" | "long")
            ),
            "Invalid library duration"
        );
        ensure!(
            self.status.as_deref() != Some("downloaded"),
            "Downloaded library filtering is not available: it requires finished local copies for this viewer"
        );
        ensure!(
            matches!(self.status.as_deref(), None | Some("watched" | "progress")),
            "Invalid library status"
        );
        Ok(())
    }

    pub(crate) fn matches_item(&self, item: &Item) -> bool {
        let duration = match self.duration.as_deref() {
            None => true,
            Some("short") => (1..3_600_000).contains(&item.duration),
            Some("medium") => (3_600_000..=7_200_000).contains(&item.duration),
            Some("long") => item.duration > 7_200_000,
            _ => false,
        };
        let status = match self.status.as_deref() {
            None => true,
            Some("watched") => item.watched,
            Some("progress") => item.resume > 0,
            _ => false,
        };
        duration && status
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum LibraryFilter {
    Genre,
    Year,
    Resolution,
    Collection,
}

impl LibraryFilter {
    pub(crate) fn name(self) -> &'static str {
        match self {
            Self::Genre => "genre",
            Self::Year => "year",
            Self::Resolution => "resolution",
            Self::Collection => "collection",
        }
    }
}

#[derive(Clone)]
pub(crate) struct Choice {
    pub key: String,
    pub label: String,
}

#[derive(Default)]
pub(crate) struct LibraryLookups {
    revision: AtomicU64,
    choices: Mutex<HashMap<(String, LibraryFilter), (Instant, Vec<Choice>)>>,
    ids: Mutex<HashMap<String, (Instant, Arc<HashSet<String>>)>>,
}

impl Server {
    pub fn library_choices(&self, library: &Item, filter: LibraryFilter) -> Result<Vec<String>> {
        Ok(self
            .library_filter_choices(library, filter)?
            .into_iter()
            .map(|choice| choice.label)
            .collect())
    }

    fn library_filter_choices(&self, library: &Item, filter: LibraryFilter) -> Result<Vec<Choice>> {
        ensure!(library.kind == Kind::Library, "Choose a library to filter");
        id(&library.id)?;
        let key = (library.id.clone(), filter);
        let revision = self.library_lookups.revision.load(Ordering::Acquire);
        const TTL: Duration = Duration::from_secs(90);
        if let Some((at, choices)) = self.library_lookups.choices.lock().unwrap().get(&key)
            && at.elapsed() < TTL
        {
            return Ok(choices.clone());
        }
        let mut choices = match self.provider() {
            Provider::Plex => self.plex_library_choices(library, filter),
            Provider::Jellyfin => self.jellyfin_library_choices(library, filter),
        }?;
        match filter {
            LibraryFilter::Year => choices
                .sort_by_key(|c| std::cmp::Reverse(c.label.parse::<u16>().unwrap_or_default())),
            LibraryFilter::Resolution => {}
            _ => choices.sort_by_cached_key(|c| c.label.to_lowercase()),
        }
        let mut labels = HashSet::new();
        choices.retain(|c| {
            !c.key.trim().is_empty() && !c.label.trim().is_empty() && labels.insert(c.label.clone())
        });
        let mut cache = self.library_lookups.choices.lock().unwrap();
        self.library_lookups.check(revision)?;
        cache.retain(|_, (at, _)| at.elapsed() < TTL);
        cache.insert(key, (Instant::now(), choices.clone()));
        Ok(choices)
    }

    pub(crate) fn local_filter_key(
        &self,
        library: &Item,
        filter: LibraryFilter,
        label: &str,
    ) -> Result<Option<String>> {
        Ok(self
            .library_filter_choices(library, filter)?
            .into_iter()
            .find(|choice| choice.label == label)
            .map(|choice| choice.key))
    }

    pub(crate) fn library_ids(
        &self,
        key: String,
        fetch: impl FnOnce() -> Result<HashSet<String>>,
    ) -> Result<Arc<HashSet<String>>> {
        const TTL: Duration = Duration::from_secs(60);
        let revision = self.library_lookups.revision.load(Ordering::Acquire);
        if let Some((at, ids)) = self.library_lookups.ids.lock().unwrap().get(&key)
            && at.elapsed() < TTL
        {
            return Ok(ids.clone());
        }
        let ids = Arc::new(fetch()?);
        let mut cache = self.library_lookups.ids.lock().unwrap();
        self.library_lookups.check(revision)?;
        cache.retain(|_, (at, _)| at.elapsed() < TTL);
        cache.insert(key, (Instant::now(), ids.clone()));
        Ok(ids)
    }
}

impl LibraryLookups {
    fn check(&self, revision: u64) -> Result<()> {
        ensure!(
            self.revision.load(Ordering::Acquire) == revision,
            "Library access changed"
        );
        Ok(())
    }

    pub(crate) fn clear(&self) {
        self.revision.fetch_add(1, Ordering::AcqRel);
        self.choices.lock().unwrap().clear();
        self.ids.lock().unwrap().clear();
    }
}
