use serde::{Deserialize, Serialize};
use std::io;
use std::path::{Path, PathBuf};

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum Shader {
    #[default]
    Off,
    NvScaler,
    Anime4K,
    Anime4KFastA,
    Anime4KFastB,
    Anime4KFastC,
    Anime4KFastAA,
    Anime4KFastBB,
    Anime4KFastCA,
    Anime4KHqA,
    Anime4KHqB,
    Anime4KHqC,
    Anime4KHqAA,
    Anime4KHqBB,
    Anime4KHqCA,
    ArtCnnC4F16,
    ArtCnnC4F32,
    RtxVsr,
}

/// Replace both lists on every play, including when empty.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VideoPlan {
    pub effective: Shader,
    pub shaders: Vec<PathBuf>,
    pub vf: &'static str,
}

impl Shader {
    /// Keep existing `Anime4K` profiles on the original medium upscaler.
    pub const ANIME4K_PRESETS: [Self; 13] = [
        Self::Anime4K,
        Self::Anime4KFastA,
        Self::Anime4KFastB,
        Self::Anime4KFastC,
        Self::Anime4KFastAA,
        Self::Anime4KFastBB,
        Self::Anime4KFastCA,
        Self::Anime4KHqA,
        Self::Anime4KHqB,
        Self::Anime4KHqC,
        Self::Anime4KHqAA,
        Self::Anime4KHqBB,
        Self::Anime4KHqCA,
    ];

    pub fn anime4k_label(self) -> Option<&'static str> {
        Some(match self {
            Self::Anime4K => "Upscale only",
            Self::Anime4KFastA => "A (Fast)",
            Self::Anime4KFastB => "B (Fast)",
            Self::Anime4KFastC => "C (Fast)",
            Self::Anime4KFastAA => "A+A (Fast)",
            Self::Anime4KFastBB => "B+B (Fast)",
            Self::Anime4KFastCA => "C+A (Fast)",
            Self::Anime4KHqA => "A (HQ)",
            Self::Anime4KHqB => "B (HQ)",
            Self::Anime4KHqC => "C (HQ)",
            Self::Anime4KHqAA => "A+A (HQ)",
            Self::Anime4KHqBB => "B+B (HQ)",
            Self::Anime4KHqCA => "C+A (HQ)",
            _ => return None,
        })
    }

    /// `rtx_available` requires a compatible D3D11 context, mpv build, GPU and driver.
    pub fn prepare(
        self,
        cache_dir: impl AsRef<Path>,
        rtx_available: bool,
    ) -> io::Result<VideoPlan> {
        let mut plan = VideoPlan {
            effective: self,
            shaders: Vec::new(),
            vf: "",
        };
        macro_rules! asset {
            ($name:literal) => {
                (
                    $name,
                    include_bytes!(concat!("../shaders/", $name)).as_slice(),
                )
            };
        }
        type Asset = (&'static str, &'static [u8]);
        const CLAMP: Asset = asset!("Anime4K_Clamp_Highlights.glsl");
        const DOWN2: Asset = asset!("Anime4K_AutoDownscalePre_x2.glsl");
        const DOWN4: Asset = asset!("Anime4K_AutoDownscalePre_x4.glsl");
        const RESTORE_S: Asset = asset!("Anime4K_Restore_CNN_S.glsl");
        const RESTORE_M: Asset = asset!("Anime4K_Restore_CNN_M.glsl");
        const RESTORE_VL: Asset = asset!("Anime4K_Restore_CNN_VL.glsl");
        const SOFT_S: Asset = asset!("Anime4K_Restore_CNN_Soft_S.glsl");
        const SOFT_M: Asset = asset!("Anime4K_Restore_CNN_Soft_M.glsl");
        const SOFT_VL: Asset = asset!("Anime4K_Restore_CNN_Soft_VL.glsl");
        const UP_S: Asset = asset!("Anime4K_Upscale_CNN_x2_S.glsl");
        const UP_M: Asset = asset!("Anime4K_Upscale_CNN_x2_M.glsl");
        const UP_VL: Asset = asset!("Anime4K_Upscale_CNN_x2_VL.glsl");
        const DENOISE_M: Asset = asset!("Anime4K_Upscale_Denoise_CNN_x2_M.glsl");
        const DENOISE_VL: Asset = asset!("Anime4K_Upscale_Denoise_CNN_x2_VL.glsl");

        // Preserve pack-next.json order. The shaders decide which stages run at this scale.
        let assets: &[Asset] = match self {
            Self::Off => return Ok(plan),
            Self::RtxVsr => {
                if cfg!(all(windows, target_pointer_width = "64")) && rtx_available {
                    plan.vf = "d3d11vpp=scale=2:scaling-mode=nvidia";
                } else {
                    plan.effective = Self::Off;
                }
                return Ok(plan);
            }
            Self::NvScaler => &[asset!("NVScaler.glsl")],
            Self::Anime4K => &[UP_M],
            Self::Anime4KFastA => &[CLAMP, RESTORE_M, UP_M, DOWN2, DOWN4, UP_S],
            Self::Anime4KFastB => &[CLAMP, SOFT_M, UP_M, DOWN2, DOWN4, UP_S],
            Self::Anime4KFastC => &[CLAMP, DENOISE_M, DOWN2, DOWN4, UP_S],
            Self::Anime4KFastAA => &[CLAMP, RESTORE_M, UP_M, DOWN2, DOWN4, RESTORE_S, UP_S],
            Self::Anime4KFastBB => &[CLAMP, SOFT_M, UP_M, DOWN2, DOWN4, SOFT_S, UP_S],
            Self::Anime4KFastCA => &[CLAMP, DENOISE_M, DOWN2, DOWN4, RESTORE_S, UP_S],
            Self::Anime4KHqA => &[CLAMP, RESTORE_VL, UP_VL, DOWN2, DOWN4, UP_M],
            Self::Anime4KHqB => &[CLAMP, SOFT_VL, UP_VL, DOWN2, DOWN4, UP_M],
            Self::Anime4KHqC => &[CLAMP, DENOISE_VL, DOWN2, DOWN4, UP_M],
            Self::Anime4KHqAA => &[CLAMP, RESTORE_VL, UP_VL, DOWN2, DOWN4, RESTORE_M, UP_M],
            Self::Anime4KHqBB => &[CLAMP, SOFT_VL, UP_VL, DOWN2, DOWN4, SOFT_M, UP_M],
            Self::Anime4KHqCA => &[CLAMP, DENOISE_VL, DOWN2, DOWN4, RESTORE_M, UP_M],
            Self::ArtCnnC4F16 => &[asset!("ArtCNN_C4F16.glsl")],
            Self::ArtCnnC4F32 => &[asset!("ArtCNN_C4F32.glsl")],
        };
        for &(name, bytes) in assets {
            #[cfg(target_os = "linux")]
            let glsl;
            #[cfg(target_os = "linux")]
            let bytes = if matches!(self, Self::ArtCnnC4F16 | Self::ArtCnnC4F32) {
                // libmpv's OpenGL renderer prepends declarations, so #extension
                // is illegal here. Use the pack's full-precision fallback. Only
                // the final pass replaces LUMA: reporting 4 channels there makes
                // mpv abort when it combines that plane with U and V.
                let source = std::str::from_utf8(bytes).map_err(io::Error::other)?;
                let (passes, output) = source
                    .rsplit_once("//!COMPONENTS 4")
                    .ok_or(io::ErrorKind::InvalidData)?;
                glsl = format!("{passes}//!COMPONENTS 1{output}").replace(
                    "#extension GL_EXT_shader_explicit_arithmetic_types_float16 : enable\n#ifdef GL_EXT_shader_explicit_arithmetic_types_float16",
                    "#if 0",
                );
                glsl.as_bytes()
            } else {
                bytes
            };
            let path = cache_dir.as_ref().join(name);
            if std::fs::read(&path).as_deref().ok() != Some(bytes) {
                super::replace(&path, bytes)?;
            }
            plan.shaders.push(path);
        }
        Ok(plan)
    }
}
