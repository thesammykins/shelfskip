//! Shelfskip rooms, direct or through a relay. Only the host's current title and clock, and
//! each guest's readiness and pause requests, cross the room boundary.
mod direct;
mod relay;
use crate::{Kind, Playback};
use anyhow::{Context, Result, bail, ensure};
use direct::Direct;
use relay::{Keys, Relay};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, BTreeSet},
    sync::mpsc::{SyncSender, TryRecvError},
    time::Instant,
};

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Title {
    pub name: String,
    pub duration: u64,
    pub edition: Option<String>,
    identity: Option<String>,
    pub year: Option<u64>,
    pub series: Option<String>,
    pub season: Option<u64>,
    pub episode: Option<u64>,
}

impl Title {
    fn valid(&self) -> bool {
        (1..=86_400_000).contains(&self.duration)
            && !self.name.trim().is_empty()
            && [&self.name]
                .into_iter()
                .chain(&self.edition)
                .chain(&self.series)
                .all(|s| s.encode_utf16().count() <= 200)
            && self
                .identity
                .as_ref()
                .is_none_or(|s| s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit()))
            && match (&self.series, self.season, self.episode) {
                (None, None, None) => true,
                (Some(s), Some(_), Some(_)) => !s.trim().is_empty(),
                _ => false,
            }
    }

    fn matches(&self, other: &Self) -> bool {
        let normal = |s: &str| s.trim().to_lowercase();
        self.season == other.season
            && self.episode == other.episode
            && self.duration.abs_diff(other.duration) <= 1000
            && normal(self.edition.as_deref().unwrap_or_default())
                == normal(other.edition.as_deref().unwrap_or_default())
            && match (&self.identity, &other.identity) {
                (Some(a), Some(b)) => a == b,
                _ => {
                    normal(&self.name) == normal(&other.name)
                        && self.year.zip(other.year).is_none_or(|(a, b)| a == b)
                        && self
                            .series
                            .as_ref()
                            .zip(other.series.as_ref())
                            .is_none_or(|(a, b)| normal(a) == normal(b))
                }
            }
    }
}

#[derive(Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum Request {
    #[default]
    None,
    Pending,
    Declined,
}

#[derive(Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Timeline {
    pub sequence: i32,
    pub index: u32,
    pub item: Option<Title>,
    position: u64,
    start: Option<i64>,
    pub requested: bool,
    pub ready: usize,
    pub seats: usize,
    #[serde(default)]
    pub play_anyway: bool,
    #[serde(default)]
    pub present: usize,
    #[serde(skip)]
    pub guests: Vec<String>,
    #[serde(skip)]
    pub asking: Option<String>,
    #[serde(skip)]
    pub paused_for: Option<String>,
    pub you: Option<String>,
    #[serde(default)]
    pub request: Request,
}

impl Timeline {
    fn target(&self, time: i64) -> u64 {
        let elapsed = self
            .start
            .map_or(0, |s| time.saturating_sub(s).max(0) as u64);
        self.position
            .saturating_add(elapsed)
            .min(self.item.as_ref().map_or(0, |i| i.duration))
    }
}

#[derive(Serialize, Deserialize)]
struct Report {
    sequence: i32,
    ready: bool,
    asks: u32,
    n: u64,
    sent: i64,
}
#[derive(Serialize, Deserialize)]
struct Snapshot {
    time: i64,
    timeline: Timeline,
    n: u64,
    echo: Option<i64>,
}

enum Event {
    Seat(u32, Vec<u32>),
    Message(Value),
    DirectReport(Report, SyncSender<Snapshot>),
    DirectSnapshot(Snapshot),
    DirectOffline,
    Disconnected,
    Ended(u16),
}

enum Link {
    Relay(Relay),
    Direct(Direct),
}

#[derive(Default)]
struct Guest {
    name: String,
    ready: bool,
    last: u64,
    asks: u32,
    request: Request,
}

pub enum Action {
    Play,
    PlayAnyway,
    Pause,
    Seek(u64),
    RequestPause,
    Answer(bool),
}

pub struct Party {
    host: bool,
    invite: Option<String>,
    keys: Keys,
    link: Link,
    epoch: Instant,
    seat: Option<u32>,
    // The relay announces each connection before its first report. A late
    // report cannot recreate a seat after the guest left. Count only guests
    // who also supplied an authenticated report, never a bare connection.
    online: BTreeSet<u32>,
    guests: BTreeMap<u32, Guest>,
    timeline: Timeline,
    ready: bool,
    asks: u32,
    sent: u64,
    seen: u64,
    offset: Option<i64>,
    best: i64,
    last_snapshot: i64,
    last_report: i64,
}

impl Party {
    pub fn connect(endpoint: &str, invite: Option<&str>) -> Result<Self> {
        let host = invite.is_none();
        let invite = relay::invite(invite)?;
        let keys = Keys::new(&invite, host);
        let relay = Relay::start(endpoint, host, keys.locator.clone())?;
        Ok(Self::new(
            host,
            host.then_some(invite),
            keys,
            Link::Relay(relay),
        ))
    }

    pub fn direct(invite: Option<&str>) -> Result<Self> {
        let host = invite.is_none();
        let (link, code, share) = Direct::start(invite)?;
        Ok(Self::new(
            host,
            share,
            Keys::new(&code, host),
            Link::Direct(link),
        ))
    }

    fn new(host: bool, invite: Option<String>, keys: Keys, link: Link) -> Self {
        Self {
            host,
            invite,
            keys,
            link,
            epoch: Instant::now(),
            seat: None,
            online: BTreeSet::new(),
            guests: BTreeMap::new(),
            timeline: Timeline::default(),
            ready: false,
            asks: 0,
            sent: 0,
            seen: 0,
            offset: None,
            best: i64::MAX,
            last_snapshot: 0,
            last_report: 0,
        }
    }

    pub fn host(&self) -> bool {
        self.host
    }

    pub fn invite(&self) -> Option<&str> {
        self.seat.and(self.invite.as_deref())
    }

    fn now(&self) -> i64 {
        self.epoch.elapsed().as_millis() as i64
    }

    pub fn timeline(&self) -> Option<&Timeline> {
        self.offset.map(|_| &self.timeline)
    }

    /// A missing clock freezes the player. Never extrapolate through a disconnect.
    pub fn clock(&self) -> Option<(u64, bool)> {
        let at = self.now().saturating_add(self.offset?);
        Some((
            self.timeline.target(at),
            self.timeline.start.is_some_and(|s| at >= s),
        ))
    }

    /// Called only for explicit Play or a host queue transition, never while browsing.
    pub fn select(&mut self, play: &Playback) -> Result<()> {
        ensure!(self.timeline().is_some(), "Waiting for the party server");
        let item = &play.item;
        ensure!(
            item.playable() && !play.offline(),
            "Choose an online film or episode"
        );
        let film = item.kind == Kind::Movie;
        let title = Title {
            name: item.title.clone(),
            duration: play.duration,
            edition: play.edition.clone(),
            identity: play
                .guid
                .starts_with("plex://")
                .then(|| self.keys.identity(&play.guid)),
            year: if film { item.year } else { None },
            series: item.series_title.clone().filter(|_| !film),
            season: item.season.filter(|_| !film),
            episode: item.number.filter(|_| !film),
        };
        ensure!(
            title.valid() && (film || title.series.is_some()),
            "This title lacks party metadata"
        );
        if !self.host {
            let wanted = self
                .timeline
                .item
                .as_ref()
                .context("Waiting for the host to choose a title")?;
            ensure!(
                wanted.matches(&title),
                "Choose the same title and edition as the host"
            );
            return Ok(());
        }
        self.timeline = Timeline {
            sequence: self.timeline.sequence + 1,
            index: self.timeline.index + 1,
            item: Some(title),
            position: play.start,
            requested: true,
            ..Default::default()
        };
        self.reset_ready();
        self.publish(None)
    }

    fn reset_ready(&mut self) {
        self.ready = false;
        for guest in self.guests.values_mut() {
            guest.ready = false;
        }
    }

    pub fn ready(&mut self, sequence: i32, ready: bool) -> Result<()> {
        if self.offset.is_none() || sequence != self.timeline.sequence || self.ready == ready {
            return Ok(());
        }
        self.ready = ready;
        if self.host {
            self.publish(None)
        } else {
            self.report()
        }
    }

    pub fn control(&mut self, sequence: i32, action: Action) -> Result<()> {
        if self.offset.is_none() || sequence != self.timeline.sequence {
            return Ok(());
        }
        let state = &mut self.timeline;
        if !self.host {
            ensure!(
                matches!(action, Action::RequestPause),
                "Only the host controls playback"
            );
            // Already paused, so there is nothing to ask for.
            if !state.requested {
                return Ok(());
            }
            self.asks += 1;
            return self.report();
        }
        let title = state.item.as_ref().context("Choose a title first")?;
        match action {
            Action::Pause => state.requested = false,
            Action::Play | Action::PlayAnyway => {
                state.requested = true;
                state.paused_for = None;
                state.play_anyway |= matches!(action, Action::PlayAnyway);
            }
            Action::Seek(ms) => {
                ensure!(ms < title.duration, "Outside this title");
                state.position = ms;
                state.start = None;
                state.sequence += 1;
                self.reset_ready();
            }
            Action::Answer(accept) => {
                let Some(guest) = self
                    .guests
                    .values_mut()
                    .find(|g| g.request == Request::Pending)
                else {
                    return Ok(());
                };
                if accept {
                    state.requested = false;
                    state.paused_for = Some(guest.name.clone());
                } else {
                    guest.request = Request::Declined;
                }
            }
            Action::RequestPause => bail!("Only a guest can request a pause"),
        }
        self.publish(None)
    }

    fn report(&mut self) -> Result<()> {
        let Some(seat) = self.seat else { return Ok(()) };
        self.sent += 1;
        self.last_report = self.now();
        let report = Report {
            sequence: if self.offset.is_none() {
                -1
            } else {
                self.timeline.sequence
            },
            ready: self.ready,
            asks: self.asks,
            n: self.sent,
            sent: self.last_report,
        };
        match &self.link {
            Link::Direct(direct) => direct.report(report),
            Link::Relay(relay) => {
                let frame = self.keys.seal(seat, &report)?;
                relay
                    .send
                    .try_send(json!({"box":frame}))
                    .context("Could not reach host")
            }
        }
    }

    fn publish(&mut self, reply: Option<(u32, i64)>) -> Result<()> {
        let now = self.now();
        let t = &mut self.timeline;
        let previous = t.clone();
        if !t.requested {
            for guest in self.guests.values_mut() {
                guest.request = Request::None;
            }
        }
        t.ready = usize::from(self.ready) + self.guests.values().filter(|g| g.ready).count();
        t.seats = 1 + self.guests.len();
        t.guests = self
            .online
            .iter()
            .filter_map(|id| self.guests.get(id))
            .map(|g| g.name.clone())
            .collect();
        t.present = t.guests.len() + 1;
        t.asking = self
            .guests
            .values()
            .find(|g| g.request == Request::Pending)
            .map(|g| g.name.clone());
        if t.requested && self.ready && (t.play_anyway || t.ready == t.seats) {
            t.start.get_or_insert(now + 900);
        } else if t.start.is_some() {
            t.position = t.target(now);
            t.start = None;
        }
        let Link::Relay(relay) = &self.link else {
            return Ok(());
        };
        if self.seat.is_none() {
            return Ok(());
        }
        for (&seat, g) in &self.guests {
            let echo = reply.filter(|(s, _)| *s == seat).map(|(_, v)| v);
            if !self.online.contains(&seat) || (reply.is_some() && echo.is_none() && previous == *t)
            {
                continue;
            }
            self.sent += 1;
            // Host-only fields are deliberately excluded from Timeline's wire format.
            let timeline = Timeline {
                you: Some(g.name.clone()),
                request: g.request,
                ..t.clone()
            };
            let frame = self.keys.seal(
                seat,
                &Snapshot {
                    time: now,
                    timeline,
                    n: self.sent,
                    echo,
                },
            )?;
            relay
                .send
                .try_send(json!({"to":seat,"box":frame}))
                .context("Party connection busy")?;
        }
        Ok(())
    }

    fn receive_report(&mut self, seat: u32, report: Report) -> Result<()> {
        if report.n == 0 || (!self.guests.contains_key(&seat) && self.guests.len() >= 31) {
            return Ok(());
        }
        let guest = self.guests.entry(seat).or_insert_with(|| Guest {
            name: format!("Guest {seat}"),
            ..Guest::default()
        });
        if report.n <= guest.last {
            return Ok(());
        }
        guest.last = report.n;
        if report.sequence == self.timeline.sequence {
            guest.ready = report.ready;
            if report.asks > guest.asks && self.timeline.requested {
                guest.request = Request::Pending;
            }
        }
        guest.asks = guest.asks.max(report.asks);
        self.publish(Some((seat, report.sent)))
    }

    fn receive_snapshot(&mut self, snapshot: Snapshot, seats: usize) {
        let mut t = snapshot.timeline;
        if snapshot.n <= self.seen
            || t.sequence < self.timeline.sequence
            || t.index < self.timeline.index
            || !(1..=seats).contains(&t.seats)
            || t.ready > t.seats
            || t.present > t.seats
            || t.item
                .as_ref()
                .is_some_and(|i| !i.valid() || t.position > i.duration)
        {
            return;
        }
        if t.present == 0 {
            t.present = t.seats;
        }
        let now = self.now();
        self.seen = snapshot.n;
        self.last_snapshot = now;
        if let Some(sent) = snapshot.echo
            && let Some(rtt) = now.checked_sub(sent)
            && (0..=self.best.min(5000)).contains(&rtt)
        {
            self.best = rtt;
            self.offset = Some(snapshot.time.saturating_sub(now - rtt / 2));
        }
        if t.sequence != self.timeline.sequence {
            self.ready = false;
        }
        self.timeline = t;
    }

    fn message(&mut self, msg: Value) -> Result<()> {
        let Some(local) = self.seat else {
            return Ok(());
        };
        if let Some(frame) = msg["box"].as_str() {
            if self.host {
                let Some(seat) = msg["from"]
                    .as_u64()
                    .and_then(|n| u32::try_from(n).ok())
                    .filter(|n| self.online.contains(n))
                else {
                    return Ok(());
                };
                let Some(r) = self.keys.open::<Report>(seat, frame) else {
                    return Ok(());
                };
                return self.receive_report(seat, r);
            }
            if let Some(s) = self.keys.open::<Snapshot>(local, frame) {
                self.receive_snapshot(s, 32);
            }
        } else if self.host
            && let Some(seat) = msg["seat"].as_u64().and_then(|s| u32::try_from(s).ok())
            && seat > 0
        {
            if msg["gone"] == true {
                self.online.remove(&seat);
                self.guests.remove(&seat);
            } else if msg["online"] == true && self.online.len() < 31 {
                self.online.insert(seat);
            } else if msg["online"] == false {
                self.online.remove(&seat);
                if let Some(g) = self.guests.get_mut(&seat) {
                    g.ready = false;
                    g.request = Request::None;
                }
            } else {
                return Ok(());
            }
            self.publish(None)?;
        }
        Ok(())
    }

    pub fn poll(&mut self) -> Result<()> {
        for _ in 0..64 {
            let event = match &self.link {
                Link::Relay(relay) => relay.events.try_recv(),
                Link::Direct(direct) => {
                    ensure!(!direct.stopped(), "Party ended");
                    direct.events.try_recv()
                }
            };
            match event {
                Ok(Event::Seat(id, reserved)) => {
                    self.seat = Some(id);
                    if self.host {
                        self.offset = Some(0);
                        self.guests.retain(|id, _| reserved.contains(id));
                        self.publish(None)?;
                    } else {
                        self.last_snapshot = self.now();
                        self.report()?;
                    }
                }
                Ok(Event::Message(msg)) => self.message(msg)?,
                Ok(Event::DirectReport(report, reply)) => {
                    let echo = report.sent;
                    self.online.insert(1);
                    self.receive_report(1, report)?;
                    if let Some(guest) = self.guests.get(&1) {
                        self.sent += 1;
                        let _ = reply.try_send(Snapshot {
                            time: self.now(),
                            timeline: Timeline {
                                you: Some(guest.name.clone()),
                                request: guest.request,
                                ..self.timeline.clone()
                            },
                            n: self.sent,
                            echo: Some(echo),
                        });
                    }
                }
                Ok(Event::DirectSnapshot(snapshot)) => self.receive_snapshot(snapshot, 2),
                Ok(Event::DirectOffline) => {
                    self.online.remove(&1);
                    if let Some(guest) = self.guests.get_mut(&1) {
                        guest.ready = false;
                        guest.request = Request::None;
                    }
                    self.publish(None)?;
                }
                Ok(Event::Disconnected) => {
                    self.seat = None;
                    self.online.clear();
                    self.offset = None;
                    self.best = i64::MAX;
                    self.reset_ready();
                    if self.host {
                        self.publish(None)?;
                    }
                }
                Ok(Event::Ended(4001)) => bail!("Party invite expired or invalid"),
                Ok(Event::Ended(4002)) => bail!("Party is full"),
                Ok(Event::Ended(0)) if matches!(self.link, Link::Direct(_)) => {
                    bail!("Party host disconnected")
                }
                Ok(Event::Ended(_)) | Err(TryRecvError::Disconnected) => bail!("Party ended"),
                Err(TryRecvError::Empty) => break,
            }
        }
        if !self.host && self.seat.is_some() {
            let gap = self.now() - self.last_snapshot;
            ensure!(gap < 60_000, "Party host disconnected");
            if gap > 4000 {
                self.ready = false;
                self.offset = None;
                self.best = i64::MAX;
            }
            let interval = if matches!(self.link, Link::Direct(_)) {
                100
            } else {
                1000
            };
            if self.now() - self.last_report >= interval {
                self.report()?;
            }
        }
        Ok(())
    }
}
