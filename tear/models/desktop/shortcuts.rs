use shelfskip_desktop::actions::{Change, Shortcuts, System};
use std::{io, path::PathBuf};

const WATCHED: [&str; 7] = [
    "mute",
    "stats",
    "watched_next",
    "stop",
    "refresh",
    "commands",
    "volume_down",
];

fn main() {
    let root = PathBuf::from(std::env::args_os().nth(1).unwrap());
    let mut run = 0;
    let mut data = root.clone();
    let mut keys = Shortcuts::read(&data, System::Windows);
    for line in io::stdin().lines().map_while(Result::ok) {
        let words: Vec<_> = line.split(' ').collect();
        let take = words.last() == Some(&"move");
        let result = match words[0] {
            "reset" => {
                run += 1;
                data = root.join(run.to_string());
                std::fs::create_dir_all(&data).unwrap();
                keys = Shortcuts::read(&data, System::Windows);
                "ok".into()
            }
            "restart" => {
                keys = Shortcuts::read(&data, System::Windows);
                "ok".into()
            }
            "broken" => {
                std::fs::write(data.join("shortcuts.json"), b"{\"mute\":").unwrap();
                keys = Shortcuts::read(&data, System::Windows);
                "ok".into()
            }
            "all" => {
                keys.reset_all().unwrap();
                "ok".into()
            }
            step => {
                let change = if step == "set" {
                    keys.set(words[1], words[2], take)
                } else {
                    keys.reset(words[1], take)
                };
                match change {
                    Ok(Change::Saved) => "ok".into(),
                    Ok(Change::Clash(with)) => {
                        let mut ids: Vec<_> = with.iter().map(|a| a.id).collect();
                        ids.sort_unstable();
                        format!("clash {}", ids.join(","))
                    }
                    Err(_) => "refused".to_owned(),
                }
            }
        };
        let event = keys.event();
        let rows = event["actions"].as_array().unwrap();
        let shown: Vec<_> = WATCHED
            .iter()
            .map(|id| {
                let row = rows.iter().find(|r| r["id"] == *id).unwrap();
                let used: Vec<_> = row["keys"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .map(|k| k["key"].as_str().unwrap())
                    .collect();
                format!("{id}={}", used.join(" "))
            })
            .collect();
        println!("{result}|{}", shown.join("|"));
    }
}
