//! Draw only over the portion of the egui framebuffer that meets an edge.
//! The decoder owns a different HWND. Never read the desktop or video back.
use eframe::{
    egui::*,
    egui_glow::CallbackFn,
    glow::{self, HasContext},
};
use std::{cell::Cell, sync::Arc};
use windows::UI::ViewManagement::{AccessibilitySettings, UISettings};

const VERTEX: &str = "#version 330 core
out vec2 uv;
void main() {
    uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
}";

const FRAGMENT: &str = "#version 330 core
in vec2 uv;
out vec4 color;
uniform sampler2D source;
uniform vec2 direction;
uniform vec3 tint;
uniform float scale;
void main() {
    vec2 size = vec2(textureSize(source, 0)) / scale;
    vec2 halfSize = size * 0.5;
    vec2 inside = halfSize - abs((uv - 0.5) * size);
    float t = dot(uv - 0.5, direction) + 0.5;
    bool panel = direction == vec2(0.0);
    if (panel) {
        float depth = min(36.0, min(halfSize.x, halfSize.y));
        float radius = min(depth, 9.0);
        vec2 q = radius - inside;
        float distance = radius - length(max(q, 0.0)) - min(max(q.x, q.y), 0.0);
        if (distance <= 0.0) discard;
        t = distance / depth;
    }
    float amount = smoothstep(0.0, 1.0, t);
    vec2 radius = 12.0 * amount / size;
    vec3 sum = texture(source, uv).rgb;
    // Paired taps keep the centroid fixed as the radius changes.
    for (int i = 0; i < 6; ++i) {
        float angle = float(i) * 2.4;
        vec2 offset = vec2(cos(angle), sin(angle)) * sqrt((float(i) + 0.5) / 6.0) * radius;
        sum += texture(source, uv + offset).rgb + texture(source, uv - offset).rgb;
    }
    color = vec4(mix(sum / 13.0, tint, amount * (panel ? 0.8 : 0.56)), 1.0);
}";

#[derive(Clone, Copy)]
struct Blur {
    program: glow::Program,
    source: glow::Texture,
    array: glow::VertexArray,
}

// eframe paints the root window and runs on_exit on the GL owner thread.
thread_local! {
    static BLUR: Cell<Option<Blur>> = const { Cell::new(None) };
    static ENABLED: Cell<Option<bool>> = const { Cell::new(None) };
}

pub fn settings_changed() {
    ENABLED.set(None);
}

pub fn enabled() -> bool {
    ENABLED.get().unwrap_or_else(|| {
        let effects = UISettings::new()
            .and_then(|s| s.AdvancedEffectsEnabled())
            .unwrap_or(true);
        let contrast = AccessibilitySettings::new()
            .and_then(|s| s.HighContrast())
            .unwrap_or(false);
        let enabled = effects && !contrast && BLUR.get().is_some();
        ENABLED.set(Some(enabled));
        enabled
    })
}

pub fn install(gl: &glow::Context) {
    // SAFETY: the root GL context is current during creation. A driver without
    // the required shader support keeps the opaque native surfaces.
    unsafe {
        let Ok(program) = gl.create_program() else {
            return;
        };
        for (kind, source) in [
            (glow::VERTEX_SHADER, VERTEX),
            (glow::FRAGMENT_SHADER, FRAGMENT),
        ] {
            let Ok(shader) = gl.create_shader(kind) else {
                gl.delete_program(program);
                return;
            };
            gl.shader_source(shader, source);
            gl.compile_shader(shader);
            gl.attach_shader(program, shader);
            gl.delete_shader(shader);
        }
        gl.link_program(program);
        if !gl.get_program_link_status(program) {
            eprintln!(
                "Edge blur unavailable: {}",
                gl.get_program_info_log(program)
            );
            gl.delete_program(program);
            return;
        }
        let Ok(array) = gl.create_vertex_array() else {
            gl.delete_program(program);
            return;
        };
        let Ok(source) = gl.create_texture() else {
            gl.delete_vertex_array(array);
            gl.delete_program(program);
            return;
        };
        gl.bind_texture(glow::TEXTURE_2D, Some(source));
        for param in [glow::TEXTURE_MIN_FILTER, glow::TEXTURE_MAG_FILTER] {
            gl.tex_parameter_i32(glow::TEXTURE_2D, param, glow::LINEAR as i32);
        }
        for param in [glow::TEXTURE_WRAP_S, glow::TEXTURE_WRAP_T] {
            gl.tex_parameter_i32(glow::TEXTURE_2D, param, glow::CLAMP_TO_EDGE as i32);
        }
        gl.bind_texture(glow::TEXTURE_2D, None);
        BLUR.set(Some(Blur {
            program,
            source,
            array,
        }));
    }
}

pub fn destroy(gl: &glow::Context) {
    if let Some(blur) = BLUR.take() {
        // SAFETY: the renderer has finished painting; its context is still current.
        unsafe {
            gl.delete_program(blur.program);
            gl.delete_texture(blur.source);
            gl.delete_vertex_array(blur.array);
        }
    }
}

fn paint(painter: &Painter, rect: Rect, direction: Vec2, tint: Color32) {
    let rect = rect
        .intersect(painter.clip_rect())
        .intersect(painter.ctx().screen_rect());
    if rect.width().min(rect.height()) < 1. || !enabled() {
        return;
    }
    let callback = CallbackFn::new(move |info, renderer| {
        let Some(blur) = BLUR.get() else { return };
        let v = info.viewport_in_pixels();
        let gl = renderer.gl();
        // SAFETY: egui_glow sets this viewport and scissor immediately before
        // the callback and restores its program, texture unit and VAO after it.
        unsafe {
            gl.use_program(Some(blur.program));
            gl.bind_vertex_array(Some(blur.array));
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, Some(blur.source));
            gl.copy_tex_image_2d(
                glow::TEXTURE_2D,
                0,
                glow::RGBA8,
                v.left_px,
                v.from_bottom_px,
                v.width_px,
                v.height_px,
                0,
            );
            let uniform = |name| gl.get_uniform_location(blur.program, name);
            gl.uniform_1_f32(uniform("scale").as_ref(), info.pixels_per_point);
            gl.uniform_2_f32(uniform("direction").as_ref(), direction.x, direction.y);
            let [r, g, b, _] = tint.to_normalized_gamma_f32();
            gl.uniform_3_f32(uniform("tint").as_ref(), r, g, b);
            gl.draw_arrays(glow::TRIANGLES, 0, 3);
            gl.bind_texture(glow::TEXTURE_2D, None);
        }
    });
    painter.add(PaintCallback {
        rect,
        callback: Arc::new(callback),
    });
}

pub fn strip(ui: &Ui, mut r: Rect, axis: usize, end: bool) {
    let depth = 36_f32.min(r.size()[axis] / 2.);
    if end {
        r.min[axis] = r.max[axis] - depth;
    } else {
        r.max[axis] = r.min[axis] + depth;
    }
    if ui
        .memory(|m| m.focused())
        .and_then(|id| ui.ctx().read_response(id))
        .is_some_and(|response| response.rect.intersects(r))
    {
        return;
    }
    let mut direction = if axis == 0 { Vec2::X } else { -Vec2::Y };
    if !end {
        direction = -direction;
    }
    paint(ui.painter(), r, direction, ui.visuals().panel_fill);
}

pub fn scroll<T>(ui: &Ui, scroll: &scroll_area::ScrollAreaOutput<T>, axis: usize) {
    // ScrollArea extends its clip by this margin to accommodate focus rings.
    // Start at the actual clip, or a thin sharp line survives past the blur.
    let mut r = scroll.inner_rect;
    r.min[axis] -= ui.visuals().clip_rect_margin;
    r.max[axis] += ui.visuals().clip_rect_margin;
    let r = r.intersect(ui.clip_rect());
    let offset = scroll.state.offset[axis];
    if offset > 1. {
        strip(ui, r, axis, false);
    }
    if scroll.content_size[axis] - scroll.inner_rect.size()[axis] - offset > 1. {
        strip(ui, r, axis, true);
    }
}

pub fn popovers(ctx: &Context) {
    if !enabled() {
        return;
    }
    let panels = ctx.memory(|m| {
        m.layer_ids()
            .filter(|layer| {
                matches!(layer.order, Order::Foreground | Order::Middle)
                    && m.areas().is_visible(layer)
            })
            .filter_map(|layer| m.area_rect(layer.id))
            .collect::<Vec<_>>()
    });
    let painter = ctx.layer_painter(LayerId::background());
    for panel in panels {
        paint(&painter, panel, Vec2::ZERO, ctx.style().visuals.panel_fill);
    }
}
