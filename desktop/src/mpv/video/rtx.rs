//! Windows video processing, independent of NVScaler's GLSL passes.
use super::{Player, State, VideoInfo};
use std::cell::Cell;

/// One per mpv handle. Only the player thread reads the event queue.
#[derive(Default)]
pub(crate) struct Rtx {
    scale: Cell<f64>,
    accepted: Cell<Option<bool>>,
}

impl Rtx {
    pub(crate) fn message(&self, component: &[u8], text: &str) {
        if self.scale.get() == 0. || !component.ends_with(b"d3d11vpp") {
            return;
        }
        // The bundled mpv emits this only after a successful NVIDIA stream
        // extension call. Rejection is a warning, not an error from vf set.
        if text.trim() == "nvidia rtx super resolution enabled." {
            self.accepted.set(Some(true));
        } else if text.contains("failed to enable nvidia rtx super resolution") {
            self.accepted.set(Some(false));
        }
    }

    pub(crate) fn clear(&self, player: &Player) {
        if self.scale.replace(0.) != 0. {
            self.accepted.set(None);
            unsafe { (player.api.messages)(player.handle.as_ptr(), c"warn".as_ptr()) };
        }
    }
}

impl VideoInfo {
    pub(super) fn inspect_rtx(&mut self, player: &Player) {
        let rtx = &player.rtx;
        let (Some([w, h]), Some([x, y])) = (self.decoded, self.picture) else {
            self.shader_state = State::Waiting;
            return;
        };
        // Use the unfiltered source and the picture excluding letterbox bars.
        // Basing the next scale on filtered dimensions would oscillate.
        let scale = (x as f64 / w as f64).min(y as f64 / h as f64);
        if scale <= 1. {
            if rtx.scale.get() != 0. && player.reset_filters().is_err() {
                self.failed("Couldn’t remove the NVIDIA video filter.");
                return;
            }
            self.shader_state = State::NotNeeded;
            return;
        }
        let reason = if self.hwdec.as_deref() != Some("d3d11va")
            || player.get("current-gpu-context").as_deref() != Some("d3d11")
        {
            Some("NVIDIA RTX requires D3D11 video output and D3D11VA decoding.")
        } else if player.get("video-params/hw-pixelformat").as_deref() != Some("nv12") {
            Some("NVIDIA RTX requires an 8-bit NV12 source.")
        } else if rtx.accepted.get() == Some(false) {
            Some("The driver declined NVIDIA RTX Video Super Resolution.")
        } else {
            None
        };
        if let Some(reason) = reason {
            if rtx.scale.get() != 0. && player.reset_filters().is_err() {
                self.failed("Couldn’t remove the NVIDIA video filter.");
            } else {
                self.unavailable(reason);
            }
            return;
        }
        // The processor rounds output to even dimensions. Ignore rounding
        // changes rather than rebuilding the pipeline every half second.
        if (rtx.scale.get() - scale).abs() * w.max(h) as f64 > 2. {
            rtx.accepted.set(None);
            rtx.scale.set(scale);
            let filter = format!("d3d11vpp=scale={scale:.6}:scaling-mode=nvidia");
            if unsafe { (player.api.messages)(player.handle.as_ptr(), c"v".as_ptr()) } < 0
                || player.set("vf", &filter).is_err()
            {
                let _ = player.reset_filters();
                self.failed("The player couldn’t enable NVIDIA scaling.");
            } else {
                self.shader_state = State::Waiting;
            }
            return;
        }
        self.shader_state = match self.filtered {
            Some([fw, fh]) if rtx.accepted.get() == Some(true) && fw > w && fh > h => State::Active,
            _ => State::Unverified,
        };
    }
}
