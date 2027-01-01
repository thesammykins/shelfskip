//! Exercise the real transfer worker, range reader and offline file through a loopback server.
use anyhow::Result;
use shelfskip_core::{CopyState, Device, Downloads, Journal, State, Transfers};
use std::{
    collections::BTreeSet,
    fs,
    io::{self, Read},
    path::PathBuf,
    thread,
    time::{Duration, Instant},
};

fn main() -> Result<()> {
    let url = std::env::args().nth(1).unwrap();
    let root = PathBuf::from(std::env::args().nth(2).unwrap());
    let server = Device::open(&root)?.password(&url, true, "viewer", "fixture")?;
    let item = server.details("film", Some("movies"))?.item;
    let mut run = 0;
    let mut store = Downloads::new(&server, &root);
    let mut worker = Transfers::start(store.clone())?;
    let mut key = String::new();
    for (step, line) in io::stdin().lines().enumerate() {
        let op = line?;
        match op.as_str() {
            "reset" => {
                run += 1;
                store = Downloads::new(&server, &root.join(run.to_string()));
                worker = Transfers::start(store.clone())?;
                key.clear();
            }
            "limit" => {
                let limit = Some(97116);
                let limited = store.plan(&item, None, limit)?;
                let unlimited = store.plan(&item, None, None)?;
                let declined = worker.queue(unlimited, 1, limit).is_err();
                println!(
                    "{}:{}:{declined}:{}",
                    limited.fits,
                    limited.limited,
                    store.list()?.len()
                );
                continue;
            }
            "folders" => {
                let data = root.join(run.to_string());
                let old = data.join("old folder");
                let new = data.join("new folder");
                fs::create_dir_all(&old)?;
                fs::create_dir_all(&new)?;
                let before = store.list()?.len();
                let stale = store.plan(&item, None, None)?;
                let index = data.join("downloads").join(server.scope()).join(&key);
                let nested = index.join("Shelfskip-8faedb80-23c4-4c63-ab71-903fbe074346");
                fs::create_dir(&nested)?;
                fs::write(nested.join("video"), b"another copy")?;
                let selected = (key.clone(), store.list()?.remove(0).generation);
                assert!(store.remove_ready(&[selected]).is_err());
                assert_eq!(fs::read(nested.join("video"))?, b"another copy");
                fs::remove_dir_all(nested)?;
                assert!(Downloads::set_folder(&data, Some(&index)).is_err());
                Downloads::set_folder(&data, Some(&old))?;
                assert!(worker.queue(stale, 1, None).is_err());
                Downloads::set_folder(&data, Some(&new))?;
                assert_eq!(Downloads::folder(&data)?, Some(new.canonicalize()?));
                fs::remove_dir(&new)?;
                assert!(store.plan(&item, None, None).is_err());
                assert_eq!(store.list()?.len(), before);
                assert!(store.open(&key, None).is_ok());
                Downloads::set_folder(&data, None)?;
            }
            "oversized-batch" => {
                let collection = server.details("collection", Some("movies"))?.item;
                let plan = store.plan(&collection, None, None)?;
                let rejected = worker.queue(plan, 2, None).is_err();
                println!("{rejected}:{}", store.list()?.len());
                continue;
            }
            "chapters" => {
                let play = store.open(&key, None)?;
                println!("{}", serde_json::to_string(&play.chapters)?);
                continue;
            }
            "metadata" => {
                let details = server.details("film", Some("movies"))?;
                println!("{}", serde_json::to_string(&details.chapters)?);
                continue;
            }
            "cut" | "overlap" | "remove-active" | "pause-active" => {
                let plan = store.plan(&item, None, None)?;
                key = worker.queue(plan, 1, None)?.remove(0);
                let deadline = Instant::now() + Duration::from_secs(2);
                while store.list()?[0].bytes < 65539 && Instant::now() < deadline {
                    thread::sleep(Duration::from_millis(1));
                }
                if op == "overlap" {
                    drop(worker);
                    worker = Transfers::start(store.clone())?;
                } else if op == "remove-active" {
                    store.remove(&key, &store.list()?[0].generation)?;
                }
                if op == "pause-active" {
                    worker.pause(&key, true)?;
                } else {
                    // The fixture holds the first response open until the next worker has started.
                    println!("release");
                }
            }
            "inspect" => {
                // Two open windows reading the queue must see the same idle state.
                let read = || -> Result<_> {
                    let mut states = BTreeSet::new();
                    for _ in 0..32 {
                        states.insert(format!("{:?}", store.list()?[0].state));
                    }
                    Ok(states)
                };
                let (first, second) = thread::scope(|scope| {
                    let other = scope.spawn(read);
                    (read(), other.join().unwrap())
                });
                let mut states = first?;
                states.extend(second?);
                println!("{}", states.into_iter().collect::<Vec<_>>().join(","));
                continue;
            }
            "restart" => {
                drop(worker);
                worker = Transfers::start(store.clone())?;
            }
            "untrusted" | "verified" => {
                drop(worker);
                let index = root
                    .join(run.to_string())
                    .join("downloads")
                    .join(server.scope())
                    .join(&key);
                // Seed failed-writeback state only after the prior writer has
                // stopped. The libc fault proof exercises the actual sync error.
                let writer = fs::File::open(index.join("started"))?;
                writer.lock()?;
                let part = index.join("video.part");
                let mut bytes = fs::read(&part)?;
                if op == "untrusted" {
                    bytes[0] = b'X';
                    fs::write(index.join("video-unsynced"), b"")?;
                } else {
                    let verified = bytes.len() as u64;
                    bytes.extend_from_slice(b"unverified tail");
                    fs::write(index.join("video-unsynced"), verified.to_le_bytes())?;
                }
                fs::write(&part, bytes)?;
                fs::write(index.join("paused"), b"")?;
                drop(writer);
                worker = Transfers::start(store.clone())?;
                worker.pause(&key, false)?;
            }
            "remove" => store.remove(&key, &store.list()?[0].generation)?,
            "bulk" => {
                let row = store.list()?.remove(0);
                let selected = (key.clone(), row.generation);
                let result = store.remove_ready(&[selected.clone(), selected]);
                assert_eq!(result.ok(), (row.state == CopyState::Ready).then_some(1));
            }
            "partial" => {
                let data = root.join(run.to_string());
                let folder = data.join(format!("external-{step}"));
                fs::create_dir_all(&folder)?;
                Downloads::set_folder(&data, Some(&folder))?;
                let mut keys = vec![];
                for id in ["first", "second"] {
                    let extra = server.details(id, Some("movies"))?.item;
                    let plan = store.plan(&extra, None, None)?;
                    let id = worker.queue(plan, 1, None)?.remove(0);
                    let deadline = Instant::now() + Duration::from_secs(2);
                    loop {
                        if let Some(row) = store
                            .list()?
                            .into_iter()
                            .find(|r| r.key == id && r.state == CopyState::Ready)
                        {
                            keys.push((id, row.generation));
                            break;
                        }
                        assert!(Instant::now() < deadline);
                        thread::sleep(Duration::from_millis(1));
                    }
                }
                Downloads::set_folder(&data, None)?;
                let playing = store.open(&keys[0].0, None)?;
                let mut journal = Journal::new(&data);
                journal.checkpoint(&playing, State::Started, 0, false)?;
                journal.checkpoint(&playing, State::Stopped, 112233, false)?;
                let failed = fs::read_dir(&folder)?.next().unwrap()?.path();
                fs::create_dir(failed.join("sub-63"))?;
                fs::write(failed.join("keep"), b"not a subtitle")?;
                let error = store.remove_ready(&keys).unwrap_err();
                assert!(error.to_string().contains("Failed: 1"));
                assert_eq!(store.list()?.len(), 1);
                assert_eq!(fs::read_dir(&folder)?.count(), 1);
                fs::remove_dir(failed.join("sub-63"))?;
                fs::write(failed.join("sub-63"), b"subtitle")?;
                drop(worker);
                worker = Transfers::start(store.clone())?;
                let deadline = Instant::now() + Duration::from_secs(2);
                while (failed.join("video").exists() || failed.join("sub-63").exists())
                    && Instant::now() < deadline
                {
                    thread::sleep(Duration::from_millis(1));
                }
                assert!(!failed.join("video").exists());
                assert!(!failed.join("sub-63").exists());
                assert_eq!(fs::read(failed.join("keep"))?, b"not a subtitle");
                assert!(
                    Journal::new(&data)
                        .pending(&server)?
                        .iter()
                        .any(|r| r.item() == "first")
                );
            }
            "stale" => {
                let generation = store.list()?.remove(0).generation;
                // The nested copy was removed, then the app crashed before rmdir.
                let data = root.join(run.to_string());
                let index = data.join("downloads").join(server.scope()).join(&key);
                let nested = index.join("Shelfskip-8faedb80-23c4-4c63-ab71-903fbe074346");
                fs::create_dir(&nested)?;
                fs::write(
                    data.join("download-folder.json"),
                    serde_json::to_vec(&index.canonicalize()?)?,
                )?;
                drop(worker);
                worker = Transfers::start(store.clone())?;
                assert_eq!(store.remove_ready(&[(key.clone(), generation.clone())])?, 1);
                assert!(!index.exists());
                assert_eq!(Downloads::folder(&data)?, None);
                let plan = store.plan(&item, None, None)?;
                key = worker.queue(plan, 1, None)?.remove(0);
                let deadline = Instant::now() + Duration::from_secs(2);
                while !store
                    .list()?
                    .iter()
                    .any(|row| row.state == CopyState::Ready)
                    && Instant::now() < deadline
                {
                    thread::sleep(Duration::from_millis(1));
                }
                assert!(store.remove(&key, &generation).is_err());
                assert!(store.remove_ready(&[(key.clone(), generation)]).is_err());
            }
            "pause" => worker.pause(&key, true)?,
            "retry" | "bad-range" | "outage" => worker.pause(&key, false)?,
            _ => unreachable!(),
        }
        let deadline = Instant::now() + Duration::from_secs(2);
        let row = loop {
            let failed = worker.failures.try_recv().is_ok();
            let row = store.list()?.pop();
            if op == "bulk"
                || row
                    .as_ref()
                    .is_none_or(|r| matches!(r.state, CopyState::Paused | CopyState::Ready))
                || failed
                || Instant::now() >= deadline
            {
                break row;
            }
            thread::sleep(Duration::from_millis(1));
        };
        let mut data = Vec::new();
        let mut dimensions = None;
        if let Ok(play) = store.open(&key, None) {
            dimensions = play.source_dimensions();
            play.media.range(0)?.1.read_to_end(&mut data)?;
        }
        let (state, bytes) =
            row.map_or(("Empty".into(), 0), |r| (format!("{:?}", r.state), r.bytes));
        println!(
            "{state}:{bytes}:{}:{}:{}",
            data.len(),
            data.iter().map(|b| u64::from(*b)).sum::<u64>(),
            dimensions.map_or_else(String::new, |[w, h]| format!("{w}x{h}"))
        );
    }
    Ok(())
}
