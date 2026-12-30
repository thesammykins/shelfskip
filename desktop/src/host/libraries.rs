//! Each side keeps its own credentials, catalogue, progress journal and files.
//! Only identifiers cross this boundary. No server accepts ':' in an item id.
use super::{Device, Item, Login, Server, Video, Viewer};
use anyhow::{Context, Result, ensure};
use keyring::{Entry, Error};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use shelfskip_core::{Browse, Catalog, Kind, Query, profiles::Provider};
use std::{
    collections::{HashSet, VecDeque},
    path::Path,
};

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Pair {
    primary: String,
    secondary: String,
    prefer: String,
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
    let q = Query::new(Browse::Libraries);
    let left = match primary.browse(&q) {
        Ok(page) => page.items,
        Err(error) => return Login::recovery_error(&primary, cache, error),
    };
    let right = match second.browse(&q) {
        Ok(page) => page.items,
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
            ensure!(
                left.iter().any(|i| i.id == p.primary) && right.iter().any(|i| i.id == p.secondary),
                "Refresh available libraries"
            );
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

#[derive(Default)]
pub(super) struct Sources {
    pub other: Option<Viewer>,
    pub rules: Vec<Pair>,
    playing_other: bool,
    plan_other: bool,
    reading_both: bool,
    requested: Value,
    // Published version -> actual title on that server. Never use one server's
    // rating key, queue or resume timestamp with the other server's version.
    // Palette searches replace `requested` while the detail view stays open.
    origin: Option<String>,
    copies: Vec<(String, String)>,
    results: [Option<Value>; 2],
    downloads: [Value; 2],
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

fn qualified(item: &Item, secondary: bool) -> String {
    if secondary {
        format!("b:{}", item.id)
    } else {
        item.id.clone()
    }
}

fn tag(id: &mut Value) {
    if let Some(raw) = id.as_str() {
        *id = json!(format!("b:{raw}"));
    }
}

fn tag_item(item: &mut Value) {
    for k in ["id", "poster", "library", "series"] {
        if let Some(id) = item.get_mut(k) {
            tag(id);
        }
    }
}

fn tag_event(e: &mut Value) {
    match e["event"].as_str().unwrap_or_default() {
        "changed" | "saved" | "pending" | "queue" | "opening" | "art" => tag(&mut e["id"]),
        "profile" => tag(&mut e["library"]),
        "ready" => tag_item(&mut e["item"]),
        "home" | "page" => {
            for key in [
                "libraries",
                "watchlist",
                "recent",
                "next_up",
                "resume",
                "items",
            ] {
                if let Some(items) = e["data"].get_mut(key).and_then(Value::as_array_mut) {
                    items.iter_mut().for_each(tag_item);
                }
            }
        }
        "downloads" => {
            for row in e["items"].as_array_mut().into_iter().flatten() {
                tag(&mut row["key"]);
                tag_item(&mut row["item"]);
            }
        }
        "details" => {
            let d = &mut e["data"];
            tag_item(&mut d["item"]);
            for k in ["versions", "cuts", "cast"] {
                for row in d
                    .get_mut(k)
                    .and_then(Value::as_array_mut)
                    .into_iter()
                    .flatten()
                {
                    tag(&mut row["id"]);
                    if let Some(p) = row.get_mut("portrait") {
                        tag(p);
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
    pub fn open(link: Option<&Link>, video: Video, data: &Path, cache: &Path) -> Result<Self> {
        let Some(link) = link else {
            return Ok(Self::default());
        };
        Ok(Self {
            rules: link.rules.clone(),
            other: Some(Viewer::new(
                link.server.clone(),
                video,
                data.to_owned(),
                cache.to_owned(),
            )?),
            ..Self::default()
        })
    }

    pub fn server(&self) -> Result<&Server> {
        Ok(&self
            .other
            .as_ref()
            .context("Connect another server")?
            .server)
    }

    pub fn refused(&mut self, reason: anyhow::Error) -> Value {
        self.results = Default::default();
        self.reading_both = false;
        self.origin = None;
        self.copies.clear();
        super::error("page", &self.requested["request"], reason)
    }

    pub fn active<'a>(&'a mut self, primary: &'a mut Viewer) -> &'a mut Viewer {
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
        if !primary.denied {
            out.extend(primary.watchlist.iter().map(|i| json!(i)));
        }
        if let Some(second) = &self.other
            && !second.denied
        {
            for i in &second.watchlist {
                let mut item = json!(i);
                tag_item(&mut item);
                out.push(item);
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
        let from_b = other(id);
        let candidates = if from_b {
            &primary.items
        } else {
            &second.items
        };
        let mut matches = candidates.values().filter(|v| {
            let (a, b) = if from_b { (*v, item) } else { (item, *v) };
            self.rule(primary, a, b).is_some() && (a.kind != Kind::Movie || same_cut(a, b))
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

    fn decorate(&self, primary: &Viewer, e: &mut Value) {
        if e["event"] == "details" {
            let data = &mut e["data"];
            let id = &data["item"]["id"];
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
                        item.kind == Kind::Movie
                            && item.library.is_some()
                            && item.library == first.library
                            && same_work(first, item)
                            && !same_cut(first, item)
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
    }

    pub fn dispatch(
        &mut self,
        primary: &mut Viewer,
        action: &str,
        m: &Value,
    ) -> Result<Option<Value>> {
        let read = matches!(action, "home" | "page" | "details");
        if read {
            self.requested = m.clone();
        }
        if action == "details" {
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
        let mut routed;
        let m = if matches!(action, "play" | "play_queue" | "plan")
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
        let use_other = match action {
            "profile" | "set_profile" => other(&m["library"]),
            "offline" | "pause_download" | "remove_download" => other(&m["key"]),
            "download" | "cancel_plan" => self.plan_other,
            "hold" | "stop" | "control" | "party" | "receivers" | "leave_party"
            | "party_action" => self.playing_other,
            "sync" => second.server.provider() == Provider::Jellyfin,
            _ => other(&m["id"]),
        };
        if read {
            self.results = Default::default();
            self.reading_both = false;
            if m["kind"] == "watchlist" {
                if primary.denied && second.denied {
                    return Err(shelfskip_core::RequestError::Http(403).into());
                }
                for viewer in [&mut *primary, &mut *second] {
                    viewer.catalog =
                        Catalog::new(viewer.server.clone(), &viewer.images.cache, &viewer.data);
                    viewer.images.cancel_pending();
                }
                return Ok(Some(
                    json!({"event":"page","request":m["request"],"cached":false,"data":{"items":self.watchlist(primary),"next":null}}),
                ));
            }
            if let Some((left, right)) = twin {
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
            {
                let mut other = m.clone();
                other["id"] = json!(p.secondary);
                paired = Some(other);
            }
            if let Some(request) = paired {
                primary.dispatch(action, m)?;
                second.dispatch(action, &request)?;
                self.reading_both = true;
                return Ok(None);
            }
            let idle = if use_other {
                &mut *primary
            } else {
                &mut *second
            };
            idle.catalog = Catalog::new(idle.server.clone(), &idle.images.cache, &idle.data);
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
        if matches!(action, "play" | "play_queue" | "offline" | "tune")
            && use_other != self.playing_other
        {
            let old = if self.playing_other {
                &mut *second
            } else {
                &mut *primary
            };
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
                let versions = out["data"]["versions"].as_array_mut()?;
                versions.extend_from_slice(additional["data"]["versions"].as_array()?);
                versions.sort_by_key(|v| {
                    std::cmp::Reverse((
                        v["playable"] == true,
                        v["provider"] == rule.prefer,
                        v["height"].as_u64(),
                        v["width"].as_u64(),
                        v["hdr"] == true,
                        v["bitrate_bps"].as_u64(),
                    ))
                });
                out["cached"] = json!(a["cached"] == true || b["cached"] == true);
            }
            return Some(out);
        }
        let mut out = a.clone();
        out["cached"] = json!(a["cached"] == true || b["cached"] == true);
        let data = &mut out["data"];
        if let (Some(left), Some(right)) = (
            data["libraries"].as_array(),
            b["data"]["libraries"].as_array(),
        ) {
            // Browsing collapses a pair into one row; settings still need the
            // two underlying libraries so each can have its own defaults.
            data["source_libraries"] = Value::Array(left.iter().chain(right).cloned().collect());
        }
        for key in [
            "libraries",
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
                                && rows.iter().any(|i| i["id"] == p.primary)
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
        if data["next"].is_null() && !b["data"]["next"].is_null() {
            data["next"] = b["data"]["next"].clone();
        }
        Some(out)
    }

    pub fn poll(&mut self, primary: &mut Viewer, events: &mut VecDeque<Value>) -> Option<Value> {
        if self.other.is_none() {
            let mut e = primary.poll()?;
            self.decorate(primary, &mut e);
            return Some(e);
        }
        for is_other in [self.playing_other, !self.playing_other] {
            let viewer = if is_other {
                self.other.as_mut()?
            } else {
                &mut *primary
            };
            let Some(mut e) = viewer.poll() else {
                continue;
            };
            if is_other {
                tag_event(&mut e);
            }
            let name = e["event"].as_str().unwrap_or("");
            if is_other != self.playing_other
                && matches!(
                    name,
                    "closed" | "opening" | "ready" | "tracks" | "status" | "party"
                )
            {
                continue;
            }
            if name == "receivers" {
                // Discovery can start on Details before a copy is chosen.
                // A receiver belongs to the LAN, not the media server.
                let found = viewer.player.receivers.clone();
                if is_other {
                    primary.player.receivers = found;
                } else {
                    self.other.as_mut()?.player.receivers = found;
                }
            }
            let mut refusal = None;
            if name == "downloads" {
                self.downloads[usize::from(is_other)] = e["items"].take();
                let items: Vec<_> = self
                    .downloads
                    .iter()
                    .filter_map(Value::as_array)
                    .flatten()
                    .collect();
                e["items"] = json!(items);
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
                if name == "error" && denied(&e) {
                    refusal = Some(e.clone());
                }
                *slot = Some(e);
                e = self.combined(primary)?;
                if e["event"] == "details" {
                    self.origin = Some(e["data"]["item"]["id"].as_str()?.to_owned());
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
            self.decorate(primary, &mut e);
            // Invalidate previous pages, search suggestions and previews even
            // when the other server already has a valid replacement page.
            if let Some(error) = refusal
                && e["event"] != "error"
            {
                events.push_back(e);
                return Some(error);
            }
            return Some(e);
        }
        None
    }
}
