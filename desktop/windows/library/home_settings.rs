use super::*;
use crate::style;

impl Library {
    pub(super) fn home_poster_size(&mut self, ui: &mut Ui, host: &mut Host) -> f32 {
        let saved = self.shelves["poster_width"].as_u64().unwrap_or(148) as u16;
        let scope = &self.shelves["scope"];
        let id = ui.make_persistent_id(("home-poster-size", scope.as_str(), saved));
        let mut width = ui.data(|data| data.get_temp::<u16>(id)).unwrap_or(saved);
        if scope.is_string() && !self.navigation.denied {
            ui.horizontal(|ui| {
                ui.spacing_mut().slider_width = 132.;
                let response = ui.add(
                    Slider::new(&mut width, 108..=204)
                        .step_by(4.)
                        .show_value(false),
                );
                style::name(&response, "Poster size");
                ui.data_mut(|data| data.insert_temp(id, width));
                if response.drag_stopped()
                    || response.changed()
                        && !response.dragged()
                        && !response.is_pointer_button_down_on()
                {
                    host.send(json!({"action":"home_poster_width","scope":scope,"width":width}));
                }
            });
        }
        f32::from(width)
    }

    pub(super) fn home_settings(&mut self, ui: &mut Ui, host: &mut Host) {
        let shelves = self.shelves.clone();
        let rows = array(&shelves["rows"]);
        let scope = &shelves["scope"];
        if rows.is_empty() || self.navigation.denied {
            ui.label("No Home shelves available");
            return;
        }
        let expected: Vec<_> = rows
            .iter()
            .map(|row| string(&row["id"]).to_owned())
            .collect();
        let open_id = ui.make_persistent_id(("home-shelf-open", scope.as_str()));
        let mut open = ui.data(|d| d.get_temp::<String>(open_id));
        ui.add_enabled_ui(!self.shelves_pending, |ui| {
            for (index, row) in rows.iter().enumerate() {
                let id = &expected[index];
                let title = string(&row["title"]);
                let mut action = None;
                ui.push_id(id, |ui| {
                    let header = ui.horizontal(|ui| {
                        let (rect, handle) = ui.allocate_exact_size(vec2(32., 32.), Sense::click_and_drag());
                        let handle = handle.on_hover_text(format!("Move {title}"));
                        icon(ui, "handle", rect.center(), 17., subtle(ui));
                        handle.widget_info(|| WidgetInfo::labeled(WidgetType::Button, handle.enabled(), format!("Move {title}")));
                        handle.dnd_set_drag_payload((scope.clone(), expected.clone(), index));
                        if handle.has_focus() {
                            ui.painter().rect_stroke(rect, 5, Stroke::new(2_f32, key(ui)), StrokeKind::Inside);
                            let step = ui.input(|i| i.modifiers.alt.then(|| {
                                if i.key_pressed(Key::ArrowUp) { -1 } else if i.key_pressed(Key::ArrowDown) { 1 } else { 0 }
                            }).unwrap_or(0));
                            if step != 0 {
                                action = Some(json!({"action":"home_shelf_move","scope":scope,"id":id,"direction":if step < 0 {"up"} else {"down"}}));
                            }
                        }
                        if ui.button(title).clicked() {
                            open = if open.as_ref() == Some(id) { None } else { Some(id.clone()) };
                        }
                        let mut visible = row["visible"] == true;
                        let toggle = ui.checkbox(&mut visible, "");
                        style::name(&toggle, &format!("Show {title}"));
                        if toggle.changed() {
                            action = Some(json!({"action":"home_shelf_visibility","scope":scope,"id":id,"visible":visible}));
                        }
                    }).response;
                    if let Some(source) = header.dnd_release_payload::<(Value, Vec<String>, usize)>()
                        && &source.0 == scope && source.1 == expected && source.2 != index
                    {
                        let mut order = expected.clone();
                        let moved = order.remove(source.2);
                        order.insert(index, moved);
                        action = Some(json!({"action":"home_shelf_reorder","scope":scope,"expected":expected,"order":order}));
                    }
                    if open.as_ref() != Some(id) || id == "live.channels" { return; }
                    let mut limit = vec![(json!(5), "5"), (json!(10), "10"), (json!(15), "15"), (json!(20), "20")];
                    if row["sort"].is_null() && row["pinned_view"] != true { limit.push((Value::Null, "All")); }
                    for (label, command, field, choices) in [
                        ("Card shape", "home_shelf_style", "wide", vec![(json!(true), "Wide"), (json!(false), "Posters")]),
                        ("Title count", "home_shelf_limit", "limit", limit),
                        ("Order", "home_shelf_sort", "sort", vec![(json!("added"), "Recently added"), (json!("released"), "Recently released"), (json!("unwatched"), "Unwatched"), (json!("title"), "A–Z")]),
                    ] {
                        if field == "sort" && row[field].is_null() { continue; }
                        let mut value = row[field].clone();
                        super::panels::setting(ui, label, &mut value, &choices);
                        if value != row[field] {
                            let mut request = json!({"action":command,"scope":scope,"id":id});
                            request[field] = value;
                            action = Some(request);
                        }
                    }
                    if row["pinned_view"] == true && ui.button("Unpin from Home").clicked() {
                        action = Some(json!({"action":"unpin_home_view","scope":scope,"id":id}));
                    }
                });
                if let Some(action) = action {
                    self.shelves_pending = true;
                    self.shelves_edit = true;
                    host.send(action);
                    break;
                }
            }
            let undo = shelves["can_undo"] == true;
            if ui.add_enabled(!self.shelves_pending && (undo || shelves["can_reset"] == true), Button::new(if undo { "Undo reset" } else { "Reset Home shelves" })).clicked() {
                self.shelves_pending = true;
                self.shelves_edit = true;
                host.send(json!({"action":if undo {"undo_home_shelf_reset"} else {"reset_home_shelves"},"scope":scope}));
            }
        });
        ui.data_mut(|d| d.insert_temp(open_id, open));
    }
}
