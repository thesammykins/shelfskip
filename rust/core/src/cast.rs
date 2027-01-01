//! A confirmed handoff only exposes the chosen copy to one LAN receiver.
//! The receiver never receives a Plex/Jellyfin location, token or file name.
use crate::{
    Media, Playback, Version,
    conversion::{ConversionOptions, ConversionProfile, Encoding, StreamQuality, encode},
};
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

pub(crate) mod tracks;

#[derive(Clone)]
pub struct Receiver {
    pub name: String,
    pub id: String,
    address: SocketAddrV4,
    pub capabilities: Capabilities,
}

/// Unknown receivers get a conservative H.264 delivery profile. The mDNS
/// video-out bit alone says nothing about UHD, HEVC, HDR or multichannel audio.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Capabilities {
    pub max_dimensions: [u64; 2],
    pub hevc: bool,
}

impl Capabilities {
    fn for_model(model: &str) -> Self {
        let hevc = matches!(
            model,
            "Chromecast Ultra" | "Chromecast with Google TV" | "Google TV Streamer"
        );
        Self {
            max_dimensions: if hevc { [3840, 2160] } else { [1920, 1080] },
            hevc,
        }
    }

    fn video(self, source: &Version, codec: &str) -> bool {
        source.dimensions().is_some_and(|[w, h]| {
            (1..=self.max_dimensions[0]).contains(&w) && (1..=self.max_dimensions[1]).contains(&h)
        }) && source.hdr != Some(true)
            && match codec {
                "h264" => {
                    source.width.is_some_and(|w| w <= 1920)
                        && source.height.is_some_and(|h| h <= 1080)
                }
                "vp8" => true,
                "hevc" => self.hevc,
                _ => false,
            }
    }
}

/// Listens for three seconds. Audio-only devices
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
                            capabilities: Capabilities::for_model(field("md")),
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

/// Whether the system stops this app from reaching the local network. The search
/// itself hides that, so it looks like an empty network. A firewall that drops
/// replies in silence still does.
pub fn refused() -> bool {
    let send = |to: &str, packet: &[u8]| -> std::io::Result<()> {
        let socket = std::net::UdpSocket::bind("0.0.0.0:0")?;
        socket.connect(to)?;
        socket.send(packet).map(drop)
    };
    // Choosing a route sends nothing, and fails without a network.
    let online = std::net::UdpSocket::bind("0.0.0.0:0")
        .and_then(|s| s.connect("192.0.2.1:9"))
        .is_ok();
    // One question: which devices offer _googlecast._tcp.local?
    let mut question = vec![0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0];
    for label in ["_googlecast", "_tcp", "local"] {
        question.push(label.len() as u8);
        question.extend(label.as_bytes());
    }
    question.extend([0, 0, 12, 0, 1]);
    online
        && send("224.0.0.251:5353", &question).is_err_and(|e| {
            use std::io::ErrorKind::{HostUnreachable, PermissionDenied};
            matches!(e.kind(), HostUnreachable | PermissionDenied)
        })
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
        Self::start_route(receiver, play, position, paused, None, false)
    }

    /// Explicitly confirmed Cast; keep the local playback until a Remote update.
    pub fn start_auto(
        receiver: Receiver,
        play: &Playback,
        position: u64,
        paused: bool,
    ) -> Result<Self> {
        Self::start_route(receiver, play, position, paused, None, true)
    }

    pub fn start_with_options(
        receiver: Receiver,
        play: &Playback,
        position: u64,
        paused: bool,
        options: &ConversionOptions,
    ) -> Result<Self> {
        Self::start_route(receiver, play, position, paused, Some(*options), true)
    }

    fn start_route(
        receiver: Receiver,
        play: &Playback,
        position: u64,
        paused: bool,
        options: Option<ConversionOptions>,
        allow_conversion: bool,
    ) -> Result<Self> {
        ensure!(!play.split_film(), "Split films cannot be cast");
        ensure!(
            !play.media.live() && !play.offline() && position < play.duration,
            "Choose an online copy"
        );
        let (commands, rx) = channel::channel(16);
        let (out, events) = mpsc::channel();
        let play = play.clone();
        let duration = play.duration;
        std::thread::Builder::new()
            .name("Cast".into())
            .spawn(move || {
                let run = || -> Result<Update> {
                    let runtime = tokio::runtime::Builder::new_current_thread()
                        .enable_all()
                        .build()?;
                    let events = &out;
                    let result = runtime.block_on(async move {
                        let mut rx = rx;
                        let capability = receiver.capabilities;
                        let prepare = tokio::task::spawn_blocking(move || {
                            prepare_delivery(&play, capability, options, allow_conversion)
                        });
                        let delivery = tokio::select! {
                            prepared = prepare => prepared??,
                            _ = rx.recv() => return Ok(Update::Returned),
                        };
                        Relay { receiver, delivery }
                            .run(position, paused, duration, rx, events)
                            .await
                    });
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
struct Original {
    peer: Ipv4Addr,
    media: Media,
    size: u64,
    mime: &'static str,
    readers: Arc<Semaphore>,
}

enum Delivery {
    Original {
        media: Media,
        size: u64,
        mime: &'static str,
    },
    Converted(Arc<Encoding>),
}

fn prepare_delivery(
    play: &Playback,
    caps: Capabilities,
    options: Option<ConversionOptions>,
    allow_conversion: bool,
) -> Result<Delivery> {
    let server = play.server();
    let details = server.details(&play.item.id, play.item.library.as_deref())?;
    ensure!(details.guid == play.guid, "The title changed");
    let source = details
        .versions
        .iter()
        .find(|s| s.id == play.source && s.duration == play.duration)
        .ok_or_else(|| anyhow::anyhow!("The copy changed"))?;
    let codec = source.codec.as_deref().unwrap_or("");
    let container = source.container.as_deref().unwrap_or("");
    let sound = source.audio.first();
    let first_supported = match container {
        "mp4" | "m4v" => sound.is_some_and(|a| {
            a.codec.as_deref() == Some("aac") && a.channels.is_some_and(|n| n <= 2)
        }),
        "webm" => sound.is_some_and(|a| {
            matches!(a.codec.as_deref(), Some("vorbis" | "opus"))
                && a.channels.is_some_and(|n| n <= 2)
        }),
        _ => false,
    };
    let first_selected =
        play.audio_index.is_some() && play.audio_index == play.embedded_audio.first().copied();
    if options.is_none()
        && play.media.network_original()
        && play.subtitle_index == Some(-1)
        && first_selected
        && first_supported
        && caps.video(source, codec)
    {
        let mime = match (container, codec) {
            ("mp4" | "m4v", "h264" | "hevc") => Some("video/mp4"),
            ("webm", "vp8") => Some("video/webm"),
            _ => None,
        };
        if let Some(mime) = mime {
            let (size, _) = play.media.range(0)?;
            return Ok(Delivery::Original {
                media: play.media.clone(),
                size,
                mime,
            });
        }
    }
    ensure!(allow_conversion, "This copy needs server conversion");
    let options = match options {
        Some(options) => options,
        None => {
            let audio = play
                .audio_index
                .ok_or_else(|| anyhow::anyhow!("Select an audio track before casting"))?;
            let subtitle = match play.subtitle_index {
                Some(-1) => None,
                Some(n) => Some(n),
                None => bail!("The selected subtitle track could not be identified"),
            };
            let dimensions = source.dimensions().unwrap_or([1920, 1080]);
            let profile = if subtitle.is_none()
                && caps.video(source, codec)
                && matches!(codec, "h264" | "hevc")
            {
                ConversionProfile::DirectStream { stereo: true }
            } else {
                ConversionProfile::Limit(StreamQuality::compatibility(dimensions[0], dimensions[1]))
            };
            ConversionOptions {
                profile,
                audio: Some(audio),
                subtitle,
            }
        }
    };
    ensure!(
        !matches!(options.profile, ConversionProfile::DirectStream { .. })
            || caps.video(source, codec),
        "Receiver cannot play this video codec or size"
    );
    Ok(Delivery::Converted(encode(
        server,
        &play.item.id,
        &play.source,
        &options,
        true,
    )?))
}

struct Relay {
    receiver: Receiver,
    delivery: Delivery,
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
        let host = listener.local_addr()?;
        let (app, url, mime, fmp4) = match self.delivery {
            Delivery::Original { media, size, mime } => (
                Router::new()
                    .route(&path, get(serve).options(serve))
                    .with_state(Original {
                        peer: *addr.ip(),
                        media,
                        size,
                        mime,
                        readers: Arc::new(Semaphore::new(4)),
                    }),
                format!("http://{host}{path}"),
                mime,
                false,
            ),
            Delivery::Converted(encoding) => {
                let mime = encoding.mime();
                let fmp4 = encoding.fragmented_mp4();
                (
                    encoding.routes(&path, (*addr.ip()).into(), false),
                    format!("http://{host}{path}/index.m3u8"),
                    mime,
                    fmp4,
                )
            }
        };
        // One runtime per handoff: dropping it also cancels accepted sockets and
        // in-flight bodies, rather than just refusing new connections.
        tokio::spawn(async move {
            let _ = axum::serve(
                listener,
                app.into_make_service_with_connect_info::<SocketAddr>(),
            )
            .await;
        });
        const NS: &str = "urn:x-cast:com.google.cast.media";
        let start = async {
            let client = CastClient::builder(addr.ip().to_string(), addr.port())
                .auto_reconnect(false)
                .request_timeout(Duration::from_secs(5))
                .connect()
                .await?;
            let app = client.launch_app(&CastApp::DefaultMediaReceiver).await?;
            let seconds = duration as f64 / 1000.;
            let start = position as f64 / 1000.;
            if fmp4 {
                let reply = client.send_raw(NS,&app.transport_id,json!({"type":"LOAD","sessionId":app.session_id,"autoplay":!paused,"currentTime":start,
                    "media":{"contentId":url,"contentType":mime,"streamType":"BUFFERED","duration":seconds,"hlsSegmentFormat":"FMP4","hlsVideoSegmentFormat":"FMP4"}})).await?;
                let entry = &reply["status"][0];
                let id = entry["mediaSessionId"]
                    .as_i64()
                    .and_then(|n| i32::try_from(n).ok())
                    .filter(|n| *n > 0)
                    .ok_or_else(|| anyhow::anyhow!("Conversion rejected"))?;
                ensure!(
                    entry["playerState"] != "IDLE"
                        && (entry["media"].is_null() || entry["media"]["contentId"] == url),
                    "Conversion rejected"
                );
                return Ok::<_, anyhow::Error>((client, app.transport_id, id));
            }
            let media = MediaInfo::new(&url, mime).duration(seconds);
            let loaded = client.load_media(&media, !paused, start, None).await?;
            ensure!(
                loaded.player_state != PlayerState::Idle
                    && loaded.media_session_id > 0
                    && loaded.media.as_ref().is_none_or(|m| m.content_id == url),
                "Copy rejected"
            );
            Ok::<_, anyhow::Error>((client, app.transport_id, loaded.media_session_id))
        };
        let (client, transport, id) = tokio::select! {
            response = tokio::time::timeout(Duration::from_secs(15), start) => response??,
            _ = rx.recv() => return Ok(Update::Returned),
        };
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
    State(relay): State<Original>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    method: Method,
    headers: HeaderMap,
) -> Result<Response<Body>, StatusCode> {
    if peer.ip() != relay.peer {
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
