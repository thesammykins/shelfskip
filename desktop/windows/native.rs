//! Keep the OS title-bar behaviours even though the search field sits in the frame.
use anyhow::{Result, ensure};
use eframe::egui::{Rect, pos2};
use raw_window_handle::RawWindowHandle;
use std::cell::Cell;
use windows_sys::Win32::{
    Foundation::{HWND, LPARAM, LRESULT, POINT, RECT, WPARAM},
    Graphics::Gdi::*,
    System::Threading::GetCurrentThreadId,
    UI::{Input::KeyboardAndMouse::GetAsyncKeyState, Shell::*, WindowsAndMessaging::*},
};

thread_local! {
    // Winit dispatches messages and paints the main window on one thread.
    static CAPTION: Cell<(f32, Rect, Rect, bool)> =
        const { Cell::new((1., Rect::NOTHING, Rect::NOTHING, false)) };
    // egui exposes only the final modifier state for a frame. Remember a
    // chord even if both edges arrived between two paints.
    static INTERRUPTED: Cell<bool> = const { Cell::new(false) };
    static MENU_KEY: Cell<bool> = const { Cell::new(false) };
    static MINIMIZED: Cell<bool> = const { Cell::new(false) };
    static PLAYING: Cell<bool> = const { Cell::new(false) };
    // Width over height of the picture-in-picture video.
    static ASPECT: Cell<f64> = const { Cell::new(16. / 9.) };
}

const TICK: usize = 0x5350;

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
        if msg == WM_SETTINGCHANGE {
            crate::edges::settings_changed();
        }
        // egui 0.32 does not expose the Windows Context Menu key.
        if msg == WM_KEYDOWN
            && wp == windows_sys::Win32::UI::Input::KeyboardAndMouse::VK_APPS as usize
            && lp & (1 << 30) == 0
        {
            MENU_KEY.set(true);
        } else if msg == WM_KILLFOCUS {
            MENU_KEY.set(false);
        }
        if msg == WM_NCDESTROY {
            RemoveWindowSubclass(hwnd, Some(frame), id);
        } else if msg == WM_SIZE && wp == SIZE_MINIMIZED as usize {
            MINIMIZED.set(true);
        } else if msg == WM_TIMER && wp == TICK {
            // Windows stops painting a minimised window, and the app only runs
            // when it paints. Keep picture-in-picture and playback events live.
            if PLAYING.get() && IsIconic(hwnd) != 0 {
                SendMessageW(hwnd, WM_PAINT, 0, 0);
            }
            return 0;
        } else if msg == WM_KILLFOCUS
            || (matches!(msg, WM_KEYDOWN | WM_SYSKEYDOWN) && !b"QWU".contains(&(wp as u8)))
        {
            INTERRUPTED.set(true);
        } else if msg == WM_NCHITTEST {
            let (scale, title, max, resizable) = CAPTION.get();
            let mut point = POINT {
                x: lp as i16 as i32,
                y: (lp >> 16) as i16 as i32,
            };
            let mut bounds = RECT::default();
            if ScreenToClient(hwnd, &mut point) != 0 && GetClientRect(hwnd, &mut bounds) != 0 {
                let at = pos2(point.x as f32 / scale, point.y as f32 / scale);
                if resizable && IsZoomed(hwnd) == 0 {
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
    let timer = unsafe { SetTimer(handle.hwnd.get() as _, TICK, 33, None) };
    ensure!(timer != 0, "Could not start the player timer");
    Ok(())
}

pub fn caption(scale: f32, drag: Rect, maximize: Rect, resizable: bool) {
    CAPTION.set((scale, drag, maximize, resizable));
}

/// Whether the main window was minimised since the last call.
pub fn minimized(playing: bool) -> bool {
    PLAYING.set(playing);
    MINIMIZED.replace(false)
}

fn window(raw: RawWindowHandle) -> Option<HWND> {
    match raw {
        RawWindowHandle::Win32(handle) => Some(handle.hwnd.get() as HWND),
        _ => None,
    }
}

pub fn iconic(raw: RawWindowHandle) -> bool {
    window(raw).is_some_and(|hwnd| unsafe { IsIconic(hwnd) != 0 })
}

/// Moves the video window, with mpv and its swapchain, into another window.
pub fn reparent(child: i64, parent: isize) {
    unsafe {
        SetParent(child as _, parent as _);
    }
}

pub fn handle(raw: RawWindowHandle) -> isize {
    window(raw).map_or(0, |hwnd| hwnd as isize)
}

unsafe extern "system" fn sibling(hwnd: HWND, found: LPARAM) -> i32 {
    // SAFETY: `found` points at the search state for the length of the call.
    unsafe {
        let search = &mut *(found as *mut (HWND, [u16; 64], isize));
        let mut class = [0u16; 64];
        GetClassNameW(hwnd, class.as_mut_ptr(), 64);
        if hwnd != search.0 && class == search.1 && IsWindowVisible(hwnd) != 0 {
            search.2 = hwnd as isize;
            return 0;
        }
    }
    1
}

/// The picture-in-picture window is this thread's other application window.
pub fn pip_window(root: RawWindowHandle) -> Option<isize> {
    let root = window(root)?;
    let mut search = (root, [0u16; 64], 0isize);
    unsafe {
        GetClassNameW(root, search.1.as_mut_ptr(), 64);
        EnumThreadWindows(
            GetCurrentThreadId(),
            Some(sibling),
            (&raw mut search) as LPARAM,
        );
    }
    (search.2 != 0).then_some(search.2)
}

unsafe extern "system" fn keep_aspect(
    hwnd: HWND,
    msg: u32,
    wp: WPARAM,
    lp: LPARAM,
    id: usize,
    _: usize,
) -> LRESULT {
    // SAFETY: installed only on the picture-in-picture window. WM_SIZING passes
    // the proposed window rectangle, which we may edit.
    unsafe {
        if msg == WM_NCDESTROY {
            RemoveWindowSubclass(hwnd, Some(keep_aspect), id);
        } else if msg == WM_SIZING {
            let (mut outer, mut inner) = (RECT::default(), RECT::default());
            GetWindowRect(hwnd, &mut outer);
            GetClientRect(hwnd, &mut inner);
            let dx = outer.right - outer.left - inner.right;
            let dy = outer.bottom - outer.top - inner.bottom;
            let rect = &mut *(lp as *mut RECT);
            let edge = wp as u32;
            if edge == WMSZ_TOP || edge == WMSZ_BOTTOM {
                let height = f64::from(rect.bottom - rect.top - dy);
                rect.right = rect.left + dx + (height * ASPECT.get()).round() as i32;
            } else {
                let width = f64::from(rect.right - rect.left - dx);
                let height = dy + (width / ASPECT.get()).round() as i32;
                if edge == WMSZ_TOPLEFT || edge == WMSZ_TOPRIGHT {
                    rect.top = rect.bottom - height;
                } else {
                    rect.bottom = rect.top + height;
                }
            }
            return 1;
        }
        DefSubclassProc(hwnd, msg, wp, lp)
    }
}

/// Puts a new picture-in-picture window where the last one was, or in the
/// lower right corner of the main window's display.
pub fn place_pip(pip: isize, root: RawWindowHandle, saved: Option<[i32; 4]>, aspect: f64) {
    let Some(root) = window(root) else {
        return;
    };
    let pip = pip as HWND;
    ASPECT.set(aspect);
    unsafe {
        SetWindowSubclass(pip, Some(keep_aspect), 2, 0);
        let saved = saved.filter(|&[left, top, right, bottom]| {
            let rect = RECT {
                left,
                top,
                right,
                bottom,
            };
            !MonitorFromRect(&rect, MONITOR_DEFAULTTONULL).is_null()
        });
        let monitor = MonitorFromWindow(root, MONITOR_DEFAULTTONEAREST);
        let mut info = MONITORINFO {
            cbSize: size_of::<MONITORINFO>() as _,
            ..Default::default()
        };
        let (mut outer, mut inner) = (RECT::default(), RECT::default());
        if GetMonitorInfoW(monitor, &mut info) == 0
            || GetWindowRect(pip, &mut outer) == 0
            || GetClientRect(pip, &mut inner) == 0
        {
            return;
        }
        let dx = outer.right - outer.left - inner.right;
        let dy = outer.bottom - outer.top - inner.bottom;
        let width = saved.map_or(inner.right, |r| r[2] - r[0] - dx);
        let height = (f64::from(width) / aspect).round() as i32;
        let [x, y] = saved.map_or(
            [
                info.rcWork.right - width - dx - 16,
                info.rcWork.bottom - height - dy - 16,
            ],
            |r| [r[0], r[1]],
        );
        SetWindowPos(
            pip,
            HWND_TOPMOST,
            x,
            y,
            width + dx,
            height + dy,
            SWP_NOACTIVATE,
        );
    }
}

pub fn window_rect(hwnd: isize) -> Option<[i32; 4]> {
    let mut r = RECT::default();
    (unsafe { GetWindowRect(hwnd as _, &mut r) } != 0).then_some([r.left, r.top, r.right, r.bottom])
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

pub fn take_menu_key() -> bool {
    MENU_KEY.replace(false)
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
