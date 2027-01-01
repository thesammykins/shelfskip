#[path = "../../../desktop/src/opening_timing.rs"]
mod timing;

fn main() {
    let (mut setup, mut now, mut listed, mut settled) = (false, 0_u64, None, false);
    for line in std::io::stdin().lines() {
        let line = line.unwrap();
        match line.as_str() {
            "setup" | "restore" => {
                setup = line == "setup";
                now = 0;
                listed = None;
                settled = false;
            }
            "home" => listed = Some(now),
            "loaded" | "missing" => settled = true,
            "skip" => (),
            ms => now += ms.parse::<u64>().unwrap(),
        }
        println!(
            "{}",
            timing::ready(setup, now, listed.map(|t| now - t), settled, line == "skip")
        );
    }
}
