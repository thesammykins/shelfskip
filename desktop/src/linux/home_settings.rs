use super::*;
use gdk::subclass::prelude::*;
use gtk::glib::subclass::prelude::*;

mod crop {
    use super::*;

    #[derive(Default)]
    pub struct TopCrop(pub std::cell::OnceCell<gdk::Texture>);

    #[glib::object_subclass]
    impl ObjectSubclass for TopCrop {
        const NAME: &'static str = "ShelfskipHomeTopCrop";
        type Type = super::TopCrop;
        type Interfaces = (gdk::Paintable,);
    }
    impl ObjectImpl for TopCrop {}
    impl PaintableImpl for TopCrop {
        fn snapshot(&self, snapshot: &gdk::Snapshot, width: f64, height: f64) {
            let Some(texture) = self.0.get() else {
                return;
            };
            let Some(snapshot) = snapshot.downcast_ref::<gtk::Snapshot>() else {
                return;
            };
            let (width, height) = (width as f32, height as f32);
            let (w, h) = (texture.width() as f32, texture.height() as f32);
            let scale = (width / w).max(height / h);
            snapshot.push_clip(&gtk::graphene::Rect::new(0., 0., width, height));
            snapshot.append_texture(
                texture,
                &gtk::graphene::Rect::new((width - w * scale) / 2., 0., w * scale, h * scale),
            );
            snapshot.pop();
        }
    }
}

glib::wrapper! {
    pub struct TopCrop(ObjectSubclass<crop::TopCrop>) @implements gdk::Paintable;
}

impl TopCrop {
    pub(super) fn new(texture: &gdk::Texture) -> Self {
        let crop: Self = glib::Object::new();
        let _ = crop.imp().0.set(texture.clone());
        crop
    }
}

impl Ui {
    pub(super) fn home_poster_size(&mut self) -> gtk::Scale {
        let state = &self.home["shelves"];
        let scope = state["scope"].clone();
        let slider = gtk::Scale::with_range(gtk::Orientation::Horizontal, 108., 204., 4.);
        slider.set_draw_value(false);
        slider.set_width_request(132);
        slider.set_halign(Align::End);
        slider.set_value(state["poster_width"].as_u64().unwrap_or(148) as f64);
        slider.set_sensitive(scope.is_string());
        slider.update_property(&[gtk::accessible::Property::Label("Poster size")]);
        slider.set_tooltip_text(Some("Poster size"));
        // Resizing can rebuild Home while Settings still owns the adjustment.
        if let Some((viewer, weak)) = &self.home_scale
            && *viewer == scope && let Some(scale) = weak.upgrade()
        {
            slider.set_adjustment(&scale);
            return slider;
        }
        let scale = slider.adjustment();
        self.home_scale = Some((scope.clone(), scale.downgrade()));
        let debounce = Rc::new(Cell::new(0u64));
        let bus = self.bus.clone();
        scale.connect_value_changed(move |scale| {
            let ticket = debounce.get() + 1;
            debounce.set(ticket);
            let value = (108. + ((scale.value() - 108.) / 4.).round() * 4.) as u16;
            let bus = bus.clone();
            let scope = scope.clone();
            let debounce = debounce.clone();
            glib::timeout_add_local_once(Duration::from_millis(160), move || {
                if debounce.get() == ticket && scope.is_string() {
                    bus.send(json!({"action":"home_poster_width","scope":scope,"width":value}));
                }
            });
        });
        slider
    }

    pub(super) fn show_home_shelves(&self) {
        let Some(page) = self.home_panel.upgrade() else {
            return;
        };
        let state = &self.home["shelves"];
        let scope = &state["scope"];
        let rows = list(&state["rows"]);
        let expected: Vec<String> = rows.iter().map(|row| s(&row["id"]).to_owned()).collect();
        let dialog = page
            .ancestor(adw::Dialog::static_type())
            .and_downcast::<adw::Dialog>();
        let mut focused = gtk::prelude::GtkWindowExt::focus(&self.win)
            .or_else(|| dialog.as_ref().and_then(|dialog| dialog.focus()))
            .and_then(|w| {
                w.widget_name()
                    .strip_prefix("home-handle:")
                    .map(str::to_owned)
            });
        let open = page.first_child().and_downcast::<gtk::Box>();
        let mut selected = None;
        if let Some(body) = open {
            let mut child = body.first_child();
            while let Some(w) = child {
                child = w.next_sibling();
                let Ok(expander) = w.downcast::<gtk::Expander>() else {
                    continue;
                };
                if expander.is_expanded() {
                    selected = Some(expander.widget_name().to_string());
                }
                if expander
                    .label_widget()
                    .and_then(|header| header.first_child())
                    .is_some_and(|handle| handle.has_css_class("home-move-focus"))
                {
                    focused = Some(expander.widget_name().to_string());
                }
            }
        }
        while let Some(child) = page.first_child() {
            page.remove(&child);
        }
        let body = col(4);
        page.append(&body);
        if rows.is_empty() {
            body.append(&text("No Home shelves available", "caption"));
        }
        let expanders = Rc::new(RefCell::new(Vec::<glib::WeakRef<gtk::Expander>>::new()));
        let mut restore_focus = None;
        for (index, shelf) in rows.iter().enumerate() {
            let id = &expected[index];
            let title = s(&shelf["title"]);
            let label = format!("Move {title}");
            let header = row(6);
            let handle = gtk::Button::builder()
                .label("⠿")
                .tooltip_text(&label)
                .build();
            handle.set_widget_name(&format!("home-handle:{id}"));
            handle.update_property(&[gtk::accessible::Property::Label(&label)]);
            handle.set_cursor_from_name(Some("grab"));
            let restore = focused.as_ref() == Some(id);
            header.append(&handle);
            let drag = gtk::GestureDrag::new();
            drag.set_propagation_phase(gtk::PropagationPhase::Capture);
            let dragging = Rc::new(Cell::new(false));
            let cancelled = Rc::new(Cell::new(false));
            let peers = expanders.clone();
            let target = move |drag: &gtk::GestureDrag, dx, dy, mark| {
                let point = drag
                    .start_point()
                    .map(|(x, y)| gtk::graphene::Point::new((x + dx) as f32, (y + dy) as f32));
                let mut target = None;
                for (i, peer) in peers.borrow().iter().enumerate() {
                    let Some(peer) = peer.upgrade() else {
                        continue;
                    };
                    let inside = i != index
                        && point.zip(drag.widget()).is_some_and(|(point, handle)| {
                            peer.compute_bounds(&handle)
                                .is_some_and(|bounds| bounds.contains_point(&point))
                        });
                    if inside {
                        target = Some(i);
                    }
                    if mark && inside {
                        peer.add_css_class("home-drop-target");
                    } else {
                        peer.remove_css_class("home-drop-target");
                    }
                }
                target
            };
            let key = gtk::EventControllerKey::new();
            let bus = self.bus.clone();
            let move_row = json!({"action":"home_shelf_move","scope":scope,"id":id});
            let cancel_drag = drag.downgrade();
            let clear = target.clone();
            let active = dragging.clone();
            let abort = cancelled.clone();
            key.connect_key_pressed(move |controller, key, _, mods| {
                if active.get() {
                    if key == gdk::Key::Escape {
                        abort.set(true);
                        if let Some(drag) = cancel_drag.upgrade() {
                            clear(&drag, 0., 0., false);
                        }
                    }
                    return glib::Propagation::Stop;
                }
                if !mods.contains(gdk::ModifierType::ALT_MASK) {
                    return glib::Propagation::Proceed;
                }
                let direction = match key {
                    gdk::Key::Up => "up",
                    gdk::Key::Down => "down",
                    _ => return glib::Propagation::Proceed,
                };
                let mut request = move_row.clone();
                request["direction"] = json!(direction);
                if let Some(handle) = controller.widget() {
                    handle.add_css_class("home-move-focus");
                }
                bus.send(request);
                glib::Propagation::Stop
            });
            handle.add_controller(key);
            let abort = cancelled.clone();
            drag.connect_drag_begin(move |_, _, _| abort.set(false));
            let preview = target.clone();
            let active = dragging.clone();
            let abort = cancelled.clone();
            drag.connect_drag_update(move |drag, dx, dy| {
                if abort.get() {
                    return;
                }
                if !active.get() {
                    if dx.abs().max(dy.abs()) < 8. {
                        return;
                    }
                    active.set(true);
                    drag.set_state(gtk::EventSequenceState::Claimed);
                    if let Some(handle) = drag.widget() {
                        handle.grab_focus();
                    }
                }
                preview(drag, dx, dy, true);
            });
            let active = dragging.clone();
            let clear = target.clone();
            drag.connect_cancel(move |drag, _| {
                active.set(false);
                clear(drag, 0., 0., false);
            });
            let list = expected.clone();
            let drop_scope = scope.clone();
            let bus = self.bus.clone();
            drag.connect_drag_end(move |drag, dx, dy| {
                let destination = target(drag, dx, dy, false);
                if !dragging.replace(false) || cancelled.get() { return; }
                let Some(destination) = destination else { return; };
                let mut order = list.clone();
                let moved = order.remove(index);
                order.insert(destination, moved);
                if let Some(handle) = drag.widget() { handle.add_css_class("home-move-focus"); }
                bus.send(json!({"action":"home_shelf_reorder","scope":drop_scope,"expected":list,"order":order}));
            });
            handle.add_controller(drag);
            let title_label = text(title, "");
            title_label.set_hexpand(true);
            header.append(&title_label);
            let visible = gtk::CheckButton::builder()
                .active(shelf["visible"] == true)
                .build();
            let label = format!("Show {title}");
            visible.update_property(&[gtk::accessible::Property::Label(&label)]);
            let bus = self.bus.clone();
            let edit = json!({"action":"home_shelf_visibility","scope":scope,"id":id});
            visible.connect_toggled(move |check| {
                let mut request = edit.clone();
                request["visible"] = json!(check.is_active());
                bus.send(request);
            });
            header.append(&visible);
            let expander = gtk::Expander::new(None);
            expander.set_widget_name(id);
            expander.set_label_widget(Some(&header));
            if id != "live.channels" {
                let options = row(6);
                let mut limit = vec![
                    ("5", json!(5)),
                    ("10", json!(10)),
                    ("15", json!(15)),
                    ("20", json!(20)),
                ];
                if shelf["sort"].is_null() && shelf["pinned_view"] != true {
                    limit.push(("All", Value::Null));
                }
                for (label, action, field, choices) in [
                    (
                        "Card shape",
                        "home_shelf_style",
                        "wide",
                        vec![("Wide", json!(true)), ("Posters", json!(false))],
                    ),
                    ("Title count", "home_shelf_limit", "limit", limit),
                    (
                        "Order",
                        "home_shelf_sort",
                        "sort",
                        vec![
                            ("Recently added", json!("added")),
                            ("Recently released", json!("released")),
                            ("Unwatched", json!("unwatched")),
                            ("A–Z", json!("title")),
                        ],
                    ),
                ] {
                    if field == "sort" && shelf[field].is_null() {
                        continue;
                    }
                    let names: Vec<_> = choices.iter().map(|(name, _)| *name).collect();
                    let picker = gtk::DropDown::from_strings(&names);
                    picker.update_property(&[gtk::accessible::Property::Label(label)]);
                    if let Some(index) =
                        choices.iter().position(|(_, value)| value == &shelf[field])
                    {
                        picker.set_selected(index as u32);
                    }
                    let bus = self.bus.clone();
                    let edit = json!({"action":action,"scope":scope,"id":id});
                    picker.connect_selected_notify(move |picker| {
                        if let Some((_, value)) = choices.get(picker.selected() as usize) {
                            let mut request = edit.clone();
                            request[field] = value.clone();
                            bus.send(request);
                        }
                    });
                    options.append(&picker);
                }
                if shelf["pinned_view"] == true {
                    options.append(&self.bus.tool(
                        "pin",
                        "Unpin from Home",
                        json!({"action":"unpin_home_view","scope":scope,"id":id}),
                    ));
                }
                expander.set_child(Some(&options));
            }
            expander.set_expanded(selected.as_ref() == Some(id));
            expanders.borrow_mut().push(expander.downgrade());
            let peers = expanders.clone();
            expander.connect_expanded_notify(move |opened| {
                if opened.is_expanded() {
                    for other in peers.borrow().iter().filter_map(|w| w.upgrade()) {
                        if other != *opened {
                            other.set_expanded(false);
                        }
                    }
                }
            });
            body.append(&expander);
            if restore {
                restore_focus = Some(handle);
            }
        }
        let undo = state["can_undo"] == true;
        if undo || state["can_reset"] == true {
            body.append(&self.bus.tool(if undo {"undo"} else {"refresh"}, if undo {"Undo reset"} else {"Reset Home shelves"},
                json!({"action":if undo {"undo_home_shelf_reset"} else {"reset_home_shelves"},"scope":scope})));
        }
        if let Some(handle) = restore_focus {
            if let Some(dialog) = dialog {
                dialog.set_focus(Some(&handle));
            }
            handle.grab_focus();
        }
    }
}
