use crate::{catalog::*, identity::*, profiles::Provider, syncplay};
use anyhow::{Context, Result, bail, ensure};
use reqwest::{Method, Url, blocking::RequestBuilder};
use serde_json::{Value, json};
use std::time::{Duration, Instant};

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

fn logo(row: &Value, key: &str) -> Option<String> {
    let nonblank = |s: &&str| !s.trim().is_empty();
    if let Some(tag) = row["ImageTags"]["Logo"].as_str().filter(nonblank) {
        return Some(format!("{key}/Logo/{tag}"));
    }
    let tag = row["ParentLogoImageTag"].as_str().filter(nonblank)?;
    let owner = ["ParentLogoItemId", "SeriesId"]
        .into_iter()
        .find_map(|field| row[field].as_str().filter(nonblank))?;
    Some(format!("{}/Logo/{tag}", id(owner).ok()?))
}

fn item(row: &Value, library: Option<&str>) -> Result<Item> {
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
    let series = row["SeriesId"].as_str();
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
    let (poster, poster_revision) =
        if kind == Kind::Episode && series.is_some() && row["SeriesPrimaryImageTag"].is_string() {
            (series, row["SeriesPrimaryImageTag"].as_str())
        } else {
            let primary = row["ImageTags"]["Primary"].as_str();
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
        unwatched_episodes,
        total_episodes,
        duration: row["RunTimeTicks"].as_u64().unwrap_or(0) / 10000,
        resume: data["PlaybackPositionTicks"].as_u64().unwrap_or(0) / 10000,
        watched: data["Played"] == true,
        favorite: data["IsFavorite"] == true,
        poster: poster.map(str::to_owned),
        poster_revision: poster_revision.filter(|s| !s.is_empty()).map(str::to_owned),
        backdrop_revision: row["BackdropImageTags"][0]
            .as_str()
            .filter(|s| !s.is_empty())
            .map(str::to_owned),
        logo: logo(row, key),
    })
}

impl Server {
    pub(crate) fn jellyfin_show_logo(&self, show: &str) -> Result<Option<String>> {
        let row = self.get(&format!(
            "Items/{}?userId={}&enableImageTypes=Logo",
            id(show)?,
            self.auth.viewer
        ))?;
        ensure!(
            row["Id"] == show && row["Type"] == "Series",
            "Jellyfin returned a different show"
        );
        Ok(logo(&row, show))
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

    pub(crate) fn jellyfin_page(&self, q: &Query) -> Result<Page> {
        let user = &self.auth.viewer;
        let root = format!("Items?userId={user}&recursive=true");
        let titles =
            format!("{root}&collapseBoxSetItems=false&includeItemTypes=Movie,Series,Video");
        let mut library = None;
        let mut path = match &q.browse {
            Browse::Libraries => format!("UserViews?userId={user}"),
            Browse::Resume => format!("UserItems/Resume?userId={user}&mediaTypes=Video"),
            Browse::NextUp => format!("Shows/NextUp?userId={user}"),
            Browse::Recent => format!("{titles}&sortBy=DateCreated&sortOrder=Descending"),
            Browse::Favorites => format!("{titles},Episode&isFavorite=true"),
            Browse::Search(_) => format!("{titles},Episode"),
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
                        let sort = match q.order {
                            Order::Title => "SortName",
                            Order::Reverse => "SortName&sortOrder=Descending",
                            Order::Newest => "DateCreated&sortOrder=Descending",
                            Order::Year => "ProductionYear&sortOrder=Descending",
                            Order::ReleaseDate => {
                                "PremiereDate,SortName&sortOrder=Descending,Ascending"
                            }
                        };
                        format!("{titles}&parentId={key}&sortBy={sort}")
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
            Browse::Recent | Browse::Favorites | Browse::Search(_) | Browse::Person(_) => true,
            Browse::Children(p) => {
                matches!(p.kind, Kind::Library | Kind::Series | Kind::Collection)
            }
            _ => false,
        };
        let fields = if include_counts {
            "ProviderIds,RecursiveItemCount"
        } else {
            "ProviderIds"
        };
        let mut request = self
            .request(Method::GET, &path)?
            .query(&[("fields", fields)])
            .query(&[("startIndex", q.offset), ("limit", PAGE)]);
        if let Browse::Search(term) = &q.browse {
            request = request.query(&[("searchTerm", term.trim())])
        }
        let reply = json(request)?;
        let records = reply["Items"]
            .as_array()
            .context("Invalid Jellyfin catalogue")?;
        let mut items = vec![];
        for row in records {
            if let Ok(mut card) = item(row, library) {
                if let Browse::Children(p) = &q.browse
                    && p.kind == Kind::Series
                {
                    card.series = Some(p.id.clone());
                }
                items.push(card);
            }
        }
        let end = q.offset + records.len();
        Ok(Page {
            items,
            next: (!records.is_empty()
                && reply["TotalRecordCount"]
                    .as_u64()
                    .is_some_and(|n| n > end as u64))
            .then_some(end),
        })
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
        let mut card = item(row, library)?;
        if card.library.is_none() {
            card.library = ancestors.and_then(|a| {
                let mut ids = a
                    .as_array()?
                    .iter()
                    .filter(|r| r["Type"] == "CollectionFolder")
                    .filter_map(|r| id(r["Id"].as_str()?).ok());
                let first = ids.next()?;
                ids.next().is_none().then(|| first.to_string())
            });
        }
        let mut versions = vec![];
        for s in rows(row, "MediaSources") {
            if row["PartCount"].as_u64().unwrap_or(1) > 1 {
                break;
            }
            let source = id(text(s, "Id")?)?;
            let streams = rows(s, "MediaStreams");
            let video = streams
                .iter()
                .find(|t| t["Type"] == "Video")
                .unwrap_or(&Value::Null);
            let hdr_format = match video["VideoRangeType"].as_str() {
                Some(
                    "DOVI"
                    | "DOVIWithHDR10"
                    | "DOVIWithHLG"
                    | "DOVIWithSDR"
                    | "DOVIWithEL"
                    | "DOVIWithHDR10Plus"
                    | "DOVIWithELHDR10Plus",
                ) => Some(HdrFormat::DolbyVision),
                // Jellyfin plays an unreadable Dolby Vision layer as HDR10.
                Some("DOVIInvalid") => Some(HdrFormat::Hdr10),
                Some("SDR") => Some(HdrFormat::Sdr),
                Some("HLG") => Some(HdrFormat::Hlg),
                Some("HDR10Plus") => Some(HdrFormat::Hdr10Plus),
                _ if video["Hdr10PlusPresentFlag"] == true => Some(HdrFormat::Hdr10Plus),
                Some("HDR10") => Some(HdrFormat::Hdr10),
                Some("HDR") => Some(HdrFormat::Hdr),
                _ => match video["VideoRange"].as_str() {
                    Some("SDR") => Some(HdrFormat::Sdr),
                    Some("HDR") => Some(HdrFormat::Hdr),
                    _ => None,
                },
            };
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
                    let ext = match t["Codec"].as_str()? {
                        "subrip" | "srt" => "srt",
                        "ass" => "ass",
                        "ssa" => "ssa",
                        "webvtt" | "vtt" => "vtt",
                        _ => return None,
                    };
                    Some(Sidecar {
                        path: format!("Videos/{key}/{source}/Subtitles/{index}/Stream.{ext}"),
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
                original: (row["CanDownload"] == true && key == source)
                    .then(|| {
                        crate::downloads::Original::new(
                            size_bytes?,
                            s["ETag"].as_str().map(str::to_owned),
                        )
                    })
                    .flatten(),
                path: format!("Videos/{key}/stream?static=true&mediaSourceId={source}"),
                subtitles,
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
            versions,
            guid: key.into(),
            edition: None,
            play_count: data["PlayCount"].as_u64().unwrap_or(0),
            credits,
            intro,
        })
    }
}
