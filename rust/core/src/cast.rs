//! A confirmed handoff only exposes the chosen original to one LAN receiver.
//! The receiver never receives a Plex/Jellyfin location, token or file name.
use crate::{Media, Playback};
use anyhow::{Result, bail, ensure};
use axum::{
    Router,
    body::Body,
    extract::{ConnectInfo, State},
    http::{HeaderMap, Method, Response, StatusCode, header},
    routing::get,
};
use mdns_sd::{ServiceDaemon, ServiceEvent};
use serde_json::json;
use std::{
    collections::BTreeMap,
    io::{self, Read},
    net::{Ipv4Addr, SocketAddr, SocketAddrV4, UdpSocket},
    sync::{Arc, mpsc},
    time::{Duration, Instant},
};
use tokio::sync::{Semaphore, mpsc as channel};
use tokio_stream::wrappers::ReceiverStream;
use vuio_cast::{CastApp, CastClient, CastEvent, IdleReason, MediaInfo, PlayerState};

#[derive(Clone)]
pub struct Receiver {
    pub name: String,
    pub id: String,
    address: SocketAddrV4,
}

/// Only scan when the viewer opens the receiver picker. Audio-only devices
/// don't advertise the VideoOut bit. Keep equal names distinct by device ID.
pub fn discover() -> Result<Vec<Receiver>> {
    let daemon = ServiceDaemon::new()?;
    let events = daemon.browse("_googlecast._tcp.local.")?;
    let deadline = Instant::now() + Duration::from_secs(3);
    let mut found = BTreeMap::new();
    while let Some(left) = deadline.checked_duration_since(Instant::now()) {
        match events.recv_timeout(left) {
            Ok(ServiceEvent::ServiceResolved(info)) => {
                let field = |k| info.get_property_val_str(k).unwrap_or_default();
                let id = field("id");
                let name = field("fn").trim();
                let video = field("ca").parse::<u64>().is_ok_and(|flags| flags & 1 != 0);
                let addr = info
                    .get_addresses_v4()
                    .into_iter()
                    .find(Ipv4Addr::is_private);
                if let Some(ip) = addr
                    && video
                    && !id.is_empty()
                    && !name.is_empty()
                    && info.get_port() != 0
                {
                    found.insert(
                        info.get_fullname().to_owned(),
                        Receiver {
                            name: name.into(),
                            id: id.into(),
                            address: SocketAddrV4::new(ip, info.get_port()),
                        },
                    );
                }
            }
            Ok(ServiceEvent::ServiceRemoved(_, name)) => {
                found.remove(&name);
            }
            Ok(_) => {}
            Err(_) => break,
        }
    }
    let _ = daemon.shutdown();
    Ok(found.into_values().collect())
}

pub enum Control {
    Pause(bool),
    Seek(u64),
    Volume(u8),
    Mute(bool),
    Return,
}

pub enum Update {
    Remote {
        position: u64,
        paused: bool,
        buffering: bool,
        volume: f32,
        muted: bool,
    },
    Finished,
    Returned,
    Failed,
}

pub struct Cast {
    commands: channel::Sender<Control>,
    events: mpsc::Receiver<Update>,
}

impl Cast {
    pub fn start(receiver: Receiver, play: &Playback, position: u64, paused: bool) -> Result<Self> {
        ensure!(
            !play.media.live() && !play.offline() && position < play.duration,
            "Choose an online original"
        );
        let mime = match play.container.as_str() {
            "mp4" | "m4v" => "video/mp4",
            "webm" => "video/webm",
            _ => bail!("This copy needs server conversion"),
        };
        ensure!(
            play.subtitle_index == Some(-1)
                && play.audio_index == play.embedded_audio.first().copied(),
            "This track selection needs server conversion"
        );
        let (commands, rx) = channel::channel(16);
        let (out, events) = mpsc::channel();
        let media = play.media.clone();
        let duration = play.duration;
        std::thread::Builder::new()
            .name("Cast".into())
            .spawn(move || {
                let run = || -> Result<Update> {
                    let (size, _) = media.range(0)?;
                    let relay = Relay {
                        receiver,
                        media,
                        size,
                        mime,
                        readers: Arc::new(Semaphore::new(4)),
                    };
                    let runtime = tokio::runtime::Builder::new_current_thread()
                        .enable_all()
                        .build()?;
                    let result = runtime.block_on(relay.run(position, paused, duration, rx, &out));
                    runtime.shutdown_background();
                    result
                };
                // A receiver can echo the private capability URL in an error.
                let _ = out.send(run().unwrap_or(Update::Failed));
            })?;
        Ok(Self { commands, events })
    }

    pub fn send(&self, command: Control) -> Result<()> {
        self.commands
            .try_send(command)
            .map_err(|_| anyhow::anyhow!("Receiver busy or disconnected"))
    }

    pub fn next(&self) -> Option<Update> {
        self.events.try_recv().ok()
    }
}

#[derive(Clone)]
struct Relay {
    receiver: Receiver,
    media: Media,
    size: u64,
    mime: &'static str,
    readers: Arc<Semaphore>,
}

impl Relay {
    async fn run(
        self,
        position: u64,
        paused: bool,
        duration: u64,
        mut rx: channel::Receiver<Control>,
        out: &mpsc::Sender<Update>,
    ) -> Result<Update> {
        let addr = self.receiver.address;
        let route = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0))?;
        route.connect(addr)?;
        let listener = tokio::net::TcpListener::bind((route.local_addr()?.ip(), 0)).await?;
        let path = format!("/{}", uuid::Uuid::new_v4().simple());
        let url = format!("http://{}{path}", listener.local_addr()?);
        let mime = self.mime;
        let app = Router::new()
            .route(&path, get(serve).options(serve))
            .with_state(self);
        // One runtime per handoff: dropping it also cancels accepted sockets and
        // in-flight bodies, rather than just refusing new connections.
        tokio::spawn(async move {
            let _ = axum::serve(
                listener,
                app.into_make_service_with_connect_info::<SocketAddr>(),
            )
            .await;
        });
        let start = async {
            let client = CastClient::builder(addr.ip().to_string(), addr.port())
                .auto_reconnect(false)
                .request_timeout(Duration::from_secs(5))
                .connect()
                .await?;
            let app = client.launch_app(&CastApp::DefaultMediaReceiver).await?;
            let media = MediaInfo::new(&url, mime).duration(duration as f64 / 1000.);
            let loaded = client
                .load_media(&media, !paused, position as f64 / 1000., None)
                .await?;
            ensure!(
                loaded.player_state != PlayerState::Idle
                    && loaded.media_session_id > 0
                    && loaded.media.as_ref().is_none_or(|m| m.content_id == url),
                "Original rejected"
            );
            Ok::<_, anyhow::Error>((client, app.transport_id, loaded.media_session_id))
        };
        let (client, transport, id) = tokio::select! {
            response = tokio::time::timeout(Duration::from_secs(15), start) => response??,
            _ = rx.recv() => return Ok(Update::Returned),
        };
        const NS: &str = "urn:x-cast:com.google.cast.media";
        let mut poll = tokio::time::interval(Duration::from_millis(750));
        poll.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
        let mut last = Instant::now();
        let mut request = 100;
        loop {
            request += 1;
            tokio::select! {
                cmd = rx.recv() => {
                    let mut body = match cmd {
                        Some(Control::Pause(pause)) => json!({"type":if pause { "PAUSE" } else { "PLAY" }}),
                        Some(Control::Seek(ms)) => json!({"type":"SEEK","currentTime":ms.min(duration-1) as f64/1000.}),
                        Some(Control::Volume(n)) => json!({"type":"SET_VOLUME","volume":{"level":n.min(100) as f32/100.}}),
                        Some(Control::Mute(m)) => json!({"type":"SET_VOLUME","volume":{"muted":m}}),
                        Some(Control::Return) | None => {
                            let _ = tokio::time::timeout(Duration::from_millis(600), client.send_raw(NS, &transport, json!({"type":"STOP","mediaSessionId":id}))).await;
                            return Ok(Update::Returned);
                        }
                    };
                    // A second sender can take over at any time. Never control its session.
                    body["mediaSessionId"] = json!(id);
                    body["requestId"] = json!(request);
                    client.send_raw_no_reply(NS, &transport, body).await?;
                }
                _ = poll.tick() => {
                    ensure!(last.elapsed() < Duration::from_secs(5), "Receiver not responding");
                    client.send_raw_no_reply(NS, &transport, json!({"type":"GET_STATUS","mediaSessionId":id,"requestId":request})).await?;
                }
                event = client.next_event() => match event {
                    Some(CastEvent::MediaStatusChanged(s)) if s.media_session_id == id => {
                        if s.player_state == PlayerState::Idle {
                            return match s.idle_reason {
                                Some(IdleReason::Finished) => Ok(Update::Finished),
                                Some(IdleReason::Cancelled | IdleReason::Interrupted) => Ok(Update::Returned),
                                _ => Ok(Update::Failed),
                            }
                        }
                        last = Instant::now();
                        let ms = s.current_time * 1000.;
                        ensure!((0.0..=duration as f64 + 1000.).contains(&ms), "Invalid cast position");
                        if out.send(Update::Remote { position:(ms as u64).min(duration), paused:s.player_state==PlayerState::Paused, buffering:s.player_state==PlayerState::Buffering, volume:s.volume.level, muted:s.volume.muted }).is_err() {
                            rx.close();
                        }
                    }
                    Some(CastEvent::Disconnected(_) | CastEvent::HeartbeatTimeout) | None => return Ok(Update::Failed),
                    _ => {}
                }
            }
        }
    }
}

async fn serve(
    State(relay): State<Relay>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    method: Method,
    headers: HeaderMap,
) -> Result<Response<Body>, StatusCode> {
    if peer.ip() != *relay.receiver.address.ip() {
        return Err(StatusCode::NOT_FOUND);
    }
    let mut response = Response::builder()
        .header("Access-Control-Allow-Origin", "*")
        .header("Access-Control-Allow-Headers", "Range, Content-Type")
        .header(
            "Access-Control-Expose-Headers",
            "Content-Range, Accept-Ranges",
        )
        .header("Access-Control-Allow-Methods", "HEAD, GET, OPTIONS")
        .header("Cache-Control", "no-store");
    if method == Method::OPTIONS {
        return Ok(response.status(204).body(Body::empty()).unwrap());
    }
    let size = relay.size;
    let (offset, count) = if let Some(range) = headers.get(header::RANGE) {
        let parsed = range
            .to_str()
            .ok()
            .and_then(|s| http_range_header::parse_range_header(s).ok())
            .and_then(|r| r.validate(size).ok());
        let Some([range]) = parsed.as_deref() else {
            return Ok(response
                .status(416)
                .header(header::CONTENT_RANGE, format!("bytes */{size}"))
                .body(Body::empty())
                .unwrap());
        };
        let (from, to) = (*range.start(), *range.end());
        response = response
            .status(206)
            .header(header::CONTENT_RANGE, format!("bytes {from}-{to}/{size}"));
        (from, to - from + 1)
    } else {
        (0, size)
    };
    response = response
        .header(header::CONTENT_TYPE, relay.mime)
        .header(header::ACCEPT_RANGES, "bytes")
        .header(header::CONTENT_LENGTH, count);
    if method == Method::HEAD {
        return Ok(response.body(Body::empty()).unwrap());
    }
    let permit = relay
        .readers
        .try_acquire_owned()
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
    let (tx, rx) = channel::channel(4);
    let (ready, verified) = tokio::sync::oneshot::channel();
    tokio::task::spawn_blocking(move || {
        let _permit = permit;
        let Ok((total, reader)) = relay.media.range(offset) else {
            return;
        };
        if total != size || ready.send(()).is_err() {
            return;
        }
        let mut reader = reader.take(count);
        while reader.limit() > 0 && !tx.is_closed() {
            let mut chunk = vec![0; 65536];
            let Ok(n @ 1..) = reader.read(&mut chunk) else {
                let _ = tx.blocking_send(Err(io::Error::from(io::ErrorKind::UnexpectedEof)));
                break;
            };
            chunk.truncate(n);
            if tx.blocking_send(Ok(chunk)).is_err() {
                break;
            }
        }
    });
    verified.await.map_err(|_| StatusCode::BAD_GATEWAY)?;
    Ok(response
        .body(Body::from_stream(ReceiverStream::new(rx)))
        .unwrap())
}
