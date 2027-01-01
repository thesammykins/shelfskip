//! Convert a SAMI language channel to a bounded WebVTT sidecar.
use anyhow::{Context, Result, ensure};
use regex::Regex;
use std::{
    collections::{HashMap, HashSet},
    fmt::Write,
    sync::LazyLock,
};

static HEADER: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^\s*<sami\b[^<>]*>").unwrap());
static SYNC: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)<sync\b[^<>]*>").unwrap());
static START: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r#"(?i)\bstart\s*=\s*["']?([0-9]{1,10})["']?(?:\s|/?>)"#).unwrap());
static PARAGRAPH: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)<p\b[^<>]*>").unwrap());
static CLASS: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r#"(?i)\bclass\s*=\s*["']?([\w-]+)"#).unwrap());
static STYLE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\.([\w-]+)\s*\{([^{}]*)\}").unwrap());
static LANG: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r#"(?i)\blang\s*:\s*["']?([\w-]+)"#).unwrap());
static SPACE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)\s+|&(?:nbsp|#160|#xA0);?").unwrap());
static TAG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"<([^<>]*)>").unwrap());
const LIMIT: usize = 4 * 1024 * 1024;

fn document(bytes: &[u8]) -> Result<String> {
    ensure!(
        !bytes.is_empty() && bytes.len() <= LIMIT,
        "Invalid SAMI subtitle size"
    );
    if bytes.starts_with(&[0xff, 0xfe]) || bytes.starts_with(&[0xfe, 0xff]) {
        ensure!(bytes.len() % 2 == 0, "Invalid UTF-16 subtitle");
        let little = bytes[0] == 0xff;
        let words: Vec<_> = bytes[2..]
            .chunks_exact(2)
            .map(|b| {
                if little {
                    u16::from_le_bytes([b[0], b[1]])
                } else {
                    u16::from_be_bytes([b[0], b[1]])
                }
            })
            .collect();
        Ok(String::from_utf16(&words)?)
    } else {
        Ok(std::str::from_utf8(bytes)?
            .trim_start_matches('\u{feff}')
            .to_owned())
    }
}

fn class(tag: &str) -> Option<String> {
    CLASS.captures(tag).map(|c| c[1].to_ascii_lowercase())
}

fn caption(block: &str, selected: Option<&str>) -> Option<String> {
    let paragraphs: Vec<_> = PARAGRAPH.find_iter(block).collect();
    let body = if paragraphs.is_empty() {
        block
    } else {
        let index = paragraphs.iter().position(|p| {
            class(p.as_str())
                .as_deref()
                .is_none_or(|c| Some(c) == selected)
        })?;
        &block
            [paragraphs[index].end()..paragraphs.get(index + 1).map_or(block.len(), |p| p.start())]
    };
    let spaced = SPACE.replace_all(body, " ");
    let stripped = TAG.replace_all(&spaced, |caps: &regex::Captures<'_>| {
        if caps[1]
            .trim_end_matches(['/', ' '])
            .eq_ignore_ascii_case("br")
        {
            "\n"
        } else {
            ""
        }
    });
    Some(
        stripped
            .lines()
            .map(str::trim)
            .filter(|line| !line.is_empty())
            .collect::<Vec<_>>()
            .join("\n")
            .replace("-->", "--&gt;"),
    )
}

fn timestamp(ms: u64) -> String {
    format!(
        "{:02}:{:02}:{:02}.{:03}",
        ms / 3_600_000,
        ms / 60_000 % 60,
        ms / 1000 % 60,
        ms % 1000
    )
}

pub(crate) fn convert(bytes: &[u8], language: &str) -> Result<Vec<u8>> {
    let text = document(bytes)?;
    ensure!(HEADER.is_match(&text), "Invalid SAMI subtitle");
    let points: Vec<_> = SYNC.find_iter(&text).collect();
    let first = points.first().context("SAMI has no timing")?;
    let mut classes = Vec::new();
    let mut seen = HashSet::new();
    for p in PARAGRAPH.find_iter(&text[first.start()..]) {
        if let Some(name) = class(p.as_str())
            && seen.insert(name.clone())
        {
            classes.push(name);
        }
    }
    let styles: HashMap<_, _> = STYLE
        .captures_iter(&text[..first.start()])
        .filter_map(|c| {
            Some((
                c[1].to_ascii_lowercase(),
                LANG.captures(&c[2])?[1].to_owned(),
            ))
        })
        .collect();
    let wanted = crate::profiles::subtitle_language(language).map(|v| v.0);
    let selected = classes
        .iter()
        .find(|name| {
            styles
                .get(*name)
                .is_some_and(|lang| lang.eq_ignore_ascii_case(language))
        })
        .or_else(|| {
            wanted.and_then(|wanted| {
                classes.iter().find(|name| {
                    let lang = styles
                        .get(*name)
                        .map(String::as_str)
                        .unwrap_or_else(|| name.strip_suffix("cc").unwrap_or(name));
                    crate::profiles::subtitle_language(lang).is_some_and(|v| v.0 == wanted)
                })
            })
        })
        .or_else(|| classes.first())
        .map(String::as_str);
    let mut output = String::from("WEBVTT\n\n");
    let mut previous = None;
    let mut since = 0;
    let mut current = String::new();
    for (index, point) in points.iter().enumerate() {
        let time: u64 = START
            .captures(point.as_str())
            .context("Invalid SAMI timestamp")?[1]
            .parse()?;
        ensure!(
            previous.is_none_or(|last| time >= last),
            "SAMI timestamps are out of order"
        );
        previous = Some(time);
        let end = points.get(index + 1).map_or(text.len(), |p| p.start());
        if let Some(next) = caption(&text[point.end()..end], selected) {
            if !current.is_empty() && time > since {
                writeln!(
                    output,
                    "{} --> {}\n{}\n",
                    timestamp(since),
                    timestamp(time),
                    current
                )?;
            }
            ensure!(output.len() <= LIMIT, "SAMI subtitle is too large");
            since = time;
            current = next;
        }
    }
    if !current.is_empty() {
        writeln!(
            output,
            "{} --> {}\n{}\n",
            timestamp(since),
            timestamp(since + 5000),
            current
        )?;
    }
    ensure!(
        output.len() > 8 && output.len() <= LIMIT,
        "SAMI has no captions"
    );
    Ok(output.into_bytes())
}
