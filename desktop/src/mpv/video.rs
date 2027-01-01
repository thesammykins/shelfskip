//! Describe what the renderer did, separately from the saved library choice.
use super::{Event, Playback, Player, Shader};
use std::{
    ffi::{CStr, c_char},
    time::{Duration, Instant},
};

#[cfg(windows)]
pub(super) mod rtx;

#[derive(Clone, Copy, Default, PartialEq, serde::Serialize)]
#[serde(rename_all = "snake_case")]
enum State {
    #[default]
    Off,
    Waiting,
    Active,
    NotNeeded,
    Unsupported,
    Failed,
    Unverified,
}

#[derive(Clone, Default, serde::Serialize)]
pub struct VideoInfo {
    selected: Option<[u64; 2]>,
    decoded: Option<[u64; 2]>,
    filtered: Option<[u64; 2]>,
    surface: Option<[u64; 2]>,
    picture: Option<[u64; 2]>,
    codec: Option<String>,
    hwdec: Option<String>,
    fps: Option<f64>,
    video_bps: Option<u64>,
    aspect: Option<f64>,
    audio_codec: Option<String>,
    sample_rate: Option<u64>,
    channels: Option<String>,
    audio_bps: Option<u64>,
    audio_output: Option<String>,
    pixel_format: Option<String>,
    hw_format: Option<String>,
    matrix: Option<String>,
    primaries: Option<String>,
    transfer: Option<String>,
    target_transfer: Option<String>,
    hdr_in: Option<bool>,
    dolby_vision_profile: Option<u64>,
    hdr_out: Option<bool>,
    render_fps: Option<f64>,
    display_fps: Option<f64>,
    av_sync_ms: Option<f64>,
    dropped: Option<u64>,
    buffer_seconds: Option<f64>,
    buffer_bytes: Option<u64>,
    buffer_limit: Option<u64>,
    /// Seconds of this title a full buffer holds, from the bitrate so far.
    buffer_holds: Option<u64>,
    speed_bps: Option<u64>,
    player: Option<String>,
    play_method: Option<&'static str>,
    shader_requested: Shader,
    shader_state: State,
    shader_passes: usize,
    shader_error: Option<&'static str>,
    #[serde(skip)]
    next: Option<Instant>,
    #[cfg(unix)]
    #[serde(skip)]
    frame_sample: Option<(Instant, u64)>,
}

impl VideoInfo {
    pub(super) fn new(shader_requested: Shader) -> Self {
        Self {
            shader_requested,
            shader_state: if shader_requested == Shader::Off {
                State::Off
            } else {
                State::Waiting
            },
            ..Self::default()
        }
    }

    pub fn configured(&self) -> Shader {
        if self.shader_error.is_some() {
            Shader::Off
        } else {
            self.shader_requested
        }
    }

    pub fn applied_shader(&self) -> Option<anyhow::Result<Shader>> {
        if let Some(reason) = self.shader_error {
            return Some(Err(anyhow::anyhow!(reason)));
        }
        match self.shader_state {
            State::Off | State::Active => Some(Ok(self.shader_requested)),
            // An idle filter can start running after a resize. Until then it
            // cannot replace an already verified library default.
            _ => None,
        }
    }

    pub(super) fn unavailable(&mut self, reason: &'static str) {
        self.shader_state = State::Unsupported;
        self.shader_error = Some(reason);
    }

    pub(super) fn failed(&mut self, reason: &'static str) {
        self.shader_state = State::Failed;
        self.shader_error = Some(reason);
        self.shader_passes = 0;
    }

    pub fn reject(&mut self, player: &Player) -> anyhow::Result<()> {
        if self.configured() != Shader::Off {
            player.reset_filters()?;
            self.failed("The renderer rejected this shader. Using normal scaling.");
        }
        Ok(())
    }

    pub fn inspect(&mut self, player: &Player, play: &Playback, paused: bool) {
        let now = Instant::now();
        if self.next.is_some_and(|t| now < t) {
            return;
        }
        self.next = Some(now + Duration::from_millis(500));
        let number = |key: &str| player.get(key)?.parse::<u64>().ok();
        let real = |key: &str| {
            player
                .get(key)?
                .parse::<f64>()
                .ok()
                .filter(|v| v.is_finite())
        };
        let rate = |key: &str| real(key).filter(|&v| v > 0.);
        let size = |key: &str| {
            let w = number(&format!("{key}/w"))?;
            let h = number(&format!("{key}/h"))?;
            (w > 0 && h > 0).then_some([w, h])
        };
        self.selected = play.source_dimensions();
        self.decoded = size("video-dec-params").or_else(|| size("video-params"));
        self.filtered = size("video-out-params");
        self.surface = size("osd-dimensions");
        self.picture = self.surface.and_then(|[w, h]| {
            let w = w.checked_sub(number("osd-dimensions/ml")? + number("osd-dimensions/mr")?)?;
            let h = h.checked_sub(number("osd-dimensions/mt")? + number("osd-dimensions/mb")?)?;
            (w > 0 && h > 0).then_some([w, h])
        });
        self.codec = player.get("video-format");
        self.hwdec = player.get("hwdec-current");
        self.fps = rate("container-fps").or_else(|| rate("estimated-vf-fps"));
        self.video_bps = number("video-bitrate");
        self.aspect = rate("video-params/aspect");
        self.audio_codec = player.get("current-tracks/audio/codec");
        self.sample_rate = number("audio-params/samplerate");
        self.channels = player.get("audio-params/channels");
        self.audio_bps = number("audio-bitrate");
        self.audio_output = player.get("current-ao");
        self.pixel_format = player.get("video-params/pixelformat");
        self.hw_format = player.get("video-params/hw-pixelformat");
        self.matrix = player.get("video-params/colormatrix");
        self.primaries = player.get("video-params/primaries");
        self.transfer = player.get("video-params/gamma");
        self.target_transfer = player.get("video-target-params/gamma");
        #[cfg(unix)]
        if let Some(transfer) = player.drawn_transfer() {
            self.target_transfer = Some(transfer.into());
        }
        // The selected HDR preference isn't evidence of a display signal.
        let hdr = |transfer: &str| match transfer {
            "pq" | "hlg" => Some(true),
            "bt.1886" | "srgb" | "gamma1.8" | "gamma2.0" | "gamma2.2" | "gamma2.4" | "gamma2.6"
            | "gamma2.8" => Some(false),
            _ => None,
        };
        self.hdr_in = self.transfer.as_deref().and_then(hdr);
        self.dolby_vision_profile = number("current-tracks/video/dolby-vision-profile");
        self.hdr_out = self.target_transfer.as_deref().and_then(hdr);
        #[cfg(unix)]
        if let Some(frames) = player.frames() {
            if let Some((since, count)) = self.frame_sample {
                let interval = (now - since).as_secs_f64();
                if interval >= 1. {
                    self.render_fps = Some((frames - count) as f64 / interval);
                    self.frame_sample = Some((now, frames));
                }
            } else {
                self.frame_sample = Some((now, frames));
            }
        }
        self.display_fps = rate("display-fps").or_else(|| rate("estimated-display-fps"));
        self.av_sync_ms = real("avsync").map(|s| s * 1000.);
        self.dropped = number("frame-drop-count");
        // mpv exposes this map as one node. Read the forward queue and its
        // duration together, without counting packets retained for rewinds.
        let cache = player
            .get("demuxer-cache-state")
            .and_then(|data| serde_json::from_str::<serde_json::Value>(&data).ok())
            .unwrap_or_default();
        self.buffer_seconds = cache["cache-duration"].as_f64().filter(|&v| v >= 0.);
        self.buffer_bytes = cache["fw-bytes"].as_u64();
        self.buffer_limit = number("demuxer-max-bytes");
        self.buffer_holds = match (self.buffer_seconds, self.buffer_bytes, self.buffer_limit) {
            (Some(seconds), Some(bytes), Some(limit)) if seconds >= 10. && bytes > 0 => {
                Some((limit as f64 * seconds / bytes as f64) as u64)
            }
            _ => None,
        };
        self.speed_bps = cache["raw-input-rate"].as_u64();
        self.player = player.get("mpv-version");
        self.play_method = Some(if play.offline() {
            "Download"
        } else if play.media.live() {
            "Live TV"
        } else if play.converted() {
            "Converted"
        } else {
            "Direct Play"
        });
        #[cfg(windows)]
        if self.configured() == Shader::RtxVsr {
            return self.inspect_rtx(player);
        }
        if self.configured() != Shader::Off {
            self.shader_passes = 0;
            self.shader_state = self.passes(player, paused);
        }
        #[cfg(unix)]
        if player.renderer.is_some() {
            // With the embedded GL output a paused redraw can report only a
            // cached blit, leaving `fresh` on the *previous* filter. Compositing
            // subtitles after scaling makes mpv process that same still anew.
            // Restore the normal overlay as soon as we have a pass report.
            let redraw = paused && self.shader_state == State::Unverified;
            if let Some(mode) = player.get("blend-subtitles")
                && (mode == "yes") != redraw
            {
                let _ = player.set("blend-subtitles", if redraw { "yes" } else { "no" });
            }
        }
    }

    fn passes(&mut self, player: &Player, paused: bool) -> State {
        // Match the pack's //!WHEN guards against the *picture*, not any
        // letterboxing. A configured path is not evidence of execution.
        let (Some([w, h]), Some([x, y])) = (self.filtered, self.picture) else {
            return State::Unverified;
        };
        let upscale = x * 10 > w * 12 && y * 10 > h * 12;
        let (description, needed) = match self.shader_requested {
            Shader::NvScaler => ("NVIDIA Image Scaling", x * y > w * h),
            // C alone has only the shared clamp below the scaling threshold.
            // C+A still runs the second restore, just like A+A and B+B.
            Shader::Anime4K | Shader::Anime4KFastC | Shader::Anime4KHqC => ("Anime4K-", upscale),
            shader if shader.anime4k_label().is_some() => ("Anime4K-", true),
            Shader::ArtCnnC4F16 => ("ArtCNN C4F16", x * 10 > w * 13 && y * 10 > h * 13),
            Shader::ArtCnnC4F32 => ("ArtCNN C4F32", x * 10 > w * 13 && y * 10 > h * 13),
            _ => return State::Unverified,
        };
        if !needed {
            return State::NotNeeded;
        }
        let Some(report) = player.property("vo-passes", player.api.print) else {
            return State::Unverified;
        };
        // A redraw can describe an old frame after playback resumes.
        let (fresh, redraw) = report.split_once("redraw:").unwrap_or((&report, ""));
        let current = if paused && redraw.contains(description) {
            redraw
        } else {
            fresh
        };
        if self.shader_requested.anime4k_label().is_some() {
            // Both quality tiers share the clamp and downscale stages. A pass
            // count alone also cannot distinguish A from B, or A from A+A at
            // a different scale. Check the actual ordered CNN stages instead.
            let extra = x * 10 > w * 24 && y * 10 > h * 24;
            if !anime4k_matches(self.shader_requested, current, upscale, extra) {
                return State::Unverified;
            }
        }
        self.shader_passes = current.matches(description).count();
        if self.shader_passes > 0 {
            State::Active
        } else {
            State::Unverified
        }
    }
}

fn anime4k_matches(shader: Shader, report: &str, upscale: bool, extra: bool) -> bool {
    use Shader::*;
    let stages: &[&str] = match shader {
        Anime4K => &["Upscale-CNN-x2-(M)"],
        Anime4KFastA => &["Restore-CNN-(M)", "Upscale-CNN-x2-(M)"],
        Anime4KFastB => &["Restore-CNN-Soft-(M)", "Upscale-CNN-x2-(M)"],
        Anime4KFastC => &["Upscale-Denoise-CNN-x2-(M)"],
        Anime4KFastAA => &["Restore-CNN-(M)", "Upscale-CNN-x2-(M)", "Restore-CNN-(S)"],
        Anime4KFastBB => &[
            "Restore-CNN-Soft-(M)",
            "Upscale-CNN-x2-(M)",
            "Restore-CNN-Soft-(S)",
        ],
        Anime4KFastCA => &["Upscale-Denoise-CNN-x2-(M)", "Restore-CNN-(S)"],
        Anime4KHqA => &["Restore-CNN-(VL)", "Upscale-CNN-x2-(VL)"],
        Anime4KHqB => &["Restore-CNN-Soft-(VL)", "Upscale-CNN-x2-(VL)"],
        Anime4KHqC => &["Upscale-Denoise-CNN-x2-(VL)"],
        Anime4KHqAA => &["Restore-CNN-(VL)", "Upscale-CNN-x2-(VL)", "Restore-CNN-(M)"],
        Anime4KHqBB => &[
            "Restore-CNN-Soft-(VL)",
            "Upscale-CNN-x2-(VL)",
            "Restore-CNN-Soft-(M)",
        ],
        Anime4KHqCA => &["Upscale-Denoise-CNN-x2-(VL)", "Restore-CNN-(M)"],
        _ => return false,
    };
    let mut actual: Vec<_> = report
        .split("Anime4K-")
        .skip(1)
        .filter_map(|pass| {
            let (_, name) = pass.split_once('-')?;
            let (stage, _) = name.split_once(")-")?;
            stage.contains("-CNN").then_some(&name[..=stage.len()])
        })
        .collect();
    actual.dedup();
    let last = (extra && shader != Anime4K).then_some(if stages[0].ends_with("(VL)") {
        "Upscale-CNN-x2-(M)"
    } else {
        "Upscale-CNN-x2-(S)"
    });
    !actual.is_empty()
        && actual.into_iter().eq(stages
            .iter()
            .copied()
            .filter(|s| upscale || !s.starts_with("Upscale-"))
            .chain(last))
}

pub(super) fn shader_error(event: &Event, _player: &Player) -> bool {
    #[repr(C)]
    struct Message {
        prefix: *const c_char,
        level: *const c_char,
        text: *const c_char,
        severity: i32,
    }
    // MPV_EVENT_LOG_MESSAGE owns these strings until the next wait_event.
    // Never forward raw log messages: they can include local paths or URLs.
    let m = unsafe { &*event.data.cast::<Message>() };
    let text = unsafe { CStr::from_ptr(m.text) }
        .to_string_lossy()
        .to_ascii_lowercase();
    let component = unsafe { CStr::from_ptr(m.prefix) }.to_bytes();
    #[cfg(windows)]
    _player.rtx.message(component, &text);
    (component.starts_with(b"vo/") || component.starts_with(b"libmpv"))
        && (text.contains("shader") || text.contains("glsl") || text.contains("failed to link"))
        && (m.severity <= 20 || text.contains("failed") || text.contains("unsupported"))
}
