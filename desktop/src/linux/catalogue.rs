use super::*;
use std::collections::HashSet;

pub(super) const ORDERS: [&str; 5] = ["Title", "Newest", "ReleaseDate", "Year", "Reverse"];

#[derive(PartialEq, Eq, Hash, Clone)]
pub(super) struct Key {
    id: String,
    wide: bool,
    revision: String,
    bucket: u32,
}
type Decoded = Vec<(u64, Key, Option<image::RgbaImage>)>;
struct Slot {
    key: Key,
    reveal: gtk::Stack,
    pic: gtk::Picture,
    preload: bool,
    shown: u32,
}
#[derive(Default)]
pub(super) struct Art {
    slots: Vec<Slot>,
    pub pending: HashSet<Key>,
    cache: HashMap<Key, (gdk::Texture, Instant)>,
    decoding: Rc<RefCell<Decoded>>,
}
impl Art {
    pub fn reset(&mut self) {
        self.slots.clear();
        self.pending.clear()
    }
    fn image(
        &mut self,
        id: &str,
        revision: &str,
        wide: bool,
        w: i32,
        h: i32,
        preload: bool,
    ) -> gtk::Overlay {
        let layer = gtk::Overlay::new();
        layer.set_overflow(gtk::Overflow::Hidden);
        layer.add_css_class("media");
        let base = col(0);
        base.set_size_request(w, h);
        layer.set_child(Some(&base));
        layer.add_overlay(&self.artwork(id, revision, wide, preload, None));
        layer
    }
    fn artwork(
        &mut self,
        id: &str,
        revision: &str,
        wide: bool,
        preload: bool,
        fallback: Option<&gtk::Label>,
    ) -> gtk::Stack {
        let key = Key {
            id: id.into(),
            revision: revision.into(),
            wide,
            bucket: 0,
        };
        let pic = picture();
        let reveal = gtk::Stack::builder()
            .transition_type(gtk::StackTransitionType::Crossfade)
            .build();
        if let Some(label) = fallback {
            reveal.add_child(label);
            pic.set_content_fit(gtk::ContentFit::Contain);
            pic.set_alternative_text(Some(&label.text()));
        } else {
            reveal.add_child(&col(0));
        }
        reveal.add_child(&pic);
        if !id.is_empty() {
            // Reuse the sharpest matching image synchronously, even before GTK
            // has allocated the new page. A different revision is never a preview.
            let mut shown = 0;
            if let Some((k, (tex, used))) = self
                .cache
                .iter_mut()
                .filter(|(k, _)| k.id == id && k.wide == wide && k.revision == revision)
                .max_by_key(|(k, _)| k.bucket)
            {
                *used = Instant::now();
                shown = k.bucket;
                pic.set_paintable(Some(tex));
                reveal.set_transition_duration(0);
                reveal.set_visible_child(&pic);
            }
            self.slots.push(Slot {
                key,
                reveal: reveal.clone(),
                pic,
                preload,
                shown,
            })
        }
        reveal
    }
    pub fn receive(&self, e: &Value, generation: u64) {
        if e["request"][0] != generation {
            return;
        }
        let mut key = Key {
            id: s(&e["id"]).into(),
            wide: e["wide"] == true,
            revision: s(&e["request"][1]).into(),
            bucket: n(&e["bucket"]) as u32,
        };
        let path = s(&e["path"]).to_owned();
        if path.is_empty() || !self.pending.contains(&key) {
            return;
        }
        // A smaller offline fallback is useful now, but cannot satisfy a
        // full-resolution lookup next time this screen opens.
        if let Some(bucket) = path
            .rsplit_once('-')
            .and_then(|(_, n)| n.parse::<u32>().ok())
        {
            key.bucket = key.bucket.min(bucket);
        }
        let ready = self.decoding.clone();
        glib::spawn_future_local(async move {
            let image = gio::spawn_blocking(move || decode(&std::fs::read(path).ok()?))
                .await
                .ok()
                .flatten();
            ready.borrow_mut().push((generation, key, image));
        });
    }
    pub fn pump(
        &mut self,
        host: &RefCell<Host>,
        win: &adw::ApplicationWindow,
        generation: u64,
        motion: bool,
    ) {
        for (request, key, img) in self.decoding.borrow_mut().drain(..) {
            if request != generation {
                continue;
            }
            let Some(img) = img else { continue };
            let t = texture(img);
            let now = Instant::now();
            for slot in &mut self.slots {
                if slot.key.id == key.id
                    && slot.key.wide == key.wide
                    && slot.key.revision == key.revision
                    && key.bucket > slot.shown
                {
                    slot.pic.set_paintable(Some(&t));
                    slot.reveal
                        .set_transition_duration(if motion { 220 } else { 0 });
                    slot.reveal.set_visible_child(&slot.pic);
                    slot.shown = key.bucket;
                }
            }
            self.cache.insert(key, (t, now));
            let bytes = |t: &gdk::Texture| 4 * t.width() as u64 * t.height() as u64;
            let mut total: u64 = self.cache.values().map(|(t, _)| bytes(t)).sum();
            while total > 96 << 20 || self.cache.len() > 128 {
                let oldest = self
                    .cache
                    .iter()
                    .min_by_key(|(_, (_, used))| *used)
                    .unwrap()
                    .0
                    .clone();
                total -= bytes(&self.cache.remove(&oldest).unwrap().0);
            }
        }
        self.slots.retain_mut(|slot| {
            if slot.reveal.root().is_none() { return false; }
            let logo = slot.pic.content_fit() == gtk::ContentFit::Contain;
            let scale = win.scale_factor();
            let mut width = slot.reveal.width();
            let mut height = slot.reveal.height();
            if width <= 0 || height <= 0 {
                if !slot.preload { return true; }
                width = if logo { slot.reveal.width_request() } else { win.width().max(1) };
                height = if logo { 82 } else { 290 };
            }
            let width = (width * scale).clamp(1,65536) as u32;
            let height = (height * scale).clamp(1,65536) as u32;
            slot.key.bucket = shelfskip_core::artwork_width(slot.key.wide, logo, width, height);
            if slot.key.bucket > slot.shown && !self.pending.contains(&slot.key)
                && (slot.preload || slot.reveal.is_mapped()
                        && slot.reveal.compute_bounds(win).is_some_and(|b| {
                            b.x() < win.width() as f32 + 180.
                                && b.y() < win.height() as f32 + 120.
                                && b.x() + b.width() > -180.
                                && b.y() + b.height() > -120.
                        }))
            {
                self.pending.insert(slot.key.clone());
                host.borrow_mut().send(
                    json!({"action":"art","request":[generation, slot.key.revision],"id":slot.key.id,"wide":slot.key.wide,"width":width,"height":height}),
                );
            }
            true
        });
    }
}
pub(super) struct Carousel {
    pub page: u64,
    stack: gtk::Stack,
    ids: Vec<Value>,
    on_card: bool,
    dots: Vec<gtk::Button>,
    toggle: gtk::Button,
    index: usize,
    paused: bool,
    hover: Rc<Cell<bool>>,
    focus: gtk::EventControllerFocus,
    deadline: Instant,
}
impl Carousel {
    pub fn select(&mut self, index: Option<usize>) {
        if let Some(i) = index.filter(|i| *i < self.dots.len()) {
            self.dots[self.index].remove_css_class("current");
            self.index = i;
            self.dots[i].add_css_class("current");
            self.stack.set_visible_child_name(&i.to_string());
        } else {
            self.paused = !self.paused;
            self.toggle.set_child(Some(&icon(
                if self.paused { "play" } else { "pause" },
                14,
                false,
            )));
            self.toggle.set_tooltip_text(Some(if self.paused {
                "Rotate titles"
            } else {
                "Pause rotation"
            }))
        }
        self.deadline = Instant::now() + Duration::from_secs(8);
    }
    pub fn tick(&mut self, animate: bool) {
        self.stack
            .set_transition_duration(if animate { 420 } else { 0 });
        if self.paused
            || !animate
            || self.on_card
            || self.hover.get()
            || self.focus.contains_focus()
        {
            self.deadline = Instant::now() + Duration::from_secs(8)
        } else if Instant::now() >= self.deadline {
            self.select(Some((self.index + 1) % self.dots.len()))
        }
    }
}
fn file_formats(copy: &Value) -> Vec<String> {
    let mut result = vec![];
    let (w, h) = (n(&copy["width"]), n(&copy["height"]));
    if w > 0 && h > 0 {
        result.push(format!("{w} × {h}"));
    }
    result.push(s(&copy["codec"]).to_ascii_uppercase());
    result.push(match s(&copy["hdr_format"]) {
        "DolbyVision" => match n(&copy["dolby_vision_profile"]) {
            0 => "Dolby Vision".into(),
            p => format!("Dolby Vision P{p}"),
        },
        "Hdr10Plus" => "HDR10+".into(),
        "Sdr" | "Hdr" | "Hdr10" | "Hlg" => s(&copy["hdr_format"]).to_ascii_uppercase(),
        _ => String::new(),
    });
    for track in list(&copy["audio"]) {
        let mut parts = vec![s(&track["codec"]).to_ascii_uppercase()];
        let layout = s(&track["layout"]);
        if !layout.is_empty() {
            parts.push(layout.to_owned());
        } else if let Some(channels) = track["channels"].as_u64().filter(|&c| c > 0) {
            parts.push(format!("{channels} ch"));
        }
        if track["atmos"] == true {
            parts.push("Atmos".into());
        }
        if track["dts_x"] == true {
            parts.push("DTS:X".into());
        }
        let audio = parts.join(" ").trim().to_owned();
        if !result.contains(&audio) {
            result.push(audio);
        }
    }
    result.push(s(&copy["container"]).to_ascii_uppercase());
    if n(&copy["size_bytes"]) > 0 {
        result.push(size(n(&copy["size_bytes"])));
    }
    result.retain(|part| !part.is_empty());
    result
}
fn progress(done: u64, total: u64) -> gtk::ProgressBar {
    let bar = gtk::ProgressBar::new();
    bar.set_fraction((done as f64 / total.max(1) as f64).min(1.));
    bar.set_valign(Align::End);
    pad(&bar, 10, 9);
    bar
}
fn release_date(item: &Value) -> String {
    let raw = s(&item["release_date"]);
    let mut parts = raw.split('-').map(|v| v.parse::<i32>().ok());
    let (Some(Some(year)), Some(Some(month))) = (parts.next(), parts.next()) else {
        return item["year"]
            .as_u64()
            .map_or_else(|| raw.to_owned(), |y| y.to_string());
    };
    let day = parts.next().flatten();
    glib::DateTime::from_utc(year, month, day.unwrap_or(1), 0, 0, 0.)
        .and_then(|date| date.format(if day.is_some() { "%e %b %Y" } else { "%B %Y" }))
        .map(|value| value.trim_start().to_owned())
        .unwrap_or_default()
}
fn heading(label: &str) -> gtk::Box {
    let h = row(8);
    let l = text(label, "heading");
    l.set_hexpand(true);
    h.append(&l);
    h
}
fn rail(b: &gtk::Box, head: &gtk::Box) -> rail::Rail {
    let sc = gtk::ScrolledWindow::builder()
        .hexpand(true)
        .vscrollbar_policy(gtk::PolicyType::Never)
        .hscrollbar_policy(gtk::PolicyType::External)
        .child(b)
        .build();
    for (icon, step, tip) in [
        ("go-previous-symbolic", -1., "Previous"),
        ("go-next-symbolic", 1., "More"),
    ] {
        let a = sc.hadjustment();
        let btn = button("", icon, "flat circular", move || {
            a.set_value(a.value() + step * a.page_size() * 0.9)
        });
        btn.set_tooltip_text(Some(tip));
        head.append(&btn);
        let a = sc.hadjustment();
        let weak = btn.downgrade();
        let update = move |a: &gtk::Adjustment| {
            if let Some(b) = weak.upgrade() {
                b.set_sensitive(if step < 0. {
                    a.value() > 0.
                } else {
                    a.value() + a.page_size() < a.upper() - 1.
                })
            }
        };
        a.connect_changed(update.clone());
        a.connect_value_changed(update);
    }
    let rail: rail::Rail = glib::Object::new();
    rail.append(&sc);
    rail
}
fn tile_width(win: &adw::ApplicationWindow, wide: bool) -> i32 {
    let width = match win.width() {
        0 => win.default_width(),
        allocated => allocated,
    };
    let cols = if wide { 4 } else { 6 };
    let available = (width - if width < 790 { 32 } else { 80 }).max(330);
    let count = (available / if wide { 228 } else { 152 }).clamp(1, cols);
    (available + 16) / count - 16
}
impl Ui {
    pub(super) fn problem(&self, msg: &str, (label, recovery): (&str, Value)) {
        clear(&self.content);
        let b = col(18);
        pad(&b, 26, 80);
        b.set_halign(Align::Center);
        b.append(&icon("offline", 54, false));
        let l = text(msg, "caption");
        l.set_wrap(true);
        l.set_max_width_chars(50);
        l.set_ellipsize(gtk::pango::EllipsizeMode::None);
        b.append(&l);
        b.append(&self.bus.btn(label, "refresh", "pill", recovery));
        b.append(
            &self
                .bus
                .btn("Downloads", "download", "flat", go("downloads")),
        );
        self.content.append(&b)
    }
    pub(super) fn draw(&mut self) {
        if self.account["denied"] == true
            && self.data.is_null()
            && matches!(s(&self.route["action"]), "home" | "page" | "details")
        {
            let recovery = if self.account["provider"] == "Plex" {
                ("Switch server", json!({"action":"servers"}))
            } else {
                ("Sign out", json!({"action":"sign_out"}))
            };
            self.problem("The server denied access", recovery);
            return;
        }
        let y = if self.data.is_null() {
            0.
        } else {
            self.restore.max(self.body.vadjustment().value())
        };
        self.art.slots.clear();
        self.carousel = None;
        clear(&self.content);
        let page = col(22);
        self.content.append(&page);
        let margin = if self.compact { 16 } else { 40 };
        pad(&page, margin, 22);
        let d = self.data.clone();
        if d.is_null() {
            if self.route["action"] == "details" {
                pad(&page, 0, 0);
                let item = self.route["item"].clone();
                self.banner(&page, &item, Some(&d));
                let options = if self.compact { col(8) } else { row(8) };
                pad(&options, margin, 0);
                for w in [225, 76, 151, 130] {
                    let option = row(0);
                    option.set_size_request(w, 34);
                    option.add_css_class("placeholder");
                    options.append(&option);
                }
                page.append(&options);
            } else if self.route["action"] == "home" {
                let p = self.art.image("", "", true, -1, 290, false);
                p.add_css_class("hero");
                page.append(&p);
                for wide in [true, false] {
                    self.shelf(&page, "", "", wide, &[const { Value::Null }; 6]);
                }
            } else if self.route["action"] == "page" {
                self.grid(&page, &d);
            } else {
                for _ in 0..5 {
                    let line = row(0);
                    line.set_height_request(44);
                    line.add_css_class("placeholder");
                    page.append(&line);
                }
            }
        } else {
            match s(&self.route["action"]) {
                "home" => {
                    let mut pool = vec![];
                    for key in ["resume", "next_up", "recent"] {
                        for item in list(&d[key]) {
                            if !pool.iter().any(|x: &&Value| x["id"] == item["id"])
                                && pool.len() < 5
                            {
                                pool.push(item)
                            }
                        }
                    }
                    if !pool.is_empty() {
                        self.feature(&page, &pool)
                    } else {
                        page.append(&text("No titles yet", "heading"));
                    }
                    for (key, label, wide) in [
                        ("resume", "Continue Watching", true),
                        ("recent", "Recently Added", false),
                        ("next_up", "Up Next", true),
                        ("watchlist", "Watchlist", false),
                    ] {
                        let items = list(&d[key]);
                        if items.is_empty() {
                            continue;
                        }
                        self.shelf(&page, key, label, wide, items);
                    }
                }
                "details" => {
                    pad(&page, 0, 0);
                    self.banner(&page, &d["item"], Some(&d));
                    let options = col(18);
                    pad(&options, margin, 0);
                    self.details(&options, &d);
                    page.append(&options)
                }
                "page" => self.grid(&page, &d),
                "downloads" => self.downloads(&page, &d),
                "channels" | "bookings" => self.guide(&page, &d),
                _ => {}
            }
        }
        let a = self.body.vadjustment();
        self.body.add_tick_callback(move |_, _| {
            a.set_value(y);
            glib::ControlFlow::Break
        });
        if !self.data.is_null() {
            self.restore = 0.
        }
    }
    fn shelf(&mut self, page: &gtk::Box, key: &str, label: &str, wide: bool, items: &[Value]) {
        let h = heading("");
        if key.is_empty() {
            let line = row(0);
            line.set_size_request(154, 22);
            line.set_margin_top(8);
            line.set_margin_bottom(8);
            line.add_css_class("placeholder");
            h.prepend(&line);
        } else {
            h.prepend(&self.bus.btn(label, "chevron", "flat heading", go(key)));
        }
        let r = row(16);
        for item in items.iter().take(18) {
            let card = self.tile(item, wide);
            let motion = gtk::EventControllerMotion::new();
            let bus = self.bus.clone();
            let page = self.generation;
            let preview = json!({"ui":"preview_card","item":item,"page":page});
            motion.connect_enter(move |motion, _, _| {
                // A quick trip across a row must not load every banner it crosses.
                let weak = motion.downgrade();
                let bus = bus.clone();
                let preview = preview.clone();
                glib::timeout_add_local_once(Duration::from_millis(140), move || {
                    if weak.upgrade().is_some_and(|m| m.contains_pointer()) {
                        bus.send(preview)
                    }
                });
            });
            let bus = self.bus.clone();
            motion.connect_leave(move |_| bus.send(json!({"ui":"preview_card", "page":page})));
            card.add_controller(motion);
            r.append(&card)
        }
        let sc = rail(&r, &h);
        let section = col(6);
        section.append(&h);
        section.append(&sc);
        page.append(&section);
    }
    pub(super) fn preview_card(&mut self, item: &Value) {
        let Some(mut carousel) = self.carousel.take() else {
            return;
        };
        carousel.on_card = !item.is_null();
        carousel.deadline = Instant::now() + Duration::from_secs(8);
        if carousel.on_card && !self.play.active() && self.dialog.is_none() {
            if let Some(index) = carousel.ids.iter().position(|id| *id == item["id"]) {
                carousel.select(Some(index));
            } else {
                let panel = col(0);
                self.banner(&panel, item, None);
                let old = carousel.stack.child_by_name("preview");
                let next = carousel.stack.add_child(&panel);
                carousel.stack.set_visible_child(&panel);
                if let Some(old) = old {
                    carousel.stack.remove(&old);
                }
                next.set_name("preview");
                carousel.dots[carousel.index].remove_css_class("current");
            }
        }
        self.carousel = Some(carousel);
    }
    fn tile(&mut self, item: &Value, wide: bool) -> gtk::Button {
        let w = tile_width(&self.win, wide);
        let b = self.bus.btn("", "", "flat tile", open(item));
        let body = col(5);
        body.set_width_request(w);
        let poster = if wide {
            &item["id"]
        } else {
            item.get("poster")
                .filter(|x| x.is_string())
                .unwrap_or(&item["id"])
        };
        let img = self.art.image(
            s(poster),
            s(&item[if wide {
                "backdrop_revision"
            } else {
                "poster_revision"
            }]),
            wide,
            w,
            if wide { w * 9 / 16 } else { w * 3 / 2 },
            false,
        );
        let mut t = title(item);
        let total = n(&item["total_episodes"]);
        if let Some(left) = item["unwatched_episodes"].as_u64().filter(|&n| n > 0) {
            let count = text(&left.to_string(), "episode-count");
            count.set_halign(Align::End);
            count.set_valign(Align::Start);
            pad(&count, 8, 8);
            img.add_overlay(&count);
            t.push_str(&format!(" · {left} unwatched"));
            if total > left {
                img.add_overlay(&progress(total - left, total));
            }
        } else if n(&item["resume"]) > 0 && n(&item["duration"]) > 0 {
            img.add_overlay(&progress(n(&item["resume"]), n(&item["duration"])))
        } else if item["watched"] == true || total > 0 && item["unwatched_episodes"] == 0 {
            let check = icon("watched", 20, false);
            pad(&check, 8, 8);
            check.set_halign(Align::End);
            check.set_valign(Align::Start);
            img.add_overlay(&check)
        }
        body.append(&img);
        let series = s(&item["series_title"]);
        let l = text(
            if series.is_empty() {
                s(&item["title"])
            } else {
                series
            },
            "caption",
        );
        l.set_max_width_chars(1);
        body.append(&l);
        let sub = if !series.is_empty() {
            title(item)
        } else if self.route["order"] == "ReleaseDate" {
            release_date(item)
        } else if n(&item["resume"]) > 0 {
            format!(
                "{} min left",
                n(&item["duration"])
                    .saturating_sub(n(&item["resume"]))
                    .div_ceil(60000)
            )
        } else {
            item["year"]
                .as_u64()
                .map(|y| y.to_string())
                .unwrap_or_default()
        };
        let l = text(&sub, "eyebrow");
        l.set_max_width_chars(1);
        body.append(&l);
        b.set_sensitive(!item.is_null());
        if !item.is_null() {
            b.update_property(&[gtk::accessible::Property::Label(&t)]);
            b.set_tooltip_text(Some(&t));
        }
        b.set_child(Some(&body));
        b
    }
    fn feature(&mut self, page: &gtk::Box, items: &[&Value]) {
        let wrap = gtk::Overlay::new();
        let stack = gtk::Stack::new();
        stack.set_transition_type(gtk::StackTransitionType::Crossfade);
        wrap.set_child(Some(&stack));
        page.append(&wrap);
        let controls = row(4);
        controls.set_valign(if self.compact {
            Align::Start
        } else {
            Align::End
        });
        controls.set_halign(Align::End);
        pad(&controls, 24, 28);
        wrap.add_overlay(&controls);
        let toggle = self
            .bus
            .tool("pause", "Pause rotation", json!({"ui":"carousel"}));
        controls.append(&toggle);
        let mut dots = vec![];
        for (i, item) in items.iter().enumerate() {
            let panel = col(0);
            self.banner(&panel, item, None);
            stack.add_named(&panel, Some(&i.to_string()));
            let b = self
                .bus
                .btn("", "", "dot", json!({"ui":"carousel","index":i}));
            b.set_valign(Align::Center);
            b.set_tooltip_text(Some(s(&item["title"])));
            controls.append(&b);
            dots.push(b)
        }
        dots[0].add_css_class("current");
        controls.set_visible(items.len() > 1);
        self.win
            .settings()
            .bind_property("gtk-enable-animations", &toggle, "visible")
            .sync_create()
            .build();
        let motion = gtk::EventControllerMotion::new();
        let hover = Rc::new(Cell::new(false));
        let h = hover.clone();
        motion.connect_enter(move |_, _, _| h.set(true));
        let h = hover.clone();
        motion.connect_leave(move |_| h.set(false));
        wrap.add_controller(motion);
        let focus = gtk::EventControllerFocus::new();
        wrap.add_controller(focus.clone());
        self.carousel = Some(Carousel {
            page: self.generation,
            stack,
            ids: items.iter().map(|i| i["id"].clone()).collect(),
            on_card: false,
            dots,
            toggle,
            index: 0,
            paused: false,
            hover,
            focus,
            deadline: Instant::now() + Duration::from_secs(8),
        });
    }
    fn banner(&mut self, page: &gtk::Box, item: &Value, details: Option<&Value>) {
        let detail = details.is_some();
        let id = &item["id"];
        let d = details.unwrap_or(&Value::Null);
        let layer = self.art.image(
            s(id),
            s(&item["backdrop_revision"]),
            true,
            -1,
            if detail { 430 } else { 290 },
            true,
        );
        if !detail {
            layer.add_css_class("hero")
        } else {
            layer.remove_css_class("media")
        }
        let shade = col(0);
        shade.add_css_class("shade");
        layer.add_overlay(&shade);
        let body = col(12);
        body.set_valign(Align::End);
        pad(&body, if self.compact { 16 } else { 34 }, 32);
        let series = s(&item["series_title"]);
        let label = if series.is_empty() {
            s(&item["title"])
        } else {
            series
        };
        let name = text(
            label,
            if self.compact {
                "compact-title"
            } else {
                "hero-title"
            },
        );
        name.set_max_width_chars(22);
        let brand = gtk::Overlay::new();
        let fixed = col(0);
        fixed.set_height_request(if self.compact { 62 } else { 82 });
        brand.set_child(Some(&fixed));
        let title_art = self
            .art
            .artwork(s(&item["logo"]), "", false, true, Some(&name));
        title_art.set_halign(Align::Start);
        title_art.set_width_request(if self.compact { 220 } else { 310 });
        if item["kind"] == "Episode" && item["series"].is_string() {
            let link = self.bus.btn(
                "",
                "",
                "flat series-link",
                json!({"action":"page","kind":"episodes","id":item["series"],"title":series}),
            );
            link.set_child(Some(&title_art));
            link.set_halign(Align::Start);
            link.set_cursor_from_name(Some("pointer"));
            let tip = format!("Open {series}");
            link.set_tooltip_text(Some(&tip));
            link.update_property(&[gtk::accessible::Property::Label(&tip)]);
            brand.add_overlay(&link);
        } else {
            brand.add_overlay(&title_art);
        }
        body.append(&brand);
        let resume = n(&item["resume"]);
        let mut info = vec![];
        if !series.is_empty() {
            info.push(title(item))
        } else if let Some(y) = item["year"].as_u64() {
            info.push(y.to_string())
        }
        if n(&item["duration"]) > 0 {
            info.push(format!(
                "{} min{}",
                n(&item["duration"]).saturating_sub(resume).div_ceil(60000),
                if resume > 0 { " left" } else { "" }
            ))
        }
        info.extend(list(&d["genres"]).iter().take(2).map(|v| s(v).to_string()));
        body.append(&text(&info.join("   ·   "), "caption"));
        if detail {
            let summary = text(s(&d["summary"]), "");
            summary.set_lines(3);
            summary.set_height_request(57);
            summary.set_yalign(0.);
            summary.set_wrap(true);
            summary.set_max_width_chars(58);
            summary.set_halign(Align::Start);
            body.append(&summary)
        }
        let actions = row(8);
        let play = if matches!(s(&item["kind"]), "Series" | "Episode") {
            "play_queue"
        } else {
            "play"
        };
        let caption = if resume == 0 {
            "Play".into()
        } else if detail {
            format!("Resume {}", clock(resume))
        } else {
            "Resume".into()
        };
        actions.append(&self.bus.btn(
            &caption,
            "play",
            "pill primary",
            json!({"action":play,"id":id}),
        ));
        if detail && resume > 0 {
            actions.append(&self.bus.tool(
                "start-over",
                "Start over",
                json!({"action":play,"id":id,"position":0}),
            ))
        }
        if !detail {
            actions.append(&self.bus.btn("Details", "info", "pill glass", open(item)))
        }
        let saved = d["watchlisted"] == true
            || list(&self.home["watchlist"]).iter().any(|x| x["id"] == *id);
        let b = self.bus.tool(
            if saved { "check" } else { "add" },
            if saved {
                "Remove from Watchlist"
            } else {
                "Add to Watchlist"
            },
            json!({"action":"watchlist","id":id,"value":!saved}),
        );
        b.add_css_class("glass");
        actions.append(&b);
        if detail {
            let b = self
                .bus
                .tool("download", "Download", json!({"action":"plan","id":id}));
            b.add_css_class("glass");
            actions.append(&b)
        }
        let more = self
            .bus
            .tool("more", "More actions", json!({"ui":"more","item":item}));
        more.add_css_class("glass");
        actions.append(&more);
        body.append(&actions);
        layer.add_overlay(&body);
        page.append(&layer)
    }
    fn details(&mut self, page: &gtk::Box, d: &Value) {
        let item = &d["item"];
        let id = &item["id"];
        if list(&d["cuts"]).len() > 1 {
            let cuts = row(8);
            for c in list(&d["cuts"]) {
                let b = self.bus.btn(
                    &format!(
                        "{} · {} min",
                        s(&c["title"]),
                        n(&c["duration"]).div_ceil(60000)
                    ),
                    "",
                    if c["id"] == *id {
                        "suggested-action"
                    } else {
                        ""
                    },
                    json!({"action":"details","id":c["id"],"replace":true}),
                );
                cuts.append(&b)
            }
            page.append(&cuts)
        }
        let r = adw::WrapBox::builder()
            .child_spacing(8)
            .line_spacing(8)
            .build();
        let formats = gtk::Stack::new();
        formats.set_hhomogeneous(false);
        formats.set_transition_type(gtk::StackTransitionType::Crossfade);
        formats.set_transition_duration(if self.motion() { 140 } else { 0 });
        let copies: Vec<_> = list(&d["versions"])
            .iter()
            .filter(|v| v["playable"] != false)
            .collect();
        if !copies.is_empty() {
            let labels: Vec<_> = copies
                .iter()
                .map(|v| {
                    format!(
                        "{} · {}",
                        s(&v["label"]),
                        v["provider"]
                            .as_str()
                            .unwrap_or(s(&self.account["provider"]))
                    )
                })
                .collect();
            let ids: Vec<_> = copies.iter().map(|v| v["id"].clone()).collect();
            for (index, copy) in copies.iter().enumerate() {
                let info = adw::WrapBox::builder()
                    .child_spacing(7)
                    .line_spacing(6)
                    .build();
                for label in file_formats(copy) {
                    info.append(&text(&label, "format"));
                }
                formats.add_named(&info, Some(&index.to_string()));
            }
            let chosen = self.version.clone();
            // The first cached response may contain only one server. Keep the
            // automatic choice until the viewer explicitly picks a version.
            let i = ids.iter().position(|id| *id == *chosen.borrow());
            if i.is_none() {
                *chosen.borrow_mut() = Value::Null;
            }
            let active = i.unwrap_or(0);
            formats.set_visible_child_name(&active.to_string());
            let info = formats.clone();
            let selector = pick(
                &labels.iter().map(String::as_str).collect::<Vec<_>>(),
                active,
                move |i| {
                    *chosen.borrow_mut() = ids[i].clone();
                    info.set_visible_child_name(&i.to_string());
                },
            );
            selector.set_tooltip_text(Some("Version"));
            r.append(&selector)
        }
        if !item["series"].is_null() {
            r.append(&self.bus.btn("All episodes","shows","",json!({"action":"page","kind":"episodes","id":item["series"],"title":item["series_title"]})))
        }
        r.append(
            &self
                .bus
                .btn("Cast", "cast", "", json!({"action":"receivers"})),
        );
        r.append(
            &self
                .bus
                .btn("Watch Together", "party", "", json!({"ui":"party"})),
        );
        r.append(&self.bus.btn(
            if item["watched"] == true {
                "Mark unwatched"
            } else {
                "Mark watched"
            },
            "watched",
            "flat",
            json!({"action":"watched","id":id,"value":item["watched"]!=true}),
        ));
        page.append(&r);
        if !copies.is_empty() {
            page.append(&formats);
        }
        let cast = list(&d["cast"]);
        let people = if cast.is_empty() {
            list(&d["people"])
        } else {
            cast
        };
        if !people.is_empty() {
            let h = heading("Cast & Crew");
            let names = row(18);
            for p in people {
                let name = p.as_str().unwrap_or(s(&p["name"]));
                let b = self.bus.btn(
                    "",
                    "",
                    "flat tile",
                    json!({"action":"page","kind":"person","id":p["id"],"title":name}),
                );
                let card = col(5);
                let photo = self
                    .art
                    .image(s(&p["portrait"]), "", false, 116, 116, false);
                photo.add_css_class("round");
                if p["portrait"].is_null() {
                    photo.add_overlay(&icon("account", 40, false))
                }
                card.append(&photo);
                for (v, c) in [(name, "caption"), (s(&p["role"]), "eyebrow")] {
                    let l = text(v, c);
                    l.set_max_width_chars(16);
                    l.set_xalign(0.5);
                    card.append(&l)
                }
                b.set_child(Some(&card));
                b.set_sensitive(p["id"].is_string());
                names.append(&b)
            }
            page.append(&h);
            page.append(&rail(&names, &h))
        }
    }
    fn grid(&mut self, page: &gtk::Box, d: &Value) {
        let m = self.route.clone();
        let kind = s(&m["kind"]);
        let label = match kind {
            "libraries" => "Library",
            "search" => s(&m["query"]),
            "children" => s(&m["item"]["title"]),
            "next_up" => "Up Next",
            "recent" => "Recently Added",
            "resume" => "Continue Watching",
            "favorites" => "Favourites",
            "watchlist" => "Watchlist",
            "collections" => "Collections",
            "playlists" => "Playlists",
            _ => s(&m["title"]),
        };
        let h = heading(label);
        page.append(&h);
        let loading = [const { Value::Null }; 12];
        let items = if d.is_null() {
            &loading[..]
        } else {
            list(&d["items"])
        };
        if kind == "libraries" {
            for item in items {
                let b = self
                    .bus
                    .btn(s(&item["title"]), "library", "provider", open(item));
                b.set_sensitive(!item.is_null());
                page.append(&b)
            }
            for (name, icon, m) in self.destinations().into_iter().take(6) {
                page.append(&self.bus.btn(name, icon, "flat", m))
            }
            return;
        }
        if matches!(kind, "children" | "episodes") {
            let opts = row(8);
            let mut q = m.clone();
            q["offset"] = json!(0);
            q["replace"] = json!(true);
            if m["item"]["kind"] == "Library" {
                let pos = ORDERS.iter().position(|o| m["order"] == *o).unwrap_or(0);
                let bus = self.bus.clone();
                let sort = q.clone();
                opts.append(&pick(
                    &["Title", "Date added", "Release date ↓", "Year", "Reverse"],
                    pos,
                    move |i| {
                        let mut m = sort.clone();
                        m["order"] = json!(ORDERS[i]);
                        bus.send(m)
                    },
                ));
            }
            q["unwatched"] = json!(m["unwatched"] != true);
            opts.append(&self.bus.btn(
                "Unwatched",
                "",
                if m["unwatched"] == true {
                    "suggested-action"
                } else {
                    ""
                },
                q,
            ));
            if matches!(s(&m["item"]["kind"]), "Season" | "Series" | "Playlist") {
                opts.append(&self.bus.tool(
                    "play",
                    "Play all",
                    json!({"action":"play_queue","id":m["id"]}),
                ));
                opts.append(&self.bus.tool(
                    "download",
                    "Download",
                    json!({"action":"plan","id":m["id"]}),
                ))
            }
            page.append(&opts)
        }
        h.append(&self.bus.tool(
            if self.pref.list { "grid" } else { "list" },
            "Change layout",
            json!({"ui":"preferences","key":"list","value":!self.pref.list}),
        ));
        if items.is_empty() {
            page.append(&text("No titles here", "caption"));
            return;
        }
        if self.pref.list {
            for item in items {
                let mut label = title(item);
                if m["order"] == "ReleaseDate" {
                    let date = release_date(item);
                    if !date.is_empty() {
                        label.push_str(&format!(" · {date}"));
                    }
                }
                let b = self.bus.btn(
                    &label,
                    if item["watched"] == true {
                        "check"
                    } else {
                        "poster"
                    },
                    "flat",
                    open(item),
                );
                b.child().unwrap().set_halign(Align::Start);
                b.set_sensitive(!item.is_null());
                page.append(&b)
            }
        } else {
            let grid = gtk::FlowBox::builder()
                .row_spacing(16)
                .column_spacing(10)
                .min_children_per_line(1)
                .max_children_per_line(8)
                .selection_mode(gtk::SelectionMode::None)
                .build();
            for item in items {
                grid.insert(
                    &self.tile(
                        item,
                        kind == "episodes"
                            || m["item"]["kind"] == "Season"
                            || item["kind"] == "Episode",
                    ),
                    -1,
                )
            }
            page.append(&grid)
        }
        if !d["next"].is_null() {
            let mut next = m;
            next["offset"] = d["next"].clone();
            page.append(&self.bus.btn("Next page", "chevron", "pill", next))
        }
    }
}
