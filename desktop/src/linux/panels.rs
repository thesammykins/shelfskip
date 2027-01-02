use super::*;
use gtk::gdk::Key;
use shelfskip_core::profiles::Shader;

mod describe;
pub(super) use describe::Describe;

pub(super) struct SeasonTogether {
    button: gtk::MenuButton,
    popover: gtk::Popover,
    body: gtk::Box,
    bus: Bus,
    state: Rc<RefCell<SeasonParty>>,
}

#[derive(Default)]
struct SeasonParty {
    ticket: Option<String>,
    sources: Vec<Value>,
    selected: usize,
    form: Option<&'static str>,
    error: Option<String>,
    busy: bool,
    party: Value,
    group: Value,
}

impl SeasonTogether {
    pub(super) fn new(bus: &Bus, season: &str, episodes: &[String], copy: Option<&str>) -> Self {
        let body = col(10);
        body.set_width_request(305);
        body.set_margin_top(12);
        body.set_margin_bottom(12);
        body.set_margin_start(12);
        body.set_margin_end(12);
        let scroll = gtk::ScrolledWindow::builder()
            .hscrollbar_policy(gtk::PolicyType::Never)
            .propagate_natural_width(true)
            .propagate_natural_height(true)
            .max_content_height(450)
            .child(&body)
            .build();
        let popover = gtk::Popover::builder().halign(Align::End).child(&scroll).build();
        let button = gtk::MenuButton::builder()
            .icon_name("system-users-symbolic")
            .tooltip_text("Watch Together")
            .popover(&popover)
            .build();
        button.update_property(&[gtk::accessible::Property::Label("Watch Together")]);
        let state = Rc::new(RefCell::new(SeasonParty::default()));
        let request = json!({"action":"season_together_open","season":season,"episodes":episodes,"copy":copy});
        let open_bus = bus.clone();
        let open_state = state.clone();
        let weak_body = body.downgrade();
        popover.connect_visible_notify(move |p| {
            if !p.is_visible() || open_state.borrow().ticket.is_some() {
                return;
            }
            static TICKETS: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
            let ticket = TICKETS
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed)
                .to_string();
            open_state.borrow_mut().ticket = Some(ticket.clone());
            if let Some(window) = p.root().and_downcast::<gtk::Window>() {
                scroll.set_max_content_height((window.height() - 135).max(100));
            }
            let mut request = request.clone();
            request["ticket"] = json!(ticket);
            open_bus.send(request);
            if let Some(b) = weak_body.upgrade() {
                Self::render(&open_state, &open_bus, &b, p);
            }
        });
        let close_state = state.clone();
        let close_bus = bus.clone();
        let weak_button = button.downgrade();
        popover.connect_closed(move |_| {
            let mut state = close_state.borrow_mut();
            let old = std::mem::take(&mut *state);
            state.party = old.party;
            state.group = old.group;
            drop(state);
            if let Some(ticket) = old.ticket {
                close_bus.send(json!({"action":"season_together_close","ticket":ticket}));
            }
            if let Some(button) = weak_button.upgrade() {
                button.grab_focus();
            }
        });
        let key = gtk::EventControllerKey::new();
        key.set_propagation_phase(gtk::PropagationPhase::Capture);
        let key_state = state.clone();
        let key_bus = bus.clone();
        let key_body = body.downgrade();
        let key_popover = popover.downgrade();
        key.connect_key_pressed(move |_, key, _, _| {
            if key != Key::Escape || key_state.borrow().busy {
                return Propagation::Proceed;
            }
            if key_state.borrow_mut().form.take().is_none() {
                return Propagation::Proceed;
            }
            if let (Some(b), Some(p)) = (key_body.upgrade(), key_popover.upgrade()) {
                Self::render(&key_state, &key_bus, &b, &p);
            }
            Propagation::Stop
        });
        popover.add_controller(key);
        Self {
            button,
            popover,
            body,
            bus: bus.clone(),
            state,
        }
    }

    pub(super) fn button(&self) -> &gtk::MenuButton {
        &self.button
    }

    pub(super) fn receive(&self, event: &Value) {
        let mut state = self.state.borrow_mut();
        match s(&event["event"]) {
            "party" => { state.party = event.clone(); state.busy = false; }
            "group" => { state.group = event["group"].clone(); state.busy = false; }
            "error" if state.busy && matches!(s(&event["action"]), "sync" | "playback") => {
                state.error = event["message"].as_str().map(str::to_owned);
                state.busy = false;
            }
            "season_together" if state.ticket.is_some() && state.ticket.as_deref() == event["ticket"].as_str() => {
                if let Some(sources) = event["sources"].as_array() { state.sources = sources.clone(); state.selected = 0; }
                state.error = event["error"].as_str().map(str::to_owned);
                state.busy = event["submitted"] == true && state.party["active"] != true && state.group.is_null();
                if event["submitted"] == true { state.form = None; }
            }
            _ => return,
        }
        let open = state.ticket.is_some();
        drop(state);
        if open {
            Self::render(&self.state, &self.bus, &self.body, &self.popover);
        }
    }

    fn render(state: &Rc<RefCell<SeasonParty>>, bus: &Bus, b: &gtk::Box, p: &gtk::Popover) {
        while let Some(child) = b.first_child() {
            b.remove(&child);
        }
        let heading = row(8);
        let title = text("Watch Together", "heading");
        title.set_hexpand(true);
        heading.append(&title);
        let close = gtk::Button::from_icon_name("window-close-symbolic");
        close.set_tooltip_text(Some("Close Watch Together"));
        close.update_property(&[gtk::accessible::Property::Label("Close Watch Together")]);
        let weak_p = p.downgrade();
        close.connect_clicked(move |_| {
            if let Some(p) = weak_p.upgrade() {
                p.popdown();
            }
        });
        heading.append(&close);
        b.append(&heading);

        let view = state.borrow();
        if let Some(err) = &view.error {
            let label = text(err, "caption");
            label.set_wrap(true);
            b.append(&label);
        }
        if view.party["active"] == true {
            let room = &view.party["timeline"];
            if room.is_null() { b.append(&text("Connecting to party…", "caption")); }
            else { b.append(&text(&format!("{} of {} ready", n(&room["ready"]), n(&room["seats"])), "caption")); }
            if view.party["host"] == true {
                if let Some(invite) = view.party["invite"].as_str() {
                    let invite = invite.to_owned();
                    let display = gtk::prelude::WidgetExt::display(b);
                    b.append(&button("Copy invite", "", "", move || display.clipboard().set_text(&invite)));
                }
                if !room["item"].is_null() {
                    let (label, action) = if room["requested"] == true { ("Pause", "pause") } else { ("Play together", "play") };
                    b.append(&bus.btn(label, "", "", json!({"action":"party_action","name":action,"sequence":room["sequence"]})));
                }
            } else if room["request"] == "Pending" {
                b.append(&text("Asked to pause", "caption"));
            } else if room["requested"] == true {
                b.append(&bus.btn("Ask to pause", "", "", json!({"action":"party_action","name":"request","sequence":room["sequence"]})));
            }
            let (bus, popover) = (bus.clone(), p.downgrade());
            b.append(&button("Leave party", "", "", move || {
                bus.send(json!({"action":"leave_party"}));
                if let Some(p) = popover.upgrade() { p.popdown(); }
            }));
            return;
        }
        if let Some(name) = view.group["name"].as_str() {
            b.append(&text(name, "heading"));
            let (bus, popover) = (bus.clone(), p.downgrade());
            b.append(&button("Leave SyncPlay", "", "", move || {
                bus.send(json!({"action":"sync","name":"leave"}));
                if let Some(p) = popover.upgrade() { p.popdown(); }
            }));
            return;
        }
        let Some(source) = view.sources.get(view.selected) else {
            if view.error.is_none() {
                let wait = gtk::Spinner::new();
                wait.start();
                b.append(&wait);
            }
            return;
        };
        let ep = &source["episode"];
        if let Some(show) = ep["series_name"].as_str() {
            b.append(&text(show, "heading"));
        }
        let name = s(&ep["name"]);
        let caption = match (ep["season"].as_u64(), ep["episode"].as_u64()) {
            (Some(season), Some(episode)) => format!("S{season:02} E{episode:02} · {name}"),
            _ => name.to_owned(),
        };
        b.append(&text(&caption, "caption"));
        let label =
            |source: &Value| format!("{} · {}", s(&source["provider"]), s(&source["server"]));
        if view.sources.len() > 1 {
            let labels: Vec<_> = view.sources.iter().map(label).collect();
            let refs: Vec<_> = labels.iter().map(String::as_str).collect();
            let picker = gtk::DropDown::from_strings(&refs);
            picker.set_selected(view.selected as u32);
            picker.set_sensitive(view.form.is_none() && !view.busy);
            let (state, bus, weak_b, weak_p) =
                (state.clone(), bus.clone(), b.downgrade(), p.downgrade());
            picker.connect_selected_notify(move |picker| {
                state.borrow_mut().selected = picker.selected() as usize;
                if let (Some(b), Some(p)) = (weak_b.upgrade(), weak_p.upgrade()) {
                    Self::render(&state, &bus, &b, &p);
                }
            });
            field(b, "Play from", &picker);
        } else {
            b.append(&text(&format!("Play from: {}", label(source)), "caption"));
        }

        let (ticket, id) = (view.ticket.clone(), source["id"].clone());
        let form = view.form;
        let jellyfin = source["provider"] == "Jellyfin";
        drop(view);
        let run = {
            let (state, bus) = (state.clone(), bus.clone());
            move |command: Value| {
                let mut current = state.borrow_mut();
                if current.busy || current.ticket != ticket {
                    return;
                }
                current.busy = true;
                bus.send(json!({"action":"season_together_run","ticket":ticket,"source":id,"command":command}));
            }
        };
        let show = {
            let (state, bus, weak_b, weak_p) =
                (state.clone(), bus.clone(), b.downgrade(), p.downgrade());
            move |form| {
                state.borrow_mut().form = form;
                if let (Some(b), Some(p)) = (weak_b.upgrade(), weak_p.upgrade()) {
                    Self::render(&state, &bus, &b, &p);
                }
            }
        };
        let controls = col(7);
        controls.set_sensitive(!state.borrow().busy);
        b.append(&controls);
        if let Some(form) = form {
            let guest = form == "guest";
            let sync = form == "sync";
            let entry = |name: &str| {
                let entry = gtk::Entry::builder().placeholder_text(name).build();
                entry.update_property(&[gtk::accessible::Property::Label(name)]);
                entry
            };
            let address = entry(if sync {
                "Group name"
            } else {
                "Party server address"
            });
            let invite = entry("Direct invite or server code");
            controls.append(&invite);
            invite.set_visible(guest);
            controls.append(&address);
            let buttons = row(7);
            let submit = gtk::Button::with_label(if guest {
                "Join party"
            } else if sync {
                "Create"
            } else {
                "Start party"
            });
            submit.set_sensitive(false);
            buttons.append(&submit);
            let cancel = gtk::Button::with_label("Cancel");
            cancel.connect_clicked(move |_| show(None));
            buttons.append(&cancel);
            controls.append(&buttons);
            for input in [&address, &invite] {
                let (address, invite, submit) =
                    (address.downgrade(), invite.downgrade(), submit.downgrade());
                input.connect_changed(move |_| {
                    if let (Some(address), Some(invite), Some(submit)) =
                        (address.upgrade(), invite.upgrade(), submit.upgrade())
                    {
                        let code = invite.text();
                        let direct = guest && code.trim().starts_with("shelfskip:");
                        address.set_visible(!direct);
                        submit.set_sensitive(
                            (!guest || !code.trim().is_empty())
                                && (direct || !address.text().trim().is_empty()),
                        );
                    }
                });
            }
            let (weak_address, weak_invite) = (address.downgrade(), invite.downgrade());
            submit.connect_clicked(move |submit| {
                if let (Some(address), Some(invite)) = (weak_address.upgrade(), weak_invite.upgrade()) {
                    let (address, invite) = (address.text(), invite.text());
                    submit.set_sensitive(false);
                    run(if sync { json!({"action":"sync","name":"create","value":address.trim()}) }
                        else { json!({"action":"party","endpoint":address.trim(),"invite":guest.then(|| invite.trim())}) });
                }
            });
            if guest {
                invite.grab_focus();
            } else {
                address.grab_focus();
            }
        } else {
            let direct = gtk::Button::with_label("Host directly");
            direct.connect_clicked(move |_| run(json!({"action":"party","direct":true})));
            controls.append(&direct);
            for (label, form) in [
                ("Host a party", "host"),
                ("Join a party", "guest"),
                ("Jellyfin SyncPlay", "sync"),
            ] {
                if form == "sync" && !jellyfin {
                    continue;
                }
                let button = gtk::Button::with_label(label);
                let show = show.clone();
                button.connect_clicked(move |_| show(Some(form)));
                controls.append(&button);
            }
        }
    }
}

impl Drop for SeasonTogether {
    fn drop(&mut self) {
        if let Some(ticket) = self.state.borrow_mut().ticket.take() {
            self.bus
                .send(json!({"action":"season_together_close","ticket":ticket}));
        }
    }
}

/// The shortcut list, while it is open.
pub(super) struct Keys {
    /// The action waiting for new keys.
    waiting: Rc<RefCell<Option<String>>>,
    rows: Vec<KeyRow>,
    surface: glib::WeakRef<gtk::Widget>,
}
struct KeyRow {
    id: String,
    key: gtk::Button,
    reset: gtk::Button,
    note: gtk::Box,
}
const PAIR_PREFERENCES: [&str; 3] = ["best", "Plex", "Jellyfin"];

struct PairRow {
    id: String,
    kind: String,
    choice: Cell<Option<usize>>,
    candidates: RefCell<Vec<usize>>,
    source: glib::WeakRef<gtk::DropDown>,
    preference: glib::WeakRef<gtk::DropDown>,
    preference_row: glib::WeakRef<gtk::Box>,
}

fn refresh_pair_choices(rows: &[PairRow], secondary: &[Value], syncing: &Cell<bool>) {
    let taken: HashSet<_> = rows.iter().filter_map(|row| row.choice.get()).collect();
    syncing.set(true);
    for row in rows {
        let Some(source) = row.source.upgrade() else {
            continue;
        };
        let selected = row.choice.get();
        let candidates: Vec<_> = secondary
            .iter()
            .enumerate()
            .filter_map(|(i, library)| {
                (library["library_type"] == row.kind && (selected == Some(i) || !taken.contains(&i)))
                    .then_some(i)
            })
            .collect();
        if *row.candidates.borrow() != candidates {
            let labels: Vec<_> = std::iter::once("Keep separate")
                .chain(candidates.iter().map(|&i| s(&secondary[i]["title"])))
                .collect();
            source.set_model(Some(&gtk::StringList::new(&labels)));
        }
        let index = selected.and_then(|i| candidates.iter().position(|&candidate| i == candidate));
        source.set_selected(index.map_or(0, |i| i as u32 + 1));
        source.set_sensitive(!candidates.is_empty());
        row.candidates.replace(candidates);
        if let Some(preference) = row.preference_row.upgrade() {
            preference.set_visible(selected.is_some());
        }
    }
    syncing.set(false);
}

pub(super) struct Palette {
    query: gtk::Entry,
    results: gtk::ListBox,
    commands: bool,
    page: RefCell<Value>,
}
const SHADERS: [Shader; 5] = [
    Shader::Off,
    Shader::NvScaler,
    Shader::Anime4K,
    Shader::ArtCnnC4F16,
    Shader::ArtCnnC4F32,
];
pub(super) const NAMES: [&str; 5] = ["Off", "NVScaler", "Anime4K", "ArtCNN C4F16", "ArtCNN C4F32"];

pub(super) fn shader_choice(value: &Value) -> (usize, Option<usize>) {
    let shader: Shader = serde_json::from_value(value.clone()).unwrap_or_default();
    let preset = Shader::ANIME4K_PRESETS.iter().position(|&p| p == shader);
    let family = if preset.is_some() {
        Shader::Anime4K
    } else {
        shader
    };
    (
        SHADERS
            .iter()
            .position(|&s| s == family)
            .unwrap_or_default(),
        preset,
    )
}

fn field(b: &gtk::Box, label: &str, w: &impl IsA<gtk::Widget>) {
    let r = row(10);
    let l = text(label, "caption");
    l.set_hexpand(true);
    r.append(&l);
    r.append(w);
    b.append(&r)
}
/// A row that steps a player control without closing whatever holds it.
fn adjust(b: &gtk::Box, label: &str, name: &'static str, bus: &Bus) {
    let r = row(4);
    let l = text(label, "caption");
    l.set_hexpand(true);
    r.append(&l);
    for (glyph, value, verb) in [("−", -1, "Decrease"), ("+", 1, "Increase")] {
        let btn = bus.btn(
            glyph,
            "",
            "flat circular",
            json!({"ui":"control","name":name,"value":value}),
        );
        let tip = format!("{verb} {label}");
        btn.set_tooltip_text(Some(tip.as_str()));
        btn.update_property(&[gtk::accessible::Property::Label(tip.as_str())]);
        r.append(&btn);
    }
    b.append(&r);
}
fn check(active: bool, bus: &Bus, key: &'static str) -> gtk::Switch {
    let toggle = gtk::Switch::builder().active(active).build();
    let b = bus.clone();
    toggle.connect_active_notify(move |t| {
        b.send(json!({"ui":"preferences","key":key,"value":t.is_active()}))
    });
    toggle
}
const NEXT: [u64; 4] = [0, 5, 10, 20];
const HIDE: [u64; 5] = [2, 3, 5, 10, 0];
fn megabytes(mb: u64) -> String {
    if mb < 1000 {
        format!("{mb} MB")
    } else {
        format!("{},{:03} MB", mb / 1000, mb % 1000)
    }
}
const DOWNLOADS: [&str; 3] = ["original", "full_hd", "hd"];
fn quality(v: &Value) -> &'static str {
    match s(v) {
        "full_hd" => "1080p",
        "hd" => "720p",
        "sd" => "480p",
        _ => "Original",
    }
}
fn day(v: &Value) -> String {
    glib::DateTime::from_unix_local(n(v) as i64)
        .and_then(|dt| dt.format("%a %H:%M"))
        .map(|s| s.to_string())
        .unwrap_or_default()
}

fn programme_details(panel: &gtk::Box, programme: &Value) {
    let title = text(s(&programme["title"]), "heading");
    title.set_ellipsize(gtk::pango::EllipsizeMode::None);
    title.set_wrap(true);
    panel.append(&title);
    panel.append(&text(&format!("{} to {}", day(&programme["start"]), day(&programme["end"])), "caption"));
}
impl Ui {
    pub(super) fn close_panel(&mut self) {
        self.close_shortcut_editor();
        if self.describe.take().is_some() {
            self.host.borrow_mut().send(json!({"action":"describe","op":"close"}));
        }
        self.cancel_title_cast();
        if self.planning {
            self.planning = false;
            self.host.borrow_mut().send(json!({"action":"cancel_plan"}));
        }
        if let Some(d) = self.dialog.take() {
            d.force_close()
        }
        self.palette = None;
        self.keys = None;
        self.recording = Value::Null;
        self.home_panel.set(None);
    }
    fn panel(&mut self, title: &str, width: i32, height: i32) -> gtk::Box {
        self.close_panel();
        let dialog = adw::Dialog::builder()
            .title(title)
            .content_width(width)
            .content_height(height)
            .follows_content_size(height == -1)
            .build();
        let view = adw::ToolbarView::new();
        view.add_top_bar(&adw::HeaderBar::new());
        let body = col(14);
        pad(&body, 20, 16);
        let scroll = scroll(&body);
        if height == -1 {
            scroll.set_width_request(width);
            scroll.set_propagate_natural_height(true);
            scroll.set_vscrollbar_policy(gtk::PolicyType::Automatic);
        }
        view.set_content(Some(&rail::Rail::scroll(&scroll)));
        dialog.set_child(Some(&view));
        dialog.present(Some(&self.win));
        self.dialog = Some(dialog);
        body
    }
    pub(super) fn playlist_panel(&mut self, event: &Value) {
        let adding = event["event"] == "playlist_choices";
        let collection = event["collection"] == true;
        self.close_panel();
        let dialog = adw::Dialog::builder()
            .title(match (adding, collection) {
                (true, true) => "Add to collection",
                (false, true) => "Edit collection",
                (true, false) => "Add to playlist",
                (false, false) => "Edit playlist",
            })
            .content_width(420)
            .follows_content_size(true)
            .build();
        let view = adw::ToolbarView::new();
        view.add_top_bar(&adw::HeaderBar::new());
        let body = col(6);
        pad(&body, 16, 12);
        let width = (self.win.width() - 80).clamp(230, 388);
        body.set_width_request(width);
        let b = col(6);
        let rows = list(&event["items"]);
        if adding {
            let name = entry(if collection {
                "Collection name"
            } else {
                "Playlist name"
            });
            name.set_max_length(128);
            let line = row(6);
            line.append(&name);
            let bus = self.bus.clone();
            let id = self.route["id"].clone();
            let scope = event["scope"].clone();
            let weak = name.downgrade();
            let label = if collection { "New collection" } else { "New playlist" };
            let create = button(
                "",
                "add",
                "flat circular",
                move || {
                    if let Some(name) = weak.upgrade() {
                        bus.send(json!({"action":"playlist_create","id":id,"scope":scope,"collection":collection,"name":name.text().as_str()}));
                    }
                },
            );
            create.set_tooltip_text(Some(label));
            create.update_property(&[gtk::accessible::Property::Label(label)]);
            create.set_sensitive(false);
            let enabled = create.downgrade();
            name.connect_changed(move |e| {
                if let Some(button) = enabled.upgrade() {
                    button.set_sensitive(!e.text().trim().is_empty());
                }
            });
            line.append(&create);
            body.append(&line);
        }
        if rows.is_empty() {
            b.append(&text(
                match (adding, collection) {
                    (true, true) => "No editable collections",
                    (false, true) => "This collection is empty",
                    (true, false) => "No editable playlists",
                    (false, false) => "This playlist is empty",
                },
                "caption",
            ));
        }
        for (index, item) in rows.iter().enumerate() {
            let name = s(&item["title"]);
            let mut action = json!({"id":self.route["id"],"scope":event["scope"]});
            if adding {
                action["action"] = json!("playlist_add");
                action["collection"] = json!(collection);
                action["playlist"] = item["id"].clone();
                b.append(&self.bus.btn(name, "queue", "flat", action));
            } else {
                action["action"] = json!("playlist_remove");
                action["entry"] = item["id"].clone();
                let line = row(12);
                let label = text(name, "");
                label.set_hexpand(true);
                line.append(&label);
                for (down, next, title, icon) in [
                    (false, index.checked_sub(1), "Move up", "go-up-symbolic"),
                    (true, index.checked_add(1), "Move down", "go-down-symbolic"),
                ] {
                    if event["ordered"] == false {
                        break;
                    }
                    let neighbor = next.and_then(|n| rows.get(n));
                    let button = self.bus.tool(icon, title, json!({"action":"playlist_move","id":action["id"],"scope":action["scope"],"entry":item["id"],"neighbor":neighbor.map(|n| &n["id"]),"down":down}));
                    button.set_sensitive(neighbor.is_some());
                    button.update_property(&[gtk::accessible::Property::Label(&format!(
                        "{title}: {name}"
                    ))]);
                    line.append(&button);
                }
                let remove = self.bus.tool("list-remove-symbolic", "Remove", action);
                remove.update_property(&[gtk::accessible::Property::Label(&format!(
                    "Remove {name}"
                ))]);
                line.append(&remove);
                b.append(&line);
            }
        }
        let limit = (self.win.height() - 180).clamp(80, 420);
        if b.measure(gtk::Orientation::Vertical, width).1 > limit {
            let list = gtk::ScrolledWindow::builder()
                .child(&b)
                .hscrollbar_policy(gtk::PolicyType::Never)
                .min_content_height(limit)
                .build();
            body.append(&rail::Rail::scroll(&list));
        } else {
            body.append(&b);
        }
        if !adding && event["delete_version"].is_string() {
            let delete = self.bus.tool("delete", if collection { "Delete collection…" } else { "Delete playlist…" }, json!({
                "ui":"confirm_playlist_delete", "id":self.route["id"],
                "scope":event["scope"], "title":event["title"], "delete_version":event["delete_version"], "collection":collection
            }));
            delete.set_halign(gtk::Align::Start);
            body.append(&delete);
        }
        view.set_content(Some(&body));
        dialog.set_child(Some(&view));
        dialog.present(Some(&self.win));
        self.dialog = Some(dialog);
    }
    pub(super) fn login(&mut self, jelly: bool, pair: bool) {
        let form = if pair {
            self.panel("Combine libraries", 420, 480)
        } else {
            if self.form.parent().is_none() {
                let split = row(0);
                split.set_homogeneous(true);
                split.set_vexpand(true);
                split.append(&self.form);
                split.append(&self.wall);
                self.content.append(&split);
                self.content.set_vexpand(true)
            }
            clear(&self.form);
            self.form.clone()
        };
        let remember = self.remember.clone();
        let b = self.bus.clone();
        if jelly {
            form.append(&text("Jellyfin", "heading"));
            let url = entry("Server address");
            let user = entry("Username");
            let password = gtk::PasswordEntry::builder()
                .placeholder_text("Password")
                .show_peek_icon(true)
                .build();
            let http = gtk::CheckButton::with_label("Allow HTTP on this private network");
            form.append(&url);
            form.append(&user);
            form.append(&password);
            form.append(&http);
            let pass = password.downgrade();
            let submit = move |action: &str| {
                if let Some(pass) = pass.upgrade() {
                    b.send(json!({"action":action,"url":url.text().as_str().trim(),"user":user.text().as_str().trim(),"password":pass.text().as_str(),"http":http.is_active(),"remember":remember.is_active(),"pair":pair}));
                    pass.set_text("")
                }
            };
            let enter = submit.clone();
            password.connect_activate(move |_| enter("password"));
            let sign = submit.clone();
            form.append(&button("Sign in", "", "suggested-action pill", move || {
                sign("password")
            }));
            form.append(&button("Quick Connect", "", "pill", move || {
                submit("quick")
            }));
            if !pair {
                form.append(&self.bus.btn("Back", "back", "flat", json!({"ui":"login"})))
            }
        } else {
            let logo = gtk::Image::from_paintable(Some(
                &gdk::Texture::from_bytes(&glib::Bytes::from_static(include_bytes!(
                    "../../../assets/launcher/linux/hicolor/256x256/apps/com.sammykins.Shelfskip.png"
                )))
                .unwrap(),
            ));
            logo.set_pixel_size(78);
            form.append(&logo);
            for (label, class) in [
                ("Shelfskip", "brand"),
                ("Connect your media server", "caption"),
            ] {
                let l = text(label, class);
                l.set_xalign(0.5);
                form.append(&l)
            }
            let providers = row(10);
            providers.set_homogeneous(true);
            providers.set_margin_top(8);
            let plex = button("Plex", "", "provider", move || {
                b.send(json!({"action":"plex","remember":remember.is_active(),"pair":pair}))
            });
            let jelly = self
                .bus
                .btn("Jellyfin", "", "provider", json!({"ui":"jelly"}));
            for (button, symbol, class) in [(&plex, "❯", "plex"), (&jelly, "△", "jelly")] {
                button
                    .child()
                    .unwrap()
                    .downcast::<gtk::Box>()
                    .unwrap()
                    .prepend(&text(symbol, class));
                providers.append(button)
            }
            form.append(&providers);
            form.append(&self.remember);
        }
    }
    fn palette(&mut self, commands: bool, seed: &str) {
        let b = if commands {
            self.panel("Commands", 565, 480)
        } else {
            self.panel("Search", 320, -1)
        };
        let query = entry(if commands {
            "Search titles and commands"
        } else {
            "Search library"
        });
        let results = gtk::ListBox::new();
        results.add_css_class("boxed-list");
        results.set_selection_mode(gtk::SelectionMode::Single);
        b.append(&query);
        b.append(&results);
        let bus = self.bus.clone();
        query.connect_changed(move |q| bus.send(json!({"ui":"find","text":q.text().as_str()})));
        let keys = gtk::EventControllerKey::new();
        keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        let r = results.clone();
        let host = self.host.clone();
        let bus = self.bus.clone();
        let playing = self.play.active();
        keys.connect_key_pressed(move |_, k, _, mods| {
            if commands
                && let Some(key) = player::chord(k, mods)
                && let Some(action) = host.borrow().shortcuts().find(playing, &key)
                && action.id == "shortcuts"
            {
                bus.send(json!({"ui":"activate","do":player::command(action.id)}));
                return Propagation::Stop;
            }
            let i = r.selected_row().map_or(0, |v| v.index());
            match k {
                Key::Up | Key::Down => {
                    if let Some(row) = r.row_at_index(i + if k == Key::Up { -1 } else { 1 }) {
                        r.select_row(Some(&row));
                        if let Some(scroll) = r
                            .ancestor(gtk::ScrolledWindow::static_type())
                            .and_then(|w| w.downcast::<gtk::ScrolledWindow>().ok())
                            && let Some(bounds) = row.compute_bounds(&r)
                        {
                            let y = f64::from(bounds.y());
                            scroll
                                .vadjustment()
                                .clamp_page(y, y + f64::from(bounds.height()) + 62.)
                        }
                    }
                }
                Key::Return | Key::KP_Enter => {
                    if let Some(btn) = r
                        .selected_row()
                        .and_then(|r| r.child())
                        .and_then(|w| w.downcast::<gtk::Button>().ok())
                    {
                        btn.emit_clicked()
                    }
                }
                _ => return Propagation::Proceed,
            }
            Propagation::Stop
        });
        query.add_controller(keys);
        self.palette = Some(Palette {
            query: query.clone(),
            results,
            commands,
            page: RefCell::default(),
        });
        query.set_text(seed);
        query.grab_focus();
        query.set_position(-1);
        self.palette_results(&Value::Null);
    }
    pub(super) fn palette_results(&self, page: &Value) {
        let Some(p) = &self.palette else { return };
        *p.page.borrow_mut() = page.clone();
        self.draw_palette(p);
    }
    pub(super) fn refresh_palette(&self) {
        if let Some(p) = &self.palette
            && p.commands
        {
            self.draw_palette(p);
        }
    }
    fn draw_palette(&self, p: &Palette) {
        let page = p.page.borrow();
        p.results.remove_all();
        let query = p.query.text().trim().to_lowercase();
        let add = |title: &str, icon: &str, key: &str, m: Value| {
            let b = self.bus.btn(
                title,
                icon,
                "flat palette-row",
                json!({"ui":"activate","do":m}),
            );
            let line = b.child().and_downcast::<gtk::Box>().unwrap();
            line.set_halign(Align::Fill);
            if !key.is_empty() {
                line.append(&spacer());
                line.append(&text(key, "eyebrow"));
                b.update_property(&[gtk::accessible::Property::Label(&format!("{title}, {key}"))]);
            }
            p.results.append(&b)
        };
        let found = |words: &str| {
            let words = words.to_lowercase();
            query.split_whitespace().all(|part| words.contains(part))
        };
        let playing = self.play.active();
        let alone = self.party.is_null() && self.group.is_null();
        if !p.commands && !playing && self.account["describe"] == true
            && (query.is_empty() || !page.is_null() && list(&page["items"]).is_empty() && list(&page["groups"]).is_empty())
        {
            add("Describe a title", "", "", json!({"ui":"describe_open","seed":p.query.text().as_str()}));
        }
        if p.commands {
            self.palette_commands(playing, alone, &found, &add);
        }
        if (!playing || alone) && !(p.commands && query.is_empty()) {
            if !p.commands && !playing {
                for group in list(&page["groups"]) {
                    let person = group["kind"] == "person_search";
                    add(
                        s(&group["title"]),
                        if person { "account" } else { "library" },
                        if person {
                            "Person"
                        } else if group["kind"] == "collection" {
                            "Collection or playlist"
                        } else {
                            "Genre"
                        },
                        catalogue::open_group(group),
                    );
                }
            }
            let mut titles: Vec<_> = if page.is_null() {
                list(&self.home["resume"])
                    .iter()
                    .filter(|item| found(&format!("{} {}", title(item), s(&item["series_title"]))))
                    .collect()
            } else {
                list(&page["items"]).iter().collect()
            };
            titles.sort_by_key(|item| {
                std::cmp::Reverse((n(&item["resume"]) > 0, n(&item["last_played"])))
            });
            for item in titles.into_iter().take(18) {
                let t = title(item);
                let pos = n(&item["resume"]);
                let play = json!({"action":catalogue::play_action(item),"id":item["id"]});
                if p.commands && pos > 0 {
                    add(&format!("Resume {t} · {}", clock(pos)), "play", "", play)
                } else if playing {
                    add(&format!("Play {t}"), "play", "", play)
                }
                if !playing {
                    add(&t, "info", "", open(item))
                }
            }
            if !query.is_empty() && !playing {
                add(
                    "Show all results",
                    "search",
                    "",
                    json!({"action":"page","kind":"search","query":query,"groups":!p.commands}),
                )
            }
        }
        p.results.select_row(p.results.row_at_index(0).as_ref());
    }
    /// Help first, then what is on screen, Cast devices, places and settings.
    fn palette_commands(
        &self,
        playing: bool,
        alone: bool,
        found: &impl Fn(&str) -> bool,
        add: &impl Fn(&str, &str, &str, Value),
    ) {
        let guest = self.guest();
        let casting = self.play.status["casting"] == true;
        let mut now = vec![];
        for (on, name) in [
            (!self.party["timeline"].is_null(), "party"),
            (!self.group.is_null(), "sync"),
            (casting, "casting"),
            (self.play.ready["item"]["kind"] == "Channel", "live"),
        ] {
            if on {
                now.push(name)
            }
        }
        let shared = self.host.borrow().shortcuts().event();
        let row = |id: &str| {
            let action = list(&shared["actions"]).iter().find(|a| a["id"] == id)?;
            let key = s(&action["keys"][0]["label"]);
            Some((action, key.to_owned()))
        };
        let shortcut = |id: &str, icon: &str| {
            if let Some((action, key)) = row(id)
                && found(&format!("{} {}", s(&action["name"]), s(&action["words"])))
                && let Some(m) = player::command(id)
            {
                add(s(&action["name"]), icon, &key, m)
            }
        };
        shortcut(
            "shortcuts",
            "preferences-desktop-keyboard-shortcuts-symbolic",
        );
        let plain = |label: &str, icon: &str, m: Value| {
            if found(label) {
                add(label, icon, "", m)
            }
        };
        if playing {
            plain("Audio and subtitles", "audio", json!({"ui":"tracks"}));
            plain("Playback options", "settings", json!({"ui":"options"}));
            for action in list(&shared["actions"]) {
                let id = s(&action["id"]);
                if action["place"] != "player"
                    || list(&action["unavailable_in"])
                        .iter()
                        .any(|c| now.contains(&s(c)))
                {
                    continue;
                }
                let (mut name, mut words) = (s(&action["name"]), s(&action["words"]));
                let mut m = if action["kind"] == "hold" {
                    json!({"ui":"control","name":"finish","value":id})
                } else if let Some(m) = player::command(id) {
                    m
                } else {
                    continue;
                };
                if guest {
                    // The host keeps the clock.
                    match id {
                        "pause" => {
                            (name, words) = ("Ask to pause", "play");
                            m = json!({"action":"party_action","name":"request","sequence":self.party["timeline"]["sequence"],"value":true})
                        }
                        "start" | "next" => continue,
                        _ if action["kind"] == "hold" => continue,
                        _ if id.starts_with("back_") || id.starts_with("forward_") => continue,
                        _ => {}
                    }
                }
                let key = s(&action["keys"][0]["label"]);
                let key = if action["kind"] == "hold" && !key.is_empty() {
                    format!("Hold {key}")
                } else {
                    key.to_owned()
                };
                if found(&format!("{name} {words}")) {
                    add(name, "", &key, m)
                }
            }
        } else if self.route["action"] == "details" && !self.data["item"].is_null() {
            let item = &self.data["item"];
            let id = &item["id"];
            let resume = n(&item["resume"]);
            plain(
                &if resume > 0 {
                    format!("Resume {}", clock(resume))
                } else {
                    "Play".into()
                },
                "play",
                json!({"action":catalogue::play_action(item),"id":id}),
            );
            let watched = item["watched"] == true;
            plain(
                if watched {
                    "Mark unwatched"
                } else {
                    "Mark watched"
                },
                "watched",
                json!({"action":"watched","id":id,"value":!watched}),
            );
            let saved = self.watchlisted(id, &self.data);
            plain(
                if saved {
                    "Remove from Watchlist"
                } else {
                    "Add to Watchlist"
                },
                "bookmark",
                json!({"action":"watchlist","id":id,"value":!saved}),
            );
            plain("Download", "download", json!({"action":"plan","id":id}));
            if !catalogue::copies(&self.data).is_empty() {
                plain("File details", "info", json!({"ui":"files"}));
            }
            if self.can_cast_title() {
                plain("Cast", "cast", json!({"ui":"title_cast_picker"}));
                for r in list(&self.receivers["receivers"]) {
                    plain(
                        &format!("Cast to {}", receiver_name(r)),
                        "cast",
                        json!({"ui":"title_cast_to","id":id,"receiver":r["id"]}),
                    );
                }
            }
        }
        if alone && playing {
            if casting {
                plain("Play here", "play", player::control("play_here"));
            }
            let devices = list(&self.receivers["receivers"]);
            for r in devices {
                plain(
                    &format!("Cast to {}", s(&r["name"])),
                    "cast",
                    json!({"ui":"receiver","id":r["id"],"name":r["name"]}),
                );
            }
        }
        if alone
            && (playing || self.can_search_title())
            && list(&self.receivers["receivers"]).is_empty()
        {
            plain(
                "Look for Cast devices",
                "cast",
                json!({"action":"receivers"}),
            );
        }
        if playing {
            plain("Watch Together", "party", json!({"ui":"party"}));
        } else {
            for (label, icon, m) in [
                ("Home", "home", go("home")),
                ("Library", "library", go("libraries")),
                ("Downloads", "download", go("downloads")),
                ("Live TV", "live-tv", go("channels")),
            ]
            .into_iter()
            .chain(self.destinations())
            {
                // The shared list supplies these with their keys.
                if !matches!(label, "Settings" | "Keyboard shortcuts") {
                    plain(label, icon, m)
                }
            }
            shortcut("refresh", "refresh");
        }
        shortcut("settings", "settings");
    }
    fn shortcut_panel(&mut self, from_settings: bool) {
        let (b, surface): (gtk::Box, gtk::Widget) = if from_settings {
            let Some(opener) = self
                .dialog
                .as_ref()
                .and_then(AdwDialogExt::focus)
                .filter(|w| w.has_css_class("settings-shortcut-trigger"))
            else {
                return;
            };
            let Some(nav) = opener
                .ancestor(adw::NavigationView::static_type())
                .and_downcast::<adw::NavigationView>()
            else {
                return;
            };
            let view = adw::ToolbarView::new();
            view.add_top_bar(&adw::HeaderBar::new());
            let b = col(14);
            pad(&b, 20, 16);
            let scroller = scroll(&b);
            scroller.set_propagate_natural_height(true);
            scroller.set_max_content_height(510);
            view.set_content(Some(&rail::Rail::scroll(&scroller)));
            let page = adw::NavigationPage::new(&view, "Keyboard shortcuts");
            let weak = opener.downgrade();
            let bus = self.bus.clone();
            page.connect_hidden(move |_| {
                if let Some(opener) = weak.upgrade().filter(|w| w.is_mapped()) {
                    opener.grab_focus();
                }
                bus.send(json!({"ui":"settings_keys_closed"}));
            });
            nav.push(&page);
            (b, view.upcast())
        } else {
            let b = self.panel("Keyboard shortcuts", 500, 560);
            (b, self.dialog.as_ref().unwrap().clone().upcast())
        };
        let waiting = Rc::new(RefCell::new(None::<String>));
        let keys = gtk::EventControllerKey::new();
        keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        let (bus, pending) = (self.bus.clone(), waiting.clone());
        keys.connect_key_pressed(move |_, k, _, mods| {
            let Some(id) = pending.borrow().clone() else {
                return Propagation::Proceed;
            };
            if matches!(k, Key::Escape | Key::Tab | Key::ISO_Left_Tab) {
                bus.send(json!({"ui":"rebind","id":null}));
                return if k == Key::Escape {
                    Propagation::Stop
                } else {
                    Propagation::Proceed
                };
            }
            if let Some(key) = player::chord(k, mods) {
                bus.send(json!({"ui":"rebind","id":null}));
                bus.send(json!({"action":"set_shortcut","id":id,"key":key}));
            }
            Propagation::Stop
        });
        surface.add_controller(keys);
        let shared = self.host.borrow().shortcuts().event();
        let mut rows = vec![];
        let mut places = [
            ("everywhere", "Everywhere"),
            ("browsing", "Browsing"),
            ("player", "Player"),
        ];
        if self.play.active() {
            places.rotate_right(1)
        }
        for (place, label) in places {
            b.append(&text(label, "heading"));
            for action in list(&shared["actions"])
                .iter()
                .filter(|a| a["place"] == place)
            {
                let id = &action["id"];
                let line = row(6);
                let name = text(s(&action["name"]), "caption");
                name.set_hexpand(true);
                line.append(&name);
                let reset = self.bus.tool(
                    "start-over",
                    &format!("Reset {}", s(&action["name"])),
                    json!({"ui":"reset_shortcut","id":id}),
                );
                line.append(&reset);
                let key = gtk::Button::new();
                let bus = self.bus.clone();
                let m = json!({"ui":"rebind","id":id});
                key.connect_clicked(move |_| bus.send(m.clone()));
                line.append(&key);
                let note = row(6);
                note.set_halign(Align::End);
                b.append(&line);
                b.append(&note);
                rows.push(KeyRow {
                    id: s(id).into(),
                    key,
                    reset,
                    note,
                });
            }
        }
        b.append(&self.bus.btn(
            "Reset all shortcuts",
            "",
            "",
            json!({"ui":"reset_shortcut"}),
        ));
        self.keys = Some(Keys {
            waiting,
            rows,
            surface: surface.downgrade(),
        });
        self.show_keys();
    }
    fn show_keys(&self) {
        let Some(keys) = &self.keys else { return };
        let shared = self.host.borrow().shortcuts().event();
        let waiting = keys.waiting.borrow();
        for row in &keys.rows {
            let Some(action) = list(&shared["actions"]).iter().find(|a| a["id"] == row.id) else {
                continue;
            };
            let names: Vec<_> = list(&action["keys"])
                .iter()
                .map(|k| s(&k["label"]))
                .collect();
            let label = match (names.is_empty(), action["kind"] == "hold") {
                (true, _) => "Not set".to_owned(),
                (_, true) => format!("Hold {}", names.join(", ")),
                _ => names.join(", "),
            };
            row.key.set_label(if waiting.as_ref() == Some(&row.id) {
                "Press new keys"
            } else {
                &label
            });
            row.key
                .update_property(&[gtk::accessible::Property::Label(&format!(
                    "{}, {label}. Change",
                    s(&action["name"])
                ))]);
            row.reset.set_visible(action["changed"] == true);
            clear(&row.note);
            row.note.set_visible(false);
        }
    }
    /// Say why a key wasn't saved, beside the action it was meant for.
    /// False when no row is waiting for the message, so it can go to a toast.
    pub(super) fn key_problem(&self, message: &str, request: Option<&Value>) -> bool {
        let Some(keys) = &self.keys else {
            return false;
        };
        let id = request.map_or(self.last_key.as_str(), |r| s(&r["id"]));
        let Some(row) = keys.rows.iter().find(|r| r.id == id) else {
            return false;
        };
        clear(&row.note);
        row.note.append(&text(message, "eyebrow"));
        if let Some(request) = request {
            let mut take = request.clone();
            take["move"] = json!(true);
            row.note.append(&self.bus.btn("Move it", "", "", take));
            row.note.append(
                &self
                    .bus
                    .btn("Cancel", "", "flat", json!({"ui":"rebind","id":null})),
            );
        }
        row.note.set_visible(true);
        true
    }
    pub(super) fn refresh_title_cast_picker(&mut self) {
        if self
            .dialog
            .as_ref()
            .is_some_and(|d| d.title() == "Cast title")
        {
            if self.can_cast_title() {
                self.title_cast_picker();
            } else {
                self.close_panel();
            }
        }
    }
    fn title_cast_picker(&mut self) {
        let b = self.panel("Cast title", 390, 310);
        let id = &self.data["item"]["id"];
        for r in list(&self.receivers["receivers"]) {
            b.append(&self.bus.btn(
                receiver_name(r),
                "cast",
                "",
                json!({"ui":"title_cast_to","id":id,"receiver":r["id"]}),
            ));
        }
    }
    fn cast_title_to(&mut self, id: &Value, receiver: &Value) {
        if !self.can_cast_title() || *id != self.data["item"]["id"] || !receiver.is_string() {
            return;
        }
        let Some(device) = list(&self.receivers["receivers"])
            .iter()
            .find(|r| r["id"] == *receiver)
        else {
            self.say("That Cast device is no longer available");
            return;
        };
        let name = receiver_name(device).to_owned();
        let version = self.version.borrow().clone();
        // Like Play, let the host resume the chosen copy at its own saved position.
        // Unlike Play on an episode, direct Cast never goes through play_queue.
        let play = json!({"action":"play","id":id,"version":version,"receiver":receiver});
        let play_here =
            json!({"action":catalogue::play_action(&self.data["item"]),"id":id,"version":version});
        let b = self.panel("Connecting to Cast device", 390, 200);
        b.append(&text(&format!("Connecting to {name}…"), "heading"));
        b.append(
            &gtk::Spinner::builder()
                .spinning(true)
                .height_request(36)
                .build(),
        );
        b.append(
            &self
                .bus
                .btn("Cancel", "", "pill", json!({"ui":"cancel_title_cast"})),
        );
        self.title_cast = Some(TitleCast {
            play_here,
            receiver: name,
        });
        self.title_cast_cancelled = false;
        self.host.borrow_mut().send(play);
    }
    pub(super) fn title_cast_failed(&mut self, message: &str) {
        let Some(cast) = self.title_cast.take() else {
            return;
        };
        let b = self.panel("Couldn’t cast", 400, 200);
        b.append(&text(
            &format!("Couldn’t play on {}", cast.receiver),
            "heading",
        ));
        if !message.is_empty() {
            let note = text(message, "caption");
            note.set_wrap(true);
            note.set_ellipsize(gtk::pango::EllipsizeMode::None);
            b.append(&note);
        }
        b.append(
            &self
                .bus
                .btn("Play here", "play", "suggested-action pill", cast.play_here),
        );
    }
    pub(super) fn panel_request(&mut self, m: Value) {
        match s(&m["ui"]) {
            "confirm_playlist_delete" => {
                let collection = m["collection"] == true;
                let alert = adw::AlertDialog::new(
                    Some(if collection {
                        "Delete collection?"
                    } else {
                        "Delete playlist?"
                    }),
                    Some(&format!(
                        "Delete “{}”? The titles will stay in your library.",
                        s(&m["title"])
                    )),
                );
                alert.add_responses(&[
                    ("cancel", "Cancel"),
                    (
                        "delete",
                        if collection {
                            "Delete collection"
                        } else {
                            "Delete playlist"
                        },
                    ),
                ]);
                alert.set_default_response(Some("cancel"));
                alert.set_response_appearance("delete", adw::ResponseAppearance::Destructive);
                let bus = self.bus.clone();
                alert.connect_response(Some("delete"), move |_, _| {
                    bus.send(json!({"action":"playlist_delete","id":m["id"],"scope":m["scope"],"delete_version":m["delete_version"]}));
                });
                alert.present(Some(&self.win));
            }
            "login" => {
                self.close_panel();
                self.host.borrow_mut().send(json!({"action":"cancel_auth"}));
                if self.account.is_null() {
                    self.login(false, false)
                }
            }
            "jelly" => self.login(true, false),
            "onboarding" => {
                let panel = self.panel("Combine libraries", 385, 205);
                let label = if self.account["provider"] == "Plex" {
                    "Connect Jellyfin"
                } else {
                    "Connect Plex"
                };
                panel.append(&self.bus.btn(
                    label,
                    "library",
                    "suggested-action pill",
                    json!({"ui":"pair"}),
                ));
                panel.append(
                    &self
                        .bus
                        .btn("Continue to Home", "", "pill", json!({"ui":"back"})),
                );
            }
            "pair" => {
                if self.account["paired"] == true {
                    self.host.borrow_mut().send(json!({"action":"sources"}))
                } else if self.account["provider"] == "Plex" {
                    self.login(true, true)
                } else {
                    self.host.borrow_mut().send(
                        json!({"action":"plex","pair":true,"remember":self.remember.is_active()}),
                    )
                }
            }
            "palette" | "search" => self.palette(m["ui"] == "palette", s(&m["seed"])),
            "describe_open" | "describe_back" | "describe_edit" | "describe_pick" | "describe_dismiss" => self.describe_request(&m),
            "find" if self.palette.is_some() => {
                let groups = self.palette.as_ref().is_some_and(|p| !p.commands);
                self.generation += 1;
                self.art.pending.clear();
                self.palette_results(&Value::Null);
                let q = s(&m["text"]).trim();
                if !q.is_empty() {
                    self.host.borrow_mut().send(json!({"action":"page","kind":"search","query":q,"groups":groups,"request":self.generation}))
                }
            }
            "files" => {
                let chosen = self.version.borrow().clone();
                let copies = catalogue::copies(&self.data);
                let rows = copies
                    .iter()
                    .find(|c| c["id"] == chosen)
                    .or(copies.first())
                    .map(|c| catalogue::file_details(c))
                    .unwrap_or_default();
                let b = self.panel("File details", 440, 430);
                for (label, value) in rows {
                    field(&b, label, &text(&value, "eyebrow"))
                }
            }
            "settings" if self.play.active() => self.play.open_options(),
            "settings" | "libraries" => self.settings(m["ui"] == "libraries", None),
            "keys" | "settings_keys" => self.shortcut_panel(m["ui"] == "settings_keys"),
            "settings_keys_closed" => {
                if self.keys.as_ref().is_some_and(|keys| {
                    keys.surface.upgrade().is_none_or(|surface| !surface.is_mapped())
                }) {
                    self.keys = None;
                }
            }
            "rebind" => {
                if let Some(keys) = &self.keys {
                    let id = m["id"].as_str().map(str::to_owned);
                    if let Some(id) = &id {
                        self.last_key.clone_from(id)
                    }
                    keys.waiting.replace(id);
                    self.show_keys()
                }
            }
            "reset_shortcut" => {
                let id = m["id"].as_str().map(str::to_owned);
                self.last_key = id.clone().unwrap_or_default();
                let mut request = json!({"action":"reset_shortcut"});
                if let Some(id) = id {
                    request["id"] = json!(id);
                }
                self.host.borrow_mut().send(request);
            }
            "title_cast_picker" if self.can_cast_title() => self.title_cast_picker(),
            "title_cast_to" => self.cast_title_to(&m["id"], &m["receiver"]),
            "cancel_title_cast" if self.title_cast.is_some() => self.close_panel(),
            "receivers" => {
                let b = self.panel("Cast", 390, 310);
                if self.play.status["casting"] == true {
                    b.append(&self.bus.btn(
                        "Play here",
                        "play",
                        "",
                        json!({"ui":"activate","do":{"ui":"control","name":"play_here"}}),
                    ))
                }
                if list(&self.receivers["receivers"]).is_empty() {
                    b.append(&text(
                        if self.receivers["refused"] == true {
                            "Shelfskip can’t reach your local network"
                        } else {
                            "No Cast devices found"
                        },
                        "heading",
                    ));
                    b.append(&self.bus.btn(
                        "Search again",
                        "refresh",
                        "",
                        json!({"action":"receivers"}),
                    ))
                }
                for r in list(&self.receivers["receivers"]) {
                    b.append(&self.bus.btn(
                        s(&r["name"]),
                        "cast",
                        "",
                        json!({"ui":"receiver","id":r["id"],"name":r["name"]}),
                    ))
                }
            }
            "options" => self.play.open_options(),
            "tracks" | "fill_options" => self.options(m["ui"] == "tracks"),
            "find_subtitles" | "find_stremio_subtitles" => {
                self.play.ready["subtitle_language"] = m["language"].clone();
                self.bus.send(json!({"ui":"control","name":m["ui"],"value":m["language"]}));
            }
            "sync" => self
                .host
                .borrow_mut()
                .send(json!({"action":"sync","name":"list"})),
            "party" => self.party_panel(),
            "party_form" => {
                let host = m["host"] == true;
                let label = if host { "Host a party" } else { "Join a party" };
                let b = self.panel(label, 420, -1);
                let server = entry("Party server hostname");
                let code = entry("Direct invite or server code");
                if !host {
                    b.append(&code);
                    let server = server.clone();
                    code.connect_changed(move |code| {
                        server.set_visible(!code.text().trim().starts_with("shelfskip:"));
                    });
                }
                b.append(&server);
                let bus = self.bus.clone();
                b.append(&button(
                    if host { "Host" } else { "Join" },
                    "party",
                    "suggested-action",
                    move || {
                        let address = server.text();
                        let address = address.trim();
                        let url = if address.starts_with("ws://") || address.starts_with("wss://") {
                            address.to_string()
                        } else {
                            format!("wss://{address}/party")
                        };
                        let invite = (!host).then(|| code.text().to_string());
                        bus.send(json!({"action":"party","endpoint":url,"invite":invite}))
                    },
                ))
            }
            "receiver" => {
                self.close_panel();
                self.play
                    .receiver
                    .set_label(&format!("Playing on {}", s(&m["name"])));
                self.play.pending_cast = m["id"].clone();
            }
            "guide" => {
                self.selected = n(&m["index"]) as usize;
                self.live = Value::Null;
                self.guide_open = Value::Null;
                self.draw()
            }
            "guide_programme" => {
                let channel = n(&m["index"]) as usize;
                if self.selected == channel && self.live["programmes"].is_array() {
                    self.open_guide_programme(&m["programme"]);
                } else {
                    if self.selected != channel {
                        self.selected = channel;
                        self.live = Value::Null;
                    }
                    self.guide_open = m["programme"].clone();
                    self.draw();
                }
            }
            "guide_window" => {
                if n(&self.route["window"]) != n(&m["window"]) {
                    self.live = Value::Null;
                    self.previews.clear();
                    self.guide_x.set(0.);
                }
                self.guide_open = Value::Null;
                self.route["window"] = m["window"].clone();
                self.route["now"] = m["now"].clone();
                self.draw()
            }
            "planning" => {
                let panel = self.panel("Download", 420, 310);
                self.planning = true;
                panel.append(
                    &gtk::Spinner::builder()
                        .spinning(true)
                        .height_request(96)
                        .build(),
                );
                panel.append(
                    &self
                        .bus
                        .btn("Cancel", "", "pill", json!({"ui":"cancel_plan"})),
                );
            }
            "cancel_plan" => self.close_panel(),
            "download_quality" => {
                let mut plan = self.download.clone();
                plan["quality"] = m["value"].clone();
                self.request(plan)
            }
            "recording" => {
                let panel = self.panel("Programme", 420, -1);
                programme_details(&panel, &m);
                panel.append(
                    &gtk::Spinner::builder()
                        .spinning(true)
                        .height_request(24)
                        .build(),
                );
                self.host
                    .borrow_mut()
                    .send(json!({"action":"recording","index":m["index"]}));
                self.recording = m;
            }
            "keep_recording" => self.close_panel(),
            "delete_recording" => {
                let b = self.panel("Delete recording?", 390, -1);
                let message = text(&format!("This deletes {} from the server.", s(&m["title"])), "caption");
                message.set_ellipsize(gtk::pango::EllipsizeMode::None);
                message.set_wrap(true);
                message.set_wrap_mode(gtk::pango::WrapMode::WordChar);
                b.append(&message);
                let actions = row(8);
                actions.append(&self.bus.btn("Keep", "", "", json!({"ui":"keep_recording"})));
                actions.append(&self.bus.btn("Delete", "", "destructive-action", json!({"ui":"activate","do":{"action":"delete_recording","id":m["id"],"title":m["title"],"delete_key":m["delete_key"]}})));
                b.append(&actions);
            }
            "remove" => {
                let b = self.panel("Remove saved copy?", 370, 190);
                b.append(&text(s(&m["title"]), "caption"));
                b.append(&self.bus.btn(
                    "Remove",
                    "delete",
                    "destructive-action",
                    json!({"ui":"activate","do":{"action":"remove_download","key":m["key"],"generation":m["generation"]}}),
                ))
            }
            "remove_selected" => {
                let keys = self.selected_downloads.borrow();
                let count = keys.len();
                let title = format!("{count} selected download{}", if count == 1 { "" } else { "s" });
                let request = json!({"ui":"remove_ready","title":title,"keys":*keys});
                drop(keys);
                if count > 0 { self.panel_request(request); }
            }
            "remove_ready" => {
                let alert = adw::AlertDialog::new(Some("Remove completed downloads?"), Some(&format!(
                    "{}\n\nUnfinished downloads and saved progress are kept.", s(&m["title"])
                )));
                alert.add_responses(&[("cancel", "Cancel"), ("remove", "Remove")]);
                alert.set_default_response(Some("cancel"));
                alert.set_response_appearance("remove", adw::ResponseAppearance::Destructive);
                let bus = self.bus.clone();
                alert.connect_response(Some("remove"), move |_, _| {
                    bus.send(json!({"action":"remove_ready_downloads","keys":m["keys"]}));
                });
                alert.present(Some(&self.win));
            }
            _ => {}
        }
    }
    pub(super) fn panel_event(&mut self, e: Value) {
        match s(&e["event"]) {
            "updates" => {
                if let Some((button, label)) = &self.update_row
                    && let (Some(button), Some(label)) = (button.upgrade(), label.upgrade())
                {
                    let status = s(&e["status"]);
                    button.set_sensitive(e["checking"] != true);
                    label.set_text(status);
                    label.set_visible(!status.is_empty());
                    if !status.is_empty() {
                        label.announce(status, gtk::AccessibleAnnouncementPriority::Medium);
                    }
                }
            }
            "code" => {
                if self
                    .dialog
                    .as_ref()
                    .is_some_and(|d| d.title() == "Link device")
                {
                    return;
                }
                let b = self.panel("Link device", 420, 250);
                let label = if e["provider"] == "Plex" {
                    "Enter this code at plex.tv/link"
                } else {
                    "Enter this code in Jellyfin Quick Connect"
                };
                b.append(&text(label, "caption"));
                let code = text(s(&e["code"]), "code");
                code.set_selectable(true);
                b.append(&code);
                b.append(&self.bus.btn("Cancel", "", "", json!({"ui":"login"})))
            }
            "servers" | "users" => {
                let users = e["event"] == "users";
                let b = self.panel(
                    if users {
                        "Plex Home"
                    } else {
                        "Choose a server"
                    },
                    420,
                    if users { 365 } else { -1 },
                );
                if !users && e["multi"].as_bool().unwrap_or(true) {
                    let names = list(&e["names"]);
                    let selected = e["selected"].as_array();
                    let choices: Vec<_> = names
                        .iter()
                        .enumerate()
                        .map(|(index, name)| {
                            let active = selected.map_or(index == 0, |values| {
                                values.iter().any(|v| v.as_u64() == Some(index as u64))
                            });
                            let check = gtk::CheckButton::with_label(s(name));
                            check.set_active(active);
                            b.append(&check);
                            check
                        })
                        .collect();
                    let connect = button("Connect", "", "suggested-action", || {});
                    connect.set_sensitive(choices.iter().any(|c| c.is_active()));
                    let count = Rc::new(std::cell::Cell::new(
                        choices.iter().filter(|c| c.is_active()).count(),
                    ));
                    for choice in &choices {
                        let count = count.clone();
                        let connect = connect.downgrade();
                        choice.connect_toggled(move |choice| {
                            count.set(if choice.is_active() {
                                count.get() + 1
                            } else {
                                count.get() - 1
                            });
                            if let Some(connect) = connect.upgrade() {
                                connect.set_sensitive(count.get() > 0);
                            }
                        });
                    }
                    let bus = self.bus.clone();
                    connect.connect_clicked(move |_| {
                        let indices: Vec<_> = choices
                            .iter()
                            .enumerate()
                            .filter_map(|(i, c)| c.is_active().then_some(i))
                            .collect();
                        if !indices.is_empty() {
                            bus.send(json!({"action":"connect","indices":indices}));
                        }
                    });
                    b.append(&connect);
                    return;
                }
                for (index, v) in list(&e[if users { "users" } else { "names" }])
                    .iter()
                    .enumerate()
                {
                    let pin = gtk::PasswordEntry::builder()
                        .placeholder_text("PIN")
                        .build();
                    if v["protected"] == true {
                        b.append(&pin)
                    }
                    let bus = self.bus.clone();
                    b.append(&button(v.as_str().unwrap_or(s(&v["title"])),"account","",move||bus.send(json!({"action":if users{"switch"}else{"connect"},"index":index,"pin":pin.text().as_str()}))))
                }
            }
            "sources" => self.pairing(&e),
            "shortcuts" => self.show_keys(),
            "shortcut_clash" => {
                let with: Vec<_> = list(&e["with"]).iter().map(|a| s(&a["name"])).collect();
                self.key_problem(
                    &format!("Already used by {}", with.join(" and ")),
                    Some(&e["request"]),
                );
            }
            "profile" => {
                if let Some(library) = self.library_panel.upgrade() {
                    self.library_settings(&library, &e)
                }
            }
            "plan" => {
                if !self.planning {
                    return;
                }
                self.planning = false;
                let b = self.panel("Download", 420, 310);
                let bus = self.bus.clone();
                field(
                    &b,
                    "Quality",
                    &pick(
                        &["Original", "1080p", "720p"],
                        DOWNLOADS
                            .iter()
                            .position(|q| e["quality"] == *q)
                            .unwrap_or_default(),
                        move |i| bus.send(json!({"ui":"download_quality","value":DOWNLOADS[i]})),
                    ),
                );
                let fits = n(&e["fits"]);
                let count = n(&e["count"]);
                b.append(&text(
                    &format!(
                        "{}{} · {} free",
                        // The server decides the final size of a conversion.
                        if e["quality"] == "original" {
                            ""
                        } else {
                            "About "
                        },
                        size(n(&e["bytes"])),
                        size(n(&e["free"]))
                    ),
                    "caption",
                ));
                if fits == 0 || count == 0 {
                    b.append(&text(
                        if count == 0 {
                            "Already saved"
                        } else if e["limited"] == true {
                            "Exceeds download storage limit"
                        } else {
                            "Not enough free space on disk"
                        },
                        "heading",
                    ));
                    b.append(
                        &self
                            .bus
                            .btn("Manage downloads", "download", "", go("downloads")),
                    )
                } else {
                    let amount = gtk::SpinButton::with_range(1., fits.min(count) as f64, 1.);
                    amount.set_value(fits.min(count) as f64);
                    if count > 1 {
                        field(&b, "Episodes", &amount)
                    }
                    if fits < count {
                        b.append(&text(&format!("Only {fits} of {count} fit"), "caption"))
                    }
                    let bus = self.bus.clone();
                    b.append(&button(
                        "Download",
                        "download",
                        "suggested-action pill",
                        move || {
                            bus.send(json!({"action":"download","count":amount.value_as_int()}));
                            bus.send(go("downloads"))
                        },
                    ))
                }
            }
            "recording" if self.recording["index"] == e["index"] => {
                let programme = self.recording.clone();
                let b = self.panel("Programme", 420, -1);
                programme_details(&b, &programme);
                let index = &e["index"];
                if e["booked"] == true {
                    b.append(&self.bus.btn(
                        "Cancel recording",
                        "",
                        "destructive-action",
                        json!({"ui":"activate","do":{"action":"cancel_booking","programme":index}}),
                    ))
                }
                for (key, label, series) in [
                    ("once", "Record this showing", false),
                    ("series", "Record series", true),
                ] {
                    if e[key] == true {
                        b.append(&self.bus.btn(
                            label,
                            "",
                            if series { "" } else { "suggested-action" },
                            json!({"ui":"activate","do":{"action":"record","index":index,"series":series}}),
                        ))
                    }
                }
                if e["booked"] != true && e["once"] != true && e["series"] != true {
                    b.append(&text("Recording isn’t available", "caption"))
                }
            }
            "record_conflict" => {
                let b = self.panel("Recording overlaps", 420, 290);
                for t in list(&e["items"]) {
                    let line = row(18);
                    if t["start"].is_u64() {
                        line.append(&text(&day(&t["start"]), "eyebrow"));
                    }
                    line.append(&text(s(&t["title"]), "caption"));
                    b.append(&line)
                }
                if e["replaceable"] == true {
                    b.append(&self.bus.btn(
                        "Replace",
                        "",
                        "destructive-action",
                        json!({"ui":"activate","do":{"action":"record","index":e["index"],"series":e["series"],"replace":true}}),
                    ))
                }
                b.append(&self.bus.btn("Keep", "", "", json!({"ui":"cancel_plan"})))
            }
            "groups" => {
                let b = self.panel("Jellyfin SyncPlay", 420, 380);
                if !self.group.is_null() {
                    b.append(&text(s(&self.group["name"]), "heading"));
                    b.append(&self.bus.btn(
                        "Next in queue",
                        "",
                        "",
                        json!({"action":"sync","name":"next"}),
                    ));
                    b.append(&self.bus.btn(
                        "Leave group",
                        "",
                        "",
                        json!({"action":"sync","name":"leave"}),
                    ))
                } else {
                    let name = entry("Group name");
                    b.append(&name);
                    let bus = self.bus.clone();
                    b.append(&button("Create group","add","suggested-action",move||bus.send(json!({"action":"sync","name":"create","value":name.text().as_str()}))));
                    for g in list(&e["groups"]) {
                        b.append(&self.bus.btn(
                            &format!("Join {}", s(&g["name"])),
                            "party",
                            "",
                            json!({"action":"sync","name":"join","value":g["id"]}),
                        ))
                    }
                }
            }
            "group" => {
                self.group = e["group"].clone();
                if !self.group.is_null() {
                    self.title_cast_cancelled = false;
                }
                self.close_panel();
                self.say(if self.group.is_null() {
                    "Left SyncPlay"
                } else {
                    "Joined SyncPlay"
                })
            }
            "party" => {
                let was_alone = self.party.is_null();
                self.party = if e["active"] != true { Value::Null } else { e };
                if !self.party.is_null() {
                    self.title_cast_cancelled = false;
                }
                if was_alone != self.party.is_null() {
                    self.refresh_title_cast_picker();
                    self.refresh_palette();
                }
                let guest = self.guest();
                self.play.set_guest(guest);
                self.play.set_party(&self.party);
                if self.dialog.as_ref().is_some_and(|d| {
                    d.title() == "Watch Together"
                        || !self.party.is_null() && d.title().ends_with(" a party")
                }) {
                    self.party_panel()
                }
            }
            _ => {}
        }
    }
    fn party_panel(&mut self) {
        let b = self.panel("Watch Together", 455, -1);
        let p = &self.party;
        let t = &p["timeline"];
        if t.is_null() && p["active"] == true {
            b.append(&text("Connecting to party…", "heading"));
            b.append(
                &self
                    .bus
                    .btn("Leave party", "", "", json!({"action":"leave_party"})),
            );
        } else if t.is_null() {
            b.append(&self.bus.btn(
                "Host directly",
                "party",
                "",
                json!({"action":"party","direct":true}),
            ));
            for (label, host) in [("Host a party", true), ("Join a party", false)] {
                b.append(
                    &self
                        .bus
                        .btn(label, "party", "", json!({"ui":"party_form","host":host})),
                )
            }
        } else {
            let host = p["host"] == true;
            if let Some(code) = p["invite"].as_str() {
                let invite = text(s(&p["invite"]), "caption");
                invite.set_selectable(true);
                invite.set_wrap(true);
                invite.set_hexpand(true);
                let code = code.to_owned();
                let display = gtk::prelude::WidgetExt::display(&self.win);
                let bus = self.bus.clone();
                let copy = button("", "edit-copy-symbolic", "flat circular", move || {
                    display.clipboard().set_text(&code);
                    bus.send(json!({"ui":"copied"}))
                });
                copy.set_tooltip_text(Some("Copy invite"));
                copy.update_property(&[gtk::accessible::Property::Label("Copy invite")]);
                let share = row(7);
                share.append(&invite);
                share.append(&copy);
                b.append(&share);
            }
            b.append(&text(
                &format!("{} of {} ready", n(&t["ready"]), n(&t["seats"])),
                "heading",
            ));
            if let Some(title) = t["item"]["name"].as_str() {
                b.append(&self.bus.btn(
                    title,
                    "search",
                    "",
                    json!({"action":"page","kind":"search","query":title}),
                ))
            }
            let playing = t["start"].is_i64() || t["start"].is_u64();
            let waiting = n(&t["ready"]) < n(&t["seats"]);
            let asking = t["asking"].as_str().filter(|_| host);
            if let Some(guest) = asking {
                b.append(&text(&format!("{guest} asked to pause"), "caption"))
            }
            for (label, name, value, works) in [
                ("Allow pause", "answer", true, asking.is_some()),
                ("Decline pause", "answer", false, asking.is_some()),
                ("Play", "play", true, host && !playing && !waiting),
                (
                    "Play anyway",
                    "play_anyway",
                    true,
                    host && !playing && waiting,
                ),
                ("Pause", "pause", true, host && playing),
                (
                    "Ask to pause",
                    "request",
                    true,
                    !host && playing && t["request"] != "Pending",
                ),
            ] {
                if works {
                    b.append(&self.bus.btn(label,"","",json!({"action":"party_action","name":name,"sequence":t["sequence"],"value":value})))
                }
            }
            b.append(&self.bus.btn(
                "Leave party",
                "",
                "",
                json!({"ui":"activate","do":{"action":"leave_party"}}),
            ))
        }
    }
    fn options(&mut self, tracks: bool) {
        if tracks {
            let b = self.panel("Audio and subtitles", 460, 440);
            for (name, kind) in [("audio", "Audio"), ("subtitles", "Subtitle")] {
                b.append(&text(
                    if name == "audio" {
                        "Audio"
                    } else {
                        "Subtitles"
                    },
                    "heading",
                ));
                let option = |label: &str, id: &Value| {
                    let checked = self.play.status[name] == *id
                        || id == 0 && self.play.status[name].is_null();
                    b.append(&self.bus.btn(
                        label,
                        if checked { "check" } else { "" },
                        "flat",
                        json!({"ui":"activate","do":{"ui":"control","name":name,"value":id}}),
                    ))
                };
                if name == "subtitles" {
                    option("Off", &json!(0))
                }
                for t in list(&self.play.ready["tracks"])
                    .iter()
                    .filter(|t| t["kind"] == kind)
                {
                    option(s(&t["label"]), &t["id"])
                }
                if self.play.status["casting"] != true {
                    if name == "audio" {
                        if self.play.status["series_audio_available"] == true {
                            for (save, label) in [(true, "Use audio language for series"), (false, "Use library audio for series")] {
                                if save && !self.play.status["audio"].is_null() || !save && self.play.status["series_audio_saved"] == true {
                                    b.append(&self.bus.btn(label, "", "flat", json!({"ui":"activate","do":{"ui":"control","name":"series_audio","value":save}})));
                                }
                            }
                        }
                        adjust(&b, "Delay", "audio_delay", &self.bus);
                    } else {
                        if self.play.ready["online_subtitles"] == true {
                            let languages = shelfskip_desktop::settings::LANGUAGES;
                            let names: Vec<_> = languages.iter().map(|(_, name)| *name).collect();
                            let choice = gtk::DropDown::from_strings(&names);
                            choice.set_selected(languages.iter().position(|(code, _)| self.play.ready["subtitle_language"] == *code).unwrap_or(0) as u32);
                            field(&b, "Language", &choice);
                            let search = &self.play.ready["subtitle_search"];
                            let message = s(&search["message"]);
                            for (action, label) in [("find_subtitles", "Find subtitles"), ("find_stremio_subtitles", "Search OpenSubtitles via Stremio")] {
                                if action == "find_stremio_subtitles" {
                                    if self.play.ready["stremio_subtitles"] != true { break; }
                                    let note = text(shelfskip_desktop::settings::STREMIO_DISCLOSURE, "caption");
                                    note.set_wrap(true);
                                    note.set_ellipsize(gtk::pango::EllipsizeMode::None);
                                    b.append(&note);
                                }
                                let (bus, choice) = (self.bus.clone(), choice.clone());
                                let request = button(label, "", "pill", move || {
                                    if let Some((code, _)) = languages.get(choice.selected() as usize) {
                                        bus.send(json!({"ui":action,"language":code}));
                                    }
                                });
                                request.set_sensitive(!matches!(message, "Searching…" | "Downloading…"));
                                b.append(&request);
                            }
                            if !message.is_empty() { b.append(&text(message, "caption")); }
                            for (index, label) in list(&search["matches"]).iter().enumerate() {
                                b.append(&self.bus.btn(s(label), "", "flat", json!({"ui":"control","name":"use_subtitle","value":index})));
                            }
                            if let Some(sites) = self.play.ready["subtitle_websites"].as_array() {
                                let note = text(if sites.is_empty() { "Browser search unavailable for this title" }
                                    else { shelfskip_desktop::settings::SUBTITLE_WEBSITE_DISCLOSURE }, "caption");
                                note.set_wrap(true);
                                note.set_ellipsize(gtk::pango::EllipsizeMode::None);
                                b.append(&note);
                                for site in sites {
                                    b.append(&gtk::LinkButton::with_label(s(&site["url"]), &format!("Search {}", s(&site["name"]))));
                                }
                            }
                        }
                        adjust(&b, "Delay", "sub_delay", &self.bus);
                        self.subtitle_choices(&b, false);
                    }
                }
            }
            if let Some(dialog) = &self.dialog {
                let (_, natural, _, _) = b.measure(gtk::Orientation::Vertical, 460);
                dialog.set_content_height((natural + 46).min((self.win.height() - 32).max(160)));
            }
            if let Some(scroller) = b.ancestor(gtk::ScrolledWindow::static_type())
                .and_downcast::<gtk::ScrolledWindow>()
            {
                scroller.set_vscrollbar_policy(gtk::PolicyType::Automatic);
            }
        } else {
            let b = &self.play.menu;
            clear(b);
            if self.play.pip_available() {
                let button = self.bus.tool(
                    "picture-in-picture",
                    "Picture-in-picture",
                    json!({"ui":"pip"}),
                );
                button.set_halign(Align::End);
                b.append(&button);
            }
            if self.party["timeline"].is_null()
                && self.group.is_null()
                && self.play.status["casting"] != true
                && self.play.ready["item"]["kind"] != "Channel"
            {
                let timers = list(&self.settings["sleep_timers"]);
                if !timers.is_empty() {
                    let names: Vec<_> = timers.iter().map(|o| s(&o["label"])).collect();
                    let values: Vec<_> = timers.iter().map(|o| n(&o["value"])).collect();
                    let current = values
                        .iter()
                        .position(|&v| v == n(&self.play.status["sleep_timer"]));
                    let bus = self.bus.clone();
                    field(
                        b,
                        "Sleep timer",
                        &pick(&names, current.unwrap_or_default(), move |i| {
                            bus.send(
                                json!({"ui":"control","name":"sleep_timer","value":values[i]}),
                            );
                        }),
                    );
                }
                let bus = self.bus.clone();
                let current = self.play.status["speed"].as_f64().unwrap_or(1.);
                let mut speed = vec![0.25, 0.5, 0.75, 1., 1.25, 1.5, 1.75, 2., 3., 4.];
                let idx = match speed.iter().position(|v| (*v - current).abs() < 0.005) {
                    Some(i) => i,
                    None => {
                        let i = speed.partition_point(|v| *v < current);
                        speed.insert(i, current);
                        i
                    }
                };
                let labels: Vec<_> = speed
                    .iter()
                    .map(|x| {
                        let text = format!("{x:.2}");
                        format!("{}×", text.trim_end_matches('0').trim_end_matches('.'))
                    })
                    .collect();
                field(
                    b,
                    "Speed",
                    &pick(
                        &labels.iter().map(String::as_str).collect::<Vec<_>>(),
                        idx,
                        move |i| bus.send(json!({"ui":"control","name":"speed","value":speed[i]})),
                    ),
                );
            }
            let offered = list(&self.play.ready["qualities"]);
            if self.play.status["casting"] != true && !offered.is_empty() {
                let values: Vec<_> = std::iter::once(json!("original"))
                    .chain(offered.iter().cloned())
                    .collect();
                let labels: Vec<_> = values.iter().map(quality).collect();
                let playing = values
                    .iter()
                    .position(|q| *q == self.play.status["quality"])
                    .unwrap_or_default();
                let bus = self.bus.clone();
                field(
                    b,
                    "Quality",
                    &pick(&labels, playing, move |i| {
                        bus.send(json!({"ui":"control","name":"quality","value":values[i]}))
                    }),
                );
            }
            if self.play.status["casting"] != true {
                self.view_options(b, false);
                let (family, preset) =
                    shader_choice(&self.play.status["video"]["shader_requested"]);
                let grid = gtk::Grid::builder()
                    .row_spacing(5)
                    .column_spacing(3)
                    .visible(preset.is_some())
                    .build();
                let bus = self.bus.clone();
                let select = move |shader: Shader| {
                    bus.send(json!({"ui":"control","name":"shader","value":shader}))
                };
                let current = Rc::new(Cell::new(
                    Shader::ANIME4K_PRESETS[preset.unwrap_or_default()],
                ));
                let mut group = None;
                for (tier, name) in ["Fast", "HQ"].iter().enumerate() {
                    grid.attach(&text(name, "preset-tier"), 0, tier as i32, 1, 1);
                }
                for (i, shader) in Shader::ANIME4K_PRESETS.iter().copied().enumerate() {
                    let label = shader.anime4k_label().unwrap();
                    let btn = gtk::ToggleButton::with_label(
                        label.split_once(" (").map_or(label, |(s, _)| s),
                    );
                    btn.add_css_class("preset");
                    btn.set_hexpand(true);
                    btn.update_property(&[gtk::accessible::Property::Label(label)]);
                    if group.is_none() {
                        group = Some(btn.clone());
                        grid.attach(&btn, 0, 2, 7, 1);
                    } else {
                        btn.set_group(group.as_ref());
                        let cell = i as i32 - 1;
                        grid.attach(&btn, cell % 6 + 1, cell / 6, 1, 1);
                    }
                    btn.set_active(shader == current.get());
                    let current = current.clone();
                    let select = select.clone();
                    btn.connect_toggled(move |btn| {
                        if btn.is_active() {
                            current.set(shader);
                            select(shader);
                        }
                    });
                }
                let presets = grid.clone();
                field(
                    b,
                    "Video shader",
                    &pick(&NAMES, family, move |i| {
                        let anime = SHADERS[i] == Shader::Anime4K;
                        presets.set_visible(anime);
                        select(if anime { current.get() } else { SHADERS[i] });
                    }),
                );
                b.append(&grid);
                let video = &self.play.status["video"];
                let state = s(&video["shader_state"]);
                if !state.is_empty() && state != "off" {
                    let passes = n(&video["shader_passes"]);
                    let status = match state {
                        "active" if passes > 1 => format!("Active · {passes} passes"),
                        "active" => "Active".to_owned(),
                        "not_needed" => "No upscaling needed".to_owned(),
                        "waiting" => "Checking…".to_owned(),
                        "unsupported" => "Unavailable".to_owned(),
                        "failed" => "Failed".to_owned(),
                        _ => "Not verified".to_owned(),
                    };
                    b.append(&text(&status, "caption"));
                }
                if let Some(error) = video["shader_error"].as_str().filter(|e| !e.is_empty()) {
                    let label = text(error, "caption");
                    label.set_wrap(true);
                    label.set_xalign(0.);
                    label.set_max_width_chars(34);
                    label.set_ellipsize(gtk::pango::EllipsizeMode::None);
                    b.append(&label);
                }
            }
            if self.play.ready["item"]["library"].is_string() {
                let defaults = self.bus.btn(
                    "Library defaults",
                    "settings",
                    "flat",
                    json!({"ui":"libraries"}),
                );
                let menu = self.play.options.downgrade();
                defaults.connect_clicked(move |_| {
                    if let Some(m) = menu.upgrade() {
                        m.popdown()
                    }
                });
                b.append(&defaults);
            }
            let live = self.play.ready["item"]["kind"] == "Channel";
            let can_seek = !self.guest()
                && !live
                && n(&self.play.status["duration"]) > 0
                && self.play.status["ended"] != true;
            let can_chapter = can_seek
                && self.party["timeline"].is_null()
                && self.group.is_null()
                && self.play.status["casting"] != true;
            for (label, name) in [
                ("Previous chapter", "chapter_previous"),
                ("Next chapter", "chapter_next"),
                ("Next in queue", "next"),
            ] {
                let btn = self.bus.btn(
                    label,
                    "",
                    "",
                    json!({"ui":"activate","do":{"ui":"control","name":name}}),
                );
                btn.set_sensitive(if name == "next" {
                    self.play.status["has_next"] == true && !self.guest()
                } else {
                    can_chapter
                });
                let menu = self.play.options.downgrade();
                btn.connect_clicked(move |_| {
                    if let Some(m) = menu.upgrade() {
                        m.popdown()
                    }
                });
                b.append(&btn)
            }
            for (index, chapter) in list(&self.play.ready["chapters"]).iter().enumerate() {
                let start = n(&chapter["start"]);
                let name = chapter["name"]
                    .as_str()
                    .filter(|name| !name.trim().is_empty())
                    .map(str::to_owned)
                    .unwrap_or_else(|| format!("Chapter {}", index + 1));
                let btn = self.bus.btn(
                    &format!("{} · {name}", clock(start)),
                    "",
                    "",
                    json!({"ui":"activate","do":{"ui":"control","name":"seek","value":start}}),
                );
                if let Some(image) = chapter["image"].as_str() {
                    let row = gtk::Box::new(gtk::Orientation::Horizontal, 8);
                    row.append(&self.art.image(image, "", true, 96, 54, false));
                    row.append(&text(&format!("{} · {name}", clock(start)), ""));
                    btn.set_child(Some(&row));
                }
                btn.set_sensitive(can_seek);
                let menu = self.play.options.downgrade();
                btn.connect_clicked(move |_| {
                    if let Some(m) = menu.upgrade() {
                        m.popdown()
                    }
                });
                b.append(&btn);
            }
            for (key, title) in [("intro", "Introduction"), ("credits", "Credits")] {
                let bounds = list(&self.play.ready[key]);
                if let [start, _] = bounds {
                    let start = n(start);
                    let btn = self.bus.btn(
                        &format!("{} · {title}", clock(start)),
                        "",
                        "",
                        json!({"ui":"activate","do":{"ui":"control","name":"seek","value":start}}),
                    );
                    btn.set_sensitive(can_seek);
                    let menu = self.play.options.downgrade();
                    btn.connect_clicked(move |_| {
                        if let Some(m) = menu.upgrade() {
                            m.popdown()
                        }
                    });
                    b.append(&btn)
                }
            }
            if self.play.status["casting"] != true {
                for (label, name) in [
                    ("Brightness", "brightness"),
                    ("Contrast", "contrast"),
                    ("Gamma", "gamma"),
                    ("Saturation", "saturation"),
                ] {
                    adjust(b, label, name, &self.bus);
                }
            }
        }
    }
    fn library_settings(&self, library: &gtk::Box, event: &Value) {
        clear(library);
        let mut libs: Vec<_> = list(
            self.home
                .get("source_libraries")
                .unwrap_or(&self.home["libraries"]),
        ).iter().collect();
        let id = &event["library"];
        let profile = &event["profile"];
        if !libs.iter().any(|row| row["id"] == *id)
            && let Some(row) = list(&self.home["libraries"]).iter()
                .chain(list(&self.home["navigation_libraries"]))
                .chain(list(&self.data["items"]).iter().filter(|_| self.route["kind"] == "libraries"))
                .find(|row| row["id"] == *id)
        {
            libs.push(row);
        }
        if !libs.is_empty() {
            let ids: Vec<_> = libs.iter().map(|v| v["id"].clone()).collect();
            let labels: Vec<_> = libs
                .iter()
                .map(|v| {
                    let name = s(&v["title"]);
                    if v["sidebar_providers"].is_array() || self.library_shortcut_name(v) != name {
                        self.library_shortcut_name(v)
                    } else if self.account["paired"] == true {
                        let jelly = (self.account["provider"] == "Jellyfin")
                            != s(&v["id"]).starts_with("b:");
                        format!("{name} · {}", if jelly { "Jellyfin" } else { "Plex" })
                    } else {
                        name.to_owned()
                    }
                })
                .collect();
            let bus = self.bus.clone();
            field(
                library,
                "Library",
                &pick(
                    &labels.iter().map(String::as_str).collect::<Vec<_>>(),
                    ids.iter().position(|x| x == id).unwrap_or_default(),
                    move |i| bus.send(json!({"action":"profile","library":ids[i]})),
                ),
            );
            let update = |key: &'static str, values: Vec<Value>| {
                let bus = self.bus.clone();
                let message = json!({"action":"set_profile","library":id,"profile":profile});
                move |i: usize| {
                    let mut m = message.clone();
                    m["profile"][key] = values[i].clone();
                    bus.send(m)
                }
            };
            let (family, preset) = shader_choice(&profile["shader"]);
            field(
                library,
                "Video shader",
                &pick(
                    &NAMES,
                    family,
                    update("shader", SHADERS.map(|s| json!(s)).to_vec()),
                ),
            );
            if let Some(i) = preset {
                let labels = Shader::ANIME4K_PRESETS.map(|s| s.anime4k_label().unwrap());
                let values = Shader::ANIME4K_PRESETS.map(|s| json!(s)).to_vec();
                field(
                    library,
                    "Preset",
                    &pick(&labels, i, update("shader", values)),
                );
            }
            for (key, label) in [("audio", "Audio language"), ("subtitles", "Subtitles")] {
                let mut names = vec!["Automatic"];
                let mut values = vec![Value::Null];
                if key == "subtitles" {
                    names.push("Off");
                    values = vec![json!("Auto"), json!("Off")]
                }
                for &(code, name) in shelfskip_desktop::settings::LANGUAGES {
                    names.push(name);
                    values.push(if key == "audio" {
                        json!(code)
                    } else {
                        json!({"Language":code})
                    })
                }
                let selected = values
                    .iter()
                    .position(|v| *v == profile[key])
                    .unwrap_or_default();
                field(library, label, &pick(&names, selected, update(key, values)));
            }
            library.append(&self.bus.btn("Restore library defaults","","flat",json!({"action":"set_profile","library":id,"profile":{"shader":"Off","audio":null,"subtitles":"Auto"}})));
        }
    }
    fn subtitle_choices(&self, body: &gtk::Box, saved: bool) {
        let current = if saved {
            &self.settings
        } else {
            &self.play.status["subtitle_style"]
        };
        for (id, label, values) in shelfskip_desktop::settings::SUBTITLE_CHOICES {
            let bus = self.bus.clone();
            field(
                body,
                &format!("Subtitle {}", label.to_lowercase()),
                &pick(values, n(&current[id]) as usize, move |i| {
                    bus.send(if saved {
                        json!({"action":"player_settings",id:i})
                    } else {
                        json!({"ui":"control","name":id,"value":i})
                    });
                }),
            );
        }
    }

    fn view_options(&self, body: &gtk::Box, saved: bool) {
        use shelfskip_desktop::settings::{DIALOGUE_LEVELS, PICTURE_SIZES};
        let current = if saved {
            &self.settings
        } else {
            &self.play.status
        };
        for (id, label, values) in [
            ("picture_size", "Picture size", PICTURE_SIZES),
            ("dialogue_boost", "Dialogue boost", DIALOGUE_LEVELS),
        ] {
            if !saved && id == "dialogue_boost" && current["dialogue_available"] != true {
                continue;
            }
            let selected = values
                .iter()
                .position(|&v| current[id] == v)
                .unwrap_or_default();
            let bus = self.bus.clone();
            field(
                body,
                label,
                &pick(&values, selected, move |i| {
                    bus.send(if saved {
                        json!({"action":"player_settings",id:values[i]})
                    } else {
                        json!({"ui":"control","name":id,"value":values[i]})
                    });
                }),
            );
        }
    }

    pub(super) fn settings(&mut self, libraries: bool, exact: Option<&Value>) {
        self.close_panel();
        let playing = self.play.active();
        let dialog = adw::Dialog::builder()
            .title("Settings")
            .width_request(320)
            .height_request(280)
            .content_width(730)
            .content_height(604)
            .build();
        let nav = adw::NavigationView::new();
        let view = adw::ToolbarView::new();
        let header = adw::HeaderBar::new();
        let keys = self.bus.tool(
            "preferences-desktop-keyboard-shortcuts-symbolic",
            "Keyboard shortcuts",
            json!({"ui":"settings_keys"}),
        );
        keys.add_css_class("settings-shortcut-trigger");
        keys.connect_clicked(|button| { button.grab_focus(); });
        header.pack_end(&keys);
        view.add_top_bar(&header);
        let root = col(8);
        let stack = gtk::Stack::builder().hexpand(true).vexpand(true).build();
        let page = |name: &str| {
            let content = col(if name == "Home" { 6 } else { 14 });
            pad(&content, 20, if name == "Home" { 10 } else { 20 });
            let scroller = scroll(&content);
            scroller.set_hscrollbar_policy(gtk::PolicyType::Automatic);
            scroller.set_vscrollbar_policy(gtk::PolicyType::Automatic);
            stack.add_named(&rail::Rail::scroll(&scroller), Some(name));
            content
        };
        let home = page("Home");
        let customization = page("Customization");
        let library = page("Libraries");
        let playback = page("Playback");
        let access = page("Accessibility");
        let accounts = page("Accounts");
        let notes = page("Release Notes");
        customization.append(&text("Appearance", "heading"));
        let bus = self.bus.clone();
        let library_view = pick(&["Grid", "List"], self.pref.list.into(), move |i| {
            bus.send(json!({"ui":"preferences","key":"list","value":i == 1}));
        });
        library_view.update_property(&[gtk::accessible::Property::Label("Library view")]);
        field(&customization, "Library view", &library_view);
        let customize = self.shortcut_customize_button("settings");
        self.shortcuts.settings = customize.downgrade();
        customization.append(&customize);
        let watchlist = gtk::Switch::builder().active(self.pref.show_watchlist).build();
        watchlist.update_property(&[gtk::accessible::Property::Label("Show Watchlist")]);
        let (bus, syncing) = (self.bus.clone(), self.shortcuts.syncing.clone());
        watchlist.connect_active_notify(move |toggle| {
            if !syncing.get() {
                bus.send(json!({"ui":"preferences","key":"show_watchlist","value":toggle.is_active()}));
            }
        });
        self.shortcuts.watchlist = watchlist.downgrade();
        field(&customization, "Show Watchlist", &watchlist);
        let size = self.home_poster_size();
        field(&customization, "Poster size", &size);
        if self.account["denied"] != true {
            let posters = row(12);
            let mut seen = HashSet::new();
            for item in ["resume", "next_up", "recent"].iter()
                .flat_map(|key| list(&self.home[*key]))
                .filter(|item| seen.insert(s(&item["id"]))).take(5)
            {
                let hidden = item["spoilers_hidden"] == true;
                let id = if hidden { s(&item["series"]) } else { item["poster"].as_str().unwrap_or(s(&item["id"])) };
                let revision = if hidden { "" } else { s(&item["poster_revision"]) };
                posters.append(&self.art.home_poster(id, revision, &size.adjustment()));
            }
            if posters.first_child().is_some() {
                let preview = gtk::ScrolledWindow::builder().child(&posters)
                    .hscrollbar_policy(gtk::PolicyType::External)
                    .vscrollbar_policy(gtk::PolicyType::Never).build();
                customization.append(&rail::Rail::scroll(&preview));
            }
        }
        let pages = [
            ("Home", "home"),
            ("Customization", "appearance"),
            ("Libraries", "library"),
            ("Playback", "play"),
            ("Accessibility", "appearance"),
            ("Accounts", "account"),
            ("Release Notes", "info"),
        ];
        let side = gtk::ListBox::new();
        side.add_css_class("navigation-sidebar");
        side.set_width_request(176);
        for (name, glyph) in pages {
            let line = row(12);
            pad(&line, 4, 7);
            line.append(&icon(glyph, 20, false));
            line.append(&text(name, "caption"));
            side.append(&line);
        }
        let selected = if libraries { 2 } else { 0 };
        let target = side.downgrade();
        let menu = pick(&pages.map(|(name, _)| name), selected, move |index| {
            if let Some(side) = target.upgrade() {
                side.select_row(side.row_at_index(index as i32).as_ref());
            }
        });
        menu.update_property(&[gtk::accessible::Property::Label("Settings")]);
        pad(&menu, 20, 0);
        menu.set_visible(false);
        let selector = menu.downgrade();
        let body = row(4);
        let sidebar = scroll(&side);
        sidebar.set_width_request(184);
        sidebar.set_vscrollbar_policy(gtk::PolicyType::Automatic);
        body.append(&sidebar);
        body.append(&stack);
        side.connect_row_selected(move |_, selected| {
            if let Some(row) = selected {
                stack.set_visible_child_name(pages[row.index() as usize].0);
                if let Some(menu) = selector.upgrade() { menu.set_selected(row.index() as u32); }
            }
        });
        side.select_row(side.row_at_index(selected as i32).as_ref());
        let compact = adw::Breakpoint::new(adw::BreakpointCondition::parse("max-width: 637px").unwrap());
        compact.add_setter(&sidebar, "visible", Some(&false.to_value()));
        compact.add_setter(&menu, "visible", Some(&true.to_value()));
        dialog.add_breakpoint(compact);
        root.append(&menu);
        root.append(&body);
        view.set_content(Some(&root));
        let settings = adw::NavigationPage::new(&view, "Settings");
        settings.set_tag(Some("Settings"));
        nav.add(&settings);
        let changes = text(include_str!("../../release-notes.txt").trim(), "caption");
        changes.set_ellipsize(gtk::pango::EllipsizeMode::None);
        changes.set_wrap(true);
        changes.set_selectable(true);
        notes.append(&changes);
        self.update_row = None;
        let update = self.host.borrow().updates();
        if update["available"] == true {
            let line = row(8);
            let button = self.bus.tool("refresh", "Check for update", json!({"action":"check_update"}));
            let status = text(s(&update["status"]), "caption");
            status.set_ellipsize(gtk::pango::EllipsizeMode::None);
            status.set_wrap(true);
            status.set_visible(!status.text().is_empty());
            button.set_sensitive(update["checking"] != true);
            self.update_row = Some((button.downgrade(), status.downgrade()));
            line.append(&button);
            line.append(&status);
            root.append(&line);
        }
        let version = text(concat!("Shelfskip ", env!("CARGO_PKG_VERSION")), "eyebrow");
        version.set_xalign(0.5);
        root.append(&version);
        self.home_panel = home.downgrade();
        self.show_home_shelves();
        library.append(&text("Shelfskip Default", "heading"));
        let chosen = self.settings["download_folder"].as_str();
        let controls = row(6);
        let bus = self.bus.clone();
        let parent = self.win.downgrade();
        controls.append(&button("Choose…", "", "", move || {
            let Some(parent) = parent.upgrade() else {
                return;
            };
            let bus = bus.clone();
            gtk::FileDialog::builder()
                .title("Download folder")
                .modal(true)
                .build()
                .select_folder(Some(&parent), gtk::gio::Cancellable::NONE, move |result| {
                    if let Ok(file) = result
                        && let Some(path) = file.path()
                        && let Some(path) = path.to_str()
                    {
                        bus.send(json!({"action":"player_settings","download_folder":path}));
                    }
                });
        }));
        controls.append(&self.bus.btn(
            "Use default",
            "",
            "",
            json!({"action":"player_settings","download_folder":null}),
        ));
        field(&library, "Download folder", &controls);
        let folder = text(chosen.unwrap_or("Shelfskip default"), "caption");
        folder.set_selectable(true);
        folder.set_tooltip_text(chosen);
        library.append(&folder);
        self.folder_label = folder.downgrade();
        let quality = DOWNLOADS.iter().position(|q| self.settings["download_quality"] == *q);
        let bus = self.bus.clone();
        field(
            &library,
            "Download quality",
            &pick(&["Original", "1080p", "720p"], quality.unwrap_or_default(), move |i| {
                bus.send(json!({"action":"player_settings","download_quality":DOWNLOADS[i]}));
            }),
        );
        let limits = list(&self.settings["download_limits"]);
        if !limits.is_empty() {
            let names = limits.iter().map(|o| s(&o["label"])).collect::<Vec<_>>();
            let values = limits.iter().map(|o| n(&o["gb"])).collect::<Vec<_>>();
            let current = values
                .iter()
                .position(|&gb| gb == n(&self.settings["download_limit_gb"]));
            let bus = self.bus.clone();
            field(
                &library,
                "Download storage limit",
                &pick(&names, current.unwrap_or_default(), move |i| {
                    bus.send(json!({"action":"player_settings","download_limit_gb":values[i]}));
                }),
            );
        }
        let values = ["Library", "Home", "None"];
        let current = values.iter().position(|v| self.settings["saved_artwork"] == *v).unwrap_or(0);
        let bus = self.bus.clone();
        let choice = pick(&["Whole library", "Home only", "Don’t save"], current, move |i| {
            bus.send(json!({"action":"player_settings","saved_artwork":values[i]}));
        });
        field(&library, "Save artwork", &choice);
        self.artwork_choice = choice.downgrade();
        let clear = self.bus.btn("Clear saved artwork", "", "", json!({"action":"player_settings","clear_artwork":true}));
        clear.set_visible(false);
        library.append(&clear);
        self.clear_artwork = clear.downgrade();
        self.bus.send(json!({"action":"player_settings"}));
        let defaults = col(14);
        library.append(&defaults);
        self.library_panel = defaults.downgrade();
        let libs = list(
            self.home
                .get("source_libraries")
                .unwrap_or(&self.home["libraries"]),
        );
        let active = [
            &self.play.ready["item"]["library"],
            &self.data["item"]["library"],
            &self.route["id"],
        ];
        if let Some(id) = exact.or_else(|| active
            .into_iter()
            .find_map(|id| libs.iter().find(|l| l["id"] == *id))
            .or_else(|| libs.first())
            .map(|lib| &lib["id"]))
        {
            self.host
                .borrow_mut()
                .send(json!({"action":"profile","library":id}));
        } else {
            defaults.append(&text("No libraries available", "caption"));
        }
        accounts.append(&text(
            &format!(
                "{} · {}",
                s(&self.account["provider"]),
                s(&self.account["name"])
            ),
            "eyebrow",
        ));
        accounts.append(&self.bus.btn(
            if self.account["paired"] == true {
                "Manage combined libraries"
            } else if self.account["provider"] == "Plex" {
                "Connect Jellyfin"
            } else {
                "Connect Plex"
            },
            "add",
            "",
            json!({"ui":"pair"}),
        ));
        if self.account["provider"] == "Plex" {
            accounts.append(
                &self
                    .bus
                    .btn("Plex Home", "account", "", json!({"action":"users"})),
            );
            accounts.append(&self.bus.btn(
                "Switch server",
                "library",
                "",
                json!({"action":"servers"}),
            ));
        }
        accounts.append(&self.bus.btn(
            "Sign out",
            "sign-out",
            "flat",
            json!({"action":"sign_out"}),
        ));
        let bus = self.bus.clone();
        field(
            &playback,
            "Video output",
            &pick(
                &["Automatic", "Tone map to SDR", "Request HDR"],
                match self.pref.output {
                    shelfskip_desktop::Output::Auto => 0,
                    shelfskip_desktop::Output::Sdr => 1,
                    shelfskip_desktop::Output::Hdr => 2,
                },
                move |i| bus.send(json!({"ui":"preferences","key":"output","value":i})),
            ),
        );
        let passthrough = check(self.pref.passthrough, &self.bus, "passthrough");
        self.view_options(&playback, true);
        for (id, label) in [("skip_intros", "Skip intros"), ("skip_credits", "Skip credits")] {
            let modes = shelfskip_desktop::settings::MARKER_MODES;
            let selected = modes.iter().position(|&mode| self.settings[id] == mode).unwrap_or_default();
            let bus = self.bus.clone();
            field(&playback, label, &pick(&modes, selected, move |i| {
                bus.send(json!({"action":"player_settings",id:modes[i]}));
            }));
        }
        let speeds = shelfskip_desktop::settings::DEFAULT_SPEEDS;
        let selected = speeds
            .iter()
            .position(|&(v, _)| self.settings["default_speed"] == v)
            .unwrap_or(2);
        let speed_bus = self.bus.clone();
        field(
            &playback,
            "Default speed",
            &pick(&speeds.map(|(_, label)| label), selected, move |i| {
                speed_bus.send(json!({"action":"player_settings","default_speed":speeds[i].0}));
            }),
        );
        passthrough.set_tooltip_text(Some(
            "A receiver decoding passthrough audio may ignore player volume and mute.",
        ));
        field(&playback, "Audio passthrough", &passthrough);
        let bus = self.bus.clone();
        field(
            &playback,
            "Play next episode",
            &pick(
                &["Off", "After 5 s", "After 10 s", "After 20 s"],
                NEXT.iter()
                    .position(|v| *v == n(&self.settings["next_after"]))
                    .unwrap_or(2),
                move |i| bus.send(json!({"action":"player_settings","next_after":NEXT[i]})),
            ),
        );
        let bus = self.bus.clone();
        field(
            &playback,
            "Ask “Still watching?”",
            &pick(
                &["Never", "After 1 hour", "After 2 hours", "After 3 hours"],
                (n(&self.settings["still_watching"]) as usize).min(3),
                move |i| bus.send(json!({"action":"player_settings","still_watching":i})),
            ),
        );
        let bus = self.bus.clone();
        field(
            &playback,
            "Hide controls after",
            &pick(
                &["2 seconds", "3 seconds", "5 seconds", "10 seconds", "Never"],
                HIDE.iter()
                    .position(|v| *v == n(&self.settings["hide_after"]))
                    .unwrap_or(1),
                move |i| bus.send(json!({"action":"player_settings","hide_after":HIDE[i]})),
            ),
        );
        for (name, label, choices) in [
            ("skip_back", "Skip back", "skips"),
            ("skip_forward", "Skip forward", "skips"),
            ("resume_rewind", "Rewind on resume", "rewinds"),
        ] {
            let values: Vec<_> = list(&self.settings[choices]).iter().map(n).collect();
            if values.is_empty() {
                continue;
            }
            let labels: Vec<_> = values
                .iter()
                .map(|v| {
                    if *v == 0 {
                        "Off".into()
                    } else {
                        format!("{v} s")
                    }
                })
                .collect();
            let current = values
                .iter()
                .position(|&v| v == n(&self.settings[name]))
                .unwrap_or_default();
            let bus = self.bus.clone();
            field(
                &playback,
                label,
                &pick(
                    &labels.iter().map(String::as_str).collect::<Vec<_>>(),
                    current,
                    move |i| {
                        bus.send(json!({"action":"player_settings",name:values[i]}));
                    },
                ),
            );
        }
        self.buffer(&playback);
        self.subtitle_choices(&access, true);
        let bus = self.bus.clone();
        field(
            &access,
            "Hold duration",
            &pick(
                &[
                    "1 second",
                    "2 seconds",
                    "3 seconds",
                    "4 seconds",
                    "5 seconds",
                ],
                (self.pref.hold - 1) as usize,
                move |i| bus.send(json!({"ui":"preferences","key":"hold","value":i+1})),
            ),
        );
        field(
            &access,
            "Reduce motion",
            &check(self.pref.reduced, &self.bus, "reduced"),
        );
        let weak = dialog.downgrade();
        nav.connect_visible_page_notify(move |n| {
            if let Some(d) = weak.upgrade() {
                d.set_can_close(!libraries && n.visible_page_tag().as_deref() == Some("Settings"));
            }
        });
        dialog.set_child(Some(&nav));
        let bus = self.bus.clone();
        dialog.connect_close_attempt(move |d| {
            if libraries && nav.visible_page_tag().as_deref() == Some("Settings") {
                d.force_close();
                if playing {
                    bus.send(json!({"ui":"options"}))
                }
            } else {
                nav.pop();
            }
        });
        dialog.set_can_close(!libraries);
        dialog.present(Some(&self.win));
        self.dialog = Some(dialog);
    }

    fn buffer(&self, page: &gtk::Box) {
        let sizes = list(&self.settings["buffers"]).to_vec();
        let current = sizes
            .iter()
            .position(|v| v["mb"] == self.settings["buffer_mb"])
            .unwrap_or(0);
        // Bytes a second of the open title, once enough of it has arrived.
        let video = &self.play.status["video"];
        let rate = match n(&video["buffer_holds"]) {
            0 => 0,
            holds => n(&video["buffer_limit"]) / holds,
        };
        let example = |i: usize| {
            let v = &sizes[i];
            match (n(&v["mb"]) * 1_000_000).checked_div(rate) {
                Some(s) if s < 60 => format!("About {s} s of this video"),
                Some(s) => format!("About {} min of this video", (s + 30) / 60),
                None => s(&v["holds"]).to_owned(),
            }
        };
        if sizes.is_empty() {
            return;
        }
        // Each size carries its own example.
        let names: Vec<_> = (0..sizes.len())
            .map(|i| format!("{} · {}", megabytes(n(&sizes[i]["mb"])), example(i)))
            .collect();
        let bus = self.bus.clone();
        let sent = self.settings["buffers"].clone();
        page.append(&text("Buffer", "caption"));
        page.append(&pick(
            &names.iter().map(String::as_str).collect::<Vec<_>>(),
            current,
            move |i| bus.send(json!({"action":"player_settings","buffer_mb":sent[i]["mb"]})),
        ));
    }
    pub(super) fn change_preferences(&mut self, m: &Value) {
        let v = &m["value"];
        match s(&m["key"]) {
            "hold" => self.pref.hold = n(v).clamp(1, 5) as u8,
            "show_watchlist" => {
                self.pref.show_watchlist = v == true;
                self.header();
                self.refresh_library_shortcuts(None);
                self.sync_shortcut_controls();
            }
            "list" => {
                self.pref.list = v == true;
                self.draw()
            }
            "reduced" => {
                self.pref.reduced = v == true;
                let settings = self.win.settings();
                if self.pref.reduced {
                    settings.set_gtk_enable_animations(false);
                } else {
                    settings.reset_property("gtk-enable-animations");
                }
            }
            "passthrough" => self.pref.passthrough = v == true,
            "output" => {
                self.pref.output = match n(v) {
                    1 => shelfskip_desktop::Output::Sdr,
                    2 => shelfskip_desktop::Output::Hdr,
                    _ => shelfskip_desktop::Output::Auto,
                }
            }
            _ => {}
        }
        self.host.borrow_mut().send(json!({"action":"output","output":self.pref.output,"passthrough":self.pref.passthrough}))
    }
    fn pairing(&mut self, e: &Value) {
        let b = self.panel("Combine libraries", 490, 500);
        let mut rows = vec![];
        let secondary = list(&e["secondary"]);
        let available: Vec<_> = secondary
            .iter()
            .filter(|lib| {
                lib["id"].is_string() && matches!(s(&lib["library_type"]), "Movies" | "Shows")
            })
            .cloned()
            .collect();
        let primary_name = e["primary_name"].as_str().unwrap_or(s(&self.account["name"]));
        let primary_provider = e["primary_provider"]
            .as_str()
            .unwrap_or(s(&self.account["provider"]));
        let primary = text(&format!("{primary_name} · {primary_provider}"), "heading");
        primary.set_ellipsize(gtk::pango::EllipsizeMode::None);
        primary.set_wrap(true);
        b.append(&primary);
        let mut taken = HashSet::new();
        for lib in list(&e["primary"]) {
            let group = col(6);
            let title = s(&lib["title"]);
            let name = text(title, "caption");
            name.set_ellipsize(gtk::pango::EllipsizeMode::None);
            name.set_wrap(true);
            group.append(&name);
            b.append(&group);
            let kind = s(&lib["library_type"]);
            let Some(id) = lib["id"]
                .as_str()
                .filter(|_| matches!(kind, "Movies" | "Shows"))
            else {
                group.append(&text("Kept separate", "eyebrow"));
                continue;
            };
            let saved = list(&e["pairs"])
                .iter()
                .find(|pair| pair["primary"] == id)
                .unwrap_or(&Value::Null);
            let choice = available
                .iter()
                .position(|lib| lib["library_type"] == kind && lib["id"] == saved["secondary"])
                .filter(|i| taken.insert(*i));
            let source = gtk::DropDown::from_strings(&["Keep separate"]);
            source.set_halign(Align::Start);
            source.update_property(&[gtk::accessible::Property::Label(&format!(
                "Combine {title}"
            ))]);
            group.append(&source);
            let preferred = pick(
                &["Highest playable quality", "Prefer Plex", "Prefer Jellyfin"],
                PAIR_PREFERENCES
                    .iter()
                    .position(|v| saved["prefer"] == *v)
                    .unwrap_or(0),
                |_| {},
            );
            preferred.update_property(&[gtk::accessible::Property::Label(&format!(
                "Playback source for {title}"
            ))]);
            let preference_row = col(0);
            field(&preference_row, "Play from", &preferred);
            group.append(&preference_row);
            rows.push(PairRow {
                id: id.into(),
                kind: kind.into(),
                choice: Cell::new(choice),
                candidates: RefCell::new(Vec::new()),
                source: source.downgrade(),
                preference: preferred.downgrade(),
                preference_row: preference_row.downgrade(),
            });
        }
        let secondary_name = text(&format!("{} · {}", s(&e["name"]), s(&e["provider"])), "heading");
        secondary_name.set_ellipsize(gtk::pango::EllipsizeMode::None);
        secondary_name.set_wrap(true);
        b.append(&secondary_name);
        for lib in secondary {
            let name = text(s(&lib["title"]), "caption");
            name.set_ellipsize(gtk::pango::EllipsizeMode::None);
            name.set_wrap(true);
            b.append(&name);
        }
        let (rows, available, syncing) = (
            Rc::new(rows),
            Rc::new(available),
            Rc::new(Cell::new(false)),
        );
        refresh_pair_choices(&rows, &available, &syncing);
        for (i, row) in rows.iter().enumerate() {
            let (rows, available, syncing) = (rows.clone(), available.clone(), syncing.clone());
            if let Some(source) = row.source.upgrade() {
                source.connect_selected_notify(move |source| {
                    if syncing.get() {
                        return;
                    }
                    let row = &rows[i];
                    let selected = source
                        .selected()
                        .checked_sub(1)
                        .and_then(|i| row.candidates.borrow().get(i as usize).copied());
                    row.choice.set(selected);
                    refresh_pair_choices(&rows, &available, &syncing);
                });
            }
        }
        let bus = self.bus.clone();
        b.append(&button("Save", "", "suggested-action", move || {
            let pairs: Vec<_> = rows
                .iter()
                .filter_map(|row| {
                    let other = &available[row.choice.get()?]["id"];
                    let preferred = row.preference.upgrade()?.selected();
                    let prefer = PAIR_PREFERENCES.get(preferred as usize).copied().unwrap_or("best");
                    Some(json!({"primary":row.id,"secondary":other,"prefer":prefer}))
                })
                .collect();
            bus.send(json!({"action":"set_pairs","pairs":pairs}))
        }));
        b.append(&self.bus.btn(
            "Disconnect second server",
            "",
            "flat",
            json!({"action":"unpair"}),
        ))
    }
    pub(super) fn downloads(&self, page: &gtk::Box, e: &Value) {
        let heading = row(8);
        let title_label = text("Downloads", "heading");
        title_label.set_hexpand(true);
        heading.append(&title_label);
        let count = text("", "caption");
        let remove = self.bus.tool("delete", "Remove selected downloads", json!({"ui":"remove_selected"}));
        heading.append(&count);
        heading.append(&remove);
        page.append(&heading);
        let selected = &self.selected_downloads;
        let ready: std::collections::HashSet<_> = list(&e["items"]).iter()
            .filter(|t| t["state"] == "Ready")
            .map(|t| (s(&t["key"]).to_owned(), s(&t["generation"]).to_owned())).collect();
        selected.borrow_mut().retain(|pair| ready.contains(pair));
        let update = move |n: usize| {
            count.set_text(&format!("{n} selected"));
            count.set_visible(n > 0);
            remove.set_visible(n > 0);
        };
        update(selected.borrow().len());
        if list(&e["items"]).is_empty() {
            page.append(&text("No saved titles", "caption"))
        }
        let mut groups =
            std::collections::BTreeMap::<(String, Option<u64>), (String, Vec<(String, String)>)>::new();
        for copy in list(&e["items"]) {
            let item = &copy["item"];
            if copy["state"] != "Ready" || item["kind"] != "Episode" {
                continue;
            }
            let (Some(series), Some(name), Some(key), Some(generation)) = (
                item["series"].as_str(),
                item["series_title"].as_str(),
                copy["key"].as_str(),
                copy["generation"].as_str(),
            ) else {
                continue;
            };
            if series.is_empty() || name.is_empty() {
                continue;
            }
            let name = copy["provider"].as_str().map_or_else(|| name.to_owned(), |provider| format!("{name} · {provider}"));
            let group = groups
                .entry((series.to_owned(), None))
                .or_insert_with(|| (name.clone(), Vec::new()));
            group.1.push((key.to_owned(), generation.to_owned()));
            if let Some(season) = item["season"].as_u64() {
                let group = groups
                    .entry((series.to_owned(), Some(season)))
                    .or_insert_with(|| (name.clone(), Vec::new()));
                group.1.push((key.to_owned(), generation.to_owned()));
            }
        }
        for ((_, season), (name, keys)) in groups {
            let count = format!("{} download{}", keys.len(), if keys.len() == 1 { "" } else { "s" });
            let label = match season {
                Some(season) => format!("{name} · Season {season} · {count}"),
                None => format!("{name} · All seasons · {count}"),
            };
            let line = row(8);
            let name = text(&label, "caption");
            name.set_hexpand(true);
            line.append(&name);
            line.append(&self.bus.tool(
                "delete",
                &format!("Remove {label}"),
                json!({"ui":"remove_ready","title":label,"keys":keys}),
            ));
            page.append(&line);
        }
        for t in list(&e["items"]) {
            let h = row(12);
            let info = col(6);
            info.set_hexpand(true);
            let mut label = title(&t["item"]);
            if let Some(provider) = t["provider"].as_str() {
                label.push_str(&format!(" · {provider}"));
            }
            info.append(&text(&label, "caption"));
            let state = s(&t["state"]);
            if state == "Ready" {
                let pair = (s(&t["key"]).to_owned(), s(&t["generation"]).to_owned());
                let toggle = gtk::CheckButton::new();
                let tip = format!("Select {label}");
                toggle.set_tooltip_text(Some(&tip));
                toggle.update_property(&[gtk::accessible::Property::Label(&tip)]);
                toggle.set_active(selected.borrow().contains(&pair));
                let selected = selected.clone();
                let update = update.clone();
                toggle.connect_toggled(move |toggle| {
                    let mut keys = selected.borrow_mut();
                    if toggle.is_active() { keys.insert(pair.clone()); } else { keys.remove(&pair); }
                    update(keys.len());
                });
                h.append(&toggle);
                info.append(&text(&size(n(&t["size"])), "eyebrow"));
            } else if state == "Unavailable" {
                info.append(&text("Download folder unavailable", "eyebrow"));
            } else {
                info.append(&text(
                    &format!(
                        "{}{state} · {} of {}",
                        if t["quality"] == "original" {
                            String::new()
                        } else {
                            format!("{} · ", quality(&t["quality"]))
                        },
                        size(n(&t["bytes"])),
                        size(n(&t["size"]))
                    ),
                    "eyebrow",
                ));
                let progress = gtk::ProgressBar::new();
                progress
                    .set_fraction((n(&t["bytes"]) as f64 / n(&t["size"]).max(1) as f64).min(1.));
                info.append(&progress);
            }
            h.append(&info);
            let key = &t["key"];
            if state == "Ready" {
                h.append(&self.bus.btn(
                    "Play",
                    "play",
                    "pill primary",
                    json!({"action":"offline","key":key}),
                ))
            } else if !matches!(state, "Unavailable" | "Removing") {
                let pause = matches!(state, "Queued" | "Downloading");
                h.append(&self.bus.btn(
                    if pause { "Pause" } else { "Resume" },
                    "",
                    "",
                    json!({"action":"pause_download","key":key,"value":pause}),
                ))
            }
            h.append(&self.bus.tool(
                "delete",
                "Remove",
                json!({"ui":"remove","title":label,"key":key,"generation":t["generation"]}),
            ));
            page.append(&h)
        }
    }
    pub(super) fn open_guide_programme(&mut self, programme: &Value) {
        // A preview's ordinal is never a valid handle for recording. Resolve
        // the displayed airing against the selected channel's fresh reply.
        let mut matches = list(&self.live["programmes"])
            .iter()
            .enumerate()
            .filter(|(_, p)| *p == programme);
        if let Some((i, p)) = matches.next()
            && matches.next().is_none()
        {
            self.panel_request(
                json!({"ui":"recording","index":i,"title":p["title"],"start":p["start"],"end":p["end"]}),
            );
        } else {
            self.say("Listings changed. Choose the programme again.");
        }
    }

    fn guide_grid(&mut self, page: &gtk::Box, rows: &[Value], window: &Value, period: usize) {
        const HEIGHT: i32 = 56;
        const RULER: i32 = 30;
        let px = |seconds: u64| (seconds as f64 * 0.06).round();
        let start = n(&window["start"]);
        let end = n(&window["end"]);
        let width = px(end.saturating_sub(start)) as i32;
        if width == 0 {
            page.append(&text("No guide data", "caption"));
            return;
        }
        let line = row(6);
        let gutter = col(0);
        gutter.set_width_request(if self.compact { 104 } else { 154 });
        let ruler = row(0);
        ruler.set_height_request(RULER);
        gutter.append(&ruler);
        line.append(&gutter);
        let tracks = gtk::Fixed::new();
        let station_page = rows.iter().enumerate().skip(self.selected / 6 * 6).take(6);
        let height = RULER + station_page.len() as i32 * HEIGHT;
        tracks.set_size_request(width, height);
        for tick in list(&window["ticks"]) {
            let label = glib::DateTime::from_unix_local(n(tick) as i64)
                .and_then(|dt| dt.format("%H:%M"))
                .unwrap_or_default();
            let label = text(&label, "eyebrow");
            label.set_ellipsize(gtk::pango::EllipsizeMode::None);
            tracks.put(
                &label,
                px(n(tick).saturating_sub(start)) + 3.,
                4.,
            );
        }
        for (row, (i, channel)) in station_page.enumerate() {
            let selected = i == self.selected;
            let name = format!("{}  {}", s(&channel["number"]), s(&channel["name"]));
            let station = self.bus.btn(
                "",
                "",
                if selected { "flat chosen" } else { "flat" },
                json!({"ui":"guide","index":i}),
            );
            station.set_height_request(HEIGHT);
            station.set_child(Some(&text(name.trim_start(), "caption")));
            station.set_tooltip_text(Some(name.trim_start()));
            station.update_property(&[gtk::accessible::Property::Label(name.trim_start())]);
            gutter.append(&station);
            let data = if selected {
                &self.live
            } else {
                self.previews.get(&i).unwrap_or(&Value::Null)
            };
            let y = f64::from(RULER + row as i32 * HEIGHT);
            let programmes = list(&data["programmes"]);
            if programmes.is_empty() {
                if data.get("programmes").is_some() {
                    let label = text("No guide data", "eyebrow");
                    label.set_ellipsize(gtk::pango::EllipsizeMode::None);
                    tracks.put(&label, 8., y + 15.);
                } else {
                    let blank = col(0);
                    blank.add_css_class("placeholder");
                    blank.set_size_request(108, HEIGHT - 4);
                    tracks.put(&blank, 0., y);
                }
            }
            for (index, p) in programmes.iter().enumerate() {
                let offset = n(&p["offset"]);
                let x = px(offset);
                let w = (px(offset + n(&p["duration"])) - x) as i32;
                if w <= 0 {
                    continue;
                }
                let title = s(&p["title"]);
                let booked = selected && list(&self.live["booked"]).iter().any(|b| b == index);
                let cell = self.bus.btn(
                    "",
                    "",
                    "flat guide-cell",
                    json!({"ui":"guide_programme","index":i,"programme":p}),
                );
                cell.set_child(Some(&text(title, "caption")));
                cell.set_size_request(w, HEIGHT - 4);
                let label = format!(
                    "{title}, {} to {}{}",
                    day(&p["start"]),
                    day(&p["end"]),
                    if booked { ", will record" } else { "" }
                );
                cell.set_tooltip_text(Some(&label));
                cell.update_property(&[gtk::accessible::Property::Label(&label)]);
                if booked {
                    cell.add_css_class("guide-booked");
                }
                tracks.put(&cell, x, y);
            }
        }
        let track = gtk::Overlay::new();
        track.set_child(Some(&tracks));
        if period != 1 {
            let marker = gtk::DrawingArea::new();
            marker.set_can_target(false);
            marker.set_draw_func(move |_, cr, _, height| {
                let now = glib::DateTime::now_local().map_or(0, |d| d.to_unix() as u64);
                if (start..end).contains(&now) {
                    cr.set_source_rgb(0.86, 0.32, 0.32);
                    cr.rectangle(px(now - start), 22., 2., f64::from(height - 22));
                    let _ = cr.fill();
                }
            });
            let weak = marker.downgrade();
            glib::timeout_add_seconds_local(30, move || {
                let Some(marker) = weak.upgrade() else { return glib::ControlFlow::Break; };
                marker.queue_draw();
                glib::ControlFlow::Continue
            });
            track.add_overlay(&marker);
        }
        let scroller = gtk::ScrolledWindow::builder()
            .child(&track)
            .hexpand(true)
            .overlay_scrolling(false)
            .hscrollbar_policy(gtk::PolicyType::Automatic)
            .vscrollbar_policy(gtk::PolicyType::Never)
            .build();
        let adjustment = scroller.hadjustment();
        let offset = self.guide_x.clone();
        let ready = Rc::new(Cell::new(false));
        adjustment.connect_value_changed({
            let (offset, ready) = (offset.clone(), ready.clone());
            move |a| {
                if ready.get() {
                    offset.set(a.value());
                }
            }
        });
        scroller.add_tick_callback(move |_, _| {
            if adjustment.page_size() <= 0. {
                return glib::ControlFlow::Continue;
            }
            adjustment.set_value(offset.get());
            ready.set(true);
            glib::ControlFlow::Break
        });
        line.append(&rail::Rail::scroll(&scroller));
        page.append(&line);
    }

    pub(super) fn guide(&mut self, page: &gtk::Box, e: &Value) {
        let bookings = e["event"] == "bookings";
        let period = n(&self.route["window"]) as usize;
        let rows = list(&e[if bookings { "items" } else { "channels" }]);
        if bookings {
            page.append(&text("Recordings", "heading"));
            page.append(&text("Scheduled", "heading"));
        } else {
            let now_only = self.route["now"] == true;
            let h = row(6);
            if !self.compact {
                h.append(&text("Live TV", "heading"));
                h.append(&spacer());
            }
            for (name, window, now) in [("Guide", 0, false), ("On now", 0, true), ("Tonight", 2, false), ("Tomorrow", 1, false)] {
                if window == 2 && period != 2 && glib::DateTime::now_local().is_ok_and(|d| d.hour() >= 20) {
                    continue;
                }
                h.append(&self.bus.btn(
                    name,
                    "",
                    if period == window && now_only == now {
                        "chosen flat"
                    } else {
                        "flat"
                    },
                    json!({"ui":"guide_window","window":window,"now":now}),
                ));
            }
            h.append(&self.bus.btn("Recordings", "clock", "flat", go("bookings")));
            page.append(&h);
            if rows.is_empty() {
                page.append(&text("No channels available", "caption"));
                return;
            }
            self.selected = self.selected.min(rows.len() - 1);
            if self.live.is_null() {
                self.host
                    .borrow_mut()
                    .send(json!({"action":"guide","index":self.selected,"window":period}));
                self.live = json!({"index":self.selected});
            }
            for i in (0..rows.len()).skip(self.selected / 6 * 6).take(6) {
                if i != self.selected
                    && !self.previews.contains_key(&i)
                    && self.loading_previews.len() < 5
                    && self.loading_previews.insert((period, i))
                {
                    self.host
                        .borrow_mut()
                        .send(json!({"action":"preview","index":i,"window":period}));
                }
            }
            let channel = &rows[self.selected];
            let preview = col(14);
            preview.add_css_class("hero");
            let details = col(12);
            pad(&details, 22, 30);
            let now = glib::DateTime::now_local().map_or(0, |d| d.to_unix() as u64);
            let current = |t: &&Value| n(&t["start"]) <= now && n(&t["end"]) > now;
            let programmes = list(&self.live["programmes"]);
            let on_air = if period != 0 {
                programmes.first()
            } else {
                programmes.iter().find(current)
            };
            details.append(&text(
                format!("{}  {}", s(&channel["number"]), s(&channel["name"])).trim_start(),
                "caption",
            ));
            let title = text(on_air.map_or("", |p| s(&p["title"])), "brand");
            title.set_height_request(42);
            details.append(&title);
            let tune = self.bus.btn(
                "Watch live",
                "play",
                "pill primary",
                json!({"action":"tune","index":self.selected}),
            );
            tune.set_halign(Align::Start);
            let actions = row(4);
            if period == 0 {
                actions.append(&tune);
            }
            let pinned = channel["pinned"] == true;
            actions.append(&self.bus.tool(if pinned { "pin" } else { "pin-outline" },
                if pinned { "Unpin from Home" } else { "Pin to Home" },
                json!({"action":"set_channel_pin","id":channel["id"],"pinned":!pinned}),
            ));
            details.append(&actions);
            let layer = gtk::Overlay::new();
            layer.add_css_class("hero");
            layer.set_overflow(gtk::Overflow::Hidden);
            layer.set_child(Some(&preview));
            if let Some(id) = on_air.and_then(|p| p["art"].as_str()) {
                let art = self.art.guide(id);
                art.set_can_target(false);
                layer.add_overlay(&art);
            }
            layer.add_overlay(&details);
            layer.set_measure_overlay(&details, true);
            page.append(&layer);
            if rows.len() > 6 {
                let bus = self.bus.clone();
                page.append(&pick(
                    &rows.iter().map(|x| s(&x["name"])).collect::<Vec<_>>(),
                    self.selected,
                    move |i| bus.send(json!({"ui":"guide","index":i})),
                ));
            }
            if !now_only {
                self.guide_grid(page, rows, &e["windows"][period], period);
                return;
            }
            {
                let grid = col(5);
                for (i, c) in rows.iter().enumerate().skip(self.selected / 6 * 6).take(6) {
                    let selected = self.selected == i;
                    let data = if selected {
                        &self.live
                    } else {
                        self.previews.get(&i).unwrap_or(&Value::Null)
                    };
                    let b = self.bus.btn(
                        "",
                        "",
                        if selected { "flat chosen" } else { "flat" },
                        json!({"ui":"guide","index":i}),
                    );
                    let line = row(10);
                    let name = text(s(&c["name"]), "caption");
                    name.set_width_chars(if self.compact { 10 } else { 16 });
                    name.set_max_width_chars(if self.compact { 10 } else { 16 });
                    line.append(&name);
                    let shows = row(12);
                    shows.set_homogeneous(true);
                    shows.set_hexpand(true);
                    let programmes = list(&data["programmes"]);
                    for p in programmes.iter().filter(current).take(1) {
                        let cell = col(2);
                        cell.append(&text(&day(&p["start"]), "eyebrow"));
                        cell.append(&text(s(&p["title"]), "caption"));
                        shows.append(&cell);
                    }
                    if shows.first_child().is_none() {
                        if data.get("programmes").is_none() {
                            shows.add_css_class("placeholder");
                        } else {
                            shows.append(&text("No guide data", "eyebrow"));
                        }
                    }
                    shows.set_height_request(44);
                    line.append(&shows);
                    b.set_child(Some(&line));
                    grid.append(&b);
                }
                page.append(&grid);
            }
            return;
        }
        if rows.is_empty() {
            page.append(&text("No recordings scheduled", "caption"));
        }
        for (i, t) in rows.iter().enumerate() {
            let h = row(18);
            if t["start"].is_u64() {
                h.append(&text(&day(&t["start"]), "eyebrow"));
            }
            let l = text(s(&t["title"]), "caption");
            l.set_hexpand(true);
            h.append(&l);
            if t["refused"] == true {
                h.append(&text("Won’t record", "eyebrow"));
            } else if t["series"] == true {
                h.append(&text("Series", "eyebrow"));
            }
            h.append(&self.bus.btn(
                "Cancel",
                "",
                "",
                json!({"action":"cancel_booking","index":i}),
            ));
            page.append(&h)
        }
        if e["saved_recordings"].is_array() {
            page.append(&text("Recorded", "heading"));
            let saved = list(&e["saved_recordings"]);
            if saved.is_empty() {
                page.append(&text("No completed recordings", "caption"));
            }
            for item in saved {
                let h = row(12);
                let title = text(s(&item["title"]), "caption");
                title.set_hexpand(true);
                h.append(&title);
                h.append(&self.bus.tool(
                    "play",
                    &format!("Play {}", s(&item["title"])),
                    json!({"action":"play","id":item["id"]}),
                ));
                if item["delete_key"].is_string() {
                    h.append(&self.bus.tool(
                        "delete",
                        &format!("Delete {}", s(&item["title"])),
                        json!({"ui":"delete_recording","id":item["id"],"title":item["title"],"delete_key":item["delete_key"]}),
                    ));
                }
                page.append(&h);
            }
        }
    }
}

fn receiver_name(receiver: &Value) -> &str {
    let name = s(&receiver["name"]);
    if name.trim().is_empty() {
        "Cast device"
    } else {
        name
    }
}
