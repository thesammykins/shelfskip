use anyhow::{Context, Result, ensure};
use serde_json::{Value, json};
use shelfskip_core::{Artwork, Item, RequestError, Server, artwork_width};
use std::{
    collections::{HashMap, VecDeque},
    hash::{DefaultHasher, Hash, Hasher},
    path::PathBuf,
    sync::mpsc,
    thread,
};

struct Image {
    id: String,
    wide: bool,
    width: u32,
    height: u32,
    item: Option<Box<Item>>,
}

impl Image {
    fn art(&self) -> Artwork<'_> {
        let id = &self.id;
        let item = self.item.as_deref();
        if id.starts_with("logo:") {
            Artwork::Logo(item.expect("validated logo"))
        } else if let Some(person) = id.strip_prefix("portrait:") {
            Artwork::Portrait(person)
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

pub(super) struct Images {
    server: Server,
    pub cache: PathBuf,
    queue: VecDeque<(String, Image)>,
    active: HashMap<String, Vec<Value>>,
    ready: VecDeque<Value>,
    tx: mpsc::Sender<(String, Option<PathBuf>)>,
    rx: mpsc::Receiver<(String, Option<PathBuf>)>,
    running: usize,
}

impl Images {
    pub fn new(server: Server, cache: PathBuf) -> Self {
        let (tx, rx) = mpsc::channel();
        Self {
            cache,
            server,
            queue: Default::default(),
            active: Default::default(),
            ready: Default::default(),
            tx,
            rx,
            running: 0,
        }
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
        let item = if logo {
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
            items.get(id).or_else(|| {
                items
                    .values()
                    .find(|item| item.poster.as_deref() == Some(id))
            })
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
            id: id.into(),
            wide,
            width,
            height,
            item: item.cloned().map(Box::new),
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
                let mut result = server.cached_image_path(&cache, art, image.width, image.height);
                // An episode without a backdrop may have used its series poster
                // last time. Reuse that fallback offline, never after access denial.
                if let Artwork::Backdrop { id, item } = art
                    && let Err(error) = &result
                    && matches!(
                        error.downcast_ref(),
                        Some(RequestError::Unavailable | RequestError::Http(404 | 408 | 500..=599))
                    )
                {
                    let id = item.and_then(|i| i.poster.as_deref()).unwrap_or(id);
                    result = server.cached_image_path(
                        &cache,
                        Artwork::Poster { id, item },
                        image.width,
                        image.height,
                    );
                }
                let _ = tx.send((key, result.ok().flatten()));
            });
        }
    }

    pub fn poll(&mut self) -> Option<Value> {
        for (key, path) in self.rx.try_iter() {
            self.running -= 1;
            if let Some(requests) = self.active.remove(&key) {
                for mut reply in requests {
                    reply["path"] = json!(path);
                    self.ready.push_back(reply);
                }
            }
        }
        self.pump();
        self.ready.pop_front()
    }
}
