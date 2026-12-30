use super::*;
use chrono::{DateTime, Local};

#[derive(Default)]
struct Station {
    channel: Value,
    listings: Value,
    since: f64,
    stale: bool,
}

#[derive(Default)]
pub(super) struct Guide {
    jellyfin: bool,
    tab: usize,
    channels: Vec<Station>,
    refreshing: bool,
    reading: Option<usize>,
    loaded: Option<usize>,
    previews: std::collections::HashSet<usize>,
    selected: usize,
    preview: Option<Value>,
    bookings: Value,
    updating: bool,
    error: String,
    since: f64,
}

fn time(stamp: &Value, format: &str) -> String {
    DateTime::from_timestamp(number(stamp) as i64, 0)
        .map(|t| t.with_timezone(&Local).format(format).to_string())
        .unwrap_or_default()
}

fn slot(ui: &Ui, r: Rect) {
    ui.painter()
        .rect_filled(r, 5, subtle(ui).gamma_multiply(0.12));
}

impl Guide {
    pub(super) fn refresh(&mut self, host: &mut Host, jellyfin: bool) {
        self.jellyfin = jellyfin;
        self.error.clear();
        self.refreshing = true;
        host.send(json!({"action":"channels"}));
        if self.tab == 2 && !self.updating {
            self.scheduled(host);
        }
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
            "bookings" | "record" | "cancel_booking" => self.updating = false,
            _ => return false,
        }
        self.error = string(&e["message"]).into();
        true
    }

    pub(super) fn receive(&mut self, ctx: &Context, e: Value) {
        match string(&e["event"]) {
            "channels" => {
                self.refreshing = false;
                self.loaded = None;
                self.reading = None;
                self.previews.clear();
                self.preview = None;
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
                if e["event"] == "preview" {
                    if !self.previews.remove(&i) || i == self.selected {
                        return;
                    }
                } else {
                    if self.reading != Some(i) {
                        return;
                    }
                    self.reading = None;
                    self.loaded = Some(i);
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
            "bookings" => {
                self.updating = false;
                self.bookings = e["items"].clone();
            }
            _ => {}
        }
    }

    fn recordings(&mut self, ui: &mut Ui, host: &mut Host) {
        if self.updating && self.bookings.is_null() {
            for _ in 0..3 {
                let (r, _) =
                    ui.allocate_exact_size(vec2(ui.available_width(), 62.), Sense::hover());
                slot(ui, r.shrink2(vec2(0., 4.)));
            }
        } else if self.error.is_empty() && array(&self.bookings).is_empty() {
            ui.label("No recordings scheduled");
        }
        for (index, item) in array(&self.bookings).iter().enumerate() {
            let (r, _) = ui.allocate_exact_size(vec2(ui.available_width(), 62.), Sense::hover());
            let label = r.shrink2(vec2(4., 0.));
            text_line(
                ui,
                bounds(label.left(), label.top(), label.width() - 98., 30.),
                string(&item["title"]),
                heading(17.),
                fg(ui),
            );
            text_line(
                ui,
                bounds(label.left(), label.top() + 27., label.width() - 98., 26.),
                &time(&item["start"], "%a %d %b · %H:%M"),
                FontId::proportional(14.),
                subtle(ui),
            );
            let side = &mut at(
                ui,
                bounds(r.right() - 90., r.top() + 10., 90., 37.),
                ("booking", index),
            );
            if side
                .add_enabled(!self.updating, Button::new("Cancel"))
                .clicked()
            {
                self.updating = true;
                self.error.clear();
                host.send(json!({"action":"cancel_booking","index":index}));
            }
        }
    }

    pub(super) fn show(&mut self, ui: &mut Ui, host: &mut Host, reduced: bool) {
        ui.horizontal(|ui| {
            for (i, name) in ["Guide", "On now", "Scheduled"].iter().enumerate() {
                if i == 2 && !self.jellyfin {
                    break;
                }
                if ui
                    .add_sized([106., 35.], Button::new(*name).selected(self.tab == i))
                    .clicked()
                {
                    self.tab = i;
                    self.preview = None;
                    self.error.clear();
                    if i == 2 && !self.updating {
                        self.scheduled(host);
                    }
                }
            }
        });
        ui.add_space(15.);
        if !self.error.is_empty() {
            ui.label(&self.error);
            ui.add_space(10.);
        }
        if self.tab == 2 {
            self.recordings(ui, host);
            return;
        }
        let width = ui.available_width();
        let now = Local::now().timestamp() as u64;
        if self.channels.is_empty() {
            if self.refreshing {
                for h in [200., 80., 80., 80.] {
                    let (r, _) = ui.allocate_exact_size(vec2(width, h), Sense::hover());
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
        let label = format!(
            "{}   {}",
            string(&channel["number"]),
            string(&channel["name"])
        );
        text_line(
            ui,
            bounds(left, top, width - 44., 26.),
            &label,
            heading(16.),
            SKY,
        );
        let current = |p: &&Value| number(&p["start"]) <= now && now < number(&p["end"]);
        let programmes = array(&station.listings);
        let pick = self
            .preview
            .as_ref()
            .filter(|p| number(&p["end"]) > now)
            .or_else(|| programmes.iter().find(current));
        let title = bounds(left, top + 28., width - 44., 42.);
        if let Some(p) = pick {
            let opacity = if reduced {
                1.
            } else {
                fade(ui.ctx(), station.since, 0.24)
            };
            text_line(
                ui,
                title,
                string(&p["title"]),
                heading(29.),
                WHITE.gamma_multiply(opacity),
            );
            let times = format!(
                "{} – {}",
                time(&p["start"], "%H:%M"),
                time(&p["end"], "%H:%M")
            );
            text_line(
                ui,
                bounds(left, top + 72., width - 44., 25.),
                &times,
                FontId::proportional(15.),
                WHITE.gamma_multiply(opacity),
            );
        } else if station.listings.is_null() {
            ui.painter().rect_filled(
                bounds(left, top + 35., width * 0.4, 28.),
                5,
                Color32::from_white_alpha(32),
            );
        } else {
            text_line(ui, title, string(&channel["name"]), heading(29.), WHITE);
        }
        let actions = &mut at(ui, bounds(left, top + 113., width - 44., 40.), "on-air");
        actions.horizontal(|ui| {
            if pick.is_none_or(|p| current(&p))
                && ui.add_sized([131., 37.], primary("Watch live")).clicked()
            {
                host.send(json!({"action":"tune","index":self.selected}));
            }
            if self.jellyfin
                && let Some(index) = programmes.iter().position(|p| Some(p) == pick)
            {
                // A guide reply replaces the host's entire recording index. Only
                // submit against the exact row still held by the host.
                let can_record =
                    !self.updating && !self.refreshing && self.loaded == Some(self.selected);
                if ui
                    .add_enabled(can_record, Button::new("Record").min_size(vec2(98., 37.)))
                    .clicked()
                {
                    self.updating = true;
                    self.tab = 2;
                    self.error.clear();
                    host.send(json!({"action":"record","index":index}));
                }
            }
        });
        ui.add_space(12.);
        let cols = if self.tab == 1 {
            1
        } else {
            ((width - 145.) / 185.).floor().clamp(1., 3.) as usize
        };
        let name_width = (width * 0.23).clamp(105., 187.);
        let cell = (width - name_width) / cols as f32;
        let mut select = None;
        for (index, row) in self.channels.iter().enumerate() {
            let (r, _) = ui.allocate_exact_size(vec2(width, 80.), Sense::hover());
            if !ui.is_rect_visible(r) {
                continue;
            }
            let ch = &row.channel;
            let n = string(&ch["name"]);
            let name = bounds(r.left(), r.top() + 4., name_width - 7., 72.);
            let button = hit(ui, name, ("station", index), n);
            if button.clicked() {
                select = Some((index, None));
            }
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
                bounds(name.left() + 12., name.top() + 8., name.width() - 21., 23.),
                string(&ch["number"]),
                FontId::proportional(14.),
                subtle(ui),
            );
            text_line(
                ui,
                bounds(name.left() + 12., name.top() + 29., name.width() - 21., 32.),
                n,
                heading(17.),
                fg(ui),
            );
            if !self.refreshing
                && index != self.selected
                && (row.stale || row.listings.is_null())
                && self.previews.len() < 4
                && self.previews.insert(index)
            {
                host.send(json!({"action":"preview", "index":index}));
            }
            let mut slots = array(&row.listings)
                .iter()
                .filter(|p| number(&p["end"]) > now && (self.tab == 0 || current(p)));
            for j in 0..cols {
                let tile = bounds(
                    r.left() + name_width + j as f32 * cell,
                    r.top() + 4.,
                    cell - 6.,
                    72.,
                );
                if row.listings.is_null() {
                    slot(ui, tile);
                } else if let Some(p) = slots.next() {
                    let text = string(&p["title"]);
                    let response = hit(ui, tile, ("programme", index, j), text);
                    if response.clicked() {
                        select = Some((index, Some(p.clone())));
                    }
                    let selected = index == self.selected && pick == Some(p);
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
                    ui.painter().rect_filled(tile, 6, bg);
                    let line =
                        |y| bounds(tile.left() + 14., tile.top() + y, tile.width() - 28., 26.);
                    text_line(
                        ui,
                        line(7.),
                        &time(&p["start"], "%H:%M"),
                        FontId::proportional(14.),
                        subtle(ui).gamma_multiply(alpha),
                    );
                    text_line(
                        ui,
                        line(30.),
                        text,
                        heading(16.),
                        fg(ui).gamma_multiply(alpha),
                    );
                    if current(&p) {
                        let start = number(&p["start"]);
                        let part = (now - start) as f32 / (number(&p["end"]) - start) as f32;
                        let bar = bounds(
                            tile.left() + 13.,
                            tile.bottom() - 8.,
                            tile.width() - 26.,
                            3.,
                        );
                        ui.painter()
                            .rect_filled(bar, 2, subtle(ui).gamma_multiply(0.23 * alpha));
                        ui.painter().rect_filled(
                            bounds(bar.left(), bar.top(), bar.width() * part, 3.),
                            2,
                            key(ui).gamma_multiply(alpha),
                        );
                    }
                } else if j == 0 {
                    text_line(
                        ui,
                        tile,
                        "No listings",
                        FontId::proportional(15.),
                        subtle(ui),
                    );
                }
            }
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
            self.reading = Some(self.selected);
            host.send(json!({"action":"guide","index":self.selected}));
        }
    }
}
