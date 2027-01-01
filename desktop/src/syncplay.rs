//! One worker owns the socket and clock. A slow request replaces ticks, never queues them.
use crate::mpv::Player;
use anyhow::Result;
use shelfskip_core::{
    Server,
    syncplay::{Event, Group, Snapshot},
};
use std::{
    sync::{
        Arc, Mutex,
        mpsc::{self, Receiver, RecvTimeoutError, Sender},
    },
    time::{Duration, Instant},
};

pub enum Action {
    List,
    Create(String),
    Join(String),
    Leave,
    Queue(Vec<String>, usize, u64),
    Next,
    Pause,
    Play,
    Seek(u64),
}

pub enum Update {
    Groups(Vec<Group>),
    Group(Event),
    Error,
}

pub(crate) struct Room {
    tx: Sender<Action>,
    events: Receiver<Update>,
    latest: Arc<Mutex<Snapshot>>,
}

impl Room {
    pub fn start(server: &Server) -> Result<Self> {
        let mut client = server.syncplay()?;
        let (tx, rx) = mpsc::channel();
        let (out, events) = mpsc::channel();
        let latest = Arc::new(Mutex::new(Snapshot::default()));
        let position = latest.clone();
        std::thread::Builder::new()
            .name("SyncPlay".into())
            .spawn(move || {
                let mut connected = false;
                let mut next = Instant::now();
                loop {
                    let request = rx.recv_timeout(next.saturating_duration_since(Instant::now()));
                    let result = match request {
                        Ok(Action::List) => client.groups().map(|groups| {
                            let _ = out.send(Update::Groups(groups));
                        }),
                        Ok(Action::Join(id)) => client.join(&id).map(|_| connected = true),
                        Ok(Action::Create(name)) => client.create(&name).map(|_| connected = true),
                        Ok(Action::Leave) => {
                            connected = false;
                            client.leave()
                        }
                        Ok(Action::Next) => client.next_item(),
                        Ok(Action::Play) => client.play(),
                        Ok(Action::Pause) => client.pause(),
                        Ok(Action::Seek(ms)) => client.seek(ms),
                        Ok(Action::Queue(ids, index, ms)) => client.set_queue(&ids, index, ms),
                        Err(RecvTimeoutError::Timeout) => Ok(()),
                        Err(RecvTimeoutError::Disconnected) => {
                            if connected {
                                let _ = client.leave();
                            }
                            break;
                        }
                    };
                    if result.is_err() {
                        let _ = out.send(Update::Error);
                    }
                    if Instant::now() >= next {
                        let now = position.lock().unwrap().clone();
                        match client.poll(now) {
                            Ok(events) => {
                                for event in events {
                                    if matches!(event, Event::Left) {
                                        connected = false;
                                    }
                                    if matches!(event, Event::Load { .. }) {
                                        *position.lock().unwrap() = Snapshot::default();
                                    }
                                    let _ = out.send(Update::Group(event));
                                }
                            }
                            Err(_) => {
                                let _ = out.send(Update::Error);
                            }
                        }
                        next = Instant::now()
                            + Duration::from_millis(if connected { 60 } else { 100 });
                    }
                }
            })?;
        Ok(Self { tx, events, latest })
    }

    pub fn send(&self, action: Action) {
        let _ = self.tx.send(action);
    }
    pub fn next(&self) -> Option<Update> {
        self.events.try_recv().ok()
    }
    pub fn sample(&self, snapshot: Snapshot) {
        *self.latest.lock().unwrap() = snapshot;
    }
}

pub(crate) fn sample(player: &Player, item: &str, ready: bool) -> Snapshot {
    let position = player.position();
    Snapshot {
        item_id: Some(item.into()),
        position_ms: position.unwrap_or(0),
        paused: player.get("pause").as_deref() != Some("no"),
        buffering: !ready
            || position.is_none()
            || ["seeking", "paused-for-cache"]
                .iter()
                .any(|k| player.get(k).as_deref() == Some("yes")),
    }
}

/// Remote events never send commands back to the group.
pub(crate) fn apply(player: &Player, event: &Event) -> Result<()> {
    match event {
        Event::Pause => player.set("pause", "yes"),
        Event::Play => player.set("pause", "no"),
        Event::Seek(ms) => player.seek(*ms),
        _ => Ok(()),
    }
}
