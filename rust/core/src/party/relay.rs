//! Wire contract shared with Android RoomKeys and party-server/room.mjs.
//! No media client, cookie jar, redirects or bearer headers on this connection.
use anyhow::{Context, Result, ensure};
use base64::{Engine, engine::general_purpose::STANDARD};
use reqwest::Url;
use ring::{
    aead, hkdf, hmac,
    rand::{SecureRandom, SystemRandom},
};
use serde::{Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use std::{
    io::ErrorKind,
    net::TcpStream,
    sync::mpsc,
    time::{Duration, Instant},
};
use tungstenite::{Message, protocol::WebSocketConfig};

const SYMBOLS: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

pub(super) fn invite(input: Option<&str>) -> Result<String> {
    if let Some(text) = input {
        let code: String = text
            .chars()
            .filter(|c| !c.is_whitespace() && *c != '-')
            .map(|c| c.to_ascii_uppercase())
            .collect();
        ensure!(
            code.len() == 24 && code.bytes().all(|c| SYMBOLS.contains(&c)),
            "Invalid party invite"
        );
        return Ok(code);
    }
    let mut bytes = [0; 24];
    SystemRandom::new()
        .fill(&mut bytes)
        .ok()
        .context("Could not create invite")?;
    Ok(bytes
        .iter()
        .map(|b| SYMBOLS[(b & 31) as usize] as char)
        .collect())
}

fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write;
    let mut text = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        write!(text, "{byte:02x}").unwrap();
    }
    text
}

pub(super) struct Keys {
    seal: aead::LessSafeKey,
    open: aead::LessSafeKey,
    title: hmac::Key,
    pub locator: String,
}

impl Keys {
    pub fn new(code: &str, host: bool) -> Self {
        let key =
            hkdf::Salt::new(hkdf::HKDF_SHA256, b"shelfskip party v1").extract(code.as_bytes());
        let expand = |info: &[u8]| {
            let mut buf = [0; 32];
            key.expand(&[info], hkdf::HKDF_SHA256)
                .unwrap()
                .fill(&mut buf)
                .unwrap();
            buf
        };
        let cipher = |from_host| {
            let bytes = expand(if from_host {
                b"host to guest"
            } else {
                b"guest to host"
            });
            aead::LessSafeKey::new(aead::UnboundKey::new(&aead::AES_256_GCM, &bytes).unwrap())
        };
        Self {
            seal: cipher(host),
            open: cipher(!host),
            title: hmac::Key::new(hmac::HMAC_SHA256, &expand(b"title")),
            locator: hex(&expand(b"locator")[..16]),
        }
    }

    pub fn identity(&self, guid: &str) -> String {
        hex(hmac::sign(&self.title, guid.as_bytes()).as_ref())
    }

    pub fn seal(&self, seat: u32, value: &impl Serialize) -> Result<String> {
        let mut data = serde_json::to_vec(value)?;
        ensure!(data.len() < 4096, "Party message too long");
        data.resize((data.len() / 256 + 1) * 256, 0);
        let mut nonce = [0; 12];
        SystemRandom::new()
            .fill(&mut nonce)
            .ok()
            .context("Could not send party message")?;
        self.seal
            .seal_in_place_append_tag(
                aead::Nonce::assume_unique_for_key(nonce),
                aead::Aad::from(format!("seat:{seat}")),
                &mut data,
            )
            .ok()
            .context("Could not send party message")?;
        Ok(STANDARD.encode([&nonce[..], &data].concat()))
    }

    pub fn open<T: DeserializeOwned>(&self, seat: u32, frame: &str) -> Option<T> {
        let mut data = STANDARD.decode(frame).ok()?;
        if !(284..=4380).contains(&data.len()) || !(data.len() - 28).is_multiple_of(256) {
            return None;
        }
        let (iv, body) = data.split_at_mut(12);
        let value = self
            .open
            .open_in_place(
                aead::Nonce::try_assume_unique_for_key(iv).ok()?,
                aead::Aad::from(format!("seat:{seat}")),
                body,
            )
            .ok()?;
        serde_json::from_slice(&value[..value.iter().position(|b| *b == 0)?]).ok()
    }
}

pub(super) enum Event {
    Seat(u32, Vec<u32>),
    Message(Value),
    Disconnected,
    Ended(u16),
}

pub(super) struct Relay {
    pub events: mpsc::Receiver<Event>,
    pub send: mpsc::SyncSender<Value>,
}

impl Relay {
    pub fn start(endpoint: &str, host: bool, locator: String) -> Result<Self> {
        let url = Url::parse(endpoint)?;
        ensure!(
            url.host().is_some()
                && url.username().is_empty()
                && url.password().is_none()
                && url.query().is_none()
                && url.fragment().is_none()
                && url.path() == "/party"
                && (url.scheme() == "wss"
                    || (url.scheme() == "ws" && url.host_str() == Some("127.0.0.1"))),
            "Use a secure party server"
        );
        let (send, rx) = mpsc::sync_channel::<Value>(128);
        let (out, events) = mpsc::sync_channel(256);
        std::thread::Builder::new()
            .name("Shelfskip Party".into())
            .spawn(move || {
                let mut secret = None;
                let mut reserved_seat = None;
                let mut until = Instant::now() + Duration::from_secs(15);
                loop {
                    let mut connected = false;
                    let result = (|| -> Result<u16> {
                        let stream = url
                            .socket_addrs(|| None)?
                            .into_iter()
                            .find_map(|addr| {
                                TcpStream::connect_timeout(&addr, Duration::from_secs(4)).ok()
                            })
                            .context("Relay unreachable")?;
                        stream.set_read_timeout(Some(Duration::from_secs(5)))?;
                        stream.set_write_timeout(Some(Duration::from_secs(5)))?;
                        stream.set_nodelay(true)?;
                        let reader = stream.try_clone()?;
                        let config = WebSocketConfig::default()
                            .max_message_size(Some(8192))
                            .max_frame_size(Some(8192));
                        let (mut socket, _) = tungstenite::client_tls_with_config(
                            url.as_str(),
                            stream,
                            Some(config),
                            None,
                        )
                        .map_err(|_| anyhow::anyhow!("Party connection failed"))?;
                        reader.set_read_timeout(Some(Duration::from_millis(18)))?;
                        let op = if secret.is_some() {
                            "resume"
                        } else if host {
                            "create"
                        } else {
                            "join"
                        };
                        socket.send(Message::text(
                            json!({"op":op,"room":locator,"secret":secret}).to_string(),
                        ))?;
                        let mut last = Instant::now();
                        let mut ping = last;
                        while last.elapsed() < Duration::from_secs(5) {
                            loop {
                                match rx.try_recv() {
                                    Ok(msg) if connected => {
                                        socket.send(Message::text(msg.to_string()))?
                                    }
                                    Ok(_) => (),
                                    Err(mpsc::TryRecvError::Empty) => break,
                                    Err(mpsc::TryRecvError::Disconnected) => {
                                        let _ = socket.send(Message::text(r#"{"op":"leave"}"#));
                                        let _ = socket.close(None);
                                        return Ok(4000);
                                    }
                                }
                            }
                            if ping.elapsed() >= Duration::from_secs(1) {
                                socket.send(Message::text(r#"{"op":"ping"}"#))?;
                                ping = Instant::now();
                            }
                            match socket.read() {
                                Ok(Message::Text(raw)) => {
                                    let msg: Value = serde_json::from_str(&raw)?;
                                    last = Instant::now();
                                    if !connected {
                                        let seat: u32 =
                                            serde_json::from_value(msg["seat"].clone())?;
                                        let token = msg["secret"]
                                            .as_str()
                                            .context("Missing reservation")?;
                                        ensure!(
                                            host == (seat == 0)
                                                && reserved_seat.is_none_or(|s| s == seat)
                                                && token.len() == 64
                                                && token.bytes().all(|b| b.is_ascii_hexdigit()),
                                            "Invalid reservation"
                                        );
                                        let seats = if host {
                                            serde_json::from_value(msg["reserved"].clone())?
                                        } else {
                                            vec![]
                                        };
                                        reserved_seat = Some(seat);
                                        secret = Some(token.to_owned());
                                        connected = true;
                                        out.send(Event::Seat(seat, seats))?;
                                    } else if msg["pong"] != true {
                                        out.send(Event::Message(msg))?;
                                    }
                                }
                                Ok(Message::Close(reason)) => {
                                    let code = reason.map_or(0, |r| u16::from(r.code));
                                    if (4000..5000).contains(&code) {
                                        return Ok(code);
                                    }
                                    break;
                                }
                                Err(tungstenite::Error::Io(e))
                                    if matches!(
                                        e.kind(),
                                        ErrorKind::WouldBlock | ErrorKind::TimedOut
                                    ) => {}
                                Err(e) => return Err(e.into()),
                                _ => (),
                            }
                        }
                        anyhow::bail!("Relay connection lost")
                    })();
                    if let Ok(code) = result {
                        let _ = out.send(Event::Ended(code));
                        break;
                    }
                    if out.send(Event::Disconnected).is_err() {
                        break;
                    }
                    if connected {
                        // Keep the reservation but never replay queued controls after a gap.
                        until = Instant::now() + Duration::from_secs(60);
                    }
                    if Instant::now() >= until {
                        let _ = out.send(Event::Ended(0));
                        break;
                    }
                    std::thread::sleep(Duration::from_millis(500));
                }
            })?;
        Ok(Self { send, events })
    }
}
