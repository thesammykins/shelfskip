# Shelfskip desktop

**Unreleased source.** Choose Plex or Jellyfin, then select a title to see its details and available copies. The [Linux GTK 4 and libadwaita window](src/linux/mod.rs), [Windows app](windows/main.rs) and [Mac SwiftUI app](macos/Shelfskip.swift) use one [desktop host](src/lib.rs), the [shared Rust clients](../rust/core/src/lib.rs) and libmpv. The Android and Quest players still use Media3.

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

Add `-- --check-mpv` to the second command to print the mpv version and exit without opening a window. The [package instructions](packaging/README.md) cover Debian, Flatpak, Windows x64 and macOS, including signing and redistribution limits.
