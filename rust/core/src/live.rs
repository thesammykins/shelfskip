//! A tune owns exactly one receiver slot. Only the selected server may supply bytes.
use crate::{
    Item, Kind, Media, Playback, Server, State, identity::*, playback::Origin, profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use chrono::{DateTime, Utc};
use reqwest::Method;
use serde_json::{Value, json};
use std::{
    io::{self, Read},
    sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
        mpsc,
    },
    thread,
    time::{Duration, Instant},
};
use uuid::Uuid;

#[derive(Clone, Debug, PartialEq)]
pub struct Channel {
    pub name: String,
    pub number: String,
    scope: String,
    key: String,
    dvr: Option<u64>,
    devices: Vec<String>,
    grid: Option<(String, String)>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Programme {
    pub title: String,
    pub start: i64,
    pub end: i64,
    pub channel: Channel,
    id: String,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Booking {
    pub programme: Programme,
    id: String,
    before: i64,
    after: i64,
}

fn hex(value: &Value) -> Option<String> {
    let s = value.as_str()?;
    (s.len() == 32 && s.bytes().all(|b| b.is_ascii_hexdigit())).then(|| s.to_owned())
}
fn timestamp(s: &Value) -> Option<i64> {
    Some(DateTime::parse_from_rfc3339(s.as_str()?).ok()?.timestamp())
}
fn number(v: &Value) -> Option<u64> {
    v.as_u64().or_else(|| v.as_str()?.parse().ok())
}
fn field(v: &Value) -> Option<String> {
    v.as_str()
        .filter(|s| !s.is_empty())
        .map(str::to_owned)
        .or_else(|| v.as_u64().map(|n| n.to_string()))
}

impl Server {
    fn tv_policy(&self) -> Result<Value> {
        ensure!(
            self.provider() == Provider::Jellyfin,
            "Recording requires Jellyfin"
        );
        let user = self.get("Users/Me")?;
        ensure!(user["Id"] == self.auth.viewer, "Viewer changed");
        let policy = &user["Policy"];
        ensure!(
            policy["EnableLiveTvAccess"] == true && policy["EnableMediaPlayback"] == true,
            "Live TV is disabled for this viewer"
        );
        Ok(policy.clone())
    }

    pub fn channels(&self) -> Result<Vec<Channel>> {
        let scope = self.scope();
        let mut result = Vec::<Channel>::new();
        if self.provider() == Provider::Jellyfin {
            self.tv_policy()?;
            for row in rows(&self.get("LiveTv/Channels")?, "Items") {
                if row["Type"] != "TvChannel"
                    || row["ChannelType"] != "TV"
                    || row["ServerId"] != self.auth.machine
                {
                    continue;
                }
                let Some(key) = hex(&row["Id"]) else { continue };
                let Some(name) = field(&row["Name"]) else {
                    continue;
                };
                result.push(Channel {
                    name,
                    number: field(&row["Number"]).unwrap_or_default(),
                    key,
                    scope: scope.clone(),
                    dvr: None,
                    devices: vec![],
                    grid: None,
                });
            }
            return Ok(result);
        }
        let dvrs = self.get("livetv/dvrs")?;
        for row in rows(&dvrs["MediaContainer"], "Dvr") {
            let Some(dvr) = number(&row["key"]).filter(|n| *n > 0) else {
                continue;
            };
            let epg = ["xmltv", "cloud", "custom"]
                .map(|k| format!("tv.plex.providers.epg.{k}:{dvr}"))
                .into_iter()
                .find(|name| row["epgIdentifier"] == *name);
            let lineup = epg
                .as_ref()
                .and_then(|name| self.get(&format!("./{name}/lineups/dvr/channels")).ok())
                .unwrap_or_default();
            for device in rows(row, "Device") {
                if device["state"] != "enabled" || device["protocol"] != "livetv" {
                    continue;
                }
                let Some(device_id) = field(&device["key"]) else {
                    continue;
                };
                for map in rows(device, "ChannelMapping") {
                    if number(&map["enabled"]) != Some(1) {
                        continue;
                    }
                    let Some(key) = field(&map["channelKey"]).filter(|s| {
                        s.len() <= 256
                            && s.as_bytes()[0].is_ascii_alphanumeric()
                            && s.bytes()
                                .all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
                    }) else {
                        continue;
                    };
                    let Some(number) = field(&map["deviceIdentifier"]) else {
                        continue;
                    };
                    if let Some(found) = result
                        .iter_mut()
                        .find(|c| c.key == key && c.dvr == Some(dvr))
                    {
                        found.devices.push(device_id.clone());
                        continue;
                    }
                    let station = rows(&lineup["MediaContainer"], "Channel")
                        .iter()
                        .find(|r| r["id"] == key);
                    let name = station
                        .and_then(|r| field(&r["title"]))
                        .unwrap_or_else(|| number.clone());
                    let grid = epg.clone().zip(station.and_then(|r| field(&r["gridKey"])));
                    result.push(Channel {
                        name,
                        number,
                        scope: scope.clone(),
                        key,
                        dvr: Some(dvr),
                        devices: vec![device_id.clone()],
                        grid,
                    });
                }
            }
        }
        Ok(result)
    }

    fn station(&self, wanted: &Channel) -> Result<Channel> {
        ensure!(
            wanted.scope == self.scope(),
            "Channel belongs to another viewer"
        );
        self.channels()?
            .into_iter()
            .find(|c| c.key == wanted.key && c.dvr == wanted.dvr)
            .context("Channel is no longer available")
    }

    fn show(&self, channel: &Channel, row: &Value, field_id: &str) -> Option<Programme> {
        if row["ServerId"] != self.auth.machine || row["ChannelId"] != channel.key {
            return None;
        }
        let start = timestamp(&row["StartDate"])?;
        let end = timestamp(&row["EndDate"])?;
        if end <= start {
            return None;
        }
        Some(Programme {
            title: field(&row["Name"])?,
            channel: channel.clone(),
            id: hex(&row[field_id])?,
            start,
            end,
        })
    }

    pub fn programmes(&self, c: &Channel, from: i64, until: i64) -> Result<Vec<Programme>> {
        ensure!(
            c.scope == self.scope() && until > from && until.saturating_sub(from) <= 7 * 86400,
            "Invalid guide interval"
        );
        let a = DateTime::<Utc>::from_timestamp(from, 0).context("Invalid start")?;
        let b = DateTime::<Utc>::from_timestamp(until, 0).context("Invalid end")?;
        let mut result = vec![];
        if c.dvr.is_none() {
            self.tv_policy()?;
            let guide = json(self.request(Method::GET, "LiveTv/Programs")?.query(&[
                ("channelIds", c.key.clone()),
                ("minEndDate", a.to_rfc3339()),
                ("maxStartDate", b.to_rfc3339()),
            ]))?;
            result.extend(
                rows(&guide, "Items")
                    .iter()
                    .filter(|r| r["Type"] == "Program")
                    .filter_map(|r| self.show(c, r, "Id")),
            );
        } else if let Some((epg, grid)) = &c.grid {
            let mut date = a.date_naive();
            while date <= b.date_naive() {
                let guide = json(
                    self.request(Method::GET, &format!("./{epg}/grid"))?
                        .query(&[("channelGridKey", grid.clone()), ("date", date.to_string())]),
                )?;
                for row in rows(&guide["MediaContainer"], "Metadata") {
                    let Some(title) = field(&row["title"]) else {
                        continue;
                    };
                    for m in rows(row, "Media") {
                        if m["protocol"] != "livetv" || m["channelIdentifier"] != c.key {
                            continue;
                        }
                        let (Some(id), Some(start), Some(end)) = (
                            field(&m["id"]),
                            number(&m["beginsAt"]),
                            number(&m["endsAt"]),
                        ) else {
                            continue;
                        };
                        if start < end && end <= i64::MAX as u64 {
                            result.push(Programme {
                                channel: c.clone(),
                                title: title.clone(),
                                id,
                                start: start as i64,
                                end: end as i64,
                            })
                        }
                    }
                }
                date = date.succ_opt().context("Invalid date")?;
            }
        }
        result.retain(|p| p.start < until && p.end > from);
        result.sort_by_key(|p| p.start);
        result.dedup_by(|a, b| a.id == b.id);
        Ok(result)
    }

    pub fn bookings(&self) -> Result<Vec<Booking>> {
        ensure!(
            self.tv_policy()?["EnableLiveTvManagement"] == true,
            "Recording is disabled for this viewer"
        );
        let channels = self.channels()?;
        let timers = self.get("LiveTv/Timers")?;
        Ok(rows(&timers, "Items")
            .iter()
            .filter_map(|r| {
                if !matches!(
                    r["Status"].as_str()?,
                    "New" | "InProgress" | "ConflictedOk" | "ConflictedNotOk"
                ) {
                    return None;
                }
                let channel = channels.iter().find(|c| r["ChannelId"] == c.key)?;
                Some(Booking {
                    id: hex(&r["Id"])?,
                    programme: self.show(channel, r, "ProgramId")?,
                    before: r["PrePaddingSeconds"].as_i64().unwrap_or(0),
                    after: r["PostPaddingSeconds"].as_i64().unwrap_or(0),
                })
            })
            .collect())
    }

    pub fn record(&self, p: &Programme) -> Result<Booking> {
        self.station(&p.channel)?;
        let timers = self.bookings()?;
        ensure!(
            !timers
                .iter()
                .any(|t| t.programme.start.saturating_sub(t.before) < p.end
                    && t.programme.end.saturating_add(t.after) > p.start),
            "An existing recording overlaps this programme"
        );
        let defaults = self.get(&format!("LiveTv/Timers/Defaults?programId={}", id(&p.id)?))?;
        ensure!(
            self.show(&p.channel, &defaults, "ProgramId").as_ref() == Some(p),
            "Programme changed. Refresh the guide."
        );
        send(self.request(Method::POST, "LiveTv/Timers")?.json(&defaults))?;
        self.bookings()?
            .into_iter()
            .find(|t| &t.programme == p)
            .context("Recording not confirmed")
    }

    pub fn cancel_booking(&self, booking: &Booking) -> Result<()> {
        ensure!(
            self.bookings()?.contains(booking),
            "Booking changed. Refresh the guide."
        );
        send(self.request(
            Method::DELETE,
            &format!("LiveTv/Timers/{}", id(&booking.id)?),
        )?)?;
        ensure!(
            !self.bookings()?.iter().any(|b| b.id == booking.id),
            "Cancellation not confirmed"
        );
        Ok(())
    }

    pub fn tune(&self, wanted: &Channel) -> Result<Playback> {
        let c = self.station(wanted)?;
        let tuner = if let Some(dvr) = c.dvr {
            self.plex_tune(&c, dvr)?
        } else {
            self.jellyfin_tune(&c)?
        };
        let item = Item {
            id: c.key,
            work_ids: Vec::new(),
            edition: None,
            title: c.name,
            kind: Kind::Channel,
            library: None,
            series: None,
            series_title: None,
            season: None,
            number: None,
            episode_end: None,
            last_played: None,
            year: None,
            release_date: None,
            unwatched_episodes: None,
            total_episodes: None,
            duration: 0,
            resume: 0,
            watched: false,
            favorite: false,
            poster: None,
            poster_revision: None,
            backdrop_revision: None,
            logo: None,
        };
        Ok(Playback {
            item,
            duration: 0,
            start: 0,
            media: Media {
                server: self.clone(),
                origin: Origin::Live(Arc::new(tuner)),
            },
            subtitles: vec![],
            intro: None,
            credits: None,
            embedded_audio: vec![],
            embedded_subs: vec![],
            audio_index: None,
            subtitle_index: None,
            guid: String::new(),
            edition: None,
            count: 0,
            completion: None,
            session: String::new(),
            source: String::new(),
            source_dimensions: None,
            container: "ts".into(),
        })
    }

    fn jellyfin_tune(&self, c: &Channel) -> Result<Tuner> {
        let info=json(self.request(Method::POST,&format!("Items/{}/PlaybackInfo",c.key))?.json(&json!({"AutoOpenLiveStream":false,"EnableDirectPlay":false,"EnableDirectStream":true,"EnableTranscoding":false})))?;
        let source = rows(&info, "MediaSources")
            .iter()
            .find(|s| {
                s["IsInfiniteStream"] == true
                    && s["RequiresOpening"] == true
                    && s["SupportsDirectStream"] == true
            })
            .context("No direct live stream")?;
        let session = id(text(&info, "PlaySessionId")?)?;
        let source_id = id(text(source, "Id")?)?;
        // A socket tied to its own device gives Jellyfin exactly one place to
        // release on disconnect. Never close a shared LiveStreamId by itself.
        let mut device = self.device.clone();
        device.id = format!("{}-{session}", device.id);
        let mut auth = self.auth.clone();
        auth.device = device.id.clone();
        let viewer = Server::connect(device, auth)?;
        let mut socket = viewer
            .syncplay()?
            .session_socket()
            .map_err(anyhow::Error::from_boxed)?;
        let opened=json(self.request(Method::POST,"LiveStreams/Open")?.timeout(Duration::from_secs(60)).json(&json!({"ItemId":c.key,"PlaySessionId":session,"OpenToken":text(source,"OpenToken")?,"EnableDirectPlay":false,"EnableDirectStream":true})))?;
        let m = &opened["MediaSource"];
        let live = text(m, "LiveStreamId")?;
        let body = json!({"ItemId":c.key,"MediaSourceId":source_id,"PlaySessionId":session,"LiveStreamId":live,"PlayMethod":"DirectStream","CanSeek":false});
        send(
            viewer
                .request(Method::POST, "Sessions/Playing")?
                .json(&body),
        )?;
        ensure!(
            m["Id"] == source_id
                && m["IsInfiniteStream"] == true
                && m["SupportsDirectStream"] == true
                && m["Container"] == "ts",
            "Unexpected tuner stream"
        );
        let mut url = self.base.join(&format!("Videos/{}/stream", c.key))?;
        url.query_pairs_mut().extend_pairs([
            ("static", "true"),
            ("mediaSourceId", source_id),
            ("playSessionId", session),
            ("liveStreamId", live),
        ]);
        let path = self
            .base
            .make_relative(&url)
            .context("Invalid channel URL")?;
        Tuner::start(path, move |events| {
            let mut last = Instant::now();
            loop {
                if socket.read().is_err() {
                    break;
                }
                let state = match events.recv_timeout(Duration::from_millis(100)) {
                    Ok((s, _)) if s.terminal() => break,
                    Ok((s, _)) => s,
                    Err(mpsc::RecvTimeoutError::Disconnected) => break,
                    Err(_) if last.elapsed() < Duration::from_secs(30) => continue,
                    Err(_) => State::Playing,
                };
                let mut progress = body.clone();
                progress["IsPaused"] = json!(state == State::Paused);
                if viewer
                    .request(Method::POST, "Sessions/Playing/Progress")
                    .and_then(|r| send(r.json(&progress)))
                    .is_err()
                {
                    break;
                }
                last = Instant::now();
            }
        })
    }

    fn plex_tune(&self, c: &Channel, dvr: u64) -> Result<Tuner> {
        let consumer = Uuid::new_v4().to_string();
        let response = json(
            self.request(
                Method::POST,
                &format!("livetv/dvrs/{dvr}/channels/{}/tune", c.key),
            )?
            .header("X-Plex-Session-Identifier", &consumer)
            .body(vec![]),
        )?;
        let [subscription] = rows(&response["MediaContainer"], "MediaSubscription") else {
            anyhow::bail!("Missing tuner subscription")
        };
        let [op] = rows(subscription, "MediaGrabOperation") else {
            anyhow::bail!("No live operation")
        };
        let operation = format!("{}-{consumer}", c.key);
        ensure!(
            op["id"] == operation && (op["rolling"] == true || op["rolling"] == "true"),
            "Plex did not start our rolling session"
        );
        let stop = Rolling {
            server: self.clone(),
            path: format!("media/grabbers/operations/{operation}"),
        };
        let item = &op["Metadata"];
        let [m] = rows(item, "Media") else {
            anyhow::bail!("Missing tuner stream")
        };
        let session = Uuid::parse_str(text(m, "uuid")?)?.to_string();
        ensure!(
            m["origin"] == "livetv"
                && m["protocol"] == "hls"
                && m["channelIdentifier"] == c.key
                && field(&op["deviceID"]).is_some_and(|d| c.devices.contains(&d)),
            "Tuner selection changed"
        );
        let key = format!("/livetv/sessions/{session}");
        let rating = field(&item["ratingKey"]).unwrap_or_default();
        let duration = number(&item["duration"]).unwrap_or(0).to_string();
        Tuner::start(
            format!("livetv/sessions/{session}/{consumer}/"),
            move |events| {
                let mut last = (State::Playing, 0);
                loop {
                    match events.recv_timeout(Duration::from_secs(10)) {
                        Ok(next) => last = next,
                        Err(mpsc::RecvTimeoutError::Disconnected) => break,
                        Err(_) => (),
                    }
                    let state = if last.0.terminal() {
                        "stopped"
                    } else if last.0 == State::Paused {
                        "paused"
                    } else {
                        "playing"
                    };
                    let Ok(request) = stop.server.request(Method::POST, ":/timeline") else {
                        break;
                    };
                    let _ = send(
                        request
                            .header("X-Plex-Session-Identifier", &consumer)
                            .query(&[
                                ("key", key.as_str()),
                                ("ratingKey", &rating),
                                ("duration", &duration),
                                ("state", state),
                                ("time", &last.1.to_string()),
                            ])
                            .body(vec![]),
                    );
                    if last.0.terminal() {
                        break;
                    }
                }
                drop(stop);
            },
        )
    }
}

struct Rolling {
    server: Server,
    path: String,
}
impl Drop for Rolling {
    fn drop(&mut self) {
        let _ = self
            .server
            .request(Method::DELETE, &self.path)
            .and_then(send);
    }
}

pub(crate) struct Tuner {
    path: String,
    events: mpsc::Sender<(State, u64)>,
    alive: Arc<AtomicBool>,
}
impl Tuner {
    fn start(
        path: String,
        work: impl FnOnce(mpsc::Receiver<(State, u64)>) + Send + 'static,
    ) -> Result<Self> {
        let (events, rx) = mpsc::channel();
        let alive = Arc::new(AtomicBool::new(true));
        let worker = alive.clone();
        thread::Builder::new().name("tuner".into()).spawn(move || {
            work(rx);
            worker.store(false, Ordering::Release)
        })?;
        Ok(Self {
            path,
            events,
            alive,
        })
    }
    pub(crate) fn report(&self, state: State, position: u64) {
        let _ = self.events.send((state, position));
    }
    pub(crate) fn reader(&self, server: &Server) -> Result<Box<dyn Read + Send>> {
        let body: Box<dyn Read + Send> = match server.provider() {
            Provider::Jellyfin => Box::new(send(
                server
                    .request(Method::GET, &self.path)?
                    .header("Accept", "video/mp2t"),
            )?),
            Provider::Plex => Box::new(Segments {
                server: server.clone(),
                dir: self.path.clone(),
                last: None,
                current: None,
                alive: self.alive.clone(),
            }),
        };
        Ok(Box::new(LiveReader {
            body,
            alive: self.alive.clone(),
        }))
    }
}

struct LiveReader {
    body: Box<dyn Read + Send>,
    alive: Arc<AtomicBool>,
}
impl Read for LiveReader {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if !self.alive.load(Ordering::Acquire) {
            return Err(io::Error::other("Tuner released"));
        }
        self.body.read(buf)
    }
}

struct Segments {
    server: Server,
    dir: String,
    last: Option<u64>,
    current: Option<reqwest::blocking::Response>,
    alive: Arc<AtomicBool>,
}
impl Segments {
    fn next(&mut self) -> Result<()> {
        let start = Instant::now();
        while self.alive.load(Ordering::Acquire) && start.elapsed() < Duration::from_secs(30) {
            let mut playlist = String::new();
            send(
                self.server
                    .request(Method::GET, &format!("{}index.m3u8", self.dir))?
                    .header("Accept", "*/*"),
            )?
            .take(262145)
            .read_to_string(&mut playlist)?;
            ensure!(
                playlist.len() <= 262144 && playlist.starts_with("#EXTM3U"),
                "Invalid live playlist"
            );
            let mut ids = vec![];
            for line in playlist
                .lines()
                .map(str::trim)
                .filter(|s| !s.is_empty() && !s.starts_with('#'))
            {
                let n = line
                    .strip_suffix(".ts")
                    .filter(|n| n.bytes().all(|b| b.is_ascii_digit()))
                    .context("Unexpected live segment")?
                    .parse::<u64>()?;
                if self.last.is_none_or(|last| n > last) {
                    ids.push((n, line))
                }
            }
            if let Some(&(n, file)) = ids.get(if self.last.is_none() {
                ids.len().saturating_sub(2)
            } else {
                0
            }) {
                self.current = Some(send(
                    self.server
                        .request(Method::GET, &format!("{}{file}", self.dir))?
                        .header("Accept", "video/mp2t"),
                )?);
                self.last = Some(n);
                return Ok(());
            }
            thread::sleep(Duration::from_millis(350));
        }
        anyhow::bail!("Live signal lost")
    }
}
impl Read for Segments {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        loop {
            if let Some(r) = &mut self.current {
                let n = r.read(buf)?;
                if n > 0 {
                    return Ok(n);
                }
            }
            self.next().map_err(io::Error::other)?;
        }
    }
}
