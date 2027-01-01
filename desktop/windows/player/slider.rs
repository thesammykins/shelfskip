//! Keyboard and AccessKit behavior for the hand-painted playback sliders.
use super::*;
use eframe::egui::accesskit::{Action, ActionData};

// Values use the units exposed to Narrator: seconds and percent.
pub(super) struct Range {
    pub max: f64,
    pub step: f64,
}

impl Range {
    pub fn adjustment(&self, response: &Response, current: f64) -> Option<f64> {
        let ctx = &response.ctx;
        let mut target = current;
        if response.has_focus() {
            ctx.memory_mut(|m| {
                m.set_focus_lock_filter(
                    response.id,
                    EventFilter {
                        horizontal_arrows: true,
                        vertical_arrows: true,
                        ..Default::default()
                    },
                );
            });
            ctx.input(|i| {
                for event in &i.events {
                    if let Event::Key {
                        key,
                        pressed: true,
                        modifiers,
                        ..
                    } = event
                        && modifiers.is_none()
                    {
                        target = match key {
                            Key::ArrowLeft | Key::ArrowDown => target - self.step,
                            Key::ArrowRight | Key::ArrowUp => target + self.step,
                            Key::Home => 0.,
                            Key::End => self.max,
                            _ => target,
                        };
                    }
                }
            });
        }
        ctx.input_mut(|i| {
            i.consume_accesskit_action_requests(response.id, |request| {
                target = match (request.action, &request.data) {
                    (Action::Decrement, _) => target - self.step,
                    (Action::Increment, _) => target + self.step,
                    (Action::SetValue, Some(data)) => {
                        let value = match data {
                            ActionData::NumericValue(value) => Some(*value),
                            ActionData::Value(text) => {
                                text.trim().trim_end_matches('%').parse().ok()
                            }
                            _ => None,
                        };
                        let Some(value) = value.filter(|v| v.is_finite()) else {
                            return false;
                        };
                        value
                    }
                    _ => return false,
                };
                true
            });
        });
        let target = target.clamp(0., self.max);
        (target != current).then_some(target)
    }

    pub fn describe(&self, ui: &Ui, response: Response, label: &str, value: f64, text: String) {
        let enabled = response.sense.interactive() && response.enabled();
        response.widget_info(|| WidgetInfo::slider(enabled, value, label));
        ui.ctx().accesskit_node_builder(response.id, |node| {
            node.remove_action(Action::Click);
            node.set_value(text);
            node.set_min_numeric_value(0.);
            node.set_max_numeric_value(self.max);
            node.set_numeric_value_step(self.step);
            node.set_orientation(eframe::egui::accesskit::Orientation::Horizontal);
            if enabled {
                node.add_action(Action::SetValue);
                if value < self.max {
                    node.add_action(Action::Increment);
                }
                if value > 0. {
                    node.add_action(Action::Decrement);
                }
            } else {
                node.set_read_only();
            }
        });
        if response.has_focus() {
            ui.painter().rect_stroke(
                response.rect,
                5,
                Stroke::new(2_f32, key(ui)),
                StrokeKind::Inside,
            );
        }
    }
}
