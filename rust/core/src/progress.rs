//! One ordered writer per app. No credentials, URLs or display titles in the journal.
use crate::{
    Details, Playback, Server, State,
    identity::{atomic_write, id, send},
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use chrono::{DateTime, Utc};
use reqwest::Method;
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, atomic::Ordering};

#[derive(Serialize, Deserialize, Clone, Copy, PartialEq)]
enum Intent {
    Bookmark,
    Finish,
    Clear,
}

#[derive(Serialize, Deserialize, Clone, Copy, PartialEq)]
struct Attempt {
    target: u64,
    until: i64,
}

#[derive(Serialize, Deserialize, Clone, Copy, PartialEq, Default)]
struct PlexFinishes {
    remaining: u32,
    attempt: Option<Attempt>,
}

/// Scrobble increments a count. A missing reply is not permission to increment it again.
pub enum PlexFinishAction {
    Send,
    Confirmed,
    PreferRemote,
}

pub fn plex_finish_action(
    plays: u64,
    target: Option<u64>,
    newer: bool,
    offset: u64,
    stamp: Option<i64>,
    attempted_until: Option<i64>,
) -> PlexFinishAction {
    if let Some(target) = target
        && plays >= target
        && (!newer
            || (plays == target && offset == 0 && stamp.is_some() && stamp <= attempted_until))
    {
        PlexFinishAction::Confirmed
    } else if newer {
        PlexFinishAction::PreferRemote
    } else {
        PlexFinishAction::Send
    }
}

#[derive(Serialize, Deserialize, PartialEq)]
struct Entry {
    item: String,
    guid: String,
    at: i64,
    intent: Intent,
    position: u64,
    duration: u64,
    count: u64,
    // A partial rewatch can follow completed plays of the same saved copy.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    previous_plays: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    plex: Option<PlexFinishes>,
    session: String,
    pending: bool,
    server_stamp: Option<i64>,
}

/// Dispatch in order, on a network worker. The checkpoint is already durable.
pub struct Report {
    delivery: Delivery,
    entry: Entry,
    path: PathBuf,
    writes: Arc<Mutex<()>>,
}

enum Delivery {
    Session(Box<Playback>, State),
    Recovery(Box<Server>),
}

pub struct Journal {
    root: PathBuf,
    current: Option<String>,
    previous_plays: Option<u64>,
    finished: bool,
    writes: Arc<Mutex<()>>,
}

impl Journal {
    pub fn new(root: &Path) -> Self {
        Self {
            root: root.join("progress"),
            current: None,
            previous_plays: None,
            finished: false,
            writes: Arc::default(),
        }
    }

    fn path(&self, server: &Server, item: &str) -> Result<PathBuf> {
        Ok(self
            .root
            .join(server.scope())
            .join(format!("item-{}.json", id(item)?)))
    }

    fn read(path: &Path) -> Result<Entry> {
        let e: Entry = serde_json::from_slice(&std::fs::read(path)?)?;
        id(&e.item)?;
        id(&e.session)?;
        ensure!(
            e.duration > 0
                && e.duration <= i64::MAX as u64 / 10000
                && e.position <= e.duration
                && e.previous_plays.is_none_or(|n| n > 0 && n < e.count)
                && e.plex.is_none_or(|f| {
                    e.pending
                        && e.intent != Intent::Clear
                        && f.remaining > 0
                        && u64::from(f.remaining) <= e.count
                        && f.attempt.is_none_or(|a| a.target > 0 && a.until > 0)
                })
                && e.at > 0,
            "Invalid bookmark"
        );
        Ok(e)
    }

    pub fn apply(&self, server: &Server, details: &mut Details) {
        self.overlay(server, details, false);
    }

    pub(crate) fn overlay(&self, server: &Server, details: &mut Details, saved: bool) {
        let Ok(path) = self.path(server, &details.item.id) else {
            return;
        };
        let Ok(e) = Self::read(&path) else { return };
        if e.item != details.item.id
            || details.guid != e.guid
            || e.remote_wins(server.provider(), &details.item, details.play_count)
        {
            return;
        }
        if !saved && !e.pending && (server.provider() != Provider::Plex || e.position > 60000) {
            return;
        }
        details.item.resume = if e.intent == Intent::Bookmark {
            e.position
        } else {
            0
        };
        if e.intent != Intent::Bookmark || e.previous_plays.is_some() {
            details.item.watched = e.intent != Intent::Clear;
        }
    }

    /// Feed only first frame, ten-second checkpoints, pause/seek and one terminal event.
    pub fn checkpoint(
        &mut self,
        p: &Playback,
        state: State,
        position: u64,
    ) -> Result<Option<Report>> {
        if let crate::playback::Origin::Live(tuner) = &p.media.origin {
            tuner.report(state, position);
            return Ok(None);
        }
        let server = p.server();
        let position = position.min(p.duration);
        if state == State::Started {
            if self.current.as_ref() == Some(&p.session) {
                return Ok(None);
            }
            ensure!(self.current.is_none(), "Close the previous playback first");
        } else if self.current.as_ref() != Some(&p.session) {
            return Ok(None);
        } else if self.finished && state != State::Unwatched {
            if state.terminal() {
                self.current = None;
            }
            return Ok(None);
        }
        let intent = match state {
            State::Unwatched => Intent::Clear,
            State::Ended | State::Watched => Intent::Finish,
            State::Stopped | State::Paused if p.completion.is_some_and(|at| position >= at) => {
                Intent::Finish
            }
            _ => Intent::Bookmark,
        };
        let path = self.path(server, &p.item.id)?;
        let mut entry = Entry {
            item: p.item.id.clone(),
            guid: p.guid.clone(),
            at: Utc::now().timestamp_millis(),
            intent,
            position,
            duration: p.duration,
            count: p.count.saturating_add(1),
            previous_plays: None,
            plex: None,
            session: p.session.clone(),
            pending: true,
            server_stamp: None,
        };
        {
            let _write = self.writes.lock().unwrap();
            if intent != Intent::Clear {
                let plex = server.provider() == Provider::Plex;
                let old = if plex || state == State::Started {
                    Self::read(&path)
                        .ok()
                        .filter(|old| old.item == entry.item && old.guid == entry.guid)
                        .filter(|old| old.pending || p.offline())
                        .filter(|old| !old.remote_wins(server.provider(), &p.item, p.count))
                } else {
                    None
                };
                // A download's metadata predates every offline play. Take the count once,
                // before this session, so pause and stop cannot count the same end twice.
                entry.previous_plays = if state == State::Started {
                    old.as_ref().and_then(Entry::completed_plays)
                } else {
                    self.previous_plays
                };
                if let Some(plays) = entry.previous_plays {
                    entry.count = p
                        .count
                        .max(plays)
                        .checked_add(1)
                        .context("Invalid play count")?;
                }
                if plex {
                    // A worker can acknowledge a finish while this session is playing.
                    // Carry only the debt still on disk, not a session-start snapshot.
                    let mut finishes = old.as_ref().map(Entry::finishes).unwrap_or_default();
                    if intent == Intent::Finish {
                        finishes.remaining = finishes
                            .remaining
                            .checked_add(1)
                            .context("Invalid play count")?;
                    }
                    entry.plex = (finishes.remaining > 0).then_some(finishes);
                    entry.server_stamp = old.and_then(|e| e.server_stamp);
                }
            }
            atomic_write(&path, &serde_json::to_vec(&entry)?)?;
            server.progress_revision.fetch_add(1, Ordering::Release);
        }
        // Started means a frame reached the viewer. Do not arm or retire the
        // session until the write succeeds, so a failed checkpoint can be retried.
        if state == State::Started {
            self.current = Some(p.session.clone());
            self.previous_plays = entry.previous_plays;
            self.finished = false;
        } else if state.terminal() {
            self.current = None;
        }
        if server.provider() == Provider::Plex {
            if matches!(state, State::Started | State::Playing) {
                return Ok(None);
            }
            self.finished = intent == Intent::Finish;
        }
        // Offline playback owns no remote session. Keep a local checkpoint and
        // reconcile it like a recovered bookmark, never a fabricated start/stop.
        let delivery = if p.offline() {
            if !state.terminal() {
                return Ok(None);
            }
            Delivery::Recovery(Box::new(server.clone()))
        } else {
            Delivery::Session(Box::new(p.clone()), state)
        };
        Ok(Some(Report {
            delivery,
            entry,
            path,
            writes: self.writes.clone(),
        }))
    }

    pub fn mark(&self, server: &Server, item: &str, watched: bool) -> Result<()> {
        let path = self.path(server, item)?;
        let pending = Self::read(&path).ok();
        server.mark(item, watched)?;
        let _write = self.writes.lock().unwrap();
        if pending.is_some() && Self::read(&path).ok() == pending {
            std::fs::remove_file(path)?;
        }
        server.progress_revision.fetch_add(1, Ordering::Release);
        Ok(())
    }

    /// Snapshot pending writes before starting a new play. The same worker sends
    /// these first, without opening a second live session or blocking playback.
    pub fn pending(&self, server: &Server) -> Result<Vec<Report>> {
        let dir = self.root.join(server.scope());
        if !dir.exists() {
            return Ok(Vec::new());
        }
        let mut pending = Vec::new();
        for file in std::fs::read_dir(dir)? {
            let path = file?.path();
            if path.extension().is_none_or(|ext| ext != "json") {
                continue;
            }
            let Ok(entry) = Self::read(&path) else {
                continue;
            };
            if !entry.pending
                || self.current.as_ref() == Some(&entry.session)
                || self.path(server, &entry.item)? != path
            {
                continue;
            }
            pending.push(Report {
                delivery: Delivery::Recovery(Box::new(server.clone())),
                entry,
                path,
                writes: self.writes.clone(),
            });
        }
        pending.sort_by_key(|r| r.entry.at);
        Ok(pending)
    }
}

impl Report {
    pub fn item(&self) -> &str {
        &self.entry.item
    }

    pub fn send(mut self) -> Result<()> {
        let server = match &self.delivery {
            Delivery::Session(play, _) => play.server(),
            Delivery::Recovery(server) => server.as_ref(),
        };
        if server.provider() == Provider::Plex {
            let server = server.clone();
            return self.send_plex(&server);
        }
        let entry = &self.entry;
        if let Delivery::Recovery(_) = &self.delivery {
            let current = server.details(&entry.item, None)?;
            ensure!(current.guid == entry.guid, "The original title changed");
            let _write = self.writes.lock().unwrap();
            if !Journal::read(&self.path).is_ok_and(|old| old == *entry) {
                return Ok(());
            }
            if entry.superseded(&current.item) {
                std::fs::remove_file(&self.path)?;
                return Ok(());
            }
            drop(_write);
            let confirmed = entry.intent == Intent::Finish
                && current.item.watched
                && current.play_count >= entry.count;
            if !confirmed {
                entry.save_jellyfin(server, &current)?;
            }
        } else if let Delivery::Session(play, state) = &self.delivery {
            let state = *state;
            play.jellyfin_report(
                state,
                if state == State::Ended {
                    play.duration
                } else {
                    entry.position
                },
            )?;
            if !state.terminal() {
                return Ok(());
            }
            // Stopped can itself mark the title watched. Apply U afterwards.
            if state == State::Unwatched {
                server.mark(&entry.item, false)?;
            }
            // Failed closes a session without saving the last position.
            if entry.completed_plays().is_some() || state == State::Interrupted {
                let current = server.details(&entry.item, None)?;
                if state == State::Interrupted
                    || !current.item.watched
                    || entry
                        .completed_plays()
                        .is_some_and(|n| n > current.play_count)
                    || (entry.intent == Intent::Finish && current.item.resume != 0)
                {
                    entry.save_jellyfin(server, &current)?;
                }
            }
        }
        // A delayed reply must never acknowledge a newer seek or a rewatch.
        self.update(|entry| entry.pending = false)?;
        Ok(())
    }

    fn update(&mut self, change: impl FnOnce(&mut Entry)) -> Result<bool> {
        let _write = self.writes.lock().unwrap();
        if !Journal::read(&self.path).is_ok_and(|old| old == self.entry) {
            return Ok(false);
        }
        change(&mut self.entry);
        atomic_write(&self.path, &serde_json::to_vec(&self.entry)?)?;
        Ok(true)
    }

    // A new checkpoint can inherit a write in flight. Pass on just its receipt,
    // never the old position, play count or pending flag.
    fn receipt(&mut self, stamp: Option<i64>) -> Result<bool> {
        let until = Utc::now().timestamp_millis();
        let _write = self.writes.lock().unwrap();
        let Ok(mut latest) = Journal::read(&self.path) else {
            return Ok(false);
        };
        if !latest.pending || latest.item != self.entry.item || latest.guid != self.entry.guid {
            return Ok(false);
        }
        let current = latest == self.entry;
        if let Some(attempt) = self.entry.plex.and_then(|f| f.attempt) {
            let Some(inherited) = latest.plex.as_mut().and_then(|f| f.attempt.as_mut()) else {
                return Ok(false);
            };
            if *inherited != attempt {
                return Ok(false);
            }
            inherited.until = until;
        } else {
            if !current && stamp.is_none() {
                return Ok(false);
            }
            latest.server_stamp = stamp;
            latest.pending = !current;
        }
        atomic_write(&self.path, &serde_json::to_vec(&latest)?)?;
        self.entry = latest;
        Ok(current)
    }

    fn send_plex(mut self, server: &Server) -> Result<()> {
        // A queued report predates receipts for earlier writes on the same worker.
        let Ok(latest) = Journal::read(&self.path) else {
            return Ok(());
        };
        if !latest.pending
            || latest.session != self.entry.session
            || latest.at != self.entry.at
            || latest.item != self.entry.item
            || latest.guid != self.entry.guid
            || latest.intent != self.entry.intent
            || latest.position != self.entry.position
        {
            return Ok(());
        }
        self.entry = latest;
        let mut finishes = self.entry.finishes();
        let recovery = matches!(self.delivery, Delivery::Recovery(_));
        if finishes.remaining > 0 || recovery {
            let mut current = server.details(self.item(), None)?;
            loop {
                ensure!(
                    current.guid == self.entry.guid,
                    "The original title changed"
                );
                match self.entry.finish_action(&current.item, current.play_count) {
                    PlexFinishAction::PreferRemote => {
                        // A later viewing replaces both the queue and the saved copy's place.
                        self.update(|entry| {
                            entry.plex = None;
                            entry.pending = false;
                            entry.server_stamp = current.item.last_played;
                            entry.position = current.item.resume.min(entry.duration);
                            entry.intent = if entry.position > 0 {
                                Intent::Bookmark
                            } else if current.item.watched {
                                Intent::Finish
                            } else {
                                Intent::Clear
                            };
                            entry.count = current.play_count.saturating_add(1);
                            entry.previous_plays =
                                (current.play_count > 0).then_some(current.play_count);
                            if entry.intent == Intent::Finish {
                                entry.count = current.play_count;
                                entry.previous_plays = None;
                            }
                        })?;
                        server.progress_revision.fetch_add(1, Ordering::Release);
                        return Ok(());
                    }
                    PlexFinishAction::Confirmed => {
                        finishes.remaining -= 1;
                        finishes.attempt = None;
                        if !self.update(|entry| {
                            entry.server_stamp = current.item.last_played;
                            entry.plex = (finishes.remaining > 0).then_some(finishes);
                            entry.pending =
                                finishes.remaining > 0 || entry.intent != Intent::Finish;
                        })? || !self.entry.pending
                        {
                            return Ok(());
                        }
                    }
                    PlexFinishAction::Send if finishes.remaining == 0 => break,
                    PlexFinishAction::Send => {
                        let target = current
                            .play_count
                            .checked_add(1)
                            .context("Invalid play count")?;
                        finishes.attempt = Some(Attempt {
                            target,
                            until: Utc::now().timestamp_millis(),
                        });
                        if !self.update(|entry| entry.plex = Some(finishes))? {
                            return Ok(());
                        }
                        let result = server.mark(self.item(), true);
                        // Bound an ambiguous write even when the response went missing.
                        if !self.receipt(None)? {
                            return result;
                        }
                        result?;
                        current = server.details(self.item(), None)?;
                        ensure!(
                            current.play_count >= target,
                            "Plex has not confirmed the finish"
                        );
                    }
                }
            }
        }
        // A delayed session report can have been overtaken by a rewatch or a seek.
        if !Journal::read(&self.path).is_ok_and(|old| old == self.entry) {
            return Ok(());
        }
        let entry = &self.entry;
        let stamp = if entry.intent == Intent::Clear {
            server.mark(&entry.item, false)?;
            None
        } else {
            let paused = matches!(self.delivery, Delivery::Session(_, State::Paused));
            server.timeline(
                &entry.item,
                entry.duration,
                &entry.session,
                entry.position,
                if paused { "paused" } else { "stopped" },
            )?;
            if recovery
                || entry.position <= 60000
                || Journal::read(&self.path).is_ok_and(|e| e != *entry)
            {
                let after = server.details(&entry.item, None)?;
                ensure!(after.guid == entry.guid, "The original title changed");
                ensure!(
                    entry.position <= 60000 || entry.position == after.item.resume,
                    "Plex has not confirmed the bookmark"
                );
                after.item.last_played
            } else {
                None
            }
        };
        self.receipt(stamp)?;
        Ok(())
    }
}

impl Entry {
    fn completed_plays(&self) -> Option<u64> {
        match self.intent {
            Intent::Finish => Some(self.count),
            Intent::Bookmark => self.previous_plays,
            Intent::Clear => None,
        }
    }

    fn superseded(&self, item: &crate::Item) -> bool {
        item.last_played
            .is_some_and(|t| t > self.at && Some(t) != self.server_stamp)
    }

    // A scrobble whose reply went missing can appear in Details before replay
    // sends the later pause. Keep that pause visible during reconciliation.
    fn remote_wins(&self, provider: Provider, item: &crate::Item, count: u64) -> bool {
        match provider {
            Provider::Plex => matches!(
                self.finish_action(item, count),
                PlexFinishAction::PreferRemote
            ),
            Provider::Jellyfin => self.superseded(item),
        }
    }

    fn finishes(&self) -> PlexFinishes {
        self.plex.unwrap_or_else(|| {
            // Before the queue existed a pending finish could already have been sent.
            if self.pending && self.intent == Intent::Finish {
                PlexFinishes {
                    remaining: 1,
                    attempt: Some(Attempt {
                        target: self.count,
                        until: self.at,
                    }),
                }
            } else {
                PlexFinishes::default()
            }
        })
    }

    fn finish_action(&self, item: &crate::Item, count: u64) -> PlexFinishAction {
        let attempt = self.finishes().attempt;
        plex_finish_action(
            count,
            attempt.map(|a| a.target),
            self.superseded(item),
            item.resume,
            item.last_played,
            attempt.map(|a| a.until),
        )
    }

    fn save_jellyfin(&self, server: &Server, current: &Details) -> Result<()> {
        if self.intent == Intent::Clear {
            return server.mark(&self.item, false);
        }
        let time = DateTime::from_timestamp_millis(self.at).context("Invalid viewing time")?;
        let mut body =
            json!({"PlaybackPositionTicks":self.position*10000,"LastPlayedDate":time.to_rfc3339()});
        if let Some(plays) = self.completed_plays() {
            body["Played"] = json!(true);
            body["PlayCount"] = json!(plays.max(current.play_count));
        }
        if self.intent == Intent::Finish {
            body["PlaybackPositionTicks"] = json!(0);
        }
        let path = format!(
            "UserItems/{}/UserData?userId={}",
            self.item, server.auth.viewer
        );
        send(server.request(Method::POST, &path)?.json(&body))?;
        Ok(())
    }
}
