use shelfskip_desktop::{settings::Settings, up_next::UpNext};
use std::{io, time::Duration};

fn main() {
    let mut next = UpNext::default();
    let mut settings = Settings::default();
    let (mut now, mut idle) = (Duration::ZERO, Duration::ZERO);
    let (mut due, mut running) = (false, true);
    for line in io::stdin().lines().map_while(Result::ok) {
        match line.as_str() {
            "reset" => {
                next = UpNext::default();
                settings = Settings::default();
                (due, running) = (false, true);
                idle = Duration::ZERO;
            }
            "credits" => due = true,
            "rewind" => due = false,
            "pause" => running = false,
            "play" => running = true,
            "cancel" => next.cancel(),
            "input" => idle = Duration::ZERO,
            op => {
                let (name, value) = op.split_once(':').unwrap();
                let value = value.parse().unwrap();
                match name {
                    "idle" => idle = Duration::from_millis(value),
                    "seconds" => settings.next_after = value as u8,
                    "ask" => settings.still_watching = value as u8,
                    "wait" => now += Duration::from_millis(value),
                    _ => panic!("Unknown step"),
                }
            }
        }
        let started = next.sample(now, due, running, idle, settings);
        let offer = next.offer().map_or("none".to_owned(), |o| {
            if o.asking {
                "asking".to_owned()
            } else {
                o.remaining_ms
                    .map_or("manual".to_owned(), |ms| ms.to_string())
            }
        });
        println!("{started}:{offer}");
    }
}
