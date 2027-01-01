//! mpv/stream_cb.h. A handle has one immutable source. The HTTP thread owns the
//! response; cancellation never takes the reader lock or calls back into mpv.
use shelfskip_core::{LiveBuffer, Media, RequestError};
use std::{
    ffi::{CStr, c_char, c_int, c_void},
    io::{Cursor, Read},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering},
        mpsc::{self, Receiver, RecvTimeoutError},
    },
    time::{Duration, Instant},
};

type Ptr = *mut c_void;
/// How long an outage may last before playback stops: a server update and restart.
pub const OUTAGE: Duration = Duration::from_secs(15 * 60);
pub type Open = unsafe extern "C" fn(Ptr, *mut c_char, *mut Info) -> c_int;
#[repr(C)]
pub struct Info {
    cookie: Ptr,
    read: unsafe extern "C" fn(Ptr, *mut c_char, u64) -> i64,
    seek: Option<unsafe extern "C" fn(Ptr, i64) -> i64>,
    size: Option<unsafe extern "C" fn(Ptr) -> i64>,
    close: unsafe extern "C" fn(Ptr),
    cancel: unsafe extern "C" fn(Ptr),
}

pub struct Source {
    pub media: Media,
    pub parts: Vec<(u64, Media)>,
    pub edl: Vec<u8>,
    pub live: Option<Arc<LiveBuffer>>,
    pub live_start: AtomicU64,
    pub failed: Arc<AtomicBool>,
    pub closed: Arc<AtomicBool>,
    pub offline: Arc<AtomicBool>,
    pub http_failure: Arc<AtomicU16>,
    pub expected_size: Option<u64>,
    pub subs: Vec<std::sync::OnceLock<Vec<u8>>>,
    pub online: Mutex<Vec<Vec<u8>>>,
}

impl Source {
    pub fn video_url(&self) -> &'static str {
        if self.parts.is_empty() {
            "shelfskip://video"
        } else {
            "shelfskip://timeline"
        }
    }

    pub fn edl(parts: &[(u64, Media)]) -> Vec<u8> {
        if parts.is_empty() {
            return vec![];
        }
        use std::fmt::Write;
        // mpv treats edl:// as a filesystem source, which cannot open stream
        // callbacks. Serve the equivalent EDL text privately instead of turning
        // on load-unsafe-playlists. No server strings enter the manifest.
        let mut edl = String::from("# mpv EDL v0\n");
        for (i, (ms, _)) in parts.iter().enumerate() {
            writeln!(edl, "shelfskip://part/{i},0,{}.{:03}", ms / 1000, ms % 1000).unwrap();
        }
        edl.into_bytes()
    }
}

struct Cookie {
    reader: Mutex<Reader>,
    cancelled: AtomicBool,
    closed: Arc<AtomicBool>,
    failed: Arc<AtomicBool>,
    offline: Arc<AtomicBool>,
    http_failure: Arc<AtomicU16>,
    expected_size: Option<u64>,
}

enum Reader {
    Live(Arc<LiveBuffer>, u64),
    Video {
        media: Arc<Media>,
        total: u64,
        position: u64,
        range: Range,
        chunk: Cursor<Vec<u8>>,
    },
    Sub(Cursor<Vec<u8>>),
}

struct Range {
    queue: Receiver<Vec<u8>>,
    closed: Arc<AtomicBool>,
}

impl Drop for Range {
    fn drop(&mut self) {
        self.closed.store(true, Ordering::Release);
    }
}

impl Cookie {
    fn receive<T>(&self, rx: &Receiver<T>) -> Option<T> {
        while !self.cancelled.load(Ordering::Acquire) && !self.closed.load(Ordering::Acquire) {
            match rx.recv_timeout(Duration::from_millis(25)) {
                Ok(v) => return Some(v),
                Err(RecvTimeoutError::Timeout) => {}
                Err(_) => {
                    self.failed.store(true, Ordering::Release);
                    break;
                }
            }
        }
        None
    }

    /// `known` is the size from an earlier range of this same file. The first
    /// open still fails quickly; later ones wait for the server to return.
    fn connect(&self, media: Arc<Media>, position: u64, known: Option<u64>) -> Option<Reader> {
        let (tx, header) = mpsc::sync_channel(1);
        let (out, queue) = mpsc::sync_channel(16);
        let range = Range {
            queue,
            closed: Arc::new(false.into()),
        };
        let closed = range.closed.clone();
        let player_closed = self.closed.clone();
        let offline = self.offline.clone();
        let failure = self.http_failure.clone();
        let expected_size = self.expected_size;
        let source = media.clone();
        std::thread::Builder::new()
            .name("video range".into())
            .spawn(move || {
                let retry = source.network_original();
                let stopped =
                    || closed.load(Ordering::Acquire) || player_closed.load(Ordering::Acquire);
                let mut offset = position;
                let mut total = known;
                let mut waiting = Some(tx);
                let mut refused = None;
                let mut stalled = Instant::now();
                let mut backoff = Duration::from_millis(100);
                while !stopped() {
                    match source.playback_range(offset) {
                        Ok((size, mut response)) => {
                            if total.or(expected_size).is_some_and(|known| known != size) {
                                failure.store(412, Ordering::Release);
                                return;
                            }
                            total = Some(size);
                            if waiting.take().is_some_and(|tx| tx.send(size).is_err()) {
                                return;
                            }
                            while offset < size && !stopped() {
                                let mut bytes = vec![0; (size - offset).min(65536) as usize];
                                let Ok(n) = response.read(&mut bytes) else {
                                    break;
                                };
                                if n == 0 {
                                    break;
                                }
                                bytes.truncate(n);
                                offline.store(false, Ordering::Release);
                                refused = None;
                                if out.send(bytes).is_err() {
                                    return;
                                }
                                offset += n as u64;
                                stalled = Instant::now();
                                backoff = Duration::from_millis(100);
                            }
                            if offset == size {
                                return;
                            }
                        }
                        Err(error)
                            if retry
                                && error
                                    .downcast_ref::<RequestError>()
                                    .is_some_and(RequestError::transient) =>
                        {
                            refused = None;
                        }
                        // A server that is still starting can refuse a file it
                        // will serve once its libraries and sign-ins are ready.
                        Err(_)
                            if retry
                                && offline.load(Ordering::Acquire)
                                && refused.get_or_insert_with(Instant::now).elapsed()
                                    < Duration::from_secs(60) => {}
                        Err(error) => {
                            if !stopped()
                                && let Some(RequestError::Http(code)) = error.downcast_ref()
                            {
                                failure.store(*code, Ordering::Release);
                            }
                            return;
                        }
                    }
                    let limit = if total.is_some() {
                        OUTAGE
                    } else {
                        Duration::from_secs(12)
                    };
                    if !retry || stalled.elapsed() >= limit {
                        return;
                    }
                    if !stopped() && total.is_some() && stalled.elapsed() >= Duration::from_secs(1)
                    {
                        offline.store(true, Ordering::Release);
                    }
                    // No callback sleeps on a network socket. Drop the old range
                    // on seek or stop so it cannot resume into the new position.
                    std::thread::sleep(backoff);
                    backoff = (backoff * 2).min(Duration::from_secs(2));
                }
            })
            .ok()?;
        let total = self.receive(&header)?;
        Some(Reader::Video {
            media,
            total,
            position,
            range,
            chunk: Cursor::default(),
        })
    }
}

// SAFETY: Source stays boxed through mpv_terminate_destroy. On success mpv
// owns exactly one Cookie pointer until close; only cancel may run concurrently.
pub unsafe extern "C" fn open(data: Ptr, uri: *mut c_char, info: *mut Info) -> c_int {
    let source = unsafe { &*data.cast::<Source>() };
    let name = unsafe { CStr::from_ptr(uri) }.to_bytes();
    let mut c = Box::new(Cookie {
        reader: Mutex::new(Reader::Sub(Cursor::default())),
        cancelled: false.into(),
        closed: source.closed.clone(),
        failed: source.failed.clone(),
        offline: source.offline.clone(),
        http_failure: source.http_failure.clone(),
        expected_size: source.expected_size,
    });
    let reader = if let Some(buffer) = &source.live {
        let target = if name == b"shelfskip://video" {
            Some(0)
        } else {
            name.strip_prefix(b"shelfskip://live/")
                .and_then(|s| std::str::from_utf8(s).ok()?.parse::<u64>().ok())
        };
        target.map(|at| {
            let (start, pos) = buffer.cursor(at);
            source.live_start.store(start, Ordering::Release);
            Reader::Live(buffer.clone(), pos)
        })
    } else if name == b"shelfskip://video" && source.parts.is_empty() {
        c.connect(Arc::new(source.media.clone()), 0, None)
    } else if name == b"shelfskip://timeline" && !source.edl.is_empty() {
        Some(Reader::Sub(Cursor::new(source.edl.clone())))
    } else if let Some(part) = name.strip_prefix(b"shelfskip://part/") {
        let reader = std::str::from_utf8(part)
            .ok()
            .and_then(|s| s.parse::<usize>().ok())
            .and_then(|i| source.parts.get(i))
            .and_then(|(_, media)| c.connect(Arc::new(media.clone()), 0, None));
        if reader.is_none() && !source.closed.load(Ordering::Acquire) {
            source.failed.store(true, Ordering::Release);
        }
        reader
    } else if let Some(id) = name.strip_prefix(b"shelfskip://online/") {
        std::str::from_utf8(id).ok().and_then(|s| s.parse::<usize>().ok())
            .and_then(|i| source.online.lock().ok()?.get(i).cloned())
            .map(|bytes| Reader::Sub(Cursor::new(bytes)))
    } else {
        name.strip_prefix(b"shelfskip://sub/")
            .and_then(|s| std::str::from_utf8(s).ok()?.parse::<usize>().ok())
            .and_then(|i| source.subs.get(i)?.get())
            .map(|b| Reader::Sub(Cursor::new(b.clone())))
    };
    let Some(reader) = reader else { return -13 };
    let live = source.media.live();
    c.reader = Mutex::new(reader);
    unsafe {
        info.write(Info {
            cookie: Box::into_raw(c).cast(),
            read,
            seek: (!live).then_some(seek),
            size: (!live).then_some(size),
            close,
            cancel,
        })
    };
    0
}

unsafe extern "C" fn read(ptr: Ptr, buf: *mut c_char, len: u64) -> i64 {
    if len == 0 {
        return 0;
    }
    if len > isize::MAX as u64 || buf.is_null() {
        return -1;
    }
    let c = unsafe { &*ptr.cast::<Cookie>() };
    let dest = unsafe { std::slice::from_raw_parts_mut(buf.cast::<u8>(), len as usize) };
    let Ok(mut reader) = c.reader.lock() else {
        return -1;
    };
    match &mut *reader {
        Reader::Live(buffer, position) => buffer
            .read(position, dest, &c.cancelled)
            .map_or(-1, |n| n as i64),
        Reader::Sub(bytes) => bytes.read(dest).map_or(-1, |n| n as i64),
        Reader::Video {
            total,
            position,
            range,
            chunk,
            ..
        } => {
            if position == total {
                return 0;
            }
            if chunk.position() >= chunk.get_ref().len() as u64 {
                let Some(bytes) = c.receive(&range.queue) else {
                    return -1;
                };
                *chunk = Cursor::new(bytes);
            }
            let n = dest.len().min((*total - *position) as usize);
            let Ok(n) = chunk.read(&mut dest[..n]) else {
                return -1;
            };
            *position += n as u64;
            n as i64
        }
    }
}

unsafe extern "C" fn seek(ptr: Ptr, offset: i64) -> i64 {
    let Ok(start) = u64::try_from(offset) else {
        return -1;
    };
    let c = unsafe { &*ptr.cast::<Cookie>() };
    let Ok(mut reader) = c.reader.lock() else {
        return -1;
    };
    match &mut *reader {
        Reader::Live(..) => return -1,
        Reader::Sub(bytes) => bytes.set_position(start),
        Reader::Video {
            media,
            total,
            position,
            ..
        } => {
            if start > *total {
                return -1;
            }
            if start == *total {
                *position = start;
                return offset;
            }
            if start != *position {
                let Some(next) = c.connect(media.clone(), start, Some(*total)) else {
                    return -1;
                };
                if !matches!(&next,Reader::Video{total:n,..} if n==total) {
                    c.failed.store(true, Ordering::Release);
                    return -1;
                }
                *reader = next;
            }
        }
    }
    offset
}

unsafe extern "C" fn size(ptr: Ptr) -> i64 {
    let c = unsafe { &*ptr.cast::<Cookie>() };
    let Ok(reader) = c.reader.lock() else {
        return -1;
    };
    match &*reader {
        Reader::Live(..) => -1,
        Reader::Sub(s) => s.get_ref().len() as i64,
        Reader::Video { total, .. } => *total as i64,
    }
}
unsafe extern "C" fn cancel(ptr: Ptr) {
    unsafe { &*ptr.cast::<Cookie>() }
        .cancelled
        .store(true, Ordering::Release)
}
unsafe extern "C" fn close(ptr: Ptr) {
    drop(unsafe { Box::from_raw(ptr.cast::<Cookie>()) })
}
