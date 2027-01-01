//! When the next queued episode is offered, and when it may start by itself.
//! The clock counts only while the offer can be seen and playback isn't held.
use crate::settings::Settings;
use std::time::Duration;

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize)]
pub struct Offer {
    /// None waits for the viewer.
    pub remaining_ms: Option<u64>,
    pub total_ms: u64,
    pub asking: bool,
}

#[derive(Default)]
pub struct UpNext {
    offer: Option<Offer>,
    sampled: Duration,
    cancelled: bool,
}

impl UpNext {
    /// `due` is true from the closing credits, and after the last frame.
    /// Returns true once, when the next episode should start.
    pub fn sample(
        &mut self,
        now: Duration,
        due: bool,
        running: bool,
        idle: Duration,
        settings: Settings,
    ) -> bool {
        let elapsed = now.saturating_sub(self.sampled);
        self.sampled = now;
        if !due || self.cancelled {
            self.offer = None;
            return false;
        }
        let total_ms = u64::from(settings.next_after) * 1000;
        let fresh = self.offer.is_none();
        let offer = self.offer.get_or_insert(Offer {
            remaining_ms: None,
            total_ms,
            // Decide once. Moving the pointer to answer must not start the clock.
            asking: settings.still_watching > 0
                && idle >= Duration::from_secs(3600 * u64::from(settings.still_watching)),
        });
        if fresh || offer.total_ms != total_ms {
            offer.total_ms = total_ms;
            offer.remaining_ms = (total_ms > 0 && !offer.asking).then_some(total_ms);
        } else if running && let Some(left) = &mut offer.remaining_ms {
            *left = left.saturating_sub(elapsed.as_millis() as u64);
            if *left == 0 {
                self.offer = None;
                self.cancelled = true;
                return true;
            }
        }
        false
    }

    pub fn offer(&self) -> Option<Offer> {
        self.offer
    }

    /// Lasts for this episode, even if the viewer rewinds.
    pub fn cancel(&mut self) {
        self.offer = None;
        self.cancelled = true;
    }

    pub fn cancelled(&self) -> bool {
        self.cancelled
    }
}
