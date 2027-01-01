use super::*;
use axum::{
    Router,
    body::Body,
    extract::{ConnectInfo, Path, State},
    http::{Method as HttpMethod, Response, StatusCode, header},
    routing::get,
};
use reqwest::Url;
use serde_json::json;
use std::{
    collections::BTreeMap,
    io::{self, Read},
    net::{Ipv4Addr, SocketAddr},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
};
use tokio::sync::{Semaphore, mpsc as channel, oneshot};
use tokio_stream::wrappers::ReceiverStream;
use uuid::Uuid;

const PLEX: &str = "video/:/transcode/universal/";
const MIME: &str = "application/vnd.apple.mpegurl";

#[derive(Clone, Copy)]
struct Profile<'a> {
    dimensions: (u64, u64),
    kbps: Option<u64>,
    video: &'a str,
    video_id: Option<i64>,
    audio: i64,
    audio_codec: &'a str,
    channels: u64,
    copy_audio: bool,
    subtitle: Option<i64>,
}

impl Profile<'_> {
    fn fragmented(&self) -> bool {
        self.video == "hevc"
    }
    fn accepts(&self, w: u64, h: u64) -> bool {
        if self.kbps.is_some() {
            (1..=self.dimensions.0).contains(&w) && (1..=self.dimensions.1).contains(&h)
        } else {
            (w, h) == self.dimensions
        }
    }
}

fn profile<'a>(
    options: &ConversionOptions,
    streams: &'a [Value],
    plex: bool,
    default_audio: Option<i64>,
) -> Result<Profile<'a>> {
    let matches = |s: &Value, kind: i64| {
        if plex {
            number(&s["streamType"]) == Some(kind)
        } else {
            s["Type"] == ["", "Video", "Audio", "Subtitle"][kind as usize]
        }
    };
    let track_id = |s: &Value| number(&s[if plex { "id" } else { "Index" }]);
    let audio = options
        .audio
        .or(default_audio)
        .or_else(|| {
            let mut choices = streams.iter().filter(|s| matches(s, 2));
            let first = choices.next()?;
            choices.next().is_none().then(|| track_id(first)).flatten()
        })
        .context("Select an unambiguous audio track")?;
    let mut choices = streams
        .iter()
        .filter(|s| matches(s, 2) && track_id(s) == Some(audio));
    let sound = choices
        .next()
        .context("Selected audio track is unavailable")?;
    ensure!(
        choices.next().is_none() && audio >= 0,
        "Invalid audio track"
    );
    if let Some(subtitle) = options.subtitle {
        ensure!(
            subtitle >= 0
                && streams
                    .iter()
                    .filter(|s| matches(s, 3) && track_id(s) == Some(subtitle))
                    .count()
                    == 1,
            "Selected subtitle track is unavailable"
        );
    }
    let mut video = streams.iter().filter(|s| matches(s, 1));
    let picture = video.next().context("No video to convert")?;
    ensure!(video.next().is_none(), "Ambiguous video stream");
    ensure!(
        !flag(&picture["is3D"]) && picture["Video3DFormat"].is_null(),
        "3D conversion is unsupported"
    );
    let mut p = Profile {
        dimensions: (0, 0),
        kbps: None,
        video: "h264",
        video_id: track_id(picture),
        audio,
        audio_codec: "aac",
        channels: 2,
        copy_audio: false,
        subtitle: options.subtitle,
    };
    match options.profile {
        ConversionProfile::Limit(q) => {
            let (w, h, k) = q.limits();
            p.dimensions = (w, h);
            p.kbps = Some(k);
        }
        ConversionProfile::DirectStream { stereo } => {
            ensure!(p.subtitle.is_none(), "Video copy can't burn subtitles");
            let codec = if plex { "codec" } else { "Codec" };
            p.video = picture[codec]
                .as_str()
                .filter(|c| matches!(*c, "h264" | "hevc"))
                .context("Video codec is not supported for remux")?;
            let dimension = |name| u64::try_from(number(&picture[name]).unwrap_or(0)).unwrap_or(0);
            p.dimensions = if plex {
                (dimension("width"), dimension("height"))
            } else {
                (dimension("Width"), dimension("Height"))
            };
            ensure!(
                p.dimensions.0 > 0 && p.dimensions.1 > 0,
                "Unknown video dimensions"
            );
            if !stereo
                && let Some(codec) = sound[codec]
                    .as_str()
                    .filter(|c| matches!(*c, "aac" | "ac3" | "eac3"))
            {
                p.audio_codec = codec;
                p.channels = u64::try_from(
                    number(&sound[if plex { "channels" } else { "Channels" }]).unwrap_or(0),
                )
                .unwrap_or(0);
                ensure!((1..=32).contains(&p.channels), "Unknown audio channels");
                p.copy_audio = true;
            }
        }
    }
    Ok(p)
}

pub(crate) struct Encoding {
    server: Server,
    playlist: String,
    segments: BTreeMap<String, String>,
    readers: Arc<Semaphore>,
    _cleanup: Cleanup,
    lost: Arc<AtomicBool>,
    pub session: String,
    pub audio: i64,
    pub subtitle: Option<i64>,
    pub direct_stream: bool,
    fragmented: bool,
}

pub(crate) fn encode(
    server: &Server,
    item: &str,
    source: &str,
    options: &ConversionOptions,
    cast: bool,
) -> Result<Arc<Encoding>> {
    id(item)?;
    id(source)?;
    match server.provider() {
        crate::profiles::Provider::Plex => plex(server, item, source, options, cast),
        crate::profiles::Provider::Jellyfin => jellyfin(server, item, source, options),
    }
    .map(Arc::new)
}

fn plex(
    server: &Server,
    item: &str,
    source: &str,
    options: &ConversionOptions,
    cast: bool,
) -> Result<Encoding> {
    // PMS may use the viewer's selected part tracks and ignore query IDs. Only
    // confirmed Cast may change that selection, and it restores each field independently.
    static TRACKS: Mutex<()> = Mutex::new(());
    let _lock = TRACKS
        .lock()
        .map_err(|_| anyhow::anyhow!("Plex track selection unavailable"))?;
    let (index, media, part) = plex_part(server, item, source)?;
    ensure!(
        !flag(&media["is3D"]) && !flag(&part["is3D"]),
        "3D conversion is unsupported"
    );
    let streams = rows(&part, "Stream");
    let selected = |part: &Value, kind| {
        rows(part, "Stream")
            .iter()
            .find(|s| number(&s["streamType"]) == Some(kind) && flag(&s["selected"]))
            .and_then(|s| number(&s["id"]))
    };
    let before = (selected(&part, 2), selected(&part, 3));
    let p = profile(options, streams, true, before.0)?;
    let wanted = (Some(p.audio), p.subtitle);
    let choose = |part: &Value,
                  from: (Option<i64>, Option<i64>),
                  to: (Option<i64>, Option<i64>)|
     -> Result<()> {
        let part_id = number(&part["id"])
            .filter(|n| *n > 0)
            .context("Missing Plex part")?;
        let mut req = server
            .request(Method::PUT, &format!("library/parts/{part_id}"))?
            .query(&[("allParts", 0)]);
        if from.0 != to.0 {
            req = req.query(&[(
                "audioStreamID",
                to.0.context("Previous audio selection unknown")?,
            )]);
        }
        if from.1 != to.1 {
            req = req.query(&[("subtitleStreamID", to.1.unwrap_or(0))]);
        }
        send(req.body(Vec::new()))?;
        Ok(())
    };
    let changed = cast && before != wanted;
    ensure!(
        !changed || before.0.is_some(),
        "Previous audio selection unknown"
    );
    let open = || -> Result<Encoding> {
        if changed {
            choose(&part, before, wanted)?;
        }
        let session = Uuid::new_v4().to_string();
        let cleanup = Cleanup::new(
            server,
            Method::GET,
            format!("{PLEX}stop?session={session}"),
            Some(format!("{PLEX}ping?session={session}")),
        )?;
        let direct = p.kbps.is_none();
        let path = format!("/library/metadata/{item}");
        let mut params = vec![
            ("path", path),
            ("mediaIndex", index.to_string()),
            ("partIndex", "0".into()),
            ("session", session.clone()),
            ("transcodeSessionId", session.clone()),
            ("X-Plex-Session-Identifier", session.clone()),
            ("X-Plex-Client-Identifier", server.device.id.clone()),
            ("protocol", "hls".into()),
            ("location", "wan".into()),
            ("directPlay", "0".into()),
            ("directStream", u8::from(direct).to_string()),
            ("audioChannelCount", p.channels.to_string()),
            ("audioStreamID", p.audio.to_string()),
            ("subtitleStreamID", p.subtitle.unwrap_or(-1).to_string()),
            (
                "subtitles",
                if p.subtitle.is_some() { "burn" } else { "none" }.into(),
            ),
            ("videoQuality", "100".into()),
            ("hasMDE", "1".into()),
            ("offset", "0".into()),
            ("X-Plex-Platform", "Chrome".into()),
        ];
        if let Some(kbps) = p.kbps {
            params.extend([
                (
                    "videoResolution",
                    format!("{}x{}", p.dimensions.0, p.dimensions.1),
                ),
                ("maxVideoBitrate", kbps.to_string()),
                ("videoBitrate", kbps.to_string()),
                ("X-Plex-Client-Profile-Name", "Chrome".into()),
            ]);
        } else {
            let container = if p.fragmented() { "mp4" } else { "mpegts" };
            params.extend([("directStreamAudio",u8::from(p.copy_audio).to_string()), ("X-Plex-Client-Profile-Name","Generic".into()), ("X-Plex-Client-Profile-Extra",format!("add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container={container}&videoCodec=h264,hevc&audioCodec=aac,ac3,eac3)"))]);
        }
        let reply = json(
            server
                .request(Method::GET, &format!("{PLEX}decision"))?
                .query(&params),
        )?;
        let c = &reply["MediaContainer"];
        ensure!(
            number(&c["transcodeDecisionCode"]) == Some(1001),
            "Plex refused the conversion"
        );
        let [metadata] = rows(c, "Metadata") else {
            bail!("Ambiguous Plex decision")
        };
        let [media] = rows(metadata, "Media") else {
            bail!("Ambiguous Plex decision")
        };
        let [part] = rows(media, "Part") else {
            bail!("Ambiguous Plex decision")
        };
        let streams = rows(part, "Stream");
        let track = |t| -> Result<&Value> {
            let mut matches = streams
                .iter()
                .filter(|s| number(&s["streamType"]) == Some(t));
            let result = matches.next().context("Missing Plex decision track")?;
            ensure!(matches.next().is_none(), "Ambiguous Plex decision track");
            Ok(result)
        };
        let (video, audio) = (track(1)?, track(2)?);
        let burns: Vec<_> = streams
            .iter()
            .filter(|s| number(&s["streamType"]) == Some(3) && s["decision"] == "burn")
            .map(|s| number(&s["id"]))
            .collect();
        ensure!(
            number(&audio["id"]) == Some(p.audio)
                && burns == p.subtitle.map(Some).into_iter().collect::<Vec<_>>(),
            "Plex substituted a track"
        );
        if direct {
            ensure!(
                video["decision"] == "copy"
                    && p.video_id.is_some()
                    && number(&video["id"]) == p.video_id
                    && audio["codec"] == p.audio_codec
                    && audio["decision"] == if p.copy_audio { "copy" } else { "transcode" },
                "Plex refused the remux"
            );
        } else {
            ensure!(
                video["decision"] == "transcode"
                    && matches!(audio["decision"].as_str(), Some("copy" | "transcode")),
                "Plex refused the quality limit"
            );
        }
        let master = manifest(
            server
                .request(Method::GET, &format!("{PLEX}start.m3u8"))?
                .query(&params),
            2_097_152,
        )?;
        let variant = variant(&master, &p)?;
        let expected = format!("session/{session}/base/index.m3u8");
        ensure!(variant == expected, "Unexpected Plex playlist");
        let path = format!("{PLEX}{expected}");
        assemble(server, session, cleanup, &p, &path, true)
    };
    let result = open();
    if changed {
        let (_, _, current_part) = plex_part(server, item, source)?;
        ensure!(current_part["id"] == part["id"], "Plex part changed");
        let current = (selected(&current_part, 2), selected(&current_part, 3));
        let restore = (
            if current.0 == wanted.0 {
                before.0
            } else {
                current.0
            },
            if current.1 == wanted.1 {
                before.1
            } else {
                current.1
            },
        );
        if current != restore {
            choose(&current_part, current, restore)?;
        }
    }
    result
}

fn jellyfin(
    server: &Server,
    item: &str,
    source: &str,
    options: &ConversionOptions,
) -> Result<Encoding> {
    let row = server.get(&format!("Items/{item}?userId={}", id(&server.auth.viewer)?))?;
    ensure!(row["Id"] == item, "Jellyfin returned a different title");
    let src = rows(&row, "MediaSources")
        .iter()
        .find(|s| s["Id"] == source)
        .context("Missing Jellyfin source")?;
    let p = profile(
        options,
        rows(src, "MediaStreams"),
        false,
        number(&src["DefaultAudioStreamIndex"]),
    )?;
    let direct = p.kbps.is_none();
    let target = if p.fragmented() { "mp4" } else { "ts" };
    let mut request = json!({"MediaSourceId":source,"AudioStreamIndex":p.audio,"SubtitleStreamIndex":p.subtitle.unwrap_or(-1),"EnableDirectPlay":false,"EnableDirectStream":direct,"EnableTranscoding":true,"AllowVideoStreamCopy":direct,"AllowAudioStreamCopy":p.copy_audio,
        "DeviceProfile":{"TranscodingProfiles":[{"Type":"Video","Context":"Streaming","Protocol":"hls","Container":target,"VideoCodec":p.video,"AudioCodec":p.audio_codec,"MaxAudioChannels":p.channels.to_string()}]}});
    if let Some(kbps) = p.kbps {
        request["MaxStreamingBitrate"] = json!(kbps * 1000);
        request["DeviceProfile"]["MaxStreamingBitrate"] = json!(kbps * 1000);
    }
    let reply = json(
        server
            .request(Method::POST, &format!("Items/{item}/PlaybackInfo"))?
            .json(&request),
    )?;
    let mut matches = rows(&reply, "MediaSources").iter().filter(|s| {
        s["Id"] == source
            && !flag(&s["RequiresOpening"])
            && (flag(&s["SupportsTranscoding"]) || p.copy_audio && flag(&s["SupportsDirectStream"]))
    });
    let src = matches.next().context("Jellyfin refused the conversion")?;
    ensure!(matches.next().is_none(), "Ambiguous Jellyfin decision");
    let has = |kind, n| {
        rows(src, "MediaStreams")
            .iter()
            .any(|s| s["Type"] == kind && number(&s["Index"]) == Some(n))
    };
    ensure!(
        has("Audio", p.audio) && p.subtitle.is_none_or(|s| has("Subtitle", s)),
        "Jellyfin substituted a track"
    );
    let session = id(text(&reply, "PlaySessionId")?)?.to_owned();
    let (resource, query) = text(src, "TranscodingUrl")?
        .split_once('?')
        .context("Missing Jellyfin stream query")?;
    ensure!(
        resource.starts_with('/')
            && resource
                .replace('-', "")
                .to_ascii_lowercase()
                .ends_with(&format!(
                    "/videos/{}/master.m3u8",
                    item.replace('-', "").to_ascii_lowercase()
                )),
        "Unexpected Jellyfin playlist"
    );
    let path = format!("Videos/{item}/master.m3u8");
    let mut url = server.base.join(&path)?;
    let mut given = url.clone();
    given.set_query(Some(query));
    let device = given
        .query_pairs()
        .find(|(k, _)| k.eq_ignore_ascii_case("DeviceId"))
        .map(|(_, v)| id(&v).map(str::to_owned))
        .transpose()?
        .unwrap_or_else(|| server.device.id.clone());
    let cleanup = Cleanup::new(
        server,
        Method::DELETE,
        format!("Videos/ActiveEncodings?deviceId={device}&playSessionId={session}"),
        None,
    )?;
    {
        let mut pairs = url.query_pairs_mut();
        for (k, v) in given.query_pairs() {
            if matches!(
                k.to_ascii_lowercase().as_str(),
                "segmentcontainer"
                    | "minsegments"
                    | "segmentlength"
                    | "requireavc"
                    | "transcodereasons"
                    | "enablempegtimestamps"
                    | "breakonnonkeyframes"
                    | "videoquality"
            ) {
                pairs.append_pair(&k, &v);
            }
        }
        pairs.extend_pairs([
            ("DeviceId", device),
            ("PlaySessionId", session.clone()),
            ("MediaSourceId", source.into()),
            ("AudioStreamIndex", p.audio.to_string()),
            ("SubtitleStreamIndex", p.subtitle.unwrap_or(-1).to_string()),
            ("AllowVideoStreamCopy", direct.to_string()),
            ("AllowAudioStreamCopy", p.copy_audio.to_string()),
            ("VideoCodec", if direct { "copy" } else { p.video }.into()),
            (
                "AudioCodec",
                if p.copy_audio { "copy" } else { p.audio_codec }.into(),
            ),
            ("MaxAudioChannels", p.channels.to_string()),
        ]);
        if p.subtitle.is_some() {
            pairs.append_pair("SubtitleMethod", "Encode");
        }
        if let Some(kbps) = p.kbps {
            pairs.extend_pairs([
                ("VideoBitRate", (kbps * 1000 - 192_000).to_string()),
                ("AudioBitRate", "192000".into()),
                ("MaxWidth", p.dimensions.0.to_string()),
                ("MaxHeight", p.dimensions.1.to_string()),
            ]);
        }
    }
    let master = manifest(server.request(Method::GET, url.as_str())?, 8_388_608)?;
    let next = variant(&master, &p)?;
    ensure!(
        next.split('?').next() == Some("main.m3u8"),
        "Unexpected Jellyfin variant"
    );
    assemble(
        server,
        session,
        cleanup,
        &p,
        url.join(next)?.as_str(),
        false,
    )
}

fn manifest(request: reqwest::blocking::RequestBuilder, max: u64) -> Result<String> {
    let mut text = String::new();
    send(request.timeout(Duration::from_secs(45)))?
        .take(max + 1)
        .read_to_string(&mut text)?;
    ensure!(
        text.len() as u64 <= max && text.lines().next() == Some("#EXTM3U"),
        "Invalid conversion playlist"
    );
    Ok(text)
}

fn variant<'a>(master: &'a str, p: &Profile<'_>) -> Result<&'a str> {
    let mut lines = master.lines();
    let info = lines
        .find_map(|l| l.strip_prefix("#EXT-X-STREAM-INF:"))
        .context("Missing video variant")?;
    let (w, h) = info
        .split(',')
        .find_map(|a| a.strip_prefix("RESOLUTION="))
        .and_then(|s| s.split_once('x'))
        .context("Missing variant dimensions")?;
    ensure!(
        p.accepts(w.parse()?, h.parse()?),
        "Server returned different dimensions"
    );
    let path = lines.next().context("Missing variant path")?;
    ensure!(
        !lines.any(|l| l.starts_with("#EXT-X-STREAM-INF:")),
        "Ambiguous variants"
    );
    Ok(path)
}

fn assemble(
    server: &Server,
    session: String,
    cleanup: Cleanup,
    p: &Profile<'_>,
    path: &str,
    plex: bool,
) -> Result<Encoding> {
    let variant = server.base.join(path)?;
    let body = manifest(
        server.request(Method::GET, path)?,
        if plex { 2_097_152 } else { 8_388_608 },
    )?;
    let (playlist, segments) = sanitize(&body, &variant, plex, p.fragmented())?;
    Ok(Encoding {
        server: server.clone(),
        playlist,
        segments,
        readers: Arc::new(Semaphore::new(4)),
        _cleanup: cleanup,
        lost: Default::default(),
        session,
        audio: p.audio,
        subtitle: p.subtitle,
        direct_stream: p.kbps.is_none(),
        fragmented: p.fragmented(),
    })
}

fn sanitize(
    body: &str,
    variant: &Url,
    plex: bool,
    fragmented: bool,
) -> Result<(String, BTreeMap<String, String>)> {
    fn numeric(s: &str) -> bool {
        !s.is_empty() && s.len() <= 12 && s.bytes().all(|c| c.is_ascii_digit())
    }
    let mut playlist = String::new();
    let mut segments = BTreeMap::new();
    let mut pending = false;
    let mut end = false;
    let mut count = 0;
    let extension = if fragmented { "mp4" } else { "ts" };
    for line in body.lines().filter(|l| !l.is_empty()) {
        ensure!(!end, "Data after end of playlist");
        let rel = line.split('?').next().unwrap_or_default();
        if pending {
            let name = if plex {
                rel.strip_suffix(".ts")
            } else {
                rel.strip_prefix("hls1/main/")
                    .and_then(|r| r.strip_suffix(&format!(".{extension}")))
            };
            ensure!(
                name.is_some_and(numeric)
                    && (!plex || rel == line)
                    && (!fragmented || segments.contains_key("init.mp4")),
                "Unexpected conversion segment"
            );
            let name = format!("{count}.{extension}");
            segments.insert(name.clone(), variant.join(line)?.to_string());
            playlist.push_str(&name);
            pending = false;
            count += 1;
        } else if let Some(uri) = line
            .strip_prefix("#EXT-X-MAP:URI=\"")
            .and_then(|s| s.strip_suffix('"'))
        {
            ensure!(
                fragmented
                    && segments.is_empty()
                    && if plex {
                        uri == "header"
                    } else {
                        uri.split('?').next() == Some("hls1/main/-1.mp4") && !uri.contains('"')
                    },
                "Unexpected conversion header"
            );
            segments.insert("init.mp4".into(), variant.join(uri)?.to_string());
            playlist.push_str("#EXT-X-MAP:URI=\"init.mp4\"");
        } else if let Some(time) = line
            .strip_prefix("#EXTINF:")
            .and_then(|s| s.split(',').next())
        {
            ensure!(
                !time.is_empty()
                    && time.bytes().all(|c| c.is_ascii_digit() || c == b'.')
                    && time.parse::<f64>().is_ok_and(|n| n > 0. && n.is_finite()),
                "Invalid segment duration"
            );
            playlist.push_str(&format!("#EXTINF:{time},"));
            pending = true;
        } else if matches!(
            line,
            "#EXTM3U" | "#EXT-X-ENDLIST" | "#EXT-X-PLAYLIST-TYPE:VOD"
        ) || [
            "#EXT-X-TARGETDURATION:",
            "#EXT-X-MEDIA-SEQUENCE:",
            "#EXT-X-VERSION:",
        ]
        .iter()
        .any(|tag| line.strip_prefix(tag).is_some_and(numeric))
        {
            playlist.push_str(line);
            end = line == "#EXT-X-ENDLIST";
        } else if plex && line.starts_with("#EXT-X-ALLOW-CACHE:") {
            continue;
        } else {
            bail!("Unsupported conversion playlist entry");
        }
        playlist.push('\n');
    }
    ensure!(
        count > 0 && end && !pending,
        "Incomplete conversion playlist"
    );
    Ok((playlist, segments))
}

#[derive(Clone)]
struct RelayState {
    encoding: Arc<Encoding>,
    peer: std::net::IpAddr,
    /// Keep the player waiting through an outage instead of skipping ahead.
    hold: bool,
}

impl Encoding {
    pub(crate) fn mime(&self) -> &'static str {
        MIME
    }
    pub(crate) fn fragmented_mp4(&self) -> bool {
        self.fragmented
    }

    pub(crate) fn routes(
        self: Arc<Self>,
        scope: &str,
        peer: std::net::IpAddr,
        hold: bool,
    ) -> Router {
        Router::new()
            .route(&format!("{scope}/{{file}}"), get(serve).options(serve))
            .with_state(RelayState {
                encoding: self,
                peer,
                hold,
            })
    }
}

async fn serve(
    State(state): State<RelayState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    Path(file): Path<String>,
    method: HttpMethod,
) -> Result<Response<Body>, StatusCode> {
    if peer.ip() != state.peer {
        return Err(StatusCode::NOT_FOUND);
    }
    let mut response = Response::builder()
        .header("Access-Control-Allow-Origin", "*")
        .header("Access-Control-Allow-Headers", "Range, Content-Type")
        .header("Access-Control-Allow-Methods", "HEAD, GET, OPTIONS")
        .header("Cache-Control", "no-store");
    if method == HttpMethod::OPTIONS {
        return Ok(response.status(204).body(Body::empty()).unwrap());
    }
    let encoding = state.encoding;
    if file == "index.m3u8" {
        return Ok(response
            .header(header::CONTENT_TYPE, MIME)
            .header(header::CONTENT_LENGTH, encoding.playlist.len())
            .body(if method == HttpMethod::HEAD {
                Body::empty()
            } else {
                Body::from(encoding.playlist.clone())
            })
            .unwrap());
    }
    let url = encoding
        .segments
        .get(&file)
        .cloned()
        .ok_or(StatusCode::NOT_FOUND)?;
    response = response.header(
        header::CONTENT_TYPE,
        if file.ends_with(".mp4") {
            "video/mp4"
        } else {
            "video/mp2t"
        },
    );
    if method == HttpMethod::HEAD {
        return Ok(response.body(Body::empty()).unwrap());
    }
    let permit = encoding
        .readers
        .clone()
        .try_acquire_owned()
        .map_err(|_| StatusCode::SERVICE_UNAVAILABLE)?;
    let (tx, rx) = channel::channel(4);
    let (ready, open) = oneshot::channel();
    // The response worker doesn't own the encoding lifetime. Closing the relay
    // drops sockets and stops the encoder even while an upstream read is blocked.
    let server = encoding.server.clone();
    let lost = state.hold.then(|| encoding.lost.clone());
    let hold = move |closed: &dyn Fn() -> bool| {
        if let Some(lost) = &lost {
            lost.store(true, Ordering::Release);
            while !closed() {
                std::thread::sleep(Duration::from_millis(100));
            }
        }
    };
    tokio::task::spawn_blocking(move || {
        let _permit = permit;
        let Ok(req) = server.request(Method::GET, &url) else {
            return;
        };
        let mut body = match send(req.timeout(Duration::from_secs(45)).header("Accept", "*/*")) {
            Ok(body) => body,
            Err(_) => return hold(&|| ready.is_closed()),
        };
        if body.status() != 200 || ready.send(body.content_length()).is_err() {
            return;
        }
        let mut remaining = body.content_length();
        while !tx.is_closed() {
            let mut data = vec![0; 65536];
            match body.read(&mut data) {
                Ok(0) if remaining.is_none_or(|n| n == 0) => break,
                Ok(n @ 1..) if remaining.is_none_or(|left| n as u64 <= left) => {
                    remaining = remaining.map(|left| left - n as u64);
                    data.truncate(n);
                    if tx.blocking_send(Ok(data)).is_err() {
                        break;
                    }
                }
                _ => {
                    hold(&|| tx.is_closed());
                    let _ = tx.blocking_send(Err(io::Error::from(io::ErrorKind::UnexpectedEof)));
                    break;
                }
            }
        }
    });
    if let Some(size) = open.await.map_err(|_| StatusCode::BAD_GATEWAY)? {
        response = response.header(header::CONTENT_LENGTH, size);
    }
    Ok(response
        .body(Body::from_stream(ReceiverStream::new(rx)))
        .unwrap())
}

pub(crate) struct LocalRelay {
    pub url: String,
    lost: Arc<AtomicBool>,
    _life: oneshot::Sender<()>,
}

impl LocalRelay {
    pub fn lost(&self) -> bool {
        self.lost.load(Ordering::Acquire)
    }

    pub fn start(stream: Arc<Encoding>) -> Result<Self> {
        let ip = Ipv4Addr::LOCALHOST;
        let listener = std::net::TcpListener::bind((ip, 0))?;
        listener.set_nonblocking(true)?;
        let scope = format!("/{}", Uuid::new_v4().simple());
        let url = format!("http://{}{scope}/index.m3u8", listener.local_addr()?);
        let (done, closing) = oneshot::channel();
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()?;
        let lost = stream.lost.clone();
        let app = stream.routes(&scope, ip.into(), true);
        std::thread::Builder::new().name("Playback relay".into()).spawn(move || {
            runtime.block_on(async move {
                let Ok(listener) = tokio::net::TcpListener::from_std(listener) else { return; };
                tokio::select! {
                    _ = closing => {},
                    _ = axum::serve(listener,app.into_make_service_with_connect_info::<SocketAddr>()) => {},
                }
            });
            runtime.shutdown_background();
        })?;
        Ok(Self {
            url,
            lost,
            _life: done,
        })
    }
}
