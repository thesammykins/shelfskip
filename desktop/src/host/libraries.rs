//! Each side keeps its own credentials, catalogue, progress journal and files.
//! Only identifiers cross this boundary. No server accepts ':' in an item id.
use super::{Device, Item, Login, Server, Video, Viewer};
use anyhow::{Context, Result, ensure};
use keyring::{Entry, Error};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use shelfskip_core::{Browse, Journal, Kind, Query, RequestError, Version, profiles::Provider};
use std::{
    collections::{HashSet, VecDeque},
    path::Path,
    sync::mpsc,
    thread,
};

mod ordered;
mod ordered_browse;
mod selected;
#[path = "season_together.rs"]
mod season_together;

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Pair {
    primary: String,
    secondary: String,
    prefer: String,
}

impl Pair {
    pub(super) fn validate(&self, primary: &[Item], secondary: &[Item]) -> Result<()> {
        let left = primary.iter().find(|i| i.id == self.primary && i.kind == Kind::Library)
            .context("Refresh available libraries")?;
        let right = secondary.iter().find(|i| i.id == self.secondary && i.kind == Kind::Library)
            .context("Refresh available libraries")?;
        ensure!(left.library_type.is_some() && left.library_type == right.library_type,
            "Choose libraries of the same type");
        Ok(())
    }
}

pub(super) struct Link {
    server: Server,
    rules: Vec<Pair>,
}

pub(super) fn choices(primary: Server, second: Box<Server>, cache: &Path) -> Result<Login> {
    ensure!(
        primary.provider() != second.provider(),
        "Choose the other provider"
    );
    let read = |server: &Server| -> Result<Vec<Item>> {
        let mut query = Query::new(Browse::Libraries);
        let mut libraries = Vec::new();
        let mut seen = HashSet::new();
        loop {
            let page = server.browse(&query)?;
            libraries.extend(
                page.items.into_iter().filter(|item| {
                    item.kind == Kind::Library && seen.insert(item.id.clone())
                }),
            );
            let Some(next) = page.next else { break };
            ensure!(next > query.offset, "Invalid library continuation");
            query.offset = next;
        }
        Ok(libraries)
    };
    let left = match read(&primary) {
        Ok(items) => items,
        Err(error) => return Login::recovery_error(&primary, cache, error),
    };
    let right = match read(&second) {
        Ok(items) => items,
        Err(error) => return Login::recovery_error(&second, cache, error),
    };
    Ok(Login::Sources(second, left, right))
}

impl Link {
    fn rules(input: &Value) -> Result<Vec<Pair>> {
        let pairs: Vec<Pair> = serde_json::from_value(input.clone()).context("Choose libraries")?;
        let mut left = HashSet::new();
        let mut right = HashSet::new();
        for p in &pairs {
            for id in [&p.primary, &p.secondary] {
                ensure!(
                    !id.is_empty()
                        && id.len() <= 512
                        && id
                            .bytes()
                            .all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b)),
                    "Invalid library"
                );
            }
            ensure!(
                left.insert(&p.primary) && right.insert(&p.secondary),
                "Choose each library only once"
            );
            ensure!(
                matches!(p.prefer.as_str(), "Plex" | "Jellyfin" | "best"),
                "Choose a copy preference"
            );
        }
        Ok(pairs)
    }

    pub fn new(server: Server, left: &[Item], right: &[Item], input: &Value) -> Result<Self> {
        let rules = Self::rules(input)?;
        for p in &rules {
            p.validate(left, right)?;
        }
        Ok(Self { server, rules })
    }

    fn entry(device: &Device) -> Result<Entry> {
        Ok(Entry::new("com.sammykins.shelfskip.pair", device.id())?)
    }

    pub fn read(device: &Device, primary: &Server) -> Result<Option<Box<Self>>> {
        let saved: Value = match Self::entry(device)?.get_secret() {
            Ok(bytes) => serde_json::from_slice(&bytes)?,
            Err(Error::NoEntry) => return Ok(None),
            Err(e) => return Err(e.into()),
        };
        if saved["scope"] != primary.scope() {
            return Ok(None);
        }
        let server = device.restore(&serde_json::to_vec(&saved["credential"])?)?;
        ensure!(
            server.provider() != primary.provider(),
            "Invalid server pair"
        );
        Ok(Some(Box::new(Self {
            server,
            rules: Self::rules(&saved["rules"])?,
        })))
    }

    pub fn write(device: &Device, primary: &Server, link: Option<&Self>) -> Result<()> {
        let Some(link) = link else {
            return Self::forget(device);
        };
        let credential: Value = serde_json::from_slice(&link.server.credentials()?)?;
        let saved = json!({"scope":primary.scope(),"rules":link.rules,"credential":credential});
        Self::entry(device)?
            .set_secret(&serde_json::to_vec(&saved)?)
            .context("Unlock the keyring to save these libraries")
    }

    pub fn forget(device: &Device) -> Result<()> {
        match Self::entry(device)?.delete_credential() {
            Ok(()) | Err(Error::NoEntry) => Ok(()),
            Err(e) => Err(e).context("Unlock the keyring to remove the other server"),
        }
    }
}

enum Resume {
    Refused(usize, anyhow::Error),
    Ready(Result<Option<Value>>),
}

struct WatchlistRead {
    scope: String,
    request: Value,
    result: mpsc::Receiver<Result<Vec<Item>>>,
}

#[derive(Default)]
pub(super) struct Sources {
    pub other: Option<Viewer>,
    pub rules: Vec<Pair>,
    season_together: season_together::SeasonTogether,
    playing_other: bool,
    cast_origin: Option<Value>,
    plan_other: bool,
    reading_both: bool,
    requested: Value,
    // Published version -> actual title on that server. Never use one server's
    // rating key or queue with the other server's version.
    // Palette searches replace `requested` while the detail view stays open.
    origin: Option<String>,
    copies: Vec<(String, String)>,
    resume: Option<(Value, mpsc::Receiver<Resume>)>,
    watchlist_read: Vec<WatchlistRead>,
    results: [Option<Value>; 2],
    downloads: std::collections::BTreeMap<String, Vec<Value>>,
    ordered: ordered_browse::Browse,
    selected: selected::Plex,
}

fn other(id: &Value) -> bool {
    id.as_str().is_some_and(|id| id.starts_with("b:"))
}

fn denied(event: &Value) -> bool {
    event["status"] == 403 || event["reason"] == "viewer_changed"
}

fn same_work(a: &Item, b: &Item) -> bool {
    a.kind == b.kind
        && a.work_ids.iter().any(|id| b.work_ids.contains(id))
        && !a.work_ids.iter().any(|id| {
            b.work_ids
                .iter()
                .any(|other| id != other && id.split(':').next() == other.split(':').next())
        })
}

fn same_cut(a: &Item, b: &Item) -> bool {
    a.edition
        .as_deref()
        .unwrap_or_default()
        .trim()
        .eq_ignore_ascii_case(b.edition.as_deref().unwrap_or_default().trim())
        && a.duration.abs_diff(b.duration) <= 5000
}

fn copy_rank(
    playable: bool,
    preferred: bool,
    height: Option<u64>,
    width: Option<u64>,
    hdr: bool,
    bitrate: Option<u64>,
) -> impl Ord + use<> {
    (playable, preferred, height, width, hdr, bitrate)
}

fn qualified(item: &Item, secondary: bool) -> String {
    if secondary {
        format!("b:{}", item.id)
    } else {
        item.id.clone()
    }
}

fn qualify(id: &mut Value, prefix: &str) {
    if let Some(raw) = id.as_str() {
        *id = json!(format!("{prefix}{raw}"));
    }
}

pub(super) fn qualify_item(item: &mut Value, prefix: &str) {
    for k in ["id", "poster", "library", "series"] {
        if let Some(id) = item.get_mut(k) {
            qualify(id, prefix);
        }
    }
}

fn tag_event(e: &mut Value) {
    qualify_event(e, "b:");
}

fn qualify_event(e: &mut Value, prefix: &str) {
    match e["event"].as_str().unwrap_or_default() {
        "changed" | "saved" | "pending" | "queue" | "opening" | "art" | "cast_failed"
        | "collection_access" => {
            if e["event"] == "art"
                && prefix != "b:"
                && let Some(id) = e["id"].as_str()
                && let Some((head, raw)) = id.rsplit_once(':')
                && head.starts_with("logo:")
            {
                e["id"] = json!(format!("{head}:{prefix}{raw}"));
            } else {
                qualify(&mut e["id"], prefix);
            }
            for item in e["watchlist"].as_array_mut().into_iter().flatten() {
                qualify_item(item, prefix);
            }
        }
        "profile" => qualify(&mut e["library"], prefix),
        "ready" | "next" => {
            qualify_item(&mut e["item"], prefix);
            if let Some(chapters) = e["chapters"].as_array_mut() {
                for chapter in chapters {
                    qualify(&mut chapter["image"], prefix);
                }
            }
        }
        "home" | "page" => {
            if let Some(groups) = e["data"].get_mut("groups").and_then(Value::as_array_mut) {
                for group in groups {
                    qualify(&mut group["id"], prefix);
                    if let Some(item) = group.get_mut("item") {
                        qualify_item(item, prefix);
                    }
                }
            }
            for key in [
                "libraries",
                "search_libraries",
                "watchlist",
                "recent",
                "next_up",
                "resume",
                "items",
                "extras",
            ] {
                if let Some(items) = e["data"].get_mut(key).and_then(Value::as_array_mut) {
                    for item in items {
                        qualify_item(item, prefix);
                    }
                }
            }
            for shelf in e["data"]["rows"].as_array_mut().into_iter().flatten() {
                if !shelf["id"].as_str().is_some_and(|id| matches!(id, "resume" | "next_up") || id.starts_with("view.")) {
                    qualify(&mut shelf["id"], prefix);
                }
                for item in shelf["items"].as_array_mut().into_iter().flatten() {
                    qualify_item(item, prefix);
                }
            }
        }
        "downloads" => {
            for row in e["items"].as_array_mut().into_iter().flatten() {
                qualify_item(&mut row["item"], prefix);
            }
        }
        "details" => {
            let d = &mut e["data"];
            qualify_item(&mut d["item"], prefix);
            for k in ["versions", "cuts", "cast", "extras"] {
                for row in d
                    .get_mut(k)
                    .and_then(Value::as_array_mut)
                    .into_iter()
                    .flatten()
                {
                    qualify(&mut row["id"], prefix);
                    if let Some(p) = row.get_mut("portrait") {
                        qualify(p, prefix);
                    }
                }
            }
        }
        _ => {}
    }
}

fn local(m: &Value) -> Result<Value> {
    let mut m = m.clone();
    for k in ["id", "library", "version", "key"] {
        if let Some(id) = m[k].as_str().and_then(|s| s.strip_prefix("b:")) {
            m[k] = json!(id);
        }
    }
    for id in m
        .get_mut("queue")
        .and_then(Value::as_array_mut)
        .into_iter()
        .flatten()
    {
        *id = json!(
            id.as_str()
                .and_then(|s| s.strip_prefix("b:"))
                .context("Choose a queue on the same server")?
        );
    }
    Ok(m)
}

impl Sources {
    pub fn open(
        link: Option<&Link>,
        extra: &[Server],
        video: Video,
        data: &Path,
        cache: &Path,
    ) -> Result<Self> {
        let mut sources = Self::default();
        if let Some(link) = link {
            sources.rules = link.rules.clone();
            sources.other = Some(Viewer::new(
                link.server.clone(),
                video,
                data.to_owned(),
                cache.to_owned(),
            )?);
        }
        sources.selected = selected::Plex::open(extra, video, data, cache)?;
        Ok(sources)
    }

    pub fn extras(&self) -> impl Iterator<Item = &Viewer> {
        self.selected.lanes.iter().map(|slot| &slot.viewer)
    }

    pub fn describe_extras(&self) -> impl Iterator<Item = (&Viewer, &str)> {
        self.selected
            .lanes
            .iter()
            .map(|lane| (&lane.viewer, lane.prefix.as_str()))
    }

    pub fn additional(&self) -> impl Iterator<Item = &Viewer> {
        self.other.iter().chain(self.extras())
    }

    pub fn additional_mut(&mut self) -> impl Iterator<Item = &mut Viewer> {
        self.other
            .iter_mut()
            .chain(self.selected.lanes.iter_mut().map(|slot| &mut slot.viewer))
    }

    pub fn server(&self) -> Result<&Server> {
        Ok(&self
            .other
            .as_ref()
            .context("Connect another server")?
            .server)
    }

    pub(super) fn home_views(&self, primary: &Viewer, views: &[super::home_shelves::SavedView]) -> std::collections::HashMap<String, Vec<(String, shelfskip_core::PinnedLibraryView)>> {
        let primary_scope = primary.server.scope();
        let secondary_scope = self.other.as_ref().map(|other| other.server.scope());
        let mut by_source = std::collections::HashMap::<_, Vec<_>>::new();
        for view in views {
            let id = view.query.row_id(&view.scope);
            by_source.entry(view.scope.clone()).or_default().push((id.clone(), view.query.clone()));
            if view.scope == primary_scope && !view.query.filters.has_choice() {
                if let Some(secondary) = &secondary_scope
                    && let Some(pair) = self.rules.iter().find(|pair| pair.primary == view.query.library)
                {
                    let mut query = view.query.clone();
                    query.library.clone_from(&pair.secondary);
                    by_source.entry(secondary.clone()).or_default().push((id, query));
                }
            }
        }
        by_source
    }

    pub fn refused(&mut self, reason: anyhow::Error) -> Value {
        self.results = Default::default();
        self.reading_both = false;
        self.origin = None;
        self.copies.clear();
        self.ordered.revoke();
        self.resume = None;
        self.watchlist_read.clear();
        self.selected.revoke();
        super::error("page", &self.requested["request"], reason)
    }

    pub fn active<'a>(&'a mut self, primary: &'a mut Viewer) -> &'a mut Viewer {
        if let Some(i) = self.selected.playing {
            #[cfg(unix)]
            {
                primary.player.session.drain_renderer();
                if let Some(v) = &mut self.other {
                    v.player.session.drain_renderer();
                }
                for (slot, lane) in self.selected.lanes.iter_mut().enumerate() {
                    if slot != i {
                        lane.viewer.player.session.drain_renderer();
                    }
                }
            }
            return &mut self.selected.lanes[i].viewer;
        }
        let Some(second) = self.other.as_mut() else {
            return primary;
        };
        let (active, _idle) = if self.playing_other {
            (second, primary)
        } else {
            (primary, second)
        };
        #[cfg(unix)]
        _idle.player.session.drain_renderer();
        active
    }

    fn watchlist(&self, primary: &Viewer) -> Vec<Value> {
        let mut out = Vec::new();
        for (viewer, prefix) in std::iter::once((primary, ""))
            .chain(self.other.iter().map(|viewer| (viewer, "b:")))
            .chain(
                self.selected
                    .lanes
                    .iter()
                    .map(|lane| (&lane.viewer, lane.prefix.as_str())),
            )
        {
            if !viewer.denied && !viewer.denial_marker.try_exists().unwrap_or(true) {
                let mut seen = HashSet::new();
                for item in viewer.watchlist.iter().chain(
                    viewer
                        .plex_watchlist
                        .iter()
                        .filter_map(|id| viewer.items.get(id)),
                ) {
                    if seen.insert(&item.id) {
                        let mut item = json!(item);
                        qualify_item(&mut item, prefix);
                        out.push(item);
                    }
                }
            }
        }
        out
    }

    fn item<'a>(&'a self, primary: &'a Viewer, id: &Value) -> Option<&'a Item> {
        let id = id.as_str()?;
        if let Some(id) = id.strip_prefix("b:") {
            self.other.as_ref()?.items.get(id)
        } else {
            primary.items.get(id)
        }
    }

    fn rule<'a>(&'a self, primary: &Viewer, a: &Item, b: &Item) -> Option<&'a Pair> {
        if a.kind != b.kind {
            return None;
        }
        let (left, right) = if matches!(a.kind, Kind::Episode | Kind::Season) {
            if a.number.is_none()
                || a.number != b.number
                || (a.kind == Kind::Episode
                    && (a.season.is_none()
                        || a.season != b.season
                        || a.episode_end.or(a.number) != b.episode_end.or(b.number)))
            {
                return None;
            }
            (
                primary.items.get(a.series.as_ref()?)?,
                self.other.as_ref()?.items.get(b.series.as_ref()?)?,
            )
        } else {
            (a, b)
        };
        if !same_work(left, right) {
            return None;
        }
        self.rules.iter().find(|p| {
            left.library.as_ref() == Some(&p.primary)
                && right.library.as_ref() == Some(&p.secondary)
        })
    }

    fn twin(&self, primary: &Viewer, id: &Value) -> Option<(String, String)> {
        let item = self.item(primary, id)?;
        let second = self.other.as_ref()?;
        if primary.denied || second.denied {
            return None;
        }
        if let Some(pair) = self.ordered.twin(id.as_str()?) {
            return Some(pair);
        }
        let from_b = other(id);
        let candidates = if from_b {
            &primary.items
        } else {
            &second.items
        };
        let mut matches = candidates.values().filter(|v| {
            let (a, b) = if from_b { (*v, item) } else { (item, *v) };
            if a.kind != Kind::Movie {
                return self.rule(primary, a, b).is_some();
            }
            // Jellyfin Resume and Search omit the library. Fetch a unique
            // candidate's ancestors with its details. Only combined() may
            // publish the copy, after it confirms the actual library pair.
            same_work(a, b)
                && same_cut(a, b)
                && self.rules.iter().any(|p| {
                    a.library.as_ref().is_none_or(|id| id == &p.primary)
                        && b.library.as_ref().is_none_or(|id| id == &p.secondary)
                })
        });
        let candidate = matches.next()?;
        if matches.next().is_some() {
            return None;
        }
        let (a, b) = if from_b {
            (candidate, item)
        } else {
            (item, candidate)
        };
        Some((a.id.clone(), b.id.clone()))
    }

    /// An implicit movie Resume chooses the most recently viewed cut before
    /// choosing its server. A Details page pins its cut, not its default copy.
    fn resume_movie(&mut self, primary: &Viewer, m: &Value) -> bool {
        let Some(second) = self.other.as_ref() else {
            return false;
        };
        let Some(item) = self.item(primary, &m["id"]) else {
            return false;
        };
        if item.kind != Kind::Movie
            || item.resume == 0
            || item.work_ids.is_empty()
            || self.rules.is_empty()
            || primary.denied
            || second.denied
            || [primary, second]
                .iter()
                .any(|v| v.player.syncing || v.player.session.party().is_some())
        {
            return false;
        }
        let anchor = other(&m["id"]);
        if let Some(library) = &item.library
            && !self.rules.iter().any(|rule| {
                library
                    == if anchor {
                        &rule.secondary
                    } else {
                        &rule.primary
                    }
            })
        {
            return false;
        }
        let pinned = self.origin.as_deref() == m["id"].as_str();
        let candidates = |v: &Viewer| {
            v.items
                .values()
                .filter(|i| same_work(item, i))
                .cloned()
                .collect::<Vec<_>>()
        };
        let left = candidates(primary);
        let right = candidates(second);
        let item = item.clone();
        let rules = self.rules.clone();
        let providers = [primary.server.clone(), second.server.clone()];
        let cache = primary.images.cache.clone();
        let data = primary.data.clone();
        let (tx, rx) = mpsc::channel();
        self.resume = Some((m.clone(), rx));
        thread::spawn(move || {
            let read = |side: usize, mut items: Vec<Item>| {
                let server = &providers[side];
                // A copy without its own bookmark may be absent from Home.
                // Use title search only to discover candidates; still require IDs and a library pair.
                if side != usize::from(anchor)
                    && !items.iter().any(|candidate| same_cut(&item, candidate))
                {
                    let page = server.browse(&Query::new(Browse::Search(item.title.clone())))?;
                    for candidate in page.items {
                        if same_work(&item, &candidate)
                            && !items.iter().any(|i| i.id == candidate.id)
                        {
                            items.push(candidate);
                        }
                    }
                }
                let journal = Journal::new(&data);
                let mut copies = Vec::new();
                for candidate in items {
                    if pinned && !same_cut(&item, &candidate) {
                        continue;
                    }
                    match server.details(&candidate.id, candidate.library.as_deref()) {
                        Ok(mut details) => {
                            journal.apply(server, &mut details);
                            copies.push((side, details));
                        }
                        // Never retry a failed original through the cached picker.
                        Err(e)
                            if side == usize::from(anchor) && candidate.id == item.id
                                || matches!(
                                    e.downcast_ref::<RequestError>(),
                                    Some(RequestError::Http(403) | RequestError::ViewerChanged)
                                ) =>
                        {
                            return Err(e);
                        }
                        Err(_) => continue,
                    }
                }
                Ok(copies)
            };
            let results = thread::scope(|scope| {
                let left = scope.spawn(|| read(0, left));
                let right = read(1, right);
                [left.join().unwrap(), right]
            });
            let mut copies = Vec::new();
            let mut failure = None;
            // Report the other refusal first: a refused original ends the request.
            let [left, right] = results;
            let mut ordered = [(0, left), (1, right)];
            if !anchor {
                ordered.reverse();
            }
            for (side, result) in ordered {
                match result {
                    Ok(items) => copies.extend(items),
                    Err(error)
                        if matches!(
                            error.downcast_ref::<RequestError>(),
                            Some(RequestError::Http(403) | RequestError::ViewerChanged)
                        ) =>
                    {
                        if providers[side]
                            .invalidate_denied_catalog(&cache, &error)
                            .is_err()
                        {
                            eprintln!("Could not invalidate the catalogue cache");
                        }
                        let _ = tx.send(Resume::Refused(side, error));
                        if side == usize::from(anchor) {
                            return;
                        }
                    }
                    Err(error) if side == usize::from(anchor) => failure = Some(error),
                    Err(_) => {}
                }
            }
            if let Some(error) = failure {
                let _ = tx.send(Resume::Ready(Err(error)));
                return;
            }
            let resolve = || {
                let (side, current) = copies
                    .iter()
                    .find(|(side, d)| *side == usize::from(anchor) && d.item.id == item.id)?;
                let library = current.item.library.as_deref()?;
                let rule = rules.iter().find(|r| {
                    if anchor {
                        r.secondary == library
                    } else {
                        r.primary == library
                    }
                })?;
                let eligible = |side: usize, item: &Item| {
                    let library = if side == 0 {
                        &rule.primary
                    } else {
                        &rule.secondary
                    };
                    item.library.as_ref() == Some(library) && same_work(&current.item, item)
                };
                let newest = copies
                    .iter()
                    .filter(|(side, d)| {
                        eligible(*side, &d.item) && (!pinned || same_cut(&current.item, &d.item))
                    })
                    .max_by_key(|(s, d)| {
                        (
                            d.item.last_played,
                            d.item.resume > 0,
                            *s == *side && d.item.id == item.id,
                            &d.item.id,
                        )
                    })?;
                let score = |side: usize, v: &Version| {
                    let provider = match providers[side].provider() {
                        Provider::Plex => "Plex",
                        Provider::Jellyfin => "Jellyfin",
                    };
                    copy_rank(
                        v.duration > 0,
                        provider == rule.prefer,
                        v.height,
                        v.width,
                        v.hdr == Some(true),
                        v.bitrate_bps,
                    )
                };
                let (side, selected, version) = copies
                    .iter()
                    .filter(|(side, d)| {
                        eligible(*side, &d.item) && same_cut(&newest.1.item, &d.item)
                    })
                    .flat_map(|(side, d)| d.versions.iter().map(move |v| (*side, &d.item, v)))
                    .filter(|(_, _, v)| v.duration > 0)
                    .max_by_key(|(side, item, v)| {
                        (
                            score(*side, v),
                            *side == newest.0 && item.id == newest.1.item.id,
                            &item.id,
                            &v.id,
                        )
                    })?;
                let secondary = side == 1;
                let version = if secondary {
                    format!("b:{}", version.id)
                } else {
                    version.id.clone()
                };
                Some(
                    json!({"action":"play","id":qualified(selected,secondary),"version":version,"position":newest.1.item.resume}),
                )
            };
            let _ = tx.send(Resume::Ready(Ok(resolve())));
        });
        true
    }

    fn library_queue_source<'a>(&'a self, primary: &Viewer, m: &Value) -> Result<Option<&'a str>> {
        let Some(rule) = self.rules.iter().find(|rule| m["id"] == rule.primary) else {
            return Ok(None);
        };
        let Some(second) = &self.other else {
            return Ok(None);
        };
        if primary.query(m)?.filters.has_choice() || second.denied {
            return Ok(None);
        }
        ensure!(
            primary.denied,
            "Choose a filter from one server before playing a paired library"
        );
        Ok(Some(&rule.secondary))
    }

    pub(super) fn sidebar_labels(&self, primary: Option<&Viewer>, data: &mut Value) {
        // Only mark a combined row when both libraries are in this response.
        let paired: HashSet<_> = data["source_libraries"].as_array().into_iter().flatten()
            .filter_map(|row| row["id"].as_str()?.strip_prefix("b:").map(str::to_owned))
            .collect();
        for key in ["libraries", "source_libraries"] {
            for row in data.get_mut(key).and_then(Value::as_array_mut).into_iter().flatten() {
                let Some(id) = row["id"].as_str() else { continue };
                let Some((owner, _)) = self.resume_owner(primary, id) else { continue };
                if owner.denied { continue }
                let mut providers = vec![owner.server.provider()];
                if let Some(other) = self.other.as_ref().filter(|v| !v.denied)
                    && self.rules.iter().any(|r| r.primary == id && paired.contains(&r.secondary))
                {
                    providers.push(other.server.provider());
                }
                row["sidebar_providers"] = json!(providers);
                row["sidebar_server"] = json!(owner.server.name());
            }
        }
    }

    pub(super) fn decorate(&self, primary: &Viewer, e: &mut Value) {
        if e["event"] == "details" {
            let data = &mut e["data"];
            let id = data["item"]["id"].clone();
            let source = if other(&id) {
                self.other.as_ref()
            } else {
                Some(primary)
            };
            if let Some(viewer) =
                source.filter(|v| v.server.provider() == Provider::Plex && !v.denied)
            {
                let key = id.as_str().unwrap_or_default();
                data["plex_watchlisted"] = json!(
                    viewer
                        .plex_watchlist
                        .contains(key.strip_prefix("b:").unwrap_or(key))
                );
            }
            let id = &id;
            let Some(current) = self.item(primary, id).filter(|i| i.kind == Kind::Movie) else {
                return;
            };
            let mut cuts = vec![(current, other(id))];
            for (secondary, viewer) in [(false, Some(primary)), (true, self.other.as_ref())] {
                let Some(viewer) = viewer.filter(|v| !v.denied) else {
                    continue;
                };
                for candidate in viewer.items.values().filter(|i| i.kind == Kind::Movie) {
                    let matched = if secondary == other(id) {
                        current.library.is_some()
                            && current.library == candidate.library
                            && same_work(current, candidate)
                    } else if secondary {
                        self.rule(primary, current, candidate).is_some()
                    } else {
                        self.rule(primary, candidate, current).is_some()
                    };
                    if matched && !cuts.iter().any(|(cut, _)| same_cut(cut, candidate)) {
                        cuts.push((candidate, secondary));
                    }
                }
            }
            cuts.sort_by_key(|(i, _)| (i.duration, &i.id));
            data["cuts"]=Value::Array(cuts.into_iter().map(|(i,b)|json!({"id":qualified(i,b),"title":i.edition.as_deref().unwrap_or("Original"),"duration":i.duration,"resume":i.resume})).collect());
            return;
        }
        if !matches!(e["event"].as_str(), Some("home" | "page")) {
            return;
        }
        if e["event"] == "page"
            && self.requested["kind"] == "children"
            && e["request"] == self.requested["request"]
            && self
                .item(primary, &self.requested["id"])
                .is_some_and(|item| item.kind == Kind::Library)
        {
            e["data"]["library_playback"] =
                json!(self.library_queue_source(primary, &self.requested).is_ok());
        }
        if let Some(second) = &self.other
            && let Some(groups) = e["data"].get_mut("groups").and_then(Value::as_array_mut)
        {
            for group in groups {
                let source = if other(&group["id"]) { second } else { primary };
                if let Some(name) = group["title"].as_str() {
                    group["title"] = json!(format!("{name} · {:?}", source.server.provider()));
                }
            }
        }
        if self.requested["kind"] == "children"
            && self
                .item(primary, &self.requested["id"])
                .is_some_and(|i| i.kind == Kind::Playlist)
        {
            return;
        }
        for key in ["items", "resume", "recent", "next_up", "watchlist"] {
            let Some(rows) = e["data"].get_mut(key).and_then(Value::as_array_mut) else {
                continue;
            };
            let mut unique: Vec<Value> = Vec::with_capacity(rows.len());
            for row in rows.drain(..) {
                let id = &row["id"];
                let Some(item) = self.item(primary, id) else {
                    unique.push(row);
                    continue;
                };
                let found = unique.iter_mut().find(|existing| {
                    let Some(first) = self.item(primary, &existing["id"]) else {
                        return false;
                    };
                    if other(id) == other(&existing["id"]) {
                        item.alternate_cut(first)
                    } else if other(id) {
                        self.rule(primary, first, item).is_some()
                    } else {
                        self.rule(primary, item, first).is_some()
                    }
                });
                if let Some(prev) = found {
                    let rank = |i: &Value| {
                        (
                            i["resume"].as_u64().unwrap_or_default() > 0,
                            i["last_played"].as_i64(),
                        )
                    };
                    if rank(&row) > rank(prev) {
                        *prev = row;
                    }
                } else {
                    unique.push(row);
                }
            }
            if key == "items" && self.requested["order"] == "ReleaseDate" {
                // The two servers return separate newest-first pages. Keep ties stable
                // and leave absent dates after all known years, months and days.
                unique.sort_by(|a, b| b["release_date"].as_str().cmp(&a["release_date"].as_str()));
            } else if unique
                .iter()
                .all(|i| i["kind"] == "Episode" || i["kind"] == "Season")
                && (self.requested["kind"] == "episodes" || self.requested["kind"] == "children")
            {
                unique.sort_by_key(|i| (i["season"].as_u64(), i["number"].as_u64()));
            }
            *rows = unique;
        }
        if e["event"] == "home" {
            // The native Home shelves now read rows, not the legacy arrays.
            // Keep paired-copy ranking on the built-in shelves without
            // changing promoted or per-library shelves and their order.
            for key in ["resume", "next_up"] {
                let items = e["data"][key].clone();
                if let Some(row) = e["data"]["rows"]
                    .as_array_mut()
                    .and_then(|rows| rows.iter_mut().find(|row| row["id"] == key))
                {
                    row["items"] = items;
                }
            }
        }
    }

    fn dispatch_base(
        &mut self,
        primary: &mut Viewer,
        action: &str,
        m: &Value,
    ) -> Result<Option<Value>> {
        if action == "stop_page_retries" {
            self.ordered.leave();
            primary.catalog.stop_retries();
            if let Some(second) = &self.other {
                second.catalog.stop_retries();
            }
            return Ok(None);
        }
        if matches!(
            action,
            "play" | "play_extra" | "play_queue" | "offline" | "tune" | "stop" | "party"
        ) || action == "sync" && matches!(m["name"].as_str(), Some("join" | "create"))
        {
            primary.cancel_play_queue();
            if let Some(second) = self.other.as_mut() {
                second.cancel_play_queue();
            }
            self.resume = None;
        } else if action == "sync" {
            self.resume = None;
        }
        if action == "play"
            && m["version"].is_null()
            && m["find_subtitles"] != true
            && m["position"].is_null()
            && m["queue"].is_null()
            && m.get("receiver").is_none()
            && self.resume_movie(primary, m)
        {
            return Ok(None);
        }
        self.route(primary, action, m, false)
    }

    fn route(
        &mut self,
        primary: &mut Viewer,
        action: &str,
        m: &Value,
        resolved: bool,
    ) -> Result<Option<Value>> {
        let read = matches!(action, "home" | "page" | "details");
        if read {
            self.watchlist_read.clear();
            if action == "page"
                && let Some(event) = self.start_ordered(primary, m)?
            {
                return Ok(event);
            }
            self.ordered.leave();
            self.requested = m.clone();
        }
        if action == "page" && m["kind"] == "watchlist" {
            self.results = Default::default();
            self.reading_both = false;
            self.origin = None;
            self.copies.clear();
            let mut plex = Vec::new();
            let mut allowed = false;
            for viewer in std::iter::once(&mut *primary).chain(self.additional_mut()) {
                viewer.catalog.cancel();
                viewer.images.cancel_pending();
                if !viewer.denied && !viewer.denial_marker.try_exists().unwrap_or(true) {
                    allowed = true;
                    if viewer.server.provider() == Provider::Plex {
                        plex.push((
                            viewer.server.scope(),
                            viewer.server.clone(),
                            viewer.images.cache.clone(),
                            viewer.data.clone(),
                        ));
                    }
                }
            }
            ensure!(allowed, RequestError::Http(403));
            for (scope, server, cache, data) in plex {
                let (tx, result) = mpsc::channel();
                self.watchlist_read.push(WatchlistRead {
                    scope,
                    result,
                    request: m["request"].clone(),
                });
                thread::spawn(move || {
                    let result = server.plex_account_watchlist();
                    if let Err(error) = &result
                        && matches!(
                            error.downcast_ref(),
                            Some(RequestError::Http(403) | RequestError::ViewerChanged)
                        )
                    {
                        let _ = server.invalidate_denied_catalog(&cache, error);
                        let _ = shelfskip_core::Catalog::new(server.clone(), &cache, &data)
                            .record_denial();
                    }
                    let _ = tx.send(result);
                });
            }
            return Ok(Some(
                json!({"event":"page","request":m["request"],"cached":!self.watchlist_read.is_empty(),"data":{"items":self.watchlist(primary),"next":null}}),
            ));
        }
        if action == "details" || action == "home" || action == "page" && m["kind"] != "search" {
            self.origin = None;
            self.copies.clear();
        }
        let twin = if (action == "details"
            || matches!(m["kind"].as_str(), Some("children" | "episodes")))
            && self.other.is_some()
        {
            self.twin(primary, &m["id"])
        } else {
            None
        };
        // A paired title can play on a different worker from the one that
        // owns SyncPlay. Include requests still waiting for a join reply.
        let players = std::iter::once(&primary.player).chain(self.other.iter().map(|v| &v.player));
        if action == "sync" && matches!(m["name"].as_str(), Some("join" | "create")) {
            ensure!(
                !players.clone().any(|p| p.direct),
                "Stop casting before joining SyncPlay."
            );
        }
        if action == "play" && m.get("receiver").is_some() {
            ensure!(
                !players
                    .clone()
                    .any(|p| p.syncing || p.session.party().is_some()),
                "Leave the party before casting."
            );
            self.cast_origin = Some(m["id"].clone());
        }
        let mut routed;
        let m = if action == "play_queue" && m["kind"] == "children" {
            ensure!(
                self.item(primary, &m["id"])
                    .is_some_and(|item| item.kind == Kind::Library),
                "Open the library again before playing it"
            );
            ensure!(
                !players
                    .clone()
                    .any(|p| p.syncing || p.session.party().is_some()),
                "Leave the group before playing a library"
            );
            if let Some(id) = self.library_queue_source(primary, m)? {
                routed = m.clone();
                routed["id"] = json!(format!("b:{id}"));
                &routed
            } else {
                m
            }
        } else if !resolved
            && matches!(action, "play" | "play_queue" | "plan")
            && self.origin.as_deref() == m["id"].as_str()
            && !self.copies.is_empty()
        {
            let (version, id) = self
                .copies
                .iter()
                .find(|(v, _)| m["version"].is_null() || m["version"] == *v)
                .context("Choose an available copy")?;
            routed = m.clone();
            routed["version"] = json!(version);
            if m["id"] != *id {
                routed["id"] = json!(id);
                routed["queue"] = Value::Null;
                if m["position"] != 0 {
                    routed["position"] = Value::Null;
                }
            }
            &routed
        } else {
            m
        };
        let Some(second) = self.other.as_mut() else {
            return primary.dispatch(action, m);
        };
        if matches!(action, "play" | "play_queue" | "plan") && m["version"].is_string() {
            ensure!(
                other(&m["id"]) == other(&m["version"]),
                "Choose an available copy"
            );
        }
        let use_other = match action {
            "profile" | "set_profile" => other(&m["library"]),
            "offline" | "pause_download" | "remove_download" => other(&m["key"]),
            "download" | "cancel_plan" => self.plan_other,
            "hold" | "stop" | "control" | "party" | "leave_party" | "party_action" => {
                self.playing_other
            }
            "sync" => second.server.provider() == Provider::Jellyfin,
            _ => other(&m["id"]),
        };
        if read {
            self.results = Default::default();
            self.reading_both = false;
            if let Some((left, right)) = twin.filter(|_| !primary.denied && !second.denied) {
                let mut request = m.clone();
                request["library"] = Value::Null;
                request["id"] = json!(left);
                primary.dispatch(action, &request)?;
                request["id"] = json!(right);
                second.dispatch(action, &request)?;
                self.reading_both = true;
                return Ok(None);
            }
            let mut paired = None;
            if action == "home" || (action == "page" && m["id"].is_null()) {
                paired = Some(m.clone());
            } else if m["kind"] == "children"
                && let Some(p) = self.rules.iter().find(|r| m["id"] == r.primary)
                && !primary.query(m)?.filters.has_choice()
            {
                let mut other = m.clone();
                other["id"] = json!(p.secondary);
                paired = Some(other);
            }
            if let Some(request) = paired {
                // Home checks access again. Other paired reads must not send
                // the viewer back to Home for a refusal we've already handled.
                if action != "home" && primary.denied != second.denied {
                    let (active, idle, request) = if primary.denied {
                        (&mut *second, &mut *primary, &request)
                    } else {
                        (&mut *primary, &mut *second, m)
                    };
                    idle.catalog.cancel();
                    idle.images.cancel_pending();
                    return active.dispatch(action, request);
                }
                if action == "page"
                    && m["kind"] == "search"
                    && (!self.rules.is_empty() || !self.selected.lanes.is_empty())
                    && !primary.denied
                    && !second.denied
                {
                    primary.search_paired(m)?;
                    second.search_paired(&request)?;
                } else {
                    primary.dispatch(action, m)?;
                    second.dispatch(action, &request)?;
                }
                self.reading_both = true;
                return Ok(None);
            }
            let idle = if use_other {
                &mut *primary
            } else {
                &mut *second
            };
            idle.catalog.cancel();
            idle.images.cancel_pending();
        }
        if action == "downloads" {
            primary.dispatch(action, m)?;
            second.dispatch(action, m)?;
            return Ok(None);
        }
        if action == "plan" {
            self.plan_other = use_other;
            for v in [&mut *primary, &mut *second] {
                v.plan = None;
                v.jobs.remove("plan");
            }
        }
        if matches!(
            action,
            "play" | "play_extra" | "play_queue" | "offline" | "tune"
        ) && use_other != self.playing_other
        {
            let old = if self.playing_other {
                &mut *second
            } else {
                &mut *primary
            };
            ensure!(
                !old.player.in_group(),
                "Leave the party before switching servers."
            );
            old.dispatch("stop", &Value::Null)?;
            self.playing_other = use_other;
        }
        let result = if use_other {
            second.dispatch(action, &local(m)?)?
        } else {
            primary.dispatch(action, m)?
        };
        Ok(result.map(|mut e| {
            if use_other {
                tag_event(&mut e);
            }
            if action == "watchlist" {
                e["watchlist"] = json!(self.watchlist(primary));
            }
            e
        }))
    }

    fn combined(&self, primary: &Viewer) -> Option<Value> {
        let [left, right] = &self.results;
        let (Some(a), Some(b)) = (left, right) else {
            let mut partial = left.as_ref().or(right.as_ref())?.clone();
            if partial["event"] == "error" {
                return denied(&partial).then_some(partial);
            }
            if partial["event"] == "details"
                && partial["data"]["item"]["id"] != self.requested["id"]
            {
                return None;
            }
            partial["cached"] = json!(true);
            return Some(partial);
        };
        // A speculative twin must not replace the requested title if its
        // library membership could not be verified.
        if self.requested["action"] == "details" {
            let requested = if other(&self.requested["id"]) { b } else { a };
            if requested["event"] == "error" {
                return Some(requested.clone());
            }
        }
        if a["event"] == "error" {
            if b["event"] == "error" && denied(a) {
                return Some(a.clone());
            }
            return Some(b.clone());
        }
        if b["event"] == "error" {
            return Some(a.clone());
        }
        if a["event"] == "details" {
            let (selected, additional) = if other(&self.requested["id"]) {
                (b, a)
            } else {
                (a, b)
            };
            let mut out = selected.clone();
            let left = self.item(primary, &a["data"]["item"]["id"])?;
            let right = self.item(primary, &b["data"]["item"]["id"])?;
            if let Some(rule) = self.rule(primary, left, right)
                && same_cut(left, right)
            {
                if let Some(extras) = additional["data"].get("extras") {
                    out["data"]["extras"] = extras.clone();
                }
                let versions = out["data"]["versions"].as_array_mut()?;
                versions.extend_from_slice(additional["data"]["versions"].as_array()?);
                versions.sort_by_key(|v| {
                    std::cmp::Reverse(copy_rank(
                        v["playable"] == true,
                        v["provider"] == rule.prefer,
                        v["height"].as_u64(),
                        v["width"].as_u64(),
                        v["hdr"] == true,
                        v["bitrate_bps"].as_u64(),
                    ))
                });
            }
            // The other server's preview may not know its library yet.
            out["cached"] = json!(a["cached"] == true || b["cached"] == true);
            return Some(out);
        }
        let mut out = a.clone();
        out["cached"] = json!(a["cached"] == true || b["cached"] == true);
        let data = &mut out["data"];
        if other(&self.requested["id"]) {
            for key in ["ratings", "extras"] {
                if let Some(value) = b["data"].get(key) {
                    data[key] = value.clone();
                } else if let Some(data) = data.as_object_mut() {
                    data.remove(key);
                }
            }
        }
        let library_key = if self.selected.lanes.is_empty() || a["event"] == "home" {
            "libraries"
        } else if self.requested["kind"] == "libraries" {
            "items"
        } else {
            "search_libraries"
        };
        if let (Some(left), Some(right)) = (
            data[library_key].as_array(),
            b["data"][library_key].as_array(),
        ) {
            // Browsing collapses a pair into one row; settings still need the
            // two underlying libraries, as does the multi-server merge.
            data["source_libraries"] = Value::Array(
                left.iter()
                    .chain(right)
                    .filter(|row| row["kind"] == "Library")
                    .cloned()
                    .collect(),
            );
        }
        for key in [
            "libraries",
            "search_libraries",
            "items",
            "resume",
            "next_up",
            "recent",
            "watchlist",
        ] {
            if let Some(rows) = data.get_mut(key).and_then(Value::as_array_mut)
                && let Some(more) = b["data"][key].as_array()
            {
                for i in more {
                    if i["kind"] == "Library"
                        && self.rules.iter().any(|p| {
                            i["id"] == format!("b:{}", p.secondary)
                                && rows.iter().any(|row| {
                                    row["id"] == p.primary
                                        && (self.selected.lanes.is_empty()
                                            || row["series"].is_null() == i["series"].is_null())
                                })
                        })
                    {
                        continue;
                    }
                    rows.push(i.clone());
                }
                if key == "resume" {
                    rows.sort_by_key(|i| std::cmp::Reverse(i["last_played"].as_i64()));
                }
            }
        }
        if let Some(more) = b["data"]["groups"].as_array() {
            let mut groups = data["groups"].as_array().cloned().unwrap_or_default();
            groups.extend(more.iter().cloned());
            data["groups"] = json!(groups);
        }
        if data["next"].is_null() && !b["data"]["next"].is_null() {
            data["next"] = b["data"]["next"].clone();
        }
        if let (Some(shelves), Some(secondary)) =
            (data["rows"].as_array_mut(), b["data"]["rows"].as_array())
        {
            for shelf in secondary {
                if let Some(existing) = shelves.iter_mut().find(|row| row["id"] == shelf["id"]) {
                    if let (Some(items), Some(more)) =
                        (existing["items"].as_array_mut(), shelf["items"].as_array())
                    {
                        if let Some((_, view)) = primary.home_views.iter().find(|(id, _)| shelf["id"] == *id) {
                            let duplicate = |left: &Value, right: &Value| {
                                self.item(primary, &left["id"]).zip(self.item(primary, &right["id"]))
                                    .is_some_and(|(left, right)| self.rule(primary, left, right).is_some())
                            };
                            let second = more.iter().filter(|right| !items.iter().any(|left| duplicate(left, right))).cloned().collect::<Vec<_>>();
                            items.extend(second);
                            let oldest = view.direction == shelfskip_core::Direction::Ascending;
                            fn key<T: Ord>(a: Option<T>, b: Option<T>, oldest: bool) -> std::cmp::Ordering {
                                match (a, b) {
                                    (Some(a), Some(b)) if oldest => a.cmp(&b),
                                    (Some(a), Some(b)) => b.cmp(&a),
                                    (a, b) => b.is_some().cmp(&a.is_some()),
                                }
                            }
                            use shelfskip_core::Order;
                            items.sort_by(|a, b| match view.order {
                                Order::Newest => key(a["added_at"].as_i64(), b["added_at"].as_i64(), oldest),
                                Order::ReleaseDate => key(a["release_date"].as_str(), b["release_date"].as_str(), oldest),
                                Order::Year => key(a["year"].as_u64(), b["year"].as_u64(), oldest),
                                Order::LastWatched => key(a["last_played"].as_i64(), b["last_played"].as_i64(), oldest),
                                Order::Title | Order::Reverse => key(a["title"].as_str().map(str::to_lowercase), b["title"].as_str().map(str::to_lowercase), oldest),
                                Order::Rating => std::cmp::Ordering::Equal,
                            });
                        } else {
                            items.extend(more.iter().cloned());
                        }
                        if shelf["id"] == "resume" {
                            items.sort_by_key(|item| {
                                std::cmp::Reverse(item["last_played"].as_i64())
                            });
                        }
                    }
                    existing["failed"] =
                        json!(existing["failed"] == true || shelf["failed"] == true);
                } else {
                    shelves.push(shelf.clone());
                }
            }
        }
        Some(out)
    }

    fn poll_base(&mut self, primary: &mut Viewer, events: &mut VecDeque<Value>) -> Option<Value> {
        if let Some((index, result)) = self
            .watchlist_read
            .iter()
            .enumerate()
            .find_map(|(index, read)| read.result.try_recv().ok().map(|result| (index, result)))
        {
            let read = self.watchlist_read.remove(index);
            let request = read.request;
            let viewer = std::iter::once(&mut *primary)
                .chain(self.additional_mut())
                .find(|viewer| viewer.server.scope() == read.scope)?;
            if let Err(error) = &result
                && matches!(
                    error.downcast_ref(),
                    Some(RequestError::Http(403) | RequestError::ViewerChanged)
                )
            {
                viewer.deny();
                let mut event = super::error("page", &request, result.unwrap_err());
                event["revocation"] = json!(true);
                event["_watchlist_scope"] = json!(read.scope);
                return Some(event);
            }
            if !viewer.denied && !viewer.denial_marker.try_exists().unwrap_or(true) {
                match result {
                    Ok(account) => {
                        viewer.plex_watchlist =
                            account.iter().map(|item| item.id.clone()).collect();
                        for item in account {
                            viewer.items.insert(item.id.clone(), item);
                        }
                    }
                    Err(_) => {
                        viewer.plex_watchlist.clear();
                        events.push_back(super::error(
                            "plex_watchlist",
                            &Value::Null,
                            anyhow::anyhow!("Could not refresh Plex Watchlist"),
                        ));
                    }
                }
            }
            return Some(
                json!({"event":"page","request":request,"cached":!self.watchlist_read.is_empty(),"data":{"items":self.watchlist(primary),"next":null}}),
            );
        }
        if let Some((original, rx)) = &self.resume {
            let ready = match rx.try_recv() {
                Ok(Resume::Refused(side, error)) => {
                    let viewer = if side == 0 {
                        primary
                    } else {
                        self.other.as_mut()?
                    };
                    viewer.deny();
                    let requested = other(&original["id"]) == (side == 1);
                    self.results[side] = None;
                    self.copies
                        .retain(|(_, id)| id.starts_with("b:") != (side == 1));
                    let event = super::error(
                        if requested { "play" } else { "page" },
                        &original["request"],
                        error,
                    );
                    if requested {
                        self.resume = None;
                    }
                    return Some(event);
                }
                Ok(Resume::Ready(resolved)) => Some(resolved),
                Err(mpsc::TryRecvError::Disconnected) => {
                    Some(Err(anyhow::anyhow!("Could not check copies")))
                }
                Err(mpsc::TryRecvError::Empty) => None,
            };
            if let Some(resolved) = ready {
                let (original, _) = self.resume.take()?;
                if primary.denied && !other(&original["id"])
                    || other(&original["id"]) && self.other.as_ref()?.denied
                {
                    return None;
                }
                let resolved = match resolved {
                    Ok(value) => value,
                    Err(error) => return Some(super::error("play", &original["request"], error)),
                };
                // A fresh lookup can disqualify a previously listed copy.
                // If no pair was confirmed, use only the original row.
                let m = resolved.as_ref().unwrap_or(&original);
                match self.route(primary, "play", m, true) {
                    Ok(Some(e)) => return Some(e),
                    Ok(None) => {}
                    Err(error) => return Some(super::error("play", &original["request"], error)),
                }
            }
        }
        if self.other.is_none() {
            let mut e = primary.poll()?;
            if self.ordered.accept(&e) {
                if denied(&e) {
                    e["request"] = self.requested["request"].clone();
                    if !self.ordered.active_plex_contains(&primary.server.scope()) {
                        self.ordered.revoke();
                    }
                    return Some(e);
                }
                self.ordered.receive(&primary.server.scope(), e);
                return None;
            }
            if e["plex_watchlist"] == true {
                self.watchlist_read.clear();
            }
            self.decorate(primary, &mut e);
            return Some(e);
        }
        for is_other in [self.playing_other, !self.playing_other] {
            let viewer = if is_other {
                self.other.as_mut()?
            } else {
                &mut *primary
            };
            let already_denied = viewer.denied;
            let Some(mut e) = viewer.poll() else {
                continue;
            };
            if is_other
                && !self.selected.lanes.is_empty()
                && (e["revocation"] == true
                    || !self.reading_both && (e["event"] == "details" || e["action"] == "details"))
            {
                e["_paired_side"] = json!(true);
            }
            if e["plex_watchlist"] == true {
                self.watchlist_read.clear();
            }
            if e["revocation"] == true && e["request"].is_null() {
                self.results[usize::from(is_other)] = None;
                self.origin = None;
                self.copies.clear();
                if self.ordered.active_plex_contains(&viewer.server.scope()) {
                    return Some(e);
                }
                self.ordered.revoke();
                if !self.reading_both {
                    return Some(e);
                }
                // A persisted refusal cancels this viewer's active read too.
                // Settle its paired slot just like a correlated refusal, or
                // the healthy half remains a display-only partial forever.
                e["action"] = self.requested["action"].clone();
                e["request"] = self.requested["request"].clone();
            }
            if self.ordered.accept(&e) {
                if denied(&e) {
                    e["request"] = self.requested["request"].clone();
                    if !self.ordered.active_plex_contains(&viewer.server.scope()) {
                        self.ordered.revoke();
                    }
                    return Some(e);
                }
                self.ordered.receive(&viewer.server.scope(), e);
                continue;
            }
            if is_other {
                tag_event(&mut e);
            }
            if denied(&e) && e["action"] != "library_choices" {
                self.ordered.revoke();
            }
            let name = e["event"].as_str().unwrap_or("");
            if is_other != self.playing_other
                && matches!(
                    name,
                    "closed"
                        | "opening"
                        | "ready"
                        | "next"
                        | "tracks"
                        | "subtitle_search"
                        | "status"
                        | "party"
                        | "cast_failed"
                )
            {
                continue;
            }
            if name == "cast_failed"
                && let Some(id) = self.cast_origin.take()
            {
                e["id"] = id;
                return Some(e);
            }
            let mut refusal = None;
            if name == "downloads" {
                e["_download_scope"] = json!(viewer.server.scope());
            } else if self.reading_both
                && (matches!(name, "page" | "home" | "details")
                    || name == "error"
                        && matches!(e["action"].as_str(), Some("page" | "home" | "details")))
            {
                let slot = &mut self.results[usize::from(is_other)];
                // Offline retains a cached half. A refusal must instead remove
                // that half, even if the other server is still loading.
                if name == "error"
                    && !denied(&e)
                    && slot.as_ref().is_some_and(|r| r["cached"] == true)
                {
                    return Some(e);
                }
                let refused = name == "error" && denied(&e);
                let known_search_refusal = refused
                    && already_denied
                    && self.requested["kind"] == "search"
                    && self.requested["groups"] == true;
                if refused && !known_search_refusal {
                    refusal = Some(e.clone());
                }
                *slot = Some(e);
                e = self.combined(primary)?;
                // A known refusal should not close an open search while the
                // other source is still answering. A fresh refusal still
                // invalidates pages and previews using the usual path.
                if known_search_refusal
                    && e["event"] == "error"
                    && self.results.iter().any(Option::is_none)
                {
                    continue;
                }
                if e["event"] == "details" {
                    self.copies =
                        e["data"]["versions"]
                            .as_array()?
                            .iter()
                            .filter(|v| v["playable"] == true)
                            .filter_map(|v| {
                                let source = &self.results[usize::from(other(&v["id"]))]
                                    .as_ref()?["data"]["item"]["id"];
                                Some((v["id"].as_str()?.to_owned(), source.as_str()?.to_owned()))
                            })
                            .collect();
                }
            }
            if e["event"] == "details" {
                self.origin = e["data"]["item"]["id"].as_str().map(str::to_owned);
            }
            self.decorate(primary, &mut e);
            if e["event"] == "page" {
                let mut next = [None, None];
                if self.reading_both {
                    for (next, result) in next.iter_mut().zip(&self.results) {
                        *next = result.as_ref().and_then(|r| r["data"]["next"].as_u64());
                    }
                } else {
                    next[usize::from(is_other)] = e["data"]["next"].as_u64();
                }
                if !self.selected.lanes.is_empty() {
                    e["_side_next"] = json!(next);
                }
            }
            // Invalidate previous pages, search suggestions and previews even
            // when the other server already has a valid replacement page.
            if let Some(error) = refusal
                && e != error
            {
                events.push_back(e);
                return Some(error);
            }
            return Some(e);
        }
        None
    }
}
