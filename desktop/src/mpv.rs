//! The only native player boundary. Resolve the libmpv 2 ABI before creating a handle.
use crate::stream;
use anyhow::{Context, Result, ensure};
use libloading::Library;
use shelfskip_core::{
    Playback,
    profiles::{Kind, Profile, Shader, Subtitles, Track},
};
use std::ffi::{CStr, CString, c_char, c_int, c_ulong, c_void};
use std::ptr::NonNull;
use std::{
    path::Path,
    sync::{atomic::Ordering, mpsc},
};

type Handle = *mut c_void;

#[cfg(unix)]
pub(crate) mod render;
mod video;
pub use video::VideoInfo;

#[repr(C)]
struct Event {
    id: c_int,
    error: c_int,
    reply: u64,
    data: Handle,
}

#[derive(Debug, PartialEq)]
pub enum Notice {
    Loaded,
    Frame,
    ShaderError,
    End,
    Interrupted,
    Stopped,
}

#[derive(Clone, Copy, Default, PartialEq, serde::Deserialize, serde::Serialize)]
pub enum Output {
    #[default]
    Auto,
    Sdr,
    Hdr,
}

struct Api {
    create: unsafe extern "C" fn() -> Handle,
    initialize: unsafe extern "C" fn(Handle) -> c_int,
    destroy: unsafe extern "C" fn(Handle),
    option: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    set: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    command: unsafe extern "C" fn(Handle, *const *const c_char) -> c_int,
    wait: unsafe extern "C" fn(Handle, f64) -> *const Event,
    add: unsafe extern "C" fn(Handle, *const c_char, Handle, stream::Open) -> c_int,
    get: unsafe extern "C" fn(Handle, *const c_char) -> *mut c_char,
    print: unsafe extern "C" fn(Handle, *const c_char) -> *mut c_char,
    messages: unsafe extern "C" fn(Handle, *const c_char) -> c_int,
    free: unsafe extern "C" fn(*mut c_void),
    _library: Library,
}

impl Api {
    fn load() -> Result<Self> {
        let exe = std::env::current_exe()?;
        let dir = exe
            .parent()
            .context("Missing Shelfskip application folder")?;
        // A damaged package must fail the runtime check, even on the build
        // machine. Only standalone Cargo binaries look up a developer's mpv.
        #[cfg(target_os = "windows")]
        let path = dir.join("libmpv-2.dll");
        #[cfg(target_os = "macos")]
        let path = if dir.ends_with("Contents/MacOS") {
            dir.parent().unwrap().join("Frameworks/libmpv.2.dylib")
        } else if Path::new("/opt/homebrew/lib/libmpv.2.dylib").is_file() {
            "/opt/homebrew/lib/libmpv.2.dylib".into()
        } else {
            "/usr/local/lib/libmpv.2.dylib".into()
        };
        #[cfg(target_os = "linux")]
        let path = if dir.ends_with("bin") {
            dir.parent().unwrap().join("lib/shelfskip/libmpv.so.2")
        } else {
            "libmpv.so.2".into()
        };
        // SAFETY: libmpv's client.h defines these signatures for ABI 2. The
        // process owns the library, including every function pointer below.
        unsafe {
            let lib = Library::new(path).context(
                "Shelfskip couldn’t load its video player. Reinstall Shelfskip and try again.",
            )?;
            let version =
                lib.get::<unsafe extern "C" fn() -> c_ulong>(b"mpv_client_api_version")?;
            ensure!(version() >> 16 == 2, "Unsupported libmpv ABI");
            Ok(Self {
                create: *lib.get(b"mpv_create")?,
                initialize: *lib.get(b"mpv_initialize")?,
                destroy: *lib.get(b"mpv_terminate_destroy")?,
                option: *lib.get(b"mpv_set_option_string")?,
                set: *lib.get(b"mpv_set_property_string")?,
                command: *lib.get(b"mpv_command")?,
                wait: *lib.get(b"mpv_wait_event")?,
                add: *lib.get(b"mpv_stream_cb_add_ro")?,
                get: *lib.get(b"mpv_get_property_string")?,
                print: *lib.get(b"mpv_get_property_osd_string")?,
                messages: *lib.get(b"mpv_request_log_messages")?,
                free: *lib.get(b"mpv_free")?,
                _library: lib,
            })
        }
    }
}

// Keep the driver stack loaded between titles, independently of player handles.
static API: std::sync::LazyLock<Result<Api>> = std::sync::LazyLock::new(Api::load);

pub struct Player {
    api: &'static Api,
    handle: NonNull<c_void>,
    #[cfg(unix)]
    renderer: Option<render::Connection>,
    #[cfg(windows)]
    rtx: video::rtx::Rtx,
    source: Option<Box<stream::Source>>,
    subtitles: mpsc::Receiver<(usize, Vec<u8>)>,
}

pub fn mpv_version() -> Result<String> {
    Player::create(None, Output::Auto, false)?
        .get("mpv-version")
        .context("Missing mpv version")
}

impl Player {
    pub fn create(window: Option<i64>, output: Output, passthrough: bool) -> Result<Self> {
        let api = API.as_ref().map_err(|e| anyhow::anyhow!("{e}"))?;
        let handle = NonNull::new(unsafe { (api.create)() }).context("Cannot create mpv")?;
        let player = Self {
            api,
            handle,
            #[cfg(unix)]
            renderer: None,
            #[cfg(windows)]
            rtx: Default::default(),
            source: None,
            subtitles: mpsc::channel().1,
        };
        for (key, value) in [
            ("config", "no"),
            ("load-scripts", "no"),
            ("autoload-files", "no"),
            ("osc", "no"),
            ("input-vo-keyboard", "no"),
            ("input-media-keys", "no"),
            ("input-terminal", "no"),
            ("input-cursor", "no"),
            ("input-default-bindings", "no"),
            ("input-builtin-bindings", "no"),
            ("cache", "yes"),
            ("cache-secs", "45"),
            ("demuxer-max-bytes", "192MiB"),
            ("cache-pause-initial", "no"),
            ("volume-max", &crate::MAX_VOLUME.to_string()),
            ("volume", "50"),
            ("mute", "yes"),
            ("pause", "yes"),
            (
                "vo",
                if cfg!(unix) && window.is_none() {
                    "libmpv"
                } else {
                    "gpu-next"
                },
            ),
            ("gpu-sw", "yes"),
            // Don't probe the Vulkan decoder while creating the GL surface.
            #[cfg(target_os = "linux")]
            ("hwdec", "vaapi,nvdec,vaapi-copy,nvdec-copy"),
            // The multi-pass scaler intermittently draws black frames into
            // GtkGLArea on Mesa llvmpipe. Use the single-pass texture filter.
            #[cfg(target_os = "linux")]
            ("scale", "bilinear"),
            #[cfg(not(target_os = "linux"))]
            ("hwdec", "auto-safe"),
            // libmpv's embedded OpenGL renderer rejects gpu-next's spline curve.
            (
                "tone-mapping",
                if cfg!(unix) && window.is_none() {
                    "auto"
                } else {
                    "spline"
                },
            ),
        ] {
            player.option(key, value)?;
        }
        // Wine's D3D11 backend can reject compute shaders. Keep mpv's native
        // Windows default unless explicitly asked to try Vulkan first.
        #[cfg(windows)]
        if std::env::var("SHELFSKIP_GPU_API").as_deref() == Ok("vulkan") {
            player.option("gpu-api", "vulkan,auto")?;
        }
        if let Some(wid) = window {
            player.option("wid", &wid.to_string())?;
        }
        if passthrough {
            player.option("audio-spdif", "ac3,dts,dts-hd,eac3,truehd")?;
        }
        match output {
            Output::Auto => {
                let _ = player.option("target-colorspace-hint", "auto");
            }
            Output::Sdr => {
                player.option("target-colorspace-hint", "no")?;
                player.option("target-trc", "bt.1886")?;
                player.option("target-prim", "bt.709")?;
                player.option("target-peak", "100")?;
            }
            Output::Hdr => player.option("target-colorspace-hint", "yes")?,
        }
        ensure!(
            unsafe { (player.api.initialize)(handle.as_ptr()) } >= 0,
            "Cannot initialise mpv"
        );
        ensure!(
            unsafe { (player.api.messages)(handle.as_ptr(), c"warn".as_ptr()) } >= 0,
            "Cannot monitor video output"
        );
        Ok(player)
    }

    fn option(&self, key: &str, value: &str) -> Result<()> {
        let name = CString::new(key)?;
        // Builds without Lua (or scripting entirely) omit these switches.
        let disabling_scripts = matches!(key, "osc" | "load-scripts") && value == "no";
        let value = CString::new(value)?;
        let code =
            unsafe { (self.api.option)(self.handle.as_ptr(), name.as_ptr(), value.as_ptr()) };
        const MPV_ERROR_OPTION_NOT_FOUND: c_int = -5;
        if code == MPV_ERROR_OPTION_NOT_FOUND && disabling_scripts {
            return Ok(());
        }
        ensure!(code >= 0, "mpv rejected option {key} ({code})");
        Ok(())
    }

    pub fn get(&self, name: &str) -> Option<String> {
        self.property(name, self.api.get)
    }

    fn property(
        &self,
        name: &str,
        read: unsafe extern "C" fn(Handle, *const c_char) -> *mut c_char,
    ) -> Option<String> {
        let key = CString::new(name).ok()?;
        // Both mpv string getters return null or an allocated C string.
        unsafe {
            let p = NonNull::new(read(self.handle.as_ptr(), key.as_ptr()))?;
            let value = CStr::from_ptr(p.as_ptr()).to_string_lossy().into_owned();
            (self.api.free)(p.as_ptr().cast());
            Some(value)
        }
    }

    pub fn set(&self, name: &str, value: &str) -> Result<()> {
        let key = CString::new(name)?;
        let value = CString::new(value)?;
        let code = unsafe { (self.api.set)(self.handle.as_ptr(), key.as_ptr(), value.as_ptr()) };
        ensure!(code >= 0, "mpv cannot set {name} ({code})");
        Ok(())
    }

    pub fn command(&self, args: &[&str]) -> Result<()> {
        let words = args
            .iter()
            .map(|&s| CString::new(s))
            .collect::<Result<Vec<_>, _>>()?;
        let mut pointers: Vec<_> = words.iter().map(|s| s.as_ptr()).collect();
        pointers.push(std::ptr::null());
        let code = unsafe { (self.api.command)(self.handle.as_ptr(), pointers.as_ptr()) };
        ensure!(code >= 0, "mpv rejected {} ({code})", args[0]);
        Ok(())
    }

    fn reset_filters(&self) -> Result<()> {
        self.set("vf", "")?;
        #[cfg(windows)]
        self.rtx.clear(self);
        self.command(&["change-list", "glsl-shaders", "clr", ""])
    }

    pub fn shader(&self, requested: Shader, cache: &Path) -> Result<VideoInfo> {
        self.reset_filters()?;
        let mut info = VideoInfo::new(requested);
        #[cfg(target_os = "linux")]
        if matches!(requested, Shader::ArtCnnC4F16 | Shader::ArtCnnC4F32)
            && self.software_rendering()
        {
            info.unavailable("ArtCNN needs hardware rendering. Using normal scaling.");
            return Ok(info);
        }
        // Wait for the real decoder and picture size before configuring VSR.
        #[cfg(all(windows, target_pointer_width = "64"))]
        if requested == Shader::RtxVsr {
            return Ok(info);
        }
        // D3D11VA alone does not establish RTX driver support or activation.
        let Ok(plan) = requested.prepare(cache, false) else {
            info.failed("Couldn’t save the shader in the local cache.");
            return Ok(info);
        };
        if plan.effective != requested {
            info.unavailable("RTX Video Super Resolution isn’t available in this player.");
            return Ok(info);
        }
        for path in plan.shaders {
            #[cfg(unix)]
            let path = if requested.anime4k_label().is_none() && !self.supports_compute() {
                // Only the application bundle may supply a fragment translation.
                // Never fall back to running the cached compute shader on GL 4.1.
                #[cfg(target_os = "macos")]
                let fragment = std::env::current_exe().ok().and_then(|exe| {
                    let dir = exe.parent()?;
                    if !dir.ends_with("Contents/MacOS") {
                        return None;
                    }
                    let file = dir
                        .parent()?
                        .join("Resources/Shaders")
                        .join(path.file_name()?);
                    file.is_file().then_some(file)
                });
                #[cfg(not(target_os = "macos"))]
                let fragment = None;
                let Some(file) = fragment else {
                    info.unavailable("This shader needs OpenGL 4.3 compute support.");
                    return Ok(info);
                };
                file
            } else {
                path
            };
            if !path.to_str().is_some_and(|p| {
                self.command(&["change-list", "glsl-shaders", "append", p])
                    .is_ok()
            }) {
                self.reset_filters()?;
                info.failed("The player couldn’t load the shader.");
                return Ok(info);
            }
        }
        Ok(info)
    }

    /// One handle per playback, so queued events and callbacks can never refer to a replacement file.
    pub fn load(&mut self, p: &Playback, profile: &Profile, cache: &Path) -> Result<VideoInfo> {
        ensure!(self.source.is_none(), "A video is already open");
        for name in ["aid", "sid"] {
            self.set(name, "auto")?;
        }
        for name in ["alang", "slang"] {
            self.command(&["change-list", name, "clr", ""])?;
        }
        // Select the likely streams before demuxing. Switching audio at FILE_LOADED
        // can discard the entire first range and force another network round trip.
        // select() still resolves exact tags and sidecars against the actual tracks.
        if let Some(audio) = &profile.audio {
            self.command(&["change-list", "alang", "append", audio])?;
        }
        match &profile.subtitles {
            Subtitles::Language(lang) => self.command(&["change-list", "slang", "append", lang])?,
            Subtitles::Off => self.set("sid", "no")?,
            Subtitles::Auto => {}
        }
        let shader = self.shader(profile.shader, cache)?;
        let subs = vec![Default::default(); p.subtitles.len().min(16)];
        let mut source = Box::new(stream::Source {
            media: p.media.clone(),
            failed: Default::default(),
            closed: Default::default(),
            subs,
        });
        let ptr = std::ptr::from_mut(source.as_mut()).cast();
        self.source = Some(source);
        let code = unsafe {
            (self.api.add)(
                self.handle.as_ptr(),
                c"shelfskip".as_ptr(),
                ptr,
                stream::open,
            )
        };
        ensure!(code >= 0, "Cannot open a private video stream");
        if p.media.live() {
            self.set("demuxer", "lavf")?;
            self.set("demuxer-lavf-format", "mpegts")?;
        } else {
            self.set("start", &format!("{:.3}", p.start as f64 / 1000.0))?;
        }
        self.command(&["loadfile", "shelfskip://video", "replace"])?;
        // Each handle owns its inbox. Closing a title drops late replies
        // without making the player wait for the subtitle server.
        let (tx, rx) = mpsc::channel();
        self.subtitles = rx;
        for i in 0..self.source.as_ref().unwrap().subs.len() {
            let play = p.clone();
            let tx = tx.clone();
            std::thread::spawn(move || {
                if let Ok(bytes) = play.subtitle(i) {
                    let _ = tx.send((i, bytes));
                }
            });
        }
        Ok(shader)
    }

    pub fn tracks(&self) -> Vec<(Track, String)> {
        let n = self
            .get("track-list/count")
            .and_then(|s| s.parse::<usize>().ok())
            .unwrap_or(0);
        (0..n.min(512))
            .filter_map(|i| {
                let prop = |key: &str| self.get(&format!("track-list/{i}/{key}"));
                let kind = match prop("type")?.as_str() {
                    "audio" => Kind::Audio,
                    "sub" => Kind::Subtitle,
                    _ => return None,
                };
                let id = prop("id")?.parse().ok()?;
                let track = Track {
                    kind,
                    id,
                    language: prop("lang"),
                    default: prop("default").as_deref() == Some("yes"),
                };
                let mut parts = vec![
                    track
                        .language_name()
                        .unwrap_or("Unknown language")
                        .to_owned(),
                ];
                if let Some(codec) = prop("codec") {
                    parts.push(codec.to_ascii_uppercase());
                }
                if let Some(layout) = prop("demux-channel-layout") {
                    parts.push(layout);
                }
                if let Some(title) = prop("title")
                    && !title.trim().is_empty()
                    && !parts.iter().any(|p| p.eq_ignore_ascii_case(&title))
                {
                    parts.push(title);
                }
                Some((track, parts.join(" · ")))
            })
            .collect()
    }

    pub fn add_subtitles(&self, play: &Playback) -> bool {
        let Some(source) = &self.source else {
            return false;
        };
        let mut added = false;
        for (i, bytes) in self.subtitles.try_iter() {
            let _ = source.subs[i].set(bytes);
            let sub = &play.subtitles[i];
            added |= self
                .command(&[
                    "sub-add",
                    &format!("shelfskip://sub/{i}"),
                    "auto",
                    &sub.title,
                    &sub.language,
                ])
                .is_ok();
        }
        added
    }

    pub fn select(&self, prefs: &Profile) -> Result<()> {
        let tracks: Vec<_> = self.tracks().into_iter().map(|(t, _)| t).collect();
        let selected = prefs.select(&tracks);
        for (name, id) in [("aid", selected.aid), ("sid", selected.sid)] {
            if let Some(value) = id {
                self.set(
                    name,
                    &if value == 0 {
                        "no".into()
                    } else {
                        value.to_string()
                    },
                )?;
            }
        }
        Ok(())
    }

    /// Jellyfin indices include sidecars, sometimes even before the video.
    /// Match embedded tracks by order within their type, never by mpv ID.
    pub fn report_tracks(&self, p: &mut Playback) {
        let mut audio = vec![];
        let mut subs = vec![];
        let mut sidecar = None;
        let count = self
            .get("track-list/count")
            .and_then(|n| n.parse::<usize>().ok())
            .unwrap_or(0);
        for i in 0..count.min(512) {
            let prop = |name: &str| self.get(&format!("track-list/{i}/{name}"));
            let selected = prop("selected").as_deref() == Some("yes");
            if prop("external").as_deref() == Some("yes") {
                if selected
                    && let Some(name) = prop("external-filename")
                    && let Some(id) = name
                        .strip_prefix("shelfskip://sub/")
                        .and_then(|v| v.parse::<usize>().ok())
                {
                    sidecar = p.subtitles.get(id).and_then(|s| s.index);
                }
            } else {
                match prop("type").as_deref() {
                    Some("audio") => audio.push(selected),
                    Some("sub") => subs.push(selected),
                    _ => {}
                }
            }
        }
        let index = |selected: &[bool], indices: &[i64]| {
            if selected.len() != indices.len() {
                return None;
            }
            Some(indices[selected.iter().position(|s| *s)?])
        };
        p.audio_index = index(&audio, &p.embedded_audio);
        p.subtitle_index = if self.get("sid").as_deref() == Some("no") {
            Some(-1)
        } else {
            sidecar.or_else(|| index(&subs, &p.embedded_subs))
        };
    }

    pub fn position(&self) -> Option<u64> {
        self.get("time-pos")?
            .parse::<f64>()
            .ok()
            .map(|s| (s * 1000.0).round() as u64)
    }
    pub fn seek(&self, ms: u64) -> Result<()> {
        self.command(&[
            "seek",
            &format!("{:.3}", ms as f64 / 1000.0),
            "absolute+exact",
        ])
    }

    pub fn poll(&self) -> Option<Notice> {
        loop {
            // The event and its data are borrowed only until the next mpv_wait_event.
            let event = unsafe { &*(self.api.wait)(self.handle.as_ptr(), 0.0) };
            match event.id {
                0 => return None,
                1 => return Some(Notice::Stopped),
                2 if !event.data.is_null() && video::shader_error(event, self) => {
                    return Some(Notice::ShaderError);
                }
                8 => return Some(Notice::Loaded),
                21 => return Some(Notice::Frame),
                7 if !event.data.is_null() => {
                    let reason = unsafe { *event.data.cast::<c_int>() };
                    let failed = self
                        .source
                        .as_ref()
                        .is_some_and(|s| s.failed.load(Ordering::Acquire));
                    return Some(match reason {
                        0 if !failed => Notice::End,
                        2 | 3 => Notice::Stopped,
                        _ => Notice::Interrupted,
                    });
                }
                _ => {}
            }
        }
    }
}

impl Drop for Player {
    fn drop(&mut self) {
        if let Some(source) = &self.source {
            source.closed.store(true, Ordering::Release);
        }
        #[cfg(unix)]
        drop(self.renderer.take());
        unsafe { (self.api.destroy)(self.handle.as_ptr()) }
    }
}
