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

## Desktop 0.1.6 preview

**Unreleased:** In **Settings → Home**, show or hide shelves, drag a shelf by its handle to move it, or focus the handle and press Alt+Up or Alt+Down (Option on Mac). Expand a shelf to choose wide cards or posters and how many titles to show. Jellyfin library shelves show up to 20 titles and can sort by recently added, recently released, unwatched, or A–Z. Plex sets the order of titles in its own Home shelves. **Reset Home shelves** restores the arrangement defaults. **Undo reset** brings your changes back until you make another shelf edit or sign out. The **Poster size** slider on Home resizes posters immediately and leaves wide cards alone. Shelfskip saves the arrangement and poster size for your viewer on this device.

**Unreleased:** Right-click a sidebar shortcut, or focus it and press **Shift+F10**. On Linux, open **Library** first. Move the shortcut within its group, hide it or open that library’s settings. Choose **Customize Sidebar** (**Customize shortcuts** on Linux) to bring it back. Hiding a shortcut leaves Home shelves alone.

**Unreleased:** The combined-library editor reads every page of the primary and paired servers’ video libraries, keeping their names and separate IDs even when names repeat. Reopen the editor to refresh renamed, added or removed libraries. A movie library cannot pair with a TV library. Pairing with an additional Plex server is not supported.

**Unreleased:** On Windows and Linux, choose a Settings page from the side list or, in a narrow window, the menu at the top. Resizing the window keeps the current page open. **Libraries → Shelfskip Default** groups settings shared across libraries.

**Unreleased:** In **Settings → Customization**, drag **Poster size** to preview artwork from Home as you resize it. You can also choose the library view, customize the sidebar or turn on **Show Watchlist**. Watchlist starts off. Hiding it leaves your saves and bookmark actions in place.

**Unreleased:** Press **⌘?** on Mac or **F1** or **Ctrl+?** on Windows and Linux to see your current keys, even while searching Commands. To change a key, open the keyboard button beside **Settings**. The [Mac guide](packaging/README.md#macos) covers the title page, libraries and Commands.

**Unreleased:** Open a season and choose **Watch Together**. If both libraries have the episode, choose **Play from** first. Hosting starts the first unwatched episode shown, or the first episode if you’ve watched them all. Guests join with an invite, then select the matching copy on the server they joined with. Leave the party before switching servers. On Jellyfin you can also create a SyncPlay group with the episode already queued.
