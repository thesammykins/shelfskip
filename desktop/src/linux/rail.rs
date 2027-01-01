use super::*;
use gtk::{
    graphene::{Point, Rect},
    gsk,
    subclass::prelude::*,
};

// Keep the native scroller (or video texture) and its input handling intact.
// Transport controls are siblings, never part of the sampled node.
#[derive(Default)]
pub struct Shelf {
    bars: [glib::WeakRef<gtk::Box>; 2],
}

#[glib::object_subclass]
impl ObjectSubclass for Shelf {
    const NAME: &'static str = "ShelfskipShelf";
    type Type = Rail;
    type ParentType = gtk::Box;
}
impl ObjectImpl for Shelf {}
impl BoxImpl for Shelf {}
impl WidgetImpl for Shelf {
    fn snapshot(&self, dest: &gtk::Snapshot) {
        let view = self.obj();
        let Some(child) = view.first_child() else {
            return;
        };
        let width = view.width() as f32;
        let height = view.height() as f32;
        let (horizontal, ends) = if let Some(sc) = child.downcast_ref::<gtk::ScrolledWindow>() {
            let horizontal = sc.vscrollbar_policy() == gtk::PolicyType::Never;
            let a = if horizontal {
                sc.hadjustment()
            } else {
                sc.vadjustment()
            };
            (
                horizontal,
                [a.value() - a.lower(), a.upper() - a.value() - a.page_size()]
                    .map(|more| (more as f32).clamp(0., 36.)),
            )
        } else {
            let mut ends = self.bars.each_ref().map(|bar| {
                bar.upgrade()
                    .filter(|bar| bar.is_visible())
                    .and_then(|bar| bar.compute_bounds(&*view))
                    .map_or(0., |bounds| bounds.height())
            });
            // With subtitles the transport already sits outside the picture.
            if child.margin_bottom() > 0 {
                ends[1] = 0.;
            }
            (false, ends)
        };
        if ends.iter().all(|extent| *extent <= 1.) || solid(&view) {
            return self.parent_snapshot(dest);
        }
        let src = gtk::Snapshot::new();
        self.parent_snapshot(&src);
        let Some(node) = src.to_node() else { return };
        dest.append_node(&node);
        let focus = view
            .root()
            .and_downcast::<gtk::Window>()
            .filter(|w| w.gets_focus_visible())
            .and_then(|w| gtk::prelude::GtkWindowExt::focus(&w))
            .filter(|w| w.is_ancestor(&*view))
            .and_then(|w| w.compute_bounds(&*view));
        let length = if horizontal { width } else { height };
        for (i, extent) in ends.into_iter().enumerate() {
            let extent = extent.min(length * 0.5);
            if extent <= 1. {
                continue;
            }
            let (inside, sign) = if i == 0 {
                (extent, -1.)
            } else {
                (length - extent, 1.)
            };
            let video = child.is::<gtk::Picture>();
            let depth = extent.min(36.);
            let start = if i == 0 { inside - depth } else { inside };
            let bounds = if horizontal {
                Rect::new(start, 0., depth, height)
            } else {
                Rect::new(0., start, width, depth)
            };
            if focus.is_some_and(|rect| bounds.intersection(&rect).is_some()) {
                continue;
            }
            let point = |v| {
                if horizontal {
                    Point::new(v, 0.)
                } else {
                    Point::new(0., v)
                }
            };
            // GSK has fixed radii. Crossfade 0 → 6 → 12 on scrollers. For
            // moving video, only filter the transition, in one pass.
            let bands = if video { 1 } else { 2 };
            for band in 0..bands {
                let radius = 12. * (band + 1) as f32 / bands as f32;
                let stops = std::array::from_fn::<_, 9, _>(|j| {
                    let t = j as f32 / 8.;
                    let a = (bands as f32 * t * t * (3. - 2. * t) - band as f32).clamp(0., 1.);
                    gsk::ColorStop::new(t, gdk::RGBA::new(0., 0., 0., a))
                });
                dest.push_mask(gsk::MaskMode::Alpha);
                dest.append_linear_gradient(
                    &bounds,
                    &point(inside),
                    &point(inside + sign * depth),
                    &stops,
                );
                dest.pop();
                dest.push_blur(radius.into());
                let pad = 2. * radius;
                dest.push_clip(&Rect::new(
                    bounds.x() - pad,
                    bounds.y() - pad,
                    bounds.width() + 2. * pad,
                    bounds.height() + 2. * pad,
                ));
                dest.append_node(&node);
                dest.pop();
                dest.pop();
                if !video {
                    dest.append_color(&gdk::RGBA::new(0.14, 0.14, 0.14, 0.32), &bounds);
                }
                dest.pop();
                if video {
                    let y = if i == 0 { 0. } else { inside };
                    dest.append_linear_gradient(
                        &Rect::new(0., y, width, extent),
                        &point(inside),
                        &point(inside + sign * depth),
                        &stops,
                    );
                }
            }
        }
    }
}
glib::wrapper! {
    pub struct Rail(ObjectSubclass<Shelf>) @extends gtk::Box, gtk::Widget,
        @implements gtk::Accessible, gtk::Buildable, gtk::ConstraintTarget, gtk::Orientable;
}

fn solid(view: &Rail) -> bool {
    adw::StyleManager::for_display(&view.display()).is_high_contrast()
        || !view.settings().is_gtk_enable_animations()
}

impl Rail {
    pub fn scroll(sc: &gtk::ScrolledWindow) -> Self {
        let rail: Self = glib::Object::new();
        rail.set_orientation(gtk::Orientation::Vertical);
        rail.append(sc);
        rail
    }

    pub fn video(picture: &gtk::Picture, top: Option<&gtk::Box>, bottom: &gtk::Box) -> Self {
        let rail: Self = glib::Object::new();
        rail.append(picture);
        let refresh = glib::clone!(
            #[weak]
            rail,
            move || {
                for bar in rail.imp().bars.iter().filter_map(glib::WeakRef::upgrade) {
                    if solid(&rail) {
                        bar.add_css_class("opaque-transport");
                    } else {
                        bar.remove_css_class("opaque-transport");
                    }
                }
                rail.queue_draw();
            }
        );
        for (slot, bar) in rail.imp().bars.iter().zip([top, Some(bottom)]) {
            let Some(bar) = bar else { continue };
            slot.set(Some(bar));
            let weak = rail.downgrade();
            bar.connect_visible_notify(move |_| {
                if let Some(rail) = weak.upgrade() {
                    rail.queue_draw();
                }
            });
        }
        refresh();
        let settings = rail.settings();
        let style = adw::StyleManager::for_display(&rail.display());
        let update = refresh.clone();
        let motion = settings.connect_gtk_enable_animations_notify(move |_| update());
        let contrast = style.connect_high_contrast_notify(move |_| refresh());
        rail.add_weak_ref_notify_local(move || {
            settings.disconnect(motion);
            style.disconnect(contrast);
        });
        rail
    }
}
