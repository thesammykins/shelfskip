//! When to look for Cast devices, and which ones to keep showing.
use std::time::Duration;

/// How often to look while a title page or player is in view.
const EVERY: Duration = Duration::from_secs(60);
/// Switching windows back and forth starts at most one search in this time.
const APART: Duration = Duration::from_secs(10);
/// A sleepy device can miss one search. Two in a row and it has gone.
const MISSES: u8 = 2;

pub trait Device {
    fn id(&self) -> &str;
}

pub struct Devices<D> {
    rows: Vec<(D, u8)>,
    watching: bool,
    searching: bool,
    due: bool,
    asked: bool,
    last: Option<Duration>,
    pub refused: bool,
}

impl<D> Default for Devices<D> {
    fn default() -> Self {
        Self {
            rows: vec![],
            watching: false,
            searching: false,
            due: false,
            asked: false,
            last: None,
            refused: false,
        }
    }
}

/// What a finished search means for the windows.
pub struct Outcome {
    pub changed: bool,
    /// Someone asked for this search and is waiting for an answer.
    pub asked: bool,
}

impl<D: Device> Devices<D> {
    pub fn iter(&self) -> impl Iterator<Item = &D> {
        self.rows.iter().map(|(d, _)| d)
    }

    /// Whether a title page or player is in view in the focused window.
    pub fn watch(&mut self, on: bool) {
        self.due |= on && !self.watching;
        self.due &= on;
        self.watching = on;
    }

    pub fn ask(&mut self) {
        self.asked = true;
    }

    /// True when a search should start now. The caller must finish it.
    pub fn start(&mut self, now: Duration) -> bool {
        let since = |gap| self.last.is_none_or(|at| now.saturating_sub(at) >= gap);
        let start = !self.searching
            && (self.asked || self.due && since(APART) || self.watching && since(EVERY));
        if start {
            self.searching = true;
            self.due = false;
        }
        start
    }

    /// `None` is a search that couldn't run, which says nothing about devices.
    pub fn finish(&mut self, now: Duration, found: Option<Vec<D>>, refused: bool) -> Outcome {
        self.searching = false;
        self.last = Some(now);
        let mut changed = std::mem::replace(&mut self.refused, refused) != refused;
        if let Some(found) = found {
            for (device, misses) in &mut self.rows {
                *misses = if found.iter().any(|f| f.id() == device.id()) {
                    0
                } else {
                    *misses + 1
                };
            }
            let before = self.rows.len();
            self.rows.retain(|(_, misses)| *misses < MISSES);
            changed |= self.rows.len() != before;
            for device in found {
                // Keep the newest address and name, in the same place.
                if let Some(row) = self.rows.iter_mut().find(|(d, _)| d.id() == device.id()) {
                    row.0 = device;
                } else {
                    self.rows.push((device, 0));
                    changed = true;
                }
            }
        }
        Outcome {
            changed,
            asked: std::mem::take(&mut self.asked),
        }
    }
}
