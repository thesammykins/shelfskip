use std::{
    collections::VecDeque,
    fs::File,
    io::{self, Read, Seek, SeekFrom, Write},
    path::Path,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc::{self, RecvTimeoutError, Sender, SyncSender},
    },
    thread,
    time::{Duration, Instant},
};

const MIN_BYTES: u64 = 16 * 1024 * 1024;
const MAX_BYTES: u64 = 512 * 1024 * 1024;
const WINDOW_MS: u64 = 600_000;
const BLOCK: usize = 32 * 1024;
const CHECK: Duration = Duration::from_millis(25);

/// The ingest thread never owns the tuner lease. Neither the player nor its
/// read callback waits for disk I/O when cancelled.
pub struct LiveBuffer {
    requests: Sender<Request>,
    closed: AtomicBool,
    failed: AtomicBool,
    index: Mutex<Index>,
}

#[derive(Default)]
struct Index {
    edge: u64,
    marks: VecDeque<(u64, u64)>,
}

enum Request {
    Write(Vec<u8>, u64),
    Read(u64, usize, SyncSender<Option<Vec<u8>>>),
    Close,
}

struct Ring {
    file: File,
    capacity: u64,
    written: u64,
}

impl LiveBuffer {
    pub(crate) fn open(
        input: impl FnOnce() -> anyhow::Result<Box<dyn Read + Send>> + Send + 'static,
        cache: &Path,
    ) -> io::Result<Arc<Self>> {
        let cache = cache.to_owned();
        let (requests, queue) = mpsc::channel();
        let (opened, ready) = mpsc::sync_channel(1);
        let (saved, ack) = mpsc::sync_channel(1);
        let buffer = Arc::new(Self {
            requests,
            closed: AtomicBool::new(false),
            failed: AtomicBool::new(false),
            index: Mutex::default(),
        });
        let disk = buffer.clone();
        thread::Builder::new()
            .name("live disk".into())
            .spawn(move || {
                let mut ring = match Ring::open(&cache) {
                    Ok(ring) if opened.send(Ok(())).is_ok() => ring,
                    Ok(_) => return,
                    Err(error) => {
                        let _ = opened.send(Err(error));
                        return;
                    }
                };
                let result = (|| -> io::Result<()> {
                    let mut read = None;
                    while !disk.closed.load(Ordering::Acquire) {
                        match queue.recv() {
                            Ok(Request::Write(bytes, ms)) => {
                                let start = ring.written;
                                ring.append(&bytes)?;
                                let oldest = ring.written.saturating_sub(ring.capacity);
                                disk.index.lock().unwrap().append(ms, start, oldest);
                                let _ = saved.send(());
                            }
                            Ok(Request::Read(pos, len, reply)) => read = Some((pos, len, reply)),
                            Ok(Request::Close) | Err(_) => break,
                        }
                        if read.as_ref().is_some_and(|(pos, _, _)| *pos < ring.written)
                            && let Some((pos, len, reply)) = read.take()
                        {
                            let first = disk.index.lock().unwrap().marks.front().map_or(0, |m| m.1);
                            let _ = reply.send(if pos < first {
                                None
                            } else {
                                Some(ring.read(pos, len)?)
                            });
                        }
                    }
                    Ok(())
                })();
                if result.is_err() {
                    disk.fail();
                }
            })?;
        match ready.recv_timeout(Duration::from_millis(250)) {
            Ok(Ok(())) => (),
            Ok(Err(error)) => return Err(error),
            Err(error) => {
                buffer.close();
                return Err(io::Error::other(error));
            }
        }
        let ingest = buffer.clone();
        if let Err(error) = thread::Builder::new()
            .name("live ingest".into())
            .spawn(move || {
                let result = (|| -> anyhow::Result<()> {
                    let mut input = input()?;
                    let mut first = None;
                    while !ingest.closed.load(Ordering::Acquire) {
                        let mut bytes = vec![0; BLOCK];
                        let count = input.read(&mut bytes)?;
                        anyhow::ensure!(count != 0, "Live signal lost");
                        bytes.truncate(count);
                        let now = Instant::now();
                        let ms = now.duration_since(*first.get_or_insert(now)).as_millis() as u64;
                        ingest.requests.send(Request::Write(bytes, ms))?;
                        // At most one video block in flight, even if the disk stalls.
                        loop {
                            match ack.recv_timeout(CHECK) {
                                Ok(()) => break,
                                Err(RecvTimeoutError::Timeout)
                                    if !ingest.closed.load(Ordering::Acquire) =>
                                {
                                    ()
                                }
                                Err(_) => return Ok(()),
                            }
                        }
                    }
                    Ok(())
                })();
                if result.is_err() && !ingest.closed.load(Ordering::Acquire) {
                    ingest.fail();
                }
            })
        {
            buffer.close();
            return Err(error);
        }
        Ok(buffer)
    }

    pub fn read(
        &self,
        position: &mut u64,
        dest: &mut [u8],
        cancelled: &AtomicBool,
    ) -> io::Result<usize> {
        let (reply, bytes) = mpsc::sync_channel(1);
        let closed = || self.closed.load(Ordering::Acquire) || cancelled.load(Ordering::Acquire);
        if !closed()
            && self
                .requests
                .send(Request::Read(*position, dest.len().min(BLOCK), reply))
                .is_ok()
        {
            while !closed() {
                match bytes.recv_timeout(CHECK) {
                    Ok(Some(bytes)) => {
                        dest[..bytes.len()].copy_from_slice(&bytes);
                        *position += bytes.len() as u64;
                        return Ok(bytes.len());
                    }
                    Ok(None) => return Err(io::Error::other("Outside the live window")),
                    Err(RecvTimeoutError::Timeout) => (),
                    Err(RecvTimeoutError::Disconnected) => break,
                }
            }
        }
        Err(io::Error::other("Live buffer closed"))
    }

    pub fn failed(&self) -> bool {
        self.failed.load(Ordering::Acquire)
    }

    /// All times are relative to the first bytes of this tune.
    pub fn window(&self) -> Option<(u64, u64)> {
        let index = self.index.lock().unwrap();
        Some((index.marks.front()?.0, index.edge))
    }

    pub fn cursor(&self, target: u64) -> (u64, u64) {
        let index = self.index.lock().unwrap();
        index
            .marks
            .iter()
            .rev()
            .find(|m| m.0 <= target)
            .or_else(|| index.marks.front())
            .copied()
            .unwrap_or((0, 0))
    }

    fn fail(&self) {
        self.failed.store(true, Ordering::Release);
        self.close();
    }

    pub fn close(&self) {
        if !self.closed.swap(true, Ordering::AcqRel) {
            let _ = self.requests.send(Request::Close);
        }
    }
}

impl Ring {
    fn open(cache: &Path) -> io::Result<Self> {
        let capacity = (fs2::available_space(cache)? / 4).min(MAX_BYTES);
        if capacity < MIN_BYTES {
            return Err(io::Error::other("Not enough space for live rewind"));
        }
        Ok(Self {
            // Anonymous on Unix, delete-on-close on Windows.
            file: tempfile::tempfile_in(cache)?,
            capacity,
            written: 0,
        })
    }

    fn append(&mut self, bytes: &[u8]) -> io::Result<()> {
        let offset = self.written % self.capacity;
        let split = bytes.len().min((self.capacity - offset) as usize);
        self.file.seek(SeekFrom::Start(offset))?;
        self.file.write_all(&bytes[..split])?;
        if split < bytes.len() {
            self.file.seek(SeekFrom::Start(0))?;
            self.file.write_all(&bytes[split..])?;
        }
        self.written += bytes.len() as u64;
        Ok(())
    }

    fn read(&mut self, position: u64, len: usize) -> io::Result<Vec<u8>> {
        let offset = position % self.capacity;
        let len = (self.written - position)
            .min(self.capacity - offset)
            .min(len as u64) as usize;
        let mut bytes = vec![0; len];
        self.file.seek(SeekFrom::Start(offset))?;
        self.file.read_exact(&mut bytes)?;
        Ok(bytes)
    }
}

impl Index {
    fn append(&mut self, ms: u64, start: u64, oldest: u64) {
        while self
            .marks
            .front()
            .is_some_and(|&(at, pos)| pos < oldest || at < ms.saturating_sub(WINDOW_MS))
        {
            self.marks.pop_front();
        }
        if self.marks.back().is_none_or(|&(at, _)| ms - at >= 250) {
            self.marks.push_back((ms, start));
        }
        self.edge = ms;
    }
}
