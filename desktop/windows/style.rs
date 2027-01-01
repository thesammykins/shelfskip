use eframe::egui::*;

pub const BLUE: Color32 = Color32::from_rgb(0, 103, 185);
pub const SKY: Color32 = Color32::from_rgb(132, 207, 255);
pub const WHITE: Color32 = Color32::WHITE;
pub const BLACK: Color32 = Color32::from_rgb(22, 23, 25);
pub const INK: Color32 = Color32::from_rgb(26, 31, 39);
pub const FILM: Color32 = Color32::from_rgb(16, 18, 22);
pub const LOGO: &[u8] = include_bytes!("../../assets/launcher/windows/Shelfskip.png");

pub fn setup(ctx: &Context) -> anyhow::Result<()> {
    let mut fonts = FontDefinitions::default();
    let fallback = fonts.families[&FontFamily::Proportional].clone();
    for (name, bytes) in [
        (
            "Cue",
            include_bytes!("../../assets/cue/res/font/shelfskip_cue_400.ttf").as_slice(),
        ),
        (
            "Cue Semibold",
            include_bytes!("../../assets/cue/res/font/shelfskip_cue_600.ttf").as_slice(),
        ),
        (
            "Cue Bold",
            include_bytes!("../../assets/cue/res/font/shelfskip_cue_700.ttf").as_slice(),
        ),
    ] {
        fonts
            .font_data
            .insert(name.into(), FontData::from_static(bytes).into());
        let family = if name == "Cue" {
            FontFamily::Proportional
        } else {
            FontFamily::Name(name.into())
        };
        let mut faces = fallback.clone();
        faces.insert(0, name.to_owned());
        fonts.families.insert(family, faces);
    }
    ctx.set_fonts(fonts);
    ctx.all_styles_mut(|s| {
        let dark = s.visuals.dark_mode;
        let fg = if dark { WHITE } else { BLACK };
        let surface = if dark {
            rgb(36, 36, 38)
        } else {
            rgb(251, 251, 253)
        };
        let control = if dark {
            rgb(51, 53, 58)
        } else {
            rgb(239, 240, 243)
        };
        let over = if dark {
            rgb(64, 66, 73)
        } else {
            rgb(227, 231, 237)
        };
        let key = if dark { SKY } else { BLUE };
        s.spacing.item_spacing = vec2(8., 8.);
        s.spacing.button_padding = vec2(13., 7.);
        s.spacing.interact_size.y = 34.;
        s.spacing.combo_width = 150.;
        s.spacing.scroll = style::ScrollStyle {
            bar_width: 0.,
            floating_width: 0.,
            bar_inner_margin: 0.,
            active_handle_opacity: 0.,
            interact_handle_opacity: 0.,
            active_background_opacity: 0.,
            interact_background_opacity: 0.,
            ..style::ScrollStyle::floating()
        };
        s.text_styles
            .insert(TextStyle::Body, FontId::proportional(15.));
        s.text_styles.insert(TextStyle::Heading, heading(22.));
        s.text_styles
            .insert(TextStyle::Small, FontId::proportional(13.));
        s.text_styles
            .insert(TextStyle::Button, FontId::proportional(15.));
        let v = &mut s.visuals;
        v.window_fill = surface;
        v.panel_fill = surface;
        v.window_corner_radius = 9.into();
        v.window_stroke = Stroke::NONE;
        v.faint_bg_color = control;
        v.extreme_bg_color = if dark { FILM } else { WHITE };
        v.selection.bg_fill = if dark {
            rgb(26, 76, 110)
        } else {
            rgb(198, 226, 249)
        };
        v.selection.stroke = Stroke::new(1.5_f32, key);
        v.hyperlink_color = key;
        for (widget, color) in [
            (&mut v.widgets.noninteractive, control),
            (&mut v.widgets.inactive, control),
            (&mut v.widgets.hovered, over),
            (&mut v.widgets.open, over),
            (&mut v.widgets.active, over),
        ] {
            widget.corner_radius = 5.into();
            widget.fg_stroke = Stroke::new(1.35_f32, fg);
            widget.bg_stroke = Stroke::NONE;
            widget.expansion = 0.;
            widget.bg_fill = color;
            widget.weak_bg_fill = color;
        }
        v.widgets.active.bg_stroke = Stroke::new(1.3_f32, key);
    });
    for (id, bytes) in [
        (
            "cue",
            include_bytes!(concat!(env!("OUT_DIR"), "/cue.png")).as_slice(),
        ),
        ("launcher", LOGO),
    ] {
        let pixels = image::load_from_memory(bytes)?.into_rgba8();
        let texture = ctx.load_texture(
            id,
            ColorImage::from_rgba_unmultiplied(
                [pixels.width() as _, pixels.height() as _],
                &pixels,
            ),
            TextureOptions::LINEAR,
        );
        ctx.data_mut(|d| d.insert_temp(Id::new(id), texture));
    }
    Ok(())
}

pub const fn rgb(r: u8, g: u8, b: u8) -> Color32 {
    Color32::from_rgb(r, g, b)
}
pub fn fg(ui: &Ui) -> Color32 {
    ui.visuals().text_color()
}
pub fn subtle(ui: &Ui) -> Color32 {
    if ui.visuals().dark_mode {
        rgb(188, 193, 202)
    } else {
        rgb(83, 88, 97)
    }
}
pub fn soft(ui: &Ui) -> Color32 {
    ui.visuals().faint_bg_color
}
pub fn key(ui: &Ui) -> Color32 {
    ui.visuals().hyperlink_color
}
pub fn heading(size: f32) -> FontId {
    FontId::new(
        size,
        FontFamily::Name(
            if size >= 24. {
                "Cue Bold"
            } else {
                "Cue Semibold"
            }
            .into(),
        ),
    )
}
pub fn bold(s: impl Into<String>, size: f32) -> RichText {
    RichText::new(s).font(heading(size))
}
pub fn bounds(x: f32, y: f32, w: f32, h: f32) -> Rect {
    Rect::from_min_size(pos2(x, y), vec2(w, h))
}
pub fn at(ui: &mut Ui, r: Rect, id: impl std::hash::Hash) -> Ui {
    ui.new_child(
        UiBuilder::new()
            .id_salt(id)
            .max_rect(r)
            .layout(Layout::top_down(Align::Min)),
    )
}
pub fn primary(label: &str) -> Button<'static> {
    Button::new(bold(label, 15.).color(WHITE))
        .fill(BLUE)
        .min_size(vec2(84., 36.))
}

pub fn reading(ctx: &Context) -> bool {
    ctx.accesskit_node_builder(accesskit_root_id(), |_| ())
        .is_some()
}

// egui 0.32 registers two focusable pointer targets for overflowing content,
// without widget info. Only describe targets the ScrollArea actually created.
pub fn scroll_names(ctx: &Context, id: Id, label: &str) {
    if !reading(ctx) {
        return;
    }
    for (target, role) in [
        (id.with("area"), accesskit::Role::ScrollView),
        (id.with(0_usize), accesskit::Role::ScrollBar),
        (id.with(1_usize), accesskit::Role::ScrollBar),
    ] {
        if let Some(response) = ctx.read_response(target)
            && response.sense.senses_drag()
        {
            ctx.accesskit_node_builder(target, |node| {
                node.set_role(role);
                node.set_label(label);
                node.remove_action(accesskit::Action::Click);
            });
        }
    }
}

pub fn name(response: &Response, label: &str) {
    response
        .ctx
        .accesskit_node_builder(response.id, |node| node.set_label(label));
}

pub fn hold_time(ui: &mut Ui, caption: &str, seconds: &mut u8) {
    ui.horizontal(|ui| {
        let label = ui.label(caption);
        // Slider normally returns just one of these two focus targets.
        let slider = ui.add(Slider::new(seconds, 1..=5).show_value(false));
        let value = ui.add(DragValue::new(seconds).range(1..=5).suffix(" s"));
        for response in [slider, value] {
            name(&response, "Hold time in seconds");
            response.labelled_by(label.id);
        }
    });
}

pub fn selected(response: &Response, active: bool) {
    response.ctx.accesskit_node_builder(response.id, |node| {
        node.set_toggled(if active {
            accesskit::Toggled::True
        } else {
            accesskit::Toggled::False
        });
    });
}

// Keep the last event available for UI Automation to query after the frame
// that raised it. A stable node and unchanged name don't raise another event.
pub fn announce(ctx: &Context, message: impl Into<String>) {
    let id = Id::new((ctx.viewport_id(), "announcement"));
    let until = elapsed(ctx) + 4.;
    let message = message.into();
    ctx.data_mut(|d| d.insert_temp(id, (until, message)));
}

// egui 0.32 builds the popup's scroll bar after the choices callback returns.
// Only visit the current popup: read_response also sees last frame's widgets.
pub fn combo_name<T>(combo: &InnerResponse<Option<T>>, label: &str) {
    let response = &combo.response;
    name(response, label);
    let ctx = &response.ctx;
    if combo.inner.is_some() && reading(ctx) {
        let popup = response.id.with("popup");
        let scroll = popup.with(Id::from("child")).with(Id::new("scroll_area"));
        scroll_names(ctx, scroll, label);
        ctx.accesskit_node_builder(popup.with("move"), |node| {
            node.set_role(accesskit::Role::GenericContainer);
            node.remove_action(accesskit::Action::Click);
            node.remove_action(accesskit::Action::Focus);
        });
    }
}

pub fn announcements(ctx: &Context) {
    let id = Id::new((ctx.viewport_id(), "announcement"));
    if let Some((until, text)) = ctx.data(|d| d.get_temp::<(f64, String)>(id))
        && elapsed(ctx) < until
    {
        ctx.accesskit_node_builder(id, |node| {
            node.set_role(accesskit::Role::Status);
            node.set_live(accesskit::Live::Polite);
            node.set_label(text);
        });
    }
}

// Only for standalone painted text. A button already carries its own name.
pub fn read_line(ui: &Ui, r: Rect, text: &str, font: FontId, color: Color32) {
    if !text.is_empty() && ui.is_rect_visible(r) {
        let id = ui.make_persistent_id(("line", r.min.x.to_bits(), r.min.y.to_bits()));
        ui.ctx().accesskit_node_builder(id, |node| {
            node.set_role(accesskit::Role::Label);
            node.set_value(text);
            node.set_bounds(accesskit::Rect {
                x0: r.left().into(),
                y0: r.top().into(),
                x1: r.right().into(),
                y1: r.bottom().into(),
            });
        });
    }
    text_line(ui, r, text, font, color);
}

pub fn text_line(ui: &Ui, r: Rect, text: &str, font: FontId, color: Color32) {
    let mut job = epaint::text::LayoutJob::simple_singleline(text.into(), font, color);
    job.wrap.max_width = r.width().max(1.);
    job.wrap.max_rows = 1;
    let g = ui.painter().layout_job(job);
    ui.painter()
        .galley(r.left_center() - vec2(0., g.size().y / 2.), g, color);
}
pub fn logo(ui: &Ui, rect: Rect) {
    let image = ui
        .data(|d| d.get_temp::<TextureHandle>(Id::new("launcher")))
        .unwrap();
    Image::new(&image)
        .corner_radius((rect.width() * 0.19) as u8)
        .paint_at(ui, rect);
}
pub fn icon(ui: &Ui, name: &str, pos: Pos2, size: f32, color: Color32) {
    let texture = ui
        .data(|d| d.get_temp::<TextureHandle>(Id::new("cue")))
        .unwrap();
    let index = include_str!(concat!(env!("OUT_DIR"), "/cue.txt"))
        .lines()
        .position(|s| s == name)
        .expect("unknown Cue icon");
    let min = vec2((index % 10 * 80 + 4) as f32, (index / 10 * 80 + 4) as f32);
    let uv = Rect::from_min_max(
        (min / texture.size_vec2()).to_pos2(),
        ((min + Vec2::splat(72.)) / texture.size_vec2()).to_pos2(),
    );
    ui.painter().image(
        texture.id(),
        Rect::from_center_size(pos, Vec2::splat(size)),
        uv,
        color,
    );
}
pub fn hit(ui: &Ui, r: Rect, id: impl std::hash::Hash, label: &str) -> Response {
    let response = ui
        .interact(r, ui.make_persistent_id(id), Sense::click())
        .on_hover_cursor(CursorIcon::PointingHand);
    response.widget_info(|| WidgetInfo::labeled(WidgetType::Button, ui.is_enabled(), label));
    if response.gained_focus() && !ui.clip_rect().contains_rect(r) {
        response.scroll_to_me(None);
    }
    if response.has_focus() {
        ui.painter()
            .rect_stroke(r, 5, Stroke::new(2_f32, key(ui)), StrokeKind::Inside);
    }
    response
}
pub fn action_icon(ui: &Ui, rect: Rect, name: &str, label: &str, color: Color32) -> bool {
    let response = hit(ui, rect, (name, label), label);
    if response.hovered() {
        ui.painter().rect_filled(
            rect,
            5,
            if color == WHITE || ui.visuals().dark_mode {
                Color32::from_white_alpha(28)
            } else {
                Color32::from_black_alpha(18)
            },
        );
    }
    icon(
        ui,
        name,
        rect.center(),
        (rect.height() * 0.55).min(26.),
        color,
    );
    response.on_hover_text(label).clicked()
}
pub fn elapsed(ctx: &Context) -> f64 {
    ctx.input(|i| i.time)
}
pub fn fade(ctx: &Context, start: f64, length: f64) -> f32 {
    let t = ((elapsed(ctx) - start) / length).clamp(0., 1.) as f32;
    if t < 1. {
        ctx.request_repaint();
    }
    t * t * (3. - 2. * t)
}
pub fn clock(ms: u64) -> String {
    let s = ms / 1000;
    if s >= 3600 {
        format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60)
    } else {
        format!("{}:{:02}", s / 60, s % 60)
    }
}
pub fn cover(ui: &Ui, tex: &TextureHandle, r: Rect, radius: u8, opacity: f32) {
    let ratio = r.aspect_ratio() / (tex.size_vec2().x / tex.size_vec2().y);
    let uv = Rect::from_center_size(pos2(0.5, 0.5), vec2(ratio.min(1.), (1. / ratio).min(1.)));
    Image::new(tex)
        .uv(uv)
        .corner_radius(radius)
        .tint(WHITE.gamma_multiply(opacity))
        .paint_at(ui, r);
}
