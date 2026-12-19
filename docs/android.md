# Shelfskip for Android

These steps cover [Android 0.1.268](https://github.com/thesammykins/shelfskip/releases/tag/build-268). The [experimental Quest app](../README.md#meta-quest-3) has a separate release.

## Profiles

On first launch, choose [Plex](../README.md#plex) or **Jellyfin**. To change accounts later, open the person icon beside Settings. On TV, move focus to the icon to reveal **Profiles**. On a phone or tablet, tap it once.

- Choose **Switch Plex user** to pick another Plex Home viewer on a linked account. Enter the viewer’s PIN if prompted.
- Choose **Add Jellyfin account** for another viewer or server. Each saved entry shows the username and server name. Select an entry to switch without signing out.
- To remove the active Jellyfin login from this device, choose **Sign out of Jellyfin** and confirm the server name.

## Jellyfin

1. Choose **Jellyfin** at sign-in or **Profiles → Add Jellyfin account**.
2. In **Server address**, enter the HTTPS address where Jellyfin serves its API. For example, use `https://media.example.org` for a server at the root or `https://media.example.org/jellyfin/` if the base path is `/jellyfin`. The final slash is optional. Leave off `/web`, query parameters and fragments.
3. Choose **Quick Connect**. In a Jellyfin client already signed in as the viewer you want, open Quick Connect and approve the code Shelfskip shows. If Quick Connect is unavailable, choose **Use password**, enter your Jellyfin username and password, then select **Sign in**.

**Only have an HTTP address?** Android 0.1.268 rejects it before contacting the server, even on your home network. Adding a slash won’t help. Use an HTTPS endpoint your device trusts. Shelfskip doesn’t follow redirects, so enter the final server address directly.

Browse Home or Library, or use Search to find a movie or episode. Shelfskip plays the original file on your device and reports progress to that Jellyfin viewer. The device must be able to play the file. When you resume, choose audio and subtitles again. Server conversion, Cast, offline downloads and watch parties aren’t available for Jellyfin.

## Plex Cast

Start an online Plex movie or episode on an Android phone, foldable or tablet with Google Play services. Downloads can’t cast. Keep the sender and Cast receiver on the same Wi-Fi. The sender relays the stream so the receiver never needs your Plex credentials.

Tap **Cast** in the player. Allow local network access if Android asks. Choose **Quality** before selecting the TV, or change it while casting.

| Quality | What the TV receives |
| --- | --- |
| Original (default) | The file you’re playing, unchanged. |
| Another version | A different file from the same edition, if Plex has one. |
| Up to 1080p | A Plex conversion capped at 8 Mbps. This option is absent for 720p and SD sources. |
| Up to 720p | A Plex conversion capped at 4 Mbps. |

Direct casting requires a single MP4, M4V or WebM file. The receiver must support its video and audio codecs. If **Original** says **Not supported on Cast**, choose another copy or a conversion. Conversion requires a Plex server that can convert that file. Shelfskip won’t start a conversion automatically.

Pause or seek from the sending device. Tap **Play here** to continue on it at the TV’s position. If the receiver rejects a quality change and the previous stream is still playing, choose **Keep watching**. If you lose the connection, playback pauses on your device at the last known TV position.

Both conversion limits were checked with a live Plex server. Handoff and quality switching were checked with a simulated receiver only. A physical Cast receiver remains untested.

## Updates

From public Android 0.1.259 onwards, open **Settings → App updates → Check for update**. If a newer stable release is available, review the changes, choose **Download** with the version number, then **Install update**. Allow Shelfskip to install apps if Android asks, return and confirm **Update**. Checks are manual.

Builds 202, 208 and 242 check a different channel. Download [shelfskip.apk](https://github.com/thesammykins/shelfskip/releases/latest/download/shelfskip.apk) once and choose **Update** over your existing installation. Use the in-app check for later releases.

If you see **Different signing key** or Android reports a signature conflict, stop and get an update signed with the original key. **Uninstalling deletes your downloads.**
