use super::Action;

// The video ring repaints continuously. Speech follows the edges only.
pub fn transition(
    previous: &mut Option<Action>,
    active: Option<Action>,
    done: Option<Action>,
    seconds: u8,
) -> Option<String> {
    let before = std::mem::replace(previous, active);
    let action = done.or(active).or(before)?;
    let name = match action {
        Action::Stop => "Stop playback",
        Action::WatchedNext => "Mark watched and play next",
        Action::UnwatchedStop => "Mark unwatched and stop",
    };
    if done.is_some() {
        Some(format!("{name}: hold completed"))
    } else if before == active {
        None
    } else if active.is_some() {
        let seconds = seconds.clamp(1, 5);
        let unit = if seconds == 1 { "second" } else { "seconds" };
        Some(format!("{name}: hold for {seconds} {unit}"))
    } else {
        Some(format!("{name}: hold canceled"))
    }
}
