# Shelfskip desktop

**Private preview.** Choose Plex or Jellyfin, then select a title to see its details and available copies. The [Linux GTK 4 and libadwaita window](src/linux/mod.rs), [Windows app](windows/main.rs) and [Mac SwiftUI app](macos/Shelfskip.swift) use one [desktop host](bridge.md), the [shared Rust clients](../rust/core/src/lib.rs) and libmpv. The Android and Quest players still use Media3.

**Unreleased:** The three desktop apps use [Shelfskip Cue 1.001](../assets/cue/specimen.png). Linux and Windows embed the artwork at compile time. Mac loads it from the app’s resources. No font installation is needed.

## The package supplies the player

Use the self-contained package for your platform. You don’t need to install a player or codec pack. On macOS keep the entire app together. On Windows keep the DLLs beside the executable. Linux needs a graphical session with OpenGL. Remembering sign-in needs an unlocked system keyring.

The [loader](src/mpv.rs) looks for `Contents/Frameworks/libmpv.2.dylib` in the Mac app, `libmpv-2.dll` beside the Windows executable and `../lib/shelfskip/libmpv.so.2` relative to the Linux executable’s directory. Check the extracted package with `--check-mpv`, then play a title. Checking the version alone won’t catch a missing graphics driver.

## Build from source on Linux

For development, use stable Rust, GTK 4.18, libadwaita 1.7 and libmpv 2. On Debian 13 install `build-essential pkg-config libadwaita-1-dev libgtk-4-dev libfontconfig-dev libgl-dev libx11-dev librsvg2-common libmpv2`. Run these commands at the repository root:

```sh
cargo check --locked --workspace --manifest-path rust/Cargo.toml
cargo run --locked --manifest-path desktop/Cargo.toml --features linux-shell --bin shelfskip
```

Add `-- --check-mpv` to the second command to print the mpv version and exit without opening a window. The [package instructions](packaging/README.md) cover Debian, Flatpak, Windows x64 and macOS, including the build-only GitHub Actions check, signing and redistribution limits.

## Using the desktop app

Use Ctrl+K for commands or Ctrl+F for search (Command on Mac). On Linux you can also type to search, press F10 for the menu and Ctrl+, for Settings. Go back with Alt+Left (⌘[ on Mac). Refresh with F5 on Windows, Ctrl+R on Linux or ⌘R on Mac.

Hover over a Home card to preview the title in the banner. Click an episode’s title or logo to see the series. The format row below the selected copy shows only what the server reports.

**Unreleased:** A temporary outage leaves cached titles visible. If the server refuses access or reports a different viewer, Shelfskip hides that server’s saved catalogue until it confirms access again. To watch offline, choose **Remember me** when signing in, finish the download and open **Downloads**. A cached poster alone doesn’t mean you have a playable copy.

In a library, **Release date** puts the latest premieres first. **Date added** uses the date the server added each title. Shelfskip remembers your choice for that library. The number at the top right of a series or season counts unwatched episodes. The bar along the bottom shows your progress. A missing episode count doesn’t mean you finished the series.

Choose **Settings → Libraries** on Linux and Windows or **Settings → Library defaults** on Mac to set the shader, audio language and subtitle language. Changing tracks during playback affects only that video. A successful shader change, including Off, becomes the library default. A rejected filter leaves the saved default alone. See the [Windows](packaging/README.md#windows-x64) and [Mac](packaging/README.md#macos) controls.

**Unreleased:** Choose Anime4K to reveal the library’s **Preset** selector. During playback, choose A, B, C, A+A, B+B or C+A in the Fast or HQ row. **Upscale only** keeps the previous Anime4K setting. A restores detail, B uses softer restoration and C combines denoising with upscaling. The two-letter modes add another restoration step. If a mode needs a larger picture to run, the player waits for a confirmed pass before replacing the library default. Before going back to an older preview, change any new presets to Upscale only or Off. Older previews can’t read the new names.

Press **I** for Video, Audio, Color, Performance, Buffer and App. Compare **Source** with **Rendered** to check the picture size without black bars. **Active preset** reports what ran. **Unknown** means there’s no measurement, including when the player can’t tell whether the display received HDR.

To browse both servers, connect the second provider and pair the libraries that belong together. Only titles with matching identifiers can share a card. Copies of one cut appear below Resume. Choose a preferred provider per pair or let Shelfskip rank playable copies by quality. Different cuts keep their own positions. The command palette puts Resume before details. The local watchlist belongs to the current viewer.

| While watching on Linux | Action |
| --- | --- |
| Space or P, M | Pause or resume, mute |
| Wheel over the picture, 9 or 0 | Adjust the player volume in 2% steps |
| Wheel over the timeline, Left or Right | Seek five seconds |
| Up or Down, Page Up or Page Down | Seek one minute, change chapter |
| I, H | Toggle live playback stats, hide or show the bottom controls in a window |
| J or Shift+J, V, # | Cycle subtitles, toggle their visibility, cycle audio |
| F or double-click, Escape | Toggle fullscreen, close the open panel or leave fullscreen, then return to the library |
| Hold Q, W or U | Stop, mark watched and advance, or mark unwatched and stop. Release before the circle fills to cancel. The default is three seconds. Choose one to five in Settings → Accessibility. |

The same holds work with the mouse. Moving off the button, switching windows, opening playback options or changing videos cancels the hold. Release the key before trying again. Shelfskip handles the shortcuts itself and ignores personal mpv scripts and key bindings.

Shelfskip restores this device’s volume and mute setting before opening media. The first start uses 50%. Zero stays silent. You can boost local audio to 120% for one title. The next title starts at no more than 100%, including during autoplay. Cast uses the receiver’s controls and stops at 100%. Shelfskip doesn’t change the system mixer.

Volume changes the gain on decoded audio. It doesn’t measure loudness or balance quiet and loud scenes. Boost can clip loud peaks. Encoded HDMI passthrough bypasses software gain, so Shelfskip starts decoded when muted or below 100%. If passthrough is active, use the receiver’s volume and mute controls.

On Jellyfin, open **SyncPlay**, create or join a group, then browse together. The group controls the queue and playback clock. The Jellyfin dashboard identifies each desktop by its short computer name and the Shelfskip version. Restoring a saved sign-in keeps its device ID and refreshes the name before you play anything.

## Download, tune or watch together

| Feature | Behaviour and limits |
| --- | --- |
| [Downloads](../rust/core/src/downloads.rs) | The queue reserves space for the selected batch before starting. Interrupted transfers retry at the next sign-in. Paused copies stay paused. Shelfskip checks the original and the returned byte range before appending, and restarts from zero without a revision. Only complete originals play offline. Removing one keeps unsent viewing progress. |
| [Live TV](../rust/core/src/live.rs) | Personal Plex and Jellyfin channels, guide and tuning. Only Jellyfin supports booking or cancelling one showing. Live playback has no seek or watched state. The Linux check used a synthetic Jellyfin channel, not a physical tuner. |
| [Google Cast](../rust/core/src/cast.rs) | A temporary link lets one receiver read an MP4, M4V or WebM original with its first audio track and subtitles off. Playback stays local until the receiver accepts. The check used a simulated receiver. AirPlay and on-demand server conversion remain unavailable. |
| [Shelfskip parties](../rust/core/src/party.rs) | Self-hosted rooms. Each guest matches a copy and chooses tracks locally. The host controls playback and answers pause requests. This is separate from Jellyfin SyncPlay. |

## What the player can do

The [Rust core](../rust/core/src/lib.rs) signs in to Plex and Jellyfin, browses a catalogue and opens one original at a time. Jellyfin accepts a password or Quick Connect. Use HTTPS. HTTP requires explicit permission and a private or loopback IP address. Authentication stays in the server clients. The system keyring stores the active sign-in. Catalogue snapshots, images and progress use separate directories for each server, account and viewer.

The [library profile](../rust/profiles/README.md) follows the original, including when it opens from Search or Continue Watching. Plex Home viewers on the same account share that library's shader and language choices. Jellyfin users have separate profiles. If the client can't identify the library, it uses defaults without saving them. It never changes the server's language settings.

[The player worker](src/session.rs) passes private streams to libmpv. It starts video without waiting for external subtitles. If the preferred subtitle arrives late, the player selects it unless you’ve already chosen a track or turned subtitles off. Neither a seek nor a late subtitle changes your audio choice.

Windows uses `gpu-next` in a child window. Linux renders into a GTK GL area and tries VA-API and NVDEC before software decoding. **Tone map to SDR** targets BT.709 at 100 nits. Native HDR on Windows and Linux, HDMI passthrough and [Windows RTX processing](src/mpv/video/rtx.rs) still need hardware checks.

The [Unix renderer](src/mpv/render.rs) draws into the current GL context inside Shelfskip. The app loads the bundled libraries in the background after sign-in. The Mac surface is SDR. The [Mac packager](packaging/mac_shaders.py) converts NVScaler and both ArtCNN presets to fragment shaders for Apple’s OpenGL. Anime4K runs directly. Press I to compare the selected copy, decoded frames and rendered picture. A filter can be selected without running when the picture needs no enlargement.

**Unreleased:** On Linux, ArtCNN needs hardware OpenGL rendering with compute support. If the app detects a software renderer, it keeps playing with normal scaling. A software video decoder can still feed a hardware renderer. For verification, start Shelfskip with `SHELFSKIP_VIDEO_DIAGNOSTICS=1` and check the `Shelfskip OpenGL` line alongside the decoder and shader passes in Stats.

The player saves progress locally at the first frame, every ten seconds while playing and on pause, seek and stop. Opening a file and cancelling before the first frame leaves the previous bookmark alone. Jellyfin receives live session updates. Plex receives pause, stop and finish reports. A failed stream stays resumable. Once the player saves a new position, returning to the same Details page checks the server again before resuming. The previous position can’t override newer viewing on another device.

On exit the session waits for outstanding reports within a two-second budget, then leaves unsent progress for the next connection. Recovery checks the viewer, title and last viewing time before sending. [Jellyfin SyncPlay](../rust/syncplay/README.md) owns the shared queue and clock. It does not connect to a Plex party.

**Unreleased:** The desktop player keeps playing when a temporary progress report fails. If the connection carrying an original video drops, the player asks for the next missing byte and uses the existing buffer while it retries. If it cannot recover, the last played position stays resumable and the title is not marked watched. In Stats, the buffer time comes from libmpv and shows media ahead of the current position. It is separate from the 45-second cache target.

**Unreleased:** After watching offline, reopen Shelfskip online to sync your position. On Linux and Windows, Home updates the time left when the server confirms the save. On Linux and Mac, the local save notice stays clear of the playback controls when you reopen a download.

## Check shortcuts and recovery

Use a disposable Jellyfin server and two device IDs. After a seek, quit and read the position back from another session. Repeat with an abrupt exit and reconnect. Hold W across a focus change and check the watched state independently before trying a fresh hold. On Mac, enter fullscreen with F, leave with Escape and hold Q. The ring should fill; holding another key down should prevent the shortcut.
