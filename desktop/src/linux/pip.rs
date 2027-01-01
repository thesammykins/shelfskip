//! The picture-in-picture window. X11 is the only Linux display protocol that
//! lets an app keep a window on top and place it, so this window uses XWayland
//! on a Wayland desktop. Without it, the desktop's own window menu has the option.
use super::*;
use x11rb::{protocol::xproto::*, rust_connection::RustConnection};

const WIDTH: i32 = 460;
const NARROWEST: i32 = 300;

pub(super) struct Pip {
    window: gtk::Window,
    pub picture: gtk::Picture,
    controls: gtk::Box,
    audio: gtk::Scale,
    mute: gtk::Button,
    pause: gtk::Button,
    seeks: Vec<gtk::Button>,
    line: gtk::Box,
    timeline: gtk::Scale,
    time: gtk::Label,
    left: gtk::Label,
    message: gtk::Label,
    spinner: gtk::Spinner,
    status: Value,
    guest: Rc<Cell<bool>>,
    x11: Option<Rc<X11>>,
    ratio: Rc<Cell<f64>>,
    opened: Instant,
    placed: bool,
    hidden_at: Instant,
    /// Opened because the main window went away, so it closes when that returns.
    pub automatic: bool,
    pub fullscreen: bool,
}

/// The display to open the window on, and whether it is X11.
fn display(win: &adw::ApplicationWindow) -> gdk::Display {
    thread_local!(static X11: Option<gdk::Display> = {
        let name = std::env::var("DISPLAY").ok().filter(|name| !name.is_empty());
        let display = name.and_then(|name| gdk::Display::open(Some(&name)));
        display.filter(|display| display.backend().is_x11()).inspect(theme)
    });
    let own = gtk::prelude::WidgetExt::display(win);
    if own.backend().is_x11() {
        return own;
    }
    X11.with(Clone::clone).unwrap_or(own)
}

impl Pip {
    pub fn new(
        win: &adw::ApplicationWindow,
        bus: &Bus,
        host: Rc<RefCell<shelfskip_desktop::host::Host>>,
        ready: &Value,
        ratio: f64,
        guest: bool,
        automatic: bool,
    ) -> Self {
        let display = display(win);
        let guest_flag = Rc::new(Cell::new(guest));
        let ratio = Rc::new(Cell::new(ratio));
        let window = gtk::Window::builder()
            .title("Shelfskip picture-in-picture")
            .display(&display)
            .decorated(false)
            .default_width(WIDTH)
            .default_height((f64::from(WIDTH) / ratio.get()).round() as i32)
            .build();
        window.add_css_class("shelfskip");
        window.add_css_class("pip");
        let view = gtk::Overlay::new();
        view.add_css_class("video");
        let picture = gtk::Picture::builder()
            .content_fit(gtk::ContentFit::Fill)
            .can_shrink(true)
            .hexpand(true)
            .vexpand(true)
            .build();
        let spinner = gtk::Spinner::builder()
            .width_request(32)
            .height_request(32)
            .halign(Align::Center)
            .valign(Align::Center)
            .can_target(false)
            .build();
        view.add_overlay(&spinner);
        let message = text("", "feedback");
        message.set_can_target(false);
        message.set_halign(Align::Center);
        message.set_valign(Align::Center);
        message.set_visible(false);
        view.add_overlay(&message);

        let controls = col(2);
        controls.add_css_class("scrim");
        controls.set_valign(Align::End);
        let line = row(8);
        let (time, left) = (text("", ""), text("", ""));
        let timeline = gtk::Scale::with_range(gtk::Orientation::Horizontal, 0., 1., 1.);
        timeline.set_hexpand(true);
        timeline.set_draw_value(false);
        timeline.set_tooltip_text(Some("Seek"));
        let b = bus.clone();
        let g = guest_flag.clone();
        timeline.connect_change_value(move |_, _, v| {
            if !g.get() {
                b.send(json!({"ui":"control","name":"seek","value":v.max(0.) as u64}));
            }
            Propagation::Proceed
        });
        line.append(&time);
        line.append(&timeline);
        line.append(&left);
        controls.append(&line);
        let bar = gtk::CenterBox::new();
        let sound = row(2);
        let mute = bus.tool("volume", "Mute (M)", json!({"ui":"control","name":"mute"}));
        let audio = gtk::Scale::with_range(
            gtk::Orientation::Horizontal,
            0.,
            shelfskip_desktop::MAX_VOLUME.into(),
            1.,
        );
        audio.set_width_request(92);
        audio.set_draw_value(false);
        audio.set_tooltip_text(Some("Player volume"));
        let b = bus.clone();
        audio.connect_change_value(move |_, _, v| {
            b.send(json!({"ui":"control","name":"volume","value":v}));
            Propagation::Proceed
        });
        sound.append(&mute);
        sound.append(&audio);
        bar.set_start_widget(Some(&sound));
        let transport = row(2);
        let pause = bus.tool(
            "pause",
            if guest {
                "Ask to pause"
            } else {
                "Play or pause (Space)"
            },
            json!({"ui":"control","name":"pause"}),
        );
        let mut seeks = Vec::new();
        for (i, image) in ["back-10", "forward-10"].into_iter().enumerate() {
            let seek = bus.tool(image, "", json!({"ui":"seek","skip":i}));
            seek.set_child(Some(&icon(image, 24, false)));
            transport.append(&seek);
            if i == 0 {
                transport.append(&pause);
            }
            seeks.push(seek);
        }
        bar.set_center_widget(Some(&transport));
        let end = row(2);
        end.append(&bus.tool(
            "view-restore-symbolic",
            "Return to Shelfskip (Esc)",
            json!({"ui":"pip"}),
        ));
        end.append(&bus.tool(
            "window-close-symbolic",
            "Stop playback",
            json!({"action":"stop"}),
        ));
        bar.set_end_widget(Some(&end));
        controls.append(&bar);
        view.add_overlay(&controls);
        view.set_child(Some(&rail::Rail::video(&picture, None, &controls)));
        window.set_child(Some(&view));

        let motion = gtk::EventControllerMotion::new();
        let b = bus.clone();
        motion.connect_motion(move |_, _, _| b.send(json!({"ui":"motion"})));
        view.add_controller(motion);
        let click = gtk::GestureClick::new();
        let b = bus.clone();
        click.connect_released(move |_, count, _, _| {
            if count == 2 {
                b.send(json!({"ui":"pip"}))
            }
        });
        picture.add_controller(click);
        let drag = gtk::GestureDrag::new();
        drag.connect_drag_update(|g, dx, dy| {
            if dx.hypot(dy) >= 5.
                && let Some(widget) = g.widget()
                && let Some((surface, device, x, y, time)) = pointer(g, &widget)
            {
                g.set_state(gtk::EventSequenceState::Claimed);
                surface.begin_move(&device, 1, x, y, time);
                g.reset()
            }
        });
        picture.add_controller(drag);
        let menu = gtk::GestureClick::builder().button(3).build();
        menu.connect_pressed(|g, _, _, _| {
            if let Some(event) = g.current_event()
                && let Some(surface) = g.widget().and_then(|w| toplevel(&w))
            {
                surface.show_window_menu(&event);
            }
        });
        picture.add_controller(menu);
        let keys = gtk::EventControllerKey::new();
        let b = bus.clone();
        let g = guest_flag.clone();
        keys.connect_key_pressed(move |_, key, _, mods| {
            if key == gdk::Key::Escape {
                b.send(json!({"ui":"pip"}));
                return Propagation::Stop;
            }
            let Some(chord) = player::chord(key, mods) else {
                return Propagation::Proceed;
            };
            let found = host.borrow().shortcuts().find(true, &chord);
            let Some(action) = found else {
                return Propagation::Proceed;
            };
            let message = match action.id {
                "pause" | "mute" | "back_1" | "back_5" | "back_60" | "back_600" | "forward_1"
                | "forward_5" | "forward_60" | "forward_600" => player::command(action.id),
                _ => None,
            };
            let Some(message) = message else {
                return Propagation::Proceed;
            };
            if g.get() && !matches!(action.id, "pause" | "mute") {
                return Propagation::Stop;
            }
            b.send(message);
            Propagation::Stop
        });
        keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        window.add_controller(keys);
        let b = bus.clone();
        window.connect_close_request(move |_| {
            b.send(json!({"action":"stop"}));
            Propagation::Stop
        });

        gtk::prelude::WidgetExt::realize(&window);
        let x11 = X11::new(&window).map(Rc::new);
        for (h, v, edge, cursor) in [
            (
                Align::Start,
                Align::Start,
                gdk::SurfaceEdge::NorthWest,
                "nw-resize",
            ),
            (
                Align::End,
                Align::Start,
                gdk::SurfaceEdge::NorthEast,
                "ne-resize",
            ),
            (
                Align::Start,
                Align::End,
                gdk::SurfaceEdge::SouthWest,
                "sw-resize",
            ),
            (
                Align::End,
                Align::End,
                gdk::SurfaceEdge::SouthEast,
                "se-resize",
            ),
        ] {
            let corner = row(0);
            corner.set_size_request(14, 14);
            corner.set_halign(h);
            corner.set_valign(v);
            corner.set_cursor_from_name(Some(cursor));
            let drag = gtk::GestureDrag::new();
            if let Some(x11) = &x11 {
                let start = Rc::new(Cell::new(None));
                let (x, from) = (x11.clone(), start.clone());
                drag.connect_drag_begin(move |_, _, _| from.set(x.bounds().zip(x.pointer())));
                let (x, ratio) = (x11.clone(), ratio.clone());
                drag.connect_drag_update(move |_, _, _| {
                    if let Some((bounds, from)) = start.get()
                        && let Some(at) = x.pointer()
                    {
                        x.stretch(bounds, at[0] - from[0], edge, ratio.get());
                    }
                });
            } else {
                drag.connect_drag_begin(move |g, _, _| {
                    if let Some(widget) = g.widget()
                        && let Some((surface, device, x, y, time)) = pointer(g, &widget)
                    {
                        surface.begin_resize(edge, Some(&device), 1, x, y, time);
                        g.reset()
                    }
                });
            }
            corner.add_controller(drag);
            view.add_overlay(&corner);
        }
        let live = ready["item"]["kind"] == "Channel";
        line.set_visible(!live);
        for seek in &seeks {
            seek.set_visible(!live);
        }
        window.present();
        Self {
            window,
            picture,
            controls,
            audio,
            mute,
            pause,
            seeks,
            line,
            timeline,
            time,
            left,
            message,
            spinner,
            status: Value::Null,
            guest: guest_flag,
            x11,
            ratio,
            opened: Instant::now(),
            placed: false,
            hidden_at: Instant::now(),
            automatic,
            fullscreen: win.is_fullscreen(),
        }
    }

    pub fn show(&mut self, seconds: u64) {
        self.hidden_at = Instant::now() + Duration::from_secs(seconds);
        self.controls.set_visible(true);
        self.window.set_cursor_from_name(None);
    }

    pub fn ready(&mut self, ready: &Value) {
        let live = ready["item"]["kind"] == "Channel";
        self.line.set_visible(!live);
        for seek in &self.seeks {
            seek.set_visible(!live);
        }
    }

    pub fn set_guest(&mut self, guest: bool) {
        self.guest.set(guest);
        let label = if guest {
            "Ask to pause"
        } else {
            "Play or pause (Space)"
        };
        self.pause.set_tooltip_text(Some(label));
        self.pause
            .update_property(&[gtk::accessible::Property::Label(label)]);
        let playing = self.status["ended"] != true;
        self.line.set_sensitive(playing && !guest);
        for seek in &self.seeks {
            seek.set_sensitive(playing && !guest);
        }
    }

    pub fn set_skips(&self, skips: [u64; 2]) {
        player::show_skips(&self.seeks, skips, 24);
    }

    pub fn update(&mut self, e: &Value) {
        if self.status["paused"] != e["paused"] {
            let glyph = if e["paused"] == true { "play" } else { "pause" };
            self.pause.set_child(Some(&icon(glyph, 28, false)));
            // Paused or finished, the controls stay up.
            self.show(0);
        }
        if self.status["muted"] != e["muted"] {
            let muted = e["muted"] == true;
            self.mute.set_child(Some(&icon(
                if muted { "mute" } else { "volume" },
                18,
                false,
            )));
            self.mute
                .set_tooltip_text(Some(if muted { "Unmute (M)" } else { "Mute (M)" }));
        }
        let (at, duration) = (n(&e["position"]), n(&e["duration"]));
        self.time.set_label(&clock(at));
        self.left
            .set_label(&format!("−{}", clock(duration.saturating_sub(at))));
        self.timeline.set_range(0., duration.max(1) as f64);
        self.timeline.set_value(at as f64);
        self.spinner
            .set_spinning(e["buffering"] == true || e["switching"] == true);
        // The window keeps the shape of the film, without mpv's black bars.
        if let Some(ratio) = e["video"]["aspect"].as_f64() {
            let ratio = ratio.clamp(1., 3.);
            if (ratio - self.ratio.get()).abs() > 0.01 {
                self.ratio.set(ratio);
                self.placed = false;
            }
        }
        // After the last frame there is only Return, for the next episode, or Stop.
        let playing = e["ended"] != true;
        let guest = self.guest.get();
        self.line.set_sensitive(playing && !guest);
        self.pause.set_sensitive(playing);
        for seek in &self.seeks {
            seek.set_sensitive(playing && !guest);
        }
        self.status = e.clone();
    }

    pub fn volume(&self, percent: f64) {
        self.audio.set_value(percent);
    }

    pub fn tick(&mut self, feedback: Option<&str>, hide_after: u64) {
        // The window manager can only place a window it already manages.
        if !self.placed && self.opened.elapsed() >= Duration::from_millis(80) {
            self.placed = match &self.x11 {
                Some(x11) => x11.managed() && x11.place(&self.window, self.ratio.get()),
                None => {
                    let width = self.window.width().max(NARROWEST);
                    self.window
                        .set_default_size(width, (f64::from(width) / self.ratio.get()) as i32);
                    true
                }
            };
        }
        self.audio.set_visible(self.window.width() >= 400);
        self.message.set_visible(feedback.is_some());
        self.message.set_label(feedback.unwrap_or_default());
        if hide_after > 0
            && self.status["paused"] == false
            && self.controls.is_visible()
            && Instant::now() >= self.hidden_at
        {
            self.controls.set_visible(false);
        }
    }
}

impl Drop for Pip {
    fn drop(&mut self) {
        self.window.destroy();
    }
}

fn toplevel(widget: &gtk::Widget) -> Option<gdk::Toplevel> {
    widget.native()?.surface()?.downcast().ok()
}

fn pointer(
    gesture: &gtk::GestureDrag,
    widget: &gtk::Widget,
) -> Option<(gdk::Toplevel, gdk::Device, f64, f64, u32)> {
    let event = gesture.current_event()?;
    let (x, y) = event.position()?;
    Some((toplevel(widget)?, event.device()?, x, y, event.time()))
}

x11rb::atom_manager! {
    Atoms: AtomsCookie {
        WM_STATE,
        _NET_WM_STATE,
        _NET_WM_STATE_ABOVE,
        _NET_WM_STATE_STICKY,
        _NET_WM_STATE_SKIP_TASKBAR,
        _NET_MOVERESIZE_WINDOW,
    }
}

struct X11 {
    conn: RustConnection,
    atoms: Atoms,
    root: u32,
    xid: u32,
    placed: Cell<bool>,
    scale: i32,
}

impl X11 {
    fn new(window: &gtk::Window) -> Option<Self> {
        let surface = window.surface()?;
        let display = surface.display();
        if !display.backend().is_x11() {
            return None;
        }
        unsafe extern "C" {
            fn gdk_x11_surface_get_xid(surface: *mut gdk::ffi::GdkSurface) -> std::ffi::c_ulong;
        }
        // SAFETY: this realized surface belongs to the X11 backend and lives on the GTK thread.
        let xid = unsafe { gdk_x11_surface_get_xid(surface.as_ptr()) } as u32;
        let (conn, _) = x11rb::connect(Some(display.name().as_str())).ok()?;
        let root = conn.get_geometry(xid).ok()?.reply().ok()?.root;
        let atoms = Atoms::new(&conn).ok()?.reply().ok()?;
        Some(Self {
            conn,
            atoms,
            root,
            xid,
            placed: Cell::new(false),
            scale: surface.scale_factor().max(1),
        })
    }

    fn managed(&self) -> bool {
        self.conn
            .get_property(false, self.xid, self.atoms.WM_STATE, AtomEnum::ANY, 0, 1)
            .ok()
            .and_then(|p| p.reply().ok())
            .is_some_and(|p| p.format != 0)
    }

    /// Keep the window on top, first in the bottom corner, then wherever the
    /// viewer left it when only the shape changes.
    fn place(&self, window: &gtk::Window, ratio: f64) -> bool {
        let Some(area) = window
            .surface()
            .and_then(|s| s.display().monitor_at_surface(&s))
            .map(|m| m.geometry())
        else {
            return false;
        };
        let Some(old) = self.bounds() else {
            return false;
        };
        let tall = |w: i32| (f64::from(w) / ratio).round() as i32;
        if self.placed.replace(true) {
            let [x, y, w, h] = old;
            return self.resize([x, y + h - tall(w), w, tall(w)]);
        }
        let s = self.scale;
        let w = (WIDTH * s).min(area.width() * s);
        self.state([
            self.atoms._NET_WM_STATE_ABOVE,
            self.atoms._NET_WM_STATE_STICKY,
        ]);
        self.state([self.atoms._NET_WM_STATE_SKIP_TASKBAR, 0]);
        self.resize([
            (area.x() + area.width()) * s - w - 24 * s,
            (area.y() + area.height()) * s - tall(w) - 56 * s,
            w,
            tall(w),
        ])
    }

    fn bounds(&self) -> Option<[i32; 4]> {
        let g = self.conn.get_geometry(self.xid).ok()?.reply().ok()?;
        let at = self
            .conn
            .translate_coordinates(self.xid, self.root, 0, 0)
            .ok()?
            .reply()
            .ok()?;
        Some([
            at.dst_x.into(),
            at.dst_y.into(),
            g.width.into(),
            g.height.into(),
        ])
    }

    fn pointer(&self) -> Option<[i32; 2]> {
        let at = self.conn.query_pointer(self.root).ok()?.reply().ok()?;
        Some([at.root_x.into(), at.root_y.into()])
    }

    /// Follow the pointer sideways and hold the opposite corner still.
    fn stretch(&self, [x, y, w, h]: [i32; 4], dx: i32, edge: gdk::SurfaceEdge, ratio: f64) {
        use gdk::SurfaceEdge::*;
        let left = matches!(edge, NorthWest | SouthWest);
        let top = matches!(edge, NorthWest | NorthEast);
        let width = (if left { w - dx } else { w + dx }).max(NARROWEST * self.scale);
        let height = (f64::from(width) / ratio).round() as i32;
        self.resize([
            if left { x + w - width } else { x },
            if top { y + h - height } else { y },
            width,
            height,
        ]);
    }

    fn state(&self, states: [u32; 2]) {
        self.send(self.atoms._NET_WM_STATE, [1, states[0], states[1], 1, 0]);
    }

    fn resize(&self, [x, y, w, h]: [i32; 4]) -> bool {
        // EWMH static gravity uses client coordinates rather than decoration bounds.
        self.send(
            self.atoms._NET_MOVERESIZE_WINDOW,
            [
                10 | (15 << 8) | (1 << 12),
                x as u32,
                y as u32,
                w as u32,
                h as u32,
            ],
        )
    }

    fn send(&self, atom: Atom, data: [u32; 5]) -> bool {
        self.conn
            .send_event(
                false,
                self.root,
                EventMask::SUBSTRUCTURE_REDIRECT | EventMask::SUBSTRUCTURE_NOTIFY,
                ClientMessageEvent::new(32, self.xid, atom, data),
            )
            .is_ok_and(|request| request.check().is_ok())
    }
}
