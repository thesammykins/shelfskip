# Jellyfin SyncPlay

Unreleased. `shelfskip-syncplay` runs one Jellyfin session on a blocking worker. It owns the HTTP requests, WebSocket, server clock and group timeline. The app owns login, media resolution, progress reporting and the decoder. Plex Watch Together and Shelfskip parties use their own protocols.

## Connect a player

On desktop, call `Device::open(dir)?.with_jellyfin_identity(short_hostname, env!("CARGO_PKG_VERSION"))?` before signing in or restoring a session. Supply one ASCII hostname label (1–63 letters, digits, hyphens or underscores), never a domain. Changing the name or version preserves the installation ID and saved credentials. Use `server.syncplay()` so HTTP and WebSocket reconnects identify the same device as login. Android keeps its native device name.

After restoring a Jellyfin login, call `server.report_jellyfin_capabilities()` once on a desktop worker. Jellyfin can otherwise show the previous session name until playback starts. The call announces video playback without remote control. A failure does not invalidate the login.

For a standalone client:

1. Pass `Client::new` the approved server base (including any path prefix), access token and **same device ID used at login**. Use distinct device IDs for two players. The client uses header authentication and rejects redirects. Use HTTPS outside a trusted network; the caller must approve cleartext HTTP before passing a URL.
2. Call `groups()` to list groups, then `join(id)` or `create(name)`. `Joined` confirms membership and refreshes participants when other sessions enter or leave. An HTTP success alone doesn't confirm a join. For example, Jellyfin can reject a vanished group on the socket after returning 204.
3. Call `poll(snapshot)` every 50–100 ms, including when idle or paused. Pass the actual **Jellyfin item ID**, position in milliseconds, pause flag and buffering state. Use `None` until the item is known. Process events in order on the player thread.
4. Send user actions through `play`, `pause`, `seek` and `next_item`. `set_queue` replaces the group queue with Jellyfin item IDs, a zero-based index and a starting position in milliseconds. Only call it for a deliberate replacement, never on a participant refresh. Don't echo player events or independently auto-advance.
5. Keep polling after a socket failure. The worker rejoins and obtains the current queue instead of replaying commands. A rejected join returns an error followed by `Left` on the next poll. Call `leave()` before closing or switching accounts. This clears local sync even if the server can't be reached.

| Event | Player action |
| --- | --- |
| `Queue(ids)` | Replace the displayed order. Empty means stop playback. An append alone must not reload the decoder. |
| `Load { item_id, position_ms }` | Resolve this item on the signed-in server and prepare **paused** at the supplied position, ignoring local resume. Report buffering until seekable. A repeated ID can be a different playlist entry. |
| `Pause`, `Seek(ms)`, `Play` | Apply locally at normal speed. Use an absolute, accurate seek. Leave tracks and volume local. |
| `Left` | Remove group controls and return to local control. |

The worker converts Jellyfin's 100 ns ticks to milliseconds and schedules commands against `GetUtcTime` plus monotonic elapsed time. It reports latency on joining and refreshes the clock every minute. It corrects drift over 350 ms while playing or 100 ms while paused, at most once per second. Explicit group seeks bypass that limit. These thresholds are correction triggers, not guarantees of frame accuracy.

## Existing clients need separate adapters

| Client | Integration boundary |
| --- | --- |
| Native desktop | Feed mpv's `time-pos`, `pause` and loading/cache state from the playback worker. Resolve `Load` through the authenticated Jellyfin client. Never block the UI on `poll`. |
| Android TV, phone, tablet and XR | Keep the login inside `core:jellyfin` and pass it to a native worker through a private binding. `PlaybackActivity` and `JellyfinPlayer` must preserve the group across item changes. Resolve `part.titleId` and call `Jellyfin.open(part, positionMs)` instead of choosing a local bookmark. In `core:playback`, use `OriginalPlayback` on the main thread with `autoplay = false`, normal speed and `rewindMs = 0`. Sample `positionMs`, `!playWhenReady` and `PlaybackState.Loading`; apply `pause()`, `seekTo()` and `play()`. Route media-session controls through the same group requests. Never send a download path, tuner session or Plex room ID. |
| LG webOS | `webos/src/playback.rs` reports progress; `webos/tv/src/player.rs` drives the TV player. The service is WebAssembly. It needs asynchronous HTTP, socket and timer bindings instead of this native blocking transport. |
| Quest | The experimental library signs into Plex. It needs Jellyfin login and item resolution before it can join a group. |

## Interoperability check

On Linux, use two test videos and Jellyfin Server 12.4 with SyncPlay permission. Start a group in Jellyfin Web and join from the worker. Set a queue at five seconds, pause from the worker, seek to 30 seconds while paused and resume from Web. Check both player clocks, then advance to the second item. Repeat with two worker sessions: offset one decoder by five seconds locally, report buffering, cut one socket, append a duplicate of the current item and advance to it. Both players should recover the same position and only reload the duplicate on advance. Stop, leave both sessions and try the expired group ID.

This checks the protocol and player contract. It does not verify a packaged app, an Android binding, a webOS build or a Quest client.
