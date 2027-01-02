use super::{error, field};
use crate::{
    hold::{Action, Hold},
    session::{Command, Control, Session, Update},
    settings::SUBTITLE_CHOICES,
    syncplay,
};
use anyhow::{Context, Result, bail, ensure};
use serde_json::{Value, json};
use shelfskip_core::{
    cast, party,
    profiles::Track,
    syncplay::{Event, Group},
};
use std::time::{Duration, Instant};

pub(super) struct Player {
    pub session: Session,
    pub receivers: Vec<cast::Receiver>,
    pub direct: bool,
    pub syncing: bool,
    pub season_party_pending: bool,
    ticket: Option<u64>,
    epoch: Instant,
    next_status: Instant,
    last_party: Option<Value>,
    hold: Hold,
}

fn held(id: &str) -> Result<Action> {
    Action::from_id(id).context("Unknown hold")
}

fn tracks(list: Vec<(Track, String)>) -> Vec<Value> {
    list.iter().map(|(t, label)| {
        let duplicate = list.iter().any(|(other, name)| other.kind == t.kind && other.id != t.id && name == label);
        let label = if duplicate { format!("{} · {label}", t.id) } else { label.clone() };
        json!({"kind":format!("{:?}",t.kind),"id":t.id,"label":label,"language":t.language,"default":t.default})
    }).collect()
}

fn group(g: Group) -> Value {
    json!({"id":g.id,"name":g.name,"participants":g.participants})
}

impl Player {
    pub fn new(session: Session) -> Self {
        Self {
            session,
            receivers: vec![],
            direct: false,
            syncing: false,
            season_party_pending: false,
            ticket: None,
            epoch: Instant::now(),
            next_status: Instant::now(),
            last_party: None,
            hold: Hold::default(),
        }
    }

    pub fn rebound(&mut self) {
        self.hold.rebound();
    }

    pub(super) fn in_group(&self) -> bool {
        self.season_party_pending || self.syncing || self.session.party().is_some()
    }

    fn party_command(m: &Value, start: Option<crate::session::Start>) -> Result<Command> {
        let invite = m["invite"]
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned);
        let direct = m["direct"] == true
            || invite
                .as_deref()
                .is_some_and(|s| s.starts_with("shelfskip:"));
        Ok(Command::Party {
            endpoint: if direct {
                None
            } else {
                Some(field(m, "endpoint")?.trim().into())
            },
            start: if invite.is_none() { start } else { None },
            invite,
        })
    }

    pub(super) fn season_party(&mut self, m: &Value, start: crate::session::Start) -> Result<()> {
        self.session.send(Self::party_command(m, Some(start))?);
        self.season_party_pending = true;
        Ok(())
    }

    pub(super) fn season_sync(&mut self, m: &Value, start: crate::session::Start) -> Result<()> {
        if m["name"] == "create" {
            let name = field(m, "value")?.to_owned();
            self.session.send(Command::Group(
                syncplay::Action::Create(name),
                Some(start.id),
            ));
            self.syncing = true;
        } else {
            self.dispatch("sync", m)?;
        }
        Ok(())
    }

    pub fn dispatch(&mut self, action: &str, m: &Value) -> Result<Option<Value>> {
        let v = &m["value"];
        let flag = || v.as_bool().context("Choose on or off");
        let number = || v.as_f64().context("Choose a number");
        let position = || v.as_u64().context("Choose a position");
        let ticket = || m["ticket"].as_u64().context("Missing playback ticket");
        let cmd = match action {
            "hold" => {
                let ticket = ticket()?;
                let pressed = m["id"].as_str().map(held).transpose()?;
                let now = self.epoch.elapsed();
                let seconds = m["seconds"].as_u64().unwrap_or(3);
                ensure!(
                    (1..=5).contains(&seconds),
                    "Hold duration must be 1–5 seconds"
                );
                self.hold.set_seconds(seconds as u8);
                let eligible = m["eligible"] == true && self.ticket == Some(ticket);
                if let Some(finish) =
                    self.hold
                        .sample(now, ticket, eligible, pressed, m["fresh"] == true)
                {
                    self.session
                        .send(Command::Control(ticket, Control::Finish(finish)));
                }
                let progress = self.hold.progress(now);
                return Ok(Some(
                    json!({"event":"hold","ticket":ticket,"id":progress.map(|(a,_)|a.id()),"fraction":progress.map_or(0.,|(_,f)|f)}),
                ));
            }
            "control" => {
                let track = || v.as_i64().filter(|n| *n >= 0).context("Choose a track");
                let name = field(m, "name")?;
                let control = match name {
                    "pause" => Control::Pause(flag()?),
                    "seek" => Control::Seek(position()?),
                    "go_live" => Control::GoLive,
                    "sleep_timer" => Control::Sleep(
                        v.as_u64()
                            .and_then(|v| {
                                crate::session::SLEEP_TIMERS
                                    .iter()
                                    .find(|&&(n, _)| u64::from(n) == v)
                            })
                            .context("Choose a listed sleep timer")?
                            .0,
                    ),
                    "mute" => Control::Mute(flag()?),
                    "volume" => {
                        Control::Volume(number()?.clamp(0., crate::MAX_VOLUME.into()) as u8)
                    }
                    "speed" => Control::Speed(number()?),
                    "audio" => Control::Audio(track()?),
                    "series_audio" => Control::SeriesAudio(flag()?),
                    "subtitles" => Control::Subtitles(track()?),
                    "subtitle_inset" => Control::SubtitleInset(position()?.min(50) as u8),
                    "picture_size" => Control::PictureSize(serde_json::from_value(v.clone())?),
                    "dialogue_boost" => Control::DialogueBoost(serde_json::from_value(v.clone())?),
                    name if let Some(i) =
                        SUBTITLE_CHOICES.iter().position(|(id, _, _)| *id == name) =>
                    {
                        let value = position()?;
                        ensure!(
                            value < SUBTITLE_CHOICES[i].2.len() as u64,
                            "Choose a listed value"
                        );
                        Control::SubtitleStyle(i, value as usize)
                    }
                    "find_subtitles" | "find_stremio_subtitles" => Control::FindSubtitles(
                        field(m, "value")?.to_owned(), m["name"] == "find_stremio_subtitles",
                    ),
                    "use_subtitle" => Control::UseSubtitle(usize::try_from(position()?)?),
                    "shader" => Control::Shader(serde_json::from_value(v.clone())?),
                    "quality" => Control::Quality(if v == "original" {
                        None
                    } else {
                        Some(serde_json::from_value(v.clone()).context("Choose a quality")?)
                    }),
                    "next" => Control::Next,
                    "cancel_next" => Control::CancelNext,
                    "offer_next" => Control::OfferNext(flag()?),
                    "active" => Control::Active,
                    "play_here" => Control::PlayHere,
                    "cast" => Control::Cast(
                        self.receivers
                            .iter()
                            .find(|r| v == &r.id)
                            .context("Select a receiver")?
                            .clone(),
                    ),
                    "overlay" => Control::Overlay(v.as_str().unwrap_or_default().into()),
                    "finish" => Control::Finish(held(field(m, "value")?)?),
                    name => Control::Binding(binding(name, v)?),
                };
                Command::Control(ticket()?, control)
            }
            "sync" => Command::Group(
                match field(m, "name")? {
                    "list" => syncplay::Action::List,
                    "create" => syncplay::Action::Create(field(m, "value")?.to_owned()),
                    "join" => syncplay::Action::Join(field(m, "value")?.to_owned()),
                    "leave" => syncplay::Action::Leave,
                    "next" => syncplay::Action::Next,
                    _ => bail!("Unknown SyncPlay action"),
                },
                None,
            ),
            "party" => Self::party_command(m, None)?,
            "leave_party" => {
                self.season_party_pending = false;
                Command::LeaveParty
            }
            "party_action" => Command::PartyAction(
                i32::try_from(m["sequence"].as_i64().context("Missing room state")?)?,
                match field(m, "name")? {
                    "play" => party::Action::Play,
                    "play_anyway" => party::Action::PlayAnyway,
                    "pause" => party::Action::Pause,
                    "seek" => party::Action::Seek(position()?),
                    "request" => party::Action::RequestPause,
                    "answer" => party::Action::Answer(flag()?),
                    _ => bail!("Unknown party action"),
                },
            ),
            _ => bail!("Unknown desktop action"),
        };
        if matches!(
            cmd,
            Command::Group(syncplay::Action::Join(_) | syncplay::Action::Create(_), _)
        ) {
            self.syncing = true;
        }
        self.session.send(cmd);
        Ok(None)
    }

    pub fn poll(&mut self) -> Option<Value> {
        while let Some(event) = self.session.next() {
            return Some(match event {
                Update::CastFailed(id, message) => {
                    self.direct = false;
                    json!({"event":"cast_failed","id":id,"message":message})
                }
                Update::Opening(ticket, id) => {
                    self.ticket = None;
                    json!({"event":"opening","ticket":ticket,"id":id})
                }
                Update::Ready {
                    ticket,
                    item,
                    tracks: list,
                    intro,
                    credits,
                    chapters,
                    qualities,
                    online_subtitles,
                    stremio_subtitles,
                    subtitle_websites,
                    find_subtitles,
                } => {
                    self.ticket = Some(ticket);
                    self.next_status = Instant::now();
                    let chapters: Vec<_> = chapters
                        .into_iter()
                        .map(|chapter| {
                            let image = chapter.image.map(|(index, revision)| {
                                format!("chapter:{}:{index}:{revision}", item.id)
                            });
                            json!({"start": chapter.start, "name": chapter.name, "image": image})
                        })
                        .collect();
                    let subtitle_websites = subtitle_websites.map(|sites| sites.into_iter().map(|(name, url)| json!({"name":name,"url":url})).collect::<Vec<_>>());
                    json!({"event":"ready","ticket":ticket,"item":item,"tracks":tracks(list),"intro":intro,"credits":credits,"chapters":chapters,"qualities":qualities,"online_subtitles":online_subtitles,"stremio_subtitles":stremio_subtitles,"subtitle_websites":subtitle_websites,"find_subtitles":find_subtitles})
                }
                Update::SubtitleSearch(ticket, matches, message) => json!({"event":"subtitle_search","ticket":ticket,"matches":matches,"message":message}),
                Update::Tracks(t, list) => {
                    json!({"event":"tracks","ticket":t,"tracks":tracks(list)})
                }
                Update::Next(ticket, item) => {
                    json!({"event":"next","ticket":ticket,"item":item})
                }
                Update::Closed(state) => {
                    self.direct = false;
                    self.ticket = None;
                    self.hold = Hold::default();
                    json!({"event":"closed","state":format!("{state:?}")})
                }
                Update::Saved(id) => json!({"event":"saved","id":id}),
                Update::Pending(id) => json!({"event":"pending","id":id}),
                Update::Error(msg) => {
                    self.season_party_pending = false;
                    error("playback", &Value::Null, anyhow::Error::msg(msg))
                }
                Update::Notice(msg) => {
                    json!({"event":"error","action":"playback","message":msg,"brief":true})
                }
                Update::Group(syncplay::Update::Groups(groups)) => {
                    json!({"event":"groups","groups":groups.into_iter().map(group).collect::<Vec<_>>()})
                }
                Update::Group(syncplay::Update::Group(Event::Joined(g))) => {
                    self.syncing = true;
                    json!({"event":"group","group":group(g)})
                }
                Update::Group(syncplay::Update::Group(Event::Left)) => {
                    self.syncing = false;
                    json!({"event":"group","group":null})
                }
                Update::Group(syncplay::Update::Error) => {
                    self.syncing = false;
                    error(
                        "sync",
                        &Value::Null,
                        anyhow::anyhow!(
                            "SyncPlay disconnected. Check the connection or leave the group."
                        ),
                    )
                }
                _ => continue,
            });
        }
        if Instant::now() < self.next_status {
            return None;
        }
        let party = self.session.party().map(|p| {
            let mut timeline = json!(p.timeline);
            if let Some(t) = &p.timeline {
                timeline["asking"] = json!(t.asking);
            }
            json!({"event":"party","active":true,"host":p.host,"invite":p.invite,"timeline":timeline})
        });
        if party.is_some() {
            self.season_party_pending = false;
        }
        if self.last_party != party {
            self.last_party = party.clone();
            return Some(party.unwrap_or_else(
                || json!({"event":"party","active":false,"timeline":null,"invite":null}),
            ));
        }
        self.next_status = Instant::now() + Duration::from_millis(100);
        let ticket = self.ticket?;
        let s = self.session.status();
        if ticket != s.ticket {
            return None;
        }
        self.direct &= s.casting;
        let status = json!({"event":"status","ticket":ticket,"position":s.snapshot.position_ms,"duration":s.duration,"live_window":s.live_window,"paused":s.snapshot.paused,
            "buffering":s.snapshot.buffering,"volume":s.volume,"muted":s.muted,"speed":s.speed,"audio":s.audio,"subtitles":s.subtitles,
            "subtitle_style":s.subtitle_style,"picture_size":s.picture_size,
            "dialogue_boost":s.dialogue_boost,"dialogue_available":s.dialogue_available,
            "series_audio_available":s.series_audio_available,"series_audio_saved":s.series_audio_saved,
            "skip_intro_to":s.skip_intro_to,"skip_credits_to":s.skip_credits_to,
            "shader":s.shader,"video":(!s.casting).then_some(s.video),"has_next":s.has_next,"up_next":s.up_next,"sleep_timer":s.sleep_timer,"ended":s.ended,"casting":s.casting,
            "quality":s.quality.map_or(json!("original"),|q|json!(q)),"switching":s.switching,"reconnecting":s.reconnecting});
        // Opt in only. No title, path, server, account or raw mpv messages.
        if std::env::var_os("SHELFSKIP_VIDEO_DIAGNOSTICS").is_some() {
            eprintln!("Shelfskip video: {status}");
        }
        Some(status)
    }
}

// This allowlist is intentional. Never forward a view's input as an mpv command.
fn binding(name: &str, value: &Value) -> Result<&'static [&'static str]> {
    let positive = value.as_f64().unwrap_or(1.) > 0.;
    Ok(match name {
        "chapter_next" => &["add", "chapter", "1"],
        "chapter_previous" => &["add", "chapter", "-1"],
        "frame_step" => &["frame-step"],
        "frame_back_step" => &["frame-back-step"],
        "progress" => &["show-progress"],
        "cycle_audio" if positive => &["cycle", "audio"],
        "cycle_audio" => &["cycle", "audio", "down"],
        "cycle_subtitles" if positive => &["cycle", "sub"],
        "cycle_subtitles" => &["cycle", "sub", "down"],
        "audio_delay" if positive => &["add", "audio-delay", "0.1"],
        "audio_delay" => &["add", "audio-delay", "-0.1"],
        "sub_visibility" => &["cycle", "sub-visibility"],
        "deband" => &["cycle", "deband"],
        "deinterlace" => &["cycle", "deinterlace"],
        "ab_loop" => &["ab-loop"],
        "sub_delay" => {
            if positive {
                &["add", "sub-delay", "0.1"]
            } else {
                &["add", "sub-delay", "-0.1"]
            }
        }
        "sub_pos" => {
            if positive {
                &["add", "sub-pos", "1"]
            } else {
                &["add", "sub-pos", "-1"]
            }
        }
        "sub_scale" => {
            if positive {
                &["add", "sub-scale", "0.1"]
            } else {
                &["add", "sub-scale", "-0.1"]
            }
        }
        "contrast" => {
            if positive {
                &["add", "contrast", "1"]
            } else {
                &["add", "contrast", "-1"]
            }
        }
        "brightness" => {
            if positive {
                &["add", "brightness", "1"]
            } else {
                &["add", "brightness", "-1"]
            }
        }
        "gamma" => {
            if positive {
                &["add", "gamma", "1"]
            } else {
                &["add", "gamma", "-1"]
            }
        }
        "saturation" => {
            if positive {
                &["add", "saturation", "1"]
            } else {
                &["add", "saturation", "-1"]
            }
        }
        _ => bail!("Unknown playback control"),
    })
}
