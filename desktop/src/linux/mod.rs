mod catalogue;
mod display;
mod home_settings;
mod media;
mod panels;
mod pip;
mod player;
mod rail;
mod shortcuts;
mod up_next;
mod video;
mod widgets;

use adw::prelude::*;
use anyhow::{Context, Result};
use gtk::{Align, gdk, gio, glib, glib::Propagation};
use serde_json::{Value, json};
use shelfskip_desktop::host::Host;
use std::{
    cell::{Cell, RefCell},
    collections::{HashMap, HashSet},
    path::PathBuf,
    rc::Rc,
    sync::mpsc,
    time::{Duration, Instant},
};
use widgets::*;

fn s(v: &Value) -> &str {
    v.as_str().unwrap_or_default()
}
fn n(v: &Value) -> u64 {
    v.as_u64().unwrap_or_default()
}
fn list(v: &Value) -> &[Value] {
    v.as_array().map_or(&[], Vec::as_slice)
}
fn go(kind: &str) -> Value {
    match kind {
        "home" | "downloads" | "channels" | "bookings" => json!({"action":kind}),
        _ => json!({"action":"page","kind":kind}),
    }
}
fn open(item: &Value) -> Value {
    let mut m = match s(&item["kind"]) {
        "Movie" | "Episode" => json!({"action":"details","library":item["library"]}),
        _ => go("children"),
    };
    m["id"] = item["id"].clone();
    m["item"] = item.clone();
    m
}
#[derive(Clone)]
struct Bus(mpsc::Sender<Value>);
impl Bus {
    fn send(&self, m: Value) {
        let _ = self.0.send(m);
    }
}

#[derive(serde::Deserialize, serde::Serialize, Default)]
#[serde(default)]
struct Preferences {
    hold: u8,
    reduced: bool,
    passthrough: bool,
    output: shelfskip_desktop::Output,
    list: bool,
    show_watchlist: bool,
    orders: HashMap<String, String>,
    library_shortcuts: HashMap<String, shortcuts::ShortcutLayout>,
}

struct TitleCast {
    play_here: Value,
    receiver: String,
}

struct Ui {
    host: Rc<RefCell<Host>>,
    win: adw::ApplicationWindow,
    toast: adw::ToastOverlay,
    catalogue_error: Option<adw::Toast>,
    head: adw::HeaderBar,
    start: gtk::Box,
    menu: gtk::MenuButton,
    tabs: gtk::Box,
    footer: gtk::Box,
    content: gtk::Box,
    body: gtk::ScrolledWindow,
    launch: catalogue::launch::Launch,
    wall: gtk::Overlay,
    form: gtk::Box,
    remember: gtk::CheckButton,
    bus: Bus,
    rx: mpsc::Receiver<Value>,
    pref: Preferences,
    shortcuts: shortcuts::ShortcutWidgets,
    settings: Value,
    file: PathBuf,
    compact: bool,
    account: Value,
    home: Value,
    route: Value,
    data: Value,
    history: Vec<(Value, f64, Value)>,
    ahead: Vec<(Value, f64, Value)>,
    library_tiles: Option<gtk::Widget>,
    ready_ids: std::collections::HashSet<String>,
    library_offset: Option<u64>,
    library_ready: bool,
    catalogue_replacement: Option<u64>,
    receivers: Value,
    title_cast_button: glib::WeakRef<gtk::Button>,
    title_cast: Option<TitleCast>,
    title_cast_cancelled: bool,
    watching: bool,
    restore: f64,
    generation: u64,
    collection_checked: bool,
    collection_editable: bool,
    art: catalogue::Art,
    carousel: Option<catalogue::Carousel>,
    play: player::Player,
    media: media::Media,
    version: Rc<RefCell<Value>>,
    refresh: Instant,
    dialog: Option<adw::Dialog>,
    update_row: Option<(glib::WeakRef<gtk::Button>, glib::WeakRef<gtk::Label>)>,
    planning: bool,
    // The download being sized, and the programme whose recording choices are open.
    download: Value,
    selected_downloads: Rc<RefCell<std::collections::BTreeSet<(String, String)>>>,
    recording: Value,
    palette: Option<panels::Palette>,
    describe: Option<panels::Describe>,
    keys: Option<panels::Keys>,
    /// The shortcut someone changed last, for a refusal that doesn't name it.
    last_key: String,
    group: Value,
    party: Value,
    season_together: Option<panels::SeasonTogether>,
    live: Value,
    guide_x: Rc<Cell<f64>>,
    guide_open: Value,
    previews: HashMap<usize, Value>,
    loading_previews: HashSet<(usize, usize)>,
    selected: usize,
    library_panel: glib::WeakRef<gtk::Box>,
    folder_label: glib::WeakRef<gtk::Label>,
    clear_artwork: glib::WeakRef<gtk::Button>,
    artwork_choice: glib::WeakRef<gtk::DropDown>,
    home_panel: glib::WeakRef<gtk::Box>,
    home_scale: Option<(Value, glib::WeakRef<gtk::Adjustment>)>,
}

pub fn run() -> Result<()> {
    if std::env::args().nth(1).as_deref() == Some("--check-mpv") {
        println!("{}", shelfskip_desktop::mpv_version()?);
        return Ok(());
    }
    let dirs = directories::ProjectDirs::from("com", "Sammykins", "Shelfskip")
        .context("Missing user directory")?;
    fonts(dirs.cache_dir())?;
    // GTK keeps HDR surfaces behind a debug flag, read once when it starts.
    let debug = std::env::var("GDK_DEBUG").map_or(String::new(), |flags| flags + ",");
    // SAFETY: no other thread has started yet.
    unsafe { std::env::set_var("GDK_DEBUG", debug + "color-mgmt") };
    let app = adw::Application::builder()
        .application_id("com.sammykins.Shelfskip")
        .build();
    app.connect_activate(move |app| {
        if let Some(win) = app.active_window() {
            win.present();
            return;
        }
        match Host::new(dirs.data_local_dir().into(), dirs.cache_dir().into(), None) {
            Ok(host) => Ui::start(app, host, dirs.data_local_dir().join("linux.json")),
            Err(e) => {
                eprintln!("Shelfskip could not open local storage: {e}");
                app.quit()
            }
        }
    });
    app.run();
    Ok(())
}

fn theme(display: &gdk::Display) {
    adw::StyleManager::for_display(display).set_color_scheme(adw::ColorScheme::ForceDark);
    let provider = gtk::CssProvider::new();
    provider.load_from_string(include_str!("style.css"));
    gtk::style_context_add_provider_for_display(
        display,
        &provider,
        gtk::STYLE_PROVIDER_PRIORITY_APPLICATION,
    );
}

impl Ui {
    fn start(app: &adw::Application, host: Host, file: PathBuf) {
        theme(&gdk::Display::default().unwrap());
        let win = adw::ApplicationWindow::builder()
            .application(app)
            .title("Shelfskip")
            .default_width(1160)
            .default_height(745)
            .width_request(365)
            .height_request(390)
            .build();
        win.add_css_class("shelfskip");
        let (tx, rx) = mpsc::channel();
        let bus = Bus(tx);
        let toolbar = adw::ToolbarView::new();
        let toast = adw::ToastOverlay::new();
        let head = adw::HeaderBar::new();
        let start = row(3);
        start.append(&bus.tool("back", "Back", json!({"ui":"back"})));
        start.append(&bus.tool("search", "Search", json!({"ui":"search"})));
        start.append(&bus.tool(
            "utilities-terminal-symbolic",
            "Commands",
            json!({"ui":"palette"}),
        ));
        head.pack_start(&start);
        let menu = gtk::MenuButton::builder()
            .icon_name("open-menu-symbolic")
            .tooltip_text("Menu")
            .build();
        head.pack_end(&menu);
        let tabs = row(3);
        tabs.set_halign(Align::Center);
        let footer = row(0);
        footer.set_halign(Align::Center);
        toolbar.add_top_bar(&head);
        toolbar.add_bottom_bar(&footer);
        let content = col(0);
        let body = scroll(&content);
        let stage = gtk::Overlay::new();
        stage.set_child(Some(&rail::Rail::scroll(&body)));
        let launch = catalogue::launch::Launch::new(&stage);
        toolbar.set_content(Some(&stage));
        let host = Rc::new(RefCell::new(host));
        let closing = Rc::new(Cell::new(false));
        let close_requested = closing.clone();
        win.connect_close_request(move |_| {
            close_requested.set(true);
            Propagation::Stop
        });
        let play = player::Player::new(&bus, &win);
        let media = media::Media::new(bus.clone());
        let root = gtk::Overlay::new();
        // A download can report its last save on either side of the player closing.
        // Keep browsing notices with the catalogue, below the playback controls.
        toast.set_child(Some(&toolbar));
        root.set_child(Some(&toast));
        root.add_overlay(&play.view);
        win.set_content(Some(&root));
        let form = col(14);
        form.set_valign(Align::Center);
        form.set_halign(Align::Center);
        form.set_width_request(305);
        pad(&form, 16, 24);
        let wall = gtk::Overlay::new();
        wall.set_child(Some(&row(0)));
        wall.add_css_class("wall");
        let p = picture();
        wall.add_overlay(&p);
        glib::spawn_future_local(async move {
            if let Ok(Some(pic)) =
                gio::spawn_blocking(|| decode(include_bytes!("../../assets/wall.webp"))).await
            {
                p.set_paintable(Some(&texture(pic)))
            }
        });
        let remember = gtk::CheckButton::with_label("Remember me on this device");
        remember.set_active(true);
        remember.set_halign(Align::Center);
        let mut pref: Preferences = std::fs::read(&file)
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        if !(1..=5).contains(&pref.hold) {
            pref.hold = 3
        }
        if pref.reduced {
            win.settings().set_gtk_enable_animations(false);
        }
        host.borrow_mut()
            .send(json!({"action":"output","output":pref.output,"passthrough":pref.passthrough}));
        host.borrow_mut().send(json!({"action":"player_settings"}));
        let monitor = gio::NetworkMonitor::default();
        let weak = Rc::downgrade(&host);
        let network = move |monitor: &gio::NetworkMonitor| {
            if let Some(host) = weak.upgrade() {
                let unmetered = monitor.is_network_available() && !monitor.is_network_metered();
                host.borrow_mut().send(json!({"action":"artwork_network","unmetered":unmetered}));
            }
        };
        network(&monitor);
        monitor.connect_network_available_notify(network.clone());
        monitor.connect_network_metered_notify(network);
        let mut ui = Self {
            host,
            win,
            toast,
            catalogue_error: None,
            head,
            start,
            menu,
            tabs,
            footer,
            content,
            body,
            launch,
            wall,
            form,
            remember,
            bus,
            rx,
            pref,
            shortcuts: Default::default(),
            settings: Value::Null,
            file,
            compact: false,
            account: Value::Null,
            home: Value::Null,
            route: Value::Null,
            selected_downloads: Default::default(),
            data: Value::Null,
            history: vec![],
            ahead: vec![],
            library_tiles: None,
            ready_ids: Default::default(),
            library_offset: None,
            library_ready: false,
            catalogue_replacement: None,
            receivers: Value::Null,
            title_cast_button: Default::default(),
            title_cast: None,
            title_cast_cancelled: false,
            watching: false,
            restore: 0.,
            generation: 0,
            collection_checked: false,
            collection_editable: false,
            art: Default::default(),
            carousel: None,
            play,
            media,
            version: Default::default(),
            refresh: Instant::now(),
            dialog: None,
            update_row: None,
            planning: false,
            download: Value::Null,
            recording: Value::Null,
            palette: None,
            describe: None,
            keys: None,
            last_key: String::new(),
            group: Value::Null,
            party: Value::Null,
            season_together: None,
            live: Value::Null,
            guide_x: Default::default(),
            guide_open: Value::Null,
            previews: HashMap::new(),
            loading_previews: HashSet::new(),
            selected: 0,
            library_panel: Default::default(),
            folder_label: Default::default(),
            clear_artwork: Default::default(),
            artwork_choice: Default::default(),
            home_panel: Default::default(),
            home_scale: Default::default(),
        };
        ui.header();
        ui.input();
        // Let the keyring and local snapshot settle before the first paint.
        // Never hold up the window on a locked keyring or a slow server.
        let deadline = Instant::now() + Duration::from_millis(120);
        let mut presented = false;
        // Drawing a frame can take longer than the interval. Rank this below GTK's
        // own painting, or slow video would leave the windows out of date.
        let priority = glib::Priority::DEFAULT_IDLE;
        glib::timeout_add_local_full(Duration::from_millis(16), priority, move || {
            if closing.get() {
                ui.play.quit();
                ui.host.borrow_mut().shutdown();
                ui.win.destroy();
                return glib::ControlFlow::Break;
            }
            if presented && !ui.win.is_visible() {
                ui.play.quit();
                return glib::ControlFlow::Break;
            }
            ui.tick();
            if !presented
                && (ui.form.parent().is_some() || !ui.data.is_null() || Instant::now() >= deadline)
            {
                ui.win.present();
                presented = true;
            }
            glib::ControlFlow::Continue
        });
    }
    fn motion(&self) -> bool {
        !self.pref.reduced && self.win.settings().is_gtk_enable_animations()
    }
    fn say(&mut self, msg: &str) {
        if !msg.is_empty() {
            if self.play.active() || self.play.in_pip() {
                self.play.feedback(msg, 3000);
            }
            let t = adw::Toast::new(msg);
            t.set_use_markup(false);
            self.toast.add_toast(t)
        }
    }
    fn tick(&mut self) {
        let compact = (1..790).contains(&self.win.width());
        if compact != self.compact {
            self.compact = compact;
            self.wall.set_visible(!compact);
            self.header();
            if !self.data.is_null() {
                self.draw()
            }
        }
        if self.dialog.as_ref().is_some_and(|d| d.parent().is_none()) {
            self.dialog = None;
            self.cancel_title_cast();
            if self.planning {
                self.close_panel();
            }
            if self.palette.take().is_some() {
                self.resume_browsing()
            }
        }
        let mut transport = Vec::new();
        while let Ok(m) = self.rx.try_recv() {
            if m["ui"] == "system_media" {
                transport.push(m);
            } else {
                self.request(m);
            }
        }
        let covered = self
            .dialog
            .as_ref()
            .is_some_and(|d| d.title() == "Watch Together");
        self.play.pause_request(covered);
        self.play.tick(
            &self.host,
            &self.win,
            self.pref.hold,
            self.dialog.is_none() && !self.menu.is_active(),
        );
        let watching =
            self.win.is_active() && (self.play.active() || self.route["action"] == "details");
        if watching != self.watching {
            self.watching = watching;
            self.host
                .borrow_mut()
                .send(json!({"action":"watch_receivers","value":watching}));
        }
        self.show_cast();
        for _ in 0..64 {
            let event = self.host.borrow_mut().poll();
            let Some(e) = event else { break };
            self.event(e);
        }
        let scroll = self.body.vadjustment();
        if self.library_tiles.is_some()
            && self.library_ready
            && self.library_offset.is_none()
            && self.dialog.is_none()
            && !self.play.active()
            && scroll.page_size() > 0.
            && scroll.upper() - scroll.value() - scroll.page_size() <= 370.
            && let Some(next) = self.data["next"].as_u64()
        {
            self.library_offset = Some(next);
            let mut request = self.route.clone();
            request["offset"] = json!(next);
            self.host.borrow_mut().send(request);
        }
        let guest = self.guest();
        for command in transport {
            self.media.command(&command, &self.play, guest, &self.host);
        }
        self.media.update(&self.play, guest, &self.host);
        if self.route["action"] == "downloads" && Instant::now() >= self.refresh {
            self.refresh = Instant::now() + Duration::from_secs(1);
            self.host.borrow_mut().send(go("downloads"))
        }
        let animate =
            self.motion() && self.win.is_active() && self.dialog.is_none() && !self.play.active();
        if let Some(car) = &mut self.carousel {
            car.tick(animate && !self.launch.active())
        }
        self.art
            .pump(&self.host, &self.win, self.generation, self.motion());
        self.advance_launch();
    }
    fn header(&self) {
        let connected = !self.account.is_null();
        self.start.set_visible(connected);
        self.menu.set_visible(connected);
        self.start
            .first_child()
            .unwrap()
            .set_visible(!self.history.is_empty());
        self.footer.set_visible(self.compact && connected);
        self.wall.set_visible(!self.compact);
        self.head.set_title_widget(gtk::Widget::NONE);
        clear(&self.footer);
        clear(&self.tabs);
        if !connected {
            return;
        }
        let pins = self.shortcut_pins();
        for (name, key, image) in [
            ("Home", "home", "home"),
            ("Library", "libraries", "library"),
            ("Downloads", "downloads", "download"),
            ("Live TV", "channels", "live-tv"),
        ] {
            let mut m = go(key);
            m["root"] = json!(true);
            let b = self
                .bus
                .btn(if self.compact { "" } else { name }, image, "flat tab", m);
            b.set_tooltip_text(Some(name));
            b.update_property(&[gtk::accessible::Property::Label(name)]);
            if self.route["action"] == key
                || key == "libraries" && self.route["action"] == "page"
                    && !pins.iter()
                        .take(if self.compact { 0 } else { 2 })
                        .any(|row| self.route["id"] == row["id"] && self.route["kind"] == "children")
                || key == "channels" && self.route["action"] == "bookings"
            {
                b.add_css_class("chosen")
            }
            self.tabs.append(&b);
            if key == "home" && !self.compact {
                for &library in pins.iter().take(2) {
                    let label = s(&library["title"]);
                    let mut route = open(library);
                    route["root"] = json!(true);
                    let short: String = label.chars().take(18).collect();
                    let title = if short.len() < label.len() {
                        format!("{short}…")
                    } else {
                        short
                    };
                    let pin = self.bus.btn(&title, "library", "flat tab", route);
                    let accessible = self.library_shortcut_name(library);
                    pin.set_tooltip_text(Some(&accessible));
                    pin.update_property(&[gtk::accessible::Property::Label(&accessible)]);
                    if self.route["id"] == library["id"] && self.route["kind"] == "children" {
                        pin.add_css_class("chosen");
                    }
                    self.tabs.append(&pin);
                }
            }
        }
        if self.compact {
            self.footer.append(&self.tabs)
        } else {
            self.head.set_title_widget(Some(&self.tabs))
        }
        let mut links: Vec<_> = pins
            .into_iter()
            .map(|library| (s(&library["title"]), "library", open(library)))
            .collect();
        links.extend(self.destinations());
        self.menu.set_popover(Some(&self.links(links)));
    }
    fn links(&self, items: Vec<(&str, &str, Value)>) -> gtk::Popover {
        let p = gtk::Popover::new();
        let links = col(2);
        pad(&links, 4, 4);
        for (label, glyph, m) in items {
            let b = self.bus.btn(label, glyph, "flat", m);
            b.child().unwrap().set_halign(Align::Start);
            let pop = p.downgrade();
            b.connect_clicked(move |_| {
                if let Some(p) = pop.upgrade() {
                    p.popdown()
                }
            });
            links.append(&b)
        }
        p.set_child(Some(&links));
        p
    }
    fn destinations(&self) -> Vec<(&'static str, &'static str, Value)> {
        let mut items = self.library_destinations();
        if self.account["provider"] == "Jellyfin" || self.account["paired"] == true {
            items.push(("SyncPlay", "play", json!({"ui":"sync"})))
        }
        if self.account["provider"] == "Plex" {
            items.push(("Plex Home", "account", json!({"action":"users"})));
            items.push(("Switch server", "library", json!({"action":"servers"})))
        }
        items.extend([
            ("Settings", "settings", json!({"ui":"settings"})),
            (
                "Keyboard shortcuts",
                "preferences-desktop-keyboard-shortcuts-symbolic",
                json!({"ui":"keys"}),
            ),
            ("Sign out", "sign-out", json!({"action":"sign_out"})),
        ]);
        items
    }
    fn resume_browsing(&mut self) {
        self.generation += 1;
        self.catalogue_replacement = None;
        self.library_offset = None;
        self.library_ready = false;
        self.art.pending.clear();
        self.route["request"] = json!(self.generation);
        self.route["offset"] = json!(0);
        if matches!(s(&self.route["action"]), "page" | "home" | "details") {
            self.host.borrow_mut().send(self.route.clone())
        }
    }
    fn can_cast(&self) -> bool {
        self.group.is_null()
            && self.party.is_null()
            && !list(&self.receivers["receivers"]).is_empty()
    }
    fn can_cast_title(&self) -> bool {
        self.can_search_title() && self.can_cast()
    }
    fn can_search_title(&self) -> bool {
        !self.play.active()
            && !self.play.in_pip()
            && self.title_cast.is_none()
            && !self.title_cast_cancelled
            && self.group.is_null()
            && self.party.is_null()
            && self.route["action"] == "details"
            && self.data["item"]["id"].is_string()
            && matches!(s(&self.data["item"]["kind"]), "Movie" | "Episode")
            && list(&self.data["versions"])
                .iter()
                .any(|v| v["playable"] != false)
    }
    fn cancel_title_cast(&mut self) {
        if self.title_cast.take().is_some() {
            self.title_cast_cancelled = true;
            self.host.borrow_mut().send(json!({"action":"stop"}));
        }
    }
    /// A guest in someone else's party.
    fn guest(&self) -> bool {
        self.party["active"] == true && self.party["host"] == false
    }
    /// Runs a player key only where the current playback allows it.
    fn player_shortcut(&mut self, id: &str) {
        let Some(action) = shelfskip_desktop::actions::ACTIONS
            .iter()
            .find(|a| a.id == id)
        else {
            return;
        };
        let live = self.play.ready["item"]["kind"] == "Channel";
        let active = |name: &str| match name {
            "party" => self.party["active"] == true,
            "sync" => !self.group.is_null(),
            "casting" => self.play.status["casting"] == true,
            "live" => live,
            _ => false,
        };
        if action.unavailable_in.iter().any(|place| active(place)) {
            return;
        }
        let guest = self.guest();
        let duration = n(&self.play.status["duration"]);
        let can_seek = !guest && !live && duration > 0 && self.play.status["ended"] != true;
        let allowed = match id {
            "next" => self.play.status["has_next"] == true && !guest,
            "controls" => !self.win.is_fullscreen(),
            "back_1" | "back_5" | "back_60" | "back_600" | "forward_1" | "forward_5"
            | "forward_60" | "forward_600" | "start" | "chapter_next" | "chapter_previous"
            | "frame_back" | "frame_forward" | "loop" => can_seek,
            _ => true,
        };
        if allowed && let Some(m) = player::command(id) {
            self.request(m)
        }
    }
    fn show_cast(&self) {
        let can = self.can_cast();
        self.play
            .cast
            .set_visible(can || self.play.status["casting"] == true);
        if let Some(button) = self.title_cast_button.upgrade() {
            button.set_visible(self.can_cast_title());
        }
    }
    fn back(&mut self) {
        if let Some(d) = self.dialog.take() {
            self.cancel_title_cast();
            d.close();
            self.palette = None
        } else if self.play.active() {
            if self.play.card.view.is_visible() {
                self.request(json!({"ui":"control","name":"cancel_next"}))
            } else if self.win.is_fullscreen() {
                self.win.unfullscreen()
            } else {
                self.host.borrow_mut().send(json!({"action":"stop"}))
            }
        } else if let Some((m, y, data)) = self.history.pop() {
            self.ahead.push(self.browsing_place());
            self.navigate(m, y, data)
        }
    }
    fn forward(&mut self) {
        if let Some((m, y, data)) = self.ahead.pop() {
            self.history.push(self.browsing_place());
            self.navigate(m, y, data)
        }
    }
    fn browsing_place(&self) -> (Value, f64, Value) {
        let data = if self.library_tiles.is_some() {
            self.data.clone()
        } else {
            Value::Null
        };
        (self.route.clone(), self.body.vadjustment().value(), data)
    }
    fn navigate(&mut self, mut m: Value, y: f64, saved: Value) {
        self.selected_downloads.borrow_mut().clear();
        if let Some(t) = self.catalogue_error.take() {
            t.dismiss();
        }
        self.generation += 1;
        self.catalogue_replacement = None;
        self.carousel = None;
        self.collection_checked = false;
        self.collection_editable = false;
        self.art.reset();
        self.restore = y;
        self.library_offset = None;
        self.library_ready = !saved.is_null();
        self.data = if self.library_ready {
            saved
        } else if m["action"] == "home" {
            self.home.clone()
        } else {
            Value::Null
        };
        if m["action"] == "channels" {
            self.live = Value::Null;
            self.guide_x.set(0.);
            self.guide_open = Value::Null;
            self.previews.clear();
        }
        if m["kind"] == "children" && m["item"]["kind"] == "Library" {
            if m["downloaded"] == true {
                self.ready_ids.clear();
                self.host.borrow_mut().send(go("downloads"));
            }
            let key = format!("{}:{}", s(&self.account["scope"]), s(&m["id"]));
            if m["order"].is_null() {
                if let Some(order) = self.pref.orders.get(&key)
                    && catalogue::ORDERS.iter().any(|(key, _)| *key == order)
                {
                    m["order"] = json!(order);
                }
            } else if m["replace"] == true && self.route["order"] != m["order"] {
                self.pref.orders.insert(key, s(&m["order"]).to_owned());
                self.save_preferences();
            }
        }
        m["request"] = json!(self.generation);
        self.season_together = None;
        self.route = m.clone();
        self.header();
        *self.version.borrow_mut() = Value::Null;
        self.refresh = Instant::now() + Duration::from_secs(1);
        self.host
            .borrow_mut()
            .send(json!({"action":"leave_spoilers"}));
        if !self.library_ready {
            self.host.borrow_mut().send(m);
        } else {
            self.host
                .borrow_mut()
                .send(json!({"action":"stop_page_retries"}));
            if self.route["item"]["kind"] == "Library" && self.route["facet_choices"].is_null() {
                self.host.borrow_mut().send(json!({"action":"library_choices","id":self.route["id"],"request":self.generation}));
            }
        }
        self.draw();
    }
    fn check_collection_access(&mut self) {
        let item = if self.route["item"].is_object() {
            &self.route["item"]
        } else {
            &self.data["item"]
        };
        if !self.collection_checked
            && matches!(s(&item["kind"]), "Movie" | "Series" | "Collection")
            && item["id"] == self.route["id"]
        {
            self.collection_checked = true;
            self.host.borrow_mut().send(
                json!({"action":"collection_access","id":item["id"],"request":self.generation}),
            );
        }
    }
    fn save_preferences(&mut self) {
        if let Err(e) =
            shelfskip_core::atomic_write(&self.file, &serde_json::to_vec(&self.pref).unwrap())
        {
            self.say(&e.to_string())
        }
    }
    fn request(&mut self, mut m: Value) {
        if self.launch.active() && self.dialog.is_none() && !self.account.is_null() {
            if m["ui"] == "back" {
                self.launch.skip();
            }
            if m["ui"].is_string() || matches!(s(&m["action"]), "page" | "details" | "home" | "downloads" | "channels") {
                return;
            }
        }
        match s(&m["ui"]) {
            "back" => self.back(),
            "forward" => self.forward(),
            "menu" => self.menu.popup(),
            "library_filters" => {
                self.route["filters_open"] = m["open"].clone();
                self.draw();
            }
            "retry_library_page" => self.library_ready = self.library_tiles.is_some(),
            "refresh"
                if !self.data.is_null()
                    && matches!(s(&self.route["action"]), "details" | "home" | "page") =>
            {
                self.resume_browsing()
            }
            "refresh" => self.navigate(
                self.route.clone(),
                self.body.vadjustment().value(),
                Value::Null,
            ),
            "hide_spoilers" | "reveal_spoilers" => {
                self.host
                    .borrow_mut()
                    .send(json!({"action":m["ui"],"value":m["value"]}));
                self.resume_browsing();
            }
            "activate" if self.title_cast.is_none() => {
                self.close_panel();
                self.request(m["do"].take())
            }
            "home" => self.request(go("home")),
            // Refresh and search advance the request ID even when Home hasn't changed.
            "preview_card" if self.carousel.as_ref().is_some_and(|c| m["page"] == c.page) => {
                self.preview_card(&m["item"])
            }
            "carousel" => {
                if let Some(c) = &mut self.carousel {
                    c.select(m["index"].as_u64().map(|v| v as usize))
                }
            }
            "preferences" => {
                self.change_preferences(&m);
                self.save_preferences();
            }
            "library_shortcuts" => self.shortcut_request(&m),
            "copied" => self.say("Invite copied"),
            "shortcut" => self.player_shortcut(s(&m["id"])),
            "control" | "adjust" | "press" | "release" | "seek" | "fullscreen" | "cancel_hold"
            | "motion" | "stats" | "bar" | "pip" => {
                let playing = self.play.active();
                let guest = self.guest();
                if guest && s(&m["ui"]) == "control" && s(&m["name"]) == "pause" {
                    let sequence = self.party["timeline"]["sequence"].clone();
                    self.play.show();
                    self.host.borrow_mut().send(json!({
                        "action":"party_action","name":"request","sequence":sequence,"value":true
                    }));
                    return;
                }
                self.play
                    .input(&m, &self.host, &self.win, self.pref.hold, guest);
                if playing && !self.play.active() {
                    self.resume_browsing()
                }
            }
            "" => match s(&m["action"]) {
                "home" | "details" | "page" | "channels" | "downloads" | "bookings" => {
                    self.close_panel();
                    if m["action"] == "details"
                        && self.route["kind"] == "resume"
                        && list(&self.data["items"])
                            .iter()
                            .any(|row| row["id"] == m["id"])
                    {
                        m["resume_member"] = json!(true);
                    }
                    if m["replace"] != true {
                        self.ahead.clear()
                    }
                    if m["root"] == true {
                        self.history.clear()
                    } else if !self.route.is_null() && m["replace"] != true {
                        self.history.push(self.browsing_place());
                    }
                    self.navigate(m, 0., Value::Null)
                }
                "play" | "play_extra" | "play_queue" | "offline" | "tune" | "plan" => {
                    self.close_panel();
                    if m["action"] == "plan" {
                        self.panel_request(json!({"ui":"planning"}));
                    }
                    if m["action"] != "play_extra"
                        && self.route["action"] == "details"
                        && m["id"].is_string()
                        && m["id"] == self.data["item"]["id"]
                        && m["version"].is_null()
                    {
                        m["version"] = self.version.borrow().clone();
                    }
                    if m["action"] == "play"
                        && m["id"] == self.data["item"]["id"]
                        && self.data["item"]["kind"] == "Episode"
                    {
                        m["action"] = json!("play_queue");
                    }
                    if m["action"] == "plan" {
                        self.download = m.clone();
                    } else {
                        self.title_cast_cancelled = false;
                        self.play.replacing = true;
                    }
                    self.host.borrow_mut().send(m)
                }
                "playlist_choices" | "playlist_entries" | "playlist_add" | "playlist_remove"
                | "playlist_move" | "playlist_create" | "playlist_delete" => {
                    if !matches!(s(&m["action"]), "playlist_choices" | "playlist_entries") {
                        self.close_panel();
                    }
                    m["request"] = json!(self.generation);
                    self.host.borrow_mut().send(m)
                }
                "watched" => {
                    // The page's own header comes from the route, not the page data.
                    if self.route["item"]["id"] == m["id"] && !self.route["item"].is_null() {
                        self.route["item"]["watched"] = m["value"].clone();
                        self.draw()
                    }
                    self.host.borrow_mut().send(m)
                }
                _ => self.host.borrow_mut().send(m),
            },
            _ => self.panel_request(m),
        }
    }
    fn event(&mut self, e: Value) {
        let denied = e["event"] == "error"
            && matches!(s(&e["action"]), "home" | "page" | "details")
            && (e["status"] == 403 || e["reason"] == "viewer_changed");
        if let Some(id) = e["request"].as_u64()
            && id != self.generation
            && !denied
        {
            return;
        }
        if let Some(panel) = &self.season_together { panel.receive(&e); }
        match s(&e["event"]) {
            "season_together" => {}
            "connected" | "signed_out" => {
                self.season_together = None;
                self.clear_shortcut_context();
                self.ready_ids.clear();
                self.catalogue_replacement = None;
                if let Some(t) = self.catalogue_error.take() {
                    t.dismiss();
                }
                let onboarding = self.account.is_null() && self.form.parent().is_some();
                self.title_cast = None;
                self.title_cast_cancelled = false;
                self.close_panel();
                self.history.clear();
                self.ahead.clear();
                self.home = Value::Null;
                self.route = Value::Null;
                self.data = Value::Null;
                self.group = Value::Null;
                self.party = Value::Null;
                self.play.set_guest(false);
                self.play.set_party(&Value::Null);
                self.live = Value::Null;
                self.selected = 0;
                self.previews.clear();
                self.loading_previews.clear();
                self.art = Default::default();
                self.carousel = None;
                self.play.close(&self.win);
                clear(&self.content);
                if e["event"] == "connected" {
                    self.say(s(&e["warning"]));
                    self.account = e;
                    self.launch.begin(onboarding, s(&self.account["name"]));
                    self.navigate(go("home"), 0., Value::Null);
                    if onboarding
                        && self.account["paired"] != true
                        && self.account["denied"] != true
                    {
                        self.panel_request(json!({"ui":"onboarding"}));
                    }
                } else {
                    self.launch.dismiss();
                    self.account = Value::Null;
                    self.header();
                    self.login(false, false)
                }
            }
            "art" if e["request"][0] == "system_media" => self.media.receive_art(&e),
            "art" => self.art.receive(&e, self.generation),
            "describe_allowed" => {
                self.account["describe"] = e["allowed"].clone();
                self.describe_permission();
            }
            "describe" | "describe_saved" => self.describe_event(&e),
            "collection_access" => {
                if e["request"] == self.generation && e["id"] == self.route["id"] {
                    self.collection_editable = e["editable"] == true;
                    self.draw();
                }
            }
            "library_choices" if self.route["item"]["kind"] == "Library" => {
                self.route["facet_choices"] = e["choices"].clone();
                self.draw();
            }
            "error" if e["action"] == "library_choices" => {
                self.route["facet_choices"] = json!(false);
                self.draw();
            }
            "playlist_choices" | "playlist_entries" | "playlist_remove" | "playlist_move" => {
                if matches!(s(&e["event"]), "playlist_remove" | "playlist_move") {
                    self.route["offset"] = json!(0);
                    self.resume_browsing();
                }
                self.playlist_panel(&e);
            }
            "playlist_add" => self.say(if e["collection"] == true {
                "Added to collection"
            } else {
                "Added to playlist"
            }),
            "playlist_create" => self.say(if e["collection"] == true {
                "Collection created"
            } else {
                "Playlist created"
            }),
            "channel_pin" if self.route["action"] == "channels" => {
                if let Some(channel) = self.data["channels"].as_array_mut().into_iter().flatten().find(|c| c["id"] == e["id"]) {
                    channel["pinned"] = e["pinned"].clone();
                    self.draw();
                }
            }
            "channel_pin" if self.route["action"] == "home" => self.resume_browsing(),
            "navigation_libraries" if !self.home.is_null() => {
                self.home["navigation_libraries"] = e["libraries"].clone();
                self.header();
                self.refresh_library_shortcuts(None);
                if self.route["kind"] == "children" && self.route["item"]["kind"] == "Library" {
                    self.draw();
                }
            }
            "playlist_delete" => {
                if e["request"] == self.generation {
                    self.navigate(
                        go(if e["collection"] == true {
                            "collections"
                        } else {
                            "playlists"
                        }),
                        0.,
                        Value::Null,
                    );
                }
                self.say(if e["collection"] == true {
                    "Collection deleted"
                } else {
                    "Playlist deleted"
                });
            }
            "home_shelves" if e["scope"] == self.account["scope"] => {
                if self.home["shelves"]["scope"] == e["scope"] {
                    self.home["shelves"]["poster_width"] = e["poster_width"].clone();
                }
                if self.home["shelves"] != e {
                    self.home["shelves"] = e;
                    self.show_home_shelves();
                    if self.route["action"] == "home" && self.palette.is_none() {
                        self.resume_browsing();
                    }
                }
            }
            "home_view_pinned" if e["scope"] == self.account["scope"] => self.say("View pinned to Home"),
            "home" | "page" | "details" => {
                let replacement = e["replacement"] == true
                    && e["cached"] == false
                    && e["request"].as_u64() == self.catalogue_replacement
                    && self.catalogue_replacement.is_some()
                    && e["event"] == self.route["action"];
                if self.account["denied"] == true && !replacement
                    && !(e["event"] == "home" && self.route["action"] == "home" && e["cached"] == false)
                {
                    return;
                }
                if replacement {
                    self.catalogue_replacement = None;
                    self.route["item"] = e["data"]["library"].clone();
                    self.route["offset"] = json!(0);
                    self.library_offset = None;
                }
                self.account["denied"] = json!(false);
                if e["cached"] == false
                    && let Some(t) = self.catalogue_error.take()
                {
                    t.dismiss();
                }
                if self.palette.is_some() {
                    self.palette_results(&e["data"]);
                    return;
                }
                if e["event"] == "page" && self.route["item"]["kind"] == "Library" {
                    if self.library_offset.is_some() && e["cached"] == true {
                        return;
                    }
                    if e["cached"] != true {
                        self.library_ready = true;
                        if self.library_offset.is_none() && self.route["facet_choices"].is_null() {
                            self.host.borrow_mut().send(json!({"action":"library_choices","id":self.route["id"],"request":self.generation}));
                        }
                    }
                    if let Some(offset) = self.library_offset.take() {
                        let mut seen: std::collections::HashSet<_> = list(&self.data["items"])
                            .iter()
                            .filter_map(|item| item["id"].as_str().map(str::to_owned))
                            .collect();
                        let fresh: Vec<_> = list(&e["data"]["items"])
                            .iter()
                            .filter(|item| {
                                item["id"]
                                    .as_str()
                                    .is_some_and(|id| seen.insert(id.to_owned()))
                            })
                            .cloned()
                            .collect();
                        self.data["next"] =
                            json!(e["data"]["next"].as_u64().filter(|next| *next > offset));
                        if let Some(items) = self.data["items"].as_array_mut() {
                            items.extend(fresh.iter().cloned());
                        }
                        if self.route["downloaded"] == true {
                            self.draw();
                        } else if let Some(tiles) = self.library_tiles.clone() {
                            self.append_library_tiles(&tiles, &fresh);
                        }
                        return;
                    }
                }
                if e["event"] != self.route["action"] {
                    return;
                }
                if e["event"] == "home" {
                    let changed = self.home["shelves"] != e["data"]["shelves"];
                    let pins =
                        self.home["navigation_libraries"] != e["data"]["navigation_libraries"];
                    self.home = e["data"].clone();
                    if changed {
                        self.show_home_shelves();
                    }
                    if pins {
                        self.header();
                    }
                }
                if self.data == e["data"] {
                    return;
                }
                self.data = e["data"].clone();
                self.check_collection_access();
                self.draw()
            }
            "cast_failed" => {
                self.title_cast_cancelled = false;
                if self
                    .title_cast
                    .as_ref()
                    .is_some_and(|cast| cast.play_here["id"] == e["id"])
                {
                    self.title_cast_failed(s(&e["message"]));
                }
            }
            "error" if self.keys.is_some() && s(&e["action"]).ends_with("_shortcut") => {
                let message = s(&e["message"]).to_owned();
                if !self.key_problem(&message, None) {
                    self.say(&message)
                }
            }
            "error" => {
                if denied || self.data.is_null() && (e["action"] == "home" || self.account.is_null()) {
                    self.launch.dismiss();
                }
                let continuation = e["action"] == "page" && self.library_offset.take().is_some();
                if continuation {
                    self.library_ready = false;
                }
                let msg = s(&e["message"]);
                if denied {
                    self.account["denied"] = json!(true);
                    self.catalogue_replacement = e["replacement_request"]
                        .as_u64()
                        .filter(|request| *request == self.generation && self.palette.is_none());
                    if self.palette.is_some() {
                        // A surviving search result isn't the page behind the palette.
                        self.generation += 1;
                    }
                    self.clear_shortcut_context();
                    self.close_panel();
                    if let Some(t) = self.catalogue_error.take() {
                        t.dismiss();
                    }
                    self.home = Value::Null;
                    self.history.clear();
                    self.ahead.clear();
                    self.header();
                    self.carousel = None;
                    self.art = Default::default();
                    if matches!(s(&self.route["action"]), "home" | "page" | "details") {
                        self.data = Value::Null;
                        self.route["item"] = Value::Null;
                        if self.catalogue_replacement.is_none()
                            && (self.account["paired"] == true || e["healthy_sources"] == true)
                            && self.route["action"] != "home"
                        {
                            self.navigate(go("home"), 0., Value::Null);
                            return;
                        }
                    }
                }
                if e["action"] == "plan" && self.planning
                    || e["action"] == "recording" && !self.recording.is_null()
                {
                    self.close_panel();
                }
                if e["action"] == "guide" && self.route["action"] == "channels" {
                    self.live = json!({"index":self.selected,"programmes":[]});
                    self.guide_open = Value::Null;
                    self.draw();
                }
                let recovery = match (s(&e["reason"]), n(&e["status"])) {
                    ("link_required", _) => (
                        "Link Plex again",
                        json!({"action":"plex","pair":self.account["provider"]!="Plex","remember":self.remember.is_active()}),
                    ),
                    ("viewer_changed", _) | ("http", 401 | 498) => {
                        ("Sign out", json!({"action":"sign_out"}))
                    }
                    ("http", 403) if self.account["provider"] == "Plex" => {
                        ("Switch server", json!({"action":"servers"}))
                    }
                    ("http", 403) if denied => ("Sign out", json!({"action":"sign_out"})),
                    _ if continuation => ("Try again", json!({"ui":"retry_library_page"})),
                    _ => ("Try again", json!({"ui":"refresh"})),
                };
                if self.data.is_null()
                    && (denied || e["action"] == self.route["action"])
                    && self.palette.is_none()
                {
                    if self.account["denied"] == true && !denied && e["reason"] != "link_required" {
                        self.draw()
                    } else {
                        self.problem(msg, recovery)
                    }
                } else if matches!(s(&e["action"]), "home" | "page" | "details") {
                    let warning = adw::Toast::new(msg);
                    warning.set_use_markup(false);
                    if continuation {
                        warning.set_timeout(0);
                    }
                    if self.palette.is_none() {
                        warning.set_button_label(Some(recovery.0));
                        let bus = self.bus.clone();
                        warning.connect_button_clicked(move |_| bus.send(recovery.1.clone()));
                    }
                    if let Some(t) = self.catalogue_error.replace(warning.clone()) {
                        t.dismiss();
                    }
                    self.toast.add_toast(warning);
                } else if e["action"] == "playback" && self.play.status["casting"] == true {
                    self.play.feedback(msg, 3000);
                } else {
                    self.say(msg)
                }
            }
            "changed" => {
                if let Some(undo) = e["undo_resume"].as_u64() {
                    let toast = adw::Toast::new("Removed from Continue Watching on this device");
                    toast.set_button_label(Some("Undo"));
                    let bus = self.bus.clone();
                    toast.connect_button_clicked(move |_| {
                        bus.send(json!({"action":"undo_resume","undo":undo}))
                    });
                    self.toast.add_toast(toast);
                }
                if e["removed_from_resume"] == true {
                    let remove = |items: &mut Value| {
                        if let Some(items) = items.as_array_mut() {
                            items.retain(|item| item["id"] != e["id"]);
                        }
                    };
                    let home = |data: &mut Value| {
                        remove(&mut data["resume"]);
                        if let Some(rows) = data["rows"].as_array_mut() {
                            for row in rows.iter_mut().filter(|row| row["id"] == "resume") {
                                remove(&mut row["items"]);
                            }
                        }
                    };
                    let update = |route: &mut Value, data: &mut Value| {
                        if route["id"] == e["id"] {
                            route["resume_member"] = Value::Null;
                        }
                        if route["action"] == "home" {
                            home(data);
                        }
                        if route["kind"] == "resume" {
                            remove(&mut data["items"]);
                        }
                    };
                    home(&mut self.home);
                    update(&mut self.route, &mut self.data);
                    for (route, _, data) in self.history.iter_mut().chain(&mut self.ahead) {
                        update(route, data);
                    }
                    self.draw();
                }
                self.resume_browsing();
            }
            // Home may have loaded before an offline bookmark reached the server.
            "saved" => {
                if !self.play.active()
                    && self.palette.is_none()
                    && matches!(s(&self.route["action"]), "home" | "page" | "details")
                {
                    self.resume_browsing()
                }
            }
            "receivers" => {
                let asked = e["asked"] == true;
                self.receivers = e;
                self.refresh_title_cast_picker();
                self.refresh_palette();
                if asked && self.play.active() && self.group.is_null() && self.party.is_null() {
                    self.panel_request(json!({"ui":"receivers"}))
                } else if asked && self.can_search_title() && !self.can_cast_title() {
                    self.say(if self.receivers["refused"] == true {
                        "Shelfskip can’t reach your local network"
                    } else {
                        "No Cast devices found"
                    });
                }
            }
            "player_settings" => {
                if let Some(button) = self.clear_artwork.upgrade() {
                    let bytes = n(&e["artwork_bytes"]);
                    button.set_visible(bytes > 0);
                    button.set_label(&format!("Clear saved artwork ({})", size(bytes)));
                    button.set_sensitive(e["artwork_busy"] != true);
                }
                if let Some(choice) = self.artwork_choice.upgrade() {
                    choice.set_sensitive(e["artwork_busy"] != true);
                }
                self.play.hide_after = n(&e["hide_after"]);
                self.play
                    .set_skips([n(&e["skip_back"]), n(&e["skip_forward"])]);
                if let Some(label) = self.folder_label.upgrade() {
                    let folder = e["download_folder"].as_str();
                    label.set_text(folder.unwrap_or("Shelfskip default"));
                    label.set_tooltip_text(folder);
                }
                self.settings = e
            }
            "pending" => self
                .toast
                .add_toast(adw::Toast::new("Progress saved on this device")),
            "subtitle_search" if e["ticket"] == self.play.ready["ticket"] => {
                self.play.ready["subtitle_search"] = e;
                if self
                    .dialog
                    .as_ref()
                    .is_some_and(|d| d.title() == "Audio and subtitles")
                {
                    self.panel_request(json!({"ui":"tracks"}));
                }
            }
            "opening" | "ready" | "next" | "tracks" | "closed" | "status" | "hold" => {
                if self.title_cast_cancelled {
                    // The player never opened in the UI. Keep the details and
                    // its selected copy in place, even if acceptance was queued.
                    match s(&e["event"]) {
                        "opening" | "ready" => return,
                        "closed" => {
                            self.title_cast_cancelled = false;
                            return;
                        }
                        _ => {}
                    }
                }
                if e["event"] == "opening" {
                    if let Some(cast) = self.title_cast.take() {
                        self.play
                            .receiver
                            .set_label(&format!("Playing on {}", cast.receiver));
                    }
                    self.close_panel()
                }
                if e["event"] == "closed" {
                    if self.dialog.as_ref().is_some_and(|d| d.title() == "Audio and subtitles") {
                        self.close_panel();
                    }
                    self.play.close(&self.win);
                    self.resume_browsing();
                } else {
                    self.play.update(&e);
                    if e["event"] == "ready"
                        && e["find_subtitles"] == true
                        && e["online_subtitles"] == true
                    {
                        self.panel_request(json!({"ui":"tracks"}));
                    }
                    if let Some(id) = self.play.card.wants_still() {
                        let still = self.art.image(id, "", false, 138, 78, false);
                        self.play.card.set_still(&still)
                    }
                }
            }
            "saved_recordings" => {
                if self.route["action"] == "bookings" && self.data["event"] == "bookings" {
                    self.data["saved_recordings"] = e["items"].clone();
                    self.draw();
                }
            }
            "channels" => {
                self.loading_previews.clear();
                self.previews.clear();
                self.live = Value::Null;
                self.guide_open = Value::Null;
                if self.route["action"] == "channels" {
                    self.data = e;
                    self.draw();
                }
            }
            "downloads" if self.route["downloaded"] == true => {
                self.ready_ids = shelfskip_desktop::library_filters::ready_ids(list(&e["items"]));
                self.draw();
            }
            "downloads" | "bookings" => {
                if self.route["action"] == e["event"] {
                    if self.data != e {
                        self.data = e;
                        self.draw()
                    }
                } else if e["event"] == "bookings" {
                    self.request(go("bookings"))
                } else {
                    self.say("Downloads updated")
                }
            }
            "preview" | "guide" => {
                let index = n(&e["index"]) as usize;
                let period = n(&e["window"]) as usize;
                if e["event"] == "preview" && !self.loading_previews.remove(&(period, index)) {
                    return;
                }
                if self.route["action"] == "channels" && !self.data.is_null() {
                    if period == n(&self.route["window"]) as usize {
                        if e["event"] == "guide" && index == self.selected {
                            self.live = e.clone();
                            let pending = std::mem::take(&mut self.guide_open);
                            if !pending.is_null() {
                                self.open_guide_programme(&pending);
                            }
                        }
                        self.previews.insert(index, e);
                    }
                    self.draw();
                }
            }
            "guide_booked" => {
                if self.route["action"] == "channels"
                    && n(&e["index"]) as usize == self.selected
                    && n(&e["window"]) == n(&self.route["window"])
                {
                    self.live["booked"] = e["booked"].clone();
                    self.draw()
                }
            }
            _ => self.panel_event(e),
        }
    }
}
