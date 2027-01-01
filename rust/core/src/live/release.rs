use super::*;
use fs2::FileExt;
use serde::{Deserialize, Serialize};
use std::{
    fs::{self, File, OpenOptions},
    path::PathBuf,
};

pub(super) const CALL: Duration = Duration::from_secs(2);
const WAITING: &str =
    "Still trying to release the previous channel. Check your connection and try again.";

#[derive(Deserialize, Serialize)]
pub(super) enum Hold {
    Plex {
        channel: String,
        consumer: Uuid,
    },
    Jellyfin {
        device: Uuid,
        item: Uuid,
        source: String,
        session: String,
        live: String,
        stopping: bool,
    },
}

impl Hold {
    fn set_stopping(&mut self, value: bool) {
        if let Self::Jellyfin { stopping, .. } = self {
            *stopping = value;
        }
    }

    pub(super) fn playing(&self) -> Value {
        let Self::Jellyfin {
            item,
            source,
            session,
            live,
            ..
        } = self
        else {
            unreachable!()
        };
        json!({"ItemId":item,"MediaSourceId":source,"PlaySessionId":session,"LiveStreamId":live,"PlayMethod":"DirectStream","CanSeek":false})
    }
}

pub(super) struct Lease {
    server: Server,
    path: PathBuf,
    lock: Option<File>,
    current: Option<Hold>,
    durable: bool,
}

impl Server {
    fn tuner_path(&self) -> PathBuf {
        self.device
            .storage
            .join("tuners")
            .join(self.scope())
            .join("hold.json")
    }

    /// Recover only this signed-in viewer's abandoned tune, without blocking startup.
    pub fn recover_tuner(&self) -> Result<mpsc::Sender<()>> {
        let path = self.tuner_path();
        let (keep, viewer) = mpsc::channel();
        let server = self.clone();
        thread::Builder::new()
            .name("tuner recovery".into())
            .spawn(move || {
                let mut delay = CALL;
                loop {
                    let failed = path.exists()
                        && match Lease::try_open(&server) {
                            Ok(Some(lease)) => !matches!(lease.recover(), Ok(false)),
                            Ok(None) => false,
                            Err(_) => true,
                        };
                    if viewer.recv_timeout(delay) == Err(mpsc::RecvTimeoutError::Disconnected) {
                        break;
                    }
                    delay = if failed {
                        (delay * 2).min(Duration::from_secs(30))
                    } else {
                        CALL
                    };
                }
            })?;
        Ok(keep)
    }

    /// Give an already signalled tune time to stop without waiting on its video reader.
    pub fn await_tuner_release(&self) {
        let path = self.tuner_path();
        let start = Instant::now();
        while path.exists() && start.elapsed() < CALL {
            thread::sleep(Duration::from_millis(25));
        }
    }

    pub(super) fn tuner_viewer(&self, tune: Uuid) -> Result<Self> {
        let mut device = self.device.clone();
        device.id = format!("{}-{tune}", device.id);
        let mut auth = self.auth.clone();
        auth.device = device.id.clone();
        Server::connect(device, auth)
    }

    pub(super) fn tuner_session(&self, viewer: &Self, item: Uuid) -> Result<Option<Value>> {
        let device = viewer.device.id();
        let reply = json(
            self.request(Method::GET, "Sessions")?
                .query(&[("deviceId", device)])
                .timeout(CALL),
        )?;
        let rows = reply.as_array().context("Invalid tuner session list")?;
        let user = self.auth.viewer.replace('-', "");
        // Only Sessions/Viewing sets this marker. Jellyfin can recreate the same
        // device and session ID after a restart when a delayed progress POST arrives.
        Ok(rows
            .iter()
            .find(|row| {
                row["DeviceId"] == device
                    && row["UserId"]
                        .as_str()
                        .is_some_and(|id| id.replace('-', "").eq_ignore_ascii_case(&user))
                    && row["NowViewingItem"]["Id"]
                        .as_str()
                        .and_then(|id| Uuid::parse_str(id).ok())
                        == Some(item)
            })
            .cloned())
    }
}

impl Lease {
    fn try_open(server: &Server) -> Result<Option<Self>> {
        let path = server.tuner_path();
        fs::create_dir_all(path.parent().context("Missing tuner folder")?)?;
        let lock = OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .open(path.with_extension("lock"))?;
        match FileExt::try_lock_exclusive(&lock) {
            Ok(()) => Ok(Some(Self {
                server: server.clone(),
                path,
                lock: Some(lock),
                current: None,
                durable: false,
            })),
            Err(e) if e.kind() == fs2::lock_contended_error().kind() => Ok(None),
            Err(e) => Err(e.into()),
        }
    }

    pub(super) fn acquire(server: &Server) -> Result<(Self, bool)> {
        let start = Instant::now();
        while start.elapsed() < Duration::from_secs(6) {
            if let Some(lease) = Self::try_open(server)? {
                let uncertain = lease.recover().context(WAITING)?;
                return Ok((lease, uncertain));
            }
            thread::sleep(Duration::from_millis(50));
        }
        anyhow::bail!(WAITING)
    }

    pub(super) fn record(&mut self, hold: Hold) -> Result<()> {
        let saved = self.persist(&hold);
        self.durable = saved.is_ok();
        self.current = Some(hold);
        saved
    }

    fn persist(&self, hold: &Hold) -> Result<()> {
        atomic_write(&self.path, &serde_json::to_vec(hold)?)
    }

    fn recover(&self) -> Result<bool> {
        match fs::read(&self.path) {
            Ok(bytes) => self.release(&mut serde_json::from_slice(&bytes)?, true),
            Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(false),
            Err(e) => Err(e.into()),
        }
    }

    // True when we reached Jellyfin but cannot safely repeat a stop. Leave the
    // record until the session disappears or a new Open succeeds on this server.
    fn release(&self, hold: &mut Hold, durable: bool) -> Result<bool> {
        let body = matches!(hold, Hold::Jellyfin { .. }).then(|| hold.playing());
        match hold {
            Hold::Plex { channel, consumer } => {
                ensure!(
                    self.server.provider() == Provider::Plex,
                    "Wrong tuner provider"
                );
                ensure!(plex_channel_key(channel), "Invalid Plex channel ID");
                let reply = response(
                    self.server
                        .request(
                            Method::DELETE,
                            &format!("media/grabbers/operations/{channel}-{consumer}"),
                        )?
                        .timeout(CALL),
                )?;
                ensure!(
                    reply.status().is_success() || reply.status().as_u16() == 404,
                    RequestError::Http(reply.status().as_u16())
                );
            }
            Hold::Jellyfin {
                device,
                item,
                live,
                stopping,
                ..
            } => {
                ensure!(
                    self.server.provider() == Provider::Jellyfin,
                    "Wrong tuner provider"
                );
                let viewer = self.server.tuner_viewer(*device)?;
                if let Some(own) = self.server.tuner_session(&viewer, *item)? {
                    let reported = own["PlayState"]["LiveStreamId"]
                        .as_str()
                        .filter(|id| !id.is_empty());
                    ensure!(
                        reported.is_none() || reported == Some(live),
                        "Jellyfin tuner session changed"
                    );
                    if *stopping {
                        return Ok(true);
                    }
                    let body = body.unwrap();
                    if reported.is_none() {
                        // Open allocated a place even if its first Playing report failed.
                        send(
                            viewer
                                .request(Method::POST, "Sessions/Playing")?
                                .timeout(CALL)
                                .json(&body),
                        )?;
                    }
                    // Mark before sending; a lost reply must never recreate a stopped session.
                    let request = viewer
                        .request(Method::POST, "Sessions/Playing/Stopped")?
                        .timeout(CALL)
                        .json(&body);
                    hold.set_stopping(true);
                    if durable {
                        self.persist(hold)?;
                    }
                    if let Err(error) = send(request) {
                        let refused = matches!(
                            error.downcast_ref::<RequestError>(),
                            Some(RequestError::Http(401 | 403))
                        );
                        let unsent = error
                            .downcast_ref::<reqwest::Error>()
                            .is_some_and(reqwest::Error::is_connect);
                        if refused || unsent {
                            hold.set_stopping(false);
                            if durable {
                                self.persist(hold)?;
                            }
                        }
                        return Err(error);
                    }
                }
            }
        }
        match fs::remove_file(&self.path) {
            Ok(()) => Ok(false),
            Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(false),
            Err(e) => Err(e.into()),
        }
    }
}

impl Drop for Lease {
    fn drop(&mut self) {
        let Some(mut hold) = self.current.take() else {
            return;
        };
        if !matches!(self.release(&mut hold, self.durable), Ok(false))
            && !self.durable
            && let Some(lock) = self.lock.take()
        {
            // The disk failed after Open. Keep the only known hold and the lock even
            // without a journal, so retuning cannot discard it in this process.
            let rescue = Self {
                server: self.server.clone(),
                path: self.path.clone(),
                lock: Some(lock),
                current: None,
                durable: false,
            };
            thread::spawn(move || {
                for _ in 0..150 {
                    thread::sleep(CALL);
                    if rescue.persist(&hold).is_ok()
                        || matches!(rescue.release(&mut hold, false), Ok(false))
                    {
                        return;
                    }
                }
            });
        }
    }
}
