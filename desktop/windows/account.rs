use super::*;

#[derive(Default)]
enum Step {
    #[default]
    Restore,
    Choose,
    Login,
    Code(Value),
    Servers(Value),
    Members(Value),
    Pin(usize, String),
}

#[derive(Default)]
pub struct Account {
    step: Step,
    remember: bool,
    address: String,
    http: bool,
    user: String,
    secret: String,
    servers_selected: Vec<bool>,
    spoken_step: &'static str,
    pub busy: bool,
    pub open: bool,
}

impl Account {
    pub fn choose() -> Self {
        Self {
            step: Step::Choose,
            remember: true,
            ..Self::default()
        }
    }
    pub fn jellyfin(&mut self) {
        self.step = Step::Login;
        self.open = true;
    }
    pub fn receive(&mut self, e: Value) {
        self.open = true;
        self.busy = false;
        if e["event"] == "servers" {
            let selected = e["selected"].as_array();
            self.servers_selected = array(&e["names"])
                .iter()
                .enumerate()
                .map(|(i, _)| {
                    selected.map_or(i == 0, |values| {
                        values.iter().any(|v| v.as_u64() == Some(i as u64))
                    })
                })
                .collect();
        }
        self.step = match string(&e["event"]) {
            "code" => Step::Code(e),
            "users" => Step::Members(e),
            _ => Step::Servers(e),
        };
    }
    pub fn show(&mut self, ui: &mut Ui, host: &mut Host, connected: bool) {
        let status = if self.busy {
            "Connecting"
        } else {
            match &self.step {
                Step::Restore => "Restoring sign-in",
                Step::Choose => "Connect your media server",
                Step::Login => "Jellyfin sign-in",
                Step::Code(e) if e["provider"] == "Plex" => "Link your Plex account",
                Step::Code(_) => "Jellyfin Quick Connect",
                Step::Servers(_) => "Choose a Plex server",
                Step::Members(_) => "Choose a Plex Home viewer",
                Step::Pin(..) => "Enter the Plex Home PIN",
            }
        };
        let mut focus_first = self.spoken_step != status;
        if focus_first {
            self.spoken_step = status;
            announce(ui.ctx(), status);
        }
        focus_first &= style::reading(ui.ctx());
        let mut first = |response: &Response| {
            if std::mem::take(&mut focus_first) {
                response.request_focus();
                response.scroll_to_me(None);
            }
        };
        let r = ui.max_rect();
        caption(ui, bounds(0., 0., r.width() - 138., 46.), false);
        logo(ui, bounds(12., 11., 24., 24.));
        read_line(
            ui,
            bounds(44., 0., 140., 46.),
            "Shelfskip",
            FontId::proportional(14.),
            fg(ui),
        );
        let body = bounds(0., 46., r.width(), r.height() - 46.);
        ui.painter().rect_filled(body, 0, ui.visuals().panel_fill);
        if matches!(self.step, Step::Restore) {
            logo(ui, Rect::from_center_size(body.center(), Vec2::splat(72.)));
            return;
        }
        let w = if r.width() >= 800. {
            let image = ui
                .data(|d| d.get_temp::<TextureHandle>(Id::new("wall")))
                .unwrap_or_else(|| {
                    let img = image::load_from_memory(include_bytes!("../assets/wall.webp"))
                        .unwrap()
                        .into_rgba8();
                    let wall = ColorImage::from_rgba_unmultiplied(
                        [img.width() as _, img.height() as _],
                        &img,
                    );
                    let t = ui
                        .ctx()
                        .load_texture("posters", wall, TextureOptions::LINEAR);
                    ui.data_mut(|d| d.insert_temp(Id::new("wall"), t.clone()));
                    t
                });
            cover(
                ui,
                &image,
                bounds(r.center().x, 46., r.width() / 2., body.height()),
                0,
                1.,
            );
            r.width() / 2.
        } else {
            r.width()
        };
        let frame = bounds((w - 344.) / 2., 46., 344., body.height());
        let ui = &mut at(ui, frame, "account");
        let mut action = None;
        let scroll = ScrollArea::vertical().show(ui, |ui| {
            let expected = match self.step {
                Step::Login => 432.,
                Step::Choose => 287.,
                _ => 285.,
            };
            ui.add_space(((body.height() - expected) / 2.).max(12.));
            ui.set_width(344.);
            ui.vertical_centered(|ui| {
                ui.spacing_mut().item_spacing = vec2(10., 12.);
                if self.busy {
                    let (rect, _) = ui.allocate_exact_size(Vec2::splat(68.), Sense::hover());
                    logo(ui, rect);
                    ui.label(bold("Connecting", 23.));
                    ui.spinner();
                } else {
                    match &self.step {
                        Step::Choose => {
                            let (r, _) = ui.allocate_exact_size(Vec2::splat(80.), Sense::hover());
                            logo(ui, r);
                            ui.label(bold("Shelfskip", 30.));
                            ui.label("Connect your media server");
                            ui.add_space(1.);
                            ui.horizontal(|ui| {
                                for provider in ["Plex", "Jellyfin"] {
                                    let (rect, resp) = ui.allocate_exact_size(vec2(167., 61.), Sense::click());
                                    resp.widget_info(|| WidgetInfo::labeled(WidgetType::Button, resp.enabled(), provider));
                                    first(&resp);
                                    let visuals = ui.style().interact(&resp);
                                    ui.painter().rect_filled(rect, 5, visuals.bg_fill);
                                    if resp.has_focus() {
                                        ui.painter().rect_stroke(rect, 5, Stroke::new(2_f32, key(ui)), StrokeKind::Inside);
                                    }
                                    let c = rect.center() - vec2(if provider == "Plex" { 23. } else { 34. }, 0.);
                                    if provider == "Plex" {
                                        ui.painter().add(Shape::line(vec![c - vec2(5., 8.), c + vec2(2., 0.), c + vec2(-5., 8.)], Stroke::new(5_f32, rgb(232, 158, 0))));
                                    } else {
                                        ui.painter().add(Shape::closed_line(vec![c - vec2(0., 9.), c + vec2(9., 7.), c + vec2(-9., 7.)], Stroke::new(4_f32, rgb(40, 173, 228))));
                                    }
                                    ui.painter().text(c + vec2(19., 0.), Align2::LEFT_CENTER, provider, heading(17.), fg(ui));
                                    if resp.on_hover_cursor(CursorIcon::PointingHand).clicked() {
                                        if provider == "Plex" {
                                            action = Some(json!({"action":"plex","remember":self.remember}));
                                        } else {
                                            self.jellyfin();
                                        }
                                    }
                                }
                            });
                            ui.checkbox(&mut self.remember, "Remember me on this device");
                        }
                        Step::Login => {
                            ui.label(bold("Jellyfin", 27.));
                            let mut submit = false;
                            ui.with_layout(Layout::top_down(Align::Min), |ui| {
                                ui.spacing_mut().item_spacing.y = 5.;
                                for (label, value, secret) in [("Server address", &mut self.address, false), ("Username", &mut self.user, false), ("Password", &mut self.secret, true)] {
                                    ui.label(label);
                                    let response = ui.add(TextEdit::singleline(value).id_salt(label).desired_width(f32::INFINITY).margin(Margin::symmetric(11, 9)).password(secret));
                                    // Name the existing node, retaining PasswordInput and its masked text runs.
                                    style::name(&response, label);
                                    first(&response);
                                    submit |= response.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
                                    if label == "Server address" && response.changed() {
                                        self.http = false;
                                    }
                                }
                                if self.address.trim().starts_with("http://") {
                                    ui.checkbox(&mut self.http, "Allow HTTP on this private network");
                                }
                            });
                            if ui.add_sized([344., 38.], primary("Sign in")).clicked() || submit {
                                action = Some(json!({"action":"password","url":self.address.trim(),"user":self.user.trim(),"password":std::mem::take(&mut self.secret),"http":self.http,"remember":self.remember}));
                            }
                            if ui.add_sized([344., 36.], Button::new("Quick Connect")).clicked() {
                                self.secret.clear();
                                action = Some(json!({"action":"quick","url":self.address.trim(),"http":self.http,"remember":self.remember}));
                            }
                        }
                        Step::Code(e) => {
                            if e["provider"] == "Plex" {
                                ui.label(bold("Link your Plex account", 24.));
                                first(&ui.hyperlink_to("Enter this code at plex.tv/link", "https://plex.tv/link"));
                            } else {
                                ui.label(bold("Quick Connect", 24.));
                                ui.label("Enter this code in Jellyfin’s Quick Connect.");
                            }
                            ui.label(bold(string(&e["code"]), 40.).color(key(ui)));
                            let copy = ui.button("Copy code");
                            first(&copy);
                            if copy.clicked() {
                                ui.ctx().copy_text(string(&e["code"]).into());
                                announce(ui.ctx(), "Code copied");
                            }
                        }
                        Step::Servers(e) => {
                            ui.label(bold("Choose a Plex server", 24.));
                            if array(&e["names"]).is_empty() {
                                ui.label("No servers available");
                            }
                            if e["multi"].as_bool().unwrap_or(true) {
                                for (index, name) in array(&e["names"]).iter().enumerate() {
                                    let server = ui.checkbox(&mut self.servers_selected[index], string(name));
                                    first(&server);
                                }
                                let indices: Vec<_> = self.servers_selected.iter().enumerate()
                                    .filter_map(|(i, selected)| selected.then_some(i))
                                    .collect();
                                if ui.add_enabled(!indices.is_empty(), primary("Connect")).clicked() {
                                    action = Some(json!({"action":"connect","indices":indices}));
                                }
                            } else {
                                for (index, name) in array(&e["names"]).iter().enumerate() {
                                    let server = ui.add_sized([344., 38.], Button::new(string(name)));
                                    first(&server);
                                    if server.clicked() {
                                        action = Some(json!({"action":"connect","index":index}));
                                    }
                                }
                            }
                        }
                        Step::Members(e) => {
                            ui.label(bold("Plex Home", 24.));
                            for (index, user) in array(&e["users"]).iter().enumerate() {
                                let name = string(&user["title"]);
                                let member = ui.add_sized([344., 38.], Button::new(name));
                                first(&member);
                                if user["protected"] == true {
                                    style::name(&member, &format!("{name}, PIN required"));
                                }
                                if member.clicked() {
                                    if user["protected"] == true {
                                        self.secret.clear();
                                        self.step = Step::Pin(index, name.into());
                                    } else {
                                        action = Some(json!({"action":"switch","index":index,"pin":""}));
                                    }
                                    break;
                                }
                            }
                        }
                        Step::Pin(index, name) => {
                            ui.label(bold(format!("{name}’s Plex Home PIN"), 22.));
                            let pin = ui.add(TextEdit::singleline(&mut self.secret).password(true).char_limit(4));
                            style::name(&pin, &format!("{name}’s Plex Home PIN"));
                            first(&pin);
                            if ui.add(primary("Continue")).clicked() || pin.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter)) {
                                action = Some(json!({"action":"switch","index":index,"pin":std::mem::take(&mut self.secret)}));
                            }
                        }
                        Step::Restore => {}
                    }
                }
                if self.busy || !matches!(self.step, Step::Choose) || connected {
                    let back = ui.button(if self.busy { "Cancel" } else { "Back" });
                    first(&back);
                    if back.clicked() || ui.input(|i| i.key_pressed(Key::Escape)) {
                        host.send(json!({"action":"cancel_auth"}));
                        *self = Self::choose();
                        action = None;
                    }
                }
            });
        });
        edges::scroll(ui, &scroll, 1);
        scroll_names(ui.ctx(), scroll.id, "Sign in");
        if let Some(mut action) = action {
            if connected && matches!(string(&action["action"]), "password" | "quick" | "plex") {
                action["pair"] = true.into();
            }
            self.busy = true;
            host.send(action);
        }
    }
}
