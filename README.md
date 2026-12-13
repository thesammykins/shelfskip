# Shelfskip

**An open-source Plex client for Android TV, Google TV, phones, foldables and tablets.**

Watch movies and TV shows from your Plex Media Server, save a season for a trip or watch with friends. You’ll need a Plex account with access to a server.

**[Download for Android](https://github.com/thesammykins/shelfskip/releases/latest/download/shelfskip.apk)** · [Meta Quest 3 (experimental)](https://github.com/thesammykins/shelfskip/releases/latest/download/shelfskip-quest.apk) · [Release notes and checksums](https://github.com/thesammykins/shelfskip/releases/latest) · [Changelog](CHANGELOG.md)

The Android APK runs on ARM devices with Android 10 or later, including Android XR. **Offline downloads require Android 14 or later.**

![Shelfskip on Google TV, with Low Tide selected in Continue Watching and 40 minutes 20 seconds left](docs/screenshots/tv.jpg)

## Find something you can finish

Choose **Any length** in Continue Watching to cycle through time limits for that row. If you have 40 minutes, *Northbound* fits with 38:50 left. *Low Tide* needs another 20 seconds, so it appears at 41 minutes. Long-press the limit to clear it.

On a phone, navigation moves to the bottom. Unfold the screen to see the other titles in progress beside the one you’ve selected.

<p>
  <img src="docs/screenshots/phone.jpg" width="31%" alt="Phone layout with bottom navigation and a horizontal Continue Watching row">
  <img src="docs/screenshots/fold.jpg" width="66%" alt="Unfolded layout with four titles in progress beside the selected film">
</p>

*These native Compose previews use fictional titles and original AI-generated artwork. Progress bars and shelf edges differ slightly in the release.*

## Getting started

Install the APK for your device. If Android reports a signature conflict with a test build, stop. **Uninstalling removes your downloads.**

1. On TV, scan the QR code or enter the code at [plex.tv/link](https://plex.tv/link). On a phone or tablet, tap **Open plex.tv**, approve the app in your browser and return to the app.
2. Choose your Plex Home user and server if prompted.
3. Open a movie or episode and press **Play**. During playback you can switch audio tracks, choose subtitles and adjust the timing of either one.

## Playback and downloads

When Plex has several copies of a title, Shelfskip considers your display, hardware decoder and streaming speed when choosing a file. Different editions keep separate bookmarks.

Save a movie, an episode, a season or a whole show. Shelfskip can also save external SRT and WebVTT subtitles for the selected file. If Plex is unreachable, choose **Downloads** on the connection screen. Shelfskip keeps your place locally and syncs progress when it can reach Plex again.

## Watch together

Turn on **Settings → Account → Watch parties (experimental)** on each device, then open **Party**. Each viewer plays a compatible copy from their own Plex library and chooses their own audio and subtitles. Guests can request a pause. The host decides whether to pause for everyone.

Two people can connect directly over a local network or private VPN. For a group, [host a relay with Docker Compose](party-server/HOSTING.md). Hosted parties use end-to-end encrypted playback messages and 24-character invites. **Update the relay and all clients together.** Older 12-character invites won’t work. Finish active parties before restarting the relay.

On TV, the remote may skip the invite field or jump from the timeline to **End party**. Avoid **Next** on the last episode, as guests can get stuck waiting. See [how to join and what you share](party-server/README.md).

## Android XR, glasses and Meta Quest 3

Use the standard Android APK in Android XR Home Space.

With a RayNeo Pocket TV Pro and VITURE Luma Ultra glasses, the app runs on the TV box. The glasses act as an external display. The **Glasses** profile brings the shelves and controls closer to the centre of your view.

The experimental **Meta Quest 3** app runs on the headset itself. It opens video in a separate 2D window so you can keep the library open beside it. Horizon OS manages the windows.

<details>
<summary>Android XR and Glasses emulator screenshots from the earlier design</summary>

![Android XR Home Space on the Android XR emulator](docs/screenshots/android-xr.webp)

![Glasses profile on the Google TV emulator with an inset shelf and a navigation rail](docs/screenshots/glasses.webp)

</details>

## Build from source

Install JDK 21 and the Android SDK with Platform 37.2, Build Tools 36.0.0 and Platform Tools. Set `ANDROID_HOME` to the SDK directory and put its `platform-tools` directory on your `PATH`. With one device connected and USB or wireless debugging authorised, run these commands from the repository root:

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The Android APK includes `arm64-v8a` and `armeabi-v7a`. For Quest 3, build and sideload the separate ARM64 APK instead:

```sh
./gradlew :quest:assembleDebug
adb install -r quest/build/outputs/apk/debug/quest-debug.apk
```

Use debug builds for development only. Run `./gradlew verify` to check compilation, Android lint, formatting and module boundaries.

## Licence

The app is licensed under [GPL-3.0-or-later](LICENSE). It’s an independent client and isn’t affiliated with Plex.

<details>
<summary>Android XR and Glasses screenshot credits</summary>

The screenshots show the running app with a fictional library and simulated watch progress. Library artwork comes from the [NASA Image and Video Library](https://images.nasa.gov/). The landscape and window controls in the Android XR screenshot are part of Google’s Android XR emulator.

| Image | Credit |
| --- | --- |
| Orion Nebula (PIA01322) | NASA/JPL-Caltech/STScI |
| Earth and Moon (PIA00342) | NASA/JPL/USGS |
| Galactic centre (PIA03653) | NASA/JPL-Caltech |
| Neptune (PIA01492) and Pale Blue Dot (PIA00452) | NASA/JPL |
| Apollo 11 (S69-39961) | NASA |
| Small Magellanic Cloud (PIA16884) | NASA/CXC/JPL-Caltech/STScI |
| Io (PIA00583) | NASA/JPL/University of Arizona |
| Milky Way (PIA12348) | NASA/JPL-Caltech/ESA/CXC/STScI |

</details>
