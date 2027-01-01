//! libmpv's render API, using the window's current GL context. The worker owns
//! playback; only the window thread creates, draws or releases GL resources.
use super::{API, Handle, Player};
use crate::session::Session;
use anyhow::{Context as _, Result, anyhow, ensure};
use std::{
    ffi::{CStr, c_char},
    ptr,
    sync::{
        Arc,
        atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering},
        mpsc::{self, Receiver, Sender},
    },
};

pub(crate) fn preload() {
    std::sync::LazyLock::force(&API);
}

pub(crate) enum Request {
    Attach(usize, bool, Sender<Result<Arc<SurfaceState>>>),
    Detach(Sender<()>),
}

pub(crate) struct SurfaceState {
    frames: AtomicU64,
    pending: AtomicBool,
    // The BT.2100 PQ target's peak in nits, or zero for SDR.
    peak: AtomicU32,
    // The player's target options are changing one at a time.
    retargeting: AtomicBool,
    compute: bool,
    // Drawn by gpu-next, which reads Dolby Vision itself.
    modern: bool,
    software: bool,
}

pub(super) struct Connection {
    display: Sender<Request>,
    state: Arc<SurfaceState>,
}

impl Player {
    pub(crate) fn attach(&mut self, display: &Sender<Request>) -> Result<()> {
        self.connect(display, false)?;
        if self.software_rendering() {
            // The multi-pass scaler intermittently draws black frames into
            // GtkGLArea on Mesa llvmpipe. Use the single-pass texture filter.
            self.set("scale", "bilinear")?;
            // Shrinking has the same fault. Picture-in-picture opened black.
            self.set("dscale", "bilinear")?;
        }
        Ok(())
    }

    fn connect(&mut self, display: &Sender<Request>, modern: bool) -> Result<()> {
        let (reply, ready) = mpsc::channel();
        // The worker keeps the handle alive until the GL thread acknowledges
        // creation and, on stop, destruction. No libmpv calls while waiting.
        display
            .send(Request::Attach(
                self.handle.as_ptr() as usize,
                modern,
                reply,
            ))
            .map_err(|_| anyhow!("Video window closed"))?;
        self.renderer = Some(Connection {
            display: display.clone(),
            state: ready.recv()??,
        });
        Ok(())
    }

    pub(super) fn supports_compute(&self) -> bool {
        self.renderer.as_ref().is_none_or(|r| r.state.compute)
    }

    pub(super) fn software_rendering(&self) -> bool {
        self.renderer.as_ref().is_some_and(|r| r.state.software)
    }

    /// Dolby Vision profile 5 has no ordinary colours to fall back on, and
    /// mpv's embedded renderer drops the metadata that explains its own.
    pub(crate) fn wrong_colours(&self) -> bool {
        self.renderer.as_ref().is_some_and(|r| !r.state.modern)
            && self
                .get("current-tracks/video/dolby-vision-profile")
                .as_deref()
                == Some("5")
            && self.get("video-out-params/colormatrix").as_deref() == Some("dolbyvision")
    }

    /// Show profile 5 in its own colours. From client API 2.7, mpv's gpu-next
    /// renderer does that while drawing, straight from the hardware decoder.
    /// It's kept to these titles; everything else draws as before.
    pub(crate) fn correct_dolby_vision(&mut self) -> Result<()> {
        if self.api.version >= 2 << 16 | 7
            && let Some(display) = self.renderer.as_ref().map(|r| r.display.clone())
        {
            let track = self.get("vid").context("Missing video track")?;
            self.set("vid", "no")?;
            // mpv allows one context at a time.
            self.renderer = None;
            let changed = self.connect(&display, true);
            if changed.is_ok() {
                // Match embedded `gpu`'s SDR brightness and avoid libplacebo 7.387's
                // OpenGL `sampler2DRect` chroma-scaling shader error on VideoToolbox
                // surfaces (mpv #18903). HDR PQ output is unaffected.
                #[cfg(target_os = "macos")]
                for (key, value) in [
                    ("cscale", "bilinear"),
                    ("tone-mapping", "bt.2390"),
                    ("gamut-mapping-mode", "desaturate"),
                    ("hdr-compute-peak", "no"),
                    ("target-contrast", "inf"),
                ] {
                    let _ = self.set(key, value);
                }
            } else {
                self.connect(&display, false)?;
            }
            self.set("vid", &track)?;
            if changed.is_ok() {
                return Ok(());
            }
        }
        self.convert_dolby_vision()
    }

    /// Convert profile 5 to HDR10 before it is drawn. This needs Vulkan and an
    /// FFmpeg built with libplacebo. If either is missing, mpv drops the filter
    /// and keeps playing, so `wrong_colours` stays true.
    fn convert_dolby_vision(&self) -> Result<()> {
        // The filter reads frames from memory.
        #[cfg(target_os = "linux")]
        self.set("hwdec", "vaapi-copy,nvdec-copy")?;
        #[cfg(not(target_os = "linux"))]
        self.set("hwdec", "videotoolbox-copy")?;
        // The filter forgets how bright the title is.
        let peak = self
            .get("video-params/sig-peak")
            .and_then(|v| v.parse::<f64>().ok())
            .filter(|v| *v > 1.)
            .map_or(String::new(), |v| format!(",format=sig-peak={v:.3}"));
        self.set(
            "vf",
            &format!(
                "lavfi=[libplacebo=colorspace=bt2020nc:color_primaries=bt2020:color_trc=smpte2084:range=tv:format=yuv420p10le]{peak}"
            ),
        )
    }

    /// Send an HDR title to a display with headroom as BT.2100 PQ. Everything
    /// else keeps the SDR target. mpv maps the picture to the peak it is given.
    pub(crate) fn fit_display(&self, peak: Option<u32>) -> Result<()> {
        let Some(state) = self.renderer.as_ref().map(|r| &r.state) else {
            return Ok(());
        };
        let hdr = matches!(
            self.get("video-params/gamma").as_deref(),
            Some("pq" | "hlg")
        );
        let peak = peak.filter(|_| hdr).unwrap_or(0);
        if state.peak.load(Ordering::Acquire) == peak {
            return Ok(());
        }
        let (nits, primaries, transfer) = if peak == 0 {
            ("100".into(), "bt.709", "bt.1886")
        } else {
            (peak.to_string(), "bt.2020", "pq")
        };
        // Drawing waits, so no frame can mix the two targets.
        state.retargeting.store(true, Ordering::Release);
        let changed = self
            .set("target-peak", &nits)
            .and_then(|()| self.set("target-prim", primaries))
            .and_then(|()| self.set("target-trc", transfer));
        if changed.is_ok() {
            state.peak.store(peak, Ordering::Release);
        }
        state.pending.store(true, Ordering::Release);
        state.retargeting.store(false, Ordering::Release);
        changed
    }

    /// What the embedded picture is drawn for. mpv reports no target of its own.
    pub(super) fn drawn_transfer(&self) -> Option<&'static str> {
        let peak = self.renderer.as_ref()?.state.peak.load(Ordering::Acquire);
        Some(if peak == 0 { "bt.1886" } else { "pq" })
    }

    pub(crate) fn frames(&self) -> Option<u64> {
        self.renderer
            .as_ref()
            .map(|r| r.state.frames.load(Ordering::Acquire))
    }
}

impl Drop for Connection {
    fn drop(&mut self) {
        let (reply, freed) = mpsc::channel();
        if self.display.send(Request::Detach(reply)).is_ok() {
            let _ = freed.recv();
        }
    }
}

pub(crate) struct Renderer {
    // Drop the render context before disconnecting a waiting player.
    native: Option<PlaybackSurface>,
    requests: Receiver<Request>,
}

pub(crate) fn channel() -> (Sender<Request>, Renderer) {
    let (tx, requests) = mpsc::channel();
    (
        tx,
        Renderer {
            native: None,
            requests,
        },
    )
}

impl Session {
    pub(crate) fn drain_renderer(&mut self) {
        if let Ok(Some(surface)) = self.surface() {
            surface.needs_draw([0, 0]);
        }
    }

    /// Keep draining requests after Stop, including while the window is hidden.
    fn surface(&mut self) -> Result<Option<&mut PlaybackSurface>> {
        let renderer = self.renderer.as_mut().context("Video window closed")?;
        while let Ok(request) = renderer.requests.try_recv() {
            match request {
                Request::Attach(handle, modern, reply) => {
                    let result = PlaybackSurface::new(handle as Handle, modern);
                    let _ = reply.send(result.map(|video| {
                        let state = video.state.clone();
                        renderer.native = Some(video);
                        state
                    }));
                }
                Request::Detach(reply) => {
                    renderer.native = None;
                    let _ = reply.send(());
                }
            }
        }
        Ok(renderer.native.as_mut())
    }

    /// Draw the first row at the top, as a GTK texture expects.
    #[cfg(target_os = "linux")]
    pub fn render_gtk(&mut self, framebuffer: i32, format: u32, size: [i32; 2]) -> Result<()> {
        if let Some(surface) = self.surface()? {
            surface.draw(framebuffer, format, false, size)?;
        }
        Ok(())
    }

    #[cfg(target_os = "linux")]
    pub fn gtk_frame_due(&mut self, size: [i32; 2]) -> Result<bool> {
        Ok(self
            .surface()?
            .is_some_and(|surface| surface.needs_draw(size)))
    }

    /// Whether the frames now use the BT.2100 PQ target. Tag the surface to match.
    pub fn hdr(&self) -> bool {
        self.renderer
            .as_ref()
            .and_then(|r| r.native.as_ref())
            .is_some_and(|surface| surface.state.peak.load(Ordering::Acquire) != 0)
    }

    #[cfg(target_os = "macos")]
    pub fn native_frame_due(&mut self, force: bool, size: [i32; 2]) -> Result<bool> {
        Ok(size.iter().all(|&n| n > 0)
            && self
                .surface()?
                .is_some_and(|s| s.needs_draw(size) || force && s.size != [0, 0] && !s.busy()))
    }

    /// Draw into the caller's current context. Returns whether the frame is HDR.
    #[cfg(target_os = "macos")]
    pub fn render_native(
        &mut self,
        framebuffer: i32,
        format: u32,
        flip: bool,
        size: [i32; 2],
    ) -> Result<Option<bool>> {
        let Some(surface) = self.surface()? else {
            return Ok(None);
        };
        surface.draw(framebuffer, format, flip, size)?;
        Ok(Some(self.hdr()))
    }
}

// mpv/render.h and mpv/render_gl.h. All parameter storage lives through
// the synchronous call. The library itself stays loaded in API.
#[repr(C)]
struct Param(i32, Handle);
#[repr(C)]
#[derive(Default)]
struct FrameInfo {
    flags: u64,
    target_time: i64,
}
#[repr(C)]
struct Init(
    unsafe extern "C" fn(Handle, *const c_char) -> Handle,
    Handle,
);
type Render = unsafe extern "C" fn(Handle, *mut Param) -> i32;

unsafe extern "C" fn symbol(_: Handle, name: *const c_char) -> Handle {
    unsafe extern "C" {
        fn dlsym(handle: Handle, name: *const c_char) -> Handle;
    }
    // Darwin RTLD_DEFAULT searches the OpenGL framework loaded by the window.
    let default = if cfg!(target_os = "macos") {
        -2isize as Handle
    } else {
        ptr::null_mut()
    };
    unsafe { dlsym(default, name) }
}

struct PlaybackSurface {
    handle: Handle,
    size: [i32; 2],
    state: Arc<SurfaceState>,
    info: unsafe extern "C" fn(Handle, Param) -> i32,
    update: unsafe extern "C" fn(Handle) -> u64,
    render: Render,
    free: unsafe extern "C" fn(Handle),
}

impl PlaybackSurface {
    fn new(player: Handle, modern: bool) -> Result<Self> {
        let lib = &API.as_ref().map_err(|e| anyhow!("{e}"))?._library;
        let mut handle = ptr::null_mut();
        let mut init = Init(symbol, ptr::null_mut());
        // The worker queries vo-passes; libmpv services that request on the
        // render thread, even when paused. Never wait for the worker here.
        let mut advanced = 1i32;
        let mut params = [
            Param(1, c"opengl".as_ptr().cast_mut().cast()),
            Param(2, ptr::from_mut(&mut init).cast()),
            Param(10, ptr::from_mut(&mut advanced).cast()),
            // Older versions ignore this and always use "gpu".
            Param(
                23,
                if modern { c"gpu-next" } else { c"gpu" }
                    .as_ptr()
                    .cast_mut()
                    .cast(),
            ),
            Param(0, ptr::null_mut()),
        ];
        unsafe extern "C" fn wake(ptr: Handle) {
            // PlaybackSurface holds the Arc until render_context_free returns.
            unsafe { &*ptr.cast::<SurfaceState>() }
                .pending
                .store(true, Ordering::Release);
        }
        // SAFETY: attach, render and teardown all run with the same current context.
        unsafe {
            let address = symbol(ptr::null_mut(), c"glGetIntegerv".as_ptr());
            ensure!(!address.is_null(), "Cannot inspect the OpenGL context");
            let get: unsafe extern "C" fn(u32, *mut i32) = std::mem::transmute(address);
            let (mut major, mut minor) = (0, 0);
            get(glow::MAJOR_VERSION, &mut major);
            get(glow::MINOR_VERSION, &mut minor);
            let address = symbol(ptr::null_mut(), c"glGetString".as_ptr());
            let renderer = if address.is_null() {
                None
            } else {
                let get: unsafe extern "C" fn(u32) -> *const c_char = std::mem::transmute(address);
                let name = get(glow::RENDERER);
                (!name.is_null()).then(|| CStr::from_ptr(name).to_string_lossy())
            };
            if std::env::var_os("SHELFSKIP_VIDEO_DIAGNOSTICS").is_some() {
                eprintln!(
                    "Shelfskip OpenGL: {} ({major}.{minor})",
                    renderer.as_deref().unwrap_or("Unknown renderer")
                );
            }
            let state = Arc::new(SurfaceState {
                pending: AtomicBool::new(true),
                peak: AtomicU32::new(0),
                retargeting: AtomicBool::new(false),
                frames: AtomicU64::new(0),
                compute: (major, minor) >= (4, 3),
                modern,
                software: renderer.is_some_and(|renderer| {
                    let name = renderer.to_ascii_lowercase();
                    [
                        "llvmpipe",
                        "softpipe",
                        "swrast",
                        "software rasterizer",
                        "swiftshader",
                        "apple software renderer",
                        "genericfloat",
                    ]
                    .into_iter()
                    .any(|driver| name.contains(driver))
                }),
            });
            let create = lib.get::<unsafe extern "C" fn(*mut Handle, Handle, *mut Param) -> i32>(
                b"mpv_render_context_create",
            )?;
            let callback = lib
                .get::<unsafe extern "C" fn(Handle, unsafe extern "C" fn(Handle), Handle)>(
                    b"mpv_render_context_set_update_callback",
                )?;
            let info = *lib.get(b"mpv_render_context_get_info")?;
            let update = *lib.get(b"mpv_render_context_update")?;
            let render = *lib.get(b"mpv_render_context_render")?;
            let free = *lib.get(b"mpv_render_context_free")?;
            let code = create(&mut handle, player, params.as_mut_ptr());
            ensure!(code >= 0, "Cannot initialise embedded playback ({code})");
            callback(handle, wake, Arc::as_ptr(&state).cast_mut().cast());
            Ok(Self {
                handle,
                size: [0, 0],
                state,
                info,
                update,
                render,
                free,
            })
        }
    }

    fn busy(&self) -> bool {
        self.state.retargeting.load(Ordering::Acquire)
    }

    fn needs_draw(&self, size: [i32; 2]) -> bool {
        if self.busy() {
            return false;
        }
        // Wait for mpv's first frame, even if the drawable has just resized.
        self.state.pending.swap(false, Ordering::AcqRel)
            && unsafe { (self.update)(self.handle) } & 1 != 0
            || self.size != [0, 0] && self.size != size
    }

    fn draw(&mut self, fbo: i32, format: u32, flip: bool, [w, h]: [i32; 2]) -> Result<()> {
        // A GLArea expose can draw an empty buffer before mpv has any video.
        // Only a successful draw of an actual new frame arms the journal.
        let mut frame = FrameInfo::default();
        let next = Param(11, ptr::from_mut(&mut frame).cast());
        let code = unsafe { (self.info)(self.handle, next) };
        ensure!(code >= 0, "Cannot inspect the next video frame ({code})");
        let mut target = [fbo.max(0), w, h, format as i32];
        let mut flip = i32::from(flip);
        let mut skip = i32::from(fbo < 0);
        // mpv dithers to eight bits unless told the target holds more.
        let mut depth = match format {
            glow::RGBA16F => 16,
            glow::RGB10_A2 => 10,
            _ => 8,
        };
        let mut block = 0i32;
        let mut params = [
            Param(3, target.as_mut_ptr().cast()),
            Param(4, ptr::from_mut(&mut flip).cast()),
            Param(5, ptr::from_mut(&mut depth).cast()),
            Param(12, ptr::from_mut(&mut block).cast()),
            Param(13, ptr::from_mut(&mut skip).cast()),
            Param(0, ptr::null_mut()),
        ];
        let code = unsafe { (self.render)(self.handle, params.as_mut_ptr()) };
        ensure!(code >= 0, "Cannot draw video ({code})");
        // PRESENT, excluding REDRAW and REPEAT. Resizing or repainting a
        // paused video must not count as presenting more video frames.
        if frame.flags & 0b111 == 1 {
            self.state.frames.fetch_add(1, Ordering::Release);
        }
        self.size = [w, h];
        Ok(())
    }
}

impl Drop for PlaybackSurface {
    fn drop(&mut self) {
        unsafe { (self.free)(self.handle) }
    }
}
