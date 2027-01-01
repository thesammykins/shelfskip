use crate::profiles::{LibraryKey, Provider};
use anyhow::{Context, Result, ensure};
use reqwest::{
    Method, Url,
    blocking::{Client, RequestBuilder, Response},
    header::{ACCEPT, HeaderMap, HeaderValue},
    redirect::Policy,
};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    fmt::Debug,
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::{Arc, Mutex, OnceLock, atomic::AtomicU64},
    time::{Duration, Instant},
};
use uuid::Uuid;

pub(crate) const REQUEST_TIMEOUT: Duration = Duration::from_secs(30);

pub fn atomic_write(path: &Path, bytes: &[u8]) -> Result<()> {
    let dir = path.parent().context("Missing storage folder")?;
    std::fs::create_dir_all(dir)?;
    let mut file = tempfile::NamedTempFile::new_in(dir)?;
    file.write_all(bytes)?;
    file.as_file().sync_all()?;
    file.persist(path)?;
    Ok(())
}

#[derive(Clone)]
pub struct Device {
    pub(crate) http: Client,
    pub(crate) id: String,
    pub(crate) jellyfin_identity: crate::syncplay::Identity,
    pub(crate) storage: PathBuf,
}

impl Device {
    pub fn open(dir: &Path) -> Result<Self> {
        let path = dir.join("device");
        let id = match std::fs::read_to_string(&path) {
            Ok(value) => Uuid::parse_str(value.trim())?.to_string(),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                let id = Uuid::new_v4().to_string();
                atomic_write(&path, id.as_bytes())?;
                id
            }
            Err(e) => return Err(e.into()),
        };
        let http = Client::builder()
            .user_agent("Shelfskip/0.1")
            .redirect(Policy::none())
            .connect_timeout(Duration::from_secs(10))
            .timeout(REQUEST_TIMEOUT)
            .build()?;
        Ok(Self {
            http,
            id,
            jellyfin_identity: Default::default(),
            storage: dir.to_owned(),
        })
    }

    /// Set the short hostname and application version before sign-in or restore.
    /// Neither field is persisted or used to key the installation or viewer.
    pub fn with_jellyfin_identity(mut self, name: &str, version: &str) -> Result<Self> {
        self.jellyfin_identity =
            crate::syncplay::Identity::new(name, version).map_err(anyhow::Error::from_boxed)?;
        Ok(self)
    }

    pub fn id(&self) -> &str {
        &self.id
    }

    pub(crate) fn headers(&self, provider: Provider, token: Option<&str>) -> Result<HeaderMap> {
        let mut headers = HeaderMap::new();
        headers.insert(ACCEPT, HeaderValue::from_static("application/json"));
        match provider {
            Provider::Plex => {
                headers.insert("x-plex-product", HeaderValue::from_static("Shelfskip"));
                headers.insert("x-plex-client-identifier", self.id.parse()?);
                if let Some(t) = token {
                    ensure!(
                        !t.is_empty() && !t.contains(['"', ',', '\\']),
                        "Invalid sign-in response"
                    );
                    let mut secret = HeaderValue::from_str(t)?;
                    secret.set_sensitive(true);
                    headers.insert("x-plex-token", secret);
                }
            }
            Provider::Jellyfin => headers.extend(
                self.jellyfin_identity
                    .headers(&self.id, token)
                    .map_err(anyhow::Error::from_boxed)?,
            ),
        }
        Ok(headers)
    }

    pub fn restore(&self, bytes: &[u8]) -> Result<Server> {
        let saved: Credentials = serde_json::from_slice(bytes)?;
        ensure!(saved.device == self.id, "Sign in on this device");
        Server::connect(self.clone(), saved)
    }
}

#[derive(Clone, Serialize, Deserialize)]
pub(crate) struct Credentials {
    pub provider: Provider,
    pub name: String,
    pub machine: String,
    pub viewer: String,
    pub device: String,
    pub base: String,
    pub token: String,
    pub account: String,
    pub plex: Option<crate::plex::Account>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub plex_owned: Option<bool>,
}

#[derive(Clone)]
pub struct Server {
    pub(crate) device: Device,
    pub(crate) auth: Credentials,
    pub(crate) base: Url,
    pub(crate) plex_watched: Arc<OnceLock<crate::PlexCompletion>>,
    pub(crate) first_libraries: Arc<Mutex<Option<(Instant, crate::Page)>>>,
    pub(crate) progress_revision: Arc<AtomicU64>,
    pub(crate) show_logos: Arc<crate::cache::ShowLogos>,
    pub(crate) library_lookups: Arc<crate::library::LibraryLookups>,
    headers: HeaderMap,
}

impl Debug for Server {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Server")
            .field("provider", &self.auth.provider)
            .finish_non_exhaustive()
    }
}

pub(crate) fn address(raw: &str, allow_local: bool) -> Result<Url> {
    let url = Url::parse(&format!("{}/", raw.trim().trim_end_matches('/')))
        .context("Enter a full server URL")?;
    ensure!(
        url.username().is_empty()
            && url.password().is_none()
            && url.host().is_some()
            && url.query().is_none()
            && url.fragment().is_none(),
        "Enter a server address without credentials, query or fragment"
    );
    let private = match url
        .host_str()
        .and_then(|h| h.trim_matches(['[', ']']).parse::<std::net::IpAddr>().ok())
    {
        Some(std::net::IpAddr::V4(ip)) => ip.is_private() || ip.is_loopback(),
        Some(std::net::IpAddr::V6(ip)) => ip.is_unique_local() || ip.is_loopback(),
        _ => false,
    };
    ensure!(
        url.scheme() == "https" || (allow_local && url.scheme() == "http" && private),
        "Use HTTPS, or explicitly allow HTTP for a private IP address"
    );
    Ok(url)
}

pub(crate) fn id(s: &str) -> Result<&str> {
    ensure!(
        !s.is_empty()
            && s.len() <= 512
            && s.bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"_-".contains(&c)),
        "Invalid server identifier"
    );
    Ok(s)
}
pub(crate) fn text<'a>(value: &'a Value, key: &str) -> Result<&'a str> {
    value[key]
        .as_str()
        .filter(|s| !s.is_empty())
        .with_context(|| format!("Server did not return {key}"))
}
pub(crate) fn rows<'a>(value: &'a Value, key: &str) -> &'a [Value] {
    value[key].as_array().map(Vec::as_slice).unwrap_or_default()
}

/// Hosts can decide whether to retry or relink without parsing text or receiving a URL.
#[derive(Debug)]
pub enum RequestError {
    Unavailable,
    TimedOut,
    Http(u16),
    LinkRequired,
    ViewerChanged,
}

impl std::error::Error for RequestError {}

impl RequestError {
    pub fn transient(&self) -> bool {
        matches!(
            self,
            Self::Unavailable | Self::TimedOut | Self::Http(408 | 429 | 500..=599)
        )
    }
}

impl std::fmt::Display for RequestError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Unavailable => {
                f.write_str("Server unavailable. Check the address and connection.")
            }
            Self::TimedOut => f.write_str("The server request timed out"),
            Self::LinkRequired => f.write_str("Link this device to Plex again"),
            Self::ViewerChanged => f.write_str("Plex returned a different viewer"),
            Self::Http(401 | 498) => f.write_str("Sign-in rejected or expired. Sign in again."),
            Self::Http(403) => f.write_str("The server denied access"),
            Self::Http(404) => f.write_str("Not found on this server"),
            Self::Http(300..=399) => {
                f.write_str("Use the final server address. Redirects are disabled.")
            }
            Self::Http(status) => write!(f, "Server returned HTTP {status}"),
        }
    }
}

pub(crate) fn response(request: RequestBuilder) -> Result<Response> {
    request
        .send()
        .map_err(|e| e.without_url())
        .context(RequestError::Unavailable)
}

pub(crate) fn send(request: RequestBuilder) -> Result<Response> {
    let reply = response(request)?;
    ensure!(
        reply.status().is_success(),
        RequestError::Http(reply.status().as_u16())
    );
    Ok(reply)
}

pub(crate) fn json(request: RequestBuilder) -> Result<Value> {
    read_json(send(request)?, 24 * 1024 * 1024)
}

pub(crate) fn read_json(reply: Response, limit: u64) -> Result<Value> {
    // A streaming JSON reader asks reqwest to wait on the socket for every byte.
    let mut bytes = Vec::new();
    reply
        .take(limit + 1)
        .read_to_end(&mut bytes)
        .context(RequestError::Unavailable)?;
    ensure!(bytes.len() as u64 <= limit, "Server reply too large");
    serde_json::from_slice(&bytes).context("Invalid server reply")
}

impl Server {
    pub(crate) fn connect(device: Device, auth: Credentials) -> Result<Self> {
        let base = address(&auth.base, auth.provider == Provider::Jellyfin)?;
        id(&auth.machine)?;
        id(&auth.viewer)?;
        id(&auth.account)?;
        ensure!(
            (auth.provider == Provider::Plex) == auth.plex.is_some(),
            "Wrong account type"
        );
        ensure!(
            auth.provider == Provider::Plex || auth.account == auth.viewer,
            "Wrong Jellyfin account"
        );
        let headers = device.headers(auth.provider, Some(&auth.token))?;
        Ok(Self {
            device,
            auth,
            base,
            plex_watched: Arc::default(),
            first_libraries: Arc::default(),
            progress_revision: Arc::default(),
            show_logos: Arc::default(),
            library_lookups: Arc::default(),
            headers,
        })
    }
    /// Called only by the operating system credential store.
    pub fn credentials(&self) -> Result<Vec<u8>> {
        Ok(serde_json::to_vec(&self.auth)?)
    }
    pub fn provider(&self) -> Provider {
        self.auth.provider
    }
    pub fn name(&self) -> &str {
        &self.auth.name
    }
    pub fn scope(&self) -> String {
        let key = format!(
            "{}:{}:{}",
            self.auth.account, self.auth.machine, self.auth.viewer
        );
        format!("{:?}/{}", self.provider(), crate::cache::hash(&key))
    }
    pub fn library_key(&self, library: &str) -> LibraryKey {
        LibraryKey {
            provider: self.provider(),
            account: self.auth.account.clone(),
            server: self.auth.machine.clone(),
            library: library.to_string(),
        }
    }
    pub(crate) fn request(&self, method: Method, path: &str) -> Result<RequestBuilder> {
        self.request_with(&self.device.http, method, path)
    }

    pub(crate) fn request_with(
        &self,
        client: &Client,
        method: Method,
        path: &str,
    ) -> Result<RequestBuilder> {
        let url = self.base.join(path)?;
        ensure!(
            url.origin() == self.base.origin() && url.path().starts_with(self.base.path()),
            "Unexpected media location"
        );
        Ok(client.request(method, url).headers(self.headers.clone()))
    }
    pub(crate) fn get(&self, path: &str) -> Result<Value> {
        json(self.request(Method::GET, path)?)
    }
}
