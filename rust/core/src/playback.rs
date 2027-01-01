use crate::{
    Chapter, Credits, Details, Item, Server, Sidecar,
    catalog::{Part, VersionMedia},
    identity::*,
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use reqwest::{
    Method,
    blocking::{Client, Response},
    header::{CONTENT_RANGE, RANGE},
    redirect::Policy,
};
use serde_json::json;
use std::{
    io::{Read, Seek, SeekFrom},
    path::{Path, PathBuf},
    sync::{Arc, OnceLock},
    time::Duration,
};
use uuid::Uuid;

// Downloads own the async I/O runtime, rather than detaching a blocking reader.
// Dropping this owner drops the response AND the tasks that own its sockets.
pub(crate) struct DownloadResponse {
    pub(crate) body: reqwest::Response,
    runtime: DownloadRuntime,
}

// Tokio's default Drop waits for blocking DNS jobs. Shutdown cancels async
// transport tasks immediately, without waiting for libc's getaddrinfo to return.
struct DownloadRuntime(Option<tokio::runtime::Runtime>);

impl Drop for DownloadRuntime {
    fn drop(&mut self) {
        if let Some(runtime) = self.0.take() {
            runtime.shutdown_background();
        }
    }
}

#[derive(Debug)]
pub(crate) struct DownloadStopped;

impl std::fmt::Display for DownloadStopped {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Download stopped")
    }
}

impl std::error::Error for DownloadStopped {}

impl DownloadResponse {
    pub(crate) fn send(
        request: reqwest::blocking::RequestBuilder,
        cancel: &impl Fn() -> bool,
    ) -> Result<Self> {
        let request = request.build()?;
        let runtime = DownloadRuntime(Some(
            tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()?,
        ));
        let body = runtime.0.as_ref().context("Download runtime stopped")?.block_on(async {
            let client = reqwest::Client::builder()
                .user_agent("Shelfskip/0.1")
                .redirect(Policy::none())
                .gzip(false)
                .http1_only()
                .pool_max_idle_per_host(0)
                .connect_timeout(Duration::from_secs(10))
                // Blocking reqwest's timeout was per read. A total deadline
                // would abort healthy originals after thirty seconds.
                .read_timeout(request.timeout().copied().unwrap_or(REQUEST_TIMEOUT))
                .build()?;
            let pending = client
                .request(request.method().clone(), request.url().clone())
                .headers(request.headers().clone())
                .send();
            tokio::pin!(pending);
            loop {
                anyhow::ensure!(!cancel(), DownloadStopped);
                tokio::select! {
                    result = &mut pending => {
                        let response = result.map_err(|e| e.without_url()).context(RequestError::Unavailable)?;
                        ensure!(response.status().is_success(), RequestError::Http(response.status().as_u16()));
                        return Ok(response);
                    },
                    _ = tokio::time::sleep(Duration::from_millis(25)) => {}
                }
            }
        })?;
        Ok(Self { body, runtime })
    }

    pub(crate) fn chunk(&mut self, cancel: &impl Fn() -> bool) -> Result<Vec<u8>> {
        self.runtime.0.as_ref().context("Download runtime stopped")?.block_on(async {
            let pending = self.body.chunk();
            tokio::pin!(pending);
            loop {
                anyhow::ensure!(!cancel(), DownloadStopped);
                tokio::select! {
                    result = &mut pending => return Ok(result.map_err(|e| e.without_url())?.map_or_else(Vec::new, |b| b.to_vec())),
                    _ = tokio::time::sleep(Duration::from_millis(25)) => {}
                }
            }
        })
    }
}

/// Only this crate resolves an authenticated resource. No URL or headers cross into a player.
#[derive(Clone)]
pub struct Media {
    pub(crate) server: Server,
    pub(crate) origin: Origin,
}

#[derive(Clone)]
pub(crate) enum Origin {
    Server(String),
    Split(Arc<[Part]>),
    Public(reqwest::Url),
    Local(PathBuf, u64),
    Live(std::sync::Arc<crate::live::Tuner>),
    #[cfg(feature = "cast")]
    Converted(std::sync::Arc<crate::conversion::LocalRelay>),
}

impl Media {
    pub fn live(&self) -> bool {
        matches!(self.origin, Origin::Live(_))
    }

    pub fn live_buffer(&self, cache: &Path) -> Option<Arc<crate::LiveBuffer>> {
        let Origin::Live(tuner) = &self.origin else {
            return None;
        };
        crate::LiveBuffer::open(tuner.input(&self.server), cache).ok()
    }

    /// The server dropped this conversion. Start another at the same place.
    pub fn lost(&self) -> bool {
        #[cfg(feature = "cast")]
        if let Origin::Converted(relay) = &self.origin {
            return relay.lost();
        }
        false
    }
    pub fn network_original(&self) -> bool {
        matches!(self.origin, Origin::Server(_) | Origin::Public(_))
    }

    pub fn split(&self) -> bool {
        matches!(self.origin, Origin::Split(_))
    }

    /// The player receives ordered durations and private byte sources, not paths.
    pub fn split_parts(&self) -> Option<impl ExactSizeIterator<Item = (u64, Media)> + '_> {
        let Origin::Split(parts) = &self.origin else {
            return None;
        };
        Some(parts.iter().map(|part| {
            (
                part.duration,
                Self {
                    server: self.server.clone(),
                    origin: Origin::Server(part.path.clone()),
                },
            )
        }))
    }

    /// The desktop reader retries at the next byte after an idle socket read.
    /// A blocking client timeout applies per operation, not to the whole movie.
    pub fn playback_range(&self, offset: u64) -> Result<(u64, Box<dyn Read + Send>)> {
        static HTTP: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
        if !self.network_original() {
            return self.range(offset);
        }
        let client = HTTP.get_or_init(|| {
            Client::builder()
                .user_agent("Shelfskip/0.1")
                .redirect(Policy::none())
                .connect_timeout(Duration::from_secs(4))
                .timeout(Duration::from_secs(4))
                .build()
        });
        let client = client.as_ref().map_err(|_| RequestError::Unavailable)?;
        let request = match &self.origin {
            Origin::Server(path) => self.server.request_with(client, Method::GET, path)?,
            Origin::Public(url) => client.get(url.clone()),
            _ => unreachable!(),
        };
        self.http_range(request, offset)
    }

    /// One sequential response per seek. Verify the offset even when the server replies 2xx.
    pub fn range(&self, offset: u64) -> Result<(u64, Box<dyn Read + Send>)> {
        let path = match &self.origin {
            #[cfg(feature = "cast")]
            Origin::Converted(_) => anyhow::bail!("Open the converted playlist instead"),
            Origin::Live(tuner) => {
                ensure!(offset == 0, "A live channel cannot seek");
                return Ok((u64::MAX, tuner.input(&self.server)()?));
            }
            Origin::Public(_) => return self.playback_range(offset),
            Origin::Server(path) => path,
            Origin::Split(_) => anyhow::bail!("Open each split film part separately"),
            Origin::Local(dir, size) => {
                let mut file = std::fs::File::open(dir.join("video"))?;
                ensure!(
                    file.metadata()?.len() == *size && offset <= *size,
                    "Saved copy changed"
                );
                file.seek(SeekFrom::Start(offset))?;
                return Ok((*size, Box::new(file)));
            }
        };
        self.http_range(self.server.request(Method::GET, path)?, offset)
    }

    fn http_range(
        &self,
        request: reqwest::blocking::RequestBuilder,
        offset: u64,
    ) -> Result<(u64, Box<dyn Read + Send>)> {
        let response = send(
            request
                .header(RANGE, format!("bytes={offset}-"))
                .header("Accept-Encoding", "identity")
                .header("Accept", "*/*"),
        )?;
        let size = length(&response, offset)
            .context("The server did not return the requested video range")?;
        ensure!(size > 0 && size <= i64::MAX as u64, "Invalid video length");
        ensure!(
            response.content_length().is_none_or(|n| n == size - offset),
            "Wrong response length"
        );
        Ok((size, Box::new(response)))
    }
}

pub(crate) fn download_range(
    server: &Server,
    path: &str,
    offset: u64,
    cancel: &impl Fn() -> bool,
) -> Result<(u64, DownloadResponse)> {
    let response = DownloadResponse::send(
        server
            .request(Method::GET, path)?
            .header(RANGE, format!("bytes={offset}-"))
            .header("Accept-Encoding", "identity")
            .header("Accept", "*/*"),
        cancel,
    )?;
    let size = range_length(
        response.body.status(),
        response.body.headers(),
        response.body.content_length(),
        offset,
    )
    .context("The server did not return the requested video range")?;
    ensure!(size > 0 && size <= i64::MAX as u64, "Invalid video length");
    ensure!(
        response
            .body
            .content_length()
            .is_none_or(|n| n == size - offset),
        "Wrong response length"
    );
    ensure!(
        response
            .body
            .headers()
            .get("Content-Encoding")
            .is_none_or(|e| e == "identity"),
        "Encoded download response"
    );
    Ok((size, response))
}

fn length(reply: &Response, start: u64) -> Option<u64> {
    range_length(
        reply.status(),
        reply.headers(),
        reply.content_length(),
        start,
    )
}

fn range_length(
    status: reqwest::StatusCode,
    headers: &reqwest::header::HeaderMap,
    length: Option<u64>,
    start: u64,
) -> Option<u64> {
    if status == 200 && start == 0 {
        return length;
    }
    if status != 206 {
        return None;
    }
    let header = headers.get(CONTENT_RANGE)?.to_str().ok()?;
    let (range, total) = header.strip_prefix("bytes ")?.split_once('/')?;
    let total = total.parse::<u64>().ok()?;
    let (from, to) = range.split_once('-')?;
    let to = to.parse::<u64>().ok()?;
    (from.parse::<u64>().ok()? == start && start < total && to == total - 1).then_some(total)
}

#[derive(Clone)]
pub struct Playback {
    pub item: Item,
    pub duration: u64,
    pub start: u64,
    pub media: Media,
    pub subtitles: Vec<Sidecar>,
    pub intro: Option<(u64, u64)>,
    pub credits: Vec<crate::Credits>,
    pub chapters: Vec<Chapter>,
    /// Where the last credits begin, when no scene follows them.
    pub final_credits: Option<u64>,
    pub embedded_audio: Vec<i64>,
    pub embedded_subs: Vec<i64>,
    pub audio_index: Option<i64>,
    pub subtitle_index: Option<i64>,
    pub(crate) guid: String,
    pub(crate) edition: Option<String>,
    pub(crate) count: u64,
    pub(crate) completion: Option<u64>,
    pub(crate) session: String,
    pub(crate) source: String,
    pub(crate) source_dimensions: Option<[u64; 2]>,
    pub(crate) direct_stream: bool,
    pub(crate) jellyfin_split: Option<crate::jellyfin_split::Playing>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    Started,
    Playing,
    Paused,
    Stopped,
    Ended,
    Interrupted,
    Watched,
    Unwatched,
}

impl State {
    pub fn terminal(self) -> bool {
        !matches!(self, Self::Started | Self::Playing | Self::Paused)
    }
}

impl Server {
    /// Re-resolve the requested original; never fall back to another edition or a conversion.
    pub fn open(
        &self,
        key: &str,
        version: Option<&str>,
        position: Option<u64>,
    ) -> Result<Playback> {
        let details = self.details(key, None)?;
        self.prepare(&details, version, position)
    }

    pub fn prepare(
        &self,
        details: &Details,
        version: Option<&str>,
        position: Option<u64>,
    ) -> Result<Playback> {
        self.prepare_source(
            details,
            version,
            position,
            None,
            #[cfg(feature = "cast")]
            None,
            None,
        )
    }

    pub(crate) fn prepare_jellyfin_part(
        &self,
        details: &Details,
        source: &str,
        position: u64,
        part: crate::jellyfin_split::Playing,
    ) -> Result<Playback> {
        self.prepare_source(
            details,
            Some(source),
            Some(position),
            None,
            #[cfg(feature = "cast")]
            None,
            Some(part),
        )
    }

    /// Choose the tracks for a desktop start that will have no mpv instance.
    #[cfg(feature = "cast")]
    pub fn prepare_cast(
        &self,
        details: &Details,
        version: Option<&str>,
        position: Option<u64>,
        profile: &crate::profiles::Profile,
    ) -> Result<Playback> {
        self.prepare_source(details, version, position, None, Some(profile), None)
    }

    #[cfg(feature = "cast")]
    pub fn open_converted(
        &self,
        key: &str,
        version: &str,
        position: Option<u64>,
        options: &crate::conversion::ConversionOptions,
    ) -> Result<Playback> {
        let details = self.details(key, None)?;
        self.prepare_converted(&details, version, position, options)
    }

    #[cfg(feature = "cast")]
    pub fn prepare_converted(
        &self,
        details: &Details,
        version: &str,
        position: Option<u64>,
        options: &crate::conversion::ConversionOptions,
    ) -> Result<Playback> {
        self.prepare_source(details, Some(version), position, Some(options), None, None)
    }

    fn prepare_source(
        &self,
        details: &Details,
        version: Option<&str>,
        position: Option<u64>,
        options: Option<&crate::conversion::ConversionOptions>,
        #[cfg(feature = "cast")] cast_profile: Option<&crate::profiles::Profile>,
        jellyfin_split: Option<crate::jellyfin_split::Playing>,
    ) -> Result<Playback> {
        ensure!(
            details.fresh_for(self) || jellyfin_split.is_some() && details.belongs_to(self),
            "Refresh this title before starting playback"
        );
        ensure!(
            !details.jellyfin_split() || jellyfin_split.is_some(),
            "Jellyfin split films require solo original playback"
        );
        let item = &details.item;
        let key = id(&item.id)?;
        ensure!(item.playable(), "Select a film or episode");
        let selected = details
            .versions
            .iter()
            .find(|v| version.is_none_or(|wanted| wanted == v.id))
            .context("That original isn't available")?;
        let source = id(&selected.id)?;
        let duration = selected.duration;
        ensure!(
            duration > 0 && duration <= i64::MAX as u64 / 10000,
            "Invalid video duration"
        );
        let start = position.unwrap_or(item.resume);
        let start = if start < duration { start } else { 0 };
        let mut origin = match selected
            .media
            .as_ref()
            .context("That original isn't available")?
        {
            VersionMedia::Single(path) => Origin::Server(path.clone()),
            VersionMedia::Split(parts) => {
                ensure!(options.is_none(), "Split films cannot change quality");
                #[cfg(feature = "cast")]
                ensure!(cast_profile.is_none(), "Split films cannot be cast");
                Origin::Split(parts.clone())
            }
        };
        let (mut embedded_audio, mut embedded_subs) = (vec![], vec![]);
        #[cfg(feature = "cast")]
        let mut cast_selection = None;
        let (session, completion) = match self.provider() {
            Provider::Plex => {
                [embedded_audio, embedded_subs] = selected.plex_tracks.clone();
                #[cfg(feature = "cast")]
                if let Some(profile) = cast_profile {
                    cast_selection = Some(selected.cast_tracks.select(profile)?);
                }
                (
                    Uuid::new_v4().to_string(),
                    self.completion(duration, &details.credits),
                )
            }
            Provider::Jellyfin if options.is_some() => {
                (String::new(), Some((duration * 9).div_ceil(10)))
            }
            Provider::Jellyfin => {
                let reply = json(self.request(Method::POST, &format!("Items/{key}/PlaybackInfo"))?.json(&json!({
                    "MediaSourceId": source, "StartTimeTicks": start * 10000,
                    "EnableDirectPlay": true, "EnableDirectStream": false, "EnableTranscoding": false
                })))?;
                if let Some(part) = &jellyfin_split {
                    let file = &part.files[part.index];
                    let sources = rows(&reply, "MediaSources");
                    ensure!(sources.len() == 1, "Expected exactly one playback original");
                    let info = &sources[0];
                    ensure!(
                        info["Id"] == source
                            && info["RunTimeTicks"]
                                .as_u64()
                                .is_none_or(|ticks| ticks / 10000 == duration)
                            && crate::jellyfin::jellyfin_revision(info).is_none_or(|tag| file
                                .revision
                                .as_ref()
                                .is_none_or(|old| *old == tag)),
                        "The playback original changed"
                    );
                }
                let original = rows(&reply, "MediaSources")
                    .iter()
                    .find(|s| {
                        s["Id"] == source
                            && s["SupportsDirectPlay"] == true
                            && s["RequiresOpening"] != true
                    })
                    .context("Jellyfin won't supply this original")?;
                #[cfg(feature = "cast")]
                if let Some(profile) = cast_profile {
                    cast_selection = Some(
                        crate::cast::tracks::CastTracks::jellyfin(original)
                            .with_details(&selected.cast_tracks)
                            .select(profile)?,
                    );
                }
                for stream in rows(original, "MediaStreams")
                    .iter()
                    .filter(|s| s["IsExternal"] != true)
                {
                    let Some(index) = stream["Index"].as_i64() else {
                        continue;
                    };
                    match stream["Type"].as_str() {
                        Some("Audio") => embedded_audio.push(index),
                        Some("Subtitle") => embedded_subs.push(index),
                        _ => {}
                    }
                }
                let session = id(text(&reply, "PlaySessionId")?)?;
                let Origin::Server(path) = &mut origin else {
                    anyhow::bail!("Invalid Jellyfin original");
                };
                path.push_str(&format!("&playSessionId={session}"));
                (
                    session.into(),
                    jellyfin_split
                        .is_none()
                        .then(|| (duration * 9).div_ceil(10)),
                )
            }
        };
        let mut play = Playback {
            item: item.clone(),
            duration,
            start,
            media: Media {
                server: self.clone(),
                origin,
            },
            session,
            source: source.into(),
            source_dimensions: selected.dimensions(),
            direct_stream: false,
            jellyfin_split,
            subtitles: selected.subtitles.clone(),
            guid: details.guid.clone(),
            edition: details.edition.clone(),
            count: details.play_count,
            completion,
            intro: details.intro.filter(|(_, end)| *end < duration),
            chapters: details
                .chapters
                .iter()
                .filter(|chapter| chapter.start < duration)
                .cloned()
                .collect(),
            credits: details
                .credits
                .iter()
                .filter(|m| m.start < m.end && m.end <= duration)
                .cloned()
                .collect(),
            final_credits: details.final_credits(duration),
            embedded_audio,
            embedded_subs,
            audio_index: None,
            subtitle_index: None,
        };
        #[cfg(feature = "cast")]
        if let Some((audio, subtitle)) = cast_selection {
            play.audio_index = Some(audio);
            play.subtitle_index = Some(subtitle);
        }
        #[cfg(feature = "cast")]
        if let Some(options) = options {
            let encoded = crate::conversion::encode(self, key, source, options, false)?;
            play.session = encoded.session.clone();
            play.direct_stream = encoded.direct_stream;
            play.audio_index = Some(encoded.audio);
            play.subtitle_index = Some(encoded.subtitle.unwrap_or(-1));
            play.embedded_audio = vec![encoded.audio];
            play.embedded_subs.clear();
            if encoded.subtitle.is_some() {
                play.subtitles.clear();
            }
            play.media.origin = Origin::Converted(std::sync::Arc::new(
                crate::conversion::LocalRelay::start(encoded)?,
            ));
        }
        #[cfg(not(feature = "cast"))]
        let _ = &mut play;
        Ok(play)
    }

    pub(crate) fn read_plex_watched_settings(&self) {
        let pref = |name: &str| -> Result<Option<u64>> {
            let response = self
                .request(Method::GET, ":/prefs/get")?
                .query(&[("id", name)])
                .timeout(Duration::from_secs(4))
                .send()
                .map_err(|e| e.without_url())?;
            if matches!(response.status().as_u16(), 403 | 404) {
                return Ok(None);
            }
            ensure!(response.status().is_success(), "Cannot read Plex settings");
            let reply = read_json(response, 65536)?;
            let mut settings = rows(&reply["MediaContainer"], "Setting")
                .iter()
                .filter(|r| r["id"] == name);
            let Some(setting) = settings.next() else {
                return Ok(None);
            };
            if settings.next().is_some() {
                return Ok(None);
            }
            let value = &setting["value"];
            Ok(value.as_u64().or_else(|| value.as_str()?.parse().ok()))
        };
        let (percent, behavior) = std::thread::scope(|scope| {
            let percent = scope.spawn(|| pref("LibraryVideoPlayedThreshold"));
            let behavior = pref("LibraryVideoPlayedAtBehaviour");
            (percent.join().ok().and_then(Result::ok), behavior)
        });
        // A timeout is not evidence that the server uses Plex's default threshold.
        if let (Some(percent), Ok(behavior)) = (percent, behavior) {
            let _ = self
                .plex_watched
                .set(PlexCompletion::new(percent, behavior));
        }
    }

    pub(crate) fn completion(&self, duration: u64, markers: &[Credits]) -> Option<u64> {
        self.plex_watched
            .get()?
            .position(duration, markers.iter().map(|m| (m.start, m.final_roll)))
    }

    pub(crate) fn timeline(
        &self,
        item: &str,
        duration: u64,
        session: &str,
        position: u64,
        state: &str,
    ) -> Result<()> {
        id(item)?;
        let path = format!(
            ":/timeline?ratingKey={item}&key=/library/metadata/{item}&state={state}&time={position}&duration={duration}"
        );
        send(
            self.request(Method::POST, &path)?
                .header("X-Plex-Session-Identifier", session)
                .body(Vec::new()),
        )?;
        Ok(())
    }
}

/// Construct only after both preference reads completed. An unavailable setting
/// is different from a completed read with no value (Plex's default).
pub struct PlexCompletion {
    percent: u64,
    behavior: u64,
}

impl PlexCompletion {
    pub fn new(percent: Option<u64>, behavior: Option<u64>) -> Self {
        Self {
            percent: percent.filter(|n| (1..=100).contains(n)).unwrap_or(90),
            behavior: behavior.filter(|n| *n <= 3).unwrap_or(3),
        }
    }

    /// Only the server's credits count, never a chapter inferred by the player.
    pub fn position(
        &self,
        duration: u64,
        credits: impl Iterator<Item = (u64, bool)>,
    ) -> Option<u64> {
        if duration == 0 {
            return None;
        }
        let threshold =
            duration / 100 * self.percent + (duration % 100 * self.percent).div_ceil(100);
        let valid = credits.filter(|(start, _)| (1..duration).contains(start));
        Some(match self.behavior {
            0 => threshold,
            1 => valid
                .filter_map(|(start, last)| last.then_some(start))
                .max()
                .unwrap_or(threshold),
            2 => valid.map(|(start, _)| start).min().unwrap_or(threshold),
            _ => valid.fold(threshold, |earliest, (start, _)| earliest.min(start)),
        })
    }
}

impl Playback {
    pub fn server(&self) -> &Server {
        &self.media.server
    }
    pub fn offline(&self) -> bool {
        matches!(self.media.origin, Origin::Local(..))
    }
    /// For the desktop player only. Keep a Media clone alive while opening this URL.
    #[cfg(feature = "cast")]
    pub fn converted_url(&self) -> Option<String> {
        match &self.media.origin {
            Origin::Converted(relay) => Some(relay.url.clone()),
            _ => None,
        }
    }
    pub fn converted(&self) -> bool {
        #[cfg(feature = "cast")]
        if matches!(self.media.origin, Origin::Converted(_)) {
            return true;
        }
        false
    }
    /// Width and height of the chosen original, independent of the decoder and output surface.
    pub fn source_dimensions(&self) -> Option<[u64; 2]> {
        self.source_dimensions.filter(|size| !size.contains(&0))
    }
    /// The exact copy used by this viewing, for quality switches and receiver handoffs.
    pub fn source_id(&self) -> &str {
        &self.source
    }
    /// The playing tracks at a lower limit. Text sidecars stay with the player.
    pub fn conversion(
        &self,
        quality: crate::conversion::StreamQuality,
    ) -> crate::conversion::ConversionOptions {
        crate::conversion::ConversionOptions {
            profile: crate::conversion::ConversionProfile::Limit(quality),
            audio: self.audio_index,
            subtitle: self
                .subtitle_index
                .filter(|n| self.embedded_subs.contains(n)),
        }
    }
    /// A playback switch keeps the viewer, title, version and clock. Only call
    /// after the viewer chose a quality or approved a qualified fallback.
    #[cfg(feature = "cast")]
    pub fn convert_at(
        &self,
        position: u64,
        options: &crate::conversion::ConversionOptions,
    ) -> Result<Self> {
        ensure!(!self.split_film(), "Split films cannot change quality");
        let server = self.server();
        ensure!(
            !self.media.live() && !self.offline() && position < self.duration,
            "Conversion needs an online video"
        );
        let details = server.details(&self.item.id, self.item.library.as_deref())?;
        ensure!(
            details.guid == self.guid
                && details
                    .versions
                    .iter()
                    .any(|v| v.id == self.source && v.duration == self.duration),
            "The viewing copy changed"
        );
        server.prepare_converted(&details, &self.source, Some(position), options)
    }
    pub fn subtitle(&self, index: usize) -> Result<Vec<u8>> {
        let sub = self.subtitles.get(index).context("Missing subtitle")?;
        match &self.media.origin {
            Origin::Local(dir, _) => {
                subtitle_bytes(std::fs::File::open(dir.join(format!("sub-{index}")))?)
            }
            _ => self.server().subtitle_bytes(sub),
        }
    }
}

impl Server {
    pub(crate) fn subtitle_bytes(&self, sub: &Sidecar) -> Result<Vec<u8>> {
        let bytes = subtitle_bytes(send(
            self.request(Method::GET, &sub.path)?
                .timeout(Duration::from_secs(4))
                .header("Accept", "*/*"),
        )?)?;
        if sub.sami {
            crate::sami::convert(&bytes, &sub.language)
        } else {
            Ok(bytes)
        }
    }
}

pub(crate) fn subtitle_bytes(reader: impl Read) -> Result<Vec<u8>> {
    let mut bytes = vec![];
    reader.take(8_388_609).read_to_end(&mut bytes)?;
    ensure!(
        !bytes.is_empty() && bytes.len() <= 8_388_608,
        "Invalid subtitle"
    );
    Ok(bytes)
}

impl Playback {
    pub(crate) fn jellyfin_report(&self, state: State, position: u64) -> Result<()> {
        let path = match state {
            State::Started => "Sessions/Playing",
            State::Playing | State::Paused => "Sessions/Playing/Progress",
            _ => "Sessions/Playing/Stopped",
        };
        let method = if !self.converted() {
            "DirectPlay"
        } else if self.direct_stream {
            "DirectStream"
        } else {
            "Transcode"
        };
        let mut body = json!({"ItemId":self.item.id,"MediaSourceId":self.source,"PlaySessionId":self.session,"PlayMethod":method,"CanSeek":true,"IsPaused":state==State::Paused,"PositionTicks":position*10000,"Failed":state==State::Interrupted});
        if let Some(i) = self.audio_index {
            body["AudioStreamIndex"] = json!(i);
        }
        if let Some(i) = self.subtitle_index {
            body["SubtitleStreamIndex"] = json!(i);
        }
        send(self.server().request(Method::POST, path)?.json(&body))?;
        Ok(())
    }
}
