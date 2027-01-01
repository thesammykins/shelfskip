//! Jellyfin SyncPlay for native playback workers.
//! Poll on one blocking worker. Only user gestures should issue requests;
//! applying an event to the local player must never echo it to the group.

mod transport;
use chrono::{DateTime, Utc};
use serde::Deserialize;
use serde_json::{json, Value};
use std::time::{Duration, Instant};
use transport::Transport;
pub use transport::{Identity, Socket};
use uuid::Uuid;

pub type Result<T> = std::result::Result<T, Box<dyn std::error::Error + Send + Sync>>;

#[derive(Clone, Debug, Deserialize)]
pub struct Group {
    #[serde(rename = "GroupId")]
    pub id: String,
    #[serde(rename = "GroupName")]
    pub name: String,
    #[serde(rename = "Participants")]
    pub participants: Vec<String>,
}

#[derive(Clone, Debug, Default)]
pub struct Snapshot {
    pub item_id: Option<String>,
    pub position_ms: u64,
    pub paused: bool,
    pub buffering: bool,
}

#[derive(Clone, Debug)]
pub enum Event {
    /// Prepare paused. Report buffering until the requested item is seekable.
    Load {
        item_id: String,
        position_ms: u64,
    },
    Play,
    Pause,
    Seek(u64),
    /// Also emitted when the participant list changes.
    Joined(Group),
    Left,
    /// Empty when the group stops playback.
    Queue(Vec<String>),
}

#[derive(Deserialize)]
#[serde(rename_all = "PascalCase")]
struct Entry {
    item_id: Uuid,
    playlist_item_id: Uuid,
}

#[derive(Deserialize)]
#[serde(rename_all = "PascalCase")]
struct Queue {
    playlist: Vec<Entry>,
    playing_item_index: i32,
    start_position_ticks: u64,
    last_update: DateTime<Utc>,
    reason: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "PascalCase")]
struct Command {
    playlist_item_id: Uuid,
    when: DateTime<Utc>,
    emitted_at: DateTime<Utc>,
    position_ticks: u64,
    command: Action,
}

#[derive(Deserialize, PartialEq)]
enum Action {
    Pause,
    Unpause,
    Seek,
    Stop,
}

struct Playback {
    item: Uuid,
    entry: Uuid,
    position: u64,
    playing_since: Option<DateTime<Utc>>,
    command: Option<Command>,
    last_command: Option<DateTime<Utc>>,
    ready: bool,
    corrected: Option<Instant>,
}

fn ticks(ms: u64) -> Result<i64> {
    Ok(i64::try_from(ms)?
        .checked_mul(10_000)
        .ok_or("Position out of range")?)
}

pub struct Client {
    server: Transport,
    socket: Option<Socket>,
    group: Option<Uuid>,
    playback: Option<Playback>,
    queue_time: Option<DateTime<Utc>>,
    clock: (DateTime<Utc>, Instant),
    retry_at: Instant,
    left: bool,
}

impl Client {
    pub fn new(base: &str, token: &str, device_id: &str) -> Result<Self> {
        Self::with_identity(base, token, device_id, &Identity::default())
    }

    pub fn with_identity(
        base: &str,
        token: &str,
        device_id: &str,
        identity: &Identity,
    ) -> Result<Self> {
        Ok(Self {
            server: Transport::new(base, identity.headers(device_id, Some(token))?)?,
            socket: None,
            group: None,
            playback: None,
            queue_time: None,
            clock: (Utc::now(), Instant::now()),
            retry_at: Instant::now(),
            left: false,
        })
    }

    pub fn groups(&self) -> Result<Vec<Group>> {
        self.server.get("SyncPlay/List")
    }

    /// An independent Jellyfin session, for example a live tuner, must not
    /// inherit the lifetime or membership of a SyncPlay group.
    pub fn session_socket(&self) -> Result<Socket> {
        self.server.connect()
    }

    fn connect(&mut self) -> Result<()> {
        let socket = self.server.connect()?;
        self.socket = Some(socket);
        self.playback = None;
        self.queue_time = None;
        Ok(())
    }

    fn sync_clock(&mut self) -> Result<()> {
        let (now, latency) = self.server.clock()?;
        self.clock = (now, Instant::now());
        self.server.post("Ping", json!({"Ping":latency}))
    }

    pub fn create(&mut self, name: &str) -> Result<()> {
        if name.trim().is_empty() {
            return Err("Enter a group name".into());
        }
        if self.group.is_some() {
            return Err("Leave the current group first".into());
        }
        self.connect()?;
        let group: Group = self
            .server
            .request("New", json!({"GroupName":name.trim()}))?
            .json()?;
        self.group = Some(Uuid::parse_str(&group.id)?);
        Ok(())
    }

    pub fn join(&mut self, id: &str) -> Result<()> {
        let id = Uuid::parse_str(id)?;
        if self.group.is_some() {
            return Err("Leave the current group first".into());
        }
        self.connect()?;
        self.server.post("Join", json!({"GroupId":id}))?;
        self.group = Some(id);
        Ok(())
    }

    fn clear(&mut self) {
        self.socket = None;
        self.group = None;
        self.playback = None;
        self.queue_time = None;
        self.left = true;
    }

    pub fn leave(&mut self) -> Result<()> {
        self.clear();
        self.server.post("Leave", json!({}))
    }

    pub fn set_queue(&self, ids: &[String], index: usize, position_ms: u64) -> Result<()> {
        if index >= ids.len() {
            return Err("Invalid queue index".into());
        }
        let items = ids
            .iter()
            .map(|id| Uuid::parse_str(id))
            .collect::<std::result::Result<Vec<_>, _>>()?;
        self.server.post(
            "SetNewQueue",
            json!({
                "PlayingQueue": items,
                "PlayingItemPosition": index,
                "StartPositionTicks": ticks(position_ms)?,
            }),
        )
    }

    pub fn next_item(&self) -> Result<()> {
        let entry = self.playback.as_ref().ok_or("No active item")?.entry;
        self.server
            .post("NextItem", json!({"PlaylistItemId":entry}))
    }

    pub fn play(&self) -> Result<()> {
        self.server.post("Unpause", json!({}))
    }

    pub fn pause(&self) -> Result<()> {
        self.server.post("Pause", json!({}))
    }

    pub fn seek(&self, position_ms: u64) -> Result<()> {
        self.server
            .post("Seek", json!({"PositionTicks":ticks(position_ms)?}))
    }

    /// Continue polling after a transient error. A fresh socket rejoins the same
    /// group and obtains its current queue rather than replaying local commands.
    pub fn poll(&mut self, snapshot: Snapshot) -> Result<Vec<Event>> {
        let mut events = Vec::new();
        if std::mem::take(&mut self.left) {
            events.push(Event::Left);
        }
        if self.socket.is_none() {
            let Some(id) = self.group else {
                return Ok(events);
            };
            if Instant::now() < self.retry_at {
                return Ok(events);
            }
            self.retry_at = Instant::now() + Duration::from_secs(2);
            self.connect()?;
            if let Err(e) = self.server.post("Join", json!({"GroupId":id})) {
                self.socket = None;
                return Err(e);
            }
        }
        for _ in 0..64 {
            let Some(socket) = &mut self.socket else {
                break;
            };
            let result = match socket.read() {
                Ok(Some(message)) => self.receive(message, &mut events),
                Ok(None) => break,
                Err(e) => Err(e),
            };
            if let Err(e) = result {
                // A failed update can lose a Load or Joined from this batch.
                // Rejoin for a fresh snapshot unless Jellyfin ended membership.
                self.socket = None;
                self.playback = None;
                return Err(e);
            }
        }
        if self.clock.1.elapsed() > Duration::from_secs(60)
            && self.group.is_some()
            && self.socket.is_some()
            && events.is_empty()
        {
            self.sync_clock()?;
        }
        if let Some(player) = &mut self.playback {
            let now = self.clock.0 + self.clock.1.elapsed();
            if !events.iter().any(|e| matches!(e, Event::Load { .. })) {
                player.tick(&self.server, now, snapshot, &mut events)?;
            }
        }
        Ok(events)
    }

    fn receive(&mut self, message: Value, events: &mut Vec<Event>) -> Result<()> {
        let data = &message["Data"];
        let kind = message["MessageType"].as_str().unwrap_or_default();
        if !matches!(kind, "SyncPlayCommand" | "SyncPlayGroupUpdate") {
            return Ok(());
        }
        let update = data["Type"].as_str().unwrap_or_default();
        if matches!(
            update,
            "GroupDoesNotExist" | "NotInGroup" | "LibraryAccessDenied"
        ) {
            self.clear();
            return Err(format!("SyncPlay: {update}").into());
        }
        let id: Uuid = serde_json::from_value(data["GroupId"].clone())?;
        if self.group != Some(id) {
            return Ok(());
        }
        if kind == "SyncPlayCommand" {
            let cmd: Command = serde_json::from_value(data.clone())?;
            if let Some(p) = &mut self.playback {
                if p.last_command.is_some_and(|time| time >= cmd.emitted_at) {
                    return Ok(());
                }
                if cmd.command == Action::Stop {
                    if cmd.emitted_at >= self.queue_time.unwrap_or_default() {
                        self.queue_time = Some(cmd.emitted_at);
                        self.playback = None;
                        events.extend([Event::Pause, Event::Queue(vec![])]);
                    }
                } else if cmd.playlist_item_id == p.entry {
                    p.last_command = Some(cmd.emitted_at);
                    p.command = Some(cmd);
                }
            }
            return Ok(());
        }
        match update {
            "GroupJoined" => {
                let group: Group = serde_json::from_value(data["Data"].clone())?;
                self.sync_clock()?;
                events.push(Event::Joined(group));
            }
            "UserJoined" | "UserLeft" => {
                events.push(Event::Joined(self.server.get(&format!("SyncPlay/{id}"))?))
            }
            "GroupLeft" => {
                self.clear();
                self.left = false;
                events.push(Event::Left);
            }
            "PlayQueue" => self.queue(serde_json::from_value(data["Data"].clone())?, events)?,
            _ => (),
        }
        Ok(())
    }

    fn queue(&mut self, queue: Queue, events: &mut Vec<Event>) -> Result<()> {
        if self.queue_time.is_some_and(|t| t > queue.last_update) {
            return Ok(());
        }
        self.queue_time = Some(queue.last_update);
        events.push(Event::Queue(
            queue
                .playlist
                .iter()
                .map(|i| i.item_id.simple().to_string())
                .collect(),
        ));
        if queue.playlist.is_empty() {
            self.playback = None;
            events.push(Event::Pause);
            return Ok(());
        }
        let item = queue
            .playlist
            .get(queue.playing_item_index as usize)
            .ok_or("Invalid SyncPlay queue")?;
        if self
            .playback
            .as_ref()
            .is_some_and(|p| p.entry == item.playlist_item_id)
            && !matches!(
                queue.reason.as_str(),
                "NewPlaylist" | "SetCurrentItem" | "NextItem" | "PreviousItem"
            )
        {
            return Ok(());
        }
        let position = queue.start_position_ticks / 10_000;
        self.playback = Some(Playback {
            item: item.item_id,
            entry: item.playlist_item_id,
            position,
            playing_since: None,
            command: None,
            last_command: None,
            ready: false,
            corrected: None,
        });
        events.push(Event::Load {
            item_id: item.item_id.simple().to_string(),
            position_ms: position,
        });
        Ok(())
    }
}

impl Playback {
    fn tick(
        &mut self,
        server: &Transport,
        now: DateTime<Utc>,
        snapshot: Snapshot,
        events: &mut Vec<Event>,
    ) -> Result<()> {
        if snapshot
            .item_id
            .as_deref()
            .and_then(|id| Uuid::parse_str(id).ok())
            != Some(self.item)
        {
            return Ok(());
        }
        if self.command.as_ref().is_some_and(|c| c.when <= now) {
            let cmd = self.command.take().unwrap();
            self.position = cmd.position_ticks / 10_000;
            self.playing_since = (cmd.command == Action::Unpause).then_some(cmd.when);
            if cmd.command == Action::Seek {
                self.ready = false;
                events.extend([Event::Pause, Event::Seek(self.position)]);
                self.corrected = Some(Instant::now());
                return Ok(());
            }
        }
        let elapsed = self
            .playing_since
            .map_or(0, |t| (now - t).num_milliseconds().max(0) as u64);
        let target = self.position.saturating_add(elapsed);
        if !snapshot.buffering {
            let playing = self.playing_since.is_some();
            if !playing && !snapshot.paused {
                events.push(Event::Pause);
            }
            let tolerance = if playing { 350 } else { 100 };
            if snapshot.position_ms.abs_diff(target) > tolerance {
                if self
                    .corrected
                    .is_none_or(|t| t.elapsed() >= Duration::from_secs(1))
                {
                    events.push(Event::Seek(target));
                    self.corrected = Some(Instant::now());
                }
                // A seek may still be in flight. Don't tell Jellyfin we're ready yet.
                return Ok(());
            }
            if playing && snapshot.paused {
                events.push(Event::Play);
            }
        }
        let ready = !snapshot.buffering;
        if self.ready != ready && events.is_empty() {
            server.post(
                if ready { "Ready" } else { "Buffering" },
                json!({
                    "When": now,
                    "PositionTicks": ticks(snapshot.position_ms)?,
                    "IsPlaying": !snapshot.paused,
                    "PlaylistItemId": self.entry,
                }),
            )?;
            self.ready = ready;
        }
        Ok(())
    }
}
