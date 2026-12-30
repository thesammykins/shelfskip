//! Shelfskip catalogue and session rules. No player, graphics or OS dependencies.
#![forbid(unsafe_code)]

mod artwork;
mod cache;
#[cfg(feature = "cast")]
pub mod cast;
mod catalog;
mod downloads;
mod identity;
mod jellyfin;
mod live;
pub mod party;
mod playback;
mod plex;
mod progress;

pub use artwork::{Artwork, artwork_width};
pub use cache::{Catalog, Content, Read, Response};
pub use catalog::*;
pub use downloads::{CopyState, Download, Downloads, Plan, Transfers};
pub use identity::{Device, RequestError, Server, atomic_write};
pub use jellyfin::QuickConnect;
pub use live::{Booking, Channel, Programme};
pub use playback::*;
pub use plex::{HomeUser, PlexLink, PlexServer, plex_probe_plan, plex_server_groups};
pub use progress::{Journal, PlexFinishAction, Report, plex_finish_action};
pub use shelfskip_profiles as profiles;
pub use shelfskip_syncplay as syncplay;
