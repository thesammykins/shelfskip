use super::*;
use shelfskip_core::DescribeMatch;
use std::sync::{
    Arc,
    atomic::{AtomicBool, AtomicU64, Ordering},
};

static NEXT_RESULT_SET: AtomicU64 = AtomicU64::new(1);

struct Lookup {
    reply: mpsc::Receiver<Result<Vec<DescribeMatch>>>,
    cancelled: Arc<AtomicBool>,
}

impl Drop for Lookup {
    fn drop(&mut self) {
        self.cancelled.store(true, Ordering::Release);
    }
}

#[derive(Default)]
pub(super) struct Describe {
    marker: Option<PathBuf>,
    eligible: Option<mpsc::Receiver<bool>>,
    allowed: bool,
    open: bool,
    consent: bool,
    result_set: u64,
    matches: Vec<DescribeMatch>,
    lookup: Option<Lookup>,
    save: Option<(Option<usize>, mpsc::Receiver<Result<()>>)>,
}

impl Describe {
    pub(super) fn check(&mut self, source: Option<(&Viewer, &str)>) {
        *self = Self::default();
        if let Some((viewer, _)) = source {
            self.marker = Some(viewer.denial_marker.clone());
            let server = viewer.server.clone();
            let (tx, rx) = mpsc::channel();
            self.eligible = Some(rx);
            thread::spawn(move || {
                let _ = tx.send(server.may_describe());
            });
        }
    }

    pub(super) fn send(
        &mut self,
        source: Option<(&Viewer, &str)>,
        m: &Value,
        data: &std::path::Path,
    ) -> Option<Value> {
        let op = m["op"].as_str()?;
        if op == "close" {
            self.open = false;
            self.lookup = None;
            self.matches.clear();
            // An Add already sent to Plex can still finish, but its UI is gone.
            if let Some((index, _)) = &mut self.save {
                *index = None;
            }
            return Some(json!({"event":"describe","state":"closed"}));
        }
        let (viewer, secondary) = source.filter(|(viewer, _)| {
            self.allowed && self.marker.as_ref() == Some(&viewer.denial_marker)
        })?;
        let server = &viewer.server;
        match op {
            "open" => {
                self.open = true;
                self.matches.clear();
                self.lookup = None;
                if let Some((index, _)) = &mut self.save {
                    *index = None;
                }
                self.consent = std::fs::read(data.join(server.scope()).join("describe-consent-v1"))
                    .as_deref()
                    .ok()
                    == Some(b"yes");
                Some(json!({"event":"describe","state":if self.consent {"ready"}else{"consent"}}))
            }
            "consent" if self.open && !self.consent => {
                self.consent = true;
                let _ = shelfskip_core::atomic_write(
                    &data.join(server.scope()).join("describe-consent-v1"),
                    b"yes",
                );
                Some(json!({"event":"describe","state":"ready"}))
            }
            "find" if self.open && self.consent && self.lookup.is_none() => {
                let clue: String = m["text"].as_str()?.trim().chars().take(200).collect();
                if clue.is_empty() {
                    return None;
                }
                let (tx, rx) = mpsc::channel();
                self.matches.clear();
                if let Some((index, _)) = &mut self.save {
                    *index = None;
                }
                let cancelled = Arc::new(AtomicBool::new(false));
                self.lookup = Some(Lookup {
                    reply: rx,
                    cancelled: cancelled.clone(),
                });
                let marker = viewer.denial_marker.clone();
                let server = server.clone();
                thread::spawn(move || {
                    let _ = tx.send(server.describe(&clue, || {
                        anyhow::ensure!(
                            !cancelled.load(Ordering::Acquire) && !marker.try_exists()?,
                            "Describe was interrupted"
                        );
                        Ok(())
                    }));
                });
                Some(json!({"event":"describe","state":"looking"}))
            }
            "edit" if self.open && self.consent => {
                self.lookup = None;
                self.matches.clear();
                if let Some((index, _)) = &mut self.save {
                    *index = None;
                }
                None
            }
            "add"
                if self.open
                    && self.consent
                    && self.save.is_none()
                    && m["result_set"].as_u64() == Some(self.result_set) =>
            {
                let index = index(m).ok()?;
                let title = self
                    .matches
                    .get(index)
                    .filter(|title| title.local.is_none())?
                    .clone();
                let (tx, rx) = mpsc::channel();
                self.save = Some((Some(index), rx));
                let server = server.clone();
                thread::spawn(move || {
                    let _ = tx.send(server.save_described(&title));
                });
                Some(json!({"event":"describe_saved","index":index,"state":"saving"}))
            }
            "results" if self.open && self.consent => Some(self.results(secondary)),
            _ => None,
        }
    }

    fn results(&self, secondary: &str) -> Value {
        let items: Vec<_> = self
            .matches
            .iter()
            .map(|result| {
                let mut local = json!(result.local);
                if !secondary.is_empty() {
                    super::libraries::qualify_item(&mut local, secondary);
                }
                json!({"title":result.title,"local":local})
            })
            .collect();
        json!({"event":"describe","state":"results","items":items,"result_set":self.result_set})
    }

    pub(super) fn poll<'a>(
        &mut self,
        source: impl FnOnce() -> Option<(&'a Viewer, &'a str)>,
    ) -> Option<Value> {
        let marker = self.marker.as_ref()?;
        let Some((_, secondary)) = source().filter(|(viewer, _)| &viewer.denial_marker == marker)
        else {
            *self = Self::default();
            return Some(json!({"event":"describe_allowed","allowed":false}));
        };
        if let Some(eligible) = &self.eligible
            && let Ok(allowed) = eligible.try_recv()
        {
            self.eligible = None;
            self.allowed = allowed;
            return Some(json!({"event":"describe_allowed","allowed":allowed}));
        }
        if let Some(lookup) = &self.lookup
            && let Ok(done) = lookup.reply.try_recv()
        {
            self.lookup = None;
            return Some(match done {
                Ok(matches) => {
                    self.result_set = NEXT_RESULT_SET.fetch_add(1, Ordering::Relaxed);
                    self.matches = matches;
                    self.results(secondary)
                }
                Err(_) => json!({"event":"describe","state":"failed"}),
            });
        }
        if let Some((index, save)) = &self.save
            && let Ok(done) = save.try_recv()
        {
            let index = *index;
            self.save = None;
            return index.map(|index| json!({"event":"describe_saved","index":index,"state":if done.is_ok(){"saved"}else{"failed"}}));
        }
        None
    }
}

pub(super) fn source<'a>(
    primary: Option<&'a Viewer>,
    sources: &'a super::libraries::Sources,
) -> Option<(&'a Viewer, &'a str)> {
    primary
        .into_iter()
        .map(|viewer| (viewer, ""))
        .chain(sources.other.iter().map(|viewer| (viewer, "b:")))
        .chain(sources.describe_extras())
        .find(|(viewer, _)| {
            viewer.server.provider() == Provider::Plex
                && !viewer.denied
                && !viewer.denial_marker.try_exists().unwrap_or(true)
        })
}
