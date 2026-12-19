# Shelfskip for Android

These steps cover [Android 0.1.303](https://github.com/thesammykins/shelfskip/releases/tag/build-303). The [experimental Quest app](../README.md#meta-quest-3) has a separate release.

## Playback quality

Start a movie or episode as usual. Shelfskip starts with an original file. If playback buffers, open **Playback → Quality** and pick a lower bitrate. The check marks the current stream. Choose a file without **Convert** to return to direct playback.

Plex and Jellyfin can offer other copies of the same edition or convert the stream up to 1080p at 8 Mbps, 720p at 4 Mbps or 480p at 1.5 Mbps. The choices depend on the source, server permissions and selected tracks. An embedded subtitle can rule out conversion. Quality stays hidden for downloads and when there’s no alternative.

The player keeps your place and stays paused if you paused it. If a switch fails, it tries the previous stream again. This choice applies only to the current viewing. Cast and AirPlay have their own quality controls.

## More

Home, Library and Search stay in the main navigation. Choose **More → Profiles** to switch viewers, or **More → Settings** for preferences and updates. On a phone, More opens from the bottom. On a larger screen with a navigation rail, it opens beside the rail. On TV, press OK on More, then use Up and Down to choose a row. Back closes the menu without changing pages.

On both Plex and Jellyfin, **Downloads** comes first in **More**. If Plex is unreachable, you can still open Downloads directly from the connection screen. On Plex, **Party** appears in More when watch parties are enabled. To add **Watchlist**, turn on **More → Settings → Appearance → Home shelves → Watchlist in menu**.

## Profiles

On first launch, choose [Plex](../README.md#plex) or **Jellyfin**. To change accounts, open **More → Profiles**.

- Choose **Switch Plex user** to pick another Plex Home viewer on a linked account. Enter the viewer’s PIN if prompted.
- Choose **Add Jellyfin account** for another viewer or server. Each saved entry shows the username and server name. Select an entry to switch without signing out.
- To remove the active Jellyfin login from this device, choose **Sign out of Jellyfin** and confirm the server name.

## Jellyfin

Browse Home or Library, or use Search to find a movie or episode. Shelfskip starts with the original file and reports progress to that Jellyfin viewer. You can [change playback quality](#playback-quality) or [watch offline](#watch-offline) if your server allows it. Casting and watch parties require Plex.

Use **More → Settings → Appearance → Home shelves** to reorder or hide libraries for this viewer. If a shelf fails to load, the others stay available. Open Home again to retry. In Library, **Try again** reloads the failed page. Returning from a title refreshes that card. Search loads more results as you scroll past the first 60.

Continue Watching and Details check the server and any progress still waiting to sync. If you’ve saved the same original and Jellyfin still allows it, Shelfskip plays that file. **Episode autoplay** controls Up Next for both streams and downloads. Download both episodes before going offline.

### Local Jellyfin setup

Choose **Jellyfin** at sign-in or **Profiles → Add Jellyfin account**. Allow local network access if Android asks. Check the address beside your server’s name before selecting it. If the server doesn’t appear, choose **Search again** or enter its address yourself.

| If you know | Choose | Example |
| --- | --- | --- |
| Your server’s private IP | Enter IP address | `192.168.1.20` |
| A domain | Custom address | `media.example.org` |
| An HTTPS port or base path | Custom address | `media.example.org:9443/jellyfin/` |
| A private HTTP address | Custom address | `http://192.168.1.20:8096/` or `http://192.168.1.20:8097/jellyfin` |

With just a private IP, Shelfskip tries HTTPS on port 8920. If the connection times out or the server refuses it, Shelfskip offers HTTP on port 8096. A domain uses HTTPS on port 443 unless you specify a port. Include `http://` for a custom HTTP port. Shelfskip won’t switch an explicit HTTPS address to HTTP or bypass a certificate error.

**Anyone who intercepts HTTP traffic can read your sign-in token or password.** Choose **Use HTTP for this server** only on a network you trust. Shelfskip limits HTTP to private IPv4 addresses (`10.x.x.x`, `172.16.x.x` to `172.31.x.x`, or `192.168.x.x`). Use HTTPS for domains and remote access.

Shelfskip starts **Quick Connect** automatically. Approve the code in a Jellyfin app where you’re already signed in, or choose **Use password**. If the server has Quick Connect disabled, Shelfskip asks for your username and password.

## Watch offline

On Android 14 or later, open a movie or episode and choose **Download**. Jellyfin offers the original file when the server allows you to download it. Season downloads and smaller converted copies require Plex.

For Jellyfin, choose **Unmetered only** or **Any network** in **More → Settings → Downloads**. This also changes queued downloads unless you picked a network for that transfer. New downloads include chapter times and available external text subtitles. Download older copies again to add those files.

Open **More → Downloads** with the same viewer and server. If Plex can’t connect at launch, choose **Downloads** on the connection screen. Wait for **Ready offline** before you leave. When the server is unreachable, the list hides transfers and missing files. A local server can still be reachable without internet access.

Play the saved copy from Downloads. Shelfskip remembers where you paused and marks the title watched at 90%. If your server goes offline while you stay on Wi-Fi, keep Shelfskip open. It retries every 15 seconds while progress is waiting to sync. Android can delay retries in the background. If you watched more recently on another device, its position wins. If you signed out, sign back in as the same viewer first.

## Picture-in-picture

On a supported phone, foldable or tablet, swipe down on the video to browse Shelfskip underneath it. This works with Plex and Jellyfin streams and downloads, with the controls visible or hidden. Swipe sideways to seek instead.

Tap the floating video to show Android’s controls. Expand it to return to full screen or close it to stop watching. If you paused before swiping down, the video stays paused at the same spot. Going to the Android Home screen opens picture-in-picture automatically only while the video is playing.

If an episode ends in picture-in-picture, expand the video to see Up Next. The autoplay countdown waits until you can see it.

## Audio language

On this device, Shelfskip remembers the audio track you pick for a movie or episode, including commentary. On Jellyfin, choose subtitles again when you resume.

On the series page, open **More actions → Audio language**. Choose **Use playback setting**, **Original language** or a language for that series. A track you picked for an episode still takes priority when you resume it.

When you switch languages in an episode, Shelfskip asks once per series whether to use that language for the **Whole series**. Choose **Just this once** or dismiss the question to keep the change for that episode alone. Commentary and tracks without a language tag don’t trigger the question.

For titles without a saved choice, **Settings → Playback → Audio language** defaults to **Original language**. Choose a language there to prefer it across the current profile and server. Subtitle settings stay separate. For example, you can use English subtitles while a Japanese film plays in Japanese, even if the English dub is the file default.

Shelfskip uses the server’s original audio flag or original language. If the preferred track is missing or unsupported, Shelfskip tries the original, then another playable track. Without reliable tags the dub may still play. Shelfskip avoids recognised commentary unless you select it or no other track can play.

## Plex Cast

Start an online Plex movie or episode on an Android phone, foldable or tablet with Google Play services. Downloads can’t cast. Keep the sender and Cast receiver on the same Wi-Fi. The sender relays the stream so the receiver never needs your Plex credentials.

Tap **Cast** in the player. Allow local network access if Android asks. Choose the TV, check the quality and tap **Cast** to start. Until you confirm, playback stays on your device. To switch while casting, open **Quality**, pick a version and tap **Change quality**.

| Quality | What the TV receives |
| --- | --- |
| Original (selected when available) | The file you’re playing, unchanged. |
| Another version | A different file from the same edition, if Plex has one. |
| Up to 1080p | A Plex conversion capped at 8 Mbps. This option is absent for 720p and SD sources. |
| Up to 720p | A Plex conversion capped at 4 Mbps. |

Direct casting requires a single MP4, M4V or WebM file. WebM works with Google Cast only. The receiver must support the file’s resolution and codecs. **Compatibility unknown** means you can try the original, including 4K, but the receiver might refuse it. For MKV, choose a different copy or ask Plex to convert the file. Shelfskip won’t start a conversion automatically.

Pause or seek from the sending device. Tap **Play here** to continue on it at the TV’s position. If the receiver rejects a quality change and the previous stream is still playing, choose **Keep watching**. If you lose the connection, playback pauses on your device at the last known TV position.

Both conversion limits were checked with a live Plex server. Handoff and quality switching were checked with a simulated receiver only. A physical Cast receiver remains untested.

## Plex AirPlay (experimental)

AirPlay is off by default. With Plex signed in, turn on **Settings → Playback → AirPlay (experimental)**. Shelfskip only looks for AirPlay receivers when this is on.

On your Mac, open **System Settings → General → AirDrop & Continuity**. Allow AirPlay from **Anyone on the Same Network** or **Everyone**. Keep both devices on the same Wi-Fi. If the Mac allows only **Current User**, Shelfskip names it under the list and explains which setting to change.

Tap **Cast** in the player, choose a receiver marked **AirPlay**, check the quality and tap **Cast** again.

- If **Require Password** is on, enter the receiver’s AirPlay password and tap **Connect**. Shelfskip remembers it with the pairing. If you see **That password didn’t match**, enter it again.
- If the Mac shows **AirPlay Request**, accept within 15 seconds. Enter the four-digit code it shows. Shelfskip sends it when you type the last digit. If the Mac stops taking codes, wait a few minutes before trying again.

Use **Original** for a compatible MP4 or M4V file. Otherwise choose **Up to 1080p** or **Up to 720p**. Changing quality reconnects to the Mac, which may ask you to accept again. After a conversion, Plex can refuse **Original** for several minutes, which can end the cast. This also affects Google Cast.

The sender ran against a Mac in a test harness. We haven’t tested password pairing with a real receiver, playback on Apple TV or casting from a physical Android device.

## Updates

From public Android 0.1.259 onwards, open **Settings → App updates → Check for update**. If a newer stable release is available, review the changes, choose **Download** with the version number, then **Install update**. Allow Shelfskip to install apps if Android asks, return and confirm **Update**. Checks are manual.

Builds 202, 208 and 242 check a different channel. Download [shelfskip.apk](https://github.com/thesammykins/shelfskip/releases/latest/download/shelfskip.apk) once and choose **Update** over your existing installation. Use the in-app check for later releases.

If you see **Different signing key** or Android reports a signature conflict, stop and get an update signed with the original key. **Uninstalling deletes your downloads.**

## Report a problem

Open **More → Settings → Report a problem**.

Shelfskip keeps a short record of recent errors on your device so a bug report can say what went wrong. Nothing uploads it. It leaves the device only when you share, copy or save it yourself.

The page shows the whole report. Read it before you send it anywhere:

- your device model, Android version and Shelfskip version
- the display’s size and refresh rate
- recent starts, crashes, playback failures and failed downloads, with the video and audio formats, decoder and error code involved, and whether the player opened for Plex or Jellyfin

It never includes titles, file names, server addresses, account names, tokens or device identifiers. The record holds at most 200 events in 48 KB, and older events drop off.

- **On a phone or tablet:** choose **Share report**, or **Copy report** and paste it.
- **On a TV:** choose **Send to phone** and scan the code with a phone on the same Wi-Fi. The phone opens a page with the report, a copy button and a link to the issue form. The page closes when you leave the code, and after five minutes at most. If your network keeps devices apart, choose **Save report** to write `shelfskip-report.txt` to the TV’s Downloads folder.
- **Clear record** deletes the record from the device.

To report a bug, [open an issue](https://github.com/thesammykins/shelfskip/issues/new?template=bug_report.yml), describe the steps and paste the report into the optional field.
