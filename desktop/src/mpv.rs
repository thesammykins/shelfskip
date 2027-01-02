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
    cell::Cell,
    path::Path,
    sync::{atomic::Ordering, mpsc},
};

type Handle = *mut c_void;

#[cfg(unix)]
pub(crate) mod render;
mod video;
pub(crate) use stream::OUTAGE;
pub use video::VideoInfo;

pub(crate) fn rtx_vsr_supported() -> bool {
    #[cfg(all(windows, target_pointer_width = "64"))]
    {
        static SUPPORTED: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
        *SUPPORTED.get_or_init(|| {
            std::env::var("SHELFSKIP_GPU_API").as_deref() != Ok("vulkan")
                && video::rtx::probe().unwrap_or(false)
        })
    }
    #[cfg(not(all(windows, target_pointer_width = "64")))]
    {
        false
    }
}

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
    /// mpv's error code, or zero when the stream itself failed.
    Interrupted(c_int),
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
    #[cfg(unix)]
    version: c_ulong,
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
            let version = version();
            ensure!(version >> 16 == 2, "Unsupported libmpv ABI");
            Ok(Self {
                #[cfg(unix)]
                version,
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
    replacing_live: Cell<bool>,
    subtitles: mpsc::Receiver<(usize, Vec<u8>)>,
}

pub fn mpv_version() -> Result<String> {
    Player::create(None, Output::Auto, false)?
        .get("mpv-version")
        .context("Missing mpv version")
}

impl Player {
    pub fn create(window: Option<i64>, output: Output, passthrough: bool) -> Result<Self> {
        let embedded = cfg!(unix) && window.is_none();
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
            replacing_live: Cell::default(),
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
            // Fill the buffer the viewer chose, whatever the bitrate.
            ("cache-secs", "3600"),
            ("cache-pause-initial", "no"),
            ("volume-max", &crate::MAX_VOLUME.to_string()),
            ("volume", "50"),
            ("mute", "yes"),
            // Without a sound device mpv reports the end of the title as an
            // error, so it would never count as watched. Play it silently.
            ("audio-fallback-to-null", "yes"),
            ("pause", "yes"),
            // Leave the last frame up while the next episode waits.
            ("keep-open", "yes"),
            ("keep-open-pause", "no"),
            ("vo", if embedded { "libmpv" } else { "gpu-next" }),
            ("gpu-sw", "yes"),
            // Don't probe the Vulkan decoder while creating the GL surface.
            #[cfg(target_os = "linux")]
            ("hwdec", "vaapi,nvdec,vaapi-copy,nvdec-copy"),
            #[cfg(not(target_os = "linux"))]
            ("hwdec", "auto-safe"),
            // libmpv's embedded OpenGL renderer rejects gpu-next's spline curve,
            // and gpu-next on macOS uses bt.2390 with desaturate to match SDR brightness.
            ("tone-mapping", if embedded { "auto" } else { "spline" }),
        ] {
            player.option(key, value)?;
        }
        // Wine's D3D11 backend can reject compute shaders. Keep mpv's native
        // Windows order unless explicitly asked to try Vulkan first. Leave out
        // OpenGL: with neither of these, trying it crashes the player.
        #[cfg(windows)]
        player.option(
            "gpu-api",
            if std::env::var("SHELFSKIP_GPU_API").as_deref() == Ok("vulkan") {
                "vulkan,d3d11"
            } else {
                "d3d11,vulkan"
            },
        )?;
        if let Some(wid) = window {
            player.option("wid", &wid.to_string())?;
        }
        if passthrough {
            player.option("audio-spdif", "ac3,dts,dts-hd,eac3,truehd")?;
        }
        // An embedded surface starts as SDR. `fit_display` raises it for an HDR
        // title, including when the viewer asks for HDR.
        match output {
            Output::Auto if !embedded => {
                let _ = player.option("target-colorspace-hint", "auto");
            }
            Output::Hdr if !embedded => player.option("target-colorspace-hint", "yes")?,
            Output::Auto | Output::Sdr | Output::Hdr => {
                player.option("target-colorspace-hint", "no")?;
                player.option("target-trc", "bt.1886")?;
                player.option("target-prim", "bt.709")?;
                player.option("target-peak", "100")?;
            }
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
        // On Unix the only video filter corrects Dolby Vision, whatever the shader.
        #[cfg(windows)]
        {
            self.set("vf", "")?;
            self.rtx.clear(self);
        }
        self.command(&["change-list", "glsl-shaders", "clr", ""])
    }

    pub fn shader(&self, requested: Shader, cache: &Path) -> Result<VideoInfo> {
        self.reset_filters()?;
        if requested == Shader::RtxVsr && !rtx_vsr_supported() {
            return Ok(VideoInfo::new(Shader::Off));
        }
        let mut info = VideoInfo::new(requested);
        #[cfg(unix)]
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
        let parts: Vec<_> = p.media.split_parts().into_iter().flatten().collect();
        let mut source = Box::new(stream::Source {
            media: p.media.clone(),
            edl: stream::Source::edl(&parts),
            parts,
            live: p.media.live_buffer(cache),
            live_start: Default::default(),
            failed: Default::default(),
            closed: Default::default(),
            offline: Default::default(),
            http_failure: Default::default(),
            expected_size: p.jellyfin_part_size(),
            subs,
            online: Default::default(),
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
            if self.source.as_ref().is_some_and(|s| s.live.is_some()) {
                self.set("cache-secs", "2")?;
                self.set("demuxer-max-bytes", "16777216")?;
                self.set("demuxer-max-back-bytes", "0")?;
            }
        } else {
            self.set("start", &format!("{:.3}", p.start as f64 / 1000.0))?;
        }
        match p.converted_url() {
            // The source keeps the local relay open for as long as this player.
            Some(url) => {
                // The relay holds a segment while the server is away.
                self.set("network-timeout", "0")?;
                self.command(&["loadfile", &url, "replace"])?
            }
            None => self.command(&[
                "loadfile",
                self.source.as_ref().unwrap().video_url(),
                "replace",
            ])?,
        }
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

    fn failed(&self) -> bool {
        self.source
            .as_ref()
            .is_some_and(|s| s.failed.load(Ordering::Acquire))
    }

    pub fn part_failure(&self) -> &'static str {
        match self
            .source
            .as_ref()
            .map(|s| s.http_failure.load(Ordering::Acquire))
        {
            Some(401 | 403) => "was refused by the server",
            Some(404 | 410) => "is missing on the server",
            Some(412) => "changed on the server",
            _ => "was interrupted before its end",
        }
    }

    /// The server stopped answering. Buffered video keeps playing.
    pub fn offline(&self) -> bool {
        self.source
            .as_ref()
            .is_some_and(|s| s.offline.load(Ordering::Acquire) || s.media.lost())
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

    pub fn add_online_subtitle(&self, track: &shelfskip_core::OnlineSubtitle, bytes: Vec<u8>) -> Result<()> {
        let source = self.source.as_ref().context("No active video")?;
        let mut data = source.online.lock().unwrap();
        ensure!(data.len() < 8, "Too many subtitles added to this video");
        let id = data.len();
        data.push(bytes);
        drop(data); // mpv calls the stream reader during sub-add.
        let result = self.command(&["sub-add", &format!("shelfskip://online/{id}"), "select", &track.label, &track.language]);
        if result.is_err() {
            source.online.lock().unwrap().pop();
        }
        result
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

    pub(crate) fn audio_identity(&self, id: i64) -> Option<crate::track_memory::AudioTrack> {
        let count = self.get("track-list/count")?.parse::<usize>().ok()?;
        (0..count.min(512)).find_map(|index| {
            let prop = |key: &str| self.get(&format!("track-list/{index}/{key}"));
            if prop("type")?.as_str() != "audio" || prop("id")?.parse::<i64>().ok()? != id {
                return None;
            }
            Some(crate::track_memory::AudioTrack {
                id,
                language: prop("lang"),
                codec: prop("codec"),
                channels: prop("demux-channel-count"),
                label: prop("title"),
                roles: ["default", "forced", "hearing-impaired", "visual-impaired"]
                    .map(|role| prop(role).as_deref() == Some("yes")),
            })
        })
    }

    pub(crate) fn select(
        &self,
        prefs: &Profile,
        title: Option<&crate::track_memory::AudioTrack>,
        series: Option<&str>,
    ) -> Result<()> {
        let tracks: Vec<_> = self.tracks().into_iter().map(|(t, _)| t).collect();
        let selected = prefs.select(&tracks);
        let in_language = |language: &str| Profile {
            audio: Some(language.into()),
            ..Profile::default()
        }.select(&tracks).aid;
        let audio = title
            .filter(|track| self.audio_identity(track.id).as_ref() == Some(*track))
            .map(|track| track.id)
            .or_else(|| title.and_then(|track| track.language.as_deref()).and_then(in_language))
            .or_else(|| series.and_then(in_language))
            .or(selected.aid);
        for (name, id) in [("aid", audio), ("sid", selected.sid)] {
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

    fn end(&self) -> Notice {
        if self.failed() {
            return Notice::Interrupted(0);
        }
        if let Some(source) = self.source.as_ref()
            && let Some((last, _)) = source.parts.last()
        {
            // An EDL can signal EOF after a short member. The last video
            // timestamp may precede the declared end by a frame, but must be
            // inside the last part and close to the movie's actual end.
            let total: u64 = source.parts.iter().map(|(ms, _)| ms).sum();
            let earliest = total - (last / 2).min(250);
            if self.position().is_none_or(|ms| ms < earliest) {
                return Notice::Interrupted(0);
            }
        }
        Notice::End
    }

    /// The TS decoder opens another cursor on the same rolling file. The
    /// provider and the tuner do not see a new request.
    pub fn seek_live(&self, ms: u64) -> Result<bool> {
        if self.live_window().is_none() || self.replacing_live.get() {
            return Ok(false);
        }
        self.command(&["loadfile", &format!("shelfskip://live/{ms}"), "replace"])?;
        self.replacing_live.set(true);
        Ok(true)
    }

    pub fn live_window(&self) -> Option<(u64, u64)> {
        self.source.as_ref()?.live.as_ref()?.window()
    }

    pub fn live_position(&self, elapsed: u64) -> u64 {
        self.source.as_ref().map_or(elapsed, |source| {
            source
                .live_start
                .load(Ordering::Acquire)
                .saturating_add(elapsed)
        })
    }

    pub fn poll(&self) -> Option<Notice> {
        if self
            .source
            .as_ref()
            .and_then(|s| s.live.as_ref())
            .is_some_and(|b| b.failed())
        {
            return Some(Notice::Interrupted(0));
        }
        loop {
            // The event and its data are borrowed only until the next mpv_wait_event.
            let event = unsafe { &*(self.api.wait)(self.handle.as_ptr(), 0.0) };
            match event.id {
                // A kept-open file reaches its end without an end-file event.
                0 if !self.replacing_live.get()
                    && self.get("eof-reached").as_deref() == Some("yes") =>
                {
                    return Some(self.end());
                }
                0 => return None,
                1 => return Some(Notice::Stopped),
                2 if !event.data.is_null() && video::shader_error(event, self) => {
                    return Some(Notice::ShaderError);
                }
                8 => {
                    self.replacing_live.set(false);
                    return Some(Notice::Loaded);
                }
                21 if !self.replacing_live.get() => return Some(Notice::Frame),
                7 if !event.data.is_null() => {
                    let [reason, error] = unsafe { *event.data.cast::<[c_int; 2]>() };
                    if reason == 2 && self.replacing_live.get() {
                        continue;
                    }
                    return Some(match reason {
                        0 => self.end(),
                        2 | 3 => Notice::Stopped,
                        _ if self.failed() => Notice::Interrupted(0),
                        _ => Notice::Interrupted(error),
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
            if let Some(buffer) = &source.live {
                buffer.close();
            }
        }
        #[cfg(unix)]
        drop(self.renderer.take());
        unsafe { (self.api.destroy)(self.handle.as_ptr()) }
    }
}
