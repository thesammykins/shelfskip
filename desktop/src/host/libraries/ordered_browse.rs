//! Adapter from the existing pair routes and JSON bridge to the ordered merge.
use super::{
    Sources, Viewer,
    ordered::{DateOrder, Merge, Row, Source},
    qualified, qualify_item, same_cut, same_work,
};
use anyhow::Result;
use serde_json::{Value, json};
use shelfskip_core::{LibraryFilters, Order};
use std::{
    collections::HashMap,
    time::{Duration, Instant},
};

const LIMIT: usize = 60;
const WAIT: Duration = Duration::from_millis(700);

#[derive(Default)]
pub(super) struct Browse {
    streams: HashMap<(String, bool, Order, bool, LibraryFilters), Stream>,
    active: Option<(String, bool, Order, bool, LibraryFilters)>,
    serial: u64,
    twins: HashMap<String, (String, String)>,
    plex_copies: HashMap<String, HashMap<String, (String, String)>>,
}

struct Stream {
    sources: Vec<Source>,
    plex: bool,
    merge: Merge,
    next: usize,
    demand: Option<(Value, Instant)>,
    in_flight: Vec<Option<Value>>,
    gathered: Vec<Row>,
    error: Option<Value>,
    last_page: Option<(usize, Value)>,
}

impl Stream {
    fn request(&mut self, offset: usize, m: &Value, deadline: Instant) -> Result<Option<Value>> {
        if self.next != offset {
            let (_, page) = self
                .last_page
                .as_ref()
                .filter(|(start, _)| *start == offset)
                .ok_or_else(|| anyhow::anyhow!("Open the library again"))?;
            let mut page = page.clone();
            page["request"] = m["request"].clone();
            return Ok(Some(page));
        }
        self.merge.begin_page();
        self.error = None;
        self.demand = Some((m.clone(), deadline));
        Ok(None)
    }
}

fn pair_copy(
    twins: &mut HashMap<String, (String, String)>,
    secondary: &Source,
    first: &Row,
    copy: &Row,
) -> bool {
    if first.source == copy.source
        || !same_work(&first.item, &copy.item)
        || !same_cut(&first.item, &copy.item)
    {
        return false;
    }
    let first_secondary = &first.source == secondary;
    let pair = if first_secondary {
        (&copy.item, &first.item)
    } else {
        (&first.item, &copy.item)
    };
    let selected = (pair.0.id.clone(), pair.1.id.clone());
    let id = qualified(&first.item, first_secondary);
    twins.entry(id).or_insert_with(|| selected.clone()) == &selected
}

impl Browse {
    pub fn leave(&mut self) {
        if let Some(key) = self.active.take()
            && let Some(stream) = self.streams.get_mut(&key)
        {
            stream.merge.cancel_pending();
            stream.in_flight.fill(None);
            stream.demand = None;
        }
    }

    pub fn accept(&self, e: &Value) -> bool {
        matches!(e["event"].as_str(), Some("page" | "error"))
            && e["request"]
                .as_str()
                .is_some_and(|id| id.starts_with("ordered:"))
    }

    pub fn revoke(&mut self) {
        self.active = None;
        self.streams.clear();
        self.twins.clear();
        self.plex_copies.clear();
    }

    pub fn active_plex_contains(&self, scope: &str) -> bool {
        self.active
            .as_ref()
            .and_then(|key| self.streams.get(key))
            .is_some_and(|stream| {
                stream.plex && stream.sources.iter().any(|source| source.scope == scope)
            })
    }

    pub fn twin(&self, id: &str) -> Option<(String, String)> {
        self.twins.get(id).cloned()
    }

    pub fn copies(&self, id: &str) -> Option<&HashMap<String, (String, String)>> {
        self.plex_copies.get(id)
    }

    pub fn remember_copy(&mut self, anchor: &str, source: &Source, id: &str) -> bool {
        let copy = (id.to_owned(), source.library.clone());
        self.plex_copies
            .entry(anchor.to_owned())
            .or_default()
            .entry(source.scope.clone())
            .or_insert_with(|| copy.clone())
            == &copy
    }

    pub fn receive(&mut self, scope: &str, mut event: Value) {
        let Some(stream) = self
            .active
            .as_ref()
            .and_then(|key| self.streams.get_mut(key))
        else {
            return;
        };
        let Some(slot) = stream.sources.iter().position(|s| s.scope == scope) else {
            return;
        };
        if stream.in_flight[slot].as_ref() != event.get("request") || event["cached"] == true {
            return;
        }
        stream.in_flight[slot] = None;
        let source = &stream.sources[slot];
        if event["event"] == "error" {
            stream.merge.unavailable(source);
            stream.error = Some(event);
        } else {
            let rows = serde_json::from_value(event["data"]["items"].take())
                .expect("viewer pages contain serialized Items");
            let next = event["data"]["next"]
                .as_u64()
                .and_then(|n| usize::try_from(n).ok());
            stream.merge.receive(source, rows, next);
        }
    }
}

impl Sources {
    pub(super) fn start_ordered(
        &mut self,
        primary: &Viewer,
        m: &Value,
    ) -> Result<Option<Option<Value>>> {
        if m["kind"] != "children" {
            return Ok(None);
        }
        let (Some(second), Some(rule)) = (
            &self.other,
            self.rules.iter().find(|p| m["id"] == p.primary),
        ) else {
            return Ok(None);
        };
        if primary.denied || second.denied {
            return Ok(None);
        }
        let q = primary.query(m)?;
        if q.filters.has_choice()
            || (q.filters.is_empty()
                && !matches!(
                    q.order,
                    Order::Newest | Order::ReleaseDate | Order::Rating | Order::LastWatched
                ))
        {
            return Ok(None);
        }
        let sources = vec![
            Source {
                scope: primary.server.scope(),
                library: rule.primary.clone(),
            },
            Source {
                scope: second.server.scope(),
                library: rule.secondary.clone(),
            },
        ];
        self.start_ordered_sources(m, q, sources, false).map(Some)
    }

    pub(super) fn start_ordered_sources(
        &mut self,
        m: &Value,
        q: shelfskip_core::Query,
        sources: Vec<Source>,
        plex: bool,
    ) -> Result<Option<Value>> {
        let order = match (q.order, q.descending()) {
            (Order::Newest, true) => DateOrder::Added,
            (Order::Newest, false) => DateOrder::OldestAdded,
            (Order::ReleaseDate, true) => DateOrder::Released,
            (Order::ReleaseDate, false) => DateOrder::OldestReleased,
            (Order::Rating | Order::LastWatched, _) => DateOrder::Rank,
            (Order::Year, true) => DateOrder::Year,
            (Order::Year, false) => DateOrder::OldestYear,
            (Order::Title | Order::Reverse, true) => DateOrder::Reverse,
            (Order::Title | Order::Reverse, false) => DateOrder::Title,
        };
        let key = (
            m["id"].as_str().unwrap_or_default().to_owned(),
            q.unwatched,
            q.order,
            q.descending(),
            q.filters.clone(),
        );
        let requested = usize::try_from(m["offset"].as_u64().unwrap_or_default())?;
        if self.ordered.active.as_ref() != Some(&key) || requested == 0 {
            self.ordered.leave();
        }
        if requested == 0 {
            let merge = Merge::new(order, sources.clone());
            let in_flight = vec![None; sources.len()];
            self.ordered.streams.insert(
                key.clone(),
                Stream {
                    sources,
                    plex,
                    merge,
                    next: 0,
                    demand: None,
                    in_flight,
                    gathered: vec![],
                    error: None,
                    last_page: None,
                },
            );
        }
        let stream = self
            .ordered
            .streams
            .get_mut(&key)
            .ok_or_else(|| anyhow::anyhow!("Open the library again"))?;
        self.requested = m.clone();
        self.ordered.active = Some(key);
        self.reading_both = false;
        stream.request(requested, m, Instant::now() + WAIT)
    }

    pub(super) fn poll_ordered(&mut self, primary: &mut Viewer) -> Option<Value> {
        let mut prefixes = HashMap::from([(primary.server.scope(), String::new())]);
        if let Some(other) = &self.other {
            prefixes.insert(other.server.scope(), "b:".into());
        }
        for lane in &self.selected.lanes {
            prefixes.insert(lane.viewer.server.scope(), lane.prefix.clone());
        }
        let stream = self
            .ordered
            .streams
            .get_mut(self.ordered.active.as_ref()?)?;
        let (message, deadline) = stream.demand.as_ref()?;
        for (source, offset) in stream.merge.requests() {
            let slot = stream.sources.iter().position(|s| s == &source)?;
            let mut request = message.clone();
            request["id"] = json!(source.library);
            request["offset"] = json!(offset);
            self.ordered.serial += 1;
            request["request"] = json!(format!("ordered:{}", self.ordered.serial));
            let viewer = std::iter::once(&mut *primary)
                .chain(self.other.iter_mut())
                .chain(self.selected.lanes.iter_mut().map(|lane| &mut lane.viewer))
                .find(|v| v.server.scope() == source.scope)?;
            match viewer.dispatch("page", &request) {
                Ok(_) => stream.in_flight[slot] = Some(request["request"].clone()),
                Err(error) => {
                    stream.merge.unavailable(&source);
                    stream.error = Some(super::super::error("page", &message["request"], error));
                }
            }
        }
        let elapsed = Instant::now() >= *deadline;
        let twins = &mut self.ordered.twins;
        let plex_copies = &mut self.ordered.plex_copies;
        while stream.gathered.len() < LIMIT {
            let row = stream.merge.pop(elapsed, |first, copy| {
                if !stream.plex {
                    return pair_copy(twins, &stream.sources[1], first, copy);
                }
                if first.source.scope == copy.source.scope
                    || !same_work(&first.item, &copy.item)
                    || !same_cut(&first.item, &copy.item)
                {
                    return false;
                }
                let anchor = format!("{}{}", prefixes[&first.source.scope], first.item.id);
                let copy_id = format!("{}{}", prefixes[&copy.source.scope], copy.item.id);
                let selected = (copy_id, copy.source.library.clone());
                plex_copies
                    .entry(anchor)
                    .or_default()
                    .entry(copy.source.scope.clone())
                    .or_insert_with(|| selected.clone())
                    == &selected
            });
            match row {
                Some(row) => stream.gathered.push(row),
                None => break,
            }
        }
        if stream.gathered.len() < LIMIT
            && stream.merge.waiting()
            && (!elapsed || stream.gathered.is_empty())
        {
            return None;
        }
        if stream.gathered.is_empty() && stream.merge.has_more() {
            let mut error = stream.error.take()?;
            error["request"] = message["request"].clone();
            stream.demand = None;
            return Some(error);
        }
        let rows: Vec<_> = stream
            .gathered
            .drain(..)
            .map(|row| {
                let mut item = json!(row.item);
                qualify_item(&mut item, &prefixes[&row.source.scope]);
                item
            })
            .collect();
        let offset = stream.next;
        stream.next += rows.len().max(1);
        let next = stream.merge.has_more().then_some(stream.next);
        let request = message["request"].clone();
        stream.demand = None;
        let mut page = json!({"event":"page","request":request,"cached":false,"data":{"items":rows,"next":next}});
        if stream.plex && self.selected.recovery.as_ref() == Some(&request) {
            let library = self.requested["id"].clone();
            // Preserve the logical group id, but only show heading metadata
            // from a still-authorized source in the freshly read group.
            let descriptor = stream.sources.iter().find_map(|source| {
                let viewer = std::iter::once(&*primary)
                    .chain(self.other.iter())
                    .chain(self.selected.lanes.iter().map(|lane| &lane.viewer))
                    .find(|v| !v.denied && v.server.scope() == source.scope)?;
                let item = viewer.items.get(&source.library)?;
                (item.kind == shelfskip_core::Kind::Library).then(|| json!({
                    "id":library, "kind":"Library", "title":item.title,
                    "series":item.series, "duration":0, "resume":0, "watched":false,"favorite":false
                }))
            });
            page["data"]["library"] = json!(descriptor);
            page["replacement"] = json!(true);
            self.selected.recovery = None;
        }
        stream.last_page = Some((offset, page.clone()));
        Some(page)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use shelfskip_core::Item;

    fn source(scope: &str) -> Source {
        Source {
            scope: scope.into(),
            library: "movies".into(),
        }
    }

    #[test]
    fn back_replays_page_two_under_the_new_request_then_continues() {
        let sources = [source("a"), source("b")];
        let key = (
            "movies".into(),
            false,
            Order::Newest,
            true,
            LibraryFilters::default(),
        );
        let mut browse = Browse {
            active: Some(key.clone()),
            ..Default::default()
        };
        browse.streams.insert(
            key.clone(),
            Stream {
                merge: Merge::new(DateOrder::Added, sources.clone()),
                sources: sources.to_vec(),
                plex: false,
                next: 120,
                demand: Some((json!({"request":10}), Instant::now())),
                in_flight: vec![Some(json!("ordered:1")), None],
                gathered: vec![],
                error: None,
                last_page: Some((
                    60,
                    json!({"event":"page","request":10,"data":{"items":[{"id":"a60"}],"next":120}}),
                )),
            },
        );
        let pending = browse.streams.get_mut(&key).unwrap().merge.requests();
        assert_eq!(pending.len(), 2);
        browse.leave();
        let stream = browse.streams.get_mut(&key).unwrap();
        assert!(stream.demand.is_none() && stream.in_flight.iter().all(Option::is_none));
        let now = Instant::now();
        let page = stream
            .request(60, &json!({"request":12}), now)
            .unwrap()
            .unwrap();
        assert_eq!(
            page,
            json!({"event":"page","request":12,"data":{"items":[{"id":"a60"}],"next":120}})
        );
        assert!(
            stream
                .request(120, &json!({"request":13}), now)
                .unwrap()
                .is_none()
        );
        assert_eq!(stream.merge.requests(), pending);
    }

    #[test]
    fn one_linked_copy_routes_through_the_first_card_and_the_other_keeps_its_card() {
        let [a, b] = [source("a"), source("b")];
        let mut merge = Merge::new(DateOrder::Added, [a.clone(), b.clone()]);
        let item = |id, date| -> Item {
            serde_json::from_value(json!({
                "id":id,"title":"Same movie","kind":"Movie","work_ids":["tmdb:7"],
                "duration":90000,"resume":0,"watched":false,"favorite":false,"added_at":date
            }))
            .unwrap()
        };
        assert_eq!(merge.requests().len(), 2);
        merge.receive(&a, vec![item("a1", 30)], None);
        merge.receive(&b, vec![item("b1", 20)], Some(60));
        let mut browse = Browse::default();
        let mut pop = |merge: &mut Merge| {
            merge.pop(false, |first, copy| {
                pair_copy(&mut browse.twins, &b, first, copy)
            })
        };
        assert_eq!(pop(&mut merge).unwrap().item.id, "a1");
        assert!(pop(&mut merge).is_none());
        assert_eq!(merge.requests(), [(b.clone(), 60)]);
        merge.receive(&b, vec![item("b2", 10)], None);
        let extra = pop(&mut merge).unwrap();
        assert_eq!(qualified(&extra.item, extra.source == b), "b:b2");
        assert_eq!(browse.twin("a1"), Some(("a1".into(), "b1".into())));
        assert_eq!(browse.twin("b:b2"), None);
    }
}
