import SwiftUI

struct Preferences: View {
    enum Page: String, CaseIterable { case home = "Home", libraries = "Libraries", playback = "Playback", accessibility = "Accessibility", accounts = "Accounts" }
    @Environment(Catalog.self) private var catalog
    @Environment(Viewer.self) private var viewer
    @State private var shortcuts = false
    @State private var unpair = false
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout

    var body: some View {
        @Bindable var host = host
        VStack(alignment: .leading, spacing: 26) {
            Text("Settings").font(.cue(30, .bold))
            ViewThatFits(in: .horizontal) {
                pages.pickerStyle(.segmented).fixedSize(horizontal: true, vertical: false)
                pages.pickerStyle(.menu)
            }
            switch catalog.settingsPage {
            case .home:
                HomeShelfSettings()
            case .libraries:
                Toggle("Show Watchlist", isOn: $host.showWatchlist)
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
                Picker("Library view", selection: $host.list) {
                    Text("Grid").tag(false)
                    Text("List").tag(true)
                }.pickerStyle(.segmented)
            case .playback:
                playback
            case .accessibility:
                Picker("Theme", selection: $host.appearance) {
                    ForEach(["Dark", "Light", "System"], id: \.self) { Text($0) }
                }.pickerStyle(.segmented)
                Stepper("Hold keys for \(host.holdSeconds) s", value: $host.holdSeconds, in: 1...5)
                if let options = host.player?.subtitleChoices {
                    ForEach(options) { option in
                        option.picker("Subtitle \(option.label.lowercased())", selected: option.selected) {
                            host.send("player_settings", [option.id: $0])
                        }
                    }
                }
                DisclosureGroup(isExpanded: $shortcuts) { ShortcutEditor().padding(.top, 12) } label: {
                    Text("Keyboard shortcuts").font(.cue(21, .bold))
                }
            case .accounts:
                Text(viewer.name).font(.cue(21, .bold))
                Text(viewer.paired ? "Plex + Jellyfin" : viewer.provider)
                AccountActions(unpair: $unpair)
            }
            if let url = Bundle.main.url(forResource: "release-notes", withExtension: "txt"),
               let notes = try? String(contentsOf: url, encoding: .utf8) {
                DisclosureGroup("Release notes") {
                    Text(notes.trimmingCharacters(in: .whitespacesAndNewlines))
                        .fixedSize(horizontal: false, vertical: true)
                        .textSelection(.enabled)
                        .padding(.top, 6)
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
                if host.capturing != nil { catalog.settingsPage = .accessibility; shortcuts = true }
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

struct HomeShelfSettings: View {
    @Environment(Viewer.self) private var viewer

    var body: some View {
        let catalog = viewer.catalog
        VStack(alignment: .leading, spacing: 8) {
            if let shelves = catalog.shelves {
                if shelves.rows.isEmpty {
                    Text("No shelves available").foregroundStyle(.secondary)
                }
                ForEach(shelves.rows) { row in
                    let index = shelves.rows.firstIndex(where: { $0.id == row.id }) ?? 0
                    VStack(alignment: .leading, spacing: 3) {
                        HStack {
                            Toggle(row.title, isOn: Binding(get: { row.visible }, set: { visible in
                                catalog.editShelves("home_shelf_visibility", fields: ["id": row.id, "visible": visible])
                            })).toggleStyle(.checkbox)
                            Spacer()
                            if row.pinnedView == true {
                                let label = "Unpin \(row.title) from Home"
                                Button {
                                    catalog.editShelves("unpin_home_view", fields: ["id": row.id])
                                } label: { Image(systemName: "pin.slash") }
                                    .help(label).accessibilityLabel(label)
                            }
                            Button {
                                catalog.editShelves("home_shelf_move", fields: ["id": row.id, "direction": "up"])
                            } label: { Image(systemName: "arrow.up") }
                                .disabled(index == 0).help("Move \(row.title) up").accessibilityLabel("Move \(row.title) up")
                            Button {
                                catalog.editShelves("home_shelf_move", fields: ["id": row.id, "direction": "down"])
                            } label: { Image(systemName: "arrow.down") }
                                .disabled(index + 1 == shelves.rows.count).help("Move \(row.title) down").accessibilityLabel("Move \(row.title) down")
                        }
                        if row.id != "live.channels" { HStack {
                            Picker("Card shape for \(row.title)", selection: Binding(get: { row.wide }, set: { wide in
                                catalog.editShelves("home_shelf_style", fields: ["id": row.id, "wide": wide])
                            })) {
                                Text("Wide").tag(true)
                                Text("Posters").tag(false)
                            }.labelsHidden().accessibilityLabel("Card shape for \(row.title)")
                            Picker("Limit for \(row.title)", selection: Binding(get: { row.limit ?? 0 }, set: { limit in
                                let value: Any = limit == 0 ? NSNull() : limit
                                catalog.editShelves("home_shelf_limit", fields: ["id": row.id, "limit": value])
                            })) {
                                if row.sort == nil && row.pinnedView != true { Text("All").tag(0) }
                                ForEach([5, 10, 15, 20], id: \.self) { Text("\($0)").tag($0) }
                            }.labelsHidden().accessibilityLabel("Limit for \(row.title)")
                            if let sort = row.sort {
                                Picker("Sort \(row.title)", selection: Binding(get: { sort }, set: { choice in
                                    catalog.editShelves("home_shelf_sort", fields: ["id": row.id, "sort": choice])
                                })) {
                                    Text("Recently added").tag("added")
                                    Text("Recently released").tag("released")
                                    Text("Unwatched").tag("unwatched")
                                    Text("A–Z").tag("title")
                                }.labelsHidden().accessibilityLabel("Sort \(row.title)")
                            }
                        }.pickerStyle(.menu).controlSize(.small) }
                    }
                }
                let label = shelves.canUndo ? "Undo reset" : "Reset Home shelves"
                Button {
                    catalog.editShelves(shelves.canUndo ? "undo_home_shelf_reset" : "reset_home_shelves")
                } label: { Image(systemName: shelves.canUndo ? "arrow.uturn.backward" : "arrow.clockwise") }
                    .disabled(!shelves.canUndo && !shelves.canReset).help(label).accessibilityLabel(label)
            } else if catalog.refreshing {
                Placeholder().frame(height: 28)
            } else {
                Text("No shelves available").foregroundStyle(.secondary)
            }
        }.disabled(catalog.editingShelves)
    }
}

struct LibraryDefaults: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var library = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if let libraries = viewer.catalog.home?.sourceLibraries ?? viewer.catalog.home?.libraries, !libraries.isEmpty {
                if !viewer.player.shown { Text("Library defaults").font(.cue(21, .bold)) }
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
