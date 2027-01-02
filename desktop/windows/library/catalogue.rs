use super::*;
use shelfskip_desktop::library_filters::{DURATION, STATUS, ready_ids};

fn title(item: &Value) -> &str {
    if item["kind"] == "Episode"
        && let Some(series) = item["series_title"].as_str()
    {
        return series;
    }
    string(&item["title"])
}
fn metadata(item: &Value) -> String {
    let mut parts = Vec::new();
    if item["kind"] == "Episode" {
        parts.push(format!(
            "S{} E{}",
            number(&item["season"]),
            number(&item["number"])
        ));
        parts.push(string(&item["title"]).to_string());
    } else if let Some(year) = item["year"].as_u64() {
        parts.push(year.to_string());
    }
    let resume = number(&item["resume"]);
    let duration = number(&item["duration"]);
    if resume > 0 && resume < duration {
        parts.push(format!("{} min left", (duration - resume).div_ceil(60000)));
    } else if duration > 0 && item["kind"] != "Episode" {
        parts.push(format!("{} min", ((duration + 30000) / 60000).max(1)));
    }
    if let Some(n) = item["cuts"].as_u64().filter(|&n| n > 1) {
        parts.insert(0, format!("{n} cuts"));
    }
    parts.join(" · ")
}

fn range_name(copy: &Value) -> String {
    match string(&copy["hdr_format"]) {
        "Sdr" => "SDR".into(),
        "Hdr" => "HDR".into(),
        "Hlg" => "HLG".into(),
        "Hdr10" => "HDR10".into(),
        "Hdr10Plus" => "HDR10+".into(),
        "DolbyVision" => match copy["dolby_vision_profile"].as_u64() {
            Some(profile) => format!("Dolby Vision P{profile}"),
            None => "Dolby Vision".into(),
        },
        _ => String::new(),
    }
}

fn copy_name(copy: &Value) -> String {
    let label = string(&copy["label"]);
    let name = copy["format_resolution"]
        .as_str()
        .unwrap_or_else(|| label.split(" · ").next().unwrap_or(label));
    let source = copy["server_name"]
        .as_str()
        .filter(|name| !name.is_empty())
        .or_else(|| copy["provider"].as_str())
        .map(|p| format!(" · {p}"))
        .unwrap_or_default();
    format!("{name}{source}")
}

fn extras(ui: &mut Ui, host: &mut Host, data: &Value) {
    let clips = array(&data["extras"]);
    if clips.is_empty() {
        return;
    }
    ui.heading("Trailers & Extras");
    ui.horizontal_wrapped(|ui| {
        for clip in clips {
            let label = format!("{} · {}", string(&clip["title"]), string(&clip["kind"]));
            if ui.button(label).clicked() {
                host.send(json!({"action":"play_extra","id":clip["id"]}));
            }
        }
    });
}

fn spoiler_actions(ui: &mut Ui, host: &mut Host, data: &Value) -> bool {
    if let Some(enabled) = data["hide_spoilers"].as_bool()
        && ui
            .button(if enabled {
                "Stop hiding pictures and plots"
            } else {
                "Hide unwatched pictures and plots"
            })
            .clicked()
    {
        host.send(json!({"action":"hide_spoilers","value":!enabled}));
        return true;
    }
    if data["spoilers_hidden"] == true && ui.button("Show pictures and plots").clicked() {
        host.send(json!({"action":"reveal_spoilers"}));
        return true;
    }
    false
}

fn title_facts(ui: &mut Ui, facts: String, ratings: &Value) {
    ui.horizontal_wrapped(|ui| {
        if !facts.is_empty() {
            ui.label(bold(facts, 17.));
        }
        for rating in array(ratings) {
            let label = string(&rating["label"]);
            if let Some(url) = rating["review_url"].as_str() {
                let caption = format!("{label} ↗");
                let response = ui.link(caption).on_hover_text("Open reviews in browser");
                response.widget_info(|| {
                    WidgetInfo::labeled(WidgetType::Link, true, format!("{label}, open reviews"))
                });
                if response.clicked() {
                    ui.ctx().open_url(OpenUrl::new_tab(url));
                }
            } else {
                ui.label(label);
            }
        }
    });
}

fn format_badges(ui: &mut Ui, copy: &Value, expanded: bool) -> bool {
    let badges: Vec<_> = array(&copy["format_badges"])
        .iter()
        .filter_map(Value::as_str)
        .collect();
    let color = fg(ui);
    let rect = ui
        .horizontal_wrapped(|ui| {
            if badges.is_empty() {
                ui.label("File details");
            }
            for name in &badges {
                Frame::new()
                    .stroke(Stroke::new(1.0_f32, subtle(ui)))
                    .corner_radius(4)
                    .inner_margin(4)
                    .show(ui, |ui| {
                        if name.starts_with("Dolby ") || *name == "TrueHD" {
                            let (mark, _) = ui.allocate_exact_size(vec2(14., 14.), Sense::hover());
                            icon(ui, "format-dolby", mark.center(), 14., color);
                        }
                        ui.label(RichText::new(*name).size(11.));
                    });
            }
        })
        .response
        .rect;
    let action = if expanded {
        "Hide file details"
    } else {
        "Show file details"
    };
    let label = if badges.is_empty() {
        action.to_owned()
    } else {
        format!("{action}: {}", badges.join(", "))
    };
    let response = hit(ui, rect, "format_badges", &label).on_hover_text("File details");
    style::selected(&response, expanded);
    response.clicked()
}

fn file_details(copy: &Value) -> [String; 3] {
    let upper = |v: &Value| string(v).to_ascii_uppercase();
    let (w, h) = (number(&copy["width"]), number(&copy["height"]));
    let size = Some(&copy["size_bytes"])
        .filter(|v| number(v) > 0)
        .map_or_else(String::new, panels::size);
    let dimensions = if w > 0 && h > 0 {
        format!("{w} × {h}")
    } else {
        String::new()
    };
    let rate = match number(&copy["bitrate_bps"]) {
        0 => String::new(),
        bps => format!("{:.1} Mbps", bps as f64 / 1e6),
    };
    let video = [
        upper(&copy["container"]),
        size,
        dimensions,
        upper(&copy["codec"]),
        range_name(copy),
        rate,
    ];
    let audio: Vec<_> = array(&copy["audio"])
        .iter()
        .map(|track| {
            let mut fields = vec![upper(&track["codec"])];
            if let Some(layout) = track["layout"].as_str() {
                fields.push(layout.into());
            } else if let Some(n) = track["channels"].as_u64() {
                fields.push(format!("{n} ch"));
            }
            if track["atmos"] == true {
                fields.push("Atmos".into());
            }
            if track["dts_x"] == true {
                fields.push("DTS:X".into());
            }
            fields.retain(|f| !f.is_empty());
            fields.join(" ")
        })
        .filter(|track| !track.is_empty())
        .collect();
    let subtitles: Vec<_> = array(&copy["subtitle_tracks"])
        .iter()
        .map(|track| {
            let mut fields = vec![upper(&track["language"]), upper(&track["codec"])];
            for (field, name) in [("forced", "forced"), ("external", "external")] {
                if track[field] == true {
                    fields.push(name.into());
                }
            }
            fields.retain(|f| !f.is_empty());
            fields.join(" ")
        })
        .filter(|track| !track.is_empty())
        .collect();
    let subtitles = if subtitles.is_empty() {
        String::new()
    } else {
        format!("Subtitles: {}", subtitles.join(" / "))
    };
    [
        video
            .into_iter()
            .filter(|part| !part.is_empty())
            .collect::<Vec<_>>()
            .join(" · "),
        audio.join(" / "),
        subtitles,
    ]
}

// One icon in the title row. The tooltip and spoken name carry its label.
fn title_action(ui: &mut Ui, glyph: &str, label: &str, on: bool) -> Response {
    let (r, response) = ui.allocate_exact_size(vec2(38., 36.), Sense::click());
    response.widget_info(|| WidgetInfo::labeled(WidgetType::Button, ui.is_enabled(), label));
    let fill = if on {
        BLUE
    } else if response.hovered() {
        ui.visuals().widgets.hovered.bg_fill
    } else {
        soft(ui)
    };
    ui.painter().rect_filled(r, 5, fill);
    if response.has_focus() {
        ui.painter()
            .rect_stroke(r, 5, Stroke::new(2_f32, key(ui)), StrokeKind::Outside);
    }
    icon(ui, glyph, r.center(), 19., if on { WHITE } else { fg(ui) });
    response.on_hover_text(label)
}

fn catalogue_hit(ui: &Ui, rect: Rect, id: impl std::hash::Hash, label: &str) -> Response {
    let response = hit(ui, rect, id, label);
    if response.gained_focus() {
        response.scroll_to_me(None);
    }
    response
}

// egui's click response includes keyboard and Narrator activation, but popups
// only auto-close on pointer clicks. Close explicitly when a choice is made.
fn choose(ui: &mut Ui, on: bool, label: impl Into<WidgetText>) -> bool {
    let response = ui.selectable_label(on, label);
    style::selected(&response, on);
    if response.gained_focus() {
        response.scroll_to_me(None);
    }
    if response.clicked() {
        ui.close();
    }
    response.clicked()
}

impl Library {
    fn alpha(&self, ui: &Ui) -> f32 {
        if self.photos.still {
            1.
        } else {
            fade(ui.ctx(), self.page.since, 0.24)
        }
    }
    fn card(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        item: &Value,
        r: Rect,
        shape: (bool, bool, bool),
        edge: Option<bool>,
    ) -> Option<Response> {
        let (wide, row, home_poster) = shape;
        // Keep cards in the focus and accessibility order even when their art is clipped.
        let id = ui.auto_id_with(("card", string(&item["id"])));
        ui.skip_ahead_auto_ids(1);
        let visible = ui.is_rect_visible(r);
        let img = if row {
            bounds(
                r.left(),
                r.top() + 4.,
                (r.height() - 8.) * 1.78,
                r.height() - 8.,
            )
        } else {
            bounds(r.left(), r.top(), r.width(), r.height() - 49.)
        };
        let x = if row { img.right() + 12. } else { img.left() };
        let y = if row {
            img.center().y - 21.
        } else {
            img.bottom() + 5.
        };
        let w = r.right() - x;
        let line = bounds(x, y, w, 22.);
        let sub = line.translate(vec2(0., 20.));
        let art = if item["kind"] == "Season"
            && item["poster"].is_null()
            && item["backdrop_revision"].is_null()
            && self.page.item["kind"] == "Series"
            && self.page.item["id"] == item["series"]
        {
            &self.page.item
        } else {
            item
        };
        if visible {
            self.photos.paint_card(ui, host, art, img, wide || row, Some(id), home_poster);
            if let Some(right) = edge {
                edges::strip(ui, img, 0, right);
            }
        }
        if item.is_null() {
            if visible {
                for (rect, f) in [(line, 0.68), (sub, 0.42)] {
                    ui.painter()
                        .rect_filled(bounds(x, rect.top() + 5., w * f, 11.), 3, soft(ui));
                }
            }
            return None;
        }
        let library = self.page.item["kind"] == "Library" && self.page.kind == "children";
        let details = if library {
            item["year"]
                .as_u64()
                .map(|year| year.to_string())
                .unwrap_or_default()
        } else {
            metadata(item)
        };
        let date = if matches!(
            SORT[self.page.order].0,
            "ReleaseDate" | "ReleaseDate:ascending"
        ) && !library
            && let Some(date) = item["release_date"].as_str()
        {
            Some(
                chrono::NaiveDate::parse_from_str(date, "%Y-%m-%d")
                    .map(|date| date.format("%-d %b %Y").to_string())
                    .unwrap_or_else(|_| date.to_string()),
            )
        } else {
            None
        };
        let left = item["unwatched_episodes"].as_u64();
        let watched = item["watched"] == true;
        if visible {
            let a = self.alpha(ui);
            text_line(
                ui,
                line,
                title(item),
                heading(15.),
                fg(ui).gamma_multiply(a),
            );
            text_line(
                ui,
                sub,
                date.as_deref().unwrap_or(&details),
                FontId::proportional(13.),
                subtle(ui).gamma_multiply(a),
            );
            if let Some(n) = left.filter(|&n| n > 0) {
                let label = ui.painter().layout_no_wrap(
                    n.to_string(),
                    heading(15.),
                    WHITE.gamma_multiply(a),
                );
                let width = (label.size().x + 15.).max(25.);
                let badge = bounds(img.right() - width - 7., img.top() + 7., width, 25.);
                ui.painter()
                    .rect_filled(badge, 12, BLACK.gamma_multiply(0.93 * a));
                ui.painter()
                    .galley(badge.center() - label.size() * 0.5, label, WHITE);
            }
            let (pos, len) = if let Some(remaining) = left {
                let total = number(&item["total_episodes"]);
                (total.saturating_sub(remaining), total)
            } else {
                (number(&item["resume"]), number(&item["duration"]))
            };
            if pos > 0 && pos < len {
                let bar = bounds(img.left() + 7., img.bottom() - 12., img.width() - 14., 5.);
                ui.painter()
                    .rect_filled(bar, 3, Color32::from_white_alpha(91).gamma_multiply(a));
                ui.painter().rect_filled(
                    bounds(
                        bar.left(),
                        bar.top(),
                        bar.width() * pos as f32 / len as f32,
                        bar.height(),
                    ),
                    3,
                    rgb(166, 215, 255).gamma_multiply(a),
                );
            }
            if watched {
                let above = if pos > 0 && pos < len { 29. } else { 18. };
                let c = pos2(img.left() + 18., img.bottom() - above);
                ui.painter()
                    .circle_filled(c, 11., BLACK.gamma_multiply(0.93 * a));
                icon(ui, "check", c, 15., WHITE.gamma_multiply(a));
            }
        }
        let status = left
            .map(|n| format!("{n} unwatched episodes"))
            .or_else(|| watched.then(|| "Watched".to_owned()));
        let label = [
            title(item),
            date.as_deref().unwrap_or(""),
            &details,
            status.as_deref().unwrap_or(""),
        ]
        .into_iter()
        .filter(|part| !part.is_empty())
        .collect::<Vec<_>>()
        .join(", ");
        let response = catalogue_hit(ui, r, id, &label);
        if response.hovered() {
            ui.painter().rect_stroke(
                img.expand(2.),
                8,
                Stroke::new(2_f32, if ui.visuals().dark_mode { WHITE } else { BLUE }),
                StrokeKind::Outside,
            );
            if ui.is_enabled() && self.page.kind == "home" && matches!(self.dialog, Dialog::Closed) {
                let now = elapsed(ui.ctx());
                let id = string(&item["id"]);
                if self.hover.as_ref().is_none_or(|(last, _)| last != id) {
                    self.hover = Some((id.to_owned(), now));
                } else if self
                    .hover
                    .as_ref()
                    .is_some_and(|(_, since)| now - since >= 0.16)
                    && self.preview["id"] != id
                {
                    self.preview = item.clone();
                }
                self.last_hover = now;
            }
        }
        // Windows UI Automation exposes Invoke, but not AccessKit's ShowContextMenu.
        // Give scan mode its own action without adding a second Tab stop per card.
        let more = response.id.with("more");
        ui.ctx().accesskit_node_builder(more, |node| {
            node.set_role(accesskit::Role::Button);
            node.set_label(format!("More actions for {label}"));
            node.add_action(accesskit::Action::Click);
        });
        if ui.is_enabled()
            && (response.secondary_clicked()
                || ui.input(|i| i.has_accesskit_action_request(more, accesskit::Action::Click))
                || response.has_focus() && ui.input_mut(|i| i.consume_key(Modifiers::SHIFT, Key::F10)))
        {
            self.dialog = Dialog::More(item.clone());
        } else if response.clicked() {
            self.open(host, item);
        }
        Some(response)
    }
    fn cards(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        items: &[Value],
        wide: bool,
        list: bool,
        shelf: Option<(&str, &str)>,
        poster_width: Option<f32>,
    ) {
        let width = ui.available_width();
        let count = if let Some(w) = poster_width {
            ((width + 15.) / (w + 15.)).floor().max(1.) as usize
        } else if list {
            1
        } else {
            ((width + 15.) / if wide { 244. } else { 163. })
                .round()
                .max(2.) as usize
        };
        let w = poster_width.unwrap_or_else(|| (width + 15.) / count as f32 - 15.);
        let h = if list {
            74.
        } else {
            w * if wide { 0.5625 } else if poster_width.is_some() { 1.6 } else { 1.5 } + 49.
        };
        let mut start = 0;
        let loading = self.page.data.is_null() && self.pending;
        let mut len = if loading { count * 2 } else { items.len() };
        if let Some((key, name)) = shelf {
            let (row, _) = ui.allocate_exact_size(vec2(width, 60.), Sense::hover());
            let heading_rect = bounds(row.left(), row.top() + 6., width - 78., 48.);
            text_line(ui, heading_rect, name, heading(21.), fg(ui));
            let label = ui
                .painter()
                .layout_no_wrap(name.into(), heading(21.), fg(ui));
            if matches!(key, "resume" | "next_up" | "watchlist" | "recent") {
                icon(
                    ui,
                    "chevron",
                    heading_rect.left_center() + vec2(label.size().x + 13., 0.),
                    15.,
                    subtle(ui),
                );
                if catalogue_hit(ui, heading_rect, key, name).clicked() {
                    self.navigate(host, Page::new(key, name));
                    return;
                }
            }
            let id = ui.id().with(key);
            let step = if list { 3 } else { count };
            start = ui
                .data(|d| d.get_temp::<usize>(id))
                .unwrap_or(0)
                .min(len.saturating_sub(step));
            for forward in [false, true] {
                let rect = bounds(
                    row.right() - if forward { 28. } else { 62. },
                    row.top() + 16.,
                    28.,
                    28.,
                );
                let enabled = if forward {
                    start + step < len
                } else {
                    start > 0
                };
                let direction = if forward { "Next" } else { "Previous" };
                let label = format!("{direction} titles in {name}");
                let color = if enabled {
                    fg(ui)
                } else {
                    subtle(ui).gamma_multiply(0.35)
                };
                ui.painter().circle_filled(rect.center(), 13., soft(ui));
                let dx = if forward { 2. } else { -2. };
                let c = rect.center();
                ui.painter().add(Shape::line(
                    vec![c - vec2(dx, 4.), c + vec2(dx, 0.), c - vec2(dx, -4.)],
                    Stroke::new(1.3_f32, color),
                ));
                if enabled {
                    let response = catalogue_hit(ui, rect, (key, direction), &label);
                    if !response.clicked() {
                        continue;
                    }
                    start = if forward {
                        (start + step).min(len.saturating_sub(step))
                    } else {
                        start.saturating_sub(step)
                    };
                    ui.data_mut(|d| d.insert_temp(id, start));
                    if response.has_focus()
                        && (if forward {
                            start + step >= len
                        } else {
                            start == 0
                        })
                    {
                        // The focused arrow will no longer be present at this end of the shelf.
                        let other = if forward { "Previous" } else { "Next" };
                        ui.memory_mut(|m| m.request_focus(ui.make_persistent_id((key, other))));
                    }
                }
            }
            len = len.min(start + step);
        }
        if len == 0 {
            let (r, _) = ui.allocate_exact_size(
                vec2(width, if shelf.is_some() { h } else { 60. }),
                Sense::hover(),
            );
            let label = match shelf.map(|s| s.0).unwrap_or(&self.page.kind) {
                "resume" => "Nothing in progress",
                "search" => "No matches",
                _ => "No titles here",
            };
            if self.page.kind == "search" {
                text_line(ui, r, label, FontId::proportional(15.), subtle(ui));
            } else {
                style::read_line(ui, r, label, FontId::proportional(15.), subtle(ui));
            }
        }
        for first in (start..len).step_by(count) {
            let (row, _) = ui.allocate_exact_size(vec2(width, h), Sense::hover());
            if shelf.is_none() && !ui.is_rect_visible(row.expand(h)) {
                ui.add_space(14.);
                continue;
            }
            for i in first..(first + count).min(len) {
                let r = bounds(row.left() + (i - first) as f32 * (w + 15.), row.top(), w, h);
                let card = self.card(
                    ui,
                    host,
                    items.get(i).unwrap_or(&Value::Null),
                    r,
                    (wide, list, poster_width.is_some()),
                    if shelf.is_none() || list {
                        None
                    } else if i == start && start > 0 {
                        Some(false)
                    } else if i + 1 == len && len < items.len() {
                        Some(true)
                    } else {
                        None
                    },
                );
                if self.focus_content
                    && !self.pending
                    && shelf.is_none()
                    && self.page.kind != "details"
                    && i == (self.page.offset as usize).min(len - 1)
                    && let Some(card) = card
                {
                    self.focus_content = false;
                    card.request_focus();
                    card.scroll_to_me(None);
                }
            }
            if shelf.is_none() {
                ui.add_space(14.);
            }
        }
    }
    fn hero_image(&mut self, ui: &Ui, host: &mut Host, r: Rect, item: &Value, active: bool) {
        self.photos.paint(ui, host, item, r, true);
        let mut mesh = Mesh::default();
        for (at, opacity) in [
            (r.left_top(), 100),
            (r.right_top(), 5),
            (r.right_bottom(), 105),
            (r.left_bottom(), 235),
        ] {
            mesh.colored_vertex(at, Color32::from_black_alpha(opacity));
        }
        mesh.add_triangle(0, 1, 2);
        mesh.add_triangle(2, 3, 0);
        ui.painter().add(Shape::mesh(mesh));
        let line = bounds(r.left() + 24., r.bottom() - 178., r.width() - 47., 64.);
        let logo = self.photos.title_logo(
            ui,
            host,
            item,
            bounds(
                line.left(),
                line.bottom() - 104.,
                (r.width() * 0.65).min(414.),
                104.,
            ),
        );
        let draw_text = if active { style::read_line } else { text_line };
        draw_text(
            ui,
            line,
            title(item),
            heading((r.width() * 0.067).clamp(31., 52.)),
            WHITE.gamma_multiply(1. - logo),
        );
        draw_text(
            ui,
            bounds(line.left(), r.bottom() - 109., line.width(), 32.),
            &metadata(item),
            FontId::proportional(16.),
            WHITE,
        );
    }
    fn channel_shelf(&mut self, ui: &mut Ui, host: &mut Host, title: &str, channels: &[Value]) {
        if channels.is_empty() {
            return;
        }
        ui.heading(title);
        ScrollArea::horizontal()
            .id_salt("home-channels")
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    for channel in channels {
                        let id = string(&channel["id"]);
                        if id.is_empty() {
                            continue;
                        }
                        let name = string(&channel["name"]);
                        let number = string(&channel["number"]);
                        let label = if number.is_empty() {
                            name.to_owned()
                        } else {
                            format!("{number} · {name}")
                        };
                        ui.push_id(id, |ui| {
                            let response = ui.add_sized([210., 110.], Button::new(&label));
                            style::name(&response, &format!("Watch {label} live"));
                            let more = response.id.with("more");
                            ui.ctx().accesskit_node_builder(more, |node| {
                                node.set_role(accesskit::Role::Button);
                                node.set_label(format!("More actions for {label}"));
                                node.add_action(accesskit::Action::Click);
                            });
                            if ui.is_enabled()
                                && (ui.input(|i| i.has_accesskit_action_request(more, accesskit::Action::Click))
                                    || response.has_focus()
                                        && ui.input_mut(|i| i.consume_key(Modifiers::SHIFT, Key::F10)))
                            {
                                Popup::open_id(ui.ctx(), Popup::default_response_id(&response));
                            }
                            response.context_menu(|ui| {
                                if ui.button("Unpin").clicked() {
                                    host.send(
                                        json!({"action":"set_channel_pin","id":id,"pinned":false}),
                                    );
                                    ui.close();
                                }
                            });
                            if response.clicked() {
                                host.send(json!({"action":"tune","pin":id}));
                            }
                        });
                    }
                });
            });
    }
    pub(super) fn home(&mut self, ui: &mut Ui, host: &mut Host, prefs: &Preferences) {
        let data = self.home.clone();
        let column = array(&data["rows"]).iter().find(|row| {
            ui.available_width() >= 820.
                && row["id"] == "next_up"
                && !array(&row["items"]).is_empty()
                && row["failed"] != true
        });
        if let Some(row) = column {
            let mut left = ui.available_rect_before_wrap();
            left.max.x -= 284.;
            let mut right = left;
            right.min.x = left.right() + 24.;
            right.max.x = right.left() + 260.;
            let mut shelves = at(ui, left, "home-shelves");
            self.home_shelves(&mut shelves, host, prefs, &data, true);
            let mut next = at(ui, right, "home-next");
            let (_, header) = next.allocate_space(vec2(260., 44.));
            text_line(&next, header, "Up Next", heading(21.), fg(&next));
            if catalogue_hit(&mut next, header, "next_up", "Up Next").clicked() {
                self.navigate(host, Page::new("next_up", "Up Next"));
            }
            for item in array(&row["items"]) {
                let (_, rect) = next.allocate_space(vec2(260., 173.));
                self.card(&mut next, host, item, rect, (true, false, false), None);
                next.add_space(14.);
            }
            ui.advance_cursor_after_rect(shelves.min_rect().union(next.min_rect()));
        } else {
            self.home_shelves(ui, host, prefs, &data, false);
        }
    }
    fn home_shelves(&mut self, ui: &mut Ui, host: &mut Host, prefs: &Preferences, data: &Value, column: bool) {
        let mut slides = vec![];
        for item in ["resume", "next_up", "recent"]
            .into_iter()
            .flat_map(|k| array(&data[k]))
        {
            if !slides.iter().any(|prev: &&Value| prev["id"] == item["id"]) {
                slides.push(item);
            }
            if slides.len() == 5 {
                break;
            }
        }
        let width = ui.available_width();
        let w = width;
        let h = (w * 0.395).clamp(265., 368.);
        let (row, _) = ui.allocate_exact_size(vec2(width, h), Sense::hover());
        let r = bounds(row.left(), row.top(), w, h);
        ui.painter().rect_filled(r, 8, soft(ui));
        if !slides.is_empty() {
            let focus_id = ui.make_persistent_id("home-feature-focus");
            let focused = ui.data(|d| d.get_temp::<bool>(focus_id)).unwrap_or(false);
            self.hero %= slides.len();
            let now = elapsed(ui.ctx());
            if now - self.last_hover > 0.15 {
                self.hover = None;
            }
            let over_banner = ui.rect_contains_pointer(r);
            if !self.preview.is_null() && !over_banner && !focused && now - self.last_hover >= 4. {
                self.preview = Value::Null;
            }
            if ui.is_enabled()
                && slides.len() > 1
                && !prefs.reduced
                && !self.paused
                && self.preview.is_null()
                && now - self.slide >= 8.
                && !over_banner
                && !focused
                && matches!(self.dialog, Dialog::Closed)
            {
                self.hero = (self.hero + 1) % slides.len();
            }
            let preview = self.preview.clone();
            let item = if preview.is_null() {
                slides[self.hero]
            } else {
                &preview
            };
            if self.previous["id"] != item["id"] {
                self.slide = now;
                self.fading = std::mem::replace(&mut self.previous, item.clone());
            }
            let a = if prefs.reduced {
                1.
            } else {
                fade(ui.ctx(), self.slide, 0.48)
            };
            if a < 1. && !self.fading.is_null() {
                self.hero_image(ui, host, r, &self.fading.clone(), false);
            }
            let hero = &mut at(ui, r, "feature");
            hero.multiply_opacity(a);
            self.hero_image(hero, host, r, item, true);
            let mut focused = false;
            if item["kind"] == "Episode"
                && let Some(series) = item["series"].as_str()
            {
                let link = bounds(
                    r.left() + 24.,
                    r.bottom() - 212.,
                    (r.width() - 48.).min(465.),
                    99.,
                );
                let resp = catalogue_hit(
                    hero,
                    link,
                    "series-link",
                    &format!("All episodes of {}", title(item)),
                );
                focused |= resp.has_focus();
                hero.painter().text(
                    link.right_bottom() - vec2(12., 14.),
                    Align2::RIGHT_BOTTOM,
                    "↗",
                    heading(20.),
                    if resp.hovered() { SKY } else { WHITE },
                );
                if resp.clicked() {
                    self.navigate(
                        host,
                        Page::item("episodes", &json!({"id":series,"title":title(item)})),
                    );
                    return;
                }
            }
            if ui.is_enabled() && slides.len() > 1 && !prefs.reduced && !self.paused && now - self.slide > 2. {
                self.photos
                    .preload(ui, host, slides[(self.hero + 1) % slides.len()], r.size());
            }
            let y = r.bottom() - 60.;
            let x = r.left() + 24.;
            let listed = self.listed(item);
            let bookmark = if listed { "check" } else { "add" };
            for (index, (name, icon_name, dx, bw)) in [
                (
                    if number(&item["resume"]) > 0 {
                        "Resume"
                    } else {
                        "Play"
                    },
                    "play",
                    0.,
                    111.,
                ),
                ("Details", "info", 120., 105.),
                ("Watchlist", bookmark, 234., 38.),
                ("More", "more", 281., 38.),
            ]
            .into_iter()
            .enumerate()
            {
                if dx + bw > w - 32. {
                    break;
                }
                let b = bounds(x + dx, y, bw, 38.);
                let action = match index {
                    2 if listed => "Remove from Watchlist",
                    2 => "Add to Watchlist",
                    3 => "More actions for",
                    _ => name,
                };
                let resp = catalogue_hit(
                    hero,
                    b,
                    ("feature-action", index),
                    &format!("{action}: {}", title(item)),
                );
                if index == 2 {
                    style::selected(&resp, listed);
                }
                focused |= resp.has_focus();
                let color = if index == 0 { INK } else { WHITE };
                hero.painter().rect_filled(
                    b,
                    5,
                    if index == 0 {
                        WHITE
                    } else {
                        Color32::from_white_alpha(if resp.hovered() { 80 } else { 42 })
                    },
                );
                icon(
                    hero,
                    icon_name,
                    pos2(b.left() + if index < 2 { 25. } else { 19. }, b.center().y),
                    17.,
                    color,
                );
                if index < 2 {
                    text_line(
                        hero,
                        bounds(b.left() + 38., y, bw - 39., 38.),
                        name,
                        heading(15.),
                        color,
                    );
                }
                if resp.clicked() {
                    match index {
                        0 => self.play(host, item, None),
                        1 => self.open(host, item),
                        2 => self.watch(host, item),
                        _ => self.dialog = Dialog::More(item.clone()),
                    }
                }
            }
            if slides.len() > 1 {
                let y = if w > 525. {
                    r.bottom() - 41.
                } else {
                    r.top() + 25.
                };
                for (index, slide) in slides.iter().enumerate() {
                    let c = pos2(r.right() - 22. - 20. * (slides.len() - index - 1) as f32, y);
                    let active = slide["id"] == item["id"];
                    hero.painter().rect_filled(
                        Rect::from_center_size(c, vec2(if active { 15. } else { 6. }, 6.)),
                        3,
                        WHITE.gamma_multiply(if active { 1. } else { 0.5 }),
                    );
                    let response = catalogue_hit(
                        hero,
                        Rect::from_center_size(c, vec2(20., 30.)),
                        index,
                        &format!(
                            "Featured title {} of {}: {}, {}",
                            index + 1,
                            slides.len(),
                            title(slide),
                            metadata(slide)
                        ),
                    );
                    style::selected(&response, active);
                    focused |= response.has_focus();
                    if response.clicked() {
                        self.preview = Value::Null;
                        self.hero = index;
                    }
                }
                if !prefs.reduced {
                    let rect = bounds(
                        r.right() - 50. - 20. * slides.len() as f32,
                        y - 15.,
                        30.,
                        30.,
                    );
                    let response = catalogue_hit(
                        hero,
                        rect,
                        "feature-rotation",
                        if self.paused {
                            "Resume featured title rotation"
                        } else {
                            "Pause featured title rotation"
                        },
                    );
                    if response.hovered() {
                        hero.painter()
                            .rect_filled(rect, 5, Color32::from_white_alpha(28));
                    }
                    icon(
                        hero,
                        if self.paused { "play" } else { "pause" },
                        rect.center(),
                        rect.height() * 0.55,
                        WHITE,
                    );
                    focused |= response.has_focus();
                    if response.on_hover_text("Pause or resume rotation").clicked() {
                        self.paused = !self.paused;
                    }
                }
            }
            ui.data_mut(|d| d.insert_temp(focus_id, focused));
        } else if !self.pending {
            style::read_line(
                ui,
                r.shrink(24.),
                "No titles available",
                heading(25.),
                fg(ui),
            );
        }
        let poster_width = self.home_poster_size(ui, host);
        for shelf in array(&data["rows"]) {
            let key = string(&shelf["id"]);
            if column && key == "next_up" {
                continue;
            }
            let label = string(&shelf["title"]);
            if key == "live.channels" {
                self.channel_shelf(ui, host, label, array(&shelf["channels"]));
                continue;
            }
            if shelf["failed"] == true
                && ui
                    .add_enabled(
                        !self.pending,
                        Button::new(format!("{label} couldn't load. Try again")),
                    )
                    .clicked()
            {
                self.refresh(host);
            }
            let items = array(&shelf["items"]);
            if !items.is_empty() {
                let wide = shelf["wide"].as_bool().unwrap_or(matches!(key, "resume" | "next_up"));
                self.cards(
                    ui,
                    host,
                    items,
                    wide,
                    false,
                    Some((key, label)),
                    (!wide).then_some(poster_width),
                );
            }
        }
        let watchlist = array(&data["watchlist"]);
        if !watchlist.is_empty() {
            self.cards(
                ui,
                host,
                watchlist,
                false,
                false,
                Some(("watchlist", "Watchlist")),
                Some(poster_width),
            );
        }
    }
    pub(super) fn results(&mut self, ui: &mut Ui, host: &mut Host, prefs: &mut Preferences) {
        let data = self.page.data.clone();
        if !array(&data["ratings"]).is_empty() {
            title_facts(ui, metadata(&self.page.item), &data["ratings"]);
        }
        if data["hide_spoilers"].is_boolean() {
            let more = title_action(ui, "more", "More actions", false);
            Popup::menu(&more).show(|ui| {
                if spoiler_actions(ui, host, &data) {
                    ui.close();
                    more.request_focus();
                    self.refresh(host);
                }
            });
        }
        extras(ui, host, &data);
        let library = self.page.kind == "children" && self.page.item["kind"] == "Library";
        if self.page.kind == "children" {
            let old = (
                self.page.order,
                self.page.unwatched,
                self.page.downloaded,
                self.page.filters.clone(),
            );
            ui.horizontal_wrapped(|ui| {
                if self.page.item["kind"] == "Season" && !data.is_null() {
                    let episodes: Vec<_> = array(&data["items"]).iter()
                        .filter(|v| v["kind"] == "Episode")
                        .filter_map(|v| v["id"].as_str().map(str::to_owned)).collect();
                    self.season_together.show(ui, host, self.page.id(), &episodes, None);
                }
                let order = SORT[self.page.order].1;
                let viewport = ui.ctx().screen_rect();
                let y = ui.next_widget_position().y;
                let height = (y - viewport.top()).max(viewport.bottom() - y - 32.);
                let sort = ComboBox::from_id_salt("sort")
                    .width(0.)
                    .height(height)
                    .selected_text(order)
                    .show_ui(ui, |ui| {
                        for (index, (order, label)) in SORT.iter().enumerate() {
                            if (library || matches!(*order, "Title" | "Reverse" | "Newest" | "Year"))
                                && choose(ui, self.page.order == index, *label)
                            {
                                self.page.order = index;
                                return true;
                            }
                        }
                        false
                    });
                style::combo_name(&sort, &format!("Sort by: {order}"));
                if sort.inner == Some(true) {
                    sort.response.request_focus();
                }
                if library {
                    if title_action(ui, "settings", "Filters", self.page.filters_open).clicked() {
                        self.page.filters_open = !self.page.filters_open;
                    }
                } else {
                    let filter = if self.page.unwatched { "Unwatched" } else { "All" };
                    let seen = ComboBox::from_id_salt("seen")
                        .width(105.)
                        .selected_text(filter)
                        .show_ui(ui, |ui| {
                            for (unwatched, label) in [(false, "All"), (true, "Unwatched")] {
                                if choose(ui, self.page.unwatched == unwatched, label) {
                                    self.page.unwatched = unwatched;
                                    return true;
                                }
                            }
                            false
                        });
                    style::combo_name(&seen, &format!("Watched filter: {filter}"));
                    if seen.inner == Some(true) {
                        seen.response.request_focus();
                    }
                }
                if library {
                    if !self.page.downloaded && data["library_playback"] == true && !array(&data["items"]).is_empty() {
                        let mut play = json!({"action":"play_queue","kind":"children","id":self.page.id(),"order":SORT[self.page.order].0,"unwatched":self.page.unwatched,"filters":self.page.filters});
                        if self.page.item["series"].is_null()
                            && title_action(ui, "play", "Play these titles", false).clicked()
                        {
                            host.send(play.clone());
                        }
                        play["shuffle"] = json!(true);
                        if title_action(ui, "shuffle", "Shuffle", false).clicked() {
                            host.send(play);
                        }
                    }
                    let view =
                        title_action(ui, if prefs.list { "list" } else { "grid" }, "View", false);
                    style::name(
                        &view,
                        if prefs.list {
                            "View: List"
                        } else {
                            "View: Grid"
                        },
                    );
                    let menu = Popup::menu(&view).show(|ui| {
                        ui.set_min_width(140.);
                        for (list, label) in [(false, "Grid"), (true, "List")] {
                            if choose(ui, prefs.list == list, label) {
                                prefs.list = list;
                                return true;
                            }
                        }
                        false
                    });
                    if menu.is_some_and(|menu| menu.inner) {
                        view.request_focus();
                    }
                    let more = title_action(ui, "more", "More actions", false);
                    style::name(&more, "More library actions");
                    Popup::menu(&more).show(|ui| {
                        ui.set_min_width(160.);
                        let key = host.shortcuts().label("refresh").unwrap_or_default();
                        if ui.add(Button::new("Refresh").shortcut_text(key)).clicked() {
                            ui.close();
                            more.request_focus();
                            self.refresh(host);
                        }
                        if ui.button("Library settings").clicked() {
                            ui.close();
                            self.library = self.page.id().into();
                            self.load_profile(host, None);
                            self.dialog = Dialog::Libraries;
                        }
                        if !self.page.downloaded && self.home["navigation_scope"].is_string() && (self.page.unwatched || self.page.filters["hdr"] == true
                            || ["genre", "year", "resolution", "collection", "duration", "status"].iter().any(|key| !self.page.filters[*key].is_null()))
                            && ui.button("Pin this view to Home").clicked()
                        {
                            host.send(json!({"action":"pin_home_view","scope":self.home["navigation_scope"],"id":self.page.id(),"order":SORT[self.page.order].0,"unwatched":self.page.unwatched,"filters":self.page.filters}));
                            ui.close();
                        }
                    });
                } else {
                    if ui.add(primary("Play")).clicked() {
                        self.play(host, &self.page.item, None);
                    }
                    if ui.button("Download").clicked() {
                        self.plan_download(host, self.page.item["id"].clone());
                    }
                    if matches!(string(&self.page.item["kind"]), "Playlist" | "Collection") {
                        ui.menu_button("More actions", |ui| {
                            if ui.button("Shuffle").clicked() {
                                host.send(json!({"action":"play_queue","id":self.page.id(),"shuffle":true}));
                                ui.close();
                            }
                            let collection = self.page.item["kind"] == "Collection";
                            if (!collection || self.collection_editable) && ui.button(if collection { "Edit collection" } else { "Edit playlist" }).clicked() {
                                let id = self.page.id();
                                host.send(json!({"action":"playlist_entries","id":id,"request":{"page":self.request,"id":id}}));
                                ui.close();
                            }
                        });
                    }
                    if self.page.item["kind"] == "Series" && self.collection_editable && ui.button("Add to collection").clicked() {
                        let id = self.page.id();
                        host.send(json!({"action":"playlist_choices","id":id,"collection":true,"request":{"page":self.request,"id":id}}));
                    }
                }
            });
            if old.0 != self.page.order && self.page.item["kind"] == "Library" {
                self.navigation.set_sort(self.page.id(), self.page.order);
            }
            if library && self.page.filters_open {
                ui.add_space(8.);
                ui.horizontal_wrapped(|ui| {
                    ui.spacing_mut().item_spacing.y = 8.;
                    let width = 146.;
                    for (key, label) in [
                        ("genre", "Genre"),
                        ("year", "Year"),
                        ("resolution", "Resolution"),
                        ("collection", "Collection"),
                    ] {
                        if ui.available_size_before_wrap().x < width { ui.end_row(); }
                        let choices = array(&self.page.facet_choices[key]);
                        let filter = &self.page.filters[key];
                        let selected = filter
                            .as_str()
                            .map(str::to_owned)
                            .or_else(|| filter.as_u64().map(|year| year.to_string()));
                        let change = ui
                            .add_enabled_ui(!choices.is_empty(), |ui| {
                                let combo = ComboBox::from_id_salt(key)
                                    .width(width)
                                    .truncate()
                                    .selected_text(selected.as_deref().unwrap_or(label))
                                    .show_ui(ui, |ui| {
                                        if choose(ui, selected.is_none(), "Any") {
                                            return Some(Value::Null);
                                        }
                                        for value in choices.iter().filter_map(Value::as_str) {
                                            if choose(ui, selected.as_deref() == Some(value), value)
                                            {
                                                return Some(if key == "year" {
                                                    json!(value.parse::<u16>().ok())
                                                } else {
                                                    json!(value)
                                                });
                                            }
                                        }
                                        None
                                    });
                                style::combo_name(
                                    &combo,
                                    &format!("{label}: {}", selected.as_deref().unwrap_or("Any")),
                                );
                                if combo.inner.as_ref().is_some_and(Option::is_some) {
                                    combo.response.request_focus();
                                }
                                combo.inner.flatten()
                            })
                            .inner;
                        if let Some(value) = change {
                            self.page.filters[key] = value;
                        }
                    }
                    for (key, caption, choices) in [
                        ("duration", "Duration", DURATION),
                        ("status", "Watch status", STATUS),
                    ] {
                        let shows = !self.page.item["series"].is_null();
                        if shows && key == "duration" { continue; }
                        if ui.available_size_before_wrap().x < width { ui.end_row(); }
                        let current = if key == "status" && self.page.downloaded {
                            "downloaded"
                        } else if key == "status" && self.page.unwatched {
                            "unwatched"
                        } else {
                            string(&self.page.filters[key])
                        };
                        let label = choices.iter().find(|v| v.0 == current).map_or(caption, |v| v.1);
                        let combo = ComboBox::from_id_salt(key).width(width).truncate().selected_text(label).show_ui(ui, |ui| {
                            for (value, name) in std::iter::once(("", "All")).chain(choices.iter().copied()) {
                                if shows && value == "progress" { continue; }
                                if choose(ui, current == value, name) {
                                    return Some(value);
                                }
                            }
                            None
                        });
                        style::combo_name(&combo, &format!("{caption}: {label}"));
                        if let Some(value) = combo.inner.flatten() {
                            if key == "status" {
                                self.page.unwatched = value == "unwatched";
                                self.page.downloaded = value == "downloaded";
                            }
                            self.page.filters[key] = if matches!(value, "" | "unwatched" | "downloaded") { Value::Null } else { json!(value) };
                            combo.response.request_focus();
                        }
                    }
                    let mut hdr = self.page.filters["hdr"] == true;
                    if ui.checkbox(&mut hdr, "HDR").changed() {
                        self.page.filters["hdr"] = json!(hdr);
                    }
                    if self.page.facet_choices == false && ui.button("Retry filters").clicked() {
                        self.request_facets(host);
                    }
                    if title_action(ui, "undo", "Clear filters", false).clicked() {
                        self.page.unwatched = false;
                        self.page.downloaded = false;
                        self.page.filters = Value::Null;
                    }
                    if title_action(ui, "close-player", "Close filters", false).clicked() {
                        self.page.filters_open = false;
                    }
                });
            }
            if old
                != (
                    self.page.order,
                    self.page.unwatched,
                    self.page.downloaded,
                    self.page.filters.clone(),
                )
            {
                self.page.offset = 0;
                self.page.scroll = 0.;
                self.page.data = Arc::default();
                self.refresh(host);
                return;
            }
            ui.add_space(19.);
        }
        let groups = array(&data["groups"]);
        for (kind, label) in [
            ("person_search", "People"),
            ("collection", "Collections & Playlists"),
            ("genre", "Genres"),
        ] {
            let mut matches = groups.iter().filter(|g| g["kind"] == kind).peekable();
            if matches.peek().is_none() {
                continue;
            }
            ui.heading(label);
            ui.horizontal_wrapped(|ui| {
                for group in matches {
                    let response = ui.button(string(&group["title"]));
                    if !self.pending && std::mem::take(&mut self.focus_content) {
                        response.request_focus();
                        response.scroll_to_me(None);
                    }
                    if response.clicked() {
                        self.navigate(
                            host,
                            if kind == "collection" {
                                Page::item("children", &group["item"])
                            } else {
                                Page::item(kind, group)
                            },
                        );
                        break;
                    }
                }
            });
            ui.add_space(19.);
        }
        let items = array(&data["items"]);
        let downloaded;
        let items = if library && self.page.downloaded {
            let ids = ready_ids(array(&self.downloads));
            downloaded = items.iter().filter(|item| ids.contains(string(&item["id"]))).cloned().collect::<Vec<_>>();
            downloaded.as_slice()
        } else { items };
        if groups.is_empty() || !items.is_empty() {
            self.cards(
                ui,
                host,
                items,
                matches!(self.page.kind.as_str(), "resume" | "next_up" | "episodes"),
                // Only a library has a View button, so only a library can be a list.
                library && prefs.list,
                None,
                None,
            );
        }
        if !self.pending
            && let Some(next) = data["next"].as_u64()
            && next > self.page.offset
            && (if library {
                ui.cursor().top() <= ui.clip_rect().bottom() + 320.
            } else {
                let more = ui.button("More");
                style::name(&more, "Load more titles");
                if more.gained_focus() {
                    more.scroll_to_me(None);
                }
                more.clicked()
            })
        {
            self.focus_content = reading(ui.ctx());
            self.page.offset = next;
            self.refresh(host);
        }
        if library && self.pending && self.page.offset > 0 {
            ui.label("Loading titles…");
        } else if library
            && self.page.offset > 0
            && self.page.data["next"].as_u64() == Some(self.page.offset)
            && ui.button("Couldn't load more titles. Try again").clicked()
        {
            self.refresh(host);
        }
    }
    // The title page's … menu: whatever the row had no room for, then the rest.
    // Returns whether the menu should close.
    pub(super) fn title_menu(&mut self, ui: &mut Ui, host: &mut Host, item: &Value) -> bool {
        if spoiler_actions(ui, host, &self.page.data.clone()) {
            self.refresh(host);
            return true;
        }
        let versions = array(&self.page.data["versions"]);
        let available = versions.iter().any(|v| v["playable"] != false);
        let resume = available && number(&item["resume"]) > 0;
        let watched = item["watched"] == true;
        let listed = self.listed(item);
        let mut slot = 0;
        let mut hidden = |shown: bool| {
            slot += usize::from(shown);
            shown && slot > self.title_row
        };
        if hidden(resume) && ui.button("Start over").clicked() {
            self.play(host, item, Some(0));
            return true;
        }
        let label = if watched {
            "Mark unwatched"
        } else {
            "Mark watched"
        };
        if hidden(true) {
            let response = ui.button(label);
            style::selected(&response, watched);
            if response.clicked() {
                host.send(json!({"action":"watched","id":item["id"],"value":!watched}));
                return true;
            }
        }
        let label = if listed {
            "Remove from Watchlist"
        } else {
            "Add to Watchlist"
        };
        if hidden(true) {
            let response = ui.button(label);
            style::selected(&response, listed);
            if response.clicked() {
                self.watch(host, item);
                return true;
            }
        }
        if hidden(available) && ui.button("Download").clicked() {
            self.plan_download(host, item["id"].clone());
        }
        if matches!(string(&item["kind"]), "Movie" | "Series")
            && let Some(listed) = self.page.data["plex_watchlisted"].as_bool()
            && ui
                .button(if listed {
                    "Remove from Plex Watchlist"
                } else {
                    "Add to Plex Watchlist"
                })
                .clicked()
        {
            host.send(json!({"action":"plex_watchlist","id":item["id"],"value":!listed}));
            return true;
        }
        if matches!(string(&item["kind"]), "Movie" | "Episode" | "Series")
            && ui.button("Add to playlist").clicked()
        {
            let id = &item["id"];
            host.send(json!({"action":"playlist_choices","id":id,"request":{"page":self.request,"id":id}}));
            return true;
        }
        if matches!(string(&item["kind"]), "Movie" | "Series")
            && self.collection_editable
            && item["id"] == self.page.item["id"]
            && ui.button("Add to collection").clicked()
        {
            let id = &item["id"];
            host.send(json!({"action":"playlist_choices","id":id,"collection":true,"request":{"page":self.request,"id":id}}));
            return true;
        }
        if ui.button("Watch Together").clicked() {
            self.navigate(host, Page::new("together", "Watch Together"));
            return true;
        }
        if available
            && matches!(string(&item["kind"]), "Movie" | "Episode")
            && ui.button("Find subtitles").clicked()
        {
            let id = &item["id"];
            host.send(json!({"action":"play","id":id,"version":self.page.chosen_copy(id),"find_subtitles":true}));
            return true;
        }
        if self.can_remove_resume(item) && ui.button("Remove from Continue Watching").clicked() {
            host.send(json!({"action":"remove_resume","id":item["id"]}));
            return true;
        }
        if self.viewer["provider"] == "Jellyfin" {
            let favorite = item["favorite"] == true;
            let label = if favorite {
                "Remove from Favourites"
            } else {
                "Add to Favourites"
            };
            let response = ui.button(label);
            style::selected(&response, favorite);
            if response.clicked() {
                host.send(json!({"action":"favorite","id":item["id"],"value":!favorite}));
                return true;
            }
        }
        if item["kind"] == "Episode"
            && let Some(series) = item["series"].as_str()
            && ui.button("All episodes").clicked()
        {
            self.navigate(
                host,
                Page::item("episodes", &json!({"id":series,"title":title(item)})),
            );
            return true;
        }
        if available {
            let response = ui.button("File details");
            style::selected(&response, self.page.file_details);
            if response.clicked() {
                self.page.file_details = true;
                return true;
            }
        }
        false
    }
    pub(super) fn details(&mut self, ui: &mut Ui, host: &mut Host, return_to_cast: bool) {
        let data = self.page.data.clone();
        let mut summary = self.page.item.clone();
        if summary["kind"] == "Episode" {
            summary["spoilers_hidden"] = json!(true);
        }
        let item = if data.is_null() {
            &summary
        } else {
            &data["item"]
        };
        let width = ui.available_width();
        let poster = (width * 0.29).clamp(115., 292.);
        let (r, _) = ui.allocate_exact_size(vec2(width, (poster * 1.5).max(365.)), Sense::hover());
        self.photos.paint(
            ui,
            host,
            item,
            bounds(r.left(), r.top(), poster, poster * 1.5),
            false,
        );
        let x = r.left() + poster + 24.;
        let body = &mut at(
            ui,
            bounds(x, r.top(), r.right() - x, r.height()),
            "description",
        );
        body.spacing_mut().item_spacing.y = 12.;
        title_facts(body, metadata(item), &data["ratings"]);
        let versions = array(&data["versions"]);
        let a = self.alpha(ui);
        if data.is_null() {
            for f in [0.65, 0.4, 1., 0.87, 0.9] {
                let (rect, _) =
                    body.allocate_exact_size(vec2(body.available_width() * f, 22.), Sense::hover());
                body.painter().rect_filled(rect, 4, soft(body));
            }
            return;
        }
        body.multiply_opacity(a);
        let cuts = array(&data["cuts"]);
        if cuts.len() > 1 {
            body.horizontal_wrapped(|ui| {
                for cut in cuts {
                    let label = format!(
                        "{} · {}",
                        string(&cut["title"]),
                        clock(number(&cut["duration"]))
                    );
                    let on = cut["id"] == item["id"];
                    let response = ui.selectable_label(on, label);
                    style::selected(&response, on);
                    if response.clicked() && !on {
                        let mut selected = item.clone();
                        selected["id"] = cut["id"].clone();
                        // A different cut can belong to the other server.
                        selected["library"] = Value::Null;
                        selected["poster"] = Value::Null;
                        selected["resume"] = cut["resume"].clone();
                        selected["duration"] = cut["duration"].clone();
                        self.navigate(host, Page::item("details", &selected));
                    }
                }
            });
        } else if let Some(edition) = data["edition"].as_str() {
            body.label(bold(edition, 18.));
        }
        // Copies that would read the same also show their size.
        let text = |v: &Value| {
            let mut name = copy_name(v);
            if versions.iter().filter(|o| copy_name(o) == name).count() > 1
                && number(&v["size_bytes"]) > 0
            {
                name = format!("{name} · {}", panels::size(&v["size_bytes"]));
            }
            if v["playable"] == false {
                name += " · Unavailable";
            }
            name
        };
        // The host ranks copies. Retain only an explicit choice by ID, never
        // by index: a fresh response can reorder or remove the cached copies.
        let selected = self
            .page
            .chosen_copy(&item["id"])
            .and_then(|id| versions.iter().find(|v| v["id"] == id))
            .or_else(|| versions.iter().find(|v| v["playable"] != false));
        body.horizontal_wrapped(|ui| {
            let resume = number(&item["resume"]) > 0;
            let available = selected.is_some();
            let play = ui.add_enabled(available, primary(if resume { "Resume" } else { "Play" }));
            if std::mem::take(&mut self.focus_content) && available && reading(ui.ctx()) {
                play.request_focus();
            }
            if play.clicked() {
                self.play(host, item, None);
            }
            // Icons that don't fit move into … from the right.
            let cast = self.can_cast_title();
            let reserved = if cast { 92. } else { 46. };
            let room = ((ui.available_width() - reserved) / 46.).max(0.) as usize;
            self.title_row = room;
            let mut slot = 0;
            let mut fits = || {
                slot += 1;
                slot <= room
            };
            if available
                && resume
                && fits()
                && title_action(ui, "start-over", "Start over", false).clicked()
            {
                self.play(host, item, Some(0));
            }
            let watched = item["watched"] == true;
            let label = if watched {
                "Mark unwatched"
            } else {
                "Mark watched"
            };
            if fits() {
                let response = title_action(ui, "watched", label, watched);
                style::selected(&response, watched);
                if response.clicked() {
                    host.send(json!({"action":"watched","id":item["id"],"value":!watched}));
                }
            }
            let listed = self.listed(item);
            let label = if listed {
                "Remove from Watchlist"
            } else {
                "Add to Watchlist"
            };
            if fits() {
                let response = title_action(
                    ui,
                    if listed { "bookmark" } else { "bookmark-add" },
                    label,
                    listed,
                );
                style::selected(&response, listed);
                if response.clicked() {
                    self.watch(host, item);
                }
            }
            if available && fits() && title_action(ui, "download", "Download", false).clicked() {
                self.plan_download(host, item["id"].clone());
            }
            if cast {
                let button = title_action(ui, "cast", "Cast", false);
                ui.ctx().accesskit_node_builder(button.id, |node| {
                    node.set_description("Choose a Cast device");
                });
                if return_to_cast {
                    button.request_focus();
                    button.scroll_to_me(None);
                }
                if button.clicked() {
                    self.cast_opener = Some(CastOpener::Title);
                    self.dialog = Dialog::Cast;
                }
            }
            if title_action(ui, "more", "More actions", false).clicked() {
                self.dialog = Dialog::More(item.clone());
            }
        });
        body.horizontal_wrapped(|ui| {
            if versions.len() > 1 {
                let choice = selected.map_or_else(|| "No playable copy".to_owned(), text);
                let picker = ComboBox::from_id_salt("version")
                    .width(ui.available_width().min(380.))
                    .selected_text(&choice)
                    .show_ui(ui, |ui| {
                        for v in versions {
                            let picked = ui.add_enabled_ui(v["playable"] != false, |ui| {
                                choose(ui, selected == Some(v), text(v))
                            });
                            if picked.inner {
                                self.page.version = v["id"].as_str().map(str::to_owned);
                                return true;
                            }
                        }
                        false
                    });
                style::combo_name(&picker, &format!("Playback copy: {choice}"));
                if picker.inner == Some(true) {
                    picker.response.request_focus();
                }
            } else if let Some(v) = versions.first() {
                ui.label(text(v));
            } else {
                ui.label("No playable copy");
            }
            if let Some(copy) = selected
                && format_badges(ui, copy, self.page.file_details)
            {
                self.page.file_details = !self.page.file_details;
            }
        });
        if self.page.file_details
            && let Some(copy) = selected
        {
            for line in file_details(copy) {
                if !line.is_empty() {
                    body.label(RichText::new(line).color(subtle(body)));
                }
            }
        }
        body.label(
            RichText::new(
                array(&data["genres"])
                    .iter()
                    .map(string)
                    .collect::<Vec<_>>()
                    .join(" · "),
            )
            .color(subtle(body)),
        );
        body.label(string(&data["summary"]));
        ui.add_space((body.min_rect().bottom() - r.bottom()).max(0.) + 18.);
        extras(ui, host, &data);
        let cast = array(&data["cast"]);
        if !cast.is_empty() {
            ui.heading("Cast and crew");
            ui.add_space(15.);
            let scroll = ScrollArea::horizontal().show(ui, |ui| {
                ui.horizontal(|ui| {
                    for actor in cast {
                        let (r, _) = ui.allocate_exact_size(vec2(128., 182.), Sense::hover());
                        let name = string(&actor["name"]);
                        let role = string(&actor["role"]);
                        let label = if role.is_empty() {
                            name.to_owned()
                        } else {
                            format!("{name}, {role}")
                        };
                        let portrait = bounds(r.left(), r.top(), 116., 128.);
                        if ui.is_rect_visible(r) {
                            if actor["portrait"].is_string() {
                                self.photos.paint(ui, host, actor, portrait, false);
                            } else {
                                ui.painter().rect_filled(portrait, 7, soft(ui));
                                icon(ui, "account", portrait.center(), 38., subtle(ui));
                            }
                            text_line(
                                ui,
                                bounds(r.left(), r.top() + 133., 124., 22.),
                                name,
                                heading(14.),
                                fg(ui),
                            );
                            text_line(
                                ui,
                                bounds(r.left(), r.top() + 155., 124., 19.),
                                role,
                                FontId::proportional(13.),
                                subtle(ui),
                            );
                        }
                        if let Some(id) = actor["id"].as_str() {
                            if !hit(ui, r, ("person", id, role), &label).clicked() {
                                continue;
                            }
                            self.navigate(
                                host,
                                Page::item("person", &json!({"id":id,"title":name})),
                            );
                        } else {
                            ui.interact(r, ui.auto_id_with("credit"), Sense::hover())
                                .widget_info(|| {
                                    WidgetInfo::labeled(WidgetType::Label, true, &label)
                                });
                        }
                    }
                })
            });
            edges::scroll(ui, &scroll, 0);
            scroll_names(ui.ctx(), scroll.id, "Cast and crew");
        } else if !array(&data["people"]).is_empty() {
            ui.heading("Cast and crew");
            ui.add_space(12.);
            ui.horizontal_wrapped(|ui| {
                for person in array(&data["people"]) {
                    ui.label(string(person));
                }
            });
        }
    }
}
