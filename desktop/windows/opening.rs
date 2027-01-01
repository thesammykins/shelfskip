//! The Windows arrival layer. It watches, but does not own, the Home catalogue
//! or its artwork. A landing can only use a card painted by this frame's Home.
use crate::{
    Host, array,
    art::{self, ArrivalArt, Artwork, Landing},
    caption, string,
    style::*,
};
use eframe::egui::*;
use serde_json::Value;
use std::{
    collections::{HashSet, hash_map::RandomState},
    hash::BuildHasher,
    sync::Arc,
    time::{Duration, Instant},
};
use windows::UI::ViewManagement::{UIColorType, UISettings};

const LIMIT: Duration = Duration::from_secs(15);
const POSTERS: usize = 12;
const JUMP_MS: f32 = 920.;
const DARK: Color32 = rgb(18, 21, 25);

pub type HomeFrame<'a> = (&'a Arc<Value>, &'a mut Artwork, &'a mut Host, ArrivalArt);

struct Reveal {
    since: Instant,
    target: Option<Id>,
}

pub struct Opening {
    launch: Instant,
    connected: Option<Instant>,
    server: String,
    wall: bool,
    listed: Option<Instant>,
    snapshot: Option<Arc<Value>>,
    posters: Vec<Value>,
    reveal: Option<Reveal>,
    accent: Color32,
}

impl Opening {
    pub fn new() -> Self {
        Self {
            launch: Instant::now(),
            connected: None,
            server: String::new(),
            wall: false,
            listed: None,
            snapshot: None,
            posters: Vec::new(),
            reveal: None,
            accent: UISettings::new()
                .and_then(|settings| settings.GetColorValue(UIColorType::AccentLight2))
                .ok()
                .filter(|color| color.A != 0)
                .map_or(rgb(96, 205, 255), |color| rgb(color.R, color.G, color.B)),
        }
    }

    pub fn connected(&mut self, viewer: &Value, fresh: bool) {
        self.connected = Some(Instant::now());
        self.server = string(&viewer["name"]).to_owned();
        self.wall = fresh;
    }

    /// Returns true when the catalogue (or the old restore fallback) should
    /// take over. The caller disarms this immediately on login or errors.
    pub fn show(&mut self, ui: &mut Ui, reduced: bool, home: Option<HomeFrame<'_>>) -> bool {
        let now = Instant::now();
        let age = millis(now - self.launch);
        let capped = now - self.connected.unwrap_or(self.launch) >= LIMIT;
        if capped && self.connected.is_none() {
            ui.ctx().request_repaint();
            return true;
        }
        if ui.ctx().will_discard() {
            return false;
        }
        let window = ui.max_rect();
        let body = Rect::from_min_max(window.min + vec2(0., 46.), window.max);
        if !body.is_positive() {
            return capped;
        }
        let (data, mut source, art) = match home {
            Some((data, photos, host, art)) => (Some(data), Some((photos, host)), art),
            None => (None, None, ArrivalArt::default()),
        };
        let data_ready = data.is_some_and(|data| !data.is_null());
        if let Some(data) = data
            && self.wall
            && !self
                .snapshot
                .as_ref()
                .is_some_and(|old| Arc::ptr_eq(old, data))
        {
            self.posters = wall_posters(data);
            self.snapshot = Some(Arc::clone(data));
        }

        let cards = &art.cards;
        let target = self.reveal.as_ref().and_then(|reveal| reveal.target);
        let landing = target.and_then(|id| cards.iter().find(|card| card.id == id));
        if let Some(reveal) = &mut self.reveal
            && reveal.target.is_some()
            && (landing.is_none() || reduced)
        {
            // A refresh or resize can replace the card mid-flight. Never land
            // on an old texture or an invisible rectangle.
            reveal.target = None;
            reveal.since = now;
        }
        let jump = !reduced && landing.is_some();
        let (time, alpha) = match &self.reveal {
            Some(reveal) => {
                let time = millis(now - reveal.since);
                let length = if jump {
                    JUMP_MS
                } else if reduced {
                    95.
                } else {
                    160.
                };
                let finish = time >= length
                    || (jump
                        && ui.rect_contains_pointer(body)
                        && ui.input(|input| input.pointer.primary_clicked()));
                if finish {
                    ui.ctx().request_repaint();
                    return true;
                }
                (
                    time,
                    1. - smooth(time, if jump { 700. } else { 0. }, length),
                )
            }
            None => (0., 1.),
        };
        let mut scene = at(ui, body, "opening scene");
        scene.set_clip_rect(body.intersect(ui.clip_rect()));
        scene.set_opacity(alpha);
        let p = scene.painter();
        p.rect_filled(body, 0, DARK);
        if !self.wall {
            glow(
                p,
                body.center_top() + vec2(body.width() * 0.08, body.height() * 0.11),
                body.size(),
                rgb(36, 51, 70),
                &[(0., 1.), (0.87, 0.), (1., 0.)],
            );
        }

        let mut wall_done = POSTERS as f32;
        if self.wall {
            let wall_alpha = 1. - smooth(time, 0., 300.);
            if wall_alpha > 0. {
                let mut wall = at(&mut scene, body, "opening posters");
                wall.multiply_opacity(wall_alpha);
                for (index, rect) in wall_cells(body).enumerate() {
                    wall.painter().rect_filled(rect, 8, rgb(32, 36, 42));
                    if let Some((photos, host)) = source.as_mut()
                        && let Some(item) = self.posters.get(index)
                    {
                        wall_done -= 1. - photos.arrival_poster(&wall, host, item, rect);
                    }
                }
                glow(
                    wall.painter(),
                    body.center(),
                    body.size() * vec2(0.52, 0.78),
                    DARK,
                    &[
                        (0., 1.),
                        (0.2, 0.98),
                        (0.46, 0.87),
                        (0.75, 0.5),
                        (1.2, 0.12),
                        (1.5, 0.12),
                    ],
                );
            }
        }

        let (visible, pending) = (art.total, art.pending);
        let progress = (visible - pending) as f32 + if self.wall { wall_done } else { 0. };
        let total = visible + if self.wall { POSTERS } else { 0 };
        let settled = data_ready && pending == 0 && wall_done >= POSTERS as f32;
        let skip_rect =
            Rect::from_center_size(body.center_bottom() - vec2(0., 41.), vec2(88., 36.));
        let mut skip = false;
        if self.reveal.is_none() && self.wall {
            let response = scene
                .interact(skip_rect, scene.id().with("Skip"), Sense::click())
                .on_hover_cursor(CursorIcon::PointingHand);
            response.widget_info(|| WidgetInfo::labeled(WidgetType::Button, true, "Skip"));
            scene.painter().rect_filled(
                skip_rect,
                5,
                if response.hovered() {
                    WHITE
                } else {
                    rgb(240, 241, 245)
                },
            );
            scene.painter().text(
                skip_rect.center(),
                Align2::CENTER_CENTER,
                "Skip",
                heading(15.),
                INK,
            );
            if response.has_focus() {
                scene.painter().rect_stroke(
                    skip_rect,
                    5,
                    Stroke::new(2_f32, self.accent),
                    StrokeKind::Outside,
                );
            }
            skip = response.clicked()
                || scene.input_mut(|input| input.consume_key(Modifiers::NONE, Key::Escape));
        }

        let label = if !data_ready {
            if self.server.is_empty() {
                "Connecting".to_owned()
            } else {
                format!("Connecting to {}", self.server)
            }
        } else if self.wall && !self.server.is_empty() {
            format!("Setting up {}", self.server)
        } else {
            "Opening Home".to_owned()
        };
        let text_size = (body.width() * 0.049).clamp(29., 43.);
        let unit = text_size * 1.46 / 36.;
        let word = scene
            .painter()
            .layout_no_wrap("Shelfskip".into(), heading(text_size), WHITE);
        let y = body.center().y - 29.;
        let x = body.center().x - (36. * unit + 10. + word.size().x) / 2.;
        let anchor = pos2(x + 18. * unit, y);
        let lock_alpha = if jump {
            1. - smooth(time, 0., 108.)
        } else {
            1.
        };
        if lock_alpha > 0. {
            let mut lock = at(&mut scene, body, "opening lockup");
            lock.multiply_opacity(lock_alpha);
            lock.painter().galley(
                pos2(x + 36. * unit + 10., y - word.size().y / 2.),
                word,
                WHITE,
            );
            let meter = Rect::from_center_size(
                pos2(body.center().x, y + 43.),
                vec2((body.width() * 0.25).clamp(164., 210.), 3.),
            );
            let fraction = data_ready.then(|| {
                if total == 0 {
                    1.
                } else {
                    progress / total as f32
                }
            });
            progress_bar(&lock, meter, self.accent, fraction, age, reduced, &label);
            let mut text = epaint::text::LayoutJob::simple_singleline(
                label,
                FontId::proportional(17.),
                rgb(227, 228, 233),
            );
            text.wrap.max_rows = 1;
            text.wrap.max_width = (body.width() - 32.).max(1.);
            let label = lock.painter().layout_job(text);
            lock.painter().galley(
                pos2(body.center().x - label.size().x / 2., y + 56.),
                label,
                WHITE,
            );
        }
        mark(
            &scene,
            body,
            anchor,
            unit,
            self.accent,
            if reduced { None } else { Some(age) },
            time,
            landing.filter(|_| jump),
        );

        let mut titlebar = at(ui, window, "opening caption");
        titlebar.set_opacity(alpha);
        titlebar.painter().rect_filled(
            bounds(0., 0., window.width(), 46.),
            0,
            ui.visuals().panel_fill,
        );
        logo(&titlebar, bounds(12., 11., 24., 24.));
        text_line(
            &titlebar,
            bounds(44., 0., 140., 46.),
            "Shelfskip",
            FontId::proportional(14.),
            fg(ui),
        );
        caption(&titlebar, bounds(0., 0., window.width() - 138., 46.), false);

        let home_ms =
            data_ready.then(|| (now - *self.listed.get_or_insert(now)).as_millis() as u64);
        let elapsed = (now - self.connected.unwrap_or(self.launch)).as_millis() as u64;
        if self.reveal.is_none()
            && shelfskip_desktop::opening_timing::ready(self.wall, elapsed, home_ms, settled, skip)
        {
            let target =
                (!reduced && (!self.wall || elapsed >= 850) && !cards.is_empty()).then(|| {
                    let index = RandomState::new().hash_one(0_u8) % cards.len() as u64;
                    cards[index as usize].id
                });
            self.reveal = Some(Reveal { since: now, target });
        }
        ui.ctx().request_repaint_after(Duration::from_millis(
            if reduced && self.reveal.is_none() {
                45
            } else {
                16
            },
        ));
        false
    }
}

fn wall_posters(data: &Value) -> Vec<Value> {
    let mut seen = HashSet::new();
    array(&data["rows"])
        .iter()
        .flat_map(|row| array(&row["items"]))
        .chain(array(&data["watchlist"]))
        .filter(|item| {
            let (id, _) = art::item_key(item, false);
            !id.is_empty() && seen.insert(id)
        })
        .take(POSTERS)
        .cloned()
        .collect()
}

fn wall_cells(body: Rect) -> impl Iterator<Item = Rect> {
    let columns = if body.width() < 615. { 4 } else { 6 };
    let rows = POSTERS / columns;
    let gap = (body.width() * 0.011).clamp(6., 12.);
    let width = body.width() * 1.02;
    let w = (width - (columns - 1) as f32 * gap) / columns as f32;
    let h = w * 1.5;
    let x = body.center().x - width / 2.;
    let y = body.center().y - (rows as f32 * (h + gap) - gap) / 2.;
    (0..POSTERS).map(move |i| {
        bounds(
            x + (i % columns) as f32 * (w + gap),
            y + (i / columns) as f32 * (h + gap),
            w,
            h,
        )
    })
}

fn progress_bar(
    ui: &Ui,
    r: Rect,
    color: Color32,
    fraction: Option<f32>,
    phase: f32,
    reduced: bool,
    label: &str,
) {
    ui.ctx()
        .accesskit_node_builder(ui.id().with("progress"), |node| {
            node.set_role(accesskit::Role::ProgressIndicator);
            node.set_label(label);
            if let Some(fraction) = fraction {
                node.set_min_numeric_value(0.);
                node.set_max_numeric_value(100.);
                node.set_numeric_value((100. * fraction).round() as f64);
            }
        });
    let p = ui.painter().with_clip_rect(r);
    p.rect_filled(
        Rect::from_center_size(r.center(), vec2(r.width(), 1.)),
        0,
        Color32::from_white_alpha(76),
    );
    let (left, width) = if let Some(fraction) = fraction {
        (0., fraction.clamp(0., 1.))
    } else {
        let pos = if reduced {
            0.5
        } else {
            phase.rem_euclid(1500.) / 1500.
        };
        let width = 0.18 + 0.23 * (std::f32::consts::PI * pos).sin();
        (mix(-width, 1., pos), width)
    };
    p.rect_filled(
        bounds(
            r.left() + r.width() * left,
            r.top(),
            r.width() * width,
            r.height(),
        ),
        2,
        color,
    );
}

fn millis(duration: Duration) -> f32 {
    duration.as_secs_f32() * 1000.
}

fn mix(a: f32, b: f32, t: f32) -> f32 {
    a + (b - a) * t
}

fn smooth(time: f32, start: f32, end: f32) -> f32 {
    let t = ((time - start) / (end - start)).clamp(0., 1.);
    t * t * (3. - 2. * t)
}

fn easing(time: f32, start: f32, end: f32) -> f32 {
    if time <= start {
        return 0.;
    }
    if time >= end {
        return 1.;
    }
    let x = (time - start) / (end - start);
    let (mut l, mut r) = (0., 1.);
    for _ in 0..13 {
        let v = (l + r) / 2.;
        if 3. * (1. - v) * v * (0.3 * (1. - v) + 0.22 * v) + v * v * v < x {
            l = v;
        } else {
            r = v;
        }
    }
    smooth((l + r) / 2., 0., 1.)
}

fn glow(painter: &Painter, center: Pos2, radius: Vec2, ink: Color32, stops: &[(f32, f32)]) {
    const N: u32 = 56;
    let mut mesh = Mesh::default();
    for (ring, &(distance, alpha)) in stops.iter().enumerate() {
        let offset = ring as u32 * N;
        for i in 0..N {
            let (sin, cos) = (std::f32::consts::TAU * i as f32 / N as f32).sin_cos();
            mesh.colored_vertex(
                center + radius * vec2(cos, sin) * distance,
                ink.gamma_multiply(alpha),
            );
            if ring > 0 {
                let a = offset + i;
                let b = offset + (i + 1) % N;
                mesh.add_triangle(a - N, a, b);
                mesh.add_triangle(a - N, b, b - N);
            }
        }
    }
    painter.add(Shape::mesh(mesh));
}

// Same anchor, pane splits, shared crop and timings as the approved opening.
fn mark(
    ui: &Ui,
    body: Rect,
    anchor: Pos2,
    unit: f32,
    ink: Color32,
    phase: Option<f32>,
    time: f32,
    landing: Option<&Landing>,
) {
    let time = if landing.is_some() { time } else { 0. };
    if time >= 720.
        && let Some(landing) = landing
    {
        cover(ui, &landing.texture, landing.rect, art::CARD_RADIUS, 1.);
        return;
    }
    let gather = easing(time, 64., 304.);
    let open = easing(time, 136., 480.);
    let land = easing(time, 390., 720.);
    let join = smooth(time, 455., 720.);
    let image = smooth(time, 162., 358.);
    let origin = anchor.lerp(body.center(), gather);
    let gap = 12. * (1. - join);
    let crop = landing
        .map(|landing| {
            let (w, h) = if landing.rect.height() > landing.rect.width() {
                let w = 203_f32.min(body.width() * 0.55).min(body.height() * 0.51);
                (w, w * 1.5)
            } else {
                let w = 360_f32.min(body.width() * 0.78).min(body.height() * 1.4);
                (w, w / 2.)
            };
            let start = Rect::from_center_size(body.center(), vec2(w, h));
            Rect::from_min_max(
                start.min.lerp(landing.rect.min, land),
                start.max.lerp(landing.rect.max, land),
            )
        })
        .unwrap_or(Rect::from_center_size(body.center(), vec2(260., 130.)));
    let picture_size = landing.map(|landing| {
        let native = landing.texture.size_vec2();
        native * (crop.width() / native.x).max((crop.height() + 44. * (1. - land)) / native.y)
    });
    let stops = [0., 0.25, 0.55, 1.];
    for (i, (start, width, half, lift)) in [
        (-16.5, 5., 9.5, 6.),
        (-9.5, 5., 12.5, 17.),
        (0., 17.5, 13.5, 10.),
    ]
    .into_iter()
    .enumerate()
    {
        let cycle = phase.map_or(506., |phase| (phase - i as f32 * 113.).rem_euclid(1530.));
        let pulse = if cycle < 506. {
            (std::f32::consts::PI * cycle / 506.).sin().powi(2) * (1. - smooth(time, 0., 180.))
        } else {
            0.
        };
        let lift = (std::f32::consts::PI
            * smooth(time, 112. + 35. * i as f32, 412. + 35. * i as f32))
        .sin()
            * lift;
        let hh = (half + if i == 2 { 0. } else { 3. * pulse }) * unit;
        let span = crop.width() - 2. * gap;
        let rect = bounds(
            mix(
                origin.x + (start + pulse * if i == 2 { 3.5 } else { -1. }) * unit,
                crop.left() + i as f32 * gap + stops[i] * span,
                open,
            ),
            mix(origin.y - hh, crop.top(), open) - lift,
            mix(width * unit, (stops[i + 1] - stops[i]) * span, open),
            mix(hh * 2., crop.height(), open),
        );
        let radius = mix(2.5 * unit, 24., open)
            .min(rect.width() / 2.)
            .min(rect.height() / 2.);
        let inside = radius * (1. - join);
        let card_radius = f32::from(art::CARD_RADIUS);
        let left = if i == 0 {
            mix(radius, card_radius, land)
        } else {
            inside
        };
        let right = if i == 2 {
            mix(radius, card_radius, land)
        } else {
            inside
        };
        let points = if i == 2 {
            tip(rect, open, left, right)
        } else {
            rounded(rect, left, right)
        };
        let shade = if open == 0. {
            mix(
                [0.4, 0.7, 1.][i],
                1.,
                (pulse * 0.6).max(smooth(time, 36., 136.)),
            )
        } else {
            1. - image
        };
        if shade > 0. {
            ui.painter().add(Shape::convex_polygon(
                points.clone(),
                ink.gamma_multiply(shade),
                Stroke::NONE,
            ));
        }
        if image > 0.
            && let (Some(landing), Some(size)) = (landing, picture_size)
        {
            texture_pane(ui, &points, &landing.texture, crop.center(), size, image);
        }
    }
}

fn rounded(r: Rect, left: f32, right: f32) -> Vec<Pos2> {
    let mut points = Vec::new();
    for (corner, radius, start) in [
        (r.right_top() + vec2(-right, right), right, -1.),
        (r.right_bottom() + vec2(-right, -right), right, 0.),
        (r.left_bottom() + vec2(left, -left), left, 1.),
        (r.left_top() + vec2(left, left), left, 2.),
    ] {
        if radius < 0.01 {
            points.push(corner);
            continue;
        }
        for n in 0..=6 {
            let angle = (start + n as f32 / 6.) * std::f32::consts::FRAC_PI_2;
            points.push(corner + vec2(angle.cos(), angle.sin()) * radius);
        }
    }
    points
}

fn tip(r: Rect, open: f32, left: f32, right: f32) -> Vec<Pos2> {
    let (w, h, l, t, x, b) = (
        r.width(),
        r.height(),
        r.left(),
        r.top(),
        r.right(),
        r.bottom(),
    );
    let a = mix(w * 3. / 17.5, left, open);
    let bevel = mix(h / 18., left, open);
    let corner = (1. - open) * h / 18.;
    let edge = (1. - open) * 10.5 * h / 27.;
    let near = mix(w * 1.5 / 17.5, right, open);
    let point = mix(h / 2., right, open);
    let mut path = vec![pos2(l, t + bevel)];
    for (start, control, end) in [
        (
            pos2(l, t + bevel),
            pos2(l, t - corner),
            pos2(l + a, t + corner / 3.),
        ),
        (
            pos2(x - near, t + edge),
            pos2(x, t + edge + corner),
            pos2(x, t + point),
        ),
        (
            pos2(x, b - point),
            pos2(x, b - edge - corner),
            pos2(x - near, b - edge),
        ),
        (
            pos2(l + a, b - corner / 3.),
            pos2(l, b + corner),
            pos2(l, b - bevel),
        ),
    ] {
        if path.last() != Some(&start) {
            path.push(start);
        }
        for n in 1..=6 {
            let t = n as f32 / 6.;
            path.push(start.lerp(control, t).lerp(control.lerp(end, t), t));
        }
    }
    path
}

fn texture_pane(
    ui: &Ui,
    points: &[Pos2],
    texture: &TextureHandle,
    center: Pos2,
    size: Vec2,
    alpha: f32,
) {
    let mut mesh = Mesh::with_texture(texture.id());
    let color = WHITE.gamma_multiply(alpha);
    let uv = |pos: Pos2| ((pos - center) / size + Vec2::splat(0.5)).to_pos2();
    let normal = |v: Vec2| vec2(v.y, -v.x).normalized();
    let fringe = 1. / ui.ctx().pixels_per_point();
    let n = points.len();
    for (i, &pos) in points.iter().enumerate() {
        let outer = pos
            + (normal(pos - points[(i + n - 1) % n]) + normal(points[(i + 1) % n] - pos))
                * (fringe / 2.);
        mesh.vertices.push(epaint::Vertex {
            pos,
            uv: uv(pos),
            color,
        });
        mesh.vertices.push(epaint::Vertex {
            pos: outer,
            uv: uv(outer),
            color: Color32::TRANSPARENT,
        });
    }
    for i in 0..n as u32 {
        let a = i * 2;
        let b = (i + 1) % n as u32 * 2;
        if i > 0 && b != 0 {
            mesh.add_triangle(0, a, b);
        }
        mesh.add_triangle(a, b, a + 1);
        mesh.add_triangle(a + 1, b, b + 1);
    }
    ui.painter().add(Shape::mesh(mesh));
}
