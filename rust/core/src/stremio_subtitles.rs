//! Standalone transport for the official Stremio OpenSubtitles add-on.
//!
//! `Subtitle` contains the fields needed to construct an `OnlineSubtitle` when
//! its locator supports this provider. No server credentials are used here.

use anyhow::{Context, Result, ensure};
use reqwest::blocking::Client;
use serde_json::Value;
use std::{collections::HashSet, io::Read, time::Duration};

const MAX_BYTES: u64 = 4 * 1024 * 1024;

#[derive(Clone, Debug)]
pub struct Subtitle {
    pub label: String,
    pub language: String,
    pub format: &'static str,
    url: String,
}

impl Subtitle {
    /// Download only the URL validated during search, without redirects or proxies.
    pub fn download(&self) -> Result<Vec<u8>> {
        ensure!(allowed_file(&self.url), "Invalid subtitle URL");
        read(&client()?, &self.url)
    }
}

fn client() -> Result<Client> {
    Ok(Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_secs(15))
        .build()?)
}

fn read(client: &Client, url: &str) -> Result<Vec<u8>> {
    let response = client.get(url).send()?;
    ensure!(
        response.status() == reqwest::StatusCode::OK,
        "Subtitle service unavailable"
    );
    let mut bytes = Vec::new();
    response.take(MAX_BYTES + 1).read_to_end(&mut bytes)?;
    ensure!(
        bytes.len() as u64 <= MAX_BYTES,
        "Subtitle response too large"
    );
    Ok(bytes)
}

// Check the original string, not a normalized URL: credentials, ports, query
// strings, fragments, escapes and alternate host spellings are all rejected.
fn allowed_file(url: &str) -> bool {
    let Some(rest) = url.strip_prefix("https://subs") else {
        return false;
    };
    let Some((digits, path)) =
        rest.split_once(".strem.io/en/download/subencoding-stremio-utf8/src-api/file/")
    else {
        return false;
    };
    digits.bytes().all(|b| b.is_ascii_digit())
        && !path.is_empty()
        && path.bytes().all(|b| b.is_ascii_digit())
}

fn text(value: &Value) -> Option<String> {
    match value {
        Value::String(s) => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

pub fn valid_imdb(imdb: &str) -> bool {
    let digits = imdb.strip_prefix("tt").unwrap_or("");
    (7..=10).contains(&digits.len()) && digits.bytes().all(|b| b.is_ascii_digit())
}

/// Search a movie (`None`) or an episode (`Some((season, episode))`).
pub fn search(imdb: &str, episode: Option<(i32, i32)>, language: &str) -> Result<Vec<Subtitle>> {
    ensure!(valid_imdb(imdb), "Invalid IMDb ID");
    let (language, code) =
        crate::profiles::subtitle_language(language).context("Invalid subtitle language")?;
    let path = match episode {
        None => format!("movie/{imdb}"),
        Some((season, number)) => format!("series/{imdb}:{season}:{number}"),
    };
    let bytes = read(
        &client()?,
        &format!("https://opensubtitles-v3.strem.io/subtitles/{path}.json"),
    )?;
    parse_results(&bytes, episode, language, code)
}

fn parse_results(
    bytes: &[u8],
    episode: Option<(i32, i32)>,
    language: &str,
    code: &str,
) -> Result<Vec<Subtitle>> {
    let root: Value = serde_json::from_slice(bytes)?;
    let rows = root
        .get("subtitles")
        .and_then(Value::as_array)
        .context("Invalid subtitle results")?;
    let mut ids = HashSet::new();
    Ok(rows
        .iter()
        .filter_map(|row| {
            let lang = text(&row["lang"])?;
            if lang != language && lang != code {
                return None;
            }
            if let Some((season, number)) = episode {
                if text(&row["season"])?.parse::<i32>().ok()? != season
                    || text(&row["episode"])?.parse::<i32>().ok()? != number
                {
                    return None;
                }
            }
            let url = text(&row["url"])?;
            if !allowed_file(&url) {
                return None;
            }
            let id = text(&row["id"])?.parse::<i64>().ok()?;
            let label = text(&row["subtitleFileName"])?;
            let format = match label.rsplit('.').next()?.to_ascii_lowercase().as_str() {
                "srt" => "srt",
                "vtt" => "vtt",
                _ => return None,
            };
            if !ids.insert(id) {
                return None;
            }
            Some(Subtitle {
                label,
                language: language.into(),
                format,
                url,
            })
        })
        .collect())
}
