//! Keep the OS title-bar behaviours even though the search field sits in the frame.
use anyhow::{Result, ensure};
use eframe::egui::{Rect, pos2};
use raw_window_handle::RawWindowHandle;
use std::cell::Cell;
use windows_sys::Win32::{
    Foundation::{HWND, LPARAM, LRESULT, POINT, RECT, WPARAM},
    Graphics::Gdi::*,
    UI::{Input::KeyboardAndMouse::GetAsyncKeyState, Shell::*, WindowsAndMessaging::*},
};

thread_local! {
    // Winit dispatches messages and paints the main window on one thread.
    static CAPTION: Cell<(f32, Rect, Rect)> = const { Cell::new((1., Rect::NOTHING, Rect::NOTHING)) };
    // egui exposes only the final modifier state for a frame. Remember a
    // chord even if both edges arrived between two paints.
    static INTERRUPTED: Cell<bool> = const { Cell::new(false) };
}

unsafe extern "system" fn frame(
    hwnd: HWND,
    msg: u32,
    wp: WPARAM,
    lp: LPARAM,
    id: usize,
    _: usize,
) -> LRESULT {
    // SAFETY: SetWindowSubclass installs this only on our main window. Keep no
    // reference to the application, including during a reentrant move or resize.
    unsafe {
        if msg == WM_NCDESTROY {
            RemoveWindowSubclass(hwnd, Some(frame), id);
        } else if msg == WM_KILLFOCUS
            || (matches!(msg, WM_KEYDOWN | WM_SYSKEYDOWN) && !b"QWU".contains(&(wp as u8)))
        {
            INTERRUPTED.set(true);
        } else if msg == WM_NCHITTEST {
            let (scale, title, max) = CAPTION.get();
            let mut point = POINT {
                x: lp as i16 as i32,
                y: (lp >> 16) as i16 as i32,
            };
            let mut bounds = RECT::default();
            if ScreenToClient(hwnd, &mut point) != 0 && GetClientRect(hwnd, &mut bounds) != 0 {
                let at = pos2(point.x as f32 / scale, point.y as f32 / scale);
                if max.is_positive() && IsZoomed(hwnd) == 0 {
                    let right = (bounds.right - point.x) as f32 / scale;
                    let bottom = (bounds.bottom - point.y) as f32 / scale;
                    let hit = match (at.x < 5., right < 5., at.y < 5., bottom < 5.) {
                        (true, _, true, _) => HTTOPLEFT,
                        (true, _, _, true) => HTBOTTOMLEFT,
                        (_, true, true, _) => HTTOPRIGHT,
                        (_, true, _, true) => HTBOTTOMRIGHT,
                        (true, ..) => HTLEFT,
                        (_, true, ..) => HTRIGHT,
                        (_, _, true, _) => HTTOP,
                        (_, _, _, true) => HTBOTTOM,
                        _ => HTCLIENT,
                    };
                    if hit != HTCLIENT {
                        return hit as _;
                    }
                }
                if max.contains(at) {
                    return HTMAXBUTTON as _;
                }
                if title.contains(at) {
                    return HTCAPTION as _;
                }
            }
        }
        DefSubclassProc(hwnd, msg, wp, lp)
    }
}

pub fn install(raw: RawWindowHandle) -> Result<()> {
    let RawWindowHandle::Win32(handle) = raw else {
        anyhow::bail!("Expected a Windows window")
    };
    let ok = unsafe { SetWindowSubclass(handle.hwnd.get() as _, Some(frame), 1, 0) };
    ensure!(ok != 0, "Could not install the title bar");
    Ok(())
}

pub fn caption(scale: f32, drag: Rect, maximize: Rect) {
    CAPTION.set((scale, drag, maximize));
}

// Keep the OS restore rectangle, not the maximized or fullscreen client size.
#[derive(serde::Serialize, serde::Deserialize)]
pub struct Placement {
    normal: [i32; 4],
    maximized: bool,
}

impl Placement {
    pub fn read(raw: RawWindowHandle) -> Option<Self> {
        let RawWindowHandle::Win32(handle) = raw else {
            return None;
        };
        let mut placement = WINDOWPLACEMENT {
            length: size_of::<WINDOWPLACEMENT>() as _,
            ..Default::default()
        };
        if unsafe { GetWindowPlacement(handle.hwnd.get() as _, &mut placement) } == 0
            || placement.showCmd == SW_SHOWMINIMIZED as u32
        {
            return None;
        }
        let RECT {
            left,
            top,
            right,
            bottom,
        } = placement.rcNormalPosition;
        Some(Self {
            normal: [left, top, right, bottom],
            maximized: placement.showCmd == SW_SHOWMAXIMIZED as u32,
        })
    }

    pub fn restore(&self, raw: RawWindowHandle) {
        let RawWindowHandle::Win32(handle) = raw else {
            return;
        };
        let [left, top, right, bottom] = self.normal;
        if !(530..=32768).contains(&right.saturating_sub(left))
            || !(440..=32768).contains(&bottom.saturating_sub(top))
        {
            return;
        }
        let mut rect = RECT {
            left,
            top,
            right,
            bottom,
        };
        unsafe {
            let monitor = MonitorFromRect(&rect, MONITOR_DEFAULTTONULL);
            let mut info = MONITORINFO {
                cbSize: size_of::<MONITORINFO>() as _,
                ..Default::default()
            };
            if monitor.is_null() || GetMonitorInfoW(monitor, &mut info) == 0 {
                return;
            }
            let area = info.rcWork;
            let width = (right - left).min(area.right - area.left);
            let height = (bottom - top).min(area.bottom - area.top);
            rect.left = left.clamp(area.left, area.right - width);
            rect.top = top.clamp(area.top, area.bottom - height);
            rect.right = rect.left + width;
            rect.bottom = rect.top + height;
            let placement = WINDOWPLACEMENT {
                length: size_of::<WINDOWPLACEMENT>() as _,
                showCmd: if self.maximized {
                    SW_SHOWMAXIMIZED
                } else {
                    SW_SHOWNORMAL
                } as u32,
                rcNormalPosition: rect,
                ..Default::default()
            };
            SetWindowPlacement(handle.hwnd.get() as _, &placement);
        }
    }
}

pub fn key_down(key: u8) -> bool {
    unsafe { GetAsyncKeyState(key.into()) < 0 }
}

pub fn hold_interrupted() -> bool {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{VK_LWIN, VK_RWIN};
    INTERRUPTED.replace(false) || key_down(VK_LWIN as u8) || key_down(VK_RWIN as u8)
}

pub fn reduced_motion() -> bool {
    let mut enabled = 1i32;
    unsafe {
        SystemParametersInfoW(SPI_GETCLIENTAREAANIMATION, 0, (&raw mut enabled).cast(), 0);
    }
    enabled == 0
}

// Regions hide controls' footprints without changing mpv's output dimensions.
#[derive(PartialEq)]
pub struct Clip {
    pub visible: [i32; 4],
    pub holes: Vec<[i32; 4]>,
}

pub fn pixels(rect: Rect, output: Rect, scale: f32) -> [i32; 4] {
    let rect = rect.translate(-output.min.to_vec2());
    [rect.left(), rect.top(), rect.right(), rect.bottom()].map(|v| (v * scale).round() as i32)
}

// Paused video has no next frame to repaint the enlarged swapchain. Invalidate
// the player child once mpv reports its new size, not while it is still resizing.
pub fn redraw(child: i64) {
    unsafe {
        RedrawWindow(
            child as _,
            std::ptr::null(),
            std::ptr::null_mut(),
            RDW_INVALIDATE | RDW_ALLCHILDREN,
        );
    }
}

pub fn cutout(child: i64, clip: Option<&Clip>) -> Result<()> {
    unsafe {
        let region = if let Some(clip) = clip {
            let [left, top, right, bottom] = clip.visible;
            let visible = CreateRectRgn(left, top, right, bottom);
            ensure!(!visible.is_null(), "Could not place player controls");
            for &[x1, y1, x2, y2] in &clip.holes {
                let hole = CreateRoundRectRgn(x1, y1, x2 + 1, y2 + 1, 16, 16);
                let combined = CombineRgn(visible, visible, hole, RGN_DIFF);
                DeleteObject(hole);
                if combined == 0 {
                    DeleteObject(visible);
                    anyhow::bail!("Could not place player controls");
                }
            }
            visible
        } else {
            std::ptr::null_mut()
        };
        // On success Windows assumes ownership of the region.
        if SetWindowRgn(child as _, region, 1) == 0 {
            if !region.is_null() {
                DeleteObject(region);
            }
            anyhow::bail!("Could not place the player overlay");
        }
    }
    Ok(())
}
