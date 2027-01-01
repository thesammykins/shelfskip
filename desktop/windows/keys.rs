//! Names egui's key events the way the shared shortcut list writes them.
use eframe::egui::*;

pub struct Press {
    pub key: Key,
    /// Such as `Ctrl+K`, `Shift+PageUp` or `#`.
    pub chord: String,
    pub repeat: bool,
    /// No modifier at all, so it can be held.
    pub plain: bool,
    /// Where the event sits, so a handled key can be taken out.
    pub index: usize,
}

/// Every key pressed in this frame. A typed character wins over the key's
/// own name, because layouts put `#`, `*` or `{` on different keys.
pub fn presses(events: &[Event]) -> Vec<Press> {
    let mut presses = Vec::new();
    for (index, event) in events.iter().enumerate() {
        match event {
            &Event::Key {
                key,
                pressed: true,
                repeat,
                modifiers: m,
                ..
            } => {
                let typed = match events.get(index + 1) {
                    Some(Event::Text(text)) if text.chars().count() == 1 && text != " " => {
                        Some(text.as_str())
                    }
                    _ => None,
                };
                let mut chord = String::new();
                for (down, name) in [(m.ctrl, "Ctrl+"), (m.alt, "Alt+"), (m.shift, "Shift+")] {
                    if down {
                        chord += name;
                    }
                }
                chord += typed.unwrap_or_else(|| name(key, m.ctrl));
                presses.push(Press {
                    key,
                    chord,
                    repeat,
                    plain: !(m.ctrl || m.alt || m.shift),
                    index,
                });
            }
            // egui has no key for the number pad's `*`, so its key event is
            // dropped and only the character arrives. Shift+8 still sends a
            // key event first, which pairs with its character above.
            Event::Text(text) if text == "*" => {
                let paired = index > 0
                    && matches!(
                        events.get(index - 1),
                        Some(Event::Key { pressed: true, .. })
                    );
                if !paired {
                    presses.push(Press {
                        // Never Escape, Tab, Space or Enter, so callers reading
                        // press.key for those treat `*` as an ordinary key.
                        key: Key::Plus,
                        chord: text.clone(),
                        repeat: false,
                        plain: true,
                        index,
                    });
                }
            }
            _ => {}
        }
    }
    presses
}

fn name(key: Key, ctrl: bool) -> &'static str {
    match key {
        Key::ArrowLeft => "Left",
        Key::ArrowRight => "Right",
        Key::ArrowUp => "Up",
        Key::ArrowDown => "Down",
        Key::Escape => "Escape",
        Key::Plus => "+",
        // Ctrl with the unshifted plus key.
        Key::Equals if ctrl => "+",
        Key::Equals => "=",
        Key::Minus => "-",
        Key::Comma => ",",
        Key::Period => ".",
        Key::Colon => ":",
        Key::Semicolon => ";",
        Key::Quote => "'",
        Key::Backtick => "`",
        Key::Backslash => "\\",
        Key::Slash if ctrl => "?",
        Key::Slash => "/",
        Key::Pipe => "|",
        Key::Questionmark => "?",
        Key::Exclamationmark => "!",
        Key::OpenBracket => "[",
        Key::CloseBracket => "]",
        Key::OpenCurlyBracket => "{",
        Key::CloseCurlyBracket => "}",
        // Letters, digits, function and named keys already read the same.
        other => other.name(),
    }
}

/// The Windows key codes that can mean this press, to tell whether it is
/// still physically down.
pub fn codes(press: &Press) -> [u8; 2] {
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::VkKeyScanW;
    let named = match press.key {
        Key::ArrowLeft => 0x25,
        Key::ArrowUp => 0x26,
        Key::ArrowRight => 0x27,
        Key::ArrowDown => 0x28,
        Key::PageUp => 0x21,
        Key::PageDown => 0x22,
        Key::End => 0x23,
        Key::Home => 0x24,
        Key::Insert => 0x2D,
        Key::Delete => 0x2E,
        Key::Backspace => 0x08,
        Key::Space => 0x20,
        Key::Enter => 0x0D,
        _ => 0,
    };
    if named > 0 {
        return [named, named];
    }
    if let Some(n) = press
        .chord
        .strip_prefix('F')
        .and_then(|n| n.parse::<u8>().ok())
    {
        return [0x6F + n, 0x6F + n];
    }
    let mut chars = press.chord.chars();
    let (Some(c), None) = (chars.next(), chars.next()) else {
        return [0, 0];
    };
    if c.is_ascii_digit() {
        // The number row, or the number pad.
        return [c as u8, 0x60 + (c as u8 - b'0')];
    }
    let code = unsafe { VkKeyScanW(c as u16) };
    let code = if code == -1 { 0 } else { code as u8 };
    [code, code]
}
