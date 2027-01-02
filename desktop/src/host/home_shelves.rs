//! Home arrangement belongs to the current viewer on this device, not the catalogue cache.
use anyhow::{Context, Result, ensure};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use shelfskip_core::{Channel, HomeOrder, PinnedLibraryView};
use std::{
    collections::{BTreeMap, BTreeSet},
    path::PathBuf,
};

#[derive(Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
#[serde(default)]
struct Arrangement {
    order: Vec<String>,
    hidden: BTreeSet<String>,
    wide: BTreeMap<String, bool>,
    limits: BTreeMap<String, usize>,
    sorts: BTreeMap<String, HomeOrder>,
}

#[derive(Default, Deserialize, Serialize)]
struct Saved {
    #[serde(flatten)]
    arrangement: Arrangement,
    #[serde(default)]
    poster_width: Value,
    #[serde(default)]
    channels: Vec<String>,
    #[serde(default)]
    libraries: Vec<String>,
    #[serde(default)]
    views: Vec<SavedView>,
}

#[derive(Clone, Deserialize, Serialize)]
pub(super) struct SavedView {
    pub(super) scope: String,
    pub(super) query: PinnedLibraryView,
}

impl SavedView {
    fn id(&self) -> String {
        self.query.row_id(&self.scope)
    }
}

pub(super) const LIVE: &str = "live.channels";

struct Shelf {
    id: String,
    title: String,
    library: bool,
}

const LIMITS: [usize; 4] = [5, 10, 15, 20];
const DEFAULT_POSTER_WIDTH: u16 = 148;

fn valid_poster_width(width: u16) -> bool {
    (108..=204).contains(&width) && width % 4 == 0
}

fn defaults_wide(id: &str) -> bool {
    matches!(id, "resume" | "next_up" | "live.channels")
}

fn library_id(id: &str) -> Option<(&str, &str)> {
    id.split_once(":library:")
}

fn layout_id(row: &Value) -> &str {
    row["layout_id"].as_str().unwrap_or_default()
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
enum Direction {
    Up,
    Down,
}

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "snake_case")]
enum Edit {
    HomeShelves,
    HomeShelfVisibility { id: String, visible: bool },
    HomeShelfMove { id: String, direction: Direction },
    HomeShelfReorder { expected: Vec<String>, order: Vec<String> },
    HomePosterWidth { width: u16 },
    HomeShelfStyle { id: String, wide: bool },
    HomeShelfLimit { id: String, limit: Option<usize> },
    HomeShelfSort { id: String, sort: HomeOrder },
    ResetHomeShelves,
    UndoHomeShelfReset,
}

pub(super) struct HomeShelves {
    path: PathBuf,
    scope: String,
    arrangement: Arrangement,
    poster_width: u16,
    pub(super) channels: Vec<String>,
    libraries: Vec<String>,
    pub(super) views: Vec<SavedView>,
    navigation: Vec<(String, Value)>,
    undo: Option<Arrangement>,
    available: Vec<Shelf>,
}

impl Arrangement {
    fn wide(&self, id: &str) -> bool {
        self.wide
            .get(id)
            .copied()
            .unwrap_or_else(|| defaults_wide(id))
    }

    fn limit(&self, id: &str, library: bool) -> Option<usize> {
        self.limits.get(id).copied().or(library.then_some(20))
    }

    fn position(&self, id: &str) -> usize {
        self.order
            .iter()
            .position(|key| key == id)
            .unwrap_or(usize::MAX)
    }

    fn arranged(&mut self, ids: Vec<String>) {
        let mut next = ids.iter();
        // Keep the slots of unavailable shelves. Changing the order while one
        // source is offline must not forget where its shelves belong.
        for id in self.order.iter_mut().filter(|id| ids.contains(id)) {
            *id = next.next().expect("unique shelf ids").clone();
        }
        self.order.extend(next.cloned());
    }
}

impl HomeShelves {
    pub(super) fn open(data: PathBuf, scope: String) -> Self {
        let path = data.join(&scope).join("home-shelves.json");
        let Saved {
            mut arrangement,
            poster_width,
            mut channels,
            mut libraries,
            mut views,
        } = std::fs::read(&path)
            .ok()
            .and_then(|saved| serde_json::from_slice(&saved).ok())
            .unwrap_or_default();
        let mut seen = BTreeSet::new();
        arrangement
            .order
            .retain(|id| !id.is_empty() && seen.insert(id.clone()));
        arrangement.limits.retain(|_, limit| LIMITS.contains(limit));
        seen.clear();
        channels.retain(|id| id.starts_with(&format!("{scope}/")) && seen.insert(id.clone()));
        seen.clear();
        libraries.retain(|id| !id.is_empty() && seen.insert(id.clone()));
        seen.clear();
        views.retain(|view| !view.scope.is_empty() && view.query.valid() && seen.insert(view.id()));
        Self {
            path,
            scope,
            arrangement,
            poster_width: poster_width.as_u64().and_then(|width| u16::try_from(width).ok())
                .filter(|&width| valid_poster_width(width)).unwrap_or(DEFAULT_POSTER_WIDTH),
            channels,
            libraries,
            views,
            navigation: vec![],
            undo: None,
            available: vec![],
        }
    }

    fn save(
        &self,
        arrangement: &Arrangement,
        channels: &[String],
        libraries: &[String],
        views: &[SavedView],
    ) -> Result<()> {
        shelfskip_core::atomic_write(
            &self.path,
            &serde_json::to_vec(&Saved {
                arrangement: arrangement.clone(),
                poster_width: json!(self.poster_width),
                channels: channels.to_vec(),
                libraries: libraries.to_vec(),
                views: views.to_vec(),
            })?,
        )
    }

    pub(super) fn pin_channel(&mut self, id: String, pinned: bool) -> Result<()> {
        if self.channels.contains(&id) == pinned {
            return Ok(());
        }
        let mut channels = self.channels.clone();
        let mut arrangement = self.arrangement.clone();
        if pinned {
            channels.push(id);
            if !arrangement.order.is_empty() && !arrangement.order.iter().any(|id| id == LIVE) {
                let index = arrangement
                    .order
                    .iter()
                    .position(|id| id == "resume")
                    .map_or(0, |i| i + 1);
                arrangement.order.insert(index, LIVE.to_owned());
            }
            arrangement.hidden.remove(LIVE);
        } else {
            channels.retain(|key| *key != id);
        }
        self.save(&arrangement, &channels, &self.libraries, &self.views)?;
        self.arrangement = arrangement;
        self.channels = channels;
        self.undo = None;
        Ok(())
    }

    pub(super) fn live_row(&self, current: &[Channel]) -> Option<Value> {
        let items: Vec<_> = self
            .channels
            .iter()
            .filter_map(|id| {
                let channel = current.iter().find(|c| c.pin_id() == *id)?;
                Some(json!({"id":id,"name":channel.name,"number":channel.number,"pinned":true}))
            })
            .collect();
        (!items.is_empty()).then(|| json!({"id":LIVE,"layout_id":LIVE,"title":"Live TV","items":[],"channels":items,"failed":false}))
    }

    pub(super) fn clear_rows(&mut self) {
        self.available.clear();
        self.navigation.clear();
    }

    fn navigation_libraries(&self) -> Vec<&Value> {
        self.libraries
            .iter()
            .filter_map(|id| {
                self.navigation
                    .iter()
                    .find(|(key, _)| key == id)
                    .map(|(_, library)| library)
            })
            .collect()
    }

    pub(super) fn present_navigation(
        &mut self,
        data: &mut Value,
        source_key: impl Fn(&str) -> Option<String>,
    ) {
        self.navigation = data
            .get("source_libraries")
            .unwrap_or(&data["libraries"])
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|library| {
                let id = library["id"].as_str()?;
                Some((source_key(id)?, library.clone()))
            })
            .collect();
        data["navigation_libraries"] = json!(self.navigation_libraries());
        data["navigation_scope"] = json!(self.scope);
    }

    pub(super) fn pin_library(&mut self, request: &Value) -> Result<Value> {
        ensure!(request["scope"] == self.scope, "Home viewer changed");
        let pinned = request["pinned"]
            .as_bool()
            .context("Choose whether to pin the library")?;
        let (id, _) = self
            .navigation
            .iter()
            .find(|(_, library)| library["id"] == request["id"])
            .context("Library is unavailable")?;
        let mut libraries = self.libraries.clone();
        if pinned && !libraries.contains(id) {
            libraries.push(id.clone());
        } else if !pinned {
            libraries.retain(|key| key != id);
        }
        if self.libraries != libraries {
            self.save(&self.arrangement, &self.channels, &libraries, &self.views)?;
            self.libraries = libraries;
        }
        Ok(json!({"event":"navigation_libraries", "libraries":self.navigation_libraries()}))
    }

    pub(super) fn library_orders(&self, scope: &str) -> BTreeMap<String, HomeOrder> {
        self.arrangement
            .sorts
            .iter()
            .filter_map(|(id, order)| {
                let (source, library) = library_id(id)?;
                (source == scope).then(|| (library.to_owned(), *order))
            })
            .collect()
    }

    pub(super) fn pin_view(&mut self, scope: String, query: PinnedLibraryView) -> Result<Value> {
        let view = SavedView { scope, query };
        let id = view.id();
        if !self.views.iter().any(|v| v.id() == id) {
            let mut views = self.views.clone();
            views.push(view);
            let mut arrangement = self.arrangement.clone();
            if !arrangement.order.is_empty() {
                let index = arrangement
                    .order
                    .iter()
                    .rposition(|key| {
                        matches!(key.as_str(), "resume" | "next_up") || key.starts_with("view.")
                    })
                    .map_or(0, |at| at + 1);
                arrangement.order.insert(index, id);
            }
            self.save(&arrangement, &self.channels, &self.libraries, &views)?;
            self.views = views;
            self.arrangement = arrangement;
            self.undo = None;
        }
        Ok(self.state())
    }

    pub(super) fn unpin_view(&mut self, scope: &Value, id: &str) -> Result<Value> {
        ensure!(scope == &self.scope, "Home viewer changed");
        let mut views = self.views.clone();
        views.retain(|view| view.id() != id);
        if views.len() != self.views.len() {
            let mut arrangement = self.arrangement.clone();
            arrangement.order.retain(|key| key != id);
            arrangement.hidden.remove(id);
            arrangement.wide.remove(id);
            arrangement.limits.remove(id);
            self.save(&arrangement, &self.channels, &self.libraries, &views)?;
            self.views = views;
            self.arrangement = arrangement;
            self.available.retain(|shelf| shelf.id != id);
            self.undo = None;
        }
        Ok(self.state())
    }

    fn ordered(&self) -> Vec<&Shelf> {
        let mut rows: Vec<_> = self.available.iter().collect();
        rows.sort_by_key(|shelf| self.arrangement.position(&shelf.id));
        rows
    }

    fn state(&self) -> Value {
        json!({
            "event": "home_shelves",
            "scope": self.scope,
            "poster_width": self.poster_width,
            "rows": self.ordered().into_iter().map(|shelf| json!({
                "id": shelf.id, "title": shelf.title,
                "visible": !self.arrangement.hidden.contains(&shelf.id),
                "wide": self.arrangement.wide(&shelf.id),
                "limit": self.arrangement.limit(&shelf.id, shelf.library || shelf.id.starts_with("view.")),
                "pinned_view": shelf.id.starts_with("view."),
                "sort": shelf.library.then(|| self.arrangement.sorts.get(&shelf.id).copied().unwrap_or_default()),
            })).collect::<Vec<_>>(),
            "can_reset": self.arrangement != Arrangement::default(),
            "can_undo": self.undo.is_some(),
        })
    }

    pub(super) fn edit(&mut self, request: &Value) -> Result<Value> {
        let edit: Edit =
            serde_json::from_value(request.clone()).context("Choose a shelf action")?;
        if matches!(edit, Edit::HomeShelves) {
            return Ok(self.state());
        }
        ensure!(request["scope"] == self.scope, "Home viewer changed");
        let mut next = self.arrangement.clone();
        let mut undo = None;
        match edit {
            Edit::HomeShelves => unreachable!(),
            Edit::HomePosterWidth { width } => {
                ensure!(valid_poster_width(width), "Choose a poster width from 108 to 204");
                if width != self.poster_width {
                    let previous = std::mem::replace(&mut self.poster_width, width);
                    if let Err(error) = self.save(&next, &self.channels, &self.libraries, &self.views) {
                        self.poster_width = previous;
                        return Err(error);
                    }
                }
            }
            Edit::HomeShelfVisibility { id, visible } => {
                ensure!(
                    self.available.iter().any(|row| row.id == id),
                    "Shelf is unavailable"
                );
                if visible {
                    next.hidden.remove(&id);
                } else {
                    next.hidden.insert(id);
                }
            }
            Edit::HomeShelfMove { id, direction } => {
                let mut ids: Vec<_> = self
                    .ordered()
                    .into_iter()
                    .map(|shelf| shelf.id.clone())
                    .collect();
                let from = ids
                    .iter()
                    .position(|row| *row == id)
                    .context("Shelf is unavailable")?;
                let to = match direction {
                    Direction::Up => from.checked_sub(1),
                    Direction::Down => Some(from + 1).filter(|&pos| pos < ids.len()),
                };
                if let Some(to) = to {
                    ids.swap(from, to);
                    next.arranged(ids);
                }
            }
            Edit::HomeShelfReorder { expected, order } => {
                ensure!(
                    self.ordered().iter().map(|shelf| &shelf.id).eq(&expected),
                    "Home shelves changed; reopen the arrangement"
                );
                ensure!(
                    order.len() == expected.len()
                        && order.iter().collect::<BTreeSet<_>>()
                            == expected.iter().collect::<BTreeSet<_>>(),
                    "Arrange the current Home shelves"
                );
                if order != expected {
                    next.arranged(order);
                }
            }
            Edit::HomeShelfStyle { id, wide } => {
                ensure!(
                    self.available.iter().any(|row| row.id == id),
                    "Shelf is unavailable"
                );
                if wide == defaults_wide(&id) {
                    next.wide.remove(&id);
                } else {
                    next.wide.insert(id, wide);
                }
            }
            Edit::HomeShelfLimit { id, limit } => {
                let shelf = self
                    .available
                    .iter()
                    .find(|row| row.id == id)
                    .context("Shelf is unavailable")?;
                ensure!(
                    limit.map_or(!shelf.library && !shelf.id.starts_with("view."), |limit| {
                        LIMITS.contains(&limit)
                    }),
                    "Invalid title count"
                );
                if let Some(limit) = limit.filter(|limit| {
                    !((shelf.library || shelf.id.starts_with("view.")) && *limit == 20)
                }) {
                    next.limits.insert(id, limit);
                } else {
                    next.limits.remove(&id);
                }
            }
            Edit::HomeShelfSort { id, sort } => {
                ensure!(
                    self.available.iter().any(|row| row.id == id && row.library),
                    "Library shelf is unavailable"
                );
                if sort == HomeOrder::Added {
                    next.sorts.remove(&id);
                } else {
                    next.sorts.insert(id, sort);
                }
            }
            Edit::ResetHomeShelves => {
                next = Arrangement::default();
                undo = Some(self.arrangement.clone());
            }
            Edit::UndoHomeShelfReset => {
                next = self.undo.clone().context("There is no reset to undo")?;
            }
        }
        if next != self.arrangement {
            self.save(&next, &self.channels, &self.libraries, &self.views)?;
            self.arrangement = next;
            self.undo = undo;
        }
        Ok(self.state())
    }

    pub(super) fn present(&mut self, data: &mut Value) -> bool {
        let Some(rows) = data["rows"].as_array_mut() else {
            self.clear_rows();
            return false;
        };
        let mut pinned = vec![];
        rows.retain(|row| {
            let id = layout_id(row);
            if !id.starts_with("view.") {
                return true;
            }
            if let Some(index) = self.views.iter().position(|view| view.id() == id) {
                pinned.push((index, row.clone()));
            }
            false
        });
        pinned.sort_by_key(|(index, _)| *index);
        let after = rows
            .iter()
            .rposition(|row| matches!(layout_id(row), "resume" | "next_up"))
            .map_or(0, |at| at + 1);
        rows.splice(after..after, pinned.into_iter().map(|(_, row)| row));
        let mut seen = BTreeSet::new();
        self.available = rows
            .iter()
            .filter_map(|row| {
                let id = layout_id(row);
                if id.is_empty() || !seen.insert(id) {
                    return None;
                }
                Some(Shelf {
                    id: id.to_owned(),
                    title: row["title"].as_str()?.to_owned(),
                    library: row["library_sort"] == true,
                })
            })
            .collect();
        rows.sort_by_key(|row| self.arrangement.position(layout_id(row)));
        rows.retain(|row| !self.arrangement.hidden.contains(layout_id(row)));
        for row in rows.iter_mut() {
            let id = layout_id(row);
            let wide = self.arrangement.wide(id);
            let limit = self
                .arrangement
                .limit(id, row["library_sort"] == true || id.starts_with("view."));
            row["wide"] = json!(wide);
            if let Some(limit) = limit
                && let Some(items) = row["items"].as_array_mut()
            {
                items.truncate(limit);
            }
        }
        // The banner also uses these lists. Hiding a shelf must not leave
        // its titles in the banner through a copy of the unfiltered data.
        let customised = self.arrangement != Arrangement::default() && !self.available.is_empty();
        if customised {
            let recent = json!(
                rows.iter()
                    .filter(|row| !matches!(row["id"].as_str(), Some("resume" | "next_up")))
                    .flat_map(|row| row["items"].as_array().into_iter().flatten())
                    .take(60)
                    .collect::<Vec<_>>()
            );
            for name in ["resume", "next_up"] {
                if self.arrangement.hidden.contains(name) {
                    data[name] = json!([]);
                } else if let Some(limit) = self.arrangement.limits.get(name)
                    && let Some(items) = data[name].as_array_mut()
                {
                    items.truncate(*limit);
                }
            }
            data["recent"] = recent;
        }
        data["shelves"] = self.state();
        customised
    }
}
