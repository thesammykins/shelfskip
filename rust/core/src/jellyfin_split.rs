//! Jellyfin exposes split films as separate items, not a concatenated stream.
use crate::{
    Details, Kind, Playback, RequestError, Server,
    identity::{id, rows, text},
    profiles::Provider,
};
use anyhow::{Context, Result, ensure};
use serde::{Deserialize, Serialize};
use std::{collections::HashSet, sync::Arc};

pub(crate) const MAX_PARTS: usize = 64;

pub(crate) fn part_error(number: usize, error: anyhow::Error) -> anyhow::Error {
    let problem = match error.downcast_ref::<RequestError>() {
        Some(RequestError::Http(401 | 403)) => "was refused by the server",
        Some(RequestError::Http(404 | 410)) => "is missing on the server",
        Some(error) if error.transient() => "is unreachable",
        _ => {
            let message = format!("Jellyfin part {number}: {error}");
            return error.context(message);
        }
    };
    error.context(format!("Jellyfin part {number} {problem}"))
}

#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
pub(crate) struct File {
    pub(crate) item: String,
    pub(crate) guid: String,
    pub(crate) source: String,
    pub(crate) duration: u64,
    pub(crate) revision: Option<String>,
    pub(crate) size: Option<u64>,
}

impl File {
    fn from_details(details: &Details) -> Result<Self> {
        ensure!(details.item.kind == Kind::Movie, "Not a film file");
        let [source] = details.versions.as_slice() else {
            anyhow::bail!("Expected exactly one original");
        };
        ensure!(
            (1..=i64::MAX as u64 / 10000).contains(&source.duration),
            "Invalid file duration"
        );
        Ok(Self {
            item: details.item.id.clone(),
            guid: details.guid.clone(),
            source: source.id.clone(),
            duration: source.duration,
            revision: source.jellyfin_revision.clone(),
            size: source.size_bytes,
        })
    }
}

#[derive(Clone)]
pub(crate) struct Playing {
    pub(crate) files: Arc<[File]>,
    pub(crate) index: usize,
    pub(crate) reset: bool,
    pub(crate) main_plays: u64,
}

pub(crate) struct Film {
    pub(crate) files: Arc<[File]>,
    pub(crate) details: Vec<Details>,
}

impl Film {
    pub(crate) fn check(&self, expected: &[File]) -> Result<()> {
        if let Some(index) = self.files.iter().zip(expected).position(|(a, b)| a != b) {
            anyhow::bail!("Jellyfin part {} changed", index + 1);
        }
        ensure!(
            self.files.len() == expected.len(),
            "Jellyfin part {} is missing or changed",
            self.files.len().min(expected.len()) + 1
        );
        Ok(())
    }

    pub(crate) fn open(
        &self,
        server: &Server,
        index: usize,
        position: u64,
        reset: bool,
    ) -> Result<Playback> {
        let file = self
            .files
            .get(index)
            .context("Jellyfin film part is missing")?;
        server
            .prepare_jellyfin_part(
                &self.details[index],
                &file.source,
                position,
                Playing {
                    files: self.files.clone(),
                    index,
                    reset,
                    main_plays: self.details[0].play_count,
                },
            )
            .map_err(|error| part_error(index + 1, error))
    }
}

impl Server {
    pub(crate) fn jellyfin_film(&self, main: Details) -> Result<Film> {
        ensure!(
            self.provider() == Provider::Jellyfin && main.belongs_to(self),
            "Invalid Jellyfin film"
        );
        let count = main
            .jellyfin_part_count
            .context("Jellyfin part 1 is no longer split")?;
        ensure!(
            (2..=MAX_PARTS as u64).contains(&count),
            "Jellyfin part list has an invalid count"
        );
        let key = id(&main.item.id)?;
        let first =
            File::from_details(&main).context("Jellyfin part 1 has no unambiguous original")?;
        let listing = self
            .get(&format!(
                "Videos/{key}/AdditionalParts?userId={}",
                self.auth.viewer
            ))
            .context("Cannot read Jellyfin parts after part 1")?;
        let others = rows(&listing, "Items");
        ensure!(
            others.len() + 1 == count as usize,
            "Jellyfin part {} is missing or the part count changed",
            (others.len() + 2).min(count as usize + 1)
        );
        ensure!(
            listing["TotalRecordCount"]
                .as_u64()
                .is_none_or(|n| n == others.len() as u64),
            "Jellyfin returned an incomplete part list"
        );
        let mut ids = HashSet::from([key]);
        let library = main.item.library.clone();
        let mut files = vec![first];
        let mut details = Vec::with_capacity(count as usize);
        for (index, row) in others.iter().enumerate() {
            let number = index + 2;
            let item = text(row, "Id")
                .and_then(id)
                .with_context(|| format!("Jellyfin part {number} is missing its item ID"))?;
            ensure!(
                ids.insert(item),
                "Jellyfin part {number} repeats an item ID"
            );
            let part = self
                .details(item, library.as_deref())
                .map_err(|error| part_error(number, error))?;
            ensure!(
                !part.jellyfin_split(),
                "Jellyfin part {number} is itself split"
            );
            files.push(
                File::from_details(&part).with_context(|| {
                    format!("Jellyfin part {number} has no unambiguous original")
                })?,
            );
            details.push(part);
        }
        details.insert(0, main);
        Ok(Film {
            files: files.into(),
            details,
        })
    }
}

impl Playback {
    /// Number on the film's ordered list, independent of the current file clock.
    pub fn jellyfin_part(&self) -> Option<usize> {
        self.jellyfin_split.as_ref().map(|part| part.index + 1)
    }

    pub fn jellyfin_main(&self) -> Option<&str> {
        self.jellyfin_split
            .as_ref()
            .map(|part| part.files[0].item.as_str())
    }

    pub fn jellyfin_part_size(&self) -> Option<u64> {
        let part = self.jellyfin_split.as_ref()?;
        part.files[part.index].size
    }

    pub fn split_film(&self) -> bool {
        self.media.split() || self.jellyfin_split.is_some()
    }

    pub fn has_jellyfin_next(&self) -> bool {
        self.jellyfin_split
            .as_ref()
            .is_some_and(|part| part.index + 1 < part.files.len())
    }

    /// Call only after a genuine EOF; the journal has already stored the next index.
    pub fn open_jellyfin_next(&self) -> Result<Self> {
        let part = self
            .jellyfin_split
            .as_ref()
            .filter(|_| self.has_jellyfin_next())
            .context("No next Jellyfin part")?;
        let server = self.server();
        let main = server
            .details(&part.files[0].item, self.item.library.as_deref())
            .map_err(|error| part_error(1, error))?;
        let film = server.jellyfin_film(main)?;
        film.check(&part.files)?;
        film.open(server, part.index + 1, 0, false)
    }
}
