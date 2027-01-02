#![windows_subsystem = "windows"]

mod account;
mod art;
mod edges;
mod keys;
mod library;
mod media;
mod native;
mod opening;
mod player;
mod style;
#[path = "../src/surface.rs"]
mod surface;

use anyhow::{Context as _, Result};
use directories::ProjectDirs;
use eframe::egui::*;
use raw_window_handle::HasWindowHandle;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use shelfskip_desktop::{hold, host::Host, mpv_version};
use std::{collections::BTreeMap, path::PathBuf, time::Duration};
use style::*;
use windows::Networking::Connectivity::{NetworkCostType, NetworkInformation, NetworkStatusChangedEventHandler};

fn string(v: &Value) -> &str {
    v.as_str().unwrap_or_default()
}
fn array(v: &Value) -> &[Value] {
    v.as_array().map(Vec::as_slice).unwrap_or_default()
}
fn number(v: &Value) -> u64 {
    v.as_u64().unwrap_or_default()
}

#[derive(Serialize, Deserialize, Clone, PartialEq)]
#[serde(default)]
struct Preferences {
    list: bool,
    collapsed: bool,
    seconds: u8,
    output: String,
    passthrough: bool,
    reduced: bool,
    theme: String,
    large: bool,
    show_watchlist: bool,
    // The host saves the settings every desktop app shares. This is its last
    // reply, and the open title's bytes a second for the Buffer example.
    #[serde(skip)]
    player: Value,
    #[serde(skip)]
    rate: u64,
}
impl Default for Preferences {
    fn default() -> Self {
        Self {
            list: false,
            collapsed: false,
            seconds: 3,
            output: "Auto".into(),
            passthrough: false,
            reduced: false,
            theme: "System".into(),
            large: false,
            show_watchlist: false,
            player: Value::Null,
            rate: 0,
        }
    }
}
impl Preferences {
    fn rtx_vsr_supported(&self) -> bool {
        // The host reports the capability of the actual Windows video stack.
        // Missing or unverified capability must not advertise RTX.
        self.player["rtx_vsr_supported"] == true
    }

    fn effective_shader(&self, shader: shelfskip_core::profiles::Shader) -> shelfskip_core::profiles::Shader {
        use shelfskip_core::profiles::Shader;
        if shader == Shader::RtxVsr && !self.rtx_vsr_supported() { Shader::Off } else { shader }
    }

    fn apply(&self, ctx: &Context) {
        ctx.set_theme(match self.theme.as_str() {
            "Light" => ThemePreference::Light,
            "Dark" => ThemePreference::Dark,
            _ => ThemePreference::System,
        });
        ctx.set_zoom_factor(if self.large { 1.15 } else { 1. });
    }
}

struct App {
    host: Host,
    network_cookie: Option<i64>,
    network_changed: std::sync::mpsc::Receiver<()>,
    surface: surface::Surface,
    cutout: Option<native::Clip>,
    account: account::Account,
    library: Option<library::Library>,
    opening: Option<opening::Opening>,
    playing: Option<player::Player>,
    media: Option<media::Media>,
    pressed: BTreeMap<Key, Key>,
    data: PathBuf,
    placement: Option<native::Placement>,
    pip: Option<Pip>,
    // The last `receivers` event. It belongs to the network, so it outlives players.
    cast: Value,
    // Whether the host is looking for Cast devices by itself.
    watching: bool,
    // When the main window was last seen minimised.
    iconic: Option<std::time::Instant>,
    // Where the last picture-in-picture window was, in screen pixels.
    pip_rect: Option<[i32; 4]>,
    prefs: Preferences,
    error: Option<String>,
    // The focused widget when a notice first covers the main window.
    notice_opener: Option<Option<Id>>,
}

// The player in its own always-on-top window, while the main window is free.
struct Pip {
    was_fullscreen: bool,
    aspect: f64,
    window: Option<isize>,
}

impl App {
    fn new(cc: &eframe::CreationContext<'_>) -> Result<Self> {
        let dirs = ProjectDirs::from("com", "Sammykins", "Shelfskip")
            .context("Missing local app directory")?;
        let data = dirs.data_local_dir().to_owned();
        let window = cc.window_handle()?.as_raw();
        native::install(window)?;
        let placement = std::fs::read(data.join("window.json"))
            .ok()
            .and_then(|bytes| serde_json::from_slice::<native::Placement>(&bytes).ok());
        if let Some(saved) = &placement {
            saved.restore(window);
        }
        let surface = surface::Surface::new(window)?;
        let mut host = Host::new(data.clone(), dirs.cache_dir().into(), surface.id)?;
        let mut prefs: Preferences = std::fs::read(data.join("desktop.json"))
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        if !(1..=5).contains(&prefs.seconds) {
            prefs.seconds = 3;
        }
        if !matches!(prefs.output.as_str(), "Auto" | "Hdr" | "Sdr") {
            prefs.output = "Auto".into();
        }
        prefs.reduced |= native::reduced_motion();
        host.send(json!({"action":"player_settings"}));
        let ctx = &cc.egui_ctx;
        style::setup(ctx)?;
        prefs.apply(ctx);
        if let Some(gl) = cc.gl.as_deref() {
            edges::install(gl);
        }
        let (send, network_changed) = std::sync::mpsc::channel();
        let repaint = ctx.clone();
        let _ = send.send(());
        let network_cookie = NetworkInformation::NetworkStatusChanged(&NetworkStatusChangedEventHandler::new(move |_| {
            let _ = send.send(());
            repaint.request_repaint();
            Ok(())
        })).ok();
        Ok(Self {
            host,
            network_cookie,
            network_changed,
            surface,
            cutout: None,
            account: Default::default(),
            library: None,
            opening: Some(opening::Opening::new()),
            playing: None,
            media: media::Media::new(window, dirs.cache_dir().into(), ctx.clone()).ok(),
            pressed: BTreeMap::new(),
            data,
            placement,
            pip: None,
            cast: Value::Null,
            watching: false,
            iconic: None,
            pip_rect: None,
            prefs,
            error: None,
            notice_opener: None,
        })
    }
    fn output(&mut self) {
        self.host.send(json!({"action":"output","output":self.prefs.output,"passthrough":self.prefs.passthrough}));
    }
    fn close_player(&mut self, ctx: &Context) {
        if let Some(media) = &mut self.media {
            media.clear();
        }
        if self.playing.take().is_some_and(|p| p.fullscreen) {
            ctx.send_viewport_cmd(ViewportCommand::Fullscreen(false));
        }
    }
    fn place_video(&mut self, ctx: &Context, video: Option<Rect>, clip: Option<native::Clip>) {
        if clip != self.cutout {
            match native::cutout(self.surface.id.unwrap(), clip.as_ref()) {
                Ok(()) => self.cutout = clip,
                Err(e) => self.error = Some(e.to_string()),
            }
        }
        if let Err(e) = self.surface.position(video, ctx.pixels_per_point()) {
            self.error = Some(e.to_string());
        }
    }
    // The video leaves the floating window before that window is destroyed.
    fn end_pip(&mut self, root: raw_window_handle::RawWindowHandle) -> Option<Pip> {
        let pip = self.pip.take()?;
        let _ = self.surface.position(None, 1.);
        if let Some(window) = pip.window {
            self.pip_rect = native::window_rect(window);
            native::reparent(self.surface.id.unwrap(), native::handle(root));
        }
        Some(pip)
    }
    fn show_pip(&mut self, ctx: &Context, root: raw_window_handle::RawWindowHandle) {
        let Some(p) = &self.playing else {
            return;
        };
        let aspect = self.pip.as_ref().map_or(16. / 9., |pip| pip.aspect);
        let builder = ViewportBuilder::default()
            .with_title(p.title())
            .with_inner_size([480., (480. / aspect) as f32])
            .with_min_inner_size([320., 180.])
            .with_maximize_button(false)
            .with_minimize_button(false)
            .with_window_level(WindowLevel::AlwaysOnTop);
        let mut leave = false;
        let mut stop = false;
        ctx.show_viewport_immediate(
            ViewportId::from_hash_of("picture-in-picture"),
            builder,
            |ctx, _| {
                let Some(pip) = &mut self.pip else {
                    return;
                };
                if pip.window.is_none()
                    && let Some(window) = native::pip_window(root)
                {
                    native::place_pip(window, root, self.pip_rect, pip.aspect);
                    native::reparent(self.surface.id.unwrap(), window);
                    self.cutout = None;
                    let _ = native::cutout(self.surface.id.unwrap(), None);
                    pip.window = Some(window);
                }
                let placed = pip.window.is_some();
                let mut video = None;
                let mut clip = None;
                CentralPanel::default()
                    .frame(Frame::NONE.fill(FILM))
                    .show(ctx, |ui| {
                        if let (Some(p), Some(lib)) = (&mut self.playing, &self.library) {
                            (video, clip) = p.show_pip(
                                ui,
                                &mut self.host,
                                self.error.is_some(),
                                lib,
                                &self.prefs,
                            );
                            leave = std::mem::take(&mut p.pip_requested);
                        }
                    });
                announcements(ctx);
                stop = ctx.input(|i| i.viewport().close_requested());
                if placed {
                    self.place_video(ctx, video, clip);
                }
                ctx.request_repaint_after(Duration::from_millis(16));
            },
        );
        if stop {
            self.host.send(json!({"action":"stop"}));
            self.end_pip(root);
        } else if leave && let Some(pip) = self.end_pip(root) {
            if let Some(p) = &self.playing {
                p.offer_next(&mut self.host, true);
            }
            ctx.send_viewport_cmd(ViewportCommand::Minimized(false));
            ctx.send_viewport_cmd(ViewportCommand::Focus);
            if pip.was_fullscreen
                && let Some(p) = &mut self.playing
            {
                p.fullscreen = true;
                ctx.send_viewport_cmd(ViewportCommand::Fullscreen(true));
            }
        }
    }
    fn event(&mut self, ctx: &Context, e: Value) {
        if e["revocation"] == true {
            // The host may queue a healthy paired Home after this refusal in
            // the same poll. Drop the opening before accepting that Home.
            self.opening = None;
        }
        if e["event"] == "art"
            && let Some(media) = &self.media
        {
            media.receive_art(&e);
        }
        match string(&e["event"]) {
            "connected" | "signed_out" => {
                let setup = self.library.is_none() && self.account.open && e["paired"] == false;
                let initial = self.library.is_none();
                let fresh = self.account.open || self.account.busy;
                let opening = self.opening.take();
                self.close_player(ctx);
                self.error = None;
                self.notice_opener = None;
                self.library = None;
                self.account = account::Account::choose();
                ctx.memory_mut(|m| {
                    let assets = ["cue", "launcher", "wall"]
                        .map(|id| (Id::new(id), m.data.get_temp::<TextureHandle>(Id::new(id))));
                    m.data.clear();
                    m.reset_areas();
                    for (id, tex) in assets {
                        if let Some(tex) = tex {
                            m.data.insert_temp(id, tex);
                        }
                    }
                });
                if e["event"] == "connected" {
                    self.output();
                    self.error = e["warning"].as_str().map(str::to_owned);
                    if initial && self.error.is_none() && e["denied"] != true {
                        let mut opening = opening.unwrap_or_else(opening::Opening::new);
                        opening.connected(&e, fresh);
                        self.opening = Some(opening);
                    }
                    self.library =
                        Some(library::Library::new(&mut self.host, e, &self.data, setup));
                }
            }
            "code" | "servers" | "users" => self.account.receive(e),
            "player_settings" => self.prefs.player = e,
            "sources" => {
                self.account = account::Account::choose();
                if let Some(lib) = &mut self.library {
                    lib.receive(ctx, &mut self.host, e);
                }
            }
            "opening" => {
                if self.library.as_mut().is_some_and(|lib| !lib.cast_opening()) {
                    return;
                }
                if let Some(media) = &mut self.media {
                    media.clear();
                }
                let fullscreen = self.playing.as_ref().is_some_and(|p| p.fullscreen);
                self.playing = Some(player::Player::opening(&e, fullscreen));
            }
            "receivers" => {
                if let Some(p) = &mut self.playing {
                    p.devices(&e);
                } else if e["asked"] == true {
                    if array(&e["receivers"]).is_empty() {
                        self.error = Some(if e["refused"] == true {
                            "Shelfskip can’t reach your network. Check Windows Firewall.".into()
                        } else {
                            "No Cast devices found".into()
                        });
                    } else {
                        announce(ctx, "Cast devices found");
                    }
                }
                self.cast = e;
            }
            "status" | "ready" | "tracks" | "next" | "subtitle_search" => {
                // A quality change opens the player again behind the small window.
                let again = e["event"] == "ready" && self.pip.is_some();
                if let Some(p) = &mut self.playing {
                    p.receive(e, &self.surface);
                    if again {
                        p.offer_next(&mut self.host, false);
                    }
                }
            }
            "closed" => {
                self.close_player(ctx);
                if let Some(lib) = &mut self.library {
                    lib.cast_closed();
                    lib.refresh(&mut self.host);
                }
            }
            "shortcuts" | "shortcut_clash" => {
                if let Some(lib) = &mut self.library {
                    lib.shortcuts_event(&e);
                }
                if e["event"] == "shortcuts"
                    && let Some(p) = &mut self.playing
                {
                    p.rebound();
                }
            }
            "error" if matches!(string(&e["action"]), "set_shortcut" | "reset_shortcut") => {
                if let Some(lib) = &mut self.library {
                    lib.shortcuts_event(&e);
                }
            }
            "error" if e["brief"] == true && self.playing.is_some() => {
                if let Some(p) = &mut self.playing {
                    p.notice(string(&e["message"]));
                }
            }
            "error" => {
                if self
                    .library
                    .as_mut()
                    .is_some_and(|l| l.failed(ctx, &mut self.host, &e))
                {
                    return;
                }
                self.account.busy = false;
                self.error = Some(string(&e["message"]).to_owned());
            }
            _ => {
                if let Some(lib) = &mut self.library {
                    lib.receive(ctx, &mut self.host, e);
                }
            }
        }
    }
}

impl eframe::App for App {
    fn raw_input_hook(&mut self, _: &Context, input: &mut RawInput) {
        if let Some(library) = &mut self.library {
            library.sidebar_keys(input);
        }
        for event in &mut input.events {
            match event {
                Event::WindowFocused(false) => self.pressed.clear(),
                Event::Key {
                    key,
                    physical_key: Some(physical),
                    pressed,
                    ..
                } => *key = hold::paired_key(&mut self.pressed, *physical, *key, *pressed),
                _ => {}
            }
        }
    }
    fn on_exit(&mut self, gl: Option<&eframe::glow::Context>) {
        if let Some(gl) = gl {
            edges::destroy(gl);
        }
        if let Some(cookie) = self.network_cookie.take() {
            let _ = NetworkInformation::RemoveNetworkStatusChanged(cookie);
        }
        if let Some(media) = &mut self.media {
            media.clear();
        }
        if let Some(saved) = &self.placement {
            let _ = shelfskip_core::atomic_write(
                &self.data.join("window.json"),
                &serde_json::to_vec(saved).unwrap(),
            );
        }
    }
    fn update(&mut self, ctx: &Context, frame: &mut eframe::Frame) {
        if self.network_changed.try_iter().last().is_some() {
            let unmetered = self.network_cookie.is_some() && NetworkInformation::GetInternetConnectionProfile()
                .and_then(|profile| profile.GetConnectionCost())
                .and_then(|cost| Ok(cost.NetworkCostType()? == NetworkCostType::Unrestricted && !cost.Roaming()? && !cost.OverDataLimit()? && !cost.ApproachingDataLimit()?))
                .unwrap_or(false);
            self.host.send(json!({"action":"artwork_network","unmetered":unmetered}));
        }
        let window = frame.window_handle().ok().map(|w| w.as_raw());
        let fullscreen = ctx.input(|i| i.viewport().fullscreen == Some(true));
        if !self.playing.as_ref().is_some_and(|p| p.fullscreen)
            && !fullscreen
            && let Some(saved) = window.and_then(native::Placement::read)
        {
            self.placement = Some(saved);
        }
        while let Some(e) = self.host.poll() {
            // Playing something else closes the small window and uses the main player.
            if e["event"] == "opening"
                && let Some(window) = window
            {
                self.end_pip(window);
            }
            self.event(ctx, e);
        }
        if self.opening.is_some()
            && (self.account.open
                || self.playing.is_some()
                || self.library.as_ref().map_or(self.error.is_some(), |lib| lib.opening_blocked(self.error.is_some())))
        {
            self.opening = None;
        }
        if let Some(media) = &mut self.media {
            if let (Some(player), Some(library)) = (&mut self.playing, &self.library) {
                for (ticket, command) in media.commands() {
                    player.media_command(&mut self.host, library, ticket, command);
                }
                media.update(player, library.guest(), &mut self.host);
            } else {
                media.clear();
            }
        }
        let minimized = native::minimized(self.playing.is_some());
        if let Some(window) = window {
            let allowed = self.playing.as_ref().is_some_and(player::Player::can_pip);
            if self.pip.is_some() && (!allowed || ctx.input(|i| i.viewport().close_requested())) {
                self.end_pip(window);
            }
            if let Some(p) = &mut self.playing {
                // Minimising leaves a paused video where it is, as on Android.
                let asked = std::mem::take(&mut p.pip_requested);
                if self.pip.is_none() && allowed && (asked || minimized && p.running()) {
                    p.prepare_pip(&mut self.host);
                    self.pip = Some(Pip {
                        was_fullscreen: p.fullscreen,
                        aspect: p.aspect(),
                        window: None,
                    });
                    let _ = self.surface.position(None, 1.);
                }
                // Changing a minimised window's fullscreen state would restore it.
                if self.pip.is_some() && !native::iconic(window) && (p.fullscreen || fullscreen) {
                    p.fullscreen = false;
                    ctx.send_viewport_cmd(ViewportCommand::Fullscreen(false));
                }
            }
        }
        if let Some(p) = &self.playing {
            self.prefs.rate = p.buffer_rate();
        }
        // Look for Cast devices only while a title page or player is in view.
        let watching = ctx.input(|i| i.focused)
            && !minimized
            && (self.playing.is_some()
                || self
                    .library
                    .as_ref()
                    .is_some_and(library::Library::on_title_page));
        if watching != self.watching {
            self.watching = watching;
            self.host
                .send(json!({"action":"watch_receivers","value":watching}));
        }
        let before = self.prefs.clone();
        let mut video = None;
        let mut clip = None;
        let glass = edges::enabled() && (self.playing.is_none() || self.pip.is_some());
        let visuals = &ctx.style().visuals;
        let fill = visuals.panel_fill.gamma_multiply(if glass { 0.86 } else { 1. });
        if visuals.window_fill != fill {
            ctx.style_mut(|s| s.visuals.window_fill = fill);
        }
        let bg = if self.playing.is_some() && self.pip.is_none() {
            FILM
        } else if ctx.style().visuals.dark_mode {
            rgb(37, 41, 50)
        } else {
            rgb(237, 243, 252)
        };
        let content = Id::new("main content");
        ctx.accesskit_node_builder(content, |node| {
            node.set_role(accesskit::Role::GenericContainer);
            if self.error.is_some() {
                node.set_hidden();
            }
        });
        ctx.with_accessibility_parent(content, || {
            CentralPanel::default()
                .frame(Frame::NONE.fill(bg))
                .show(ctx, |ui| {
                    if self.pip.is_none()
                        && let (Some(p), Some(lib)) = (&mut self.playing, &mut self.library)
                    {
                        p.cast.clone_from(&self.cast);
                        (video, clip) = p.show(
                            ui,
                            &mut self.host,
                            &self.surface,
                            &mut self.prefs,
                            self.error.is_some(),
                            lib,
                        );
                    } else if let Some(opening) = &mut self.opening {
                        let finished = if let Some(lib) = &mut self.library {
                            lib.show_opening(ui, &mut self.host, &mut self.prefs, opening)
                        } else {
                            opening.show(ui, self.prefs.reduced, None)
                        };
                        if finished {
                            self.opening = None;
                        }
                    } else if let Some(lib) = &mut self.library
                        && !self.account.open
                    {
                        lib.cast = self.playing.is_none().then(|| self.cast.clone());
                        lib.show(ui, &mut self.host, &mut self.prefs, &mut self.account);
                    } else {
                        self.account
                            .show(ui, &mut self.host, self.library.is_some());
                    }
                })
        });
        announcements(ctx);
        // A failed refresh can still leave us with a complete saved Home.
        // Present its notice after the handoff, never over the moving logo.
        if let Some(message) = &self.error && self.opening.is_none() {
            self.notice_opener
                .get_or_insert_with(|| ctx.memory(|m| m.focused()));
            let notice = Id::new("notice");
            let group = notice.with("accessible dialog");
            ctx.accesskit_node_builder(group, |node| {
                node.set_role(accesskit::Role::Dialog);
                node.set_label("Shelfskip");
                node.set_modal();
            });
            let response = ctx.with_accessibility_parent(group, || {
                Modal::new(notice).show(ctx, |ui| {
                    ui.set_width(350.);
                    ui.heading("Shelfskip");
                    let error = ui.label(message);
                    ctx.accesskit_node_builder(error.id, |node| {
                        node.set_live(accesskit::Live::Assertive)
                    });
                    let close = ui.add_sized([350., 36.], primary("Close"));
                    if !close.has_focus() {
                        close.request_focus();
                    }
                    close.clicked()
                })
            });
            if response.inner || response.should_close() {
                self.error = None;
            }
            if let Some(output) = video {
                let scale = ctx.pixels_per_point();
                clip.get_or_insert_with(|| native::Clip {
                    visible: native::pixels(output, output, scale),
                    holes: Vec::new(),
                })
                .holes
                .push(native::pixels(response.response.rect, output, scale));
            }
        } else if let Some(opener) = self.notice_opener.take().flatten()
            && ctx.read_response(opener).is_some_and(|r| r.enabled())
        {
            ctx.memory_mut(|m| m.request_focus(opener));
        }
        if glass {
            edges::popovers(ctx);
        }
        if self.pip.is_some() {
            if let Some(window) = window {
                self.show_pip(ctx, window);
            }
        } else if window.is_some_and(native::iconic) {
            // A minimised window has no size to give the video.
            self.iconic = Some(std::time::Instant::now());
        } else {
            self.place_video(ctx, video, clip);
            // A paused video has no next frame to fill a restored window, which
            // may not be on screen yet when it stops being minimised.
            if self.playing.is_some()
                && self
                    .iconic
                    .is_some_and(|at| at.elapsed() < Duration::from_millis(500))
            {
                native::redraw(self.surface.id.unwrap());
            }
        }
        if self.prefs != before {
            if before.theme != self.prefs.theme || before.large != self.prefs.large {
                self.prefs.apply(ctx);
            }
            if before.output != self.prefs.output || before.passthrough != self.prefs.passthrough {
                self.output();
            }
            if let Err(e) = shelfskip_core::atomic_write(
                &self.data.join("desktop.json"),
                &serde_json::to_vec(&self.prefs).unwrap(),
            ) {
                self.error = Some(e.to_string());
            }
        }
        // The browsing sidebar takes this key; do not carry it across other screens.
        native::take_menu_key();
        ctx.request_repaint_after(Duration::from_millis(if self.playing.is_some() {
            16
        } else {
            45
        }));
    }
}

fn caption(ui: &Ui, drag: Rect, playing: bool) {
    let right = ui.max_rect().right();
    let ctx = ui.ctx();
    let max = ctx.input(|i| i.viewport().maximized == Some(true));
    native::caption(
        ctx.pixels_per_point(),
        drag,
        bounds(right - 92., 0., 46., 44.),
        true,
    );
    for (i, label) in [
        "Minimize",
        if max { "Restore" } else { "Maximize" },
        "Close",
    ]
    .iter()
    .enumerate()
    {
        let rect = bounds(right - 138. + i as f32 * 46., 0., 46., 44.);
        let resp = hit(ui, rect, ("caption", i), label);
        let over = resp.hovered();
        if over {
            ui.painter().rect_filled(
                rect,
                0,
                if i == 2 {
                    rgb(196, 43, 28)
                } else if playing || ui.visuals().dark_mode {
                    Color32::from_white_alpha(28)
                } else {
                    Color32::from_black_alpha(16)
                },
            );
        }
        let stroke = Stroke::new(
            1.1_f32,
            if playing || (over && i == 2) {
                WHITE
            } else {
                fg(ui)
            },
        );
        let c = rect.center();
        let p = ui.painter();
        match i {
            0 => {
                p.line_segment([c - vec2(5., 0.), c + vec2(5., 0.)], stroke);
            }
            1 => {
                if max {
                    p.line_segment([c + vec2(-2., -5.), c + vec2(5., -5.)], stroke);
                    p.line_segment([c + vec2(5., -5.), c + vec2(5., 2.)], stroke);
                }
                let square = if max {
                    bounds(c.x - 5., c.y - 2., 7., 7.)
                } else {
                    bounds(c.x - 5., c.y - 5., 10., 10.)
                };
                p.rect_stroke(square, 1, stroke, StrokeKind::Middle);
            }
            _ => {
                for h in [-5., 5.] {
                    p.line_segment([c - vec2(5., h), c + vec2(5., h)], stroke);
                }
            }
        }
        if resp.clicked() {
            ctx.send_viewport_cmd(match i {
                0 => ViewportCommand::Minimized(true),
                1 => ViewportCommand::Maximized(!max),
                _ => ViewportCommand::Close,
            });
        }
    }
}

fn main() -> Result<()> {
    if std::env::args().nth(1).as_deref() == Some("--check-mpv") {
        println!("{}", mpv_version()?);
        return Ok(());
    }
    let options = eframe::NativeOptions {
        viewport: ViewportBuilder::default()
            .with_icon(eframe::icon_data::from_png_bytes(LOGO)?)
            .with_decorations(false)
            .with_inner_size([1280., 800.])
            .with_min_inner_size([530., 440.]),
        centered: true,
        ..Default::default()
    };
    eframe::run_native(
        "Shelfskip",
        options,
        Box::new(|cc| Ok(Box::new(App::new(cc)?))),
    )
    .map_err(|e| anyhow::anyhow!("Cannot open Shelfskip: {e}"))
}
