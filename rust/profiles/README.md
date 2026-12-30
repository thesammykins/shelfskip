# Shelfskip library profiles

Unreleased shared Rust core. The crate stores local defaults and resolves them against the tracks in the current item. It does not link libmpv, contact servers, change server defaults or save per-item track IDs.

## Storage

Open one `Store::open(config_dir.join("profiles.json"))` per application and serialize writes through it. `LibraryKey` compares all four fields separately. Use stable IDs, never a token, URL, display name or an empty placeholder.

| Provider | account | server | library |
| --- | --- | --- | --- |
| `Provider::Plex` | Original signed-in Plex account ID, shared across its Home viewers | Machine identifier | Library section key |
| `Provider::Jellyfin` | User ID | Server ID | Library view ID |

Only the library defaults follow the Plex account. Each Home viewer has separate credentials, catalogue, artwork cache and viewing history.

Resolve the originating library even when playing from search, Continue Watching or a queue. Without a complete key use `Profile::default()` for that play and skip saving. `store.get(&key)` returns an owned snapshot. Only an explicit settings change calls `store.set(key, profile)`. Saving `Profile::default()` removes just that entry.

The JSON file contains pairs of structured keys and profiles. A missing file starts empty. Malformed data, duplicate entries and invalid IDs or languages return errors. Preserve a broken file for recovery. Writes sync a temporary file in the same directory and replace the destination before updating memory. Independent writers do not merge changes.

## libmpv playback contract

1. Stop the previous item and wait for its end, or use a new player. Discard stale callbacks. Before **every** load, including unprofiled items, reset `aid` and `sid` to `auto`, clear `alang`, `slang` and `glsl-shaders` with `change-list <name> clr ""`, and reset the profile's `vf` to empty. Preserve any unrelated application filters separately. A string property set to `""` can leave a list containing one empty path.
2. Call `profile.shader.prepare(&absolute_private_cache_dir, rtx_available)`. Apply `plan.vf` and pass each `plan.shaders` path as one argument to `change-list glsl-shaders append <path>` using the command array API. Never interpolate paths into command text. `plan.effective` describes the request after gating, not proof the GPU executed it. On cache, filter or renderer failure clear both lists and continue with normal scaling, without overwriting the saved choice. Do not reuse a player whose reset failed.
3. Load paused. At `MPV_EVENT_FILE_LOADED`, attach any external tracks that have arrived. Map `track-list` audio and sub entries to `Track` using mpv's positive `id`, `lang` and `default`. Do not use a Plex stream ID, Jellyfin index or list position. Apply `profile.select(&tracks)` and start playback. `None` leaves the initial choice alone, `Some(0)` means `no`, and positive values are track IDs.
4. When an external subtitle arrives later, attach it to the same play and resolve only the subtitle preference. A manual choice, including Off, wins for the rest of that play. Never reapply the audio default or change tracks on seek.

`audio: None` and `Subtitles::Auto` keep initial choices. Missing preferred audio also keeps the initial audio. `Subtitles::Off` and missing requested subtitles disable subtitles. Matching accepts ISO 639-1, 639-3 and common 639-2 bibliographic aliases, ignoring case and treating `_` like `-`. Exact suffix wins, then an unqualified track, then another variant of the same language. Ties prefer the default, then the lowest ID. Untagged tracks never satisfy a language request. Only tracks actually supplied to the player can be selected. A server transcode may omit tracks or burn subtitles into video.

## Shader sources and licences

Use `Shader::ANIME4K_PRESETS` and `shader.anime4k_label()` for the picker. Existing `Anime4K` profiles keep the medium 2× upscaler alone. A, B, C, A+A, B+B and C+A each have Fast and HQ variants. Apply the whole ordered list from `prepare`, replacing the previous one. Save a live change only after confirming the requested processing. Older builds cannot read the new enum values.

The files under `shaders/` follow [default-shader-pack at 9ab0195](https://github.com/iwalton3/default-shader-pack/tree/9ab0195ece699680b422ec5bb2216d45e14c82b1/shaders) and its [preset order](https://github.com/iwalton3/default-shader-pack/blob/9ab0195ece699680b422ec5bb2216d45e14c82b1/pack-next.json), with line endings and trailing whitespace normalised on import. They are embedded and cached on demand. No runtime download, pack configuration or third-party executable is required.

| Choice | Asset | MIT notice holder |
| --- | --- | --- |
| NVScaler | `NVScaler.glsl` | NVIDIA Corporation & affiliates, 2022 (mpv port by agyild) |
| Anime4K | Clamp, Restore, Upscale and Upscale Denoise | bloc97, 2019–2021 |
| Anime4K | `Anime4K_AutoDownscalePre_x2.glsl` and `x4` | Public domain (Unlicense) |
| ArtCNN C4F16 and C4F32 | `ArtCNN_C4F16.glsl`, `ArtCNN_C4F32.glsl` | Joao Chrisostomo and Kacper Michajłow, 2024 |

Keep the MIT copyright and permission notices in each file and include them in binary distribution notices. See the [pack licence inventory](https://github.com/iwalton3/default-shader-pack/blob/9ab0195ece699680b422ec5bb2216d45e14c82b1/LICENSE.md). Other pack assets have different terms. This selection does not cover libmpv, FFmpeg or other dependencies. NVScaler is portable GLSL, independent of RTX.

Check fresh `vo-passes`, since conditional stages depend on scale. At 2× on libmpv 0.40, Fast uses `(M)` and HQ uses `(VL)` for the first stage. A restores, B uses soft restoration and C uses denoising upscale. A+A, B+B and C+A add a second restoration using `(S)` for Fast or `(M)` for HQ. The last 2× upscaler need not run. A shared clamp pass or the number of passes alone cannot confirm a preset.

## RTX Video Super Resolution

[mpv 0.39](https://github.com/mpv-player/mpv/releases/tag/v0.39.0) added the [D3D11 video processor scaling mode](https://mpv.io/manual/stable/#video-filters). The CLI equivalent is `--vf=d3d11vpp=scale=2:scaling-mode=nvidia`. This asks the driver for a fixed 2× upscale. It is neither GLSL nor an independent RTX switch. The pack also requests D3D11VA and forces NV12. This crate leaves decoder and output selection to the player and avoids forcing HDR inputs to 8-bit NV12.

Pass `true` only for a compatible D3D11 player context and filter build on 64-bit Windows 10/11 with an appropriate driver, enabled RTX Video Super Resolution and a supported NVIDIA RTX adapter. [NVIDIA's FAQ](https://nvidia.custhelp.com/app/answers/detail/a_id/5448) covers consumer RTX 20-series and newer and lists professional GPU qualifications. Prefer D3D11VA; mpv can also upload software frames. If unknown, Linux, macOS, non-RTX, incompatible content or a different graphics context, use `false`. The plan falls back to `Off` without changing the stored preference. Driver rejection can be [only a warning](https://github.com/mpv-player/mpv/blob/master/video/filter/vf_d3d11vpp.c). Monitor logs, remove the filter on failure and verify actual activation with NVIDIA's status indicator before claiming acceleration. No NVIDIA SDK or driver is bundled.

Linux verification used libmpv 0.40, `gpu-next`, Mesa software Vulkan, and an SDR 160×90 multilingual Matroska clip rendered at 320×180. Eight plays on one handle exercised all four named shader passes, fallback and reset. With dithering disabled for comparison, repeated Off and NVScaler frames matched their respective initial frames exactly. This checks rendering and track selection, not physical GPU speed, HDR output, Windows RTX activation or live server delivery.
