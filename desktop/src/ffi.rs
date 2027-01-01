//! All pointers belong to the UI thread. See include/shelfskip.h and bridge.md.
use crate::host::Host;
use std::{
    ffi::{CStr, CString, c_char},
    path::PathBuf,
    ptr,
};

fn returned(text: String) -> *mut c_char {
    CString::new(text).map_or(ptr::null_mut(), CString::into_raw)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn shelfskip_new(
    data: *const c_char,
    cache: *const c_char,
    window: i64,
) -> *mut Host {
    let Some(paths) = directories::ProjectDirs::from("com", "Sammykins", "Shelfskip") else {
        return ptr::null_mut();
    };
    let path = |value: *const c_char, default: &std::path::Path| {
        if value.is_null() {
            Some(default.to_owned())
        } else {
            // The native caller retains each input string until this call returns.
            unsafe { CStr::from_ptr(value) }
                .to_str()
                .ok()
                .map(PathBuf::from)
        }
    };
    let (Some(data), Some(cache)) = (
        path(data, paths.data_local_dir()),
        path(cache, paths.cache_dir()),
    ) else {
        return ptr::null_mut();
    };
    Host::new(data, cache, (window != 0).then_some(window))
        .map_or(ptr::null_mut(), |h| Box::into_raw(Box::new(h)))
}

#[unsafe(no_mangle)]
unsafe extern "C" fn shelfskip_send(host: *mut Host, input: *const c_char) {
    if let Some(h) = unsafe { host.as_mut() }
        && !input.is_null()
    {
        let bytes = unsafe { CStr::from_ptr(input) }.to_bytes();
        h.send(serde_json::from_slice(bytes).unwrap_or_default());
    }
}

#[unsafe(no_mangle)]
unsafe extern "C" fn shelfskip_poll(host: *mut Host) -> *mut c_char {
    unsafe { host.as_mut() }
        .and_then(Host::poll)
        .map_or(ptr::null_mut(), |event| returned(event.to_string()))
}

#[unsafe(no_mangle)]
extern "C" fn shelfskip_check_mpv() -> *mut c_char {
    crate::mpv_version().map_or(ptr::null_mut(), returned)
}

#[unsafe(no_mangle)]
unsafe extern "C" fn shelfskip_free(message: *mut c_char) {
    if !message.is_null() {
        drop(unsafe { CString::from_raw(message) });
    }
}

#[unsafe(no_mangle)]
unsafe extern "C" fn shelfskip_drop(host: *mut Host) {
    if !host.is_null() {
        drop(unsafe { Box::from_raw(host) });
    }
}

/// `force` repaints a picture that has already been drawn, such as on a new surface.
#[cfg(target_os = "macos")]
#[unsafe(no_mangle)]
unsafe extern "C" fn shelfskip_frame_due(
    host: *mut Host,
    force: i32,
    width: i32,
    height: i32,
) -> i32 {
    unsafe { host.as_mut() }
        .and_then(Host::session)
        .and_then(|session| session.native_frame_due(force != 0, [width, height]).ok())
        .map_or(0, i32::from)
}

#[cfg(target_os = "macos")]
#[unsafe(no_mangle)]
unsafe extern "C" fn shelfskip_render(
    host: *mut Host,
    framebuffer: i32,
    format: u32,
    flip: i32,
    width: i32,
    height: i32,
) -> i32 {
    let Some(session) = unsafe { host.as_mut() }.and_then(Host::session) else {
        return 0;
    };
    match session.render_native(framebuffer, format, flip != 0, [width, height]) {
        Ok(None) => 0,
        Ok(Some(hdr)) => 1 + i32::from(hdr),
        Err(_) => -1,
    }
}
