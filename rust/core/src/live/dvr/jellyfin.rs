use super::*;

impl RecordingRule {
    fn jellyfin_path(self) -> &'static str {
        match self {
            Self::Once => "LiveTv/Timers",
            Self::Series => "LiveTv/SeriesTimers",
        }
    }
}

impl Server {
    pub(super) fn jellyfin_dvr_allowed(&self) -> Result<bool> {
        Ok(self.tv_policy()?["EnableLiveTvManagement"] == true)
    }

    pub fn saved_recordings(&self) -> Result<Option<Vec<SavedRecording>>> {
        if self.provider() != Provider::Jellyfin || !self.jellyfin_dvr_allowed()? {
            return Ok(None);
        }
        let reply = json(self.request(Method::GET, "LiveTv/Recordings")?.query(&[
            ("isInProgress", "false"),
            ("fields", "CanDelete,MediaSources,Etag"),
        ]))?;
        Ok(Some(
            rows(&reply, "Items")
                .iter()
                .filter_map(|row| {
                    if row["ServerId"] != self.auth.machine || row["IsFolder"] != false {
                        return None;
                    }
                    Some(SavedRecording {
                        scope: self.scope(),
                        id: hex(&row["Id"])?,
                        title: field(&row["Name"]).filter(|name| !name.trim().is_empty())?,
                        delete_key: delete_key(row),
                    })
                })
                .collect(),
        ))
    }

    pub fn delete_recording(&self, selected: &SavedRecording) -> Result<Vec<SavedRecording>> {
        ensure!(
            selected.scope == self.scope() && selected.delete_key.is_some(),
            "Cannot delete this recording"
        );
        ensure!(
            self.saved_recordings()?.is_some_and(|rows| rows
                .iter()
                .any(|row| row.id == selected.id
                    && row.title == selected.title
                    && row.delete_key == selected.delete_key)),
            "This recording has changed"
        );
        let path = format!("Items/{}", selected.id);
        let row = self.get(&path)?;
        ensure!(
            row["Id"] == selected.id
                && row["Name"] == selected.title
                && row["ServerId"] == self.auth.machine
                && delete_key(&row) == selected.delete_key,
            "Cannot delete this recording"
        );
        // The LiveTv/Recordings DELETE only removes the entry. Delete the item to remove the file.
        send(self.request(Method::DELETE, &path)?)?;
        let remaining = self.saved_recordings()?.context("Deletion not confirmed")?;
        ensure!(
            remaining.iter().all(|row| row.id != selected.id),
            "Deletion not confirmed"
        );
        Ok(remaining)
    }

    pub(super) fn jellyfin_bookings(&self, rule: RecordingRule) -> Result<Vec<Booking>> {
        let scope = self.scope();
        let mut bookings: Vec<_> = rows(&self.get(rule.jellyfin_path())?, "Items")
            .iter()
            .filter_map(|row| {
                if row["ServerId"] != self.auth.machine
                    || (rule == RecordingRule::Once
                        && !matches!(
                            row["Status"].as_str()?,
                            "New" | "InProgress" | "ConflictedOk" | "ConflictedNotOk"
                        ))
                {
                    return None;
                }
                let start = timestamp(&row["StartDate"])?;
                let end = timestamp(&row["EndDate"]).filter(|end| *end > start)?;
                Some(Booking {
                    title: field(&row["Name"])?,
                    scope: scope.clone(),
                    rule,
                    refused: false,
                    key: Key::Jellyfin(hex(&row["Id"])?),
                    start: Some(start),
                    end: Some(end),
                    airing: Some(Airing {
                        channel: hex(&row["ChannelId"])?,
                        dvr: None,
                        programme_id: Some(hex(&row["ProgramId"])?),
                    }),
                    padding: (
                        row["PrePaddingSeconds"].as_i64().unwrap_or(0),
                        row["PostPaddingSeconds"].as_i64().unwrap_or(0),
                    ),
                })
            })
            .collect();
        bookings.sort_by_key(|b| b.start);
        Ok(bookings)
    }

    pub(super) fn jellyfin_series(&self, p: &Programme, channel: &Channel) -> Result<bool> {
        let item = self.get(&format!("LiveTv/Programs/{}", id(&p.id)?))?;
        ensure!(
            self.show(channel, &item, "Id")
                .is_some_and(|fresh| fresh.same_airing(p)),
            "Programme changed. Refresh the guide."
        );
        Ok(item["IsSeries"] == true && field(&item["SeriesTimerId"]).is_none())
    }

    pub(super) fn jellyfin_record(
        &self,
        p: &Programme,
        channel: &Channel,
        rule: RecordingRule,
        replace: Option<&Booking>,
    ) -> Result<RecordOutcome> {
        ensure!(
            self.jellyfin_dvr_allowed()?,
            "Recording is disabled for this viewer"
        );
        let pending = self.jellyfin_bookings(RecordingRule::Once)?;
        ensure!(!pending.iter().any(|b| b.covers(p)), "Already scheduled");
        let defaults = json(
            self.request(Method::GET, "LiveTv/Timers/Defaults")?
                .query(&[("programId", id(&p.id)?)]),
        )?;
        ensure!(
            self.show(channel, &defaults, "ProgramId")
                .is_some_and(|fresh| fresh.same_airing(p)),
            "Programme changed. Refresh the guide."
        );
        if rule == RecordingRule::Series {
            ensure!(
                self.jellyfin_series(p, channel)?,
                "Jellyfin cannot record this series"
            );
        }
        let conflicts = pending
            .into_iter()
            .filter(|b| {
                b.interval()
                    .is_some_and(|(start, end)| start < p.end && end > p.start)
            })
            .collect();
        if let Some(outcome) = conflict_outcome(conflicts, replace)? {
            return Ok(outcome);
        }
        send(
            self.request(Method::POST, rule.jellyfin_path())?
                .json(&defaults),
        )?;
        ensure!(
            self.jellyfin_bookings(rule)?.iter().any(|b| b.matches(p)),
            "Recording not confirmed"
        );
        if let Some(replace) = replace {
            self.jellyfin_cancel(replace)?;
        }
        Ok(RecordOutcome::Scheduled)
    }

    pub(super) fn jellyfin_cancel(&self, booking: &Booking) -> Result<()> {
        ensure!(
            self.jellyfin_dvr_allowed()?,
            "Recording is disabled for this viewer"
        );
        let Key::Jellyfin(timer) = &booking.key else {
            anyhow::bail!("Invalid Jellyfin booking");
        };
        ensure!(
            self.jellyfin_bookings(booking.rule)?
                .iter()
                .any(|b| b.same(booking)),
            "Booking changed. Refresh the schedule."
        );
        send(self.request(
            Method::DELETE,
            &format!("{}/{}", booking.rule.jellyfin_path(), id(timer)?),
        )?)?;
        ensure!(
            !self
                .jellyfin_bookings(booking.rule)?
                .iter()
                .any(|b| b.key == booking.key),
            "Cancellation not confirmed"
        );
        Ok(())
    }
}

fn delete_key(row: &Value) -> Option<String> {
    if row["IsFolder"] != false
        || row["CanDelete"] != true
        || !(row["PartCount"].is_null() || row["PartCount"].as_u64() == Some(1))
    {
        return None;
    }
    let [source] = rows(row, "MediaSources") else {
        return None;
    };
    Some(json!([field(&source["Id"])?, row["Etag"].as_str()]).to_string())
}
