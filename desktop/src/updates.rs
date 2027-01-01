//! Manual release discovery. This client never receives media-server credentials.
use reqwest::{Url, blocking::Client, redirect::Policy};
use semver::Version;
use serde::Deserialize;
use serde_json::{Value, json};
use std::{io::Read, sync::mpsc, thread, time::Duration};

#[derive(Default)]
pub(crate) enum Check {
    #[default]
    Idle,
    Checking(mpsc::Receiver<Outcome>),
    Finished(Outcome),
}

pub(crate) enum Outcome {
    Current,
    Available(Version),
    Unreachable,
    Failed,
}

const SOURCE: Option<&str> = option_env!("SHELFSKIP_RELEASE_SOURCE");
const MAX_REPLY: usize = 4096;

impl Check {
    pub(crate) fn event(&self) -> Value {
        let status = match self {
            Self::Idle => None,
            Self::Checking(_) => Some("Checking…".to_owned()),
            Self::Finished(outcome) => Some(match outcome {
                Outcome::Current => "You’re up to date".to_owned(),
                Outcome::Available(version) => format!("Version {version} is available"),
                Outcome::Unreachable => {
                    "Couldn’t connect. Check your internet connection.".to_owned()
                }
                Outcome::Failed => "Couldn’t check for updates. Try again.".to_owned(),
            }),
        };
        json!({"event":"updates","available":Self::source().is_some(),"checking":matches!(self, Self::Checking(_)),"status":status})
    }

    fn source() -> Option<&'static str> {
        SOURCE.map(str::trim).filter(|source| !source.is_empty())
    }

    pub(crate) fn start(&mut self) {
        let Some(source) = Self::source() else { return };
        if matches!(self, Self::Checking(_)) {
            return;
        }
        let (tx, rx) = mpsc::channel();
        *self = if thread::Builder::new()
            .name("release-check".into())
            .spawn(move || {
                let _ = tx.send(check(source).unwrap_or(Outcome::Failed));
            })
            .is_ok()
        {
            Self::Checking(rx)
        } else {
            Self::Finished(Outcome::Failed)
        };
    }

    pub(crate) fn poll(&mut self) -> bool {
        let Self::Checking(rx) = self else {
            return false;
        };
        let outcome = match rx.try_recv() {
            Ok(outcome) => outcome,
            Err(mpsc::TryRecvError::Empty) => return false,
            Err(mpsc::TryRecvError::Disconnected) => Outcome::Failed,
        };
        *self = Self::Finished(outcome);
        true
    }
}

#[derive(Deserialize)]
struct Release {
    version: String,
}

fn check(source: &str) -> Option<Outcome> {
    let url = Url::parse(source).ok()?;
    let loopback = cfg!(debug_assertions)
        && url.scheme() == "http"
        && matches!(url.host_str(), Some("127.0.0.1" | "[::1]"));
    if (!loopback && url.scheme() != "https")
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return None;
    }
    let client = Client::builder()
        .user_agent(concat!("Shelfskip/", env!("CARGO_PKG_VERSION")))
        .redirect(Policy::none())
        .connect_timeout(Duration::from_secs(3))
        .timeout(Duration::from_secs(8))
        .build()
        .ok()?;
    let reply = match client.get(url).send() {
        Ok(reply) => reply,
        Err(error) if error.is_connect() => return Some(Outcome::Unreachable),
        Err(_) => return None,
    };
    if !reply.status().is_success() {
        return None;
    }
    let mut bytes = Vec::new();
    reply
        .take(MAX_REPLY as u64 + 1)
        .read_to_end(&mut bytes)
        .ok()?;
    if bytes.len() > MAX_REPLY {
        return None;
    }
    let release: Release = serde_json::from_slice(&bytes).ok()?;
    let latest = Version::parse(&release.version).ok()?;
    if !latest.pre.is_empty() {
        return None;
    }
    let installed = Version::parse(env!("CARGO_PKG_VERSION")).ok()?;
    Some(if latest.cmp_precedence(&installed).is_gt() {
        Outcome::Available(latest)
    } else {
        Outcome::Current
    })
}
