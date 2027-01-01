use shelfskip_desktop::devices::{Device, Devices};
use std::{io, time::Duration};

struct Tv(String);
impl Device for Tv {
    fn id(&self) -> &str {
        &self.0
    }
}

fn main() {
    let mut devices = Devices::default();
    let mut now = Duration::ZERO;
    for line in io::stdin().lines().map_while(Result::ok) {
        let (op, value) = line.split_once(':').unwrap_or((&line, ""));
        let mut told = String::new();
        match op {
            "reset" => {
                devices = Devices::default();
                now = Duration::ZERO;
            }
            "on" | "off" => devices.watch(op == "on"),
            "ask" => devices.ask(),
            "wait" => now += Duration::from_secs(value.parse().unwrap()),
            _ => {
                let found = (op == "found").then(|| value.chars().map(|c| Tv(c.into())).collect());
                let outcome = devices.finish(now, found, op == "refused");
                if outcome.changed {
                    told += "changed";
                }
                if outcome.asked {
                    told += "asked";
                }
            }
        }
        let started = devices.start(now);
        let mut shown: Vec<_> = devices.iter().map(|d| d.0.as_str()).collect();
        shown.sort_unstable();
        println!("{started}|{}|{}|{told}", shown.concat(), devices.refused);
    }
}
