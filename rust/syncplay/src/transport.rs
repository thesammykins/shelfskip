use crate::Result;
use chrono::{DateTime, Utc};
use reqwest::{
    blocking::Client,
    header::{HeaderMap, HeaderValue, AUTHORIZATION, USER_AGENT},
    redirect::Policy,
    Url,
};
use serde::Deserialize;
use serde_json::Value;
use std::{
    io::ErrorKind,
    net::TcpStream,
    time::{Duration, Instant},
};
use tungstenite::{client::IntoClientRequest, stream::MaybeTlsStream, Message, WebSocket};

const TIMEOUT: Duration = Duration::from_secs(8);

/// Public client metadata, independent of the install ID and saved credentials.
#[derive(Clone)]
pub struct Identity {
    name: String,
    version: String,
}

impl Default for Identity {
    fn default() -> Self {
        Self {
            name: if cfg!(target_os = "android") {
                "Android"
            } else {
                "Desktop"
            }
            .into(),
            version: "1".into(),
        }
    }
}

impl Identity {
    pub fn new(name: &str, version: &str) -> Result<Self> {
        if !(1..=63).contains(&name.len())
            || !name
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"-_".contains(&b))
            || !(1..=128).contains(&version.len())
            || !version
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b".-+".contains(&b))
        {
            return Err("Invalid Jellyfin client name or version".into());
        }
        Ok(Self {
            name: name.into(),
            version: version.into(),
        })
    }

    /// Use the same identity for public sign-in, authenticated calls and socket upgrades.
    pub fn headers(&self, device: &str, token: Option<&str>) -> Result<HeaderMap> {
        for field in [Some(device), token].into_iter().flatten() {
            if field.is_empty() || field.contains(['"', ',', '\\']) {
                return Err("Invalid Jellyfin session".into());
            }
        }
        let mut auth = format!(
            r#"MediaBrowser Client="Shelfskip", Device="{}", DeviceId="{device}", Version="{}""#,
            self.name, self.version
        );
        if let Some(t) = token {
            auth.push_str(&format!(r#", Token="{t}""#));
        }
        let mut value = HeaderValue::from_str(&auth)?;
        value.set_sensitive(true);
        let mut headers = HeaderMap::new();
        headers.insert(AUTHORIZATION, value);
        headers.insert(USER_AGENT, format!("Shelfskip/{}", self.version).parse()?);
        Ok(headers)
    }
}

pub(super) struct Transport {
    base: Url,
    headers: HeaderMap,
    http: Client,
}

impl Transport {
    pub fn new(base: &str, headers: HeaderMap) -> Result<Self> {
        let base = Url::parse(&format!("{}/", base.trim_end_matches('/')))?;
        if !matches!(base.scheme(), "http" | "https")
            || base.host().is_none()
            || !base.username().is_empty()
            || base.password().is_some()
            || base.query().is_some()
            || base.fragment().is_some()
        {
            return Err("Invalid Jellyfin address".into());
        }
        let http = Client::builder()
            .timeout(TIMEOUT)
            .redirect(Policy::none())
            .default_headers(headers.clone())
            .build()?;
        Ok(Self {
            base,
            headers,
            http,
        })
    }

    pub fn get<T: serde::de::DeserializeOwned>(&self, path: &str) -> Result<T> {
        let response = self
            .http
            .get(self.base.join(path)?)
            .send()?
            .error_for_status()?;
        if !response.status().is_success() {
            return Err("Unexpected Jellyfin redirect".into());
        }
        Ok(response.json()?)
    }

    pub fn post(&self, action: &str, body: Value) -> Result<()> {
        self.request(action, body).map(drop)
    }

    pub fn request(&self, action: &str, body: Value) -> Result<reqwest::blocking::Response> {
        let response = self
            .http
            .post(self.base.join(&format!("SyncPlay/{action}"))?)
            .json(&body)
            .send()?
            .error_for_status()?;
        if !response.status().is_success() {
            return Err("Unexpected Jellyfin redirect".into());
        }
        Ok(response)
    }

    pub fn clock(&self) -> Result<(DateTime<Utc>, u64)> {
        #[derive(Deserialize)]
        #[serde(rename_all = "PascalCase")]
        struct Times {
            request_reception_time: DateTime<Utc>,
            response_transmission_time: DateTime<Utc>,
        }
        let start = Instant::now();
        let times: Times = self.get("GetUtcTime")?;
        let processing =
            (times.response_transmission_time - times.request_reception_time).to_std()?;
        let latency = start.elapsed().saturating_sub(processing) / 2;
        Ok((
            times.response_transmission_time + latency,
            latency.as_millis() as u64,
        ))
    }

    pub fn connect(&self) -> Result<Socket> {
        let mut url = self.base.join("socket")?;
        url.set_scheme(if self.base.scheme() == "https" {
            "wss"
        } else {
            "ws"
        })
        .map_err(|_| "Invalid socket URL")?;
        let mut request = url.as_str().into_client_request()?;
        request.headers_mut().extend(self.headers.clone());
        let addresses = url.socket_addrs(|| None)?;
        let stream = addresses
            .iter()
            .find_map(|a| TcpStream::connect_timeout(a, TIMEOUT).ok())
            .ok_or("Cannot reach Jellyfin socket")?;
        stream.set_read_timeout(Some(TIMEOUT))?;
        stream.set_write_timeout(Some(TIMEOUT))?;
        let reader = stream.try_clone()?;
        // A single handshake: never forward the session to a redirect target.
        let (ws, _) = tungstenite::client_tls(request, stream)
            .map_err(|_| "Jellyfin socket handshake failed")?;
        reader.set_read_timeout(Some(Duration::from_millis(2)))?;
        Ok(Socket {
            ws,
            last_ping: Instant::now(),
            last_received: Instant::now(),
            interval: Duration::from_secs(20),
        })
    }
}

pub struct Socket {
    ws: WebSocket<MaybeTlsStream<TcpStream>>,
    last_ping: Instant,
    last_received: Instant,
    interval: Duration,
}

impl Socket {
    pub fn read(&mut self) -> Result<Option<Value>> {
        if self.last_received.elapsed() > self.interval * 3 {
            return Err("SyncPlay heartbeat lost".into());
        }
        if self.last_ping.elapsed() >= self.interval {
            self.ws.send(Message::Ping(Default::default()))?;
            self.keep_alive()?;
        }
        loop {
            let frame = match self.ws.read() {
                Err(tungstenite::Error::Io(e))
                    if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) =>
                {
                    return Ok(None)
                }
                other => other?,
            };
            self.last_received = Instant::now();
            match frame {
                Message::Close(_) => return Err("Jellyfin socket closed".into()),
                Message::Text(text) => {
                    let message: Value = serde_json::from_str(&text)?;
                    if message["MessageType"] != "ForceKeepAlive" {
                        return Ok(Some(message));
                    }
                    self.interval = Duration::from_secs(
                        (message["Data"].as_u64().unwrap_or(60) / 2).clamp(1, 20),
                    );
                    self.keep_alive()?;
                }
                _ => (),
            }
        }
    }

    fn keep_alive(&mut self) -> Result<()> {
        self.ws
            .send(Message::Text(r#"{"MessageType":"KeepAlive"}"#.into()))?;
        self.last_ping = Instant::now();
        Ok(())
    }
}
