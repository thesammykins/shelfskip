//! mpv owns presentation, including tone mapping. The app owns the child
//! surface and keeps all keyboard focus, including when the pointer is over it.
use anyhow::Result;
#[cfg(not(target_os = "macos"))]
use eframe::egui::Rect;
use raw_window_handle::RawWindowHandle;

pub struct Surface {
    pub id: Option<i64>,
    #[cfg(not(target_os = "macos"))]
    bounds: Option<[i32; 4]>,
    #[cfg(target_os = "linux")]
    display: x11rb::rust_connection::RustConnection,
    #[cfg(target_os = "linux")]
    protected: Vec<usize>,
}

#[cfg(not(target_os = "macos"))]
impl Surface {
    pub fn position(&mut self, rect: Option<Rect>, scale: f32) -> Result<()> {
        let bounds = rect.map(|r| {
            [r.left(), r.top(), r.width(), r.height()].map(|v| (v * scale).round() as i32)
        });
        if self.bounds != bounds {
            self.place(bounds)?;
            self.bounds = bounds;
        }
        Ok(())
    }
}

#[cfg(target_os = "linux")]
mod linux {
    use super::*;
    use x11rb::{
        connection::Connection,
        protocol::{
            shape::{ConnectionExt as _, SK, SO},
            xproto::*,
        },
    };

    impl Surface {
        pub fn new(parent: RawWindowHandle) -> Result<Self> {
            let parent = match parent {
                RawWindowHandle::Xlib(h) => h.window as u32,
                RawWindowHandle::Xcb(h) => h.window.get(),
                _ => anyhow::bail!("Use an X11 or XWayland session"),
            };
            let (display, _) = x11rb::connect(None)?;
            let id = display.generate_id()?;
            display
                .create_window(
                    0,
                    id,
                    parent,
                    0,
                    0,
                    640,
                    360,
                    0,
                    WindowClass::INPUT_OUTPUT,
                    0,
                    &CreateWindowAux::new().background_pixel(0),
                )?
                .check()?;
            display
                .shape_rectangles(SO::SET, SK::INPUT, ClipOrdering::UNSORTED, id, 0, 0, &[])?
                .check()?;
            let start = display.setup().min_keycode;
            let map = display
                .get_keyboard_mapping(start, display.setup().max_keycode - start + 1)?
                .reply()?;
            let protected = map
                .keysyms
                .chunks(map.keysyms_per_keycode as usize)
                .enumerate()
                .filter(|(_, syms)| syms.iter().any(|s| matches!(*s, 0x71 | 0x77 | 0x75)))
                .map(|(i, _)| i + start as usize)
                .collect();
            Ok(Self {
                display,
                protected,
                id: Some(id.into()),
                bounds: None,
            })
        }

        // A key held in another app can arrive as an initial keydown after
        // Alt-Tab. Require a physical neutral sample before accepting one.
        pub fn neutral(&self) -> bool {
            let Ok(query) = self.display.query_keymap() else {
                return false;
            };
            query.reply().is_ok_and(|m| {
                self.protected
                    .iter()
                    .all(|&i| m.keys[i / 8] & (1 << (i % 8)) == 0)
            })
        }

        pub(super) fn place(&self, bounds: Option<[i32; 4]>) -> Result<()> {
            let id = self.id.unwrap() as u32;
            if let Some([x, y, w, h]) = bounds {
                self.display.configure_window(
                    id,
                    &ConfigureWindowAux::new()
                        .x(x)
                        .y(y)
                        .width(w.max(1) as u32)
                        .height(h.max(1) as u32),
                )?;
                if self.bounds.is_none() {
                    self.display.map_window(id)?;
                }
            } else {
                self.display.unmap_window(id)?;
            }
            self.display.flush()?;
            Ok(())
        }
    }
}

#[cfg(target_os = "windows")]
impl Surface {
    pub fn new(parent: RawWindowHandle) -> Result<Self> {
        use windows_sys::Win32::UI::WindowsAndMessaging::*;
        let RawWindowHandle::Win32(h) = parent else {
            anyhow::bail!("Expected a Win32 window")
        };
        // The parent owns this child and destroys it after App::on_exit.
        let window = unsafe {
            CreateWindowExW(
                0,
                windows_sys::w!("STATIC"),
                std::ptr::null(),
                WS_CHILD | WS_DISABLED | WS_CLIPCHILDREN | WS_CLIPSIBLINGS,
                0,
                0,
                640,
                360,
                h.hwnd.get() as _,
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                std::ptr::null(),
            )
        };
        anyhow::ensure!(!window.is_null(), "Could not create a video surface");
        Ok(Self {
            id: Some(window as u32 as i64),
            bounds: None,
        })
    }
    pub fn neutral(&self) -> bool {
        use windows_sys::Win32::UI::Input::KeyboardAndMouse::GetAsyncKeyState;
        b"QWU"
            .iter()
            .all(|&k| unsafe { GetAsyncKeyState(k.into()) } >= 0)
    }
    fn place(&self, bounds: Option<[i32; 4]>) -> Result<()> {
        use windows_sys::Win32::UI::WindowsAndMessaging::*;
        let id = self.id.unwrap() as _;
        unsafe {
            if let Some([x, y, w, h]) = bounds {
                SetWindowPos(id, HWND_TOP, x, y, w, h, SWP_NOACTIVATE | SWP_SHOWWINDOW);
            } else {
                ShowWindow(id, SW_HIDE);
            }
        }
        Ok(())
    }
}

#[cfg(target_os = "macos")]
impl Surface {
    // Cocoa uses libmpv's render API in the host GL context, without --wid.
    pub fn new(_: RawWindowHandle) -> Result<Self> {
        Ok(Self { id: None })
    }

    pub fn key_down(code: u16) -> bool {
        #[link(name = "CoreGraphics", kind = "framework")]
        unsafe extern "C" {
            fn CGEventSourceKeyState(state: i32, key: u16) -> bool;
        }
        // Combined session state, including keys held before focus changed.
        unsafe { CGEventSourceKeyState(0, code) }
    }

    pub fn neutral(&self) -> bool {
        ![12, 13, 32].into_iter().any(Self::key_down)
    }
}
