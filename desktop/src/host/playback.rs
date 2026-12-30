use super::{error, field};
use crate::{
    hold::{Action, Hold},
    session::{Command, Control, Session, Update},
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
    ticket: Option<u64>,
    epoch: Instant,
    next_status: Instant,
    last_party: Option<Value>,
    hold: Hold,
}

fn key(name: &str) -> Result<Action> {
    Ok(match name {
        "Q" => Action::Stop,
        "W" => Action::WatchedNext,
        "U" => Action::UnwatchedStop,
        _ => bail!("Unknown hold"),
    })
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
            ticket: None,
            epoch: Instant::now(),
            next_status: Instant::now(),
            last_party: None,
            hold: Hold::default(),
        }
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
                let pressed = m["key"].as_str().map(key).transpose()?;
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
                    json!({"event":"hold","ticket":ticket,"key":progress.map(|_| &m["key"]),"fraction":progress.map_or(0.,|(_,f)|f)}),
                ));
            }
            "control" => {
                let track = || v.as_i64().filter(|n| *n >= 0).context("Choose a track");
                let control = match field(m, "name")? {
                    "pause" => Control::Pause(flag()?),
                    "seek" => Control::Seek(position()?),
                    "mute" => Control::Mute(flag()?),
                    "volume" => {
                        Control::Volume(number()?.clamp(0., crate::MAX_VOLUME.into()) as u8)
                    }
                    "speed" => Control::Speed(number()?),
                    "audio" => Control::Audio(track()?),
                    "subtitles" => Control::Subtitles(track()?),
                    "shader" => Control::Shader(serde_json::from_value(v.clone())?),
                    "next" => Control::Next,
                    "play_here" => Control::PlayHere,
                    "cast" => Control::Cast(
                        self.receivers
                            .iter()
                            .find(|r| v == &r.id)
                            .context("Select a receiver")?
                            .clone(),
                    ),
                    "overlay" => Control::Overlay(v.as_str().unwrap_or_default().into()),
                    "finish" => Control::Finish(key(field(m, "value")?)?),
                    name => Control::Binding(binding(name, v)?),
                };
                Command::Control(ticket()?, control)
            }
            "sync" => Command::Group(match field(m, "name")? {
                "list" => syncplay::Action::List,
                "create" => syncplay::Action::Create(field(m, "value")?.to_owned()),
                "join" => syncplay::Action::Join(field(m, "value")?.to_owned()),
                "leave" => syncplay::Action::Leave,
                "next" => syncplay::Action::Next,
                _ => bail!("Unknown SyncPlay action"),
            }),
            "party" => Command::Party {
                endpoint: field(m, "endpoint")?.into(),
                invite: m["invite"].as_str().map(str::to_owned),
            },
            "leave_party" => Command::LeaveParty,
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
        self.session.send(cmd);
        Ok(None)
    }

    pub fn poll(&mut self) -> Option<Value> {
        while let Some(event) = self.session.next() {
            return Some(match event {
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
                } => {
                    self.ticket = Some(ticket);
                    self.next_status = Instant::now();
                    json!({"event":"ready","ticket":ticket,"item":item,"tracks":tracks(list),"intro":intro,"credits":credits})
                }
                Update::Tracks(t, list) => {
                    json!({"event":"tracks","ticket":t,"tracks":tracks(list)})
                }
                Update::Closed(state) => {
                    self.ticket = None;
                    self.hold = Hold::default();
                    json!({"event":"closed","state":format!("{state:?}")})
                }
                Update::Saved(id) => json!({"event":"saved","id":id}),
                Update::Pending(id) => json!({"event":"pending","id":id}),
                Update::Error(msg) => error("playback", &Value::Null, anyhow::Error::msg(msg)),
                Update::Group(syncplay::Update::Groups(groups)) => {
                    json!({"event":"groups","groups":groups.into_iter().map(group).collect::<Vec<_>>()})
                }
                Update::Group(syncplay::Update::Group(Event::Joined(g))) => {
                    json!({"event":"group","group":group(g)})
                }
                Update::Group(syncplay::Update::Group(Event::Left)) => {
                    json!({"event":"group","group":null})
                }
                Update::Group(syncplay::Update::Error) => error(
                    "sync",
                    &Value::Null,
                    anyhow::anyhow!(
                        "SyncPlay disconnected. Check the connection or leave the group."
                    ),
                ),
                _ => continue,
            });
        }
        if Instant::now() < self.next_status {
            return None;
        }
        let party = self
            .session
            .party()
            .map(|p| json!({"event":"party","invite":p.invite,"timeline":p.timeline}));
        if self.last_party != party {
            self.last_party = party.clone();
            return Some(
                party.unwrap_or_else(|| json!({"event":"party","timeline":null,"invite":null})),
            );
        }
        self.next_status = Instant::now() + Duration::from_millis(100);
        let ticket = self.ticket?;
        let s = self.session.status();
        if ticket != s.ticket {
            return None;
        }
        let status = json!({"event":"status","ticket":ticket,"position":s.snapshot.position_ms,"duration":s.duration,"paused":s.snapshot.paused,
            "buffering":s.snapshot.buffering,"volume":s.volume,"muted":s.muted,"speed":s.speed,"audio":s.audio,"subtitles":s.subtitles,
            "shader":s.shader,"video":(!s.casting).then_some(s.video),"has_next":s.has_next,"casting":s.casting});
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
