//! Android DirectParty: pinned TLS, one reserved guest, and Java readUTF/writeUTF frames.
use super::{Event, Report, Snapshot, relay::hex};
use anyhow::{Context, Result, ensure};
use ring::{
    digest::{SHA256, digest},
    rand::{SecureRandom, SystemRandom},
};
use rustls::{
    ClientConfig, ClientConnection, DigitallySignedStruct, ServerConfig, ServerConnection,
    SignatureScheme, StreamOwned,
    client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier},
    crypto::{
        WebPkiSupportedAlgorithms, ring::default_provider, verify_tls12_signature,
        verify_tls13_signature,
    },
    pki_types::{CertificateDer, PrivatePkcs8KeyDer, ServerName, UnixTime},
};
use socket2::{Domain, Protocol, Socket, Type};
use std::{
    io::{self, Read, Write},
    net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, TcpListener, TcpStream},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering::Relaxed},
        mpsc::{self, Receiver, SyncSender, TrySendError},
    },
    thread::{self, JoinHandle},
    time::{Duration, Instant, SystemTime},
};
use subtle::ConstantTimeEq;

const PORT: u16 = 48787;
const FRAME: usize = 8192;
const TIMEOUT: Duration = Duration::from_secs(4);
const RESUME: Duration = Duration::from_secs(60);
const RETRY: Duration = Duration::from_millis(750);
const LIFETIME: Duration = Duration::from_secs(8 * 3600);

pub(super) struct Direct {
    pub events: Receiver<Event>,
    reports: SyncSender<Report>,
    stop: Arc<AtomicBool>,
}

impl Drop for Direct {
    fn drop(&mut self) {
        self.stop.store(true, Relaxed);
    }
}

fn random_key() -> Result<String> {
    let mut key = [0; 16];
    SystemRandom::new()
        .fill(&mut key)
        .ok()
        .context("Could not create party key")?;
    Ok(hex(&key))
}

fn pin(cert: &CertificateDer<'_>) -> String {
    hex(&digest(&SHA256, cert.as_ref()).as_ref()[..16])
}

fn listen() -> io::Result<TcpListener> {
    let dual = (|| {
        let socket = Socket::new(Domain::IPV6, Type::STREAM, Some(Protocol::TCP))?;
        socket.set_only_v6(false)?;
        socket.bind(&SocketAddr::from((Ipv6Addr::UNSPECIFIED, PORT)).into())?;
        socket.listen(4)?;
        Ok::<_, io::Error>(socket)
    })();
    let listener = match dual {
        Ok(socket) => socket,
        Err(_) => {
            let socket = Socket::new(Domain::IPV4, Type::STREAM, Some(Protocol::TCP))?;
            socket.bind(&SocketAddr::from((Ipv4Addr::UNSPECIFIED, PORT)).into())?;
            socket.listen(4)?;
            socket
        }
    };
    listener.set_nonblocking(true)?;
    Ok(listener.into())
}

impl Direct {
    pub(super) fn start(link: Option<&str>) -> Result<(Self, String, Option<String>)> {
        let (out, events) = mpsc::sync_channel(16);
        let (reports, pending) = mpsc::sync_channel(1);
        let stop = Arc::new(AtomicBool::new(false));
        let worker_stop = stop.clone();
        let (code, share) = if let Some(link) = link {
            let (address, raw) = link
                .trim()
                .strip_prefix("shelfskip:")
                .and_then(|s| s.split_once('#'))
                .context("Check the direct invite")?;
            let code: String = raw
                .chars()
                .filter(|c| !c.is_whitespace() && *c != '-')
                .map(|c| c.to_ascii_lowercase())
                .collect();
            ensure!(
                code.len() == 64 && code.bytes().all(|b| b.is_ascii_hexdigit()),
                "Check the direct invite"
            );
            // Android shares IP literals. Avoid an uninterruptible DNS lookup on the guest worker.
            let address = SocketAddr::new(
                address
                    .parse()
                    .context("Use the host’s LAN or VPN IP address")?,
                PORT,
            );
            let credential = format!("{}{}", &code[32..], random_key()?);
            let provider = Arc::new(default_provider());
            let verifier = Pinned(
                code[..32].to_owned(),
                provider.signature_verification_algorithms,
            );
            let mut config = ClientConfig::builder_with_provider(provider)
                .with_safe_default_protocol_versions()?
                .dangerous()
                .with_custom_certificate_verifier(Arc::new(verifier))
                .with_no_client_auth();
            config.resumption = rustls::client::Resumption::disabled();
            config.enable_sni = false;
            let config = Arc::new(config);
            thread::Builder::new()
                .name("Shelfskip Direct Guest".into())
                .spawn(move || {
                    let code = join(address, &credential, &config, &out, &pending, &worker_stop);
                    let _ = out.send(Event::Ended(code));
                })?;
            (code, None)
        } else {
            let mut params = rcgen::CertificateParams::new(vec!["Shelfskip".into()])?;
            let now = SystemTime::now();
            params.not_before = now.into();
            params.not_after = (now + LIFETIME).into();
            let key = rcgen::KeyPair::generate()?;
            let cert = params.self_signed(&key)?;
            let secret = random_key()?;
            let code = format!("{}{secret}", pin(cert.der()));
            let config = ServerConfig::builder_with_provider(Arc::new(default_provider()))
                .with_safe_default_protocol_versions()?
                .with_no_client_auth()
                .with_single_cert(
                    vec![cert.der().clone()],
                    PrivatePkcs8KeyDer::from(key.serialize_der()).into(),
                )?;
            let listener = listen().context("Could not open direct party port 48787")?;
            let mut addresses: Vec<_> = if_addrs::get_if_addrs()
                .unwrap_or_default()
                .into_iter()
                .filter_map(|interface| match interface.ip() {
                    IpAddr::V4(ip)
                        if !ip.is_loopback() && !ip.is_link_local() && !ip.is_unspecified() =>
                    {
                        Some(ip)
                    }
                    _ => None,
                })
                .collect();
            addresses.sort_by_key(|ip| (!ip.is_private(), *ip));
            let address = addresses.first().copied().unwrap_or(Ipv4Addr::LOCALHOST);
            let share = format!("shelfskip:{address}#{code}");
            thread::Builder::new()
                .name("Shelfskip Direct Host".into())
                .spawn(move || {
                    host(listener, Arc::new(config), secret, &out, worker_stop);
                    let _ = out.send(Event::Ended(4000));
                })?;
            (code, Some(share))
        };
        Ok((
            Self {
                events,
                reports,
                stop,
            },
            code,
            share,
        ))
    }

    pub(super) fn report(&self, report: Report) -> Result<()> {
        match self.reports.try_send(report) {
            Ok(()) | Err(TrySendError::Full(_)) => Ok(()),
            Err(TrySendError::Disconnected(_)) => anyhow::bail!("Party disconnected"),
        }
    }

    pub(super) fn stopped(&self) -> bool {
        self.stop.load(Relaxed)
    }
}

#[derive(Debug)]
struct Pinned(String, WebPkiSupportedAlgorithms);

impl ServerCertVerifier for Pinned {
    fn verify_server_cert(
        &self,
        cert: &CertificateDer<'_>,
        _: &[CertificateDer<'_>],
        _: &ServerName<'_>,
        _: &[u8],
        _: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        if pin(cert) != self.0 {
            return Err(rustls::Error::InvalidCertificate(
                rustls::CertificateError::ApplicationVerificationFailure,
            ));
        }
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        sig: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls12_signature(message, cert, sig, &self.1)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        sig: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(message, cert, sig, &self.1)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.1.supported_schemes()
    }
}

// Set a budget for an entire frame or handshake, not a fresh timeout for each byte.
struct Wire(TcpStream, Instant);

impl Wire {
    fn new(stream: TcpStream) -> io::Result<Self> {
        stream.set_nonblocking(false)?;
        stream.set_nodelay(true)?;
        Ok(Self(stream, Instant::now() + TIMEOUT))
    }

    fn remaining(&self) -> io::Result<Duration> {
        self.1
            .checked_duration_since(Instant::now())
            .filter(|v| !v.is_zero())
            .ok_or(io::ErrorKind::TimedOut.into())
    }
}

impl Read for Wire {
    fn read(&mut self, data: &mut [u8]) -> io::Result<usize> {
        self.0.set_read_timeout(Some(self.remaining()?))?;
        self.0.read(data)
    }
}

impl Write for Wire {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        self.0.set_write_timeout(Some(self.remaining()?))?;
        self.0.write(data)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.0.flush()
    }
}

fn read_utf(wire: &mut impl Read, limit: usize) -> io::Result<String> {
    let mut size = [0; 2];
    wire.read_exact(&mut size)?;
    let size = usize::from(u16::from_be_bytes(size));
    if size > limit {
        return Err(io::ErrorKind::InvalidData.into());
    }
    let mut data = vec![0; size];
    wire.read_exact(&mut data)?;
    cesu8::from_java_cesu8(&data)
        .map(|s| s.into_owned())
        .map_err(|_| io::ErrorKind::InvalidData.into())
}

fn write_utf(wire: &mut impl Write, text: &str) -> io::Result<()> {
    let body = cesu8::to_java_cesu8(text);
    if body.len() > FRAME {
        return Err(io::ErrorKind::InvalidData.into());
    }
    let mut data = (body.len() as u16).to_be_bytes().to_vec();
    data.extend_from_slice(&body);
    wire.write_all(&data)?;
    wire.flush()
}

#[derive(Default)]
struct Seat {
    secret: Option<String>,
    connected: bool,
    until: Option<Instant>,
}

fn host(
    listener: TcpListener,
    config: Arc<ServerConfig>,
    secret: String,
    out: &SyncSender<Event>,
    stop: Arc<AtomicBool>,
) {
    let seat = Arc::new(Mutex::new(Seat::default()));
    let expiry = Instant::now() + LIFETIME;
    let mut peers: Vec<JoinHandle<()>> = vec![];
    if out.try_send(Event::Seat(0, vec![])).is_err() {
        return;
    }
    while !stop.load(Relaxed)
        && Instant::now() < expiry
        && seat
            .lock()
            .unwrap()
            .until
            .is_none_or(|end| Instant::now() < end)
    {
        peers.retain(|worker| !worker.is_finished());
        let stream = match listener.accept() {
            Ok((stream, _)) => stream,
            Err(e)
                if matches!(
                    e.kind(),
                    io::ErrorKind::Interrupted
                        | io::ErrorKind::ConnectionAborted
                        | io::ErrorKind::ConnectionReset
                ) =>
            {
                continue;
            }
            Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                thread::sleep(Duration::from_millis(30));
                continue;
            }
            Err(_) => break,
        };
        if peers.len() >= 3 {
            continue;
        }
        let (config, secret, out, stop, seat) = (
            config.clone(),
            secret.clone(),
            out.clone(),
            stop.clone(),
            seat.clone(),
        );
        if let Ok(peer) = thread::Builder::new()
            .name("Shelfskip Direct Peer".into())
            .spawn(move || {
                let _ = serve(stream, config, &secret, &out, &stop, &seat);
            })
        {
            peers.push(peer);
        }
    }
    stop.store(true, Relaxed);
    drop(listener);
    for peer in peers {
        let _ = peer.join();
    }
}

fn serve(
    stream: TcpStream,
    config: Arc<ServerConfig>,
    secret: &str,
    out: &SyncSender<Event>,
    stop: &AtomicBool,
    seat: &Mutex<Seat>,
) -> io::Result<()> {
    let tls = ServerConnection::new(config).map_err(io::Error::other)?;
    let mut wire = StreamOwned::new(tls, Wire::new(stream)?);
    let key = read_utf(&mut wire, 64)?;
    let result = if key.len() != 64
        || !key.bytes().all(|b| b.is_ascii_hexdigit())
        || !bool::from(key.as_bytes()[..32].ct_eq(secret.as_bytes()))
    {
        4001_i32
    } else {
        let mut seat = seat.lock().unwrap();
        if stop.load(Relaxed)
            || seat.connected
            || seat
                .secret
                .as_deref()
                .is_some_and(|s| !bool::from(s.as_bytes().ct_eq(&key.as_bytes()[32..])))
            || seat.until.is_some_and(|end| Instant::now() >= end)
        {
            4002
        } else {
            seat.secret = Some(key[32..].to_owned());
            seat.connected = true;
            seat.until = None;
            0
        }
    };
    wire.sock.1 = Instant::now() + TIMEOUT;
    if result != 0 {
        wire.write_all(&result.to_be_bytes())?;
        return wire.flush();
    }
    let served = (|| {
        wire.write_all(&result.to_be_bytes())?;
        wire.flush()?;
        loop {
            wire.sock.1 = Instant::now() + TIMEOUT;
            let message = read_utf(&mut wire, 512)?;
            if message == "leave" {
                stop.store(true, Relaxed);
                return Ok(());
            }
            if stop.load(Relaxed) {
                return Ok(());
            }
            let report: Report = serde_json::from_str(&message)?;
            let (reply, snapshot) = mpsc::sync_channel(1);
            out.try_send(Event::DirectReport(report, reply))
                .map_err(|_| io::ErrorKind::BrokenPipe)?;
            let snapshot = snapshot
                .recv_timeout(TIMEOUT)
                .map_err(|_| io::ErrorKind::TimedOut)?;
            wire.sock.1 = Instant::now() + TIMEOUT;
            write_utf(&mut wire, &serde_json::to_string(&snapshot)?)?;
            thread::sleep(Duration::from_millis(20));
        }
    })();
    if stop.load(Relaxed) {
        wire.sock.1 = Instant::now() + TIMEOUT;
        let _ = write_utf(&mut wire, "end");
    }
    let mut seat = seat.lock().unwrap();
    if out.try_send(Event::DirectOffline).is_err() {
        // Never let a saturated queue hide the guest's disconnect from the room clock.
        stop.store(true, Relaxed);
    }
    seat.connected = false;
    seat.until = Some(Instant::now() + RESUME);
    served
}

fn join(
    address: SocketAddr,
    credential: &str,
    config: &Arc<ClientConfig>,
    out: &SyncSender<Event>,
    pending: &Receiver<Report>,
    stop: &AtomicBool,
) -> u16 {
    let mut until = Instant::now() + Duration::from_secs(15);
    let mut admitted = false;
    while !stop.load(Relaxed) && Instant::now() < until {
        let mut received = false;
        let result = (|| -> io::Result<Option<u16>> {
            let left = until.saturating_duration_since(Instant::now());
            if left.is_zero() {
                return Ok(Some(0));
            }
            let stream = TcpStream::connect_timeout(&address, left.min(TIMEOUT))?;
            let conn =
                ClientConnection::new(config.clone(), ServerName::try_from("shelfskip").unwrap())
                    .map_err(io::Error::other)?;
            let mut wire = StreamOwned::new(conn, Wire::new(stream)?);
            wire.conn.complete_io(&mut wire.sock)?;
            if stop.load(Relaxed) {
                return Ok(Some(4000));
            }
            wire.sock.1 = Instant::now() + TIMEOUT;
            write_utf(&mut wire, credential)?;
            let mut status = [0; 4];
            wire.read_exact(&mut status)?;
            match i32::from_be_bytes(status) {
                0 => admitted = true,
                4002 if admitted => return Ok(None),
                4001 => return Ok(Some(4001)),
                4002 => return Ok(Some(4002)),
                _ => return Ok(Some(4000)),
            }
            let exchange = (|| {
                if stop.load(Relaxed) {
                    return Ok(Some(4000));
                }
                while pending.try_recv().is_ok() {}
                out.try_send(Event::Seat(1, vec![]))
                    .map_err(|_| io::ErrorKind::BrokenPipe)?;
                while !stop.load(Relaxed) {
                    let report = match pending.recv_timeout(Duration::from_millis(100)) {
                        Ok(report) => report,
                        Err(mpsc::RecvTimeoutError::Timeout) => continue,
                        Err(mpsc::RecvTimeoutError::Disconnected) => break,
                    };
                    wire.sock.1 = Instant::now() + TIMEOUT;
                    write_utf(&mut wire, &serde_json::to_string(&report)?)?;
                    let frame = read_utf(&mut wire, FRAME)?;
                    if frame == "end" {
                        return Ok(Some(4000));
                    }
                    let snapshot: Snapshot = serde_json::from_str(&frame)?;
                    out.try_send(Event::DirectSnapshot(snapshot))
                        .map_err(|_| io::ErrorKind::BrokenPipe)?;
                    received = true;
                }
                Ok::<_, io::Error>(Some(4000))
            })();
            if stop.load(Relaxed) {
                wire.sock.1 = Instant::now() + TIMEOUT;
                let _ = write_utf(&mut wire, "leave");
            }
            exchange
        })();
        if let Ok(Some(code)) = result {
            return code;
        }
        if let Err(ref e) = result
            && let Some(rustls::Error::InvalidCertificate(_)) =
                e.get_ref().and_then(|e| e.downcast_ref::<rustls::Error>())
        {
            return 4001;
        }
        if out.try_send(Event::Disconnected).is_err() {
            return 0;
        }
        if received {
            until = Instant::now() + RESUME;
        }
        thread::sleep(RETRY);
    }
    if stop.load(Relaxed) { 4000 } else { 0 }
}
