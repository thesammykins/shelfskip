use super::*;
use shelfskip_core::profiles::Shader;

pub(super) fn size(bytes: &Value) -> String {
    let n = number(bytes) as f64;
    if n > 1e9 {
        format!("{:.1} GB", n / 1e9)
    } else {
        format!("{:.1} MB", n / 1e6)
    }
}

fn setting(ui: &mut Ui, label: &str, current: &mut Value, choices: &[(Value, &str)]) {
    let chosen = choices
        .iter()
        .find(|o| &o.0 == current)
        .map_or("Automatic", |o| o.1);
    ui.horizontal(|ui| {
        ui.label(label);
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            ComboBox::from_id_salt(label)
                .width(174.)
                .selected_text(chosen)
                .show_ui(ui, |ui| {
                    for (v, name) in choices {
                        ui.selectable_value(current, v.clone(), *name);
                    }
                });
        });
    });
}

impl Library {
    pub fn load_profile(&mut self, host: &mut Host, library: Option<&str>) {
        if let Some(id) = library
            && !id.is_empty()
        {
            self.library = id.to_owned();
        }
        self.profile = Value::Null;
        if !self.library.is_empty() {
            host.send(json!({"action":"profile","library":self.library}));
        }
    }
    pub fn defaults(&mut self, ui: &mut Ui, host: &mut Host) {
        let mut id = json!(self.library);
        let sources = self
            .home
            .get("source_libraries")
            .unwrap_or(&self.home["libraries"]);
        let labels = array(sources)
            .iter()
            .map(|i| {
                let name = string(&i["title"]);
                if self.viewer["paired"] != true {
                    return name.to_owned();
                }
                let primary = self.viewer["provider"] == "Plex";
                let provider = if primary != string(&i["id"]).starts_with("b:") {
                    "Plex"
                } else {
                    "Jellyfin"
                };
                format!("{name} · {provider}")
            })
            .collect::<Vec<_>>();
        let choices = array(sources)
            .iter()
            .zip(&labels)
            .map(|(i, label)| (i["id"].clone(), label.as_str()))
            .collect::<Vec<_>>();
        if choices.is_empty() {
            ui.label("No libraries available");
        } else {
            setting(ui, "Library", &mut id, &choices);
            if id != self.library {
                self.load_profile(host, id.as_str());
            }
            if self.profile.is_null() {
                for width in [0.74, 0.62, 0.7, 0.5] {
                    let (rect, _) = ui.allocate_exact_size(
                        vec2(ui.available_width() * width, 34.),
                        Sense::hover(),
                    );
                    ui.painter().rect_filled(rect, 5, soft(ui));
                }
            } else {
                let before = self.profile.clone();
                let current = Shader::deserialize(&before["shader"]).unwrap_or_default();
                let mut family = json!(player::family(current));
                setting(
                    ui,
                    "Video shader",
                    &mut family,
                    &player::SHADERS.map(|(v, label)| (json!(v), label)),
                );
                if family != json!(player::family(current)) {
                    self.profile["shader"] = family.clone();
                }
                if family == json!(Shader::Anime4K) {
                    setting(
                        ui,
                        "Preset",
                        &mut self.profile["shader"],
                        &Shader::ANIME4K_PRESETS.map(|s| (json!(s), s.anime4k_label().unwrap())),
                    );
                }
                for (key, label) in [("audio", "Audio language"), ("subtitles", "Subtitles")] {
                    let sub = key == "subtitles";
                    let mut values = if sub {
                        vec![(json!("Auto"), "Automatic"), (json!("Off"), "Off")]
                    } else {
                        vec![(Value::Null, "Automatic")]
                    };
                    for (code, lang) in [
                        ("eng", "English"),
                        ("jpn", "Japanese"),
                        ("fra", "French"),
                        ("deu", "German"),
                        ("spa", "Spanish"),
                        ("kor", "Korean"),
                        ("ita", "Italian"),
                        ("zho", "Chinese"),
                        ("por", "Portuguese"),
                        ("nld", "Dutch"),
                        ("hin", "Hindi"),
                        ("ara", "Arabic"),
                        ("swe", "Swedish"),
                        ("pol", "Polish"),
                    ] {
                        values.push((
                            if sub {
                                json!({"Language":code})
                            } else {
                                json!(code)
                            },
                            lang,
                        ));
                    }
                    setting(ui, label, &mut self.profile[key], &values);
                }
                if ui.link("Restore library defaults").clicked() {
                    self.profile = json!({"shader":"Off","audio":null,"subtitles":"Auto"});
                }
                if self.profile != before {
                    host.send(json!({"action":"set_profile","library":self.library,"profile":self.profile}));
                }
            }
        }
    }
    fn preferences(&mut self, ui: &mut Ui, host: &mut Host, prefs: &mut Preferences) {
        match self.dialog {
            Dialog::Settings => {
                for (label, page) in [
                    ("Libraries", Dialog::Libraries),
                    ("Playback", Dialog::Playback),
                    ("Accessibility", Dialog::Accessibility),
                    ("Accounts", Dialog::Account),
                ] {
                    let (row, response) =
                        ui.allocate_exact_size(vec2(ui.available_width(), 46.), Sense::click());
                    ui.painter().rect_filled(
                        row,
                        8,
                        if response.hovered() || response.has_focus() {
                            ui.visuals().widgets.hovered.bg_fill
                        } else {
                            soft(ui)
                        },
                    );
                    text_line(ui, row.shrink(13.), label, heading(16.), fg(ui));
                    icon(
                        ui,
                        "chevron",
                        row.right_center() - vec2(22., 0.),
                        16.,
                        fg(ui),
                    );
                    if response.on_hover_cursor(CursorIcon::PointingHand).clicked() {
                        if matches!(page, Dialog::Libraries) {
                            self.load_profile(host, None);
                        }
                        self.dialog = page;
                    }
                }
            }
            Dialog::Libraries => self.defaults(ui, host),
            Dialog::Playback => {
                let mut output = json!(prefs.output);
                setting(
                    ui,
                    "Video output",
                    &mut output,
                    &[
                        (json!("Auto"), "Automatic"),
                        (json!("Sdr"), "Tone map to SDR"),
                        (json!("Hdr"), "Request HDR"),
                    ],
                );
                prefs.output = string(&output).into();
                ui.checkbox(&mut prefs.passthrough, "HDMI audio passthrough");
            }
            Dialog::Accessibility => {
                let mut theme = json!(prefs.theme);
                setting(
                    ui,
                    "Theme",
                    &mut theme,
                    &["System", "Light", "Dark"].map(|v| (json!(v), v)),
                );
                prefs.theme = string(&theme).into();
                ui.checkbox(&mut prefs.large, "Larger text");
                ui.checkbox(&mut prefs.reduced, "Reduce motion");
                ui.horizontal(|ui| {
                    ui.label("Hold Q, W or U");
                    ui.add(Slider::new(&mut prefs.seconds, 1..=5).suffix(" s"));
                });
            }
            _ => {}
        }
    }
    fn source_buttons(&mut self, ui: &mut Ui, host: &mut Host, account: &mut account::Account) {
        if self.viewer["paired"] == true {
            if ui.button("Manage libraries").clicked() {
                host.send(json!({"action":"sources"}));
            }
        } else if self.viewer["paired"] == false
            && ui
                .button(if self.viewer["provider"] == "Plex" {
                    "Connect Jellyfin"
                } else {
                    "Connect Plex"
                })
                .clicked()
        {
            self.dialog = Dialog::Closed;
            if self.viewer["provider"] == "Plex" {
                account.jellyfin();
            } else {
                host.send(json!({"action":"plex","pair":true,"remember":true}));
                account.busy = true;
                account.open = true;
            }
        }
    }
    fn sources(&mut self, ui: &mut Ui, host: &mut Host) {
        let primary = array(&self.sources["primary"]);
        let secondary = array(&self.sources["secondary"]);
        if secondary.is_empty() {
            ui.label("No second server connected");
            return;
        }
        ui.label(format!(
            "{} · {}",
            string(&self.sources["provider"]),
            string(&self.sources["name"])
        ));
        for item in primary {
            ui.push_id(string(&item["id"]), |ui| {
                let k = &item["id"];
                let mut choices = vec![(Value::Null, "Separate")];
                choices.extend(
                    secondary
                        .iter()
                        .filter(|i| {
                            !self
                                .pairs
                                .iter()
                                .any(|p| p["secondary"] == i["id"] && &p["primary"] != k)
                        })
                        .map(|i| (i["id"].clone(), string(&i["title"]))),
                );
                let old = self
                    .pairs
                    .iter()
                    .find(|p| &p["primary"] == k)
                    .map_or(Value::Null, |p| p["secondary"].clone());
                let mut selected = old.clone();
                setting(ui, string(&item["title"]), &mut selected, &choices);
                if selected != old {
                    self.pairs.retain(|p| &p["primary"] != k);
                    if !selected.is_null() {
                        self.pairs
                            .push(json!({"primary":k,"secondary":selected,"prefer":"best"}));
                    }
                }
                if let Some(pair) = self.pairs.iter_mut().find(|p| &p["primary"] == k) {
                    setting(
                        ui,
                        "Prefer",
                        &mut pair["prefer"],
                        &[
                            (json!("best"), "Best quality"),
                            (json!("Plex"), "Plex"),
                            (json!("Jellyfin"), "Jellyfin"),
                        ],
                    );
                }
            });
        }
        if ui.button("Save pairs").clicked() {
            host.send(json!({"action":"set_pairs","pairs":self.pairs}));
        }
        if self.viewer["paired"] == true && ui.button("Disconnect second server").clicked() {
            host.send(json!({"action":"unpair"}));
        }
    }
    fn commands(&mut self, ui: &mut Ui, host: &mut Host, height: f32) {
        let down = ui.input_mut(|i| i.consume_key(Modifiers::NONE, Key::ArrowDown));
        let up = ui.input_mut(|i| i.consume_key(Modifiers::NONE, Key::ArrowUp));
        if down {
            self.command_index += 1;
        } else if up {
            self.command_index = self.command_index.saturating_sub(1);
        }
        let field = ui.add(
            TextEdit::singleline(&mut self.commands)
                .hint_text(if self.navigation.denied {
                    "Search commands"
                } else {
                    "Search titles, people and commands"
                })
                .desired_width(f32::INFINITY),
        );
        if std::mem::take(&mut self.focus_command) {
            field.request_focus();
        }
        if field.changed() {
            self.command_index = 0;
            self.matches = Value::Null;
            self.command_at = Some(elapsed(ui.ctx()) + 0.30);
        }
        let query = self.commands.trim().to_lowercase();
        // The host has one foreground catalogue read. Never interrupt the
        // underlying page, or replace it with a late command result.
        if !self.pending
            && !self.navigation.denied
            && !query.is_empty()
            && self.command_at.is_some_and(|at| elapsed(ui.ctx()) >= at)
        {
            self.command_at = None;
            self.photos.cancel_pending();
            host.send(json!({"action":"page", "kind":"search", "query":self.commands.trim(), "request":self.commands}));
        }
        let enter = field.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
        let width = ui.available_width();
        ScrollArea::vertical()
            .id_salt("matches")
            .max_height(height)
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.set_width(width);
                let mut index = 0;
                let mut choose = |label: &str, glyph: &str, remote: bool| {
                    if !remote && !label.to_lowercase().contains(&query) {
                        return false;
                    }
                    let selected = self.command_index == index;
                    index += 1;
                    let (rect, row) =
                        ui.allocate_exact_size(vec2(ui.available_width(), 37.), Sense::click());
                    row.widget_info(|| WidgetInfo::labeled(WidgetType::Button, true, label));
                    let alpha = if remote && !self.photos.still {
                        fade(ui.ctx(), self.matches_since, 0.24)
                    } else {
                        1.
                    };
                    if selected || row.hovered() {
                        let bg = if selected {
                            ui.visuals().selection.bg_fill
                        } else {
                            soft(ui)
                        };
                        ui.painter().rect_filled(rect, 5, bg.gamma_multiply(alpha));
                    }
                    let color = fg(ui).gamma_multiply(alpha);
                    icon(ui, glyph, rect.left_center() + vec2(20., 0.), 18., color);
                    text_line(
                        ui,
                        rect.shrink2(vec2(39., 0.)),
                        label,
                        FontId::proportional(15.),
                        color,
                    );
                    if selected && (down || up || field.changed()) {
                        row.scroll_to_me(None);
                    }
                    row.on_hover_cursor(CursorIcon::PointingHand).clicked() || selected && enter
                };
                let home = self.home.clone();
                if query.is_empty()
                    && !self.guest()
                    && let Some(item) = array(&home["resume"]).first()
                    && choose(
                        &format!(
                            "Resume {} · {}",
                            string(&item["title"]),
                            clock(number(&item["resume"]))
                        ),
                        "play",
                        false,
                    )
                {
                    self.dialog = Dialog::Closed;
                    self.play(host, item, None);
                    return;
                }
                if !self.navigation.denied && choose("Search library", "search", false) {
                    self.dialog = Dialog::Closed;
                    self.focus_search = true;
                    return;
                }
                for (_, name, glyph, page) in self.entries() {
                    if choose(&name, glyph, false) {
                        self.navigate(host, page);
                        return;
                    }
                }
                if choose("Account", "account", false) {
                    self.dialog = Dialog::Account;
                    return;
                }
                if !self.navigation.denied && choose("Library settings", "settings", false) {
                    self.load_profile(host, None);
                    self.dialog = Dialog::Libraries;
                    return;
                }
                if choose("Adjust hold duration", "clock", false) {
                    self.dialog = Dialog::Accessibility;
                    return;
                }
                if choose("Keyboard shortcuts", "info", false) {
                    self.dialog = Dialog::Shortcuts;
                    return;
                }
                if query.is_empty() || self.navigation.denied {
                    self.command_index = self.command_index.min(index.saturating_sub(1));
                    return;
                }
                for (id, name) in &self.people {
                    if choose(name, "account", false) {
                        self.navigate(host, Page::item("person", &json!({"title":name,"id":id})));
                        return;
                    }
                }
                let mut seen = std::collections::HashSet::new();
                for key in ["resume", "next_up", "recent", "watchlist", "matches"] {
                    let remote = key == "matches";
                    let items = if remote {
                        array(&self.matches["data"]["items"])
                    } else {
                        array(&home[key])
                    };
                    for item in items {
                        let show = item["series_title"]
                            .as_str()
                            .map(|s| format!("{s} · "))
                            .unwrap_or_default();
                        let name = format!("{show}{}", string(&item["title"]));
                        if !remote
                            && !format!("open {name}").to_lowercase().contains(&query)
                            && !format!("resume {name}").to_lowercase().contains(&query)
                            || !seen.insert(string(&item["id"]))
                        {
                            continue;
                        }
                        if number(&item["resume"]) > 0
                            && !self.guest()
                            && choose(
                                &format!("Resume {name} · {}", clock(number(&item["resume"]))),
                                "play",
                                remote,
                            )
                        {
                            self.dialog = Dialog::Closed;
                            self.play(host, item, None);
                            return;
                        }
                        if choose(
                            &format!("Open {name}"),
                            if show.is_empty() { "movies" } else { "shows" },
                            remote,
                        ) {
                            self.open(host, &item.clone());
                            return;
                        }
                    }
                }
                if !self.matches.is_null() && choose(&format!("Search for {query}"), "search", true)
                    || enter && index == 0
                {
                    self.navigate(
                        host,
                        Page {
                            query: self.commands.trim().into(),
                            ..Page::new("search", "Search")
                        },
                    );
                } else if self.matches.is_null() {
                    for width in [0.72, 0.55, 0.65] {
                        let (slot, _) =
                            ui.allocate_exact_size(vec2(ui.available_width(), 37.), Sense::hover());
                        ui.painter().rect_filled(
                            bounds(
                                slot.left() + 10.,
                                slot.top() + 10.,
                                slot.width() * width,
                                16.,
                            ),
                            5,
                            soft(ui),
                        );
                    }
                } else if self.matches == false {
                    ui.label("Library search unavailable");
                }
                self.command_index = self.command_index.min(index.saturating_sub(1));
            });
    }
    pub(super) fn listed(&self, item: &Value) -> bool {
        self.page.kind == "watchlist"
            || if self.page.kind == "details" && self.page.data["watchlisted"].is_boolean() {
                self.page.data["watchlisted"] == true
            } else {
                array(&self.home["watchlist"])
                    .iter()
                    .any(|i| i["id"] == item["id"])
            }
    }
    pub(super) fn watch(&self, host: &mut Host, item: &Value) {
        host.send(json!({"action":"watchlist","id":item["id"],"value":!self.listed(item)}));
    }
    pub(super) fn dialog(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        prefs: &mut Preferences,
        account: &mut account::Account,
    ) {
        let title = match self.dialog {
            Dialog::Closed => return,
            Dialog::Settings => "Settings",
            Dialog::Libraries => "Libraries",
            Dialog::Playback => "Playback",
            Dialog::Accessibility => "Accessibility",
            Dialog::Commands => "Commands",
            Dialog::Shortcuts => "Keyboard shortcuts",
            Dialog::Plan => "Download",
            Dialog::Remove(_) => "Remove download?",
            Dialog::Account => "Account",
            Dialog::More(_) => "More",
            Dialog::Move(_) => "Move",
            Dialog::Setup => "Add another server?",
            Dialog::Sources => "Combine libraries",
        };
        let mut close = false;
        let commands = matches!(self.dialog, Dialog::Commands);
        let width = (if commands { 525_f32 } else { 420. }).min(ui.max_rect().width() - 72.);
        let height = ui.max_rect().height() - 165.;
        // Keep the foreground layer for selectors that extend past the dialog.
        let id = Id::new("library-modal");
        let modal = Modal::new(id).area(Modal::default_area(id).order(Order::Middle)).frame(Frame::window(ui.style()).inner_margin(21)).show(ui.ctx(), |ui| {
            ui.set_width(width);
            ui.spacing_mut().item_spacing.y = 12.;
            ui.horizontal(|ui| {
                if matches!(self.dialog,Dialog::Libraries|Dialog::Playback|Dialog::Accessibility|Dialog::Account) && ui.button("‹").clicked() {self.dialog=Dialog::Settings;}
                ui.heading(title);
            });
            ScrollArea::vertical().max_height(height).id_salt(title).show(ui, |ui| {
                ui.set_width(width);
                match self.dialog.clone() {
                    Dialog::Closed => {}
                    Dialog::Commands => {
                        ui.spacing_mut().item_spacing.y = 3.;
                        self.commands(ui, host, (height-50.).min(360.));
                    }
                    Dialog::Shortcuts => {
                        for (label, keys) in [
                            ("Commands", "Ctrl+K"), ("Search", "Ctrl+F"), ("Settings", "Ctrl+,"),
                            ("Keyboard shortcuts", "Ctrl+?"), ("Back", "Alt+Left"), ("Refresh", "F5"),
                            ("Play or pause", "Space"), ("Playback stats", "I"), ("Mute", "M"),
                            ("Window controls", "H"), ("Volume ±2%", "Wheel on picture"), ("Seek ±5 seconds", "Wheel on timeline"),
                            ("Seek 5 seconds or 1 minute", "← → / ↑ ↓"), ("Volume", "9 / 0"),
                            ("Speed / reset", "[ ] / Backspace"), ("Audio track", "#"),
                            ("Subtitle track", "J / Shift+J"), ("Show subtitles", "V"),
                            ("Audio delay", "Ctrl+− / Ctrl++"), ("Subtitle delay", "Z / X"),
                            ("Full screen", "F11"), ("Stop", "Hold Q"), ("Watched and next", "Hold W"),
                            ("Unwatched and stop", "Hold U"),
                        ] {
                            ui.horizontal(|ui| {
                                ui.label(label);
                                ui.with_layout(Layout::right_to_left(Align::Center), |ui| { ui.label(bold(keys, 15.)); });
                            });
                        }
                    }
                    Dialog::Settings|Dialog::Libraries|Dialog::Playback|Dialog::Accessibility => self.preferences(ui,host,prefs),
                    Dialog::Sources => self.sources(ui, host),
                    Dialog::Move(id) => {
                        let entries = self.entries();
                        if let Some(index) = entries.iter().position(|entry| entry.0 == id) {
                            ui.label(&entries[index].1);
                            for (label, to) in [("Move up", index.saturating_sub(1)), ("Move down", (index + 1).min(entries.len() - 1))] {
                                if ui.add_enabled(to != index, Button::new(label)).clicked() {
                                    self.reorder(&id, to);
                                    close = true;
                                }
                            }
                        }
                    }
                    Dialog::More(item) => {
                        ui.label(bold(string(&item["title"]), 18.));
                        let details = self.page.kind == "details" && self.page.data["item"]["id"] == item["id"];
                        if !details && ui.button("Show details").clicked() {
                            self.open(host, &item);
                        }
                        let available = !details || array(&self.page.data["versions"]).iter().any(|v| v["playable"] != false);
                        let label = if number(&item["resume"]) > 0 { "Resume" } else { "Play" };
                        if ui.add_enabled(available && !self.guest(), Button::new(label)).clicked() {
                            self.play(host, &item, None);
                            close = true;
                        }
                        if ui.button(if self.listed(&item) { "Remove from Watchlist" } else { "Add to Watchlist" }).clicked() {
                            self.watch(host, &item);
                            close = true;
                        }
                        if self.viewer["provider"] == "Jellyfin" && ui.button(if item["favorite"] == true { "Remove from Favourites" } else { "Add to Favourites" }).clicked() {
                            host.send(json!({"action":"favorite","id":item["id"],"value":item["favorite"]!=true}));
                            close = true;
                        }
                        if ui.button(if item["watched"] == true { "Mark unwatched" } else { "Mark watched" }).clicked() {
                            host.send(json!({"action":"watched","id":item["id"],"value":item["watched"]!=true}));
                            close = true;
                        }
                        if ui.add_enabled(available, Button::new("Download")).clicked() {
                            self.plan_download(host, item["id"].clone());
                        }
                    }
                    Dialog::Setup => {
                        ui.label(format!("{} · {}", string(&self.viewer["provider"]), string(&self.viewer["name"])));
                        self.source_buttons(ui, host, account);
                    }
                    Dialog::Account => {
                        ui.label(bold(string(&self.viewer["name"]), 17.));
                        if self.viewer["provider"] == "Plex" {
                            for (action, label) in [("users", "Switch viewer"), ("servers", "Change server")] {
                                if ui.button(label).clicked() {
                                    host.send(json!({"action":action}));
                                    close = true;
                                }
                            }
                        }
                        self.source_buttons(ui, host, account);
                        if ui.button("Sign out").clicked() {
                            host.send(json!({"action":"sign_out"}));
                            close = true;
                        }
                    }
                    Dialog::Plan => {
                        ui.set_min_height(72.);
                        if self.plan.is_null() {
                            for width in [0.74, 0.4] {
                                let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width()*width, 24.), Sense::hover());
                                ui.painter().rect_filled(rect, 4, soft(ui));
                            }
                            return;
                        }
                        if !prefs.reduced { ui.multiply_opacity(fade(ui.ctx(), self.plan_since, 0.24)); }
                        let count = number(&self.plan["count"]);
                        let fits = number(&self.plan["fits"]);
                        ui.label(format!("{} needed · {} free", size(&self.plan["bytes"]), size(&self.plan["free"])));
                        if fits == 0 {
                            ui.label(if count == 0 { "No new originals to download" } else { "Not enough free space" });
                        } else if ui.button(format!("Download {fits} of {count}")).clicked() {
                            host.send(json!({"action":"download","count":fits}));
                            self.navigate(host, Page::new("downloads", "Downloads"));
                        }
                    }
                    Dialog::Remove(copy) => {
                        ui.label(string(&copy["item"]["title"]));
                        if ui.button("Remove from this PC").clicked() {
                            host.send(json!({"action":"remove_download","key":copy["key"]}));
                            close = true;
                        }
                    }
                }
            });
            let dismiss = match self.dialog {
                Dialog::Setup if self.viewer["provider"] == "Plex" => "Continue with Plex",
                Dialog::Setup => "Continue with Jellyfin",
                Dialog::Remove(_) | Dialog::Plan | Dialog::Sources => "Cancel",
                _ => "Done",
            };
            close |= ui.add_sized([width, 36.], primary(dismiss)).clicked();
        });
        if close || modal.should_close() {
            if !close
                && matches!(
                    self.dialog,
                    Dialog::Libraries | Dialog::Playback | Dialog::Accessibility
                )
                && ui.input(|i| i.key_pressed(Key::Escape))
            {
                self.dialog = Dialog::Settings;
                return;
            }
            if matches!(self.dialog, Dialog::Sources) {
                host.send(json!({"action":"cancel_auth"}));
            } else if matches!(self.dialog, Dialog::Plan) {
                host.send(json!({"action":"cancel_plan"}));
                self.plan = Value::Null;
            }
            self.dialog = Dialog::Closed;
        }
    }
    pub(super) fn downloads(&mut self, ui: &mut Ui, host: &mut Host) {
        let now = elapsed(ui.ctx());
        if now >= self.next_poll {
            self.next_poll = now + 1.;
            host.send(json!({"action":"downloads"}));
        }
        if self.downloads.is_null() {
            let (row, _) = ui.allocate_exact_size(vec2(ui.available_width(), 62.), Sense::hover());
            ui.painter()
                .rect_filled(bounds(row.left(), row.top(), 108., 62.), 7, soft(ui));
            for (y, w) in [(6., 125.), (31., 187.)] {
                ui.painter().rect_filled(
                    bounds(row.left() + 116., row.top() + y, w, 17.),
                    4,
                    soft(ui),
                );
            }
            return;
        }
        if !self.photos.still {
            ui.multiply_opacity(fade(ui.ctx(), self.downloads_since, 0.24));
        }
        if array(&self.downloads).is_empty() {
            ui.label("No downloads on this PC");
        }
        for copy in array(&self.downloads) {
            let state = string(&copy["state"]);
            ui.horizontal_wrapped(|ui| {
                let (r, _) = ui.allocate_exact_size(vec2(108., 62.), Sense::hover());
                self.photos.paint(ui, host, &copy["item"], r, true);
                ui.vertical(|ui| {
                    ui.label(bold(string(&copy["item"]["title"]), 17.));
                    if state == "Ready" && self.unsynced.contains(string(&copy["item"]["id"])) {
                        ui.label("Progress saved on this device");
                    } else {
                        ui.label(format!(
                            "{state} · {} of {}",
                            size(&copy["bytes"]),
                            size(&copy["size"])
                        ));
                    }
                });
                if state == "Ready" {
                    if ui.add(primary("Play offline")).clicked() {
                        host.send(json!({"action":"offline","key":copy["key"]}));
                    }
                } else if state != "Removing" {
                    let paused = matches!(state, "Paused" | "Interrupted");
                    if ui.button(if paused { "Resume" } else { "Pause" }).clicked() {
                        host.send(
                            json!({"action":"pause_download","key":copy["key"],"value":!paused}),
                        );
                    }
                }
                if ui.button("Remove").clicked() {
                    self.dialog = Dialog::Remove(copy.clone());
                }
            });
            ui.add_space(14.);
        }
    }
    pub fn guest(&self) -> bool {
        !self.party["timeline"].is_null() && self.party["invite"].is_null()
    }
    pub fn together(&mut self, ui: &mut Ui, host: &mut Host) {
        ui.spacing_mut().item_spacing.y = 9.;
        let t = &self.party["timeline"];
        if t.is_null() {
            ui.heading("Shelfskip party");
            ui.add(TextEdit::singleline(&mut self.endpoint).hint_text("Party server address"));
            ui.add(TextEdit::singleline(&mut self.invite).hint_text("Invite code"));
            ui.horizontal(|ui| {
                if ui.button("Host").clicked() {
                    host.send(json!({"action":"party","endpoint":self.endpoint.trim()}));
                }
                if ui.add_enabled(!self.invite.trim().is_empty(), Button::new("Join")).clicked() {
                    host.send(json!({"action":"party","endpoint":self.endpoint.trim(),"invite":self.invite.trim()}));
                }
            });
        } else {
            ui.heading(format!(
                "{} of {} ready",
                number(&t["ready"]),
                number(&t["seats"])
            ));
            if let Some(invite) = self.party["invite"].as_str()
                && ui.button(format!("Copy invite  {invite}")).clicked()
            {
                ui.ctx().copy_text(invite.into());
            }
            ui.horizontal_wrapped(|ui| {
                for (name, label, value) in [("play", "Play", true), ("pause", "Pause", true), ("play_anyway", "Play anyway", true), ("request", "Request pause", true), ("answer", "Allow", true), ("answer", "Decline", false)] {
                    if self.guest() != (name == "request") || name == "answer" && t["requested"] != true {
                        continue;
                    }
                    if ui.button(label).clicked() {
                        host.send(json!({"action":"party_action","sequence":t["sequence"],"name":name,"value":value}));
                    }
                }
                if ui.button("Leave party").clicked() {
                    host.send(json!({"action":"leave_party"}));
                }
            });
            if let Some(title) = t["item"]["name"].as_str()
                && self.page.kind == "together"
                && ui.button(format!("Find {title}")).clicked()
            {
                self.navigate(
                    host,
                    Page {
                        query: title.to_owned(),
                        ..Page::new("search", "Search")
                    },
                );
            }
        }
        if self.viewer["provider"] == "Jellyfin" || self.viewer["paired"] == true {
            ui.add_space(10.);
            ui.heading("Jellyfin SyncPlay");
            if self.group.is_null() {
                ui.add(TextEdit::singleline(&mut self.group_name).hint_text("Group name"));
                ui.horizontal(|ui| {
                    if ui
                        .add_enabled(
                            !self.group_name.trim().is_empty(),
                            Button::new("Create group"),
                        )
                        .clicked()
                    {
                        host.send(
                            json!({"action":"sync","name":"create","value":self.group_name.trim()}),
                        );
                    }
                    if ui.button("Find groups").clicked() {
                        host.send(json!({"action":"sync","name":"list"}));
                    }
                });
                for g in array(&self.groups) {
                    if ui.button(format!("Join {}", string(&g["name"]))).clicked() {
                        host.send(json!({"action":"sync","name":"join","value":g["id"]}));
                    }
                }
            } else {
                ui.label(string(&self.group["name"]));
                if ui.button("Leave group").clicked() {
                    host.send(json!({"action":"sync","name":"leave"}));
                }
            }
        }
    }
}
