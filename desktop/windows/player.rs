use super::*;
use hold::{Action, Hold};
use shelfskip_core::profiles::Shader;
use std::{fmt::Write, time::Instant};

mod stats;

const HOLDS: [(Key, Action, &str, u8); 3] = [
    (Key::Q, Action::Stop, "Stop", b'Q'),
    (Key::W, Action::WatchedNext, "Watched & next", b'W'),
    (Key::U, Action::UnwatchedStop, "Unwatched & stop", b'U'),
];
pub const SHADERS: [(Shader, &str); 6] = [
    (Shader::Off, "Off"),
    (Shader::NvScaler, "NVScaler"),
    (Shader::RtxVsr, "NVIDIA RTX VSR"),
    (Shader::Anime4K, "Anime4K"),
    (Shader::ArtCnnC4F16, "ArtCNN C4F16"),
    (Shader::ArtCnnC4F32, "ArtCNN C4F32"),
];

pub fn family(shader: Shader) -> Shader {
    if shader.anime4k_label().is_some() {
        Shader::Anime4K
    } else {
        shader
    }
}

// The video is an HWND above the app. Compose the indicator on the video itself
// so it remains visible even when the player is paused or fullscreen. Only fixed
// strings and bounded drawing coordinates go to libass.
fn countdown(action: Action, part: f32, video: Rect) -> String {
    let &(key, _, label, _) = HOLDS.iter().find(|h| h.1 == action).unwrap();
    let mid = (video.aspect_ratio() * 360.).round() as i32;
    let mut ass = String::new();
    for (tone, fill, inner, outer) in [
        ("231B17", 1., 0., 61.),
        ("6B5E58", 1., 46., 53.),
        ("FFCB65", part, 46., 53.),
    ] {
        let n = (fill * 120.).round() as usize;
        if n == 0 {
            continue;
        }
        if !ass.is_empty() {
            ass.push('\n');
        }
        let _ = write!(ass, r"{{\an7\pos({mid},360)\bord0\shad0\1c&H{tone}&\p1}}");
        for (i, j) in (0..=n).chain((0..=n).rev()).enumerate() {
            let theta = std::f32::consts::TAU * j as f32 / 120.;
            let radius = if i <= n { outer } else { inner };
            let _ = write!(
                ass,
                "{} {:.0} {:.0} ",
                if i == 0 { "m" } else { "l" },
                radius * theta.sin(),
                -radius * theta.cos()
            );
        }
    }
    let _ = write!(
        ass,
        "\n{{\\an5\\pos({mid},360)\\fs38\\b1\\bord0\\shad0}}{}\n{{\\an5\\pos({mid},444)\\fs25\\b1\\bord2\\shad0}}{label}",
        key.name()
    );
    ass
}

#[derive(Default, Copy, Clone, PartialEq)]
enum Flyout {
    #[default]
    Closed,
    Tracks,
    Settings,
    Speed,
    Shader,
    Defaults,
    Cast,
    Chapters,
    Commands,
    Together,
}

pub struct Player {
    ticket: u64,
    ready: Value,
    state: Value,
    tracks: Value,
    receivers: Value,
    pub fullscreen: bool,
    popup: Flyout,
    hold: Hold,
    start: Instant,
    overlay: bool,
    last_move: f64,
    last_click: Option<f64>,
    scrub: Option<u64>,
    stats: bool,
    hide_bar: bool,
    wheel: f32,
    over_timeline: bool,
    volume_target: Option<(Instant, f64)>,
    seek_target: Option<(Instant, u64)>,
    feedback: Option<(Instant, String)>,
}

impl Player {
    pub fn opening(e: &Value, fullscreen: bool) -> Self {
        Self {
            ticket: number(&e["ticket"]),
            ready: Value::Null,
            state: Value::Null,
            tracks: Value::Null,
            receivers: Value::Null,
            fullscreen,
            popup: Flyout::Closed,
            hold: Hold::default(),
            start: Instant::now(),
            overlay: false,
            last_move: 0.,
            last_click: None,
            scrub: None,
            stats: false,
            hide_bar: false,
            wheel: 0.,
            over_timeline: false,
            volume_target: None,
            seek_target: None,
            feedback: None,
        }
    }
    pub fn receive(&mut self, e: Value, surface: &surface::Surface) {
        if e["event"] == "receivers" {
            self.receivers = e["receivers"].clone();
            return;
        }
        if e["ticket"] != self.ticket {
            return;
        }
        match string(&e["event"]) {
            "ready" => {
                self.tracks = e["tracks"].clone();
                self.ready = e;
            }
            "tracks" => self.tracks = e["tracks"].clone(),
            "status" => {
                if e["paused"] == true
                    && e["video"]["surface"].is_array()
                    && e["video"]["surface"] != self.state["video"]["surface"]
                {
                    native::redraw(surface.id.unwrap());
                }
                if e["casting"] != self.state["casting"]
                    || self.volume_target.is_some_and(|(_, v)| e["volume"] == v)
                {
                    self.volume_target = None;
                }
                if self
                    .seek_target
                    .is_some_and(|(_, v)| number(&e["position"]).abs_diff(v) < 400)
                {
                    self.seek_target = None;
                }
                self.state = e;
            }
            _ => {}
        }
    }
    fn toggle(&mut self, flyout: Flyout) {
        self.popup = if self.popup == flyout {
            Flyout::Closed
        } else {
            flyout
        };
        self.last_click = None;
    }
    fn screen(&mut self, ctx: &Context) {
        self.fullscreen = !self.fullscreen;
        ctx.send_viewport_cmd(ViewportCommand::Fullscreen(self.fullscreen));
    }
    fn control(&self, host: &mut Host, name: &str, value: impl Into<Value>) {
        host.send(
            json!({"action":"control","ticket":self.ticket,"name":name,"value":value.into()}),
        );
    }
    fn back(&mut self) {
        self.popup = match self.popup {
            Flyout::Shader | Flyout::Speed | Flyout::Defaults => Flyout::Settings,
            _ => Flyout::Closed,
        };
    }
    fn maximum(&self) -> f64 {
        if self.state["casting"] == true {
            100.
        } else {
            shelfskip_desktop::MAX_VOLUME.into()
        }
    }
    // The host samples mpv at 10 Hz. Fold rapid detents into the last target
    // until mpv acknowledges it, then return to the actual player value.
    fn volume(&self) -> f64 {
        self.volume_target
            .filter(|(at, _)| at.elapsed() < Duration::from_millis(350))
            .map_or_else(|| self.state["volume"].as_f64().unwrap_or(50.), |(_, v)| v)
            .clamp(0., self.maximum())
    }
    fn set_volume(&mut self, host: &mut Host, value: f64) {
        let value = value.round().clamp(0., self.maximum());
        self.volume_target = Some((Instant::now(), value));
        self.control(host, "volume", value);
        self.feedback = Some((Instant::now(), format!("Volume {value}%")));
    }
    fn seek(&mut self, host: &mut Host, delta: i64) {
        let duration = number(&self.state["duration"]);
        if duration > 0 && self.ready["item"]["kind"] != "Channel" {
            let position = self
                .seek_target
                .filter(|(at, _)| at.elapsed() < Duration::from_millis(500))
                .map_or_else(|| number(&self.state["position"]), |(_, pos)| pos);
            let target = position.saturating_add_signed(delta).min(duration - 1);
            self.seek_target = Some((Instant::now(), target));
            self.control(host, "seek", target);
            self.feedback = Some((
                Instant::now(),
                format!("{}   {:+} s", clock(target), delta / 1000),
            ));
        }
    }
    fn timeline(&self, r: Rect) -> Rect {
        if number(&self.state["duration"]) == 0 || self.ready["item"]["kind"] == "Channel" {
            Rect::NOTHING
        } else {
            bounds(93., r.bottom() - 124., r.width() - 186., 24.)
        }
    }
    fn wheel_input(&mut self, ctx: &Context, host: &mut Host, video: Rect, lane: Rect) {
        let Some(at) = ctx.pointer_hover_pos() else {
            return;
        };
        let seek = lane.contains(at);
        if seek != self.over_timeline {
            self.wheel = 0.;
            self.over_timeline = seek;
        }
        if !seek && !video.contains(at) {
            return;
        }
        ctx.input(|i| {
            if !i.modifiers.is_none() || i.pointer.any_down() {
                return;
            }
            for event in &i.events {
                if let Event::MouseWheel {
                    unit,
                    delta,
                    modifiers,
                } = event
                    && modifiers.is_none()
                    && delta.y.abs() > delta.x.abs()
                {
                    self.wheel += match unit {
                        MouseWheelUnit::Line => delta.y,
                        MouseWheelUnit::Point => delta.y / 40.,
                        MouseWheelUnit::Page => delta.y.signum(),
                    };
                }
            }
        });
        let steps = self.wheel.trunc() as i32;
        if steps == 0 {
            return;
        }
        self.wheel -= steps as f32;
        if seek {
            self.seek(host, 5000 * i64::from(steps));
        } else {
            self.set_volume(host, self.volume() + 2. * f64::from(steps));
        }
    }
    fn keys(&mut self, ctx: &Context, host: &mut Host, ready: bool) {
        for event in ctx.input(|i| i.events.clone()) {
            let Event::Key {
                key,
                pressed: true,
                repeat,
                modifiers: m,
                ..
            } = event
            else {
                continue;
            };
            if key == Key::Escape && !repeat {
                if self.popup != Flyout::Closed {
                    self.back();
                } else if self.fullscreen {
                    self.screen(ctx);
                } else {
                    host.send(json!({"action":"stop"}));
                }
                continue;
            }
            if m.ctrl && key == Key::K && !repeat {
                self.toggle(Flyout::Commands);
                continue;
            }
            if !ready || m.alt || m.mac_cmd {
                continue;
            }
            if m.ctrl {
                if self.popup == Flyout::Closed {
                    match key {
                        Key::Plus | Key::Equals => self.control(host, "audio_delay", 1.),
                        Key::Minus => self.control(host, "audio_delay", -1.),
                        _ => {}
                    }
                }
                continue;
            }
            if self.popup != Flyout::Closed {
                continue;
            }
            let s = &self.state;
            let speed = s["speed"].as_f64().unwrap_or(1.);
            let (name, value) = match (key, m.shift) {
                (Key::I, false) if !repeat => {
                    self.stats = !self.stats;
                    continue;
                }
                (Key::H, false) if !repeat && !self.fullscreen => {
                    self.hide_bar = !self.hide_bar;
                    continue;
                }
                (Key::P | Key::Space, false) if !repeat => {
                    self.control(host, "pause", s["paused"] != true);
                    continue;
                }
                (Key::F | Key::F11, false) if !repeat => {
                    self.screen(ctx);
                    continue;
                }
                (Key::ArrowLeft | Key::ArrowRight | Key::ArrowUp | Key::ArrowDown, shift) => {
                    let delta = match key {
                        Key::ArrowRight => {
                            if shift {
                                1000
                            } else {
                                5000
                            }
                        }
                        Key::ArrowLeft => {
                            if shift {
                                -1000
                            } else {
                                -5000
                            }
                        }
                        Key::ArrowUp => {
                            if shift {
                                5000
                            } else {
                                60000
                            }
                        }
                        _ => {
                            if shift {
                                -5000
                            } else {
                                -60000
                            }
                        }
                    };
                    self.seek(host, delta);
                    continue;
                }
                (Key::PageUp | Key::PageDown, true) => {
                    self.seek(host, if key == Key::PageUp { 600000 } else { -600000 });
                    continue;
                }
                (Key::PageUp, false) => ("chapter_next", 1.),
                (Key::PageDown, false) => ("chapter_previous", -1.),
                (Key::Home, false) if number(&s["duration"]) > 0 => {
                    self.control(host, "seek", 0);
                    continue;
                }
                (Key::M, _) if !repeat => {
                    self.control(host, "mute", s["muted"] != true);
                    continue;
                }
                (Key::Num9 | Key::Slash, false) => {
                    self.set_volume(host, self.volume() - 2.);
                    continue;
                }
                (Key::Num0, false) | (Key::Num8, true) => {
                    self.set_volume(host, self.volume() + 2.);
                    continue;
                }
                (Key::OpenBracket, false) => ("speed", (speed / 1.1).max(0.25)),
                (Key::CloseBracket, false) => ("speed", (speed * 1.1).min(4.)),
                (Key::OpenCurlyBracket | Key::OpenBracket, true) => {
                    ("speed", (speed / 2.).max(0.25))
                }
                (Key::CloseCurlyBracket | Key::CloseBracket, true) => {
                    ("speed", (speed * 2.).min(4.))
                }
                (Key::Backspace, false) => ("speed", 1.),
                (Key::Period, false) => ("frame_step", 1.),
                (Key::Comma, false) => ("frame_back_step", 1.),
                (Key::O, _) | (Key::P, true) => ("progress", 1.),
                (Key::V, false) => ("sub_visibility", 1.),
                (Key::J, false) => ("cycle_subtitles", 1.),
                (Key::J, true) => ("cycle_subtitles", -1.),
                (Key::Backtick, _) | (Key::Num3, true) => ("cycle_audio", 1.),
                (Key::Z, false) => ("sub_delay", -1.),
                (Key::Z, true) | (Key::X, false) => ("sub_delay", 1.),
                (Key::R, false) => ("sub_pos", -1.),
                (Key::R, true) | (Key::T, false) => ("sub_pos", 1.),
                (Key::G, true) => ("sub_scale", 1.),
                (Key::F, true) => ("sub_scale", -1.),
                (Key::B, false) => ("deband", 1.),
                (Key::D, false) => ("deinterlace", 1.),
                (Key::L, false) => ("ab_loop", 1.),
                (Key::Num1, false) => ("contrast", -1.),
                (Key::Num2, false) => ("contrast", 1.),
                (Key::Num3, false) => ("brightness", -1.),
                (Key::Num4, false) => ("brightness", 1.),
                (Key::Num5, false) => ("gamma", -1.),
                (Key::Num6, false) => ("gamma", 1.),
                (Key::Num7, false) => ("saturation", -1.),
                (Key::Num8, false) => ("saturation", 1.),
                _ => continue,
            };
            self.control(host, name, value);
        }
    }
    fn protected(
        &mut self,
        ctx: &Context,
        host: &mut Host,
        surface: &surface::Surface,
        video: Rect,
        pointer: Option<Action>,
        mut eligible: bool,
    ) {
        let mut down = pointer;
        let mut fresh = false;
        eligible &= !native::hold_interrupted();
        ctx.input(|i| {
            eligible &= i.focused && i.modifiers.is_none() && !i.events.iter().any(|e| matches!(e, Event::WindowFocused(_)));
            if pointer.is_some() {
                fresh = i.pointer.primary_pressed();
                eligible &= i.pointer.primary_down();
            } else if i.pointer.any_down() || i.pointer.any_pressed() {
                eligible = false;
            }
            for key in &i.keys_down {
                if let Some(&(_, action, _, vk)) = HOLDS.iter().find(|h| h.0 == *key)
                    && down.is_none()
                    && native::key_down(vk)
                {
                    down = Some(action);
                    fresh = i.events.iter().any(|e| matches!(e,Event::Key{key:k,pressed:true,repeat:false,modifiers,..} if k==key && modifiers.is_none()));
                } else {
                    eligible = false;
                }
            }
            // A chord may have come and gone between two animation frames.
            for event in &i.events {
                if let Event::Key { key, pressed: true, modifiers, .. } = event
                    && (!modifiers.is_none() || !HOLDS.iter().any(|h| h.0 == *key && Some(h.1) == down))
                {
                    eligible = false;
                }
            }
        });
        if down.is_none() && !self.hold.armed() {
            eligible &= surface.neutral();
        }
        if self.stop_only() && down.is_some_and(|action| action != Action::Stop) {
            eligible = false;
        }
        let now = self.start.elapsed();
        let finish = self.hold.sample(now, self.ticket, eligible, down, fresh);
        if let Some((action, part)) = self.hold.progress(now) {
            self.control(host, "overlay", countdown(action, part, video));
            self.overlay = true;
        } else if self.overlay {
            self.control(host, "overlay", "");
            self.overlay = false;
        }
        if let Some(action) = finish {
            let key = HOLDS.iter().find(|h| h.1 == action).unwrap().0;
            self.control(host, "finish", key.name());
        }
    }
    fn stop_only(&self) -> bool {
        self.state["casting"] == true || self.ready["item"]["kind"] == "Channel"
    }
    fn bar(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        prefs: &Preferences,
        guest: bool,
    ) -> Option<Action> {
        let r = ui.max_rect();
        let w = r.width();
        let y = r.bottom() - 72.;
        let pos = number(&self.state["position"]);
        let len = number(&self.state["duration"]);
        let paused = self.state["paused"] == true;
        let muted = self.state["muted"] == true;
        let lane = self.timeline(r);
        if lane.is_positive() {
            let resp = ui
                .interact(lane, ui.id().with("seek"), Sense::click_and_drag())
                .on_hover_cursor(CursorIcon::PointingHand);
            if let Some(p) = resp.interact_pointer_pos() {
                let time =
                    (((p.x - lane.left()) / lane.width()).clamp(0., 1.) as f64 * len as f64) as u64;
                if resp.dragged() {
                    self.scrub = Some(time);
                }
                if resp.clicked() || resp.drag_stopped() {
                    self.seek_target = None;
                    self.control(host, "seek", time);
                    self.scrub = None;
                }
            }
            let now = self.scrub.unwrap_or(pos).min(len);
            let x = lane.left() + lane.width() * (now as f64 / len as f64) as f32;
            ui.painter().hline(
                lane.x_range(),
                y - 40.,
                Stroke::new(4_f32, Color32::from_white_alpha(70)),
            );
            ui.painter()
                .hline(lane.left()..=x, y - 40., Stroke::new(4_f32, WHITE));
            ui.painter().circle_filled(pos2(x, y - 40.), 6., SKY);
            ui.painter().text(
                pos2(82., y - 40.),
                Align2::RIGHT_CENTER,
                clock(now),
                heading(14.),
                WHITE,
            );
            ui.painter().text(
                pos2(w - 82., y - 40.),
                Align2::LEFT_CENTER,
                format!("−{}", clock(len - now)),
                heading(14.),
                WHITE,
            );
        }
        let play = Rect::from_center_size(pos2(94., y), Vec2::splat(49.));
        let resp = hit(
            ui,
            play,
            "play-pause",
            if paused { "Play" } else { "Pause" },
        );
        ui.painter()
            .circle_filled(play.center(), 24., if resp.hovered() { WHITE } else { SKY });
        icon(
            ui,
            if paused { "play" } else { "pause" },
            play.center(),
            24.,
            INK,
        );
        if resp.clicked() {
            self.control(host, "pause", !paused);
        }
        for (x, icon, label, step) in [
            (24., "back-10", "Back ten seconds", -10000),
            (121., "forward-10", "Forward ten seconds", 10000),
        ] {
            if len > 0 && action_icon(ui, bounds(x, y - 22., 44., 44.), icon, label, WHITE) {
                self.seek(host, step);
            }
        }
        if action_icon(
            ui,
            bounds(169., y - 19., 38., 38.),
            if muted { "mute" } else { "volume" },
            "Mute",
            WHITE,
        ) {
            self.control(host, "mute", !muted);
        }
        let width = (w - 505.).clamp(0., 117.);
        let bar = bounds(215., y - 16., width, 32.);
        let max = self.maximum() as f32;
        let amber = rgb(255, 188, 94);
        if width >= 48. {
            let response = ui
                .interact(bar, ui.id().with("volume"), Sense::click_and_drag())
                .on_hover_cursor(CursorIcon::PointingHand);
            if let Some(p) = response.interact_pointer_pos() {
                self.set_volume(host, f64::from((p.x - bar.left()) * max / width));
            }
            let normal = bar.left() + width * 100. / max;
            let thumb = bar.left() + width * self.volume() as f32 / max;
            let p = ui.painter();
            p.hline(
                bar.x_range(),
                y,
                Stroke::new(4_f32, Color32::from_white_alpha(70)),
            );
            p.hline(bar.left()..=thumb.min(normal), y, Stroke::new(4_f32, SKY));
            if thumb > normal {
                p.hline(normal..=thumb, y, Stroke::new(4_f32, amber));
            }
            if max > 100. {
                p.vline(normal, y - 8.0..=y + 8., Stroke::new(2_f32, WHITE));
            }
            p.circle_filled(
                pos2(thumb, y),
                5.,
                if thumb > normal { amber } else { WHITE },
            );
            response.on_hover_text("100% normal");
        }
        ui.painter().text(
            pos2(
                if width >= 48. {
                    bar.right() + 11.
                } else {
                    210.
                },
                y,
            ),
            Align2::LEFT_CENTER,
            format!("{:.0}%", self.volume()),
            heading(14.),
            if self.volume() > 100. { amber } else { WHITE },
        );
        for (i, glyph, label, menu) in [
            (0, "wide", "Fullscreen", Flyout::Closed),
            (1, "subtitles", "Audio and subtitles", Flyout::Tracks),
            (2, "settings", "Playback settings", Flyout::Settings),
            (3, "chapters", "Chapters", Flyout::Chapters),
        ] {
            if action_icon(
                ui,
                bounds(w - 62. - i as f32 * 42., y - 19., 38., 38.),
                glyph,
                label,
                WHITE,
            ) {
                if i == 0 {
                    self.screen(ui.ctx());
                } else {
                    self.toggle(menu);
                }
            }
        }
        if self.state["has_next"] == true
            && action_icon(
                ui,
                bounds(w - 230., y - 19., 38., 38.),
                "skip-next",
                "Next",
                WHITE,
            )
        {
            self.control(host, "next", 0);
        }
        for (field, label) in [("intro", "Skip intro"), ("credits", "Skip credits")] {
            if let [from, to] = array(&self.ready[field])
                && (number(from)..number(to)).contains(&pos)
                && w > 914.
                && ui
                    .put(bounds(w / 2. - 65., y - 18., 130., 36.), primary(label))
                    .clicked()
            {
                self.control(host, "seek", number(to));
            }
        }
        if guest {
            return None;
        }
        let mut down = None;
        let compact = w < 570.;
        let center = w / 2.;
        let y = r.bottom() - 22.;
        let start = center
            - if self.stop_only() {
                78.
            } else if compact {
                167.
            } else {
                247.
            };
        let secs = format!("Hold {}s", prefs.seconds);
        if hit(ui, bounds(start, y - 15., 67., 30.), "seconds", &secs).clicked() {
            self.toggle(Flyout::Settings);
        }
        ui.painter().text(
            pos2(start + 33., y),
            Align2::CENTER_CENTER,
            secs,
            FontId::proportional(13.),
            SKY,
        );
        let mut x = start + 70.;
        for (key, action, label, _) in HOLDS.into_iter().take(if self.stop_only() { 1 } else { 3 })
        {
            let width = if compact {
                85.
            } else {
                match action {
                    Action::Stop => 86.,
                    Action::WatchedNext => 159.,
                    Action::UnwatchedStop => 180.,
                }
            };
            let b = bounds(x, y - 16., width, 32.);
            let resp = ui
                .interact(b, ui.id().with(key), Sense::click_and_drag())
                .on_hover_cursor(CursorIcon::PointingHand);
            resp.widget_info(|| WidgetInfo::labeled(WidgetType::Button, true, label));
            if resp.contains_pointer() || resp.has_focus() {
                ui.painter()
                    .rect_filled(b, 6, Color32::from_white_alpha(25));
            }
            if resp.contains_pointer() && resp.is_pointer_button_down_on() {
                down = Some(action);
            }
            let cap = bounds(x + 8., y - 10., 22., 20.);
            ui.painter().rect_stroke(
                cap,
                4,
                Stroke::new(1_f32, Color32::from_white_alpha(140)),
                StrokeKind::Inside,
            );
            ui.painter().text(
                cap.center(),
                Align2::CENTER_CENTER,
                key.name(),
                heading(12.),
                WHITE,
            );
            let short = match action {
                Action::Stop => "Stop",
                Action::WatchedNext => "Next",
                Action::UnwatchedStop => "Reset",
            };
            text_line(
                ui,
                bounds(x + 37., y - 14., width - 38., 28.),
                if compact { short } else { label },
                FontId::proportional(13.),
                WHITE,
            );
            x += width;
        }
        down
    }
    fn requested_shader(&self) -> Option<Shader> {
        Shader::deserialize(&self.state["video"]["shader_requested"]).ok()
    }
    fn shader(&self) -> (&'static str, String) {
        let video = &self.state["video"];
        let choice = self.requested_shader().map(family);
        let name = SHADERS
            .iter()
            .find(|(id, _)| choice == Some(*id))
            .map_or("Unknown", |entry| entry.1);
        let passes = number(&video["shader_passes"]);
        let status = match string(&video["shader_state"]) {
            "active" if passes > 1 => format!("Active · {passes} passes"),
            "active" => "Active".into(),
            "not_needed" => "No upscaling needed".into(),
            "unsupported" => "Unavailable".into(),
            "failed" => "Failed".into(),
            "off" => "Off".into(),
            "waiting" => "Waiting for video".into(),
            _ => "Unverified".into(),
        };
        (name, status)
    }
    fn flyout(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        video: Rect,
        prefs: &mut Preferences,
        library: &mut library::Library,
    ) -> Rect {
        let (width, height) = match self.popup {
            Flyout::Settings => (295., 238.),
            Flyout::Speed => (264., 206.),
            Flyout::Shader => (384., 326.),
            Flyout::Defaults => (380., 306.),
            _ => (428., 306.),
        };
        let w = (video.width() - 40.).min(width);
        let h = (video.height() - 20.).min(height);
        let rect = bounds(video.right() - w - 20., video.bottom() - h - 8., w, h);
        let inner = &mut at(ui, rect.shrink(15.), "flyout");
        inner.set_clip_rect(rect);
        inner.painter().rect_filled(rect, 9, rgb(35, 36, 40));
        inner.set_width(w - 30.);
        ScrollArea::vertical()
            .max_height(h - 77.)
            .id_salt(("flyout-scroll", self.popup as u8))
            .show(inner, |ui| {
                ui.set_width(w - 30.);
                match self.popup {
                    Flyout::Tracks => ui.columns(2, |cols| {
                        for (col, kind, name, label) in [
                            (0, "Audio", "audio", "Audio"),
                            (1, "Subtitle", "subtitles", "Subtitles"),
                        ] {
                            let ui = &mut cols[col];
                            ui.label(bold(label, 16.));
                            if col == 1 && ui.radio(number(&self.state[name]) == 0, "Off").clicked()
                            {
                                self.control(host, name, 0);
                            }
                            for t in array(&self.tracks).iter().filter(|t| t["kind"] == kind) {
                                let text = string(&t["label"]);
                                if ui.radio(self.state[name] == t["id"], text).clicked() {
                                    self.control(host, name, t["id"].clone());
                                }
                            }
                        }
                    }),
                    Flyout::Settings => {
                        let (name, status) = self.shader();
                        let shader = if self.state["casting"] == true {
                            "Receiver".into()
                        } else if matches!(status.as_str(), "Unavailable" | "Failed") {
                            status
                        } else if let Some(preset) =
                            self.requested_shader().and_then(Shader::anime4k_label)
                        {
                            format!("{name} {preset}")
                        } else {
                            name.into()
                        };
                        ui.spacing_mut().item_spacing.y = 5.;
                        for (label, choice, next) in [
                            (
                                "Speed",
                                format!("{:.2}×", self.state["speed"].as_f64().unwrap_or(1.)),
                                Flyout::Speed,
                            ),
                            ("Shader", shader, Flyout::Shader),
                            ("Library defaults", String::new(), Flyout::Defaults),
                        ] {
                            let (row, response) = ui.allocate_exact_size(
                                vec2(ui.available_width(), 36.),
                                Sense::click(),
                            );
                            if response.hovered() || response.has_focus() {
                                ui.painter().rect_filled(row, 5, soft(ui));
                            }
                            text_line(ui, row.shrink(6.), label, heading(15.), WHITE);
                            ui.painter().text(
                                row.right_center() - vec2(25., 0.),
                                Align2::RIGHT_CENTER,
                                choice,
                                FontId::proportional(14.),
                                SKY,
                            );
                            icon(
                                ui,
                                "chevron",
                                row.right_center() - vec2(11., 0.),
                                14.,
                                WHITE,
                            );
                            if response.on_hover_cursor(CursorIcon::PointingHand).clicked() {
                                self.popup = next;
                                if next == Flyout::Defaults {
                                    library
                                        .load_profile(host, self.ready["item"]["library"].as_str());
                                }
                            }
                        }
                        ui.horizontal(|ui| {
                            ui.label("Hold");
                            ui.add(Slider::new(&mut prefs.seconds, 1..=5).suffix(" s"));
                        });
                    }
                    Flyout::Defaults => library.defaults(ui, host),
                    Flyout::Speed => {
                        ui.heading("Speed");
                        ui.horizontal_wrapped(|ui| {
                            for v in [0.5, 0.75, 1., 1.25, 1.5, 2.] {
                                if ui
                                    .selectable_label(
                                        self.state["speed"].as_f64() == Some(v),
                                        format!("{v}×"),
                                    )
                                    .clicked()
                                {
                                    self.control(host, "speed", v);
                                    self.back();
                                }
                            }
                        });
                    }
                    Flyout::Shader => {
                        let video = &self.state["video"];
                        if self.state["casting"] == true {
                            ui.label("The receiver handles video scaling.");
                            return;
                        }
                        let requested = self.requested_shader();
                        let choice = requested.map(family);
                        let (_, status) = self.shader();
                        let compact = h < 295.;
                        let row = if compact { 25. } else { 34. };
                        ui.spacing_mut().item_spacing = vec2(4., if compact { 2. } else { 5. });
                        ui.spacing_mut().button_padding = vec2(7., if compact { 3. } else { 7. });
                        ui.spacing_mut().interact_size.y = row;
                        ui.label(bold(format!("Video shader · {status}"), 15.));
                        ui.horizontal_wrapped(|ui| {
                            for (value, label) in SHADERS {
                                let selected = choice == Some(value);
                                if ui.selectable_label(selected, label).clicked() && !selected {
                                    self.control(host, "shader", json!(value));
                                }
                            }
                        });
                        if choice == Some(Shader::Anime4K) {
                            let (fast, hq) = Shader::ANIME4K_PRESETS[1..].split_at(6);
                            for (tier, modes) in [("Fast", fast), ("HQ", hq)] {
                                ui.horizontal(|ui| {
                                    ui.add_sized([46., row], Label::new(bold(tier, 14.)));
                                    for &mode in modes {
                                        let label = mode.anime4k_label().unwrap();
                                        let short = label.split_whitespace().next().unwrap();
                                        let button =
                                            Button::selectable(requested == Some(mode), short);
                                        if ui
                                            .add_sized([45., row], button)
                                            .on_hover_text(label)
                                            .clicked()
                                        {
                                            self.control(host, "shader", json!(mode));
                                        }
                                    }
                                });
                            }
                            let mode = Shader::Anime4K;
                            if ui
                                .selectable_label(
                                    requested == Some(mode),
                                    mode.anime4k_label().unwrap(),
                                )
                                .clicked()
                            {
                                self.control(host, "shader", json!(mode));
                            }
                        }
                        if let Some(error) = video["shader_error"].as_str() {
                            ui.label(error);
                        }
                    }
                    Flyout::Commands => {
                        ui.label(bold("Commands", 18.));
                        for (name, menu) in [
                            ("Audio and subtitles", Flyout::Tracks),
                            ("Playback settings", Flyout::Settings),
                            ("Watch Together", Flyout::Together),
                            ("Chapters", Flyout::Chapters),
                        ] {
                            if ui.button(name).clicked() {
                                self.popup = menu;
                            }
                        }
                        if ui.button("Playback stats     I").clicked() {
                            self.stats = !self.stats;
                            self.popup = Flyout::Closed;
                        }
                        if !self.fullscreen && ui.button("Toggle controls     H").clicked() {
                            self.hide_bar = !self.hide_bar;
                            self.popup = Flyout::Closed;
                        }
                        if ui.button("Fullscreen     F").clicked() {
                            self.screen(ui.ctx());
                            self.popup = Flyout::Closed;
                        }
                    }
                    Flyout::Together => library.together(ui, host),
                    Flyout::Chapters => {
                        ui.label(bold("Chapters", 18.));
                        for (name, label) in [
                            ("chapter_previous", "Previous chapter"),
                            ("chapter_next", "Next chapter"),
                        ] {
                            if ui.button(label).clicked() {
                                self.control(host, name, 0);
                            }
                        }
                        for (name, label) in [("intro", "Introduction"), ("credits", "Credits")] {
                            if let [t, _] = array(&self.ready[name])
                                && ui
                                    .button(format!("{}   {label}", clock(number(t))))
                                    .clicked()
                            {
                                self.control(host, "seek", t.clone());
                            }
                        }
                    }
                    Flyout::Cast => {
                        ui.label(bold("Cast", 18.));
                        if self.receivers.is_null() {
                            ui.spinner();
                        } else if array(&self.receivers).is_empty() {
                            ui.label("No receivers found");
                        }
                        for row in array(&self.receivers) {
                            if ui.button(string(&row["name"])).clicked() {
                                self.control(host, "cast", row["id"].clone());
                            }
                        }
                        if self.state["casting"] == true && ui.button("Play here").clicked() {
                            self.control(host, "play_here", 0);
                        }
                    }
                    Flyout::Closed => {}
                }
            });
        let y = rect.bottom() - 47.;
        if matches!(
            self.popup,
            Flyout::Speed | Flyout::Shader | Flyout::Defaults
        ) && inner
            .put(
                bounds(rect.left() + 10., y, 81., 34.),
                Button::new("‹  Back").frame(false),
            )
            .clicked()
        {
            self.back();
        }
        if self.popup == Flyout::Tracks
            && inner
                .put(
                    bounds(rect.left() + 10., y, 175., 34.),
                    Button::new(RichText::new("Playback settings").color(SKY)).frame(false),
                )
                .clicked()
        {
            self.popup = Flyout::Settings;
        }
        if inner
            .put(bounds(rect.right() - 99., y, 85., 34.), primary("Done"))
            .clicked()
        {
            self.popup = Flyout::Closed;
        }
        rect
    }
    pub fn show(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        surface: &surface::Surface,
        prefs: &mut Preferences,
        blocked: bool,
        library: &mut library::Library,
    ) -> (Option<Rect>, Option<native::Clip>) {
        let ctx = ui.ctx().clone();
        let now = elapsed(&ctx);
        let r = ui.max_rect();
        let w = r.width();
        if !ui.visuals().dark_mode {
            ui.set_style(ctx.style_of(Theme::Dark));
        }
        let ready = !self.ready.is_null() && !self.state.is_null();
        let was_open = self.popup != Flyout::Closed;
        let focused = ctx.input(|i| i.focused);
        let accepts_input =
            !blocked && focused && !ctx.wants_keyboard_input() && !Popup::is_any_open(&ctx);
        let was_visible = !self.fullscreen
            || now - self.last_move < 2.6
            || self.state["paused"] == true
            || self.overlay;
        if accepts_input {
            self.keys(&ctx, host, ready);
        }
        if ctx.input(|i| !i.events.is_empty()) || !ready {
            self.last_move = now;
        }
        let chrome = !self.fullscreen
            || now - self.last_move < 2.6
            || self.state["paused"] == true
            || self.popup != Flyout::Closed
            || self.overlay;
        let bar = chrome && (self.fullscreen || !self.hide_bar);
        let video = if chrome {
            bounds(0., 50., w, r.height() - if bar { 183. } else { 50. })
        } else {
            r
        };
        if accepts_input && ready && !was_open && self.popup == Flyout::Closed {
            let lane = if bar && was_visible {
                self.timeline(r)
            } else {
                Rect::NOTHING
            };
            self.wheel_input(&ctx, host, if was_visible { video } else { r }, lane);
        } else {
            self.wheel = 0.;
        }
        let mut pointer = None;
        if chrome {
            if !self.fullscreen {
                caption(ui, bounds(60., 0., w - 360., 48.), true);
            } else {
                native::caption(1., Rect::NOTHING, Rect::NOTHING);
            }
            if action_icon(ui, bounds(14., 5., 40., 40.), "back", "Back", WHITE) {
                if self.popup != Flyout::Closed {
                    self.back();
                } else {
                    host.send(json!({"action":"stop"}));
                }
            }
            let item = &self.ready["item"];
            let label = item["series_title"]
                .as_str()
                .unwrap_or_else(|| string(&item["title"]));
            text_line(
                ui,
                bounds(
                    65.,
                    2.,
                    w - 351.,
                    if item["kind"] == "Episode" { 23. } else { 46. },
                ),
                label,
                heading(18.),
                WHITE,
            );
            if item["kind"] == "Episode" {
                text_line(
                    ui,
                    bounds(65., 25., w - 351., 22.),
                    &format!(
                        "S{} E{} · {}",
                        number(&item["season"]),
                        number(&item["number"]),
                        string(&item["title"])
                    ),
                    FontId::proportional(13.),
                    WHITE,
                );
            }
            let edge = w - if self.fullscreen { 12. } else { 150. };
            if ready {
                for (dx, glyph, name, menu) in [
                    (40., "cast", "Cast", Flyout::Cast),
                    (84., "party", "Watch Together", Flyout::Together),
                    (128., "more", "Commands", Flyout::Commands),
                ] {
                    if action_icon(ui, bounds(edge - dx, 5., 40., 40.), glyph, name, WHITE) {
                        self.toggle(menu);
                        if self.popup == Flyout::Cast {
                            self.receivers = Value::Null;
                            host.send(json!({"action":"receivers"}));
                        }
                    }
                }
                if bar {
                    pointer = self.bar(ui, host, prefs, library.guest());
                }
            }
        } else {
            native::caption(1., Rect::NOTHING, Rect::NOTHING);
            ctx.set_cursor_icon(CursorIcon::None);
        }
        if !ready {
            ui.put(
                Rect::from_center_size(video.center(), Vec2::splat(44.)),
                Spinner::new().color(SKY),
            );
        }
        let resp = ui.interact(video, ui.id().with("picture"), Sense::click_and_drag());
        if !blocked && !was_open && self.popup == Flyout::Closed && ready {
            if resp.drag_started() && !self.fullscreen {
                ctx.send_viewport_cmd(ViewportCommand::StartDrag);
                self.last_click = None;
            }
            if resp.double_clicked() {
                self.last_click = None;
                self.screen(&ctx);
            } else if resp.clicked() {
                self.last_click =
                    Some(now + ctx.options(|o| o.input_options.max_double_click_delay));
            }
            if self.last_click.is_some_and(|time| time <= now) {
                self.last_click = None;
                self.control(host, "pause", self.state["paused"] != true);
            }
        }
        let panel = if self.popup != Flyout::Closed {
            let rect = self.flyout(ui, host, video, prefs, library);
            if resp.clicked() && !ui.rect_contains_pointer(rect) {
                self.popup = Flyout::Closed;
            }
            Some(rect)
        } else {
            None
        };
        let eligible = ready
            && !blocked
            && !was_open
            && panel.is_none()
            && !ctx.wants_keyboard_input()
            && !Popup::is_any_open(&ctx)
            && !library.guest();
        self.hold.set_seconds(prefs.seconds);
        // In fullscreen, the controls and menus cover pixels, never rescale them.
        let output = if self.fullscreen { r } else { video };
        self.protected(&ctx, host, surface, output, pointer, eligible);
        let mut holes: Vec<Rect> = panel.into_iter().collect();
        if Popup::is_any_open(&ctx) {
            ctx.memory(|m| {
                holes.extend(
                    m.layer_ids()
                        .filter(|id| id.order == Order::Foreground && m.areas().is_visible(id))
                        .filter_map(|id| m.area_rect(id.id)),
                )
            });
        }
        if ready {
            self.show_stats(ui, video, &mut holes);
        }
        if let Some((at, message)) = &self.feedback
            && at.elapsed() < Duration::from_millis(950)
            && !self.overlay
            && panel.is_none()
        {
            let rect = Rect::from_center_size(video.center(), vec2(185., 48.));
            ui.painter().rect_filled(rect, 8, FILM);
            ui.painter().text(
                rect.center(),
                Align2::CENTER_CENTER,
                message,
                heading(18.),
                WHITE,
            );
            holes.push(rect);
        }
        let clip = (ready && (video != output || !holes.is_empty())).then(|| {
            let pixels = |rect| native::pixels(rect, output, ctx.pixels_per_point());
            native::Clip {
                visible: pixels(video),
                holes: holes.into_iter().map(pixels).collect(),
            }
        });
        (ready.then_some(output), clip)
    }
}
