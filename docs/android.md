# Shelfskip for Android

These steps cover [Android 0.1.628](https://github.com/thesammykins/shelfskip/releases/tag/build-628). The [experimental Quest app](../README.md#meta-quest-3) has a separate release.

## Turn a Plex server off

If you have several Plex servers, open **More → Settings → Account → Plex servers**. Leave at least one on. Close the list to apply your choices to Home, Library, Search and Live TV. Each viewer has their own choices on this device. Signing out resets them. New servers start on.

Turning a server off stops playback from it. Shelfskip may send a few last requests, including where you stopped. Completed downloads still play. Progress waits until you turn the server back on. Unfinished downloads disappear until then and stay paused until you resume them. **All servers** doesn’t combine the download lists of all your active servers.

Pins for that server disappear and come back with it. If a pin saved in 0.1.588 or earlier opens the wrong library, remove it, select the right server and pin the library again. If none of the servers you left on will answer, choose **Plex servers** on the connection screen.

## Library progress

On Plex and Jellyfin, the number in the top right of a show or season poster tells you how many episodes you have left. In list view, look on the right of the row. The bar along the bottom shows how far you’ve watched. You won’t see a bar if the server doesn’t know the total, or a number if there’s nothing left.

Choose **Release date** for the newest films and shows first. **Date added** puts recent additions first, even if they came out years ago. Choose the same order again to reverse it.

## Find an episode’s season

On Plex or Jellyfin, open an episode and choose **Go to series**. The show opens on that episode. Choose another season to browse its episodes. Use **Back** on your device or remote to return.

On an open foldable or a tablet, the episodes are listed on the left and the one you choose opens beside them. For the show’s summary, choose **… → Show details**.

On a phone, tap **…** beside a show’s season names to mark the selected season watched or download it.

## Hold a title

Hold a film, show or episode, or hold **OK** on the remote, to open its menu. You can mark it watched, start it over or download it. An episode’s menu also has **Go to series**. A show’s has **Play next episode** and **Shuffle episodes**. The menu only lists what you can do with that title, and holding never plays it.

## Separate HD and UHD libraries

Open the show from either library on the same Plex or Jellyfin server. When the series IDs match, Shelfskip lists episodes from both libraries, including episodes available in only one. A shared name alone doesn’t count as a match.

Open an episode and choose **Play version** to pick a file. Shelfskip uses the most recent viewing position and keeps the files in their original libraries.

After Plex syncs both copies, Continue Watching shows one card when the shows match and the episode numbers line up, even if the files have different local IDs. If you pause HD at 3:30 and later rewind UHD to 2:00, the card resumes at 2:00. Both cards can appear while Plex can’t confirm the show match.

If Plex lists one file as episode 1 and another as episodes 1–2, Shelfskip shows them separately. When both files share the same Plex identifier (GUID), Plex stores one bookmark for both, even across libraries. Pausing one can change where the other resumes.

### Cuts of a film

On Plex and Jellyfin, a film is one card however many files you have. The files need to be on the same server and share a Plex, TMDB, TVDB or IMDb match. A matching name alone never joins two films.

Files within 15 seconds of the shortest one count as the same cut, so your 1080p and 4K copies share a place even if one is tagged **IMAX**. A longer cut keeps its own place. If you pause the extended edition halfway, the theatrical cut still starts from the beginning.

**Play** returns to the cut you stopped partway through most recently. The first time you play a film with more than one cut, Shelfskip asks which one. To change later, open **More actions → Play version**. Each cut shows its length and how much you have left. Edition names come from Plex. Jellyfin doesn’t send them, so you’ll see the lengths instead.

If Plex has put files of different lengths in a single entry, they share one place.

### Films split across files

If a film is stored as several files, Shelfskip plays them in order.

- **Plex:** the parts share one timeline, so you can seek across the whole film. Your audio and subtitle choices carry over, and lower quality and Cast join the parts.
- **Jellyfin:** each part plays in turn. The parts still to come are listed under **Queue** in the player.

You can’t download a split film.

## Continue Watching

On an episode’s card, **Series** opens the show on that episode. A film has **Details** instead.

To take a title off Continue Watching, choose **…** on its card, then **Remove from Continue Watching**. On a remote, press Down on the card, then Right to reach **…**. You can also [hold the card](#hold-a-title). Choose **Undo** to bring it back before you move to another card.

On Plex, the title goes from Continue Watching on all your devices. On Jellyfin, Shelfskip hides it for this viewer on this device until you play it again.

## Library

- **Play or shuffle:** choose the play or shuffle icon in a movie library. Both follow your sort order and filters, and take up to 200 titles. In a TV library, shuffle plays one episode from each show. To shuffle a single show, open **More actions → Shuffle episodes**. These are hidden while you’re in a party.
- **List titles by name:** on TV, choose the list icon to swap posters for two columns of names. Shelfskip remembers this for each viewer.
- **Keep a view on Home:** apply a filter, then choose the pin. The view becomes a Home shelf with up to 20 titles and **See all**. Take it off with the same pin, or in [Home shelves](#home-shelves).
- **Keep a library on the menu:** with no filter set, choose the pin. The library sits between Home and Library. Choose the pin again to take it off, or hold the library on the menu to move it up or remove it. This works on TV, tablets and open foldables, and each viewer has their own. The top bar has room for two.
- **Change library from Details:** open **More actions → Libraries**.

## Search

Search looks for people, genres, collections and playlists as well as titles. They appear above the posters. Select one to open its page.

### Describe a title

If you can’t remember what something is called, choose **Describe a title** in Search and type the story, such as “a boy in 1950s Maine befriends a giant metal robot”. Pick from up to five matches, or choose **None of these** and add another detail. A title on your server opens there. For anything else, you can add it to your Watchlist. English descriptions work best.

This needs Plex. **Your words go to Wikipedia, which also sees your IP address.** Shelfskip asks before the first time and sends nothing until you choose **Find**. It uses Wikidata and Plex to match the title, and doesn’t keep the description. Managed and restricted Plex Home viewers don’t see this option. Shelfskip can’t tell if a server owner has limited ratings for a friend’s account.

## Playlists and collections

Open a movie, show or episode and choose **More actions → Add to…**. Pick a playlist or collection, or make a new one. On Jellyfin, a new playlist is private.

**Do not delete a Jellyfin collection in Android build 628.** On older folder-based collections, Jellyfin can delete the films and their files too. The unreleased Android source blocks collection deletion. Build 628 does not include that protection.

To change a playlist or collection, open it and choose the pencil. You can move titles in a playlist or remove individual entries. Only the Plex server’s owner, or a Jellyfin viewer allowed to manage collections, can change a collection.

## Details

Films and shows display their logo in place of their name, here and in the player, if your server has one. Downloads keep the name. On a TV, long episode titles run onto a second line.

The page lists cast and crew, extras and similar titles when your server has them. Choose a person to see their other titles.

**More actions → Customise Details** has four options for this viewer on this device. All are off until you turn them on.

- **Rating** and **File format** add those details under the title.
- **Hide unwatched pictures and plots** shows an episode’s number instead of its picture and summary until you’ve started it. To look anyway, choose **More actions → Show pictures and plots**. They’re hidden again when you leave.
- **Theme music** plays a show’s or film’s theme once, if your server has one. It stays quiet if something else is playing.

On Plex, choose **More actions → Rate** to give a title up to five stars. The rating covers every copy on that server. On Jellyfin, **Info** shows the audience and critics’ scores.

If a title needs subtitles, choose **More actions → Find subtitles** before you press Play. The film opens on its first frame and starts once you’ve picked a file.

## Personal Live TV

Set up a tuner on your Plex server, or a tuner or playlist on Jellyfin. Live TV appears when your server offers your profile a channel. Shelfskip doesn’t add Plex’s free channels.

Open **More → Live TV**. Choose the pin beside it to keep it on the menu bar, and choose it again to take it off.

- **Watch now:** select a programme that’s on now. If a channel has no listings, or they don’t load, choose **Watch live**. Use **Change channel** or **Back** to return to the guide.
- **Look ahead:** every channel shares one timeline, from now to the end of tomorrow. Drag sideways or press Right to see later, or jump with **Now**, **Tonight** (8 pm) and **Tomorrow** (8 am). On a remote, Up and Down stay at the same time as you change channel. **Back** returns to now first, then leaves the guide.
- **Short programmes:** on a remote, a short programme widens when you reach it. On a touch screen, tap it once to widen it and again to open it.
- **Channels on Home:** choose a channel’s name in the guide to add it to a **Live TV** shelf, or to take it off. A house marks the channels on Home. On a phone or tablet, choose **Show on Home** or **Remove from Home** in the menu. On a remote, press Left from the first programme to reach the channel. Select a card on Home to start watching. Move or hide the shelf in [Home shelves](#home-shelves). In 0.1.588 and earlier, every channel has a house button that adds or removes it.

Shelfskip saves the pin and your channels on this device for each viewer and server. If you use several Plex servers, the guide shows the channels from all of them unless you filter to one.

Use **−15 s** or the timeline to rewind, then **Go live** to catch up. The rewind window depends on your Plex server or, for Jellyfin, the bitrate and free space on your device. Jellyfin keeps up to ten minutes while you stay on the channel. Leaving playback clears that window.

When you leave a Jellyfin channel, Shelfskip releases your place on the tuner. If the connection drops, open Shelfskip again when you’re back online so it can retry. Losing the connection just as you leave can sometimes interrupt another viewer or recording. If the channel was still starting, Jellyfin can keep the tuner busy until the server restarts.

Build 628 can also leave a tuner busy if you go offline while leaving a channel and restart the app. **Unreleased:** Android now remembers a server reply that arrives while the app is trying to leave. If the reply arrives after that attempt fails and the app restarts before it can retry, the tuner can still stay busy.

If you reach Jellyfin through a reverse proxy, allow WebSocket connections to `/socket` and set the idle timeout to at least 30 seconds. If the proxy blocks them, Live TV still plays, but a tuner left open when Android closes the app stays in use until you open Shelfskip again. If it cuts the connection while you’re watching, the picture stops for a few seconds, then returns to live. You can’t rewind past the cut. If it happens again within a minute, the server stays out of reach or something else has taken the tuner, choose **Try again**.

If you can manage Live TV on Jellyfin, choose **Record** in the player or select a future programme in the guide. **Record series** appears for a series that isn’t booked yet. Cancelling one episode keeps the others booked. Open **Recordings** to cancel a booking, play a recording or delete it from the server if you have permission.

On Plex, the guide has the same **Record**, **Record series** and **Recordings** when your server lets you record. That needs Plex Pass and, in a Plex Home, DVR access. **We haven’t tested this on a real Plex DVR, so check in Plex that your recording is scheduled.**

- Finished recordings go to your Plex library. **Recordings** lists only what’s scheduled.
- If every tuner is taken, Shelfskip asks which recording to keep. If you replace one, open **Recordings** afterwards. If the new one says **Won’t record**, Plex still has no tuner for it, and the old booking is already cancelled.
- You can cancel your own recordings. The server’s owner can cancel anyone’s.
- If the Plex server restarts before an episode you cancelled, it can schedule that episode again.
- Starting a recording may end the picture for someone watching on the same tuner.
- Quality, start and finish times, and priority follow your server’s settings.

When Plex marks an advert break in a library recording, choose **Skip adverts** to jump to the end of the break. New downloads keep these markers.

## Playback quality

Start a movie or episode as usual. Shelfskip starts with an original file. If playback buffers, open **Playback → Quality** and pick a lower bitrate. The check marks the current stream. Choose a file without **Convert** to return to direct playback.

Plex and Jellyfin can offer other copies of the same edition or convert the stream up to 1080p at 8 Mbps, 720p at 4 Mbps or 480p at 1.5 Mbps. The choices depend on the source, server permissions and selected tracks. An embedded subtitle can rule out conversion. Quality stays hidden for downloads and when there’s no alternative.

The player keeps your place and stays paused if you paused it. If a switch fails, it tries the previous stream again. This choice applies only to the current viewing. Cast and AirPlay have their own quality controls.

A converted stream stays open while you check other qualities or pause for several minutes.

### Buffering and server restarts

Shelfskip reads up to five minutes ahead. **Settings → Playback → Buffer** sets how much memory it may use: 64 or 145 MB on every device, and 250 MB on devices with more memory. The choices show roughly how much video each holds.

If the server stops while a video is playing, Shelfskip plays what it has, then shows **Reconnecting…** and keeps trying for about five minutes. A converted stream the server has forgotten is opened again where you were.

**Settings → Skip & autoplay → Hide controls after** sets how long the player’s controls stay up: 2, 3, 5, 6 or 10 seconds, or **Never**. A longer Android accessibility timeout still applies.

### Automatic conversion

Shelfskip starts each viewing on Original and asks two separate questions the first time each applies. It remembers your answers on this device. Dismiss a question to leave it unanswered. To change your mind, open **Settings → Playback**, select either option and choose **On**, **Off** or **Ask first**.

- **Convert if Original fails** lets Plex or Jellyfin convert a file the player can’t read, decode or display correctly. Shelfskip also asks when your device can’t play a file’s picture or any of its audio tracks, instead of showing a black screen or playing without sound. If you keep it off, that file won’t play. This can help even with a small video that has no lower quality to choose.
- **Auto quality** lets the server lower quality when playback stalls and the stream consistently delivers less data than the video needs. For example, a 1080p video averaging 12 Mbps can switch to 720p at 4 Mbps if the stream delivers 5 Mbps. A pause or seek doesn’t count.

Several short stalls can trigger the question. If playback resumes while you decide, the question stays open. Turning on Auto quality then leaves Original playing unless it stalls again. At 1 Mbps, even the lowest option needs more data than the stream delivers, so Shelfskip won’t offer a switch.

The player shows why it switched for five seconds. You can read the reason again in **Playback → Quality**. Converted audio is stereo. Shelfskip keeps external subtitles and skips conversion for 3D video, selected embedded subtitles or an audio track it can’t match.

After Auto quality lowers the bitrate, Shelfskip starts checking again after a minute. It returns to Original when recent downloads are fast enough and the server can supply the file. If Plex returns 503, the conversion keeps playing and Shelfskip waits longer before checking again. Choosing a quality yourself stops automatic changes for this viewing.

## More

Home, Library and Search stay in the main navigation. On TV, that’s a sidebar, which shows names when you move to it. To put it along the top, choose **Backdrop** in **Settings → Appearance → Layout**. On a TV, **Back** goes to the menu, then Home, then leaves Shelfskip.

Choose **More → Profiles** to switch viewers, or **More → Settings** for preferences and updates. On a phone, More opens from the bottom. On a larger screen with a navigation rail, it opens beside the rail. On TV, press OK on More, then use Up and Down to choose a row. Back closes the menu without changing pages.

On both Plex and Jellyfin, **Downloads** comes first in **More**. If Plex is unreachable, you can still open Downloads directly from the connection screen. On Plex, **Party** appears in More when watch parties are enabled. To add **Watchlist**, turn on **More → Settings → Appearance → Home shelves → Watchlist in menu**. Titles your server doesn’t have are dimmed and marked **Unavailable**. Select one to remove it.

## Home shelves

Open **More → Settings → Appearance → Home shelves** to arrange Home for the current viewer on this device. It works the same way with Plex and Jellyfin.

- **Move a shelf:** drag the dots beside its name, or hold the shelf and then drag. On TV, press **OK** on the dots, use Up and Down, then press **OK** again to place it. **Back** returns it to where it was.
- **Hide a shelf:** choose the eye. Choose it again to bring the shelf back.
- **Change a shelf:** select its name to choose wide cards or posters and how many titles it shows.
- **Start over:** choose the reset icon at the top. Choose it again to undo.

On Jellyfin, you can also choose what each library shelf shows first: **Recently added**, **Recently released**, **Unwatched** or **A–Z**. The shelf’s heading on Home names the order. **Recently added** is the default, and a new episode doesn’t move its show to the front. Once you’ve watched everything in a library set to **Unwatched**, its shelf leaves Home but stays in this list.

When a shelf has more titles, its last card is **See all**. It opens the whole shelf in the same order and leaves your choices in Library alone. Continue Watching doesn’t have one.

On Jellyfin, **Next Up** has the next episode of each show you’ve started. A show you paused partway through an episode stays in Continue Watching instead. If you’ve already moved your shelves, look for Next Up at the bottom.

**Suggested for you** shows up to 12 titles you haven’t started that your server relates to the ones you last played. It uses this viewer’s history only, and nothing leaves your server. Hide it like any other shelf.

## Saved artwork

The first time you open a Plex or Jellyfin server in this version, its posters fill the screen while Shelfskip saves Home’s artwork. Home opens when that finishes, or after 15 seconds. Press **OK** or tap **Skip** to go straight there.

Open **More → Settings → Downloads → Save artwork** to choose how much stays on this device.

- **Whole library**, the default, saves movie and show artwork while Shelfskip is open and nothing is playing. It waits for an unmetered connection and uses up to 512 MiB.
- **Home only** uses up to 64 MiB.
- **Don’t save** loads artwork from your server each time.

The limits shrink when storage is low. **Clear saved artwork** removes the saved pictures and leaves your downloads alone.

## Plex library order

On phones and TV, Library follows your Plex favourite order for the connected server. Change favourites in Plex. Shelfskip remembers your last choice on this device for each viewer and server. If that library is unavailable, Shelfskip opens the first available favourite or falls back to server order. Home shelf preferences stay separate.

## TV launcher

On Android TV and Google TV, titles you haven’t finished can appear in the launcher’s own rows, from Plex or Jellyfin. We haven’t checked how the Jellyfin rows look on a physical TV.

## Several Plex servers

If your Plex Home user has access to several servers, Home, Library and Search open on **All servers**. Choose a server at the top to filter all three tabs. To see them all again, choose **All servers**. With one server there’s no filter.

Library opens as soon as one server answers. Titles from a slower server slide into place when it’s ready, and the title you’re on stays selected. If a server takes more than 30 seconds, the server menu marks it **Not responding**.

Check the server name beside a title before you resume it. The same episode can be at 1:50 on one server and 3:30 on another. Playing one copy leaves the other where you paused it.

If a server goes offline, **All servers** keeps showing the others. If you’ve selected the offline server, choose **Try again** to reconnect or **All servers** to keep browsing. Your search stays in place.

## Profiles

On first launch, choose [Plex](../README.md#plex) or **Jellyfin**. To change accounts, open **More → Profiles**.

- Choose **Switch Plex user** to pick another Plex Home viewer on a linked account. Enter the viewer’s PIN if prompted.
- Choose **Add Jellyfin account** for another viewer or server. Each saved entry shows the username and server name. Select an entry to switch without signing out.
- While you use Jellyfin, the Plex entry names the viewer it opens as, such as **Sam · Plex**. It says **Plex** alone when Shelfskip will ask who’s watching.
- To remove a login from this device, choose **Sign out of Plex** or **Sign out of Jellyfin** and confirm. Your downloads stay.

## Jellyfin

Browse Home or Library, or use Search to find a movie or episode. Shelfskip starts with the original file and reports progress to that Jellyfin viewer. You can [change playback quality](#playback-quality), [cast a stream](#google-cast) or [watch offline](#watch-offline) if your server allows it. Shelfskip’s own watch parties require Plex. Jellyfin has [SyncPlay](#jellyfin-syncplay).

Jellyfin’s dashboard shows the audio and subtitles you’re using. If two tracks look identical and Shelfskip can’t tell which one is playing, it leaves that track out.

[Arrange Home](#home-shelves) for this viewer, including what each library shows first. Wide Continue Watching cards use a still or backdrop. Choose **Posters** for covers.

If Jellyfin times out or returns a server error, Home keeps the affected rows from this viewer’s last successful load in memory. Stay on Home and it retries once after 15 seconds. A successful empty response clears the row. In Library, **Try again** reloads the failed page. Returning from a title refreshes that card.

Home, Library and a title’s page read the server again when you come back to Shelfskip, so they show what you watched on other devices. While they stay open, Home and a title’s page check every two minutes, and Library every five.

While you move through a film, the timeline shows the picture at that point if your server has made trickplay images. **Chapters** shows the server’s chapter pictures. Downloads don’t save either one.

Search loads more results as you scroll past the first 60.

Continue Watching and Details check the server and any progress still waiting to sync. If you’ve saved the same original and Jellyfin still allows it, Shelfskip plays that file. **Episode autoplay** controls Up Next for both streams and downloads. Download both episodes before going offline.

### Library and title page menus

On a phone or TV, **⋯** beside **Filters** holds **Refresh** and **Add to menu** or **Pin to Home**. On TV it also switches between posters and a list. On a title’s page, **Watch Together** and **Versions** are under **⋯**.

### Jellyfin SyncPlay

On a phone or TV, open **More → Jellyfin SyncPlay**. Choose a group to join it, or **Start a group**. Then **Choose something to watch**. The list of groups refreshes by itself. Everyone in the group shares play, pause, seeks and the queue. Closing the player stops the group’s video. Choose **Leave group** to leave it. SyncPlay is separate from Plex Watch Together and Shelfskip’s watch parties.

### Paired libraries

On a phone or TV, open **Settings → Servers** to pair a Plex movie or TV library with its Jellyfin match. For each pair, choose which server to play first from. **Library** then shows both as one list of posters. To show only Plex or only Jellyfin, open **Filters → Server** and choose **Apply**.

Films and shows share a poster only when both servers identify them with matching IMDb, TMDB or TVDB numbers. An unfinished copy opens first. **⋯ → Versions** on its page lists the copies on both servers, and each keeps its own place. If the other server can’t be reached, choose **Retry**. Removing a pair doesn’t sign you out or delete downloads.

A few limits:

- With several Plex servers, choose the paired one in the server filter. **All servers** doesn’t merge the pair if another server has a library of the same kind.
- Genre, year, resolution and collection filters show only the server you’re on.
- **Best playable copy** picks the highest quality under **Versions**. The page itself opens on your own server’s copy.
- The other server’s title page doesn’t show cast, extras or similar titles.
- **Versions** appears on pages opened from the paired list, not from Home or Search.
- A film split across several files plays from **Open in Plex** or **Open in Jellyfin**.

### Jellyfin library actions

In **Library**, choose the sort order again to reverse it. Open **Filters** to combine **Unwatched** and **HDR** with genre, year, resolution or collection. Choose **Apply** to update the posters. To remove the filters, choose **Clear → Apply**.

[Hold a poster](#hold-a-title) to mark a movie or show watched or unwatched. For one season of a show, choose **Mark watched… → Choose season**. A change includes matching copies in your other libraries. If Jellyfin stops partway through, the episodes it already updated keep the change.

Open **Collections** or **Playlists** to browse the groups Jellyfin shares with you. Play or shuffle the available movies and episodes. A repeated playlist entry plays again even though its poster only appears once.

To stop the queue on a phone or tablet, tap the video and choose **Close player**, or use **Back** and repeat it when prompted. On TV, press **Back** with the controls hidden.

### Double episodes on Plex

Plex can list one file as both episode 1 and episode 2. After you finish it, Up Next, **Play** on the show and offline autoplay go to episode 3. Episode 2 still plays if you paused it partway or it has a file of its own. Plex keeps the skipped episode unwatched, so it can stay in Continue Watching.

If you saved a double episode on 0.1.314 or earlier, connect to Plex once after updating. Offline autoplay then skips the repeat without another download, unless the file on the server has changed.

### Split shows and rewatches

If Jellyfin keeps one show in two folders, Shelfskip lists the seasons from both. After you finish a file that covers episodes 1 and 2, Play and Up Next continue to episode 3. For the same order offline, save episode 3 and download the combined file again if you saved it on 0.1.314 or earlier.

**Play** on a show carries on from the episode you watched last. If you started at season 2, it finishes the later episodes before it offers season 1. If you pause a rewatch, **Play** returns to that episode. Finishing the matching HD or UHD copy removes the older pause from Continue Watching.

### Skip intros and credits

By default, **Skip intro** and **Skip credits** appear during the [media segments](https://jellyfin.org/docs/general/server/metadata/media-segments/) that Jellyfin reports. If a segment is missing, Shelfskip looks for a chapter such as **Opening titles** or **End credits**. This also works on servers older than 10.10.

To change this on Plex or Jellyfin, open **Settings → Skip & autoplay**. **Manual** shows the button, **Automatic** skips without asking and **Hidden** does neither.

If a scene follows the credits, **Skip credits** takes you to that scene. New downloads save the skip times for offline playback. Download an older copy again to add them.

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

While Plex is still waiting for your place to sync, **Resume** on the film’s page uses the pause saved on this device. This works on a first viewing and a rewatch. A newer viewing on another device still takes precedence. **Start over** still plays from the beginning.

If Plex records a finish after Shelfskip stops waiting for a reply, the film can still restart. Shelfskip can’t tell that late finish from a newer one on another device. On a show’s page, **Play** can resume an episode even while Plex is still waiting for your pause to sync.

If you watch two matching Plex downloads, both resume at your last pause after sync. For example, pause HD at 5:00, then rewind UHD to 1:40 and pause. After syncing, either file opens at 1:40 even without a connection.

Open a movie or episode and choose **Download**. For more than one title:

- **A season or show:** choose the download button beside the season. The panel shows how many episodes fit and has **Whole show**.
- **A playlist or collection:** open it and choose the download button.

Pick **Original**, **1080p** or **720p**. Set the usual choice in **More → Settings → Downloads → Download quality**. A smaller copy needs a server that can convert it, and on Jellyfin your account must be allowed to download and convert. Jellyfin can’t say how big a converted copy will be, so the size is an estimate. If that download is cut off, it starts again from the beginning.

If an SD card or USB drive is connected, Shelfskip asks where to save and remembers your last choice. We haven’t tested this with a physical card.

In **More → Settings → Downloads**, choose **Unmetered only** or **Any network** under **Download network**. This also changes queued downloads unless you picked a network for that transfer. **Storage limit** caps the space downloads can use, across every viewer on this device.

In **More → Downloads**, pause and resume one transfer, or choose **Pause all**. Downloads work on Android 10 and later. On Android 10 to 13 we’ve tested them in a simulator, not on a physical device.

New downloads include chapter times and available external text subtitles. Download older copies again to add those files.

Open **More → Downloads** with the same viewer and server. If Plex can’t connect at launch, choose **Downloads** on the connection screen. Wait for **Ready offline** before you leave. When the server is unreachable, the list hides transfers and missing files. A local server can still be reachable without internet access.

To remove saved copies, swipe left on a show, season or individual row under **Ready offline** and tap the trash icon. On TV, move to a saved title and press Right to reach its trash icon. Show and season headings always show theirs. Check which files you’re removing and confirm **Delete**. A whole show includes Specials. Removing a group leaves transfers and watch progress alone.

Play the saved copy from Downloads. Shelfskip remembers where you paused. It uses your Plex server’s played percentage and credits settings to decide when a title counts as watched. If it can’t read a setting, it uses Plex’s default. New downloads keep the completion point for that copy. Older downloads check it when you reconnect. Jellyfin still uses 90% locally.

If a request for those settings times out, Shelfskip keeps your place and checks again. For example, if your server counts a film as watched at 95%, stopping at 92% keeps your bookmark. Shelfskip still uses Plex’s defaults for settings your account can’t access.

Open **More → Downloads** once while connected to group older Jellyfin saves from matching HD and UHD libraries. They stay together offline. Removing a season covers ready copies in both libraries. A matching name alone never joins two shows. A transfer that finishes while you’re deciding stays on the device.

If you play an older Plex download to the end, it shows **Watched** offline. Stop just before the end and Shelfskip keeps your place until it can check Plex’s settings.

If your server goes offline while you stay on Wi-Fi, keep Shelfskip open. It retries every 15 seconds while progress is waiting to sync. Android can delay retries in the background. If you watched more recently on another device, its position wins. If you signed out, sign back in as the same viewer first.

If you pause in the first minute, Plex may ignore the position. Shelfskip keeps it in Downloads and stops retrying after Plex replies. If a title disappears, Plex matches it to a different title or your login expires, Shelfskip keeps your progress locally. Once access returns, select the same viewer again or restart the app to retry.

On Jellyfin, finishing a download updates only the copy you watched. A newer pause on the other copy stays where it was.

## External subtitles

While watching on this device, open **Subtitles**, or **Audio & subtitles** in a watch party, and choose a track. Shelfskip reads external SRT, WebVTT, ASS, SSA and SMI files that Plex or Jellyfin lists for this copy. ASS and SSA keep their colours and positions. If an SMI file has several languages, Shelfskip uses the one the server lists, or the first one in the file if there’s no match.

On Jellyfin, a subtitle file shows its language, plus its own title if it has one. Copies you’ve already downloaded keep their old names.

To search online, choose **Find subtitles** in the same menu. On Jellyfin, it asks the subtitle plugins on your server. You need to be an administrator or have **Allow this user to edit subtitles**. SRT and WebVTT results play for this viewing and aren’t saved. ASS results aren’t listed.

New [downloads](#watch-offline) keep these tracks. Download an older copy again to pick up missing subtitles or restore ASS and SSA styling. Shelfskip skips files over 4 MiB and external image subtitles.

## Picture-in-picture

On a supported phone, foldable or tablet, swipe down on the video to browse Shelfskip underneath it. This works with Plex and Jellyfin streams and downloads, with the controls visible or hidden. Swipe sideways to seek instead.

You can also choose **Picture-in-picture** beside **Lock touch controls** while the video is playing or paused.

Tap the floating video to show Android’s controls. Expand it to return to full screen or close it to stop watching. If you paused before swiping down, the video stays paused at the same spot. Going to the Android Home screen opens picture-in-picture automatically only while the video is playing.

If an episode ends in picture-in-picture, expand the video to see Up Next. The autoplay countdown waits until you can see it.

## Android playback controls

While you watch a Plex or Jellyfin video on this device, Android’s media controls show the title. Use Play or Pause there, on your headset or on your remote. This works for downloads too. When you cast, use the receiver’s controls instead.

Shelfskip pauses when a call takes over the audio. If the player stays open, playback can resume when the call ends. Pressing Pause, unplugging your headphones or reaching the sleep timer cancels that return. Press Play when you’re ready.

On a phone or tablet, the first time you turn off the screen during full-screen playback, the video pauses. When you return, choose **Pause video** or **Keep playing audio** for next time. Dismissing the question keeps **Pause video**. Change your choice in **Settings → Playback → Play with screen off**.

To keep listening for one video, swipe down to open picture-in-picture while it’s playing, then turn off the screen. This works with either setting. Use **Stop** in Android’s media controls to end playback and save your place. Turning the screen back on won’t restart a paused video.

On a remote, press Left or Right while the controls are hidden to skip. The amount appears at the side of the picture with a small timeline, and skips in a row add up. Hold the button to move faster, then let go to jump there. Press **OK** or Up to open the controls. This also works in Live TV, where Right opens the controls once you’re live, and in watch parties. A guest in a self-hosted party gets the controls instead.

On phones, foldables and tablets, the skip buttons sit beside Play. Double-tapping either side also skips.

In **Settings → Skip & autoplay**:

- **Skip back** and **Skip forward** can each be 5, 10 or 30 seconds. This also changes the buttons in picture-in-picture, Android’s media controls and Cast.
- **Rewind on resume** goes back 3, 5, 10 or 30 seconds when you press Play after a pause. It’s off by default.
- **Swipe for brightness and volume** is for touch screens. Swipe up or down on the left for brightness and on the right for volume. While it’s on, use the button for picture-in-picture instead of swiping down.

**Up Next** keeps **Play now** and **Cancel** on screen. The countdown lasts at least as long as Android’s **Time to take action** setting asks.

**Still watching?** appears after two hours of episodes, playlists or collections without a button press. Choose **Keep watching** or **Not now**. Change it to one or three hours, or **Never**, in **Settings → Skip & autoplay**.

### Queue

When you play a collection or playlist, open **Queue** in the player to jump to a later title. On a remote, press Down. On a touch screen, choose **Chapters and info**.

### Picture and sound

- **Dialogue boost** makes quiet speech louder without raising loud scenes as much. Choose **Low** or **High** under **Playback** in the player, or in Settings. It isn’t available with **Audio passthrough** on.
- **Picture size** can be **Fit**, **Fill** or **Stretch**. On a touch screen, you can also pinch.
- **Match frame rate** switches the TV before a film starts, so the picture doesn’t go black partway through the opening. On Android 12 and later it follows the system setting. On Android 10 and 11 it’s off until you turn it on in **Settings → Playback**. We haven’t tested the switch on a physical TV.

### Trailers before films

On Plex, set **Settings → Skip & autoplay → Trailers before films** to one, two or three. They play when you start a single film from the beginning, and you can skip them. This is off by default. Managed and restricted Plex Home viewers don’t get trailers, because Plex doesn’t give them an age rating.

## Audio language

On this device, Shelfskip remembers the audio track you pick for a movie or episode, including commentary. On Jellyfin, choose subtitles again when you resume.

On the series page, open **More actions → Audio language**. Choose **Use playback setting**, **Original language** or a language for that series. A track you picked for an episode still takes priority when you resume it.

When you switch languages in an episode, Shelfskip asks once per series whether to use that language for the **Whole series**. Choose **Just this once** or dismiss the question to keep the change for that episode alone. Commentary and tracks without a language tag don’t trigger the question.

For titles without a saved choice, **Settings → Playback → Audio language** defaults to **Original language**. Choose a language there to prefer it across the current profile and server. Subtitle settings stay separate. For example, you can use English subtitles while a Japanese film plays in Japanese, even if the English dub is the file default.

Shelfskip uses the server’s original audio flag or original language. If the preferred track is missing or unsupported, Shelfskip tries the original, then another playable track. Without reliable tags the dub may still play. Shelfskip avoids recognised commentary unless you select it or no other track can play.

<a id="plex-cast"></a>

## Google Cast

Start a Plex or Jellyfin stream on an Android phone, foldable or tablet with Google Play services. Downloads can’t cast, even when Shelfskip picks a saved copy automatically. Keep the sender and Cast receiver on the same Wi-Fi. The sender relays the stream so the receiver never needs your server credentials.

**Cast** appears in the player once Shelfskip finds a device to cast to. On Android 17, it also shows until you allow local network access.

Tap **Cast** in the player. Allow local network access if Android asks. Choose the TV, check the quality and tap **Cast** to start. Until you confirm, playback stays on your device. To switch while casting, open **Quality**, pick a version and tap **Change quality**.

| Quality | What the TV receives |
| --- | --- |
| Original (selected when available) | The file you’re playing, unchanged. |
| Another version | A different file from the same edition, if available. |
| Up to 1080p | A server conversion capped at 8 Mbps. This option is absent for 720p and SD sources. |
| Up to 720p | A server conversion capped at 4 Mbps. |

Direct casting requires a single MP4, M4V or WebM file. WebM works with Google Cast only. The receiver must support the file’s resolution and codecs. **Compatibility unknown** means you can try the original, including 4K, but the receiver might refuse it. For MKV, choose a different copy or ask your server to convert the file. Your server must allow conversion. Shelfskip won’t start one automatically.

Pause or seek from the sending device. Tap **Play here** to continue on it at the TV’s position. If the receiver rejects a quality change and the previous stream is still playing, choose **Keep watching**. If you lose the connection, playback pauses on your device at the last known TV position.

When the TV finishes an episode, **Up Next** offers the next episode on the sending device. Cast again to send it to the TV. If you start a title on your phone and finish it on the TV, Jellyfin counts two starts, one on each device.

Both conversion limits were checked with a live Plex server. Handoff and quality switching were checked with a simulated receiver only. A physical Cast receiver remains untested.

### Direct Stream

**Original** plays the file as it is. If your device can’t read the file format or play the audio, [Convert if Original fails](#automatic-conversion) lets Plex or Jellyfin keep compatible video without encoding it again. **Original video and audio** means the server only changed the file format. **Original video · Stereo** means it converted the audio to stereo AAC.

To cast an MKV, pick the soundtrack on your phone before you tap **Cast**. When **Direct Stream** is available, check the resolution and sound, then confirm. If the TV refuses it, Shelfskip waits for you to choose another quality.

For subtitles, choose a quality that lists them, such as **Up to 720p** with **English subtitles**. The server has to encode the picture to add the text, so **Direct Stream** won’t appear. If Shelfskip can’t match the track, including subtitles from an online search, choose another track or turn subtitles off before casting.

Plex may need to change the selected tracks on the file while it prepares the stream. Shelfskip tries to put them back unless you’ve changed them elsewhere. If the connection drops, check the selected tracks next time you play the file.

In tests with generated MKV files, both servers kept the 4K picture and the selected 5.1 track. Burning SRT, ASS or PGS subtitles into the picture required a separate video conversion. These checks used software players. They don’t establish which TVs support the stream or play surround sound.

<a id="plex-airplay-experimental"></a>

## AirPlay (experimental)

AirPlay is off by default. Turn on **Settings → Playback → AirPlay (experimental)** before starting a Plex or Jellyfin stream. Shelfskip only looks for AirPlay receivers when this is on.

On your Mac, open **System Settings → General → AirDrop & Continuity**. Allow AirPlay from **Anyone on the Same Network** or **Everyone**. Keep both devices on the same Wi-Fi. If the Mac allows only **Current User**, Shelfskip names it under the list and explains which setting to change. Such a Mac doesn’t make **Cast** appear by itself.

Tap **Cast** in the player, choose a receiver marked **AirPlay**, check the quality and tap **Cast** again.

- If **Require Password** is on, enter the receiver’s AirPlay password and tap **Connect**. Shelfskip remembers it with the pairing. If you see **That password didn’t match**, enter it again.
- If the Mac shows **AirPlay Request**, accept within 15 seconds. Enter the four-digit code it shows. Shelfskip sends it when you type the last digit. If the Mac stops taking codes, wait a few minutes before trying again.

Use **Original** for a compatible MP4 or M4V file. Otherwise choose **Up to 1080p** or **Up to 720p**. Changing quality reconnects to the Mac, which may ask you to accept again. After a conversion, Plex can refuse **Original** for several minutes, which can end the cast. This also affects Google Cast.

The sender ran against a Mac in a test harness. We haven’t tested password pairing with a real receiver, playback on Apple TV or casting from a physical Android device.

## Updates

From public Android 0.1.259 onwards, open **Settings → App updates → Check for update**. If a newer stable release is available, review the changes, choose **Download** with the version number, then **Install update**. Allow Shelfskip to install apps if Android asks, return and confirm **Update**. Checks are manual.

If a check or download stops, the message under **App updates** says why and what to do next, such as **Can’t reach GitHub**, **GitHub is limiting checks** or **Download rejected**. **Try again** checks GitHub first. Links in the release notes open in your browser. On a TV without one, scan the code with your phone.

Builds 202, 208 and 242 check a different channel. Download [shelfskip.apk](https://github.com/thesammykins/shelfskip/releases/latest/download/shelfskip.apk) once and choose **Update** over your existing installation. Use the in-app check for later releases.

If you see **Different signing key** or Android reports a signature conflict, stop and get an update signed with the original key. **Uninstalling deletes your downloads.**

## Report a problem

Open **More → Settings → Report a problem**.

Shelfskip keeps a short record of recent errors on your device so a bug report can say what went wrong. Nothing uploads it. It leaves the device only when you share, copy or save it yourself.

The page shows the whole report. Read it before you send it anywhere:

- your device model, Android version and Shelfskip version
- the display’s size and refresh rate
- recent starts, crashes, playback failures and failed downloads, with the video and audio formats, decoder and error code involved, and whether the player opened for Plex or Jellyfin
- for an AirPlay cast, the steps it reached and where it stopped, whether it used an original or a conversion and whether the receiver asked for a code or a password

It never includes titles, file names, server addresses, receiver names, AirPlay codes or passwords, account names, tokens or device identifiers. The record holds at most 200 events in 48 KB, and older events drop off.

- **On a phone or tablet:** choose **Share report**, or **Copy report** and paste it.
- **On a TV:** choose **Send to phone** and scan the code with a phone on the same Wi-Fi. The phone opens a page with the report, a copy button and a link to the issue form. The page closes when you leave the code, and after five minutes at most. If your network keeps devices apart, choose **Save report** to write `shelfskip-report.txt` to the TV’s Downloads folder.
- **Clear record** deletes the record from the device.

To report a bug, [open an issue](https://github.com/thesammykins/shelfskip/issues/new?template=bug_report.yml), describe the steps and paste the report into the optional field.
