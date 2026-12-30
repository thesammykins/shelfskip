#![windows_subsystem = "windows"]

mod account;
mod art;
mod library;
mod native;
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
        }
    }
}
impl Preferences {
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
    surface: surface::Surface,
    cutout: Option<native::Clip>,
    account: account::Account,
    library: Option<library::Library>,
    playing: Option<player::Player>,
    pressed: BTreeMap<Key, Key>,
    data: PathBuf,
    placement: Option<native::Placement>,
    prefs: Preferences,
    error: Option<String>,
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
        let host = Host::new(data.clone(), dirs.cache_dir().into(), surface.id)?;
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
        let ctx = &cc.egui_ctx;
        style::setup(ctx)?;
        prefs.apply(ctx);
        Ok(Self {
            host,
            surface,
            cutout: None,
            account: Default::default(),
            library: None,
            playing: None,
            pressed: BTreeMap::new(),
            data,
            placement,
            prefs,
            error: None,
        })
    }
    fn output(&mut self) {
        self.host.send(json!({"action":"output","output":self.prefs.output,"passthrough":self.prefs.passthrough}));
    }
    fn close_player(&mut self, ctx: &Context) {
        if self.playing.take().is_some_and(|p| p.fullscreen) {
            ctx.send_viewport_cmd(ViewportCommand::Fullscreen(false));
        }
    }
    fn event(&mut self, ctx: &Context, e: Value) {
        match string(&e["event"]) {
            "connected" | "signed_out" => {
                let setup = self.library.is_none() && self.account.open && e["paired"] == false;
                self.close_player(ctx);
                self.error = None;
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
                    self.library =
                        Some(library::Library::new(&mut self.host, e, &self.data, setup));
                }
            }
            "code" | "servers" | "users" => self.account.receive(e),
            "sources" => {
                self.account = account::Account::choose();
                if let Some(lib) = &mut self.library {
                    lib.receive(ctx, &mut self.host, e);
                }
            }
            "opening" => {
                let fullscreen = self.playing.as_ref().is_some_and(|p| p.fullscreen);
                self.playing = Some(player::Player::opening(&e, fullscreen));
            }
            "status" | "ready" | "tracks" | "receivers" => {
                if let Some(p) = &mut self.playing {
                    p.receive(e, &self.surface);
                }
            }
            "closed" => {
                self.close_player(ctx);
                if let Some(lib) = &mut self.library {
                    lib.refresh(&mut self.host);
                }
            }
            "error" => {
                if self
                    .library
                    .as_mut()
                    .is_some_and(|l| l.failed(&mut self.host, &e))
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
    fn on_exit(&mut self, _: Option<&eframe::glow::Context>) {
        if let Some(saved) = &self.placement {
            let _ = shelfskip_core::atomic_write(
                &self.data.join("window.json"),
                &serde_json::to_vec(saved).unwrap(),
            );
        }
    }
    fn update(&mut self, ctx: &Context, frame: &mut eframe::Frame) {
        if !self.playing.as_ref().is_some_and(|p| p.fullscreen)
            && ctx.input(|i| i.viewport().fullscreen != Some(true))
            && let Ok(window) = frame.window_handle()
            && let Some(saved) = native::Placement::read(window.as_raw())
        {
            self.placement = Some(saved);
        }
        while let Some(e) = self.host.poll() {
            self.event(ctx, e);
        }
        let before = self.prefs.clone();
        let mut video = None;
        let mut clip = None;
        let bg = if self.playing.is_some() {
            FILM
        } else if ctx.style().visuals.dark_mode {
            rgb(37, 41, 50)
        } else {
            rgb(237, 243, 252)
        };
        CentralPanel::default()
            .frame(Frame::NONE.fill(bg))
            .show(ctx, |ui| {
                if let (Some(p), Some(lib)) = (&mut self.playing, &mut self.library) {
                    (video, clip) = p.show(
                        ui,
                        &mut self.host,
                        &self.surface,
                        &mut self.prefs,
                        self.error.is_some(),
                        lib,
                    );
                } else if let Some(lib) = &mut self.library
                    && !self.account.open
                {
                    lib.show(ui, &mut self.host, &mut self.prefs, &mut self.account);
                } else {
                    self.account
                        .show(ui, &mut self.host, self.library.is_some());
                }
            });
        if let Some(message) = &self.error {
            let response = Modal::new(Id::new("notice")).show(ctx, |ui| {
                ui.set_width(350.);
                ui.heading("Shelfskip");
                ui.label(message);
                ui.add_sized([350., 36.], primary("Close")).clicked()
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
        }
        if clip != self.cutout {
            match native::cutout(self.surface.id.unwrap(), clip.as_ref()) {
                Ok(()) => self.cutout = clip,
                Err(e) => self.error = Some(e.to_string()),
            }
        }
        if let Err(e) = self.surface.position(video, ctx.pixels_per_point()) {
            self.error = Some(e.to_string());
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
