# Desktop preview packages

Launch [Shelfskip](../README.md) from the application menu and choose Plex or Jellyfin. Video plays inside the Shelfskip window on Linux, Windows and macOS. Double-click the picture to toggle fullscreen.

**Unreleased.** Each download includes the player and codecs. You don’t need to install mpv, Homebrew or a codec pack. Keep the app together and replace the entire previous preview. Checksums detect damaged downloads. They do not establish who built them.

For source builds only, use stable Rust with Cargo, a C compiler and Python 3.9 or newer. Run commands from the checkout root. Each build uses `desktop/Cargo.lock` and writes a package and a SHA-256 file to `desktop/target/packages/`.

## Linux

On Debian 13 x64, verify the unsigned package with `sha256sum -c ./*.deb.sha256`, then run `sudo apt install ./shelfskip_*.deb`. Apt installs the GTK runtime and the SVG loader for the built-in Cue icons, even with recommended packages disabled. Start `shelfskip` in a graphical session with OpenGL. This preview was exercised under X11. Remove with `sudo apt remove shelfskip`.

To build on Debian 13, install `build-essential dpkg-dev pkg-config libadwaita-1-dev libgtk-4-dev libfontconfig-dev libgl-dev libx11-dev patchelf libmpv2`. Run `python3 desktop/packaging/package.py linux`. The package keeps its own player libraries in `/usr/lib/shelfskip` and their notices in `/usr/share/doc/shelfskip/copyright`.

For CachyOS and other Linux x86-64 desktops, see [installing the private Flatpak bundle](flatpak/README.md).

## Windows x64

Cross-compile on Debian 13 with `curl`, `nsis` 3.11, `7zip`, `zstd`, `python3-cairosvg`, `python3-pil` and `g++-mingw-w64-x86-64-posix`. Run `rustup target add x86_64-pc-windows-gnu`, then `python3 desktop/packaging/package.py windows`. This builds the [Windows shell](../windows/main.rs) with the shared Rust host. Cue fonts, icons and sign-in artwork are embedded at build time.

On Windows 11, compare `Get-FileHash .\Shelfskip-*-windows-x64-unsigned.exe` in PowerShell with the supplied checksum. Close Shelfskip before running the **unsigned** installer. Windows may show an unknown publisher warning. It installs for your account in `%LOCALAPPDATA%\Programs\Shelfskip` and adds a Start menu shortcut. Remove it through Settings → Apps → Installed apps. The uninstaller leaves personal settings alone.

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

Set the shader and track languages under **Settings → Libraries** or **Playback settings → Library defaults**. Choose **Anime4K** to see the **Preset** row. **Upscale only** keeps the original Anime4K behaviour. Earlier previews can’t read profiles saved with the new presets.

To try a preset on the current video, open **Playback settings → Shader → Anime4K**. Choose A, B, C, A+A, B+B or C+A from the **Fast** or **HQ** row. Shelfskip saves the change for that library once the player confirms the preset is running. Choose **Off** to clear it.

Press **I** to see Video, Audio, Color, Performance, Buffer and App together. Compare **Source** with **Rendered**, which excludes the black bars. **Active preset** appears only when the renderer confirms it. **Unknown** means the player didn’t supply a reading.

NVScaler, Anime4K and ArtCNN use mpv’s graphics renderer. mpv can fall back to a software graphics adapter; **Decoder** describes video decoding separately. ArtCNN’s **Passes** counts matching shader stages in the renderer’s report. A count of eight does not tell you which adapter ran them or how long a frame took.

**NVIDIA RTX VSR** is separate: it requires D3D11, hardware decoding to 8-bit NV12 and a compatible NVIDIA driver. RTX only shows as active when the driver accepts it and the filtered picture grows.

The installer includes [libmpv with FFmpeg](https://github.com/shinchiro/mpv-winbuild-cmake/releases/tag/20261210) and the [Vulkan loader](https://packages.msys2.org/package/mingw-w64-ucrt-x86_64-vulkan-loader). The loader does not replace a GPU driver. The script checks the downloads against pinned SHA-256 values before extraction. `Notices.txt` includes the upstream locations, licensing terms and Rust dependency inventory.

## macOS

On Apple Silicon with macOS 15 or newer, verify with `shasum -a 256 -c ./*.zip.sha256` from the download directory. Expand the ZIP and move Shelfskip.app to Applications. The app is ad hoc signed, without Developer ID or notarization. Gatekeeper may block downloaded copies.

Build on Apple Silicon with Swift 6 and the macOS 15 SDK or later. Run `python3 desktop/packaging/package.py macos` at the repository root. The [SwiftUI window](../macos/Shelfskip.swift) links the shared Rust host. The package includes libmpv, FFmpeg, MoltenVK and their linked libraries under `Contents/Frameworks`, plus Cue, the driver manifest, Shelfskip icon and notices under `Contents/Resources`.

The packager normally uses Homebrew’s mpv on the build machine. To reuse a known codec build, set `SHELFSKIP_MPV_APP` to the absolute path to a trusted, previously verified Shelfskip.app. The packager checks the signature and copies the libraries, driver manifest and matching notices. Check your original download separately: an ad hoc signature only checks integrity. Newer Homebrew bottles can raise the minimum macOS version.

Use ⌘K for the command palette, ⌘F to search and ⌘, for Settings. Narrowing the window moves navigation to the top, then the bottom. Click the handle on a sidebar item to move it. Click the title of an episode to see the series.

**Unreleased:** If a server denies access or reports a different viewer, Shelfskip hides its saved catalogue and previews, even after a restart. A paired server can still show the titles it allows. Open **Downloads** to play a saved copy, use **Switch user** to change accounts, or refresh Home after access returns. A temporary outage keeps the last available catalogue visible.

Libraries start in title order and remember your last sort on this Mac. Choose **Release date** to see the latest premieres first, or **Date added** to see recent additions. The number on a series or season shows how many episodes remain. The bar at the bottom shows your progress when the server provides the total.

During playback, press I for live stats or H to hide the bottom controls in a window. The circular buttons seek ten seconds. Left, Right and the wheel over the timeline seek five seconds. Hold Q to stop, W to mark watched and advance or U to mark unwatched and stop. Release before the ring fills to cancel. The default hold is three seconds. Change it in Settings.

Scroll over the picture to change volume by 2% per step. The player starts at 50% and remembers the last level and mute setting on this Mac. You can boost to 120% for the current title. The next title starts at no more than 100%. The system volume stays unchanged. A receiver decoding passthrough audio may bypass the player’s volume and mute controls.

The Mac player renders in SDR at the window’s backing resolution. Select Original to turn off upscaling filters, or choose NVScaler, Anime4K, ArtCNN C4F16 or ArtCNN C4F32. For Apple’s OpenGL renderer, the [packager](mac_shaders.py) builds fragment versions of NVScaler and ArtCNN from the pinned upstream shaders.

**Unreleased:** Choose Anime4K in Playback, then click a mode in **Fast** or **HQ**. **Upscale only** keeps the original Anime4K behavior. During playback, Shelfskip saves a new preset for the library only after the renderer confirms it ran. To set a preset before playing anything, choose **Settings → Library defaults → Video shader → Anime4K**, then use **Preset**. Changing the preset leaves the audio and subtitle languages alone.

Press **I** to show Video, Audio, Color, Performance, Buffer and App together. **Rendered** measures the picture without black bars. **Active preset** shows what ran, and **Unknown** means the player has no reading. In a short window, press **I** again or close Stats to bring the controls back.

## GitHub Actions

[Check desktop packages](../../.github/workflows/desktop.yml) builds from the same commit on the `actions/desktop-package-check` branch. Debian and Flatpak check their installed copies, and macOS verifies its ad hoc signature and loads the bundled player with Homebrew access blocked. Windows x64 is cross-built and checksummed; the workflow does not install it on Windows. The workflow does not upload installers, use release signing credentials or publish a release.

Before sharing a preview, install the downloaded package on a machine without mpv. Check `--check-mpv`, then launch the app normally, sign in, play a title, check that frames and time advance, stop playback and quit. On Mac, check the icon in Finder and in the Dock during playback. The CI library check alone cannot verify these steps.

Shelfskip uses GPL-3.0-or-later. Before redistributing the build outputs, audit all bundled notices, provide the complete corresponding sources and build scripts for the exact binaries (including FFmpeg and its dependencies), and arrange signing.

## WinGet release gate (unreleased)

On a disposable Windows x64 runner with PowerShell 7, check the private installer and its adjacent `.sha256` from the same build and checkout:

```powershell
pwsh -File desktop/packaging/check-winget.ps1 -Preview -Installer ./Shelfskip-0.1.0-windows-x64-unsigned.exe
```

This checks the installer hash and PE version, the HKCU uninstall registration, the pinned DLL bytes and libmpv runtime, and silent uninstall. It never creates a manifest. Do not use an existing user installation for either mode.

Before preparing the first public manifest:

- The release owner approves the public version (a new `0.1.x`), permanent `<Publisher>.Shelfskip` package ID, publisher name and hosting. Build from the clean matched desktop lineage at the approved release commit, never from a preview download. Keep the version, installer bytes and URL immutable once published.
- Record the input hashes and sources. The matched preview pins the shinchiro `20261210` archive (mpv `afd386480c`) and the MSYS2 UCRT64 Vulkan loader `1~1.4.370.0-1` in `package.py`. Audit the exact enabled FFmpeg dependencies, license notices and codec rights; clear public distribution and arrange exact corresponding source, patches and build scripts. If dependencies change, review and update the native checks together with the pins. Notices and upstream links alone are not a corresponding-source release.
- Arrange the owner's Authenticode signer and RFC 3161 timestamping. The public gate requires the approved trusted, timestamped signer on `Shelfskip.exe`, both DLLs, the NSIS uninstaller and the outer installer. Sign staged payloads before packaging and use NSIS's uninstaller/installer finalization hooks to sign the generated executables. The current preview packager does not do this. Renaming or signing only the unsigned preview wrapper does not create a release.
- After separate approval to make the installer and corresponding source public, confirm that both are available anonymously outside the private network. Use a versioned direct HTTPS installer URL and a public release page with an obvious corresponding-source link. Approve a release receipt based on the signing/build outputs, not on untrusted downloads.

The receipt is a JSON object with string fields `version`, `sourceRevision` (full Git SHA), `packageId`, `publisher`, `signerThumbprint`, `installerSha256`, `libmpvSha256`, `vulkanSha256` (all file hashes of the **signed** outputs), `installerUrl`, and `sourceUrl` (the release page). Keep the approved receipt with the release evidence; it contains no signing credentials. Run on clean Windows x64 with Git, PowerShell 7 and WinGet:

```powershell
pwsh -File desktop/packaging/check-winget.ps1 -Installer ./Shelfskip-0.1.1-windows-x64.exe -ReleaseReceipt ./approved-release.json -OutputDirectory ./winget-staging
```

The gate checks that the HTTPS download matches the signed file, exercises it locally and runs `winget validate` on the three manifests under `winget-staging/manifests/`. It neither uploads nor submits anything. If validation fails, discard that output. Before opening a [WinGet community manifest PR](https://learn.microsoft.com/windows/package-manager/package/repository), test the local manifest in Windows Sandbox and test an in-place update over the last supported install with a saved sign-in and playback state. For later versions, keep the same ID and uninstall key, and use a new version and manifest for each update. WinGet upgrades run the new installer; Shelfskip does not auto-update itself.
