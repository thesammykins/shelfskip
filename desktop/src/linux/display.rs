//! Reads how bright each Wayland output can go. GTK doesn't report this, so a
//! second connection asks the compositor and listens for changes.
use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, Mutex},
};
use wayland_client::{
    Connection, Dispatch, EventQueue, Proxy, QueueHandle,
    protocol::{wl_output, wl_registry},
};
use wayland_protocols::wp::color_management::v1::client::{
    wp_color_management_output_v1 as managed, wp_color_manager_v1 as manager,
    wp_image_description_info_v1 as info, wp_image_description_v1 as description,
};

/// The white that BT.2100 PQ video, mpv and GTK all agree on.
const WHITE: f64 = 203.;

type Peaks = Arc<Mutex<HashMap<String, u32>>>;

#[derive(Default)]
struct Output {
    name: String,
    white: f64,
    brightest: f64,
}

#[derive(Default)]
struct State {
    manager: Option<manager::WpColorManagerV1>,
    support: HashSet<&'static str>,
    outputs: HashMap<u32, (wl_output::WlOutput, Output)>,
    peaks: Peaks,
}

/// Peaks in nits by connector name, for outputs with room above SDR white.
/// The map stays empty on X11 and where the desktop doesn't manage colour.
pub(super) fn watch() -> Peaks {
    let mut state = State::default();
    let peaks = state.peaks.clone();
    let _ = std::thread::Builder::new()
        .name("display".into())
        .spawn(move || {
            let Ok(connection) = Connection::connect_to_env() else {
                return;
            };
            let mut queue: EventQueue<State> = connection.new_event_queue();
            let _ = connection.display().get_registry(&queue.handle(), ());
            while queue.blocking_dispatch(&mut state).is_ok() {}
            state.peaks.lock().unwrap().clear();
        });
    peaks
}

impl State {
    fn follow(&self, id: u32, queue: &QueueHandle<Self>) {
        if let (Some(manager), Some((output, _))) = (&self.manager, self.outputs.get(&id)) {
            let managed = manager.get_output(output, queue, id);
            managed.get_image_description(queue, id);
        }
    }

    fn publish(&self) {
        // Without all of these GTK turns HDR back into SDR and cuts off highlights.
        if self.support.len() < NEEDED {
            return;
        }
        *self.peaks.lock().unwrap() = self
            .outputs
            .values()
            .map(|(_, output)| output)
            // A small margin over white is an SDR display, not headroom.
            .filter(|o| o.white > 0. && o.brightest > o.white * 1.5)
            .map(|o| (o.name.clone(), (WHITE * o.brightest / o.white) as u32))
            .collect();
    }
}

impl Dispatch<wl_registry::WlRegistry, ()> for State {
    fn event(
        state: &mut Self,
        registry: &wl_registry::WlRegistry,
        event: wl_registry::Event,
        _: &(),
        _: &Connection,
        queue: &QueueHandle<Self>,
    ) {
        match event {
            wl_registry::Event::Global {
                name,
                interface,
                version,
            } => {
                if interface == wl_output::WlOutput::interface().name && version >= 4 {
                    let output = registry.bind(name, 4, queue, name);
                    state.outputs.insert(name, (output, Output::default()));
                    state.follow(name, queue);
                } else if interface == manager::WpColorManagerV1::interface().name {
                    state.manager = Some(registry.bind(name, 1, queue, ()));
                    for id in state.outputs.keys() {
                        state.follow(*id, queue);
                    }
                }
            }
            wl_registry::Event::GlobalRemove { name } => {
                if state.outputs.remove(&name).is_some() {
                    state.publish();
                }
            }
            _ => {}
        }
    }
}

impl Dispatch<wl_output::WlOutput, u32> for State {
    fn event(
        state: &mut Self,
        _: &wl_output::WlOutput,
        event: wl_output::Event,
        id: &u32,
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        if let wl_output::Event::Name { name } = event
            && let Some((_, output)) = state.outputs.get_mut(id)
        {
            output.name = name;
            state.publish();
        }
    }
}

impl Dispatch<managed::WpColorManagementOutputV1, u32> for State {
    fn event(
        _: &mut Self,
        output: &managed::WpColorManagementOutputV1,
        event: managed::Event,
        id: &u32,
        _: &Connection,
        queue: &QueueHandle<Self>,
    ) {
        if let managed::Event::ImageDescriptionChanged = event {
            output.get_image_description(queue, *id);
        }
    }
}

impl Dispatch<description::WpImageDescriptionV1, u32> for State {
    fn event(
        _: &mut Self,
        description: &description::WpImageDescriptionV1,
        event: description::Event,
        id: &u32,
        _: &Connection,
        queue: &QueueHandle<Self>,
    ) {
        match event {
            description::Event::Ready { .. } => {
                description.get_information(queue, *id);
                description.destroy();
            }
            description::Event::Failed { .. } => description.destroy(),
            _ => {}
        }
    }
}

impl Dispatch<info::WpImageDescriptionInfoV1, u32> for State {
    fn event(
        state: &mut Self,
        _: &info::WpImageDescriptionInfoV1,
        event: info::Event,
        id: &u32,
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        let Some((_, output)) = state.outputs.get_mut(id) else {
            return;
        };
        match event {
            info::Event::Luminances {
                max_lum,
                reference_lum,
                ..
            } => {
                output.white = reference_lum.into();
                output.brightest = max_lum.into();
            }
            // Sent after the general range, and closer to the real panel.
            info::Event::TargetLuminance { max_lum, .. } => output.brightest = max_lum.into(),
            info::Event::Done => state.publish(),
            _ => {}
        }
    }
}

const NEEDED: usize = 6;

impl Dispatch<manager::WpColorManagerV1, ()> for State {
    fn event(
        state: &mut Self,
        _: &manager::WpColorManagerV1,
        event: manager::Event,
        _: &(),
        _: &Connection,
        _: &QueueHandle<Self>,
    ) {
        use manager::{Event::*, Feature, Primaries, RenderIntent, TransferFunction};
        use wayland_client::WEnum::Value;
        let support = match event {
            SupportedFeature {
                feature: Value(Feature::Parametric),
            } => "parametric",
            SupportedIntent {
                render_intent: Value(RenderIntent::Perceptual),
            } => "perceptual",
            SupportedPrimariesNamed {
                primaries: Value(Primaries::Srgb),
            } => "sRGB",
            SupportedPrimariesNamed {
                primaries: Value(Primaries::Bt2020),
            } => "BT.2020",
            SupportedTfNamed {
                tf: Value(TransferFunction::Srgb),
            } => "sRGB curve",
            SupportedTfNamed {
                tf: Value(TransferFunction::St2084Pq),
            } => "PQ",
            _ => return,
        };
        state.support.insert(support);
    }
}
