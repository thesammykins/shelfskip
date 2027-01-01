//! Every keyboard action in the desktop apps, its default keys, and the keys
//! someone changed on this computer. No app keeps a second list.
//!
//! A key is written `Ctrl+Alt+Shift+Cmd+Super+` then its name, such as
//! `Shift+PageUp`, `Ctrl+?` or `J`. A symbol already says whether Shift was
//! down, so `Shift+?` and `?` are the same key.
use crate::hold;
use anyhow::{Context, Result};
use serde_json::{Value, json};
use std::{
    collections::BTreeMap,
    path::{Path, PathBuf},
};

const FILE: &str = "shortcuts.json";

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Place {
    Everywhere,
    Browsing,
    Player,
}
use Place::{Browsing, Everywhere, Player};

impl Place {
    fn overlaps(self, other: Self) -> bool {
        self == other || self == Everywhere || other == Everywhere
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    Press,
    Repeat,
    Hold,
}
use Kind::{Hold, Press, Repeat};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum System {
    Linux,
    Windows,
    Mac,
}

impl System {
    pub const HERE: Self = if cfg!(target_os = "macos") {
        Self::Mac
    } else if cfg!(windows) {
        Self::Windows
    } else {
        Self::Linux
    };
}

/// Default keys on Linux, Windows and Mac. `None` leaves the action out there.
type Keys = [Option<&'static [&'static str]>; 3];

#[derive(Debug, serde::Serialize)]
pub struct Action {
    pub id: &'static str,
    pub name: &'static str,
    /// More words that find this action in the palette.
    pub words: &'static str,
    pub place: Place,
    pub kind: Kind,
    /// Where it can't work: `party`, `sync`, `casting` or `live`.
    pub unavailable_in: &'static [&'static str],
    #[serde(skip)]
    keys: Keys,
}

const fn all(keys: &'static [&'static str]) -> Keys {
    [Some(keys), Some(keys), Some(keys)]
}

const fn mac(pc: &'static [&'static str], mac: &'static [&'static str]) -> Keys {
    [Some(pc), Some(pc), Some(mac)]
}

const fn action(
    id: &'static str,
    name: &'static str,
    words: &'static str,
    place: Place,
    kind: Kind,
    unavailable_in: &'static [&'static str],
    keys: Keys,
) -> Action {
    Action {
        id,
        name,
        words,
        place,
        kind,
        unavailable_in,
        keys,
    }
}

const ANY: &[&str] = &[];
const LIVE: &[&str] = &["live"];
/// The receiver draws the picture and plays the sound.
const LOCAL: &[&str] = &["casting"];
const TIMED: &[&str] = &["casting", "live"];
/// Everyone in a group shares one clock.
const SOLO: &[&str] = &["party", "sync", "casting", "live"];
/// The Cast button isn't a keyboard action, but it follows the same rule.
const CAST: &[&str] = &["party", "sync"];

#[rustfmt::skip]
pub static ACTIONS: &[Action] = &[
    action("shortcuts", "Keyboard shortcuts", "help hotkeys keys", Everywhere, Press, ANY, mac(&["F1", "Ctrl+?"], &["Cmd+?"])),
    action("commands", "Commands", "palette actions", Everywhere, Press, ANY, mac(&["Ctrl+K"], &["Cmd+K"])),
    action("settings", "Settings", "preferences options", Everywhere, Press, ANY, mac(&["Ctrl+,"], &["Cmd+,"])),
    action("search", "Search", "find titles", Browsing, Press, ANY, mac(&["Ctrl+F"], &["Cmd+F"])),
    action("refresh", "Refresh", "reload update", Browsing, Press, ANY, mac(&["F5", "Ctrl+R"], &["Cmd+R", "F5"])),
    action("back", "Back", "previous page", Browsing, Press, ANY, mac(&["Alt+Left"], &["Cmd+["])),
    action("forward", "Forward", "next page", Browsing, Press, ANY, mac(&["Alt+Right"], &["Cmd+]"])),
    action("menu", "Menu", "", Browsing, Press, ANY, [Some(&["F10"]), None, None]),
    action("sidebar_up", "Move sidebar item up", "reorder library", Browsing, Press, ANY, [None, Some(&["Alt+Up"]), Some(&["Alt+Up"])]),
    action("sidebar_down", "Move sidebar item down", "reorder library", Browsing, Press, ANY, [None, Some(&["Alt+Down"]), Some(&["Alt+Down"])]),
    action("pause", "Play or pause", "resume", Player, Press, ANY, all(&["Space", "P"])),
    action("back_5", "Back 5 seconds", "rewind seek skip", Player, Repeat, LIVE, all(&["Left"])),
    action("forward_5", "Forward 5 seconds", "seek skip", Player, Repeat, LIVE, all(&["Right"])),
    action("back_60", "Back 1 minute", "rewind seek skip", Player, Repeat, LIVE, all(&["Down"])),
    action("forward_60", "Forward 1 minute", "seek skip", Player, Repeat, LIVE, all(&["Up"])),
    action("back_1", "Back 1 second", "rewind seek skip", Player, Repeat, LIVE, all(&["Shift+Left"])),
    action("forward_1", "Forward 1 second", "seek skip", Player, Repeat, LIVE, all(&["Shift+Right"])),
    action("back_600", "Back 10 minutes", "rewind seek skip", Player, Repeat, LIVE, all(&["Shift+PageDown"])),
    action("forward_600", "Forward 10 minutes", "seek skip", Player, Repeat, LIVE, all(&["Shift+PageUp"])),
    action("start", "Go to the start", "beginning restart start over", Player, Press, LIVE, all(&["Home"])),
    action("chapter_next", "Next chapter", "", Player, Press, SOLO, all(&["PageUp"])),
    action("chapter_previous", "Previous chapter", "", Player, Press, SOLO, all(&["PageDown"])),
    action("next", "Next episode", "skip", Player, Press, LIVE, all(&["N"])),
    action("volume_down", "Volume down", "quieter sound", Player, Repeat, ANY, all(&["9", "/"])),
    action("volume_up", "Volume up", "louder sound", Player, Repeat, ANY, all(&["0", "*"])),
    action("mute", "Mute", "sound silence", Player, Press, ANY, all(&["M"])),
    action("fullscreen", "Full screen", "window", Player, Press, ANY, mac(&["F", "F11"], &["F", "Ctrl+Cmd+F"])),
    action("stats", "Playback stats", "information codec bitrate dropped frames", Player, Press, ANY, all(&["I"])),
    action("controls", "Show or hide window controls", "hide bar", Player, Press, ANY, all(&["H"])),
    action("audio_next", "Next audio track", "language sound", Player, Press, LOCAL, all(&["`", "#"])),
    action("subtitles_next", "Next subtitle track", "captions language", Player, Press, LOCAL, all(&["J"])),
    action("subtitles_previous", "Previous subtitle track", "captions language", Player, Press, LOCAL, all(&["Shift+J"])),
    action("subtitles_toggle", "Show or hide subtitles", "captions", Player, Press, LOCAL, all(&["V"])),
    action("subtitle_delay_down", "Subtitles earlier", "subtitle delay down sync captions", Player, Press, LOCAL, all(&["Z"])),
    action("subtitle_delay_up", "Subtitles later", "subtitle delay up sync captions", Player, Press, LOCAL, all(&["X"])),
    action("subtitle_up", "Move subtitles up", "subtitle position captions", Player, Press, LOCAL, all(&["R"])),
    action("subtitle_down", "Move subtitles down", "subtitle position captions", Player, Press, LOCAL, all(&["T"])),
    action("subtitle_smaller", "Smaller subtitles", "subtitle size down captions", Player, Press, LOCAL, all(&["Shift+F"])),
    action("subtitle_larger", "Larger subtitles", "subtitle size up captions", Player, Press, LOCAL, all(&["Shift+G"])),
    action("audio_delay_down", "Audio earlier", "audio delay down sync sound", Player, Press, LOCAL, mac(&["Ctrl+-"], &["-"])),
    action("audio_delay_up", "Audio later", "audio delay up sync sound", Player, Press, LOCAL, mac(&["Ctrl++"], &["+"])),
    action("slower", "Slower", "speed down", Player, Press, SOLO, all(&["["])),
    action("faster", "Faster", "speed up", Player, Press, SOLO, all(&["]"])),
    action("speed_normal", "Normal speed", "reset", Player, Press, SOLO, all(&["Backspace"])),
    action("speed_half", "Half speed", "slower", Player, Press, SOLO, all(&["{"])),
    action("speed_double", "Double speed", "faster", Player, Press, SOLO, all(&["}"])),
    action("progress", "Show progress", "time position remaining", Player, Press, LOCAL, all(&["O"])),
    action("frame_back", "Back one frame", "step", Player, Press, SOLO, all(&[","])),
    action("frame_forward", "Forward one frame", "step", Player, Press, SOLO, all(&["."])),
    action("loop", "Loop A–B", "repeat ab", Player, Press, SOLO, all(&["L"])),
    action("deband", "Deband", "banding picture", Player, Press, LOCAL, all(&["B"])),
    action("deinterlace", "Deinterlace", "picture", Player, Press, LOCAL, all(&["D"])),
    action("contrast_down", "Less contrast", "picture", Player, Press, LOCAL, all(&["1"])),
    action("contrast_up", "More contrast", "picture", Player, Press, LOCAL, all(&["2"])),
    action("brightness_down", "Less brightness", "picture darker", Player, Press, LOCAL, all(&["3"])),
    action("brightness_up", "More brightness", "picture brighter", Player, Press, LOCAL, all(&["4"])),
    action("gamma_down", "Less gamma", "picture", Player, Press, LOCAL, all(&["5"])),
    action("gamma_up", "More gamma", "picture", Player, Press, LOCAL, all(&["6"])),
    action("saturation_down", "Less saturation", "picture colour color", Player, Press, LOCAL, all(&["7"])),
    action("saturation_up", "More saturation", "picture colour color", Player, Press, LOCAL, all(&["8"])),
    action("stop", "Stop", "close quit", Player, Hold, ANY, all(&["Q"])),
    action("watched_next", "Watched and next", "mark seen finish", Player, Hold, TIMED, all(&["W"])),
    action("unwatched_stop", "Unwatched and stop", "mark unseen", Player, Hold, TIMED, all(&["U"])),
];

impl Action {
    fn defaults(&self, system: System) -> Option<&'static [&'static str]> {
        self.keys[system as usize]
    }
}

impl hold::Action {
    pub fn id(self) -> &'static str {
        match self {
            Self::Stop => "stop",
            Self::WatchedNext => "watched_next",
            Self::UnwatchedStop => "unwatched_stop",
        }
    }

    pub fn from_id(id: &str) -> Option<Self> {
        [Self::Stop, Self::WatchedNext, Self::UnwatchedStop]
            .into_iter()
            .find(|a| a.id() == id)
    }
}

const NAMED: &[(&str, &str)] = &[
    ("Left", "←"),
    ("Right", "→"),
    ("Up", "↑"),
    ("Down", "↓"),
    ("PageUp", "Page Up"),
    ("PageDown", "Page Down"),
    ("Home", "Home"),
    ("End", "End"),
    ("Space", "Space"),
    ("Backspace", "Backspace"),
    ("Delete", "Delete"),
    ("Insert", "Insert"),
    ("Enter", "Enter"),
    ("Tab", "Tab"),
    ("Escape", "Esc"),
];
const MODIFIERS: [(&str, &str); 5] = [
    ("Ctrl", "⌃"),
    ("Alt", "⌥"),
    ("Shift", "⇧"),
    ("Cmd", "⌘"),
    ("Super", "Super"),
];
const SHIFT: usize = 2;

#[derive(Clone, Debug)]
struct Key {
    held: [bool; 5],
    name: String,
    /// Shift was down for a symbol, which already implies it. Only a hold cares.
    shifted: bool,
}

impl PartialEq for Key {
    fn eq(&self, other: &Self) -> bool {
        self.held == other.held && self.name == other.name
    }
}

impl Key {
    fn parse(text: &str) -> Option<Self> {
        let mut held = [false; 5];
        let mut name = text;
        'modifiers: loop {
            for (i, (modifier, _)) in MODIFIERS.iter().enumerate() {
                if let Some(rest) = name
                    .strip_prefix(modifier)
                    .and_then(|rest| rest.strip_prefix('+'))
                {
                    held[i] = true;
                    name = rest;
                    continue 'modifiers;
                }
            }
            break;
        }
        let mut shifted = false;
        let mut chars = name.chars();
        let name = match (chars.next()?, chars.next()) {
            (' ', None) => "Space".into(),
            (c, None) if c.is_control() || c.is_whitespace() => return None,
            (c, None) if c.is_alphabetic() => {
                let upper = c.to_uppercase().to_string();
                if upper.chars().count() == 1 {
                    upper
                } else {
                    c.to_string()
                }
            }
            (c, None) => {
                shifted = std::mem::take(&mut held[SHIFT]);
                c.to_string()
            }
            _ if NAMED.iter().any(|(n, _)| *n == name) || function(name) => name.to_owned(),
            _ => return None,
        };
        Some(Self {
            held,
            name,
            shifted,
        })
    }

    fn text(&self) -> String {
        let mut text = String::new();
        for ((modifier, _), _) in MODIFIERS.iter().zip(self.held).filter(|(_, held)| *held) {
            text += modifier;
            text.push('+');
        }
        text + &self.name
    }

    fn label(&self, system: System) -> String {
        let mut label = String::new();
        for ((name, glyph), _) in MODIFIERS.iter().zip(self.held).filter(|(_, held)| *held) {
            if system == System::Mac {
                label += glyph;
            } else {
                label += name;
                label.push('+');
            }
        }
        label
            + match self.name.as_str() {
                "-" => "−",
                "Backspace" if system == System::Mac => "Delete",
                "Delete" if system == System::Mac => "Forward Delete",
                name => NAMED
                    .iter()
                    .find(|(n, _)| *n == name)
                    .map_or(name, |(_, label)| label),
            }
    }

    /// Why this key can't start `action`.
    fn refusal(&self, action: &Action, system: System) -> Option<&'static str> {
        let [ctrl, alt, _, cmd, logo] = self.held;
        let plain = !self.held.contains(&true);
        if self.name == "Escape" {
            return Some("Esc always closes or goes back");
        }
        if self.name == "Tab" {
            return Some("Tab moves between controls");
        }
        let owned = match system {
            System::Mac => {
                (self.held == [false, false, false, true, false]
                    && matches!(self.name.as_str(), "Q" | "W" | "H" | "M"))
                    || self.name == "F11"
            }
            // The toolkit reports copy, cut and paste instead of these keys.
            System::Windows => {
                logo || alt && self.name == "F4"
                    || self.held == [true, false, false, false, false]
                        && matches!(self.name.as_str(), "C" | "X" | "V")
            }
            System::Linux => logo,
        };
        if owned {
            return Some(match system {
                System::Mac => "macOS uses these keys",
                System::Windows => "Windows uses these keys",
                System::Linux => "Your desktop uses these keys",
            });
        }
        if action.kind == Hold && (!plain || self.shifted) {
            return Some("Choose one key by itself to hold");
        }
        if action.place != Player && !(ctrl || alt || cmd || function(&self.name)) {
            return Some(match system {
                System::Mac => "Add ⌘, ⌃ or ⌥, or use a function key. Typing starts a search",
                _ => "Add Ctrl or Alt, or use a function key. Typing starts a search",
            });
        }
        None
    }
}

fn function(name: &str) -> bool {
    name.strip_prefix('F')
        .filter(|n| !n.starts_with(['0', '+']))
        .and_then(|n| n.parse::<u8>().ok())
        .is_some_and(|n| (1..=24).contains(&n))
}

/// What a request to change a key came to.
pub enum Change {
    Saved,
    /// These actions already use the key. Nothing changed.
    Clash(Vec<&'static Action>),
}

pub struct Shortcuts {
    file: PathBuf,
    system: System,
    /// Only what someone changed. Actions this version doesn't know stay in
    /// the file, so going back to a newer version keeps them.
    changed: BTreeMap<String, Value>,
    keys: Vec<(&'static Action, Vec<Key>)>,
}

impl Shortcuts {
    pub fn read(data: &Path, system: System) -> Self {
        let file = data.join(FILE);
        let changed = std::fs::read(&file)
            .ok()
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default();
        let keys = resolve(&changed, system);
        Self {
            file,
            system,
            changed,
            keys,
        }
    }

    /// The action these keys start, in the player or while browsing.
    pub fn find(&self, player: bool, key: &str) -> Option<&'static Action> {
        let key = Key::parse(key)?;
        let place = if player { Player } else { Browsing };
        self.keys
            .iter()
            .find(|(a, keys)| a.place.overlaps(place) && keys.contains(&key))
            .map(|(a, _)| *a)
    }

    /// The first key for an action, as people read it.
    pub fn label(&self, id: &str) -> Option<String> {
        let (_, keys) = self.keys.iter().find(|(a, _)| a.id == id)?;
        Some(keys.first()?.label(self.system))
    }

    pub fn set(&mut self, id: &str, key: &str, take: bool) -> Result<Change> {
        let action = self.action(id)?;
        let key = Key::parse(key).context("Choose a key")?;
        if let Some(reason) = key.refusal(action, self.system) {
            anyhow::bail!(reason);
        }
        self.assign(action, vec![key], take)
    }

    pub fn reset(&mut self, id: &str, take: bool) -> Result<Change> {
        let action = self.action(id)?;
        self.assign(action, defaults(action, self.system), take)
    }

    pub fn reset_all(&mut self) -> Result<()> {
        self.save(BTreeMap::new())
    }

    pub fn event(&self) -> Value {
        let actions: Vec<_> = self
            .keys
            .iter()
            .map(|(action, keys)| {
                let mut row = json!(action);
                row["keys"] = keys
                    .iter()
                    .map(|k| json!({"key":k.text(),"label":k.label(self.system)}))
                    .collect();
                row["changed"] = json!(*keys != defaults(action, self.system));
                row
            })
            .collect();
        json!({"event":"shortcuts","actions":actions,"cast_unavailable_in":CAST})
    }

    fn action(&self, id: &str) -> Result<&'static Action> {
        self.keys
            .iter()
            .map(|(a, _)| *a)
            .find(|a| a.id == id)
            .context("Unknown action")
    }

    fn assign(&mut self, action: &'static Action, keys: Vec<Key>, take: bool) -> Result<Change> {
        let clashes: Vec<_> = self
            .keys
            .iter()
            .filter(|(a, used)| {
                a.id != action.id
                    && a.place.overlaps(action.place)
                    && used.iter().any(|k| keys.contains(k))
            })
            .collect();
        if !clashes.is_empty() && !take {
            return Ok(Change::Clash(clashes.iter().map(|(a, _)| *a).collect()));
        }
        let mut changed = self.changed.clone();
        let mut put = |action: &Action, keys: Vec<Key>| {
            if keys == defaults(action, self.system) {
                changed.remove(action.id);
            } else {
                changed.insert(
                    action.id.into(),
                    keys.iter().map(Key::text).collect::<Vec<_>>().into(),
                );
            }
        };
        for (other, used) in clashes {
            let mut left = used.clone();
            left.retain(|k| !keys.contains(k));
            put(other, left);
        }
        put(action, keys);
        self.save(changed)?;
        Ok(Change::Saved)
    }

    fn save(&mut self, changed: BTreeMap<String, Value>) -> Result<()> {
        if changed != self.changed {
            shelfskip_core::atomic_write(&self.file, &serde_json::to_vec(&changed)?)?;
            self.keys = resolve(&changed, self.system);
            self.changed = changed;
        }
        Ok(())
    }
}

fn defaults(action: &Action, system: System) -> Vec<Key> {
    action
        .defaults(system)
        .unwrap_or_default()
        .iter()
        .filter_map(|k| Key::parse(k))
        .collect()
}

/// Someone's own keys win over a default. No key ever starts two actions,
/// even when a file was edited by hand or came from another version.
fn resolve(changed: &BTreeMap<String, Value>, system: System) -> Vec<(&'static Action, Vec<Key>)> {
    let custom = |action: &Action| -> Option<Vec<Key>> {
        changed
            .get(action.id)?
            .as_array()?
            .iter()
            .map(|k| Key::parse(k.as_str()?).filter(|k| k.refusal(action, system).is_none()))
            .collect()
    };
    let mut rows: Vec<_> = ACTIONS
        .iter()
        .filter(|a| a.defaults(system).is_some())
        .map(|a| (a, custom(a)))
        .map(|(a, own)| (a, own.is_some(), own.unwrap_or_else(|| defaults(a, system))))
        .collect();
    let mut taken: Vec<(Place, Key)> = vec![];
    for own in [true, false] {
        for (action, _, keys) in rows.iter_mut().filter(|(_, o, _)| *o == own) {
            keys.retain(|k| {
                let free = !taken
                    .iter()
                    .any(|(place, t)| place.overlaps(action.place) && t == k);
                if free {
                    taken.push((action.place, k.clone()));
                }
                free
            });
        }
    }
    rows.into_iter().map(|(a, _, keys)| (a, keys)).collect()
}
