use super::*;
use std::collections::HashSet;

fn item<'a>(row: &'a Value, names: &[&str]) -> Option<&'a Value> {
    names.iter().find_map(|name| {
        let value = &row[*name];
        if value.is_object() {
            Some(value)
        } else {
            value.as_array()?.first().filter(|v| v.is_object())
        }
    })
}

fn title(row: &Value) -> Option<String> {
    let name = field(&row["title"]);
    match (field(&row["grandparentTitle"]), name) {
        (Some(show), Some(name)) if show != name => Some(format!("{show} · {name}")),
        (show, name) => name.or(show),
    }
}

fn setting(row: &Value, name: &str) -> Option<String> {
    let value = rows(row, "Setting").iter().find(|v| v["id"] == name)?;
    setting_value(value)
}

fn setting_value(value: &Value) -> Option<String> {
    [&value["value"], &value["default"]]
        .into_iter()
        .find_map(|v| v.as_bool().map(|b| b.to_string()).or_else(|| field(v)))
}

fn padding(row: &Value, side: &str) -> i64 {
    setting(row, &format!("{side}OffsetMinutes"))
        .and_then(|v| v.parse::<i64>().ok())
        .map(|num| num.saturating_mul(60))
        .or_else(|| setting(row, &format!("{side}OffsetSeconds"))?.parse().ok())
        .unwrap_or(0)
        .max(0)
}

fn subscription(row: &Value) -> Option<u64> {
    field(&row["key"])?
        .rsplit('/')
        .next()?
        .parse::<u64>()
        .ok()
        .filter(|n| *n > 0)
}

fn kind(row: &Value) -> Option<RecordingRule> {
    match number(&row["type"])? {
        1 | 4 => Some(RecordingRule::Once),
        2 | 3 => Some(RecordingRule::Series),
        _ => None,
    }
}

fn operation(row: &Value) -> Option<String> {
    field(&row["id"]).filter(|s| {
        s.len() <= 512
            && s.as_bytes()[0].is_ascii_alphanumeric()
            && s.bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b))
    })
}

fn second(v: &Value) -> Option<i64> {
    i64::try_from(number(v)?).ok().filter(|s| *s > 0)
}

impl Server {
    pub(super) fn plex_dvr_allowed(&self, channels: &[Channel]) -> Result<bool> {
        if !channels.iter().any(|c| c.grid.is_some()) {
            return Ok(false);
        }
        let reply = self.get("media/providers")?;
        Ok(rows(&reply["MediaContainer"], "MediaProvider")
            .iter()
            .any(|provider| {
                channels.iter().any(|c| {
                    c.grid
                        .as_ref()
                        .is_some_and(|(epg, _)| provider["identifier"] == *epg)
                }) && rows(provider, "Feature")
                    .iter()
                    .any(|f| f["type"] == "subscribe" && f["flavor"] == "record")
            }))
    }

    pub(super) fn plex_templates(&self, p: &Programme, channel: &Channel) -> Result<Vec<Value>> {
        let current = self.programmes(channel, p.start, p.end)?;
        let fresh = current
            .iter()
            .find(|fresh| fresh.same_airing(p))
            .context("Programme changed. Refresh the guide.")?;
        let Some(guid) = &fresh.plex_guid else {
            return Ok(vec![]);
        };
        let result = json(
            self.request(Method::GET, "media/subscriptions/template")?
                .query(&[("guid", guid)]),
        )?;
        Ok(rows(&result["MediaContainer"], "SubscriptionTemplate")
            .iter()
            .flat_map(|t| rows(t, "MediaSubscription"))
            .cloned()
            .collect())
    }

    pub(super) fn plex_template(templates: &[Value], rule: RecordingRule) -> Option<&Value> {
        templates
            .iter()
            .find(|t| kind(t) == Some(rule) && field(&t["parameters"]).is_some())
    }

    pub(super) fn plex_series_template<'a>(
        &self,
        templates: &'a [Value],
    ) -> Result<Option<&'a Value>> {
        let Some(template) = Self::plex_template(templates, RecordingRule::Series) else {
            return Ok(None);
        };
        let Some(guid) = item(template, &["Directory"]).and_then(|t| field(&t["guid"])) else {
            return Ok(None);
        };
        let result = self.get("media/subscriptions")?;
        let followed = rows(&result["MediaContainer"], "MediaSubscription")
            .iter()
            .any(|r| {
                kind(r) == Some(RecordingRule::Series)
                    && item(r, &["Directory"]).is_some_and(|dir| dir["guid"] == guid)
            });
        Ok((!followed).then_some(template))
    }

    pub(super) fn plex_bookings(&self) -> Result<Vec<Booking>> {
        let scheduled = self.get("media/subscriptions/scheduled")?;
        let result = self.get("media/subscriptions?includeGrabs=1")?;
        let mut bookings = Vec::new();
        for row in rows(&result["MediaContainer"], "MediaSubscription") {
            bookings.extend(self.plex_booked(
                row,
                rows(&scheduled["MediaContainer"], "MediaGrabOperation"),
            )?);
        }
        let now = Utc::now().timestamp();
        bookings.retain(|b| {
            b.rule == RecordingRule::Series || b.interval().is_some_and(|(_, end)| end > now)
        });
        Ok(bookings)
    }

    fn plex_booked(&self, row: &Value, scheduled: &[Value]) -> Result<Vec<Booking>> {
        let Some(subscription) = subscription(row) else {
            return Ok(vec![]);
        };
        let Some(rule) = kind(row) else {
            return Ok(vec![]);
        };
        let Some(name) = item(row, &["Directory", "Video"])
            .and_then(title)
            .or_else(|| title(row))
        else {
            return Ok(vec![]);
        };
        let mut ids = HashSet::new();
        let grabs: Vec<_> = rows(row, "MediaGrabOperation")
            .iter()
            .chain(
                scheduled
                    .iter()
                    .filter(|op| number(&op["mediaSubscriptionID"]) == Some(subscription)),
            )
            .filter(|op| operation(op).is_none_or(|key| ids.insert(key)))
            .collect();
        if setting(row, "remoteMedia").as_deref() == Some("true")
            || grabs.iter().any(|op| {
                op["rolling"] == true
                    || op["rolling"] == "true"
                    || number(&op["rolling"]) == Some(1)
            })
        {
            return Ok(vec![]);
        }
        let scope = self.scope();
        let padding = (padding(row, "start"), padding(row, "end"));
        let mut bookings = Vec::new();
        if rule == RecordingRule::Series {
            bookings.push(Booking {
                title: name.clone(),
                rule,
                refused: false,
                scope: scope.clone(),
                key: Key::Plex {
                    subscription,
                    operation: None,
                },
                start: None,
                end: None,
                airing: None,
                padding,
            });
        }
        bookings.extend(grabs.iter().filter_map(|grab| {
            let status = grab["status"].as_str().unwrap_or_default();
            if matches!(status, "complete" | "cancelled" | "postprocessing") {
                return None;
            }
            let airing = item(grab, &["Metadata", "Video"])?;
            let index = usize::try_from(number(&grab["mediaIndex"]).unwrap_or(0)).ok()?;
            let media = rows(airing, "Media").get(index)?;
            let operation = if rule == RecordingRule::Series {
                Some(operation(grab)?)
            } else {
                None
            };
            let start = second(&media["beginsAt"])?;
            Some(Booking {
                title: title(airing).unwrap_or_else(|| name.clone()),
                scope: scope.clone(),
                rule: RecordingRule::Once,
                refused: status == "error",
                key: Key::Plex {
                    subscription,
                    operation,
                },
                start: Some(start),
                end: second(&media["endsAt"]).filter(|end| *end > start),
                padding,
                airing: Some(Airing {
                    channel: field(&media["channelIdentifier"])?,
                    programme_id: None,
                    dvr: field(&grab["provider"]).and_then(|p| p.rsplit(':').next()?.parse().ok()),
                }),
            })
        }));
        if rule == RecordingRule::Once
            && grabs.is_empty()
            && let Some(channel) = setting(row, "lineupChannel")
            && let Some(start) = setting(row, "startTimeslot")
                .and_then(|v| v.parse::<i64>().ok())
                .filter(|s| *s > 0)
            && let Some(station) = self.channels()?.into_iter().find(|c| c.key == channel)
        {
            // A distant rule has a channel and time, but Plex has not generated its grab yet.
            let end = self
                .programmes(&station, start, start.saturating_add(1))
                .ok()
                .and_then(|p| p.into_iter().find(|p| p.start == start).map(|p| p.end));
            bookings.push(Booking {
                title: name,
                rule,
                refused: false,
                scope,
                key: Key::Plex {
                    subscription,
                    operation: None,
                },
                start: Some(start),
                end,
                padding,
                airing: Some(Airing {
                    channel,
                    dvr: station.dvr,
                    programme_id: None,
                }),
            });
        }
        Ok(bookings)
    }

    fn plex_create(&self, template: &Value, p: &Programme, rule: RecordingRule) -> Result<u64> {
        let mut url = reqwest::Url::parse("https://example.invalid/")?;
        let parameters = field(&template["parameters"]).context("Missing recording parameters")?;
        url.set_query(Some(parameters.trim_start_matches('?')));
        let mut overrides = vec![
            (
                "type".into(),
                field(&template["type"]).context("Missing rule type")?,
            ),
            ("includeGrabs".into(), "1".into()),
        ];
        overrides.extend(
            ["targetLibrarySectionID", "targetSectionLocationID"]
                .into_iter()
                .filter_map(|key| Some((key.into(), field(&template[key])?))),
        );
        let exact = ["oneShot", "lineupChannel", "startTimeslot"];
        overrides.extend(rows(template, "Setting").iter().filter_map(|row| {
            let key = field(&row["id"])?;
            if rule == RecordingRule::Once && exact.contains(&key.as_str()) {
                return None;
            }
            Some((format!("prefs[{key}]"), setting_value(row)?))
        }));
        if rule == RecordingRule::Once {
            overrides.extend(
                exact
                    .into_iter()
                    .zip([
                        "true".to_string(),
                        p.channel.key.clone(),
                        p.start.to_string(),
                    ])
                    .map(|(k, v)| (format!("prefs[{k}]"), v)),
            );
        }
        let mut query: Vec<_> = url
            .query_pairs()
            .into_owned()
            .filter(|(key, _)| !overrides.iter().any(|(name, _)| name == key))
            .collect();
        query.extend(overrides);
        let result = json(
            self.request(Method::POST, "media/subscriptions")?
                .query(&query)
                .body(Vec::new()),
        )?;
        let [row] = rows(&result["MediaContainer"], "MediaSubscription") else {
            anyhow::bail!("Plex did not confirm the recording");
        };
        subscription(row).context("Plex did not confirm the recording")
    }

    fn plex_saved(&self, id: u64) -> Result<Vec<Booking>> {
        let result = self.get(&format!("media/subscriptions/{id}?includeGrabs=1"))?;
        let mut saved = vec![];
        for row in rows(&result["MediaContainer"], "MediaSubscription")
            .iter()
            .filter(|r| subscription(r) == Some(id))
        {
            saved.extend(self.plex_booked(row, &[])?);
        }
        Ok(saved)
    }

    pub(super) fn plex_record(
        &self,
        p: &Programme,
        c: &Channel,
        rule: RecordingRule,
        replace: Option<&Booking>,
    ) -> Result<RecordOutcome> {
        ensure!(
            self.plex_dvr_allowed(std::slice::from_ref(c))?,
            "This viewer cannot record this channel"
        );
        let pending = self.plex_bookings()?;
        ensure!(!pending.iter().any(|b| b.covers(p)), "Already scheduled");
        let templates = self.plex_templates(p, c)?;
        let template = (if rule == RecordingRule::Series {
            self.plex_series_template(&templates)?
        } else {
            Self::plex_template(&templates, rule)
        })
        .context("Plex cannot record this programme with that rule")?;
        let dvr = c.dvr.context("Missing recorder")?;
        let result = self.get("livetv/dvrs")?;
        let mut devices = HashSet::new();
        let tuners = rows(&result["MediaContainer"], "Dvr")
            .iter()
            .filter(|r| number(&r["key"]) == Some(dvr))
            .flat_map(|r| rows(r, "Device"))
            .filter(|r| r["state"] == "enabled" && r["protocol"] == "livetv")
            .filter(|r| field(&r["key"]).is_some_and(|key| devices.insert(key)))
            .fold(0u64, |sum, r| {
                sum.saturating_add(number(&r["tuners"]).filter(|n| *n > 0).unwrap_or(1))
            });
        ensure!(tuners > 0, "No tuner is available for this recorder");
        let from = p.start.saturating_sub(padding(template, "start"));
        let until = p.end.saturating_add(padding(template, "end"));
        let near: Vec<_> = pending
            .into_iter()
            .filter_map(|b| {
                let (start, end) = b.interval()?;
                (!b.refused
                    && b.rule == RecordingRule::Once
                    && b.airing.as_ref()?.dvr.is_none_or(|d| d == dvr)
                    && start < until
                    && end > from)
                    .then_some((b, start, end))
            })
            .collect();
        let full = near.iter().any(|(_, start, _)| {
            let at = from.max(*start);
            near.iter().filter(|(_, s, e)| *s <= at && *e > at).count() as u64 >= tuners
        });
        let conflicts = if full {
            near.into_iter().map(|(b, _, _)| b).collect()
        } else {
            vec![]
        };
        if let Some(outcome) = conflict_outcome(conflicts, replace)? {
            return Ok(outcome);
        }
        let id = self.plex_create(template, p, rule)?;
        let path = format!("media/subscriptions/{id}");
        let saved = self.plex_saved(id)?;
        if rule == RecordingRule::Series {
            ensure!(
                saved.iter().any(|b| b.rule == rule),
                "Plex did not keep the series"
            );
        } else {
            let showing = saved.iter().find(|b| b.covers(p));
            if showing.is_none() || (showing.is_some_and(|b| b.refused) && replace.is_none()) {
                if !saved.is_empty() {
                    send(self.request(Method::DELETE, &path)?)?;
                }
                anyhow::bail!(if showing.is_some() {
                    "No tuner is free for this recording"
                } else {
                    "Plex did not keep the selected showing"
                });
            }
        }
        if let Some(replace) = replace {
            let replaced = self.plex_cancel_path(replace)?;
            if let Err(error) = send(self.request(Method::DELETE, &replaced)?) {
                // Only roll back on a definite refusal of DELETE. A failed read-back
                // or dropped reply does not tell us whether the old booking is gone.
                if matches!(
                    error.downcast_ref::<RequestError>(),
                    Some(RequestError::Http(401 | 403 | 498))
                ) {
                    send(self.request(Method::DELETE, &path)?)?;
                }
                return Err(error);
            }
            self.plex_confirm_cancel(replace)?;
            ensure!(
                !self
                    .plex_saved(id)?
                    .iter()
                    .any(|b| b.covers(p) && b.refused),
                "Plex still has no tuner"
            );
        }
        Ok(RecordOutcome::Scheduled)
    }

    pub(super) fn plex_cancel(&self, booking: &Booking) -> Result<()> {
        let path = self.plex_cancel_path(booking)?;
        send(self.request(Method::DELETE, &path)?)?;
        self.plex_confirm_cancel(booking)
    }

    fn plex_cancel_path(&self, booking: &Booking) -> Result<String> {
        ensure!(
            self.plex_dvr_allowed(&self.channels()?)?,
            "Recording is disabled for this viewer"
        );
        let Key::Plex {
            subscription,
            operation,
        } = &booking.key
        else {
            anyhow::bail!("Invalid Plex booking");
        };
        ensure!(
            self.plex_bookings()?.iter().any(|b| b.same(booking)),
            "Booking changed. Refresh the schedule."
        );
        Ok(match operation {
            Some(id) => format!("media/grabbers/operations/{id}"),
            None => format!("media/subscriptions/{subscription}"),
        })
    }

    fn plex_confirm_cancel(&self, booking: &Booking) -> Result<()> {
        ensure!(
            !self
                .plex_bookings()?
                .iter()
                .any(|b| b.key == booking.key && b.rule == booking.rule),
            "Cancellation not confirmed"
        );
        Ok(())
    }
}
