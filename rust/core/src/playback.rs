use crate::{Credits, Details, Item, Server, Sidecar, identity::*, profiles::Provider};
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
    path::PathBuf,
    sync::OnceLock,
    time::Duration,
};
use uuid::Uuid;

/// Only this crate resolves an authenticated resource. No URL or headers cross into a player.
#[derive(Clone)]
pub struct Media {
    pub(crate) server: Server,
    pub(crate) origin: Origin,
}

#[derive(Clone)]
pub(crate) enum Origin {
    Server(String),
    Local(PathBuf, u64),
    Live(std::sync::Arc<crate::live::Tuner>),
}

impl Media {
    pub fn live(&self) -> bool {
        matches!(self.origin, Origin::Live(_))
    }

    pub fn network_original(&self) -> bool {
        matches!(self.origin, Origin::Server(_))
    }

    /// The desktop reader retries at the next byte after an idle socket read.
    /// A blocking client timeout applies per operation, not to the whole movie.
    pub fn playback_range(&self, offset: u64) -> Result<(u64, Box<dyn Read + Send>)> {
        static HTTP: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
        let Origin::Server(path) = &self.origin else {
            return self.range(offset);
        };
        let client = HTTP.get_or_init(|| {
            Client::builder()
                .user_agent("Shelfskip/0.1")
                .redirect(Policy::none())
                .connect_timeout(Duration::from_secs(4))
                .timeout(Duration::from_secs(4))
                .build()
        });
        self.http_range(
            self.server.request_with(
                client.as_ref().map_err(|_| RequestError::Unavailable)?,
                Method::GET,
                path,
            )?,
            offset,
        )
    }

    /// One sequential response per seek. Verify the offset even when the server replies 2xx.
    pub fn range(&self, offset: u64) -> Result<(u64, Box<dyn Read + Send>)> {
        let path = match &self.origin {
            Origin::Live(tuner) => {
                ensure!(offset == 0, "A live channel cannot seek");
                return Ok((u64::MAX, tuner.reader(&self.server)?));
            }
            Origin::Server(path) => path,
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

fn length(reply: &Response, start: u64) -> Option<u64> {
    if reply.status() == 200 && start == 0 {
        return reply.content_length();
    }
    if reply.status() != 206 {
        return None;
    }
    let header = reply.headers().get(CONTENT_RANGE)?.to_str().ok()?;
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
    pub credits: Option<(u64, u64)>,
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
    // Only casting reads this.
    #[cfg_attr(not(feature = "cast"), allow(dead_code))]
    pub(crate) container: String,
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
        ensure!(
            details.fresh_for(self),
            "Refresh this title before starting playback"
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
        let mut path = selected.path.clone();
        let (mut embedded_audio, mut embedded_subs) = (vec![], vec![]);
        let (session, completion) = match self.provider() {
            Provider::Plex => (
                Uuid::new_v4().to_string(),
                self.completion(duration, &details.credits),
            ),
            Provider::Jellyfin => {
                let reply = json(self.request(Method::POST, &format!("Items/{key}/PlaybackInfo"))?.json(&json!({
                    "MediaSourceId": source, "StartTimeTicks": start * 10000,
                    "EnableDirectPlay": true, "EnableDirectStream": false, "EnableTranscoding": false
                })))?;
                let original = rows(&reply, "MediaSources")
                    .iter()
                    .find(|s| {
                        s["Id"] == source
                            && s["SupportsDirectPlay"] == true
                            && s["RequiresOpening"] != true
                    })
                    .context("Jellyfin won't supply this original")?;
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
                path.push_str(&format!("&playSessionId={session}"));
                (session.into(), Some((duration * 9).div_ceil(10)))
            }
        };
        Ok(Playback {
            item: item.clone(),
            duration,
            start,
            media: Media {
                server: self.clone(),
                origin: Origin::Server(path),
            },
            session,
            source: source.into(),
            source_dimensions: selected.dimensions(),
            container: selected.container.clone().unwrap_or_default(),
            subtitles: selected.subtitles.clone(),
            guid: details.guid.clone(),
            edition: details.edition.clone(),
            count: details.play_count,
            completion,
            intro: details.intro.filter(|(_, end)| *end < duration),
            credits: details
                .credits
                .iter()
                .filter(|m| m.end <= duration)
                .map(|m| (m.start, m.end))
                .min(),
            embedded_audio,
            embedded_subs,
            audio_index: None,
            subtitle_index: None,
        })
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
    /// Width and height of the chosen original, independent of the decoder and output surface.
    pub fn source_dimensions(&self) -> Option<[u64; 2]> {
        self.source_dimensions.filter(|size| !size.contains(&0))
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
        subtitle_bytes(send(
            self.request(Method::GET, &sub.path)?
                .timeout(Duration::from_secs(4))
                .header("Accept", "*/*"),
        )?)
    }
}

fn subtitle_bytes(reader: impl Read) -> Result<Vec<u8>> {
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
        let mut body = json!({"ItemId":self.item.id,"MediaSourceId":self.source,"PlaySessionId":self.session,"PlayMethod":"DirectPlay","CanSeek":true,"IsPaused":state==State::Paused,"PositionTicks":position*10000,"Failed":state==State::Interrupted});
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
