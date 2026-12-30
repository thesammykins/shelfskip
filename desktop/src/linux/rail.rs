use super::*;
use gtk::{
    graphene::{Point, Rect},
    gsk,
    subclass::prelude::*,
};

// Sample the scrolled content once. Only the clipped end strips need a
// second pass; the native scroller still owns all pointer and focus input.
#[derive(Default)]
pub struct Shelf;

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
        let Some(sc) = view.first_child().and_downcast::<gtk::ScrolledWindow>() else {
            return;
        };
        let pos = sc.hadjustment();
        let left = pos.value() - pos.lower();
        let right = pos.upper() - pos.value() - pos.page_size();
        if left <= 1. && right <= 1. {
            return self.parent_snapshot(dest);
        }
        let src = gtk::Snapshot::new();
        self.parent_snapshot(&src);
        let Some(node) = src.to_node() else { return };
        dest.append_node(&node);
        let width = view.width() as f32;
        let height = view.height() as f32;
        for (more, x, sign) in [(left, 0., 1.), (right, width, -1.)] {
            if more <= 1. {
                continue;
            }
            let edge = x + sign * (more as f32).min(52.);
            let bounds = Rect::new(x.min(edge), 0., (edge - x).abs(), height);
            dest.push_mask(gsk::MaskMode::Alpha);
            dest.append_linear_gradient(
                &bounds,
                &Point::new(x, 0.),
                &Point::new(edge, 0.),
                &[
                    gsk::ColorStop::new(0., gdk::RGBA::BLACK),
                    gsk::ColorStop::new(1., gdk::RGBA::TRANSPARENT),
                ],
            );
            dest.pop();
            dest.push_blur(6.);
            dest.push_clip(&Rect::new(
                bounds.x() - 14.,
                0.,
                bounds.width() + 28.,
                height,
            ));
            dest.append_node(&node);
            dest.pop();
            dest.pop();
            dest.append_color(&gdk::RGBA::new(0.14, 0.14, 0.14, 0.36), &bounds);
            dest.pop();
        }
    }
}
glib::wrapper! {
    pub struct Rail(ObjectSubclass<Shelf>) @extends gtk::Box, gtk::Widget,
        @implements gtk::Accessible, gtk::Buildable, gtk::ConstraintTarget, gtk::Orientable;
}
