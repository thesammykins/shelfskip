use super::*;

#[derive(Default)]
pub(super) struct Describe {
    pub(super) allowed: bool,
    clue: String,
    event: Value,
    selected: Option<usize>,
    saved: Value,
    focus: bool,
}

impl Describe {
    pub(super) fn start(&mut self, clue: String) {
        *self = Self {
            allowed: self.allowed,
            clue,
            focus: true,
            ..Default::default()
        };
    }
}

impl Library {
    pub(super) fn describe_event(&mut self, e: Value) {
        match string(&e["event"]) {
            "describe_allowed" => {
                self.describe.allowed = e["allowed"] == true;
                if !self.describe.allowed && matches!(self.dialog, Dialog::Describe) {
                    self.describe.start(String::new());
                    self.dialog = Dialog::Closed;
                }
            }
            "describe" if matches!(self.dialog, Dialog::Describe) => {
                self.describe.focus = e["state"] == "ready" || e["state"] == "consent";
                self.describe.event = e;
            }
            "describe_saved" if matches!(self.dialog, Dialog::Describe) => self.describe.saved = e,
            _ => {}
        }
    }

    pub(super) fn describe_panel(&mut self, ui: &mut Ui, host: &mut Host) -> bool {
        let d = &mut self.describe;
        let phase = string(&d.event["state"]);
        if phase == "consent" {
            ui.label(shelfskip_desktop::DESCRIBE_NOTICE);
            return ui
                .horizontal(|ui| {
                    let back = ui.button("Back");
                    if std::mem::take(&mut d.focus) {
                        back.request_focus();
                    }
                    if ui.add(primary("Continue")).clicked() {
                        host.send(json!({"action":"describe","op":"consent"}));
                    }
                    back.clicked()
                })
                .inner;
        }
        if let Some(index) = d.selected {
            let item = &d.event["items"][index];
            let saved = if d.saved["index"] == index {
                string(&d.saved["state"])
            } else {
                ""
            };
            ui.heading(string(&item["title"]));
            ui.label(match saved {
                "saved" => "It’s on your Plex Watchlist.",
                "saving" => "Adding to Plex Watchlist…",
                "failed" => "Couldn’t add it to your Plex Watchlist.",
                _ => "This server doesn’t have it.",
            });
            ui.horizontal(|ui| {
                let back = ui.button("‹");
                style::name(&back, "Back");
                if back.on_hover_text("Back").clicked() {
                    d.selected = None;
                }
                if !matches!(saved, "saving" | "saved")
                    && ui.button("Add to Plex Watchlist").clicked()
                {
                    host.send(json!({"action":"describe","op":"add","index":index,"result_set":d.event["result_set"]}));
                }
            });
            return false;
        }
        if phase.is_empty() {
            ui.spinner();
            return false;
        }
        let mut close = false;
        ui.horizontal(|ui| {
            let back = ui.button("‹");
            style::name(&back, "Back");
            close = back.on_hover_text("Back").clicked();
            let field = ui.add(
                TextEdit::singleline(&mut d.clue)
                    .hint_text("Describe a film or show")
                    .char_limit(200)
                    .desired_width((ui.available_width() - 40.).max(60.)),
            );
            style::name(&field, "Describe a film or show");
            if std::mem::take(&mut d.focus) {
                field.request_focus();
            }
            let find = ui.add_enabled(!d.clue.trim().is_empty(), Button::new("⌕"));
            style::name(&find, "Find");
            let enter = field.lost_focus() && ui.input(|input| input.key_pressed(Key::Enter));
            if field.changed() {
                d.event = json!({"state": "ready"});
                host.send(json!({"action":"describe","op":"edit"}));
            }
            if find.on_hover_text("Find").clicked() || enter && !d.clue.trim().is_empty() {
                host.send(json!({"action":"describe","op":"find","text":d.clue}));
            }
        });
        let phase = string(&d.event["state"]);
        match phase {
            "looking" => {
                ui.spinner();
            }
            "failed" => {
                ui.label("Can’t look that up right now.");
            }
            "rephrase" => {
                ui.label("Add an actor, a decade or where it’s set.");
            }
            "results" if array(&d.event["items"]).is_empty() => {
                ui.label("Nothing fits. Add an actor, a decade or where it’s set.");
            }
            "results" => {
                let mut open = None;
                for (i, row) in array(&d.event["items"]).iter().enumerate() {
                    if ui.button(string(&row["title"])).clicked() {
                        if row["local"].is_null() {
                            d.selected = Some(i);
                        } else {
                            open = Some(row["local"].clone());
                        }
                    }
                }
                if let Some(item) = open {
                    let kind = if item["kind"] == "Series" {
                        "children"
                    } else {
                        "details"
                    };
                    self.navigate(host, Page::item(kind, &item));
                    return true;
                }
                if ui.button("None of these").clicked() {
                    d.event = json!({"state":"rephrase"});
                    d.focus = true;
                    host.send(json!({"action":"describe","op":"edit"}));
                }
            }
            _ => {}
        }
        close
    }
}
