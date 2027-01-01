use super::*;

/// The offer to play the next episode. The shared player runs its clock.
pub(super) struct Card {
    pub view: gtk::Box,
    still: gtk::Box,
    count: gtk::Label,
    name: gtk::Label,
    line: gtk::ProgressBar,
    play: gtk::Button,
    cancel: gtk::Button,
    episode: Value,
}
impl Card {
    pub fn new(bus: &Bus) -> Self {
        let view = row(14);
        view.add_css_class("up-next");
        view.set_visible(false);
        view.set_halign(Align::End);
        view.set_valign(Align::End);
        view.set_accessible_role(gtk::AccessibleRole::Group);
        view.update_property(&[gtk::accessible::Property::Label("Up next")]);
        let still = row(0);
        still.set_valign(Align::Center);
        view.append(&still);
        let words = col(3);
        words.set_hexpand(true);
        words.set_valign(Align::Center);
        let count = text("", "up-next-count");
        let name = text("", "up-next-name");
        name.set_wrap(true);
        name.set_wrap_mode(gtk::pango::WrapMode::WordChar);
        name.set_lines(2);
        let line = gtk::ProgressBar::new();
        let buttons = row(8);
        buttons.set_margin_top(7);
        let play = bus.btn(
            "Play now",
            "play",
            "primary",
            json!({"ui":"control","name":"next"}),
        );
        let cancel = bus.btn(
            "Cancel",
            "",
            "glass",
            json!({"ui":"control","name":"cancel_next"}),
        );
        buttons.append(&play);
        buttons.append(&cancel);
        words.append(&count);
        words.append(&name);
        words.append(&line);
        words.append(&buttons);
        view.append(&words);
        Self {
            view,
            still,
            count,
            name,
            line,
            play,
            cancel,
            episode: Value::Null,
        }
    }
    pub fn reset(&mut self) {
        self.view.set_visible(false);
        clear(&self.still);
        self.episode = Value::Null;
    }
    pub fn episode(&mut self, item: &Value) {
        clear(&self.still);
        self.episode = item.clone();
    }
    /// The episode whose still is missing from an open card.
    pub fn wants_still(&self) -> Option<&str> {
        (self.view.is_visible() && self.still.first_child().is_none())
            .then(|| self.episode["id"].as_str())
            .flatten()
    }
    pub fn set_still(&self, still: &gtk::Overlay) {
        still.set_valign(Align::Center);
        self.still.append(still);
    }
    /// True when the card has just opened.
    pub fn update(&mut self, offer: &Value) -> bool {
        let opened = !offer.is_null() && !self.view.is_visible();
        self.view.set_visible(!offer.is_null());
        if offer.is_null() {
            return false;
        }
        let asking = offer["asking"] == true;
        let left = offer["remaining_ms"].as_u64();
        self.count.set_label(&match left {
            _ if asking => "Still watching?".into(),
            Some(ms) => format!("Next episode in {} s", ms.div_ceil(1000)),
            None => "Next episode".into(),
        });
        let title = s(&self.episode["title"]);
        let name = match self.episode["number"].as_u64() {
            Some(number) if self.episode["kind"] == "Episode" => {
                format!("Episode {number} · {title}")
            }
            _ => title.to_owned(),
        };
        self.name.set_visible(!name.is_empty());
        self.name.set_label(&name);
        self.line.set_visible(left.is_some());
        self.line
            .set_fraction(left.unwrap_or(0) as f64 / n(&offer["total_ms"]).max(1) as f64);
        for (button, label) in [
            (
                &self.play,
                if asking { "Keep watching" } else { "Play now" },
            ),
            (&self.cancel, if asking { "Not now" } else { "Cancel" }),
        ] {
            if let Some(words) = button
                .child()
                .and_then(|c| c.last_child())
                .and_downcast::<gtk::Label>()
            {
                words.set_label(label)
            }
        }
        opened
    }
    pub fn focus(&self) {
        self.play.grab_focus();
    }
    pub fn layout(&self, width: i32) {
        let narrow = width < 560;
        self.still.set_visible(!narrow);
        let edge = if narrow { 12 } else { 30 };
        if let Some(cues) = self.view.parent() {
            cues.set_margin_end(edge);
            cues.set_margin_bottom(if narrow { 150 } else { 176 });
        }
        self.view.set_width_request((width - 2 * edge).min(430));
    }
}
