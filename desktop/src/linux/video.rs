//! Draws the video into textures that GTK can show in either window.
use super::*;
use glow::HasContext;
use shelfskip_desktop::session::Session;

// Calling one function directly keeps libGL loaded for the lookups below and
// for mpv's own.
#[link(name = "GL")]
unsafe extern "C" {
    fn glFlush();
}

struct Slot {
    texture: glow::Texture,
    frame: glow::Framebuffer,
    size: [i32; 2],
    hdr: bool,
    // GTK waits for this before it reads the picture.
    drawn: Option<glow::Fence>,
    shown: bool,
}

/// mpv keeps this context from the first title to the last, so moving the
/// picture to another window never restarts playback.
pub(super) struct Video {
    context: Option<(gdk::GLContext, glow::Context)>,
    slots: Vec<Slot>,
    release: mpsc::Sender<glow::Texture>,
    released: mpsc::Receiver<glow::Texture>,
}

impl Video {
    pub fn new() -> Self {
        let (release, released) = mpsc::channel();
        Self {
            context: None,
            slots: Vec::new(),
            release,
            released,
        }
    }

    /// mpv creates, draws and frees its renderer in the current context.
    pub fn current(&mut self, display: &gdk::Display) -> Result<()> {
        if self.context.is_none() {
            let context = display.create_gl_context()?;
            context.set_allowed_apis(gdk::GLAPI::GL);
            context.realize()?;
            context.make_current();
            unsafe extern "C" {
                fn dlsym(
                    library: *mut std::ffi::c_void,
                    name: *const std::ffi::c_char,
                ) -> *const std::ffi::c_void;
            }
            // SAFETY: the context above is current, and libGL stays linked.
            let gl = unsafe {
                glow::Context::from_loader_function_cstr(|name| {
                    dlsym(std::ptr::null_mut(), name.as_ptr())
                })
            };
            self.context = Some((context, gl));
        }
        self.context.as_ref().unwrap().0.make_current();
        Ok(())
    }

    /// Call `current` first.
    pub fn draw(&mut self, session: &mut Session, size: [i32; 2]) -> Result<gdk::Texture> {
        let (context, gl) = self.context.as_ref().context("No OpenGL context")?;
        let hdr = session.hdr();
        for texture in self.released.try_iter() {
            if let Some(slot) = self.slots.iter_mut().find(|s| s.texture == texture) {
                slot.shown = false;
            }
        }
        // SAFETY: every name below was made in this context, which is current.
        unsafe {
            self.slots.retain(|s| {
                let keep = s.shown || s.size == size && s.hdr == hdr;
                if !keep {
                    s.delete(gl);
                }
                keep
            });
            let index = match self.slots.iter().position(|s| !s.shown) {
                Some(index) => index,
                None => {
                    self.slots.push(Slot::new(gl, size, hdr)?);
                    self.slots.len() - 1
                }
            };
            let slot = &mut self.slots[index];
            if let Some(fence) = slot.drawn.take() {
                gl.delete_sync(fence);
            }
            session.render_gtk(slot.frame.0.get() as i32, format(hdr), size)?;
            let fence = gl
                .fence_sync(glow::SYNC_GPU_COMMANDS_COMPLETE, 0)
                .map_err(anyhow::Error::msg)?;
            glFlush();
            slot.drawn = Some(fence);
            slot.shown = true;
            let (release, texture) = (self.release.clone(), slot.texture);
            let mut builder = gdk::GLTextureBuilder::new()
                .set_context(Some(context))
                .set_id(texture.0.get())
                .set_width(size[0])
                .set_height(size[1])
                .set_sync(Some(fence.0.cast_const().cast()));
            if hdr {
                builder = builder
                    .set_format(gdk::MemoryFormat::R16g16b16a16FloatPremultiplied)
                    .set_color_state(&gdk::ColorState::rec2100_pq());
            }
            Ok(builder.build_with_release_func(move || {
                let _ = release.send(texture);
            }))
        }
    }
}

fn format(hdr: bool) -> u32 {
    if hdr { glow::RGBA16F } else { glow::RGBA8 }
}

impl Slot {
    unsafe fn new(gl: &glow::Context, size: [i32; 2], hdr: bool) -> Result<Self> {
        unsafe {
            let texture = gl.create_texture().map_err(anyhow::Error::msg)?;
            gl.bind_texture(glow::TEXTURE_2D, Some(texture));
            for name in [glow::TEXTURE_MIN_FILTER, glow::TEXTURE_MAG_FILTER] {
                gl.tex_parameter_i32(glow::TEXTURE_2D, name, glow::LINEAR as i32);
            }
            for name in [glow::TEXTURE_WRAP_S, glow::TEXTURE_WRAP_T] {
                gl.tex_parameter_i32(glow::TEXTURE_2D, name, glow::CLAMP_TO_EDGE as i32);
            }
            gl.tex_storage_2d(glow::TEXTURE_2D, 1, format(hdr), size[0], size[1]);
            gl.bind_texture(glow::TEXTURE_2D, None);
            let frame = gl.create_framebuffer().map_err(anyhow::Error::msg)?;
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(frame));
            gl.framebuffer_texture_2d(
                glow::FRAMEBUFFER,
                glow::COLOR_ATTACHMENT0,
                glow::TEXTURE_2D,
                Some(texture),
                0,
            );
            let status = gl.check_framebuffer_status(glow::FRAMEBUFFER);
            gl.bind_framebuffer(glow::FRAMEBUFFER, None);
            let slot = Self {
                texture,
                frame,
                size,
                hdr,
                drawn: None,
                shown: false,
            };
            if status != glow::FRAMEBUFFER_COMPLETE {
                slot.delete(gl);
                anyhow::bail!("Cannot draw video at this size");
            }
            Ok(slot)
        }
    }

    unsafe fn delete(&self, gl: &glow::Context) {
        unsafe {
            if let Some(fence) = self.drawn {
                gl.delete_sync(fence);
            }
            gl.delete_framebuffer(self.frame);
            gl.delete_texture(self.texture);
        }
    }
}
