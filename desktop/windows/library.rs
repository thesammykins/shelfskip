use super::*;
use art::Artwork;
use navigation::{Navigation, SORT};
use std::{path::Path, sync::Arc};

mod catalogue;
mod describe;
mod live;
mod navigation;
pub(super) mod panels;
mod shortcuts;

#[derive(Clone, Default)]
struct Page {
    kind: String,
    title: String,
    item: Value,
    query: String,
    order: usize,
    unwatched: bool,
    filters: Value,
    filters_open: bool,
    downloaded: bool,
    facet_choices: Value,
    facet_request: Option<u64>,
    data: Arc<Value>,
    offset: u64,
    since: f64,
    scroll: f32,
    version: Option<String>,
    file_details: bool,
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

/// Something the palette can do on the player.
pub struct Row {
    pub id: String,
    pub label: String,
    pub hint: String,
    pub words: String,
    pub glyph: &'static str,
}

#[derive(Default, Clone)]
enum Dialog {
    #[default]
    Closed,
    Settings,
    Home,
    Libraries,
    Playback,
    Accessibility,
    Commands,
    Describe,
    Cast,
    Casting {
        play: Value,
        device: String,
    },
    CastCancelling(String),
    CastFailed {
        play: Value,
        message: String,
    },
    Shortcuts,
    Account,
    Setup,
    Sources,
    Plan,
    Playlist(Value),
    NewPlaylist {
        action: Value,
        name: String,
    },
    DeletePlaylist(Value),
    Remove(Value),
    RemoveReady(Value),
    More(Value),
    Move(String),
}

#[derive(Clone, Copy)]
enum CastOpener {
    Title,
    Commands,
}

#[derive(Default)]
pub struct Library {
    viewer: Value,
    editor: shortcuts::Editor,
    // Pages left with Back, for Forward.
    ahead: Vec<Page>,
    // Alt+Up or Alt+Down waiting for the focused sidebar row. True is up.
    moving: Option<bool>,
    // How many icons the title row had room for. The rest are in its … menu.
    title_row: usize,
    // Whether the party form is asking to join (true) or host (false).
    party_form: Option<bool>,
    sources: Value,
    pairs: Vec<Value>,
    home: Arc<Value>,
    undo_resume: Option<(u64, f64)>,
    shelves: Value,
    shelves_pending: bool,
    shelves_edit: bool,
    home_since: f64,
    offline: bool,
    page: Page,
    back: Vec<Page>,
    photos: Artwork,
    request: u64,
    collection_editable: bool,
    collection_checked: bool,
    collection_request: u64,
    pending: bool,
    search: String,
    focus_search: bool,
    focus_content: bool,
    search_at: Option<f64>,
    dialog: Dialog,
    describe: describe::Describe,
    // None while the player (including PiP) owns Cast discovery.
    pub cast: Option<Value>,
    cast_opener: Option<CastOpener>,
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
    plan_for: Value,
    plan_quality: &'static str,
    plan_since: f64,
    downloads: Value,
    downloads_since: f64,
    selected_downloads: std::collections::BTreeSet<(String, String)>,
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
    fn request_facets(&mut self, host: &mut Host) {
        self.page.facet_request = Some(self.request);
        host.send(json!({"action":"library_choices","id":self.page.id(),"request":self.request}));
    }

    fn can_remove_resume(&self, item: &Value) -> bool {
        let id = &item["id"];
        array(&self.home["resume"])
            .iter()
            .any(|row| row["id"] == *id)
            || self.page.kind == "resume"
                && array(&self.page.data["items"])
                    .iter()
                    .any(|row| row["id"] == *id)
    }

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
            if p.downloaded && p.offset == 0 {
                host.send(json!({"action":"downloads"}));
            }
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
                self.tv.refresh(host);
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
                json!({"action":"page","kind":p.kind,"id":p.item["id"],"offset":p.offset,"query":p.query,"groups":p.kind=="search","order":SORT[p.order].0,"unwatched":p.unwatched,"filters":p.filters})
            }
        };
        action["request"] = self.request.into();
        self.pending = true;
        self.photos.cancel_pending();
        host.send(action);
        if !self.collection_checked
            && matches!(
                string(&self.page.item["kind"]),
                "Movie" | "Series" | "Collection"
            )
        {
            self.collection_checked = true;
            self.collection_request = self.request;
            host.send(json!({"action":"collection_access","id":self.page.id(),"request":{"page":self.request,"id":self.page.id()}}));
        }
    }
    fn navigate(&mut self, host: &mut Host, mut page: Page) {
        self.collection_checked = false;
        self.collection_editable = false;
        self.dialog = Dialog::Closed;
        self.selected_downloads.clear();
        self.preview = Value::Null;
        self.hover = None;
        self.previous = Value::Null;
        self.search_at = None;
        self.search.clone_from(&page.query);
        self.focus_content = page.kind == "details";
        self.ahead.clear();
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
        host.send(json!({"action":"leave_spoilers"}));
        self.refresh(host);
    }
    fn back(&mut self, host: &mut Host) {
        self.dialog = Dialog::Closed;
        self.focus_content = false;
        self.search_at = None;
        if let Some(p) = self.back.pop() {
            self.ahead.push(std::mem::replace(&mut self.page, p));
            self.restore_page(host);
        }
        self.search.clone_from(&self.page.query);
    }
    fn restore_page(&mut self, host: &mut Host) {
        self.collection_editable = false;
        self.collection_checked = false;
        host.send(json!({"action":"leave_spoilers"}));
        let page = &mut self.page;
        page.facet_request = None;
        if page.data["hide_spoilers"].is_boolean() {
            page.data = Arc::default();
        }
        if page.item["kind"] == "Library"
            && !page.data.is_null()
            && page.order == self.navigation.sort(page.id())
        {
            // Going back while a page was loading cancels that request. The next
            // encounter with the end of this grid should ask for it again.
            if page.data["next"].as_u64() == Some(page.offset) {
                page.offset = page.offset.saturating_sub(1);
            }
            self.pending = false;
            self.request += 1;
            host.send(json!({"action":"stop_page_retries"}));
            if page.facet_choices.is_null() {
                self.request_facets(host);
            }
        } else {
            self.refresh(host);
        }
    }
    fn forward(&mut self, host: &mut Host) {
        self.focus_content = false;
        if let Some(p) = self.ahead.pop() {
            self.back.push(std::mem::replace(&mut self.page, p));
            self.restore_page(host);
        }
        self.search.clone_from(&self.page.query);
    }
    /// Takes the key for a browsing action, before a text field can use it.
    fn pressed(&self, ctx: &Context, host: &Host) -> Option<&'static str> {
        let events = ctx.input(|i| i.events.clone());
        let (index, id) = keys::presses(&events).into_iter().find_map(|p| {
            let action = host.shortcuts().find(false, &p.chord)?;
            (!p.repeat).then_some((p.index, action.id))
        })?;
        ctx.input_mut(|i| {
            if index < i.events.len() {
                i.events.remove(index);
            }
        });
        Some(id)
    }
    pub fn on_title_page(&self) -> bool {
        self.page.kind == "details"
    }
    pub fn opening_blocked(&self, error: bool) -> bool {
        (error && self.home.is_null())
            || self.navigation.denied
            || self.page.kind != "home"
            || !matches!(self.dialog, Dialog::Closed | Dialog::Setup)
    }
    /// Whether a Shelfskip party and a SyncPlay group are on.
    pub fn sharing(&self) -> (bool, bool) {
        (self.party["active"] == true, !self.group.is_null())
    }
    fn cast_receivers(&self) -> impl Iterator<Item = (&str, &str)> {
        self.cast
            .iter()
            .flat_map(|cast| array(&cast["receivers"]))
            .filter_map(|row| {
                let id = row["id"].as_str().filter(|id| !id.is_empty())?;
                let name = row["name"]
                    .as_str()
                    .filter(|name| !name.trim().is_empty())?;
                Some((id, name))
            })
    }
    fn can_cast_title(&self) -> bool {
        self.can_search_title() && self.cast_receivers().next().is_some()
    }
    fn can_search_title(&self) -> bool {
        let item = &self.page.data["item"];
        self.cast.is_some()
            && self.on_title_page()
            && !self.navigation.denied
            && self.sharing() == (false, false)
            && matches!(item["kind"].as_str(), Some("Movie" | "Episode"))
            && !string(&item["id"]).is_empty()
            && array(&self.page.data["versions"])
                .iter()
                .any(|v| v["playable"] != false)
    }
    fn start_cast(&mut self, host: &mut Host, receiver: &str, device: String) {
        if !self.can_cast_title() || !self.cast_receivers().any(|(id, _)| id == receiver) {
            return;
        }
        let id = &self.page.data["item"]["id"];
        let play = json!({"action":"play","id":id,"version":self.page.chosen_copy(id)});
        let mut cast = play.clone();
        cast["receiver"] = json!(receiver);
        self.dialog = Dialog::Casting { play, device };
        host.send(cast);
    }
    pub fn cast_opening(&mut self) -> bool {
        match self.dialog {
            // Stop is already queued. A receiver can become ready before the
            // host processes it; don't show a player for that attempt.
            Dialog::CastCancelling(_) => return false,
            Dialog::Cast | Dialog::Casting { .. } | Dialog::CastFailed { .. } => {
                self.dialog = Dialog::Closed;
            }
            _ => {}
        }
        true
    }
    pub fn cast_closed(&mut self) {
        if matches!(
            self.dialog,
            Dialog::Casting { .. } | Dialog::CastCancelling(_)
        ) {
            self.dialog = Dialog::Closed;
        }
    }
    fn cast_failed(&mut self, id: &str, message: &str) {
        self.dialog = match &self.dialog {
            Dialog::Casting { play, .. } if play["id"] == id => Dialog::CastFailed {
                play: play.clone(),
                message: message.to_owned(),
            },
            Dialog::CastCancelling(cancelled) if cancelled == id => Dialog::Closed,
            _ => return,
        };
    }
    pub fn ask_to_pause(&self, host: &mut Host) {
        let sequence = &self.party["timeline"]["sequence"];
        host.send(
            json!({"action":"party_action","sequence":sequence,"name":"request","value":true}),
        );
    }
    pub fn reset_commands(&mut self) {
        self.commands.clear();
        self.command_at = None;
        self.matches = Value::Null;
        self.command_index = 0;
        self.focus_command = true;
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
        self.dialog = Dialog::Plan;
        self.plan_for = id;
        self.plan_quality = "";
        self.request_plan(host);
    }
    fn request_plan(&mut self, host: &mut Host) {
        self.plan = Value::Null;
        let id = &self.plan_for;
        host.send(json!({"action":"plan", "id":id, "version":self.page.chosen_copy(id), "quality":(!self.plan_quality.is_empty()).then_some(self.plan_quality)}));
    }
    // The player covers the library, so finished pictures are collected here.
    pub fn still(
        &mut self,
        ui: &Ui,
        host: &mut Host,
        item: &Value,
        size: Vec2,
    ) -> Option<TextureHandle> {
        self.photos.drain(ui.ctx());
        self.photos.episode_still(ui, host, item, size)
    }
    pub fn failed(&mut self, ctx: &Context, host: &mut Host, e: &Value) -> bool {
        if self.tv.failed(e) {
            return true;
        }
        if e["action"] == "library_choices" {
            if self.page.facet_request.is_some() && self.page.facet_request == e["request"].as_u64()
            {
                self.page.facet_request = None;
                self.page.facet_choices = json!(false);
            }
            return true;
        }
        if e["action"] == "stop" && matches!(self.dialog, Dialog::CastCancelling(_)) {
            self.dialog = Dialog::Closed;
        }
        if matches!(
            string(&e["action"]),
            "home_shelves"
                | "home_shelf_visibility"
                | "home_shelf_move"
                | "home_shelf_style"
                | "home_shelf_limit"
                | "home_shelf_sort"
                | "unpin_home_view"
                | "reset_home_shelves"
                | "undo_home_shelf_reset"
        ) {
            self.shelves_pending = false;
            self.shelves_edit = false;
        }
        if e["action"] == "art" {
            self.photos.failed(number(&e["request"]));
            return true;
        }
        if e["action"] == "plan" && matches!(self.dialog, Dialog::Plan) {
            self.dialog = Dialog::Closed;
        }
        if matches!(string(&e["action"]), "page" | "details" | "home") {
            if self.navigation.denied && e["revocation"] != true {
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
                announce(ctx, "You can’t open this library");
                let page = if self.page.kind == "downloads" {
                    self.navigation.replacement = None;
                    Page::new("downloads", "Downloads")
                } else if self.navigation.replacement.is_some() {
                    Page {
                        kind: self.page.kind.clone(),
                        query: self.page.query.clone(),
                        order: self.page.order,
                        unwatched: self.page.unwatched,
                        ..Page::default()
                    }
                } else {
                    Page::new("home", "Home")
                };
                *self = Self {
                    viewer: self.viewer.take(),
                    navigation: std::mem::take(&mut self.navigation),
                    request: self.request,
                    page,
                    downloads: self.downloads.take(),
                    downloads_since: self.downloads_since,
                    unsynced: std::mem::take(&mut self.unsynced),
                    party: self.party.take(),
                    group: self.group.take(),
                    ..Self::default()
                };
                // Paired Home can still deliver the authorised half on this request.
                // A failed subpage needs a new Home read, never its own old title.
                if (self.viewer["paired"] == true || e["healthy_sources"] == true)
                    && e["action"] != "home"
                    && self.page.kind == "home"
                    && self.navigation.replacement.is_none()
                {
                    self.refresh(host);
                }
                return true;
            }
            if !current {
                return true;
            }
            if e["request"].is_string() {
                if self.matches.is_null() || self.matches["cached"] == true {
                    announce(ctx, "Couldn’t search the server");
                }
                if self.matches.is_null() {
                    self.matches = Value::Bool(false);
                } else if self.matches["cached"] == true {
                    self.matches["cached"] = false.into();
                }
                return true;
            }
            self.pending = false;
            if e["reason"] == "unavailable" && !self.page.data.is_null() {
                if !self.offline {
                    announce(ctx, "Offline. Showing saved results.");
                }
                self.offline = true;
                return true;
            }
        }
        false
    }
    pub fn receive(&mut self, ctx: &Context, host: &mut Host, e: Value) {
        match string(&e["event"]) {
            "art" => self.photos.receive(ctx, &e),
            "describe_allowed" | "describe" | "describe_saved" => self.describe_event(e),
            "collection_access"
                if e["request"]["page"] == self.collection_request
                    && e["id"] == self.page.item["id"]
                    && e["request"]["id"] == e["id"] =>
            {
                self.collection_editable = e["editable"] == true;
            }
            "library_choices" => {
                if self.page.facet_request.is_some()
                    && self.page.facet_request == e["request"].as_u64()
                {
                    self.page.facet_request = None;
                    self.page.facet_choices = e["choices"].clone();
                }
            }
            "playlist_choices" | "playlist_entries" | "playlist_remove" | "playlist_move"
                if e["request"]["page"] == self.request =>
            {
                let mut e = e;
                if matches!(string(&e["event"]), "playlist_remove" | "playlist_move") {
                    self.page.offset = 0;
                    self.refresh(host);
                    e["request"]["page"] = json!(self.request);
                }
                self.dialog = Dialog::Playlist(e);
            }
            "playlist_add" => announce(
                ctx,
                if e["collection"] == true {
                    "Added to collection"
                } else {
                    "Added to playlist"
                },
            ),
            "playlist_create" => announce(
                ctx,
                if e["collection"] == true {
                    "Collection created"
                } else {
                    "Playlist created"
                },
            ),
            "home_view_pinned" if e["scope"] == self.viewer["scope"] => announce(ctx, "View pinned to Home"),
            "playlist_delete" => {
                if e["request"]["page"] == self.request {
                    self.navigate(
                        host,
                        if e["collection"] == true {
                            Page::new("collections", "Collections")
                        } else {
                            Page::new("playlists", "Playlists")
                        },
                    );
                }
                announce(
                    ctx,
                    if e["collection"] == true {
                        "Collection deleted"
                    } else {
                        "Playlist deleted"
                    },
                );
            }
            "cast_failed" => {
                if let Some(id) = e["id"].as_str() {
                    self.cast_failed(id, string(&e["message"]));
                }
            }
            "home_shelves" if !self.navigation.denied && e["scope"] == self.viewer["scope"] => {
                self.shelves = e;
                self.shelves_pending = false;
                if std::mem::take(&mut self.shelves_edit) && self.page.kind == "home" {
                    self.refresh(host);
                }
            }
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
                // A palette search, from browsing or from the player. Opening the
                // palette clears the last one.
                if e["request"].is_string() {
                    if self.matches.is_null() {
                        self.matches_since = elapsed(ctx);
                    }
                    self.matches = e;
                    return;
                }
                self.pending = e["cached"] == true;
                if !self.pending
                    && self.page.item["kind"] == "Library"
                    && self.page.facet_choices.is_null()
                    && self.page.facet_request.is_none()
                {
                    self.request_facets(host);
                }
                if self.pending && self.page.offset > 0 && self.page.item["kind"] == "Library" {
                    return;
                }
                if !self.pending && self.offline {
                    self.photos.reconnected();
                    self.offline = false;
                }
                let mut data = e["data"].clone();
                if e["replacement"] == true {
                    self.page.offset = 0;
                    if data["library"]["kind"] == "Library" {
                        self.page.item = data["library"].clone();
                        self.page.title = string(&self.page.item["title"]).into();
                    } else if let Some((_, title, _)) = SECTIONS.iter().find(|s| s.0 == self.page.kind) {
                        self.page.title = (*title).into();
                    }
                }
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
                    if self.page.item["kind"] == "Library" {
                        let mut seen: std::collections::HashSet<_> = prior
                            .iter()
                            .filter_map(|item| item["id"].as_str())
                            .map(str::to_owned)
                            .collect();
                        items.retain(|item| {
                            item["id"]
                                .as_str()
                                .is_some_and(|id| seen.insert(id.to_owned()))
                        });
                        items.splice(..0, prior.iter().cloned());
                    } else {
                        items.splice(..0, prior.iter().take(self.page.offset as usize).cloned());
                    }
                    if let Some(groups) = self.page.data.get("groups") {
                        data["groups"] = groups.clone();
                    }
                }
                if self.page.data.is_null() {
                    self.page.since = elapsed(ctx);
                }
                self.page.data = Arc::new(data);
                if e["event"] == "home" {
                    if !self.shelves_pending
                        && self.page.data["shelves"]["scope"] == self.viewer["scope"]
                    {
                        self.shelves = self.page.data["shelves"].clone();
                    }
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
            "changed" => {
                if e["removed_from_resume"] == true {
                    self.undo_resume = e["undo_resume"]
                        .as_u64()
                        .map(|undo| (undo, elapsed(ctx) + 8.));
                    let remove = |data: &mut Arc<Value>, key| {
                        let data = Arc::make_mut(data);
                        if let Some(rows) = data[key].as_array_mut() {
                            rows.retain(|row| row["id"] != e["id"]);
                        }
                        if key == "resume"
                            && let Some(rows) = data["rows"].as_array_mut()
                        {
                            for row in rows.iter_mut().filter(|row| row["id"] == "resume") {
                                if let Some(items) = row["items"].as_array_mut() {
                                    items.retain(|item| item["id"] != e["id"]);
                                }
                            }
                        }
                    };
                    remove(&mut self.home, "resume");
                    for page in std::iter::once(&mut self.page)
                        .chain(&mut self.back)
                        .chain(&mut self.ahead)
                    {
                        match page.kind.as_str() {
                            "home" => remove(&mut page.data, "resume"),
                            "resume" => remove(&mut page.data, "items"),
                            _ => {}
                        }
                    }
                }
                self.refresh(host);
            }
            "plan"
                if matches!(self.dialog, Dialog::Plan)
                    && (self.plan_quality.is_empty() || e["quality"] == self.plan_quality) =>
            {
                self.plan_quality = match string(&e["quality"]) {
                    "full_hd" => "full_hd",
                    "hd" => "hd",
                    _ => "original",
                };
                self.plan = e;
                self.plan_since = elapsed(ctx);
            }
            "downloads" => {
                if self.downloads.is_null() {
                    self.downloads_since = elapsed(ctx);
                }
                let ready: std::collections::HashSet<_> = array(&e["items"]).iter()
                    .filter(|t| t["state"] == "Ready")
                    .map(|t| (string(&t["key"]), string(&t["generation"]))).collect();
                self.selected_downloads.retain(|(key, generation)| ready.contains(&(key.as_str(), generation.as_str())));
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
            "channel_pin" => {
                self.tv.receive(ctx, e);
                if self.page.kind == "home" && !self.navigation.denied {
                    self.refresh(host);
                }
            }
            "navigation_libraries" if !self.navigation.denied
                && self.home["navigation_scope"].is_string()
                && e["libraries"].is_array() =>
            {
                Arc::make_mut(&mut self.home)["navigation_libraries"] = e["libraries"].clone();
            }
            "channels" | "guide" | "guide_booked" | "preview" | "bookings" | "saved_recordings"
            | "recording" | "record_conflict" => self.tv.receive(ctx, e),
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
        if !self.navigation.denied {
            let pins = array(&self.home["navigation_libraries"])
                .iter()
                .filter_map(|library| {
                    let id = library["id"].as_str().filter(|id| !id.is_empty())?;
                    let label = string(&library["title"]);
                    let glyph = if label.to_lowercase().contains("show") {
                        "shows"
                    } else {
                        "movies"
                    };
                    Some((format!("pin:{id}"), label.to_owned(), glyph, Page::item("children", library)))
                });
            let after_home = items.iter().position(|(id, ..)| id == "home").map_or(0, |i| i + 1);
            items.splice(after_home..after_home, pins);
        }
        items
    }
    fn reorder(&mut self, id: &str, to: usize) {
        let entries = self.entries();
        let Some(from) = entries.iter().position(|entry| entry.0 == id) else {
            return;
        };
        if id.starts_with("pin:") || to >= entries.len() {
            return;
        }
        let target = if to > from {
            entries[to..].iter().find(|entry| !entry.0.starts_with("pin:"))
        } else {
            entries[..=to].iter().rev().find(|entry| !entry.0.starts_with("pin:"))
        };
        let Some(target) = target.map(|entry| entry.0.clone()) else {
            return;
        };
        let mut order: Vec<_> = entries.into_iter().map(|v| v.0).filter(|id| !id.starts_with("pin:")).collect();
        let Some(to) = order.iter().position(|entry| *entry == target) else {
            return;
        };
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
            if expanded {
                "Collapse navigation"
            } else {
                "Expand navigation"
            },
            fg(ui),
        ) {
            prefs.collapsed = !prefs.collapsed;
        }
        let area = &mut at(ui, bounds(0., 89., width, h - 154.), "nav");
        let scroll = ScrollArea::vertical().show(area, |ui| {
            ui.spacing_mut().item_spacing.y = 2.;
            let default_order = self.navigation.order.is_empty();
            let pin_count = if self.navigation.denied { 0 } else { array(&self.home["navigation_libraries"]).iter().filter(|row| row["id"].as_str().is_some_and(|id| !id.is_empty())).count() };
            for (index, (id, name, glyph, page)) in self.entries().into_iter().enumerate() {
                if id == "watchlist" && !prefs.show_watchlist {
                    continue;
                }
                if index == 6 + pin_count && expanded && default_order {
                    let (r, _) = ui.allocate_exact_size(vec2(width, 39.), Sense::hover());
                    read_line(
                        ui,
                        r.shrink2(vec2(16., 0.)),
                        "Library",
                        heading(13.),
                        subtle(ui),
                    );
                }
                // Library count and order belong to the viewer. Avoid drawing
                // working buttons in slots where server libraries will appear.
                if index == 6 + pin_count && default_order || index == 0 && !default_order {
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
                        row.max - vec2(if expanded && !id.starts_with("pin:") { 34. } else { 0. }, 0.),
                    ),
                    ("nav", &id),
                    &name,
                );
                selected(&response, active);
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
                if !self.navigation.denied && !id.starts_with("pin:") && response.has_focus() {
                    if moved == Some(response.id) {
                        response.scroll_to_me(None);
                        announce(ui.ctx(), format!("{name}, position {}", index + 1));
                    }
                    if let Some(up) = self.moving.take() {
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
                if self.navigation.denied || id.starts_with("pin:") {
                    continue;
                }
                let handle = bounds(width - 40., row.top(), 34., row.height());
                let drag = ui
                    .interact(handle, ui.id().with(("move", &id)), Sense::click_and_drag())
                    .on_hover_cursor(CursorIcon::Grab);
                drag.widget_info(|| {
                    WidgetInfo::labeled(WidgetType::Button, true, format!("Move {name}"))
                });
                if ui.rect_contains_pointer(row)
                    || response.has_focus()
                    || drag.has_focus()
                    || self.drag.is_some()
                {
                    icon(ui, "handle", handle.center(), 15., subtle(ui));
                }
                if drag.has_focus() {
                    ui.painter().rect_stroke(
                        handle,
                        5,
                        Stroke::new(2_f32, key(ui)),
                        StrokeKind::Inside,
                    );
                }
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
        edges::scroll(area, &scroll, 1);
        scroll_names(ui.ctx(), scroll.id, "Navigation");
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
                &format!("Account, {name}, {}", string(&self.viewer["provider"])),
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
        let ctx = ui.ctx().clone();
        let page = ui.id().with("library page");
        ctx.accesskit_node_builder(page, |node| {
            node.set_role(accesskit::Role::GenericContainer)
        });
        if matches!(self.dialog, Dialog::Cast) && !self.can_cast_title() {
            self.dialog = Dialog::Closed;
        }
        let return_to = if matches!(self.dialog, Dialog::Closed) {
            self.cast_opener.take()
        } else {
            None
        };
        // AccessKit 0.28 removes the entire old subtree when leaving the library.
        // Its caption and Commands IDs must not also belong to the player.
        let mut content = at(ui, ui.max_rect(), "catalogue");
        ctx.with_accessibility_parent(page, || {
            self.show_page(&mut content, host, prefs, return_to, false);
        });
        if !matches!(self.dialog, Dialog::Closed) {
            ctx.accesskit_node_builder(page, |node| node.set_hidden());
        }
        self.dialog(ui, host, prefs, account);
        if let Some((undo, until)) = self.undo_resume
            && matches!(self.dialog, Dialog::Closed)
            && elapsed(&ctx) < until
        {
            Area::new(Id::new("undo resume"))
                .anchor(Align2::CENTER_BOTTOM, vec2(0., -24.))
                .order(eframe::egui::Order::Foreground)
                .show(&ctx, |ui| {
                    Frame::popup(ui.style()).show(ui, |ui| {
                        ui.horizontal(|ui| {
                            ui.label("Removed from Continue Watching on this device");
                            if ui.button("Undo").clicked() {
                                host.send(json!({"action":"undo_resume","undo":undo}));
                                self.undo_resume = None;
                            }
                        });
                    });
                });
            ctx.request_repaint_after(std::time::Duration::from_secs_f64(
                (until - elapsed(&ctx)).max(0.),
            ));
        }
    }

    pub fn show_opening(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        prefs: &mut Preferences,
        opening: &mut opening::Opening,
    ) -> bool {
        // Use the real Home layout and artwork. The catalogue is inert and the
        // second-provider dialog is kept intact until the opening is over.
        let ctx = ui.ctx().clone();
        let page = ui.id().with("library page");
        ctx.accesskit_node_builder(page, |node| {
            node.set_role(accesskit::Role::GenericContainer);
            node.set_hidden();
        });
        self.photos.begin_arrival_frame();
        let mut content = at(ui, ui.max_rect(), "catalogue");
        content.disable();
        content.set_opacity(1.);
        ctx.with_accessibility_parent(page, || {
            self.show_page(&mut content, host, prefs, None, true);
        });
        let art = self.photos.finish_arrival_frame();
        opening.show(ui, prefs.reduced, Some((&self.home, &mut self.photos, host, art)))
    }

    fn show_page(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        prefs: &mut Preferences,
        return_to: Option<CastOpener>,
        opening: bool,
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
        if !matches!(self.dialog, Dialog::Shortcuts) {
            self.close_shortcuts();
        }
        if !opening {
            self.capture_keys(ui.ctx(), host);
        }
        let no_popup = !Popup::is_any_open(ui.ctx());
        let free = !opening && matches!(self.dialog, Dialog::Closed) && no_popup;
        let pressed = if free {
            self.pressed(ui.ctx(), host)
        } else if matches!(self.dialog, Dialog::Commands)
            && no_popup
            && Self::take_commands_shortcut(ui.ctx(), host, false)
        {
            Some("shortcuts")
        } else {
            None
        };
        self.moving = pressed
            .filter(|id| matches!(*id, "sidebar_up" | "sidebar_down"))
            .map(|id| id == "sidebar_up");
        let hint = |id: &str, host: &Host| host.shortcuts().label(id).unwrap_or_default();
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
        if !opening {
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
        }
        if action_icon(ui, bounds(5., 5., 38., 36.), "back", "Back", fg(ui))
            || (free
                && ui.input_mut(|i| {
                    i.pointer.button_clicked(PointerButton::Extra1) || i.key_pressed(Key::Escape)
                }))
            || pressed == Some("back")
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
        let commands = pressed == Some("commands");
        if pressed == Some("forward")
            || (free && ui.input_mut(|i| i.pointer.button_clicked(PointerButton::Extra2)))
        {
            self.forward(host);
        }
        let field = ui.put(
            search.shrink2(vec2(32., 3.)),
            TextEdit::singleline(&mut self.search)
                .frame(false)
                .interactive(!self.navigation.denied)
                .hint_text("Search")
                .id_salt("query")
                .desired_width(f32::INFINITY),
        );
        name(&field, "Search library");
        if self.navigation.denied {
            ui.ctx()
                .accesskit_node_builder(field.id, |node| node.set_disabled());
        }
        if !self.navigation.denied && self.search.is_empty() && search.width() > 230. {
            text_line(
                ui,
                bounds(search.right() - 50., 7., 48., 32.),
                &hint("search", host),
                FontId::proportional(12.),
                subtle(ui),
            );
        }
        if free
            && !self.navigation.denied
            && (std::mem::take(&mut self.focus_search) || pressed == Some("search"))
        {
            field.request_focus();
        }
        if pressed == Some("settings") {
            self.dialog = Dialog::Settings;
        }
        if pressed == Some("shortcuts") {
            self.edit_shortcuts(None);
            self.dialog = Dialog::Shortcuts;
        }
        if field.changed() {
            self.search_at = Some(elapsed(ui.ctx()) + 0.32);
        }
        let submitted = field.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
        if free
            && !self.navigation.denied
            && (self.search_at.is_some_and(|t| elapsed(ui.ctx()) >= t) || submitted)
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
                self.focus_content = submitted;
            }
        }
        let key = hint("commands", host);
        let commands_button = hit(
            ui,
            bounds(search.right() + 3., 5., 38., 36.),
            "commands",
            &format!("Commands ({key})"),
        )
        .on_hover_text(format!("Commands  {key}"));
        let return_to_cast = matches!(return_to, Some(CastOpener::Title)) && self.can_cast_title();
        // Discovery or loss of the last receiver can leave no Cast button to focus.
        if return_to.is_some() && !return_to_cast {
            commands_button.request_focus();
        }
        if commands_button.clicked() || commands {
            self.dialog = Dialog::Commands;
            self.reset_commands();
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
        let title = bounds(x, 46., w - 80., 69.);
        read_line(ui, title, &self.page.title, heading(28.), fg(ui));
        if self.describe.allowed && !self.navigation.denied && self.page.kind == "search"
            && (self.page.query.is_empty() || !self.pending && !self.page.data.is_null()
                && array(&self.page.data["items"]).is_empty() && array(&self.page.data["groups"]).is_empty())
            && at(ui, bounds(x + (w - 154.).max(0.), 65., 154_f32.min(w), 32.), "describe-title")
                .button("Describe a title").clicked()
        {
            let seed = self.search.chars().take(200).collect();
            self.describe.start(seed);
            self.dialog = Dialog::Describe;
            host.send(json!({"action":"describe","op":"open"}));
        }
        if self.page.kind == "search"
            && !self.pending
            && !self.page.data.is_null()
            && self.search.trim() == self.page.query
            && !self.navigation.denied
        {
            let count =
                array(&self.page.data["items"]).len() + array(&self.page.data["groups"]).len();
            if count == 0
                && std::mem::take(&mut self.focus_content)
                && free
                && reading(ui.ctx())
                && !ui.input(|i| i.key_pressed(Key::Tab))
            {
                field.request_focus();
            }
            ui.ctx()
                .accesskit_node_builder(ui.id().with("search results"), |node| {
                    let noun = if count == 1 { "result" } else { "results" };
                    node.set_role(accesskit::Role::Status);
                    node.set_live(accesskit::Live::Polite);
                    node.set_label(format!("{count} {noun} for {}", self.page.query));
                });
        }
        let right = x + w;
        if self.offline && w > 540. {
            ui.painter().text(
                pos2(right, 81.),
                Align2::RIGHT_CENTER,
                "Offline",
                FontId::proportional(14.),
                subtle(ui),
            );
        }
        if pressed == Some("refresh") {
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
            return;
        }
        let view = &mut at(ui, bounds(x, 115., w, r.height() - 115.), "content");
        if !free || field.has_focus() || !reading(ui.ctx()) || ui.input(|i| i.key_pressed(Key::Tab))
        {
            self.focus_content = false;
        }
        let id = (
            self.page.kind.clone(),
            self.page.id().to_string(),
            self.page.query.clone(),
        );
        let scroll = ScrollArea::vertical()
            .id_salt(&id)
            .vertical_scroll_offset(self.page.scroll)
            .scroll_source(if opening { scroll_area::ScrollSource::NONE } else { scroll_area::ScrollSource::ALL })
            .show(view, |ui| {
                ui.set_width(w);
                ui.spacing_mut().item_spacing.y = 0.;
                match self.page.kind.as_str() {
                    "home" => self.home(ui, host, prefs),
                    "details" => self.details(ui, host, return_to_cast),
                    "downloads" => self.downloads(ui, host),
                    "live" => self.tv.show(ui, host, prefs.reduced, &mut self.photos),
                    "together" => self.together(ui, host),
                    _ => self.results(ui, host, prefs),
                }
                ui.add_space(24.);
            });
        edges::scroll(view, &scroll, 1);
        scroll_names(ui.ctx(), scroll.id, &self.page.title);
        if id.0 == self.page.kind && id.1 == self.page.id() && id.2 == self.page.query {
            self.page.scroll = scroll.state.offset.y;
        }
    }
}
