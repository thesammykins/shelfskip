use anyhow::{Context, Result, ensure};
use serde_json::{Value, json};
use shelfskip_core::{
    Artwork, ArtworkPolicy, Browse, Image as Loaded, Item, Kind, Query, RequestError, SavedArtwork,
    Server, artwork_width,
};
use std::{
    collections::{HashMap, VecDeque},
    hash::{DefaultHasher, Hash, Hasher},
    path::PathBuf,
    sync::{Arc, mpsc},
    thread,
    time::Duration,
};

struct Image {
    policy: ArtworkPolicy,
    id: String,
    wide: bool,
    width: u32,
    height: u32,
    item: Option<Box<Item>>,
    guide: bool,
}

impl Image {
    fn art(&self) -> Artwork<'_> {
        let id = &self.id;
        let item = self.item.as_deref();
        if id.starts_with("logo:") {
            Artwork::Logo(item.expect("validated logo"))
        } else if let Some(person) = id.strip_prefix("portrait:") {
            Artwork::Portrait(person)
        } else if let Some(chapter) = id.strip_prefix("chapter:") {
            let mut parts = chapter.split(':');
            Artwork::Chapter {
                id: parts.next().expect("validated item"),
                index: parts
                    .next()
                    .expect("validated index")
                    .parse()
                    .expect("validated index"),
                revision: parts.next().expect("validated revision"),
            }
        } else if self.wide {
            Artwork::Backdrop { id, item }
        } else {
            Artwork::Poster { id, item }
        }
    }
}

fn revision(key: &str) -> String {
    let mut hash = DefaultHasher::new();
    key.hash(&mut hash);
    format!("{:016x}", hash.finish())
}

pub(super) fn guide_id(item: &Item) -> String {
    format!(
        "guide:{}",
        revision(&format!("{}:{:?}", item.id, item.backdrop_revision))
    )
}

fn logo_id(id: &str, revision: Option<&str>) -> String {
    let mut hash = DefaultHasher::new();
    revision.hash(&mut hash);
    format!("logo:{:016x}:{id}", hash.finish())
}

/// Keep server-relative artwork paths private. Only previously returned
/// item ids can resolve a logo, including an episode's series fallback.
pub(super) fn publish(value: &mut Value) {
    match value {
        Value::Object(fields) if fields.contains_key("logo") => {
            for field in ["poster_revision", "backdrop_revision"] {
                if let Some(key) = fields.get_mut(field)
                    && let Some(raw) = key.as_str()
                {
                    *key = json!(revision(raw));
                }
            }
            let Some(id) = fields.get("id").and_then(Value::as_str) else {
                return;
            };
            let revision = fields["logo"].as_str();
            if revision.is_some()
                || matches!(
                    fields.get("kind").and_then(Value::as_str),
                    Some("Season" | "Episode")
                )
            {
                let (prefix, id) = id.strip_prefix("b:").map_or(("", id), |id| ("b:", id));
                let key = logo_id(id, revision);
                fields.insert("logo".into(), json!(format!("{prefix}{key}")));
            }
        }
        Value::Object(fields) => fields.values_mut().for_each(publish),
        Value::Array(items) => items.iter_mut().for_each(publish),
        _ => {}
    }
}

type ImageResult = (String, Result<Option<Loaded>>);

pub(super) struct Images {
    server: Server,
    pub cache: PathBuf,
    pub choice: SavedArtwork,
    pub home: bool,
    pub unmetered: bool,
    libraries: Vec<Item>,
    guide: HashMap<String, Item>,
    pass: Option<Arc<()>>,
    queue: VecDeque<(String, Image)>,
    active: HashMap<String, Vec<Value>>,
    ready: VecDeque<Value>,
    tx: mpsc::Sender<ImageResult>,
    rx: mpsc::Receiver<ImageResult>,
    running: usize,
}

impl Images {
    pub fn new(server: Server, cache: PathBuf) -> Self {
        let (tx, rx) = mpsc::channel();
        Self {
            cache,
            server,
            choice: SavedArtwork::Library,
            home: false,
            unmetered: false,
            libraries: vec![],
            guide: HashMap::new(),
            pass: None,
            queue: Default::default(),
            active: Default::default(),
            ready: Default::default(),
            tx,
            rx,
            running: 0,
        }
    }

    pub fn libraries(&mut self, libraries: &[Item]) {
        self.libraries = libraries.to_vec();
        self.prefetch();
    }

    pub fn guide(&mut self, programmes: &[shelfskip_core::Programme]) {
        self.guide = programmes
            .iter()
            .filter_map(|p| p.artwork())
            .map(|item| (guide_id(&item), item))
            .collect();
    }

    pub fn stop_prefetch(&mut self) {
        self.pass = None;
    }

    pub fn prefetch(&mut self) {
        if !self.unmetered || self.choice != SavedArtwork::Library || self.libraries.is_empty() {
            self.stop_prefetch();
            return;
        }
        if self.pass.is_some() {
            return;
        }
        let token = Arc::new(());
        let current = Arc::downgrade(&token);
        self.pass = Some(token);
        let server = self.server.clone();
        let cache = self.cache.clone();
        let libraries = self.libraries.clone();
        let policy = ArtworkPolicy::new(&cache, self.choice, false, true);
        thread::spawn(move || {
            // One page and one image at a time per viewer. Give Home a head start.
            thread::sleep(Duration::from_secs(20));
            let active = || current.strong_count() != 0 && policy.has_room(&cache);
            let stamp = cache.join(server.scope()).join("art.saved");
            if std::fs::read(&stamp).is_ok_and(|bytes| bytes == policy.stamp())
                && stamp
                    .metadata()
                    .and_then(|m| m.modified())
                    .ok()
                    .and_then(|t| t.elapsed().ok())
                    .is_some_and(|age| age < Duration::from_secs(86400))
            {
                return;
            }
            let mut failures = 0;
            for library in libraries {
                let mut query = Query::new(Browse::Children(Box::new(library)));
                loop {
                    if !active() {
                        return;
                    }
                    let Ok(page) = server.browse(&query) else {
                        return;
                    };
                    for item in &page.items {
                        if !matches!(item.kind, Kind::Movie | Kind::Series) {
                            continue;
                        }
                        let poster = item.poster.as_deref().unwrap_or(&item.id);
                        for (art, w, h) in [
                            (
                                Artwork::Poster {
                                    id: poster,
                                    item: Some(item),
                                },
                                368,
                                552,
                            ),
                            (Artwork::Logo(item), 720, 224),
                            (
                                Artwork::Backdrop {
                                    id: &item.id,
                                    item: Some(item),
                                },
                                1920,
                                1080,
                            ),
                        ] {
                            if !active() {
                                return;
                            }
                            if matches!(art, Artwork::Logo(_)) && item.logo.is_none() {
                                continue;
                            }
                            match server.load_image(&cache, art, w, h, policy) {
                                Ok(Some(Loaded::Transient(..))) => return,
                                Ok(_) => (),
                                Err(e) => match e.downcast_ref::<RequestError>() {
                                    Some(RequestError::Http(404)) => (),
                                    Some(
                                        RequestError::Unavailable | RequestError::Http(500..=599),
                                    ) if failures < 2 => failures += 1,
                                    _ => return,
                                },
                            }
                        }
                    }
                    let Some(next) = page.next else { break };
                    if next <= query.offset || page.items.is_empty() {
                        return;
                    }
                    query.offset = next;
                }
            }
            if failures == 0 && active() {
                let _ = shelfskip_core::atomic_write(&stamp, &policy.stamp());
            }
        });
    }

    pub fn cancel_pending(&mut self) {
        self.ready.clear();
        for (key, _) in self.queue.drain(..) {
            self.active.remove(&key);
        }
        for requests in self.active.values_mut() {
            requests.clear()
        }
    }

    pub fn request(&mut self, m: &Value, items: &HashMap<String, Item>) -> Result<()> {
        let id = super::field(m, "id")?;
        let wide = m["wide"] == true;
        ensure!(
            id.len() <= 1024
                && id
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"-_./:".contains(&b)),
            "Invalid artwork identifier"
        );
        let logo = id.starts_with("logo:");
        let item = if id.starts_with("guide:") {
            ensure!(wide, "Guide artwork requires a landscape request");
            Some(self.guide.get(id).context("Select a programme first")?)
        } else if let Some(chapter) = id.strip_prefix("chapter:") {
            let mut parts = chapter.split(':');
            let owner = parts.next().context("Missing chapter item")?;
            let index = parts.next().context("Missing chapter index")?;
            let revision = parts.next().context("Missing chapter revision")?;
            ensure!(
                parts.next().is_none() && index.parse::<usize>().is_ok() && !revision.is_empty(),
                "Invalid chapter picture"
            );
            Some(items.get(owner).context("Select a title first")?)
        } else if logo {
            let item = items
                .get(id.rsplit(':').next().unwrap_or_default())
                .context("Select a title first")?;
            ensure!(
                id == logo_id(&item.id, item.logo.as_deref()),
                "Title artwork changed"
            );
            Some(item)
        } else if wide || id.starts_with("portrait:") {
            items.get(id)
        } else {
            let own = items.get(id);
            // The owner can be present as a partial row without the revision
            // supplied on a child. Don't lose that revision when siblings share a poster.
            own.filter(|item| item.poster.as_deref() == Some(id) && item.poster_revision.is_some())
                .or_else(|| {
                    items.values().find(|item| {
                        item.poster.as_deref() == Some(id) && item.poster_revision.is_some()
                    })
                })
                .or(own)
        };
        let pixels = |key: &str, default| -> Result<u32> {
            if m[key].is_null() {
                return Ok(default);
            }
            let value = m[key]
                .as_u64()
                .filter(|n| (1..=65536).contains(n))
                .context("Invalid artwork size")?;
            Ok(value as u32)
        };
        let width = pixels(
            "width",
            if wide {
                1080
            } else if logo {
                720
            } else {
                368
            },
        )?;
        let height = pixels(
            "height",
            if wide {
                540
            } else if logo {
                224
            } else {
                552
            },
        )?;
        let image = Image {
            policy: ArtworkPolicy::new(&self.cache, self.choice, self.home, false),
            id: if id.starts_with("guide:") {
                item.context("Select a programme first")?.id.clone()
            } else {
                id.into()
            },
            wide,
            width,
            height,
            item: item.cloned().map(Box::new),
            guide: id.starts_with("guide:"),
        };
        let key = self.server.image_cache_key(image.art(), width, height);
        // The same logo can belong to several episodes. Return each caller's own id.
        let reply = json!({"event":"art","request":m["request"],"id":id,"wide":wide,
            "bucket":artwork_width(wide,logo,width,height),"key":key});
        self.active
            .entry(key.clone())
            .or_insert_with(|| {
                self.queue.push_back((key, image));
                Vec::new()
            })
            .push(reply);
        self.pump();
        Ok(())
    }

    fn pump(&mut self) {
        while self.running < 6
            && let Some((key, image)) = self.queue.pop_front()
        {
            let server = self.server.clone();
            let cache = self.cache.clone();
            let tx = self.tx.clone();
            self.running += 1;
            thread::spawn(move || {
                let art = image.art();
                let mut result =
                    server.load_image(&cache, art, image.width, image.height, image.policy);
                // An episode without a backdrop may have used its series poster
                // last time. Reuse that fallback offline, never after access denial.
                if let Artwork::Backdrop { id, item } = art
                    && !image.guide
                    && let Err(error) = &result
                    && matches!(
                        error.downcast_ref(),
                        Some(RequestError::Unavailable | RequestError::Http(404 | 408 | 500..=599))
                    )
                {
                    let id = item.and_then(|i| i.poster.as_deref()).unwrap_or(id);
                    result = server.load_image(
                        &cache,
                        Artwork::Poster { id, item },
                        image.width,
                        image.height,
                        image.policy,
                    );
                }
                let _ = tx.send((key, result));
            });
        }
    }

    pub fn poll(&mut self) -> Option<Value> {
        for (key, result) in self.rx.try_iter() {
            self.running -= 1;
            if let Some(requests) = self.active.remove(&key) {
                let retryable = matches!(
                    result.as_ref().err().and_then(|e| e.downcast_ref()),
                    Some(RequestError::Unavailable | RequestError::Http(408 | 500..=599))
                );
                let (path, inline) = match result {
                    Ok(Some(Loaded::Saved(path))) => (Some(path), None),
                    Ok(Some(Loaded::Transient(bytes, _))) => (None, Some(Loaded::inline(&bytes))),
                    _ => (None, None),
                };
                for mut reply in requests {
                    reply["path"] = json!(path);
                    if let Some(data) = &inline {
                        reply["inline"] = json!(data);
                    }
                    reply["retryable"] = json!(retryable);
                    self.ready.push_back(reply);
                }
            }
        }
        self.pump();
        self.ready.pop_front()
    }
}
