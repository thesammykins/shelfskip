# Shelfskip

**An open-source Plex client for Android TV, Google TV, phones, foldables and tablets.**

Watch movies and TV shows from your Plex Media Server, pick up where you left off or download a season to watch offline.

See [what changed](CHANGELOG.md) for the new design, subtitles and experimental watch parties. The screenshots below show the earlier design.

## Android TV and Google TV

![Home on the Google TV emulator, with Inside Orion selected in Continue Watching](docs/screenshots/tv.webp)

*Google TV emulator with a demo library. The titles and viewing history are fictional.*

Use the remote to move through your shelves. The backdrop and synopsis follow the title you’ve selected. You can also browse collections and playlists, search your library or open a cast member’s page to see what else they’re in.

In **Settings → Home**, you can reorder or hide shelves, choose wide cards or posters for each row and add Watchlist to the menu.

## Phones, foldables and tablets

<p>
  <img src="docs/screenshots/phone.webp" width="31%" alt="Home on a Pixel 9 emulator with navigation along the bottom">
  <img src="docs/screenshots/fold.webp" width="67%" alt="Home on an unfolded Pixel 9 Pro Fold emulator with navigation down the side">
</p>

*Pixel 9 and unfolded Pixel 9 Pro Fold, both running in the Android emulator.*

On wider screens, navigation moves from the bottom to the side. During playback you can switch audio tracks, choose subtitles and adjust the timing of either one.

## Android XR

![Shelfskip Home in a window above a rocky landscape in the Android XR emulator](docs/screenshots/android-xr.webp)

*Candidate 190 demo in Android XR Home Space, captured on the Android XR emulator. This is the standard Android app, not a physical Quest capture.*

## XR glasses and Meta Quest 3

With a RayNeo Pocket TV Pro and VITURE Luma Ultra glasses, the app runs on the TV box. The glasses act as an external display. The **Glasses** profile brings the shelves and controls closer to the centre of your view.

![Glasses profile on the Google TV emulator with an inset shelf and a navigation rail](docs/screenshots/glasses.webp)

*Glasses profile on the Google TV emulator. This shows the layout, not a view through the lenses.*

The experimental **Meta Quest 3** app runs on the headset itself. It opens video in a separate 2D window so you can keep the library open beside it. Horizon OS manages the windows.

## Getting started

You’ll need an ARM device running Android 10 or later and a Plex account with access to a Plex Media Server. **Downloads require Android 14 or later.**

Once you’ve built and installed the app using the commands below, open it on your device.

1. On TV, scan the QR code or enter the code at [plex.tv/link](https://plex.tv/link). On a phone or tablet, tap **Open plex.tv**, approve the app in your browser and return to the app.
2. Choose your Plex Home user and server if prompted.
3. Open a movie or episode and press **Play**. To watch offline, download it while you’re connected. If the server is unreachable later, choose **Downloads** on the connection screen.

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
<summary>Screenshot credits</summary>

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
