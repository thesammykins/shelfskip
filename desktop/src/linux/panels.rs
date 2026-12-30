use super::*;
use gtk::gdk::Key;
use shelfskip_core::profiles::Shader;

pub(super) struct Palette {
    query: gtk::Entry,
    results: gtk::ListBox,
    commands: bool,
}
const SHADERS: [Shader; 5] = [
    Shader::Off,
    Shader::NvScaler,
    Shader::Anime4K,
    Shader::ArtCnnC4F16,
    Shader::ArtCnnC4F32,
];
pub(super) const NAMES: [&str; 5] = ["Off", "NVScaler", "Anime4K", "ArtCNN 16", "ArtCNN 32"];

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
fn check(active: bool, bus: &Bus, key: &'static str) -> gtk::Switch {
    let toggle = gtk::Switch::builder().active(active).build();
    let b = bus.clone();
    toggle.connect_active_notify(move |t| {
        b.send(json!({"ui":"preferences","key":key,"value":t.is_active()}))
    });
    toggle
}
fn day(v: &Value) -> String {
    glib::DateTime::from_unix_local(n(v) as i64)
        .and_then(|dt| dt.format("%a %H:%M"))
        .map(|s| s.to_string())
        .unwrap_or_default()
}
impl Ui {
    pub(super) fn close_panel(&mut self) {
        if self.planning {
            self.planning = false;
            self.host.borrow_mut().send(json!({"action":"cancel_plan"}));
        }
        if let Some(d) = self.dialog.take() {
            d.force_close()
        }
        self.palette = None;
    }
    fn panel(&mut self, title: &str, width: i32, height: i32) -> gtk::Box {
        self.close_panel();
        let dialog = adw::Dialog::builder()
            .title(title)
            .content_width(width)
            .content_height(height)
            .build();
        let view = adw::ToolbarView::new();
        view.add_top_bar(&adw::HeaderBar::new());
        let body = col(14);
        pad(&body, 20, 16);
        view.set_content(Some(&scroll(&body)));
        dialog.set_child(Some(&view));
        dialog.present(Some(&self.win));
        self.dialog = Some(dialog);
        body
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
        let b = self.panel(if commands { "Commands" } else { "Search" }, 565, 480);
        let query = entry(if commands {
            "Find a title or command"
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
        keys.connect_key_pressed(move |_, k, _, _| {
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
        });
        query.set_text(seed);
        query.grab_focus();
        query.set_position(-1);
        self.palette_results(&Value::Null);
    }
    pub(super) fn palette_results(&self, items: &Value) {
        let Some(p) = &self.palette else { return };
        p.results.remove_all();
        let query = p.query.text().to_lowercase();
        let add = |title: &str, icon: &str, m: Value| {
            let b = self.bus.btn(
                title,
                icon,
                "flat palette-row",
                json!({"ui":"activate","do":m}),
            );
            b.child().unwrap().set_halign(Align::Start);
            p.results.append(&b)
        };
        if self.play.active() {
            for (caption, name, action) in [
                (
                    "Play or pause",
                    "play",
                    json!({"ui":"control","name":"pause"}),
                ),
                ("Audio and subtitles", "audio", json!({"ui":"tracks"})),
                ("Playback options", "settings", json!({"ui":"options"})),
                (
                    "Full screen",
                    "view-fullscreen-symbolic",
                    json!({"ui":"fullscreen"}),
                ),
            ] {
                if caption.to_lowercase().contains(&query) {
                    add(caption, name, action)
                }
            }
        } else {
            let mut titles: Vec<_> = if items.is_null() {
                list(&self.home["resume"])
                    .iter()
                    .filter(|item| {
                        title(item).to_lowercase().contains(&query)
                            || s(&item["series_title"]).to_lowercase().contains(&query)
                    })
                    .collect()
            } else {
                list(items).iter().collect()
            };
            titles.sort_by_key(|item| {
                std::cmp::Reverse((n(&item["resume"]) > 0, n(&item["last_played"])))
            });
            for item in titles.into_iter().take(18) {
                let t = title(item);
                let pos = n(&item["resume"]);
                if p.commands && pos > 0 {
                    add(
                        &format!("Resume {t} · {}", clock(pos)),
                        "play",
                        json!({"action":if item["kind"]=="Episode" {"play_queue"}else{"play"},"id":item["id"]}),
                    )
                }
                add(&t, "info", open(item))
            }
            if p.commands {
                for (label, icon, m) in [
                    ("Home", "home", go("home")),
                    ("Library", "library", go("libraries")),
                    ("Downloads", "download", go("downloads")),
                    ("Live TV", "live-tv", go("channels")),
                ]
                .into_iter()
                .chain(self.destinations())
                {
                    if label.to_lowercase().contains(&query) {
                        add(label, icon, m)
                    }
                }
            }
            if !query.is_empty() {
                add(
                    "Show all results",
                    "search",
                    json!({"action":"page","kind":"search","query":query}),
                )
            }
        }
        p.results.select_row(p.results.row_at_index(0).as_ref());
    }
    pub(super) fn panel_request(&mut self, m: Value) {
        match s(&m["ui"]) {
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
            "find" if self.palette.is_some() => {
                self.generation += 1;
                self.art.pending.clear();
                self.palette_results(&Value::Null);
                let q = s(&m["text"]).trim();
                if !q.is_empty() && !self.play.active() {
                    self.host.borrow_mut().send(json!({"action":"page","kind":"search","query":q,"request":self.generation}))
                }
            }
            "more" => {
                let item = &m["item"];
                let b = self.panel(&title(item), 400, 310);
                let id = &item["id"];
                b.append(&self.bus.btn(
                    "Download",
                    "download",
                    "",
                    json!({"action":"plan","id":id}),
                ));
                if (self.account["provider"] == "Jellyfin") != s(id).starts_with("b:") {
                    b.append(&self.bus.btn(if item["favorite"]==true{"Remove from Favourites"}else{"Add to Favourites"},"star","",json!({"ui":"activate","do":{"action":"favorite","id":id,"value":item["favorite"]!=true}})))
                }
                if item["kind"] == "Episode" {
                    b.append(&self.bus.btn(
                        "Play from here",
                        "queue",
                        "",
                        json!({"action":"play_queue","id":id}),
                    ))
                }
                b.append(
                    &self
                        .bus
                        .btn("Watch Together", "party", "", json!({"ui":"party"})),
                )
            }
            "settings" | "libraries" => self.settings(m["ui"] == "libraries"),
            "keys" => {
                let b = self.panel("Keyboard shortcuts", 460, 470);
                for (label, k) in [
                    ("Search", "Ctrl+F"),
                    ("Commands", "Ctrl+K"),
                    ("Menu", "F10"),
                    ("Settings", "Ctrl+,"),
                    ("Back", "Esc"),
                    ("Play or pause", "Space"),
                    ("Seek 5 seconds / 1 minute", "← → / ↓ ↑"),
                    ("Seek 1 / 5 seconds", "Shift + ← → / ↓ ↑"),
                    ("Playback stats", "I"),
                    ("Window controls", "H"),
                    ("Volume ±2%", "Wheel over video"),
                    ("Seek 5 seconds", "Wheel over timeline"),
                    ("Audio / subtitles", "` / J"),
                    ("Subtitle visibility", "V"),
                    ("Slower / faster / reset", "[ / ] / Backspace"),
                    ("Full screen", "F"),
                    ("Volume / mute", "9 0 / M"),
                    ("Next / previous chapter", "Page Up / Down"),
                    ("Stop / Watched / Unwatched", "Hold Q / W / U"),
                ] {
                    field(&b, label, &text(k, "eyebrow"))
                }
            }
            "options" => self.play.open_options(),
            "tracks" | "fill_options" => self.options(m["ui"] == "tracks"),
            "sync" => self
                .host
                .borrow_mut()
                .send(json!({"action":"sync","name":"list"})),
            "party" => self.party_panel(),
            "receiver" => {
                self.close_panel();
                self.play
                    .receiver
                    .set_label(&format!("Playing on {}", s(&m["name"])));
                self.play.pending_cast = m["id"].clone();
                if !self.play.active() {
                    self.request(json!({"action":"play","id":self.data["item"]["id"]}))
                }
            }
            "guide" => {
                self.selected = n(&m["index"]) as usize;
                self.live = Value::Null;
                self.draw()
            }
            "on_now" => {
                self.route["now"] = m["value"].clone();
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
            "remove" => {
                let b = self.panel("Remove saved copy?", 370, 190);
                b.append(&text(s(&m["title"]), "caption"));
                b.append(&self.bus.btn(
                    "Remove",
                    "delete",
                    "destructive-action",
                    json!({"ui":"activate","do":{"action":"remove_download","key":m["key"]}}),
                ))
            }
            _ => {}
        }
    }
    pub(super) fn panel_event(&mut self, e: Value) {
        match s(&e["event"]) {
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
                    365,
                );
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
                let fits = n(&e["fits"]);
                let count = n(&e["count"]);
                b.append(&text(
                    &format!("{} · {} free", size(n(&e["bytes"])), size(n(&e["free"]))),
                    "caption",
                ));
                if fits == 0 || count == 0 {
                    b.append(&text(
                        if count == 0 {
                            "Already saved"
                        } else {
                            "Not enough space"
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
            "receivers" => {
                let b = self.panel("Cast an original", 390, 310);
                if self.play.status["casting"] == true {
                    b.append(&self.bus.btn(
                        "Play here",
                        "play",
                        "",
                        json!({"ui":"activate","do":{"ui":"control","name":"play_here"}}),
                    ))
                }
                if list(&e["receivers"]).is_empty() {
                    b.append(&text("No receivers found", "heading"));
                    b.append(&self.bus.btn(
                        "Search again",
                        "refresh",
                        "",
                        json!({"action":"receivers"}),
                    ))
                }
                for r in list(&e["receivers"]) {
                    b.append(&self.bus.btn(
                        s(&r["name"]),
                        "cast",
                        "",
                        json!({"ui":"receiver","id":r["id"],"name":r["name"]}),
                    ))
                }
            }
            "groups" => {
                let b = self.panel("Jellyfin SyncPlay", 420, 380);
                if !self.group.is_null() {
                    b.append(&text(s(&self.group["name"]), "heading"));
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
                self.close_panel();
                self.say(if self.group.is_null() {
                    "Left SyncPlay"
                } else {
                    "Joined SyncPlay"
                })
            }
            "party" => {
                self.party = e;
                if self
                    .dialog
                    .as_ref()
                    .is_some_and(|d| d.title() == "Watch Together")
                {
                    self.party_panel()
                }
            }
            _ => {}
        }
    }
    fn party_panel(&mut self) {
        let b = self.panel("Watch Together", 455, 410);
        let p = &self.party;
        let t = &p["timeline"];
        if t.is_null() {
            let server = entry("Party server hostname");
            let code = entry("Invite code");
            b.append(&server);
            b.append(&code);
            for (label, host) in [("Host a party", true), ("Join", false)] {
                let endpoint = server.clone();
                let invite = code.clone();
                let bus = self.bus.clone();
                b.append(&button(label,"party","",move||{
                    let address=endpoint.text();let address=address.trim();
                    let url=if address.starts_with("ws://")||address.starts_with("wss://"){address.to_string()}else{format!("wss://{address}/party")};
                    bus.send(json!({"action":"party","endpoint":url,"invite":if host{None}else{Some(invite.text().to_string())}}))
                }))
            }
        } else {
            let host = p["invite"].is_string();
            if host {
                let invite = text(s(&p["invite"]), "caption");
                invite.set_selectable(true);
                b.append(&invite)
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
            for (label, name, value) in [
                ("Play", "play", true),
                ("Play anyway", "play_anyway", true),
                ("Pause", "pause", true),
                ("Allow pause", "answer", true),
                ("Decline pause", "answer", false),
                ("Request pause", "request", true),
            ] {
                if host != (name == "request") && (name != "answer" || t["requested"] == true) {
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
            }
        } else {
            let b = &self.play.menu;
            clear(b);
            let bus = self.bus.clone();
            let current = self.play.status["speed"].as_f64().unwrap_or(1.);
            let mut speed = vec![0.5, 0.75, 1., 1.25, 1.5, 1.75, 2.];
            let idx = speed.partition_point(|v| *v < current);
            if speed.get(idx) != Some(&current) {
                speed.insert(idx, current);
            }
            let labels: Vec<_> = speed.iter().map(|x| format!("{x}×")).collect();
            field(
                b,
                "Speed",
                &pick(
                    &labels.iter().map(String::as_str).collect::<Vec<_>>(),
                    idx,
                    move |i| bus.send(json!({"ui":"control","name":"speed","value":speed[i]})),
                ),
            );
            if self.play.status["casting"] != true {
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
                btn.set_sensitive(name != "next" || self.play.status["has_next"] == true);
                let menu = self.play.options.downgrade();
                btn.connect_clicked(move |_| {
                    if let Some(m) = menu.upgrade() {
                        m.popdown()
                    }
                });
                b.append(&btn)
            }
        }
    }
    fn library_settings(&self, library: &gtk::Box, event: &Value) {
        clear(library);
        let libs = list(
            self.home
                .get("source_libraries")
                .unwrap_or(&self.home["libraries"]),
        );
        let id = &event["library"];
        let profile = &event["profile"];
        if !libs.is_empty() {
            let ids: Vec<_> = libs.iter().map(|v| v["id"].clone()).collect();
            let labels: Vec<_> = libs
                .iter()
                .map(|v| {
                    let name = s(&v["title"]);
                    if self.account["paired"] == true {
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
                for (name, lang) in [
                    ("English", "eng"),
                    ("French", "fra"),
                    ("German", "deu"),
                    ("Spanish", "spa"),
                    ("Japanese", "jpn"),
                    ("Italian", "ita"),
                    ("Korean", "kor"),
                    ("Portuguese", "por"),
                    ("Chinese", "zho"),
                ] {
                    names.push(name);
                    values.push(if key == "audio" {
                        json!(lang)
                    } else {
                        json!({"Language":lang})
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
    fn settings(&mut self, from_player: bool) {
        self.close_panel();
        let dialog = adw::Dialog::builder()
            .title("Settings")
            .content_width(464)
            .content_height(368)
            .build();
        let nav = adw::NavigationView::new();
        let page = |name: &str| {
            let view = adw::ToolbarView::new();
            view.add_top_bar(&adw::HeaderBar::new());
            let content = col(14);
            pad(&content, 20, 20);
            view.set_content(Some(&scroll(&content)));
            let page = adw::NavigationPage::new(&view, name);
            page.set_tag(Some(name));
            nav.add(&page);
            content
        };
        let root = page("Settings");
        let library = page("Libraries");
        let playback = page("Playback");
        let access = page("Accessibility");
        let accounts = page("Accounts");
        for (name, glyph) in [
            ("Libraries", "library"),
            ("Playback", "play"),
            ("Accessibility", "appearance"),
            ("Accounts", "account"),
        ] {
            let target = nav.downgrade();
            let btn = button("", "", "", move || {
                if let Some(nav) = target.upgrade() {
                    nav.push_by_tag(name)
                }
            });
            let line = row(12);
            pad(&line, 4, 7);
            line.append(&icon(glyph, 20, false));
            line.append(&text(name, "caption"));
            line.append(&spacer());
            line.append(&icon("chevron", 18, false));
            btn.set_child(Some(&line));
            root.append(&btn);
        }
        self.library_panel = library.downgrade();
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
        if let Some(lib) = active
            .into_iter()
            .find_map(|id| libs.iter().find(|l| l["id"] == *id))
            .or_else(|| libs.first())
        {
            self.host
                .borrow_mut()
                .send(json!({"action":"profile","library":lib["id"]}));
        } else {
            library.append(&text("No libraries available", "caption"));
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
                &["Automatic", "Tone map to SDR"],
                usize::from(self.pref.output == shelfskip_desktop::Output::Sdr),
                move |i| bus.send(json!({"ui":"preferences","key":"output","value":i})),
            ),
        );
        field(
            &playback,
            "Audio passthrough",
            &check(self.pref.passthrough, &self.bus, "passthrough"),
        );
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
        access.append(
            &self
                .bus
                .btn("Keyboard shortcuts", "", "", json!({"ui":"keys"})),
        );
        let weak = dialog.downgrade();
        nav.connect_visible_page_notify(move |n| {
            if let Some(d) = weak.upgrade() {
                d.set_can_close(n.visible_page_tag().as_deref() == Some("Settings"));
            }
        });
        dialog.set_child(Some(&nav));
        if from_player {
            nav.push_by_tag("Libraries");
        }
        let bus = self.bus.clone();
        dialog.connect_close_attempt(move |d| {
            if from_player && nav.visible_page_tag().as_deref() == Some("Libraries") {
                d.force_close();
                bus.send(json!({"ui":"options"}));
            } else {
                nav.pop();
            }
        });
        dialog.present(Some(&self.win));
        self.dialog = Some(dialog);
    }
    pub(super) fn change_preferences(&mut self, m: &Value) {
        let v = &m["value"];
        match s(&m["key"]) {
            "hold" => self.pref.hold = n(v).clamp(1, 5) as u8,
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
                self.pref.output = if v == 1 {
                    shelfskip_desktop::Output::Sdr
                } else {
                    shelfskip_desktop::Output::Auto
                }
            }
            _ => {}
        }
        self.host.borrow_mut().send(json!({"action":"output","output":self.pref.output,"passthrough":self.pref.passthrough}))
    }
    fn pairing(&mut self, e: &Value) {
        let b = self.panel("Combine libraries", 490, 470);
        let mut options = vec![];
        let secondary = list(&e["secondary"]);
        let mut names = vec!["Keep separate"];
        names.extend(secondary.iter().map(|v| s(&v["title"])));
        for lib in list(&e["primary"]) {
            let saved = list(&e["pairs"])
                .iter()
                .find(|v| v["primary"] == lib["id"])
                .unwrap_or(&Value::Null);
            let source = pick(
                &names,
                secondary
                    .iter()
                    .position(|v| v["id"] == saved["secondary"])
                    .map_or(0, |i| i + 1),
                |_| {},
            );
            field(&b, s(&lib["title"]), &source);
            let preferred = pick(
                &["Highest playable quality", "Prefer Plex", "Prefer Jellyfin"],
                ["best", "Plex", "Jellyfin"]
                    .iter()
                    .position(|v| saved["prefer"] == *v)
                    .unwrap_or(0),
                |_| {},
            );
            b.append(&preferred);
            options.push((lib["id"].clone(), source, preferred))
        }
        let bus = self.bus.clone();
        let ids: Vec<_> = secondary.iter().map(|l| l["id"].clone()).collect();
        b.append(&button("Save", "", "suggested-action", move || {
            let pairs: Vec<_> = options
                .iter()
                .filter_map(|(id, source, prefer)| {
                    let i = source.selected().checked_sub(1)?;
                    let prefer = ["best", "Plex", "Jellyfin"][prefer.selected() as usize];
                    Some(json!({"primary":id,"secondary":ids[i as usize],"prefer":prefer}))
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
        page.append(&text("Downloads", "heading"));
        if list(&e["items"]).is_empty() {
            page.append(&text("No saved titles", "caption"))
        }
        for t in list(&e["items"]) {
            let h = row(12);
            let info = col(6);
            info.set_hexpand(true);
            let label = title(&t["item"]);
            info.append(&text(&label, "caption"));
            let state = s(&t["state"]);
            info.append(&text(
                &format!(
                    "{state} · {} of {}",
                    size(n(&t["bytes"])),
                    size(n(&t["size"]))
                ),
                "eyebrow",
            ));
            let progress = gtk::ProgressBar::new();
            progress.set_fraction((n(&t["bytes"]) as f64 / n(&t["size"]).max(1) as f64).min(1.));
            info.append(&progress);
            h.append(&info);
            let key = &t["key"];
            if state == "Ready" {
                h.append(&self.bus.btn(
                    "Play",
                    "play",
                    "pill primary",
                    json!({"action":"offline","key":key}),
                ))
            } else {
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
                json!({"ui":"remove","title":label,"key":key}),
            ));
            page.append(&h)
        }
    }
    pub(super) fn guide(&mut self, page: &gtk::Box, e: &Value) {
        let bookings = e["event"] == "bookings";
        let rows = list(&e[if bookings { "items" } else { "channels" }]);
        if bookings {
            page.append(&text("Recordings", "heading"))
        } else {
            let now_only = self.route["now"] == true;
            let h = row(6);
            if !self.compact {
                h.append(&text("Live TV", "heading"));
                h.append(&spacer());
            }
            for (name, value) in [("Guide", false), ("On now", true)] {
                h.append(&self.bus.btn(
                    name,
                    "",
                    if now_only == value {
                        "chosen flat"
                    } else {
                        "flat"
                    },
                    json!({"ui":"on_now","value":value}),
                ));
            }
            if self.account["provider"] == "Jellyfin" {
                h.append(&self.bus.btn("Recordings", "clock", "flat", go("bookings")))
            }
            page.append(&h);
            if rows.is_empty() {
                page.append(&text("No channels available", "caption"));
                return;
            }
            self.selected = self.selected.min(rows.len() - 1);
            if self.live.is_null() {
                self.host
                    .borrow_mut()
                    .send(json!({"action":"guide","index":self.selected}));
                self.live = json!({"index":self.selected});
            }
            let channel = &rows[self.selected];
            let preview = col(14);
            preview.add_css_class("hero");
            let details = col(12);
            pad(&details, 22, 30);
            let now = glib::DateTime::now_local().map_or(0, |d| d.to_unix() as u64);
            let current = |t: &&Value| n(&t["start"]) <= now && n(&t["end"]) > now;
            let on_air = list(&self.live["programmes"]).iter().find(current);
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
            details.append(&tune);
            preview.append(&details);
            page.append(&preview);
            if rows.len() > 6 {
                let bus = self.bus.clone();
                page.append(&pick(
                    &rows.iter().map(|x| s(&x["name"])).collect::<Vec<_>>(),
                    self.selected,
                    move |i| bus.send(json!({"ui":"guide","index":i})),
                ));
            }
            if rows.len() > 1 || now_only {
                let grid = col(5);
                for (i, c) in rows.iter().enumerate().skip(self.selected / 6 * 6).take(6) {
                    let selected = self.selected == i;
                    let data = if selected {
                        &self.live
                    } else {
                        self.previews.entry(i).or_insert_with(|| {
                            self.host
                                .borrow_mut()
                                .send(json!({"action":"preview","index":i}));
                            json!({"index":i})
                        })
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
                    for p in programmes
                        .iter()
                        .filter(|p| !now_only || current(p))
                        .take(if self.compact || now_only { 1 } else { 3 })
                    {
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
            if now_only {
                return;
            }
            if !self.live["programmes"].is_array() {
                for _ in 0..4 {
                    let line = row(0);
                    line.add_css_class("placeholder");
                    line.set_height_request(34);
                    page.append(&line);
                }
                return;
            }
        }
        let titles = if bookings {
            rows
        } else {
            list(&self.live["programmes"])
        };
        if titles.is_empty() {
            page.append(&text(
                if bookings {
                    "No recordings scheduled"
                } else {
                    "No guide data"
                },
                "caption",
            ))
        }
        for (i, t) in titles.iter().enumerate() {
            let h = row(18);
            h.append(&text(&day(&t["start"]), "eyebrow"));
            let l = text(s(&t["title"]), "caption");
            l.set_hexpand(true);
            h.append(&l);
            if self.account["provider"] == "Jellyfin" {
                h.append(&self.bus.btn(
                    if bookings { "Cancel" } else { "Record" },
                    "",
                    "",
                    json!({"action":if bookings{"cancel_booking"}else{"record"},"index":i}),
                ))
            }
            page.append(&h)
        }
    }
}
