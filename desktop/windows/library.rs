use super::*;
use art::Artwork;
use navigation::{Navigation, SORT};
use std::{path::Path, sync::Arc};

mod catalogue;
mod live;
mod navigation;
mod panels;

#[derive(Clone, Default)]
struct Page {
    kind: String,
    title: String,
    item: Value,
    query: String,
    order: usize,
    unwatched: bool,
    data: Arc<Value>,
    offset: u64,
    since: f64,
    scroll: f32,
    version: Option<String>,
}

impl Page {
    fn new(kind: &str, title: &str) -> Self {
        Self {
            kind: kind.into(),
            title: title.into(),
            ..Default::default()
        }
    }
    fn item(kind: &str, item: &Value) -> Self {
        Self {
            item: item.clone(),
            ..Self::new(kind, string(&item["title"]))
        }
    }
    fn id(&self) -> &str {
        string(&self.item["id"])
    }
    fn chosen_copy(&self, id: &Value) -> Option<&str> {
        // Only forward an explicit, still-playable choice for this exact cut.
        let version = self.version.as_deref()?;
        (self.kind == "details"
            && self.data["item"]["id"] == *id
            && array(&self.data["versions"])
                .iter()
                .any(|v| v["id"] == version && v["playable"] != false))
        .then_some(version)
    }
}

const SECTIONS: [(&str, &str, &str); 9] = [
    ("home", "Home", "home-outline"),
    ("resume", "Continue Watching", "play"),
    ("watchlist", "Watchlist", "bookmark"),
    ("downloads", "Downloads", "download"),
    ("live", "Live TV", "live-tv"),
    ("together", "Watch Together", "party"),
    ("favorites", "Favourites", "star-outline"),
    ("collections", "Collections", "library"),
    ("playlists", "Playlists", "queue"),
];

#[derive(Default, Clone)]
enum Dialog {
    #[default]
    Closed,
    Settings,
    Libraries,
    Playback,
    Accessibility,
    Commands,
    Shortcuts,
    Account,
    Setup,
    Sources,
    Plan,
    Remove(Value),
    More(Value),
    Move(String),
}

#[derive(Default)]
pub struct Library {
    viewer: Value,
    sources: Value,
    pairs: Vec<Value>,
    home: Arc<Value>,
    home_since: f64,
    offline: bool,
    page: Page,
    back: Vec<Page>,
    photos: Artwork,
    request: u64,
    pending: bool,
    search: String,
    focus_search: bool,
    search_at: Option<f64>,
    dialog: Dialog,
    commands: String,
    command_index: usize,
    focus_command: bool,
    command_at: Option<f64>,
    matches: Value,
    matches_since: f64,
    people: std::collections::BTreeMap<String, String>,
    navigation: Navigation,
    focus_after_move: Option<Id>,
    drag: Option<String>,
    hero: usize,
    previous: Value,
    fading: Value,
    preview: Value,
    hover: Option<(String, f64)>,
    last_hover: f64,
    slide: f64,
    paused: bool,
    library: String,
    profile: Value,
    plan: Value,
    plan_since: f64,
    downloads: Value,
    downloads_since: f64,
    unsynced: std::collections::HashSet<String>,
    next_poll: f64,
    tv: live::Guide,
    groups: Value,
    group: Value,
    group_name: String,
    party: Value,
    endpoint: String,
    invite: String,
}

impl Library {
    pub fn new(host: &mut Host, viewer: Value, data: &Path, setup: bool) -> Self {
        let mut this = Self {
            navigation: Navigation::open(data, &viewer),
            viewer,
            dialog: if setup { Dialog::Setup } else { Dialog::Closed },
            page: Page::new("home", "Home"),
            ..Self::default()
        };
        this.refresh(host);
        this
    }
    pub fn refresh(&mut self, host: &mut Host) {
        self.navigation.progress_changed = false;
        self.request += 1;
        let p = &mut self.page;
        if p.item["kind"] == "Library" {
            let order = self.navigation.sort(p.id());
            if p.order != order {
                // Back can revisit an older page of a library sorted since then.
                p.order = order;
                p.data = Arc::default();
                p.offset = 0;
                p.scroll = 0.;
            }
        }
        self.pending = false;
        let mut action = match p.kind.as_str() {
            "home" => json!({"action":"home"}),
            "downloads" => {
                self.next_poll = 0.;
                return;
            }
            "live" => {
                self.tv.refresh(host, self.viewer["provider"] == "Jellyfin");
                return;
            }
            "together" => {
                if self.viewer["provider"] == "Jellyfin" || self.viewer["paired"] == true {
                    host.send(json!({"action":"sync","name":"list"}));
                }
                return;
            }
            "details" => json!({"action":"details","id":p.id(),"library":p.item["library"]}),
            _ => {
                json!({"action":"page","kind":p.kind,"id":p.item["id"],"offset":p.offset,"query":p.query,"order":SORT[p.order].0,"unwatched":p.unwatched})
            }
        };
        action["request"] = self.request.into();
        self.pending = true;
        self.photos.cancel_pending();
        host.send(action);
    }
    fn navigate(&mut self, host: &mut Host, mut page: Page) {
        self.dialog = Dialog::Closed;
        self.preview = Value::Null;
        self.hover = None;
        self.previous = Value::Null;
        self.search_at = None;
        self.search.clone_from(&page.query);
        if page.kind == "home" {
            page.data = self.home.clone();
            self.back.clear();
        } else if page.kind != self.page.kind || page.id() != self.page.id() {
            if self.back.len() == 32 {
                self.back.remove(0);
            }
            self.back.push(std::mem::take(&mut self.page));
        }
        self.page = page;
        self.refresh(host);
    }
    fn back(&mut self, host: &mut Host) {
        self.dialog = Dialog::Closed;
        self.search_at = None;
        if let Some(p) = self.back.pop() {
            self.page = p;
            self.refresh(host);
        }
        self.search.clone_from(&self.page.query);
    }
    fn open(&mut self, host: &mut Host, item: &Value) {
        let kind = match string(&item["kind"]) {
            "Movie" | "Episode" => "details",
            _ => "children",
        };
        self.navigate(host, Page::item(kind, item));
    }
    fn play(&self, host: &mut Host, item: &Value, position: Option<u64>) {
        let action = if item["kind"] == "Movie" {
            "play"
        } else {
            "play_queue"
        };
        let id = &item["id"];
        host.send(json!({"action":action,"id":id,"version":self.page.chosen_copy(id),"position":position}));
    }
    fn plan_download(&mut self, host: &mut Host, id: Value) {
        self.plan = Value::Null;
        self.dialog = Dialog::Plan;
        host.send(json!({"action":"plan", "id":id, "version":self.page.chosen_copy(&id)}));
    }
    pub fn failed(&mut self, host: &mut Host, e: &Value) -> bool {
        if self.tv.failed(e) {
            return true;
        }
        if e["action"] == "art" {
            self.photos.failed(number(&e["request"]));
            return true;
        }
        if e["action"] == "plan" && matches!(self.dialog, Dialog::Plan) {
            self.dialog = Dialog::Closed;
        }
        if matches!(string(&e["action"]), "page" | "details" | "home") {
            if self.navigation.denied {
                // A failed retry shouldn't close an account dialog opened meanwhile.
                self.pending = false;
                return true;
            }
            let current = self
                .navigation
                .accepts_catalogue(e, self.request, &self.commands);
            if self.navigation.denied {
                // Drop history, hover fades, search results and the artwork inbox
                // together. Downloads and the account still belong to this viewer.
                *self = Self {
                    viewer: self.viewer.take(),
                    navigation: std::mem::take(&mut self.navigation),
                    request: self.request,
                    page: if self.page.kind == "downloads" {
                        Page::new("downloads", "Downloads")
                    } else {
                        Page::new("home", "Home")
                    },
                    downloads: self.downloads.take(),
                    downloads_since: self.downloads_since,
                    unsynced: std::mem::take(&mut self.unsynced),
                    party: self.party.take(),
                    group: self.group.take(),
                    ..Self::default()
                };
                // Paired Home can still deliver the authorised half on this request.
                // A failed subpage needs a new Home read, never its own old title.
                if self.viewer["paired"] == true
                    && e["action"] != "home"
                    && self.page.kind == "home"
                {
                    self.refresh(host);
                }
                return true;
            }
            if !current {
                return true;
            }
            if e["request"].is_string() {
                if self.matches.is_null() {
                    self.matches = Value::Bool(false);
                } else if self.matches["cached"] == true {
                    self.matches["cached"] = false.into();
                }
                return true;
            }
            self.pending = false;
            if e["reason"] == "unavailable" && !self.page.data.is_null() {
                self.offline = true;
                return true;
            }
        }
        false
    }
    pub fn receive(&mut self, ctx: &Context, host: &mut Host, e: Value) {
        match string(&e["event"]) {
            "art" => self.photos.receive(ctx, &e),
            "sources" => {
                self.pairs = array(&e["pairs"]).to_vec();
                self.sources = e;
                self.dialog = Dialog::Sources;
            }
            "home" | "details" | "page" => {
                if !self
                    .navigation
                    .accepts_catalogue(&e, self.request, &self.commands)
                {
                    return;
                }
                if e["request"].is_string() {
                    if matches!(self.dialog, Dialog::Commands) {
                        if self.matches.is_null() {
                            self.matches_since = elapsed(ctx);
                        }
                        self.matches = e;
                    }
                    return;
                }
                self.pending = e["cached"] == true;
                if !self.pending && self.offline {
                    self.photos.reconnected();
                    self.offline = false;
                }
                let mut data = e["data"].clone();
                for person in array(&data["cast"]) {
                    if let (Some(id), Some(name)) = (person["id"].as_str(), person["name"].as_str())
                    {
                        self.people.insert(id.into(), name.into());
                    }
                }
                if self.page.offset > 0
                    && let Some(items) = data["items"].as_array_mut()
                {
                    let prior = array(&self.page.data["items"]);
                    items.splice(..0, prior.iter().take(self.page.offset as usize).cloned());
                }
                if self.page.data.is_null() {
                    self.page.since = elapsed(ctx);
                }
                self.page.data = Arc::new(data);
                if e["event"] == "home" {
                    if self.home.is_null() {
                        self.home_since = elapsed(ctx);
                        self.slide = elapsed(ctx);
                    }
                    self.home = self.page.data.clone();
                    if !self.preview.is_null() {
                        self.preview = ["resume", "next_up", "recent"]
                            .into_iter()
                            .flat_map(|key| array(&self.home[key]))
                            .find(|item| item["id"] == self.preview["id"])
                            .cloned()
                            .unwrap_or_default();
                    }
                    let libraries = array(
                        self.home
                            .get("source_libraries")
                            .unwrap_or(&self.home["libraries"]),
                    );
                    if !libraries.iter().any(|row| row["id"] == self.library)
                        && let Some(first) = libraries.first()
                    {
                        self.library = string(&first["id"]).into();
                    }
                } else if self.page.kind == "resume" && !self.pending && !self.home.is_null() {
                    // Ctrl+K also reads this shelf from the full Continue Watching page.
                    Arc::make_mut(&mut self.home)["resume"] = self.page.data["items"].clone();
                }
            }
            "profile" if e["library"] == self.library => self.profile = e["profile"].clone(),
            "changed" if e["watchlist"].is_array() => {
                if !self.home.is_null() {
                    Arc::make_mut(&mut self.home)["watchlist"] = e["watchlist"].clone();
                }
                match self.page.kind.as_str() {
                    "watchlist" => self.refresh(host),
                    "details" if self.page.item["id"] == e["id"] => {
                        Arc::make_mut(&mut self.page.data)["watchlisted"] =
                            json!(array(&e["watchlist"]).iter().any(|i| i["id"] == e["id"]));
                    }
                    _ => {}
                }
            }
            "changed" => self.refresh(host),
            "plan" if matches!(self.dialog, Dialog::Plan) => {
                self.plan = e;
                self.plan_since = elapsed(ctx);
            }
            "downloads" => {
                if self.downloads.is_null() {
                    self.downloads_since = elapsed(ctx);
                }
                self.downloads = e["items"].clone();
            }
            "pending" => {
                self.unsynced.insert(string(&e["id"]).into());
            }
            "saved" => {
                self.unsynced.remove(string(&e["id"]));
                // Startup recovery can finish after the first Home read without
                // ever emitting a pending event in this process.
                self.navigation.progress_changed = true;
            }
            "channels" | "guide" | "preview" | "bookings" => self.tv.receive(ctx, e),
            "groups" => self.groups = e["groups"].clone(),
            "group" => self.group = e["group"].clone(),
            "party" => self.party = e,
            _ => {}
        }
    }

    fn entries(&self) -> Vec<(String, String, &'static str, Page)> {
        let mut items = Vec::new();
        for (kind, name, glyph) in SECTIONS {
            if self.navigation.denied && !matches!(kind, "home" | "downloads") {
                continue;
            }
            if kind == "favorites" {
                for lib in array(&self.home["libraries"]) {
                    let label = string(&lib["title"]);
                    let icon = if label.to_lowercase().contains("show") {
                        "shows"
                    } else {
                        "movies"
                    };
                    items.push((
                        format!("lib:{}", string(&lib["id"])),
                        label.into(),
                        icon,
                        Page::item("children", lib),
                    ));
                }
            }
            items.push((kind.into(), name.into(), glyph, Page::new(kind, name)));
        }
        items.sort_by_key(|(id, ..)| {
            self.navigation
                .order
                .iter()
                .position(|s| s == id)
                .unwrap_or(usize::MAX)
        });
        items
    }
    fn reorder(&mut self, id: &str, to: usize) {
        let mut order: Vec<_> = self.entries().into_iter().map(|v| v.0).collect();
        if let Some(from) = order.iter().position(|s| s == id)
            && to < order.len()
            && from != to
        {
            let item = order.remove(from);
            order.insert(to, item);
            self.navigation.reorder(order);
        }
    }
    fn sidebar(&mut self, ui: &mut Ui, host: &mut Host, prefs: &mut Preferences, width: f32) {
        let h = ui.max_rect().height();
        let expanded = width > 60.;
        // egui applies arrow navigation at the end of the pass, even for a
        // consumed Alt+arrow. Restore the moved entry before drawing the new order.
        let moved = self.focus_after_move.take();
        if let Some(id) = moved {
            ui.memory_mut(|m| m.request_focus(id));
        }
        if action_icon(
            ui,
            bounds(6., 49., 38., 36.),
            "list",
            "Toggle navigation",
            fg(ui),
        ) {
            prefs.collapsed = !prefs.collapsed;
        }
        let area = &mut at(ui, bounds(0., 89., width, h - 154.), "nav");
        ScrollArea::vertical().show(area, |ui| {
            ui.spacing_mut().item_spacing.y = 2.;
            let default_order = self.navigation.order.is_empty();
            for (index, (id, name, glyph, page)) in self.entries().into_iter().enumerate() {
                if index == 6 && expanded && default_order {
                    let (r, _) = ui.allocate_exact_size(vec2(width, 39.), Sense::hover());
                    text_line(
                        ui,
                        r.shrink2(vec2(16., 0.)),
                        "Library",
                        heading(13.),
                        subtle(ui),
                    );
                }
                // Library count and order belong to the viewer. Avoid drawing
                // working buttons in slots where server libraries will appear.
                if index == 6 && default_order || index == 0 && !default_order {
                    if self.home.is_null() && self.page.kind == "home" && self.pending {
                        for n in 0..5 {
                            let (row, _) = ui.allocate_exact_size(vec2(width, 43.), Sense::hover());
                            let width = if expanded {
                                94. + 26. * (n % 2) as f32
                            } else {
                                18.
                            };
                            ui.painter().rect_filled(
                                bounds(15., row.top() + 14., width, 15.),
                                4,
                                subtle(ui).gamma_multiply(0.12),
                            );
                        }
                        break;
                    }
                    if !prefs.reduced {
                        ui.multiply_opacity(fade(ui.ctx(), self.home_since, 0.24));
                    }
                }
                let (outer, _) = ui.allocate_exact_size(vec2(width, 43.), Sense::hover());
                let row = outer.shrink2(vec2(5., 0.));
                let active = self.page.kind == page.kind && self.page.id() == page.id();
                let response = hit(
                    ui,
                    Rect::from_min_max(
                        row.min,
                        row.max - vec2(if expanded { 34. } else { 0. }, 0.),
                    ),
                    ("nav", &id),
                    &name,
                );
                if active || response.hovered() {
                    ui.painter().rect_filled(
                        row,
                        5,
                        if ui.visuals().dark_mode {
                            Color32::from_white_alpha(if active { 28 } else { 17 })
                        } else {
                            Color32::from_black_alpha(if active { 17 } else { 10 })
                        },
                    );
                    if active {
                        ui.painter().rect_filled(
                            bounds(row.left(), row.center().y - 12., 3., 24.),
                            3,
                            key(ui),
                        );
                    }
                }
                icon(ui, glyph, pos2(24., row.center().y), 19., fg(ui));
                if !self.navigation.denied && response.has_focus() {
                    if moved == Some(response.id) {
                        response.scroll_to_me(None);
                    }
                    let up = ui.input_mut(|i| i.consume_key(Modifiers::ALT, Key::ArrowUp));
                    if up || ui.input_mut(|i| i.consume_key(Modifiers::ALT, Key::ArrowDown)) {
                        self.reorder(
                            &id,
                            if up {
                                index.saturating_sub(1)
                            } else {
                                index + 1
                            },
                        );
                        self.focus_after_move = Some(response.id);
                        ui.ctx().request_discard("sidebar reorder");
                    }
                }
                if response.clicked() {
                    self.navigate(host, page);
                }
                if !expanded {
                    response.on_hover_text(name);
                    continue;
                }
                text_line(
                    ui,
                    bounds(42., row.top(), width - 81., row.height()),
                    &name,
                    FontId::proportional(15.),
                    fg(ui),
                );
                if self.navigation.denied {
                    continue;
                }
                let handle = bounds(width - 40., row.top(), 34., row.height());
                let drag = ui
                    .interact(handle, ui.id().with(("move", &id)), Sense::click_and_drag())
                    .on_hover_cursor(CursorIcon::Grab);
                icon(ui, "handle", handle.center(), 15., subtle(ui));
                if drag.clicked() {
                    self.dialog = Dialog::Move(id.clone());
                }
                if drag.drag_started() {
                    self.drag = Some(id);
                }
                if let Some(id) = self.drag.clone()
                    && ui.rect_contains_pointer(row)
                {
                    ui.painter()
                        .hline(row.x_range(), row.top(), Stroke::new(2_f32, key(ui)));
                    if ui.input(|i| i.pointer.primary_released()) {
                        self.reorder(&id, index);
                    }
                }
            }
        });
        if !ui.input(|i| i.pointer.primary_down()) {
            self.drag = None;
        }
        let center = pos2(width / 2., h - 33.);
        if expanded {
            let name = string(&self.viewer["name"]);
            let avatar = pos2(28., center.y);
            ui.painter().circle_filled(avatar, 17., rgb(80, 104, 136));
            ui.painter().text(
                avatar,
                Align2::CENTER_CENTER,
                name.chars().next().unwrap_or('S'),
                heading(16.),
                WHITE,
            );
            text_line(
                ui,
                bounds(54., h - 54., width - 102., 24.),
                name,
                heading(14.),
                fg(ui),
            );
            text_line(
                ui,
                bounds(54., h - 32., width - 102., 20.),
                string(&self.viewer["provider"]),
                FontId::proportional(12.),
                subtle(ui),
            );
            if hit(
                ui,
                bounds(4., h - 60., width - 49., 54.),
                "viewer",
                "Account",
            )
            .clicked()
            {
                self.dialog = Dialog::Account;
            }
        }
        if action_icon(
            ui,
            bounds(width - 44., h - 52., 38., 38.),
            "settings",
            "Settings",
            fg(ui),
        ) {
            self.dialog = Dialog::Settings;
        }
    }
    pub fn show(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        prefs: &mut Preferences,
        account: &mut account::Account,
    ) {
        self.photos.still = prefs.reduced;
        self.photos.drain(ui.ctx());
        let r = ui.max_rect();
        let nav = if prefs.collapsed || r.width() < 860. {
            50.
        } else {
            232.
        };
        let search_w = (r.width() - 334.).clamp(94., 424.);
        let search = bounds((r.width() - search_w) / 2. - 19., 7., search_w, 32.);
        let free = matches!(self.dialog, Dialog::Closed) && !Popup::is_any_open(ui.ctx());
        // Commands shares the host's single catalogue slot. Wait for its search
        // (including the second server), then update Resume even with Ctrl+K open.
        let searching = matches!(self.dialog, Dialog::Commands)
            && !self.commands.trim().is_empty()
            && (self.matches.is_null() || self.matches["cached"] == true);
        if self
            .navigation
            .take_progress_refresh(&self.page.kind, self.pending || searching)
        {
            self.refresh(host);
        }
        caption(
            ui,
            bounds(
                search.right() + 42.,
                0.,
                (r.right() - search.right() - 180.).max(0.),
                45.,
            ),
            false,
        );
        if action_icon(ui, bounds(5., 5., 38., 36.), "back", "Back", fg(ui))
            || (free
                && ui.input_mut(|i| {
                    i.pointer.button_clicked(PointerButton::Extra1)
                        || i.key_pressed(Key::Escape)
                        || i.consume_key(Modifiers::ALT, Key::ArrowLeft)
                }))
        {
            self.back(host);
        }
        logo(ui, bounds(51., 12., 22., 22.));
        text_line(
            ui,
            bounds(80., 0., search.left() - 83., 46.),
            "Shelfskip",
            FontId::proportional(14.),
            fg(ui),
        );
        ui.painter()
            .rect_filled(search, 5, ui.visuals().extreme_bg_color);
        ui.painter().rect_stroke(
            search,
            5,
            Stroke::new(1_f32, Color32::from_gray(143).gamma_multiply(0.34)),
            StrokeKind::Inside,
        );
        icon(
            ui,
            "search",
            search.left_center() + vec2(20., 0.),
            17.,
            subtle(ui),
        );
        // Take Ctrl+K before TextEdit interprets it as delete to end of line.
        let commands = free && ui.input_mut(|i| i.consume_key(Modifiers::CTRL, Key::K));
        let field = ui.put(
            search.shrink2(vec2(32., 3.)),
            TextEdit::singleline(&mut self.search)
                .frame(false)
                .interactive(!self.navigation.denied)
                .hint_text("Search")
                .id_salt("query")
                .desired_width(f32::INFINITY),
        );
        if !self.navigation.denied && self.search.is_empty() && search.width() > 230. {
            text_line(
                ui,
                bounds(search.right() - 50., 7., 48., 32.),
                "Ctrl+F",
                FontId::proportional(12.),
                subtle(ui),
            );
        }
        if free
            && !self.navigation.denied
            && (std::mem::take(&mut self.focus_search)
                || ui.input_mut(|i| i.consume_key(Modifiers::CTRL, Key::F)))
        {
            field.request_focus();
        }
        if free && ui.input_mut(|i| i.consume_key(Modifiers::CTRL, Key::Comma)) {
            self.dialog = Dialog::Settings;
        }
        if free
            && ui.input_mut(|i| {
                i.consume_key(Modifiers::CTRL, Key::Questionmark)
                    || i.consume_key(Modifiers::CTRL, Key::Slash)
            })
        {
            self.dialog = Dialog::Shortcuts;
        }
        if field.changed() {
            self.search_at = Some(elapsed(ui.ctx()) + 0.32);
        }
        if free
            && !self.navigation.denied
            && (self.search_at.is_some_and(|t| elapsed(ui.ctx()) >= t)
                || field.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter)))
        {
            self.search_at = None;
            let query = self.search.trim().to_string();
            if query.is_empty() {
                if self.page.kind == "search" {
                    self.back(host);
                }
            } else {
                self.navigate(
                    host,
                    Page {
                        query,
                        ..Page::new("search", "Search")
                    },
                );
            }
        }
        if hit(
            ui,
            bounds(search.right() + 3., 5., 38., 36.),
            "commands",
            "Commands (Ctrl+K)",
        )
        .on_hover_text("Commands  Ctrl+K")
        .clicked()
            || commands
        {
            self.dialog = Dialog::Commands;
            self.commands.clear();
            self.command_at = None;
            self.matches = Value::Null;
            self.command_index = 0;
            self.focus_command = true;
        }
        ui.painter().text(
            pos2(search.right() + 22., 23.),
            Align2::CENTER_CENTER,
            ">_",
            FontId::monospace(15.),
            fg(ui),
        );
        self.sidebar(ui, host, prefs, nav);
        let body = bounds(nav, 46., r.width() - nav, r.height() - 46.);
        ui.painter().rect_filled(
            body,
            CornerRadius {
                nw: 10,
                ..Default::default()
            },
            ui.visuals().panel_fill,
        );
        let pad = if body.width() < 650. { 14. } else { 26. };
        let x = nav + pad;
        let w = body.width() - 2. * pad;
        let title = bounds(x, 46., w - 128., 69.);
        text_line(ui, title, &self.page.title, heading(28.), fg(ui));
        let right = x + w;
        if self.offline && w > 540. {
            ui.painter().text(
                pos2(right - 124., 81.),
                Align2::RIGHT_CENTER,
                "Offline",
                FontId::proportional(14.),
                subtle(ui),
            );
        }
        if action_icon(
            ui,
            bounds(right - 113., 63., 36., 36.),
            "refresh",
            "Refresh",
            fg(ui),
        ) || (free && ui.input(|i| i.key_pressed(Key::F5)))
        {
            self.refresh(host);
        }
        if self.navigation.denied && self.page.kind != "downloads" {
            let center = body.center();
            icon(ui, "lock-touch", center - vec2(0., 59.), 44., subtle(ui));
            ui.painter().text(
                center,
                Align2::CENTER_CENTER,
                "You can’t open this library",
                heading(22.),
                fg(ui),
            );
            let buttons = &mut at(
                ui,
                Rect::from_center_size(center + vec2(0., 57.), vec2(252., 36.)),
                "recovery",
            );
            buttons.horizontal(|ui| {
                if ui.add_sized([122., 36.], primary("Switch user")).clicked() {
                    self.dialog = Dialog::Account;
                }
                if ui
                    .add_sized([122., 36.], Button::new("Downloads"))
                    .clicked()
                {
                    self.navigate(host, Page::new("downloads", "Downloads"));
                }
            });
            self.dialog(ui, host, prefs, account);
            return;
        }
        if matches!(
            self.page.kind.as_str(),
            "home"
                | "resume"
                | "favorites"
                | "next_up"
                | "recent"
                | "search"
                | "children"
                | "watchlist"
                | "collections"
                | "playlists"
        ) {
            for (list, glyph, label) in [(false, "grid", "Grid"), (true, "list", "List")] {
                let rect = bounds(right - if list { 34. } else { 68. }, 64., 34., 34.);
                if list == prefs.list {
                    ui.painter().rect_filled(rect, 4, soft(ui));
                    ui.painter().hline(
                        rect.x_range().shrink(3.),
                        rect.bottom() - 2.,
                        Stroke::new(2_f32, key(ui)),
                    );
                }
                if action_icon(
                    ui,
                    rect,
                    glyph,
                    label,
                    if list == prefs.list { key(ui) } else { fg(ui) },
                ) {
                    prefs.list = list;
                }
            }
        }
        let view = &mut at(ui, bounds(x, 115., w, r.height() - 115.), "content");
        let id = (
            self.page.kind.clone(),
            self.page.id().to_string(),
            self.page.query.clone(),
        );
        let scroll = ScrollArea::vertical()
            .id_salt(&id)
            .vertical_scroll_offset(self.page.scroll)
            .show(view, |ui| {
                ui.set_width(w);
                ui.spacing_mut().item_spacing.y = 0.;
                match self.page.kind.as_str() {
                    "home" => self.home(ui, host, prefs),
                    "details" => self.details(ui, host),
                    "downloads" => self.downloads(ui, host),
                    "live" => self.tv.show(ui, host, prefs.reduced),
                    "together" => self.together(ui, host),
                    _ => self.results(ui, host, prefs),
                }
                ui.add_space(24.);
            });
        if id.0 == self.page.kind && id.1 == self.page.id() && id.2 == self.page.query {
            self.page.scroll = scroll.state.offset.y;
        }
        self.dialog(ui, host, prefs, account);
    }
}
