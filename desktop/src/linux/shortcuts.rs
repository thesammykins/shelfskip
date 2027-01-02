use super::*;
use gtk::gdk::{Key, ModifierType};

const LINKS: [(&str, &str, &str); 6] = [
    ("resume", "Continue Watching", "clock"),
    ("watchlist", "Watchlist", "bookmark"),
    ("favorites", "Favourites", "star"),
    ("collections", "Collections", "grid"),
    ("playlists", "Playlists", "queue"),
    ("party", "Watch Together", "party"),
];

#[derive(Clone, Default, PartialEq, serde::Deserialize, serde::Serialize)]
pub(super) struct ShortcutLayout {
    order: [Vec<String>; 2],
    hidden: HashSet<String>,
}

#[derive(Default)]
pub(super) struct ShortcutWidgets {
    pub(super) customize: glib::WeakRef<gtk::Button>,
    pub(super) list: glib::WeakRef<gtk::Box>,
    pub(super) settings: glib::WeakRef<gtk::Button>,
    pub(super) watchlist: glib::WeakRef<gtk::Switch>,
    pub(super) syncing: Rc<Cell<bool>>,
    buttons: HashMap<String, (glib::WeakRef<gtk::Button>, glib::WeakRef<gtk::MenuButton>)>,
    editor: Option<Editor>,
    undo: Option<(adw::Toast, String)>,
    session: u64,
    editor_serial: u64,
}

struct Editor {
    dialog: adw::Dialog,
    groups: [gtk::Box; 2],
    checks: HashMap<String, gtk::CheckButton>,
    reset: gtk::Button,
    backup: Option<(ShortcutLayout, bool)>,
}

struct Shortcut {
    key: String,
    title: String,
    name: String,
    server: String,
    marks: Vec<&'static str>,
    glyph: &'static str,
    action: Value,
    library: Option<Value>,
}

impl Ui {
    pub(super) fn library_destinations(&self) -> Vec<(&'static str, &'static str, Value)> {
        LINKS
            .iter()
            .filter(|(key, _, _)| *key != "watchlist" || self.pref.show_watchlist)
            .map(|&(key, title, glyph)| {
                (
                    title,
                    glyph,
                    if key == "party" {
                        json!({"ui":"party"})
                    } else {
                        go(key)
                    },
                )
            })
            .collect()
    }

    fn shortcut_layout(&self) -> Option<&ShortcutLayout> {
        self.pref.library_shortcuts.get(s(&self.account["scope"]))
    }

    fn shortcut_visible(&self, key: &str) -> bool {
        if key == "watchlist" {
            self.pref.show_watchlist
        } else {
            !self
                .shortcut_layout()
                .is_some_and(|layout| layout.hidden.contains(key))
        }
    }

    pub(super) fn shortcut_pins(&self) -> Vec<&Value> {
        let mut pins: Vec<_> = list(&self.home["navigation_libraries"])
            .iter()
            .filter(|item| self.shortcut_visible(&format!("library:{}", s(&item["id"]))))
            .collect();
        if let Some(layout) = self.shortcut_layout() {
            pins.sort_by_key(|item| {
                layout.order[0]
                    .iter()
                    .position(|k| *k == format!("library:{}", s(&item["id"])))
                    .unwrap_or(usize::MAX)
            });
        }
        pins
    }

    fn library_metadata<'a>(&'a self, row: &'a Value) -> &'a Value {
        if row["sidebar_providers"].is_array() {
            return row;
        }
        ["libraries", "navigation_libraries"]
            .into_iter()
            .flat_map(|key| list(&self.home[key]))
            .find(|item| item["id"] == row["id"] && item["sidebar_providers"].is_array())
            .unwrap_or(row)
    }

    pub(super) fn library_shortcut_name(&self, row: &Value) -> String {
        let metadata = self.library_metadata(row);
        std::iter::once(s(&row["title"]))
            .chain(list(&metadata["sidebar_providers"]).iter().map(s))
            .chain(std::iter::once(s(&metadata["sidebar_server"])))
            .filter(|part| !part.is_empty())
            .collect::<Vec<_>>()
            .join(" · ")
    }

    fn shortcut_rows(&self, editor: bool, defaults: bool) -> [Vec<Shortcut>; 2] {
        let index = self.route["kind"] == "libraries" && !self.data.is_null();
        let mut sources: Vec<_> = if index {
            list(&self.data["items"])
        } else {
            list(&self.home["libraries"])
        }
        .iter()
        .collect();
        if editor {
            for item in list(&self.home["libraries"])
                .iter()
                .chain(list(&self.home["navigation_libraries"]))
            {
                if !sources.iter().any(|existing| existing["id"] == item["id"]) {
                    sources.push(item);
                }
            }
        }
        let libraries = sources
            .iter()
            .filter(|item| item["id"].is_string())
            .map(|&item| {
                let metadata = self.library_metadata(item);
                let title = s(&item["title"]);
                let repeated = sources
                    .iter()
                    .any(|other| other["id"] != item["id"] && other["title"] == title);
                Shortcut {
                    key: format!("library:{}", s(&item["id"])),
                    title: title.into(),
                    name: self.library_shortcut_name(item),
                    server: if repeated {
                        s(&metadata["sidebar_server"]).into()
                    } else {
                        String::new()
                    },
                    marks: list(&metadata["sidebar_providers"])
                        .iter()
                        .filter_map(|p| match s(p) {
                            "Plex" => Some("plex"),
                            "Jellyfin" => Some("jellyfin"),
                            _ => None,
                        })
                        .collect(),
                    glyph: "library",
                    action: open(item),
                    library: Some(item["id"].clone()),
                }
            })
            .collect();
        let builtins = LINKS
            .into_iter()
            .map(|(key, title, glyph)| Shortcut {
                key: key.into(),
                title: title.into(),
                name: title.into(),
                server: String::new(),
                marks: vec![],
                glyph,
                action: if key == "party" {
                    json!({"ui":"party"})
                } else {
                    go(key)
                },
                library: None,
            })
            .collect();
        let mut groups: [Vec<Shortcut>; 2] = [libraries, builtins];
        for (i, group) in groups.iter_mut().enumerate() {
            if !defaults && let Some(layout) = self.shortcut_layout() {
                group.sort_by_key(|item| {
                    layout.order[i]
                        .iter()
                        .position(|k| k == &item.key)
                        .unwrap_or(usize::MAX)
                });
            }
            if !editor {
                group.retain(|item| self.shortcut_visible(&item.key));
            }
        }
        groups
    }

    pub(super) fn shortcut_customize_button(&self, origin: &str) -> gtk::Button {
        self.bus.btn("Customize shortcuts…", "edit", "flat", json!({
            "ui":"library_shortcuts", "session":self.shortcuts.session, "op":"customize", "origin":origin
        }))
    }

    pub(super) fn refresh_library_shortcuts(&mut self, focus: Option<(&str, bool)>) {
        let Some(list) = self
            .shortcuts
            .list
            .upgrade()
            .filter(|list| list.root().is_some() && self.route["kind"] == "libraries")
        else {
            return;
        };
        clear(&list);
        self.shortcuts.buttons.clear();
        let [libraries, builtins] = self.shortcut_rows(false, false);
        if libraries.is_empty() {
            if self.data.is_null() {
                list.append(&text("Loading libraries…", "caption"));
            } else if !super::list(&self.data["items"]).is_empty() {
                list.append(&self.shortcut_customize_button("library"));
            } else {
                list.append(&text("No libraries available", "caption"));
            }
        }
        for (i, group) in [&libraries, &builtins].into_iter().enumerate() {
            if !libraries.is_empty() && !builtins.is_empty() && i == 1 {
                list.append(&gtk::Separator::new(gtk::Orientation::Horizontal));
            }
            for (index, item) in group.iter().enumerate() {
                self.add_shortcut_row(&list, item, index, group);
            }
        }
        if let Some((key, handle)) = focus {
            self.focus_library_shortcut(key, handle);
        }
    }

    fn focus_library_shortcut(&self, key: &str, handle: bool) {
        if self.route["kind"] != "libraries" {
            return;
        }
        if let Some((owner, grip)) = self.shortcuts.buttons.get(key) {
            if handle {
                if let Some(button) = grip.upgrade() {
                    button.grab_focus();
                }
            } else if let Some(button) = owner.upgrade() {
                button.grab_focus();
            }
        } else if let Some(button) = self.shortcuts.customize.upgrade() {
            button.grab_focus();
        }
    }

    fn add_shortcut_row(
        &mut self,
        list: &gtk::Box,
        item: &Shortcut,
        index: usize,
        group: &[Shortcut],
    ) {
        use gtk::accessible::Property::{HasPopup, KeyShortcuts, Label};
        let line = row(1);
        line.add_css_class("shortcut-row");
        let owner = self
            .bus
            .btn("", "", "flat shortcut-link", item.action.clone());
        owner.set_hexpand(true);
        owner.set_tooltip_text(Some(&item.name));
        owner.update_property(&[
            Label(&item.name),
            HasPopup(true),
            KeyShortcuts("Shift+F10 Alt+ArrowUp Alt+ArrowDown"),
        ]);
        let contents = row(9);
        contents.append(&icon(item.glyph, 18, false));
        let label = col(1);
        label.append(&text(&item.title, ""));
        if !item.server.is_empty() {
            label.append(&text(&item.server, "eyebrow"));
        }
        contents.append(&label);
        owner.set_child(Some(&contents));
        line.append(&owner);

        let grip = gtk::MenuButton::builder()
            .css_classes(["flat", "shortcut-grip"])
            .build();
        let grip_label = format!("Move or customize {}", item.name);
        grip.set_tooltip_text(Some(&grip_label));
        grip.update_property(&[
            Label(&grip_label),
            KeyShortcuts("Alt+ArrowUp Alt+ArrowDown"),
        ]);
        grip.set_cursor_from_name(Some("grab"));
        let marks = row(1);
        marks.set_halign(Align::Center);
        marks.add_css_class("shortcut-marks");
        for &mark in &item.marks {
            marks.append(&icon(mark, 16, false));
        }
        marks.set_size_request(36, 22);
        let visual = gtk::Overlay::new();
        visual.set_child(Some(&marks));
        let handle = icon("handle", 18, false);
        handle.set_halign(Align::Center);
        handle.add_css_class("shortcut-handle");
        visual.add_overlay(&handle);
        grip.set_child(Some(&visual));
        line.append(&grip);
        list.append(&line);
        self.shortcuts
            .buttons
            .insert(item.key.clone(), (owner.downgrade(), grip.downgrade()));

        let request =
            json!({"ui":"library_shortcuts", "session":self.shortcuts.session, "key":item.key});
        let pop = gtk::Popover::builder()
            .css_classes(["shortcut-menu"])
            .accessible_role(gtk::AccessibleRole::Menu)
            .build();
        pop.update_property(&[Label(&item.name)]);
        let menu = col(2);
        let mut entries = vec![];
        let opened_from_row = Rc::new(Cell::new(false));
        let mut add = |label: &str, glyph, op, available| {
            let button = gtk::Button::builder()
                .accessible_role(gtk::AccessibleRole::MenuItem)
                .build();
            let contents = row(7);
            contents.append(&icon(glyph, 18, false));
            contents.append(&text(label, ""));
            button.set_child(Some(&contents));
            button.add_css_class("flat");
            button.set_sensitive(available);
            let mut action = request.clone();
            action["op"] = json!(op);
            let (bus, pop, from_row) = (self.bus.clone(), pop.downgrade(), opened_from_row.clone());
            button.connect_clicked(move |_| {
                let mut action = action.clone();
                action["handle"] = json!(!from_row.get());
                if let Some(pop) = pop.upgrade() {
                    pop.popdown();
                }
                bus.send(action);
            });
            menu.append(&button);
            if available {
                entries.push(button);
            }
        };
        if item.library.is_some() {
            add("Library settings…", "settings", "settings", true);
        }
        add("Hide shortcut", "hide-password", "hide", true);
        add("Move up", "up", "up", index > 0);
        add("Move down", "down", "down", index + 1 < group.len());
        add("Customize shortcuts…", "edit", "customize", true);
        pop.set_child(Some(&menu));
        let first = entries[0].downgrade();
        pop.connect_map(move |_| {
            if let Some(first) = first.upgrade() {
                first.grab_focus();
            }
        });
        let keys = gtk::EventControllerKey::new();
        keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        let weak_pop = pop.downgrade();
        keys.connect_key_pressed(move |_, key, _, mods| {
            let i = entries
                .iter()
                .position(gtk::prelude::WidgetExt::has_focus)
                .unwrap_or_default();
            let next = match key {
                Key::Up => (i + entries.len() - 1) % entries.len(),
                Key::Down => (i + 1) % entries.len(),
                Key::Tab | Key::ISO_Left_Tab => {
                    if key == Key::ISO_Left_Tab || mods.contains(ModifierType::SHIFT_MASK) {
                        (i + entries.len() - 1) % entries.len()
                    } else {
                        (i + 1) % entries.len()
                    }
                }
                Key::Home => 0,
                Key::End => entries.len() - 1,
                Key::Escape => {
                    if let Some(pop) = weak_pop.upgrade() {
                        pop.popdown();
                    }
                    return Propagation::Stop;
                }
                _ => return Propagation::Proceed,
            };
            entries[next].grab_focus();
            Propagation::Stop
        });
        pop.add_controller(keys);
        grip.set_popover(Some(&pop));
        let (from_row, weak_owner) = (opened_from_row.clone(), owner.downgrade());
        pop.connect_closed(move |_| {
            if from_row.replace(false)
                && let Some(owner) = weak_owner.upgrade()
            {
                owner.grab_focus();
            }
        });
        let right = gtk::GestureClick::builder()
            .button(gdk::BUTTON_SECONDARY)
            .build();
        right.set_propagation_phase(gtk::PropagationPhase::Capture);
        let (from_row, weak_grip) = (opened_from_row.clone(), grip.downgrade());
        right.connect_pressed(move |click, _, _, _| {
            if let Some(grip) = weak_grip.upgrade() {
                click.set_state(gtk::EventSequenceState::Claimed);
                from_row.set(true);
                grip.popup();
            }
        });
        line.add_controller(right);

        let keys = gtk::EventControllerKey::new();
        keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        let (bus, weak_grip, weak_owner) = (self.bus.clone(), grip.downgrade(), owner.downgrade());
        let keyboard = request.clone();
        keys.connect_key_pressed(move |_, key, _, mods| {
            let Some(grip) = weak_grip.upgrade() else {
                return Propagation::Proceed;
            };
            if grip.is_active() {
                return Propagation::Proceed;
            }
            let handle = !weak_owner.upgrade().is_some_and(|owner| owner.is_focus());
            if key == Key::Menu || key == Key::F10 && mods.contains(ModifierType::SHIFT_MASK) {
                opened_from_row.set(!handle);
                grip.popup();
            } else if mods.contains(ModifierType::ALT_MASK) && matches!(key, Key::Up | Key::Down) {
                let mut action = keyboard.clone();
                action["op"] = json!(if key == Key::Up { "up" } else { "down" });
                action["handle"] = json!(handle);
                bus.send(action);
            } else {
                return Propagation::Proceed;
            }
            Propagation::Stop
        });
        line.add_controller(keys);

        if group.len() > 1 {
            let source = gtk::DragSource::builder()
                .actions(gdk::DragAction::MOVE)
                .build();
            let data = glib::BoxedAnyObject::new((
                self.shortcuts.session,
                item.key.clone(),
                item.library.is_some(),
            ));
            source.set_content(Some(&gdk::ContentProvider::for_value(&data.to_value())));
            grip.add_controller(source);
            let target =
                gtk::DropTarget::new(glib::BoxedAnyObject::static_type(), gdk::DragAction::MOVE);
            target.set_preload(true);
            let (session, library, key) = (
                self.shortcuts.session,
                item.library.is_some(),
                item.key.clone(),
            );
            target.connect_motion(move |target, _, _| {
                if target
                    .value()
                    .and_then(|value| value.get::<glib::BoxedAnyObject>().ok())
                    .is_some_and(|data| {
                        let src = data.borrow::<(u64, String, bool)>();
                        src.0 == session && src.1 != key && src.2 == library
                    })
                {
                    gdk::DragAction::MOVE
                } else {
                    gdk::DragAction::empty()
                }
            });
            let (bus, library) = (self.bus.clone(), item.library.is_some());
            target.connect_drop(move |_, value, _, _| {
                let Ok(data) = value.get::<glib::BoxedAnyObject>() else {
                    return false;
                };
                let src = data.borrow::<(u64, String, bool)>();
                if src.0 != session || request["key"] == src.1 || src.2 != library {
                    return false;
                }
                let mut action = request.clone();
                action["op"] = json!("drop");
                action["target"] = action["key"].take();
                action["key"] = json!(src.1);
                action["handle"] = json!(true);
                bus.send(action);
                true
            });
            line.add_controller(target);
        }
    }

    pub(super) fn close_shortcut_editor(&mut self) {
        if let Some(editor) = self.shortcuts.editor.take() {
            editor.dialog.force_close();
        }
    }

    pub(super) fn clear_shortcut_context(&mut self) {
        self.shortcuts.session += 1;
        self.close_shortcut_editor();
        if let Some((toast, _)) = self.shortcuts.undo.take() {
            toast.dismiss();
        }
    }

    fn shortcut_editor(&mut self, origin: &str, key: &str, handle: bool) {
        self.close_shortcut_editor();
        self.shortcuts.editor_serial += 1;
        let closed = json!({"ui":"library_shortcuts","session":self.shortcuts.session,"op":"editor_closed",
            "origin":origin,"key":key,"handle":handle,"serial":self.shortcuts.editor_serial});
        let dialog = adw::Dialog::builder()
            .title("Customize shortcuts")
            .content_width(420)
            .content_height(460)
            .build();
        let toolbar = adw::ToolbarView::new();
        let header = adw::HeaderBar::new();
        let done = button("Done", "", "", {
            let dialog = dialog.downgrade();
            move || {
                if let Some(dialog) = dialog.upgrade() {
                    dialog.close();
                }
            }
        });
        header.pack_end(&done);
        toolbar.add_top_bar(&header);
        let groups = [col(2), col(2)];
        let checks = col(8);
        pad(&checks, 16, 12);
        checks.append(&groups[1]);
        checks.append(&text("Libraries", "caption"));
        checks.append(&groups[0]);
        let scroll = gtk::ScrolledWindow::builder()
            .child(&checks)
            .hscrollbar_policy(gtk::PolicyType::Never)
            .vexpand(true)
            .build();
        toolbar.set_content(Some(&scroll));
        let reset = self.bus.btn(
            "Reset to Defaults",
            "",
            "flat",
            json!({"ui":"library_shortcuts","session":self.shortcuts.session,"op":"reset"}),
        );
        pad(&reset, 12, 8);
        reset.set_halign(Align::Start);
        toolbar.add_bottom_bar(&reset);
        let mut boxes = HashMap::new();
        for (i, group) in self
            .shortcut_rows(true, false)
            .into_iter()
            .enumerate()
            .rev()
        {
            for item in group {
                let check = gtk::CheckButton::new();
                let label = row(4);
                let title = if item.server.is_empty() {
                    item.title
                } else {
                    format!("{} · {}", item.title, item.server)
                };
                let title = text(&title, "");
                title.set_hexpand(true);
                label.append(&title);
                for mark in item.marks {
                    label.append(&icon(mark, 16, false));
                }
                check.set_child(Some(&label));
                check.update_property(&[gtk::accessible::Property::Label(&item.name)]);
                check.set_tooltip_text(Some(&item.name));
                check.set_active(self.shortcut_visible(&item.key));
                let request = json!({"ui":"library_shortcuts","session":self.shortcuts.session,"op":"set","key":item.key});
                let (bus, syncing) = (self.bus.clone(), self.shortcuts.syncing.clone());
                check.connect_toggled(move |check| {
                    if !syncing.get() {
                        let mut request = request.clone();
                        request["visible"] = json!(check.is_active());
                        bus.send(request);
                    }
                });
                groups[i].append(&check);
                boxes.insert(item.key, check);
            }
        }
        dialog.set_child(Some(&toolbar));
        let bus = self.bus.clone();
        dialog.connect_closed(move |_| bus.send(closed.clone()));
        let first = groups[1].first_child().or_else(|| groups[0].first_child());
        self.shortcuts.editor = Some(Editor {
            dialog: dialog.clone(),
            groups,
            checks: boxes,
            reset,
            backup: None,
        });
        self.sync_shortcut_controls();
        dialog.present(Some(&self.win));
        if let Some(first) = first {
            dialog.set_focus(Some(&first));
        }
    }

    pub(super) fn sync_shortcut_controls(&self) {
        self.shortcuts.syncing.set(true);
        if let Some(toggle) = self.shortcuts.watchlist.upgrade() {
            toggle.set_active(self.pref.show_watchlist);
        }
        if let Some(editor) = &self.shortcuts.editor {
            let groups = self.shortcut_rows(true, false);
            for (i, group) in groups.iter().enumerate() {
                let mut prev = None;
                for item in group {
                    if let Some(check) = editor.checks.get(&item.key) {
                        check.set_active(self.shortcut_visible(&item.key));
                        editor.groups[i].reorder_child_after(check, prev);
                        prev = Some(check);
                    }
                }
            }
            let undo = editor.backup.is_some();
            editor.reset.set_label(if undo {
                "Undo Reset"
            } else {
                "Reset to Defaults"
            });
            editor.reset.set_sensitive(
                undo || self.pref.show_watchlist
                    || self
                        .shortcut_layout()
                        .is_some_and(|layout| *layout != ShortcutLayout::default()),
            );
        }
        self.shortcuts.syncing.set(false);
    }

    pub(super) fn shortcut_request(&mut self, m: &Value) {
        let scope = s(&self.account["scope"]).to_owned();
        if scope.is_empty() || m["session"] != self.shortcuts.session {
            return;
        }
        let (op, key) = (s(&m["op"]), s(&m["key"]));
        if op == "customize" {
            self.shortcut_editor(s(&m["origin"]), key, m["handle"] == true);
            return;
        }
        if op == "editor_closed" {
            if m["serial"] == self.shortcuts.editor_serial && self.shortcuts.editor.take().is_some()
            {
                if m["origin"] == "settings" {
                    if let Some(button) = self.shortcuts.settings.upgrade() {
                        button.grab_focus();
                    }
                } else {
                    self.focus_library_shortcut(key, m["handle"] == true);
                }
            }
            return;
        }
        let groups = self.shortcut_rows(matches!(op, "set" | "undo"), false);
        let mut focus = None;
        let mut notice = None;
        let mut layout = self.shortcut_layout().cloned().unwrap_or_default();
        let old_watchlist = self.pref.show_watchlist;
        if op == "reset" {
            let Some(editor) = self
                .shortcuts
                .editor
                .as_mut()
                .filter(|e| e.dialog.parent().is_some())
            else {
                return;
            };
            if let Some((before, watchlist)) = editor.backup.take() {
                layout = before;
                self.pref.show_watchlist = watchlist;
            } else {
                editor.backup = Some((layout, old_watchlist));
                layout = ShortcutLayout::default();
                self.pref.show_watchlist = false;
            }
        } else {
            let location = groups
                .iter()
                .enumerate()
                .find_map(|(g, rows)| rows.iter().position(|item| item.key == key).map(|i| (g, i)));
            let Some((g, i)) = location else { return };
            let group = &groups[g];
            match op {
                "settings" => {
                    if let Some(id) = &group[i].library {
                        self.settings(true, Some(id));
                    }
                    return;
                }
                "hide" | "set" | "undo" => {
                    if op == "set"
                        && !self
                            .shortcuts
                            .editor
                            .as_ref()
                            .is_some_and(|e| e.dialog.parent().is_some())
                    {
                        return;
                    }
                    if op == "undo"
                        && !self
                            .shortcuts
                            .undo
                            .as_ref()
                            .is_some_and(|(_, saved)| saved == key)
                    {
                        return;
                    }
                    let shown = op == "undo" || m["visible"] == true;
                    if key == "watchlist" {
                        self.pref.show_watchlist = shown;
                    } else if shown {
                        layout.hidden.remove(key);
                    } else {
                        layout.hidden.insert(key.into());
                    }
                    if let Some(editor) = self.shortcuts.editor.as_mut() {
                        editor.backup = None;
                    }
                    if op == "hide" {
                        focus = Some((
                            group
                                .get(i + 1)
                                .or_else(|| i.checked_sub(1).and_then(|i| group.get(i)))
                                .map_or("", |row| row.key.as_str()),
                            false,
                        ));
                        notice = Some(format!("{} · Shortcut hidden", group[i].title));
                    } else if op == "undo" {
                        focus = Some((key, false));
                    }
                }
                "up" | "down" | "drop" => {
                    let next = match op {
                        "up" => i.checked_sub(1),
                        "down" => (i + 1 < group.len()).then_some(i + 1),
                        _ => group.iter().position(|item| item.key == m["target"]),
                    };
                    let Some(next) = next.filter(|&next| next != i) else {
                        return;
                    };
                    let mut reordered: Vec<_> = group.iter().map(|item| item.key.clone()).collect();
                    let moved = reordered.remove(i);
                    reordered.insert(next, moved);
                    // Fill only the visible slots, preserving hidden and currently unavailable shortcuts.
                    let all = self.shortcut_rows(true, false);
                    let natural = self.shortcut_rows(true, true);
                    let mut order = layout.order[g].clone();
                    let mut seen = HashSet::new();
                    order.retain(|key| seen.insert(key.clone()));
                    for item in &all[g] {
                        if !order.contains(&item.key) {
                            order.push(item.key.clone());
                        }
                    }
                    let mut reordered = reordered.into_iter();
                    for slot in &mut order {
                        if group.iter().any(|item| item.key == *slot) {
                            *slot = reordered.next().unwrap();
                        }
                    }
                    if order
                        .iter()
                        .map(String::as_str)
                        .eq(natural[g].iter().map(|item| item.key.as_str()))
                    {
                        order.clear();
                    }
                    layout.order[g] = order;
                    focus = Some((key, m["handle"] == true));
                    let announcement = format!(
                        "{}, position {} of {}",
                        group[i].name,
                        next + 1,
                        group.len()
                    );
                    self.content
                        .announce(&announcement, gtk::AccessibleAnnouncementPriority::Low);
                }
                _ => return,
            }
        }
        let old_pins: Vec<_> = self
            .shortcut_pins()
            .iter()
            .map(|item| item["id"].clone())
            .collect();
        if layout == ShortcutLayout::default() {
            self.pref.library_shortcuts.remove(&scope);
        } else {
            self.pref.library_shortcuts.insert(scope, layout);
        }
        if old_watchlist != self.pref.show_watchlist
            || !self
                .shortcut_pins()
                .iter()
                .map(|item| &item["id"])
                .eq(&old_pins)
        {
            self.header();
        }
        self.refresh_library_shortcuts(focus);
        self.sync_shortcut_controls();
        self.save_preferences();
        if matches!(op, "hide" | "undo" | "set" | "reset")
            && let Some((toast, _)) = self.shortcuts.undo.take()
        {
            toast.dismiss();
        }
        if let Some(notice) = notice {
            let toast = adw::Toast::new(&notice);
            toast.set_use_markup(false);
            toast.set_button_label(Some("Undo"));
            let action = json!({"ui":"library_shortcuts","session":self.shortcuts.session,"op":"undo","key":key});
            let bus = self.bus.clone();
            toast.connect_button_clicked(move |_| bus.send(action.clone()));
            self.toast.add_toast(toast.clone());
            self.shortcuts.undo = Some((toast, key.into()));
        }
    }
}
