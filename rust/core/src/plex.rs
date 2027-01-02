use crate::{LibraryFilter, catalog::*, identity::*, library::Choice, profiles::Provider};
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

mod describe;
mod watchlist;

pub use describe::DescribeMatch;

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

impl crate::Playback {
    /// `None` means the websites are not offered; an empty list means this title cannot be shared.
    pub fn subtitle_websites(&self) -> Option<Vec<(&'static str, String)>> {
        if !self.can_search_stremio() {
            return None;
        }
        let item = &self.item;
        let episode = item.kind == Kind::Episode;
        let name = if episode {
            item.series_title.as_deref().unwrap_or("")
        } else {
            &item.title
        }
        .trim();
        let lower = name.to_ascii_lowercase();
        let server = self.server();
        let credentials = &server.auth;
        let looks_like_ip = name
            .split(|c: char| !c.is_ascii_hexdigit() && c != ':' && c != '.')
            .any(|part| part.trim_matches('.').parse::<std::net::IpAddr>().is_ok());
        let looks_like_file = name.rsplit_once('/').is_some_and(|(_, tail)| {
            tail.rsplit_once('.').is_some_and(|(_, ext)| {
                (2..=4).contains(&ext.len())
                    && ext.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
            })
        });
        if name.is_empty()
            || name.len() > 1400
            || name.chars().any(char::is_control)
            || name.starts_with('/')
            || name.contains(['\\', '@'])
            || name.contains("://")
            || lower.contains("x-plex-token")
            || looks_like_file
            || looks_like_ip
            || server
                .base
                .host_str()
                .is_some_and(|host| lower.contains(host))
            || std::iter::once(credentials.token.as_str())
                .chain(credentials.plex.as_ref().map(|a| a.token.as_str()))
                .any(|token| !token.is_empty() && name.contains(token))
        {
            return Some(vec![]);
        }
        let mut query = name.replace('/', " ");
        if episode {
            let (Some(season), Some(number)) = (item.season, item.number) else {
                return Some(vec![]);
            };
            query.push_str(&format!(" S{season:02}E{number:02}"));
        }
        // Form-encode the term once, including when the provider uses it in a path segment.
        let mut carrier = reqwest::Url::parse("https://www.subtitlecat.com/").ok()?;
        carrier.query_pairs_mut().append_key_only(&query);
        let encoded = carrier.query()?.replace('+', "%20");
        let websites = vec![
            (
                "Subtitle Cat",
                format!("https://www.subtitlecat.com/?search={encoded}"),
            ),
            (
                "OpenSubtitles.org",
                format!("https://www.opensubtitles.org/en/search2/moviename-{encoded}"),
            ),
            (
                "Addic7ed",
                format!("https://www.addic7ed.com/search.php?search={encoded}"),
            ),
        ];
        Some(if websites.iter().any(|(_, url)| url.len() > 1500) {
            vec![]
        } else {
            websites
        })
    }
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

fn title_ratings(row: &Value) -> Vec<TitleRating> {
    let external_id = |prefix: &str, valid: fn(&str) -> bool| {
        let mut ids = std::iter::once(&row["guid"])
            .chain(rows(row, "Guid").iter().map(|guid| &guid["id"]))
            .filter_map(Value::as_str)
            .filter_map(|url| url.strip_prefix(prefix))
            .filter(|id| valid(id));
        let first = ids.next()?;
        ids.all(|id| id == first).then_some(first)
    };
    let imdb = external_id("imdb://", |id| {
        id.strip_prefix("tt")
            .is_some_and(|n| (7..=10).contains(&n.len()) && n.bytes().all(|c| c.is_ascii_digit()))
    });
    let tmdb = external_id("tmdb://", |id| {
        !id.is_empty()
            && id.len() <= 10
            && !id.starts_with('0')
            && id.bytes().all(|c| c.is_ascii_digit())
    });
    let kind = match row["type"].as_str() {
        Some("movie") => Some("movie"),
        Some("show") => Some("tv"),
        _ => None,
    };
    let rating = |image: &Value, flavor: Option<&str>, raw: &Value| {
        let image = image.as_str().unwrap_or_default();
        let source = image
            .split_once("://")
            .map(|(source, _)| source)
            .or(flavor)
            .unwrap_or("rating")
            .to_ascii_lowercase();
        let audience = flavor == Some("audience")
            || image.ends_with(".upright")
            || image.ends_with(".spilled");
        let url = match source.as_str() {
            "imdb" => imdb.map(|id| format!("https://www.imdb.com/title/{id}/reviews/")),
            "tmdb" | "themoviedb" => kind
                .zip(tmdb)
                .map(|(kind, id)| format!("https://www.themoviedb.org/{kind}/{id}/reviews")),
            _ => None,
        };
        TitleRating::new(
            &source,
            raw.as_f64().or_else(|| raw.as_str()?.parse().ok())?,
            audience,
            url,
        )
    };
    let ratings: Vec<_> = rows(row, "Rating")
        .iter()
        .filter_map(|r| rating(&r["image"], r["type"].as_str(), &r["value"]))
        .collect();
    if !ratings.is_empty() {
        return ratings;
    }
    [
        rating(&row["ratingImage"], Some("critic"), &row["rating"]),
        rating(
            &row["audienceRatingImage"],
            Some("audience"),
            &row["audienceRating"],
        ),
    ]
    .into_iter()
    .flatten()
    .collect()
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

fn matches_search(wanted: &[String], joined: &str, text: &str) -> bool {
    let words = search_words(text);
    wanted
        .iter()
        .all(|w| words.iter().any(|s| s.starts_with(w)))
        || words.concat().starts_with(joined)
}

fn credit_filter(kind: SearchKind, filter: &str) -> Option<(&str, u64)> {
    let (field, value) = filter.split_once('=')?;
    let allowed = match kind {
        SearchKind::PersonSearch => matches!(field, "actor" | "director" | "writer" | "producer"),
        SearchKind::Genre => field == "genre",
        SearchKind::Collection => false,
    };
    let value = value.parse::<std::num::NonZeroU64>().ok()?.get();
    allowed.then_some((field, value))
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
                plex_owned: row["owned"].as_bool(),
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
    pub fn matches(&self, server: &Server) -> bool {
        server.provider() == Provider::Plex
            && self.auth.account == server.auth.account
            && self.auth.viewer == server.auth.viewer
            && self.auth.machine == server.auth.machine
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
                let page = server.plex_page(&Query::new(Browse::Libraries), false)?;
                *server.first_libraries.lock().unwrap() = Some((Instant::now(), page));
                return Ok(server);
            }
        }
        bail!("No secure connection to this Plex server")
    }
}

impl Server {
    pub fn same_plex_viewer(&self, other: &Self) -> bool {
        self.provider() == Provider::Plex
            && other.provider() == Provider::Plex
            && self.auth.device == other.auth.device
            && self.auth.account == other.auth.account
            && self.auth.viewer == other.auth.viewer
    }

    fn account(&self) -> Result<&Account> {
        self.auth.plex.as_ref().context("Requires Plex")
    }
    pub(crate) fn owns_plex_server(&self) -> Result<bool> {
        if let Some(owned) = self.auth.plex_owned {
            return Ok(owned);
        }
        Ok(self.plex_choices()?.into_iter().any(|s|
            s.auth.machine == self.auth.machine && s.auth.plex_owned == Some(true)))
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

    pub(crate) fn plex_library_choices(
        &self,
        library: &Item,
        filter: LibraryFilter,
    ) -> Result<Vec<Choice>> {
        let kind = match (library.series.is_some(), filter) {
            (false, _) => 1,
            (true, LibraryFilter::Resolution) => 4,
            (true, _) => 2,
        };
        let path = format!("library/sections/{}/{}", id(&library.id)?, filter.name());
        let reply = json(self.request(Method::GET, &path)?.query(&[("type", kind)]))?;
        let container = &reply["MediaContainer"];
        ensure!(
            container["Directory"].is_array() || container["size"] == 0,
            "Invalid Plex library choices"
        );
        Ok(rows(container, "Directory")
            .iter()
            .filter_map(|row| {
                let key = row["key"]
                    .as_str()
                    .map(str::to_owned)
                    .or_else(|| scalar(row, "key"))?;
                let label = row["title"]
                    .as_str()
                    .map(str::to_owned)
                    .unwrap_or_else(|| key.clone());
                Some(Choice { key, label })
            })
            .collect())
    }

    pub(crate) fn plex_page(&self, q: &Query, random: bool) -> Result<Page> {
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
        let mut refinements = Vec::new();
        let path = match &q.browse {
            Browse::Libraries => "library/sections/all".into(),
            Browse::Resume => "hubs/continueWatching?count=30".into(),
            Browse::Recent => "library/all?type=1,2&sort=addedAt:desc".into(),
            Browse::NextUp | Browse::Favorites => return Ok(Page::default()),
            Browse::Search(term) | Browse::SearchAll(term) => {
                wanted = search_words(term);
                if wanted.is_empty() {
                    return Ok(Page::default());
                }
                "hubs/search?limit=24".into()
            }
            Browse::Tagged(kind, tags) => return self.plex_tagged(*kind, tags),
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
                        for (filter, label) in [
                            (LibraryFilter::Genre, q.filters.genre.clone()),
                            (
                                LibraryFilter::Year,
                                q.filters.year.map(|year| year.to_string()),
                            ),
                            (LibraryFilter::Resolution, q.filters.resolution.clone()),
                            (LibraryFilter::Collection, q.filters.collection.clone()),
                        ] {
                            if let Some(label) = label {
                                let Some(value) = self.local_filter_key(p, filter, &label)? else {
                                    bail!("This library filter is no longer available");
                                };
                                let field =
                                    if p.series.is_some() && filter == LibraryFilter::Resolution {
                                        "episode.resolution"
                                    } else {
                                        filter.name()
                                    };
                                refinements.push((field, value));
                            }
                        }
                        if q.filters.hdr {
                            refinements.push((
                                if p.series.is_some() {
                                    "episode.hdr"
                                } else {
                                    "hdr"
                                },
                                "1".into(),
                            ));
                        }
                        let field = match q.order {
                            Order::Title | Order::Reverse => "titleSort",
                            Order::Newest => "addedAt",
                            Order::Year => "year",
                            Order::ReleaseDate => "originallyAvailableAt",
                            Order::Rating => "audienceRating",
                            Order::LastWatched => "lastViewedAt",
                        };
                        let direction = if q.descending() { ":desc" } else { "" };
                        let tie = if q.order == Order::ReleaseDate {
                            ",titleSort:asc"
                        } else {
                            ""
                        };
                        let filter = if !q.unwatched {
                            ""
                        } else if p.series.is_some() {
                            "&unwatchedLeaves=1"
                        } else {
                            "&unwatched=1"
                        };
                        if random {
                            format!("library/sections/{key}/all?sort=random{filter}")
                        } else {
                            format!("library/sections/{key}/all?sort={field}{direction}{tie}{filter}")
                        }
                    }
                    Kind::Collection => format!("library/collections/{key}/items"),
                    Kind::Playlist => format!("playlists/{key}/items"),
                    Kind::Series | Kind::Season => format!("library/metadata/{key}/children"),
                    _ => bail!("Choose a folder"),
                }
            }
        };
        let mut req = self.request(Method::GET, &path)?.query(&refinements).query(&[
            ("includeGuids", "1"),
            ("excludeFields", "summary"),
            ("excludeElements", "Media,Genre,Collection,Director,Writer,Role,UltraBlurColors,Country,Rating,Label,Producer"),
        ]);
        if let Browse::Search(term) | Browse::SearchAll(term) = &q.browse {
            req = req.query(&[("query", term.trim())])
        }
        let hubs = matches!(
            q.browse,
            Browse::Search(_) | Browse::SearchAll(_) | Browse::Resume
        );
        if !hubs {
            req = req.query(&[
                ("X-Plex-Container-Start", q.offset),
                ("X-Plex-Container-Size", if random { QUEUE_LIMIT } else { PAGE }),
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
        let series = match &q.browse {
            Browse::Episodes(show) => Some(show.as_str()),
            Browse::Children(p) if p.kind == Kind::Series => Some(p.id.as_str()),
            Browse::Children(p) if p.kind == Kind::Season => p.series.as_deref(),
            _ => None,
        };
        let items = records
            .iter()
            .chain(rows(c, "Hub").iter().flat_map(|h| rows(h, "Metadata")))
            .filter(|row| {
                wanted.is_empty()
                    || ["title", "originalTitle"].iter().any(|key| {
                        let Some(title) = row[*key].as_str() else {
                            return false;
                        };
                        matches_search(&wanted, &joined, title)
                    })
            })
            .filter_map(|r| item(r, libraries, parent.clone(), series).ok())
            .filter(|card| {
                !matches!(q.browse, Browse::Search(_) | Browse::SearchAll(_))
                    || matches!(card.kind, Kind::Movie | Kind::Series | Kind::Episode)
            })
            .filter(|card| !hubs || seen.insert(card.id.clone()))
            .collect();
        let end = q.offset + records.len();
        let more = c["totalSize"]
            .as_u64()
            .map_or(records.len() == PAGE, |n| n > end as u64);
        let mut groups: Vec<SearchGroup> = vec![];
        if matches!(q.browse, Browse::SearchAll(_)) && q.offset == 0 {
            for hub in rows(c, "Hub") {
                let kind = match hub["type"].as_str() {
                    Some("actor" | "director" | "writer" | "producer") => SearchKind::PersonSearch,
                    Some("genre") => SearchKind::Genre,
                    _ => continue,
                };
                for row in rows(hub, "Directory") {
                    let (Some(name), Some(filter)) = (row["tag"].as_str(), row["filter"].as_str())
                    else {
                        continue;
                    };
                    if !matches_search(&wanted, &joined, name)
                        || credit_filter(kind, filter).is_none()
                    {
                        continue;
                    }
                    if let Some(group) = groups
                        .iter_mut()
                        .find(|g| g.kind == kind && g.title == name)
                    {
                        if !group.id.split(',').any(|id| id == filter) {
                            group.id.push(',');
                            group.id.push_str(filter);
                        }
                    } else {
                        groups.push(SearchGroup {
                            id: filter.into(),
                            title: name.into(),
                            kind,
                            item: None,
                        });
                    }
                }
            }
            let mut holders = Vec::new();
            if rows(c, "Hub")
                .iter()
                .any(|h| h["type"] == "collection" && !rows(h, "Directory").is_empty())
            {
                let mut query = Query::new(Browse::Collections);
                while let Ok(page) = self.plex_page(&query, false) {
                    holders.extend(page.items);
                    let Some(next) = page.next.filter(|next| *next > query.offset) else {
                        break;
                    };
                    query.offset = next;
                }
            }
            holders.extend(
                rows(c, "Hub")
                    .iter()
                    .flat_map(|h| rows(h, "Metadata"))
                    .filter_map(|row| item(row, false, None, None).ok())
                    .filter(|i| i.kind == Kind::Playlist),
            );
            groups.extend(
                holders
                    .into_iter()
                    .filter(|i| matches_search(&wanted, &joined, &i.title))
                    .map(|i| SearchGroup {
                        id: i.id.clone(),
                        title: i.title.clone(),
                        kind: SearchKind::Collection,
                        item: Some(i),
                    }),
            );
            groups.sort_by_key(|g| match g.kind {
                SearchKind::PersonSearch => 0,
                SearchKind::Collection => 1,
                SearchKind::Genre => 2,
            });
            groups.truncate(12);
        }
        Ok(Page {
            items,
            next: (!hubs && !records.is_empty() && more).then_some(end),
            groups,
            search_libraries: vec![],
            ratings: vec![],
            extras: vec![],
        })
    }

    pub(crate) fn plex_home_rows(&self) -> Result<Vec<HomeRow>> {
        let reply = self.get("hubs/promoted?count=20&includeGuids=1")?;
        let container = &reply["MediaContainer"];
        ensure!(
            container["Hub"].is_array()
                || (container.get("Hub").is_none() && container["size"] == 0),
            "Invalid Plex Home rows"
        );
        let mut seen = HashSet::new();
        Ok(rows(container, "Hub")
            .iter()
            .filter_map(|hub| {
                let id = hub["hubIdentifier"]
                    .as_str()
                    .or_else(|| hub["key"].as_str())?;
                let name = id.to_ascii_lowercase();
                if name.contains("continue") || name.contains("ondeck") || !seen.insert(id) {
                    return None;
                }
                let title = hub["title"].as_str()?.to_owned();
                let items = rows(hub, "Metadata")
                    .iter()
                    .filter_map(|r| item(r, false, scalar(r, "librarySectionID"), None).ok())
                    .collect();
                Some(HomeRow {
                    id: format!("plex:{id}"),
                    title,
                    items,
                    failed: hub.get("Metadata").is_some_and(|v| !v.is_array()),
                })
            })
            .collect())
    }

    fn plex_tagged(&self, kind: SearchKind, tags: &str) -> Result<Page> {
        let filters = tags
            .split(',')
            .map(|tag| credit_filter(kind, tag).context("Invalid search result"))
            .collect::<Result<Vec<_>>>()?;
        let types: &[&str] = if kind == SearchKind::Genre {
            &["1", "2"]
        } else {
            &["1", "2", "4"]
        };
        let mut seen = HashSet::new();
        let mut page = Page::default();
        for (field, value) in filters {
            for ty in types {
                let mut offset = 0;
                loop {
                    let reply = json(
                        self.request(Method::GET, "library/all")?
                            .query(&[("type", *ty), ("sort", "originallyAvailableAt:desc")])
                            .query(&[
                                (field, value),
                                ("X-Plex-Container-Start", offset),
                                ("X-Plex-Container-Size", PAGE as u64),
                            ])
                            .query(&[
                                ("includeGuids", "1"),
                                (
                                    "excludeElements",
                                    "Media,Genre,Collection,Director,Writer,Role",
                                ),
                            ]),
                    )?;
                    let container = &reply["MediaContainer"];
                    ensure!(container.is_object(), "Invalid Plex catalogue");
                    let records = rows(container, "Metadata");
                    page.items.extend(
                        records
                            .iter()
                            .filter_map(|r| item(r, false, None, None).ok())
                            .filter(|i| seen.insert(i.id.clone())),
                    );
                    offset += records.len() as u64;
                    if records.is_empty()
                        || !container["totalSize"]
                            .as_u64()
                            .map_or(records.len() == PAGE, |n| n > offset)
                    {
                        break;
                    }
                }
            }
        }
        page.items.sort_by_key(|item| std::cmp::Reverse(item.year));
        Ok(page)
    }

    /// Hide this Plex entry without writing watch state or its bookmark.
    pub fn remove_from_continue_watching(&self, key: &str) -> Result<()> {
        ensure!(
            self.provider() == Provider::Plex,
            "Only Plex supports removing this title"
        );
        let key = key
            .parse::<std::num::NonZeroU64>()
            .context("Invalid Plex title")?;
        send(
            self.request(Method::PUT, "actions/removeFromContinueWatching")?
                .query(&[("ratingKey", key.get())]),
        )
        .map_err(|error| {
            if error.chain().any(|cause| {
                cause
                    .downcast_ref::<reqwest::Error>()
                    .is_some_and(reqwest::Error::is_timeout)
            }) {
                RequestError::TimedOut.into()
            } else {
                error
            }
        })?;
        Ok(())
    }

    pub(crate) fn plex_details(&self, key: &str) -> Result<Details> {
        let reply = std::thread::scope(|scope| {
            if self.plex_watched.get().is_none() {
                scope.spawn(|| self.read_plex_watched_settings());
            }
            self.get(&format!(
                "library/metadata/{key}?includeMarkers=1&includeGuids=1&includeChapters=1"
            ))
        })?;
        let c = &reply["MediaContainer"];
        let [row] = rows(c, "Metadata") else {
            bail!("No matching title")
        };
        let card = item(row, false, scalar(c, "librarySectionID"), None)?;
        ensure!(card.id == key, "Plex returned a different item");
        let mut versions = vec![];
        for media in rows(row, "Media") {
            let parts = rows(media, "Part");
            let Some(part) = parts.first() else {
                continue;
            };
            let Some(version) = scalar(media, "id") else {
                continue;
            };
            let split = parts.len() > 1;
            let (source, duration) = if !split {
                let Some(path) = media_path(part, "library/parts/") else {
                    continue;
                };
                (
                    VersionMedia::Single(path),
                    media["duration"].as_u64().unwrap_or(card.duration),
                )
            } else if card.kind == Kind::Movie {
                let Some(joined) = split_media(parts) else {
                    continue;
                };
                joined
            } else {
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
            // Sidecar offsets and Plex stream IDs only describe their own part.
            let single_tracks = if split { &[] } else { rows(part, "Stream") };
            let subtitles = single_tracks
                .iter()
                .filter(|t| t["streamType"] == 3)
                .filter_map(|t| {
                    Some(Sidecar {
                        path: media_path(t, "library/streams/")?,
                        sami: t["codec"].as_str().is_some_and(|codec| {
                            codec.eq_ignore_ascii_case("smi") || codec.eq_ignore_ascii_case("sami")
                        }),
                        language: t["languageTag"]
                            .as_str()
                            .or_else(|| t["languageCode"].as_str())
                            .unwrap_or("und")
                            .into(),
                        title: t["displayTitle"].as_str().unwrap_or("External").into(),
                        index: scalar(t, "id").and_then(|n| n.parse().ok()),
                    })
                })
                .collect();
            let codec = format_id(&media["videoCodec"]).or_else(|| format_id(&video["codec"]));
            let size_bytes = parts
                .iter()
                .try_fold(0u64, |sum, part| sum.checked_add(file_size(&part["size"])?));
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
                subtitle_tracks: single_tracks
                    .iter()
                    .filter(|t| t["streamType"] == 3)
                    .map(|t| SubtitleFormat {
                        codec: format_id(&t["codec"]),
                        language: format_id(&t["languageCode"]),
                        forced: t["forced"] == true || t["forced"] == 1,
                        external: !t["key"].is_null(),
                    })
                    .collect(),
                duration,
                size_bytes,
                original: size_bytes
                    .filter(|_| !split)
                    .and_then(|size| crate::downloads::Original::new(size, scalar(part, "id"))),
                container: format_id(&media["container"]).or_else(|| format_id(&part["container"])),
                media: Some(source),
                jellyfin_revision: None,
                subtitles,
                plex_tracks: [2, 3].map(|kind| {
                    single_tracks
                        .iter()
                        .filter(|s| s["streamType"] == kind && s["key"].is_null())
                        .filter_map(|s| scalar(s, "id")?.parse::<i64>().ok())
                        .collect()
                }),
                #[cfg(feature = "cast")]
                cast_tracks: if split {
                    Default::default()
                } else {
                    crate::cast::tracks::CastTracks::plex(part)
                },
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
            jellyfin_part_count: None,
            edition: card.edition.clone(),
            item: card,
            summary: row["summary"].as_str().unwrap_or_default().into(),
            genres: tags("Genre"),
            people: tags("Role"),
            cast,
            ratings: title_ratings(row),
            extras: vec![],
            versions,
            guid: text(row, "guid").unwrap_or(key).into(),
            play_count: row["viewCount"].as_u64().unwrap_or(0),
            credits,
            intro,
            chapters: {
                let mut chapters: Vec<_> = rows(row, "Chapter")
                    .iter()
                    .take(256)
                    .filter_map(|row| {
                        Some(Chapter {
                            start: scalar(row, "startTimeOffset")?.parse().ok()?,
                            name: row["tag"]
                                .as_str()
                                .filter(|name| !name.trim().is_empty())
                                .map(|name| name.chars().take(128).collect()),
                            image: None,
                        })
                    })
                    .collect();
                chapters.sort_by_key(|chapter| chapter.start);
                chapters
            },
        })
    }

    pub(crate) fn extras(&self, key: &str) -> Result<Vec<Extra>> {
        if self.provider() == Provider::Jellyfin {
            return self.jellyfin_extras(key);
        }
        let reply = self.get(&format!("library/metadata/{}/extras", id(key)?))?;
        let kinds = [
            ("trailer", "Trailer"),
            ("behindTheScenes", "Behind the scenes"),
            ("deletedScene", "Deleted scene"),
            ("featurette", "Featurette"),
            ("interview", "Interview"),
            ("sceneOrSample", "Scene"),
            ("short", "Short"),
        ];
        let mut seen = HashSet::new();
        let mut extras: Vec<_> = rows(&reply["MediaContainer"], "Metadata")
            .iter()
            .filter_map(|row| {
                let key = scalar(row, "ratingKey")?;
                id(&key).ok()?;
                let title = row["title"].as_str()?.trim();
                if row["type"] != "clip" || title.is_empty() || !seen.insert(key.clone()) {
                    return None;
                }
                let rank = kinds.iter().position(|(code, _)| row["subtype"] == *code);
                Some((
                    rank.unwrap_or(kinds.len()),
                    Extra {
                        id: key,
                        title: title.into(),
                        kind: rank.map_or("Extra", |i| kinds[i].1).into(),
                    },
                ))
            })
            .collect();
        extras.sort_by_key(|(rank, _)| *rank);
        Ok(extras.into_iter().map(|(_, extra)| extra).collect())
    }

    pub fn open_extra(&self, key: &str) -> Result<crate::Playback> {
        if self.provider() == Provider::Jellyfin {
            return self.open_jellyfin_extra(key);
        }
        let reply = self.get(&format!("library/metadata/{}", id(key)?))?;
        let [row] = rows(&reply["MediaContainer"], "Metadata") else {
            bail!("Extra not found");
        };
        ensure!(row["type"] == "clip", "Plex returned a different item");
        let mut clip = item_of_kind(row, Kind::Clip, None, None)?;
        ensure!(clip.id == key, "Plex returned a different item");
        let (_, part) = rows(row, "Media")
            .iter()
            .filter_map(|media| {
                let [part] = rows(media, "Part") else {
                    return None;
                };
                Some((media["width"].as_u64().unwrap_or(0), part))
            })
            .max_by_key(|(width, _)| *width)
            .context("No playable extra")?;
        let origin = if let Some(path) = media_path(part, "library/parts/") {
            crate::playback::Origin::Server(path)
        } else {
            // The initial Plex request stays on the signed-in server. Only the
            // HTTPS redirect is opened publicly, without Plex headers.
            let raw = text(part, "key")?;
            let (path, _) = raw.split_once('?').unwrap_or((raw, ""));
            ensure!(
                path.strip_prefix("/services/iva/assets/")
                    .is_some_and(valid_path),
                "Invalid Plex extra location"
            );
            let reply = response(self.request(Method::GET, raw.trim_start_matches('/'))?)?;
            ensure!(
                reply.status().is_redirection(),
                "Plex did not redirect this extra"
            );
            let target = reqwest::Url::parse(
                reply
                    .headers()
                    .get("location")
                    .context("Missing extra location")?
                    .to_str()?,
            )?;
            ensure!(
                target.scheme() == "https"
                    && target.username().is_empty()
                    && target.password().is_none(),
                "Invalid extra location"
            );
            crate::playback::Origin::Public(target)
        };
        clip.resume = 0;
        clip.watched = false;
        clip.library = None;
        Ok(crate::Playback {
            duration: clip.duration,
            item: clip,
            start: 0,
            media: crate::Media {
                server: self.clone(),
                origin,
            },
            subtitles: vec![],
            intro: None,
            credits: vec![],
            chapters: vec![],
            final_credits: None,
            embedded_audio: vec![],
            embedded_subs: vec![],
            audio_index: None,
            subtitle_index: None,
            guid: String::new(),
            edition: None,
            count: 0,
            completion: None,
            session: String::new(),
            source: String::new(),
            source_dimensions: None,
            direct_stream: false,
            jellyfin_split: None,
        })
    }

    pub(crate) fn plex_show_logo(&self, show: &str, timeout: Duration) -> Result<Option<String>> {
        let reply = json(
            self.request(Method::GET, &format!("library/metadata/{}", id(show)?))?
                .timeout(timeout),
        )?;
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

fn split_media(parts: &[Value]) -> Option<(VersionMedia, u64)> {
    let mut ids = HashSet::new();
    let mut paths = HashSet::new();
    let mut total = 0u64;
    let mut ordered = Vec::with_capacity(parts.len());
    for part in parts {
        let id = scalar(part, "id")?;
        let path = media_path(part, &format!("library/parts/{id}/"))?;
        let duration = part["duration"].as_u64().filter(|&ms| ms > 0)?;
        let unavailable = ["accessible", "exists"].into_iter().any(|field| {
            part[field] == false
                || part[field] == 0
                || matches!(part[field].as_str(), Some("false" | "0"))
        });
        if unavailable || !ids.insert(id) || !paths.insert(path.clone()) {
            return None;
        }
        total = total.checked_add(duration)?;
        ordered.push(Part { path, duration });
    }
    (total <= i64::MAX as u64 / 10000).then(|| (VersionMedia::Split(ordered.into()), total))
}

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

fn item(
    row: &Value,
    library: bool,
    parent: Option<String>,
    scoped_series: Option<&str>,
) -> Result<Item> {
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
    item_of_kind(row, kind, parent, scoped_series)
}

fn item_of_kind(
    row: &Value,
    kind: Kind,
    parent: Option<String>,
    scoped_series: Option<&str>,
) -> Result<Item> {
    let key = scalar(
        row,
        if kind == Kind::Library {
            "key"
        } else {
            "ratingKey"
        },
    )
    .context("Missing local item")?;
    let relative = |rating_key, path_key| {
        scalar(row, rating_key).or_else(|| {
            let path = row[path_key].as_str()?.strip_prefix("/library/metadata/")?;
            id(path).ok().map(str::to_owned)
        })
    };
    let parent_item = relative("parentRatingKey", "parentKey");
    let series = match kind {
        Kind::Library if row["type"] == "show" => Some(key.clone()),
        Kind::Episode => relative("grandparentRatingKey", "grandparentKey")
            .or_else(|| scoped_series.map(str::to_owned)),
        Kind::Season => parent_item
            .clone()
            .or_else(|| scoped_series.map(str::to_owned)),
        _ => None,
    };
    let revision = |field: &str| {
        row[field]
            .as_str()
            .filter(|s| local_image(s))
            .map(str::to_owned)
    };
    let poster = |field: &str, owner: Option<&str>| {
        row[field].as_str().filter(|s| !s.trim().is_empty())?;
        let revision = revision(field);
        (owner.is_some() || revision.is_some())
            .then(|| (Some(owner.unwrap_or(&key).to_owned()), revision))
    };
    let own = || poster("thumb", Some(&key));
    let (poster, poster_revision) = match kind {
        Kind::Episode => poster("grandparentThumb", series.as_deref())
            .or_else(|| poster("parentThumb", parent_item.as_deref()))
            .or_else(own),
        Kind::Season => own().or_else(|| poster("parentThumb", series.as_deref())),
        _ => own(),
    }
    .unwrap_or_default();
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
        library_type: if kind == Kind::Library {
            match row["type"].as_str() {
                Some("movie") => Some(crate::LibraryType::Movies),
                Some("show") => Some(crate::LibraryType::Shows),
                _ => None,
            }
        } else {
            None
        },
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
        added_at: row["addedAt"]
            .as_i64()
            .and_then(|seconds| seconds.checked_mul(1000)),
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
