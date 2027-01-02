use super::*;
use gtk::{gdk_pixbuf::PixbufLoader, prelude::*};
use std::{ffi::CString, path::Path};

pub fn fonts(cache: &Path) -> anyhow::Result<()> {
    #[link(name = "fontconfig")]
    unsafe extern "C" {
        fn FcConfigAppFontAddFile(config: *mut std::ffi::c_void, file: *const u8) -> i32;
    }
    macro_rules! font {
        ($w:literal) => {
            include_bytes!(concat!(
                "../../../assets/cue/res/font/shelfskip_cue_",
                $w,
                ".ttf"
            ))
            .as_slice()
        };
    }
    for (i, data) in [font!(400), font!(500), font!(600), font!(700), font!(800)]
        .iter()
        .enumerate()
    {
        let file = cache.join(format!("cue-{i}.ttf"));
        if std::fs::read(&file).as_deref().ok() != Some(*data) {
            shelfskip_core::atomic_write(&file, data)?;
        }
        let path = CString::new(file.as_os_str().as_encoded_bytes())?;
        // Fontconfig's null configuration means this process' current font set.
        anyhow::ensure!(
            unsafe { FcConfigAppFontAddFile(std::ptr::null_mut(), path.as_ptr().cast()) } != 0,
            "Cannot load Cue"
        );
    }
    Ok(())
}

pub fn icon(name: &str, size: i32, dark: bool) -> gtk::Image {
    macro_rules! cue { ($($n:literal),*) => {match name { $($n=>include_str!(concat!("../../../assets/cue/svg/", $n, ".svg")),)* _=>"" }} }
    let svg = cue!(
        "home",
        "movies",
        "shows",
        "library",
        "download",
        "live-tv",
        "search",
        "play",
        "shuffle",
        "pause",
        "more",
        "add",
        "info",
        "back",
        "back-10",
        "forward-10",
        "start-over",
        "subtitles",
        "audio",
        "speed",
        "picture-in-picture",
        "volume",
        "mute",
        "settings",
        "offline",
        "party",
        "cast",
        "watched",
        "unwatched",
        "skip-next",
        "queue",
        "chapters",
        "chevron",
        "up",
        "down",
        "undo",
        "pin",
        "pin-outline",
        "refresh",
        "sign-out",
        "account",
        "bookmark",
        "star",
        "star-outline",
        "grid",
        "list",
        "delete",
        "poster",
        "check",
        "versions",
        "close-player",
        "clock",
        "format-dolby",
        "appearance",
        "plex",
        "jellyfin",
        "handle",
        "edit",
        "hide-password"
    );
    if !svg.is_empty()
        && let Ok(loader) = PixbufLoader::with_type("svg")
    {
        loader.set_size(size * 2, size * 2);
        let body = svg.replace("currentColor", if dark { "#161616" } else { "#f9f9f9" });
        if loader
            .write(body.as_bytes())
            .and_then(|_| loader.close())
            .is_ok()
            && let Some(p) = loader.pixbuf()
        {
            let image = gtk::Image::from_paintable(Some(&gdk::Texture::for_pixbuf(&p)));
            image.set_pixel_size(size);
            return image;
        }
    }
    let image = gtk::Image::from_icon_name(name);
    image.set_pixel_size(size);
    image
}
pub fn row(space: i32) -> gtk::Box {
    gtk::Box::new(gtk::Orientation::Horizontal, space)
}
pub fn col(space: i32) -> gtk::Box {
    gtk::Box::new(gtk::Orientation::Vertical, space)
}
pub fn pad(w: &impl IsA<gtk::Widget>, x: i32, y: i32) {
    w.set_margin_start(x);
    w.set_margin_end(x);
    w.set_margin_top(y);
    w.set_margin_bottom(y);
}
pub fn text(s: &str, class: &str) -> gtk::Label {
    let l = gtk::Label::builder()
        .label(s)
        .xalign(0.)
        .ellipsize(gtk::pango::EllipsizeMode::End)
        .build();
    if !class.is_empty() {
        l.add_css_class(class)
    }
    l
}
pub fn spacer() -> gtk::Box {
    let b = row(0);
    b.set_hexpand(true);
    b
}
pub fn clear(b: &gtk::Box) {
    while let Some(w) = b.first_child() {
        b.remove(&w)
    }
}
pub fn button(label: &str, name: &str, class: &str, f: impl Fn() + 'static) -> gtk::Button {
    let b = gtk::Button::new();
    let h = row(7);
    h.set_halign(Align::Center);
    if !name.is_empty() {
        h.append(&icon(
            name,
            if class.contains("transport") { 26 } else { 18 },
            class.contains("primary"),
        ))
    }
    if !label.is_empty() {
        h.append(&text(label, ""))
    }
    for c in class.split_whitespace() {
        b.add_css_class(c)
    }
    b.set_child(Some(&h));
    b.connect_clicked(move |_| f());
    b
}
impl Bus {
    pub fn btn(&self, label: &str, icon: &str, class: &str, m: Value) -> gtk::Button {
        let bus = self.clone();
        button(label, icon, class, move || bus.send(m.clone()))
    }
    pub fn tool(&self, name: &str, tip: &str, m: Value) -> gtk::Button {
        let b = self.btn("", name, "flat circular", m);
        b.set_tooltip_text(Some(tip));
        b.update_property(&[gtk::accessible::Property::Label(tip)]);
        b
    }
}
pub fn pick(labels: &[&str], selected: usize, changed: impl Fn(usize) + 'static) -> gtk::DropDown {
    let d = gtk::DropDown::from_strings(labels);
    d.set_selected(selected as u32);
    d.connect_selected_notify(move |d| {
        if d.selected() != gtk::INVALID_LIST_POSITION {
            changed(d.selected() as usize)
        }
    });
    d
}
pub fn entry(placeholder: &str) -> gtk::Entry {
    gtk::Entry::builder()
        .placeholder_text(placeholder)
        .hexpand(true)
        .build()
}
pub fn scroll(child: &impl IsA<gtk::Widget>) -> gtk::ScrolledWindow {
    gtk::ScrolledWindow::builder()
        .child(child)
        .hscrollbar_policy(gtk::PolicyType::Never)
        .vscrollbar_policy(gtk::PolicyType::External)
        .vexpand(true)
        .build()
}
pub fn clock(ms: u64) -> String {
    let s = ms / 1000;
    if s >= 3600 {
        format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60)
    } else {
        format!("{}:{:02}", s / 60, s % 60)
    }
}
pub fn size(n: u64) -> String {
    if n >= 1_000_000_000 {
        format!("{:.1} GB", n as f64 / 1e9)
    } else {
        format!("{:.1} MB", n as f64 / 1e6)
    }
}
pub fn title(item: &Value) -> String {
    if item["kind"] == "Episode" {
        format!(
            "S{} E{} · {}",
            n(&item["season"]),
            n(&item["number"]),
            s(&item["title"])
        )
    } else {
        s(&item["title"]).into()
    }
}
pub fn decode(bytes: &[u8]) -> Option<image::RgbaImage> {
    let mut r = image::ImageReader::new(std::io::Cursor::new(bytes))
        .with_guessed_format()
        .ok()?;
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(4096);
    limits.max_image_height = Some(4096);
    limits.max_alloc = Some(128 << 20);
    r.limits(limits);
    Some(r.decode().ok()?.into_rgba8())
}
pub fn texture(pic: image::RgbaImage) -> gdk::Texture {
    let (w, h) = pic.dimensions();
    gdk::MemoryTexture::new(
        w as i32,
        h as i32,
        gdk::MemoryFormat::R8g8b8a8,
        &glib::Bytes::from_owned(pic.into_raw()),
        4 * w as usize,
    )
    .upcast()
}
pub fn picture() -> gtk::Picture {
    gtk::Picture::builder()
        .content_fit(gtk::ContentFit::Cover)
        .can_shrink(true)
        .hexpand(true)
        .vexpand(true)
        .build()
}
