//! Desktop playback shared by the application window and the recovery hosts.
//! Keep the native handle and its stream callbacks inside this crate.
mod ffi;
pub mod hold;
pub mod host;
mod mpv;
pub mod session;
mod stream;
pub mod syncplay;
mod vault;

pub use mpv::{Output, mpv_version};

/// Local mpv software gain. A Cast receiver's volume is always 0–100.
pub const MAX_VOLUME: u8 = 120;
