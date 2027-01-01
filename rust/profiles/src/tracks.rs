use super::{Profile, Subtitles};
use isolang::Language;

pub fn subtitle_language(tag: &str) -> Option<(&'static str, &'static str)> {
    let (lang, _) = language(tag)?;
    Some((lang.to_639_1()?, lang.to_639_3()))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    Audio,
    Subtitle,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Track {
    pub kind: Kind,
    pub id: i64,
    pub language: Option<String>,
    pub default: bool,
}

impl Track {
    pub fn language_name(&self) -> Option<&str> {
        let code = self.language.as_deref()?;
        Some(language(code).map_or(code, |(lang, _)| lang.to_name()))
    }
}

/// `None` leaves the player's initial choice intact. `Some(0)` disables subtitles.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct Selection {
    pub aid: Option<i64>,
    pub sid: Option<i64>,
}

impl Profile {
    /// Apply once after loading this item's tracks, never on track-change notifications.
    pub fn select(&self, tracks: &[Track]) -> Selection {
        let best = |kind, wanted: &str| {
            let (base, suffix) = language(wanted)?;
            tracks
                .iter()
                .filter(|t| t.kind == kind && t.id > 0)
                .filter_map(|t| {
                    let (lang, tag) = language(t.language.as_deref()?)?;
                    (lang == base).then_some(((tag == suffix, tag.is_empty(), t.default), t.id))
                })
                .max_by_key(|&(rank, id)| (rank, std::cmp::Reverse(id)))
                .map(|(_, id)| id)
        };
        Selection {
            aid: self.audio.as_ref().and_then(|s| best(Kind::Audio, s)),
            sid: match &self.subtitles {
                Subtitles::Auto => None,
                Subtitles::Off => Some(0),
                Subtitles::Language(s) => Some(best(Kind::Subtitle, s).unwrap_or(0)),
            },
        }
    }
}

pub(super) fn language(input: &str) -> Option<(Language, String)> {
    let normalized = input.to_ascii_lowercase().replace('_', "-");
    let mut parts = normalized.split('-');
    // ISO 639-2 bibliographic aliases still found in Matroska metadata.
    let code = match parts.next()? {
        "tib" => "bod",
        "cze" => "ces",
        "wel" => "cym",
        "ger" => "deu",
        "gre" => "ell",
        "baq" => "eus",
        "per" => "fas",
        "fre" => "fra",
        "arm" => "hye",
        "ice" => "isl",
        "geo" => "kat",
        "mac" => "mkd",
        "mao" => "mri",
        "may" => "msa",
        "bur" => "mya",
        "dut" => "nld",
        "rum" => "ron",
        "slo" => "slk",
        "alb" => "sqi",
        "chi" => "zho",
        "und" | "mul" | "zxx" | "mis" => return None,
        code => code,
    };
    let lang = Language::from_639_1(code).or_else(|| Language::from_639_3(code))?;
    if parts.any(|p| !(1..=8).contains(&p.len()) || !p.bytes().all(|b| b.is_ascii_alphanumeric())) {
        return None;
    }
    Some((
        lang,
        normalized.split_once('-').map_or("", |(_, s)| s).to_owned(),
    ))
}
