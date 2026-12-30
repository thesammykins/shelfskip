import SwiftUI

struct Preferences: View {
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout

    var body: some View {
        @Bindable var host = host
        VStack(alignment: .leading, spacing: 26) {
            Text("Settings").font(.cue(30, .bold))
            LibraryDefaults()
            VStack(alignment: .leading, spacing: 14) {
                Text("Playback").font(.cue(21, .bold))
                Toggle("Audio passthrough", isOn: $host.passthrough)
                    .help("A receiver decoding passthrough audio may ignore player volume and mute.")
                Stepper("Hold Q, W or U for \(host.holdSeconds) s", value: $host.holdSeconds, in: 1...5)
            }
            VStack(alignment: .leading, spacing: 14) {
                Text("Appearance").font(.cue(21, .bold))
                Picker("Theme", selection: $host.appearance) {
                    ForEach(["Dark", "Light", "System"], id: \.self) { Text($0) }
                }.pickerStyle(.segmented)
                Picker("Library view", selection: $host.list) {
                    Text("Artwork").tag(false)
                    Text("List").tag(true)
                }.pickerStyle(.segmented)
            }
            DisclosureGroup { KeyboardShortcuts().padding(.top, 12) } label: {
                Text("Keyboard shortcuts").font(.cue(21, .bold))
            }
        }.controlSize(.large).frame(maxWidth: 620, alignment: .leading).padding(.horizontal, layout.inset)
    }
}

struct LibraryDefaults: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var library = ""
    private let languages = ["eng", "fra", "deu", "ita", "spa", "por", "nld", "swe", "dan", "nor", "fin", "pol", "ukr", "rus", "ara", "hin", "tha", "zho", "jpn", "kor"]

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if let libraries = viewer.catalog.home?.sourceLibraries ?? viewer.catalog.home?.libraries, !libraries.isEmpty {
                if !viewer.player.active { Text("Library defaults").font(.cue(21, .bold)) }
                Picker("Library", selection: $library) {
                    ForEach(libraries) { source in
                        Text(viewer.paired ? source.title + " · " + viewer.provider(for: source.id) : source.title).tag(source.id)
                    }
                }.onChange(of: libraries.map(\.id), initial: true) { _, ids in
                    let target = viewer.player.item?.library ?? viewer.profileLibrary
                    library = target.flatMap { ids.contains($0) ? $0 : nil } ?? ids[0]
                }.onChange(of: library) {
                    if viewer.profileLibrary != library { viewer.profile = nil }
                    viewer.profileLibrary = library
                    host.send("profile", ["library": library])
                }
                if viewer.profile != nil {
                    ShaderPicker(choice: preference("shader"))
                    language("Audio", field: "audio")
                    language("Subtitles", field: "subtitles")
                    Button("Restore library defaults") {
                        let profile: Message = ["shader": "Off", "audio": NSNull(), "subtitles": "Auto"]
                        viewer.saveProfile(profile, for: library)
                    }
                } else {
                    ForEach(0..<3, id: \.self) { _ in Placeholder().frame(height: 28) }
                }
            } else if viewer.catalog.refreshing {
                ForEach(0..<4, id: \.self) { _ in Placeholder().frame(height: 28) }
            } else {
                Text("No libraries available").foregroundStyle(.secondary)
            }
        }.animation(reduced ? nil : .easeInOut(duration: 0.25), value: viewer.profile != nil)
    }

    private func language(_ title: String, field: String) -> some View {
        Picker(title, selection: preference(field)) {
            Text("Automatic").tag("Auto")
            if field == "subtitles" { Text("Off").tag("Off") }
            ForEach(languages, id: \.self) { code in
                Text(Locale.current.localizedString(forLanguageCode: code) ?? code).tag(code)
            }
            Text("Português (Brasil)").tag("pt-BR")
        }
    }

    private func preference(_ field: String) -> Binding<String> {
        Binding(get: {
            let value = viewer.profile?[field]
            return value as? String ?? (value as? Message)?["Language"] as? String ?? "Auto"
        }, set: { choice in
            guard library == viewer.profileLibrary, var profile = viewer.profile else { return }
            if field == "audio" && choice == "Auto" { profile[field] = NSNull() }
            else if field == "subtitles" && !["Off", "Auto"].contains(choice) { profile[field] = ["Language": choice] }
            else { profile[field] = choice }
            viewer.saveProfile(profile, for: library)
        })
    }
}

struct ShaderPicker: View {
    @Binding var choice: String
    var playback = false

    var body: some View {
        let family = Binding(get: { VideoShader.family(for: choice) }, set: { selected in
            if selected != VideoShader.family(for: choice) { choice = selected }
        })
        Picker("Video shader", selection: family) {
            ForEach(VideoShader.allCases, id: \.rawValue) { shader in Text(shader.name).tag(shader.rawValue) }
            Text("RTX Video Super Resolution · Windows only").tag("RtxVsr").disabled(true)
        }
        if family.wrappedValue == VideoShader.anime.rawValue {
            if playback {
                ForEach(AnimePreset.rows, id: \.tier) { row in
                    HStack(spacing: 3) {
                        Text(row.tier).frame(width: 36, alignment: .leading)
                        ForEach(row.presets) { preset in button(preset) }
                    }
                }
                button(.upscale).fixedSize()
            } else {
                Picker("Preset", selection: $choice) {
                    ForEach(AnimePreset.all) { preset in Text(preset.label).tag(preset.id) }
                }
            }
        }
    }

    private func button(_ preset: AnimePreset) -> some View {
        let selected = choice == preset.id
        return Button { choice = preset.id } label: {
            Text(preset.mode).font(.cue(13, .semibold)).lineLimit(1)
                .padding(.horizontal, 4).frame(maxWidth: .infinity, minHeight: 29)
                .foregroundStyle(selected ? Color.black : .white)
                .background(selected ? Color(red: 0.57, green: 0.85, blue: 1) : .clear, in: RoundedRectangle(cornerRadius: 6))
                .contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel(preset.label)
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct KeyboardShortcuts: View {
    var body: some View {
        VStack(spacing: 15) {
            ForEach([("Search", "⌘F"), ("Command palette", "⌘K"), ("Library settings", "⌘,"),
                     ("Back / Forward", "⌘[ / ⌘]"), ("Move sidebar item", "⌥↑ / ⌥↓"), ("Refresh", "⌘R / F5"),
                     ("Play / Pause", "Space / P"), ("Seek 5 seconds", "← / →"), ("Seek one minute", "↓ / ↑"),
                     ("Seek 1 or 5 seconds", "Shift + arrows"), ("Volume / Mute", "9 / 0 · M"),
                     ("Audio / Subtitles", "` / J"), ("Previous tracks", "Shift + ` / J"),
                     ("Audio delay", "− / +"), ("Subtitle visibility", "V"), ("Subtitle delay", "Z / X"),
                     ("Subtitle position", "R / T"), ("Chapter", "Page Up / Down"),
                     ("Contrast / Brightness", "1–2 / 3–4"), ("Gamma / Saturation", "5–6 / 7–8"),
                     ("Deband / Deinterlace", "D / Shift + D"), ("Loop A–B", "L"), ("Progress", "O"),
                     ("Speed / Reset", "[ / ] · Delete"), ("Frame step", ", / ."),
                     ("Full screen", "F / F11"), ("Playback stats", "I"), ("Bottom controls in a window", "H"),
                     ("Volume ±2%", "Wheel over video"), ("Seek ±5 seconds", "Wheel over timeline"), ("Stop", "Hold Q"),
                     ("Mark watched and advance", "Hold W"), ("Mark unwatched and stop", "Hold U")], id: \.0) { entry in
                HStack { Text(entry.0); Spacer(); Text(entry.1).foregroundStyle(.secondary).fixedSize() }
            }
        }
    }
}
