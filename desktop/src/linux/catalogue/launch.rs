use super::*;
use gtk::{
    cairo::{Context, Format, ImageSurface},
    graphene::Rect,
};
use std::f64::consts::PI;

use shelfskip_desktop::opening_timing;

pub(crate) struct Launch {
    cover: gtk::Overlay,
    grid: gtk::Grid,
    lock: gtk::Box,
    label: gtk::Label,
    meter: gtk::ProgressBar,
    skip: gtk::Button,
    skipped: Rc<Cell<bool>>,
    canvas: gtk::DrawingArea,
    drawing: Rc<RefCell<Drawing>>,
    started: Instant,
    listed: Option<Instant>,
    settled: Option<Instant>,
    leaving: Option<Instant>,
    setup: bool,
    server: String,
}

#[derive(Default)]
struct Drawing {
    origin: (f64, f64),
    ms: f64,
    picture: Option<(ImageSurface, Rect)>,
}

impl Launch {
    pub(crate) fn new(stage: &gtk::Overlay) -> Self {
        let cover = gtk::Overlay::new();
        cover.add_css_class("opening");
        cover.set_overflow(gtk::Overflow::Hidden);
        let grid = gtk::Grid::builder()
            .column_homogeneous(true)
            .row_homogeneous(true)
            .column_spacing(10)
            .row_spacing(10)
            .valign(Align::Center)
            .halign(Align::Center)
            .build();
        grid.set_visible(false);
        cover.add_overlay(&grid);
        let shade = col(0);
        shade.add_css_class("opening-shade");
        cover.add_overlay(&shade);
        let lock = col(16);
        lock.set_halign(Align::Center);
        lock.set_valign(Align::Center);
        let word = row(10);
        let anchor = col(0);
        anchor.set_size_request(60, 56);
        word.append(&anchor);
        word.append(&text("Shelfskip", "opening-name"));
        word.set_halign(Align::Center);
        lock.append(&word);
        let meter = gtk::ProgressBar::new();
        meter.set_halign(Align::Center);
        meter.set_width_request(210);
        meter.set_pulse_step(0.018);
        meter.update_property(&[gtk::accessible::Property::Label("Opening Home")]);
        let label = text("Opening Home", "opening-label");
        label.set_max_width_chars(30);
        label.set_xalign(0.5);
        lock.append(&meter);
        lock.append(&label);
        cover.add_overlay(&lock);
        let skipped = Rc::new(Cell::new(false));
        let flag = skipped.clone();
        let skip = button("Skip", "", "primary pill", move || flag.set(true));
        skip.set_halign(Align::Center);
        skip.set_valign(Align::End);
        skip.set_margin_bottom(20);
        skip.set_visible(false);
        cover.add_overlay(&skip);
        stage.add_overlay(&cover);
        let canvas = gtk::DrawingArea::new();
        let drawing = Rc::new(RefCell::new(Drawing::default()));
        let frame = drawing.clone();
        canvas.set_draw_func(move |canvas, c, w, h| {
            if let Some(r) = anchor.compute_bounds(canvas) {
                let mut scene = frame.borrow_mut();
                scene.origin = (r.center().x() as f64, r.center().y() as f64);
                scene.paint(c, w as f64, h as f64);
            }
        });
        canvas.set_can_target(false);
        stage.add_overlay(&canvas);
        Self {
            cover,
            grid,
            lock,
            label,
            meter,
            skip,
            skipped,
            canvas,
            drawing,
            started: Instant::now(),
            listed: None,
            settled: None,
            leaving: None,
            setup: false,
            server: String::new(),
        }
    }

    pub(crate) fn active(&self) -> bool {
        self.cover.is_visible()
    }

    pub(crate) fn begin(&mut self, setup: bool, name: &str) {
        self.dismiss();
        self.started = Instant::now();
        self.setup = setup;
        self.server = name.into();
        self.skipped.set(false);
        self.listed = None;
        self.settled = None;
        self.leaving = None;
        self.meter.set_fraction(0.);
        self.lock.set_opacity(1.);
        self.grid.set_opacity(0.75);
        self.grid.set_visible(setup);
        self.cover.set_opacity(1.);
        self.cover.set_visible(true);
        self.canvas.set_visible(true);
        self.canvas.set_opacity(1.);
        self.skip.set_visible(setup);
        self.label.set_label(&format!("Connecting to {name}"));
    }

    pub(crate) fn dismiss(&mut self) {
        self.canvas.set_visible(false);
        self.cover.set_visible(false);
        *self.drawing.borrow_mut() = Drawing::default();
        while let Some(child) = self.grid.first_child() {
            self.grid.remove(&child);
        }
    }

    pub(crate) fn skip(&self) {
        self.skipped.set(true);
    }

    pub(crate) fn populate(&mut self, art: &mut Art, home: &Value) {
        if !self.active() || self.leaving.is_some() {
            return;
        }
        self.listed.get_or_insert_with(Instant::now);
        self.settled = None;
        if !self.setup {
            self.label.set_label("Opening Home");
            return;
        }
        self.label.set_label(&format!("Setting up {}", self.server));
        while let Some(child) = self.grid.first_child() {
            self.grid.remove(&child);
        }
        let mut seen = HashSet::new();
        let mut posters = list(&home["rows"])
            .iter()
            .flat_map(|shelf| list(&shelf["items"]))
            .chain(list(&home["watchlist"]))
            .filter_map(|item| {
                let id = if item["spoilers_hidden"] == true {
                    s(&item["series"])
                } else {
                    item["poster"].as_str().unwrap_or(s(&item["id"]))
                };
                let revision = if item["spoilers_hidden"] == true {
                    ""
                } else {
                    s(&item["poster_revision"])
                };
                (!id.is_empty() && seen.insert(id)).then_some((id, revision))
            });
        // Fill the edges before the spaces beneath the wordmark.
        for index in [0, 11, 4, 7, 5, 1, 10, 6, 2, 9, 3, 8] {
            let (id, revision) = posters.next().unwrap_or_default();
            let tile = art.image(id, revision, false, 1, 1, false);
            self.grid.attach(&tile, index % 6, index / 6, 1, 1);
        }
    }

    fn advance(&mut self, art: &Art, motion: bool, paused: bool) {
        let now = Instant::now();
        if paused {
            self.started = now;
        }
        let elapsed = now.duration_since(self.started).as_millis() as u64;
        if self.setup {
            let width = self.cover.width();
            self.grid
                .set_size_request(width, (width - 50).max(0) / 2 + 10);
        }
        self.canvas.queue_draw();
        if let Some(start) = self.leaving {
            let t = now.duration_since(start).as_secs_f64() * 1000.;
            let mut draw = self.drawing.borrow_mut();
            let flight = draw.picture.is_some();
            if flight {
                draw.ms = t;
            }
            drop(draw);
            let end = if flight {
                920.
            } else if motion {
                160.
            } else {
                95.
            };
            if t >= end {
                self.dismiss();
            } else if flight {
                self.lock.set_opacity(1. - smooth(t, 0., 108.));
                self.grid.set_opacity(0.75 * (1. - smooth(t, 0., 300.)));
                self.cover.set_opacity(1. - smooth(t, 390., 720.));
                self.canvas.set_opacity(1. - smooth(t, 720., 920.));
            } else {
                let alpha = 1. - smooth(t, 0., end);
                self.cover.set_opacity(alpha);
                self.canvas.set_opacity(alpha);
            }
            return;
        }
        let mut choices = vec![];
        let (mut done, mut total) = (0, 0);
        let viewport = Rect::new(
            0.,
            0.,
            self.canvas.width() as f32,
            self.canvas.height() as f32,
        );
        for slot in &art.slots {
            let wall = slot.reveal.is_ancestor(&self.grid);
            let Some(b) = slot.reveal.compute_bounds(&self.canvas) else {
                continue;
            };
            if !wall && (!slot.reveal.is_mapped() || b.intersection(&viewport).is_none()) {
                continue;
            }
            total += 1;
            if slot.shown == 0 && !art.missing.contains(&slot.key) {
                continue;
            }
            done += 1;
            if !wall
                && slot.shown > 0
                && !slot.preload
                && viewport.contains_rect(&b)
                && b.width() > 0.
                && b.height() > 0.
                && slot
                    .reveal
                    .ancestor(gtk::ScrolledWindow::static_type())
                    .and_then(|rail| rail.compute_bounds(&self.canvas))
                    .is_some_and(|clip| clip.contains_rect(&b))
                && let Some(texture) = slot.pic.paintable().and_downcast::<gdk::Texture>()
            {
                choices.push((texture, b));
            }
        }
        if self.listed.is_none() {
            if motion {
                self.meter.pulse();
            } else {
                self.meter.set_fraction(0.32);
            }
        } else {
            let progress = if self.setup {
                done as f64 / total.max(1) as f64
            } else {
                (elapsed as f64 / 640.).min(1.)
            };
            self.meter.set_fraction(progress);
        }
        if self.listed.is_none() || done < total || viewport.width() < 1. {
            self.settled = None;
        } else {
            self.settled.get_or_insert(now);
        }
        let settled = self.settled.is_some_and(|t| {
            now.duration_since(t).as_millis() >= if self.setup { 420 } else { 100 }
        });
        if paused
            || !opening_timing::ready(
                self.setup,
                elapsed,
                self.listed
                    .map(|t| now.duration_since(t).as_millis() as u64),
                settled,
                self.skipped.get(),
            )
        {
            return;
        }
        self.leaving = Some(now);
        self.skip.set_visible(false);
        if motion && (!self.setup || elapsed >= 850) && !choices.is_empty() {
            let (texture, rect) =
                &choices[glib::random_int_range(0, choices.len() as i32) as usize];
            if let Ok(mut image) =
                ImageSurface::create(Format::ARgb32, texture.width(), texture.height())
            {
                let stride = image.stride() as usize;
                if let Ok(mut pixels) = image.data() {
                    texture.download(&mut pixels, stride);
                }
                self.drawing.borrow_mut().picture = Some((image, *rect));
            }
        }
    }
}

impl Ui {
    pub(crate) fn advance_launch(&mut self) {
        if !self.launch.active() && self.tabs.is_sensitive() {
            return;
        }
        if self.launch.active() {
            if self.account["denied"] == true
                || self.play.active()
                || self.form.root().is_some()
                || !self.route.is_null() && self.route["action"] != "home"
            {
                self.launch.dismiss();
            } else {
                self.launch
                    .advance(&self.art, self.motion(), self.dialog.is_some());
            }
        }
        let enabled = !self.launch.active();
        self.body
            .set_sensitive(enabled || self.launch.leaving.is_some());
        let opacity = if enabled {
            1.
        } else {
            1. - self.launch.cover.opacity()
        };
        for widget in [
            self.tabs.upcast_ref::<gtk::Widget>(),
            self.start.upcast_ref(),
            self.menu.upcast_ref(),
        ] {
            widget.set_sensitive(enabled);
            widget.set_opacity(opacity);
        }
    }
}

fn smooth(t: f64, a: f64, b: f64) -> f64 {
    let x = ((t - a) / (b - a)).clamp(0., 1.);
    x * x * (3. - 2. * x)
}

impl Drawing {
    fn paint(&self, c: &Context, w: f64, h: f64) {
        let t = self.ms;
        let mix = |a: f64, b: f64, f: f64| a + (b - a) * f;
        let gather = smooth(t, 64., 304.);
        let open = smooth(t, 136., 480.);
        let land = smooth(t, 390., 720.);
        let join = smooth(t, 455., 720.);
        let pic = smooth(t, 162., 358.);
        let dest = self
            .picture
            .as_ref()
            .map_or(Rect::new(0., 0., 1., 1.), |(_, r)| *r);
        let wide = dest.width() > dest.height();
        let span = if wide {
            (w * 0.78).min(360.)
        } else {
            (w * 0.55).min(h * 0.51).min(203.)
        };
        let tall = if wide { span / 2. } else { span * 1.5 };
        let x = mix((w - span) / 2., dest.x() as f64, land);
        let y = mix((h - tall) / 2., dest.y() as f64, land);
        let width = mix(span, dest.width() as f64, land);
        let height = mix(tall, dest.height() as f64, land);
        let cx = mix(self.origin.0, w / 2., gather);
        let cy = mix(self.origin.1, h / 2., gather);
        let gap = 12. * (1. - join);
        let stops = [0., 0.25, 0.55, 1.];
        let unit = 60. / 36.;
        for (i, (offset, bar, half)) in [(-16.5, 5., 9.5), (-9.5, 5., 12.5), (0., 17.5, 13.5)]
            .into_iter()
            .enumerate()
        {
            let delay = 35. * i as f64;
            let lift = (PI * smooth(t, 112. + delay, 412. + delay)).sin() * [6., 17., 10.][i];
            let l = mix(
                cx + offset * unit,
                x + i as f64 * gap + stops[i] * (width - 2. * gap),
                open,
            );
            let top = mix(cy - half * unit, y, open) - lift;
            let pw = mix(
                bar * unit,
                (stops[i + 1] - stops[i]) * (width - 2. * gap),
                open,
            );
            let ph = mix(half * 2. * unit, height, open);
            let (right, bottom) = (l + pw, top + ph);
            let radius = mix(mix(2.5 * unit, 18., open), 10., land)
                .min(pw / 2.)
                .min(ph / 2.);
            let inner = radius * (1. - join);
            let left = if i == 0 { radius } else { inner };
            let corner = if i == 2 { radius } else { inner };
            let edge = if i == 2 { (1. - open) * ph * 0.4 } else { 0. };
            c.move_to(l, top + left);
            c.curve_to(l, top, l, top, l + left, top);
            c.line_to(right - corner, top + edge);
            c.curve_to(
                right,
                top + edge,
                right,
                top + edge,
                right,
                top + edge + corner,
            );
            c.line_to(right, bottom - edge - corner);
            c.curve_to(
                right,
                bottom - edge,
                right,
                bottom - edge,
                right - corner,
                bottom - edge,
            );
            c.line_to(l + left, bottom);
            c.curve_to(l, bottom, l, bottom, l, bottom - left);
            c.close_path();
            if open == 0. {
                c.set_source_rgba(
                    0.6,
                    0.757,
                    0.945,
                    mix([0.4, 0.7, 1.][i], 1., smooth(t, 36., 136.)),
                );
                let _ = c.fill();
            }
        }
        if open > 0.
            && let Some((image, _)) = &self.picture
        {
            c.clip();
            c.set_source_rgba(0.6, 0.757, 0.945, 1. - pic);
            let _ = c.paint();
            let (iw, ih) = (image.width() as f64, image.height() as f64);
            let scale = (width / iw).max(height / ih);
            c.translate(
                x + (width - iw * scale) / 2.,
                y + (height - ih * scale) / 2.,
            );
            c.scale(scale, scale);
            let _ = c.set_source_surface(image, 0., 0.);
            let _ = c.paint_with_alpha(pic);
        }
    }
}
