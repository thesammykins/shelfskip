use super::*;
use shelfskip_desktop::library_filters::{DURATION, STATUS};
use std::collections::HashSet;

pub(super) mod launch;

pub(super) const ORDERS: [(&str, &str); 12] = [
    ("Title", "Title A–Z"),
    ("Reverse", "Title Z–A"),
    ("Newest", "Date added ↓"),
    ("Newest:ascending", "Date added ↑"),
    ("ReleaseDate", "Release date ↓"),
    ("ReleaseDate:ascending", "Release date ↑"),
    ("Year", "Year ↓"),
    ("Year:ascending", "Year ↑"),
    ("Rating", "Rating ↓"),
    ("Rating:ascending", "Rating ↑"),
    ("LastWatched", "Last watched ↓"),
    ("LastWatched:ascending", "Last watched ↑"),
];

pub(super) fn open_group(group: &Value) -> Value {
    if group["kind"] == "collection" {
        return open(&group["item"]);
    }
    json!({"action":"page","kind":group["kind"],"id":group["id"],"title":group["title"]})
}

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
fn paint(pic: &gtk::Picture, texture: &gdk::Texture) {
    if pic.content_fit() == gtk::ContentFit::Fill {
        pic.set_paintable(Some(&super::home_settings::TopCrop::new(texture)));
    } else {
        pic.set_paintable(Some(texture));
    }
    if let Some(frame) = pic.parent().and_downcast::<gtk::AspectFrame>() {
        frame.set_ratio(texture.width() as f32 / texture.height() as f32);
    }
}
#[derive(Default)]
pub(super) struct Art {
    slots: Vec<Slot>,
    pub pending: HashSet<Key>,
    missing: HashSet<Key>,
    cache: HashMap<Key, (gdk::Texture, Instant)>,
    decoding: Rc<RefCell<Decoded>>,
}
impl Art {
    pub fn reset(&mut self) {
        self.slots.clear();
        self.missing.clear();
        self.pending.clear()
    }
    pub fn image(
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

    pub(super) fn home_poster(&mut self, id: &str, revision: &str, scale: &gtk::Adjustment) -> gtk::Overlay {
        let layer = gtk::Overlay::new();
        layer.set_overflow(gtk::Overflow::Hidden);
        layer.add_css_class("media");
        let base = col(0);
        let resize = |base: &gtk::Box, value: f64| {
            let width = (108. + ((value - 108.) / 4.).round() * 4.) as i32;
            base.set_size_request(width, (width * 8 + 2) / 5);
        };
        resize(&base, scale.value());
        scale.connect_closure("value-changed", false, glib::closure_local!(
            #[watch]
            base,
            move |scale: gtk::Adjustment| resize(&base, scale.value())
        ));
        layer.set_child(Some(&base));
        layer.add_overlay(&self.artwork(id, revision, false, false, None));
        let stack = layer.last_child().and_downcast::<gtk::Stack>().unwrap();
        if let Some(pic) = stack.child_by_name("art").and_downcast::<gtk::Picture>() {
            pic.set_content_fit(gtk::ContentFit::Fill);
            if let Some(texture) = pic.paintable().and_downcast::<gdk::Texture>() { paint(&pic, &texture); }
        }
        layer
    }
    pub(super) fn guide(&mut self, id: &str) -> gtk::Stack {
        self.artwork(id, "", true, true, None)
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
            // A picture centres in its space, so frame a logo to its own shape
            // and start it where the text below starts.
            let frame = gtk::AspectFrame::new(0., 0.5, 1., false);
            frame.set_child(Some(&pic));
            reveal.add_named(&frame, Some("art"));
        } else {
            reveal.add_child(&col(0));
            if id.starts_with("guide:") {
                let layer = gtk::Overlay::new();
                layer.set_child(Some(&pic));
                let shade = gtk::DrawingArea::new();
                shade.set_can_target(false);
                shade.set_draw_func(|_, cr, width, height| {
                    let gradient = gtk::cairo::LinearGradient::new(0., 0., f64::from(width), 0.);
                    gradient.add_color_stop_rgba(0., 0., 0., 0., 0.87);
                    gradient.add_color_stop_rgba(1., 0., 0., 0., 0.);
                    let _ = cr.set_source(&gradient);
                    cr.rectangle(0., 0., f64::from(width), f64::from(height));
                    let _ = cr.fill();
                });
                layer.add_overlay(&shade);
                reveal.add_named(&layer, Some("art"));
            } else {
                reveal.add_named(&pic, Some("art"));
            }
        }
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
                paint(&pic, tex);
                reveal.set_transition_duration(0);
                reveal.set_visible_child_name("art");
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
        let inline = e["inline"].as_str().map(str::to_owned);
        if !self.pending.contains(&key) {
            return;
        }
        if path.is_empty() && inline.is_none() {
            self.decoding.borrow_mut().push((generation, key, None));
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
            let image = gio::spawn_blocking(move || {
                let bytes = match inline {
                    Some(data) => shelfskip_core::Image::decode_inline(&data)?,
                    None => std::fs::read(path).ok()?,
                };
                decode(&bytes)
            })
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
            let Some(img) = img else {
                self.missing.insert(key);
                continue;
            };
            let t = texture(img);
            let now = Instant::now();
            for slot in &mut self.slots {
                if slot.key.id == key.id
                    && slot.key.wide == key.wide
                    && slot.key.revision == key.revision
                    && key.bucket > slot.shown
                {
                    paint(&slot.pic, &t);
                    slot.reveal
                        .set_transition_duration(if motion { 220 } else { 0 });
                    slot.reveal.set_visible_child_name("art");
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
                self.missing.remove(&slot.key);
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
fn hdr(copy: &Value, profile: bool) -> String {
    match s(&copy["hdr_format"]) {
        "DolbyVision" => match n(&copy["dolby_vision_profile"]) {
            p if profile && p > 0 => format!("Dolby Vision profile {p}"),
            _ => "Dolby Vision".into(),
        },
        "Hdr10Plus" => "HDR10+".into(),
        "Sdr" | "Hdr" | "Hdr10" | "Hlg" => s(&copy["hdr_format"]).to_ascii_uppercase(),
        _ => String::new(),
    }
}
fn sound(track: &Value) -> String {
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
    parts.join(" ").trim().to_owned()
}
fn format_button(button: &gtk::Button, copy: &Value) {
    let badges: Vec<_> = list(&copy["format_badges"])
        .iter()
        .filter_map(Value::as_str)
        .collect();
    button.set_visible(!badges.is_empty());
    let line = row(6);
    for name in &badges {
        let badge = row(4);
        badge.add_css_class("frame");
        if name.starts_with("Dolby ") || *name == "TrueHD" {
            badge.append(&icon("format-dolby", 15, false));
        }
        badge.append(&text(name, "caption"));
        pad(&badge, 1, 0);
        line.append(&badge);
    }
    button.set_child(Some(&line));
    button.update_property(&[gtk::accessible::Property::Label(&format!(
        "{}. File details",
        badges.join(", ")
    ))]);
}

fn title_facts(facts: &str, ratings: &Value) -> impl IsA<gtk::Widget> {
    let line = adw::WrapBox::builder()
        .child_spacing(12)
        .line_spacing(2)
        .build();
    if !facts.is_empty() {
        line.append(&text(facts, "caption"));
    }
    for rating in list(ratings) {
        let label = s(&rating["label"]);
        if let Some(url) = rating["review_url"].as_str() {
            let link = gtk::LinkButton::with_label(url, label);
            link.add_css_class("flat");
            link.update_property(&[gtk::accessible::Property::Label(&format!(
                "{label}, open reviews"
            ))]);
            line.append(&link);
        } else {
            line.append(&text(label, "caption"));
        }
    }
    line
}
/// Everything the server reports about one copy. Missing values are left out.
pub(super) fn file_details(copy: &Value) -> Vec<(&'static str, String)> {
    let (w, h) = (n(&copy["width"]), n(&copy["height"]));
    let mut rows = vec![
        ("Container", s(&copy["container"]).to_ascii_uppercase()),
        (
            "Size",
            match n(&copy["size_bytes"]) {
                0 => String::new(),
                bytes => size(bytes),
            },
        ),
        (
            "Dimensions",
            if w > 0 && h > 0 {
                format!("{w} × {h}")
            } else {
                String::new()
            },
        ),
        ("Video", s(&copy["codec"]).to_ascii_uppercase()),
        ("Dynamic range", hdr(copy, true)),
        (
            "Bitrate",
            match n(&copy["bitrate_bps"]) {
                0 => String::new(),
                rate => format!("{:.1} Mbps", rate as f64 / 1e6),
            },
        ),
    ];
    rows.extend(list(&copy["audio"]).iter().map(|t| ("Audio", sound(t))));
    rows.extend(list(&copy["subtitle_tracks"]).iter().map(|t| {
        let mut parts = vec![s(&t["language"]).to_owned(), s(&t["codec"]).to_uppercase()];
        for (key, label) in [("forced", "Forced"), ("external", "Separate file")] {
            if t[key] == true {
                parts.push(label.into())
            }
        }
        parts.retain(|p| !p.is_empty());
        ("Subtitles", parts.join(" · "))
    }));
    rows.retain(|(_, value)| !value.is_empty());
    rows
}
pub(super) fn copies(details: &Value) -> Vec<&Value> {
    list(&details["versions"])
        .iter()
        .filter(|v| v["playable"] != false)
        .collect()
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
fn library_flow() -> gtk::FlowBox {
    gtk::FlowBox::builder()
        .row_spacing(16)
        .column_spacing(10)
        .min_children_per_line(1)
        .max_children_per_line(8)
        .selection_mode(gtk::SelectionMode::None)
        .build()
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
    rail::Rail::scroll(&sc)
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
pub(super) fn play_action(item: &Value) -> &'static str {
    if matches!(s(&item["kind"]), "Series" | "Episode") {
        "play_queue"
    } else {
        "play"
    }
}
impl Ui {
    fn extras(&self, page: &gtk::Box, extras: &Value) {
        if list(extras).is_empty() {
            return;
        }
        page.append(&heading("Trailers & Extras"));
        let clips = adw::WrapBox::builder()
            .child_spacing(8)
            .line_spacing(8)
            .build();
        for extra in list(extras) {
            let label = format!("{} · {}", s(&extra["title"]), s(&extra["kind"]));
            clips.append(&self.bus.btn(
                &label,
                "play",
                "flat",
                json!({"action":"play_extra","id":extra["id"]}),
            ));
        }
        page.append(&clips);
    }
    pub(super) fn watchlisted(&self, id: &Value, details: &Value) -> bool {
        details["watchlisted"] == true
            || list(&self.home["watchlist"]).iter().any(|x| x["id"] == *id)
    }
    /// The … button, holding what doesn't fit or is used less often.
    fn more(&self, items: Vec<(&str, &str, Value)>) -> gtk::MenuButton {
        let more = gtk::MenuButton::builder()
            .child(&icon("more", 18, false))
            .tooltip_text("More actions")
            .popover(&self.links(items))
            .valign(Align::Center)
            .build();
        more.update_property(&[gtk::accessible::Property::Label("More actions")]);
        for class in ["flat", "circular", "glass"] {
            more.add_css_class(class)
        }
        more
    }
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
        self.library_tiles = None;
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
                let p = self.art.image("", "", true, -1, if self.compact { 195 } else { 290 }, false);
                p.add_css_class("hero");
                page.append(&p);
                for wide in [true, false] {
                    self.shelf(&page, "", "", wide, &[const { Value::Null }; 6], None);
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
                    let slider = self.home_poster_size();
                    let scale = slider.adjustment();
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
                    page.append(&slider);
                    for shelf in list(&d["rows"]) {
                        let key = s(&shelf["id"]);
                        let label = s(&shelf["title"]);
                        if key == "live.channels" {
                            let h = heading(label);
                            let cards = row(12);
                            for channel in list(&shelf["channels"]) {
                                let card = row(4);
                                let label = format!("{}  {}", s(&channel["number"]), s(&channel["name"]));
                                let tune = self.bus.btn(label.trim(), "live-tv", "", json!({"action":"tune","pin":channel["id"]}));
                                tune.set_size_request(190, 66);
                                card.append(&tune);
                                card.append(&self.more(vec![("Unpin from Home", "pin", json!({"action":"set_channel_pin","id":channel["id"],"pinned":false}))]));
                                cards.append(&card);
                            }
                            page.append(&h);
                            page.append(&rail(&cards, &h));
                            continue;
                        }
                        if shelf["failed"] == true {
                            page.append(&self.bus.btn(
                                &format!("{label} couldn't load. Try again"),
                                "refresh",
                                "flat",
                                json!({"ui":"refresh"}),
                            ));
                        }
                        let items = list(&shelf["items"]);
                        if !items.is_empty() {
                            self.shelf(
                                &page,
                                key,
                                label,
                                shelf["wide"]
                                    .as_bool()
                                    .unwrap_or(matches!(key, "resume" | "next_up")),
                                items,
                                Some(&scale),
                            );
                        }
                    }
                    if !list(&d["watchlist"]).is_empty() {
                        self.shelf(
                            &page,
                            "watchlist",
                            "Watchlist",
                            false,
                            list(&d["watchlist"]),
                            Some(&scale),
                        );
                    }
                    self.launch.populate(&mut self.art, &d);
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
        let frames = std::cell::Cell::new(0);
        self.body.add_tick_callback(move |_, _| {
            let frame = frames.get() + 1;
            frames.set(frame);
            // The first frame can still have the adjustment from Details.
            if y > 0. && (frame == 1 || a.upper() - a.page_size() < y && frame < 5) {
                return glib::ControlFlow::Continue;
            }
            a.set_value(y);
            glib::ControlFlow::Break
        });
        if !self.data.is_null() {
            self.restore = 0.
        }
    }
    fn shelf(&mut self, page: &gtk::Box, key: &str, label: &str, wide: bool, items: &[Value], scale: Option<&gtk::Adjustment>) {
        let h = heading("");
        if key.is_empty() {
            let line = row(0);
            line.set_size_request(154, 22);
            line.set_margin_top(8);
            line.set_margin_bottom(8);
            line.add_css_class("placeholder");
            h.prepend(&line);
        } else if matches!(key, "resume" | "next_up" | "watchlist" | "recent") {
            h.prepend(&self.bus.btn(label, "chevron", "flat heading", go(key)));
        } else {
            h.prepend(&text(label, "heading"));
        }
        let r = row(16);
        for item in items.iter().take(if key.starts_with("view.") { 20 } else { 18 }) {
            let card = self.tile_with_scale(item, wide, scale);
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
        if !carousel.on_card {
            if carousel.stack.visible_child_name().as_deref() == Some("preview") {
                carousel.select(Some(carousel.index));
            }
        } else if !self.play.active() && self.dialog.is_none() {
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
        self.tile_with_scale(item, wide, None)
    }

    fn tile_with_scale(&mut self, item: &Value, wide: bool, scale: Option<&gtk::Adjustment>) -> gtk::Button {
        let w = tile_width(&self.win, wide);
        let b = self.bus.btn("", "", "flat tile", open(item));
        let body = col(5);
        let scale = scale.filter(|_| !wide);
        if scale.is_none() { body.set_width_request(w); }
        let hidden = item["spoilers_hidden"] == true;
        let poster = if hidden {
            &item["series"]
        } else if wide {
            &item["id"]
        } else {
            item.get("poster")
                .filter(|x| x.is_string())
                .unwrap_or(&item["id"])
        };
        let revision = if hidden {
                ""
            } else {
                s(&item[if wide {
                    "backdrop_revision"
                } else {
                    "poster_revision"
                }])
            };
        let img = if let Some(scale) = scale {
            self.art.home_poster(s(poster), revision, scale)
        } else {
            self.art.image(s(poster), revision, wide, w, if wide { w * 9 / 16 } else { w * 3 / 2 }, false)
        };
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
            img.add_overlay(&check);
            t.push_str(" · Watched")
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
        let sub = if self.route["item"]["kind"] == "Library" {
            item["year"]
                .as_u64()
                .map(|y| y.to_string())
                .unwrap_or_default()
        } else if !series.is_empty() {
            title(item)
        } else if matches!(
            s(&self.route["order"]),
            "ReleaseDate" | "ReleaseDate:ascending"
        ) {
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
        let hidden = item["spoilers_hidden"] == true || !detail && item["kind"] == "Episode";
        let layer = self.art.image(
            s(if hidden { &item["series"] } else { id }),
            if hidden {
                ""
            } else {
                s(&item["backdrop_revision"])
            },
            true,
            -1,
            if detail { 430 } else if self.compact { 195 } else { 290 },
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
        pad(&body, if self.compact { 16 } else { 34 }, if self.compact && !detail { 12 } else { 32 });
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
        body.append(&title_facts(&info.join("   ·   "), &d["ratings"]));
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
        let actions = adw::WrapBox::builder()
            .child_spacing(8)
            .line_spacing(8)
            .build();
        let play = play_action(item);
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
        let glass = |name: &str, on: bool, tip: &str, m: Value| {
            let b = self.bus.tool(name, tip, m);
            b.add_css_class("glass");
            if on {
                b.add_css_class("on");
                b.set_child(Some(&icon(name, 18, true)));
            }
            actions.append(&b);
            b
        };
        if detail && resume > 0 {
            glass(
                "start-over",
                false,
                "Start over",
                json!({"action":play,"id":id,"position":0}),
            );
        }
        if !detail {
            actions.append(&self.bus.btn("Details", "info", "pill glass", open(item)))
        }
        if detail {
            let watched = item["watched"] == true;
            glass(
                "watched",
                watched,
                if watched {
                    "Mark unwatched"
                } else {
                    "Mark watched"
                },
                json!({"action":"watched","id":id,"value":!watched}),
            );
        }
        let saved = self.watchlisted(id, d);
        glass(
            "bookmark",
            saved,
            if saved {
                "Remove from Watchlist"
            } else {
                "Add to Watchlist"
            },
            json!({"action":"watchlist","id":id,"value":!saved}),
        );
        let mut more = vec![];
        if detail
            && matches!(s(&item["kind"]), "Movie" | "Series")
            && let Some(listed) = d["plex_watchlisted"].as_bool()
        {
            more.push((
                if listed {
                    "Remove from Plex Watchlist"
                } else {
                    "Add to Plex Watchlist"
                },
                "bookmark",
                json!({"action":"plex_watchlist","id":id,"value":!listed}),
            ));
        }
        let download = json!({"action":"plan","id":id});
        if detail && !self.compact {
            glass("download", false, "Download", download);
        } else {
            more.push(("Download", "download", download));
        }
        if detail {
            let cast = glass("cast", false, "Cast", json!({"ui":"title_cast_picker"}));
            cast.set_visible(self.can_cast_title());
            self.title_cast_button.set(Some(&cast));
            if matches!(s(&item["kind"]), "Movie" | "Episode" | "Series") {
                more.push((
                    "Add to playlist",
                    "queue",
                    json!({"action":"playlist_choices","id":id}),
                ));
            }
            if matches!(s(&item["kind"]), "Movie" | "Series") && self.collection_editable {
                more.push((
                    "Add to collection",
                    "grid",
                    json!({"action":"playlist_choices","id":id,"collection":true}),
                ));
            }
        }
        more.push(("Watch Together", "party", json!({"ui":"party"})));
        if detail
            && matches!(s(&item["kind"]), "Movie" | "Episode")
            && list(&d["versions"])
                .iter()
                .any(|copy| copy["playable"] != false)
        {
            more.push((
                "Find subtitles",
                "subtitles",
                json!({"action":"play","id":id,"find_subtitles":true}),
            ));
        }
        if list(&self.home["resume"])
            .iter()
            .any(|row| row["id"] == *id)
            || self.route["kind"] == "resume"
                && list(&self.data["items"]).iter().any(|row| row["id"] == *id)
            || self.route["id"] == *id && self.route["resume_member"] == true
        {
            more.push((
                "Remove from Continue Watching",
                "close",
                json!({"action":"remove_resume","id":id}),
            ));
        }
        if (self.account["provider"] == "Jellyfin") != s(id).starts_with("b:") {
            let favourite = item["favorite"] == true;
            more.push((
                if favourite {
                    "Remove from Favourites"
                } else {
                    "Add to Favourites"
                },
                "star",
                json!({"action":"favorite","id":id,"value":!favourite}),
            ))
        }
        if detail && !item["series"].is_null() {
            more.push((
                "All episodes",
                "shows",
                json!({"action":"page","kind":"episodes","id":item["series"],"title":series}),
            ))
        }
        if !copies(d).is_empty() {
            more.push(("File details", "info", json!({"ui":"files"})))
        }
        if let Some(enabled) = d["hide_spoilers"].as_bool() {
            more.push((
                if enabled {
                    "Stop hiding pictures and plots"
                } else {
                    "Hide unwatched pictures and plots"
                },
                "appearance",
                json!({"ui":"hide_spoilers","value":!enabled}),
            ));
        }
        if d["spoilers_hidden"] == true {
            more.push((
                "Show pictures and plots",
                "appearance",
                json!({"ui":"reveal_spoilers"}),
            ));
        }
        actions.append(&self.more(more));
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
        let copies = copies(d);
        if !copies.is_empty() {
            let mut labels: Vec<_> = copies
                .iter()
                .map(|v| {
                    format!(
                        "{} · {}",
                        v["format_resolution"].as_str().unwrap_or(s(&v["label"])),
                        v["server_name"]
                            .as_str()
                            .filter(|name| !name.is_empty())
                            .or_else(|| v["provider"].as_str())
                            .unwrap_or(s(&self.account["provider"]))
                    )
                })
                .collect();
            // Two copies that read the same are told apart by size.
            let same = labels.clone();
            for (label, copy) in labels.iter_mut().zip(&copies) {
                if same.iter().filter(|l| *l == label).count() > 1 && n(&copy["size_bytes"]) > 0 {
                    label.push_str(&format!(" · {}", size(n(&copy["size_bytes"]))));
                }
            }
            let ids: Vec<_> = copies.iter().map(|v| v["id"].clone()).collect();
            let formats: Vec<_> = copies.iter().map(|v| (*v).clone()).collect();
            let chosen = self.version.clone();
            // The first cached response may contain only one server. Keep the
            // automatic choice until the viewer explicitly picks a version.
            let i = ids.iter().position(|id| *id == *chosen.borrow());
            if i.is_none() {
                *chosen.borrow_mut() = Value::Null;
            }
            let active = i.unwrap_or(0);
            let info = gtk::Button::new();
            format_button(&info, &formats[active]);
            info.add_css_class("flat");
            info.set_tooltip_text(Some("File details"));
            let bus = self.bus.clone();
            info.connect_clicked(move |_| bus.send(json!({"ui":"files"})));
            let line = info.clone();
            let selector = pick(
                &labels.iter().map(String::as_str).collect::<Vec<_>>(),
                active,
                move |i| {
                    *chosen.borrow_mut() = ids[i].clone();
                    format_button(&line, &formats[i]);
                },
            );
            selector.set_tooltip_text(Some("Version"));
            r.append(&selector);
            r.append(&info);
            page.append(&r)
        }
        self.extras(page, &d["extras"]);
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
        self.season_together = None;
        if kind == "libraries" {
            let customize = self.shortcut_customize_button("library");
            self.shortcuts.customize = customize.downgrade();
            h.append(&customize);
        } else if kind == "children" && m["item"]["kind"] == "Season" && !d.is_null() {
            let ids: Vec<_> = list(&d["items"]).iter().filter(|v| v["kind"] == "Episode")
                .filter_map(|v| v["id"].as_str().map(str::to_owned)).collect();
            let together = super::panels::SeasonTogether::new(&self.bus, s(&m["id"]), &ids, None);
            together.receive(&self.party);
            together.receive(&json!({"event":"group", "group":self.group}));
            h.append(together.button());
            self.season_together = Some(together);
        }
        page.append(&h);
        let groups = list(&d["groups"]);
        for (kind, label, icon) in [
            ("person_search", "People", "account"),
            ("collection", "Collections & Playlists", "library"),
            ("genre", "Genres", "library"),
        ] {
            let rows = groups
                .iter()
                .filter(|group| group["kind"] == kind)
                .collect::<Vec<_>>();
            if !rows.is_empty() {
                page.append(&heading(label));
                let buttons = adw::WrapBox::builder()
                    .child_spacing(8)
                    .line_spacing(8)
                    .build();
                for group in rows {
                    buttons.append(&self.bus.btn(
                        s(&group["title"]),
                        icon,
                        "pill",
                        open_group(group),
                    ));
                }
                page.append(&buttons);
            }
        }
        if !list(&d["ratings"]).is_empty() {
            page.append(&title_facts("", &d["ratings"]));
        }
        if let Some(enabled) = d["hide_spoilers"].as_bool() {
            let mut options = vec![(
                if enabled {
                    "Stop hiding pictures and plots"
                } else {
                    "Hide unwatched pictures and plots"
                },
                "appearance",
                json!({"ui":"hide_spoilers","value":!enabled}),
            )];
            if d["spoilers_hidden"] == true {
                options.push((
                    "Show pictures and plots",
                    "appearance",
                    json!({"ui":"reveal_spoilers"}),
                ));
            }
            let menu = self.more(options);
            menu.set_halign(Align::Start);
            page.append(&menu);
        }
        self.extras(page, &d["extras"]);
        let loading = [const { Value::Null }; 12];
        let downloaded;
        let items = if d.is_null() {
            &loading[..]
        } else if m["downloaded"] == true {
            downloaded = list(&d["items"]).iter().filter(|v| self.ready_ids.contains(s(&v["id"]))).cloned().collect::<Vec<_>>();
            downloaded.as_slice()
        } else {
            list(&d["items"])
        };
        if kind == "libraries" {
            let shortcuts = col(4);
            shortcuts.set_halign(Align::Start);
            shortcuts.add_css_class("library-shortcuts");
            page.append(&shortcuts);
            self.shortcuts.list = shortcuts.downgrade();
            self.refresh_library_shortcuts(None);
            return;
        }
        let library = m["item"]["kind"] == "Library";
        if matches!(kind, "children" | "episodes") {
            let opts = adw::WrapBox::builder()
                .child_spacing(8)
                .line_spacing(8)
                .build();
            let mut q = m.clone();
            q["offset"] = json!(0);
            q["replace"] = json!(true);
            if library {
                let pos = ORDERS
                    .iter()
                    .position(|(key, _)| m["order"] == *key)
                    .unwrap_or(0);
                let bus = self.bus.clone();
                let sort = q.clone();
                let sort = pick(
                    &[
                        "Title",
                        "Date added",
                        "Release date",
                        "Year",
                        "Rating",
                        "Last watched",
                    ],
                    pos / 2,
                    move |i| {
                        let mut m = sort.clone();
                        m["order"] = json!(ORDERS[i * 2].0);
                        bus.send(m)
                    },
                );
                sort.update_property(&[gtk::accessible::Property::Label("Sort by")]);
                opts.append(&sort);
                let ascending = (pos == 0) || (pos > 1 && pos % 2 == 1);
                let mut direction = q.clone();
                direction["order"] = json!(ORDERS[pos ^ 1].0);
                opts.append(&self.bus.tool(
                    if ascending { "up" } else { "down" },
                    if ascending {
                        "Ascending. Switch to descending"
                    } else {
                        "Descending. Switch to ascending"
                    },
                    direction,
                ));
                let filters = self.bus.tool("settings", "Filters", json!({"ui":"library_filters","open":m["filters_open"] != true}));
                if m["filters_open"] == true {
                    filters.add_css_class("suggested-action");
                }
                opts.append(&filters);
            } else {
                q["unwatched"] = json!(m["unwatched"] != true);
                opts.append(&self.bus.btn(
                    "Unwatched", "", if m["unwatched"] == true { "suggested-action" } else { "" }, q,
                ));
            }
            if matches!(
                s(&m["item"]["kind"]),
                "Season" | "Series" | "Playlist" | "Collection"
            ) {
                opts.append(&self.bus.tool(
                    "play",
                    "Play all",
                    json!({"action":"play_queue","id":m["id"]}),
                ));
                opts.append(&self.bus.tool(
                    "download",
                    "Download",
                    json!({"action":"plan","id":m["id"]}),
                ));
                if m["item"]["kind"] == "Playlist" {
                    let more = self.more(vec![
                        (
                            "Shuffle",
                            "play",
                            json!({"action":"play_queue","id":m["id"],"shuffle":true}),
                        ),
                        (
                            "Edit playlist",
                            "queue",
                            json!({"action":"playlist_entries","id":m["id"]}),
                        ),
                    ]);
                    more.remove_css_class("glass");
                    opts.append(&more);
                }
                if m["item"]["kind"] == "Collection" {
                    let mut actions = vec![(
                        "Shuffle",
                        "play",
                        json!({"action":"play_queue","id":m["id"],"shuffle":true}),
                    )];
                    if self.collection_editable {
                        actions.push((
                            "Edit collection",
                            "grid",
                            json!({"action":"playlist_entries","id":m["id"]}),
                        ));
                    }
                    let more = self.more(actions);
                    more.remove_css_class("glass");
                    opts.append(&more);
                }
                if m["item"]["kind"] == "Series" && self.collection_editable {
                    opts.append(&self.bus.btn(
                        "Add to collection",
                        "grid",
                        "flat",
                        json!({"action":"playlist_choices","id":m["id"],"collection":true}),
                    ));
                }
                if matches!(s(&m["item"]["kind"]), "Season" | "Series") {
                    let watched = m["item"]["watched"] == true;
                    let btn = self.bus.tool(
                        "watched",
                        if watched {
                            "Mark unwatched"
                        } else {
                            "Mark watched"
                        },
                        json!({"action":"watched","id":m["id"],"value":!watched}),
                    );
                    if watched {
                        btn.add_css_class("glass");
                        btn.add_css_class("on");
                        btn.set_child(Some(&icon("watched", 18, true)));
                    }
                    opts.append(&btn)
                }
            }
            if library {
                if m["downloaded"] != true && d["library_playback"] == true && (!items.is_empty() || d["next"].is_number()) {
                    let mut play = json!({"action":"play_queue","kind":"children","id":m["id"],"order":m["order"],"direction":m["direction"],"unwatched":m["unwatched"],"filters":m["filters"]});
                    if m["item"]["series"].is_null() {
                        opts.append(&self.bus.tool("play", "Play these titles", play.clone()));
                    }
                    play["shuffle"] = json!(true);
                    opts.append(&self.bus.tool("shuffle", "Shuffle", play));
                }
                let bus = self.bus.clone();
                let view = pick(&["Grid", "List"], self.pref.list.into(), move |i| {
                    bus.send(json!({"ui":"preferences","key":"list","value":i==1}))
                });
                view.set_tooltip_text(Some("View"));
                opts.append(&view);
                let refresh = match self.host.borrow().shortcuts().label("refresh") {
                    Some(key) => format!("Refresh · {key}"),
                    None => "Refresh".into(),
                };
                let mut actions = vec![
                    (refresh.as_str(), "refresh", json!({"ui":"refresh"})),
                    ("Library settings", "settings", json!({"ui":"libraries"})),
                ];
                let scope = &self.home["navigation_scope"];
                let id = &m["id"];
                if scope.is_string() {
                    if m["downloaded"] != true && (m["unwatched"] == true || m["filters"]["hdr"] == true
                        || ["genre", "year", "resolution", "collection", "duration", "status"].iter().any(|key| !m["filters"][*key].is_null()))
                    {
                        actions.push(("Pin this view to Home", "pin", json!({"action":"pin_home_view","scope":scope,"id":id,"order":m["order"],"direction":m["direction"],"unwatched":m["unwatched"],"filters":m["filters"]})));
                    }
                    let pinned = list(&self.home["navigation_libraries"])
                        .iter()
                        .any(|row| row["id"] == *id);
                    actions.push((
                        if pinned {
                            "Unpin from Navigation"
                        } else {
                            "Pin to Navigation"
                        },
                        "pin",
                        json!({"action":"set_library_pin","scope":scope,"id":id,"pinned":!pinned}),
                    ));
                }
                let more = self.more(actions);
                more.remove_css_class("glass");
                opts.append(&more);
            }
            page.append(&opts);
            if library && m["filters_open"] == true {
                let facets = adw::WrapBox::builder()
                    .child_spacing(8)
                    .line_spacing(8)
                    .build();
                let mut route = m.clone();
                route["offset"] = json!(0);
                route["replace"] = json!(true);
                let mut hdr = route.clone();
                hdr["filters"]["hdr"] = json!(m["filters"]["hdr"] != true);
                facets.append(&self.bus.btn(
                    "HDR",
                    "",
                    if m["filters"]["hdr"] == true {
                        "suggested-action"
                    } else {
                        ""
                    },
                    hdr,
                ));
                for (key, label) in [
                    ("genre", "Genre"),
                    ("year", "Year"),
                    ("resolution", "Resolution"),
                    ("collection", "Collection"),
                ] {
                    let current = &m["filters"][key];
                    let value = current
                        .as_str()
                        .map(str::to_owned)
                        .or_else(|| current.as_u64().map(|n| n.to_string()));
                    let values: Vec<_> = list(&m["facet_choices"][key])
                        .iter()
                        .filter_map(Value::as_str)
                        .map(str::to_owned)
                        .collect();
                    let mut labels = vec![label];
                    labels.extend(values.iter().map(String::as_str));
                    let selected = values
                        .iter()
                        .position(|v| Some(v) == value.as_ref())
                        .map_or(0, |i| i + 1);
                    let bus = self.bus.clone();
                    let choice = route.clone();
                    let can_change = !values.is_empty();
                    let captured = values.clone();
                    let dropdown = pick(&labels, selected, move |i| {
                        let mut choice = choice.clone();
                        choice["filters"][key] = i
                            .checked_sub(1)
                            .and_then(|i| captured.get(i))
                            .map_or(Value::Null, |value| {
                                if key == "year" {
                                    json!(value.parse::<u16>().ok())
                                } else {
                                    json!(value)
                                }
                            });
                        bus.send(choice);
                    });
                    dropdown.update_property(&[gtk::accessible::Property::Label(label)]);
                    dropdown.set_sensitive(can_change);
                    facets.append(&dropdown);
                }
                for (key, label, options) in [
                    ("duration", "Duration", DURATION),
                    ("status", "Watch status", STATUS),
                ] {
                    let shows = !m["item"]["series"].is_null();
                    if shows && key == "duration" { continue; }
                    let options = std::iter::once(("", label)).chain(options.iter().copied().filter(|v| !shows || v.0 != "progress")).collect::<Vec<_>>();
                    let active = if key == "status" && m["downloaded"] == true { "downloaded" } else if key == "status" && m["unwatched"] == true { "unwatched" } else { s(&m["filters"][key]) };
                    let selected = options.iter().position(|v| v.0 == active).unwrap_or(0);
                    let labels = options.iter().map(|v| v.1).collect::<Vec<_>>();
                    let bus = self.bus.clone();
                    let choice = route.clone();
                    let dropdown = pick(&labels, selected, move |i| {
                        let mut choice = choice.clone();
                        let value = options[i].0;
                        if key == "status" {
                            choice["unwatched"] = json!(value == "unwatched");
                            choice["downloaded"] = json!(value == "downloaded");
                        }
                        choice["filters"][key] = if matches!(value, "" | "unwatched" | "downloaded") { Value::Null } else { json!(value) };
                        bus.send(choice);
                    });
                    dropdown.update_property(&[gtk::accessible::Property::Label(label)]);
                    facets.append(&dropdown);
                }
                route["unwatched"] = json!(false);
                route["downloaded"] = json!(false);
                route["filters"] = Value::Null;
                facets.append(&self.bus.tool("undo", "Clear filters", route));
                facets.append(&self.bus.tool("close-player", "Close filters", json!({"ui":"library_filters","open":false})));
                if m["facet_choices"] == false {
                    facets.append(&self.bus.btn(
                        "Retry filters",
                        "refresh",
                        "",
                        json!({"action":"library_choices","id":m["id"],"request":self.generation}),
                    ));
                }
                page.append(&facets);
            }
        }
        if items.is_empty() && !(library && d["next"].is_number()) {
            if groups.is_empty() {
                page.append(&text("No titles here", "caption"));
            }
            return;
        }
        if library {
            let tiles: gtk::Widget = if self.pref.list {
                col(22).upcast()
            } else {
                library_flow().upcast()
            };
            self.append_library_tiles(&tiles, items);
            page.append(&tiles);
            self.library_tiles = Some(tiles);
        } else {
            let grid = library_flow();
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
        if !library && !d["next"].is_null() {
            let mut next = m;
            next["offset"] = d["next"].clone();
            page.append(&self.bus.btn("Next page", "chevron", "pill", next))
        }
    }
    pub(super) fn append_library_tiles(&mut self, tiles: &gtk::Widget, items: &[Value]) {
        if let Some(list) = tiles.downcast_ref::<gtk::Box>() {
            for item in items {
                let mut label = title(item);
                if matches!(
                    s(&self.route["order"]),
                    "ReleaseDate" | "ReleaseDate:ascending"
                ) {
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
                list.append(&b);
            }
        } else if let Some(grid) = tiles.downcast_ref::<gtk::FlowBox>() {
            for item in items {
                grid.insert(&self.tile(item, item["kind"] == "Episode"), -1);
            }
        }
    }
}
