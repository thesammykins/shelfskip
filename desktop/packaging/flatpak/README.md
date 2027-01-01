# CachyOS Flatpak preview

Build from a committed checkout as described below. Keep `Shelfskip-linux-x86_64.flatpak` beside its `.sha256` file. The bundle includes its own libmpv and FFmpeg; GNOME Platform 50 installs its graphics extensions through Flathub. Shelfskip itself is not on Flathub.

On CachyOS, install `flatpak` with `sudo pacman -S flatpak` if needed. Use the portal backend for your desktop session, and log back in if Flatpak was just installed. From the directory containing the bundle:

```sh
sha256sum -c Shelfskip-linux-x86_64.flatpak.sha256
flatpak remote-add --user --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo
flatpak install --user flathub org.gnome.Platform//50
flatpak install --user ./Shelfskip-linux-x86_64.flatpak
flatpak run --user com.sammykins.Shelfskip//preview
```

The first install needs internet access. Install a new bundle over the preview to update it. Remove it with `flatpak uninstall --user com.sammykins.Shelfskip//preview`; the command leaves app data in `~/.var/app/com.sammykins.Shelfskip`.

Check Plex or Jellyfin sign-in, playback with audio and subtitles, seeking, and offline playback of a downloaded title after restarting the app. The app needs a running Secret Service provider to remember credentials. Its default download folder is in its own sandbox and the app does not get general access to home or external media folders. **Unreleased:** Also choose a folder in Settings → Libraries, save a new title there, and check that the app can still play it after restarting. Check both the folder picker and the write; opening the picker alone does not prove the portal granted write access.

Start playback with scaling shaders off. Check the active decoder on H.264 and HEVC in playback stats and compare with software decoding. Use `flatpak --gl-drivers` to check the active driver, and `flatpak update --user` to refresh extensions if the host driver changed. Then try Anime4K and ArtCNN and check the active shader and dropped frames. The shaders are built in. NVIDIA NVDEC depends on the matching NVIDIA driver and sandbox device exposure; DRI access is granted, but broader device access is not. A successful `--check-mpv` does not prove video output, decode acceleration or shader performance.

To build from source, install `flatpak`, `flatpak-builder` and `desktop-file-utils` on the x86-64 runner, then run `bash desktop/packaging/flatpak/build.sh` and `bash desktop/packaging/flatpak/smoke.sh` from the committed checkout. The build provisions the SDK in the user installation and writes the bundle and checksum to `desktop/target/packages`. The smoke test uses a disposable installation and checks the installed launcher, icon and libmpv load without starting GTK. Verify GPU playback on CachyOS separately.
