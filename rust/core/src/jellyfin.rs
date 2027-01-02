use crate::{
    LibraryFilter, LibraryFilters, catalog::*, identity::*, library::Choice, profiles::Provider,
    syncplay,
};
use anyhow::{Context, Result, bail, ensure};
use reqwest::{Method, Url, blocking::RequestBuilder};
use serde_json::{Value, json};
use std::{
    collections::HashSet,
    time::{Duration, Instant},
};

fn matches_format(row: &Value, filters: &LibraryFilters) -> bool {
    let sources = rows(row, "MediaSources");
    let sources = if sources.is_empty() {
        std::slice::from_ref(row)
    } else {
        sources
    };
    sources
        .iter()
        .flat_map(|source| rows(source, "MediaStreams"))
        .any(|video| {
            if video["Type"] != "Video" {
                return false;
            }
            let width = video["Width"].as_u64().unwrap_or_default();
            let height = video["Height"].as_u64().unwrap_or_default();
            let resolution = match (width, height) {
                (3840.., _) | (_, 2160..) => "4K",
                (1920.., _) | (_, 1080..) => "1080p",
                (1280.., _) | (_, 720..) => "720p",
                (0, 0) => "",
                _ => "SD",
            };
            filters
                .resolution
                .as_deref()
                .is_none_or(|wanted| wanted == resolution)
                && (!filters.hdr || video_range(video).is_some_and(|range| range != HdrFormat::Sdr))
        })
}

fn video_range(video: &Value) -> Option<HdrFormat> {
    match video["VideoRangeType"].as_str() {
        Some(
            "DOVI"
            | "DOVIWithHDR10"
            | "DOVIWithHLG"
            | "DOVIWithSDR"
            | "DOVIWithEL"
            | "DOVIWithHDR10Plus"
            | "DOVIWithELHDR10Plus",
        ) => Some(HdrFormat::DolbyVision),
        Some("DOVIInvalid" | "HDR10") if video["Hdr10PlusPresentFlag"] != true => {
            Some(HdrFormat::Hdr10)
        }
        Some("DOVIInvalid") => Some(HdrFormat::Hdr10),
        Some("SDR") => Some(HdrFormat::Sdr),
        Some("HLG") => Some(HdrFormat::Hlg),
        Some("HDR10Plus") => Some(HdrFormat::Hdr10Plus),
        _ if video["Hdr10PlusPresentFlag"] == true => Some(HdrFormat::Hdr10Plus),
        Some("HDR") => Some(HdrFormat::Hdr),
        _ => match video["VideoRange"].as_str() {
            Some("SDR") => Some(HdrFormat::Sdr),
            Some("HDR") => Some(HdrFormat::Hdr),
            _ => None,
        },
    }
}

#[derive(Clone)]
struct Login {
    device: Device,
    base: Url,
    machine: String,
    name: String,
}

#[derive(Clone)]
pub struct QuickConnect {
    login: Login,
    pub code: String,
    secret: String,
    expires: Instant,
}

impl Device {
    fn jellyfin(&self, url: &str, allow_http: bool) -> Result<Login> {
        let base = address(url, allow_http)?;
        let info = json(
            self.http
                .get(base.join("System/Info/Public")?)
                .headers(self.headers(Provider::Jellyfin, None)?),
        )?;
        Ok(Login {
            device: self.clone(),
            base,
            machine: id(text(&info, "Id")?)?.into(),
            name: text(&info, "ServerName")?.into(),
        })
    }

    pub fn password(
        &self,
        url: &str,
        allow_http: bool,
        username: &str,
        password: &str,
    ) -> Result<Server> {
        ensure!(!username.trim().is_empty(), "Enter a username");
        let login = self.jellyfin(url, allow_http)?;
        login.finish(
            "Users/AuthenticateByName",
            json!({"Username":username.trim(),"Pw":password}),
        )
    }

    pub fn quick_connect(&self, url: &str, allow_http: bool) -> Result<QuickConnect> {
        let login = self.jellyfin(url, allow_http)?;
        let reply = json(
            login
                .request(Method::POST, "QuickConnect/Initiate")?
                .json(&json!({})),
        )?;
        Ok(QuickConnect {
            login,
            code: id(text(&reply, "Code")?)?.into(),
            secret: text(&reply, "Secret")?.into(),
            expires: Instant::now() + Duration::from_secs(600),
        })
    }
}

impl Login {
    fn request(&self, method: Method, path: &str) -> Result<RequestBuilder> {
        Ok(self
            .device
            .http
            .request(method, self.base.join(path)?)
            .headers(self.device.headers(Provider::Jellyfin, None)?))
    }

    fn finish(&self, path: &str, body: Value) -> Result<Server> {
        let reply = json(self.request(Method::POST, path)?.json(&body))?;
        ensure!(
            reply["ServerId"] == self.machine,
            "Server identity changed during sign-in"
        );
        let user = text(&reply["User"], "Id")?;
        Server::connect(
            self.device.clone(),
            Credentials {
                provider: Provider::Jellyfin,
                name: self.name.clone(),
                machine: self.machine.clone(),
                viewer: user.into(),
                account: user.into(),
                device: self.device.id.clone(),
                base: self.base.to_string(),
                token: text(&reply, "AccessToken")?.into(),
                plex: None,
                plex_owned: None,
            },
        )
    }
}

impl QuickConnect {
    pub fn poll(&self) -> Result<Option<Server>> {
        ensure!(
            Instant::now() < self.expires,
            "Code expired. Request another one."
        );
        let reply = json(
            self.login
                .request(Method::GET, "QuickConnect/Connect")?
                .query(&[("secret", &self.secret)]),
        )?;
        if !reply["Authenticated"]
            .as_bool()
            .context("Quick Connect unavailable")?
        {
            return Ok(None);
        }
        self.login
            .finish(
                "Users/AuthenticateWithQuickConnect",
                json!({"Secret":self.secret}),
            )
            .map(Some)
    }
}

fn logo(row: &Value, key: &str, series: Option<&str>) -> Option<String> {
    let nonblank = |s: &&str| !s.trim().is_empty();
    if let Some(tag) = row["ImageTags"]["Logo"].as_str().filter(nonblank) {
        return Some(format!("{key}/Logo/{tag}"));
    }
    // A series lookup must not pick up a folder's logo.
    if !matches!(row["Type"].as_str(), Some("Season" | "Episode")) {
        return None;
    }
    let tag = row["ParentLogoImageTag"].as_str().filter(nonblank)?;
    let owner = row["ParentLogoItemId"]
        .as_str()
        .filter(nonblank)
        .or(series)?;
    Some(format!("{}/Logo/{tag}", id(owner).ok()?))
}

fn item(row: &Value, library: Option<&str>, scoped_series: Option<&str>) -> Result<Item> {
    let kind = match text(row, "Type")? {
        "Movie" | "Video" => Kind::Movie,
        "Series" => Kind::Series,
        "Season" => Kind::Season,
        "Episode" => Kind::Episode,
        "BoxSet" => Kind::Collection,
        "Playlist" if row["MediaType"] == "Video" => Kind::Playlist,
        "CollectionFolder" | "UserView"
            if matches!(
                row["CollectionType"].as_str(),
                Some("movies" | "tvshows" | "homevideos" | "mixed" | "") | None
            ) =>
        {
            Kind::Library
        }
        _ => bail!("Not a video item"),
    };
    let key = id(text(row, "Id")?)?;
    let series = row["SeriesId"]
        .as_str()
        .and_then(|s| id(s).ok())
        .or_else(|| {
            if matches!(kind, Kind::Episode | Kind::Season) {
                scoped_series
            } else {
                None
            }
        })
        .or_else(|| {
            if kind == Kind::Season {
                row["ParentId"].as_str().and_then(|s| id(s).ok())
            } else if kind == Kind::Library && row["CollectionType"] == "tvshows" {
                Some(key)
            } else {
                None
            }
        });
    let data = &row["UserData"];
    let year = row["ProductionYear"].as_u64();
    let (total_episodes, unwatched_episodes) = match kind {
        Kind::Series | Kind::Season => {
            // ChildCount on a series counts seasons, not episodes.
            let total = row["RecursiveItemCount"].as_u64();
            let left = data["UnplayedItemCount"]
                .as_u64()
                .filter(|n| total.is_none_or(|t| *n <= t));
            (total, left)
        }
        _ => (None, None),
    };
    let primary = row["ImageTags"]["Primary"]
        .as_str()
        .filter(|s| !s.trim().is_empty());
    let series_primary = row["SeriesPrimaryImageTag"]
        .as_str()
        .filter(|s| !s.trim().is_empty());
    // Resume and episode listings can omit both image tags. The series ID is
    // still enough to request its primary image, with the untagged cache TTL.
    let (poster, poster_revision) = if kind == Kind::Episode
        && series.is_some()
        && (series_primary.is_some() || primary.is_none())
    {
        (series, series_primary)
    } else {
        (primary.map(|_| key), primary)
    };
    let ids = row["ProviderIds"]
        .as_object()
        .into_iter()
        .flatten()
        .filter_map(|(name, value)| Some((name.as_str(), value.as_str()?)));
    Ok(Item {
        id: key.into(),
        work_ids: work_ids(&kind, ids),
        // A Jellyfin media source name is not an edition tag.
        edition: None,
        title: text(row, "Name")?.into(),
        library_type: if kind == Kind::Library {
            match row["CollectionType"].as_str() {
                Some("movies") => Some(crate::LibraryType::Movies),
                Some("tvshows") => Some(crate::LibraryType::Shows),
                _ => None,
            }
        } else {
            None
        },
        kind,
        library: library.map(str::to_owned),
        series: series.map(str::to_owned),
        series_title: row["SeriesName"].as_str().map(str::to_owned),
        season: row["ParentIndexNumber"].as_u64(),
        number: row["IndexNumber"].as_u64(),
        episode_end: row["IndexNumberEnd"].as_u64(),
        last_played: data["LastPlayedDate"]
            .as_str()
            .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
            .map(|d| d.timestamp_millis()),
        year,
        release_date: release_date(&row["PremiereDate"], year),
        added_at: row["DateCreated"]
            .as_str()
            .and_then(|s| chrono::DateTime::parse_from_rfc3339(s).ok())
            .map(|d| d.timestamp_millis()),
        unwatched_episodes,
        total_episodes,
        duration: row["RunTimeTicks"].as_u64().unwrap_or(0) / 10000,
        resume: data["PlaybackPositionTicks"].as_u64().unwrap_or(0) / 10000,
        watched: data["Played"] == true,
        favorite: data["IsFavorite"] == true,
        poster: poster.map(str::to_owned),
        poster_revision: poster_revision.map(str::to_owned),
        backdrop_revision: row["BackdropImageTags"][0]
            .as_str()
            .filter(|s| !s.is_empty())
            .map(str::to_owned),
        logo: logo(row, key, series),
    })
}

impl Server {
    pub(crate) fn jellyfin_extras(&self, key: &str) -> Result<Vec<Extra>> {
        let key = id(key)?;
        let mut seen = HashSet::new();
        let mut extras = Vec::new();
        for (endpoint, fallback) in [("LocalTrailers", "Trailer"), ("SpecialFeatures", "Extra")] {
            let reply = match self.get(&format!(
                "Items/{key}/{endpoint}?userId={}",
                self.auth.viewer
            )) {
                Ok(reply) => reply,
                Err(error) if crate::cache::denied(&error) => return Err(error),
                Err(_) => continue,
            };
            for row in reply.as_array().into_iter().flatten() {
                let Some(key) = row["Id"].as_str().and_then(|key| id(key).ok()) else {
                    continue;
                };
                let Some(title) = row["Name"]
                    .as_str()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                else {
                    continue;
                };
                if !matches!(row["Type"].as_str(), Some("Video" | "Trailer"))
                    || !seen.insert(key.to_owned())
                {
                    continue;
                }
                let kind = match row["ExtraType"].as_str() {
                    Some("Trailer") => "Trailer",
                    Some("BehindTheScenes") => "Behind the scenes",
                    Some("DeletedScene") => "Deleted scene",
                    Some("Featurette") => "Featurette",
                    Some("Interview") => "Interview",
                    Some("Scene" | "Sample") => "Scene",
                    Some("Short") => "Short",
                    _ => fallback,
                };
                extras.push(Extra {
                    id: key.into(),
                    title: title.into(),
                    kind: kind.into(),
                });
            }
        }
        Ok(extras)
    }

    pub(crate) fn open_jellyfin_extra(&self, key: &str) -> Result<crate::Playback> {
        let key = id(key)?;
        let mut row = self.get(&format!("Items/{key}?userId={}", self.auth.viewer))?;
        ensure!(row["Id"] == key, "Jellyfin returned a different item");
        ensure!(
            row["Type"] == "Trailer"
                || row["Type"] == "Video"
                    && row["ExtraType"]
                        .as_str()
                        .is_some_and(|kind| !kind.is_empty()),
            "Not a video extra"
        );
        // Reuse the regular video metadata mapping without exposing trailers in browse.
        row["Type"] = Value::String("Video".into());
        let mut clip = item(&row, None, None)?;
        clip.kind = Kind::Clip;
        clip.resume = 0;
        clip.watched = false;
        clip.library = None;
        Ok(crate::Playback {
            duration: clip.duration,
            item: clip,
            start: 0,
            media: crate::Media {
                server: self.clone(),
                origin: crate::playback::Origin::Server(format!("Videos/{key}/stream?static=true")),
            },
            subtitles: vec![],
            intro: None,
            credits: vec![],
            final_credits: None,
            chapters: vec![],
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

    pub(crate) fn jellyfin_show_logo(
        &self,
        show: &str,
        timeout: Duration,
    ) -> Result<Option<String>> {
        let row = json(
            self.request(
                Method::GET,
                &format!(
                    "Items/{}?userId={}&enableImageTypes=Logo",
                    id(show)?,
                    self.auth.viewer
                ),
            )?
            .timeout(timeout),
        )?;
        ensure!(
            row["Id"] == show && row["Type"] == "Series",
            "Jellyfin returned a different show"
        );
        Ok(logo(&row, show, None))
    }

    pub(crate) fn jellyfin_logo(&self, key: &str) -> Result<RequestBuilder> {
        let (owner, tag) = key.split_once("/Logo/").context("Invalid Jellyfin logo")?;
        ensure!(!tag.trim().is_empty(), "Missing Jellyfin logo revision");
        Ok(self
            .request(Method::GET, &format!("Items/{}/Images/Logo", id(owner)?))?
            .query(&[("tag", tag), ("format", "Png")]))
    }

    /// Refresh the desktop session shown by Jellyfin after restoring a saved login.
    /// Run on a worker. A failed announcement must not invalidate the saved login.
    pub fn report_jellyfin_capabilities(&self) -> Result<()> {
        ensure!(self.provider() == Provider::Jellyfin, "Requires Jellyfin");
        send(self.request(
            Method::POST,
            "Sessions/Capabilities?playableMediaTypes=Video&supportsMediaControl=false",
        )?)?;
        Ok(())
    }

    pub fn syncplay(&self) -> Result<syncplay::Client> {
        ensure!(
            self.provider() == Provider::Jellyfin,
            "SyncPlay requires Jellyfin"
        );
        syncplay::Client::with_identity(
            self.base.as_str(),
            &self.auth.token,
            &self.auth.device,
            &self.device.jellyfin_identity,
        )
        .map_err(anyhow::Error::from_boxed)
    }

    pub fn favorite(&self, item: &str, enabled: bool) -> Result<()> {
        ensure!(
            self.provider() == Provider::Jellyfin,
            "Favorites require Jellyfin"
        );
        let method = if enabled {
            Method::POST
        } else {
            Method::DELETE
        };
        send(self.request(
            method,
            &format!(
                "UserFavoriteItems/{}?userId={}",
                id(item)?,
                self.auth.viewer
            ),
        )?)?;
        Ok(())
    }

    pub(crate) fn jellyfin_library_choices(
        &self,
        library: &Item,
        filter: LibraryFilter,
    ) -> Result<Vec<Choice>> {
        let user = &self.auth.viewer;
        let section = id(&library.id)?;
        let types = if library.series.is_some() {
            "Series"
        } else {
            "Movie,Video"
        };
        let choices = match filter {
            LibraryFilter::Genre => rows(&self.get(&format!("Items/Filters2?userId={user}&parentId={section}&includeItemTypes={types}&recursive=true"))?, "Genres")
                .iter().filter_map(|row| Some(Choice { key: row["Id"].as_str()?.into(), label: row["Name"].as_str()?.into() })).collect(),
            LibraryFilter::Year => rows(&self.get(&format!("Items/Filters?userId={user}&parentId={section}&includeItemTypes={types}"))?, "Years")
                .iter().filter_map(|row| row.as_u64()).map(|year| Choice { key: year.to_string(), label: year.to_string() }).collect(),
            LibraryFilter::Resolution => ["4K", "1080p", "720p", "SD"].into_iter()
                .map(|label| Choice { key: label.into(), label: label.into() }).collect(),
            LibraryFilter::Collection => {
                let mut result = Vec::new();
                let mut query = Query::new(Browse::Collections);
                loop {
                    let page = self.jellyfin_page(&query, false)?;
                    result.extend(page.items.into_iter().map(|item| Choice { key: item.id, label: item.title }));
                    let Some(next) = page.next else { break };
                    query.offset = next;
                }
                result
            }
        };
        Ok(choices)
    }

    fn jellyfin_matching_ids(
        &self,
        path: &str,
        field: &str,
        accepts: impl Fn(&Value) -> bool,
    ) -> Result<HashSet<String>> {
        let mut result = HashSet::new();
        let mut offset = 0;
        loop {
            let reply = json(
                self.request(Method::GET, path)?
                    .query(&[("startIndex", offset), ("limit", 200)]),
            )?;
            let records = reply["Items"]
                .as_array()
                .context("Invalid Jellyfin catalogue")?;
            result.extend(
                records
                    .iter()
                    .filter(|row| accepts(row))
                    .filter_map(|row| row[field].as_str().map(str::to_owned)),
            );
            offset += records.len();
            if records.is_empty()
                || reply["TotalRecordCount"]
                    .as_u64()
                    .map_or(records.len() < 200, |total| offset as u64 >= total)
            {
                return Ok(result);
            }
        }
    }

    pub(crate) fn jellyfin_page(&self, q: &Query, random: bool) -> Result<Page> {
        if let Browse::SearchAll(term) = &q.browse {
            let mut titles = q.clone();
            titles.browse = Browse::Search(term.clone());
            if q.offset != 0 {
                return self.jellyfin_page(&titles, false);
            }
            return std::thread::scope(|scope| {
                let people = scope.spawn(|| self.jellyfin_groups(SearchKind::PersonSearch, term));
                let holders = scope.spawn(|| self.jellyfin_groups(SearchKind::Collection, term));
                let genres = scope.spawn(|| self.jellyfin_groups(SearchKind::Genre, term));
                let mut page = self.jellyfin_page(&titles, false)?;
                page.groups.extend(people.join().unwrap());
                page.groups.extend(holders.join().unwrap());
                page.groups.extend(genres.join().unwrap());
                page.groups.truncate(12);
                Ok(page)
            });
        }
        let user = &self.auth.viewer;
        let root = format!("Items?userId={user}&recursive=true");
        let titles =
            format!("{root}&collapseBoxSetItems=false&includeItemTypes=Movie,Series,Video");
        let mut library = None;
        let mut members = None;
        let mut shows = None;
        let mut genre = None;
        let format = q.filters.hdr || q.filters.resolution.is_some();
        let mut path = match &q.browse {
            Browse::Libraries => format!("UserViews?userId={user}"),
            Browse::Resume => format!("UserItems/Resume?userId={user}&mediaTypes=Video"),
            Browse::NextUp => format!("Shows/NextUp?userId={user}"),
            Browse::Recent => format!("{titles}&sortBy=DateCreated&sortOrder=Descending"),
            Browse::Favorites => format!("{titles},Episode&isFavorite=true"),
            Browse::Search(_) => format!("{titles},Episode"),
            Browse::SearchAll(_) => unreachable!(),
            Browse::Tagged(kind, tag) => format!(
                "{titles}&{}={}&sortBy=PremiereDate&sortOrder=Descending",
                if *kind == SearchKind::Genre {
                    "genreIds"
                } else {
                    "personIds"
                },
                id(tag)?,
            ),
            Browse::Person(person) => {
                format!("{titles},Episode&personIds={}&sortBy=SortName", id(person)?)
            }
            Browse::Collections => format!("{root}&includeItemTypes=BoxSet&sortBy=SortName"),
            Browse::Playlists => {
                format!("{root}&includeItemTypes=Playlist&mediaTypes=Video&sortBy=SortName")
            }
            Browse::Episodes(show) => {
                format!("Shows/{}/Episodes?userId={user}&isMissing=false", id(show)?)
            }
            Browse::Children(p) => {
                let key = &p.id;
                library = p.library.as_deref();
                match p.kind {
                    Kind::Library => {
                        library = Some(key);
                        if let Some(label) = &q.filters.genre {
                            genre = self.local_filter_key(p, LibraryFilter::Genre, label)?;
                            if genre.is_none() {
                                bail!("This library filter is no longer available");
                            }
                        }
                        if let Some(label) = &q.filters.collection {
                            let Some(group) =
                                self.local_filter_key(p, LibraryFilter::Collection, label)?
                            else {
                                bail!("This library filter is no longer available");
                            };
                            let path = format!(
                                "Items?userId={user}&parentId={}&enableImages=false",
                                id(&group)?
                            );
                            members = Some(self.library_ids(path.clone(), || {
                                self.jellyfin_matching_ids(&path, "Id", |_| true)
                            })?);
                        }
                        if format && p.series.is_some() {
                            let path = format!(
                                "{root}&parentId={key}&includeItemTypes=Episode&fields=MediaSources&enableImages=false&enableUserData=false"
                            );
                            let lookup =
                                format!("{path}:{:?}:{}", q.filters.resolution, q.filters.hdr);
                            shows = Some(self.library_ids(lookup, || {
                                self.jellyfin_matching_ids(&path, "SeriesId", |row| {
                                    matches_format(row, &q.filters)
                                })
                            })?);
                        }
                        let field = match q.order {
                            Order::Title | Order::Reverse => "SortName",
                            Order::Newest => "DateCreated",
                            Order::Year => "ProductionYear",
                            Order::ReleaseDate => "PremiereDate",
                            Order::Rating => "CommunityRating",
                            Order::LastWatched if p.series.is_some() => "SeriesDatePlayed",
                            Order::LastWatched => "DatePlayed",
                        };
                        let direction = match (q.descending(), q.order) {
                            (false, _) => "Ascending",
                            (true, Order::ReleaseDate) => "Descending,Ascending",
                            (true, _) => "Descending",
                        };
                        let tie = if matches!(
                            q.order,
                            Order::Newest | Order::ReleaseDate | Order::Rating | Order::LastWatched
                        ) {
                            ",SortName"
                        } else {
                            ""
                        };
                        if random {
                            format!("{titles}&parentId={key}&sortBy=Random")
                        } else {
                            format!("{titles}&parentId={key}&sortBy={field}{tie}&sortOrder={direction}")
                        }
                    }
                    Kind::Series => format!("Shows/{key}/Seasons?userId={user}&isMissing=false"),
                    Kind::Season => format!(
                        "Shows/{}/Episodes?userId={user}&seasonId={key}&isMissing=false",
                        id(p.series.as_deref().context("Missing series")?)?
                    ),
                    Kind::Collection => format!("Items?userId={user}&parentId={key}"),
                    Kind::Playlist => format!("Playlists/{key}/Items?userId={user}"),
                    _ => bail!("Choose a folder"),
                }
            }
        };
        if q.unwatched {
            path.push_str("&isPlayed=false")
        }
        // Do not ask the server to count entire libraries at startup.
        let include_counts = match &q.browse {
            Browse::Recent
            | Browse::Favorites
            | Browse::Search(_)
            | Browse::Person(_)
            | Browse::Tagged(..) => true,
            Browse::Children(p) => {
                matches!(p.kind, Kind::Library | Kind::Series | Kind::Collection)
            }
            _ => false,
        };
        let mut fields = if include_counts {
            "ProviderIds,RecursiveItemCount,DateCreated"
        } else {
            "ProviderIds"
        }
        .to_owned();
        if format && shows.is_none() {
            fields.push_str(",MediaSources");
        }
        let mut request = self
            .request(Method::GET, &path)?
            .query(&[("fields", fields)]);
        if let Some(value) = genre {
            request = request.query(&[("genreIds", value)]);
        }
        if let Some(year) = q.filters.year {
            request = request.query(&[("years", year)]);
        }
        if let Browse::Search(term) = &q.browse {
            request = request.query(&[("searchTerm", term.trim())])
        }
        let series = match &q.browse {
            Browse::Episodes(show) => Some(show.as_str()),
            Browse::Children(p) if p.kind == Kind::Series => Some(p.id.as_str()),
            Browse::Children(p) if p.kind == Kind::Season => p.series.as_deref(),
            _ => None,
        };
        // Each response advances one raw page, even if local predicates
        // remove every row. The next read then records its own refusal offset.
        let limit = if random { QUEUE_LIMIT } else { PAGE };
        let reply = json(request.query(&[("startIndex", q.offset), ("limit", limit)]))?;
        let records = reply["Items"]
            .as_array()
            .context("Invalid Jellyfin catalogue")?;
        let items = records
            .iter()
            .filter(|row| {
                let key = row["Id"].as_str().unwrap_or_default();
                members.as_ref().is_none_or(|ids| ids.contains(key))
                    && (!format
                        || if row["Type"] == "Series" {
                            shows.as_ref().is_some_and(|ids| ids.contains(key))
                        } else {
                            matches_format(row, &q.filters)
                        })
            })
            .filter_map(|row| item(row, library, series).ok())
            .collect();
        let offset = q.offset + records.len();
        let next = (!records.is_empty()
            && reply["TotalRecordCount"]
                .as_u64()
                .is_some_and(|n| n > offset as u64))
        .then_some(offset);
        Ok(Page {
            items,
            next,
            ..Page::default()
        })
    }

    fn jellyfin_groups(&self, kind: SearchKind, term: &str) -> Vec<SearchGroup> {
        let (path, filter) = match kind {
            SearchKind::PersonSearch => ("Persons", "personIds"),
            SearchKind::Genre => ("Genres", "genreIds"),
            SearchKind::Collection => ("Items", ""),
        };
        let user = &self.auth.viewer;
        let found = (|| {
            let request = self
                .request(Method::GET, path)?
                .timeout(Duration::from_secs(3))
                .query(&[
                    ("userId", user.as_str()),
                    ("searchTerm", term.trim()),
                    ("limit", "6"),
                ]);
            let request = if kind == SearchKind::Collection {
                request.query(&[
                    ("recursive", "true"),
                    ("includeItemTypes", "BoxSet,Playlist"),
                ])
            } else {
                request
            };
            json(request)
        })();
        let Ok(found) = found else { return vec![] };
        if kind == SearchKind::Collection {
            return rows(&found, "Items")
                .iter()
                .filter_map(|row| item(row, None, None).ok())
                .filter(|i| matches!(i.kind, Kind::Collection | Kind::Playlist))
                .map(|i| SearchGroup {
                    id: i.id.clone(),
                    title: i.title.clone(),
                    kind,
                    item: Some(i),
                })
                .collect();
        }
        std::thread::scope(|scope| {
            rows(&found, "Items")
                .iter()
                .take(6)
                .filter_map(|row| {
                    let key = id(row["Id"].as_str()?).ok()?;
                    let name = row["Name"].as_str().filter(|s| !s.trim().is_empty())?;
                    Some(scope.spawn(move || {
                        // Jellyfin may return tags from libraries this viewer cannot open.
                        let probe = self
                            .request(Method::GET, "Items")
                            .ok()?
                            .timeout(Duration::from_secs(3))
                            .query(&[
                                ("userId", user.as_str()),
                                (filter, key),
                                ("recursive", "true"),
                                ("includeItemTypes", "Movie,Series,Video"),
                                ("limit", "0"),
                            ]);
                        (json(probe).ok()?["TotalRecordCount"].as_u64()? > 0).then(|| SearchGroup {
                            id: key.into(),
                            title: name.into(),
                            kind,
                            item: None,
                        })
                    }))
                })
                .collect::<Vec<_>>()
                .into_iter()
                .filter_map(|task| task.join().unwrap())
                .collect()
        })
    }

    pub(crate) fn jellyfin_search_libraries(
        &self,
        page: &mut Page,
        active: impl Fn() -> bool,
    ) -> Result<()> {
        let user = &self.auth.viewer;
        for batch in page.items.chunks_mut(8) {
            if !active() {
                break;
            }
            std::thread::scope(|scope| {
                let tasks: Vec<_> = batch
                    .iter_mut()
                    .filter(|item| {
                        matches!(item.kind, Kind::Movie | Kind::Series)
                            && item.library.is_none()
                            && !item.work_ids.is_empty()
                    })
                    .map(|item| {
                        scope.spawn(move || -> Result<()> {
                            let key = id(&item.id)?;
                            match self.get(&format!("Items/{key}/Ancestors?userId={user}")) {
                                Ok(ancestors) => item.library = Self::jellyfin_library(&ancestors),
                                Err(error) if crate::cache::denied(&error) => return Err(error),
                                // No authoritative scope: leave this result unpaired.
                                Err(_) => {}
                            }
                            Ok(())
                        })
                    })
                    .collect();
                for task in tasks {
                    task.join().unwrap()?;
                }
                Ok::<_, anyhow::Error>(())
            })?;
        }
        Ok(())
    }

    fn jellyfin_library(ancestors: &Value) -> Option<String> {
        let mut folders = ancestors
            .as_array()?
            .iter()
            .filter(|r| r["Type"] == "CollectionFolder");
        let first = id(folders.next()?["Id"].as_str()?).ok()?;
        folders.next().is_none().then(|| first.to_owned())
    }

    pub(crate) fn jellyfin_details(
        &self,
        key: &str,
        library: Option<&str>,
        preview: Option<&dyn Fn(Details)>,
    ) -> Result<Details> {
        let user = &self.auth.viewer;
        // Search and Resume don't carry a library. Resolve it alongside the item, never a second RTT later.
        std::thread::scope(|scope| {
            let lookup = library
                .is_none()
                .then(|| scope.spawn(|| self.get(&format!("Items/{key}/Ancestors?userId={user}"))));
            // Older Jellyfin servers have chapters but no media segments.
            let markers = scope.spawn(|| {
                let request = self
                    .request(Method::GET, &format!("MediaSegments/{key}"))
                    .ok()?;
                json(request.timeout(Duration::from_secs(2))).ok()
            });
            let row = self.get(&format!("Items/{key}?userId={user}"))?;
            ensure!(row["Id"] == key, "Title changed");
            // On a cold HTTP/1.1 pool the extra connections can cost two more round trips.
            // Give the catalogue a display snapshot without those optional results first.
            if let Some(show) = preview
                && (!markers.is_finished()
                    || lookup.as_ref().is_some_and(|task| !task.is_finished()))
            {
                show(Self::jellyfin_metadata(
                    &row,
                    key,
                    library,
                    None,
                    Value::Null,
                )?);
            }
            let ancestors = lookup.and_then(|task| task.join().ok()?.ok());
            let segments = markers.join().ok().flatten().unwrap_or_default();
            Self::jellyfin_metadata(&row, key, library, ancestors, segments)
        })
    }

    fn jellyfin_metadata(
        row: &Value,
        key: &str,
        library: Option<&str>,
        ancestors: Option<Value>,
        segments: Value,
    ) -> Result<Details> {
        let mut card = item(row, library, None)?;
        if card.library.is_none() {
            card.library = ancestors.as_ref().and_then(Self::jellyfin_library);
        }
        // Unknown/malformed counts must not silently turn a split into one file.
        let part_count = match row.get("PartCount").filter(|v| !v.is_null()) {
            None => None,
            Some(value) => match value.as_u64() {
                Some(0 | 1) => None,
                count => Some(count.unwrap_or(0)),
            },
        };
        let mut versions = vec![];
        for s in rows(row, "MediaSources") {
            let source = id(text(s, "Id")?)?;
            let streams = rows(s, "MediaStreams");
            let video = streams
                .iter()
                .find(|t| t["Type"] == "Video")
                .unwrap_or(&Value::Null);
            let hdr_format = video_range(video);
            let audio = streams
                .iter()
                .filter(|t| t["Type"] == "Audio" && t["IsExternal"] != true)
                .map(|t| {
                    let profile = match t["AudioSpatialFormat"].as_str() {
                        Some("DolbyAtmos" | "DTSX") => &t["AudioSpatialFormat"],
                        _ => &t["Profile"],
                    };
                    AudioFormat::from_stream(
                        &t["Codec"],
                        &t["Channels"],
                        &t["ChannelLayout"],
                        profile,
                    )
                })
                .collect();
            let subtitles = streams
                .iter()
                .filter(|t| t["Type"] == "Subtitle" && t["IsExternal"] == true)
                .filter_map(|t| {
                    let index = t["Index"].as_u64()?;
                    let ext = match t["Codec"].as_str()?.to_ascii_lowercase().as_str() {
                        "subrip" | "srt" => "srt",
                        "ass" => "ass",
                        "ssa" => "ssa",
                        "webvtt" | "vtt" => "vtt",
                        "smi" | "sami" => "smi",
                        _ => return None,
                    };
                    Some(Sidecar {
                        path: format!("Videos/{key}/{source}/Subtitles/{index}/Stream.{ext}"),
                        sami: ext == "smi",
                        language: t["Language"].as_str().unwrap_or("und").into(),
                        title: t["DisplayTitle"].as_str().unwrap_or("External").into(),
                        index: Some(index.try_into().ok()?),
                    })
                })
                .collect();
            let height = video["Height"].as_u64().filter(|n| *n > 0);
            let codec = format_id(&video["Codec"]);
            let container = format_id(&s["Container"]);
            let size_bytes = file_size(&s["Size"]);
            versions.push(Version {
                id: source.into(),
                width: video["Width"].as_u64().filter(|n| *n > 0),
                height,
                label: version_label(height, codec.as_deref(), container.as_deref()),
                codec,
                container,
                size_bytes,
                audio,
                subtitle_tracks: streams
                    .iter()
                    .filter(|t| t["Type"] == "Subtitle")
                    .map(|t| SubtitleFormat {
                        codec: format_id(&t["Codec"]),
                        language: format_id(&t["Language"]),
                        forced: t["IsForced"] == true,
                        external: t["IsExternal"] == true,
                    })
                    .collect(),
                bitrate_bps: s["Bitrate"]
                    .as_u64()
                    .filter(|n| *n > 0)
                    .or_else(|| video["BitRate"].as_u64().filter(|n| *n > 0)),
                hdr: hdr_format.map(|f| f != HdrFormat::Sdr),
                hdr_format,
                dolby_vision_profile: video["DvProfile"]
                    .as_u64()
                    .and_then(|p| u8::try_from(p).ok())
                    .filter(|p| *p > 0 && hdr_format == Some(HdrFormat::DolbyVision)),
                duration: s["RunTimeTicks"]
                    .as_u64()
                    .map(|n| n / 10000)
                    .unwrap_or(card.duration),
                original: (part_count.is_none() && row["CanDownload"] == true && key == source)
                    .then(|| {
                        crate::downloads::Original::new(
                            size_bytes?,
                            s["ETag"].as_str().map(str::to_owned),
                        )
                    })
                    .flatten(),
                media: Some(VersionMedia::Single(format!(
                    "Videos/{key}/stream?static=true&mediaSourceId={source}"
                ))),
                jellyfin_revision: jellyfin_revision(s),
                subtitles,
                plex_tracks: Default::default(),
                #[cfg(feature = "cast")]
                cast_tracks: crate::cast::tracks::CastTracks::jellyfin(s),
            });
        }
        let mut intro = None;
        let mut credits = Vec::new();
        let duration = card.duration;
        let mut spans: Vec<_> = rows(&segments, "Items")
            .iter()
            .filter_map(|m| {
                if let Some(owner) = m.get("ItemId")
                    && !owner
                        .as_str()?
                        .replace('-', "")
                        .eq_ignore_ascii_case(&key.replace('-', ""))
                {
                    return None;
                }
                let start = m["StartTicks"].as_u64()? / 10_000;
                let end = m["EndTicks"].as_u64()? / 10_000;
                let outro = match m["Type"].as_str()? {
                    "Intro" if end < duration => false,
                    "Outro" if start > 0 => true,
                    _ => return None,
                };
                (end.saturating_sub(start) > 1000 && end <= duration).then_some((start, end, outro))
            })
            .collect();
        spans.sort_unstable();
        let mut previous_end = 0;
        for (start, end, outro) in spans {
            if start < previous_end {
                continue;
            }
            previous_end = end;
            if outro {
                credits.push(Credits {
                    start,
                    end,
                    final_roll: end == duration,
                });
            } else {
                intro.get_or_insert((start, end));
            }
        }
        let chapters = rows(row, "Chapters");
        for (i, chapter) in chapters.iter().enumerate() {
            let position = |c: &Value| c["StartPositionTicks"].as_u64().map(|n| n / 10_000);
            let Some(start) = position(chapter) else {
                continue;
            };
            let end = chapters
                .get(i + 1)
                .map_or(duration, |c| position(c).unwrap_or_default());
            if end.saturating_sub(start) <= 1000
                || end > duration
                || (i > 0 && position(&chapters[i - 1]) == Some(start))
                || intro.is_some_and(|(a, b)| start < b && end > a)
                || credits.iter().any(|c| start < c.end && end > c.start)
            {
                continue;
            }
            let name = chapter["Name"]
                .as_str()
                .unwrap_or_default()
                .trim()
                .to_ascii_lowercase();
            match name.as_str() {
                "intro" | "op" | "opening" | "opening theme" | "opening song"
                | "opening credits" | "opening titles" | "title sequence"
                    if intro.is_none() && start < duration / 3 && end <= duration / 2 =>
                {
                    intro = Some((start, end))
                }
                "credits" | "end credits" | "closing credits" | "end titles" | "outro"
                | "ending" | "ending theme" | "ending song" | "ed"
                    if credits.is_empty() && start > duration / 2 =>
                {
                    credits.push(Credits {
                        start,
                        end,
                        final_roll: end == duration,
                    })
                }
                _ => {}
            }
        }
        let data = &row["UserData"];
        let cast = billing(rows(row, "People").iter().filter_map(|person| {
            let director = match person["Type"].as_str()? {
                "Director" => true,
                "Actor" | "GuestStar" => false,
                _ => return None,
            };
            let name = person["Name"].as_str()?.trim();
            if name.is_empty() {
                return None;
            }
            let key = person["Id"].as_str().and_then(|s| id(s).ok());
            let tag = person["PrimaryImageTag"].as_str().and_then(|s| id(s).ok());
            Some(Person {
                id: key.map(str::to_owned),
                name: name.into(),
                role: person["Role"]
                    .as_str()
                    .map(str::trim)
                    .filter(|r| !r.is_empty())
                    .map(str::to_owned),
                director,
                portrait: key.zip(tag).map(|(k, t)| format!("{k}:{t}")),
            })
        }));
        Ok(Details {
            snapshot: None,
            jellyfin_part_count: part_count,
            item: card,
            summary: row["Overview"].as_str().unwrap_or_default().into(),
            genres: rows(row, "Genres")
                .iter()
                .filter_map(|v| v.as_str().map(str::to_owned))
                .collect(),
            people: rows(row, "People")
                .iter()
                .filter_map(|v| v["Name"].as_str().map(str::to_owned))
                .take(12)
                .collect(),
            cast,
            ratings: [
                ("CommunityRating", "audience", 1.0),
                ("CriticRating", "critics", 10.0),
            ]
            .into_iter()
            .filter_map(|(key, name, scale)| {
                TitleRating::new(name, row[key].as_f64()? / scale, name == "audience", None)
            })
            .collect(),
            extras: vec![],
            versions,
            guid: key.into(),
            edition: None,
            play_count: data["PlayCount"].as_u64().unwrap_or(0),
            credits,
            intro,
            chapters: {
                let mut chapters: Vec<_> = rows(row, "Chapters")
                    .iter()
                    .enumerate()
                    .take(256)
                    .filter_map(|(index, row)| {
                        Some(Chapter {
                            start: row["StartPositionTicks"].as_u64()? / 10_000,
                            name: row["Name"].as_str().map(|name| name.chars().take(128).collect()),
                            image: row["ImageTag"]
                                .as_str()
                                .and_then(|tag| id(tag).ok())
                                .map(|tag| (index, tag.to_owned())),
                        })
                    })
                    .collect();
                chapters.sort_by_key(|chapter| chapter.start);
                chapters
            },
        })
    }
}

pub(crate) fn jellyfin_revision(source: &Value) -> Option<String> {
    // An ETag is a copy revision; never persist the server's path or raw tag.
    source["ETag"]
        .as_str()
        .filter(|s| !s.is_empty())
        .map(crate::cache::hash)
}
