use super::*;
use glib::variant::{ObjectPath, ToVariant};
use std::collections::BTreeMap;

// Flatpak grants this app-ID-qualified MPRIS name by default.
const NAME: &str = "org.mpris.MediaPlayer2.com.sammykins.Shelfskip";
const PATH: &str = "/org/mpris/MediaPlayer2";
const PLAYER: &str = "org.mpris.MediaPlayer2.Player";
const XML: &str = r#"<node>
  <interface name="org.mpris.MediaPlayer2">
    <method name="Raise"/><method name="Quit"/>
    <property name="CanQuit" type="b" access="read"/>
    <property name="CanRaise" type="b" access="read"/>
    <property name="HasTrackList" type="b" access="read"/>
    <property name="Identity" type="s" access="read"/>
    <property name="DesktopEntry" type="s" access="read"/>
    <property name="SupportedUriSchemes" type="as" access="read"/>
    <property name="SupportedMimeTypes" type="as" access="read"/>
  </interface>
  <interface name="org.mpris.MediaPlayer2.Player">
    <method name="Play"/><method name="Pause"/><method name="PlayPause"/>
    <method name="Next"/><method name="Previous"/><method name="Stop"/>
    <method name="Seek"><arg type="x" direction="in"/></method>
    <method name="SetPosition"><arg type="o" direction="in"/><arg type="x" direction="in"/></method>
    <method name="OpenUri"><arg type="s" direction="in"/></method>
    <signal name="Seeked"><arg type="x"/></signal>
    <property name="PlaybackStatus" type="s" access="read"/>
    <property name="Rate" type="d" access="read"/>
    <property name="MinimumRate" type="d" access="read"/>
    <property name="MaximumRate" type="d" access="read"/>
    <property name="Metadata" type="a{sv}" access="read"/>
    <property name="Volume" type="d" access="read"/>
    <property name="Position" type="x" access="read"/>
    <property name="CanGoNext" type="b" access="read"/>
    <property name="CanGoPrevious" type="b" access="read"/>
    <property name="CanPause" type="b" access="read"/>
    <property name="CanPlay" type="b" access="read"/>
    <property name="CanSeek" type="b" access="read"/>
    <property name="CanControl" type="b" access="read"/>
  </interface>
</node>"#;

type Properties = BTreeMap<&'static str, glib::Variant>;

fn micros(v: &Value) -> i64 {
    n(v).min(i64::MAX as u64 / 1000) as i64 * 1000
}

fn track(ticket: u64) -> ObjectPath {
    ObjectPath::try_from(format!("{PATH}/track/{ticket}")).expect("numeric track path")
}

#[derive(Default)]
struct State {
    ticket: Option<u64>,
    position: i64,
    props: Properties,
}

#[derive(Default)]
pub(super) struct Media {
    endpoint: Rc<RefCell<Option<Endpoint>>>,
    state: Rc<RefCell<State>>,
    art_ticket: Option<u64>,
    art_uri: Option<String>,
    published_at: Option<Instant>,
}

struct Endpoint {
    connection: gio::DBusConnection,
    registrations: Vec<gio::RegistrationId>,
    owner: Option<gio::OwnerId>,
}

impl Drop for Endpoint {
    fn drop(&mut self) {
        if let Some(owner) = self.owner.take() {
            gio::bus_unown_name(owner);
        }
        for registration in self.registrations.drain(..) {
            let _ = self.connection.unregister_object(registration);
        }
    }
}

impl Media {
    pub fn new(bus: Bus) -> Self {
        let media = Self::default();
        let endpoint = Rc::downgrade(&media.endpoint);
        let state = media.state.clone();
        glib::spawn_future_local(async move {
            let install = async {
                let connection = gio::bus_get_future(gio::BusType::Session).await?;
                let mut result = Endpoint {
                    connection,
                    registrations: vec![],
                    owner: None,
                };
                let info = gio::DBusNodeInfo::for_xml(XML)?;
                let root = info
                    .lookup_interface("org.mpris.MediaPlayer2")
                    .expect("root interface");
                let player = info.lookup_interface(PLAYER).expect("player interface");
                result.registrations.push(
                    result
                        .connection
                        .register_object(PATH, &root)
                        .property(|_, _, _, _, name| match name {
                            "Identity" => "Shelfskip".to_variant(),
                            "DesktopEntry" => "com.sammykins.Shelfskip".to_variant(),
                            "SupportedUriSchemes" | "SupportedMimeTypes" => {
                                Vec::<String>::new().to_variant()
                            }
                            _ => false.to_variant(),
                        })
                        .method_call(|_, _, _, _, _, _, reply| reply.return_value(None))
                        .build()?,
                );
                let read = state.clone();
                result.registrations.push(
                    result
                        .connection
                        .register_object(PATH, &player)
                        .property(move |_, _, _, _, name| {
                            let read = read.borrow();
                            match name {
                                "Position" => read.position.to_variant(),
                                "PlaybackStatus" => read
                                    .props
                                    .get(name)
                                    .cloned()
                                    .unwrap_or_else(|| "Stopped".to_variant()),
                                "Metadata" => read
                                    .props
                                    .get(name)
                                    .cloned()
                                    .unwrap_or_else(|| Properties::new().to_variant()),
                                "Rate" | "MinimumRate" | "MaximumRate" | "Volume" => read
                                    .props
                                    .get(name)
                                    .cloned()
                                    .unwrap_or_else(|| 1.0f64.to_variant()),
                                "CanControl" => true.to_variant(),
                                _ => read
                                    .props
                                    .get(name)
                                    .cloned()
                                    .unwrap_or_else(|| false.to_variant()),
                            }
                        })
                        .method_call(move |_, _, _, _, method, args, reply| {
                            if method == "OpenUri" {
                                reply.return_dbus_error(
                                    "org.mpris.MediaPlayer2.Player.Error.NotSupported",
                                    "Open media in Shelfskip",
                                );
                                return;
                            }
                            if let Some(ticket) = state.borrow().ticket {
                                let mut command =
                                    json!({"ui":"system_media","ticket":ticket,"method":method});
                                match method {
                                    "Seek" => {
                                        command["offset"] = json!(args.get::<(i64,)>().map(|a| a.0))
                                    }
                                    "SetPosition" => {
                                        if let Some((id, position)) =
                                            args.get::<(ObjectPath, i64)>()
                                            && id == track(ticket)
                                        {
                                            command["position"] = json!(position);
                                        }
                                    }
                                    _ => {}
                                }
                                bus.send(command);
                            }
                            reply.return_value(None);
                        })
                        .build()?,
                );
                Ok::<_, glib::Error>(result)
            }
            .await;
            if let Some(endpoint) = endpoint.upgrade() {
                *endpoint.borrow_mut() = install.ok();
            }
        });
        media
    }

    pub fn command(&self, m: &Value, p: &player::Player, guest: bool, host: &RefCell<Host>) {
        if guest || p.replacing || m["ticket"] != p.ready["ticket"] || p.status.is_null() {
            return;
        }
        let ended = p.status["ended"] == true;
        let paused = p.status["paused"] == true;
        let duration = micros(&p.status["duration"]);
        let (name, value) = match s(&m["method"]) {
            "Play" if !ended && paused => ("pause", json!(false)),
            "Pause" if !ended && !paused => ("pause", json!(true)),
            "PlayPause" if !ended => ("pause", json!(!paused)),
            "Next" if p.status["has_next"] == true => ("next", Value::Null),
            method @ ("Seek" | "SetPosition")
                if !ended && duration > 0 && p.ready["item"]["kind"] != "Channel" =>
            {
                let position = if method == "Seek" {
                    let Some(offset) = m["offset"].as_i64() else {
                        return;
                    };
                    micros(&p.status["position"])
                        .saturating_add(offset)
                        .clamp(0, duration - 1)
                } else {
                    let Some(position) = m["position"]
                        .as_i64()
                        .filter(|v| (0..=duration).contains(v))
                    else {
                        return;
                    };
                    position.min(duration - 1)
                };
                ("seek", json!(position / 1000))
            }
            _ => return,
        };
        host.borrow_mut()
            .send(json!({"action":"control","ticket":m["ticket"],"name":name,"value":value}));
    }

    pub fn receive_art(&mut self, e: &Value) {
        if e["request"][0] == "system_media"
            && e["request"][1].as_u64() == self.art_ticket
            && let Some(path) = e["path"].as_str()
            && std::path::Path::new(path).is_absolute()
        {
            self.art_uri = Some(gio::File::for_path(path).uri().into());
        }
    }

    pub fn update(&mut self, p: &player::Player, guest: bool, host: &RefCell<Host>) {
        let ticket = p.ready["ticket"].as_u64().filter(|_| !p.status.is_null());
        let mut endpoint = self.endpoint.borrow_mut();
        let Some(endpoint) = endpoint.as_mut() else {
            return;
        };
        let mut state = self.state.borrow_mut();
        let Some(ticket) = ticket else {
            *state = State::default();
            self.art_ticket = None;
            self.art_uri = None;
            self.published_at = None;
            if let Some(owner) = endpoint.owner.take() {
                gio::bus_unown_name(owner);
            }
            return;
        };
        if state.ticket == Some(ticket)
            && self
                .published_at
                .is_some_and(|at| at.elapsed() < Duration::from_millis(100))
        {
            return;
        }
        self.published_at = Some(Instant::now());
        let item = &p.ready["item"];
        if self.art_ticket != Some(ticket) {
            self.art_ticket = Some(ticket);
            self.art_uri = None;
            let id = item["poster"].as_str().unwrap_or_else(|| s(&item["id"]));
            if !id.is_empty() {
                host.borrow_mut()
                    .send(json!({"action":"art","id":id,"request":["system_media",ticket]}));
            }
        }
        let mut metadata = Properties::from([
            ("mpris:trackid", track(ticket).to_variant()),
            ("xesam:title", title(item).to_variant()),
        ]);
        let duration = micros(&p.status["duration"]);
        if duration > 0 {
            metadata.insert("mpris:length", duration.to_variant());
        }
        if let Some(uri) = &self.art_uri {
            metadata.insert("mpris:artUrl", uri.to_variant());
        }
        let ended = p.status["ended"] == true;
        let paused = p.status["paused"] == true;
        let props = Properties::from([
            (
                "PlaybackStatus",
                if ended {
                    "Stopped"
                } else if paused {
                    "Paused"
                } else {
                    "Playing"
                }
                .to_variant(),
            ),
            ("Metadata", metadata.to_variant()),
            (
                "Rate",
                p.status["speed"].as_f64().unwrap_or(1.).to_variant(),
            ),
            ("MinimumRate", 0.25f64.to_variant()),
            ("MaximumRate", 4.0f64.to_variant()),
            (
                "Volume",
                (p.status["volume"].as_f64().unwrap_or(100.) / 100.).to_variant(),
            ),
            (
                "CanGoNext",
                (!guest && p.status["has_next"] == true).to_variant(),
            ),
            ("CanPlay", (!guest && !ended).to_variant()),
            ("CanPause", (!guest && !ended).to_variant()),
            (
                "CanSeek",
                (!guest && !ended && item["kind"] != "Channel" && duration > 0).to_variant(),
            ),
        ]);
        let changed: Properties = props
            .iter()
            .filter(|(k, v)| state.props.get(*k) != Some(*v))
            .map(|(k, v)| (*k, v.clone()))
            .collect();
        let position = micros(&p.status["position"]);
        // Status arrives periodically. A large jump, including an in-app seek,
        // tells controllers to reset the clock they interpolate between samples.
        let seeked = state.ticket == Some(ticket) && (position - state.position).abs() > 1_500_000;
        *state = State {
            ticket: Some(ticket),
            position,
            props,
        };
        if endpoint.owner.is_none() {
            endpoint.owner = Some(gio::bus_own_name_on_connection(
                &endpoint.connection,
                NAME,
                gio::BusNameOwnerFlags::NONE,
                |_, _| {},
                |_, _| {},
            ));
        } else {
            if !changed.is_empty() {
                let _ = endpoint.connection.emit_signal(
                    None,
                    PATH,
                    "org.freedesktop.DBus.Properties",
                    "PropertiesChanged",
                    Some(&(PLAYER, changed, Vec::<String>::new()).to_variant()),
                );
            }
            if seeked {
                let _ = endpoint.connection.emit_signal(
                    None,
                    PATH,
                    PLAYER,
                    "Seeked",
                    Some(&(position,).to_variant()),
                );
            }
        }
    }
}
