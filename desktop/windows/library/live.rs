use super::*;
use chrono::{DateTime, Local, Timelike};
use eframe::egui;

#[derive(Default)]
struct Station {
    channel: Value,
    listings: Value,
    since: f64,
    stale: bool,
}

#[derive(Default)]
pub(super) struct Guide {
    // The guide row being checked, and what the server then allows for it.
    checking: Option<usize>,
    booking: bool,
    offer: Value,
    conflict: Value,
    tab: usize,
    channels: Vec<Station>,
    windows: Value,
    refreshing: bool,
    reading: Option<usize>,
    loaded: Option<usize>,
    // Positions in the open guide of the programmes that will record.
    booked: Vec<usize>,
    previews: std::collections::HashSet<(usize, usize)>,
    selected: usize,
    preview: Option<Value>,
    bookings: Value,
    saved: Value,
    deleting: Option<Value>,
    updating: bool,
    error: String,
    since: f64,
}

fn time(stamp: &Value, format: &str) -> String {
    DateTime::from_timestamp(number(stamp) as i64, 0)
        .map(|t| t.with_timezone(&Local).format(format).to_string())
        .unwrap_or_default()
}

fn channel_name(channel: &Value) -> String {
    let name = string(&channel["name"]);
    let number = string(&channel["number"]);
    if number.is_empty() {
        name.to_owned()
    } else {
        format!("Channel {number}, {name}")
    }
}

fn programme_name(p: &Value, channel: &str, on_now: bool, booked: bool) -> String {
    let title = string(&p["title"]);
    let start = time(&p["start"], "%A %d %B at %H:%M");
    let end = time(&p["end"], "%H:%M");
    let live = if on_now { ", on now" } else { "" };
    let recording = if booked { ", will record" } else { "" };
    format!("{title}, {channel}, {start} to {end}{live}{recording}")
}

fn positions(booked: &Value) -> Vec<usize> {
    array(booked).iter().map(|i| number(i) as usize).collect()
}

fn window(tab: usize) -> usize {
    match tab {
        3 => 1,
        4 => 2,
        _ => 0,
    }
}

fn slot(ui: &Ui, r: Rect) {
    ui.painter()
        .rect_filled(r, 5, subtle(ui).gamma_multiply(0.12));
}

fn status(ui: &Ui, rect: Rect, id: impl std::hash::Hash, text: &str) {
    ui.interact(rect, ui.make_persistent_id(id), Sense::hover())
        .widget_info(|| WidgetInfo::labeled(WidgetType::Label, ui.is_enabled(), text));
}

fn reveal_focus(response: &Response) {
    if response.gained_focus() {
        response.scroll_to_me(None);
    }
}

fn action(response: Response, label: &str, context: &str) -> bool {
    style::name(&response, &format!("{label}: {context}"));
    reveal_focus(&response);
    response.clicked()
}

fn guide_hit(
    ui: &Ui,
    rect: Rect,
    id: impl std::hash::Hash,
    label: &str,
    selected: bool,
) -> Response {
    let response = hit(ui, rect, id, label);
    style::selected(&response, selected);
    reveal_focus(&response);
    response
}

impl Guide {
    fn select_tab(&mut self, tab: usize) {
        if window(self.tab) != window(tab) {
            self.reading = None;
            self.loaded = None;
            self.booked.clear();
            self.forget();
            for station in &mut self.channels {
                station.listings = Value::Null;
                station.stale = false;
            }
        }
        self.tab = tab;
        self.preview = None;
        self.error.clear();
    }

    pub(super) fn refresh(&mut self, host: &mut Host) {
        self.forget();
        self.error.clear();
        self.refreshing = true;
        host.send(json!({"action":"channels"}));
        if self.tab == 2 && !self.updating {
            self.scheduled(host);
        }
    }

    // The host forgets the checked programme when the guide changes.
    fn forget(&mut self) {
        self.checking = None;
        self.offer = Value::Null;
        self.conflict = Value::Null;
    }

    fn record(&mut self, host: &mut Host, message: Value) {
        self.updating = true;
        self.booking = true;
        self.error.clear();
        self.offer = Value::Null;
        self.conflict = Value::Null;
        host.send(message);
    }

    fn scheduled(&mut self, host: &mut Host) {
        self.updating = true;
        self.error.clear();
        host.send(json!({"action":"bookings"}));
    }

    pub(super) fn failed(&mut self, e: &Value) -> bool {
        match string(&e["action"]) {
            "channels" => self.refreshing = false,
            "guide" => {
                if let Some(i) = self.reading.take() {
                    let station = &mut self.channels[i];
                    station.stale = false;
                    if station.listings.is_null() {
                        station.listings = Value::Bool(false);
                    }
                }
                // Keep the cached guide usable for browsing, never for recording.
                self.loaded = None;
            }
            "recording" => self.checking = None,
            "bookings" | "record" | "cancel_booking" => {
                self.updating = false;
                self.booking = false;
            }
            "saved_recordings" | "delete_recording" => {}
            _ => return false,
        }
        self.error = string(&e["message"]).into();
        true
    }

    pub(super) fn receive(&mut self, ctx: &Context, e: Value) {
        match string(&e["event"]) {
            "channel_pin" => {
                if let Some(station) = self
                    .channels
                    .iter_mut()
                    .find(|station| e["id"].is_string() && station.channel["id"] == e["id"])
                {
                    station.channel["pinned"] = e["pinned"].clone();
                }
            }
            "channels" => {
                self.refreshing = false;
                self.loaded = None;
                self.reading = None;
                self.forget();
                self.booked.clear();
                self.previews.clear();
                self.preview = None;
                if self.windows != e["windows"] {
                    self.channels.clear();
                    self.windows = e["windows"].clone();
                }
                let mut old = std::mem::take(&mut self.channels);
                if old.is_empty() {
                    self.since = elapsed(ctx);
                }
                for (i, channel) in array(&e["channels"]).iter().enumerate() {
                    let mut row = Station {
                        channel: channel.clone(),
                        ..Default::default()
                    };
                    if let Some(prev) = old.get_mut(i).filter(|r| r.channel == *channel) {
                        std::mem::swap(&mut row, prev);
                        row.stale = true;
                    }
                    self.channels.push(row);
                }
                self.selected = self.selected.min(self.channels.len().saturating_sub(1));
            }
            "guide" | "preview" => {
                let i = number(&e["index"]) as usize;
                let period = number(&e["window"]) as usize;
                let preview = e["event"] == "preview";
                if preview && !self.previews.remove(&(period, i)) {
                    return;
                }
                if period != window(self.tab) {
                    return;
                }
                if preview {
                    if i == self.selected {
                        return;
                    }
                } else {
                    if self.reading != Some(i) {
                        return;
                    }
                    self.reading = None;
                    self.loaded = Some(i);
                    self.booked.clear();
                }
                let station = &mut self.channels[i];
                if station.listings.is_null() {
                    station.since = elapsed(ctx);
                }
                station.stale = false;
                if e["programmes"].is_array() {
                    station.listings = e["programmes"].clone();
                } else if station.listings.is_null() {
                    station.listings = Value::Bool(false);
                }
                if self.selected == i
                    && self
                        .preview
                        .as_ref()
                        .is_some_and(|p| !array(&station.listings).contains(p))
                {
                    self.preview = None;
                }
            }
            "guide_booked" => {
                if self.loaded == Some(number(&e["index"]) as usize)
                    && number(&e["window"]) as usize == window(self.tab)
                {
                    self.booked = positions(&e["booked"]);
                }
            }
            "bookings" => {
                self.booked = positions(&e["booked"]);
                if std::mem::take(&mut self.booking) {
                    self.select_tab(2);
                }
                self.updating = false;
                self.bookings = e["items"].clone();
            }
            "saved_recordings" => self.saved = e["items"].clone(),
            "recording" => {
                if self.checking.take() != Some(number(&e["index"]) as usize) {
                    return;
                }
                if e["once"] != true && e["series"] != true && e["booked"] != true {
                    self.error = "You can’t record this programme".into();
                } else {
                    announce(ctx, "Recording options available");
                    self.offer = e;
                }
            }
            "record_conflict" => {
                self.updating = false;
                self.booking = false;
                self.conflict = e;
            }
            _ => {}
        }
    }

    fn recordings(&mut self, ui: &mut Ui, host: &mut Host) {
        if self.saved.is_array() {
            ui.heading("Scheduled");
        }
        if self.updating && self.bookings.is_null() {
            for i in 0..3 {
                let (r, _) =
                    ui.allocate_exact_size(vec2(ui.available_width(), 62.), Sense::hover());
                if i == 0 {
                    status(ui, r, "loading-bookings", "Loading scheduled recordings");
                }
                slot(ui, r.shrink2(vec2(0., 4.)));
            }
        } else if self.error.is_empty() && array(&self.bookings).is_empty() {
            ui.label("No recordings scheduled");
        }
        for (index, item) in array(&self.bookings).iter().enumerate() {
            let (r, _) = ui.allocate_exact_size(vec2(ui.available_width(), 62.), Sense::hover());
            let label = r.shrink2(vec2(4., 0.));
            let title = string(&item["title"]);
            style::read_line(
                ui,
                bounds(label.left(), label.top(), label.width() - 98., 30.),
                title,
                heading(17.),
                fg(ui),
            );
            let date = if item["start"].is_null() {
                String::new()
            } else {
                time(&item["start"], "%a %d %b · %H:%M")
            };
            let series = item["series"] == true;
            let details = [
                date.as_str(),
                if series { "Series" } else { "" },
                if item["refused"] == true {
                    "Won’t record"
                } else {
                    ""
                },
            ]
            .into_iter()
            .filter(|part| !part.is_empty())
            .collect::<Vec<_>>();
            style::read_line(
                ui,
                bounds(label.left(), label.top() + 27., label.width() - 98., 26.),
                &details.join(" · "),
                FontId::proportional(14.),
                subtle(ui),
            );
            let side = &mut at(
                ui,
                bounds(r.right() - 90., r.top() + 10., 90., 37.),
                ("booking", index),
            );
            let cancel = side.add_enabled(!self.updating, Button::new("Cancel"));
            let action = if series {
                "Cancel series"
            } else {
                "Cancel recording"
            };
            let context = if details.is_empty() {
                title.to_owned()
            } else {
                format!("{title}, {}", details.join(", "))
            };
            style::name(&cancel, &format!("{action}: {context}"));
            reveal_focus(&cancel);
            if cancel.clicked() {
                self.updating = true;
                self.error.clear();
                host.send(json!({"action":"cancel_booking","index":index}));
            }
        }
        if self.saved.is_array() {
            ui.heading("Recorded");
            if array(&self.saved).is_empty() {
                ui.label("No completed recordings");
            }
            for item in array(&self.saved) {
                ui.horizontal(|ui| {
                    let title = string(&item["title"]);
                    ui.add(egui::Label::new(title).truncate());
                    let (_, play) = ui.allocate_space(egui::vec2(30., 30.));
                    if action_icon(
                        ui,
                        play,
                        "play",
                        &format!("Play {title}"),
                        ui.visuals().text_color(),
                    ) {
                        host.send(json!({"action":"play","id":item["id"]}));
                    }
                    if item["delete_key"].is_string() {
                        let (_, delete) = ui.allocate_space(egui::vec2(30., 30.));
                        if action_icon(
                            ui,
                            delete,
                            "delete",
                            &format!("Delete {title}"),
                            ui.visuals().text_color(),
                        ) {
                            self.deleting = Some(item.clone());
                        }
                    }
                });
            }
        }
        if let Some(item) = &self.deleting {
            let mut done = false;
            let modal = egui::Modal::new(egui::Id::new("delete-recording")).show(ui.ctx(), |ui| {
                ui.heading("Delete recording?");
                ui.label(format!("This deletes {} from the server.", string(&item["title"])));
                ui.horizontal(|ui| {
                    done |= ui.button("Keep").clicked();
                    if ui.button("Delete").clicked() {
                        host.send(json!({"action":"delete_recording","id":item["id"],"title":item["title"],"delete_key":item["delete_key"]}));
                        done = true;
                    }
                });
            });
            if done || modal.should_close() {
                self.deleting = None;
            }
        }
    }

    pub(super) fn show(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        reduced: bool,
        photos: &mut Artwork,
    ) {
        ui.horizontal(|ui| {
            let show_tonight = Local::now().hour() < 20 || self.tab == 4;
            let count = if show_tonight { 5. } else { 4. };
            let width = ((ui.available_width() - 8. * (count - 1.)) / count).clamp(64., 106.);
            for (i, name) in [
                (0, "Guide"),
                (1, "On now"),
                (4, "Tonight"),
                (3, "Tomorrow"),
                (2, "Scheduled"),
            ] {
                if i == 4 && !show_tonight {
                    continue;
                }
                let tab = ui.add_sized([width, 35.], Button::new(name).selected(self.tab == i));
                if tab.clicked() {
                    self.select_tab(i);
                    if i == 2 && !self.updating {
                        self.scheduled(host);
                    }
                }
                style::selected(&tab, self.tab == i);
                reveal_focus(&tab);
            }
        });
        ui.add_space(15.);
        if !self.error.is_empty() {
            let error = ui.label(&self.error);
            ui.ctx()
                .accesskit_node_builder(error.id, |node| node.set_live(accesskit::Live::Assertive));
            ui.add_space(10.);
        }
        if self.tab == 2 {
            self.recordings(ui, host);
            return;
        }
        let period = window(self.tab);
        let width = ui.available_width();
        let now = Local::now().timestamp() as u64;
        if self.channels.is_empty() {
            if self.refreshing {
                for (i, h) in [200., 80., 80., 80.].into_iter().enumerate() {
                    let (r, _) = ui.allocate_exact_size(vec2(width, h), Sense::hover());
                    if i == 0 {
                        status(ui, r, "loading-channels", "Loading channels");
                    }
                    slot(ui, r.shrink2(vec2(0., 4.)));
                }
            } else if self.error.is_empty() {
                ui.label("No channels available");
            }
            return;
        }
        if !reduced {
            ui.multiply_opacity(fade(ui.ctx(), self.since, 0.24));
        }
        let (hero, _) = ui.allocate_exact_size(vec2(width, 188.), Sense::hover());
        ui.painter().rect_filled(hero, 9, INK);
        let left = hero.left() + 22.;
        let top = hero.top() + 14.;
        let station = &self.channels[self.selected];
        let channel = &station.channel;
        let channel_context = channel_name(channel);
        let label = format!(
            "{}   {}",
            string(&channel["number"]),
            string(&channel["name"])
        );
        let current = |p: &&Value| number(&p["start"]) <= now && now < number(&p["end"]);
        let programmes = array(&station.listings);
        let pick = self
            .preview
            .as_ref()
            .filter(|p| number(&p["end"]) > now)
            .or_else(|| {
                if period != 0 {
                    programmes.first()
                } else {
                    programmes.iter().find(current)
                }
            });
        if let Some(id) = pick.and_then(|p| p["art"].as_str()) {
            photos.guide(ui, host, id, hero);
        }
        style::read_line(
            ui,
            bounds(left, top, width - 44., 26.),
            &label,
            heading(16.),
            SKY,
        );
        let position = programmes.iter().position(|p| Some(p) == pick);
        let booked = self.loaded == Some(self.selected)
            && pick.is_some_and(|p| {
                self.booked
                    .iter()
                    .any(|&i| station.listings.get(i) == Some(p))
            });
        let context = pick.map_or_else(
            || channel_context.clone(),
            |p| programme_name(p, &channel_context, current(&p), booked),
        );
        let title = bounds(left, top + 28., width - 44., 42.);
        if let Some(p) = pick {
            let opacity = if reduced {
                1.
            } else {
                fade(ui.ctx(), station.since, 0.24)
            };
            style::read_line(
                ui,
                title,
                string(&p["title"]),
                heading(29.),
                WHITE.gamma_multiply(opacity),
            );
            let mut times = format!(
                "{} – {}",
                time(&p["start"], "%H:%M"),
                time(&p["end"], "%H:%M")
            );
            if booked {
                times += " · Will record";
            }
            style::read_line(
                ui,
                bounds(left, top + 72., width - 44., 25.),
                &times,
                FontId::proportional(15.),
                WHITE.gamma_multiply(opacity),
            );
        } else if station.listings.is_null() {
            status(ui, title, "loading-guide", "Loading programme listings");
            ui.painter().rect_filled(
                bounds(left, top + 35., width * 0.4, 28.),
                5,
                Color32::from_white_alpha(32),
            );
        } else {
            text_line(ui, title, string(&channel["name"]), heading(29.), WHITE);
        }
        let actions = &mut at(ui, bounds(left, top + 113., width - 44., 40.), "on-air");
        let mut send = None;
        let mut dismiss = false;
        actions.horizontal(|ui| {
            if period == 0 && pick.is_none_or(|p| current(&p))
                && action(
                    ui.add_sized([131., 37.], primary("Watch live")),
                    "Watch live",
                    &context,
                )
            {
                host.send(json!({"action":"tune","index":self.selected}));
            }
            if let Some(index) = position {
                // A guide reply replaces the host's entire recording index. Only
                // submit against the exact row still held by the host.
                let ready = !self.updating && !self.refreshing && self.loaded == Some(self.selected);
                let here = |e: &Value| !e.is_null() && number(&e["index"]) as usize == index;
                let record = |series: bool, replace: bool| json!({"action":"record","index":index,"series":series,"replace":replace});
                if here(&self.conflict) {
                    let other = array(&self.conflict["items"])
                        .first()
                        .map_or("another recording", |b| string(&b["title"]));
                    if self.conflict["replaceable"] == true
                        && action(
                            ui.add_enabled(ready, Button::new("Replace")),
                            &format!("Replace {other} with"),
                            &context,
                        )
                    {
                        send = Some(record(self.conflict["series"] == true, true));
                    }
                    dismiss = action(ui.button("Keep"), &format!("Keep {other}; don’t record"), &context);
                    let conflict = ui.add(Label::new(RichText::new(format!("Overlaps {other}")).color(WHITE)).truncate());
                    ui.ctx().accesskit_node_builder(conflict.id, |node| node.set_live(accesskit::Live::Polite));
                } else if here(&self.offer) {
                    let offer = &self.offer;
                    if offer["once"] == true
                        && action(ui.add_enabled(ready, Button::new("Record once")), "Record once", &context)
                    {
                        send = Some(record(false, false));
                    }
                    if offer["series"] == true
                        && action(ui.add_enabled(ready, Button::new("Record series")), "Record series", &context)
                    {
                        send = Some(record(true, false));
                    }
                    if offer["booked"] == true
                        && action(ui.add_enabled(ready, Button::new("Cancel recording")), "Cancel recording", &context)
                    {
                        send = Some(json!({"action":"cancel_booking","programme":index}));
                    }
                    dismiss = action(ui.button("Close"), "Close recording options", &context);
                } else if action(
                    ui.add_enabled(
                        ready && self.checking.is_none(),
                        Button::new("Record").min_size(vec2(98., 37.)),
                    ),
                    if self.checking.is_some() {
                        "Checking recording options"
                    } else if self.updating {
                        "Updating recordings"
                    } else {
                        "Record"
                    },
                    &context,
                ) {
                    self.checking = Some(index);
                    self.error.clear();
                    host.send(json!({"action":"recording","index":index}));
                }
            }
        });
        ui.add_space(12.);
        let name_width = (width * 0.23).clamp(98., 154.);
        let now_only = self.tab == 1;
        let axis = &self.windows[period];
        let start = number(&axis["start"]);
        let end = number(&axis["end"]);
        let px = |seconds: u64| seconds as f32 * 0.06;
        let ruler = if now_only { 0. } else { 30. };
        let height = if now_only { 80. } else { 56. };
        let mut select = None;
        ui.horizontal_top(|ui| {
            ui.spacing_mut().item_spacing = vec2(6., 0.);
            ui.vertical(|ui| {
                ui.set_width(name_width);
                ui.add_space(ruler);
                for (index, row) in self.channels.iter().enumerate() {
                    let (r, _) = ui.allocate_exact_size(vec2(name_width, height), Sense::hover());
                    let ch = &row.channel;
                    let n = string(&ch["name"]);
                    let channel_context = channel_name(ch);
                    let name = bounds(r.left(), r.top(), name_width, height - 4.);
                    let can_pin = ch["id"].as_str().is_some_and(|id| !id.is_empty());
                    let station_width = name.width() - if can_pin { 30. } else { 0. };
                    let station_label = if row.listings.is_null() {
                        format!("{channel_context}, listings not loaded")
                    } else {
                        channel_context.clone()
                    };
                    let button = guide_hit(
                        ui,
                        bounds(name.left(), name.top(), station_width, name.height()),
                        ("station", index, n, string(&ch["number"])),
                        &station_label,
                        index == self.selected,
                    );
                    if button.clicked() {
                        select = Some((index, None));
                    }
                    if ui.is_rect_visible(r) {
                        if index == self.selected || button.hovered() {
                            ui.painter().rect_filled(
                                name,
                                6,
                                if index == self.selected {
                                    ui.visuals().selection.bg_fill
                                } else {
                                    soft(ui)
                                },
                            );
                        }
                        text_line(
                            ui,
                            bounds(name.left() + 8., name.top() + 3., station_width - 16., 21.),
                            string(&ch["number"]),
                            FontId::proportional(14.),
                            subtle(ui),
                        );
                        text_line(
                            ui,
                            bounds(name.left() + 8., name.top() + 22., station_width - 16., 25.),
                            n,
                            heading(17.),
                            fg(ui),
                        );
                    }
                    if can_pin {
                        let pinned = ch["pinned"] == true;
                        let label = if pinned {
                            format!("Unpin {channel_context} from Home")
                        } else {
                            format!("Pin {channel_context} to Home")
                        };
                        let clicked = ui
                            .push_id(string(&ch["id"]), |ui| {
                                action_icon(
                                    ui,
                                    bounds(name.right() - 28., name.top() + 3., 28., 28.),
                                    if pinned { "pin" } else { "pin-outline" },
                                    &label,
                                    fg(ui),
                                )
                            })
                            .inner;
                        if clicked {
                            host.send(
                                json!({"action":"set_channel_pin","id":ch["id"],"pinned":!pinned}),
                            );
                        }
                    }
                }
            });
            let tracks = |ui: &mut Ui| {
                let view_width = if now_only {
                    ui.available_width()
                } else {
                    px(end.saturating_sub(start)).max(1.)
                };
                let (ruler_rect, _) =
                    ui.allocate_exact_size(vec2(view_width, ruler), Sense::hover());
                if !now_only {
                    for tick in array(&axis["ticks"]) {
                        let x = ruler_rect.left() + px(number(tick).saturating_sub(start));
                        text_line(
                            ui,
                            bounds(x + 4., ruler_rect.top(), 104., ruler),
                            &time(tick, "%H:%M"),
                            FontId::proportional(13.),
                            subtle(ui),
                        );
                    }
                }
                for (index, row) in self.channels.iter().enumerate() {
                    let (r, _) = ui.allocate_exact_size(vec2(view_width, height), Sense::hover());
                    let visible = ui.is_rect_visible(r);
                    let n = string(&row.channel["name"]);
                    let channel_context = channel_name(&row.channel);
                    if visible
                        && !self.refreshing
                        && index != self.selected
                        && (row.stale || row.listings.is_null())
                        && self.previews.len() < 4
                        && self.previews.insert((period, index))
                    {
                        host.send(json!({"action":"preview", "index":index,"window":period}));
                    }
                    let mut slots = array(&row.listings)
                        .iter()
                        .enumerate()
                        .filter(|(_, p)| !now_only || current(p))
                        .peekable();
                    if slots.peek().is_none() && visible {
                        let placeholder = bounds(
                            r.left(),
                            r.top(),
                            if now_only { r.width() } else { 108. },
                            height - 4.,
                        );
                        if row.listings.is_null() {
                            slot(ui, placeholder);
                        } else {
                            status(ui, placeholder, ("no-listings", index), "No listings");
                            text_line(
                                ui,
                                placeholder,
                                "No listings",
                                FontId::proportional(15.),
                                subtle(ui),
                            );
                        }
                    }
                    for (position, p) in slots {
                        let (x, w) = if now_only {
                            (0., r.width())
                        } else {
                            (px(number(&p["offset"])), px(number(&p["duration"])))
                        };
                        if w < 1. {
                            continue;
                        }
                        let tile = bounds(r.left() + x, r.top(), (w - 2.).max(1.), height - 4.);
                        let text = string(&p["title"]);
                        let booked = self.loaded == Some(index) && self.booked.contains(&position);
                        let on_now = current(&p);
                        let spoken = programme_name(p, &channel_context, on_now, booked);
                        let selected = index == self.selected && pick == Some(p);
                        // Paint the background behind the focus stroke drawn by guide_hit.
                        let fill = ui.painter().add(Shape::Noop);
                        let response = guide_hit(
                            ui,
                            tile,
                            ("programme", index, n, position, number(&p["start"]), text),
                            &spoken,
                            selected,
                        );
                        if response.clicked() {
                            select = Some((index, Some(p.clone())));
                        }
                        if !ui.is_rect_visible(tile) {
                            continue;
                        }
                        let bg = if selected {
                            ui.visuals().selection.bg_fill
                        } else if response.hovered() {
                            ui.visuals().widgets.hovered.bg_fill
                        } else {
                            soft(ui)
                        };
                        let alpha = if reduced {
                            1.
                        } else {
                            fade(ui.ctx(), row.since, 0.24)
                        };
                        ui.painter()
                            .set(fill, epaint::RectShape::filled(tile, 6, bg));
                        if tile.width() > 20. {
                            let line = |y| {
                                bounds(tile.left() + 8., tile.top() + y, tile.width() - 16., 24.)
                            };
                            if now_only {
                                text_line(
                                    ui,
                                    line(7.),
                                    &time(&p["start"], "%H:%M"),
                                    FontId::proportional(14.),
                                    subtle(ui).gamma_multiply(alpha),
                                );
                            }
                            text_line(
                                ui,
                                line(if now_only { 31. } else { 14. }),
                                text,
                                heading(16.),
                                fg(ui).gamma_multiply(alpha),
                            );
                        }
                        if booked && tile.width() > 28. {
                            ui.painter().circle_filled(
                                tile.right_top() + vec2(-14., 16.),
                                5.,
                                rgb(214, 62, 62),
                            );
                        }
                        if now_only && on_now {
                            let start = number(&p["start"]);
                            let part = (now - start) as f32 / (number(&p["end"]) - start) as f32;
                            let bar = bounds(
                                tile.left() + 13.,
                                tile.bottom() - 8.,
                                tile.width() - 26.,
                                3.,
                            );
                            ui.painter().rect_filled(
                                bar,
                                2,
                                subtle(ui).gamma_multiply(0.23 * alpha),
                            );
                            ui.painter().rect_filled(
                                bounds(bar.left(), bar.top(), bar.width() * part, 3.),
                                2,
                                key(ui).gamma_multiply(alpha),
                            );
                        }
                        if !now_only {
                            response.on_hover_text(spoken);
                        }
                        if now_only {
                            break;
                        }
                    }
                }
                if !now_only && (start..end).contains(&now) {
                    let x = ruler_rect.left() + px(now - start);
                    ui.painter().vline(
                        x,
                        ruler_rect.bottom() - 6. ..=ui.min_rect().bottom(),
                        Stroke::new(2_f32, rgb(214, 62, 62)),
                    );
                    ui.ctx()
                        .request_repaint_after(std::time::Duration::from_secs(30));
                }
            };
            if now_only {
                ui.vertical(tracks);
            } else {
                let scroll = egui::ScrollArea::horizontal()
                    .id_salt(("guide-time", period))
                    .auto_shrink([false, true])
                    .show(ui, |ui| ui.vertical(tracks));
                edges::scroll(ui, &scroll, 0);
            }
        });
        if let Some(message) = send {
            self.record(host, message);
        } else if dismiss {
            self.forget();
        }
        if let Some((index, show)) = select {
            self.selected = index;
            self.preview = show;
            self.error.clear();
        }
        if !self.refreshing
            && self.error.is_empty()
            && self.reading != Some(self.selected)
            && self.loaded != Some(self.selected)
        {
            self.loaded = None;
            self.forget();
            self.reading = Some(self.selected);
            host.send(json!({"action":"guide","index":self.selected,"window":period}));
        }
    }
}
