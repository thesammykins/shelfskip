//! Windows video processing, independent of NVScaler's GLSL passes.
use super::{Player, State, VideoInfo};
use std::cell::Cell;

/// Test the driver's response on a temporary processor, not on a live player.
#[cfg(target_pointer_width = "64")]
pub(in crate::mpv) fn probe() -> windows::core::Result<bool> {
    use windows::{
        Win32::{
            Foundation::{E_POINTER, S_OK},
            Graphics::{
                Direct3D::{D3D_DRIVER_TYPE_HARDWARE, D3D_FEATURE_LEVEL_11_0},
                Direct3D11::{
                    D3D11_CREATE_DEVICE_VIDEO_SUPPORT, D3D11_SDK_VERSION,
                    D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE, D3D11_VIDEO_PROCESSOR_CONTENT_DESC,
                    D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_INPUT,
                    D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_OUTPUT, D3D11_VIDEO_USAGE_PLAYBACK_NORMAL,
                    D3D11CreateDevice, ID3D11VideoContext, ID3D11VideoDevice,
                },
                Dxgi::{
                    Common::{DXGI_FORMAT_NV12, DXGI_RATIONAL},
                    DXGI_ADAPTER_FLAG_SOFTWARE, IDXGIAdapter, IDXGIAdapter1, IDXGIDevice,
                },
            },
        },
        core::{GUID, Interface},
    };

    // Match mpv's default hardware adapter selection. A secondary NVIDIA
    // adapter isn't evidence that the adapter mpv will use supports VSR.
    let mut device = None;
    let mut context = None;
    // SAFETY: Use the Windows bindings with initialized COM output slots.
    // The interfaces own their references and all input data lives through the calls.
    unsafe {
        D3D11CreateDevice(
            None::<&IDXGIAdapter>,
            D3D_DRIVER_TYPE_HARDWARE,
            Default::default(),
            D3D11_CREATE_DEVICE_VIDEO_SUPPORT,
            Some(&[D3D_FEATURE_LEVEL_11_0]),
            D3D11_SDK_VERSION,
            Some(&mut device),
            None,
            Some(&mut context),
        )?;
        let device = device.ok_or(E_POINTER)?;
        let dxgi: IDXGIDevice = device.cast()?;
        let adapter: IDXGIAdapter1 = dxgi.GetAdapter()?.cast()?;
        let desc = adapter.GetDesc1()?;
        if desc.VendorId != 0x10de || desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE.0 as u32 != 0 {
            return Ok(false);
        }

        let video: ID3D11VideoDevice = device.cast()?;
        let context: ID3D11VideoContext = context.ok_or(E_POINTER)?.cast()?;
        let rate = DXGI_RATIONAL {
            Numerator: 30,
            Denominator: 1,
        };
        let enumerator =
            video.CreateVideoProcessorEnumerator(&D3D11_VIDEO_PROCESSOR_CONTENT_DESC {
                InputFrameFormat: D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE,
                InputFrameRate: rate,
                InputWidth: 1280,
                InputHeight: 720,
                OutputFrameRate: rate,
                OutputWidth: 1920,
                OutputHeight: 1080,
                Usage: D3D11_VIDEO_USAGE_PLAYBACK_NORMAL,
            })?;
        let nv12_support = (D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_INPUT.0
            | D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_OUTPUT.0) as u32;
        if enumerator.CheckVideoProcessorFormat(DXGI_FORMAT_NV12)? & nv12_support != nv12_support {
            return Ok(false);
        }
        let processor = video.CreateVideoProcessor(&enumerator, 0)?;

        // NVIDIA_PPE_INTERFACE_GUID and the three unsigned int fields
        // (version, method, enable) from mpv's vf_d3d11vpp.c.
        const NVIDIA_PPE: GUID = GUID::from_u128(0xd43ce1b3_1f4b_48ac_baee_c3c25375e6f7);
        let enable_vsr = [1_u32, 2, 1];
        Ok(context.VideoProcessorSetStreamExtension(
            &processor,
            0,
            &NVIDIA_PPE,
            size_of_val(&enable_vsr) as u32,
            enable_vsr.as_ptr().cast(),
        ) == S_OK.0)
    }
}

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
