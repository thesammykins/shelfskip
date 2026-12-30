use crate::{Host, style::*};
use eframe::egui::*;
use serde_json::{Value, json};
use std::{collections::HashMap, sync::mpsc};

#[derive(Clone, PartialEq, Eq, Hash)]
struct Key {
    id: String,
    wide: bool,
    revision: Option<String>,
    width: u32,
}

impl Key {
    fn same_image(&self, other: &Self) -> bool {
        self.id == other.id && self.wide == other.wide && self.revision == other.revision
    }
}

type Decoded = (Key, u64, Option<ColorImage>);

struct Picture {
    texture: Option<TextureHandle>,
    since: f64,
    used: f64,
    recheck: bool,
}

/// Both queues belong to the current viewer. A switch drops the decoder inbox
/// as well as the textures, even if two servers use identical artwork ids.
pub struct Artwork {
    pending: HashMap<Key, u64>,
    ready: HashMap<Key, Picture>,
    tx: mpsc::Sender<Decoded>,
    rx: mpsc::Receiver<Decoded>,
    pub still: bool,
}

impl Default for Artwork {
    fn default() -> Self {
        let (tx, rx) = mpsc::channel();
        Self {
            pending: HashMap::new(),
            ready: HashMap::new(),
            tx,
            rx,
            still: false,
        }
    }
}

impl Artwork {
    // A catalogue read cancels unresolved host requests. Only fully decoded
    // pictures can be reused without checking the new request number.
    pub fn cancel_pending(&mut self) {
        self.pending.clear();
    }

    pub fn reconnected(&mut self) {
        self.ready.retain(|k, entry| {
            let Some(texture) = &entry.texture else {
                return false;
            };
            entry.recheck = texture.size()[0] < k.width as usize;
            true
        });
    }

    pub fn failed(&mut self, request: u64) {
        if let Some((key, _)) = self.pending.iter().find(|(_, id)| **id == request) {
            let _ = self.tx.send((key.clone(), request, None));
        }
    }

    pub fn receive(&mut self, ctx: &Context, event: &Value) {
        let (Some(id), Some(wide)) = (event["id"].as_str(), event["wide"].as_bool()) else {
            return;
        };
        let Some(request) = event["request"].as_u64() else {
            return;
        };
        let Some((key, _)) = self
            .pending
            .iter()
            .find(|(k, r)| **r == request && k.id == id && k.wide == wide)
        else {
            return;
        };
        let key = key.clone();
        let Some(path) = event["path"].as_str().map(str::to_owned) else {
            let _ = self.tx.send((key, request, None));
            return;
        };
        let tx = self.tx.clone();
        let ctx = ctx.clone();
        std::thread::spawn(move || {
            let image = (|| {
                let mut reader = image::ImageReader::open(path)
                    .ok()?
                    .with_guessed_format()
                    .ok()?;
                let mut limits = image::Limits::default();
                limits.max_image_width = Some(8192);
                limits.max_image_height = Some(8192);
                limits.max_alloc = Some(96 << 20);
                reader.limits(limits);
                let mut data = reader.decode().ok()?;
                // The host can reuse a 4K file for a small card. Keep only the
                // pixels this surface needs on the GPU, including crop margins.
                let w = key.width;
                if data.width() > w {
                    data = data.resize(w, u32::MAX, image::imageops::FilterType::Triangle);
                }
                Some(ColorImage::from_rgba_unmultiplied(
                    [data.width() as _, data.height() as _],
                    &data.to_rgba8(),
                ))
            })();
            if tx.send((key, request, image)).is_ok() {
                ctx.request_repaint();
            }
        });
    }

    pub fn drain(&mut self, ctx: &Context) {
        let now = elapsed(ctx);
        for (key, request, image) in self.rx.try_iter() {
            if self.pending.get(&key) != Some(&request) {
                continue;
            }
            self.pending.remove(&key);
            if image.is_none()
                && let Some(old) = self.ready.get_mut(&key)
                && old.texture.is_some()
            {
                old.recheck = false;
                continue;
            }
            let mut used = self
                .ready
                .values()
                .filter_map(|v| v.texture.as_ref())
                .map(TextureHandle::byte_size)
                .sum::<usize>();
            let bytes = image.as_ref().map_or(0, |im| im.pixels.len() * 4);
            while (self.ready.len() >= 96 || used + bytes > 192 << 20)
                && let Some(old) = self
                    .ready
                    .iter()
                    .min_by(|a, b| a.1.used.total_cmp(&b.1.used))
                    .map(|(k, _)| k.clone())
            {
                if let Some(tex) = self.ready.remove(&old).and_then(|v| v.texture) {
                    used -= tex.byte_size();
                }
            }
            let texture =
                image.map(|pixels| ctx.load_texture("library", pixels, TextureOptions::LINEAR));
            let replacing = self
                .ready
                .iter()
                .any(|(prev, v)| prev.same_image(&key) && v.texture.is_some());
            self.ready.insert(
                key,
                Picture {
                    texture,
                    since: if replacing { now - 1. } else { now },
                    used: now,
                    recheck: false,
                },
            );
        }
    }

    fn get(
        &mut self,
        ctx: &Context,
        host: &mut Host,
        id: &str,
        wide: bool,
        revision: Option<&str>,
        size: Vec2,
    ) -> Option<&Picture> {
        if id.is_empty() {
            return None;
        }
        let pixels = size * ctx.pixels_per_point();
        let width = pixels.x.ceil() as u32;
        let height = pixels.y.ceil() as u32;
        let k = Key {
            id: id.into(),
            wide,
            revision: revision.map(str::to_owned),
            width: shelfskip_core::artwork_width(wide, id.contains("logo:"), width, height),
        };
        let now = elapsed(ctx);
        let prior = self
            .ready
            .iter()
            .filter(|(key, entry)| key.same_image(&k) && entry.texture.is_some())
            .max_by_key(|(key, _)| key.width)
            .map(|(key, _)| key.clone());
        let enough = self.ready.iter().any(|(key, entry)| {
            key.same_image(&k)
                && key.width >= k.width
                && entry
                    .texture
                    .as_ref()
                    .is_some_and(|t| !entry.recheck || t.size()[0] >= k.width as usize)
        });
        let failed = self
            .ready
            .get(&k)
            .is_some_and(|entry| entry.texture.is_none() && now - entry.since < 45.);
        if !enough
            && !failed
            && self.pending.len() < 6
            && !self.pending.keys().any(|p| p.same_image(&k))
        {
            static NEXT: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);
            let request = NEXT.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            self.pending.insert(k.clone(), request);
            host.send(json!({"action":"art","id":id,"wide":wide,"width":width,"height":height,"request":request}));
        }
        // During a resize leave the previous texture in place until a sharper
        // one is available. Never show a blank tile between two resolutions.
        if let Some(entry) = self.ready.get_mut(prior.as_ref().unwrap_or(&k)) {
            entry.used = now;
            return Some(entry);
        }
        None
    }

    pub fn preload(&mut self, ui: &Ui, host: &mut Host, item: &Value, size: Vec2) {
        let id = item["id"].as_str().unwrap_or_default();
        self.get(
            ui.ctx(),
            host,
            id,
            true,
            item["backdrop_revision"].as_str(),
            size,
        );
        if let Some(id) = item["logo"].as_str() {
            self.get(
                ui.ctx(),
                host,
                id,
                false,
                None,
                vec2((size.x * 0.65).min(414.), 104.),
            );
        }
    }

    // Titles and transparent artwork share one reserved area. A failed or
    // unfinished logo must never leave the featured title blank.
    pub fn title_logo(&mut self, ui: &Ui, host: &mut Host, item: &Value, slot: Rect) -> f32 {
        let still = self.still;
        let Some(picture) = item["logo"]
            .as_str()
            .and_then(|id| self.get(ui.ctx(), host, id, false, None, slot.size()))
        else {
            return 0.;
        };
        let Some(tex) = &picture.texture else {
            return 0.;
        };
        let alpha = if still {
            1.
        } else {
            fade(ui.ctx(), picture.since, 0.28)
        };
        let scale = (slot.size() / tex.size_vec2()).min_elem();
        let size = tex.size_vec2() * scale;
        let rect = Rect::from_min_size(slot.left_bottom() - vec2(0., size.y), size);
        Image::new(tex)
            .tint(WHITE.gamma_multiply(alpha))
            .paint_at(ui, rect);
        alpha
    }

    pub fn paint(
        &mut self,
        ui: &Ui,
        host: &mut Host,
        item: &Value,
        r: Rect,
        wide: bool,
    ) -> Option<(TextureHandle, f32)> {
        if !ui.is_rect_visible(r) {
            return None;
        }
        let id = |wide| {
            let item_id = item["id"].as_str().unwrap_or_default();
            if wide {
                item_id
            } else {
                item["portrait"]
                    .as_str()
                    .or_else(|| item["poster"].as_str())
                    .unwrap_or(item_id)
            }
        };
        let still = self.still;
        let color = if ui.visuals().dark_mode {
            rgb(48, 52, 60)
        } else {
            rgb(227, 232, 240)
        };
        ui.painter().rect_filled(r, 7, color);
        let revision = |wide: bool| {
            item[if wide {
                "backdrop_revision"
            } else {
                "poster_revision"
            }]
            .as_str()
        };
        let mut entry = self.get(ui.ctx(), host, id(wide), wide, revision(wide), r.size())?;
        if entry.texture.is_none() && item["portrait"].is_null() {
            entry = self.get(ui.ctx(), host, id(!wide), !wide, revision(!wide), r.size())?;
        }
        let alpha = if still {
            1.
        } else {
            fade(ui.ctx(), entry.since, 0.24)
        };
        if let Some(tex) = &entry.texture {
            cover(ui, tex, r, 7, alpha);
            Some((tex.clone(), alpha))
        } else {
            icon(
                ui,
                "movies",
                r.center(),
                (r.height() * 0.28).min(38.),
                subtle(ui).gamma_multiply(alpha),
            );
            None
        }
    }
}
