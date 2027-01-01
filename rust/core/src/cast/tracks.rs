//! Direct starts have no local player's track list. Use the selected copy's
//! server stream IDs, not mpv IDs or the positions of tracks in the response.
use crate::{
    identity::rows,
    profiles::{Kind, Profile, Track},
};
use anyhow::{Context, Result, ensure};
use serde_json::Value;

#[derive(Clone, Debug, Default)]
pub(crate) struct CastTracks {
    streams: Vec<Stream>,
    audio: Option<i64>,
    subtitle: Option<i64>,
}

#[derive(Clone, Debug)]
struct Stream {
    track: Track,
    external: bool,
}

impl CastTracks {
    pub(crate) fn plex(part: &Value) -> Self {
        let mut result = Self::default();
        for row in rows(part, "Stream") {
            let kind = match number(&row["streamType"]) {
                Some(2) => Kind::Audio,
                Some(3) => Kind::Subtitle,
                _ => continue,
            };
            let Some(id) = number(&row["id"]).filter(|&n| n > 0) else {
                continue;
            };
            let selected = flag(&row["selected"]);
            if selected {
                match kind {
                    Kind::Audio => result.audio.get_or_insert(id),
                    Kind::Subtitle => result.subtitle.get_or_insert(id),
                };
            }
            result.streams.push(Stream {
                track: Track {
                    kind,
                    id,
                    language: language(&row["languageTag"])
                        .or_else(|| language(&row["languageCode"])),
                    default: selected || flag(&row["default"]),
                },
                external: !row["key"].is_null(),
            });
        }
        result
    }

    pub(crate) fn jellyfin(source: &Value) -> Self {
        let audio = number(&source["DefaultAudioStreamIndex"]);
        let subtitle = number(&source["DefaultSubtitleStreamIndex"]);
        let streams = rows(source, "MediaStreams")
            .iter()
            .filter_map(|row| {
                let kind = match row["Type"].as_str()? {
                    "Audio" => Kind::Audio,
                    "Subtitle" => Kind::Subtitle,
                    _ => return None,
                };
                let id = row["Index"].as_i64().filter(|&n| n >= 0)?;
                Some(Stream {
                    track: Track {
                        kind,
                        id,
                        language: language(&row["Language"]),
                        default: flag(&row["IsDefault"]),
                    },
                    external: row["IsExternal"] == true,
                })
            })
            .collect();
        Self {
            streams,
            audio,
            subtitle,
        }
    }

    /// PlaybackInfo supplies the usable IDs. Item metadata can supplement them,
    /// but cannot add tracks that PlaybackInfo didn't confirm.
    pub(crate) fn with_details(mut self, details: &Self) -> Self {
        for stream in &mut self.streams {
            if let Some(other) = details.unique(stream.track.kind, stream.track.id) {
                if stream.track.language.is_none() {
                    stream.track.language.clone_from(&other.track.language);
                }
                stream.external |= other.external;
            }
        }
        self.audio = self.audio.or(details.audio);
        self.subtitle = self.subtitle.or(details.subtitle);
        self
    }

    pub(crate) fn select(&self, profile: &Profile) -> Result<(i64, i64)> {
        // Profile::select uses positive player IDs (0 means subtitle Off).
        // Map to ordered ordinals so ID 0 works and ties still prefer the lowest ID.
        let mut streams: Vec<_> = self.streams.iter().collect();
        streams.sort_by_key(|s| s.track.id);
        let tracks: Vec<_> = streams
            .iter()
            .enumerate()
            .map(|(i, stream)| Track {
                id: i as i64 + 1,
                kind: stream.track.kind,
                language: stream.track.language.clone(),
                default: stream.track.default
                    || match stream.track.kind {
                        Kind::Audio => self.audio,
                        Kind::Subtitle => self.subtitle,
                    } == Some(stream.track.id),
            })
            .collect();
        let selection = profile.select(&tracks);
        let id = |ordinal: i64| streams[(ordinal - 1) as usize].track.id;
        let embedded_audio = || {
            self.streams
                .iter()
                .filter(|s| s.track.kind == Kind::Audio && !s.external)
        };
        let audio = selection
            .aid
            .map(id)
            .or(self.audio.filter(|&n| n >= 0))
            .or_else(|| {
                embedded_audio()
                    .find(|s| s.track.default)
                    .map(|s| s.track.id)
            })
            .or_else(|| embedded_audio().next().map(|s| s.track.id))
            .context("No usable Cast audio track")?;
        ensure!(
            self.unique(Kind::Audio, audio).is_some_and(|s| !s.external),
            "Selected audio is not available for Cast"
        );
        let subtitle = match selection.sid {
            Some(0) => -1,
            Some(ordinal) => id(ordinal),
            None => self.subtitle.unwrap_or(-1),
        };
        ensure!(
            subtitle == -1 || self.unique(Kind::Subtitle, subtitle).is_some(),
            "Selected subtitles are not available for Cast"
        );
        Ok((audio, subtitle))
    }

    fn unique(&self, kind: Kind, id: i64) -> Option<&Stream> {
        let mut matches = self
            .streams
            .iter()
            .filter(|s| s.track.kind == kind && s.track.id == id);
        let stream = matches.next()?;
        matches.next().is_none().then_some(stream)
    }
}

fn number(value: &Value) -> Option<i64> {
    value.as_i64().or_else(|| value.as_str()?.parse().ok())
}

fn flag(value: &Value) -> bool {
    value == true || value == "true" || number(value) == Some(1)
}

fn language(value: &Value) -> Option<String> {
    let tag = value.as_str()?.trim();
    (!tag.is_empty() && tag.len() <= 63).then(|| tag.to_owned())
}
