use super::*;

const UNKNOWN: &str = "Unknown";

impl Player {
    pub(super) fn show_stats(&self, ui: &Ui, video: Rect, holes: &mut Vec<Rect>) {
        let info = &self.state["video"];
        if !self.stats || self.overlay || info.is_null() {
            return;
        }
        // Keep all six groups on screen, even at the minimum window size with
        // the controls visible. A menu or hold indicator always takes priority.
        let compact = video.width() < 674. || video.height() < 368.;
        let scale = (video.width() / 1800.)
            .min(video.height() / 400.)
            .clamp(1., 1.5);
        let (margin, gap, line, font) = if compact {
            (8., 12., 17., 12.)
        } else {
            (16. * scale, 24. * scale, 19. * scale, 14. * scale)
        };
        let first = if compact { 7. } else { 10. };
        let second = if compact { 5. } else { 6. };
        let width = (video.width() - 2. * margin).min(706. * scale);
        let height = (first + second) * line + 3. * margin;
        let rect = Rect::from_min_size(video.min + Vec2::splat(margin), vec2(width, height));
        if holes.iter().any(|other| other.intersects(rect)) {
            return;
        }
        let field = |key: &str| {
            info[key]
                .as_str()
                .filter(|v| !v.is_empty())
                .unwrap_or(UNKNOWN)
        };
        let size = |key: &str| match array(&info[key]) {
            [w, h] => format!("{w}×{h}"),
            _ => UNKNOWN.to_owned(),
        };
        let reading = |key: &str, unit: &str, divisor: f64, decimals: usize| {
            info[key].as_f64().map_or_else(
                || UNKNOWN.to_owned(),
                |v| format!("{:.*}{unit}", decimals, v / divisor),
            )
        };
        // Name the decoded stream's format, then what the renderer is drawing for
        // this display. The display can change while a video plays.
        let source = match (info["dolby_vision_profile"].as_u64(), field("transfer")) {
            (Some(profile), _) => format!("Dolby Vision {profile}"),
            (None, "pq") => "HDR10".into(),
            (None, "hlg") => "HLG".into(),
            (None, transfer) if info["hdr_in"] == false => format!("SDR {transfer}"),
            (None, transfer) => transfer.to_owned(),
        };
        let output = match info["hdr_out"].as_bool() {
            Some(true) => format!("HDR {}", field("target_transfer")),
            Some(false) if info["hdr_in"] == true => "SDR, tone mapped".into(),
            Some(false) => format!("SDR {}", field("target_transfer")),
            None => field("target_transfer").to_owned(),
        };
        let mut picture = vec![("Source", size("selected")), ("Rendered", size("picture"))];
        if !compact {
            picture.extend([("Decoded", size("decoded")), ("Filtered", size("filtered"))]);
        }
        picture.extend([
            ("Codec", field("codec").to_ascii_uppercase()),
            ("FPS", reading("fps", "", 1., 2)),
            ("Bitrate", reading("video_bps", " Mbps", 1e6, 2)),
            (
                "Decoder",
                match field("hwdec") {
                    "no" => "Software",
                    decoder => decoder,
                }
                .to_owned(),
            ),
        ]);
        if !compact {
            picture.push(("Aspect", reading("aspect", ":1", 1., 2)));
        }
        // An accepted preference is not proof that its passes ran on this frame.
        let state = field("shader_state");
        let shader = match state {
            "active" => self.shader().0,
            "off" => "Off",
            "waiting" => "Waiting",
            "not_needed" => "Not needed",
            "failed" => "Failed",
            "unsupported" => "Unavailable",
            _ => "Unverified",
        };
        let player = field("player").split('-').next().unwrap_or(UNKNOWN);
        let mut app = vec![
            ("Player", player.to_owned()),
            ("Method", field("play_method").to_owned()),
            ("Shader", shader.to_owned()),
        ];
        if state == "active" {
            if let Some(preset) = self.requested_shader().and_then(|s| s.anime4k_label()) {
                app.push(("Active preset", preset.to_owned()));
            }
            if (!compact || app.len() < 4) && number(&info["shader_passes"]) > 0 {
                app.push(("Passes", reading("shader_passes", "", 1., 0)));
            }
        }
        let groups = [
            ("Video", picture),
            (
                "Audio",
                vec![
                    ("Codec", field("audio_codec").to_ascii_uppercase()),
                    ("Sample rate", reading("sample_rate", " kHz", 1e3, 1)),
                    ("Channels", field("channels").to_owned()),
                    ("Bitrate", reading("audio_bps", " kbps", 1e3, 0)),
                    ("Output", field("audio_output").to_ascii_uppercase()),
                ],
            ),
            (
                "Color",
                vec![
                    ("Pixel format", field("pixel_format").to_owned()),
                    ("HW format", field("hw_format").to_owned()),
                    ("Matrix", field("matrix").to_owned()),
                    ("Primaries", field("primaries").to_owned()),
                    ("Source", source),
                    ("Output", output),
                ],
            ),
            (
                "Performance",
                vec![
                    ("Render FPS", reading("render_fps", "", 1., 2)),
                    ("Display FPS", reading("display_fps", "", 1., 2)),
                    ("A/V sync", reading("av_sync_ms", " ms", 1., 1)),
                    ("Dropped", reading("dropped", "", 1., 0)),
                ],
            ),
            (
                "Buffer",
                vec![
                    ("Duration", reading("buffer_seconds", " s", 1., 1)),
                    ("Used", reading("buffer_bytes", " MB", 1e6, 1)),
                    ("Limit", reading("buffer_limit", " MB", 1e6, 0)),
                    ("Speed", reading("speed_bps", " MB/s", 1e6, 2)),
                ],
            ),
            ("App", app),
        ];
        let painter = ui.painter();
        painter.rect_filled(rect, 8, FILM);
        holes.push(rect);
        let col = (width - 2. * (margin + gap)) / 3.;
        for (i, (title, rows)) in groups.into_iter().enumerate() {
            let x = rect.left() + margin + (i % 3) as f32 * (col + gap);
            let y = rect.top() + margin + if i < 3 { 0. } else { first * line + margin };
            style::read_line(
                ui,
                bounds(x, y, col, line),
                title,
                heading(font + 2.),
                WHITE,
            );
            for (j, (label, value)) in rows.into_iter().enumerate() {
                let row = bounds(x, y + (j + 1) as f32 * line, col, line);
                let font = FontId::proportional(font);
                painted_label(
                    ui,
                    ("playback-stat", title, label),
                    row,
                    &format!("{label}: {value}"),
                );
                let label = painter.text(
                    row.left_center(),
                    Align2::LEFT_CENTER,
                    label,
                    font.clone(),
                    subtle(ui),
                );
                let mut job = epaint::text::LayoutJob::simple_singleline(value, font, WHITE);
                job.wrap.max_width = (row.right() - label.right() - 4.).max(1.);
                job.wrap.max_rows = 1;
                let value = painter.layout_job(job);
                let origin = row.right_center() - vec2(value.size().x, value.size().y * 0.5);
                painter.galley(origin, value, WHITE);
            }
        }
    }
}
