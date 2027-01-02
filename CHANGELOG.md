# Shelfskip changes

## Unreleased

- [Desktop](desktop/README.md): build the Windows, macOS and Linux apps from source. Pausing a stalled download stops the transfer. After a crash, the app resumes from the last verified byte. No desktop packages have been released.
- Desktop 0.1.6 source adds Home shelf ordering, poster size previews, sidebar customization and season Watch Together. The library editor lists all pages and names both servers. The [packaging guide](desktop/packaging/README.md#build-and-verify-the-msi) covers the Windows MSI and links to the signing instructions.

## [0.1.629](https://github.com/thesammykins/shelfskip/releases/tag/build-629) (Android)

- Android blocks deletion of Jellyfin collections. **Do not delete a Jellyfin collection in build 628**: [you could lose the films](docs/android.md#playlists-and-collections).
- Android retries temporary artwork failures, uses series artwork when episode images are missing and keeps controls in place as logos load.
- Android remembers Jellyfin replies that arrive during or after a failed attempt to leave a channel, so it can release your place on the tuner after restart.

## [0.1.628](https://github.com/thesammykins/shelfskip/releases/tag/build-628) (Android)

- On a phone or TV, [watch together with Jellyfin SyncPlay](docs/android.md#jellyfin-syncplay). We’ve tested the group controls, but not video staying in step between two devices.
- [Pair a Plex library with a Jellyfin library](docs/android.md#paired-libraries) to see both in one list and pick which server to play from.
- [Shelfskip reads further ahead and waits out a server restart](docs/android.md#buffering-and-server-restarts). We’ve tested this on a computer, not on a phone or TV.
- Fewer buttons on Library and title pages. Refresh, list view, **Watch Together** and versions are now under **⋯**.
- **Cast** appears in the player only once there’s a device to cast to.
- Less text on screen. The player’s audio and subtitle buttons are icons, **Stats for nerds** is in playback options, watched titles get a tick, and the time filter on Continue Watching is a clock. In the Live TV guide, the house shows on channels that are on Home.
- New settings for the buffer size and for when the player’s controls hide.
- Home brings **Continue Watching** into view if it arrives late, unless you’ve already moved.
- [Turn a Plex server off](docs/android.md#turn-a-plex-server-off) for just your profile. Finished downloads still play. Resume unfinished downloads after you turn it back on.
- A library pinned while you’re looking at one Plex server now remembers that server. If an old pin opens the wrong library, remove it and pin it again.
- On Plex and Jellyfin, [Library shows episodes left and watch progress](docs/android.md#library-progress). **Release date** sorts titles across Plex servers even when some dates only have a year.
- Seasons and episodes can show their series logo in Details and the player when Plex or Jellyfin only lists the artwork on the show.
- Questions and lists of choices open in the bottom corner, or in a sheet on a phone. Text entry and QR codes stay in the centre. Opening a pop-up over video keeps the system bars hidden. A drag ending outside a pop-up no longer closes it.
- On Plex, **Resume** on a film’s page now uses your pause on this device while it waits to sync. **Start over** still plays from the beginning.
- If Plex records a finish before the request times out but the reply goes missing, reopening the film before the next sync now keeps your place in a later rewatch. Shelfskip now waits up to 30 seconds for Plex to answer. A finish recorded after that can still restart the film.
- Look for the new Shelfskip icon on your home screen and the new banner on TV.
- Both themes use [Shelfskip Cue](assets/cue/specimen.png) for text and controls. The digits in the clock stay the same width as the time changes. The skip arrows leave more room for the 5, 10 or 30 underneath.
- Bold labels keep adjacent letters apart, including the r and t in Party. Small controls such as Live TV and the microphone have more space between strokes.

## Unreleased (Quest)

- Both themes use [Shelfskip Cue](assets/cue/specimen.png) for text and controls. The digits in the clock stay the same width as the time changes. The skip arrows leave more room for the 5, 10 or 30 underneath.
- Bold labels keep adjacent letters apart, including the r and t in Party. Small controls such as Live TV and the microphone have more space between strokes.

## [0.1.588](https://github.com/thesammykins/shelfskip/releases/tag/build-588) (Android)

**Jellyfin**

- Home, Library and a title’s page now show what you watched on other devices when you come back to Shelfskip. Before, **Continue Watching** and **Next Up** could stay as they were until you played something.
- **Play** on a show carries on from the episode you watched last. Before, it could offer season 1 when you’d started at season 2.
- Titles list their [cast and crew, extras and similar titles](docs/android.md#details).
- The timeline and chapter list [show pictures](docs/android.md#jellyfin) if your server has them.
- [Find subtitles](docs/android.md#external-subtitles) searches the subtitle plugins on your server. You need permission to edit subtitles there.

**Finding your way around**

- On TV, the menu is now a sidebar. It shows names when you move to it. If you chose a layout yourself, you keep it. To go back to the bar along the top, choose **Backdrop** in **Settings → Appearance → Layout**. The sidebar is solid in the Glass theme.
- [Pin a library to the menu](docs/android.md#library) on TV, tablets and open foldables.
- [Continue Watching](docs/android.md#continue-watching) cards have a **Series** button that opens the show on that episode. The cross has moved: choose **…**, then **Remove from Continue Watching**.
- [Hold a title](docs/android.md#hold-a-title) anywhere to mark it watched, download it or start it over. Holding no longer plays it or opens its page.
- Menus at the side of the screen, including **Audio** and **Subtitles** in the player, now open in the bottom corner and are only as tall as they need to be.
- On an open foldable or a tablet, a show lists its episodes beside the one you’ve chosen.
- Phones, foldables and tablets use Android’s own Back in place of the arrow on most pages.
- On TV, Back from a page in the menu goes to the menu first, then Home.
- Films and shows display their logo in Details and the player if your server has one.

**Live TV**

- On Plex, [schedule a recording from the guide](docs/android.md#personal-live-tv) if the server has Plex Pass and lets you record. **We haven’t tested this on a real Plex DVR.**

**Fixes**

- On TV, letting go of **OK** after holding a title no longer chooses the first thing in its menu. Before, that could mark a title in Library watched.
- On TV, a show opened from an episode always scrolls to that episode. Before, the page could stay at the top with nothing highlighted. It also stays on the episode while the page updates.
- You can cast a file whose audio has no language label. Before, casting stopped at **Can’t match the audio track**.
- A download that loses its sign-in says **Couldn’t sign in** instead of **Server refused**.
- Android’s media controls no longer say “by null” after a film’s title.
- If your server refuses to mark a title finished, Shelfskip asks once when it opens instead of twice.
- In the Glass theme, menus and dialogs are solid when they open over a page, so their text stays easy to read. Before, some let the page show through.
- Frosted poster backgrounds are softer.

## [0.1.557](https://github.com/thesammykins/shelfskip/releases/tag/build-557) (Android)

**A tidier app**

- In Continue Watching, **Any length** opens a list of time limits instead of stepping through them one press at a time.
- On TV, Library puts your libraries, sort order and filters on one line, so more posters fit on screen.
- An empty Search starts in the middle of the screen on TV and moves up as you type.
- With several Plex servers, the server menu on TV sits beside the logo and leaves more room for posters.
- Pages that are empty or can’t load say so in the middle of the screen. On a remote, **Try again** is already selected when there’s something to retry.
- On TV, the trash icon in [Downloads](docs/android.md#watch-offline) appears on the title you’ve moved to. Press Right to reach it.
- **Settings** groups related choices. **Controls** is now **Skip & autoplay**, which also has autoplay, **Still watching?** and trailers.
- [Profiles](docs/android.md#profiles) keeps people apart from the actions, and signing out has its own row.
- Up Next covers less of the film. **Still watching?** offers **Keep watching** or **Not now**.
- Guests in a self-hosted watch party now see how far through the film they are.
- TalkBack reads chapter names and times in the player.

**Faster libraries**

- With [several Plex servers](docs/android.md#several-plex-servers), Library opens as soon as one answers. Titles from a slower server slide into place, and the title you’re on stays selected. Before, Library could wait 10 seconds for a server that wasn’t answering.
- Large Plex and Jellyfin libraries, and Jellyfin’s Home, load with fewer requests.

**Player**

- On Plex, **Skip credits** no longer jumps past a scene after the credits. Shelfskip also recognises more chapter names for intros and credits.
- Choose how [Skip intro and Skip credits](docs/android.md#skip-intros-and-credits) work on Jellyfin too, in **Settings → Skip & autoplay**.
- **Skip intro** goes away if you move past the intro from a notification or picture-in-picture.
- Playlists, collections and libraries pick up a title where you paused it, even if you’re watching it again. After a show’s finale, **Play** opens the first episode you haven’t watched.
- Skipping works when the server doesn’t say how long a film is. If you rewind out of Up Next, its countdown starts again.
- If a film fails just as the TV changes its refresh rate, you see the error instead of a spinner that never ends.
- Shelfskip recognises more of the Dolby Vision types Jellyfin reports.
- You can search for subtitles to films with a slash in their name.

**Live TV, playlists and downloads**

- If one channel’s listings don’t load, the rest of the guide stays. One failed report to Plex no longer stops the channel you’re watching.
- Your Watchlist still opens when one Plex server is down.
- Add a title to several playlists one after another without waiting. When you move titles in a playlist, the remote stays on the one you’re moving.
- A batch of downloads carries on after you sign in again or put a storage card back. If a download stops while it’s saving chapters or subtitles, it doesn’t start again.

**Fixes**

- A playlist or collection keeps going if your phone switches night mode or text size while the next title loads. Before, Shelfskip could close.
- Shelfskip no longer closes when you change a setting with storage full, choose a download quality after putting a card back, or check for an update whose notes contain part of a web address.
- A Quick Connect code stays on screen through a dropped connection.
- Long problem reports arrive whole on your phone.
- If you cancel an update download, the next one works.

## [0.1.556](https://github.com/thesammykins/shelfskip/releases/tag/build-556) (Meta Quest 3, experimental)

**We haven’t tried this build on a headset.**

- The download is about 56 MB instead of 102 MB. It takes about 135 MB once installed.
- This build has the parts of the Android versions since 0.1.237 that work with Plex on Quest: arranging Home, wider search, pinned library views, saving playlists and collections, pausing downloads and choosing how far each skip goes. Live TV, casting and Jellyfin are for Android only.
- Room controls tell you if room access was refused.

## [0.1.474](https://github.com/thesammykins/shelfskip/releases/tag/build-474) (Android)

**Home and Library**

- [Take a title off Continue Watching](docs/android.md#continue-watching) with the cross on its card. You can undo it.
- On Plex, Continue Watching now starts with the film you just played or the show’s next episode. Before, they joined the end of the row until you left Home and came back.
- **Suggested for you** on Home shows titles your server relates to the ones you last played. Nothing leaves your server. Hide it in **Home shelves**.
- [Play or shuffle a library](docs/android.md#library), including a filtered one, or shuffle a single show’s episodes.
- Pin a filtered library view to Home. On TV, you can also list a library by name.
- [Search](docs/android.md#search) finds people, genres, collections and playlists.
- [Describe a title](docs/android.md#describe-a-title) you can’t remember and pick from up to five matches. It needs Plex. It sends your words to Wikipedia, so Shelfskip asks first, and managed or restricted viewers don’t get it.
- [Make and change playlists and collections](docs/android.md#playlists-and-collections) on Plex and Jellyfin.
- Watchlist shows titles your server doesn’t have, so you can remove them.
- Unfinished Jellyfin titles can appear in the Android TV launcher, as Plex ones do.
- Posters on TV no longer creep sideways while one is selected.
- If you updated from an older version, the wall of posters now appears once while Home gets ready.

**Details**

- [Customise Details](docs/android.md#details) to add a rating or file format, hide pictures and plots for episodes you haven’t started, or play a show’s theme music.
- Rate a title on Plex. On Jellyfin, **Info** shows audience and critics’ scores.
- Long episode titles run onto a second line on TV.
- Find subtitles on Plex before a film starts.
- Films [split across several files](docs/android.md#films-split-across-files) play in order.

**Player**

- Choose [how far each skip goes](docs/android.md#android-playback-controls), and rewind a few seconds when you resume after a pause.
- Left and Right on a remote now skip in Live TV and watch parties too.
- **Dialogue boost** makes quiet speech louder. **Picture size** fits, fills or stretches the picture.
- On a touch screen, swipe for brightness and volume. Turn it on in **Settings → Controls**.
- The [Queue](docs/android.md#queue) shows what’s left in a playlist or collection. Pick a title to skip to it.
- **Still watching?** appears after two hours without a button press. Change or turn it off in **Settings → Playback**.
- **Match frame rate** changes the TV’s refresh rate before a film starts instead of partway through the opening.
- Play [trailers before films](docs/android.md#trailers-before-films) on Plex. This is off by default.

**Downloads**

- [Downloads](docs/android.md#watch-offline) now work on Android 10 to 13. We haven’t tested this on a physical device.
- Save seasons and shows from Jellyfin, and playlists and collections from both servers.
- Jellyfin can make smaller 1080p and 720p copies if your server lets you convert.
- Pause and resume downloads, set a storage limit, or save to an SD card or USB drive.
- On TV, **Back** from Downloads returns to **More**.

**Profiles**

- Sign out of Plex in **Profiles**. Your downloads stay.

## [0.1.442](https://github.com/thesammykins/shelfskip/releases/tag/build-442) (Android)

- A film you have in both 1080p and 4K is now one card on Plex and Jellyfin, even if one of the files has an edition name. Choose **Play version** to pick a file.
- [Different cuts of a film](docs/android.md#cuts-of-a-film), such as theatrical and extended, share a card too. **Play version** shows each cut’s name and length, and each one keeps its own place.
- [Live TV](docs/android.md#personal-live-tv) has its own place in **More**. Choose the pin beside it to keep it on the menu bar. It’s no longer in Library.
- Put channels on Home. Choose the Home button beside a channel in the guide to add it to a **Live TV** shelf, then select its card to start watching.
- The Live TV guide lines every channel up on one timeline, from now to the end of tomorrow. Jump ahead with **Now**, **Tonight** or **Tomorrow**. If you use several Plex servers, their channels share one guide, and one server going offline doesn’t hide the rest.
- If a Jellyfin channel is cut off, such as when a proxy restarts, Shelfskip tunes it again and returns to live within a few seconds.
- Leaving Live TV on Jellyfin frees the tuner more reliably, including after Android closes the app, your connection drops or you sign out while watching. Before, a server with one tuner could stay busy until it restarted. Anyone else watching or recording the same channel normally keeps their place, but losing the connection just as you leave can still stop them.
- Jellyfin channels that take more than 10 seconds to start now have up to a minute.

## [0.1.431](https://github.com/thesammykins/shelfskip/releases/tag/build-431) (Android)

- [Saved artwork](docs/android.md#saved-artwork) fills up again after an update from an older version. Before, pictures the app no longer used could take all the space and stop new ones saving. It also recovers after Android clears the cache or storage runs low.
- Jellyfin’s dashboard shows the audio and subtitles you’re using, and other Jellyfin apps can start with the same ones.
- On Jellyfin, [subtitle files](docs/android.md#external-subtitles) show their language without extra text such as **SUBRIP - External**.
- [Profiles](docs/android.md#profiles) names the Plex viewer while you’re using Jellyfin.
- After a wrong [AirPlay password](docs/android.md#airplay-experimental), the message clears when you start typing.
- With TalkBack on a TV, the X in player windows now reads **Close**.

## [0.1.425](https://github.com/thesammykins/shelfskip/releases/tag/build-425) (Android)

- Press Left or Right on a remote to [skip 10 seconds](docs/android.md#android-playback-controls) without opening the controls. Hold to move faster. The screen shows how far you’ve skipped.
- [Arrange Home](docs/android.md#home-shelves) by dragging shelves into order. On Jellyfin, choose whether each library starts with recently added, recently released or unwatched titles, or goes from A to Z.
- Jellyfin Home has a **Next Up** shelf, and library shelves show the newest titles first.
- **See all** at the end of a Home shelf opens the rest of it, on Plex and Jellyfin.
- Details has a larger picture whose colours carry on into the background. It opens straight away with the title and poster while the rest loads. On Jellyfin, the page now takes its colours from the poster, as it does on Plex.
- Artwork is sharper on phones, tablets and 4K screens. It downloads once more after you update, so open Home while you’re connected before you go offline.
- The first time you connect to a server, its posters fill the screen while Home gets ready. Choose how much [artwork to save](docs/android.md#saved-artwork) in **Settings → Downloads**.
- Collections and playlists have a **Back** button on touch screens. It fades away as you scroll.
- **Skip intro** goes away after you use it while the video is paused.
- With TalkBack on a TV, Details now says which button or episode is selected when it opens, and episode cards read their number, name and progress.
- [App updates](docs/android.md#updates) now say why a check or download stopped and what to do next. Trying again checks for the latest release first.
- Links in the release notes under **App updates** open in your browser. On a TV without one, scan the code with your phone.

## [0.1.401](https://github.com/thesammykins/shelfskip/releases/tag/build-401) (Android)

- **Audio** and **Subtitles** now open in separate windows, each showing only its own tracks. Watch parties keep one combined window.
- The background picture in Details appears sooner, because it loads with the page instead of after it. On Plex, the page takes its colours from the card you chose instead of downloading the poster again.
- Controls in Watch Together and self-hosted parties stay up while you use them and follow Android’s **Time to take action** setting.
- With TalkBack on, double-tapping the timeline no longer jumps to the middle of the video. In a watch party, that moved everyone. Swipe up or down on the timeline to seek.

## [0.1.395](https://github.com/thesammykins/shelfskip/releases/tag/build-395) (Android)

- [Skip intros and credits on Jellyfin](docs/android.md#skip-intros-and-credits) when your server supplies media segments or named chapters. New downloads keep the skip times.
- [Downloads](docs/android.md#watch-offline) groups matching Jellyfin series across libraries. Removing a show now includes ready copies in both libraries.
- Browse every season of a [Jellyfin show split across folders](docs/android.md#jellyfin). After a file that covers episodes 1 and 2, Up Next continues to episode 3.
- On Plex servers that report which episodes a file covers, Up Next, **Play** on the show and offline autoplay also skip to the episode after its last. If Plex instead lists the same file under both episodes, they skip episode 2 so the file doesn’t play twice. An episode with a saved place or a different file still plays. Plex keeps the skipped episode unwatched. This also works when a server keeps the double in both HD and 4K. After you update, connect to Plex once and downloads you already have follow the same order. You don’t need to download them again unless the file on the server has changed.
- If you pause the next Plex episode offline, Up Next resumes it there even before Plex has received your place.
- Offline autoplay now continues from an episode you saved while it was the newest, once you save the next one.
- **Play** on a Jellyfin show resumes a paused rewatch. Finishing one copy removes the other copy’s older pause from Continue Watching.
- On phones with large text, Search and Library show the title beside its artwork when there’s room for only one column. On Plex, a menu beside the season names marks or downloads the season you selected.
- **Up Next** no longer cuts off **Cancel** on phones. The touch player adds 10-second skip and picture-in-picture buttons. Watch Together shows which friends you’ve selected.
- Play [external ASS, SSA and SMI subtitles](docs/android.md#external-subtitles) on this device with Plex and Jellyfin. Streams and new downloads keep ASS and SSA styling.
- Older Plex downloads show **Watched** offline when playback reaches the end, even if the file ends just short of Plex’s duration.
- Browse [several Plex servers together](docs/android.md#several-plex-servers) or filter Home, Library and Search to one server. If one goes offline, you can keep using the others.
- Watch [personal Live TV](docs/android.md#personal-live-tv) from your Plex or Jellyfin server. Browse today and tomorrow, rewind and return to live. Schedule and manage recordings on Jellyfin. Choose **Skip adverts** for breaks Plex marks in library recordings.
- [Sort and filter Jellyfin libraries](docs/android.md#jellyfin-library-actions), mark movies and episodes watched or unwatched, and play collections and video playlists.
- [Direct Stream](docs/android.md#direct-stream) keeps compatible video at its original quality when Plex or Jellyfin changes the file format or converts the audio. The Cast menu shows which choices include your subtitles.
- When a [cast episode finishes](docs/android.md#google-cast), the sending device offers **Up Next**. Finishing a cast no longer adds a third play on Jellyfin.
- Control Plex and Jellyfin videos from your [headset or Android’s media controls](docs/android.md#android-playback-controls). Unplugging headphones pauses playback, even if a call has already interrupted it.
- Keep listening with the screen off. Open picture-in-picture for one video, or turn on **Play with screen off** in **Settings → Playback**.
- Resume either [Plex download](docs/android.md#watch-offline) at your last pause after syncing two matching copies, even if you rewound the second one.
- Keep a newer pause or finish from another device when the player closes or a reply goes missing. [Offline progress](docs/android.md#watch-offline) stops retrying when Plex ignores a first-minute pause or the title or login is unavailable.
- Count Jellyfin viewings once each, even when you start watching again before an offline finish syncs. Each copy keeps its own count.
- Continue Watching shows one card with the latest position after Plex syncs [episodes matched by number](docs/android.md#separate-hd-and-uhd-libraries).
- Decide separately whether Plex or Jellyfin can [convert a video that won’t play or lower quality for a slow stream](docs/android.md#automatic-conversion). Shelfskip shows why it switched and checks when it can return to Original after a slowdown.
- Answer the Auto quality question after playback resumes. Repeated short stalls count too.
- Screen readers can now reach Up Next, Skip intro and Unlock while the player controls are hidden.
- Screen readers now announce how to bring back hidden controls in Watch Together and self-hosted parties.
- With TalkBack on, opening the player controls, party controls, Up Next or Skip intro now moves you to the main button, such as **Play now** or **Request pause**.
- On TV, pressing Down after choosing Watch Together friends goes to **Invite** instead of **Back**.
- The touch controls stay open while you change chapters.
- Shelfskip now tells you when your device can’t play a video’s picture or sound and offers to convert it. External subtitles stay on when the server converts a file the player can’t read.
- Changing the text size, display size or night mode keeps your title, search or episode open. A video that’s playing keeps playing. It no longer leaves Plex stuck on “Connecting to”.
- Keep a converted Plex stream open when you check [playback settings](docs/android.md#playback-quality) or pause for several minutes.
- Keep your [bookmark](docs/android.md#watch-offline) if Plex is slow to report when a title counts as watched.

## [0.1.314](https://github.com/thesammykins/shelfskip/releases/tag/build-314) (Android)

- [Remove a downloaded season or show](docs/android.md#watch-offline) at once on Plex and Jellyfin. Transfers and watch progress stay intact.
- Open a matched show from [either HD or UHD library](docs/android.md#separate-hd-and-uhd-libraries) on Plex or Jellyfin. Choose either file for shared episodes and continue to episodes that only one library has.
- Shelfskip lists a single episode and a double episode separately. If they share a GUID, Plex stores one bookmark for both.
- Resume a partially rewatched Plex episode even after finishing the series. Shelfskip now uses your Plex server’s played percentage and credits settings to mark titles watched.
- [Library](docs/android.md#plex-library-order) follows your Plex favourites and remembers the last selection for each viewer and server on this device.
- Select the series name on an episode to open its season. Title pages now have a back arrow.
- Cast Jellyfin streams with [Google Cast](docs/android.md#google-cast) or [experimental AirPlay](docs/android.md#airplay-experimental). Downloads still play locally.
- [Jellyfin Home](docs/android.md#jellyfin) keeps previously loaded shelves through brief outages and retries once. Wide cards use stills or backdrops instead of covers.
- [Problem reports](docs/android.md#report-a-problem) now say where an AirPlay cast stopped without including the receiver’s name, code or password.

## [0.1.303](https://github.com/thesammykins/shelfskip/releases/tag/build-303) (Android)

- Change [playback quality](docs/android.md#playback-quality) for the current video on Plex or Jellyfin. Playback starts with an original file.
- Reorder [Jellyfin shelves](docs/android.md#jellyfin), scroll past 60 search results and continue to the next episode online or offline. One failed shelf no longer hides the others.
- Choose a network for [Jellyfin downloads](docs/android.md#watch-offline). New downloads keep chapters and external text subtitles. Continue Watching checks for unsent progress and a matching saved copy.
- Choose the [Cast receiver](docs/android.md#google-cast) first, then confirm the quality before playback leaves your device.
- See receivers that require an [AirPlay password](docs/android.md#airplay-experimental) and which Macs restrict access to the current user. AirPlay remains experimental and off by default.
- Swipe down to open [picture-in-picture](docs/android.md#picture-in-picture) even when paused. This now works for Jellyfin streams and downloads as well as Plex.

## [0.1.286](https://github.com/thesammykins/shelfskip/releases/tag/build-286) (Android)

- Try [AirPlay](docs/android.md#airplay-experimental) with Plex and a Mac. It’s off by default under **Settings → Playback**. Apple TV remains untested.
- Plex Watchlist now refreshes on Home and Details if you leave before a change finishes, even when Plex applies the change but its reply gets lost.
- You can delete a saved video while another file downloads. If a replacement Plex file goes missing, Shelfskip checks its current location instead of reopening the same broken link.
- [Watch offline](docs/android.md#watch-offline) with Plex or Jellyfin. Downloads shows only playable files when your server is unreachable. Your position and watched status sync to the same viewer when you reconnect.
- [More](docs/android.md#more) groups Downloads, Profiles and Settings, plus Watchlist and Party when enabled on Plex. Home, Library and Search stay in place.
- [Report a problem](docs/android.md#report-a-problem) in Settings shows a diagnostic report you can attach to a bug report: device model, Android and Shelfskip versions, and recent errors with the formats involved. It stays on your device until you share, copy or save it. On TV, send it to a phone on the same Wi-Fi or save it to Downloads.
- [Find a nearby Jellyfin server](docs/android.md#local-jellyfin-setup) or enter a private IP address. Shelfskip tries HTTPS first for a bare IP and asks before using HTTP. Choose **Custom address** for a domain, port or base path.
- Sign-in, Profiles and menus adapt to their contents and the available screen space. Short confirmations stay compact, and longer lists scroll.
- Plex and Jellyfin prefer original audio when identified and remember your audio choice on this device. Set a language in **Settings → Playback → Audio language** or on a series page under **More actions → Audio language**. Switching languages in an episode offers to update the series once. Subtitle settings stay separate.

## [0.1.268](https://github.com/thesammykins/shelfskip/releases/tag/build-268) (Android)

- Open [Profiles](docs/android.md#profiles) to switch Plex Home users or add a Jellyfin viewer. On TV, focus the icon to see its label. On touch screens, tap once.
- Sign in to [Jellyfin](docs/android.md#jellyfin) over HTTPS with Quick Connect or a password. Browse, search and play original files locally. Progress follows each viewer’s account. Audio and subtitle choices reset when you resume.
- [Cast a Plex stream](docs/android.md#google-cast) from a phone, tablet or foldable with Google Play services. Choose Original, another copy or Plex conversion (up to 1080p at 8 Mbps or 720p at 4 Mbps) before or during casting. Tap Play here to return at the TV’s position. Physical receiver testing is still outstanding.

## [0.1.259](https://github.com/thesammykins/shelfskip/releases/tag/build-259) (Android)

- Home shows saved shelves while Plex reconnects. Back returns to the shelf and action you opened, and moving to the Details button no longer scrolls Continue Watching off screen.
- Shelfskip saves your playback position locally even when Plex is busy.
- On phones and foldables, playback respects your screen orientation and controls wrap onto two rows when space is tight.
- Eligible accounts can invite Plex friends to Watch Together. Self-hosted parties remain available.
- Settings checks for stable Android releases and shows release notes. Install this update manually over builds 202, 208 or 242.

## [0.1.242](https://github.com/thesammykins/shelfskip/releases/tag/build-242) (Android)

- If a playlist repeats a film or episode, Shelfskip plays it each time and shows one card for the title.
- When you mark a title watched or unwatched, Downloads now reflects that choice.
- Season download estimates account for the part of an original you’ve already saved to internal storage, provided the source still matches.
- Up Next uses the current episode order across libraries. Offline, it can pick up a missing episode you downloaded later instead of skipping past it.
- Shelfskip refreshes Collections when libraries change and drops stale links between copies after you rematch a show in Plex.

## [0.1.237](https://github.com/thesammykins/shelfskip/releases/tag/build-237) (experimental, Quest 3 only)

- Watch in Passthrough or choose Cinema, Theatre, Living room, Gold Class or IMAX. Adjust your seat and use hand tracking to move the library panel.
- Choose **Browse** while a film plays, then **Video** to return to it.
- Play side-by-side and over-under films in 3D. Shelfskip keeps Plex’s format hints when you download an original. Choose **3D** to change the format manually.

We haven’t tested the upgrade from 0.1.208 on a physical headset.

## [0.1.208](https://github.com/thesammykins/shelfskip/releases/tag/build-208)

- On supported Android phones and tablets, swipe down while a video is playing to keep watching in Android’s picture-in-picture window above the catalogue. Back closes one layer at a time.
- In **Audio & subtitles → Find subtitles**, pick a language and select a match. Plex saves your selection. You can also choose OpenSubtitles via Stremio in **Settings → Subtitles → Subtitle provider**.
- On phones, Continue Watching follows your swipe. Resume and Details wait for the card to settle. When you scroll quickly with a remote, Home skips intermediate backdrop colours.
- Playback stats now show the file, decoder and display separately, including any reported fallback. An HDR file alone doesn’t tell you what the panel is showing.
- On TV, **Join** focuses the party invite first. Down from the host’s timeline goes to the playback control. **Next** only appears when another item is available.

Watch parties remain experimental. The 0.1.202 relay works with 0.1.208. If you still use 12-character invites, upgrade the relay and all devices together.

## [0.1.202](https://github.com/thesammykins/shelfskip/releases/tag/build-202)

- Shelfskip has a new sign-in screen, library and player. Navigation includes sound effects and tactile feedback on supported devices.
- Choose **Any length** in Continue Watching to filter by time left. In **Settings → Appearance**, choose a poster background or edit your Home shelves.
- When Plex has several copies of a title, Shelfskip weighs the display, hardware decoder and measured streaming speed. Shelfskip lists different editions separately. Plex shares a bookmark across items with the same GUID.
- You can play and download external SRT and WebVTT subtitles for the selected Plex file.
- [Experimental watch parties](party-server/README.md) let everyone play their own copy in sync. Browsing stays private. Guests can request a pause and the host decides whether to pause for everyone.

Update all devices and the [relay](party-server/HOSTING.md) together. Hosted parties now use encrypted messages and 24-character invites. Finish active parties before restarting the relay. Direct parties only need both devices updated.

On Pixel, the startup animation and sound may not play. The backdrop can also lag behind the selected title.

On TV, the remote may skip the invite field or move from the timeline to **End party** when you press Down. Avoid **Next** on the last episode: guests can get stuck waiting.

## 0.1.197

- Continue Watching can resume a matching download when the server goes offline. Other Home shelves stay visible if only their refresh fails.
- A delayed server reply no longer wipes out a newer pause. Shelfskip keeps older bookmarks on the device when it cannot match them to the current title.
- Downloading the same original twice no longer leaves a second copy. Unreadable files no longer appear ready, and one unavailable storage card or signed-out viewer no longer blocks unrelated transfers.
- Separate Play and Pause keys work with the player controls hidden or visible.
- Resizing the window keeps the focused episode in view. If the navigation bar switches to a side rail, focus stays on the same destination.
- The last poster’s focus border stays visible at the edge of a narrow screen.
- Offline playback can pick up an older pause on a download that was already on the device when you paused.
