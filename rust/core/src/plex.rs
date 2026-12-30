use crate::{catalog::*, identity::*, profiles::Provider};
use anyhow::{Context, Result, anyhow, bail, ensure};
use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD as B64};
use reqwest::{Method, blocking::RequestBuilder};
use ring::{
    rand::SystemRandom,
    signature::{Ed25519KeyPair, KeyPair},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    sync::mpsc,
    time::{Duration, Instant},
};
use unicode_normalization::{UnicodeNormalization, char::is_combining_mark};

#[derive(Clone)]
pub struct PlexLink {
    device: Device,
    pin: u64,
    pub code: String,
    expires: Instant,
    key: String,
}

#[derive(Clone, Serialize, Deserialize)]
pub(crate) struct Account {
    token: String,
    key: Option<String>,
}

#[derive(Clone)]
pub struct PlexServer {
    device: Device,
    auth: Credentials,
    routes: Vec<Route>,
}

#[derive(Clone)]
struct Route {
    base: String,
    local: bool,
    relay: bool,
}

/// Given (local, relay) flags, return batches of address indices and how long to
/// wait before launching the next batch. Earlier probes stay eligible to win.
pub fn plex_probe_plan(
    routes: impl IntoIterator<Item = (bool, bool)>,
) -> Vec<(Vec<usize>, Duration)> {
    let mut groups = [Vec::new(), Vec::new(), Vec::new()];
    for (i, (local, relay)) in routes.into_iter().enumerate() {
        let priority = match (local, relay) {
            (_, true) => 2,
            (true, false) => 0,
            (false, false) => 1,
        };
        groups[priority].push(i);
    }
    let mut plan: Vec<_> = groups
        .into_iter()
        .filter(|g| !g.is_empty())
        .map(|g| (g, Duration::from_millis(350)))
        .collect();
    if let Some((_, wait)) = plan.last_mut() {
        *wait = Duration::from_secs(10);
    }
    plan
}

/// One group of resource indices per machine, in discovery order. Android passes
/// per-response credential slots, so neither tokens nor routes cross its binding.
pub fn plex_server_groups<'a, T: Eq>(
    resources: impl IntoIterator<Item = (&'a str, &'a str, T)>,
) -> Vec<Vec<usize>> {
    let mut groups: Vec<Vec<usize>> = Vec::new();
    let mut first: HashMap<&str, (usize, T)> = HashMap::new();
    for (index, (machine, provides, credential)) in resources.into_iter().enumerate() {
        // Keep the original Android download and bookmark namespaces disjoint.
        if !provides.split(',').any(|p| p == "server")
            || id(machine).is_err()
            || machine.len() > 128
            || machine == "jellyfin"
            || machine.starts_with("jellyfin_")
            || machine.contains("_home_")
            || machine.ends_with("_home")
        {
            continue;
        }
        if let Some((slot, original)) = first.get(machine) {
            if original == &credential {
                groups[*slot].push(index);
            }
        } else {
            first.insert(machine, (groups.len(), credential));
            groups.push(vec![index]);
        }
    }
    groups
}

#[derive(Clone, Debug, Deserialize)]
pub struct HomeUser {
    pub uuid: String,
    pub title: String,
    #[serde(default)]
    pub protected: bool,
}

fn scalar(row: &Value, key: &str) -> Option<String> {
    row[key]
        .as_u64()
        .map(|i| i.to_string())
        .or_else(|| id(row[key].as_str()?).ok().map(str::to_owned))
}

// Decision 0011: only the device exchange can establish that a device key is gone.
fn exchange(request: RequestBuilder) -> Result<Value> {
    let reply = response(request)?;
    match reply.status().as_u16() {
        200..=299 => read_json(reply, 65536),
        401 | 403 => Err(RequestError::LinkRequired.into()),
        422 if reply.url().path() == "/api/v2/auth/token" => {
            // 422 also covers a bad signature. Never infer revocation from an ambiguous body.
            if let Ok(body) = read_json(reply, 4096)
                && let [error] = rows(&body, "errors")
                && (error["code"] == 1097 || error["code"] == "1097")
            {
                return Err(RequestError::LinkRequired.into());
            }
            Err(RequestError::Http(422).into())
        }
        status => Err(RequestError::Http(status).into()),
    }
}

fn search_words(text: &str) -> Vec<String> {
    text.to_lowercase()
        .nfkd()
        .filter(|c| !is_combining_mark(*c))
        .collect::<String>()
        .split(|c: char| !c.is_alphanumeric())
        .filter(|s| !s.is_empty())
        .map(str::to_owned)
        .collect()
}

impl Device {
    fn cloud(&self, method: Method, path: &str, token: Option<&str>) -> Result<RequestBuilder> {
        Ok(self
            .http
            .request(method, format!("https://clients.plex.tv/api/v2/{path}"))
            .headers(self.headers(Provider::Plex, token)?))
    }

    fn jwt(&self, key: &str, nonce: Option<&str>) -> Result<String> {
        let pair = Ed25519KeyPair::from_pkcs8(&B64.decode(key)?)
            .map_err(|_| anyhow!("Link this device again"))?;
        let now = chrono::Utc::now().timestamp();
        let header = json!({"kid":self.id,"alg":"EdDSA","typ":"JWT"});
        let mut claims = json!({"aud":"plex.tv","iss":self.id,"iat":now,"exp":now+300});
        if let Some(n) = nonce {
            claims["nonce"] = json!(n)
        }
        let data = format!(
            "{}.{}",
            B64.encode(header.to_string()),
            B64.encode(claims.to_string())
        );
        Ok(format!(
            "{data}.{}",
            B64.encode(pair.sign(data.as_bytes()).as_ref())
        ))
    }

    pub fn plex_link(&self) -> Result<PlexLink> {
        let doc = Ed25519KeyPair::generate_pkcs8(&SystemRandom::new())
            .map_err(|_| anyhow!("Could not generate device key"))?;
        let key =
            Ed25519KeyPair::from_pkcs8(doc.as_ref()).map_err(|_| anyhow!("Invalid device key"))?;
        let body = json!({"strong":false,"jwk":{"kty":"OKP","crv":"Ed25519","kid":self.id,"alg":"EdDSA","x":B64.encode(key.public_key().as_ref())}});
        let reply = json(self.cloud(Method::POST, "pins", None)?.json(&body))?;
        Ok(PlexLink {
            device: self.clone(),
            pin: reply["id"].as_u64().context("Missing link ID")?,
            code: id(text(&reply, "code")?)?.into(),
            expires: Instant::now()
                + Duration::from_secs(reply["expiresIn"].as_u64().unwrap_or(300).min(1800)),
            key: B64.encode(doc.as_ref()),
        })
    }

    pub fn plex_servers(&self, token: &str) -> Result<Vec<PlexServer>> {
        self.resources(
            Account {
                token: token.into(),
                key: None,
            },
            None,
        )
    }

    fn resources(&self, account: Account, scope: Option<(&str, &str)>) -> Result<Vec<PlexServer>> {
        let user = json(self.cloud(Method::GET, "user", Some(&account.token))?)?;
        let viewer = scalar(&user, "uuid")
            .or_else(|| scalar(&user, "id"))
            .context("Missing Plex user")?;
        let (owner, expected) = scope.unwrap_or((&viewer, &viewer));
        ensure!(viewer == expected, RequestError::ViewerChanged);
        let list = json(self.cloud(
            Method::GET,
            "resources?includeHttps=1&includeRelay=1&includeIPv6=1",
            Some(&account.token),
        )?)?;
        let list = list.as_array().context("No Plex resources")?;
        let groups = plex_server_groups(list.iter().map(|row| {
            (
                row["clientIdentifier"].as_str().unwrap_or_default(),
                row["provides"].as_str().unwrap_or_default(),
                row["accessToken"].as_str(),
            )
        }));
        let mut servers = vec![];
        for group in groups {
            let row = &list[group[0]];
            let auth = Credentials {
                provider: Provider::Plex,
                name: text(row, "name")?
                    .replace("\r\n", " ")
                    .replace(['\r', '\n'], " "),
                machine: id(text(row, "clientIdentifier")?)?.into(),
                account: owner.into(),
                viewer: viewer.clone(),
                device: self.id.clone(),
                base: String::new(),
                token: text(row, "accessToken").unwrap_or(&account.token).into(),
                plex: Some(account.clone()),
            };
            let mut seen = HashSet::new();
            let routes = group
                .iter()
                .flat_map(|&i| rows(&list[i], "connections"))
                .filter_map(|c| {
                    let uri = c["uri"].as_str()?;
                    if !seen.insert(uri) {
                        return None;
                    }
                    Some(Route {
                        base: address(uri, false).ok()?.into(),
                        local: c["local"] == true,
                        relay: c["relay"] == true,
                    })
                })
                .collect();
            servers.push(PlexServer {
                device: self.clone(),
                auth,
                routes,
            });
        }
        ensure!(!servers.is_empty(), "No media servers on this Plex account");
        Ok(servers)
    }
}

impl PlexLink {
    pub fn poll(&self) -> Result<Option<Vec<PlexServer>>> {
        ensure!(
            Instant::now() < self.expires,
            "Link expired. Request another code."
        );
        let reply = json(
            self.device
                .cloud(Method::GET, &format!("pins/{}", self.pin), None)?
                .query(&[("deviceJWT", self.device.jwt(&self.key, None)?)]),
        )?;
        let Ok(token) = text(&reply, "authToken") else {
            return Ok(None);
        };
        self.device
            .resources(
                Account {
                    token: token.into(),
                    key: Some(self.key.clone()),
                },
                None,
            )
            .map(Some)
    }
}

impl PlexServer {
    pub fn name(&self) -> &str {
        &self.auth.name
    }
    pub fn connect(&self) -> Result<Server> {
        let plan = plex_probe_plan(self.routes.iter().map(|r| (r.local, r.relay)));
        let (tx, rx) = mpsc::channel();
        let mut pending = 0;
        for (batch, wait) in plan {
            for index in batch.into_iter().take(12) {
                let base = &self.routes[index].base;
                let probe = self
                    .device
                    .http
                    .get(format!("{base}identity"))
                    .headers(self.device.headers(Provider::Plex, None)?)
                    .timeout(Duration::from_secs(10));
                let tx = tx.clone();
                let machine = self.auth.machine.clone();
                pending += 1;
                std::thread::spawn(move || {
                    let matches = json(probe)
                        .is_ok_and(|info| info["MediaContainer"]["machineIdentifier"] == machine);
                    let _ = tx.send(matches.then_some(index));
                });
            }
            let deadline = Instant::now() + wait;
            while pending > 0 {
                let Ok(result) =
                    rx.recv_timeout(deadline.saturating_duration_since(Instant::now()))
                else {
                    break;
                };
                pending -= 1;
                let Some(index) = result else { continue };
                // Only the winner gets the grant. /identity is public, so check this
                // viewer's access before publishing a connection or saving credentials.
                let mut auth = self.auth.clone();
                auth.base = self.routes[index].base.clone();
                let server = Server::connect(self.device.clone(), auth)?;
                let page = server.plex_page(&Query::new(Browse::Libraries))?;
                *server.first_libraries.lock().unwrap() = Some((Instant::now(), page));
                return Ok(server);
            }
        }
        bail!("No secure connection to this Plex server")
    }
}

impl Server {
    fn account(&self) -> Result<&Account> {
        self.auth.plex.as_ref().context("Requires Plex")
    }
    pub fn plex_choices(&self) -> Result<Vec<PlexServer>> {
        let account = self.account()?;
        let scope = Some((self.auth.account.as_str(), self.auth.viewer.as_str()));
        let result = self.device.resources(account.clone(), scope);
        let rejected = |error: &anyhow::Error| {
            matches!(
                error.downcast_ref::<RequestError>(),
                Some(RequestError::Http(401 | 498))
            )
        };
        let Some(key) = &account.key else {
            return result;
        };
        if self.auth.account != self.auth.viewer || !result.as_ref().is_err_and(rejected) {
            return result;
        }
        let nonce = exchange(self.device.cloud(Method::GET, "auth/nonce", None)?)?;
        let jwt = self.device.jwt(key, Some(text(&nonce, "nonce")?))?;
        let reply = exchange(
            self.device
                .cloud(Method::POST, "auth/token", None)?
                .json(&json!({"jwt":jwt})),
        )?;
        let fresh = Account {
            token: text(&reply, "auth_token")?.into(),
            key: Some(key.clone()),
        };
        match self.device.resources(fresh, scope) {
            Err(error) if rejected(&error) => Err(RequestError::LinkRequired.into()),
            result => result,
        }
    }

    pub fn home_users(&self) -> Result<Vec<HomeUser>> {
        let reply = json(self.device.cloud(
            Method::GET,
            "home/users",
            Some(&self.account()?.token),
        )?)?;
        Ok(serde_json::from_value(reply["users"].clone())?)
    }

    pub fn switch_user(&self, user: &HomeUser, pin: &str) -> Result<Vec<PlexServer>> {
        let path = format!("home/users/{}/switch", id(&user.uuid)?);
        let mut req = self
            .device
            .cloud(Method::POST, &path, Some(&self.account()?.token))?
            .json(&json!({}));
        if user.protected {
            ensure!(
                pin.len() == 4 && pin.bytes().all(|b| b.is_ascii_digit()),
                "Enter a four-digit PIN"
            );
            req = req.query(&[("pin", pin)]);
        }
        let reply = json(req)?;
        ensure!(reply["uuid"] == user.uuid, RequestError::ViewerChanged);
        self.device.resources(
            Account {
                token: text(&reply, "authToken")?.into(),
                key: None,
            },
            Some((&self.auth.account, &user.uuid)),
        )
    }

    pub(crate) fn plex_page(&self, q: &Query) -> Result<Page> {
        let libraries = matches!(q.browse, Browse::Libraries);
        // Home immediately asks for the same page. Hand it over once, only on
        // this connection, and never reuse it for a later refresh or restore.
        if libraries
            && q.offset == 0
            && let Some((at, page)) = self.first_libraries.lock().unwrap().take()
            && at.elapsed() < Duration::from_secs(2)
        {
            return Ok(page);
        }
        let mut parent = None;
        let mut wanted = vec![];
        let path = match &q.browse {
            Browse::Libraries => "library/sections/all".into(),
            Browse::Resume => "hubs/continueWatching?count=30".into(),
            Browse::Recent => "library/all?type=1,2&sort=addedAt:desc".into(),
            Browse::NextUp | Browse::Favorites => return Ok(Page::default()),
            Browse::Search(term) => {
                wanted = search_words(term);
                if wanted.is_empty() {
                    return Ok(Page::default());
                }
                "hubs/search?limit=24".into()
            }
            Browse::Playlists => "playlists?playlistType=video".into(),
            Browse::Collections => "library/all?type=18&sort=titleSort".into(),
            Browse::Episodes(show) => format!("library/metadata/{}/allLeaves", id(show)?),
            Browse::Person(person) => {
                let (job, tag) = person.split_once(':').context("Invalid person")?;
                ensure!(matches!(job, "actor" | "director"), "Invalid credit");
                let tag = tag
                    .parse::<std::num::NonZeroU64>()
                    .context("Invalid person ID")?;
                // Guest roles and episode directors are indexed separately from shows.
                format!("library/all?type=1,2,4&{job}={tag}&sort=titleSort")
            }
            Browse::Children(p) => {
                let key = &p.id;
                parent = p.library.clone();
                match p.kind {
                    Kind::Library => {
                        parent = Some(key.clone());
                        let sort = match q.order {
                            Order::Title => "titleSort",
                            Order::Reverse => "titleSort:desc",
                            Order::Newest => "addedAt:desc",
                            Order::Year => "year:desc",
                            Order::ReleaseDate => "originallyAvailableAt:desc,titleSort:asc",
                        };
                        let filter = if !q.unwatched {
                            ""
                        } else if p.series.is_some() {
                            "&unwatchedLeaves=1"
                        } else {
                            "&unwatched=1"
                        };
                        format!("library/sections/{key}/all?sort={sort}{filter}")
                    }
                    Kind::Collection => format!("library/collections/{key}/items"),
                    Kind::Playlist => format!("playlists/{key}/items"),
                    Kind::Series | Kind::Season => format!("library/metadata/{key}/children"),
                    _ => bail!("Choose a folder"),
                }
            }
        };
        let mut req = self.request(Method::GET, &path)?.query(&[
            ("includeGuids", "1"),
            ("excludeFields", "summary"),
            ("excludeElements", "Media,Genre,Collection,Director,Writer,Role,UltraBlurColors,Country,Rating,Label,Producer"),
        ]);
        if let Browse::Search(term) = &q.browse {
            req = req.query(&[("query", term.trim())])
        }
        let hubs = matches!(q.browse, Browse::Search(_) | Browse::Resume);
        if !hubs {
            req = req.query(&[
                ("X-Plex-Container-Start", q.offset),
                ("X-Plex-Container-Size", PAGE),
            ]);
        }
        let reply = json(req)?;
        let c = &reply["MediaContainer"];
        ensure!(c.is_object(), "Invalid Plex catalogue");
        let records = rows(c, if libraries { "Directory" } else { "Metadata" });
        if libraries {
            ensure!(
                (c["Directory"].is_array() || (c.get("Directory").is_none() && c["size"] == 0))
                    && records.iter().all(|r| scalar(r, "key").is_some()),
                "Invalid Plex library list"
            );
        }
        let mut seen = HashSet::new();
        // Plex mixes related titles and spelling guesses into title searches.
        // Match word prefixes in either title, allowing e.g. 911 for 9-1-1.
        let joined = wanted.concat();
        let items = records
            .iter()
            .chain(rows(c, "Hub").iter().flat_map(|h| rows(h, "Metadata")))
            .filter(|row| {
                wanted.is_empty()
                    || ["title", "originalTitle"].iter().any(|key| {
                        let Some(title) = row[*key].as_str() else {
                            return false;
                        };
                        let words = search_words(title);
                        wanted
                            .iter()
                            .all(|w| words.iter().any(|s| s.starts_with(w)))
                            || words.concat().starts_with(&joined)
                    })
            })
            .filter_map(|r| item(r, libraries, parent.clone()).ok())
            .filter(|card| !hubs || seen.insert(card.id.clone()))
            .collect();
        let end = q.offset + records.len();
        let more = c["totalSize"]
            .as_u64()
            .map_or(records.len() == PAGE, |n| n > end as u64);
        Ok(Page {
            items,
            next: (!hubs && !records.is_empty() && more).then_some(end),
        })
    }

    pub(crate) fn plex_details(&self, key: &str) -> Result<Details> {
        let reply = std::thread::scope(|scope| {
            if self.plex_watched.get().is_none() {
                scope.spawn(|| self.read_plex_watched_settings());
            }
            self.get(&format!(
                "library/metadata/{key}?includeMarkers=1&includeGuids=1"
            ))
        })?;
        let c = &reply["MediaContainer"];
        let [row] = rows(c, "Metadata") else {
            bail!("No matching title")
        };
        let card = item(row, false, scalar(c, "librarySectionID"))?;
        ensure!(card.id == key, "Plex returned a different item");
        let mut versions = vec![];
        for media in rows(row, "Media") {
            let [part] = rows(media, "Part") else {
                continue;
            };
            let Some(path) = media_path(part, "library/parts/") else {
                continue;
            };
            let Some(version) = scalar(media, "id") else {
                continue;
            };
            let video = rows(part, "Stream")
                .iter()
                .find(|t| t["streamType"] == 1)
                .unwrap_or(&Value::Null);
            let positive = |field: &str| {
                media[field]
                    .as_u64()
                    .filter(|n| *n > 0)
                    .or_else(|| video[field].as_u64().filter(|n| *n > 0))
            };
            let dolby_vision_profile = scalar(video, "DOVIProfile")
                .and_then(|p| p.parse::<u8>().ok())
                .filter(|p| *p > 0);
            let flag = |key: &str| {
                video[key] == true
                    || video[key] == 1
                    || matches!(video[key].as_str(), Some("true" | "1"))
            };
            let hdr_format = if dolby_vision_profile.is_some() || flag("DOVIPresent") {
                Some(HdrFormat::DolbyVision)
            } else if flag("HDR10PlusPresent") {
                Some(HdrFormat::Hdr10Plus)
            } else {
                match scalar(video, "colorTrc")
                    .map(|s| s.to_ascii_lowercase())
                    .as_deref()
                {
                    Some("smpte2084" | "16") => Some(HdrFormat::Hdr10),
                    Some("arib-std-b67" | "18") => Some(HdrFormat::Hlg),
                    Some("bt709" | "smpte170m" | "bt470bg" | "iec61966-2-1" | "1" | "6") => {
                        Some(HdrFormat::Sdr)
                    }
                    _ => None,
                }
            };
            let mut audio: Vec<_> = rows(part, "Stream")
                .iter()
                .filter(|t| t["streamType"] == 2)
                .map(|t| {
                    AudioFormat::from_stream(
                        &t["codec"],
                        &t["channels"],
                        &t["audioChannelLayout"],
                        &t["profile"],
                    )
                })
                .collect();
            if audio.is_empty() {
                let summary = AudioFormat::from_stream(
                    &media["audioCodec"],
                    &media["audioChannels"],
                    &Value::Null,
                    &media["audioProfile"],
                );
                if summary.codec.is_some() || summary.channels.is_some() {
                    audio.push(summary);
                }
            }
            let subtitles = rows(part, "Stream")
                .iter()
                .filter(|t| t["streamType"] == 3)
                .filter_map(|t| {
                    Some(Sidecar {
                        path: media_path(t, "library/streams/")?,
                        language: t["languageCode"].as_str().unwrap_or("und").into(),
                        title: t["displayTitle"].as_str().unwrap_or("External").into(),
                        index: None,
                    })
                })
                .collect();
            let codec = format_id(&media["videoCodec"]).or_else(|| format_id(&video["codec"]));
            let size_bytes = file_size(&part["size"]);
            versions.push(Version {
                id: version,
                width: positive("width"),
                height: positive("height"),
                bitrate_bps: positive("bitrate").and_then(|n| n.checked_mul(1000)),
                hdr: hdr_format.map(|f| f != HdrFormat::Sdr),
                hdr_format,
                dolby_vision_profile,
                label: version_label(
                    positive("height"),
                    codec.as_deref(),
                    format_id(&media["audioCodec"]).as_deref(),
                ),
                codec,
                audio,
                duration: media["duration"].as_u64().unwrap_or(card.duration),
                size_bytes,
                original: size_bytes
                    .and_then(|size| crate::downloads::Original::new(size, scalar(part, "id"))),
                container: format_id(&media["container"]).or_else(|| format_id(&part["container"])),
                path,
                subtitles,
            });
        }
        let tags = |field| {
            rows(row, field)
                .iter()
                .filter_map(|t| t["tag"].as_str().map(str::to_owned))
                .take(12)
                .collect()
        };
        let cast = billing(
            [("Role", "actor"), ("Director", "director")]
                .into_iter()
                .flat_map(|(field, job)| {
                    rows(row, field).iter().filter_map(move |person| {
                        let name = person["tag"].as_str()?.trim();
                        if name.is_empty() {
                            return None;
                        }
                        let tag = scalar(person, "id")
                            .and_then(|id| id.parse::<std::num::NonZeroU64>().ok());
                        let portrait = person["thumb"].as_str().and_then(|url| {
                            PORTRAITS.iter().find_map(|(prefix, origin)| {
                                let path = url.strip_prefix(origin)?;
                                valid_path(path).then(|| format!("{prefix}{path}"))
                            })
                        });
                        Some(Person {
                            id: tag.map(|id| format!("{job}:{id}")),
                            name: name.into(),
                            role: person["role"]
                                .as_str()
                                .map(str::trim)
                                .filter(|r| !r.is_empty())
                                .map(str::to_owned),
                            director: job == "director",
                            portrait,
                        })
                    })
                }),
        );
        let mut credits = vec![];
        let mut intro = None;
        for marker in rows(row, "Marker") {
            if let (Some(start), Some(end)) = (
                marker["startTimeOffset"].as_u64(),
                marker["endTimeOffset"].as_u64(),
            ) && start < end
            {
                match marker["type"].as_str() {
                    Some("intro") => intro = Some((start, end)),
                    Some("credits") => credits.push(Credits {
                        start,
                        end,
                        final_roll: marker["final"] == true || marker["final"] == 1,
                    }),
                    _ => {}
                }
            }
        }
        Ok(Details {
            snapshot: None,
            edition: card.edition.clone(),
            item: card,
            summary: row["summary"].as_str().unwrap_or_default().into(),
            genres: tags("Genre"),
            people: tags("Role"),
            cast,
            versions,
            guid: text(row, "guid").unwrap_or(key).into(),
            play_count: row["viewCount"].as_u64().unwrap_or(0),
            credits,
            intro,
        })
    }

    pub(crate) fn plex_show_logo(&self, show: &str) -> Result<Option<String>> {
        let reply = self.get(&format!("library/metadata/{}", id(show)?))?;
        let [row] = rows(&reply["MediaContainer"], "Metadata") else {
            bail!("No matching show")
        };
        ensure!(
            row["type"] == "show" && scalar(row, "ratingKey").as_deref() == Some(show),
            "Plex returned a different show"
        );
        Ok(logo(row))
    }

    pub(crate) fn plex_logo(&self, key: &str) -> Result<RequestBuilder> {
        ensure!(local_image(key), "Invalid Plex logo");
        Ok(self
            .request(
                Method::GET,
                "photo/:/transcode?minSize=0&upscale=0&format=png",
            )?
            .query(&[("url", key)]))
    }

    pub(crate) fn plex_portrait(&self, key: &str) -> Result<RequestBuilder> {
        let url = PORTRAITS
            .iter()
            .find_map(|(prefix, origin)| {
                let path = key.strip_prefix(prefix)?;
                valid_path(path).then(|| format!("{origin}{path}"))
            })
            .context("Invalid Plex portrait")?;
        Ok(self
            .request(
                Method::GET,
                "photo/:/transcode?minSize=1&upscale=0&format=jpeg",
            )?
            .query(&[("url", url)]))
    }
}

// Only PMS sees its credentials. Neither the host nor a cached key supplies a destination.
const PORTRAITS: [(&str, &str); 2] = [
    ("p:", "https://metadata-static.plex.tv/"),
    ("t:", "https://image.tmdb.org/t/p/"),
];

fn media_path(row: &Value, prefix: &str) -> Option<String> {
    let key = row["key"].as_str()?.strip_prefix('/')?;
    valid_path(key.strip_prefix(prefix)?).then(|| key.to_string())
}

fn valid_path(path: &str) -> bool {
    path.split('/').all(|s| {
        !matches!(s, "" | "." | "..")
            && s.bytes()
                .all(|b| b.is_ascii_alphanumeric() || b".-_".contains(&b))
    })
}

pub(crate) fn local_image(key: &str) -> bool {
    key.strip_prefix('/').is_some_and(valid_path)
}

fn logo(row: &Value) -> Option<String> {
    let image = rows(row, "Image")
        .iter()
        .find(|i| i["type"] == "clearLogo")?;
    image["url"]
        .as_str()
        .filter(|s| local_image(s))
        .map(str::to_owned)
}

fn item(row: &Value, library: bool, parent: Option<String>) -> Result<Item> {
    let kind = match (library, text(row, "type")?) {
        (true, "show" | "movie") => Kind::Library,
        (false, "movie") => Kind::Movie,
        (false, "episode") => Kind::Episode,
        (false, "show") => Kind::Series,
        (false, "season") => Kind::Season,
        (false, "collection") => Kind::Collection,
        (false, "playlist") if row["playlistType"] == "video" => Kind::Playlist,
        _ => bail!("Not a video item"),
    };
    let key =
        scalar(row, if library { "key" } else { "ratingKey" }).context("Missing local item")?;
    let series = match kind {
        Kind::Library if row["type"] == "show" => Some(key.clone()),
        Kind::Episode => scalar(row, "grandparentRatingKey"),
        Kind::Season => scalar(row, "parentRatingKey"),
        _ => None,
    };
    let revision = |field: &str| {
        row[field]
            .as_str()
            .filter(|s| local_image(s))
            .map(str::to_owned)
    };
    let (poster, poster_revision) = if row["grandparentThumb"].is_string() && series.is_some() {
        (series.clone(), revision("grandparentThumb"))
    } else {
        (
            row["thumb"].is_string().then(|| key.clone()),
            revision("thumb"),
        )
    };
    let watched = match row["leafCount"].as_u64() {
        Some(n) if n > 0 => row["viewedLeafCount"] == n,
        _ => row["viewCount"].as_u64().unwrap_or(0) > 0,
    };
    let year = row["year"].as_u64();
    let total_episodes = match kind {
        Kind::Series | Kind::Season => row["leafCount"].as_u64(),
        _ => None,
    };
    let ids = row["guid"]
        .as_str()
        .into_iter()
        .chain(rows(row, "Guid").iter().filter_map(|v| v["id"].as_str()))
        .filter_map(|guid| guid.split_once("://"));
    Ok(Item {
        id: key,
        work_ids: work_ids(&kind, ids),
        edition: row["editionTitle"].as_str().map(str::to_owned),
        title: text(row, "title")?.into(),
        kind,
        library: scalar(row, "librarySectionID").or(parent),
        series,
        series_title: row["grandparentTitle"].as_str().map(str::to_owned),
        season: row["parentIndex"].as_u64(),
        number: row["index"].as_u64(),
        episode_end: row["indexEnd"].as_u64(),
        last_played: row["lastViewedAt"]
            .as_i64()
            .and_then(|v| v.checked_mul(1000)),
        year,
        release_date: release_date(&row["originallyAvailableAt"], year),
        unwatched_episodes: total_episodes
            .and_then(|n| n.checked_sub(row["viewedLeafCount"].as_u64()?)),
        total_episodes,
        duration: row["duration"].as_u64().unwrap_or(0),
        resume: row["viewOffset"].as_u64().unwrap_or(0),
        watched,
        favorite: false,
        poster,
        poster_revision,
        backdrop_revision: revision("grandparentArt").or_else(|| revision("art")),
        logo: logo(row),
    })
}
