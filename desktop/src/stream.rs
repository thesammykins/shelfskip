//! mpv/stream_cb.h. A handle has one immutable source. The HTTP thread owns the
//! response; cancellation never takes the reader lock or calls back into mpv.
use shelfskip_core::{Media, RequestError};
use std::{
    ffi::{CStr, c_char, c_int, c_void},
    io::{Cursor, Read},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc::{self, Receiver, RecvTimeoutError},
    },
    time::{Duration, Instant},
};

type Ptr = *mut c_void;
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
    pub failed: Arc<AtomicBool>,
    pub closed: Arc<AtomicBool>,
    pub subs: Vec<std::sync::OnceLock<Vec<u8>>>,
}

struct Cookie {
    reader: Mutex<Reader>,
    cancelled: AtomicBool,
    closed: Arc<AtomicBool>,
    failed: Arc<AtomicBool>,
}

enum Reader {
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

    fn connect(&self, media: Arc<Media>, position: u64) -> Option<Reader> {
        let (tx, header) = mpsc::sync_channel(1);
        let (out, queue) = mpsc::sync_channel(16);
        let range = Range {
            queue,
            closed: Arc::new(false.into()),
        };
        let closed = range.closed.clone();
        let player_closed = self.closed.clone();
        let source = media.clone();
        std::thread::Builder::new()
            .name("video range".into())
            .spawn(move || {
                let retry = source.network_original();
                let stopped =
                    || closed.load(Ordering::Acquire) || player_closed.load(Ordering::Acquire);
                let mut offset = position;
                let mut total = None;
                let mut stalled = Instant::now();
                let mut backoff = Duration::from_millis(100);
                while !stopped() {
                    match source.playback_range(offset) {
                        Ok((size, mut response)) => {
                            if let Some(previous) = total {
                                if previous != size {
                                    return;
                                }
                            } else {
                                total = Some(size);
                                if tx.send(size).is_err() {
                                    return;
                                }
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
                                    .is_some_and(RequestError::transient) => {}
                        Err(_) => return,
                    }
                    if !retry || stalled.elapsed() >= Duration::from_secs(12) {
                        return;
                    }
                    // No callback sleeps on a network socket. Drop the old range
                    // on seek or stop so it cannot resume into the new position.
                    std::thread::sleep(backoff);
                    backoff = (backoff * 2).min(Duration::from_millis(800));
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
    });
    let reader = if name == b"shelfskip://video" {
        c.connect(Arc::new(source.media.clone()), 0)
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
                let Some(next) = c.connect(media.clone(), start) else {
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
