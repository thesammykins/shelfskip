# Shelfskip

**An open-source Plex and Jellyfin client for Android TV, Google TV, phones, foldables, tablets and Android XR, with an experimental [Meta Quest 3 app](#meta-quest-3).**

Watch movies and TV shows from your Plex or Jellyfin server on your device or cast them to a TV. Save a season or a playlist for a trip. With Plex you can also watch with friends.

**[Download for Android](https://github.com/thesammykins/shelfskip/releases/latest/download/shelfskip.apk)** · [Meta Quest 3 (experimental)](https://github.com/thesammykins/shelfskip/releases/tag/build-556) · [Android release notes and checksums](https://github.com/thesammykins/shelfskip/releases/latest) · [Changelog](CHANGELOG.md)

The Android APK runs on ARM devices with Android 10 or later, including Android XR.

**Do not delete Jellyfin collections in Android build 628.** Deleting a folder-based collection can also delete the films. [Update to 629](https://github.com/thesammykins/shelfskip/releases/tag/build-629) to block collection deletion.

[Shelfskip for Windows, macOS and Linux](desktop/README.md) is available as source. There is no public desktop installer yet.

![Google TV with Inside Orion selected in Continue Watching and 31 minutes left](docs/screenshots/tv.webp)

*The Android screenshots show the [0.1.242 Home screen](https://github.com/thesammykins/shelfskip/tree/49c79d099234770cafd453c321de9f54d86bcc3b7d078ec58015986950b79457) running on emulators with a fictional library and NASA artwork. [See all five Quest rooms](#meta-quest-3).*

## Find something you can finish

Choose the clock beside Continue Watching to pick a time limit for that row. If you have half an hour, *Earth and Moon* fits with 18 minutes left. *Inside Orion* needs another minute. Choose **Any length** in the list to see everything again.

If you’ve finished with a title, [take it off Continue Watching](docs/android.md#continue-watching) from the **…** menu on its card. **Series** opens the show on that episode.

In [Search](docs/android.md#search), you can look for people, genres, collections and playlists. If you can’t remember a title, [describe the story](docs/android.md#describe-a-title) instead. **That feature is optional, needs Plex and sends your words to Wikipedia, which also sees your IP address.** Shelfskip asks first, and managed or restricted viewers don’t get it.

## Phones, foldables and tablets

On supported devices, swipe down on a Plex or Jellyfin video to open it in [picture-in-picture](docs/android.md#picture-in-picture) while you browse Shelfskip. A paused video stays paused.

On a phone, swipe through Continue Watching above the bottom navigation bar. Unfold the screen to see the other titles in progress beside the one you’ve selected.

<p>
  <img src="docs/screenshots/phone.webp" width="30%" alt="Pixel 9 with navigation along the bottom">
  <img src="docs/screenshots/fold.webp" width="65%" alt="Unfolded Pixel 9 Pro Fold with a list of unfinished films beside Inside Orion">
</p>

In landscape on a tablet, the shelves stretch across the screen and navigation stays on the left.

![Pixel Tablet in landscape showing Continue Watching and Recently Added Movies](docs/screenshots/tablet.webp)

## Getting started

Choose **Plex** or **Jellyfin** when you first sign in. To switch viewers or add another account, open **[More](docs/android.md#more) → [Profiles](docs/android.md#profiles)**. You’ll also find Downloads and Settings in More.

For [Jellyfin](docs/android.md#jellyfin), pick a nearby server or enter its private IP address. Use **Custom address** for a domain, port or base path. [Check the connection options](docs/android.md#local-jellyfin-setup) before allowing unencrypted HTTP on a trusted network. Approve the Quick Connect code or choose **Use password**.

To [update Android](docs/android.md#updates) from 0.1.259 onwards, open **Settings → App updates → Check for update**. On 202, 208 or 242, download the [Android APK](https://github.com/thesammykins/shelfskip/releases/latest/download/shelfskip.apk) once and choose **Update**. **Uninstalling removes your downloads.** For Meta Quest 3, use the [separate experimental release](#meta-quest-3).

[Watch offline](docs/android.md#watch-offline) with Plex or Jellyfin. When Shelfskip can’t reach your server, **More → Downloads** shows only the files you can play. Jellyfin must allow downloads for your account.

Downloads groups matching Jellyfin series across libraries. Older Plex downloads show **Watched** as soon as playback reaches the end, even offline.

### Plex

1. On TV, scan the QR code or enter the code at [plex.tv/link](https://plex.tv/link). On a phone or tablet, tap **Open plex.tv**, approve the app in your browser and return to the app.
2. Choose your Plex Home user and server if prompted.
3. Open a movie or episode and press **Play**. During playback you can switch audio tracks, choose subtitles and adjust the timing of either one.

On Android, [browse several Plex servers together](docs/android.md#several-plex-servers) in Home, Library and Search. Choose **All servers** or filter to one. Each copy keeps its own place.

**New in 0.1.628:** [turn off a Plex server](docs/android.md#turn-a-plex-server-off) for your profile without losing completed downloads. [Library](docs/android.md#library-progress) shows how many episodes you have left and how far you’ve watched. On Jellyfin, [watch together with SyncPlay](docs/android.md#jellyfin-syncplay). If you use both servers, [pair their libraries](docs/android.md#paired-libraries) into one list.

In **Settings → Appearance → [Home shelves](docs/android.md#home-shelves)**, you can drag rows into order, hide them, choose wide cards or posters and add Watchlist to the menu. On Jellyfin, you can also choose what each library shows first. On supported displays, **Appearance** also lets you switch between **Grain** and **Frosted** poster backgrounds.

**Suggested for you** on Home lists titles your server relates to what you last played. In Library, you can [play or shuffle a whole library and pin a filtered view to Home](docs/android.md#library). On TV, tablets and open foldables, you can pin a library to the menu too. You can also [make and change playlists and collections](docs/android.md#playlists-and-collections).

[Live TV](docs/android.md#personal-live-tv) shows channels from your server’s tuner or playlist. Choose a programme that’s on now to watch it. If your server lets you record, choose **Record** on a later programme in the guide. On Plex this needs Plex Pass, and **we haven’t tested it on a real Plex DVR**.

## Playback quality

On Android, open **Playback → Quality** to choose another copy or ask Plex or Jellyfin to convert the video for this viewing. [Available qualities and limits](docs/android.md#playback-quality)

Shelfskip starts with Original and asks before converting a file it can’t play. [Auto quality](docs/android.md#automatic-conversion) asks separately before lowering quality for a slow stream. You can answer after playback resumes. If you turn it on, Shelfskip checks when it can return to Original.

## Android playback controls

Use your headset or [Android’s media controls](docs/android.md#android-playback-controls) to pause and resume Plex and Jellyfin videos. If you unplug your headphones, the video stays paused until you press Play.

On a phone or tablet, turn on **Settings → Playback → Play with screen off** to keep listening. For one video, open picture-in-picture before you turn off the screen.

Choose how far [each skip goes](docs/android.md#android-playback-controls), rewind a little after a pause, or swipe for brightness and volume. In the player you can boost quiet dialogue, fill the screen and see [what plays next](docs/android.md#queue) in a playlist.

## Audio language

For Plex and Jellyfin on Android, Shelfskip prefers the original audio when the server identifies it. Choose a language in **Settings → Playback → Audio language** or open **More actions → Audio language** on a series page. A track you pick in **Audio & subtitles** takes priority for that movie or episode. [How audio choices work](docs/android.md#audio-language)

## Versions and casting

When Plex has several copies of a title, Shelfskip considers your display and hardware decoder. It only uses streaming speed to choose a copy if you turn on **Auto quality**. Choose **Play version** to pick a copy yourself. Plex shares a bookmark across library items with the same Plex identifier (GUID) and edition.

On Plex and Jellyfin, choose **Go to series** on an episode to open its season. If the [show spans HD and UHD libraries](docs/android.md#separate-hd-and-uhd-libraries), you can browse matched episodes together.

After Plex syncs both copies, Continue Watching shows one card even when Shelfskip matched the episodes by number.

On Android, [sort and filter your Jellyfin library](docs/android.md#jellyfin-library-actions), mark a season watched, or play a collection or video playlist.

To [cast a Plex or Jellyfin stream](docs/android.md#google-cast) from a phone, tablet or foldable with Google Play services, tap **Cast**, choose the TV, then confirm the quality with **Cast**. Keep your device on the same Wi-Fi as the TV. It relays the video so your server credentials stay off the TV. Tap **Play here** to continue on your device at the TV’s position. You can’t cast downloads.

**Original** sends the file unchanged, including 4K if the receiver can play it. If it can’t, choose another copy or ask your server to convert the stream to 1080p or 720p. While casting, open **Quality**, pick a version and tap **Change quality**. **We haven’t tested a physical Cast receiver.**

When a cast episode finishes, **Up Next** offers the next episode on the sending device. To watch it on the TV, cast again.

[Direct Stream](docs/android.md#direct-stream) keeps the original picture when only the file format or audio needs to change. For a compatible MKV, choose **Direct Stream** to cast in 4K with the selected soundtrack. To cast with subtitles, choose a conversion that lists them.

To try [AirPlay](docs/android.md#airplay-experimental) with a Mac, turn on **Settings → Playback → AirPlay (experimental)**. It’s off by default. The Cast list includes receivers that require an AirPlay password. We haven’t tested password pairing with a real receiver or playback on Apple TV.

## Subtitles and downloads

To search online with Plex, open **Subtitles → Find subtitles** and choose a language. You can also do this [before the film starts](docs/android.md#details). Plex saves a result when you select it. Under **Settings → Subtitles → Subtitle provider**, you can choose OpenSubtitles via Stremio instead. Stremio receives the IMDb ID and, for episodes, the season and episode numbers. Browser-only providers search by title and episode and leave Plex as the in-player provider.

On Jellyfin, **Find subtitles** uses the subtitle plugins on your server. You need permission to edit subtitles there. The result plays for this viewing and isn’t saved.

Save a movie, an episode, a season, a whole show, a playlist or a collection. Choose a download quality to see the space needed and how many titles fit. On Android, if you resume an original on internal storage, the estimate counts only the bytes left to download when the source still matches. Shelfskip can also save external SRT and WebVTT subtitles for the selected file.

On Android, Plex and Jellyfin streams and new downloads also support [external ASS, SSA and SMI subtitles](docs/android.md#external-subtitles). ASS and SSA keep their colours and positions when you play on this device.

You can pause a download, set a storage limit and save to an SD card or USB drive. **We haven’t tested a physical card, or downloads on a physical device with Android 10 to 13.**

If Plex is unreachable, choose **Downloads** on the connection screen. Shelfskip keeps your place locally and syncs progress when it can reach Plex again.

Plex ignores pauses up to and including one minute. Shelfskip [keeps those places on this device](docs/android.md#watch-offline) and stops retrying once Plex replies.

## Watch together

On Android, open **Party**. On eligible Plex accounts, choose **Watch Together** beside Play to invite friends who have access to the same movie or episode on the same server. Anyone in the room can pause or seek. This feature is experimental.

Tick each friend you want to invite.

Choose **Self-hosted** for separate libraries, playlists or host controls. Each viewer plays a compatible copy from their own Plex library and chooses their own audio and subtitles. Guests can request a pause. The host decides whether to pause for everyone.

Two people can connect directly over a local network or private VPN. For a group, [host a relay with Docker Compose](party-server/HOSTING.md). The guide includes a [two-client check](party-server/HOSTING.md#check-two-clients) and examples for [Nginx](party-server/HOSTING.md#nginx), [Caddy](party-server/HOSTING.md#caddy) and [Pangolin](party-server/HOSTING.md#pangolin).

Hosted parties use end-to-end encrypted playback messages and 24-character invites. If you still use 12-character invites, finish active parties before updating the relay and all devices together. See [how to join and what you share](party-server/README.md).

## Android XR and glasses

Use the standard Android APK in Android XR Home Space.

![Shelfskip in a floating window in the Android XR emulator](docs/screenshots/android-xr.webp)

With a RayNeo Pocket TV Pro and VITURE Luma Ultra glasses, the app runs on the TV box. The glasses act as an external display. The **Glasses** profile brings the shelves and controls closer to the centre of your view.

![Glasses profile on the Google TV emulator with an inset shelf and a navigation rail](docs/screenshots/glasses.webp)

## Meta Quest 3

[Download the experimental Quest 0.1.556 APK](https://github.com/thesammykins/shelfskip/releases/download/build-556/shelfskip-quest.apk) · [Release notes and checksums](https://github.com/thesammykins/shelfskip/releases/tag/build-556)

Watch in your own space with **Passthrough** or take a seat in one of five rooms. Choose **Browse** to open your library during playback and **Video** to return to the film. For side-by-side or over-under video, use **3D** to override the format Shelfskip detects.

These views are rendered from the room models and baked lighting in the released Quest APK. The screens show [NASA’s Orion Nebula](https://images.nasa.gov/details/PIA01322) for comparison. These are off-device renders, not headset captures.

![Gold Class with leather recliners, side tables and red curtains](docs/screenshots/quest-gold-class.webp)
*Gold Class*

| Cinema | IMAX |
| --- | --- |
| ![Cinema with a stepped stage and wall speakers](docs/screenshots/quest-cinema.webp) | ![IMAX screen above rows of blue seats](docs/screenshots/quest-imax.webp) |
| **Theatre** | **Living room** |
| ![Theatre with floor speakers, acoustic panels and a recliner](docs/screenshots/quest-theatre.webp) | ![Living room overlooking the city at dusk](docs/screenshots/quest-living-room.webp) |

**We haven’t tried this build, or updating to it, on a headset.** The download is about 56 MB and takes about 135 MB once installed. If you use 0.1.237, you can stay on it until we have.

This version replaces the separate windows in [the 0.1.208 build](https://github.com/thesammykins/shelfskip/releases/tag/build-208). Stay on 208 if you prefer them. If Android reports a signature conflict, stop. Uninstalling deletes your downloads.

## Report a bug

[Open an issue](https://github.com/thesammykins/shelfskip/issues/new?template=bug_report.yml) with the steps that lead to the problem, your Shelfskip version and your device. Issues are public, so leave out server addresses, account names and tokens.

Open **Settings → Report a problem** to read the [diagnostic report](docs/android.md#report-a-problem) before attaching it. It stays on your device until you share it.

## Build from source

Use a development device without the public app installed. Debug builds use a different signing key and can’t update a public installation. Don’t uninstall to work around this: you’ll lose your downloads.

Install JDK 21 and the Android SDK with Platform 37.2, Build Tools 36.0.0, Platform Tools and NDK 27.0.12077973. Gradle configures Quest even when you only build Android, so both builds need the NDK. Set `ANDROID_HOME` to the SDK directory and put its `platform-tools` directory on your `PATH`. With one device connected and USB or wireless debugging authorised, run these commands from the repository root:

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The Android APK includes `arm64-v8a` and `armeabi-v7a`. For Quest 3, build the separate ARM64 APK:

```sh
./gradlew :quest:assembleDebug
adb install -r quest/build/outputs/apk/debug/quest-debug.apk
```

Use debug builds for development only. Run `./gradlew verify` to check compilation, Android lint, formatting and module boundaries.

Source builds of Android and Quest now include [Shelfskip Cue](assets/cue/specimen.png), our typeface and icons. These changes aren’t in the published APKs yet.

For another Shelfskip app, copy [assets/cue](assets/cue). Use the [TrueType files](assets/cue/res/font) as the primary family at weights 400 through 800, with system fallback for missing characters. The [SVG icons](assets/cue/svg) use `currentColor`. The [editable source](assets/cue/project.json) contains both sets of drawings. App builds don’t need the editor.

## Licence

Shelfskip’s source is licensed under [GPL-3.0-or-later](LICENSE). The immersive Quest APK also includes Meta Spatial SDK 0.15.0. See the [SDK licence](quest/src/main/assets/licenses/meta-spatial-sdk/LICENSE) and [third-party notices](quest/src/main/assets/licenses/meta-spatial-sdk/notices.html). Shelfskip is an independent client and isn’t affiliated with Plex.

<details>
<summary>Screenshot credits and devices</summary>

The 0.1.242 demo uses the same Home UI as the Android release candidate with sample data in place of Plex. Google TV, the Glasses profile, Pixel 9, Pixel 9 Pro Fold and Pixel Tablet ran on Android 16 emulators. The landscape and window controls in the Android XR screenshot are part of Google’s Android 14 XR emulator. The images don’t show a physical headset or a view through the lenses.

Library artwork comes from the [NASA Image and Video Library](https://images.nasa.gov/).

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
