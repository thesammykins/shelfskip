use super::*;

pub(in crate::linux) struct Describe {
    seed: String,
    body: gtk::Box,
    clue: gtk::Entry,
    output: gtk::Box,
    selected: Option<usize>,
    result_set: Value,
}

fn notice(value: &str) -> gtk::Label {
    gtk::Label::builder()
        .label(value)
        .xalign(0.)
        .wrap(true)
        .max_width_chars(38)
        .build()
}

impl Ui {
    pub(in crate::linux) fn describe_permission(&mut self) {
        if self.account["describe"] != true && self.describe.is_some() {
            self.close_panel();
        }
        if let Some(p) = &self.palette {
            self.draw_palette(p);
        }
    }

    pub(in crate::linux) fn describe_request(&mut self, m: &Value) {
        match s(&m["ui"]) {
            "describe_open" if self.account["describe"] == true => {
                let body = self.panel("Describe a title", 320, -1);
                let seed = s(&m["seed"]).to_owned();
                let clue = entry("Describe a film or show");
                clue.update_property(&[gtk::accessible::Property::Label(
                    "Describe a film or show",
                )]);
                clue.set_max_length(200);
                clue.set_text(&seed);
                let output = col(8);
                let bus = self.bus.clone();
                let weak = clue.downgrade();
                let find = move || {
                    if let Some(clue) = weak.upgrade() {
                        let text = clue.text();
                        if !text.trim().is_empty() {
                            bus.send(json!({"action":"describe","op":"find","text":text.as_str()}));
                        }
                    }
                };
                let find_on_enter = find.clone();
                clue.connect_activate(move |_| find_on_enter());
                let bus = self.bus.clone();
                clue.connect_changed(move |_| bus.send(json!({"ui":"describe_edit"})));
                let submit = button("", "search", "flat", find);
                submit.set_tooltip_text(Some("Find"));
                submit.update_property(&[gtk::accessible::Property::Label("Find")]);
                let form = row(5);
                form.append(&self.bus.tool("back", "Back", json!({"ui":"describe_back"})));
                form.append(&clue);
                form.append(&submit);
                output.append(&form);
                if let Some(d) = &self.dialog {
                    let bus = self.bus.clone();
                    // Revoke the lookup before the dialog's closing animation.
                    d.set_can_close(false);
                    d.connect_close_attempt(move |_| bus.send(json!({"ui":"describe_dismiss"})));
                }
                self.describe = Some(Describe {
                    seed,
                    body,
                    clue,
                    output,
                    selected: None,
                    result_set: Value::Null,
                });
                self.host
                    .borrow_mut()
                    .send(json!({"action":"describe","op":"open"}));
            }
            "describe_back" => {
                let Some(state) = &mut self.describe else {
                    return;
                };
                if state.selected.take().is_some() {
                    self.host
                        .borrow_mut()
                        .send(json!({"action":"describe","op":"results"}));
                } else {
                    let seed = state.seed.clone();
                    self.palette(false, &seed);
                }
            }
            "describe_dismiss" if self.describe.is_some() => self.close_panel(),
            "describe_edit" => {
                if let Some(state) = &self.describe {
                    while let Some(child) = state.output.last_child() {
                        if Some(child.clone()) == state.output.first_child() {
                            break;
                        }
                        state.output.remove(&child);
                    }
                    if m["rephrase"] == true {
                        state
                            .output
                            .append(&notice("Add an actor, a decade or where it’s set."));
                    }
                    self.host
                        .borrow_mut()
                        .send(json!({"action":"describe","op":"edit"}));
                    if m["rephrase"] == true {
                        state.clue.grab_focus();
                    }
                }
            }
            "describe_pick" => {
                if !m["local"].is_null() {
                    self.close_panel();
                    self.request(open(&m["local"]));
                } else if let Some(state) = &mut self.describe {
                    state.selected = m["index"].as_u64().map(|i| i as usize);
                    self.describe_absent(s(&m["title"]), "");
                }
            }
            _ => {}
        }
    }

    fn describe_absent(&self, title: &str, status: &str) {
        let Some(state) = &self.describe else { return };
        clear(&state.body);
        state.body.append(&text(title, "heading"));
        state.body.append(&notice(match status {
            "saving" => "Adding to Plex Watchlist…",
            "saved" => "It’s on your Plex Watchlist.",
            "failed" => "Couldn’t add it to your Plex Watchlist.",
            _ => "This server doesn’t have it.",
        }));
        let actions = row(6);
        actions.set_halign(Align::End);
        let back = self.bus.tool("back", "Back", json!({"ui":"describe_back"}));
        actions.append(&back);
        if !matches!(status, "saved" | "saving") {
            actions.append(&self.bus.btn(
                "Add to Plex Watchlist",
                "",
                "suggested-action",
                json!({"action":"describe","op":"add","index":state.selected,"result_set":state.result_set}),
            ));
        }
        state.body.append(&actions);
        back.grab_focus();
    }

    pub(in crate::linux) fn describe_event(&mut self, e: &Value) {
        let Some(state) = &mut self.describe else {
            return;
        };
        let phase = s(&e["state"]);
        if e["event"] == "describe_saved" {
            if state.selected == e["index"].as_u64().map(|i| i as usize) {
                let title = state
                    .body
                    .first_child()
                    .and_downcast::<gtk::Label>()
                    .map(|label| label.text())
                    .unwrap_or_default();
                self.describe_absent(&title, phase);
            }
            return;
        }
        if phase == "consent" {
            state
                .body
                .append(&notice(shelfskip_desktop::DESCRIBE_NOTICE));
            let actions = row(6);
            actions.set_halign(Align::End);
            let back = self
                .bus
                .btn("Back", "", "flat", json!({"ui":"describe_back"}));
            actions.append(&back);
            actions.append(&self.bus.btn(
                "Continue",
                "",
                "suggested-action",
                json!({"action":"describe","op":"consent"}),
            ));
            state.body.append(&actions);
            back.grab_focus();
            return;
        }
        if phase == "closed" {
            return;
        }
        state.result_set = e["result_set"].clone();
        clear(&state.body);
        state.body.append(&state.output);
        while let Some(child) = state.output.last_child() {
            if Some(child.clone()) == state.output.first_child() {
                break;
            }
            state.output.remove(&child);
        }
        match phase {
            "ready" => {
                state.clue.grab_focus();
                state.clue.set_position(-1);
            }
            "looking" => state.output.append(&text("Looking…", "")),
            "failed" => state
                .output
                .append(&text("Can’t look that up right now.", "")),
            "results" if list(&e["items"]).is_empty() => {
                state.output.append(&notice(
                    "Nothing fits. Add an actor, a decade or where it’s set.",
                ));
            }
            "results" => {
                for (index, item) in list(&e["items"]).iter().enumerate() {
                    state.output.append(&self.bus.btn(s(&item["title"]), "", "flat", json!({"ui":"describe_pick","title":item["title"],"local":item["local"],"index":index})));
                }
                state.output.append(&self.bus.btn(
                    "None of these",
                    "",
                    "flat",
                    json!({"ui":"describe_edit","rephrase":true}),
                ));
            }
            _ => {}
        }
    }
}
