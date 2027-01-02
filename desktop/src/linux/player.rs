use super::*;
use gtk::gdk::{Key, ModifierType};
use shelfskip_desktop::{
    MAX_VOLUME,
    actions::Kind,
    hold::{Action, Hold},
    session::seek_bounds,
};
use std::{
    collections::HashSet,
    sync::{Arc, Mutex},
};

pub(super) struct Player {
    pub view: gtk::Overlay,
    picture: gtk::Picture,
    video: video::Video,
    displays: Arc<Mutex<HashMap<String, u32>>>,
    peak: Option<u32>,
    bus: Bus,
    remote: gtk::Box,
    pub receiver: gtk::Label,
    pub cast: gtk::Button,
    top: gtk::Box,
    bottom: gtk::Box,
    pip: Option<pip::Pip>,
    /// The viewer chose another title, which takes over the main window.
    pub replacing: bool,
    away: bool,
    hide_bottom: bool,
    pub options: gtk::MenuButton,
    pub menu: gtk::Box,
    stats: Stats,
    feedback: gtk::Label,
    feedback_until: Instant,
    mute: gtk::Button,
    volume: gtk::Scale,
    volume_pending: Option<(Instant, f64)>,
    /// The number beside the volume, shown while it changes or is boosted.
    level: gtk::Label,
    level_until: Instant,
    seek_pending: Option<(Instant, u64)>,
    name: gtk::Label,
    time: gtk::Label,
    left: gtk::Label,
    go_live: gtk::Button,
    timeline: gtk::Scale,
    /// The position the viewer is dragging to, until they let go.
    scrub: Rc<Cell<Option<u64>>>,
    dragging: Rc<Cell<bool>>,
    pause: gtk::Button,
    spinner: gtk::Spinner,
    skip: gtk::Button,
    pub card: up_next::Card,
    pause_request: gtk::Box,
    pause_label: gtk::Label,
    pause_sequence: Rc<RefCell<Value>>,
    pause_asking: bool,
    /// When the shared player last heard that the viewer is here.
    noticed: Option<Instant>,
    ring: gtk::DrawingArea,
    seeks: Vec<gtk::Button>,
    skips: [u64; 2],
    fraction: Rc<RefCell<(f32, String, &'static str)>>,
    ring_until: Duration,
    hold: Hold,
    down: Rc<Cell<Option<Action>>>,
    epoch: Instant,
    hidden_at: Instant,
    /// Seconds. Zero keeps the controls up.
    pub hide_after: u64,
    /// A guest in someone else's party can't seek, hold or play.
    guest: bool,
    pub ready: Value,
    pub status: Value,
    pub pending_cast: Value,
    /// The shader failure already shown in the feedback line.
    shader_warning: Option<String>,
}
pub(super) fn show_skips(buttons: &[gtk::Button], values: [u64; 2], size: i32) {
    for ((button, (glyph, name)), seconds) in buttons
        .iter()
        .zip([("back", "Back"), ("forward", "Forward")])
        .zip(values)
    {
        let label = format!("{name} {seconds} seconds");
        button.set_tooltip_text(Some(&label));
        button.update_property(&[gtk::accessible::Property::Label(&label)]);
        button.set_child(Some(&icon(&format!("{glyph}-{seconds}"), size, false)));
    }
}

/// The shared name for a key, such as `Ctrl+Shift+PageUp`.
pub(super) fn chord(k: Key, mods: ModifierType) -> Option<String> {
    let name = match k {
        Key::Left | Key::KP_Left => "Left".into(),
        Key::Right | Key::KP_Right => "Right".into(),
        Key::Up | Key::KP_Up => "Up".into(),
        Key::Down | Key::KP_Down => "Down".into(),
        Key::Page_Up | Key::KP_Page_Up => "PageUp".into(),
        Key::Page_Down | Key::KP_Page_Down => "PageDown".into(),
        Key::Home | Key::KP_Home => "Home".into(),
        Key::End | Key::KP_End => "End".into(),
        Key::BackSpace => "Backspace".into(),
        Key::Delete | Key::KP_Delete => "Delete".into(),
        Key::Insert | Key::KP_Insert => "Insert".into(),
        Key::Return | Key::KP_Enter => "Enter".into(),
        Key::Tab | Key::ISO_Left_Tab => "Tab".into(),
        Key::Escape => "Escape".into(),
        _ => match k.to_unicode() {
            Some(c) => c.to_string(),
            None => k.name().filter(|n| n.starts_with('F'))?.to_string(),
        },
    };
    let mut text = String::new();
    for (mask, modifier) in [
        (ModifierType::CONTROL_MASK, "Ctrl+"),
        (ModifierType::ALT_MASK, "Alt+"),
        (ModifierType::SHIFT_MASK, "Shift+"),
        (ModifierType::SUPER_MASK | ModifierType::META_MASK, "Super+"),
    ] {
        if mods.intersects(mask) {
            text += modifier;
        }
    }
    Some(text + &name)
}
/// What each shared action does in this window.
pub(super) fn command(id: &str) -> Option<Value> {
    let step = |name: &str, value: i64| json!({"ui":"control","name":name,"value":value});
    let seek = |seconds: i64| json!({"ui":"seek","delta":seconds * 1000});
    let speed = |factor: f64| json!({"ui":"adjust","name":"speed","delta":factor});
    Some(match id {
        "shortcuts" => json!({"ui":"keys"}),
        "commands" => json!({"ui":"palette"}),
        "settings" | "search" | "refresh" | "back" | "forward" | "menu" | "stats"
        | "fullscreen" => json!({"ui":id}),
        "controls" => json!({"ui":"bar"}),
        "pause" | "mute" | "next" | "chapter_next" | "chapter_previous" | "progress" | "deband"
        | "deinterlace" => control(id),
        "back_1" => seek(-1),
        "forward_1" => seek(1),
        "back_5" => seek(-5),
        "forward_5" => seek(5),
        "back_60" => seek(-60),
        "forward_60" => seek(60),
        "back_600" => seek(-600),
        "forward_600" => seek(600),
        "start" => step("seek", 0),
        "volume_down" => json!({"ui":"adjust","name":"volume","delta":-2}),
        "volume_up" => json!({"ui":"adjust","name":"volume","delta":2}),
        "slower" => speed(1. / 1.1),
        "faster" => speed(1.1),
        "speed_half" => speed(0.5),
        "speed_double" => speed(2.),
        "speed_normal" => step("speed", 1),
        "audio_next" => step("cycle_audio", 1),
        "subtitles_next" => step("cycle_subtitles", 1),
        "subtitles_previous" => step("cycle_subtitles", -1),
        "subtitles_toggle" => control("sub_visibility"),
        "subtitle_delay_down" => step("sub_delay", -1),
        "subtitle_delay_up" => step("sub_delay", 1),
        "subtitle_up" => step("sub_pos", -1),
        "subtitle_down" => step("sub_pos", 1),
        "subtitle_smaller" => step("sub_scale", -1),
        "subtitle_larger" => step("sub_scale", 1),
        "audio_delay_down" => step("audio_delay", -1),
        "audio_delay_up" => step("audio_delay", 1),
        "frame_back" => control("frame_back_step"),
        "frame_forward" => control("frame_step"),
        "loop" => control("ab_loop"),
        _ => {
            let (name, way) = id.rsplit_once('_')?;
            matches!(name, "contrast" | "brightness" | "gamma" | "saturation")
                .then(|| step(name, if way == "up" { 1 } else { -1 }))?
        }
    })
}
pub(super) fn control(name: &str) -> Value {
    json!({"ui":"control","name":name})
}
impl Player {
    pub fn new(bus: &Bus, win: &adw::ApplicationWindow) -> Self {
        let view = gtk::Overlay::new();
        view.add_css_class("video");
        view.set_visible(false);
        view.set_focusable(true);
        let picture = gtk::Picture::builder()
            .content_fit(gtk::ContentFit::Fill)
            .can_shrink(true)
            .hexpand(true)
            .vexpand(true)
            .build();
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
        let cast = bus.tool("cast", "Cast", json!({"ui":"receivers"}));
        cast.set_visible(false);
        top.append(&cast);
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
        let dragging = Rc::new(Cell::new(false));
        let scrub = Rc::new(Cell::new(None::<u64>));
        let b = bus.clone();
        let drag = dragging.clone();
        let pending = scrub.clone();
        let t = time.clone();
        let l = left.clone();
        timeline.connect_change_value(move |scale, _, v| {
            let range = scale.adjustment();
            let duration = range.upper() as u64;
            let target = (v.max(0.) as u64).clamp(range.lower() as u64, duration);
            if drag.get() {
                pending.set(Some(target));
                t.set_label(&clock(target));
                l.set_label(&format!("−{}", clock(duration.saturating_sub(target))));
            } else {
                b.send(json!({"ui":"control","name":"seek","value":target}));
            }
            Propagation::Proceed
        });
        line.append(&time);
        line.append(&timeline);
        line.append(&left);
        let go_live = bus.tool("skip-next", "Go live", control("go_live"));
        go_live.set_visible(false);
        line.append(&go_live);
        // Watch pointer press/release without claiming the sequence, so GtkScale's
        // own drag gesture never cancels this observer.
        let pointer = gtk::EventControllerLegacy::new();
        pointer.set_propagation_phase(gtk::PropagationPhase::Capture);
        let flag = dragging.clone();
        let pending = scrub.clone();
        let b = bus.clone();
        pointer.connect_event(move |_, event| {
            match event.event_type() {
                gtk::gdk::EventType::ButtonPress
                    if event
                        .downcast_ref::<gtk::gdk::ButtonEvent>()
                        .is_some_and(|e| e.button() == 1) =>
                {
                    flag.set(true);
                }
                gtk::gdk::EventType::TouchBegin => flag.set(true),
                gtk::gdk::EventType::ButtonRelease
                    if event
                        .downcast_ref::<gtk::gdk::ButtonEvent>()
                        .is_some_and(|e| e.button() == 1) =>
                {
                    flag.set(false);
                    if let Some(target) = pending.take() {
                        b.send(json!({"ui":"control","name":"seek","value":target}));
                    }
                }
                gtk::gdk::EventType::TouchEnd => {
                    flag.set(false);
                    if let Some(target) = pending.take() {
                        b.send(json!({"ui":"control","name":"seek","value":target}));
                    }
                }
                gtk::gdk::EventType::TouchCancel | gtk::gdk::EventType::GrabBroken => {
                    flag.set(false);
                    pending.set(None);
                }
                _ => {}
            }
            Propagation::Proceed
        });
        timeline.add_controller(pointer);
        bottom.append(&line);
        let controls = gtk::CenterBox::new();
        let audio = row(3);
        let volume =
            gtk::Scale::with_range(gtk::Orientation::Horizontal, 0., MAX_VOLUME.into(), 1.);
        volume.set_width_request(142);
        volume.set_draw_value(false);
        volume.set_tooltip_text(Some("Volume"));
        let b = bus.clone();
        volume.connect_change_value(move |_, _, v| {
            b.send(json!({"ui":"control","name":"volume","value":v}));
            Propagation::Proceed
        });
        let mute = bus.tool("volume", "Mute", control("mute"));
        audio.append(&mute);
        audio.append(&volume);
        let level = text("", "eyebrow");
        level.set_width_chars(5);
        level.set_opacity(0.);
        audio.append(&level);
        controls.set_start_widget(Some(&audio));
        let transport = row(6);
        let pause = bus.tool("pause", "Play or pause (Space)", control("pause"));
        pause.add_css_class("glass");
        let mut seeks = Vec::new();
        for (i, image) in ["back-10", "forward-10"].into_iter().enumerate() {
            let t = bus.tool(image, "", json!({"ui":"seek","skip":i}));
            t.add_css_class("transport");
            t.set_child(Some(&icon(image, 30, false)));
            transport.append(&t);
            seeks.push(t);
            if i == 0 {
                transport.append(&pause)
            }
        }
        controls.set_center_widget(Some(&transport));
        let more = row(4);
        let options = gtk::MenuButton::builder()
            .tooltip_text("Playback options")
            .direction(gtk::ArrowType::Up)
            .build();
        options.add_css_class("flat");
        options.set_child(Some(&icon("settings", 20, false)));
        let menu = col(10);
        pad(&menu, 8, 6);
        let contents = scroll(&menu);
        contents.set_width_request(292);
        contents.set_propagate_natural_height(true);
        let popup = gtk::Popover::builder()
            .child(&rail::Rail::scroll(&contents))
            .position(gtk::PositionType::Top)
            .build();
        popup.set_offset(-60, 0);
        let b = bus.clone();
        let popup_win = win.downgrade();
        popup.connect_show(move |_| {
            if let Some(win) = popup_win.upgrade() {
                contents.set_max_content_height((win.height() - 150).max(100));
            }
            b.send(json!({"ui":"fill_options"}));
        });
        options.set_popover(Some(&popup));
        // A fresh gesture gets fresh steps: crossing surfaces, pausing, or
        // changing direction never carries a partial step across.
        let down: Rc<Cell<Option<Action>>> = Rc::new(Cell::new(None));
        let wheel_state = Rc::new(RefCell::new((None::<bool>, 0f64, Instant::now())));
        for (widget, seek) in [
            (picture.upcast_ref::<gtk::Widget>(), false),
            (volume.upcast_ref(), false),
            (timeline.upcast_ref(), true),
        ] {
            let wheel = gtk::EventControllerScroll::new(gtk::EventControllerScrollFlags::VERTICAL);
            wheel.set_propagation_phase(gtk::PropagationPhase::Capture);
            let b = bus.clone();
            let state = wheel_state.clone();
            let down = down.clone();
            let options = options.downgrade();
            let win = win.downgrade();
            wheel.connect_scroll(move |ctrl, _, dy| {
                let modifier = ModifierType::CONTROL_MASK
                    | ModifierType::ALT_MASK
                    | ModifierType::SHIFT_MASK
                    | ModifierType::SUPER_MASK
                    | ModifierType::META_MASK
                    | ModifierType::BUTTON1_MASK
                    | ModifierType::BUTTON2_MASK
                    | ModifierType::BUTTON3_MASK;
                let mut state = state.borrow_mut();
                if ctrl.current_event_state().intersects(modifier) {
                    *state = (None, 0., Instant::now());
                    return Propagation::Proceed;
                }
                if down.get().is_some()
                    || options.upgrade().is_some_and(|o| o.is_active())
                    || win.upgrade().is_some_and(|w| w.visible_dialog().is_some())
                {
                    *state = (None, 0., Instant::now());
                    return Propagation::Stop;
                }
                let delta = -dy;
                if delta == 0. {
                    return Propagation::Proceed;
                }
                let now = Instant::now();
                let (surface, remainder, last) = &mut *state;
                if *surface != Some(seek)
                    || now.duration_since(*last) > Duration::from_millis(240)
                    || *remainder != 0. && remainder.signum() != delta.signum()
                {
                    *remainder = 0.;
                }
                *surface = Some(seek);
                *last = now;
                // A touchpad reports surface pixels (36 px per step); wheels report notches.
                *remainder += if ctrl.unit() == gtk::gdk::ScrollUnit::Surface {
                    delta
                } else {
                    delta * 36.
                };
                let steps = (*remainder / 36.).trunc() as i64;
                *remainder -= steps as f64 * 36.;
                if steps == 0 {
                    return Propagation::Stop;
                }
                b.send(if seek {
                    json!({"ui":"seek","delta":steps*5000})
                } else {
                    json!({"ui":"adjust","name":"volume","delta":steps*2})
                });
                Propagation::Stop
            });
            let state = wheel_state.clone();
            wheel.connect_scroll_end(move |_| {
                *state.borrow_mut() = (None, 0., Instant::now());
            });
            widget.add_controller(wheel);
        }
        more.append(&options);
        more.append(&bus.tool("subtitles", "Audio and subtitles", json!({"ui":"tracks"})));
        more.append(&bus.tool(
            "view-fullscreen-symbolic",
            "Full screen (F)",
            json!({"ui":"fullscreen"}),
        ));
        controls.set_end_widget(Some(&more));
        bottom.append(&controls);
        view.add_overlay(&bottom);
        view.set_child(Some(&rail::Rail::video(&picture, Some(&top), &bottom)));
        let skip = bus.btn("Skip intro", "skip-next", "pill primary", control("skip"));
        skip.set_halign(Align::End);
        let card = up_next::Card::new(bus);
        let cues = col(8);
        cues.set_valign(Align::End);
        cues.set_halign(Align::End);
        cues.append(&card.view);
        cues.append(&skip);
        view.add_overlay(&cues);
        let pause_request = col(10);
        pause_request.add_css_class("up-next");
        pause_request.set_halign(Align::End);
        pause_request.set_valign(Align::End);
        pause_request.set_margin_end(30);
        pause_request.set_margin_bottom(176);
        pause_request.set_visible(false);
        pause_request.set_accessible_role(gtk::AccessibleRole::Group);
        pause_request.update_property(&[gtk::accessible::Property::Label("Pause request")]);
        let pause_label = text("", "up-next-name");
        pause_label.set_wrap(true);
        let pause_sequence = Rc::new(RefCell::new(Value::Null));
        let answers = row(8);
        for (label, value, class) in [("Allow", true, "primary"), ("Decline", false, "glass")] {
            let bus = bus.clone();
            let sequence = pause_sequence.clone();
            answers.append(&button(label, "", class, move || {
                bus.send(json!({
                    "action":"party_action",
                    "name":"answer",
                    "sequence":sequence.borrow().clone(),
                    "value":value
                }))
            }));
        }
        pause_request.append(&pause_label);
        pause_request.append(&answers);
        view.add_overlay(&pause_request);
        let ring = gtk::DrawingArea::builder()
            .width_request(136)
            .height_request(136)
            .halign(Align::Center)
            .valign(Align::Center)
            .can_target(false)
            .build();
        ring.add_css_class("hold");
        ring.set_visible(false);
        let fraction = Rc::new(RefCell::new((0f32, String::new(), "")));
        let f = fraction.clone();
        ring.set_draw_func(move |_, c, w, h| {
            let (frac, key, name) = &*f.borrow();
            c.translate(w as f64 / 2., h as f64 / 2.);
            c.set_line_width(6.);
            c.set_source_rgba(1., 1., 1., 0.22);
            c.arc(0., 0., 55., 0., std::f64::consts::TAU);
            let _ = c.stroke();
            c.set_source_rgb(1., 1., 1.);
            let a = -std::f64::consts::FRAC_PI_2;
            c.arc(0., 0., 55., a, a + std::f64::consts::TAU * f64::from(*frac));
            let _ = c.stroke();
            c.set_font_size(if key.chars().count() == 1 { 38. } else { 18. });
            if let Ok(size) = c.text_extents(key) {
                c.move_to(
                    -size.width() / 2. - size.x_bearing(),
                    -size.height() / 2. - size.y_bearing() - 8.,
                );
                let _ = c.show_text(key);
            }
            c.set_font_size(11.);
            if let Ok(size) = c.text_extents(name) {
                c.move_to(-size.width() / 2. - size.x_bearing(), 27.);
                let _ = c.show_text(name);
            }
        });
        view.add_overlay(&ring);
        let b = bus.clone();
        let motion = gtk::EventControllerMotion::new();
        let last = Cell::new((f64::NAN, f64::NAN));
        motion.connect_motion(move |_, x, y| {
            // GTK repeats the last position when something moves under the pointer.
            if last.replace((x, y)) != (x, y) {
                b.send(json!({"ui":"motion"}))
            }
        });
        let b = bus.clone();
        motion.connect_leave(move |_| b.send(json!({"ui":"cancel_hold"})));
        view.add_controller(motion);
        for w in [
            picture.clone().upcast::<gtk::Widget>(),
            name.clone().upcast(),
        ] {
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
            picture,
            video: video::Video::new(),
            displays: display::watch(),
            peak: None,
            bus: bus.clone(),
            remote,
            receiver,
            cast,
            top,
            bottom,
            pip: None,
            replacing: false,
            away: false,
            hide_bottom: false,
            options,
            menu,
            stats,
            feedback,
            feedback_until: Instant::now(),
            mute,
            volume,
            volume_pending: None,
            level,
            level_until: Instant::now(),
            seek_pending: None,
            name,
            time,
            left,
            go_live,
            timeline,
            scrub,
            dragging,
            pause,
            spinner,
            skip,
            card,
            pause_request,
            pause_label,
            pause_sequence,
            pause_asking: false,
            noticed: None,
            ring,
            seeks,
            skips: [10, 10],
            fraction,
            ring_until: Duration::ZERO,
            hold: Hold::default(),
            down,
            epoch: Instant::now(),
            hidden_at: Instant::now(),
            hide_after: 3,
            guest: false,
            ready: Value::Null,
            status: Value::Null,
            pending_cast: Value::Null,
            shader_warning: None,
        }
    }
    /// Release the window and leave the context current for mpv to free itself.
    pub fn quit(&mut self) {
        self.pip = None;
        let _ = self.video.current(&self.picture.display());
    }
    pub fn active(&self) -> bool {
        self.view.is_visible()
    }
    /// A guest follows the host's clock and asks to pause.
    pub fn set_guest(&mut self, guest: bool) {
        if self.guest == guest {
            return;
        }
        self.guest = guest;
        self.cancel();
        if guest {
            self.seek_pending = None;
        }
        let label = if guest {
            "Ask to pause"
        } else {
            "Play or pause (Space)"
        };
        self.pause.set_tooltip_text(Some(label));
        self.pause
            .update_property(&[gtk::accessible::Property::Label(label)]);
        self.timeline
            .set_sensitive(!guest && seek_bounds(&self.status).is_some());
        let live = self.ready["item"]["kind"] == "Channel";
        for seek in &self.seeks {
            seek.set_visible(!guest && (!live || seek_bounds(&self.status).is_some()));
        }
        if let Some(pip) = &mut self.pip {
            pip.set_guest(guest);
        }
    }
    pub fn set_skips(&mut self, skips: [u64; 2]) {
        self.skips = skips;
        show_skips(&self.seeks, skips, 30);
        if let Some(pip) = &mut self.pip {
            pip.set_skips(skips);
        }
    }

    pub fn in_pip(&self) -> bool {
        self.pip.is_some()
    }
    pub fn pip_available(&self) -> bool {
        !self.ready.is_null() && self.status["casting"] != true
    }
    fn enter_pip(
        &mut self,
        win: &adw::ApplicationWindow,
        host: &Rc<RefCell<Host>>,
        automatic: bool,
    ) {
        if !self.pip_available() || self.in_pip() {
            return;
        }
        self.cancel();
        self.options.popdown();
        self.stats.panel.set_visible(false);
        let ratio = self.status["video"]["aspect"].as_f64().unwrap_or(16. / 9.);
        let mut pip = pip::Pip::new(
            win,
            &self.bus,
            host.clone(),
            &self.ready,
            ratio.clamp(1., 3.),
            self.guest,
            automatic,
        );
        // Carry the current picture over, which matters while paused.
        pip.picture.set_paintable(self.picture.paintable().as_ref());
        pip.set_skips(self.skips);
        pip.update(&self.status);
        pip.volume(self.volume.value());
        pip.show(self.hide_after);
        self.pip = Some(pip);
        self.view.set_visible(false);
        self.offer_next(false);
        if win.is_fullscreen() && !automatic {
            win.unfullscreen()
        }
    }
    fn leave_pip(&mut self, win: &adw::ApplicationWindow) {
        if let Some(pip) = self.pip.take() {
            self.picture.set_paintable(pip.picture.paintable().as_ref());
            self.view.set_visible(true);
            self.view.grab_focus();
            if pip.fullscreen {
                win.fullscreen()
            }
            win.present();
            self.offer_next(true);
            self.show();
        }
    }
    /// Up Next waits until the viewer is back in the main window.
    fn offer_next(&self, offer: bool) {
        self.bus.send(json!({"action":"control","ticket":self.ready["ticket"],"name":"offer_next","value":offer}))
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
        self.pip = None;
        self.replacing = false;
        self.picture.set_paintable(gdk::Paintable::NONE);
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
        self.shader_warning = None;
        self.scrub.set(None);
        self.dragging.set(false);
        self.cancel()
    }
    fn cancel(&mut self) {
        self.hold = Hold::default();
        self.down.set(None);
        self.ring.set_visible(false)
    }
    /// Show the host the guest's pause request, unless a panel already does.
    pub fn set_party(&mut self, party: &Value) {
        let timeline = &party["timeline"];
        self.pause_asking = party["invite"].is_string() && timeline["asking"].is_string();
        *self.pause_sequence.borrow_mut() = timeline["sequence"].clone();
        let guest = timeline["asking"].as_str().unwrap_or_default();
        let label = if guest.is_empty() {
            "A guest asked to pause".to_owned()
        } else {
            format!("{guest} asked to pause")
        };
        self.pause_label.set_label(&label);
    }
    /// The Watch Together panel repeats the request, so the floating one steps aside.
    pub fn pause_request(&mut self, covered: bool) {
        self.pause_request
            .set_visible(self.pause_asking && !covered);
        // Sit above the skip button. Up Next never shows during a party.
        self.pause_request
            .set_margin_bottom(if self.skip.is_visible() { 236 } else { 176 });
    }
    pub fn show(&mut self) {
        self.hidden_at = Instant::now() + Duration::from_secs(self.hide_after);
        self.top.set_visible(true);
        if let Some(pip) = &mut self.pip {
            pip.show(self.hide_after)
        }
        self.view.set_cursor_from_name(None)
    }
    pub fn update(&mut self, e: &Value) {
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
                self.shader_warning = None;
                // Keep the controls in place without flashing the last title’s gain.
                self.volume.set_opacity(0.);
                self.mute.set_opacity(0.);
                self.cancel();
                self.scrub.set(None);
                self.dragging.set(false);
                if std::mem::take(&mut self.replacing) {
                    self.pip = None;
                }
                if self.pip.is_none() {
                    self.view.set_visible(true);
                    self.view.grab_focus();
                }
                self.picture.set_paintable(gdk::Paintable::NONE);
                self.show();
                self.spinner.start();
                self.skip.set_visible(false);
                self.card.reset();
                self.name.set_label("");
                self.timeline.set_value(0.);
                self.time.set_label("0:00");
                self.left.set_label("")
            }
            "ready" => {
                self.ready = e.clone();
                self.name.set_label(&title(&e["item"]));
                self.spinner.stop();
                self.show();
                if let Some(pip) = &mut self.pip {
                    pip.ready(e);
                    self.offer_next(false)
                }
            }
            "next" if self.ready["ticket"] == e["ticket"] => self.card.episode(&e["item"]),
            "tracks" if self.ready["ticket"] == e["ticket"] => {
                self.ready["tracks"] = e["tracks"].clone()
            }
            "status" if self.ready["ticket"] == e["ticket"] => {
                let video = &e["video"];
                let warning = video["shader_error"]
                    .as_str()
                    .filter(|error| !error.is_empty())
                    .map(|error| {
                        let (family, _) = panels::shader_choice(&video["shader_requested"]);
                        format!("{}: {error}", panels::NAMES[family])
                    });
                if warning != self.shader_warning {
                    if let Some(warning) = &warning {
                        self.feedback(warning, 4500);
                    }
                    self.shader_warning = warning;
                }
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
                    let label = if muted { "Unmute" } else { "Mute" };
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
                        self.volume.add_mark(100., gtk::PositionType::Bottom, None);
                    }
                }
                self.status = e.clone();
                if let Some(pip) = &mut self.pip {
                    pip.update(e)
                }
                let pos = n(&e["position"]);
                let live = self.ready["item"]["kind"] == "Channel";
                let range = seek_bounds(e);
                let (first, edge) = range.unwrap_or((0, 1));
                if self.scrub.get().is_none() {
                    self.time.set_label(&if live {
                        let behind = edge.saturating_sub(pos);
                        if behind <= 6_000 {
                            "Live".into()
                        } else {
                            format!("−{}", clock(behind))
                        }
                    } else {
                        clock(pos)
                    });
                    self.left
                        .set_label(&format!("−{}", clock(edge.saturating_sub(pos))));
                    self.timeline.set_range(first as f64, edge as f64);
                    self.timeline.set_value(pos.clamp(first, edge) as f64);
                }
                self.timeline.set_sensitive(range.is_some() && !self.guest);
                self.go_live.set_sensitive(
                    range.is_some() && (e["paused"] == true || edge.saturating_sub(pos) > 6_000),
                );
                let actual = e["volume"].as_f64().unwrap_or(50.);
                if self
                    .volume_pending
                    .is_none_or(|(until, target)| Instant::now() >= until || target == actual)
                {
                    self.volume_pending = None;
                    self.volume.set_value(actual);
                    if let Some(pip) = &self.pip {
                        pip.volume(actual)
                    }
                }
                if self.seek_pending.is_some_and(|(until, target)| {
                    Instant::now() >= until || target.abs_diff(pos) < 300
                }) {
                    self.seek_pending = None;
                }
                self.spinner
                    .set_spinning(e["buffering"] == true || e["switching"] == true);
                if e["reconnecting"] == true {
                    // Keep Back and the message up until the picture moves again.
                    self.show();
                    self.feedback("Reconnecting…", 950);
                }
                let offered = self.card.view.is_visible();
                if self.card.update(&e["up_next"])
                    && !self.options.is_active()
                    && self
                        .view
                        .root()
                        .and_downcast::<adw::ApplicationWindow>()
                        .is_some_and(|w| w.visible_dialog().is_none())
                {
                    self.card.focus()
                } else if offered && !self.card.view.is_visible() {
                    // Don’t leave Enter on whichever button GTK picks next.
                    self.view.grab_focus();
                }
                let in_intro = !e["skip_intro_to"].is_null();
                let in_credits = !e["skip_credits_to"].is_null();
                let can_seek = e["casting"] != true
                    && !self.guest
                    && !live
                    && range.is_some()
                    && e["ended"] != true;
                self.skip.set_visible(can_seek && (in_intro || in_credits));
                self.skip.set_label(if in_intro {
                    "Skip intro"
                } else {
                    "Skip credits"
                });
            }
            _ => {}
        }
    }
    pub fn input(
        &mut self,
        m: &Value,
        host: &Rc<RefCell<Host>>,
        win: &adw::ApplicationWindow,
        seconds: u8,
        guest: bool,
    ) {
        self.show();
        if !self.ready.is_null()
            && self
                .noticed
                .is_none_or(|at| at.elapsed() > Duration::from_secs(60))
        {
            self.noticed = Some(Instant::now());
            host.borrow_mut()
                .send(json!({"action":"control","ticket":self.ready["ticket"],"name":"active"}));
        }
        let mut value = m["value"].clone();
        let mut name = s(&m["name"]);
        match s(&m["ui"]) {
            "pip" => {
                if self.in_pip() {
                    self.leave_pip(win);
                } else {
                    self.enter_pip(win, host, false);
                }
                return;
            }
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
                if guest {
                    self.cancel();
                    return;
                }
                if m["id"] != "stop"
                    && (self.status["casting"] == true || self.ready["item"]["kind"] == "Channel")
                {
                    return;
                }
                if self.down.get().is_none() {
                    self.down.set(Action::from_id(s(&m["id"])));
                    self.hold.set_seconds(seconds);
                    self.hold.sample(
                        self.epoch.elapsed(),
                        n(&self.ready["ticket"]),
                        win.is_active() && !self.ready.is_null(),
                        self.down.get(),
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
                if guest {
                    return;
                }
                name = "seek";
                let current = self
                    .seek_pending
                    .map_or(n(&self.status["position"]), |(_, n)| n);
                let delta = match m["skip"].as_u64() {
                    Some(0) => -1000 * self.skips[0] as i64,
                    Some(1) => 1000 * self.skips[1] as i64,
                    _ => m["delta"].as_i64().unwrap_or_default(),
                };
                value = json!(current.saturating_add_signed(delta));
            }
            _ => {}
        }
        if matches!(name, "pause" | "mute") && value.is_null() {
            value = json!(self.status[if name == "pause" { "paused" } else { "muted" }] != true)
        }
        if name == "skip" {
            match self.skip.label().as_deref() {
                Some("Skip intro") => {
                    name = "seek";
                    value = self.status["skip_intro_to"].clone()
                }
                Some("Skip credits") => {
                    name = "seek";
                    value = self.status["skip_credits_to"].clone()
                }
                _ => name = "next",
            }
        }
        if guest && matches!(name, "seek" | "next" | "start" | "finish") {
            return;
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
                self.level_until = Instant::now() + Duration::from_millis(1500);
                value = json!(target);
            } else if name == "seek" {
                let Some((first, end)) = seek_bounds(&self.status) else {
                    return;
                };
                let live = self.ready["item"]["kind"] == "Channel";
                let target = n(&value).clamp(first, if live { end } else { end - 1 });
                self.seek_pending = Some((Instant::now() + Duration::from_secs(1), target));
                let delta = m["delta"]
                    .as_i64()
                    .map_or(String::new(), |v| format!("  {:+}s", v / 1000));
                let time = if live {
                    format!("−{}", clock(end.saturating_sub(target)))
                } else {
                    clock(target)
                };
                self.feedback(&format!("{time}{delta}"), 950);
                value = json!(target);
            }
            host.borrow_mut().send(
                json!({"action":"control","name":name,"ticket":self.ready["ticket"],"value":value}),
            )
        }
    }
    /// The peak of the display the picture is on, for HDR titles.
    fn fit_display(&mut self, host: &RefCell<Host>) {
        let picture = self.pip.as_ref().map_or(&self.picture, |pip| &pip.picture);
        let connector = picture
            .native()
            .and_then(|n| n.surface())
            .filter(|s| s.display().backend().is_wayland())
            .and_then(|s| s.display().monitor_at_surface(&s))
            .and_then(|m| m.connector());
        let peak = connector.and_then(|c| self.displays.lock().unwrap().get(c.as_str()).copied());
        if peak != self.peak {
            self.peak = peak;
            host.borrow_mut()
                .send(json!({"action":"display","peak":peak}));
        }
    }
    fn draw(&mut self, host: &RefCell<Host>) {
        if self.video.current(&self.picture.display()).is_err() {
            self.bus.send(json!({"action":"stop"}));
            return;
        }
        let picture = self.pip.as_ref().map_or(&self.picture, |pip| &pip.picture);
        let Some(scale) = picture
            .native()
            .and_then(|n| n.surface())
            .map(|s| s.scale())
        else {
            return;
        };
        let size =
            [picture.width(), picture.height()].map(|n| (f64::from(n) * scale).round() as i32);
        if let Some(session) = host.borrow_mut().session()
            // Ask even without a size: this also lets a stopping player go.
            && session.gtk_frame_due(size).unwrap_or(false)
            && !size.contains(&0)
        {
            match self.video.draw(session, size) {
                Ok(texture) => picture.set_paintable(Some(&texture)),
                Err(error) => {
                    eprintln!("Shelfskip could not draw video: {error}");
                    self.bus.send(json!({"action":"stop"}))
                }
            }
        }
    }
    pub fn tick(
        &mut self,
        host: &Rc<RefCell<Host>>,
        win: &adw::ApplicationWindow,
        seconds: u8,
        eligible: bool,
    ) {
        if !self.active() && !self.in_pip() {
            return;
        }
        if let Some(toplevel) = win
            .surface()
            .and_then(|s| s.downcast::<gdk::Toplevel>().ok())
        {
            // Wayland never says a window is minimised, only that nobody can see it.
            let away = toplevel
                .state()
                .intersects(gdk::ToplevelState::MINIMIZED | gdk::ToplevelState::SUSPENDED);
            if away != self.away {
                self.away = away;
                let automatic = self.pip.as_ref().is_some_and(|pip| pip.automatic);
                // A finished episode floats too, so the next can't start unseen.
                let showing = self.status["paused"] == false || self.status["ended"] == true;
                if away && eligible && showing {
                    self.enter_pip(win, host, true);
                } else if !away && automatic {
                    self.leave_pip(win);
                }
            }
        }
        if self.in_pip() && self.status["casting"] == true {
            self.leave_pip(win);
        }
        self.fit_display(host);
        self.draw(host);
        let feedback = (Instant::now() < self.feedback_until).then(|| self.feedback.label());
        if let Some(pip) = &mut self.pip {
            pip.tick(feedback.as_deref(), self.hide_after);
            return;
        }
        if self.stats.panel.is_visible() {
            self.stats.layout(win.width(), win.height());
        }
        let narrow = win.width() < 598 || win.height() < 440;
        self.feedback
            .set_visible(Instant::now() < self.feedback_until && self.down.get().is_none());
        self.bottom
            .set_visible(self.top.is_visible() && (!self.hide_bottom || win.is_fullscreen()));
        self.volume.set_visible(!narrow);
        self.level.set_visible(!narrow);
        let level = self.volume.value();
        self.level.set_label(&format!("{level:.0}%"));
        self.level.set_opacity(f64::from(u8::from(
            level > 100. || Instant::now() < self.level_until,
        )));
        self.card.layout(win.width());
        if self.bottom.has_css_class("narrow") != narrow {
            if narrow {
                self.bottom.add_css_class("narrow");
            } else {
                self.bottom.remove_css_class("narrow");
            }
        }
        let live = self.ready["item"]["kind"] == "Channel";
        let window = live && seek_bounds(&self.status).is_some();
        for seek in &self.seeks {
            seek.set_visible((!live || window) && !self.guest);
        }
        self.timeline.set_visible(!live || window);
        self.left.set_visible(!live);
        self.time.set_visible(!live || window);
        self.go_live.set_visible(window && !self.guest);
        // mpv draws subtitles in the video surface, including bitmap subtitles.
        // Keep the whole surface clear of the controls without changing the track.
        let reserve = if self.bottom.is_visible()
            && n(&self.status["subtitles"]) != 0
            && self.status["casting"] != true
        {
            self.bottom.height()
        } else {
            0
        };
        if self.picture.margin_bottom() != reserve {
            self.picture.set_margin_bottom(reserve);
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
                self.guest,
            )
        }
        if !eligible || !win.is_active() || self.options.is_active() {
            self.cancel();
            return;
        }
        let ticket = n(&self.ready["ticket"]);
        self.hold.set_seconds(seconds);
        let now = self.epoch.elapsed();
        if let Some(action) = self.hold.sample(now, ticket, true, self.down.get(), false) {
            host.borrow_mut().send(
                json!({"action":"control","ticket":ticket,"name":"finish","value":action.id()}),
            );
        }
        let progress = self.hold.progress(now);
        // A short tap leaves the ring up for a moment, so it explains itself.
        self.ring
            .set_visible(progress.is_some() || now < self.ring_until);
        if let Some((action, f)) = progress {
            self.ring_until = now + Duration::from_secs(1);
            let host = host.borrow();
            let key = host.shortcuts().label(action.id()).unwrap_or_default();
            let name = shelfskip_desktop::actions::ACTIONS
                .iter()
                .find(|a| a.id == action.id())
                .map_or("", |a| a.name);
            *self.fraction.borrow_mut() = (f, key, name);
            self.ring.queue_draw()
        }
        if self.down.get().is_none()
            && !self.dragging.get()
            && self.scrub.get().is_none()
            && !self.options.is_active()
            && self.status["paused"] == false
            && self.hide_after > 0
            && Instant::now() >= self.hidden_at
            && self.top.is_visible()
        {
            self.top.set_visible(false);
            self.bottom.set_visible(false);
            if !self.card.view.is_visible() && !self.pause_request.is_visible() {
                self.view.set_cursor_from_name(Some("none"));
            }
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
                number("buffer_bytes", 1e6, 1, " MB"),
                number("buffer_limit", 1e6, 0, " MB"),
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
        let card = self.play.card.view.downgrade();
        let host = self.host.clone();
        let holding = Rc::new(Cell::new(None));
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
        let held_key = holding.clone();
        keys.connect_key_pressed(move |_, k, code, mods| {
            let Some(w) = win.upgrade() else {
                return Propagation::Proceed;
            };
            let player = player.upgrade();
            // Text fields can consume a release when focus moves on Tab.
            if w.visible_dialog().is_some()
                || options.upgrade().is_some_and(|p| p.is_active())
                || !nav.upgrade().is_some_and(|p| p.is_visible())
                || gtk::prelude::GtkWindowExt::focus(&w)
                    .and_then(|focus| focus.ancestor(gtk::Popover::static_type()))
                    .is_some_and(|popover| popover.has_css_class("shortcut-menu"))
            {
                return Propagation::Proceed;
            }
            let playing = player.is_some_and(|p| p.is_visible());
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
            if k == Key::Escape {
                if fresh {
                    b.send(json!({"ui":"back"}))
                }
                return Propagation::Stop;
            }
            let action =
                chord(k, mods).and_then(|key| host.borrow().shortcuts().find(playing, &key));
            let Some(action) = action else {
                // Typing a letter while browsing starts a search.
                if !playing
                    && !ctrl
                    && !alt
                    && let Some(ch) = k.to_unicode().filter(|c| c.is_alphanumeric())
                {
                    if fresh {
                        b.send(json!({"ui":"search","seed":ch.to_string()}))
                    }
                    return Propagation::Stop;
                }
                return Propagation::Proceed;
            };
            if action.kind == Kind::Hold {
                if fresh && !modifier && down.borrow().len() == 1 {
                    held_key.set(Some(code));
                    b.send(json!({"ui":"press","id":action.id}))
                }
                return Propagation::Stop;
            }
            // Space presses the focused Up Next button, not pause.
            if action.id == "pause"
                && k == Key::space
                && playing
                && card.upgrade().is_some_and(|card| {
                    card.is_visible()
                        && gtk::prelude::GtkWindowExt::focus(&w).is_some_and(|focus| {
                            &focus == card.upcast_ref::<gtk::Widget>() || focus.is_ancestor(&card)
                        })
                })
            {
                return Propagation::Proceed;
            }
            if action.id == "controls" && w.is_fullscreen() {
                return Propagation::Proceed;
            }
            if fresh || action.kind == Kind::Repeat {
                if playing {
                    b.send(json!({"ui":"shortcut","id":action.id}))
                } else if let Some(m) = command(action.id) {
                    b.send(m)
                }
            }
            Propagation::Stop
        });
        let b = self.bus.clone();
        keys.connect_key_released(move |_, _, code, _| {
            pressed.borrow_mut().remove(&code);
            if holding.get() == Some(code) {
                holding.set(None);
                b.send(json!({"ui":"release"}))
            }
        });
        self.win.add_controller(keys);
        // Side mouse buttons browse, as on Mac and Windows.
        for (button, message) in [(8, json!({"ui":"back"})), (9, json!({"ui":"forward"}))] {
            let click = gtk::GestureClick::builder().button(button).build();
            click.set_propagation_phase(gtk::PropagationPhase::Capture);
            let b = self.bus.clone();
            let player = self.play.view.downgrade();
            let options = self.play.options.downgrade();
            let win = self.win.downgrade();
            let nav = self.start.downgrade();
            click.connect_pressed(move |_, _, _, _| {
                if player.upgrade().is_some_and(|p| !p.is_visible())
                    && win.upgrade().is_some_and(|w| w.visible_dialog().is_none())
                    && options.upgrade().is_some_and(|p| !p.is_active())
                    && nav.upgrade().is_some_and(|p| p.is_visible())
                {
                    b.send(message.clone())
                }
            });
            self.win.add_controller(click);
        }
    }
}
