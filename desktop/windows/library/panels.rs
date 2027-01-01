use super::*;
use eframe::egui::accesskit::{HasPopup, Live, Role};
use shelfskip_core::profiles::Shader;

pub(super) fn size(bytes: &Value) -> String {
    let n = number(bytes) as f64;
    if n > 1e9 {
        format!("{:.1} GB", n / 1e9)
    } else {
        format!("{:.1} MB", n / 1e6)
    }
}

// Shared by every desktop app, so the host saves them.
fn player_settings(ui: &mut Ui, host: &mut Host, prefs: &mut Preferences) {
    let mut hide = prefs.player["hide_after"].clone();
    if hide.is_null() {
        return;
    }
    let mut next = prefs.player["next_after"].clone();
    setting(
        ui,
        "Play next episode",
        &mut next,
        &[
            (json!(0), "Off"),
            (json!(5), "After 5 s"),
            (json!(10), "After 10 s"),
            (json!(20), "After 20 s"),
        ],
    );
    let mut asking = prefs.player["still_watching"].clone();
    setting(
        ui,
        "Ask “Still watching?”",
        &mut asking,
        &[
            (json!(0), "Never"),
            (json!(1), "After 1 hour"),
            (json!(2), "After 2 hours"),
            (json!(3), "After 3 hours"),
        ],
    );
    setting(
        ui,
        "Hide controls after",
        &mut hide,
        &[
            (json!(2), "2 seconds"),
            (json!(3), "3 seconds"),
            (json!(5), "5 seconds"),
            (json!(10), "10 seconds"),
            (json!(0), "Never"),
        ],
    );
    let buffers = array(&prefs.player["buffers"]);
    // Each size says how long it lasts, at this video's rate once it's known.
    let (rate, at) = match prefs.rate {
        0 => (2_500_000, " at 20 Mbps"),
        rate => (rate, ""),
    };
    let names: Vec<_> = buffers
        .iter()
        .map(|b| {
            let mb = number(&b["mb"]);
            let size = if mb < 1000 {
                format!("{mb} MB")
            } else {
                format!("{},{:03} MB", mb / 1000, mb % 1000)
            };
            let seconds = mb * 1_000_000 / rate;
            if seconds < 60 {
                format!("{size} · about {seconds} s{at}")
            } else {
                format!("{size} · about {} min{at}", (seconds + 30) / 60)
            }
        })
        .collect();
    let choices: Vec<_> = buffers
        .iter()
        .zip(&names)
        .map(|(b, name)| (b["mb"].clone(), name.as_str()))
        .collect();
    let mut buffer = prefs.player["buffer_mb"].clone();
    setting(ui, "Buffer", &mut buffer, &choices);
    let mut picture = prefs.player["picture_size"].clone();
    setting(ui, "Picture size", &mut picture, &shelfskip_desktop::settings::PICTURE_SIZES.map(|v| (json!(v), v)));
    let mut speed = prefs.player["default_speed"].clone();
    setting(ui, "Default speed", &mut speed, &shelfskip_desktop::settings::DEFAULT_SPEEDS.map(|(v, label)| (json!(v), label)));
    let mut dialogue = prefs.player["dialogue_boost"].clone();
    setting(ui, "Dialogue boost", &mut dialogue, &shelfskip_desktop::settings::DIALOGUE_LEVELS.map(|v| (json!(v), v)));
    for (name, label) in [("skip_intros", "Skip intros"), ("skip_credits", "Skip credits")] {
        let mut value = prefs.player[name].clone();
        setting(ui, label, &mut value, &shelfskip_desktop::settings::MARKER_MODES.map(|v| (json!(v), v)));
        if value != prefs.player[name] {
            host.send(json!({"action":"player_settings", name:value}));
            prefs.player[name] = value;
        }
    }
    for (name, value) in [
        ("picture_size", picture),
        ("default_speed", speed),
        ("dialogue_boost", dialogue),
        ("next_after", next),
        ("still_watching", asking),
        ("hide_after", hide),
        ("buffer_mb", buffer),
    ] {
        if value != prefs.player[name] {
            host.send(json!({"action":"player_settings", name:value}));
            prefs.player[name] = value;
        }
    }
    for (name, label, source) in [
        ("skip_back", "Skip back", "skips"),
        ("skip_forward", "Skip forward", "skips"),
        ("resume_rewind", "Rewind on resume", "rewinds"),
    ] {
        let mut value = prefs.player[name].clone();
        let choices: Vec<_> = array(&prefs.player[source])
            .iter()
            .map(|v| {
                (
                    v.clone(),
                    if *v == 0 {
                        "Off".into()
                    } else {
                        format!("{v} s")
                    },
                )
            })
            .collect::<Vec<(Value, String)>>();
        setting(
            ui,
            label,
            &mut value,
            &choices
                .iter()
                .map(|(v, label)| (v.clone(), label.as_str()))
                .collect::<Vec<_>>(),
        );
        if value != prefs.player[name] {
            host.send(json!({"action":"player_settings", name:value}));
            prefs.player[name] = value;
        }
    }
}

pub(crate) fn setting(
    ui: &mut Ui,
    label: &str,
    current: &mut Value,
    choices: &[(Value, &str)],
) -> Response {
    let selected = choices.iter().position(|o| &o.0 == current);
    let chosen = selected.map_or("Automatic", |i| choices[i].1);
    ui.horizontal(|ui| {
        let caption = ui.label(label);
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            let id = ui.make_persistent_id(Id::new(label));
            let list = id.with("accessible choices");
            let was_open = ComboBox::is_open(ui.ctx(), id);
            let escape = ui.input(|i| i.key_pressed(Key::Escape));
            let mut picked = false;
            let combo = ComboBox::from_id_salt(label)
                .width(ui.available_width().min(174.))
                .truncate()
                .selected_text(chosen)
                .show_ui(ui, |ui| {
                    let ctx = ui.ctx().clone();
                    ctx.accesskit_node_builder(list, |node| node.set_role(Role::ListBox));
                    ctx.with_accessibility_parent(list, || {
                        for (index, (v, name)) in choices.iter().enumerate() {
                            let option = ui.selectable_label(selected == Some(index), *name);
                            ctx.accesskit_node_builder(option.id, |node| {
                                node.set_role(Role::ListBoxOption);
                                node.clear_toggled();
                                node.set_selected(selected == Some(index));
                            });
                            if !was_open && style::reading(&ctx) && index == selected.unwrap_or(0) {
                                option.request_focus();
                                option.scroll_to_me(None);
                            }
                            if option.clicked() {
                                *current = v.clone();
                                picked = true;
                                // Keyboard and Narrator activation don't generate a pointer click.
                                ui.close();
                            }
                        }
                    });
                });
            let open = ComboBox::is_open(ui.ctx(), combo.response.id);
            style::combo_name(&combo, label);
            let response = combo.response.labelled_by(caption.id);
            ui.ctx().accesskit_node_builder(response.id, |node| {
                node.set_value(
                    choices
                        .iter()
                        .find(|o| &o.0 == current)
                        .map_or("Automatic", |o| o.1),
                );
                node.set_has_popup(HasPopup::Listbox);
                // This AccessKit Windows adapter has no ExpandCollapse provider.
                // Setting `expanded` would suppress Invoke, leaving Narrator unable to open it.
                node.set_description(if open { "Expanded" } else { "Collapsed" });
            });
            if !open && (picked || was_open && escape) {
                response.request_focus();
            }
            response
        })
        .inner
    })
    .inner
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
                    for &(code, lang) in shelfskip_desktop::settings::LANGUAGES {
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
        let scope = string(&self.home["navigation_scope"]);
        let libraries = array(&self.home["libraries"]);
        if !self.navigation.denied && !scope.is_empty() && !libraries.is_empty() {
            ui.separator();
            ui.label("Navigation");
            for library in libraries {
                let id = &library["id"];
                if !id.as_str().is_some_and(|id| !id.is_empty()) {
                    continue;
                }
                let title = string(&library["title"]);
                let pinned = array(&self.home["navigation_libraries"])
                    .iter()
                    .any(|item| item["id"] == *id);
                ui.push_id(string(id), |ui| {
                    ui.horizontal_wrapped(|ui| {
                        ui.label(title);
                        let label = if pinned { "Unpin from Navigation" } else { "Pin to Navigation" };
                        let action = ui.button(label);
                        style::name(&action, &format!("{label}: {title}"));
                        if action.clicked() {
                            host.send(json!({"action":"set_library_pin","scope":scope,"id":id,"pinned":!pinned}));
                        }
                    });
                });
            }
        }
    }
    fn preferences(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        prefs: &mut Preferences,
        entering: bool,
    ) {
        match self.dialog {
            Dialog::Settings => {
                for (label, page) in [
                    ("Home", Dialog::Home),
                    ("Libraries", Dialog::Libraries),
                    ("Playback", Dialog::Playback),
                    ("Accessibility", Dialog::Accessibility),
                    ("Keyboard shortcuts", Dialog::Shortcuts),
                    ("Accounts", Dialog::Account),
                ] {
                    let (row, response) =
                        ui.allocate_exact_size(vec2(ui.available_width(), 46.), Sense::click());
                    response.widget_info(|| {
                        WidgetInfo::labeled(WidgetType::Button, response.enabled(), label)
                    });
                    if entering && matches!(page, Dialog::Libraries) {
                        response.request_focus();
                    }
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
                        } else if matches!(page, Dialog::Shortcuts) {
                            self.edit_shortcuts(None);
                        } else if matches!(page, Dialog::Home)
                            && !self.navigation.denied
                            && !self.shelves_pending
                        {
                            self.shelves_pending = true;
                            host.send(json!({"action":"home_shelves"}));
                        }
                        self.dialog = page;
                    }
                }
                CollapsingHeader::new("Release notes")
                    .default_open(false)
                    .show(ui, |ui| {
                        ui.add(Label::new(include_str!("../../release-notes.txt")).wrap());
                    });
                let update = host.updates();
                if update["available"] == true {
                    ui.horizontal(|ui| {
                        let click = ui.add_enabled_ui(update["checking"] != true, |ui| {
                            let (rect, _) = ui.allocate_exact_size(Vec2::splat(32.), Sense::hover());
                            style::action_icon(ui, rect, "refresh", "Check for update", fg(ui))
                        });
                        if click.inner {
                            host.send(json!({"action":"check_update"}));
                        }
                        if let Some(status) = update["status"].as_str() {
                            let label = ui.add(Label::new(status).wrap());
                            ui.ctx().accesskit_node_builder(label.id, |node| node.set_live(Live::Polite));
                        }
                    });
                }
            }
            Dialog::Home => self.home_settings(ui, host),
            Dialog::Libraries => {
                if entering { host.send(json!({"action":"player_settings"})); }
                ui.checkbox(&mut prefs.show_watchlist, "Show Watchlist");
                let folder = prefs.player["download_folder"].as_str();
                ui.horizontal(|ui| {
                    ui.label("Download folder");
                    if ui.button("Choose…").clicked() {
                        use windows_sys::Win32::{System::Com::CoTaskMemFree, UI::Shell::*};
                        let mut name = [0u16; 260];
                        let picker = BROWSEINFOW {
                            hwndOwner: unsafe {
                                windows_sys::Win32::UI::Input::KeyboardAndMouse::GetActiveWindow()
                            },
                            pszDisplayName: name.as_mut_ptr(),
                            lpszTitle: windows_sys::w!("Download folder"),
                            ulFlags: BIF_RETURNONLYFSDIRS,
                            ..Default::default()
                        };
                        let chosen = unsafe { SHBrowseForFolderW(&picker) };
                        if !chosen.is_null() {
                            let mut path = [0u16; 260];
                            let ok = unsafe { SHGetPathFromIDListW(chosen, path.as_mut_ptr()) };
                            unsafe { CoTaskMemFree(chosen.cast()) };
                            if ok != 0
                                && let Some(end) = path.iter().position(|p| *p == 0)
                                && let Ok(path) = String::from_utf16(&path[..end])
                            {
                                host.send(
                                    json!({"action":"player_settings","download_folder":path}),
                                );
                            }
                        }
                    }
                    if ui
                        .add_enabled(folder.is_some(), Button::new("Use default"))
                        .clicked()
                    {
                        host.send(json!({"action":"player_settings","download_folder":null}));
                    }
                });
                ui.label(folder.unwrap_or("Shelfskip default"));
                let mut quality = prefs.player["download_quality"].clone();
                setting(ui, "Download quality", &mut quality, &[
                    (json!("original"), "Original"),
                    (json!("full_hd"), "1080p"),
                    (json!("hd"), "720p"),
                ]);
                if quality != prefs.player["download_quality"] {
                    host.send(json!({"action":"player_settings","download_quality":quality}));
                }
                let mut limit = prefs.player["download_limit_gb"].clone();
                let choices: Vec<_> = array(&prefs.player["download_limits"])
                    .iter()
                    .map(|o| (o["gb"].clone(), string(&o["label"])))
                    .collect();
                if !choices.is_empty() {
                    setting(ui, "Download storage limit", &mut limit, &choices);
                    if limit != prefs.player["download_limit_gb"] {
                        host.send(json!({"action":"player_settings","download_limit_gb":limit}));
                    }
                }
                ui.add_enabled_ui(prefs.player["artwork_busy"] != true, |ui| {
                    let mut artwork = prefs.player["saved_artwork"].clone();
                    setting(ui, "Save artwork", &mut artwork, &[
                        (json!("Library"), "Whole library"),
                        (json!("Home"), "Home only"),
                        (json!("None"), "Don’t save"),
                    ]);
                    if artwork != prefs.player["saved_artwork"] {
                        host.send(json!({"action":"player_settings","saved_artwork":artwork}));
                    }
                    let bytes = &prefs.player["artwork_bytes"];
                    if number(bytes) > 0 && ui.button(format!("Clear saved artwork ({})", size(bytes))).clicked() {
                        host.send(json!({"action":"player_settings","clear_artwork":true}));
                    }
                });
                self.defaults(ui, host);
            }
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
                ui.checkbox(&mut prefs.passthrough, "Audio passthrough")
                    .on_hover_text(
                        "A receiver decoding passthrough audio may ignore player volume and mute.",
                    );
                player_settings(ui, host, prefs);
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
                hold_time(ui, "Hold time", &mut prefs.seconds);
                for (id, label, values) in shelfskip_desktop::settings::SUBTITLE_CHOICES {
                    let choices: Vec<_> = values
                        .iter()
                        .enumerate()
                        .map(|(i, &v)| (json!(i), v))
                        .collect();
                    let mut value = prefs.player[id].clone();
                    setting(
                        ui,
                        &format!("Subtitle {}", label.to_lowercase()),
                        &mut value,
                        &choices,
                    );
                    if value != prefs.player[id] {
                        host.send(json!({"action":"player_settings",id:value}));
                        prefs.player[id] = value;
                    }
                }
            }
            _ => {}
        }
    }
    fn home_settings(&mut self, ui: &mut Ui, host: &mut Host) {
        if self.navigation.denied {
            ui.label("Home shelves are unavailable");
            return;
        }
        if self.shelves.is_null() {
            ui.label("Loading Home shelves…");
            return;
        }
        let shelves = self.shelves.clone();
        let rows = array(&shelves["rows"]);
        let scope = &shelves["scope"];
        if rows.is_empty() {
            ui.label("No Home shelves available");
        }
        for (index, row) in rows.iter().enumerate() {
            let id = &row["id"];
            let title = string(&row["title"]);
            ui.push_id(string(id), |ui| {
                ui.spacing_mut().item_spacing.y = 4.;
                ui.add_enabled_ui(!self.shelves_pending, |ui| {
                    let mut visible = row["visible"] == true;
                    if ui.checkbox(&mut visible, title).changed() {
                        self.shelves_pending = true;
                        self.shelves_edit = true;
                        host.send(json!({"action":"home_shelf_visibility","scope":scope,"id":id,"visible":visible}));
                    }
                    ui.horizontal(|ui| {
                        for (direction, enabled) in [("up", index > 0), ("down", index + 1 < rows.len())] {
                            let glyph = if direction == "up" { "↑" } else { "↓" };
                            let label = format!("Move {title} {direction}");
                            let response = ui.add_enabled(enabled && !self.shelves_pending, Button::new(glyph)).on_hover_text(&label);
                            style::name(&response, &label);
                            if response.clicked() {
                                self.shelves_pending = true;
                                self.shelves_edit = true;
                                host.send(json!({"action":"home_shelf_move","scope":scope,"id":id,"direction":direction}));
                            }
                        }
                    });
                    if id == "live.channels" {
                        return;
                    }
                    if row["pinned_view"] == true {
                        let label = format!("Unpin {title} from Home");
                        let action = ui.add_enabled(!self.shelves_pending, Button::new("−")).on_hover_text(&label);
                        style::name(&action, &label);
                        if action.clicked() {
                            self.shelves_pending = true;
                            self.shelves_edit = true;
                            host.send(json!({"action":"unpin_home_view","scope":scope,"id":id}));
                        }
                    }
                    ui.add_enabled_ui(!self.shelves_pending, |ui| {
                        let mut wide = row["wide"].clone();
                        let response = setting(ui, "Style", &mut wide, &[(json!(true), "Wide"), (json!(false), "Posters")]);
                        style::name(&response, &format!("Style for {title}"));
                        if wide != row["wide"] {
                            self.shelves_pending = true;
                            self.shelves_edit = true;
                            host.send(json!({"action":"home_shelf_style","scope":scope,"id":id,"wide":wide}));
                        }
                    });
                    ui.add_enabled_ui(!self.shelves_pending, |ui| {
                        let mut limit = row["limit"].clone();
                        let mut choices = vec![(json!(5), "5"), (json!(10), "10"), (json!(15), "15"), (json!(20), "20")];
                        if row["sort"].is_null() && row["pinned_view"] != true {
                            choices.push((Value::Null, "All"));
                        }
                        let response = setting(ui, "Limit", &mut limit, &choices);
                        style::name(&response, &format!("Limit for {title}"));
                        if limit != row["limit"] {
                            self.shelves_pending = true;
                            self.shelves_edit = true;
                            host.send(json!({"action":"home_shelf_limit","scope":scope,"id":id,"limit":limit}));
                        }
                    });
                    if !row["sort"].is_null() {
                        ui.add_enabled_ui(!self.shelves_pending, |ui| {
                            let mut sort = row["sort"].clone();
                            let response = setting(ui, "Sort", &mut sort, &[
                                (json!("added"), "Recently added"),
                                (json!("released"), "Recently released"),
                                (json!("unwatched"), "Unwatched"),
                                (json!("title"), "A–Z"),
                            ]);
                            style::name(&response, &format!("Sort {title}"));
                            if sort != row["sort"] {
                                self.shelves_pending = true;
                                self.shelves_edit = true;
                                host.send(json!({"action":"home_shelf_sort","scope":scope,"id":id,"sort":sort}));
                            }
                        });
                    }
                });
            });
        }
        let undo = shelves["can_undo"] == true;
        let enabled = !self.shelves_pending && (undo || shelves["can_reset"] == true);
        let label = if undo { "Undo reset" } else { "Reset Home shelves" };
        let reset = ui.add_enabled(enabled, Button::new(if undo { "↶" } else { "↻" })).on_hover_text(label);
        style::name(&reset, label);
        if reset.clicked() {
            self.shelves_pending = true;
            self.shelves_edit = true;
            let action = if undo {
                "undo_home_shelf_reset"
            } else {
                "reset_home_shelves"
            };
            host.send(json!({"action":action,"scope":scope}));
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
                    let prefer = setting(
                        ui,
                        "Prefer",
                        &mut pair["prefer"],
                        &[
                            (json!("best"), "Best quality"),
                            (json!("Plex"), "Plex"),
                            (json!("Jellyfin"), "Jellyfin"),
                        ],
                    );
                    style::name(&prefer, &format!("Prefer for {}", string(&item["title"])));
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
    /// The one Commands list. With `player`, it acts on the title on screen
    /// and returns the chosen row for the player to carry out.
    pub fn commands(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        height: f32,
        player: Option<&[Row]>,
    ) -> Option<String> {
        let mut chosen = None;
        let keyed = |id: &str| host.shortcuts().label(id).unwrap_or_default();
        let mut extra: Vec<(String, String, String)> = [
            (
                "Keyboard shortcuts",
                "shortcuts",
                "help hotkeys keys rebind",
            ),
            ("Search library", "search", ""),
            ("Refresh", "refresh", "reload"),
            ("Back", "back", ""),
            ("Settings", "settings", "preferences"),
            ("Cast", "", "device tv"),
            ("Look for Cast devices", "", "device tv"),
        ]
        .map(|(label, id, words)| {
            let hint = if id.is_empty() {
                String::new()
            } else {
                keyed(id)
            };
            (label.into(), hint, words.into())
        })
        .into();
        for row in player.unwrap_or_default() {
            extra.push((row.label.clone(), row.hint.clone(), row.words.clone()));
        }
        // Opening another title would stop the guest's current playback.
        let commands_only = self.navigation.denied || (player.is_some() && self.guest());
        let search_label = if commands_only {
            "Search commands"
        } else if player.is_some() {
            "Search titles and commands"
        } else {
            "Search titles, people and commands"
        };
        let field = ui.add(
            TextEdit::singleline(&mut self.commands)
                .hint_text(search_label)
                .desired_width(f32::INFINITY),
        );
        style::name(&field, search_label);
        let count_id = field.id.with("announced result count");
        if std::mem::take(&mut self.focus_command) {
            field.request_focus();
            ui.data_mut(|d| d.remove::<(String, usize)>(count_id));
        }
        let down =
            field.has_focus() && ui.input_mut(|i| i.consume_key(Modifiers::NONE, Key::ArrowDown));
        let up =
            field.has_focus() && ui.input_mut(|i| i.consume_key(Modifiers::NONE, Key::ArrowUp));
        if down {
            self.command_index += 1;
        } else if up {
            self.command_index = self.command_index.saturating_sub(1);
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
            && !commands_only
            && !query.is_empty()
            && self.command_at.is_some_and(|at| elapsed(ui.ctx()) >= at)
        {
            self.command_at = None;
            self.photos.cancel_pending();
            host.send(json!({"action":"page", "kind":"search", "query":self.commands.trim(), "request":self.commands}));
        }
        let enter = field.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
        let width = ui.available_width();
        let mut count = None;
        let scroll = ScrollArea::vertical()
            .id_salt("matches")
            .max_height(height)
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.set_width(width);
                let mut index = 0;
                let mut choose = |label: &str, glyph: &str, remote: bool| {
                    let (hint, words) = extra
                        .iter()
                        .find(|e| !remote && e.0 == label)
                        .map_or(("", ""), |e| (e.1.as_str(), e.2.as_str()));
                    if !remote && !format!("{label} {words}").to_lowercase().contains(&query) {
                        return false;
                    }
                    let selected = self.command_index == index;
                    index += 1;
                    let (rect, row) =
                        ui.allocate_exact_size(vec2(ui.available_width(), 37.), Sense::click());
                    row.widget_info(|| {
                        WidgetInfo::labeled(WidgetType::Button, row.enabled(), label)
                    });
                    ui.ctx().accesskit_node_builder(row.id, |node| {
                        if !hint.is_empty() {
                            node.set_description(format!("Shortcut: {hint}"));
                        }
                    });
                    if selected && (down || up) {
                        announce(ui.ctx(), label);
                    }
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
                    if !glyph.is_empty() {
                        icon(ui, glyph, rect.left_center() + vec2(20., 0.), 18., color);
                    }
                    let hint = ui.painter().layout_no_wrap(
                        hint.to_owned(),
                        FontId::proportional(13.),
                        subtle(ui),
                    );
                    let end = rect.right() - 12. - hint.size().x;
                    text_line(
                        ui,
                        Rect::from_min_max(rect.min + vec2(39., 0.), pos2(end - 8., rect.bottom())),
                        label,
                        FontId::proportional(15.),
                        color,
                    );
                    let at = pos2(end, rect.center().y - hint.size().y / 2.);
                    ui.painter().galley(at, hint, color);
                    if row.gained_focus() || selected && (down || up || field.changed()) {
                        row.scroll_to_me(None);
                    }
                    row.on_hover_cursor(CursorIcon::PointingHand).clicked() || selected && enter
                };
                if choose("Keyboard shortcuts", "info", false) {
                    if player.is_some() {
                        chosen = Some("shortcuts".into());
                    } else {
                        self.edit_shortcuts(None);
                        self.dialog = Dialog::Shortcuts;
                    }
                    return;
                }
                if let Some(rows) = player {
                    for row in rows {
                        if choose(&row.label, row.glyph, false) {
                            chosen = Some(row.id.clone());
                            return;
                        }
                    }
                }
                let home = self.home.clone();
                // The player's list goes straight from its own rows to titles.
                if player.is_none() {
                    if self.page.kind == "details" && self.page.data["item"].is_object() {
                        let item = self.page.data["item"].clone();
                        let resume = number(&item["resume"]) > 0;
                        if !self.guest()
                            && choose(if resume { "Resume" } else { "Play" }, "play", false)
                        {
                            self.dialog = Dialog::Closed;
                            self.play(host, &item, None);
                            return;
                        }
                        if resume && !self.guest() && choose("Start over", "start-over", false) {
                            self.dialog = Dialog::Closed;
                            self.play(host, &item, Some(0));
                            return;
                        }
                        if self.can_cast_title() && choose("Cast", "cast", false) {
                            self.cast_opener = Some(CastOpener::Commands);
                            self.dialog = Dialog::Cast;
                            return;
                        }
                        if self.can_search_title()
                            && self.cast_receivers().next().is_none()
                            && choose("Look for Cast devices", "cast", false)
                        {
                            self.cast_opener = Some(CastOpener::Commands);
                            self.dialog = Dialog::Closed;
                            host.send(json!({"action":"receivers"}));
                            return;
                        }
                        let watched = item["watched"] == true;
                        let label = if watched {
                            "Mark unwatched"
                        } else {
                            "Mark watched"
                        };
                        if choose(label, "watched", false) {
                            self.dialog = Dialog::Closed;
                            host.send(json!({"action":"watched","id":item["id"],"value":!watched}));
                            return;
                        }
                        let label = if self.listed(&item) {
                            "Remove from Watchlist"
                        } else {
                            "Add to Watchlist"
                        };
                        if choose(label, "bookmark", false) {
                            self.dialog = Dialog::Closed;
                            self.watch(host, &item);
                            return;
                        }
                        if choose("Download", "download", false) {
                            self.plan_download(host, item["id"].clone());
                            return;
                        }
                        if choose("File details", "info", false) {
                            self.dialog = Dialog::Closed;
                            self.page.file_details = true;
                            return;
                        }
                    }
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
                    if !self.back.is_empty() && choose("Back", "back", false) {
                        self.back(host);
                        return;
                    }
                    for (_, name, glyph, page) in self.entries() {
                        if choose(&name, glyph, false) {
                            self.navigate(host, page);
                            return;
                        }
                    }
                    if !self.navigation.denied && choose("Refresh", "refresh", false) {
                        self.dialog = Dialog::Closed;
                        self.refresh(host);
                        return;
                    }
                    if choose("Settings", "settings", false) {
                        self.dialog = Dialog::Settings;
                        return;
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
                }
                if query.is_empty() || commands_only {
                    self.command_index = self.command_index.min(index.saturating_sub(1));
                    count = Some(index);
                    return;
                }
                for (id, name) in self.people.iter().filter(|_| player.is_none()) {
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
                            // A title page can't show under the player.
                            if player.is_some() {
                                host.send(json!({"action":"stop"}));
                            }
                            self.open(host, &item.clone());
                            return;
                        }
                    }
                }
                if player.is_none()
                    && (!self.matches.is_null()
                        && choose(&format!("Search for {query}"), "search", true)
                        || enter && index == 0)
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
                count = Some(index);
            });
        edges::scroll(ui, &scroll, 1);
        scroll_names(ui.ctx(), scroll.id, "Commands");
        if style::reading(ui.ctx())
            && !down
            && !up
            && !enter
            && (commands_only || (!self.matches.is_null() && self.matches["cached"] != true))
        {
            if let Some(count) = count.filter(|_| !query.is_empty()) {
                let changed = ui.data_mut(|d| {
                    let current = (query, count);
                    if d.get_temp::<(String, usize)>(count_id).as_ref() == Some(&current) {
                        return false;
                    }
                    d.insert_temp(count_id, current);
                    true
                });
                if changed {
                    announce(
                        ui.ctx(),
                        if count == 1 {
                            "1 result".into()
                        } else {
                            format!("{count} results")
                        },
                    );
                }
            } else if query.is_empty() {
                ui.data_mut(|d| d.remove::<(String, usize)>(count_id));
            }
        }
        chosen
    }
    pub(super) fn listed(&self, item: &Value) -> bool {
        if self.page.kind == "details" && self.page.data["watchlisted"].is_boolean() {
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
        let id = Id::new("library-modal");
        let title_id = id.with("last title");
        let title = match self.dialog {
            Dialog::Closed => {
                ui.data_mut(|d| d.remove::<&'static str>(title_id));
                return;
            }
            Dialog::Settings => "Settings",
            Dialog::Home => "Home",
            Dialog::Libraries => "Libraries",
            Dialog::Playback => "Playback",
            Dialog::Accessibility => "Accessibility",
            Dialog::Commands => "Commands",
            Dialog::Describe => "Describe a title",
            Dialog::Cast => "Cast to a device",
            Dialog::Casting { .. } | Dialog::CastCancelling(_) => "Cast",
            Dialog::CastFailed { .. } => "Couldn’t cast",
            Dialog::Shortcuts => "Keyboard shortcuts",
            Dialog::Plan => "Download",
            Dialog::Playlist(ref e)
                if e["collection"] == true && e["event"] == "playlist_choices" =>
            {
                "Add to collection"
            }
            Dialog::Playlist(ref e) if e["collection"] == true => "Edit collection",
            Dialog::Playlist(ref e) if e["event"] == "playlist_choices" => "Add to playlist",
            Dialog::Playlist(_) => "Edit playlist",
            Dialog::NewPlaylist { ref action, .. } if action["collection"] == true => {
                "New collection"
            }
            Dialog::NewPlaylist { .. } => "New playlist",
            Dialog::DeletePlaylist(ref e) if e["collection"] == true => "Delete collection?",
            Dialog::DeletePlaylist(_) => "Delete playlist?",
            Dialog::Remove(_) => "Remove download?",
            Dialog::RemoveReady(_) => "Remove completed downloads?",
            Dialog::Account => "Account",
            Dialog::More(_) => "More",
            Dialog::Move(_) => "Move",
            Dialog::Setup => "Add another server?",
            Dialog::Sources => "Combine libraries",
        };
        let description = match &self.dialog {
            Dialog::Cast => Some(format!(
                "Choose a device to play {}.",
                string(&self.page.data["item"]["title"])
            )),
            Dialog::Casting { .. } => Some("You can cancel before playback starts.".into()),
            Dialog::CastFailed { .. } => Some("Playback did not start on the receiver.".into()),
            _ => None,
        };
        let mut close = false;
        let commands = matches!(self.dialog, Dialog::Commands);
        let width = (if commands { 525_f32 } else { 420. }).min(ui.max_rect().width() - 72.);
        let height = ui.max_rect().height() - 165.;
        // The two in-flight phases have the same heading but different focus targets.
        let cancelling = matches!(self.dialog, Dialog::CastCancelling(_));
        let phase = if cancelling { "Cancelling Cast" } else { title };
        let mut entering = ui.data_mut(|d| {
            let entering = d.get_temp::<&'static str>(title_id) != Some(phase);
            d.insert_temp(title_id, phase);
            entering
        }) && (description.is_some() || cancelling || style::reading(ui.ctx()));
        let escape = ui.input(|i| i.key_pressed(Key::Escape));
        let group = id.with("accessible dialog");
        ui.ctx().accesskit_node_builder(group, |node| {
            node.set_role(Role::Dialog);
            node.set_label(title);
            node.set_modal();
            if let Some(description) = &description {
                node.set_description(description.as_str());
            }
        });
        // Keep the foreground layer for selectors that extend past the dialog.
        let modal = ui.ctx().with_accessibility_parent(group, || Modal::new(id).area(Modal::default_area(id).order(Order::Middle)).frame(Frame::window(ui.style()).inner_margin(21)).show(ui.ctx(), |ui| {
            ui.set_width(width);
            ui.spacing_mut().item_spacing.y = 12.;
            ui.horizontal(|ui| {
                if matches!(self.dialog,Dialog::Home|Dialog::Libraries|Dialog::Playback|Dialog::Accessibility|Dialog::Account|Dialog::Shortcuts) {
                    let back = ui.button("‹");
                    style::name(&back, "Back to Settings");
                    if entering && !matches!(self.dialog, Dialog::Shortcuts) {
                        back.request_focus();
                    }
                    entering = false;
                    if back.clicked() {
                        self.dialog = Dialog::Settings;
                    }
                }
                ui.heading(title);
            });
            let scroll = ScrollArea::vertical().max_height(height).id_salt(title).show(ui, |ui| {
                ui.set_width(width);
                match self.dialog.clone() {
                    Dialog::Closed => {}
                    Dialog::Describe => close = self.describe_panel(ui, host),
                    Dialog::Commands => {
                        ui.spacing_mut().item_spacing.y = 3.;
                        self.commands(ui, host, (height-50.).min(360.), None);
                    }
                    Dialog::Cast => {
                        let chosen = self.cast_receivers().find_map(|(id, name)| {
                            let button = ui
                                .push_id(id, |ui| ui.button(format!("Cast to {name}")))
                                .inner;
                            if button.gained_focus() {
                                button.scroll_to_me(None);
                            }
                            button.clicked().then(|| (id.to_owned(), name.to_owned()))
                        });
                        if let Some((id, name)) = chosen {
                            self.start_cast(host, &id, name);
                        }
                    }
                    Dialog::Casting { device, .. } => {
                        let status = ui.label(format!("Connecting to {device}…"));
                        ui.ctx().accesskit_node_builder(status.id, |node| {
                            node.set_live(Live::Polite);
                        });
                    }
                    Dialog::CastCancelling(_) => {
                        // A non-interactive focus target keeps keyboard and Narrator
                        // focus in the dialog without a second live announcement.
                        let status = ui.add(
                            Label::new("Cancelling Cast…").sense(Sense::focusable_noninteractive()),
                        );
                        if entering {
                            status.request_focus();
                        }
                    }
                    Dialog::CastFailed { play, message } => {
                        let error = ui.label(message);
                        ui.ctx().accesskit_node_builder(error.id, |node| {
                            node.set_live(Live::Assertive);
                        });
                        if self.can_search_title()
                            && self.page.data["item"]["id"] == play["id"]
                            && ui.add_sized([width, 36.], primary("Play here")).clicked()
                        {
                            self.dialog = Dialog::Closed;
                            host.send(play);
                        }
                    }
                    Dialog::Shortcuts => {
                        // Filtering mustn't resize and recentre the dialog under the pointer.
                        ui.set_min_height(height);
                        self.shortcut_list(ui, host, false);
                    }
                    Dialog::Settings|Dialog::Home|Dialog::Libraries|Dialog::Playback|Dialog::Accessibility => self.preferences(ui,host,prefs,entering),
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
                    Dialog::Playlist(e) => {
                        ui.spacing_mut().item_spacing.y = 5.;
                        let adding = e["event"] == "playlist_choices";
                        let collection = e["collection"] == true;
                        let items = array(&e["items"]);
                        if adding {
                            let label = if collection { "New collection" } else { "New playlist" };
                            let create = ui.button("+").on_hover_text(label);
                            style::name(&create, label);
                            if create.clicked() {
                                self.dialog = Dialog::NewPlaylist { name: String::new(), action: json!({"action":"playlist_create","id":e["request"]["id"],"scope":e["scope"],"request":e["request"],"collection":collection}) };
                            }
                        }
                        if items.is_empty() {
                            ui.label(match (adding, collection) { (true, true) => "No editable collections", (false, true) => "This collection is empty", (true, false) => "No editable playlists", (false, false) => "This playlist is empty" });
                        }
                        for (index, item) in items.iter().enumerate() {
                            let name = string(&item["title"]);
                            let request = &e["request"];
                            let picked = ui.push_id(string(&item["id"]), |ui| {
                                if adding { return ui.button(name).clicked(); }
                                ui.horizontal(|ui| {
                                    ui.label(name);
                                    for (down, next, label, glyph) in [(false, index.checked_sub(1), "Move up", "↑"), (true, index.checked_add(1), "Move down", "↓")] {
                                        if e["ordered"] == false { break; }
                                        let neighbor = next.and_then(|n| items.get(n));
                                        let button = ui.add_enabled(neighbor.is_some(), Button::new(glyph)).on_hover_text(label);
                                        ui.ctx().accesskit_node_builder(button.id, |node| node.set_label(format!("{label}: {name}")));
                                        if let Some(neighbor) = neighbor.filter(|_| button.clicked()) {
                                            host.send(json!({"action":"playlist_move","id":request["id"],"scope":e["scope"],"request":request,"entry":item["id"],"neighbor":neighbor["id"],"down":down}));
                                            close = true;
                                        }
                                    }
                                    let remove = ui.button("−").on_hover_text("Remove");
                                    ui.ctx().accesskit_node_builder(remove.id, |node| node.set_label(format!("Remove {name}")));
                                    remove.clicked()
                                }).inner
                            }).inner;
                            if picked {
                                let request = &e["request"];
                                let mut m = json!({"id":request["id"],"scope":e["scope"],"request":request});
                                if adding {
                                    m["action"] = json!("playlist_add");
                                    m["collection"] = json!(collection);
                                    m["playlist"] = item["id"].clone();
                                } else {
                                    m["action"] = json!("playlist_remove");
                                    m["entry"] = item["id"].clone();
                                }
                                host.send(m);
                                close = true;
                            }
                        }
                        if !adding && e["delete_version"].is_string() {
                            let label = if collection { "Delete collection…" } else { "Delete playlist…" };
                            let delete = ui.add_sized([25., 24.], Button::new("")).on_hover_text(label);
                            style::icon(ui, "delete", delete.rect.center(), 15., ui.visuals().text_color());
                            style::name(&delete, label);
                            if delete.clicked() { self.dialog = Dialog::DeletePlaylist(e); }
                        }
                    }
                    Dialog::NewPlaylist { mut action, mut name } => {
                        ui.label(if action["collection"] == true { "Collection name" } else { "Playlist name" });
                        ui.add(eframe::egui::TextEdit::singleline(&mut name).char_limit(128));
                        if ui.add_enabled(!name.trim().is_empty(), Button::new("Create")).clicked() {
                            action["name"] = json!(name);
                            host.send(action);
                            close = true;
                        } else {
                            self.dialog = Dialog::NewPlaylist { action, name };
                        }
                    }
                    Dialog::DeletePlaylist(e) => {
                        ui.label(format!("Delete “{}”? The titles will stay in your library.", string(&e["title"])));
                        ui.horizontal(|ui| {
                            if ui.button("Cancel").clicked() {
                                self.dialog = Dialog::Playlist(e.clone());
                            } else if ui.button(if e["collection"] == true { "Delete collection" } else { "Delete playlist" }).clicked() {
                                host.send(json!({"action":"playlist_delete","id":e["request"]["id"],"scope":e["scope"],"request":e["request"],"delete_version":e["delete_version"]}));
                                close = true;
                            } else {
                                self.dialog = Dialog::DeletePlaylist(e);
                            }
                        });
                    }
                    Dialog::More(item) => {
                        ui.label(bold(string(&item["title"]), 18.));
                        if self.page.kind == "details" && self.page.data["item"]["id"] == item["id"] {
                            close |= self.title_menu(ui, host, &item);
                            return;
                        }
                        if ui.button("Show details").clicked() {
                            self.open(host, &item);
                        }
                        let label = if number(&item["resume"]) > 0 { "Resume" } else { "Play" };
                        if ui.add_enabled(!self.guest(), Button::new(label)).clicked() {
                            self.play(host, &item, None);
                            close = true;
                        }
                        if ui.button(if self.listed(&item) { "Remove from Watchlist" } else { "Add to Watchlist" }).clicked() {
                            self.watch(host, &item);
                            close = true;
                        }
                        if self.can_remove_resume(&item) && ui.button("Remove from Continue Watching").clicked() {
                            host.send(json!({"action":"remove_resume","id":item["id"]}));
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
                        if ui.button("Download").clicked() {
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
                        let mut quality = self.plan_quality;
                        ui.horizontal(|ui| {
                            for (value, label) in [("original", "Original"), ("full_hd", "1080p"), ("hd", "720p")] {
                                ui.selectable_value(&mut quality, value, label);
                            }
                        });
                        if quality != self.plan_quality {
                            self.plan_quality = quality;
                            self.request_plan(host);
                        }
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
                            ui.label(if count == 0 { "Nothing new to download" } else if self.plan["limited"] == true { "Exceeds download storage limit" } else { "Not enough free space on disk" });
                        } else if ui.button(format!("Download {fits} of {count}")).clicked() {
                            host.send(json!({"action":"download","count":fits}));
                            self.navigate(host, Page::new("downloads", "Downloads"));
                        }
                    }
                    Dialog::Remove(copy) => {
                        ui.label(string(&copy["item"]["title"]));
                        if ui.button("Remove from this PC").clicked() {
                            host.send(json!({"action":"remove_download","key":copy["key"],"generation":copy["generation"]}));
                            close = true;
                        }
                    }
                    Dialog::RemoveReady(group) => {
                        ui.label(string(&group["title"]));
                        ui.label("Unfinished downloads and saved progress are kept.");
                        if ui.button("Remove from this PC").clicked() {
                            host.send(json!({"action":"remove_ready_downloads","keys":group["keys"]}));
                            close = true;
                        }
                    }
                }
            });
            edges::scroll(ui, &scroll, 1);
            scroll_names(ui.ctx(), scroll.id, title);
            let dismiss = match self.dialog {
                Dialog::Setup if self.viewer["provider"] == "Plex" => "Continue with Plex",
                Dialog::Setup => "Continue with Jellyfin",
                Dialog::Remove(_) | Dialog::RemoveReady(_) | Dialog::Plan | Dialog::Sources | Dialog::Cast => "Cancel",
                Dialog::Casting { .. } => "Cancel Cast",
                Dialog::CastCancelling(_) => return,
                Dialog::CastFailed { .. } => "Close",
                _ => "Done",
            };
            let done = ui.add_sized([width, 36.], primary(dismiss));
            if entering && !commands && !matches!(self.dialog, Dialog::Shortcuts | Dialog::Settings) {
                done.request_focus();
            }
            close |= done.clicked();
            if matches!(self.dialog, Dialog::Settings) {
                ui.vertical_centered(|ui| {
                    let version = concat!("Shelfskip ", env!("CARGO_PKG_VERSION"));
                    ui.label(RichText::new(version).size(12.).color(subtle(ui)));
                });
            }
        }));
        if close || modal.should_close() {
            if let Dialog::Casting { play, .. } = &self.dialog {
                self.dialog = Dialog::CastCancelling(string(&play["id"]).to_owned());
                host.send(json!({"action":"stop"}));
                return;
            }
            if matches!(self.dialog, Dialog::CastCancelling(_)) {
                return;
            }
            if !close
                && matches!(
                    self.dialog,
                    Dialog::Home | Dialog::Libraries | Dialog::Playback | Dialog::Accessibility
                )
                && escape
            {
                self.dialog = Dialog::Settings;
                return;
            }
            if matches!(self.dialog, Dialog::Sources) {
                host.send(json!({"action":"cancel_auth"}));
            } else if matches!(self.dialog, Dialog::Describe) {
                host.send(json!({"action":"describe","op":"close"}));
                self.describe.start(String::new());
            } else if matches!(self.dialog, Dialog::Plan) {
                host.send(json!({"action":"cancel_plan"}));
                self.plan = Value::Null;
            }
            self.dialog = Dialog::Closed;
            ui.data_mut(|d| d.remove::<&'static str>(title_id));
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
        let count = self.selected_downloads.len();
        if count > 0 {
            ui.horizontal(|ui| {
                ui.label(format!("{count} selected"));
                let (rect, _) = ui.allocate_exact_size(vec2(36., 36.), Sense::hover());
                if style::action_icon(ui, rect, "delete", "Remove selected downloads", fg(ui)) {
                    let title = format!("{count} selected download{}", if count == 1 { "" } else { "s" });
                    self.dialog = Dialog::RemoveReady(json!({"title":title,"keys":self.selected_downloads}));
                }
            });
        }
        let mut groups = std::collections::BTreeMap::<(String, Option<u64>), (String, Vec<(String, String)>)>::new();
        for copy in array(&self.downloads) {
            let item = &copy["item"];
            if copy["state"] != "Ready" || item["kind"] != "Episode" { continue; }
            let (Some(series), Some(name), Some(key), Some(generation)) = (item["series"].as_str(), item["series_title"].as_str(), copy["key"].as_str(), copy["generation"].as_str()) else { continue; };
            if series.is_empty() || name.is_empty() { continue; }
            let name = copy["provider"].as_str().map_or_else(|| name.to_owned(), |provider| format!("{name} · {provider}"));
            groups.entry((series.to_owned(), None)).or_insert_with(|| (name.clone(), Vec::new())).1.push((key.to_owned(), generation.to_owned()));
            if let Some(season) = item["season"].as_u64() {
                groups.entry((series.to_owned(), Some(season))).or_insert_with(|| (name.clone(), Vec::new())).1.push((key.to_owned(), generation.to_owned()));
            }
        }
        for ((_, season), (name, keys)) in groups {
            let count = format!("{} download{}", keys.len(), if keys.len() == 1 { "" } else { "s" });
            let label = match season {
                Some(season) => format!("{name} · Season {season} · {count}"),
                None => format!("{name} · All seasons · {count}"),
            };
            ui.push_id((&keys[0], season), |ui| ui.horizontal(|ui| {
                ui.label(&label);
                let (rect, _) = ui.allocate_exact_size(vec2(36., 36.), Sense::hover());
                if style::action_icon(ui, rect, "delete", &format!("Remove {label}"), fg(ui)) {
                    self.dialog = Dialog::RemoveReady(json!({"title":label,"keys":keys}));
                }
            }));
        }
        for copy in array(&self.downloads) {
            let state = string(&copy["state"]);
            let title = string(&copy["item"]["title"]);
            ui.horizontal_wrapped(|ui| {
                if state == "Ready" {
                    let pair = (string(&copy["key"]).to_owned(), string(&copy["generation"]).to_owned());
                    let mut checked = self.selected_downloads.contains(&pair);
                    let tip = format!("Select {title}");
                    let toggle = ui.checkbox(&mut checked, "").on_hover_text(&tip);
                    style::name(&toggle, &tip);
                    if toggle.changed() {
                        if checked { self.selected_downloads.insert(pair); } else { self.selected_downloads.remove(&pair); }
                    }
                }
                let (r, _) = ui.allocate_exact_size(vec2(108., 62.), Sense::hover());
                self.photos.paint(ui, host, &copy["item"], r, true);
                ui.vertical(|ui| {
                    ui.label(bold(title, 17.));
                    if let Some(provider) = copy["provider"].as_str() { ui.label(provider); }
                    if state == "Ready" {
                        ui.label(size(&copy["size"]));
                        if self.unsynced.contains(string(&copy["item"]["id"])) {
                            ui.label("Progress saved on this device");
                        }
                    } else {
                        let quality = match string(&copy["quality"]) {
                            "full_hd" => "1080p · ",
                            "hd" => "720p · ",
                            _ => "",
                        };
                        ui.label(format!(
                            "{quality}{state} · {} of {}",
                            size(&copy["bytes"]),
                            size(&copy["size"])
                        ));
                    }
                });
                if state == "Ready" {
                    let play = ui.add(primary("Play offline"));
                    style::name(&play, &format!("Play {title} offline"));
                    if play.clicked() {
                        host.send(json!({"action":"offline","key":copy["key"]}));
                    }
                } else if !matches!(state, "Removing" | "Unavailable") {
                    let paused = matches!(state, "Paused" | "Interrupted");
                    let label = if paused { "Resume" } else { "Pause" };
                    let pause = ui.button(label);
                    style::name(&pause, &format!("{label} download of {title}"));
                    if pause.clicked() {
                        host.send(
                            json!({"action":"pause_download","key":copy["key"],"value":!paused}),
                        );
                    }
                }
                let remove = ui.button("Remove");
                style::name(&remove, &format!("Remove download of {title}"));
                if remove.clicked() {
                    self.dialog = Dialog::Remove(copy.clone());
                }
            });
            ui.add_space(14.);
        }
    }
    pub fn guest(&self) -> bool {
        self.party["active"] == true && self.party["host"] == false
    }
    /// The guest waiting for this host to allow a pause, with the room state.
    pub fn party_asking(&self) -> Option<(&str, &Value)> {
        if self.guest() {
            return None;
        }
        let t = &self.party["timeline"];
        Some((t["asking"].as_str()?, &t["sequence"]))
    }
    pub fn together(&mut self, ui: &mut Ui, host: &mut Host) {
        ui.spacing_mut().item_spacing.y = 9.;
        let t = &self.party["timeline"];
        if t.is_null() && self.party["active"] == true {
            ui.label("Connecting to party…");
            if ui.button("Leave party").clicked() {
                host.send(json!({"action":"leave_party"}));
            }
        } else if t.is_null() {
            ui.heading("Shelfskip party");
            ui.horizontal(|ui| {
                if ui.button("Host directly").clicked() {
                    self.party_form = None;
                    host.send(json!({"action":"party","direct":true}));
                }
                for (join, label) in [(false, "Host"), (true, "Join")] {
                    let selected = self.party_form == Some(join);
                    let mode = ui.add(Button::new(label).selected(selected));
                    mode.widget_info(|| {
                        WidgetInfo::selected(
                            WidgetType::RadioButton,
                            mode.enabled(),
                            selected,
                            label,
                        )
                    });
                    if mode.clicked() {
                        self.party_form = Some(join);
                    }
                }
            });
            if let Some(join) = self.party_form {
                if join {
                    let label = "Direct invite or server code";
                    let invite = ui.add(TextEdit::singleline(&mut self.invite).hint_text(label));
                    style::name(&invite, label);
                }
                let direct = join && self.invite.trim().starts_with("shelfskip:");
                if !direct {
                    let endpoint = ui.add(
                        TextEdit::singleline(&mut self.endpoint).hint_text("Party server address"),
                    );
                    style::name(&endpoint, "Party server address");
                }
                let has_server = !self.endpoint.trim().is_empty();
                if join {
                    let ready = !self.invite.trim().is_empty() && (direct || has_server);
                    if ui.add_enabled(ready, primary("Join party")).clicked() {
                        host.send(json!({"action":"party","endpoint":self.endpoint.trim(),"invite":self.invite.trim()}));
                    }
                } else if ui.add_enabled(has_server, primary("Start party")).clicked() {
                    host.send(json!({"action":"party","endpoint":self.endpoint.trim()}));
                }
            }
        } else {
            ui.horizontal(|ui| {
                ui.heading(format!(
                    "{} of {} ready",
                    number(&t["ready"]),
                    number(&t["seats"])
                ));
                if let Some(invite) = self.party["invite"].as_str() {
                    let (rect, _) = ui.allocate_exact_size(vec2(32., 32.), Sense::hover());
                    if style::action_icon(ui, rect, "copy", "Copy invite", ui.visuals().text_color()) {
                        ui.ctx().copy_text(invite.into());
                    }
                }
            });
            // Only what works now: the host's `requested` means playing or waiting to.
            let guest = self.guest();
            let playing = t["requested"] == true;
            let chosen = !t["item"].is_null();
            let waiting = number(&t["ready"]) < number(&t["seats"]) && t["start"].is_null();
            let pending = t["request"] == "Pending";
            let asking = t["asking"].as_str().filter(|_| !guest);
            if let Some(name) = asking {
                ui.label(format!("{name} asks to pause"));
            }
            ui.horizontal_wrapped(|ui| {
                for (name, label, value, shown) in [
                    ("play", "Play", true, !guest && chosen && !playing),
                    ("pause", "Pause", true, !guest && playing),
                    ("play_anyway", "Play anyway", true, !guest && chosen && waiting),
                    ("request", "Request pause", true, guest && playing && !pending),
                    ("answer", "Allow pause", true, asking.is_some()),
                    ("answer", "Decline pause", false, asking.is_some()),
                ] {
                    if shown && ui.button(label).clicked() {
                        host.send(json!({"action":"party_action","sequence":t["sequence"],"name":name,"value":value}));
                    }
                }
                if guest && pending {
                    ui.label("Pause requested");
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
        if self.party["active"] != true
            && (self.viewer["provider"] == "Jellyfin" || self.viewer["paired"] == true)
        {
            ui.add_space(10.);
            ui.heading("Jellyfin SyncPlay");
            if self.group.is_null() {
                let group =
                    ui.add(TextEdit::singleline(&mut self.group_name).hint_text("Group name"));
                style::name(&group, "Group name");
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
                });
                for g in array(&self.groups) {
                    if ui.button(format!("Join {}", string(&g["name"]))).clicked() {
                        host.send(json!({"action":"sync","name":"join","value":g["id"]}));
                    }
                }
            } else {
                ui.label(string(&self.group["name"]));
                if ui.button("Next in queue").clicked() {
                    host.send(json!({"action":"sync","name":"next"}));
                }
                if ui.button("Leave group").clicked() {
                    host.send(json!({"action":"sync","name":"leave"}));
                    // Groups load by themselves, so read them again after leaving.
                    host.send(json!({"action":"sync","name":"list"}));
                }
            }
        }
    }
}
