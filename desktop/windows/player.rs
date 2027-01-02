use super::*;
use hold::{Action, Hold};
use shelfskip_core::profiles::Shader;
use shelfskip_desktop::actions::Kind;
use shelfskip_desktop::session::seek_bounds;
use std::{fmt::Write, time::Instant};

mod hold_notice;
mod slider;
mod stats;
mod up_next;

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
fn countdown(key: &str, label: &str, part: f32, video: Rect) -> String {
    // Keys such as { and \ would otherwise read as subtitle markup.
    let key = key
        .replace('\\', "\u{29F5}")
        .replace('{', "\\{")
        .replace('}', "\\}");
    let size = if key.chars().count() > 2 { 24 } else { 38 };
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
        "\n{{\\an5\\pos({mid},360)\\fs{size}\\b1\\bord0\\shad0}}{key}\n{{\\an5\\pos({mid},444)\\fs25\\b1\\bord2\\shad0}}{label}"
    );
    ass
}

// "1×", "0.25×": no trailing zeros on the whole numbers.
fn speed_label(value: f64) -> String {
    let text = format!("{value:.2}");
    format!("{}×", text.trim_end_matches('0').trim_end_matches('.'))
}

fn quality_label(value: &str) -> &'static str {
    match value {
        "full_hd" => "1080p",
        "hd" => "720p",
        "sd" => "480p",
        _ => "Original",
    }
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
    Quality,
    Shortcuts,
}

impl Flyout {
    fn label(self) -> &'static str {
        match self {
            Self::Closed => "",
            Self::Tracks => "Audio and subtitles",
            Self::Settings => "Playback settings",
            Self::Speed => "Speed",
            Self::Shader => "Video shader",
            Self::Defaults => "Library defaults",
            Self::Cast => "Cast",
            Self::Chapters => "Chapters",
            Self::Commands => "Commands",
            Self::Together => "Watch Together",
            Self::Quality => "Quality",
            Self::Shortcuts => "Keyboard shortcuts",
        }
    }

    fn parent(self) -> Self {
        match self {
            Self::Shader | Self::Speed | Self::Quality | Self::Defaults => Self::Settings,
            _ => Self::Closed,
        }
    }
}

// The key being held, and what holding it does.
#[derive(Clone, Copy)]
struct Held {
    key: Key,
    codes: [u8; 2],
    action: Action,
}

// The palette row's icon, where one says something. Others have none.
fn glyph(id: &str, paused: bool, muted: bool) -> &'static str {
    match id {
        "pause" if paused => "play",
        "pause" => "pause",
        "stats" => "stats",
        "next" => "skip-next",
        "fullscreen" => "wide",
        "mute" if muted => "volume",
        "mute" => "mute",
        "stop" => "close-player",
        "watched_next" => "watched",
        "unwatched_stop" => "unwatched",
        "back_5" => "back-5",
        "forward_5" => "forward-5",
        "start" => "start-over",
        "tracks" => "subtitles",
        "settings" => "settings",
        "chapters" => "chapters",
        "together" => "party",
        "audio_next" => "audio",
        "audio_delay_down" | "audio_delay_up" => "audio-delay",
        "subtitles_next" | "subtitles_previous" | "subtitles_toggle" => "subtitles",
        "slower" | "faster" | "speed_normal" | "speed_half" | "speed_double" => "speed",
        "brightness_down" | "brightness_up" => "brightness",
        _ if id.starts_with("cast") => "cast",
        _ => "",
    }
}

// Use a stable ID even when the artwork and accessible action name change.
fn player_icon(ui: &Ui, rect: Rect, id: &str, glyph: &str, label: &str) -> Response {
    let response = hit(ui, rect, id, label);
    if response.hovered() {
        ui.painter()
            .rect_filled(rect, 5, Color32::from_white_alpha(28));
    }
    icon(
        ui,
        glyph,
        rect.center(),
        (rect.height() * 0.55).min(26.),
        WHITE,
    );
    response.on_hover_text(label)
}

fn play_label(guest: bool, paused: bool) -> &'static str {
    if guest {
        "Ask to pause"
    } else if paused {
        "Play"
    } else {
        "Pause"
    }
}

fn painted_label(ui: &Ui, id: impl std::hash::Hash, rect: Rect, text: &str) {
    ui.interact(rect, ui.make_persistent_id(id), Sense::hover())
        .widget_info(|| WidgetInfo::labeled(WidgetType::Label, true, text));
}

// egui uses Enter/Space to click a focused control, and arrows to navigate
// between controls (or adjust a slider). Tab is always navigation.
fn widget_key(key: Key, has_focus: bool) -> bool {
    key == Key::Tab
        || has_focus
            && matches!(
                key,
                Key::Enter
                    | Key::Space
                    | Key::ArrowLeft
                    | Key::ArrowRight
                    | Key::ArrowUp
                    | Key::ArrowDown
                    | Key::Home
                    | Key::End
            )
}

fn first_activation_only(ctx: &Context) {
    // egui clicks a focused button for each Space/Enter press, including OS repeats.
    ctx.input_mut(|i| {
        i.events.retain(|event| {
            !matches!(
                event,
                Event::Key {
                    key: Key::Space | Key::Enter,
                    pressed: true,
                    repeat: true,
                    ..
                }
            )
        });
    });
}

pub struct Player {
    ticket: u64,
    ready: Value,
    state: Value,
    tracks: Value,
    subtitle_search: Value,
    subtitle_language: usize,
    pub cast: Value,
    // “Look for Cast devices” is waiting for its answer.
    looking: bool,
    pub fullscreen: bool,
    pub pip_requested: bool,
    popup: Flyout,
    flyout_focus: Flyout,
    flyout_opener: Option<Id>,
    hold: Hold,
    held: Option<Held>,
    announced_hold: Option<Action>,
    // A short tap shows the ring for a moment, so a stray press explains itself.
    tap: Option<(Instant, Action)>,
    start: Instant,
    overlay: bool,
    last_move: f64,
    last_click: Option<f64>,
    scrub: Option<u64>,
    stats: bool,
    hide_bar: bool,
    subtitle_inset: u8,
    wheel: f32,
    over_timeline: bool,
    volume_target: Option<(Instant, f64)>,
    // When the level last changed. Its number shows briefly, or while above 100%.
    volume_changed: Option<Instant>,
    seek_target: Option<(Instant, u64)>,
    feedback: Option<(Instant, String)>,
    // The queued episode, once the host has named it.
    next: Value,
    card_open: bool,
    last_active: Option<Instant>,
}

impl Player {
    pub fn opening(e: &Value, fullscreen: bool) -> Self {
        Self {
            ticket: number(&e["ticket"]),
            ready: Value::Null,
            state: Value::Null,
            tracks: Value::Null,
            subtitle_search: Value::Null,
            subtitle_language: 0,
            cast: Value::Null,
            looking: false,
            fullscreen,
            pip_requested: false,
            popup: Flyout::Closed,
            flyout_focus: Flyout::Closed,
            flyout_opener: None,
            hold: Hold::default(),
            held: None,
            announced_hold: None,
            tap: None,
            start: Instant::now(),
            overlay: false,
            last_move: 0.,
            last_click: None,
            scrub: None,
            stats: false,
            hide_bar: false,
            subtitle_inset: 0,
            wheel: 0.,
            over_timeline: false,
            volume_target: None,
            volume_changed: None,
            seek_target: None,
            feedback: None,
            next: Value::Null,
            card_open: false,
            last_active: None,
        }
    }
    pub fn devices(&mut self, event: &Value) {
        if event["asked"] == true {
            self.looking = false;
        }
    }
    fn can_cast(&self) -> bool {
        !array(&self.cast["receivers"]).is_empty() || self.state["casting"] == true
    }
    fn look(&mut self, host: &mut Host) {
        self.looking = true;
        host.send(json!({"action":"receivers"}));
    }
    pub fn receive(&mut self, e: Value, surface: &surface::Surface) {
        if e["ticket"] != self.ticket {
            return;
        }
        match string(&e["event"]) {
            "ready" => {
                self.tracks = e["tracks"].clone();
                self.subtitle_search = Value::Null;
                if e["find_subtitles"] == true && e["online_subtitles"] == true { self.popup = Flyout::Tracks; }
                self.ready = e;
            }
            "tracks" => self.tracks = e["tracks"].clone(),
            "subtitle_search" => self.subtitle_search = e,
            "next" => self.next = e["item"].clone(),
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
        self.popup = self.popup.parent();
    }

    fn flyout_icon(&mut self, ui: &Ui, rect: Rect, glyph: &str, menu: Flyout) {
        let response = player_icon(ui, rect, glyph, glyph, menu.label());
        ui.ctx().accesskit_node_builder(response.id, |node| {
            // AccessKit Windows 0.27 drops Invoke for expandable nodes but
            // does not implement the UI Automation ExpandCollapse pattern.
            node.set_description(if self.popup == menu || self.popup.parent() == menu {
                "Expanded"
            } else {
                "Collapsed"
            });
        });
        if response.clicked() {
            self.flyout_opener = Some(response.id);
            self.toggle(menu);
        }
    }
    // One row of − and + buttons that nudge a sound, subtitle or picture setting.
    fn adjust(&self, ui: &mut Ui, host: &mut Host, label: &str, name: &str) {
        ui.horizontal(|ui| {
            ui.label(label);
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                for (glyph, verb, step) in [("+", "Increase", 1), ("−", "Decrease", -1)] {
                    let subject = match name {
                        "audio_delay" => "audio delay",
                        "sub_delay" => "subtitle delay",
                        "sub_pos" => "subtitle position",
                        "sub_scale" => "subtitle size",
                        _ => label,
                    };
                    let response = ui.button(glyph).on_hover_text(format!("{verb} {label}"));
                    style::name(&response, &format!("{verb} {subject}"));
                    if response.clicked() {
                        self.control(host, name, step);
                    }
                }
            });
        });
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
    // The player and picture-in-picture share one level control.
    fn volume_bar(&mut self, ui: &mut Ui, host: &mut Host, left: f32, y: f32, width: f32) {
        let bar = bounds(left, y - 16., width, 32.);
        let max = self.maximum() as f32;
        let amber = rgb(255, 188, 94);
        let mut pointed = false;
        if width >= 48. {
            let range = slider::Range {
                max: self.maximum(),
                step: 2.,
            };
            let response = ui
                .interact(bar, ui.id().with("volume"), Sense::click_and_drag())
                .on_hover_cursor(CursorIcon::PointingHand);
            if let Some(p) = response.interact_pointer_pos() {
                self.set_volume(host, f64::from((p.x - bar.left()) * max / width));
            } else if let Some(value) = range.adjustment(&response, self.volume()) {
                self.set_volume(host, value);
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
            pointed = response.hovered() || response.dragged();
            range.describe(
                ui,
                response.on_hover_text("100% normal"),
                "Volume",
                self.volume(),
                format!("{:.0}%", self.volume()),
            );
        }
        const SHOWN: Duration = Duration::from_millis(1500);
        let recent = self
            .volume_changed
            .and_then(|at| SHOWN.checked_sub(at.elapsed()));
        if let Some(left) = recent {
            ui.ctx().request_repaint_after(left);
        }
        if recent.is_none() && !pointed && self.volume() <= 100. {
            return;
        }
        ui.painter().text(
            pos2(
                if width >= 48. {
                    bar.right() + 11.
                } else {
                    left - 5.
                },
                y,
            ),
            Align2::LEFT_CENTER,
            format!("{:.0}%", self.volume()),
            heading(14.),
            if self.volume() > 100. { amber } else { WHITE },
        );
    }
    fn set_volume(&mut self, host: &mut Host, value: f64) {
        let value = value.round().clamp(0., self.maximum());
        self.volume_target = Some((Instant::now(), value));
        self.volume_changed = Some(Instant::now());
        self.control(host, "volume", value);
        self.feedback = Some((Instant::now(), format!("Volume {value}%")));
    }
    /// Three seconds longer than the echo of a volume or seek step.
    pub fn notice(&mut self, message: &str) {
        self.feedback = Some((Instant::now() + Duration::from_secs(3), message.to_owned()));
    }
    fn target_position(&self) -> u64 {
        self.seek_target
            .filter(|(at, _)| at.elapsed() < Duration::from_millis(500))
            .map_or_else(|| number(&self.state["position"]), |(_, pos)| pos)
    }

    fn seek_to(&mut self, host: &mut Host, target: u64) {
        self.seek_target = Some((Instant::now(), target));
        self.control(host, "seek", target);
    }

    fn seek_lane(
        &mut self,
        ui: &Ui,
        host: &mut Host,
        lane: Rect,
        (first, end): (u64, u64),
        guest: bool,
    ) -> u64 {
        let len = end - first;
        let range = slider::Range {
            max: (len - 1) as f64 / 1000.,
            step: 5.,
        };
        let response = ui.interact(
            lane,
            ui.id().with("seek"),
            if guest {
                Sense::hover()
            } else {
                Sense::click_and_drag()
            },
        );
        if !guest {
            if let Some(p) = response.interact_pointer_pos() {
                let part = f64::from(((p.x - lane.left()) / lane.width()).clamp(0., 1.));
                let time = first + (part * len as f64) as u64;
                if response.dragged() {
                    self.scrub = Some(time);
                }
                if response.clicked() || response.drag_stopped() {
                    self.seek_to(host, time.min(end - 1));
                    self.scrub = None;
                }
            } else if let Some(seconds) = range.adjustment(
                &response,
                self.target_position()
                    .clamp(first, end - 1)
                    .saturating_sub(first) as f64
                    / 1000.,
            ) {
                self.scrub = None;
                self.seek_to(
                    host,
                    first + ((seconds * 1000.).round() as u64).min(len - 1),
                );
            }
        }
        let now = self
            .scrub
            .unwrap_or_else(|| self.target_position())
            .clamp(first, end)
            - first;
        let response = if guest {
            response
        } else {
            response.on_hover_cursor(CursorIcon::PointingHand)
        };
        range.describe(
            ui,
            response,
            "Playback position",
            now.min(len - 1) as f64 / 1000.,
            format!("{} of {}", clock(now), clock(len)),
        );
        now
    }

    fn seek(&mut self, host: &mut Host, delta: i64, guest: bool) {
        if !guest && let Some((first, end)) = seek_bounds(&self.state) {
            let target = self
                .target_position()
                .saturating_add_signed(delta)
                .clamp(first, end - 1);
            self.seek_to(host, target);
            let label = if self.ready["item"]["kind"] == "Channel" {
                format!("−{}", clock(end - target))
            } else {
                clock(target)
            };
            self.feedback = Some((Instant::now(), format!("{label}   {:+} s", delta / 1000)));
        }
    }
    fn can_seek(&self, library: &library::Library) -> bool {
        !library.guest() && seek_bounds(&self.state).is_some() && self.state["ended"] != true
    }

    pub fn media_state(
        &self,
        guest: bool,
    ) -> Option<(u64, &str, &str, u64, u64, bool, bool, bool, bool)> {
        if self.ready.is_null() || self.state.is_null() {
            return None;
        }
        let item = &self.ready["item"];
        let duration = number(&self.state["duration"]);
        let ended = self.state["ended"] == true;
        Some((
            self.ticket,
            self.title(),
            item["poster"]
                .as_str()
                .unwrap_or_else(|| string(&item["id"])),
            number(&self.state["position"]),
            duration,
            self.state["paused"] == true,
            ended,
            self.state["has_next"] == true,
            !guest && !ended && item["kind"] != "Channel" && duration > 0,
        ))
    }

    pub fn media_command(
        &mut self,
        host: &mut Host,
        library: &library::Library,
        ticket: u64,
        command: crate::media::Command,
    ) {
        if ticket != self.ticket || library.guest() || self.ready.is_null() || self.state.is_null()
        {
            return;
        }
        let ended = self.state["ended"] == true;
        match command {
            crate::media::Command::Play if !ended && self.state["paused"] == true => {
                self.control(host, "pause", false)
            }
            crate::media::Command::Pause if !ended && self.state["paused"] == false => {
                self.control(host, "pause", true)
            }
            crate::media::Command::Next if self.state["has_next"] == true => {
                self.control(host, "next", 0)
            }
            crate::media::Command::Seek(target) if self.can_seek(library) => {
                self.seek_to(host, target.min(number(&self.state["duration"]) - 1))
            }
            _ => {}
        }
    }
    fn timeline(&self, r: Rect, guest: bool) -> Rect {
        if guest || seek_bounds(&self.state).is_none() {
            Rect::NOTHING
        } else {
            bounds(93., r.bottom() - 90., r.width() - 186., 24.)
        }
    }
    fn wheel_input(
        &mut self,
        ctx: &Context,
        host: &mut Host,
        video: Rect,
        lane: Rect,
        guest: bool,
    ) {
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
            self.seek(host, 5000 * i64::from(steps), guest);
        } else {
            self.set_volume(host, self.volume() + 2. * f64::from(steps));
        }
    }
    fn keys(
        &mut self,
        ctx: &Context,
        host: &mut Host,
        library: &mut library::Library,
        ready: bool,
    ) {
        let focus = ctx.memory(|m| m.focused());
        let navigating = ctx.input(|i| i.key_pressed(Key::Tab));
        for press in keys::presses(&ctx.input(|i| i.events.clone())) {
            if press.key == Key::Escape && press.plain && !press.repeat {
                if self.popup != Flyout::Closed {
                    self.back();
                } else if self.offering() {
                    self.control(host, "cancel_next", "");
                } else if self.fullscreen {
                    self.screen(ctx);
                } else {
                    host.send(json!({"action":"stop"}));
                }
                return;
            }
            if self.popup != Flyout::Closed || navigating || widget_key(press.key, focus.is_some())
            {
                continue;
            }
            let Some(action) = host.shortcuts().find(true, &press.chord) else {
                continue;
            };
            if press.repeat && action.kind != Kind::Repeat {
                continue;
            }
            match action.id {
                "commands" => {
                    self.flyout_opener = focus;
                    self.open_commands(library);
                }
                "shortcuts" => {
                    self.flyout_opener = focus;
                    library.edit_shortcuts(None);
                    self.toggle(Flyout::Shortcuts);
                }
                "settings" => {
                    self.flyout_opener = focus;
                    self.toggle(Flyout::Settings);
                }
                _ if !ready => {}
                _ if self.unavailable(action.unavailable_in, library) => {}
                id => {
                    if let Some(held) = Action::from_id(id) {
                        if press.plain && !library.guest() {
                            self.held = Some(Held {
                                key: press.key,
                                codes: keys::codes(&press),
                                action: held,
                            });
                            self.tap = Some((Instant::now(), held));
                        }
                    } else {
                        self.run(ctx, host, library, id);
                    }
                }
            }
        }
        if self.popup == Flyout::Commands
            && library::Library::take_commands_shortcut(ctx, host, true)
        {
            self.choose(ctx, host, library, "shortcuts");
        }
    }
    fn open_commands(&mut self, library: &mut library::Library) {
        library.reset_commands();
        self.toggle(Flyout::Commands);
    }
    fn unavailable(&self, places: &[&str], library: &library::Library) -> bool {
        let (party, sync) = library.sharing();
        places.iter().any(|place| match *place {
            "party" => party,
            "sync" => sync,
            "casting" => self.state["casting"] == true,
            "live" => self.ready["item"]["kind"] == "Channel",
            _ => false,
        })
    }
    /// Does what a shared action means here.
    fn run(&mut self, ctx: &Context, host: &mut Host, library: &mut library::Library, id: &str) {
        let speed = self.state["speed"].as_f64().unwrap_or(1.);
        let (name, value) = match id {
            "pause" if library.guest() => {
                library.ask_to_pause(host);
                return;
            }
            "pause" => {
                self.control(host, "pause", self.state["paused"] != true);
                return;
            }
            "back_1" => return self.seek(host, -1000, library.guest()),
            "forward_1" => return self.seek(host, 1000, library.guest()),
            "back_5" => return self.seek(host, -5000, library.guest()),
            "forward_5" => return self.seek(host, 5000, library.guest()),
            "back_60" => return self.seek(host, -60000, library.guest()),
            "forward_60" => return self.seek(host, 60000, library.guest()),
            "back_600" => return self.seek(host, -600000, library.guest()),
            "forward_600" => return self.seek(host, 600000, library.guest()),
            "start" => {
                if !library.guest() && number(&self.state["duration"]) > 0 {
                    self.control(host, "seek", 0);
                }
                return;
            }
            "next" => {
                if !library.guest() && self.state["has_next"] == true {
                    self.control(host, "next", 0);
                }
                return;
            }
            "volume_down" => return self.set_volume(host, self.volume() - 2.),
            "volume_up" => return self.set_volume(host, self.volume() + 2.),
            "mute" => {
                self.control(host, "mute", self.state["muted"] != true);
                return;
            }
            "fullscreen" => return self.screen(ctx),
            "stats" => {
                self.stats = !self.stats;
                return;
            }
            "controls" => {
                self.hide_bar = !self.fullscreen && !self.hide_bar;
                return;
            }
            "slower" => ("speed", (speed / 1.1).max(0.25)),
            "faster" => ("speed", (speed * 1.1).min(4.)),
            "speed_half" => ("speed", (speed / 2.).max(0.25)),
            "speed_double" => ("speed", (speed * 2.).min(4.)),
            "speed_normal" => ("speed", 1.),
            "chapter_next" => ("chapter_next", 1.),
            "chapter_previous" => ("chapter_previous", -1.),
            "audio_next" => ("cycle_audio", 1.),
            "subtitles_next" => ("cycle_subtitles", 1.),
            "subtitles_previous" => ("cycle_subtitles", -1.),
            "subtitles_toggle" => ("sub_visibility", 1.),
            "subtitle_delay_down" => ("sub_delay", -1.),
            "subtitle_delay_up" => ("sub_delay", 1.),
            "subtitle_up" => ("sub_pos", -1.),
            "subtitle_down" => ("sub_pos", 1.),
            "subtitle_smaller" => ("sub_scale", -1.),
            "subtitle_larger" => ("sub_scale", 1.),
            "audio_delay_down" => ("audio_delay", -1.),
            "audio_delay_up" => ("audio_delay", 1.),
            "progress" => ("progress", 1.),
            "frame_back" => ("frame_back_step", 1.),
            "frame_forward" => ("frame_step", 1.),
            "loop" => ("ab_loop", 1.),
            "deband" => ("deband", 1.),
            "deinterlace" => ("deinterlace", 1.),
            _ => match id.rsplit_once('_') {
                Some((name @ ("contrast" | "brightness" | "gamma" | "saturation"), way)) => {
                    (name, if way == "up" { 1. } else { -1. })
                }
                _ => return,
            },
        };
        self.control(host, name, value);
    }
    /// What the palette can do to the title on screen.
    fn palette_rows(&self, host: &Host, library: &library::Library) -> Vec<library::Row> {
        let paused = self.state["paused"] == true;
        let muted = self.state["muted"] == true;
        let row = |id: &str, label: &str, hint: String, words: &str| library::Row {
            glyph: glyph(id, paused, muted),
            id: id.into(),
            label: label.into(),
            hint,
            words: words.into(),
        };
        let list = host.shortcuts().event();
        let mut rows: Vec<_> = array(&list["actions"])
            .iter()
            .filter(|a| a["place"] == "player")
            .filter(|a| {
                let places: Vec<_> = array(&a["unavailable_in"]).iter().map(string).collect();
                !self.unavailable(&places, library)
                    && match string(&a["id"]) {
                        "next" => self.state["has_next"] == true && !library.guest(),
                        "controls" => !self.fullscreen,
                        "back_1" | "back_5" | "back_60" | "back_600" | "forward_1"
                        | "forward_5" | "forward_60" | "forward_600" | "start" | "chapter_next"
                        | "chapter_previous" | "frame_back" | "frame_forward" | "loop" => {
                            self.can_seek(library)
                        }
                        _ => true,
                    }
                    && (!library.guest() || a["kind"] != "hold")
            })
            .map(|a| {
                let key = string(&a["keys"][0]["label"]);
                let hint = if a["kind"] == "hold" && !key.is_empty() {
                    format!("Hold {key}")
                } else {
                    key.into()
                };
                let name = if a["id"] == "pause" && library.guest() {
                    "Ask to pause"
                } else {
                    string(&a["name"])
                };
                row(string(&a["id"]), name, hint, string(&a["words"]))
            })
            .collect();
        if !self.unavailable(&["party", "sync"], library) {
            if array(&self.cast["receivers"]).is_empty() {
                rows.push(row(
                    "cast_look",
                    "Look for Cast devices",
                    String::new(),
                    "device tv",
                ));
            }
            for device in array(&self.cast["receivers"]) {
                let id = format!("cast:{}", string(&device["id"]));
                let name = format!("Cast to {}", string(&device["name"]));
                rows.push(row(&id, &name, String::new(), "device tv"));
            }
        }
        for (id, name, words) in [
            ("tracks", "Audio and subtitles", "language captions"),
            (
                "settings",
                "Playback settings",
                "preferences quality speed shader",
            ),
            ("chapters", "Chapters", "intro credits"),
            ("together", "Watch Together", "party syncplay"),
        ] {
            let hint = host.shortcuts().label(id).unwrap_or_default();
            rows.push(row(id, name, hint, words));
        }
        // What people reach for comes first, then the screen's panels, then
        // seeking and picture adjustments.
        const FIRST: [&str; 8] = [
            "pause",
            "stats",
            "next",
            "fullscreen",
            "mute",
            "stop",
            "watched_next",
            "unwatched_stop",
        ];
        rows.sort_by_key(|row| {
            FIRST
                .iter()
                .position(|id| *id == row.id)
                .unwrap_or_else(|| match row.id.as_str() {
                    id if id.starts_with("cast") => 10,
                    "tracks" | "settings" | "chapters" | "together" => 11,
                    _ => 12,
                })
        });
        rows
    }
    fn choose(&mut self, ctx: &Context, host: &mut Host, library: &mut library::Library, id: &str) {
        self.popup = match id {
            "shortcuts" => {
                library.edit_shortcuts(None);
                Flyout::Shortcuts
            }
            "tracks" => Flyout::Tracks,
            "settings" => Flyout::Settings,
            "chapters" => Flyout::Chapters,
            "together" => Flyout::Together,
            "cast_look" => {
                self.look(host);
                Flyout::Cast
            }
            _ => Flyout::Closed,
        };
        // Opening the palette was deliberate, so a hold acts straight away.
        if let Some(device) = id.strip_prefix("cast:") {
            self.control(host, "cast", device);
        } else if Action::from_id(id).is_some() {
            self.control(host, "finish", id);
        } else if self.popup == Flyout::Closed {
            self.run(ctx, host, library, id);
        }
    }
    pub fn rebound(&mut self) {
        self.hold.rebound();
        self.held = None;
        self.tap = None;
    }

    fn announce_hold(
        &mut self,
        ctx: &Context,
        active: Option<Action>,
        done: Option<Action>,
        seconds: u8,
    ) {
        if let Some(message) =
            hold_notice::transition(&mut self.announced_hold, active, done, seconds)
        {
            announce(ctx, message);
        }
    }

    fn protected(
        &mut self,
        ctx: &Context,
        host: &mut Host,
        surface: &surface::Surface,
        video: Rect,
        mut eligible: bool,
        seconds: u8,
    ) {
        let mut down = None;
        let mut fresh = false;
        eligible &= !native::hold_interrupted();
        let held = self.held;
        let mut released = false;
        ctx.input(|i| {
            eligible &= i.focused && i.modifiers.is_none() && !i.events.iter().any(|e| matches!(e, Event::WindowFocused(_)));
            if i.pointer.any_down() || i.pointer.any_pressed() {
                eligible = false;
            }
            let pressed = |key: &Key| {
                i.events.iter().any(|e| {
                    matches!(e, Event::Key{key:k,pressed:true,repeat:false,modifiers,..} if k==key && modifiers.is_none())
                })
            };
            for key in &i.keys_down {
                match held {
                    Some(h)
                        if h.key == *key
                            && down.is_none()
                            && h.codes.iter().any(|&c| c > 0 && native::key_down(c)) =>
                    {
                        down = Some(h.action);
                        fresh = pressed(key);
                    }
                    _ => eligible = false,
                }
            }
            released = held.is_some_and(|h| !i.keys_down.contains(&h.key));
            // A chord may have come and gone between two animation frames.
            for event in &i.events {
                if let Event::Key { key, pressed: true, modifiers, .. } = event
                    && (!modifiers.is_none() || held.is_none_or(|h| h.key != *key))
                {
                    eligible = false;
                }
            }
        });
        if down.is_none() && !self.hold.armed() {
            eligible &= surface.neutral();
        }
        let now = self.start.elapsed();
        self.hold.set_seconds(seconds);
        let finish = self.hold.sample(now, self.ticket, eligible, down, fresh);
        if released {
            self.held = None;
        }
        const TAP: Duration = Duration::from_secs(1);
        let progress = self.hold.progress(now);
        self.announce_hold(ctx, progress.map(|(action, _)| action), finish, seconds);
        let ring = progress.or_else(|| {
            let (at, action) = self.tap?;
            let left = TAP.checked_sub(at.elapsed()).filter(|_| eligible)?;
            ctx.request_repaint_after(left);
            Some((action, 0.))
        });
        if let Some((action, part)) = ring {
            let key = host.shortcuts().label(action.id()).unwrap_or_default();
            let list = host.shortcuts().event();
            let name = array(&list["actions"])
                .iter()
                .find(|a| a["id"] == action.id())
                .map_or("", |a| string(&a["name"]));
            self.control(host, "overlay", countdown(&key, name, part, video));
            self.overlay = true;
        } else if self.overlay {
            self.control(host, "overlay", "");
            self.overlay = false;
        }
        if let Some(action) = finish {
            self.tap = None;
            self.control(host, "finish", action.id());
        }
    }
    fn bar(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        library: &library::Library,
        prefs: &Preferences,
    ) {
        let r = ui.max_rect();
        let w = r.width();
        let y = r.bottom() - 38.;
        let range = seek_bounds(&self.state);
        let live = self.ready["item"]["kind"] == "Channel";
        let paused = self.state["paused"] == true;
        let muted = self.state["muted"] == true;
        let guest = library.guest();
        let lane = self.timeline(r, guest);
        if lane.is_positive()
            && let Some((first, end)) = range
        {
            let len = end - first;
            let now = self.seek_lane(ui, host, lane, (first, end), guest);
            let behind = len - now;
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
                if live {
                    if behind <= 6_000 {
                        "Live".into()
                    } else {
                        format!("−{}", clock(behind))
                    }
                } else {
                    clock(now)
                },
                heading(14.),
                WHITE,
            );
            if live {
                ui.add_enabled_ui(paused || behind > 6_000, |ui| {
                    if player_icon(
                        ui,
                        bounds(w - 49., y - 56., 32., 32.),
                        "go-live",
                        "skip-next",
                        "Go live",
                    )
                    .clicked()
                    {
                        self.seek_target = None;
                        self.control(host, "go_live", 0);
                    }
                });
            } else {
                ui.painter().text(
                    pos2(w - 82., y - 40.),
                    Align2::LEFT_CENTER,
                    format!("−{}", clock(behind)),
                    heading(14.),
                    WHITE,
                );
            }
        }
        let play = Rect::from_center_size(pos2(94., y), Vec2::splat(49.));
        let resp = hit(ui, play, "play-pause", play_label(guest, paused));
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
            if guest {
                library.ask_to_pause(host);
            } else {
                self.control(host, "pause", !paused);
            }
        }
        for (x, direction, name, sign) in
            [(24., "back", "Back", -1), (121., "forward", "Forward", 1)]
        {
            let seconds = prefs.player[format!("skip_{direction}")]
                .as_i64()
                .unwrap_or(10);
            if !guest
                && range.is_some()
                && action_icon(
                    ui,
                    bounds(x, y - 22., 44., 44.),
                    &format!("{direction}-{seconds}"),
                    &format!("{name} {seconds} seconds"),
                    WHITE,
                )
            {
                self.seek(host, sign * 1000 * seconds, guest);
            }
        }
        if player_icon(
            ui,
            bounds(169., y - 19., 38., 38.),
            "mute",
            if muted { "mute" } else { "volume" },
            if muted { "Unmute" } else { "Mute" },
        )
        .clicked()
        {
            self.control(host, "mute", !muted);
        }
        self.volume_bar(ui, host, 215., y, (w - 505.).clamp(0., 117.));
        if player_icon(
            ui,
            bounds(w - 62., y - 19., 38., 38.),
            "fullscreen",
            "wide",
            if self.fullscreen {
                "Exit fullscreen"
            } else {
                "Fullscreen"
            },
        )
        .clicked()
        {
            self.screen(ui.ctx());
        }
        for (i, glyph, menu) in [
            (1, "subtitles", Flyout::Tracks),
            (2, "settings", Flyout::Settings),
            (3, "chapters", Flyout::Chapters),
        ] {
            self.flyout_icon(
                ui,
                bounds(w - 62. - i as f32 * 42., y - 19., 38., 38.),
                glyph,
                menu,
            );
        }
        if self.state["has_next"] == true
            && !guest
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
        // The pill sits right of the volume readout and left of the Next button.
        let mut skip = None;
        if self.can_seek(library) {
            if let Some(to) = self.state["skip_intro_to"].as_u64() {
                skip = Some(("Skip intro", to));
            } else if let Some(to) = self.state["skip_credits_to"].as_u64() {
                skip = Some(("Skip credits", to));
            }
        }
        if let Some((label, target)) = skip
            && w > 770.
            && ui
                .put(bounds(w - 368., y - 18., 130., 36.), primary(label))
                .clicked()
        {
            self.control(host, "seek", target);
        }
    }
    // A guest is waiting to hear whether the host allows a pause. It floats
    // above the controls like the Up Next card, so it stays up while they hide.
    fn pause_request(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        (guest, sequence): (&str, &Value),
        card: Option<Rect>,
        panel: Option<Rect>,
        blocked: bool,
    ) -> Rect {
        let r = ui.max_rect();
        let width = (r.width() - 40.).min(360.);
        let text = if guest.is_empty() {
            "A guest asked to pause".to_owned()
        } else {
            format!("{guest} asked to pause")
        };
        let mut job =
            epaint::text::LayoutJob::simple(text.clone(), heading(16.), WHITE, width - 28.);
        job.wrap.max_rows = 2;
        let name = ui.painter().layout_job(job);
        let name_height = name.size().y;
        let height = name_height + 28. + 12. + 36.;
        let mut rect = Rect::from_min_size(
            pos2(r.right() - 20. - width, r.bottom() - 107. - height),
            vec2(width, height),
        );
        // Beside an open flyout when there's room, otherwise above it.
        if let Some(panel) = panel {
            let left = panel.left() - 10. - width;
            if left >= r.left() + 20. {
                rect = rect.translate(vec2(left - rect.left(), 0.));
            } else {
                rect = rect.translate(vec2(0., panel.top() - 10. - rect.bottom()));
            }
        }
        if let Some(card) = card.filter(|card| card.intersects(rect)) {
            rect = rect.translate(vec2(0., card.top() - 10. - rect.bottom()));
        }
        if rect.top() < 56. {
            rect = rect.translate(vec2(0., 56. - rect.top()));
        }
        // A click on the card must not pause the picture behind it.
        ui.interact(rect, Id::new("pause-request"), Sense::CLICK);
        ui.painter()
            .rect_filled(rect, 14, Color32::from_rgba_unmultiplied(12, 13, 17, 240));
        let x = rect.left() + 14.;
        let y = rect.top() + 14.;
        painted_label(
            ui,
            "pause-request-label",
            bounds(x, y, width - 28., name_height),
            &text,
        );
        ui.painter().galley(pos2(x, y), name, WHITE);
        let by = y + name_height + 12.;
        let mut pressed = None;
        let mut bx = x;
        for (id, label, value) in [
            ("pause-allow", "Allow", true),
            ("pause-decline", "Decline", false),
        ] {
            let text = ui.painter().layout_no_wrap(
                label.to_owned(),
                heading(14.),
                if value { INK } else { WHITE },
            );
            let b = bounds(bx, by, text.size().x + 32., 36.);
            let response = ui
                .interact(b, Id::new(id), Sense::click())
                .on_hover_cursor(CursorIcon::PointingHand);
            response.widget_info(|| {
                WidgetInfo::labeled(
                    WidgetType::Button,
                    !blocked,
                    format!("{label} pause request"),
                )
            });
            let fill = match (value, response.hovered()) {
                (true, false) => WHITE,
                (true, true) => Color32::from_gray(223),
                (false, false) => Color32::from_white_alpha(43),
                (false, true) => Color32::from_white_alpha(76),
            };
            ui.painter().rect_filled(b, 9, fill);
            if response.has_focus() {
                ui.painter().rect_stroke(
                    b.expand(3.),
                    11,
                    Stroke::new(3_f32, SKY),
                    StrokeKind::Middle,
                );
            }
            ui.painter().galley(
                pos2(b.left() + 16., b.center().y - text.size().y / 2.),
                text,
                WHITE,
            );
            if response.clicked() && !blocked {
                pressed = Some(value);
            }
            bx = b.right() + 8.;
        }
        if let Some(value) = pressed {
            host.send(
                json!({"action":"party_action","sequence":sequence,"name":"answer","value":value}),
            );
        }
        rect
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
    // Saved copies, live channels, groups and small files report no lower limits.
    fn qualities(&self) -> &[Value] {
        if self.state["casting"] == true {
            &[]
        } else {
            array(&self.ready["qualities"])
        }
    }
    fn flyout(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        video: Rect,
        prefs: &mut Preferences,
        library: &mut library::Library,
    ) -> Rect {
        let height_id = ui.make_persistent_id(("flyout-height", self.popup as u8));
        let together = self.popup == Flyout::Together;
        let (width, initial_height) = match self.popup {
            Flyout::Tracks => (480., 380.),
            Flyout::Settings => (295., 394.),
            Flyout::Quality => (264., 250.),
            Flyout::Speed => (264., 294.),
            Flyout::Shader => (384., 326.),
            Flyout::Defaults => (380., 306.),
            Flyout::Commands | Flyout::Shortcuts => (428., 520.),
            Flyout::Together => (428., 170.),
            _ => (428., 306.),
        };
        let height = ui.data(|data| data.get_temp::<f32>(height_id)).unwrap_or(initial_height);
        let w = (video.width() - 40.).min(width);
        let h = (video.height() - 20.).min(height);
        let rect = bounds(video.right() - w - 20., video.bottom() - h - 8., w, h);
        let shown = self.popup;
        let returning_to = (self.flyout_focus.parent() == shown && self.flyout_focus != shown)
            .then_some(self.flyout_focus);
        let entering = std::mem::replace(&mut self.flyout_focus, shown) != shown;
        let inner = &mut at(ui, rect.shrink(15.), "flyout");
        inner.set_clip_rect(rect);
        inner.painter().rect_filled(rect, 9, rgb(35, 36, 40));
        inner.set_width(w - 30.);
        if shown != Flyout::Commands {
            let title = inner.interact(
                bounds(rect.left() + 15., rect.top() + 15., w - 30., 18.),
                inner.id().with(("flyout-title", shown as u8)),
                Sense::focusable_noninteractive(),
            );
            if entering && returning_to.is_none() {
                title.request_focus();
            }
            title.widget_info(|| WidgetInfo::labeled(WidgetType::Label, true, shown.label()));
        }
        let scroll = ScrollArea::vertical()
            .max_height((h - if together { 60. } else { 77. }).max(1.))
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
                            if self.state["casting"] != true {
                                if col == 0 && self.state["series_audio_available"] == true {
                                    if !self.state["audio"].is_null() && ui.button("Use audio language for series").clicked() {
                                        self.control(host, "series_audio", true);
                                    }
                                    if self.state["series_audio_saved"] == true && ui.button("Use library audio for series").clicked() {
                                        self.control(host, "series_audio", false);
                                    }
                                }
                                self.adjust(
                                    ui,
                                    host,
                                    "Delay",
                                    if col == 0 { "audio_delay" } else { "sub_delay" },
                                );
                                if col == 1 {
                                    for (id, label, values) in
                                        shelfskip_desktop::settings::SUBTITLE_CHOICES
                                    {
                                        let choices: Vec<_> = values
                                            .iter()
                                            .enumerate()
                                            .map(|(i, &v)| (json!(i), v))
                                            .collect();
                                        let mut value = self.state["subtitle_style"][id].clone();
                                        library::panels::setting(ui, label, &mut value, &choices);
                                        if value != self.state["subtitle_style"][id] {
                                            self.control(host, id, value);
                                        }
                                    }
                                }
                                if col == 1 && self.ready["online_subtitles"] == true {
                                    let languages = shelfskip_desktop::settings::LANGUAGES;
                                    ComboBox::from_id_salt("subtitle-search-language")
                                        .selected_text(languages[self.subtitle_language].1)
                                        .show_ui(ui, |ui| {
                                            for (index, (_, label)) in languages.iter().enumerate() {
                                                ui.selectable_value(&mut self.subtitle_language, index, *label);
                                            }
                                        });
                                    let message = string(&self.subtitle_search["message"]);
                                    if ui.add_enabled(!matches!(message, "Searching…" | "Downloading…"), Button::new("Find subtitles")).clicked() {
                                        self.control(host, "find_subtitles", languages[self.subtitle_language].0);
                                    }
                                    if self.ready["stremio_subtitles"] == true {
                                        ui.label(shelfskip_desktop::settings::STREMIO_DISCLOSURE);
                                        if ui.add_enabled(!matches!(message, "Searching…" | "Downloading…"), Button::new("Search OpenSubtitles via Stremio")).clicked() {
                                            self.control(host, "find_stremio_subtitles", languages[self.subtitle_language].0);
                                        }
                                    }
                                    if !message.is_empty() { ui.label(message); }
                                    for (index, label) in array(&self.subtitle_search["matches"]).iter().enumerate() {
                                        if ui.button(string(label)).clicked() { self.control(host, "use_subtitle", index); }
                                    }
                                    if let Some(sites) = self.ready["subtitle_websites"].as_array() {
                                        ui.label(if sites.is_empty() { "Browser search unavailable for this title" }
                                            else { shelfskip_desktop::settings::SUBTITLE_WEBSITE_DISCLOSURE });
                                        for site in sites {
                                            let caption = format!("Search {}", string(&site["name"]));
                                            ui.hyperlink_to(caption, string(&site["url"]));
                                        }
                                    }
                                }
                            }
                        }
                    }),
                    Flyout::Settings => {
                        if self.state["casting"] != true {
                            use shelfskip_desktop::settings::{DIALOGUE_LEVELS, PICTURE_SIZES};
                            for (id, label, values) in [
                                ("picture_size", "Picture size", PICTURE_SIZES),
                                ("dialogue_boost", "Dialogue boost", DIALOGUE_LEVELS),
                            ] {
                                if id == "dialogue_boost" && self.state["dialogue_available"] != true {
                                    continue;
                                }
                                let mut value = self.state[id].clone();
                                library::panels::setting(ui, label, &mut value, &values.map(|v| (json!(v), v)));
                                if value != self.state[id] {
                                    self.control(host, id, value);
                                }
                            }
                        }
                        let (name, status) = self.shader();
                        let requested = self.requested_shader();
                        let shader = if self.state["casting"] == true {
                            "Receiver".into()
                        } else if requested == Some(Shader::RtxVsr) && !prefs.rtx_vsr_supported() {
                            "Off".into()
                        } else if matches!(status.as_str(), "Unavailable" | "Failed") {
                            status
                        } else if let Some(preset) =
                            requested.and_then(Shader::anime4k_label)
                        {
                            format!("{name} {preset}")
                        } else {
                            name.into()
                        };
                        ui.spacing_mut().item_spacing.y = 5.;
                        let quality = (!self.qualities().is_empty()).then(|| {
                            let label = if self.state["switching"] == true {
                                "Switching…"
                            } else {
                                quality_label(string(&self.state["quality"]))
                            };
                            ("Quality", label.to_owned(), Flyout::Quality)
                        });
                        let solo =
                            !self.unavailable(&["party", "sync", "casting", "live"], library);
                        if solo {
                            let mut current = self.state["sleep_timer"].clone();
                            let timers = array(&prefs.player["sleep_timers"])
                                .iter()
                                .map(|o| (o["value"].clone(), string(&o["label"])))
                                .collect::<Vec<_>>();
                            library::panels::setting(ui, "Sleep timer", &mut current, &timers);
                            if current != self.state["sleep_timer"] {
                                self.control(host, "sleep_timer", current);
                            }
                        }
                        let speed = solo.then(|| {
                            (
                                "Speed",
                                speed_label(self.state["speed"].as_f64().unwrap_or(1.)),
                                Flyout::Speed,
                            )
                        });
                        for (label, choice, next) in quality.into_iter().chain(speed).chain([
                            ("Shader", shader, Flyout::Shader),
                            ("Library defaults", String::new(), Flyout::Defaults),
                        ]) {
                            let (_, row) = ui.allocate_space(vec2(ui.available_width(), 36.));
                            let response =
                                ui.interact(row, ui.id().with(next as u8), Sense::click());
                            if returning_to == Some(next) {
                                response.request_focus();
                            }
                            let name = if choice.is_empty() {
                                label.to_owned()
                            } else {
                                format!("{label}, {choice}")
                            };
                            response.widget_info(|| {
                                WidgetInfo::labeled(WidgetType::Button, true, name.clone())
                            });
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
                        hold_time(ui, "Hold", &mut prefs.seconds);
                        if self.state["casting"] != true {
                            for (label, name) in [
                                ("Brightness", "brightness"),
                                ("Contrast", "contrast"),
                                ("Gamma", "gamma"),
                                ("Saturation", "saturation"),
                            ] {
                                self.adjust(ui, host, label, name);
                            }
                        }
                    }
                    Flyout::Defaults => library.defaults(ui, host, prefs),
                    Flyout::Speed => {
                        ui.heading("Speed");
                        let current = self.state["speed"].as_f64().unwrap_or(1.);
                        let mut speeds = vec![0.25, 0.5, 0.75, 1., 1.25, 1.5, 1.75, 2., 3., 4.];
                        if !speeds.iter().any(|v| (v - current).abs() < 0.005) {
                            speeds.push(current);
                            speeds.sort_by(f64::total_cmp);
                        }
                        ui.horizontal_wrapped(|ui| {
                            for v in speeds {
                                if ui
                                    .selectable_label((current - v).abs() < 0.005, speed_label(v))
                                    .clicked()
                                {
                                    self.control(host, "speed", v);
                                    self.back();
                                }
                            }
                        });
                    }
                    Flyout::Quality => {
                        ui.heading("Quality");
                        let current = string(&self.state["quality"]).to_owned();
                        let mut pick = None;
                        for value in std::iter::once("original")
                            .chain(self.qualities().iter().filter_map(Value::as_str))
                        {
                            if ui.radio(current == value, quality_label(value)).clicked()
                                && current != value
                            {
                                pick = Some(value.to_owned());
                            }
                        }
                        if let Some(value) = pick {
                            self.control(host, "quality", value);
                            self.back();
                        }
                    }
                    Flyout::Shader => {
                        let video = &self.state["video"];
                        if self.state["casting"] == true {
                            ui.label("The receiver handles video scaling.");
                            return;
                        }
                        let saved = self.requested_shader();
                        let requested = saved.map(|shader| prefs.effective_shader(shader));
                        let choice = requested.map(family);
                        let (_, status) = self.shader();
                        let status = if saved != requested { "Off" } else { &status };
                        let compact = h < 295.;
                        let row = if compact { 25. } else { 34. };
                        ui.spacing_mut().item_spacing = vec2(4., if compact { 2. } else { 5. });
                        ui.spacing_mut().button_padding = vec2(7., if compact { 3. } else { 7. });
                        ui.spacing_mut().interact_size.y = row;
                        ui.label(bold(format!("Video shader · {status}"), 15.));
                        ui.horizontal_wrapped(|ui| {
                            for (value, label) in SHADERS {
                                if value == Shader::RtxVsr && !prefs.rtx_vsr_supported() {
                                    continue;
                                }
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
                                        let response =
                                            ui.add_sized([45., row], button).on_hover_text(label);
                                        style::name(&response, label);
                                        style::selected(&response, requested == Some(mode));
                                        if response.clicked() {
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
                        if saved == requested && let Some(error) = video["shader_error"].as_str() {
                            ui.label(error);
                        }
                    }
                    Flyout::Commands => {
                        let rows = self.palette_rows(host, library);
                        let height = (ui.available_height() - 50.).max(120.);
                        if let Some(id) = library.commands(ui, host, height, Some(&rows)) {
                            self.choose(ui.ctx(), host, library, &id);
                        }
                    }
                    Flyout::Shortcuts => {
                        ui.label(bold("Keyboard shortcuts", 18.));
                        library.shortcut_list(ui, host, true);
                    }
                    Flyout::Together => library.together(ui, host),
                    Flyout::Chapters => {
                        ui.label(bold("Chapters", 18.));
                        let seek = self.can_seek(library);
                        let chapter =
                            seek && !self.unavailable(&["party", "sync", "casting"], library);
                        for (name, label) in [
                            ("chapter_previous", "Previous chapter"),
                            ("chapter_next", "Next chapter"),
                        ] {
                            if ui.add_enabled(chapter, Button::new(label)).clicked() {
                                self.control(host, name, 0);
                            }
                        }
                        let chapters = self.ready["chapters"].clone();
                        for (index, row) in array(&chapters).iter().enumerate() {
                            let start = number(&row["start"]);
                            let name = row["name"]
                                .as_str()
                                .filter(|name| !name.trim().is_empty())
                                .map(str::to_owned)
                                .unwrap_or_else(|| format!("Chapter {}", index + 1));
                            let image = row["image"].as_str().and_then(|id| {
                                library.still(ui, host, &json!({"id":id}), vec2(96., 54.))
                            });
                            let clicked = ui
                                .horizontal(|ui| {
                                    if let Some(image) = image {
                                        ui.image((image.id(), vec2(96., 54.)));
                                    }
                                    ui.add_enabled(
                                        seek,
                                        Button::new(format!("{}   {name}", clock(start))),
                                    )
                                    .clicked()
                                })
                                .inner;
                            if clicked {
                                self.control(host, "seek", start);
                            }
                        }
                        for (name, label) in [("intro", "Introduction"), ("credits", "Credits")] {
                            if let [t, _] = array(&self.ready[name])
                                && ui
                                    .add_enabled(
                                        seek,
                                        Button::new(format!("{}   {label}", clock(number(t)))),
                                    )
                                    .clicked()
                            {
                                self.control(host, "seek", t.clone());
                            }
                        }
                    }
                    Flyout::Cast => {
                        ui.label(bold("Cast", 18.));
                        if self.cast["refused"] == true {
                            ui.label("Shelfskip can’t reach your network. Check Windows Firewall.");
                        } else if self.looking {
                            ui.spinner();
                        } else if array(&self.cast["receivers"]).is_empty() {
                            ui.label("No devices found");
                        }
                        let devices = self.cast["receivers"].clone();
                        for row in array(&devices) {
                            if ui.button(string(&row["name"])).clicked() {
                                self.control(host, "cast", row["id"].clone());
                            }
                        }
                        if self.state["casting"] == true && ui.button("Play here").clicked() {
                            self.control(host, "play_here", 0);
                        }
                        if !self.looking
                            && self.cast["refused"] != true
                            && ui.button("Search again").clicked()
                        {
                            self.look(host);
                        }
                    }
                    Flyout::Closed => {}
                }
                // Tab/arrow navigation can land on a row beyond the current scroll clip.
                if let Some(response) = ui
                    .memory(|m| m.focused())
                    .and_then(|id| ui.ctx().read_response(id))
                    && response.gained_focus()
                    && !ui.clip_rect().contains_rect(response.rect)
                {
                    response.scroll_to_me(None);
                }
            });
        edges::scroll(inner, &scroll, 1);
        if !matches!(shown, Flyout::Commands | Flyout::Shortcuts) {
            let measured = scroll.content_size.y + if together { 60. } else { 77. };
            if (measured - height).abs() > 1. {
                ui.data_mut(|data| data.insert_temp(height_id, measured));
                ui.ctx().request_repaint();
            }
        }
        scroll_names(ui.ctx(), scroll.id, shown.label());
        if shown != self.popup {
            return rect;
        }
        let y = rect.bottom() - 47.;
        if matches!(
            self.popup,
            Flyout::Speed | Flyout::Shader | Flyout::Quality | Flyout::Defaults
        ) && inner
            .put(
                bounds(rect.left() + 10., y, 81., 34.),
                Button::new("‹  Back").frame(false),
            )
            .clicked()
        {
            self.back();
            return rect;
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
            return rect;
        }
        if self.popup == Flyout::Settings
            && self.can_pip()
            && action_icon(
                ui,
                bounds(rect.left() + 14., y, 36., 34.),
                "picture-in-picture",
                "Picture in picture",
                WHITE,
            )
        {
            self.pip_requested = true;
        }
        if inner
            .put(bounds(rect.right() - 99., y, 85., 34.), primary("Done"))
            .clicked()
        {
            self.popup = Flyout::Closed;
        }
        rect
    }

    pub fn can_pip(&self) -> bool {
        self.state["casting"] != true && !self.ready.is_null() && !self.state.is_null()
    }

    pub fn running(&self) -> bool {
        // A finished episode floats too, so the next can't start unseen.
        self.state["paused"] == false || self.state["ended"] == true
    }

    pub fn title(&self) -> &str {
        string(&self.ready["item"]["title"])
    }

    pub fn aspect(&self) -> f64 {
        self.state["video"]["aspect"]
            .as_f64()
            .filter(|a| (0.4..=2.4).contains(a))
            .unwrap_or(16. / 9.)
    }

    pub fn prepare_pip(&mut self, host: &mut Host) {
        self.set_subtitle_inset(host, 0);
        self.popup = Flyout::Closed;
        self.flyout_focus = Flyout::Closed;
        self.flyout_opener = None;
        self.last_click = None;
        self.scrub = None;
        self.feedback = None;
        self.hold = Hold::default();
        self.held = None;
        self.tap = None;
        if std::mem::take(&mut self.overlay) {
            self.control(host, "overlay", "");
        }
        self.offer_next(host, false);
    }

    pub fn offer_next(&self, host: &mut Host, offer: bool) {
        self.control(host, "offer_next", offer);
    }

    /// Bytes a second of the open title, once enough of it has arrived.
    pub fn buffer_rate(&self) -> u64 {
        let video = &self.state["video"];
        number(&video["buffer_limit"])
            .checked_div(number(&video["buffer_holds"]))
            .unwrap_or(0)
    }

    // Seconds the pointer may rest before the controls hide. Zero never hides them.
    fn hide_after(prefs: &Preferences) -> f64 {
        match prefs.player["hide_after"].as_u64() {
            Some(0) => f64::INFINITY,
            seconds => seconds.unwrap_or(3) as f64,
        }
    }

    // The picture fills the window. Controls cover its lower edge under the pointer.
    pub fn show_pip(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        blocked: bool,
        library: &library::Library,
        prefs: &Preferences,
    ) -> (Option<Rect>, Option<native::Clip>) {
        let ctx = ui.ctx().clone();
        ui.set_style(ctx.style_of(Theme::Dark));
        let r = ui.max_rect();
        let w = r.width();
        let guest = library.guest();
        if self.ready.is_null() || self.state.is_null() {
            ui.put(
                Rect::from_center_size(r.center(), Vec2::splat(38.)),
                Spinner::new().color(SKY),
            );
            return (None, None);
        }
        self.present(&ctx, host);
        self.announce_hold(&ctx, None, None, prefs.seconds);
        let paused = self.state["paused"] == true;
        let muted = self.state["muted"] == true;
        let focused = !blocked && ctx.input(|i| i.focused);
        let has_focus = ctx.wants_keyboard_input();
        if focused && has_focus {
            first_activation_only(&ctx);
        }
        let navigating = ctx.input(|i| i.key_pressed(Key::Tab));
        if (focused && ctx.input(|i| i.modifiers.is_none() && i.key_pressed(Key::Escape)))
            || ui
                .interact(r, ui.id().with("pip-picture"), Sense::CLICK)
                .double_clicked()
        {
            self.pip_requested = true;
        }
        let typed = ctx.input(|i| keys::presses(&i.events));
        if focused && !navigating {
            for press in typed {
                if widget_key(press.key, has_focus) {
                    continue;
                }
                let action = host.shortcuts().find(true, &press.chord);
                match action
                    .filter(|a| !press.repeat || a.kind == Kind::Repeat)
                    .map(|a| a.id)
                {
                    Some("pause") if guest => library.ask_to_pause(host),
                    Some("pause") => self.control(host, "pause", !paused),
                    Some("mute") => self.control(host, "mute", !muted),
                    Some("volume_down") => self.set_volume(host, self.volume() - 2.),
                    Some("volume_up") => self.set_volume(host, self.volume() + 2.),
                    _ => {}
                }
            }
        }
        let reconnecting = self.state["reconnecting"] == true;
        let buffering =
            (self.state["buffering"] == true || self.state["switching"] == true) && !reconnecting;
        let now = elapsed(&ctx);
        if ctx.input(|i| !i.events.is_empty()) {
            self.last_move = now;
        }
        let pointed = ctx.input(|i| i.pointer.any_down())
            || self.scrub.is_some()
            || focused && (has_focus || navigating)
            || ctx.input(|i| i.pointer.hover_pos().is_some())
                && (paused || now - self.last_move < Self::hide_after(prefs));
        let pixels = |rect| native::pixels(rect, r, ctx.pixels_per_point());
        let mut holes = Vec::new();
        if reconnecting {
            let pill = Rect::from_center_size(r.center(), vec2(185., 48.));
            ui.painter().rect_filled(pill, 8, FILM);
            painted_label(ui, "pip-reconnecting", pill, "Reconnecting…");
            ui.painter().text(
                pill.center(),
                Align2::CENTER_CENTER,
                "Reconnecting…",
                heading(18.),
                WHITE,
            );
            holes.push(pixels(pill));
        }
        if buffering {
            let rect = Rect::from_center_size(r.center(), Vec2::splat(38.));
            ui.put(rect, Spinner::new().color(SKY));
            holes.push(pixels(rect));
        }
        if !pointed && !reconnecting {
            if holes.is_empty() {
                return (Some(r), None);
            }
            let clip = native::Clip {
                visible: pixels(r),
                holes,
            };
            return (Some(r), Some(clip));
        }
        let strip = Rect::from_min_max(pos2(r.left(), r.bottom() - 70.), r.max);
        ui.painter().rect_filled(strip, 0, FILM);
        let range = seek_bounds(&self.state);
        let live = self.ready["item"]["kind"] == "Channel";
        let footer = strip.top();
        if let Some((first, end)) = range {
            let len = end - first;
            let lane = bounds(12., footer, w - if live { 50. } else { 24. }, 24.);
            let y = lane.center().y;
            let now = self.seek_lane(ui, host, lane, (first, end), guest);
            let x = lane.left() + lane.width() * (now as f64 / len as f64) as f32;
            ui.painter().hline(
                lane.x_range(),
                y,
                Stroke::new(3_f32, Color32::from_white_alpha(80)),
            );
            ui.painter()
                .hline(lane.left()..=x, y, Stroke::new(3_f32, WHITE));
            ui.painter().circle_filled(pos2(x, y), 5., SKY);
            if live
                && !guest
                && player_icon(
                    ui,
                    bounds(w - 36., footer, 30., 24.),
                    "go-live",
                    "skip-next",
                    "Go live",
                )
                .clicked()
            {
                self.seek_target = None;
                self.control(host, "go_live", 0);
            }
        }
        let y = footer + 27.;
        for (i, direction, name, sign) in [(0., "back", "Back", -1), (2., "forward", "Forward", 1)]
        {
            let seconds = prefs.player[format!("skip_{direction}")]
                .as_i64()
                .unwrap_or(10);
            if !guest
                && range.is_some()
                && action_icon(
                    ui,
                    bounds(8. + 37. * i, y, 36., 36.),
                    &format!("{direction}-{seconds}"),
                    &format!("{name} {seconds} seconds"),
                    WHITE,
                )
            {
                self.seek(host, sign * 1000 * seconds, guest);
            }
        }
        if player_icon(
            ui,
            bounds(45., y, 36., 36.),
            "play-pause",
            if paused { "play" } else { "pause" },
            play_label(guest, paused),
        )
        .clicked()
        {
            if guest {
                library.ask_to_pause(host);
            } else {
                self.control(host, "pause", !paused);
            }
        }
        if player_icon(
            ui,
            bounds(132., y, 36., 36.),
            "mute",
            if muted { "mute" } else { "volume" },
            if muted { "Unmute" } else { "Mute" },
        )
        .clicked()
        {
            self.control(host, "mute", !muted);
        }
        self.volume_bar(ui, host, 180., y + 18., (w - 284.).clamp(0., 117.));
        if action_icon(
            ui,
            bounds(w - 44., y, 36., 36.),
            "wide",
            "Return to player",
            WHITE,
        ) {
            self.pip_requested = true;
        }
        holes.push(pixels(
            strip.expand2(vec2(9., 0.)).with_max_y(r.bottom() + 9.),
        ));
        let clip = native::Clip {
            visible: pixels(r),
            holes,
        };
        (Some(r), Some(clip))
    }

    fn set_subtitle_inset(&mut self, host: &mut Host, inset: u8) {
        if self.subtitle_inset != inset {
            self.control(host, "subtitle_inset", inset);
            self.subtitle_inset = inset;
        }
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
        if self.popup != Flyout::Shortcuts {
            library.close_shortcuts();
        }
        library.capture_keys(ui.ctx(), host);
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
        let focus_keeps_visible = focused && ctx.wants_keyboard_input();
        if !blocked && !was_open && focus_keeps_visible {
            first_activation_only(&ctx);
        }
        let accepts_input = !blocked && focused && !Popup::is_any_open(&ctx);
        let was_visible = now - self.last_move < Self::hide_after(prefs)
            || focus_keeps_visible
            || self.state["paused"] == true
            || self.popup != Flyout::Closed
            || self.overlay
            || self.state["reconnecting"] == true
            || self.scrub.is_some();
        self.present(&ctx, host);
        if accepts_input {
            self.keys(&ctx, host, library, ready);
        }
        if ctx.input(|i| !i.events.is_empty()) || !ready {
            self.last_move = now;
        }
        // The controls hide in the window too, once the pointer rests while playing.
        let chrome = now - self.last_move < Self::hide_after(prefs)
            || focus_keeps_visible
            || self.state["paused"] == true
            || self.popup != Flyout::Closed
            || self.overlay
            || self.state["reconnecting"] == true
            || self.scrub.is_some();
        let bar = chrome && (self.fullscreen || !self.hide_bar);
        let video = if chrome {
            bounds(0., 50., w, r.height() - if bar { 149. } else { 50. })
        } else {
            r
        };
        let asking = (self.popup != Flyout::Together && !library.guest())
            .then(|| library.party_asking())
            .flatten()
            .map(|(guest, sequence)| (guest.to_owned(), sequence.clone()));
        if accepts_input && ready && !was_open && self.popup == Flyout::Closed {
            let lane = if bar && was_visible {
                self.timeline(r, library.guest())
            } else {
                Rect::NOTHING
            };
            self.wheel_input(
                &ctx,
                host,
                if was_visible { video } else { r },
                lane,
                library.guest(),
            );
        } else {
            self.wheel = 0.;
        }
        if chrome {
            if !self.fullscreen {
                caption(ui, bounds(60., 0., w - 360., 48.), true);
            } else {
                native::caption(ctx.pixels_per_point(), Rect::NOTHING, Rect::NOTHING, false);
            }
            if player_icon(ui, bounds(14., 5., 40., 40.), "player-back", "back", "Back").clicked() {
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
            style::read_line(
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
                style::read_line(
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
                for (dx, glyph, menu) in [
                    (40., "cast", Flyout::Cast),
                    (84., "party", Flyout::Together),
                    (128., "", Flyout::Commands),
                ] {
                    if menu == Flyout::Cast && !self.can_cast() {
                        continue;
                    }
                    let rect = bounds(edge - dx, 5., 40., 40.);
                    if menu != Flyout::Commands {
                        self.flyout_icon(ui, rect, glyph, menu);
                        continue;
                    }
                    // The same >_ as the browsing header.
                    let name = menu.label();
                    let key = host.shortcuts().label("commands").unwrap_or_default();
                    let response = hit(ui, rect, "commands", &format!("{name} ({key})"));
                    ctx.accesskit_node_builder(response.id, |node| {
                        node.set_description(if self.popup == menu {
                            "Expanded"
                        } else {
                            "Collapsed"
                        })
                    });
                    if response.hovered() {
                        ui.painter()
                            .rect_filled(rect, 5, Color32::from_white_alpha(28));
                    }
                    ui.painter().text(
                        rect.center(),
                        Align2::CENTER_CENTER,
                        ">_",
                        FontId::monospace(15.),
                        WHITE,
                    );
                    if response
                        .clone()
                        .on_hover_text(format!("{name}  {key}"))
                        .clicked()
                    {
                        self.flyout_opener = Some(response.id);
                        self.open_commands(library);
                    }
                }
                if bar {
                    self.bar(ui, host, library, prefs);
                }
            }
        } else {
            native::caption(
                ctx.pixels_per_point(),
                Rect::NOTHING,
                Rect::NOTHING,
                !self.fullscreen,
            );
            if !self.offering() && asking.is_none() {
                ctx.set_cursor_icon(CursorIcon::None);
            }
        }
        let spinner = (!ready
            || ((self.state["buffering"] == true || self.state["switching"] == true)
                && self.state["reconnecting"] != true))
            .then(|| Rect::from_center_size(video.center(), Vec2::splat(44.)));
        if let Some(rect) = spinner {
            ui.put(rect, Spinner::new().color(SKY));
        }
        let resp = ui.interact(video, ui.id().with("picture"), Sense::CLICK | Sense::DRAG);
        if !blocked && !was_open && self.popup == Flyout::Closed && ready {
            if resp.drag_started() && !self.fullscreen {
                ctx.send_viewport_cmd(ViewportCommand::StartDrag);
                self.last_click = None;
            }
            if resp.double_clicked() {
                self.last_click = None;
                self.screen(&ctx);
            } else if resp.clicked()
                // Where a bar has just appeared, the click only brought the controls back.
                && resp.interact_pointer_pos().is_none_or(|p| video.contains(p))
            {
                self.last_click =
                    Some(now + ctx.options(|o| o.input_options.max_double_click_delay));
            }
            if self.last_click.is_some_and(|time| time <= now) {
                self.last_click = None;
                if library.guest() {
                    library.ask_to_pause(host);
                } else {
                    self.control(host, "pause", self.state["paused"] != true);
                }
            }
        }
        let card = self.up_next_card(ui, host, library, blocked);
        let panel = if self.popup != Flyout::Closed {
            let rect = self.flyout(ui, host, video, prefs, library);
            if resp.clicked() && !ui.rect_contains_pointer(rect) {
                self.popup = Flyout::Closed;
            }
            Some(rect)
        } else {
            None
        };
        let request = asking.as_ref().map(|(guest, sequence)| {
            self.pause_request(ui, host, (guest, sequence), card, panel, blocked)
        });
        if self.popup == Flyout::Closed && self.flyout_focus != Flyout::Closed {
            self.flyout_focus = Flyout::Closed;
            let back = ui.make_persistent_id("player-back");
            let opener = self.flyout_opener.take().unwrap_or(back);
            if !blocked {
                ctx.memory_mut(|m| m.request_focus(opener));
            }
        }
        let eligible = ready
            && !blocked
            && !was_open
            && panel.is_none()
            && !Popup::is_any_open(&ctx)
            && !library.guest();
        // Keep the child window fixed while the controls appear and disappear.
        let inset =
            if ready && bar && self.state["subtitles"].is_number() && self.state["casting"] != true
            {
                (100. * (r.bottom() - video.bottom()) / r.height().max(1.)).ceil() as u8
            } else {
                0
            };
        self.set_subtitle_inset(host, inset);
        let output = r;
        self.protected(&ctx, host, surface, output, eligible, prefs.seconds);
        let mut holes: Vec<Rect> = panel.into_iter().chain(card).chain(request).collect();
        if ready && let Some(rect) = spinner {
            holes.push(rect);
        }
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
        let message = if self.state["reconnecting"] == true {
            Some("Reconnecting…")
        } else {
            self.feedback
                .as_ref()
                .filter(|(at, _)| at.elapsed() < Duration::from_millis(950))
                .map(|(_, message)| message.as_str())
        };
        if let Some(message) = message
            && !self.overlay
            && panel.is_none()
        {
            let text = ui
                .painter()
                .layout_no_wrap(message.to_owned(), heading(18.), WHITE);
            let width = (text.size().x + 32.).max(185.);
            let rect = Rect::from_center_size(video.center(), vec2(width, 48.));
            ui.painter().rect_filled(rect, 8, FILM);
            painted_label(ui, "playback-feedback", rect, message);
            // Wait for a burst of seek or volume steps to settle. Errors and
            // reconnecting have no repeating steps and should speak immediately.
            if self.state["reconnecting"] == true
                || self.feedback.as_ref().is_some_and(|(at, _)| {
                    *at > Instant::now() || at.elapsed() >= Duration::from_millis(250)
                })
            {
                ctx.accesskit_node_builder(ui.make_persistent_id("playback-feedback"), |node| {
                    node.set_live(accesskit::Live::Polite)
                });
            }
            ui.painter()
                .galley(rect.center() - text.size() / 2., text, WHITE);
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
