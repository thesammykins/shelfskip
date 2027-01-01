//! Player settings shared by every desktop app. They belong to this computer.
use shelfskip_core::conversion::DownloadQuality;
use std::path::Path;

const FILE: &str = "player.json";
const BUFFERS: [u16; 4] = [250, 500, 1000, 2000];
pub const SKIPS: [u8; 3] = [5, 10, 30];
pub const REWINDS: [u8; 5] = [0, 3, 5, 10, 30];
pub const DOWNLOAD_LIMITS: &[(u16, &str)] = &[
    (0, "No limit"),
    (10, "10 GB"),
    (25, "25 GB"),
    (50, "50 GB"),
    (100, "100 GB"),
    (250, "250 GB"),
    (500, "500 GB"),
    (1000, "1 TB"),
];

/// Audio and subtitle languages offered in library defaults, shared across all desktop apps.
pub const LANGUAGES: &[(&str, &str)] = &[
    ("eng", "English"),
    ("fra", "French"),
    ("deu", "German"),
    ("ita", "Italian"),
    ("spa", "Spanish"),
    ("por", "Portuguese"),
    ("pt-BR", "Português (Brasil)"),
    ("nld", "Dutch"),
    ("swe", "Swedish"),
    ("dan", "Danish"),
    ("nor", "Norwegian"),
    ("fin", "Finnish"),
    ("pol", "Polish"),
    ("ukr", "Ukrainian"),
    ("rus", "Russian"),
    ("ara", "Arabic"),
    ("hin", "Hindi"),
    ("tha", "Thai"),
    ("zho", "Chinese"),
    ("jpn", "Japanese"),
    ("kor", "Korean"),
];

pub const STREMIO_DISCLOSURE: &str = "Stremio receives the IMDb ID and, for series, the season and episode numbers.";
pub const SUBTITLE_WEBSITE_DISCLOSURE: &str = "Opens in your browser and shares the title and any season and episode numbers.";

pub const SUBTITLE_CHOICES: [(&str, &str, &[&str]); 4] = [
    (
        "subtitle_size",
        "Size",
        &["Original", "Small", "Large", "Extra large"],
    ),
    (
        "subtitle_colour",
        "Colour",
        &["Original", "White", "Yellow", "Cyan"],
    ),
    (
        "subtitle_background",
        "Background",
        &["Original", "None", "Translucent", "Black"],
    ),
    (
        "subtitle_position",
        "Position",
        &["Original", "Raised", "Top"],
    ),
];

pub const PICTURE_SIZES: [&str; 3] = ["Fit", "Fill", "Stretch"];
pub const DIALOGUE_LEVELS: [&str; 3] = ["Off", "Low", "High"];
pub const MARKER_MODES: [&str; 3] = ["Manual", "Hidden", "Automatic"];
pub const DEFAULT_SPEEDS: [(u8, &str); 7] = [
    (50, "0.5×"),
    (75, "0.75×"),
    (100, "1×"),
    (110, "1.1×"),
    (125, "1.25×"),
    (150, "1.5×"),
    (200, "2×"),
];

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub enum PictureSize {
    #[default]
    Fit,
    Fill,
    Stretch,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub enum DialogueBoost {
    #[default]
    Off,
    Low,
    High,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub enum MarkerMode {
    #[default]
    Manual,
    Hidden,
    Automatic,
}

impl PictureSize {
    pub(crate) fn apply(self, player: &crate::mpv::Player) -> anyhow::Result<()> {
        player.set(
            "keepaspect",
            if self == Self::Stretch { "no" } else { "yes" },
        )?;
        player.set("panscan", if self == Self::Fill { "1" } else { "0" })
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(default)]
pub struct SubtitleStyle {
    subtitle_size: usize,
    subtitle_colour: usize,
    subtitle_background: usize,
    subtitle_position: usize,
}

impl SubtitleStyle {
    fn valid(self) -> bool {
        self.subtitle_size < 4
            && self.subtitle_colour < 4
            && self.subtitle_background < 4
            && self.subtitle_position < 3
    }

    pub(crate) fn change(&mut self, field: usize, value: usize) {
        match field {
            0 => self.subtitle_size = value,
            1 => self.subtitle_colour = value,
            2 => self.subtitle_background = value,
            3 => self.subtitle_position = value,
            _ => unreachable!(),
        }
    }

    pub(crate) fn scale(self) -> f64 {
        [1., 0.8, 1.25, 1.5][self.subtitle_size]
    }

    pub(crate) fn position(self) -> i16 {
        [100, 85, 0][self.subtitle_position]
    }

    pub(crate) fn paint(self, player: &crate::mpv::Player) -> anyhow::Result<()> {
        let colour = ["#FFFFFF", "#FFFFFF", "#FFFF00", "#00FFFF"][self.subtitle_colour];
        let background =
            ["#AF000000", "#00000000", "#99000000", "#FF000000"][self.subtitle_background];
        player.set("sub-color", colour)?;
        player.set("sub-back-color", background)?;
        player.set(
            "sub-border-style",
            if self.subtitle_background >= 2 {
                "background-box"
            } else {
                "outline-and-shadow"
            },
        )?;
        // Converted text uses these style options. Native ASS and bitmaps keep their colours.
        Ok(())
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Up Next countdown in seconds. Zero turns autoplay off.
    pub next_after: u8,
    /// Hours without input before asking. Zero never asks.
    pub still_watching: u8,
    /// Seconds before idle controls hide. Zero never hides them.
    pub hide_after: u8,
    /// Video held ahead, in units of 1,000,000 bytes.
    pub buffer_mb: u16,
    pub download_limit_gb: u16,
    pub saved_artwork: shelfskip_core::SavedArtwork,
    pub download_quality: DownloadQuality,
    pub skip_back: u8,
    pub skip_forward: u8,
    pub resume_rewind: u8,
    pub picture_size: PictureSize,
    /// Percent of normal speed, for a new solo video.
    pub default_speed: u8,
    pub dialogue_boost: DialogueBoost,
    pub skip_intros: MarkerMode,
    pub skip_credits: MarkerMode,
    #[serde(flatten)]
    pub subtitles: SubtitleStyle,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            next_after: 10,
            still_watching: 2,
            hide_after: 3,
            buffer_mb: 500,
            download_limit_gb: 0,
            saved_artwork: Default::default(),
            download_quality: DownloadQuality::Original,
            skip_back: 10,
            skip_forward: 10,
            resume_rewind: 0,
            picture_size: PictureSize::Fit,
            default_speed: 100,
            dialogue_boost: DialogueBoost::Off,
            skip_intros: MarkerMode::Manual,
            skip_credits: MarkerMode::Manual,
            subtitles: SubtitleStyle::default(),
        }
    }
}

#[derive(serde::Serialize)]
pub(crate) struct Buffer {
    mb: u16,
    holds: String,
}

impl Settings {
    pub(crate) fn read(data: &Path) -> Self {
        let mut saved = std::fs::read(data.join(FILE))
            .ok()
            .and_then(|b| serde_json::from_slice::<Self>(&b).ok())
            .filter(|s| s.valid())
            .unwrap_or_default();
        // The file may come from a computer with more memory.
        saved.buffer_mb = saved.buffer_mb.min(largest());
        saved
    }

    pub(crate) fn change(self, data: &Path, m: &serde_json::Value) -> anyhow::Result<Self> {
        let mut next = serde_json::to_value(self)?;
        for (name, value) in next.as_object_mut().unwrap() {
            if let Some(choice) = m.get(name) {
                *value = choice.clone();
            }
        }
        let next = serde_json::from_value::<Self>(next)
            .ok()
            .filter(|s| s.valid() && s.buffer_mb <= largest())
            .ok_or_else(|| anyhow::anyhow!("Choose a listed value"))?;
        if next != self {
            shelfskip_core::atomic_write(&data.join(FILE), &serde_json::to_vec(&next)?)?;
        }
        Ok(next)
    }

    fn valid(self) -> bool {
        matches!(self.next_after, 0 | 5 | 10 | 20)
            && self.still_watching <= 3
            && matches!(self.hide_after, 0 | 2 | 3 | 5 | 10)
            && BUFFERS.contains(&self.buffer_mb)
            && DEFAULT_SPEEDS
                .iter()
                .any(|&(value, _)| value == self.default_speed)
            && self.subtitles.valid()
            && SKIPS.contains(&self.skip_back)
            && SKIPS.contains(&self.skip_forward)
            && REWINDS.contains(&self.resume_rewind)
            && DOWNLOAD_LIMITS
                .iter()
                .any(|&(gb, _)| gb == self.download_limit_gb)
    }

    pub(crate) fn download_limit(self) -> Option<u64> {
        (self.download_limit_gb != 0).then(|| u64::from(self.download_limit_gb) * 1_000_000_000)
    }

    pub(crate) fn buffer_bytes(self) -> String {
        (u64::from(self.buffer_mb) * 1_000_000).to_string()
    }
}

/// The sizes this computer can spare, each with an example of what it holds.
pub(crate) fn buffers() -> Vec<Buffer> {
    let most = largest();
    BUFFERS
        .into_iter()
        .filter(|&mb| mb <= most)
        .map(|mb| {
            let at = |mbps: u32| time(u32::from(mb) * 8 / mbps);
            Buffer {
                mb,
                holds: format!(
                    "About {} at 20 Mbps, or {} of 4K at 80 Mbps",
                    at(20),
                    at(80)
                ),
            }
        })
        .collect()
}

fn time(seconds: u32) -> String {
    match (seconds / 60, seconds % 60) {
        (0, s) => format!("{s} s"),
        (m, 0) => format!("{m} min"),
        (m, s) => format!("{m} min {s} s"),
    }
}

/// The buffer lives in memory, so it may take at most a quarter of it.
fn largest() -> u16 {
    let spare = memory().unwrap_or(0) / 4;
    BUFFERS
        .into_iter()
        .rfind(|&mb| u64::from(mb) * 1_000_000 <= spare)
        .unwrap_or(BUFFERS[0])
}

#[cfg(target_os = "linux")]
fn memory() -> Option<u64> {
    let info = std::fs::read_to_string("/proc/meminfo").ok()?;
    let line = info.lines().find_map(|l| l.strip_prefix("MemTotal:"))?;
    Some(line.split_whitespace().next()?.parse::<u64>().ok()? * 1024)
}

#[cfg(target_os = "macos")]
fn memory() -> Option<u64> {
    use std::ffi::{c_char, c_int, c_void};
    unsafe extern "C" {
        fn sysctlbyname(
            name: *const c_char,
            old: *mut c_void,
            size: *mut usize,
            new: *mut c_void,
            new_size: usize,
        ) -> c_int;
    }
    let (mut bytes, mut size) = (0u64, size_of::<u64>());
    let result = unsafe {
        sysctlbyname(
            c"hw.memsize".as_ptr(),
            (&raw mut bytes).cast(),
            &mut size,
            std::ptr::null_mut(),
            0,
        )
    };
    (result == 0).then_some(bytes)
}

#[cfg(windows)]
fn memory() -> Option<u64> {
    use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
    let mut status = MEMORYSTATUSEX {
        dwLength: size_of::<MEMORYSTATUSEX>() as u32,
        ..Default::default()
    };
    (unsafe { GlobalMemoryStatusEx(&mut status) } != 0).then_some(status.ullTotalPhys)
}
