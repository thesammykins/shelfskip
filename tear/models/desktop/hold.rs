#[path = "../../../desktop/src/hold.rs"]
mod hold;
#[path = "../../../desktop/windows/player/hold_notice.rs"]
mod hold_notice;

use hold::{Action, Hold, missed_release, paired_key};
use std::{collections::BTreeMap, io, time::Duration};

fn main() {
    let mut guard = Hold::default();
    let mut pressed = BTreeMap::new();
    let mut other = None;
    let mut now = Duration::ZERO;
    let mut item = 0;
    let mut down = None;
    let mut seconds = 3;
    let mut focus = true;
    let mut announced = None;
    for line in io::stdin().lines().map_while(Result::ok) {
        let fresh = matches!(line.as_str(), "q" | "w" | "u");
        match line.as_str() {
            "reset" => {
                guard = Hold::default();
                announced = None;
                pressed.clear();
                other = None;
                down = None;
                seconds = 3;
                focus = true;
                now = Duration::ZERO;
            }
            setting if setting.starts_with("duration:") => {
                seconds = setting[9..].parse().unwrap();
                guard.set_seconds(seconds);
            }
            "q" => down = Some(Action::Stop),
            "w" => down = Some(Action::WatchedNext),
            "u" => down = Some(Action::UnwatchedStop),
            "fullscreen" => other = Some(paired_key(&mut pressed, 'f', 'f', true)),
            "still-held" | "missed-up" => {
                if missed_release(&mut pressed, 'f', || line == "still-held") == other {
                    other = None;
                }
            }
            "colon" => other = Some(paired_key(&mut pressed, ';', ':', true)),
            "shift-first" | "shift-last" => {
                let symbol = if line == "shift-first" { ';' } else { ':' };
                if other == Some(paired_key(&mut pressed, ';', symbol, false)) {
                    other = None;
                }
            }
            "release" => down = None,
            "rebind" => guard.rebound(),
            "switch" => item += 1,
            "blur" | "edit" => focus = false,
            "focus" => focus = true,
            "repeat" => (),
            ms => now += Duration::from_millis(ms.parse().unwrap()),
        }
        let action = guard.sample(now, item, focus && other.is_none(), down, fresh);
        let speech = hold_notice::transition(
            &mut announced,
            guard.progress(now).map(|p| p.0),
            action,
            seconds,
        )
        .unwrap_or_default();
        let elapsed = guard
            .progress(now)
            .map(|(_, f)| (f * f32::from(seconds) * 1000.0).round() as u64);
        println!(
            "{action:?}:{}:{}:{speech}",
            elapsed.map_or(-1, |ms| ms as i64),
            guard.armed()
        );
    }
}
