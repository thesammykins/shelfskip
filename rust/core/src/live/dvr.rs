use super::*;

mod jellyfin;
mod plex;

#[derive(Clone, Debug)]
pub struct SavedRecording {
    pub id: String,
    pub title: String,
    pub delete_key: Option<String>,
    scope: String,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RecordingRule {
    Once,
    Series,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Booking {
    pub title: String,
    pub start: Option<i64>,
    pub end: Option<i64>,
    pub rule: RecordingRule,
    pub refused: bool,
    scope: String,
    key: Key,
    airing: Option<Airing>,
    padding: (i64, i64),
}

#[derive(Clone, Debug, PartialEq)]
enum Key {
    Jellyfin(String),
    Plex {
        subscription: u64,
        operation: Option<String>,
    },
}

#[derive(Clone, Debug, PartialEq)]
struct Airing {
    channel: String,
    dvr: Option<u64>,
    programme_id: Option<String>,
}

impl Booking {
    pub fn covers(&self, p: &Programme) -> bool {
        self.rule == RecordingRule::Once && self.matches(p)
    }

    fn matches(&self, p: &Programme) -> bool {
        self.scope == p.channel.scope
            && self.start == Some(p.start)
            && self.airing.as_ref().is_some_and(|a| {
                a.channel == p.channel.key
                    && a.dvr.is_none_or(|dvr| Some(dvr) == p.channel.dvr)
                    && a.programme_id.as_ref().is_none_or(|id| {
                        id == &p.id && self.end == Some(p.end) && self.title == p.title
                    })
            })
    }

    fn same(&self, other: &Self) -> bool {
        self.scope == other.scope
            && self.key == other.key
            && self.rule == other.rule
            && self.start == other.start
            && self.airing == other.airing
            && (matches!(self.key, Key::Plex { .. })
                || (self.end == other.end && self.title == other.title))
    }

    fn interval(&self) -> Option<(i64, i64)> {
        let start = self.start?;
        Some((
            start.saturating_sub(self.padding.0),
            self.end
                .unwrap_or_else(|| start.saturating_add(1))
                .saturating_add(self.padding.1),
        ))
    }
}

#[derive(Debug, Default)]
pub struct RecordingOptions {
    pub can_record_once: bool,
    pub can_record_series: bool,
    pub booking: Option<Booking>,
}

#[derive(Debug)]
pub enum RecordOutcome {
    Scheduled,
    Conflicts(Vec<Booking>),
}

impl Server {
    pub fn recording_options(&self, p: &Programme) -> Result<RecordingOptions> {
        let channel = self.station(&p.channel)?;
        if self.provider() == Provider::Jellyfin {
            if !self.jellyfin_dvr_allowed()? {
                return Ok(RecordingOptions::default());
            }
            let bookings = self.jellyfin_bookings(RecordingRule::Once)?;
            let booking = bookings.into_iter().find(|b| b.covers(p));
            let can_record_series = booking.is_none() && self.jellyfin_series(p, &channel)?;
            return Ok(RecordingOptions {
                can_record_once: booking.is_none(),
                can_record_series,
                booking,
            });
        }
        if !self.plex_dvr_allowed(std::slice::from_ref(&channel))? {
            return Ok(RecordingOptions::default());
        }
        let booking = self.plex_bookings()?.into_iter().find(|b| b.covers(p));
        let (can_record_once, can_record_series) = if booking.is_none() {
            let templates = self.plex_templates(p, &channel)?;
            (
                Self::plex_template(&templates, RecordingRule::Once).is_some(),
                self.plex_series_template(&templates)?.is_some(),
            )
        } else {
            (false, false)
        };
        Ok(RecordingOptions {
            can_record_once,
            can_record_series,
            booking,
        })
    }

    pub fn bookings(&self) -> Result<Vec<Booking>> {
        if self.provider() == Provider::Jellyfin {
            ensure!(
                self.jellyfin_dvr_allowed()?,
                "Recording is disabled for this viewer"
            );
            let mut bookings = self.jellyfin_bookings(RecordingRule::Series)?;
            bookings.extend(self.jellyfin_bookings(RecordingRule::Once)?);
            return Ok(bookings);
        }
        ensure!(
            self.plex_dvr_allowed(&self.channels()?)?,
            "Recording is disabled for this viewer"
        );
        self.plex_bookings()
    }

    pub fn record(
        &self,
        p: &Programme,
        rule: RecordingRule,
        replace: Option<&Booking>,
    ) -> Result<RecordOutcome> {
        let channel = self.station(&p.channel)?;
        if self.provider() == Provider::Jellyfin {
            return self.jellyfin_record(p, &channel, rule, replace);
        }
        self.plex_record(p, &channel, rule, replace)
    }

    pub fn cancel_booking(&self, booking: &Booking) -> Result<()> {
        ensure!(
            booking.scope == self.scope(),
            "Booking belongs to another viewer"
        );
        if self.provider() == Provider::Jellyfin {
            self.jellyfin_cancel(booking)
        } else {
            self.plex_cancel(booking)
        }
    }
}

// Only one still-current conflict may be replaced, even if the caller held a valid earlier snapshot.
fn conflict_outcome(
    conflicts: Vec<Booking>,
    replace: Option<&Booking>,
) -> Result<Option<RecordOutcome>> {
    if let Some(replace) = replace {
        ensure!(
            matches!(conflicts.as_slice(), [one] if one.same(replace)),
            "The overlap has changed"
        );
    } else if !conflicts.is_empty() {
        return Ok(Some(RecordOutcome::Conflicts(conflicts)));
    }
    Ok(None)
}
