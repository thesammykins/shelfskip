//! The next episode's card. The shared player runs the countdown.
use super::*;

const PLAY: &str = "up-next-play";
const CANCEL: &str = "up-next-cancel";
// The card sits above the controls whether or not they are showing.
const ABOVE: f32 = 107.;

impl Player {
    pub(super) fn offering(&self) -> bool {
        !self.ready.is_null() && !self.state["up_next"].is_null()
    }

    // "Still watching?" must not appear for someone who is here.
    pub(super) fn present(&mut self, ctx: &Context, host: &mut Host) {
        let there = ctx.input(|i| {
            i.events
                .iter()
                .any(|e| matches!(e, Event::PointerMoved(_) | Event::Key { pressed: true, .. }))
        });
        if there
            && !self.ready.is_null()
            && self
                .last_active
                .is_none_or(|at| at.elapsed() >= Duration::from_secs(60))
        {
            self.last_active = Some(Instant::now());
            self.control(host, "active", "");
        }
    }

    pub(super) fn up_next_card(
        &mut self,
        ui: &mut Ui,
        host: &mut Host,
        library: &mut library::Library,
        blocked: bool,
    ) -> Option<Rect> {
        if !self.offering() {
            self.card_open = false;
            return None;
        }
        let offer = &self.state["up_next"];
        let asking = offer["asking"] == true;
        let remaining = offer["remaining_ms"].as_u64();
        let total = number(&offer["total_ms"]);
        let heading_text = match remaining {
            _ if asking => "Still watching?".to_owned(),
            Some(ms) => format!("Next episode in {} s", ms.div_ceil(1000)),
            None => "Next episode".to_owned(),
        };
        let r = ui.max_rect();
        let width = (r.width() - 40.).min(430.);
        let still = (!self.next.is_null())
            .then(|| library.still(ui, host, &self.next, vec2(138., 78.)))
            .flatten();
        let left = if still.is_some() {
            14. + 138. + 14.
        } else {
            14.
        };
        let text_width = width - left - 14.;
        let name = (!self.next.is_null()).then(|| {
            let title = string(&self.next["title"]);
            let text = match number(&self.next["number"]) {
                0 => title.to_owned(),
                n => format!("Episode {n} · {title}"),
            };
            let mut job = epaint::text::LayoutJob::simple(text, heading(16.), WHITE, text_width);
            job.wrap.max_rows = 2;
            ui.painter().layout_job(job)
        });
        let name_height = name.as_ref().map_or(0., |g| g.size().y + 2.);
        let line = if remaining.is_some() { 13. } else { 0. };
        let body = 18. + name_height + 9. + line + 36.;
        let height = body.max(if still.is_some() { 78. } else { 0. }) + 28.;
        let card = Rect::from_min_size(
            pos2(r.right() - 20. - width, r.bottom() - ABOVE - height),
            vec2(width, height),
        );
        // A click on the card must not pause the picture behind it.
        ui.interact(card, Id::new("up-next"), Sense::CLICK);
        ui.painter()
            .rect_filled(card, 14, Color32::from_rgba_unmultiplied(12, 13, 17, 240));
        if let Some(texture) = still {
            let frame = bounds(card.left() + 14., card.center().y - 39., 138., 78.);
            cover(ui, &texture, frame, 9, 1.);
        }
        let x = card.left() + left;
        let mut y = card.center().y - body / 2.;
        painted_label(
            ui,
            "up-next-heading",
            bounds(x, y, text_width, 18.),
            &heading_text,
        );
        ui.painter().text(
            pos2(x, y),
            Align2::LEFT_TOP,
            heading_text,
            FontId::proportional(13.),
            Color32::from_white_alpha(204),
        );
        y += 18.;
        if let Some(galley) = name {
            painted_label(
                ui,
                "up-next-episode",
                bounds(x, y + 2., text_width, name_height),
                galley.text(),
            );
            ui.painter().galley(pos2(x, y + 2.), galley, WHITE);
            y += name_height;
        }
        y += 9.;
        if let Some(ms) = remaining {
            let part = (ms as f32 / total.max(1) as f32).clamp(0., 1.);
            let bar = bounds(x, y, text_width, 3.);
            ui.painter()
                .rect_filled(bar, 2, Color32::from_white_alpha(48));
            ui.painter()
                .rect_filled(bounds(x, y, text_width * part, 3.), 2, WHITE);
            y += line;
        }
        let (play, cancel) = if asking {
            ("Keep watching", "Not now")
        } else {
            ("Play now", "Cancel")
        };
        let mut pressed = None;
        let mut bx = x;
        for (id, label, control) in [(PLAY, play, "next"), (CANCEL, cancel, "cancel_next")] {
            let primary = id == PLAY;
            let font = heading(14.);
            let text = ui.painter().layout_no_wrap(
                label.to_owned(),
                font,
                if primary { INK } else { WHITE },
            );
            let glyph = if primary { 22. } else { 0. };
            let b = bounds(bx, y, text.size().x + glyph + 32., 36.);
            let response = ui
                .interact(b, Id::new(id), Sense::click())
                .on_hover_cursor(CursorIcon::PointingHand);
            response.widget_info(|| WidgetInfo::labeled(WidgetType::Button, true, label));
            let fill = match (primary, response.hovered()) {
                (true, false) => WHITE,
                (true, true) => Color32::from_gray(223),
                (false, false) => Color32::from_white_alpha(43),
                (false, true) => Color32::from_white_alpha(76),
            };
            ui.painter().rect_filled(b, 9, fill);
            if response.has_focus() {
                ui.painter().rect_stroke(
                    b.expand(3.),
                    11,
                    Stroke::new(3_f32, SKY),
                    StrokeKind::Middle,
                );
            }
            if primary {
                icon(ui, "play", pos2(b.left() + 24., b.center().y), 16., INK);
            }
            ui.painter().galley(
                pos2(b.left() + 16. + glyph, b.center().y - text.size().y / 2.),
                text,
                WHITE,
            );
            if response.clicked() && !blocked {
                pressed = Some(control);
            }
            bx = b.right() + 8.;
        }
        if !std::mem::replace(&mut self.card_open, true)
            && self.popup == Flyout::Closed
            && !blocked
            && !ui.ctx().wants_keyboard_input()
        {
            ui.memory_mut(|m| m.request_focus(Id::new(PLAY)));
        }
        if let Some(control) = pressed {
            self.control(host, control, "");
        }
        Some(card)
    }
}
