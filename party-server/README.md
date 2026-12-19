# Shelfskip control rooms

The service synchronises playback. Everyone plays their own original from Plex. The container needs no media mounts, Plex credentials, database or persistent storage.

[Host a watch party server](HOSTING.md) with Docker Compose, put it behind Nginx, Caddy or Pangolin and check it with two clients. The app doesn't ship with a hosted endpoint. [Direct connections for two](#direct-connection-for-two-experimental-transport) don't need a server.

## Start or join

Sign in to Plex and open **Party**. Watch parties are on by default unless you disabled them in **Settings → Account**. Shelfskip remembers your choice for this profile and server. Choose **Change preference** to switch.

**Plex Watch Together** uses Plex’s private service. On eligible accounts, choose **Watch Together** beside Play on a movie or episode, or use a show’s next episode. Invite Plex friends, then choose **Start watching**. Guests open **Party → Invitations** on the same Plex server. Everyone needs access to the same item and anyone can control playback. Start a new room for the next item. Plex can change this interface without notice.

Choose **Self-hosted** for separate libraries, host controls, playlists and following a series. The rest of this guide covers that mode only. For groups, choose **Host on server** or **Join**. Enter the same trusted party server hostname on every device, for example `party.example.org`. The app connects to `wss://party.example.org/party` and remembers the hostname after connecting.

Update the relay and every device together. Older versions that use 12-character codes are incompatible. Update both devices for direct parties too.

The host chooses **Start party**, then **Show invite** and shares the 24-character code privately. Guests enter it and choose **Join**. Select **Browse library** to return to the catalogue without leaving. The host can play a movie, start at an episode or play a playlist. Guests match the movie or series in their own library. A matched series follows the host’s season and episode numbers until a copy is missing, ambiguous or incompatible. Audio and subtitles stay local. Solo playback does not use the room server.

## Control playback

The host can play, pause, seek and skip for everyone. By default playback waits for everyone. **Play anyway** lets the host start this item while a guest is still matching, disconnected or buffering. Guests with a compatible copy can catch up. The next item waits for everyone again.

Guests can choose **Request pause** while playing. The host sees the guest's temporary nickname and can choose **Pause for everyone** or **Keep playing**. Playback continues until the host accepts. Only the host can resume.

## Who can see what

**Browsing is private to the viewer and their Plex server.** Opening details no longer asks guests whether they own a title. When the host starts an item, participants receive its title, year or episode details, edition, runtime, playback timing and a room-specific identifier for matching when available. Plex tokens, file URLs, search queries, audio and subtitle choices stay out of party messages.

**The host's device receives each guest's readiness and pause requests.** It assigns temporary nicknames rather than using Plex account names. Guests receive their own nickname, their own request state and group counts. Nobody needs to send a reason for being unready. In a two-person room, the count still tells you whether the other person is ready.

**Hosted playback messages are encrypted end to end.** The app derives encryption keys and a separate room locator from the invite. The relay gets the locator, not the invite. The relay and TLS proxy can see seat numbers, reconnect secrets, room size, message sizes and timing. The proxy sees client IP addresses. Traffic patterns can suggest playback activity. The app remembers the last successful server hostname on the device.

**Treat the invite like a shared key.** Anyone with it can join a free seat. Someone with both the invite and access to relay traffic could read other seats' messages or impersonate the host. Share it only with people you trust. Hiding the invite doesn't revoke it. End the room to stop new joins.

The relay reserves a disconnected seat for 60 seconds. A host timeout ends the room. A guest timeout frees that seat. Rooms expire after eight hours.

## Direct connection for two (experimental transport)

Direct mode uses no container. The Android host listens on TCP 48787 during the session. Use the same LAN or a private VPN where the guest can reach the host address and that port. No automatic NAT traversal or fallback relay is available. Avoid opening the port to the public internet. Both devices see each other's network addresses.

Choose **Host for two**, then **Show invite**. Select a reachable address and share the QR or complete `shelfskip:` text privately. The guest pastes the text into **Join** instead of a server code.

The direct invite contains a 128-bit fingerprint of a temporary TLS certificate and a separate random 128-bit secret. The guest checks the fingerprint before sending the secret. The first guest reserves the only seat with a private reconnect key. A disconnect normally pauses playback for up to 60 seconds. Leaving, timing out or reaching eight hours ends the room.

## TV controls and limits

In 0.1.208, **Join** puts focus on the invite field. Press Down to reach the server hostname for a hosted party, then **Join**. A direct invite skips the hostname. On the host’s timeline, press Down for the playback control. **Next** or **Skip for everyone** appears only when Shelfskip has found another item.

Matching editions, IDs and runtimes within one second can still miss differences between cuts. A successful [two-client check](HOSTING.md#check-two-clients) confirms that the relay passes messages. It doesn’t measure how closely the video frames line up. Four-device playback across separate networks remains unverified.
