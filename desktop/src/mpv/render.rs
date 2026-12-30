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
        atomic::{AtomicBool, AtomicU64, Ordering},
        mpsc::{self, Receiver, Sender},
    },
};

pub(crate) fn preload() {
    std::sync::LazyLock::force(&API);
}

pub(crate) enum Request {
    Attach(usize, Sender<Result<Arc<SurfaceState>>>),
    Detach(Sender<()>),
}

pub(crate) struct SurfaceState {
    frames: AtomicU64,
    pending: AtomicBool,
    compute: bool,
    #[cfg(target_os = "linux")]
    software: bool,
}

pub(super) struct Connection {
    display: Sender<Request>,
    state: Arc<SurfaceState>,
}

impl Player {
    pub(crate) fn attach(&mut self, display: &Sender<Request>) -> Result<()> {
        let (reply, ready) = mpsc::channel();
        // The worker keeps the handle alive until the GL thread acknowledges
        // creation and, on stop, destruction. No libmpv calls while waiting.
        display
            .send(Request::Attach(self.handle.as_ptr() as usize, reply))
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

    #[cfg(target_os = "linux")]
    pub(super) fn software_rendering(&self) -> bool {
        self.renderer.as_ref().is_some_and(|r| r.state.software)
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
                Request::Attach(handle, reply) => {
                    let result = PlaybackSurface::new(handle as Handle);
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

    /// GtkGLArea supplies its own framebuffer, which can change between draws.
    #[cfg(target_os = "linux")]
    pub fn render_gtk(&mut self, width: i32, height: i32) -> Result<()> {
        #[link(name = "GL")]
        unsafe extern "C" {
            fn glGetIntegerv(name: u32, value: *mut i32);
        }
        if let Some(surface) = self.surface()?
            && width > 0
            && height > 0
        {
            let mut target = 0;
            unsafe { glGetIntegerv(glow::DRAW_FRAMEBUFFER_BINDING, &mut target) };
            surface.draw(target, [width, height])?;
        }
        Ok(())
    }

    #[cfg(target_os = "linux")]
    pub fn gtk_frame_due(&mut self, size: [i32; 2]) -> Result<bool> {
        Ok(self
            .surface()?
            .is_some_and(|surface| surface.needs_draw(size)))
    }

    /// The AppKit display tick owns the current context and its drawable.
    #[cfg(target_os = "macos")]
    pub fn render_native(&mut self, width: i32, height: i32) -> Result<bool> {
        let Some(surface) = self.surface()? else {
            return Ok(false);
        };
        if !surface.needs_draw([width, height]) || width <= 0 || height <= 0 {
            return Ok(false);
        }
        surface.draw(0, [width, height])?;
        Ok(true)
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
    fn new(player: Handle) -> Result<Self> {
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
                frames: AtomicU64::new(0),
                compute: (major, minor) >= (4, 3),
                #[cfg(target_os = "linux")]
                software: renderer.is_some_and(|renderer| {
                    let name = renderer.to_ascii_lowercase();
                    [
                        "llvmpipe",
                        "softpipe",
                        "swrast",
                        "software rasterizer",
                        "swiftshader",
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

    fn needs_draw(&self, size: [i32; 2]) -> bool {
        // Wait for mpv's first frame, even if the drawable has just resized.
        self.state.pending.swap(false, Ordering::AcqRel)
            && unsafe { (self.update)(self.handle) } & 1 != 0
            || self.size != [0, 0] && self.size != size
    }

    fn draw(&mut self, fbo: i32, [w, h]: [i32; 2]) -> Result<()> {
        // A GLArea expose can draw an empty buffer before mpv has any video.
        // Only a successful draw of an actual new frame arms the journal.
        let mut frame = FrameInfo::default();
        let next = Param(11, ptr::from_mut(&mut frame).cast());
        let code = unsafe { (self.info)(self.handle, next) };
        ensure!(code >= 0, "Cannot inspect the next video frame ({code})");
        let mut target = [fbo, w, h, if fbo == 0 { 0 } else { glow::RGBA8 as i32 }];
        let mut flip = 1i32;
        let mut block = 0i32;
        let mut params = [
            Param(3, target.as_mut_ptr().cast()),
            Param(4, ptr::from_mut(&mut flip).cast()),
            Param(12, ptr::from_mut(&mut block).cast()),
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
