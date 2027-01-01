//! Server conversion stays within the authenticated connection. Players and receivers see only local URLs.
use crate::{Server, identity::*};
use anyhow::{Context, Result, bail, ensure};
use reqwest::Method;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{sync::mpsc, time::Duration};

mod download;
pub(crate) use download::save_converted;
#[cfg(feature = "cast")]
mod hls;
#[cfg(feature = "cast")]
pub(crate) use hls::{Encoding, LocalRelay, encode};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum StreamQuality {
    FullHd,
    Hd,
    Sd,
}

impl StreamQuality {
    pub fn limits(self) -> (u64, u64, u64) {
        match self {
            Self::FullHd => (1920, 1080, 8000),
            Self::Hd => (1280, 720, 4000),
            Self::Sd => (854, 480, 1500),
        }
    }

    pub fn reduces(self, width: u64, height: u64, bitrate: Option<u64>) -> bool {
        let (w, h, kbps) = self.limits();
        width > 0
            && height > 0
            && (width > w || height > h)
            && bitrate.is_none_or(|n| n > kbps * 1000)
    }

    pub fn compatibility(width: u64, height: u64) -> Self {
        [Self::Sd, Self::Hd, Self::FullHd]
            .into_iter()
            .find(|q| {
                let (w, h, _) = q.limits();
                width <= w && height <= h
            })
            .unwrap_or(Self::FullHd)
    }

    /// Call only with two qualified stalled windows, in bits per second.
    pub fn auto(width: u64, height: u64, bitrate: u64, windows: [u64; 2]) -> Option<Self> {
        let rate = windows[0].min(windows[1]);
        (windows[0].max(windows[1]) < bitrate).then_some(())?;
        [Self::FullHd, Self::Hd, Self::Sd]
            .into_iter()
            .find(|q| q.reduces(width, height, Some(bitrate)) && q.limits().2 * 1250 <= rate)
    }
}

#[derive(Clone, Copy, Default, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DownloadQuality {
    #[default]
    Original,
    FullHd,
    Hd,
}

impl DownloadQuality {
    pub(crate) fn stream(self) -> Option<StreamQuality> {
        match self {
            Self::Original => None,
            Self::FullHd => Some(StreamQuality::FullHd),
            Self::Hd => Some(StreamQuality::Hd),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ConversionProfile {
    Limit(StreamQuality),
    DirectStream { stereo: bool },
}

/// Track IDs come from the chosen source. None audio selects its server default;
/// None subtitle requests no burn-in. Text sidecars remain separate in local playback.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ConversionOptions {
    pub profile: ConversionProfile,
    pub audio: Option<i64>,
    pub subtitle: Option<i64>,
}

fn number(v: &Value) -> Option<i64> {
    v.as_i64().or_else(|| v.as_str()?.parse().ok())
}

fn flag(v: &Value) -> bool {
    v == true || number(v) == Some(1) || v == "true"
}

fn plex_part(server: &Server, item: &str, source: &str) -> Result<(usize, Value, Value)> {
    let reply = server.get(&format!("library/metadata/{}", id(item)?))?;
    let [row] = rows(&reply["MediaContainer"], "Metadata") else {
        bail!("Missing Plex title")
    };
    let mut versions = rows(row, "Media")
        .iter()
        .enumerate()
        .filter_map(|(i, media)| {
            let [part] = rows(media, "Part") else {
                return None;
            };
            let same = media["id"] == source
                || number(&media["id"]).is_some_and(|n| n.to_string() == source);
            same.then(|| (i, media.clone(), part.clone()))
        });
    let first = versions
        .next()
        .context("Selected Plex copy is unavailable")?;
    ensure!(versions.next().is_none(), "Ambiguous Plex copy");
    Ok(first)
}

/// Cleanup must not block the UI or leak a URL in an error.
struct Cleanup(mpsc::Sender<()>);

impl Cleanup {
    fn new(server: &Server, method: Method, stop: String, ping: Option<String>) -> Result<Self> {
        let server = server.clone();
        let (tx, rx) = mpsc::channel();
        std::thread::Builder::new()
            .name("Encoding lifetime".into())
            .spawn(move || {
                let request = |method, path: &str| {
                    if let Ok(req) = server.request(method, path) {
                        let _ = send(req.timeout(Duration::from_secs(5)));
                    }
                };
                if let Some(path) = ping {
                    while rx.recv_timeout(Duration::from_secs(60))
                        == Err(mpsc::RecvTimeoutError::Timeout)
                    {
                        request(Method::GET, &path);
                    }
                } else {
                    let _ = rx.recv();
                }
                request(method, &stop);
            })?;
        Ok(Self(tx))
    }
}

impl Drop for Cleanup {
    fn drop(&mut self) {
        let _ = self.0.send(());
    }
}
