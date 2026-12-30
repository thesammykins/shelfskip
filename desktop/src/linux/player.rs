use super::*;
use gtk::gdk::{Key, ModifierType};
use shelfskip_desktop::{
    MAX_VOLUME,
    hold::{Action, Hold},
};
use std::collections::HashSet;

pub(super) struct Player {
    pub view: gtk::Overlay,
    gl: gtk::GLArea,
    remote: gtk::Box,
    pub receiver: gtk::Label,
    top: gtk::Box,
    bottom: gtk::Box,
    hide_bottom: bool,
    pub options: gtk::MenuButton,
    pub menu: gtk::Box,
    stats: Stats,
    feedback: gtk::Label,
    feedback_until: Instant,
    mute: gtk::Button,
    volume: gtk::Scale,
    volume_pending: Option<(Instant, f64)>,
    seek_pending: Option<(Instant, u64)>,
    name: gtk::Label,
    time: gtk::Label,
    left: gtk::Label,
    timeline: gtk::Scale,
    pause: gtk::Button,
    spinner: gtk::Spinner,
    skip: gtk::Button,
    ring: gtk::DrawingArea,
    hint: gtk::Label,
    actions: Vec<(gtk::Button, &'static str)>,
    seeks: Vec<gtk::Button>,
    fraction: Rc<Cell<(f32, char)>>,
    hold: Hold,
    down: Option<Action>,
    epoch: Instant,
    hidden_at: Instant,
    pub ready: Value,
    pub status: Value,
    pub pending_cast: Value,
}
fn key(k: &str) -> Option<Action> {
    match k {
        "q" => Some(Action::Stop),
        "w" => Some(Action::WatchedNext),
        "u" => Some(Action::UnwatchedStop),
        _ => None,
    }
}
fn control(name: &str) -> Value {
    json!({"ui":"control","name":name})
}
impl Player {
    pub fn new(bus: &Bus, host: &Rc<RefCell<Host>>, win: &adw::ApplicationWindow) -> Self {
        let view = gtk::Overlay::new();
        view.add_css_class("video");
        view.set_visible(false);
        view.set_focusable(true);
        let gl = gtk::GLArea::builder()
            .allowed_apis(gdk::GLAPI::GL)
            .auto_render(false)
            .hexpand(true)
            .vexpand(true)
            .build();
        let weak = Rc::downgrade(host);
        let b = bus.clone();
        gl.connect_render(move |area, _| {
            let scale = area.scale_factor();
            if let Some(h) = weak.upgrade()
                && let Some(session) = h.borrow_mut().session()
                && session
                    .render_gtk(area.width() * scale, area.height() * scale)
                    .is_err()
            {
                b.send(json!({"action":"stop"}))
            }
            Propagation::Stop
        });
        view.set_child(Some(&gl));
        // The local decoder is paused during handoff. Never present its
        // frozen frame as if it were the receiver's current picture.
        let remote = col(12);
        remote.add_css_class("remote");
        remote.set_visible(false);
        let card = col(10);
        card.set_vexpand(true);
        card.set_valign(Align::Center);
        card.set_halign(Align::Center);
        card.append(&icon("cast", 40, false));
        let receiver = text("", "heading");
        receiver.set_xalign(0.5);
        receiver.set_max_width_chars(32);
        card.append(&receiver);
        let here = bus.btn(
            "Play here",
            "play",
            "primary pill",
            json!({"ui":"control","name":"play_here"}),
        );
        here.set_halign(Align::Center);
        card.append(&here);
        remote.append(&card);
        view.add_overlay(&remote);
        let spinner = gtk::Spinner::builder()
            .width_request(38)
            .height_request(38)
            .halign(Align::Center)
            .valign(Align::Center)
            .can_target(false)
            .build();
        view.add_overlay(&spinner);
        let top = row(10);
        top.add_css_class("video-head");
        top.set_valign(Align::Start);
        top.append(&bus.tool("back", "Stop playback", json!({"action":"stop"})));
        let name = text("", "heading");
        name.set_hexpand(true);
        top.append(&name);
        top.append(&bus.tool(
            "utilities-terminal-symbolic",
            "Commands",
            json!({"ui":"palette"}),
        ));
        top.append(&bus.tool("party", "Watch Together", json!({"ui":"party"})));
        top.append(&bus.tool("cast", "Cast", json!({"action":"receivers"})));
        view.add_overlay(&top);
        let stats = Stats::new();
        view.add_overlay(&stats.panel);
        let feedback = text("", "feedback");
        feedback.set_can_target(false);
        feedback.set_wrap(true);
        feedback.set_xalign(0.5);
        feedback.set_max_width_chars(42);
        feedback.set_ellipsize(gtk::pango::EllipsizeMode::None);
        feedback.set_halign(Align::Center);
        feedback.set_valign(Align::Center);
        feedback.set_visible(false);
        view.add_overlay(&feedback);
        let bottom = col(5);
        bottom.add_css_class("scrim");
        bottom.set_valign(Align::End);
        let line = row(10);
        let time = text("0:00", "");
        let left = text("", "");
        let timeline = gtk::Scale::with_range(gtk::Orientation::Horizontal, 0., 1., 1.);
        timeline.set_hexpand(true);
        timeline.set_draw_value(false);
        timeline.set_tooltip_text(Some("Seek"));
        let b = bus.clone();
        timeline.connect_change_value(move |_, _, v| {
            b.send(json!({"ui":"control","name":"seek","value":v.max(0.) as u64}));
            Propagation::Proceed
        });
        line.append(&time);
        line.append(&timeline);
        line.append(&left);
        bottom.append(&line);
        let controls = gtk::CenterBox::new();
        let audio = row(3);
        let volume =
            gtk::Scale::with_range(gtk::Orientation::Horizontal, 0., MAX_VOLUME.into(), 1.);
        volume.set_width_request(142);
        volume.set_draw_value(true);
        volume.set_value_pos(gtk::PositionType::Right);
        volume.set_format_value_func(|_, n| format!("{n:.0}%"));
        volume.set_tooltip_text(Some("Player volume · 100% normal"));
        let b = bus.clone();
        volume.connect_change_value(move |_, _, v| {
            b.send(json!({"ui":"control","name":"volume","value":v}));
            Propagation::Proceed
        });
        let mute = bus.tool("volume", "Mute (M)", control("mute"));
        audio.append(&mute);
        audio.append(&volume);
        for (widget, seek) in [
            (gl.upcast_ref::<gtk::Widget>(), false),
            (volume.upcast_ref(), false),
            (timeline.upcast_ref(), true),
        ] {
            let wheel = gtk::EventControllerScroll::new(
                gtk::EventControllerScrollFlags::VERTICAL
                    | gtk::EventControllerScrollFlags::DISCRETE,
            );
            wheel.set_propagation_phase(gtk::PropagationPhase::Capture);
            let b = bus.clone();
            wheel.connect_scroll(move |_, _, dy| {
                let steps = -dy as i64;
                b.send(if seek {
                    json!({"ui":"seek","delta":steps*5000})
                } else {
                    json!({"ui":"adjust","name":"volume","delta":steps*2})
                });
                Propagation::Stop
            });
            widget.add_controller(wheel);
        }
        controls.set_start_widget(Some(&audio));
        let transport = row(6);
        let pause = bus.tool("pause", "Play or pause (Space)", control("pause"));
        pause.add_css_class("glass");
        let mut seeks = Vec::new();
        for (image, tip, delta) in [
            ("back-10", "Back ten seconds", -10000),
            ("forward-10", "Forward ten seconds", 10000),
        ] {
            let t = bus.tool(image, tip, json!({"ui":"seek","delta":delta}));
            t.add_css_class("transport");
            t.set_child(Some(&icon(image, 30, false)));
            transport.append(&t);
            seeks.push(t);
            if delta < 0 {
                transport.append(&pause)
            }
        }
        controls.set_center_widget(Some(&transport));
        let more = row(4);
        let options = gtk::MenuButton::builder()
            .tooltip_text("Playback options")
            .build();
        options.add_css_class("flat");
        options.set_child(Some(&icon("settings", 20, false)));
        let menu = col(10);
        pad(&menu, 8, 6);
        let contents = scroll(&menu);
        contents.set_width_request(292);
        contents.set_max_content_height(406);
        contents.set_propagate_natural_height(true);
        let popup = gtk::Popover::builder()
            .child(&contents)
            .position(gtk::PositionType::Top)
            .build();
        popup.set_offset(-60, 0);
        let b = bus.clone();
        popup.connect_show(move |_| b.send(json!({"ui":"fill_options"})));
        options.set_popover(Some(&popup));
        more.append(&options);
        more.append(&bus.tool("subtitles", "Audio and subtitles", json!({"ui":"tracks"})));
        more.append(&bus.tool(
            "view-fullscreen-symbolic",
            "Full screen (F)",
            json!({"ui":"fullscreen"}),
        ));
        controls.set_end_widget(Some(&more));
        bottom.append(&controls);
        let hints = row(5);
        hints.set_halign(Align::Center);
        let hint = text("Hold 3s", "hint");
        hints.append(&hint);
        let mut actions = Vec::new();
        for (code, label) in [
            ("q", "Q   Stop"),
            ("w", "W   Watched & next"),
            ("u", "U   Unwatched & stop"),
        ] {
            let h = gtk::Button::with_label(label);
            h.add_css_class("flat");
            h.add_css_class("hint");
            let gesture = gtk::GestureClick::new();
            gesture.set_propagation_phase(gtk::PropagationPhase::Capture);
            let b = bus.clone();
            gesture.connect_pressed(move |_, _, _, _| b.send(json!({"ui":"press","key":code})));
            let b = bus.clone();
            gesture.connect_released(move |_, _, _, _| b.send(json!({"ui":"release","key":code})));
            let b = bus.clone();
            gesture.connect_cancel(move |_, _| b.send(json!({"ui":"cancel_hold"})));
            h.add_controller(gesture);
            let motion = gtk::EventControllerMotion::new();
            let b = bus.clone();
            motion.connect_leave(move |_| b.send(json!({"ui":"cancel_hold"})));
            h.add_controller(motion);
            h.set_tooltip_text(Some(label));
            h.update_property(&[gtk::accessible::Property::Label(label)]);
            hints.append(&h);
            actions.push((h, label));
        }
        bottom.append(&hints);
        view.add_overlay(&bottom);
        let skip = bus.btn("Skip intro", "skip-next", "pill primary", control("skip"));
        skip.set_valign(Align::End);
        skip.set_halign(Align::End);
        pad(&skip, 30, 176);
        view.add_overlay(&skip);
        let ring = gtk::DrawingArea::builder()
            .width_request(136)
            .height_request(136)
            .halign(Align::Center)
            .valign(Align::Center)
            .can_target(false)
            .build();
        ring.add_css_class("hold");
        ring.set_visible(false);
        let fraction = Rc::new(Cell::new((0f32, 'Q')));
        let f = fraction.clone();
        ring.set_draw_func(move |_, c, w, h| {
            let (frac, key) = f.get();
            c.translate(w as f64 / 2., h as f64 / 2.);
            c.set_line_width(6.);
            c.set_source_rgba(1., 1., 1., 0.22);
            c.arc(0., 0., 55., 0., std::f64::consts::TAU);
            let _ = c.stroke();
            c.set_source_rgb(1., 1., 1.);
            let a = -std::f64::consts::FRAC_PI_2;
            c.arc(0., 0., 55., a, a + std::f64::consts::TAU * frac as f64);
            let _ = c.stroke();
            c.set_font_size(38.);
            c.move_to(-14., 13.);
            let _ = c.show_text(&key.to_string());
        });
        view.add_overlay(&ring);
        let b = bus.clone();
        let motion = gtk::EventControllerMotion::new();
        motion.connect_motion(move |_, _, _| b.send(json!({"ui":"motion"})));
        let b = bus.clone();
        motion.connect_leave(move |_| b.send(json!({"ui":"cancel_hold"})));
        view.add_controller(motion);
        for w in [gl.clone().upcast::<gtk::Widget>(), name.clone().upcast()] {
            let click = gtk::GestureClick::new();
            let b = bus.clone();
            let pending = Rc::new(RefCell::new(None::<glib::SourceId>));
            let timer = pending.clone();
            click.connect_released(move |g, count, _, _| {
                if g.is_recognized() {
                    if let Some(id) = timer.borrow_mut().take() {
                        id.remove()
                    }
                    if count == 2 {
                        b.send(json!({"ui":"fullscreen"}))
                    } else {
                        let b = b.clone();
                        let t = timer.clone();
                        *timer.borrow_mut() = Some(glib::timeout_add_local_once(
                            Duration::from_millis(245),
                            move || {
                                t.borrow_mut().take();
                                b.send(control("pause"))
                            },
                        ))
                    }
                }
            });
            w.add_controller(click);
            let drag = gtk::GestureDrag::new();
            let parent = win.downgrade();
            drag.connect_drag_update(move |g, dx, dy| {
                if dx.hypot(dy) < 5. {
                    return;
                }
                if let Some(win) = parent.upgrade()
                    && !win.is_fullscreen()
                    && !win.is_maximized()
                    && let Some(surface) = win
                        .surface()
                        .and_then(|s| s.downcast::<gdk::Toplevel>().ok())
                    && let Some(event) = g.current_event()
                    && let Some(device) = event.device()
                    && let Some((x, y)) = event.position()
                {
                    g.set_state(gtk::EventSequenceState::Claimed);
                    surface.begin_move(&device, 1, x, y, event.time());
                    g.reset()
                }
            });
            w.add_controller(drag);
        }
        Self {
            view,
            gl,
            remote,
            receiver,
            top,
            bottom,
            hide_bottom: false,
            options,
            menu,
            stats,
            feedback,
            feedback_until: Instant::now(),
            mute,
            volume,
            volume_pending: None,
            seek_pending: None,
            name,
            time,
            left,
            timeline,
            pause,
            spinner,
            skip,
            ring,
            hint,
            actions,
            seeks,
            fraction,
            hold: Hold::default(),
            down: None,
            epoch: Instant::now(),
            hidden_at: Instant::now(),
            ready: Value::Null,
            status: Value::Null,
            pending_cast: Value::Null,
        }
    }
    pub fn current(&self) {
        if self.gl.is_realized() {
            self.gl.make_current()
        }
    }
    pub fn active(&self) -> bool {
        self.view.is_visible()
    }
    pub fn feedback(&mut self, message: &str, ms: u64) {
        self.feedback.set_label(message);
        self.feedback_until = Instant::now() + Duration::from_millis(ms);
    }
    pub fn open_options(&mut self) {
        self.show();
        self.hide_bottom = false;
        self.bottom.set_visible(true);
        self.options.popup();
    }
    pub fn close(&mut self, win: &adw::ApplicationWindow) {
        self.options.popdown();
        self.stats.panel.set_visible(false);
        self.hide_bottom = false;
        if self.active() {
            win.unfullscreen();
            self.view.set_visible(false)
        }
        self.spinner.stop();
        self.ready = Value::Null;
        self.status = Value::Null;
        self.pending_cast = Value::Null;
        self.cancel()
    }
    fn cancel(&mut self) {
        self.hold = Hold::default();
        self.down = None;
        self.ring.set_visible(false)
    }
    pub fn show(&mut self) {
        self.hidden_at = Instant::now() + Duration::from_secs(3);
        self.top.set_visible(true);
        self.view.set_cursor_from_name(None)
    }
    pub fn update(&mut self, e: &Value, seconds: u8) {
        match s(&e["event"]) {
            "opening" => {
                self.ready = Value::Null;
                self.status = Value::Null;
                self.stats.update(&self.status);
                self.feedback_until = Instant::now();
                self.feedback.set_visible(false);
                self.remote.set_visible(false);
                self.options.popdown();
                self.volume_pending = None;
                self.seek_pending = None;
                // Keep the controls in place without flashing the last title’s gain.
                self.volume.set_opacity(0.);
                self.mute.set_opacity(0.);
                self.cancel();
                self.view.set_visible(true);
                self.view.grab_focus();
                self.show();
                self.spinner.start();
                self.skip.set_visible(false);
                self.name.set_label("");
                self.hint.set_label(&format!("Hold {seconds}s"));
                self.timeline.set_value(0.);
                self.time.set_label("0:00");
                self.left.set_label("")
            }
            "ready" => {
                self.ready = e.clone();
                self.name.set_label(&title(&e["item"]));
                self.spinner.stop();
                self.show()
            }
            "tracks" if self.ready["ticket"] == e["ticket"] => {
                self.ready["tracks"] = e["tracks"].clone()
            }
            "status" if self.ready["ticket"] == e["ticket"] => {
                if self.status["paused"] != e["paused"] {
                    self.pause.set_child(Some(&icon(
                        if e["paused"] == true { "play" } else { "pause" },
                        28,
                        false,
                    )))
                }
                if self.stats.panel.is_visible()
                    && (self.status["video"] != e["video"]
                        || self.status["casting"] != e["casting"])
                {
                    self.stats.update(e);
                }
                if self.status["muted"] != e["muted"] {
                    let muted = e["muted"] == true;
                    let label = if muted { "Unmute (M)" } else { "Mute (M)" };
                    self.mute.set_child(Some(&icon(
                        if muted { "mute" } else { "volume" },
                        18,
                        false,
                    )));
                    self.mute.set_tooltip_text(Some(label));
                    self.mute
                        .update_property(&[gtk::accessible::Property::Label(label)]);
                    self.mute.set_opacity(1.);
                    self.volume.set_opacity(1.);
                }
                if self.status["casting"] != e["casting"] {
                    self.remote.set_visible(e["casting"] == true);
                    self.volume_pending = None;
                    self.volume.clear_marks();
                    self.volume.set_range(
                        0.,
                        if e["casting"] == true {
                            100.
                        } else {
                            MAX_VOLUME.into()
                        },
                    );
                    if e["casting"] != true {
                        self.volume
                            .add_mark(100., gtk::PositionType::Bottom, Some("100% normal"));
                    }
                }
                self.status = e.clone();
                let pos = n(&e["position"]);
                let duration = n(&e["duration"]);
                self.time.set_label(&clock(pos));
                self.left
                    .set_label(&format!("−{}", clock(duration.saturating_sub(pos))));
                self.timeline.set_range(0., duration.max(1) as f64);
                self.timeline.set_value(pos as f64);
                self.timeline.set_sensitive(duration > 0);
                let actual = e["volume"].as_f64().unwrap_or(50.);
                if self
                    .volume_pending
                    .is_none_or(|(until, target)| Instant::now() >= until || target == actual)
                {
                    self.volume_pending = None;
                    self.volume.set_value(actual);
                }
                if self.seek_pending.is_some_and(|(until, target)| {
                    Instant::now() >= until || target.abs_diff(pos) < 300
                }) {
                    self.seek_pending = None;
                }
                self.spinner.set_spinning(e["buffering"] == true);
                let intro = list(&self.ready["intro"]);
                let credits = list(&self.ready["credits"]);
                let show = intro.len() == 2 && (n(&intro[0])..n(&intro[1])).contains(&pos);
                self.skip.set_visible(
                    e["casting"] != true
                        && (show
                            || e["has_next"] == true
                                && credits.len() == 2
                                && n(&credits[0]) <= pos),
                );
                self.skip
                    .set_label(if show { "Skip intro" } else { "Next episode" });
            }
            _ => {}
        }
    }
    pub fn input(
        &mut self,
        m: &Value,
        host: &RefCell<Host>,
        win: &adw::ApplicationWindow,
        seconds: u8,
    ) {
        self.show();
        let mut value = m["value"].clone();
        let mut name = s(&m["name"]);
        match s(&m["ui"]) {
            "stats" => {
                self.stats.update(&self.status);
                self.stats.panel.set_visible(!self.stats.panel.is_visible());
                return;
            }
            "bar" => {
                if !win.is_fullscreen() {
                    self.hide_bottom = !self.hide_bottom;
                }
                return;
            }
            "fullscreen" => {
                self.cancel();
                if win.is_fullscreen() {
                    win.unfullscreen()
                } else {
                    win.fullscreen()
                }
                return;
            }
            "press" => {
                if m["key"] != "q"
                    && (self.status["casting"] == true || self.ready["item"]["kind"] == "Channel")
                {
                    return;
                }
                if self.down.is_none() {
                    self.down = key(s(&m["key"]));
                    self.hold.set_seconds(seconds);
                    self.hold.sample(
                        self.epoch.elapsed(),
                        n(&self.ready["ticket"]),
                        win.is_active() && !self.ready.is_null(),
                        self.down,
                        true,
                    );
                } else {
                    self.cancel()
                }
                return;
            }
            "cancel_hold" | "release" => {
                self.cancel();
                return;
            }
            "motion" => return,
            "adjust" => {
                let current = self.status[name].as_f64().unwrap_or_default();
                let delta = m["delta"].as_f64().unwrap_or_default();
                value = if name == "volume" {
                    json!(self.volume_pending.map_or(current, |(_, n)| n) + delta)
                } else {
                    json!(((current * delta * 100.).round() / 100.).clamp(0.25, 4.))
                };
            }
            "seek" => {
                name = "seek";
                let current = self
                    .seek_pending
                    .map_or(n(&self.status["position"]), |(_, n)| n);
                value =
                    json!(current.saturating_add_signed(m["delta"].as_i64().unwrap_or_default()));
            }
            _ => {}
        }
        if matches!(name, "pause" | "mute") && value.is_null() {
            value = json!(self.status[if name == "pause" { "paused" } else { "muted" }] != true)
        }
        if name == "skip" {
            if self.skip.label().as_deref() == Some("Skip intro") {
                name = "seek";
                value = self.ready["intro"][1].clone()
            } else {
                name = "next"
            }
        }
        if !self.ready.is_null() {
            // A burst of wheel events can arrive between two mpv status samples.
            if name == "volume" {
                let target = value
                    .as_f64()
                    .unwrap_or(0.)
                    .round()
                    .clamp(0., self.volume.adjustment().upper());
                self.volume_pending = Some((Instant::now() + Duration::from_millis(300), target));
                self.volume.set_value(target);
                self.feedback(&format!("Volume  {target:.0}%"), 950);
                value = json!(target);
            } else if name == "seek" {
                if n(&self.status["duration"]) == 0 || self.ready["item"]["kind"] == "Channel" {
                    return;
                }
                let target = n(&value).min(n(&self.status["duration"]).saturating_sub(1));
                self.seek_pending = Some((Instant::now() + Duration::from_secs(1), target));
                let delta = m["delta"]
                    .as_i64()
                    .map_or(String::new(), |v| format!("  {:+}s", v / 1000));
                self.feedback(&format!("{}{delta}", clock(target)), 950);
                value = json!(target);
            }
            host.borrow_mut().send(
                json!({"action":"control","name":name,"ticket":self.ready["ticket"],"value":value}),
            )
        }
    }
    pub fn tick(
        &mut self,
        host: &RefCell<Host>,
        win: &adw::ApplicationWindow,
        seconds: u8,
        eligible: bool,
    ) {
        if !self.active() || !self.gl.is_realized() {
            return;
        }
        if self.stats.panel.is_visible() {
            self.stats.layout(win.width(), win.height());
        }
        let narrow = win.width() < 598 || win.height() < 440;
        self.feedback
            .set_visible(Instant::now() < self.feedback_until && self.down.is_none());
        self.bottom
            .set_visible(self.top.is_visible() && (!self.hide_bottom || win.is_fullscreen()));
        if self.volume.is_visible() == narrow {
            self.volume.set_visible(!narrow);
            if narrow {
                self.bottom.add_css_class("narrow");
            } else {
                self.bottom.remove_css_class("narrow");
            }
            for (button, label) in &self.actions {
                button.set_label(if narrow { &label[..1] } else { label });
            }
        }
        let live = self.ready["item"]["kind"] == "Channel";
        for (button, _) in self.actions.iter().skip(1) {
            button.set_visible(!live && self.status["casting"] != true);
        }
        for seek in &self.seeks {
            seek.set_visible(!live);
        }
        self.timeline.set_visible(!live);
        self.left.set_visible(!live);
        self.time.set_visible(!live);
        self.current();
        if let Some(session) = host.borrow_mut().session() {
            let scale = self.gl.scale_factor();
            if session
                .gtk_frame_due([self.gl.width() * scale, self.gl.height() * scale])
                .unwrap_or(false)
            {
                self.gl.queue_render()
            }
        }
        if self.ready.is_null() {
            return;
        }
        if !self.pending_cast.is_null() {
            let value = self.pending_cast.take();
            self.input(
                &json!({"ui":"control","name":"cast","value":value}),
                host,
                win,
                seconds,
            )
        }
        if !eligible || !win.is_active() || self.options.is_active() {
            self.cancel();
            return;
        }
        let ticket = n(&self.ready["ticket"]);
        self.hold.set_seconds(seconds);
        let now = self.epoch.elapsed();
        if let Some(action) = self.hold.sample(now, ticket, true, self.down, false) {
            host.borrow_mut().send(json!({"action":"control","ticket":ticket,"name":"finish","value":match action{Action::Stop=>"Q",Action::WatchedNext=>"W",Action::UnwatchedStop=>"U"}}))
        }
        let progress = self.hold.progress(now);
        self.ring.set_visible(progress.is_some());
        if let Some((action, f)) = progress {
            self.fraction.set((
                f,
                match action {
                    Action::Stop => 'Q',
                    Action::WatchedNext => 'W',
                    Action::UnwatchedStop => 'U',
                },
            ));
            self.ring.queue_draw()
        }
        if self.down.is_none()
            && self.status["paused"] == false
            && Instant::now() >= self.hidden_at
            && self.top.is_visible()
        {
            self.top.set_visible(false);
            self.bottom.set_visible(false);
            self.view.set_cursor_from_name(Some("none"))
        }
    }
}

struct Stats {
    panel: gtk::Grid,
    groups: Vec<gtk::Box>,
    keys: Vec<(gtk::Label, &'static str, &'static str)>,
    readings: Vec<gtk::Label>,
    columns: i32,
}

impl Stats {
    fn new() -> Self {
        let panel = gtk::Grid::builder()
            .visible(false)
            .can_target(false)
            .column_homogeneous(true)
            .row_spacing(10)
            .halign(Align::Start)
            .valign(Align::Start)
            .build();
        panel.add_css_class("stats");
        let mut groups = Vec::new();
        let mut keys = Vec::new();
        let mut readings = Vec::new();
        for (title, fields, short) in [
            (
                "Video",
                "Source\nDecoded\nFiltered\nRendered\nCodec\nFPS\nBitrate\nDecoder",
                "Source\nDecode\nFilter\nRender\nCodec\nFPS\nRate\nDecoder",
            ),
            (
                "Audio",
                "Codec\nSample rate\nChannels\nBitrate\nOutput",
                "Codec\nSample\nMix\nRate\nOutput",
            ),
            (
                "Color",
                "Pixel format\nHW format\nMatrix\nPrimaries\nTransfer\nSource\nOutput",
                "Pixel\nHW\nMatrix\nPrimary\nTransfer\nSource\nOutput",
            ),
            (
                "Performance",
                "Render FPS\nDisplay FPS\nA/V sync\nDropped",
                "FPS\nDisplay\nA/V\nDropped",
            ),
            (
                "Buffer",
                "Duration\nUsed\nLimit\nSpeed",
                "Time\nUsed\nLimit\nSpeed",
            ),
            (
                "App",
                "Player\nMethod\nShader\nActive preset\nStatus",
                "Player\nMethod\nShader\nPreset\nStatus",
            ),
        ] {
            let group = col(3);
            group.append(&text(title, "stats-title"));
            let line = row(6);
            let labels = text(fields, "stats-keys");
            labels.set_ellipsize(gtk::pango::EllipsizeMode::None);
            line.append(&labels);
            keys.push((labels, fields, short));
            let values = text("", "stats-values");
            values.set_hexpand(true);
            values.set_xalign(1.);
            values.set_justify(gtk::Justification::Right);
            values.set_max_width_chars(14);
            line.append(&values);
            group.append(&line);
            groups.push(group);
            readings.push(values);
        }
        Self {
            panel,
            groups,
            keys,
            readings,
            columns: 0,
        }
    }

    fn layout(&mut self, width: i32, height: i32) {
        let columns = if width < 530 && height >= 560 { 2 } else { 3 };
        let tight = height < 455 || width < 530 && columns == 3;
        let compact = width < 650 || height < 530;
        if self.columns == columns
            && compact == self.panel.has_css_class("compact")
            && tight == self.panel.has_css_class("tight")
        {
            return;
        }
        for (class, enabled) in [("compact", compact), ("tight", tight)] {
            if enabled {
                self.panel.add_css_class(class)
            } else {
                self.panel.remove_css_class(class)
            }
        }
        for (label, fields, short) in &self.keys {
            label.set_label(if tight { short } else { fields });
        }
        self.panel.set_margin_top(if tight {
            46
        } else if compact {
            50
        } else {
            64
        });
        self.panel.set_margin_start(if compact { 8 } else { 16 });
        self.panel.set_column_spacing(if tight {
            6
        } else if compact {
            10
        } else {
            24
        });
        self.panel.set_row_spacing(if tight {
            3
        } else if compact {
            6
        } else {
            12
        });
        self.panel.set_width_request(if tight {
            338
        } else if compact {
            163 * columns + 6
        } else {
            614
        });
        for (i, group) in self.groups.iter().enumerate() {
            group.set_spacing(if tight { 0 } else { 3 });
            if self.columns > 0 {
                self.panel.remove(group);
            }
            self.panel
                .attach(group, i as i32 % columns, i as i32 / columns, 1, 1);
        }
        self.columns = columns;
    }

    fn update(&self, status: &Value) {
        use shelfskip_core::profiles::Shader;
        let v = &status["video"];
        let unknown = || "Unknown".to_owned();
        let name = |k: &str| v[k].as_str().filter(|s| !s.is_empty()).unwrap_or("Unknown");
        let codec = |k: &str| v[k].as_str().map_or_else(unknown, str::to_uppercase);
        let size = |k: &str| match list(&v[k]) {
            [w, h] => format!("{w}×{h}"),
            _ => unknown(),
        };
        let number = |k: &str, scale: f64, decimals: usize, unit: &str| {
            v[k].as_f64()
                .map_or_else(unknown, |n| format!("{:.*}{unit}", decimals, n / scale))
        };
        let range = |k: &str| match v[k].as_bool() {
            Some(true) => "HDR",
            Some(false) => "SDR",
            None => "Unknown",
        };
        let (family, preset) = panels::shader_choice(&v["shader_requested"]);
        let active = v["shader_state"] == "active";
        let mode = match s(&v["shader_state"]) {
            "active" => match n(&v["shader_passes"]) {
                1 => "1 pass".into(),
                n => format!("{n} passes"),
            },
            "not_needed" => "Not needed".into(),
            "off" => "Off".into(),
            "failed" => "Failed".into(),
            "unsupported" => "Unsupported".into(),
            "unverified" => "Unverified".into(),
            "waiting" => "Pending".into(),
            _ => unknown(),
        };
        let preset = preset
            .filter(|_| active)
            .and_then(|i| Shader::ANIME4K_PRESETS[i].anime4k_label())
            .unwrap_or("–");
        let decoder = match name("hwdec") {
            "no" => "Software",
            other => other,
        };
        let method = if status["casting"] == true {
            "Cast"
        } else {
            name("play_method")
        };
        let shader = if v["shader_requested"].is_string() {
            panels::NAMES[family]
        } else {
            "Unknown"
        };
        let lines = [
            [
                size("selected"),
                size("decoded"),
                size("filtered"),
                size("picture"),
                codec("codec"),
                number("fps", 1., 2, ""),
                number("video_bps", 1e6, 2, " Mbps"),
                decoder.into(),
            ]
            .join("\n"),
            [
                codec("audio_codec"),
                number("sample_rate", 1e3, 1, " kHz"),
                name("channels").into(),
                number("audio_bps", 1e3, 0, " kbps"),
                name("audio_output").into(),
            ]
            .join("\n"),
            [
                name("pixel_format"),
                name("hw_format"),
                name("matrix"),
                name("primaries"),
                name("transfer"),
                range("hdr_in"),
                range("hdr_out"),
            ]
            .join("\n"),
            [
                number("render_fps", 1., 2, ""),
                number("display_fps", 1., 2, ""),
                number("av_sync_ms", 1., 1, " ms"),
                number("dropped", 1., 0, ""),
            ]
            .join("\n"),
            [
                number("buffer_seconds", 1., 1, " s"),
                number("buffer_bytes", 1048576., 1, " MiB"),
                number("buffer_limit", 1048576., 0, " MiB"),
                number("speed_bps", 1e6, 2, " MB/s"),
            ]
            .join("\n"),
            [name("player"), method, shader, preset, &mode].join("\n"),
        ];
        for (label, value) in self.readings.iter().zip(lines) {
            if label.text() != value {
                label.set_label(&value);
            }
        }
    }
}

impl Ui {
    pub(super) fn input(&self) {
        let keys = gtk::EventControllerKey::new();
        keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        let b = self.bus.clone();
        let player = self.play.view.downgrade();
        let options = self.play.options.downgrade();
        let win = self.win.downgrade();
        let nav = self.start.downgrade();
        let pressed = Rc::new(RefCell::new(HashSet::new()));
        // Replacing the focused page (Alt+Left) or switching windows can
        // swallow releases. Never interpret a repeat on return as a new hold.
        let reconcile = |display: gdk::Display, held: &mut HashSet<u32>| {
            if display.backend().is_x11() {
                #[link(name = "X11")]
                unsafe extern "C" {
                    fn gdk_x11_display_get_xdisplay(
                        display: *mut gdk::ffi::GdkDisplay,
                    ) -> *mut std::ffi::c_void;
                    fn XQueryKeymap(display: *mut std::ffi::c_void, map: *mut u8) -> i32;
                }
                let mut map = [0u8; 32];
                // SAFETY: the window owns a live GdkX11Display on this GTK
                // thread, and XQueryKeymap writes exactly 256 key bits.
                unsafe {
                    XQueryKeymap(
                        gdk_x11_display_get_xdisplay(display.as_ptr()),
                        map.as_mut_ptr(),
                    )
                };
                // Keys first pressed in another window also need a release
                // before we can distinguish a fresh press from auto-repeat.
                held.clear();
                held.extend(
                    (8..256u32).filter(|&code| map[code as usize / 8] & (1 << (code % 8)) != 0),
                );
            } else {
                // Wayland stops client-side repeat on keyboard leave.
                held.clear();
            }
        };
        let held = pressed.clone();
        let blur = b.clone();
        self.win.connect_is_active_notify(move |win| {
            if win.is_active() {
                reconcile(
                    gtk::prelude::WidgetExt::display(win),
                    &mut held.borrow_mut(),
                );
            } else {
                blur.send(json!({"ui":"cancel_hold"}));
            }
        });
        let held = pressed.clone();
        self.play.view.connect_visible_notify(move |view| {
            if view.is_visible() {
                reconcile(view.display(), &mut held.borrow_mut());
            }
        });
        let held = pressed.clone();
        self.win.connect_visible_dialog_notify(move |win| {
            if win.visible_dialog().is_none() {
                reconcile(
                    gtk::prelude::WidgetExt::display(win),
                    &mut held.borrow_mut(),
                );
            }
        });
        let down = pressed.clone();
        keys.connect_key_pressed(move |_, k, code, mods| {
            let Some(w) = win.upgrade() else {
                return Propagation::Proceed;
            };
            // Text fields can consume a release when focus moves on Tab.
            if w.visible_dialog().is_some() || options.upgrade().is_some_and(|p| p.is_active()) || !nav.upgrade().is_some_and(|p| p.is_visible()) {
                return Propagation::Proceed;
            }
            let playing = player.upgrade().is_some_and(|p| p.is_visible());
            // Replacing the page under Ctrl+R can consume R's release. A new
            // browsing chord starts afresh, never a hold in the player.
            if !playing && matches!(k, Key::Control_L | Key::Control_R | Key::Alt_L | Key::Alt_R) {
                down.borrow_mut().clear();
            }
            let fresh = down.borrow_mut().insert(code);
            let ctrl = mods.contains(ModifierType::CONTROL_MASK);
            let alt = mods.contains(ModifierType::ALT_MASK);
            let modifier = mods.intersects(
                ModifierType::CONTROL_MASK
                    | ModifierType::ALT_MASK
                    | ModifierType::SHIFT_MASK
                    | ModifierType::SUPER_MASK
                    | ModifierType::META_MASK,
            );
            if playing && (modifier || down.borrow().len() > 1) {
                b.send(json!({"ui":"cancel_hold"}))
            }
            let shift = mods.contains(ModifierType::SHIFT_MASK);
            let step = |name: &str, increase: bool| json!({"ui":"control","name":name,"value":if increase {1}else{-1}});
            let m = match k {
                Key::Escape => json!({"ui":"back"}),
                Key::Left if alt => json!({"ui":"back"}),
                Key::k if ctrl => json!({"ui":"palette"}),
                Key::f if ctrl && !playing => json!({"ui":"search"}),
                Key::r if ctrl && !playing => json!({"ui":"refresh"}),
                Key::comma if ctrl => json!({"ui":"settings"}),
                Key::F10 if !playing => json!({"ui":"menu"}),
                Key::plus | Key::minus if playing && ctrl => step("audio_delay", k == Key::plus),
                _ if ctrl || alt => return Propagation::Proceed,
                _ if playing => match k {
                    Key::q | Key::w | Key::u => {
                        if !fresh || modifier || down.borrow().len() != 1 {
                            return Propagation::Stop;
                        }
                        json!({"ui":"press","key":k.to_unicode().unwrap().to_string()})
                    }
                    Key::space | Key::p => control("pause"),
                    Key::m => control("mute"),
                    Key::i | Key::I => json!({"ui":"stats"}),
                    Key::h | Key::H if !w.is_fullscreen() => json!({"ui":"bar"}),
                    Key::f | Key::F11 => json!({"ui":"fullscreen"}),
                    Key::Left | Key::Right | Key::Up | Key::Down => {
                        let seconds = match (matches!(k, Key::Left | Key::Right), shift) {
                            (true, true) => 1,
                            (false, false) => 60,
                            _ => 5,
                        };
                        json!({"ui":"seek","delta":seconds * if matches!(k, Key::Left | Key::Down) {-1000} else {1000}})
                    }
                    Key::Page_Up | Key::Page_Down if shift => json!({"ui":"seek","delta":if k==Key::Page_Up {600000} else {-600000}}),
                    Key::Page_Up => control("chapter_next"),
                    Key::Page_Down => control("chapter_previous"),
                    Key::_9 | Key::_0 => json!({"ui":"adjust","name":"volume","delta":if k==Key::_9 {-2} else {2}}),
                    Key::bracketleft | Key::bracketright | Key::braceleft | Key::braceright => {
                        let factor = match k {Key::bracketleft=>1./1.1, Key::bracketright=>1.1, Key::braceleft=>0.5, _=>2.};
                        json!({"ui":"adjust","name":"speed","delta":factor})
                    }
                    Key::BackSpace => json!({"ui":"control","name":"speed","value":1.0}),
                    Key::grave | Key::asciitilde | Key::numbersign => step("cycle_audio", !shift || k == Key::numbersign),
                    Key::j | Key::J => step("cycle_subtitles", !shift),
                    Key::z | Key::Z | Key::x => step("sub_delay", k != Key::z),
                    Key::r | Key::R | Key::t => step("sub_pos", k != Key::r),
                    Key::G | Key::F => step("sub_scale", k == Key::G),
                    Key::b => control("deband"),
                    Key::d => control("deinterlace"),
                    Key::l => control("ab_loop"),
                    Key::o | Key::P => control("progress"),
                    Key::_1 | Key::_2 => step("contrast", k == Key::_2),
                    Key::_3 | Key::_4 => step("brightness", k == Key::_4),
                    Key::_5 | Key::_6 => step("gamma", k == Key::_6),
                    Key::_7 | Key::_8 => step("saturation", k == Key::_8),
                    Key::n => control("next"),
                    Key::v => control("sub_visibility"),
                    Key::period => control("frame_step"),
                    Key::comma => control("frame_back_step"),
                    _ => return Propagation::Proceed,
                },
                _ => {
                    if let Some(ch) = k.to_unicode().filter(|c| c.is_alphanumeric()) {
                        json!({"ui":"search","seed":ch.to_string()})
                    } else {
                        return Propagation::Proceed;
                    }
                }
            };
            if fresh || matches!(k, Key::Right | Key::Left | Key::Up | Key::Down | Key::_9 | Key::_0) {
                b.send(m)
            }
            Propagation::Stop
        });
        let b = self.bus.clone();
        keys.connect_key_released(move |_, k, code, _| {
            pressed.borrow_mut().remove(&code);
            if matches!(k.to_lower(), Key::q | Key::w | Key::u) {
                b.send(json!({"ui":"release"}))
            }
        });
        self.win.add_controller(keys);
    }
}
