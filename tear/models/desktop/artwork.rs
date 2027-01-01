//! Two signed-in viewers sharing one cache directory, with the same library ID.
use anyhow::{Context, Result, ensure};
use serde_json::{Value, json};
use shelfskip_core::{
    Browse, Catalog, Content, Device, Item, Query, Read, RequestError, Response, Server,
};
use std::{
    collections::HashMap,
    fs, io,
    path::PathBuf,
    time::{Duration, Instant},
};

// Run the same image queue and reply path used by Mac, Linux and Windows, without a UI.
#[allow(dead_code)]
#[path = "../../../desktop/src/host/art.rs"]
mod art;

fn field<'a>(m: &'a Value, key: &str) -> Result<&'a str> {
    m[key]
        .as_str()
        .filter(|s| !s.trim().is_empty())
        .with_context(|| format!("Missing {key}"))
}

fn main() -> Result<()> {
    let url = std::env::args().nth(1).unwrap();
    let root = PathBuf::from(std::env::args().nth(2).unwrap());
    let device = Device::open(&root)?;
    let mut accounts = [
        device.password(&url, true, "parent", "fixture")?,
        device.password(&url, true, "child", "fixture")?,
    ];
    let mut plex = std::env::args()
        .nth(3)
        .map(|url| {
            device.restore(&serde_json::to_vec(&json!({
                "provider": "Plex", "base": url, "name": "Fixture", "device": device.id(),
                "machine": "server", "account": "owner", "viewer": "viewer",
                "token": "fixture", "plex": {"token": "fixture"}
            }))?)
        })
        .transpose()?;
    let mut viewer = 0;
    let cache = root.join("cache");
    for line in io::stdin().lines() {
        let action = line?;
        if action == "reset" {
            if cache.exists() {
                fs::remove_dir_all(&cache)?;
            }
            viewer = 0;
            for account in accounts.iter_mut().chain(plex.iter_mut()) {
                *account = device.restore(&account.credentials()?)?;
            }
            println!("reset");
            continue;
        }
        if let Some((provider, op)) = action.split_once('/') {
            let server = if provider == "plex" {
                plex.as_ref().unwrap()
            } else {
                &accounts[viewer]
            };
            let key = match op {
                "season-logo" | "season-poster" => "season",
                "tagged" => "tagged",
                _ => "episode",
            };
            let wide = op.ends_with("still");
            let logo = op.ends_with("logo");
            if op == "warm-logo" || op == "partial-logo" {
                // A full show row seeds the owning-show index; a partial page must not erase it.
                server.browse(&Query::new(Browse::Recent))?;
                if op == "partial-logo" {
                    server.browse(&Query::new(Browse::Recent))?;
                }
            }
            let item = if op.starts_with("scoped-") {
                server
                    .browse(&Query::new(Browse::Episodes("show".into())))?
                    .items
                    .into_iter()
                    .next()
                    .context("Missing episode")?
            } else {
                server.details(key, Some("tv"))?.item
            };
            let mut items = HashMap::new();
            if provider == "plex" && !logo && key != "season" {
                let parent = server.details("season", Some("tv"))?.item;
                items.insert(parent.id.clone(), parent);
            }
            println!(
                "{}",
                image(server, &cache, item, items, wide, logo, 200, 300)?
            );
            continue;
        }
        if action == "switch" {
            viewer = 1 - viewer;
        }
        if action.starts_with("cancel:") || action.starts_with("replace:") {
            let start = root.join("listing-started");
            let marker = root.join(accounts[viewer].scope()).join("catalog-denied");
            let _ = fs::remove_file(&start);
            let _ = fs::remove_file(&marker);
            let mut catalog = Catalog::new(accounts[viewer].clone(), &cache, &root);
            catalog.read(Read::Page(Query::new(Browse::Libraries)));
            let deadline = Instant::now() + Duration::from_secs(5);
            while !start.exists() {
                anyhow::ensure!(Instant::now() < deadline, "Listing never started");
                std::thread::sleep(Duration::from_millis(1));
            }
            if action.starts_with("replace:") {
                let mut replacement = Catalog::new(accounts[viewer].clone(), &cache, &root);
                replacement.inherit_refusals(&mut catalog);
                catalog = replacement;
            } else {
                catalog.cancel();
            }
            let deadline = Instant::now() + Duration::from_millis(600);
            let mut revoked = false;
            while Instant::now() < deadline {
                if let Some(response) = catalog.poll() {
                    anyhow::ensure!(
                        matches!(response, Response::Revoked { .. }),
                        "Cancelled listing returned a page"
                    );
                    revoked = true;
                    break;
                }
                std::thread::sleep(Duration::from_millis(1));
            }
            println!("{revoked}:{}", marker.exists());
            continue;
        }
        if let Some((route, _)) = action.split_once(':') {
            if route == "other" {
                viewer = 1 - viewer;
            }
            let server = device.restore(&accounts[viewer].credentials()?)?;
            let mut catalog = Catalog::new(server, &cache, &root);
            catalog.read(if route == "page" {
                Read::Page(Query::new(Browse::Libraries))
            } else {
                Read::Home(Default::default(), false)
            });
            let mut preview = String::new();
            let deadline = Instant::now() + Duration::from_secs(5);
            let status = loop {
                anyhow::ensure!(Instant::now() < deadline, "Catalogue never completed");
                match catalog.poll() {
                    None => std::thread::sleep(Duration::from_millis(1)),
                    Some(Response::Cached(Content::Home(h))) => {
                        preview = h.libraries[0].title.clone()
                    }
                    Some(Response::Cached(Content::Page(p))) => preview = p.items[0].title.clone(),
                    Some(Response::Cached(Content::Details(_))) => unreachable!(),
                    Some(Response::Fresh(Ok(_))) => break 200,
                    Some(Response::Fresh(Err(e)) | Response::Revoked { error: e, .. }) => {
                        match e.downcast_ref::<RequestError>() {
                            Some(RequestError::Http(status)) => break *status,
                            _ => return Err(e),
                        }
                    }
                }
            };
            println!("{preview}:{status}");
            continue;
        }
        let server = &accounts[viewer];
        let page = server.browse(&Query::new(Browse::Libraries))?;
        let item = page.items.into_iter().next().context("No fixture item")?;
        if let Some(mode) = action.strip_prefix("retain-") {
            let mut queue = art::Images::new(server.clone(), cache.clone());
            queue.choice = match mode {
                "none" => shelfskip_core::SavedArtwork::None,
                "elsewhere" | "home" => shelfskip_core::SavedArtwork::Home,
                _ => shelfskip_core::SavedArtwork::Library,
            };
            queue.home = mode == "home";
            let id = item.id.clone();
            let items = HashMap::from([(id.clone(), item)]);
            let request = json!({"id":id,"width":200,"height":300});
            let download = cache.join(server.scope()).join("downloads/movie");
            fs::create_dir_all(download.parent().unwrap())?;
            fs::write(&download, b"kept")?;
            let mut results = Vec::new();
            for visit in 0..2 {
                queue.request(&request, &items)?;
                let start = Instant::now();
                if mode == "clear" && visit == 0 {
                    let started = root.join("image-started");
                    while !started.exists() {
                        ensure!(start.elapsed().as_secs() < 5, "No image request");
                        std::thread::sleep(Duration::from_millis(1));
                    }
                    fs::remove_file(started)?;
                    shelfskip_core::clear_artwork(&cache)?;
                }
                let reply = loop {
                    if let Some(reply) = queue.poll() {
                        break reply;
                    }
                    ensure!(start.elapsed().as_secs() < 5, "No image reply");
                    std::thread::sleep(Duration::from_millis(1));
                };
                if let Some(path) = reply["path"].as_str() {
                    ensure!(fs::read(path)?.starts_with(&[255, 216, 255]));
                    results.push("file");
                } else {
                    let bytes =
                        shelfskip_core::Image::decode_inline(field(&reply, "inline")?).unwrap();
                    ensure!(
                        bytes.starts_with(&[255, 216, 255])
                            && shelfskip_core::artwork_bytes(&cache) == 0
                    );
                    results.push("memory");
                }
            }
            shelfskip_core::clear_artwork(&cache)?;
            ensure!(fs::read(download)? == b"kept" && shelfskip_core::artwork_bytes(&cache) == 0);
            println!("{}", results.join(","));
            continue;
        }
        let (w, h) = if action == "card" {
            (200, 300)
        } else {
            (700, 1050)
        };
        println!(
            "{}",
            image(server, &cache, item, HashMap::new(), false, false, w, h)?
        );
    }
    Ok(())
}

fn image(
    server: &Server,
    cache: &std::path::Path,
    item: Item,
    mut items: HashMap<String, Item>,
    wide: bool,
    logo: bool,
    width: u32,
    height: u32,
) -> Result<Value> {
    let mut published = serde_json::to_value(&item)?;
    art::publish(&mut published);
    let id = if logo {
        field(&published, "logo")?
    } else if wide {
        &item.id
    } else {
        item.poster.as_deref().unwrap_or(&item.id)
    };
    let request = json!({"id": id, "wide": wide, "request": 1, "width": width, "height": height});
    items.insert(item.id.clone(), item);
    let mut images = art::Images::new(server.clone(), cache.to_owned());
    images.request(&request, &items)?;
    let deadline = Instant::now() + Duration::from_secs(5);
    let reply = loop {
        if let Some(reply) = images.poll() {
            break reply;
        }
        ensure!(Instant::now() < deadline, "Artwork host never replied");
        std::thread::sleep(Duration::from_millis(1));
    };
    ensure!(reply["request"] == 1 && reply["id"] == request["id"] && reply["wide"] == wide);
    let mark = if let Some(path) = reply["path"].as_str() {
        let bytes = fs::read(path)?;
        String::from_utf8_lossy(bytes.rsplit(|&b| b == 0).next().unwrap()).into_owned()
    } else {
        "error".into()
    };
    Ok(json!({"mark": mark, "retryable": reply["retryable"]}))
}
