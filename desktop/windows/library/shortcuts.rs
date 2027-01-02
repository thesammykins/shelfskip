//! The shortcut list, where a row waits for new keys.
use super::*;

#[derive(Default)]
pub(super) struct Editor {
    filter: String,
    /// The action waiting for a key.
    waiting: Option<String>,
    /// The request the host refused because another action has the key.
    clash: Value,
    refused: String,
    /// Focus and reveal a row opened directly for capture.
    reveal: bool,
    focus_filter: bool,
    focus_row: Option<String>,
    focus_clash: bool,
    saving: bool,
    speech: Option<String>,
}

impl Library {
    /// While Commands has focus, only the configured shortcut-list action
    /// may take input away from the search field.
    pub fn take_commands_shortcut(ctx: &Context, host: &Host, player: bool) -> bool {
        ctx.input_mut(|input| {
            let Some(press) = keys::presses(&input.events).into_iter().find(|press| {
                !press.repeat
                    && host
                        .shortcuts()
                        .find(player, &press.chord)
                        .is_some_and(|action| action.id == "shortcuts")
            }) else {
                return false;
            };
            input.events.remove(press.index);
            // egui puts a key's text immediately after its press, including
            // for Alt bindings. Do not send that text to the new filter.
            if matches!(input.events.get(press.index), Some(Event::Text(_))) {
                input.events.remove(press.index);
            }
            true
        })
    }

    /// Open the list, with `id` already waiting for a key.
    pub fn edit_shortcuts(&mut self, id: Option<&str>) {
        self.editor = Editor {
            waiting: id.map(str::to_owned),
            reveal: id.is_some(),
            focus_filter: id.is_none(),
            ..Editor::default()
        };
    }

    /// Takes the keys a waiting row is listening for, before anything else
    /// can act on them. Call it at the start of a frame.
    pub fn capture_keys(&mut self, ctx: &Context, host: &mut Host) {
        let Some(id) = self.editor.waiting.clone() else {
            return;
        };
        let events = ctx.input(|i| i.events.clone());
        // These arrive as clipboard commands, and Ctrl+V with nothing to
        // paste doesn't arrive at all.
        let control = native::key_down(0x11);
        if events
            .iter()
            .any(|e| matches!(e, Event::Copy | Event::Cut | Event::Paste(_)))
            || control && native::key_down(b'V')
        {
            let message = "Ctrl+C, Ctrl+X and Ctrl+V stay with copy, cut and paste";
            if self.editor.refused != message {
                self.editor.refused = message.into();
                announce(ctx, message);
            }
            ctx.input_mut(|i| {
                i.events
                    .retain(|e| !matches!(e, Event::Copy | Event::Cut | Event::Paste(_)))
            });
            return;
        }
        for press in keys::presses(&events) {
            if press.repeat {
                continue;
            }
            match press.key {
                Key::Tab => {
                    self.editor.waiting = None;
                    self.editor.refused.clear();
                    announce(ctx, "Shortcut editing cancelled");
                    return;
                }
                Key::Escape => {
                    self.editor.waiting = None;
                    self.editor.refused.clear();
                    self.editor.focus_row = Some(id.clone());
                    announce(ctx, "Shortcut editing cancelled");
                }
                _ => {
                    self.editor.refused.clear();
                    self.editor.saving = true;
                    host.send(json!({"action":"set_shortcut","id":id,"key":press.chord}));
                }
            }
            break;
        }
        ctx.input_mut(|i| {
            i.events
                .retain(|e| !matches!(e, Event::Key { pressed: true, .. } | Event::Text(_)))
        });
    }

    pub fn close_shortcuts(&mut self) {
        self.editor = Editor::default();
    }

    pub fn shortcuts_event(&mut self, event: &Value) {
        let saving = std::mem::take(&mut self.editor.saving);
        match string(&event["event"]) {
            "shortcuts" => {
                self.editor.waiting = None;
                self.editor.clash = Value::Null;
                self.editor.refused.clear();
                if saving {
                    self.editor.speech = Some("Shortcuts saved".into());
                }
            }
            "shortcut_clash" => {
                self.editor.waiting = None;
                self.editor.clash = event.clone();
                self.editor.focus_clash = true;
            }
            _ => {
                self.editor.refused = string(&event["message"]).into();
                self.editor.speech = Some(self.editor.refused.clone());
            }
        }
    }

    /// Rows for where someone is now come first.
    pub fn shortcut_list(&mut self, ui: &mut Ui, host: &mut Host, player: bool) {
        if let Some(message) = self.editor.speech.take() {
            announce(ui.ctx(), message);
        }
        let list = host.shortcuts().event();
        let filter = ui.add(
            TextEdit::singleline(&mut self.editor.filter)
                .hint_text("Find a shortcut")
                .desired_width(f32::INFINITY),
        );
        style::name(&filter, "Find a shortcut");
        if ui.is_enabled()
            && std::mem::take(&mut self.editor.focus_filter)
            && (self.shortcuts_from_settings.is_some() || style::reading(ui.ctx()))
        {
            filter.request_focus();
        }
        if (filter.gained_focus() || filter.changed()) && self.editor.waiting.take().is_some() {
            self.editor.refused.clear();
            announce(ui.ctx(), "Shortcut editing cancelled");
        }
        // A refusal for a reset has no waiting row to sit under.
        if self.editor.waiting.is_none() && !self.editor.refused.is_empty() {
            ui.label(&self.editor.refused);
        }
        let query = self.editor.filter.trim().to_lowercase();
        let places = if player {
            ["player", "everywhere", "browsing"]
        } else {
            ["browsing", "everywhere", "player"]
        };
        if array(&list["actions"]).iter().any(|a| a["changed"] == true) {
            let reset = ui.button("Reset all");
            style::name(&reset, "Reset all shortcuts");
            if reset.clicked() {
                self.editor.saving = true;
                self.editor.focus_filter = true;
                host.send(json!({"action":"reset_shortcut"}));
            }
        }
        for place in places {
            let rows: Vec<_> = array(&list["actions"])
                .iter()
                .filter(|a| a["place"] == place)
                .filter(|a| {
                    format!("{} {}", string(&a["name"]), string(&a["words"]))
                        .to_lowercase()
                        .contains(&query)
                })
                .collect();
            if rows.is_empty() {
                continue;
            }
            ui.label(
                RichText::new(match place {
                    "player" => "Player",
                    "browsing" => "Browsing",
                    _ => "Everywhere",
                })
                .color(subtle(ui)),
            );
            for action in rows {
                ui.push_id(string(&action["id"]), |ui| {
                    self.shortcut_row(ui, host, &list, action)
                });
            }
        }
    }

    fn shortcut_row(&mut self, ui: &mut Ui, host: &mut Host, list: &Value, action: &Value) {
        let id = string(&action["id"]);
        let name = string(&action["name"]);
        let waiting = self.editor.waiting.as_deref() == Some(id);
        let hold = action["kind"] == "hold";
        let labels: Vec<_> = array(&action["keys"])
            .iter()
            .map(|k| string(&k["label"]))
            .collect();
        let prompt = if hold {
            "Press a key to hold"
        } else {
            "Press new keys"
        };
        let shown = if waiting {
            prompt.to_owned()
        } else if labels.is_empty() {
            "Not set".to_owned()
        } else {
            format!("{}{}", if hold { "Hold " } else { "" }, labels.join(", "))
        };
        ui.horizontal(|ui| {
            let changed = action["changed"] == true;
            let width = ui.available_width() - if changed { 70. } else { 0. };
            let row = ui.add(
                Button::new(name)
                    .shortcut_text(bold(shown.clone(), 14.))
                    .selected(waiting)
                    .min_size(vec2(width, 32.)),
            );
            row.widget_info(|| {
                WidgetInfo::selected(
                    WidgetType::Button,
                    row.enabled(),
                    waiting,
                    format!("{name}, {shown}"),
                )
            });
            let reveal = waiting && std::mem::take(&mut self.editor.reveal);
            let restore = self.editor.focus_row.as_deref() == Some(id);
            if reveal || restore {
                self.editor.focus_row = None;
                if restore || style::reading(ui.ctx()) {
                    row.request_focus();
                }
                row.scroll_to_me(Some(Align::Center));
                if waiting {
                    announce_capture(ui.ctx(), name, prompt);
                }
            } else if row.gained_focus() {
                row.scroll_to_me(None);
            }
            if row.clicked() {
                self.editor.waiting = (!waiting).then(|| id.to_owned());
                self.editor.clash = Value::Null;
                self.editor.refused.clear();
                row.request_focus();
                if waiting {
                    announce(ui.ctx(), "Shortcut editing cancelled");
                } else {
                    announce_capture(ui.ctx(), name, prompt);
                }
            }
            if self.editor.waiting.as_deref() == Some(id) {
                ui.memory_mut(|mem| {
                    mem.set_focus_lock_filter(
                        row.id,
                        EventFilter {
                            horizontal_arrows: true,
                            vertical_arrows: true,
                            escape: true,
                            ..Default::default()
                        },
                    )
                });
            }
            if changed {
                let reset = ui.button("Reset");
                style::name(&reset, &format!("Reset shortcut for {name}"));
                if reset.clicked() {
                    self.editor.waiting = None;
                    self.editor.saving = true;
                    row.request_focus();
                    host.send(json!({"action":"reset_shortcut","id":id}));
                }
            }
        });
        if waiting && !self.editor.refused.is_empty() {
            ui.label(&self.editor.refused);
        }
        if self.editor.clash["request"]["id"] == action["id"] {
            let taken = taken_key(list, &self.editor.clash);
            let others = array(&self.editor.clash["with"])
                .iter()
                .map(|a| string(&a["name"]))
                .collect::<Vec<_>>()
                .join(" and ");
            let message = match &taken {
                Some(key) => format!("{key} is already {others}. Move it here?"),
                None => format!("Already used by {others}. Move it here?"),
            };
            ui.horizontal_wrapped(|ui| {
                ui.label(&message);
                let move_it = ui.button("Move it");
                style::name(&move_it, &format!("Move shortcut to {name}"));
                if std::mem::take(&mut self.editor.focus_clash) {
                    announce(ui.ctx(), message.as_str());
                    if style::reading(ui.ctx()) {
                        move_it.request_focus();
                        move_it.scroll_to_me(None);
                    }
                }
                if move_it.clicked() {
                    let mut request = self.editor.clash["request"].clone();
                    request["move"] = true.into();
                    self.editor.saving = true;
                    self.editor.focus_row = Some(id.to_owned());
                    host.send(request);
                }
                let cancel = ui.button("Cancel");
                style::name(&cancel, &format!("Cancel shortcut change for {name}"));
                if cancel.clicked() {
                    self.editor.clash = Value::Null;
                    self.editor.focus_row = Some(id.to_owned());
                    announce(ui.ctx(), "Shortcut editing cancelled");
                }
            });
        }
    }
}

fn announce_capture(ctx: &Context, name: &str, prompt: &str) {
    announce(
        ctx,
        format!("{name}. {prompt}. Press Escape to cancel or Tab to leave."),
    );
}

/// The key a refused change wanted, as people read it. A reset names no key,
/// so it can only be told when the other action has just one.
fn taken_key(list: &Value, clash: &Value) -> Option<String> {
    let other = array(&list["actions"])
        .iter()
        .find(|a| a["id"] == clash["with"][0]["id"])?;
    let keys = array(&other["keys"]);
    let wanted = &clash["request"]["key"];
    let key = match wanted.as_str() {
        // A symbol already implies Shift, so the list leaves it out.
        // The request carries the key as typed, so a letter may be small.
        Some(wanted) => keys.iter().find(|k| {
            let key = string(&k["key"]);
            key.eq_ignore_ascii_case(wanted)
                || key.eq_ignore_ascii_case(&wanted.replace("Shift+", ""))
        })?,
        None if keys.len() == 1 => &keys[0],
        None => return None,
    };
    key["label"].as_str().map(str::to_owned)
}
