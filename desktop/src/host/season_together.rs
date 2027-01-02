//! A season entry pins the catalogue identity before any party command runs.
use super::{Sources, Viewer};
use crate::{host::Host, session::Start};
use anyhow::{Context, Result, ensure};
use serde_json::{Value, json};
use shelfskip_core::{Item, Kind, profiles::Provider};

#[derive(Default)]
pub(super) struct SeasonTogether {
    open: Option<Panel>,
}

struct Panel {
    ticket: String,
    context: Value,
    sources: Vec<Source>,
    submitted: bool,
}

#[derive(PartialEq, Eq)]
struct Source {
    scope: String,
    season: String,
    episode: String,
}

fn belongs(season: &Item, episode: &Item) -> bool {
    season.kind == Kind::Season
        && episode.kind == Kind::Episode
        && season.series.is_some()
        && season.series == episode.series
        && season.number.is_some()
        && season.number == episode.season
        && (season.library.is_none()
            || episode.library.is_none()
            || season.library == episode.library)
}

fn available(viewer: &Viewer) -> bool {
    !viewer.denied && !viewer.denial_marker.try_exists().unwrap_or(true)
}

impl Sources {
    fn season_source<'a>(
        &'a self,
        primary: &'a Viewer,
        candidate: &Source,
    ) -> Option<(&'a Viewer, &'a Item)> {
        let (owner, season) = self.resume_owner(Some(primary), &candidate.season)?;
        let (episode_owner, episode) = self.resume_owner(Some(primary), &candidate.episode)?;
        if !std::ptr::eq(owner, episode_owner)
            || !available(owner)
            || owner.server.scope() != candidate.scope
        {
            return None;
        }
        let episode = owner.items.get(episode)?;
        belongs(owner.items.get(season)?, episode).then_some((owner, episode))
    }

    fn season_choices(&self, primary: &Viewer, m: &Value) -> Result<Vec<Source>> {
        let season = crate::host::field(m, "season")?;
        let (owner, _) = self
            .resume_owner(Some(primary), season)
            .context("Season unavailable")?;
        let scope = owner.server.scope();
        let mut episodes = m["episodes"]
            .as_array()
            .context("Episodes unavailable")?
            .iter()
            .filter_map(Value::as_str)
            .filter_map(|id| {
                let candidate = Source {
                    scope: scope.clone(),
                    season: season.into(),
                    episode: id.into(),
                };
                let (_, item) = self.season_source(primary, &candidate)?;
                Some((candidate, item.watched))
            });
        let first = episodes
            .next()
            .context("No playable episode in this season")?;
        let (anchor, _) = if first.1 {
            episodes.find(|(_, watched)| !watched).unwrap_or(first)
        } else {
            first
        };
        let mut choices = Vec::new();
        // The combined Plex/Jellyfin children page keeps both rows. Reuse its
        // library pairing and unique work match, and check the cut separately.
        if let Some(other) = &self.other
            && let Some((left_season, right_season)) = self.twin(primary, &json!(anchor.season))
            && let Some((left_episode, right_episode)) = self.twin(primary, &json!(anchor.episode))
            && let Some((left, right)) = primary.items.get(&left_episode).zip(other.items.get(&right_episode))
            && self.rule(primary, left, right).is_some()
            && super::same_cut(left, right)
        {
            let alternate = if anchor.season == left_season && anchor.episode == left_episode {
                Some(Source { scope: other.server.scope(), season: format!("b:{right_season}"), episode: format!("b:{right_episode}") })
            } else if anchor.season == format!("b:{right_season}") && anchor.episode == format!("b:{right_episode}") {
                Some(Source { scope: primary.server.scope(), season: left_season, episode: left_episode })
            } else {
                None
            };
            if let Some(source) = alternate && self.season_source(primary, &source).is_some() {
                choices.push(source);
            }
        }
        // Only publish alternatives which the existing combined catalogue confirmed for both rows.
        if let (Some(seasons), Some(episodes)) = (
            self.ordered.copies(&anchor.season),
            self.ordered.copies(&anchor.episode),
        ) {
            for (scope, (id, _)) in seasons {
                if let Some((episode, _)) = episodes.get(scope)
                    && let (Some(season), Some(episode)) = (
                        self.resume_id(Some(primary), scope, id),
                        self.resume_id(Some(primary), scope, episode),
                    )
                {
                    let source = Source {
                        scope: scope.clone(),
                        season,
                        episode,
                    };
                    if source.scope != anchor.scope
                        && self.season_source(primary, &source).is_some()
                    {
                        choices.push(source);
                    }
                }
            }
        }
        choices.sort_by(|a, b| a.season.cmp(&b.season));
        choices.dedup();
        choices.insert(0, anchor);
        if let Some(copy) = m["copy"].as_str() {
            let i = choices
                .iter()
                .position(|s| s.episode == copy || s.season == copy)
                .context("That copy is no longer available")?;
            choices.swap(0, i);
        }
        Ok(choices)
    }

    fn season_command(&mut self, primary: &mut Viewer, m: &Value) -> Result<()> {
        let panel = self
            .season_together
            .open
            .as_ref()
            .context("Open Watch Together again")?;
        ensure!(!panel.submitted, "A party is already starting");
        let source = m["source"]
            .as_str()
            .and_then(|s| s.parse::<usize>().ok())
            .and_then(|i| panel.sources.get(i))
            .context("Choose a source")?;
        ensure!(
            self.season_choices(primary, &panel.context)?.contains(source),
            "That source is no longer available"
        );
        let (viewer, episode) = self
            .season_source(primary, source)
            .context("That source is no longer available")?;
        let raw = episode.id.clone();
        let other = source.episode.starts_with("b:");
        let selected = self
            .selected
            .lanes
            .iter()
            .position(|l| std::ptr::eq(&l.viewer, viewer));
        let cmd = &m["command"];
        let action = crate::host::field(cmd, "action")?;
        ensure!(
            match action {
                "party" => true,
                "sync" =>
                    viewer.server.provider() == Provider::Jellyfin
                        && matches!(cmd["name"].as_str(), Some("create" | "join")),
                _ => false,
            },
            "That action is not available for this source"
        );
        ensure!(
            std::iter::once(&*primary)
                .chain(self.additional())
                .all(|v| {
                    !v.player.direct
                        && !v.player.in_group()
                        && v.player.session.status().snapshot.item_id.is_none()
                }),
            "Leave playback or the group before starting Watch Together"
        );
        primary.cancel_play_queue();
        for viewer in self.additional_mut() {
            viewer.cancel_play_queue();
        }
        let target = if let Some(i) = selected {
            &mut self.selected.lanes[i].viewer
        } else if other {
            self.other
                .as_mut()
                .context("That source is no longer available")?
        } else {
            primary
        };
        if action == "party" {
            let start = Start::item(raw);
            target.player.season_party(cmd, start)?;
        } else {
            target.player.season_sync(cmd, Start::item(raw))?;
        }
        self.selected.playing = selected;
        self.playing_other = other;
        self.resume = None;
        self.season_together.open.as_mut().unwrap().submitted = true;
        Ok(())
    }
}

impl Host {
    pub(in crate::host) fn season_together(&mut self, action: &str, m: &Value) -> bool {
        if !matches!(
            action,
            "season_together_open" | "season_together_run" | "season_together_close"
        ) {
            return false;
        }
        let Some(ticket) = m["ticket"].as_str().filter(|s| !s.is_empty()) else {
            return true;
        };
        let state = &mut self.sources.season_together;
        if action != "season_together_open"
            && state.open.as_ref().is_none_or(|p| p.ticket != ticket)
        {
            return true;
        }
        if action == "season_together_close" {
            state.open = None;
            return true;
        }
        let mut event = json!({"event":"season_together","ticket":ticket});
        let result = if action == "season_together_open" {
            state.open = None;
            self.viewer.as_ref().context("Connect a server first").and_then(|primary| {
                let sources = self.sources.season_choices(primary, m)?;
                let rows: Vec<_> = sources.iter().enumerate().filter_map(|(id, source)| {
                    let (viewer, ep) = self.sources.season_source(primary, source)?;
                    Some(json!({"id":id.to_string(), "provider":viewer.server.provider(),
                        "server":viewer.server.name(), "episode":{"id":source.episode,"name":ep.title,
                        "series_name":ep.series_title,"season":ep.season,"episode":ep.number}}))
                }).collect();
                event["sources"] = json!(rows);
                self.sources.season_together.open = Some(Panel { ticket: ticket.into(), context: m.clone(), sources, submitted: false });
                Ok(())
            })
        } else {
            self.viewer
                .as_mut()
                .context("Connect a server first")
                .and_then(|primary| self.sources.season_command(primary, m))
                .map(|()| event["submitted"] = json!(true))
        };
        if let Err(e) = result {
            event["error"] = json!(e.to_string());
        }
        self.events.push_back(event);
        true
    }
}
