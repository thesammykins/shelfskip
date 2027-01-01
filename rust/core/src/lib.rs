//! Shelfskip catalogue and session rules. No player, graphics or OS dependencies.
#![forbid(unsafe_code)]

mod artwork;
mod cache;
#[cfg(feature = "cast")]
pub mod cast;
mod catalog;
mod collections;
pub mod conversion;
mod downloads;
mod identity;
mod jellyfin;
mod jellyfin_split;
mod library;
mod live;
pub mod party;
mod playback;
mod playlists;
mod plex;
mod progress;
mod sami;
mod stremio_subtitles;

pub use artwork::{
    Artwork, ArtworkPolicy, Image, SavedArtwork, artwork_bytes, artwork_width, clear_artwork,
};
pub use cache::{Catalog, Content, Read, RefusalReporter, Response};
pub use catalog::*;
pub use downloads::{CopyState, Download, Downloads, Plan, Transfers};
pub use identity::{Device, RequestError, Server, atomic_write};
pub use jellyfin::QuickConnect;
pub use library::{LibraryFilter, LibraryFilters};
pub use live::{
    Booking, Channel, GuideWindow, LiveBuffer, Programme, RecordOutcome, RecordingOptions,
    RecordingRule, SavedRecording,
};
pub use playback::*;
pub use playlists::PlaylistEntry;
mod online_subtitles;
pub use online_subtitles::OnlineSubtitle;
pub use plex::{DescribeMatch, HomeUser, PlexLink, PlexServer, plex_probe_plan, plex_server_groups};
pub use progress::{Journal, PlexFinishAction, Report, plex_finish_action};
pub use shelfskip_profiles as profiles;
pub use shelfskip_syncplay as syncplay;
