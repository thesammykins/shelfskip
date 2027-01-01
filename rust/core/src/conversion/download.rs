use super::*;
use crate::playback::DownloadResponse;
use crate::profiles::Provider;
use reqwest::header;
use std::{
    fs::File,
    io::{Read, Seek, SeekFrom, Write},
    path::Path,
    time::Instant,
};
use uuid::Uuid;

impl Server {
    pub(crate) fn allow_conversion_download(&self) -> Result<()> {
        if self.provider() == Provider::Jellyfin {
            let viewer = self.get("Users/Me")?;
            ensure!(
                viewer["Id"] == self.auth.viewer && viewer["ServerId"] == self.auth.machine,
                "Download viewer changed"
            );
            let p = &viewer["Policy"];
            ensure!(
                [
                    "EnableContentDownloading",
                    "EnableVideoPlaybackTranscoding",
                    "EnableAudioPlaybackTranscoding"
                ]
                .into_iter()
                .all(|name| flag(&p[name])),
                "This viewer cannot download a converted copy"
            );
        }
        Ok(())
    }
}

struct Transfer {
    body: DownloadResponse,
    plex_dims: Option<[u64; 2]>,
    _cleanup: Cleanup,
}

pub(crate) fn save_converted(
    server: &Server,
    item: &str,
    source: &str,
    quality: StreamQuality,
    duration: u64,
    path: &Path,
    budget: u64,
    cancel: impl Fn() -> bool,
) -> Result<Option<(u64, Option<[u64; 2]>)>> {
    id(item)?;
    id(source)?;
    server.allow_conversion_download()?;
    if cancel() {
        return Ok(None);
    }
    let transfer = match server.provider() {
        Provider::Plex => plex(server, item, source, quality, duration, &cancel)?,
        Provider::Jellyfin => Some(jellyfin(server, item, source, quality, &cancel)?),
    };
    let Some(Transfer {
        mut body,
        plex_dims,
        _cleanup: cleanup,
    }) = transfer
    else {
        return Ok(None);
    };
    if cancel() {
        return Ok(None);
    }
    let length = body.body.content_length();
    ensure!(
        length.is_none_or(|n| n > 0 && n <= budget),
        "Not enough space for conversion"
    );
    ensure!(
        plex_dims.is_none() || length.is_some(),
        "Plex did not provide a complete file size"
    );
    let mut output = File::options()
        .read(true)
        .write(true)
        .create_new(true)
        .open(path)?;
    let mut bytes = 0u64;
    loop {
        if cancel() {
            return Ok(None);
        }
        let buf = match body.chunk(&cancel) {
            Ok(buf) => buf,
            Err(error) if error.is::<crate::playback::DownloadStopped>() => return Ok(None),
            Err(e) => return Err(e),
        };
        if buf.is_empty() {
            break;
        }
        bytes += buf.len() as u64;
        ensure!(
            bytes <= budget && length.is_none_or(|n| bytes <= n),
            "Conversion exceeded its reserved size"
        );
        if cancel() {
            return Ok(None);
        }
        output.write_all(&buf)?;
    }
    drop(cleanup);
    if cancel() {
        return Ok(None);
    }
    ensure!(
        bytes > 0 && length.is_none_or(|total| total == bytes),
        "Incomplete conversion download"
    );
    if let Some(dims) = plex_dims {
        ensure!(
            mp4_complete(&mut output, bytes, dims, duration)?,
            "Plex download is incomplete or has the wrong dimensions"
        );
    } else {
        ensure!(
            ts_duration(&mut output, bytes)?
                .is_some_and(|ms| ms.abs_diff(duration) < 10_000 && ms > duration / 2),
            "Jellyfin conversion ended early"
        );
    }
    output.sync_all()?;
    Ok((!cancel()).then_some((bytes, plex_dims)))
}

fn plex(
    server: &Server,
    item: &str,
    source: &str,
    quality: StreamQuality,
    duration: u64,
    cancel: &impl Fn() -> bool,
) -> Result<Option<Transfer>> {
    let (index, _, part) = plex_part(server, item, source)?;
    let part_id = number(&part["id"])
        .filter(|n| *n > 0)
        .context("Missing Plex part")?;
    let read = |method, path: &str, params: &[(&str, String)]| -> Result<Value> {
        let mut req = server
            .request(method, path)?
            .query(params)
            .header("X-Plex-Platform", "Android")
            .header("X-Plex-Client-Profile-Name", "Android")
            .timeout(Duration::from_secs(12));
        if path == "downloadQueue" || path.ends_with("/add") {
            req = req.body(Vec::new());
        }
        Ok(json(req)?["MediaContainer"].clone())
    };
    let queue_id = |reply: Value, field| -> Result<i64> {
        let [row] = rows(&reply, field) else {
            bail!("Missing Plex download record")
        };
        number(&row["id"])
            .filter(|n| *n > 0)
            .context("Invalid Plex download record")
    };
    if cancel() {
        return Ok(None);
    }
    let queue = queue_id(read(Method::POST, "downloadQueue", &[])?, "DownloadQueue")?;
    let base = format!("downloadQueue/{queue}");
    let (w, h, kbps) = quality.limits();
    let queue_item = queue_id(
        read(
            Method::POST,
            &format!("{base}/add"),
            &[
                ("keys", format!("/library/metadata/{item}")),
                ("mediaIndex", index.to_string()),
                ("partIndex", "0".into()),
                ("directPlay", "0".into()),
                ("directStream", "0".into()),
                ("protocol", "http".into()),
                ("videoResolution", format!("{w}x{h}")),
                ("videoBitrate", kbps.to_string()),
            ],
        )?,
        "AddedQueueItems",
    )?;
    let record = format!("{base}/items/{queue_item}");
    let cleanup = Cleanup::new(server, Method::DELETE, record.clone(), None)?;
    let deadline = Instant::now() + Duration::from_secs(7200);
    while !cancel() {
        let reply = read(Method::GET, &record, &[])?;
        let [item] = rows(&reply, "DownloadQueueItem") else {
            bail!("Plex download disappeared")
        };
        match item["status"].as_str() {
            Some("available") => break,
            Some("pending" | "queued" | "deciding" | "processing" | "waiting") => {
                ensure!(Instant::now() < deadline, "Plex conversion took too long");
                for _ in 0..20 {
                    if cancel() {
                        return Ok(None);
                    }
                    std::thread::sleep(Duration::from_millis(250));
                }
            }
            _ => bail!("Plex refused the download"),
        }
    }
    if cancel() {
        return Ok(None);
    }
    let result = format!("{base}/item/{queue_item}");
    let reply = read(Method::GET, &format!("{result}/decision"), &[])?;
    let [title] = rows(&reply, "Metadata") else {
        bail!("Missing Plex download decision")
    };
    let mut media = rows(title, "Media").iter().filter(|v| flag(&v["selected"]));
    let media_row = media.next().context("No Plex download decision")?;
    ensure!(media.next().is_none(), "Ambiguous Plex download decision");
    let [part] = rows(media_row, "Part") else {
        bail!("Invalid Plex download decision")
    };
    let dimensions = ["width", "height"].map(|k| {
        number(&part[k])
            .and_then(|n| u64::try_from(n).ok())
            .unwrap_or(0)
    });
    ensure!(
        number(&part["id"]) == Some(part_id)
            && (1..=w).contains(&dimensions[0])
            && (1..=h).contains(&dimensions[1])
            && number(&part["duration"])
                .and_then(|n| u64::try_from(n).ok())
                .is_some_and(|n| n.abs_diff(duration) < 2000)
            && rows(part, "Stream")
                .iter()
                .any(|s| number(&s["streamType"]) == Some(1) && s["decision"] == "transcode"),
        "Plex selected a different copy or quality"
    );
    if cancel() {
        return Ok(None);
    }
    Ok(Some(Transfer {
        body: response(server, &format!("{result}/media"), &[], cancel)?,
        plex_dims: Some(dimensions),
        _cleanup: cleanup,
    }))
}

fn jellyfin(
    server: &Server,
    item: &str,
    source: &str,
    quality: StreamQuality,
    cancel: &impl Fn() -> bool,
) -> Result<Transfer> {
    let item_row = server.get(&format!("Items/{item}?userId={}", id(&server.auth.viewer)?))?;
    ensure!(
        item_row["Id"] == item && flag(&item_row["CanDownload"]),
        "Jellyfin download unavailable"
    );
    let mut sources = rows(&item_row, "MediaSources")
        .iter()
        .filter(|s| s["Id"] == source);
    let media = sources.next().context("Missing Jellyfin source")?;
    ensure!(
        sources.next().is_none() && !flag(&media["RequiresOpening"]),
        "Invalid Jellyfin source"
    );
    let session = Uuid::new_v4().to_string();
    let device = format!("{}-download", server.device.id);
    let cleanup = Cleanup::new(
        server,
        Method::DELETE,
        format!("Videos/ActiveEncodings?deviceId={device}&playSessionId={session}"),
        None,
    )?;
    let (w, h, kbps) = quality.limits();
    let mut params = vec![
        ("static", "false".into()),
        ("context", "Static".into()),
        ("mediaSourceId", source.into()),
        ("deviceId", device),
        ("playSessionId", session),
        ("videoCodec", "h264".into()),
        ("audioCodec", "aac".into()),
        ("allowVideoStreamCopy", "false".into()),
        ("allowAudioStreamCopy", "false".into()),
        ("subtitleStreamIndex", "-1".into()),
        ("maxAudioChannels", "6".into()),
        ("audioBitRate", "384000".into()),
        ("maxWidth", w.to_string()),
        ("maxHeight", h.to_string()),
        ("videoBitRate", (kbps * 1000 - 384000).to_string()),
    ];
    if let Some(audio) = number(&media["DefaultAudioStreamIndex"]) {
        params.push(("audioStreamIndex", audio.to_string()));
    }
    Ok(Transfer {
        body: response(server, &format!("Videos/{item}/stream.ts"), &params, cancel)?,
        plex_dims: None,
        _cleanup: cleanup,
    })
}

fn response(
    server: &Server,
    path: &str,
    params: &[(&str, String)],
    cancel: &impl Fn() -> bool,
) -> Result<DownloadResponse> {
    let body = DownloadResponse::send(
        server
            .request(Method::GET, path)?
            .query(params)
            .header(header::ACCEPT_ENCODING, "identity")
            .header(header::ACCEPT, "*/*")
            .timeout(Duration::from_secs(60)),
        cancel,
    )?;
    ensure!(
        body.body.status() == 200
            && !body.body.headers().contains_key(header::CONTENT_RANGE)
            && body
                .body
                .headers()
                .get(header::CONTENT_ENCODING)
                .is_none_or(|e| e == "identity"),
        "Invalid conversion response"
    );
    Ok(body)
}

fn ts_duration(file: &mut File, bytes: u64) -> Result<Option<u64>> {
    const PACKET: u64 = 188;
    const WINDOW: u64 = 5000;
    if !bytes.is_multiple_of(PACKET) {
        return Ok(None);
    }
    let packets = bytes / PACKET;
    let mut clocks = |from: u64| -> Result<Vec<(u16, u64)>> {
        file.seek(SeekFrom::Start(from * PACKET))?;
        let mut data = vec![0; ((packets - from).min(WINDOW) * PACKET) as usize];
        file.read_exact(&mut data)?;
        let mut result = Vec::new();
        for p in data.chunks_exact(PACKET as usize) {
            ensure!(p[0] == 0x47, "Invalid MPEG-TS sync byte");
            if p[3] & 0x20 == 0 || p[4] < 7 || p[5] & 0x10 == 0 {
                continue;
            }
            let pid = u16::from_be_bytes([p[1] & 0x1f, p[2]]);
            let clock =
                (u64::from(u32::from_be_bytes(p[6..10].try_into()?)) << 1) | u64::from(p[10] >> 7);
            result.push((pid, clock));
        }
        Ok(result)
    };
    let Some((pid, start)) = clocks(0)?.first().copied() else {
        return Ok(None);
    };
    Ok(clocks(packets.saturating_sub(WINDOW))?
        .into_iter()
        .rev()
        .find(|(p, _)| *p == pid)
        .map(|(_, end)| ((end + (1 << 33) - start) % (1 << 33)) / 90))
}

// Walk only the boxes that prove this is a complete, playable MP4. Large media
// bodies are seeked over; metadata has a strict bound before any allocation.
fn mp4_complete(file: &mut File, bytes: u64, dimensions: [u64; 2], duration: u64) -> Result<bool> {
    fn boxes(mut bytes: &[u8]) -> impl Iterator<Item = ([u8; 4], &[u8])> {
        std::iter::from_fn(move || {
            let size = u32::from_be_bytes(bytes.get(..4)?.try_into().ok()?) as usize;
            if size < 8 || size > bytes.len() {
                bytes = &[];
                return None;
            }
            let kind = bytes[4..8].try_into().ok()?;
            let body = &bytes[8..size];
            bytes = &bytes[size..];
            Some((kind, body))
        })
    }
    fn clock(data: &[u8]) -> Option<u64> {
        let offset = match *data.first()? {
            0 => 12,
            1 => 20,
            _ => return None,
        };
        let scale = u32::from_be_bytes(data.get(offset..offset + 4)?.try_into().ok()?) as u64;
        let ticks = if offset == 12 {
            u32::from_be_bytes(data.get(offset + 4..offset + 8)?.try_into().ok()?) as u64
        } else {
            u64::from_be_bytes(data.get(offset + 4..offset + 12)?.try_into().ok()?)
        };
        ticks.checked_mul(1000)?.checked_div(scale)
    }
    let (mut offset, mut media, mut dims, mut sound, mut length) = (0, false, None, false, None);
    while offset < bytes {
        file.seek(SeekFrom::Start(offset))?;
        let mut head = [0; 8];
        file.read_exact(&mut head)?;
        let mut size = u32::from_be_bytes(head[..4].try_into()?) as u64;
        let mut header = 8;
        if size == 1 {
            let mut extra = [0; 8];
            file.read_exact(&mut extra)?;
            size = u64::from_be_bytes(extra);
            header = 16;
        }
        if size == 0 {
            size = bytes - offset;
        }
        ensure!(
            size >= header && size <= bytes - offset,
            "Truncated MP4 box"
        );
        if &head[4..] == b"mdat" {
            media |= size > header;
        }
        if &head[4..] == b"moov" {
            ensure!(size <= 32 * 1024 * 1024, "MP4 metadata too large");
            let mut body = vec![0; (size - header) as usize];
            file.read_exact(&mut body)?;
            for (kind, data) in boxes(&body) {
                if &kind == b"mvhd" {
                    length = clock(data);
                }
                if &kind != b"trak" {
                    continue;
                }
                let role = boxes(data)
                    .find(|(k, _)| k == b"mdia")
                    .and_then(|(_, m)| boxes(m).find(|(k, _)| k == b"hdlr"));
                match role.and_then(|(_, h)| h.get(8..12)) {
                    Some(b"soun") => sound = true,
                    Some(b"vide") => {
                        if let Some((_, tkhd)) = boxes(data).find(|(k, _)| k == b"tkhd")
                            && let Some(tail) =
                                tkhd.len().checked_sub(8).and_then(|n| tkhd.get(n..))
                        {
                            dims = Some([
                                u32::from_be_bytes(tail[..4].try_into()?) as u64 >> 16,
                                u32::from_be_bytes(tail[4..].try_into()?) as u64 >> 16,
                            ]);
                        }
                    }
                    _ => {}
                }
            }
        }
        offset += size;
    }
    Ok(media
        && sound
        && dims == Some(dimensions)
        && length.is_some_and(|ms| ms.abs_diff(duration) < 2000 && ms > duration / 2))
}
