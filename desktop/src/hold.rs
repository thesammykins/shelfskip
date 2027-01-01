//! A press may begin only after a neutral sample in this playback, while focused.
//! A continuous down state alone (including OS auto-repeat on focus gain) never arms it.
use std::{collections::BTreeMap, time::Duration};

/// If Shift goes up first, the same physical key can press ':' and release ';'.
/// Keep the initial symbol through repeats and release so it cannot stay down.
pub fn paired_key<K: Copy + Ord>(
    pressed: &mut BTreeMap<K, K>,
    physical: K,
    symbol: K,
    down: bool,
) -> K {
    if down {
        *pressed.entry(physical).or_insert(symbol)
    } else {
        pressed.remove(&physical).unwrap_or(symbol)
    }
}

/// A native fullscreen transition can swallow key-up. Only release a key we
/// saw pressed and the OS now reports up. Never infer a new press from a poll.
pub fn missed_release<K: Ord>(
    pressed: &mut BTreeMap<K, K>,
    physical: K,
    is_down: impl FnOnce() -> bool,
) -> Option<K> {
    if pressed.contains_key(&physical) && !is_down() {
        pressed.remove(&physical)
    } else {
        None
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Action {
    Stop,
    WatchedNext,
    UnwatchedStop,
}

#[derive(Default)]
pub struct Hold {
    item: Option<u64>,
    armed: bool,
    press: Option<(Action, Duration)>,
    duration: Option<Duration>,
}

pub const REQUIRED: Duration = Duration::from_secs(3);

impl Hold {
    pub fn set_seconds(&mut self, seconds: u8) {
        let duration = Duration::from_secs(seconds.clamp(1, 5).into());
        if self.duration.unwrap_or(REQUIRED) != duration {
            self.press = None;
            self.armed = false;
            self.duration = Some(duration);
        }
    }

    /// The keys changed. A key still down must come up before it can hold.
    pub fn rebound(&mut self) {
        self.press = None;
        self.armed = false;
    }

    pub fn armed(&self) -> bool {
        self.armed
    }

    /// `eligible` is false during blur, editing, an open menu, a chord, an
    /// ambiguous input, or when no player has reached its first frame.
    pub fn sample(
        &mut self,
        now: Duration,
        item: u64,
        eligible: bool,
        down: Option<Action>,
        fresh: bool,
    ) -> Option<Action> {
        if self.item != Some(item) || !eligible {
            self.item = Some(item);
            self.press = None;
            self.armed = false;
        }
        if !eligible {
            return None;
        }
        let Some(key) = down else {
            self.armed = true;
            self.press = None;
            return None;
        };
        if fresh {
            self.press = self.armed.then_some((key, now));
        }
        self.armed = false;
        let (active, start) = self.press?;
        if active != key {
            self.press = None;
            return None;
        }
        if now.saturating_sub(start) >= self.duration.unwrap_or(REQUIRED) {
            self.press = None;
            return Some(key);
        }
        None
    }

    pub fn progress(&self, now: Duration) -> Option<(Action, f32)> {
        let (action, start) = self.press?;
        Some((
            action,
            (now.saturating_sub(start).as_secs_f32()
                / self.duration.unwrap_or(REQUIRED).as_secs_f32())
            .min(1.0),
        ))
    }
}
