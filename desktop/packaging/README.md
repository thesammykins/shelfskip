# Desktop preview packages

Launch [Shelfskip](../README.md) from the application menu and choose Plex or Jellyfin. Video plays inside the Shelfskip window on Linux, Windows and macOS. Double-click the picture to toggle fullscreen.

**Unreleased.** Each download includes the player and codecs. You don’t need to install mpv, Homebrew or a codec pack. Keep the app together and replace the entire previous preview. Checksums detect damaged downloads. They do not establish who built them.

For source builds only, use stable Rust with Cargo, a C compiler and Python 3.9 or newer. Run commands from the checkout root. Each build uses `desktop/Cargo.lock` and writes a package and a SHA-256 file to `desktop/target/packages/`.

**Unreleased:** Leave `SHELFSKIP_RELEASE_SOURCE` unset for private builds. To enable the manual check, set it in the environment when Cargo builds the app, to an HTTPS URL that serves `{"version":"0.1.5"}` with the latest stable version. The URL goes into the binary, so use a public endpoint without credentials or tokens. The check does not follow redirects or download installers.

## Linux

On Debian 13 x64, verify the unsigned package with `sha256sum -c ./*.deb.sha256`, then run `sudo apt install ./shelfskip_*.deb`. Apt installs the GTK runtime and the SVG loader for the built-in Cue icons, even with recommended packages disabled. Start `shelfskip` in a graphical session with OpenGL. This preview was exercised under X11. Remove with `sudo apt remove shelfskip`.

To build on Debian 13, install `build-essential dpkg-dev pkg-config libadwaita-1-dev libgtk-4-dev libfontconfig-dev libgl-dev libx11-dev patchelf libmpv2`. Run `python3 desktop/packaging/package.py linux`. The package keeps its own player libraries in `/usr/lib/shelfskip` and their notices in `/usr/share/doc/shelfskip/copyright`.

For CachyOS and other Linux x86-64 desktops, see [installing a local Flatpak bundle](flatpak/README.md).

## Windows x64

Cross-compile on Debian 13 with `curl`, `nsis` 3.11, `7zip`, `zstd`, `python3-cairosvg`, `python3-pil` and `g++-mingw-w64-x86-64-posix`. Run `rustup target add x86_64-pc-windows-gnu`, then `python3 desktop/packaging/package.py windows`. This builds the [Windows shell](../windows/main.rs) with the shared Rust host. Cue fonts, icons and sign-in artwork are embedded at build time.

On Windows 11, compare `Get-FileHash .\Shelfskip-*-windows-x64-unsigned.exe` in PowerShell with the supplied checksum. Close Shelfskip before running the **unsigned** installer. Windows may show an unknown publisher warning. It installs for your account in `%LOCALAPPDATA%\Programs\Shelfskip` and adds a Start menu shortcut. Remove it through Settings → Apps → Installed apps. The uninstaller leaves personal settings alone.

### Build and verify the MSI

On Debian 13, install Python 3.11 or later, `python3-pefile`, `7zip`, `wixl` and `msitools`. Set `REVIEWED_EXE` to the Windows installer path and `REVIEWED_SHA256` to its expected SHA-256 from the build receipt. Choose a new staging directory for `PAYLOAD` and an output directory for `OUT`.

```sh
VERSION=0.1.6
python3 desktop/packaging/package-msi.py stage "$REVIEWED_EXE" "$REVIEWED_SHA256" "$PAYLOAD"
python3 desktop/packaging/package-msi.py pack "$PAYLOAD" "$VERSION" "$OUT"
```

The first command checks the EXE before extracting the app, two DLLs and notices. The second checks the embedded app version and creates `Shelfskip-0.1.6-windows-x64-unsigned.msi` and its checksum. For a signed build, use [sign-msi.ps1](sign-msi.ps1) with `-SignPayload` before packing, then `-SignInstaller` on the MSI. Use `-Verify` on a separate Windows machine to check the installer and the three installed binaries. Follow the [release checks](desktop-release-usage.md) before distribution.

Close Shelfskip first. If you installed the EXE preview, remove it in **Settings → Apps → Installed apps** before opening the MSI. The MSI checks for the old installation and installs for your account in `%LOCALAPPDATA%\Programs\Shelfskip Desktop`. Removing the app leaves your profile and downloads in place.

### Windows controls

Use Ctrl+F to search, Ctrl+K for commands and Alt+Left to go back. Right-click a title for Watchlist and download actions. Hover over a Home card to preview it. On an episode, select the banner title to see the series. Select a copy in Details to see its file size and the formats the server reports.

To reorder the sidebar, press Tab until the item has a blue outline. Alt+Up or Alt+Down moves the item and keeps it in focus. Up and Down alone move the focus without changing the order.

If the server is temporarily unavailable, you can still browse saved titles. If it denies access, Shelfskip hides those titles and previews. Choose **Switch user** to open your account or **Downloads** to play a saved copy. Press **F5** on **Home** to check access again.

**Unreleased:** After watching a download offline, reopen Shelfskip online to sync your progress. **Home** and **Continue Watching** update automatically once the server confirms your position.

Each library starts in **Title A–Z** order. Shelfskip remembers your sort for each library on this PC, separately for each viewer. Choose **Release date** for the newest releases or **Date added** for the latest additions to your server.

Series and season artwork shows how many episodes are left when the server supplies a count. The bar along the bottom shows episodes watched for a series or season, and elapsed time for a film or episode.

| While watching on Windows | Action |
| --- | --- |
| Space or P, M | Play or pause, mute |
| Wheel over the picture, 9 or 0 | Adjust the player volume in 2% steps |
| Wheel over the visible timeline, Left or Right | Seek five seconds |
| Up or Down, Page Up or Page Down | Seek one minute, change chapter |
| I, H | Toggle live playback stats, hide or show the bottom controls in a window |
| F or F11, Escape | Toggle fullscreen, back out of menus or fullscreen before stopping |
| J or Shift+J, V, # | Cycle subtitles, toggle their visibility, cycle audio. To select a track directly, use the subtitles button. |
| Hold Q, W or U | Stop, mark watched and advance, or mark unwatched and stop. Release before the circle fills to cancel. Choose one to five seconds in **Settings → Accessibility**. |

Local playback starts at 50% unless you saved a different level. Shelfskip remembers mute and zero volume on this PC. The white mark is 100%. You can boost the current title to 120%. The next title starts at no more than 100%. Cast stays at or below 100%. Encoded HDMI passthrough bypasses software gain, so Shelfskip starts with decoded audio when muted or below 100%. Use the receiver for volume while passing audio through.

**Unreleased:** **Settings → Playback** sets how long the controls wait before hiding, in a window or fullscreen, and how much video to buffer. Press **I** to see how much is buffered.

**Unreleased:** To watch in picture-in-picture, open **Playback settings** and select its icon, or minimize Shelfskip while a video is playing. The video moves to its own window that stays above other apps. Move it to any display, resize it, and keep browsing in Shelfskip. Point at it for the timeline, ten-second skips, play or pause and volume. To return to the player, select **Return to player**, double-click the video or press Escape. Closing the window stops playback. A paused video, or one that’s casting, doesn’t open picture-in-picture when you minimize.

Set the shader and track languages under **Settings → Libraries** or **Playback settings → Library defaults**. Choose **Anime4K** to see the **Preset** row. **Upscale only** keeps the original Anime4K behaviour. Earlier previews can’t read profiles saved with the new presets.

To try a preset on the current video, open **Playback settings → Shader → Anime4K**. Choose A, B, C, A+A, B+B or C+A from the **Fast** or **HQ** row. Shelfskip saves the change for that library once the player confirms the preset is running. Choose **Off** to clear it.

Press **I** to see Video, Audio, Color, Performance, Buffer and App together. Compare **Source** with **Rendered**, which excludes the black bars. **Active preset** appears only when the renderer confirms it. **Unknown** means the player didn’t supply a reading.

NVScaler, Anime4K and ArtCNN use mpv’s graphics renderer. mpv can fall back to a software graphics adapter; **Decoder** describes video decoding separately. ArtCNN’s **Passes** counts matching shader stages in the renderer’s report. A count of eight does not tell you which adapter ran them or how long a frame took.

**Unreleased:** To lower the quality of an online video, open **Playback settings → Quality**. When downloading, choose **Original**, **1080p** or **720p**. In **Live TV**, select a programme, then **Record** or **Record series**, if your server and account allow it. A red dot marks programmes that will record.

**Unreleased:** With **Video output** set to **Auto**, Windows plays HDR10, HLG and Dolby Vision in HDR when Windows HDR is on for that display, and tone maps to SDR when it isn’t. Press **I** and compare **Color → Source** with **Output**.

**NVIDIA RTX VSR** is separate: it requires D3D11, hardware decoding to 8-bit NV12 and a compatible NVIDIA driver. RTX only shows as active when the driver accepts it and the filtered picture grows.

The installer includes [libmpv with FFmpeg](https://github.com/shinchiro/mpv-winbuild-cmake/releases/tag/20261210) and the [Vulkan loader](https://packages.msys2.org/package/mingw-w64-ucrt-x86_64-vulkan-loader). The loader does not replace a GPU driver. The script checks the downloads against pinned SHA-256 values before extraction. `Notices.txt` includes the upstream locations, licensing terms and Rust dependency inventory.

## macOS

On Apple Silicon with macOS 15 or newer, verify the local build with `shasum -a 256 -c ./*.zip.sha256` from the output directory. Expand the ZIP and move Shelfskip.app to Applications. The packager signs local builds ad hoc. Gatekeeper may block downloaded copies. [Developer ID signing and notarization](desktop-release-usage.md#sign-the-mac-package) are separate steps.

**Unreleased:** The target is macOS 15.0. Before signing, the packager checks the minimum OS of each bundled arm64 binary, including reused libraries. The 0.1.3 copy of `libtesseract.5.dylib` requires 15.8.2. Use a build targeting 15.0 instead. The check does not establish playback on 15.0.

Build on Apple Silicon with Swift 6 and the macOS 15 SDK or later. Run `python3 desktop/packaging/package.py macos` at the repository root. The [SwiftUI window](../macos/Shelfskip.swift) links the shared Rust host. The package includes libmpv, FFmpeg, MoltenVK and their linked libraries under `Contents/Frameworks`, plus Cue, the driver manifest, Shelfskip icon and notices under `Contents/Resources`.

The packager builds libmpv from the commit pinned as `MAC_MPV` in `package.py`, with the fixes in `patches/mpv-*.patch`, against Homebrew’s `ffmpeg-full` and `libplacebo`. It needs GitHub access. Install what it links with `brew install --only-dependencies mpv`, then `brew install ffmpeg-full meson ninja pkgconf`. The smaller `ffmpeg` can’t convert Dolby Vision profile 5. Build on macOS 15 to keep it as the minimum. To reuse a known codec build, set `SHELFSKIP_MPV_APP` to the absolute path to a trusted, previously verified Shelfskip.app. The packager checks the signature and copies the libraries, driver manifest and matching notices. Check your original download separately: an ad hoc signature only checks integrity. Newer Homebrew bottles can raise the minimum macOS version.

Use ⌘K for the command palette, ⌘F to search and ⌘, for Settings. Narrowing the window moves navigation to the top, then the bottom. Click the handle on a sidebar item to move it. Click the title of an episode to see the series.

**Unreleased:** If a server denies access or reports a different viewer, Shelfskip hides its saved catalogue and previews, even after a restart. A paired server can still show the titles it allows. Open **Downloads** to play a saved copy, use **Switch user** to change accounts, or refresh Home after access returns. A temporary outage keeps the last available catalogue visible.

**Unreleased:** The buttons on a title page stay on one row and move into **…** when the window is narrow. A filled bookmark means the title is on your Watchlist. Choose a copy below, then select the line beside it to see the video, audio and subtitle tracks. A library keeps its sort, filter and grid or list in one toolbar, with **Refresh** in **…**. Commands opens with ⌘K. Press ⌘? to see the current shortcuts.

**Unreleased:** Open **Settings → Customization** for the theme, grid or list view and sidebar. **Libraries** groups shared choices under **Shelfskip Default**. Hold time stays in **Accessibility**. Choose the keyboard button beside **Settings** to edit shortcuts. **Help → Release Notes** opens the same page as **Settings → Release Notes**.

**Unreleased:** While the player is in front, Shelfskip looks for Cast devices, and **Cast** appears at the top of the player when it finds one. A device disappears after two missed searches. macOS asks for local network access the first time you play a title. If you don’t allow it, **Cast** links to the setting. This has only been checked with test devices.

Libraries start in title order and remember your last sort on this Mac. Choose **Release date** to see the latest premieres first, or **Date added** to see recent additions. The number on a series or season shows how many episodes remain. The bar at the bottom shows your progress when the server provides the total.

During playback, press I for live stats or H to hide the bottom controls in a window. The circular buttons seek ten seconds. Left, Right and the wheel over the timeline seek five seconds. Hold Q to stop, W to mark watched and advance or U to mark unwatched and stop. Release before the ring fills to cancel. The default hold is three seconds. Change it in Settings. **Unreleased:** Deband is B and deinterlace is D. The volume number shows only while you change it or above 100%.

**Unreleased:** While playing on this Mac, open Playback and choose the Picture in Picture icon, or minimize the player while a title is playing. The video moves to macOS’s own Picture in Picture window, above other apps and full-screen Spaces, and the main window returns to the library. Select the return control to continue in the player at the same position, in full screen if you started there. Closing the small window saves your position and stops playback. Playing another title opens it in the main window. When macOS can’t open its own window, Shelfskip supplies a floating one with play and pause, ten-second skips, a seek bar, and audio controls. Live channels don’t offer seeking. Cast and group playback stay in their own controls.

**Unreleased:** To lower the quality of an online video, open **Playback → Quality**. When downloading, choose **Original**, **1080p** or **720p**. In **Live TV**, select a programme, then **Record** or **Record series**, if your server and account allow it. A red dot marks programmes that will record.

**Unreleased:** In **Settings → Playback**, **Hide controls after** sets how long idle controls stay up, and **Buffer** sets how much video Shelfskip holds ahead. If the server goes away and the buffer runs out, the picture holds and shows **Reconnecting…** until playback resumes.

Scroll over the picture to change volume by 2% per step. The player starts at 50% and remembers the last level and mute setting on this Mac. You can boost to 120% for the current title. The next title starts at no more than 100%. The system volume stays unchanged. A receiver decoding passthrough audio may bypass the player’s volume and mute controls.

The Mac player renders at the window’s backing resolution. **Unreleased:** With **Video output** set to **Automatic**, HDR10 and HLG titles play in HDR on a display with HDR headroom, and tone map to SDR elsewhere. Choose **Tone map to SDR** to turn HDR off. Dolby Vision profile 5 is drawn directly from the hardware decoder. If the Mac can’t show its colours, Shelfskip warns you and keeps playing the original. Choose a lower **Quality** to ask the server to convert it. HDR brightness hasn’t been checked on an HDR display yet. Press **I** and compare **Color → Source** with **Output**.

Select Off to turn off upscaling filters, or choose NVScaler, Anime4K, ArtCNN C4F16 or ArtCNN C4F32. For Apple’s OpenGL renderer, the [packager](mac_shaders.py) builds fragment versions of NVScaler and ArtCNN from the pinned upstream shaders.

**Unreleased:** Choose Anime4K in Playback, then click a mode in **Fast** or **HQ**. **Upscale only** keeps the original Anime4K behavior. During playback, Shelfskip saves a new preset for the library only after the renderer confirms it ran. To set a preset before playing anything, choose **Settings → Library defaults → Video shader → Anime4K**, then use **Preset**. Changing the preset leaves the audio and subtitle languages alone.

Press **I** to show Video, Audio, Color, Performance, Buffer and App together. **Rendered** measures the picture without black bars. **Active preset** shows what ran, and **Unknown** means the player has no reading. In a short window, press **I** again or close Stats to bring the controls back.

## Redistribution

The default build commands produce development packages. Before distributing binaries, check the licences and notices for the exact libraries you bundled, including FFmpeg and its dependencies. Provide the corresponding sources and build scripts. See the [manual release procedure](desktop-release-usage.md) for signing and verification.
