import SwiftUI

struct Preferences: View {
    enum Page: String, CaseIterable {
        case home = "Home", customization = "Customization", libraries = "Libraries", playback = "Playback"
        case accessibility = "Accessibility", accounts = "Accounts", notes = "Release Notes"
    }
    @Environment(Catalog.self) private var catalog
    @Environment(Viewer.self) private var viewer
    @State private var shortcuts = false
    @State private var posterWidth = 148.0
    @FocusState private var shortcutsFocused: Bool
    @State private var unpair = false
    @FocusState private var folderFocused: Bool
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout

    var body: some View {
        @Bindable var host = host
        VStack(alignment: .leading, spacing: 26) {
            HStack {
                Text("Settings").font(.cue(30, .bold))
                Spacer()
                Tool("keyboard", "Keyboard shortcuts") { shortcuts = true }
                    .focusable().focused($shortcutsFocused)
            }
            ViewThatFits(in: .horizontal) {
                pages.pickerStyle(.segmented).fixedSize(horizontal: true, vertical: false)
                pages.pickerStyle(.menu)
            }
            switch catalog.settingsPage {
            case .home:
                HomeShelfSettings()
            case .customization:
                Picker("Library view", selection: $host.list) {
                    Text("Grid").tag(false)
                    Text("List").tag(true)
                }.pickerStyle(.segmented)
                Picker("Theme", selection: $host.appearance) {
                    ForEach(["Dark", "Light", "System"], id: \.self) { Text($0) }
                }.pickerStyle(.segmented)
                Button("Customize Sidebar…") { catalog.customizeSidebar = true }
                Toggle("Show Watchlist", isOn: $host.showWatchlist)
                if let shelves = catalog.shelves, !catalog.accessDenied {
                    LabeledContent("Poster size") { HomePosterSize(preview: $posterWidth) }
                        .onChange(of: shelves.scope, initial: true) { posterWidth = Double(shelves.posterWidth ?? 148) }
                    if let titles = catalog.home?.featured, !titles.isEmpty {
                        GeometryReader { geometry in
                            HStack(spacing: 12) {
                                ForEach(titles) { item in
                                    Thumbnail(item: item, wide: false, topAligned: true)
                                        .frame(width: 204, height: 204 * 1.6)
                                        .scaleEffect(posterWidth / 204)
                                        .frame(width: posterWidth, height: posterWidth * 1.6)
                                }
                            }
                            .frame(width: geometry.size.width, alignment: .leading)
                            .mask(LinearGradient(stops: [.init(color: .black, location: 0.91), .init(color: .clear, location: 1)], startPoint: .leading, endPoint: .trailing))
                        }
                        .frame(height: posterWidth * 1.6)
                        .accessibilityHidden(true)
                    }
                }
            case .libraries:
                Text("Shelfskip Default").font(.cue(21, .bold)).accessibilityAddTraits(.isHeader)
                if let player = host.player {
                    HStack {
                        Text("Download folder")
                        Spacer()
                        Button("Choose…") {
                            let panel = NSOpenPanel()
                            panel.canChooseDirectories = true
                            panel.canChooseFiles = false
                            panel.canCreateDirectories = true
                            if panel.runModal() == .OK, let url = panel.url {
                                host.send("player_settings", ["download_folder": url.path])
                            }
                        }.focused($folderFocused)
                            .onChange(of: catalog.settingsTarget, initial: true) {
                                if catalog.settingsTarget == "" { folderFocused = true; catalog.settingsTarget = nil }
                            }
                        Button("Use default") { host.send("player_settings", ["download_folder": NSNull()]) }
                            .disabled(player.downloadFolder == nil)
                    }
                    Text(player.downloadFolder ?? "Shelfskip default").textSelection(.enabled)
                    Picker("Download quality", selection: Binding(
                        get: { player.downloadQuality },
                        set: { host.send("player_settings", ["download_quality": $0.rawValue]) }
                    )) {
                        ForEach([Quality.original, .fullHD, .hd], id: \.self) { Text($0.label).tag($0) }
                    }
                    Picker("Download storage limit", selection: setting("download_limit_gb", player.downloadLimitGb)) {
                        ForEach(player.downloadLimits) { Text($0.label).tag($0.gb) }
                    }
                    Picker("Save artwork", selection: Binding(
                        get: { player.savedArtwork },
                        set: { host.send("player_settings", ["saved_artwork": $0]) }
                    )) {
                        Text("Whole library").tag("Library")
                        Text("Home only").tag("Home")
                        Text("Don’t save").tag("None")
                    }.disabled(player.artworkBusy)
                    if player.artworkBytes > 0 {
                        Button("Clear saved artwork (\(ByteCountFormatter.string(fromByteCount: player.artworkBytes, countStyle: .file)))") {
                            host.send("player_settings", ["clear_artwork": true])
                        }.disabled(player.artworkBusy)
                    }
                }
                LibraryDefaults().onAppear { host.send("player_settings") }
            case .playback:
                playback
            case .accessibility:
                Stepper("Hold keys for \(host.holdSeconds) s", value: $host.holdSeconds, in: 1...5)
                if let options = host.player?.subtitleChoices {
                    ForEach(options) { option in
                        option.picker("Subtitle \(option.label.lowercased())", selected: option.selected) {
                            host.send("player_settings", [option.id: $0])
                        }
                    }
                }
            case .accounts:
                Text(viewer.name).font(.cue(21, .bold))
                Text(viewer.paired ? "Plex + Jellyfin" : viewer.provider)
                AccountActions(unpair: $unpair)
            case .notes:
                if let url = Bundle.main.url(forResource: "release-notes", withExtension: "txt"),
                   let notes = try? String(contentsOf: url, encoding: .utf8) {
                    Text(notes.trimmingCharacters(in: .whitespacesAndNewlines))
                        .fixedSize(horizontal: false, vertical: true)
                        .textSelection(.enabled)
                } else {
                    Text("Release notes unavailable")
                }
            }
            if let update = host.updates, update.available {
                HStack(spacing: 8) {
                    Button { host.send("check_update") } label: {
                        Label("Check for update", systemImage: "arrow.clockwise").labelStyle(.iconOnly)
                    }
                    .accessibilityLabel("Check for update")
                    .help("Check for update")
                    .disabled(update.checking)
                    if let status = update.status {
                        Text(status).foregroundStyle(.secondary).accessibilityAddTraits(.updatesFrequently)
                    }
                }
            }
            if let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String {
                Text("Shelfskip \(version)").font(.cue(13)).foregroundStyle(.secondary)
            }
        }.controlSize(.large).frame(maxWidth: 620, alignment: .leading).padding(.horizontal, layout.inset)
            .confirmationDialog("Disconnect second server?", isPresented: $unpair) {
                Button("Disconnect", role: .destructive) { host.authenticate("unpair") }
            }
            .onChange(of: host.capturing, initial: true) {
                if host.capturing != nil && !viewer.player.shown { shortcuts = true }
            }
            .sheet(isPresented: $shortcuts, onDismiss: { shortcutsFocused = true }) {
                VStack {
                    HStack {
                        Text("Keyboard shortcuts").font(.cue(21, .bold))
                        Spacer()
                        Button("Done") { shortcuts = false }
                    }
                    ScrollViewReader { proxy in
                        ScrollView { ShortcutEditor().environment(\.scroller, proxy) }.modifier(ScrollEdges())
                    }
                }.padding(18).frame(minWidth: 380, idealWidth: 490, minHeight: 300, idealHeight: 480)
                    .onExitCommand { shortcuts = false }
            }
    }

    private var pages: some View {
        @Bindable var catalog = catalog
        return Picker("Settings", selection: $catalog.settingsPage) {
            ForEach(Page.allCases, id: \.self) { Text($0.rawValue).tag($0) }
        }.labelsHidden()
    }

    private var playback: some View {
        @Bindable var host = host
        return
            VStack(alignment: .leading, spacing: 14) {
                Picker("Video output", selection: $host.hdr) {
                    Text("Automatic").tag(true)
                    Text("Tone map to SDR").tag(false)
                }
                Toggle("Audio passthrough", isOn: $host.passthrough)
                    .help("A receiver decoding passthrough audio may ignore player volume and mute.")
                if let player = host.player {
                    Picker("Picture size", selection: Binding(get: { player.pictureSize }, set: { host.send("player_settings", ["picture_size": $0]) })) {
                        ForEach(player.pictureSizes, id: \.self) { Text($0).tag($0) }
                    }
                    Picker("Default speed", selection: setting("default_speed", player.defaultSpeed)) {
                        ForEach(player.defaultSpeeds) { Text($0.label).tag($0.value) }
                    }
                    Picker("Dialogue boost", selection: Binding(get: { player.dialogueBoost }, set: { host.send("player_settings", ["dialogue_boost": $0]) })) {
                        ForEach(player.dialogueLevels, id: \.self) { Text($0).tag($0) }
                    }
                    Picker("Skip intros", selection: Binding(get: { player.skipIntros }, set: { host.send("player_settings", ["skip_intros": $0]) })) {
                        ForEach(player.markerModes, id: \.self) { Text($0).tag($0) }
                    }
                    Picker("Skip credits", selection: Binding(get: { player.skipCredits }, set: { host.send("player_settings", ["skip_credits": $0]) })) {
                        ForEach(player.markerModes, id: \.self) { Text($0).tag($0) }
                    }
                    Picker("Play next episode", selection: setting("next_after", player.nextAfter)) {
                        Text("Off").tag(0)
                        ForEach([5, 10, 20], id: \.self) { Text("After \($0) s").tag($0) }
                    }
                    Picker("Ask “Still watching?”", selection: setting("still_watching", player.stillWatching)) {
                        Text("Never").tag(0)
                        ForEach(1...3, id: \.self) { Text($0 == 1 ? "After 1 hour" : "After \($0) hours").tag($0) }
                    }
                    Picker("Hide controls after", selection: setting("hide_after", player.hideAfter)) {
                        ForEach([2, 3, 5, 10], id: \.self) { Text("\($0) seconds").tag($0) }
                        Text("Never").tag(0)
                    }
                    Picker("Skip back", selection: setting("skip_back", player.skipBack)) {
                        ForEach(player.skips, id: \.self) { Text("\($0) s").tag($0) }
                    }
                    Picker("Skip forward", selection: setting("skip_forward", player.skipForward)) {
                        ForEach(player.skips, id: \.self) { Text("\($0) s").tag($0) }
                    }
                    Picker("Rewind on resume", selection: setting("resume_rewind", player.resumeRewind)) {
                        ForEach(player.rewinds, id: \.self) { Text($0 == 0 ? "Off" : "\($0) s").tag($0) }
                    }
                    let video = host.viewer?.player.status?.video
                    Picker("Buffer", selection: setting("buffer_mb", player.bufferMb)) {
                        ForEach(player.buffers) { Text(bufferTitle($0, video: video)).tag($0.mb) }
                    }.help(player.buffers.first { $0.mb == player.bufferMb }?.holds ?? "")
                }
            }
    }

    private func setting(_ name: String, _ value: Int) -> Binding<Int> {
        Binding(get: { value }, set: { host.send("player_settings", [name: $0]) })
    }

    /// How long each size lasts, at this video's rate once it's known.
    private func bufferTitle(_ buffer: PlayerSettings.Buffer, video: VideoInfo?) -> String {
        let size = "\(buffer.mb.formatted()) MB"
        guard let limit = video?.bufferLimit, let holds = video?.bufferHolds, holds > 0 else {
            return "\(size) · about \(buffer.example)"
        }
        let rate = limit / holds
        guard rate > 0 else { return "\(size) · about \(buffer.example)" }
        let seconds = UInt64(buffer.mb) * 1_000_000 / rate
        return seconds < 60
            ? "\(size) · About \(seconds) s of this video"
            : "\(size) · About \((seconds + 30) / 60) min of this video"
    }
}

struct LibraryDefaults: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var library = ""
    @FocusState private var libraryFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if let libraries = viewer.catalog.home?.sourceLibraries ?? viewer.catalog.home?.libraries, !libraries.isEmpty {
                if !viewer.player.shown { Text("Library defaults").font(.cue(21, .bold)) }
                Picker("Library", selection: $library) {
                    ForEach(libraries) { source in
                        Text(viewer.paired ? source.title + " · " + viewer.provider(for: source.id) : source.title).tag(source.id)
                    }
                }.focused($libraryFocused).onChange(of: libraries.map(\.id), initial: true) { _, ids in
                    let target = viewer.player.shown ? viewer.player.item?.library : viewer.profileLibrary
                    library = target.flatMap { ids.contains($0) ? $0 : nil } ?? ids[0]
                }.onChange(of: viewer.catalog.settingsTarget, initial: true) {
                    guard !viewer.player.shown, let target = viewer.catalog.settingsTarget, !target.isEmpty else { return }
                    viewer.catalog.settingsTarget = nil
                    guard libraries.contains(where: { $0.id == target }) else { return }
                    libraryFocused = true
                    if library == target { host.send("profile", ["library": target]) }
                    library = target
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
            ForEach(host.player?.languages ?? []) { language in
                Text(language.name).tag(language.code)
            }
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
