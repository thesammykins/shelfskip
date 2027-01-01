//! Desktop playback shared by the application window and the recovery hosts.
//! Keep the native handle and its stream callbacks inside this crate.
pub mod actions;
pub mod devices;
mod ffi;
mod hidden_resume;
pub mod hold;
pub mod host;
pub mod library_filters;
mod mpv;
pub mod opening_timing;
pub mod session;
pub mod settings;
mod stream;
pub mod syncplay;
mod track_memory;
pub mod up_next;
mod updates;
mod vault;

pub use mpv::{Output, mpv_version};

pub const DESCRIBE_NOTICE: &str = "Shelfskip looks up your words on Wikipedia, which also sees your IP address, and matches what it finds with Plex. Shelfskip doesn’t keep them.";

/// Local mpv software gain. A Cast receiver's volume is always 0–100.
pub const MAX_VOLUME: u8 = 120;
