use super::*;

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
    if item["watched"] == true {
        parts.push("Watched".into());
    }
    parts.join(" · ")
}

// Sample only the strip with hidden neighbours. Each sample starts five
// points apart at the outside and converges on the original at the inside.
fn shelf_edge(ui: &Ui, r: Rect, tex: &TextureHandle, opacity: f32, right: bool) {
    let ratio = r.aspect_ratio() / (tex.size_vec2().x / tex.size_vec2().y);
    let scale = vec2(ratio.min(1.), (1. / ratio).min(1.)) / r.size();
    let x = if right { r.right() } else { r.left() };
    let inside = x + if right { -52. } else { 52. };
    let mut mesh = Mesh::with_texture(tex.id());
    for i in 0..12 {
        let delta = Vec2::angled(i as f32 * 2.4) * (2. + (i % 4) as f32);
        let n = mesh.vertices.len() as u32;
        for (x, weight) in [(x, 1.), (inside, 0.)] {
            for y in [r.top(), r.bottom()] {
                let pos = pos2(x, y);
                let uv = pos2(0.5, 0.5) + (pos - r.center() + delta * weight) * scale;
                mesh.vertices.push(epaint::Vertex {
                    pos,
                    uv,
                    color: WHITE.gamma_multiply(opacity * weight / (i + 2) as f32),
                });
            }
        }
        mesh.add_triangle(n, n + 1, n + 2);
        mesh.add_triangle(n + 1, n + 3, n + 2);
    }
    ui.painter().add(Shape::mesh(mesh));
    let mut fade = Mesh::default();
    for (x, weight) in [(x, 0.85), (inside, 0.)] {
        for y in [r.top(), r.bottom()] {
            fade.colored_vertex(pos2(x, y), ui.visuals().panel_fill.gamma_multiply(weight));
        }
    }
    fade.add_triangle(0, 1, 2);
    fade.add_triangle(1, 3, 2);
    ui.painter().add(Shape::mesh(fade));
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
        shape: (bool, bool),
        edge: Option<bool>,
    ) {
        let (wide, row) = shape;
        if !ui.is_rect_visible(r) {
            return;
        }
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
        if let Some((tex, alpha)) = self.photos.paint(ui, host, art, img, wide || row)
            && let Some(right) = edge
        {
            shelf_edge(ui, img, &tex, alpha, right);
        }
        if item.is_null() {
            for (rect, f) in [(line, 0.68), (sub, 0.42)] {
                ui.painter()
                    .rect_filled(bounds(x, rect.top() + 5., w * f, 11.), 3, soft(ui));
            }
            return;
        }
        let a = self.alpha(ui);
        text_line(
            ui,
            line,
            title(item),
            heading(15.),
            fg(ui).gamma_multiply(a),
        );
        let subtitle = if SORT[self.page.order].0 == "ReleaseDate"
            && let Some(date) = item["release_date"].as_str()
        {
            chrono::NaiveDate::parse_from_str(date, "%Y-%m-%d")
                .map(|date| date.format("%-d %b %Y").to_string())
                .unwrap_or_else(|_| date.to_string())
        } else {
            metadata(item)
        };
        text_line(
            ui,
            sub,
            &subtitle,
            FontId::proportional(13.),
            subtle(ui).gamma_multiply(a),
        );
        let left = item["unwatched_episodes"].as_u64();
        if let Some(n) = left.filter(|&n| n > 0) {
            let label =
                ui.painter()
                    .layout_no_wrap(n.to_string(), heading(15.), WHITE.gamma_multiply(a));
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
        let label = left.map(|n| format!("{}, {n} unwatched", title(item)));
        let response = hit(
            ui,
            r,
            ui.next_auto_id(),
            label.as_deref().unwrap_or_else(|| title(item)),
        );
        ui.skip_ahead_auto_ids(1);
        if response.hovered() {
            ui.painter().rect_stroke(
                img.expand(2.),
                8,
                Stroke::new(2_f32, if ui.visuals().dark_mode { WHITE } else { BLUE }),
                StrokeKind::Outside,
            );
            if self.page.kind == "home" && matches!(self.dialog, Dialog::Closed) {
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
        if response.secondary_clicked() {
            self.dialog = Dialog::More(item.clone());
        }
        if response.clicked() {
            self.open(host, item);
        }
    }
    fn cards(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        items: &[Value],
        wide: bool,
        list: bool,
        shelf: Option<(&str, &str)>,
    ) {
        let width = ui.available_width();
        let count = if list {
            1
        } else {
            ((width + 15.) / if wide { 244. } else { 163. })
                .round()
                .max(2.) as usize
        };
        let w = (width + 15.) / count as f32 - 15.;
        let h = if list {
            74.
        } else {
            w * if wide { 0.5625 } else { 1.5 } + 49.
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
            icon(
                ui,
                "chevron",
                heading_rect.left_center() + vec2(label.size().x + 13., 0.),
                15.,
                subtle(ui),
            );
            if hit(ui, heading_rect, key, name).clicked() {
                self.navigate(host, Page::new(key, name));
                return;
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
                let label = if forward { "Next" } else { "Previous" };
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
                if enabled && hit(ui, rect, (key, label), label).clicked() {
                    start = if forward {
                        (start + step).min(len.saturating_sub(step))
                    } else {
                        start.saturating_sub(step)
                    };
                    ui.data_mut(|d| d.insert_temp(id, start));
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
            text_line(ui, r, label, FontId::proportional(15.), subtle(ui));
        }
        for first in (start..len).step_by(count) {
            let (row, _) = ui.allocate_exact_size(vec2(width, h), Sense::hover());
            for i in first..(first + count).min(len) {
                let r = bounds(row.left() + (i - first) as f32 * (w + 15.), row.top(), w, h);
                self.card(
                    ui,
                    host,
                    items.get(i).unwrap_or(&Value::Null),
                    r,
                    (wide, list),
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
            }
            if shelf.is_none() {
                ui.add_space(14.);
            }
        }
    }
    fn hero_image(&mut self, ui: &Ui, host: &mut Host, r: Rect, item: &Value) {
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
        text_line(
            ui,
            line,
            title(item),
            heading((r.width() * 0.067).clamp(31., 52.)),
            WHITE.gamma_multiply(1. - logo),
        );
        text_line(
            ui,
            bounds(line.left(), r.bottom() - 109., line.width(), 32.),
            &metadata(item),
            FontId::proportional(16.),
            WHITE,
        );
    }
    pub(super) fn home(&mut self, ui: &mut Ui, host: &mut Host, prefs: &Preferences) {
        let data = self.home.clone();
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
        let side = width >= 765.;
        let w = if side { width * 0.695 } else { width };
        let h = (w * 0.395).clamp(265., 368.);
        let (row, _) = ui.allocate_exact_size(vec2(width, h), Sense::hover());
        let r = bounds(row.left(), row.top(), w, h);
        ui.painter().rect_filled(r, 8, soft(ui));
        if !slides.is_empty() {
            self.hero %= slides.len();
            let now = elapsed(ui.ctx());
            if now - self.last_hover > 0.15 {
                self.hover = None;
            }
            let over_banner = ui.rect_contains_pointer(r);
            if !self.preview.is_null() && !over_banner && now - self.last_hover >= 4. {
                self.preview = Value::Null;
            }
            if slides.len() > 1
                && !prefs.reduced
                && !self.paused
                && self.preview.is_null()
                && now - self.slide >= 8.
                && !over_banner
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
                self.hero_image(ui, host, r, &self.fading.clone());
            }
            let hero = &mut at(ui, r, "feature");
            hero.multiply_opacity(a);
            self.hero_image(hero, host, r, item);
            if item["kind"] == "Episode"
                && let Some(series) = item["series"].as_str()
            {
                let link = bounds(
                    r.left() + 24.,
                    r.bottom() - 212.,
                    (r.width() - 48.).min(465.),
                    99.,
                );
                let resp = hit(hero, link, "series-link", title(item));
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
            if slides.len() > 1 && !prefs.reduced && !self.paused && now - self.slide > 2. {
                self.photos
                    .preload(ui, host, slides[(self.hero + 1) % slides.len()], r.size());
            }
            let y = r.bottom() - 60.;
            let x = r.left() + 24.;
            let bookmark = if self.listed(item) { "check" } else { "add" };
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
                let resp = hit(hero, b, name, name);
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
                    if hit(
                        hero,
                        Rect::from_center_size(c, vec2(20., 30.)),
                        index,
                        title(slide),
                    )
                    .clicked()
                    {
                        self.preview = Value::Null;
                        self.hero = index;
                    }
                }
                if !prefs.reduced
                    && action_icon(
                        hero,
                        bounds(
                            r.right() - 50. - 20. * slides.len() as f32,
                            y - 15.,
                            30.,
                            30.,
                        ),
                        if self.paused { "play" } else { "pause" },
                        "Pause or resume rotation",
                        WHITE,
                    )
                {
                    self.paused = !self.paused;
                }
            }
        } else if !self.pending {
            text_line(
                ui,
                r.shrink(24.),
                "No titles available",
                heading(25.),
                fg(ui),
            );
        }
        let up = array(&data["next_up"]);
        let right = if side { r.right() + 20. } else { row.left() };
        let top = if side {
            row.top() + 10.
        } else {
            row.bottom() + 12.
        };
        let column = row.right() - right;
        let label = bounds(right, top, column, 39.);
        text_line(ui, label, "Up Next", heading(18.), fg(ui));
        if hit(ui, label, "next_up", "Up Next").clicked() {
            self.navigate(host, Page::new("next_up", "Up Next"));
            return;
        }
        let rows = if side { 3 } else { 1 };
        for i in 0..rows {
            let r = bounds(right, top + 41. + i as f32 * 70., column, 66.);
            if data.is_null() || up.get(i).is_some() {
                self.card(
                    ui,
                    host,
                    up.get(i).unwrap_or(&Value::Null),
                    r,
                    (true, true),
                    None,
                );
            } else if i == 0 {
                text_line(
                    ui,
                    r,
                    "No upcoming episodes",
                    FontId::proportional(14.),
                    subtle(ui).gamma_multiply(self.alpha(ui)),
                );
            }
        }
        if !side {
            ui.add_space(115.);
        }
        self.cards(
            ui,
            host,
            array(&data["resume"]),
            true,
            prefs.list,
            Some(("resume", "Continue Watching")),
        );
        self.cards(
            ui,
            host,
            array(&data["recent"]),
            false,
            prefs.list,
            Some(("recent", "Recently Added")),
        );
    }
    pub(super) fn results(&mut self, ui: &mut Ui, host: &mut Host, prefs: &Preferences) {
        let data = self.page.data.clone();
        if self.page.kind == "children" {
            let old = (self.page.order, self.page.unwatched);
            ui.horizontal_wrapped(|ui| {
                ComboBox::from_id_salt("seen")
                    .width(105.)
                    .selected_text(if self.page.unwatched {
                        "Unwatched"
                    } else {
                        "All"
                    })
                    .show_ui(ui, |ui| {
                        ui.selectable_value(&mut self.page.unwatched, false, "All");
                        ui.selectable_value(&mut self.page.unwatched, true, "Unwatched");
                    });
                ComboBox::from_id_salt("sort")
                    .width(152.)
                    .selected_text(SORT[self.page.order].1)
                    .show_ui(ui, |ui| {
                        for (index, (order, label)) in SORT.iter().enumerate() {
                            if *order != "ReleaseDate" || self.page.item["kind"] == "Library" {
                                ui.selectable_value(&mut self.page.order, index, *label);
                            }
                        }
                    });
                if self.page.item["kind"] == "Library" {
                    if ui.button("Library settings").clicked() {
                        self.library = self.page.id().into();
                        self.load_profile(host, None);
                        self.dialog = Dialog::Libraries;
                    }
                } else {
                    if ui.add(primary("Play")).clicked() {
                        self.play(host, &self.page.item, None);
                    }
                    if ui.button("Download").clicked() {
                        self.plan_download(host, self.page.item["id"].clone());
                    }
                }
            });
            if old.0 != self.page.order && self.page.item["kind"] == "Library" {
                self.navigation.set_sort(self.page.id(), self.page.order);
            }
            if old != (self.page.order, self.page.unwatched) {
                self.page.offset = 0;
                self.refresh(host);
            }
            ui.add_space(19.);
        }
        self.cards(
            ui,
            host,
            array(&data["items"]),
            matches!(self.page.kind.as_str(), "resume" | "next_up" | "episodes"),
            prefs.list,
            None,
        );
        if !self.pending
            && let Some(next) = data["next"].as_u64()
            && next > self.page.offset
            && ui.button("More").clicked()
        {
            self.page.offset = next;
            self.refresh(host);
        }
    }
    pub(super) fn details(&mut self, ui: &mut Ui, host: &mut Host) {
        let data = self.page.data.clone();
        let summary = self.page.item.clone();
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
        body.label(bold(metadata(item), 17.));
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
                    if ui
                        .selectable_label(cut["id"] == item["id"], label)
                        .clicked()
                        && cut["id"] != item["id"]
                    {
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
        let text = |v: &Value| {
            let source = v["provider"]
                .as_str()
                .map(|p| format!("{p} · "))
                .unwrap_or_default();
            let state = if v["playable"] == false {
                " · Unavailable"
            } else {
                ""
            };
            let size = if number(&v["size_bytes"]) > 0 {
                format!(" · {}", panels::size(&v["size_bytes"]))
            } else {
                String::new()
            };
            format!(
                "{source}{}{size} · {}{state}",
                string(&v["label"]),
                clock(number(&v["duration"]))
            )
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
            if ui
                .add_enabled(available, primary(if resume { "Resume" } else { "Play" }))
                .clicked()
            {
                self.play(host, item, None);
            }
            if available && resume && ui.button("Start over").clicked() {
                self.play(host, item, Some(0));
            }
            if available && ui.button("Download").clicked() {
                self.plan_download(host, item["id"].clone());
            }
            if ui.button("More").clicked() {
                self.dialog = Dialog::More(item.clone());
            }
        });
        if versions.len() > 1 {
            ComboBox::from_id_salt("version")
                .width(body.available_width().min(380.))
                .selected_text(selected.map_or_else(|| "No playable copy".to_owned(), text))
                .show_ui(body, |ui| {
                    for v in versions {
                        ui.add_enabled_ui(v["playable"] != false, |ui| {
                            if ui.selectable_label(selected == Some(v), text(v)).clicked() {
                                self.page.version = v["id"].as_str().map(str::to_owned);
                            }
                        });
                    }
                });
        } else if let Some(v) = versions.first() {
            body.label(text(v));
        } else {
            body.label("No playable copy");
        }
        if let Some(copy) = selected {
            let mut formats = Vec::new();
            for field in ["container", "codec"] {
                if let Some(name) = copy[field].as_str() {
                    formats.push(name.to_ascii_uppercase());
                }
            }
            let range = match string(&copy["hdr_format"]) {
                "Sdr" => "SDR",
                "Hdr" => "HDR",
                "Hlg" => "HLG",
                "Hdr10" => "HDR10",
                "Hdr10Plus" => "HDR10+",
                "DolbyVision" => "Dolby Vision",
                _ => "",
            };
            if !range.is_empty() {
                formats.push(
                    if range == "Dolby Vision"
                        && let Some(profile) = copy["dolby_vision_profile"].as_u64()
                    {
                        format!("Dolby Vision P{profile}")
                    } else {
                        range.into()
                    },
                );
            }
            for track in array(&copy["audio"]) {
                let mut fields = Vec::new();
                if let Some(codec) = track["codec"].as_str() {
                    fields.push(codec.to_ascii_uppercase());
                }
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
                let audio = fields.join(" ");
                if !audio.is_empty() && !formats.contains(&audio) {
                    formats.push(audio);
                }
            }
            if !formats.is_empty() {
                body.horizontal_wrapped(|ui| {
                    ui.spacing_mut().item_spacing = vec2(6., 6.);
                    for format in formats {
                        Frame::NONE
                            .corner_radius(8)
                            .inner_margin(Margin::symmetric(9, 4))
                            .fill(soft(ui))
                            .show(ui, |ui| {
                                ui.label(bold(format, 13.));
                            });
                    }
                });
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
        let cast = array(&data["cast"]);
        if !cast.is_empty() {
            ui.heading("Cast and crew");
            ui.add_space(15.);
            ScrollArea::horizontal().show(ui, |ui| {
                ui.horizontal(|ui| {
                    for actor in cast {
                        let (r, _) = ui.allocate_exact_size(vec2(128., 182.), Sense::hover());
                        if !ui.is_rect_visible(r) {
                            continue;
                        }
                        let name = string(&actor["name"]);
                        let portrait = bounds(r.left(), r.top(), 116., 128.);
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
                            string(&actor["role"]),
                            FontId::proportional(13.),
                            subtle(ui),
                        );
                        if let Some(id) = actor["id"].as_str()
                            && hit(ui, r, ("person", id), name).clicked()
                        {
                            self.navigate(
                                host,
                                Page::item("person", &json!({"id":id,"title":name})),
                            );
                        }
                    }
                })
            });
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
