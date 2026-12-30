import SwiftUI

struct PlayerView: View {
    @Environment(Host.self) private var host
    @Environment(Viewer.self) private var viewer
    @Environment(Playback.self) private var player
    @Environment(\.accessibilityReduceMotion) private var reduced
    private var waiting: Bool { !player.picture || player.item == nil }

    var body: some View {
        GeometryReader { geo in
            let transportHeight: CGFloat = geo.size.width < 750 ? 214 : 156
            let statsWidth = min(660, geo.size.width - 24 - (player.panel == nil ? 0 : 360))
            let info = player.showStats && player.hold == nil && statsWidth >= 340 ? player.status?.video : nil
            let stats = info.map {
                VideoStats(info: $0, provider: player.item.map { viewer.provider(for: $0.id) },
                           width: statsWidth, height: geo.size.height - 68 - transportHeight)
            }
            let statsOnly = stats?.replacesTransport == true
            ZStack {
                Color.clear.contentShape(Rectangle())
                    .simultaneousGesture(WindowDragGesture())
                    .onTapGesture(count: 2) { NSApp.keyWindow?.toggleFullScreen(nil) }
                    .onTapGesture {
                        if player.panel != nil { player.panel = nil }
                        else if let status = player.status { player.control("pause", !status.paused) }
                    }
                if player.status?.casting == true {
                    Color.black
                    VStack(spacing: 21) {
                        CueIcon(name: "cast", size: 44)
                        Text("Casting").font(.cue(25, .bold))
                        Action("Play here", "play", primary: true) { player.control("play_here") }
                    }
                } else if waiting {
                    Color.black
                    if let title = player.preview {
                        Picture(id: title.id, wide: true).opacity(0.36)
                    }
                    ProgressView().controlSize(.large).accessibilityLabel("Opening video")
                } else if player.status?.buffering == true { ProgressView().controlSize(.large) }
                if player.visible || waiting {
                    VStack(spacing: 0) {
                        top(width: geo.size.width, statsOnly: statsOnly)
                        Spacer()
                        if player.showTransport, !statsOnly, let status = player.status {
                            Transport(status: status, width: geo.size.width)
                        }
                    }.transition(.opacity)
                }
                if let stats {
                    stats.padding(.leading, 12).padding(.top, player.visible ? 64 : 26)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .allowsHitTesting(false)
                }
                if let panel = player.panel, let status = player.status {
                    Color.clear.contentShape(Rectangle()).onTapGesture { player.panel = nil }
                    let bottom: CGFloat = player.showTransport && !statsOnly && geo.size.height > 540 ? transportHeight : 16
                    PlayerOptions(panel: panel, status: status)
                        .frame(width: min(340, geo.size.width - 28), height: min(panel == .library ? 352 : 404, max(1, geo.size.height - bottom - 60)))
                        .background(.black.opacity(0.9), in: RoundedRectangle(cornerRadius: 19))
                        .padding(.trailing, 14).padding(.bottom, bottom)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                        .transition(.opacity)
                }
                if let hold = player.hold {
                    VStack(spacing: 13) {
                        ZStack {
                            Circle().stroke(.white.opacity(0.19), lineWidth: 6)
                            Circle().trim(from: 0, to: player.fraction).stroke(.white, style: .init(lineWidth: 6, lineCap: .round))
                                .rotationEffect(.degrees(-90))
                            Text(hold.rawValue).font(.cue(36, .bold))
                        }.frame(width: 79, height: 79)
                        Text(hold.label).font(.cue(17, .bold))
                        Text("Release to cancel").foregroundStyle(.secondary)
                    }.padding(25).background(.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 24))
                        .allowsHitTesting(false)
                }
            }
            .animation(reduced ? nil : .easeOut(duration: 0.22), value: waiting)
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: player.visible)
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: player.showTransport)
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: player.panel)
            .onChange(of: player.showStats) {
                if player.showStats && statsWidth < 340 && player.panel == .settings { player.closePanel() }
            }
            .environment(\.colorScheme, .dark).foregroundStyle(.white)
        }
    }

    private func top(width: CGFloat, statsOnly: Bool) -> some View {
        HStack(spacing: 10) {
            Tool("back", player.live ? "Back to guide" : "Back to library") { host.send("stop") }
                .background(.white.opacity(0.15), in: Circle())
            VStack(alignment: .leading, spacing: 2) {
                Text(player.item?.name ?? player.preview?.name ?? "Opening…").font(.cue(17, .semibold))
                if let note = player.item?.episode { Text(note).font(.cue(12)) }
            }.lineLimit(1)
            Spacer(minLength: 0)
            if statsOnly { Tool("close-player", "Hide playback stats") { player.showStats = false } }
            if width > 500 { Tool("command", "Command palette") { player.cancelHold(); viewer.catalog.palette = true } }
            if viewer.timeline != nil || viewer.group != nil { Tool("party", "Group controls") { player.panel = .party } }
            else if player.canCast { Tool("cast", "Cast") { player.panel = .cast } }
        }
        .padding(.leading, 86).padding(.trailing, 20).padding(.top, 13).padding(.bottom, 50)
        .background(LinearGradient(colors: [.black.opacity(0.8), .clear], startPoint: .top, endPoint: .bottom)
            .gesture(WindowDragGesture()))
    }
}

private struct Transport: View {
    @Environment(Playback.self) private var player
    @Environment(Host.self) private var host
    @State private var scrubbing: Double?
    let status: Status
    let width: CGFloat
    private var compact: Bool { width < 750 }

    var body: some View {
        VStack(spacing: 12) {
            if player.canSeek {
                HStack {
                    Spacer()
                    if let intro = player.intro, intro.count == 2, status.position >= intro[0], status.position < intro[1] {
                        Action("Skip intro", "skip-next", primary: true) { player.control("seek", intro[1]) }
                    } else if let credits = player.credits, credits.count == 2, status.position >= credits[0], status.position < credits[1] {
                        Action(status.hasNext ? "Play next" : "Skip credits", "skip-next", primary: true) {
                            if status.hasNext { player.control("next") } else { player.control("seek", credits[1]) }
                        }
                    }
                }
            }
            if player.live { Text("Live").font(.cue(15, .semibold)) }
            else { timeline }
            if compact { center }
            controls
            if !player.holds.isEmpty {
                HStack(spacing: compact ? 6 : 16) {
                    Menu("Hold \(host.holdSeconds)s") {
                        ForEach(1...5, id: \.self) { n in Button("\(n) s") { player.cancelHold(); host.holdSeconds = n } }
                    }.menuStyle(.borderlessButton).fixedSize()
                    ForEach(player.holds, id: \.self) { key in HoldButton(key: key, compact: compact) }
                }.font(.cue(12, .medium))
            }
        }
        .padding(.horizontal, compact ? 16 : 34).padding(.bottom, compact ? 14 : 22).padding(.top, 40)
        .background(LinearGradient(colors: [.clear, .black.opacity(0.55), .black.opacity(0.94)], startPoint: .top, endPoint: .bottom))
    }

    private var timeline: some View {
        HStack(spacing: 11) {
            let position = Int(scrubbing ?? Double(status.position))
            Text(clock(position))
            Slider(value: Binding(get: { scrubbing ?? Double(status.position) }, set: { scrubbing = $0 }),
                   in: 0...Double(max(1, status.duration))) { Text("Play position") } onEditingChanged: { editing in
                if !editing, let value = scrubbing {
                    player.control("seek", Int(value))
                    scrubbing = nil
                }
            }.labelsHidden().disabled(!player.canSeek).tint(.white)
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { player.timeline = $0 }
                .onDisappear { player.timeline = .null }
            Text("−" + clock(status.duration - position))
        }.font(.cue(13, .medium))
    }

    private var controls: some View {
        ZStack {
            HStack(spacing: 3) {
                Tool(status.muted ? "mute" : "volume", status.muted ? "Unmute" : "Mute", size: 21) { player.control("mute", !status.muted) }
                Slider(value: Binding(get: { player.volume }, set: { player.setVolume($0) }), in: 0...player.maxVolume)
                    .tint(.white).frame(width: compact ? 65 : 112).accessibilityLabel("Volume")
                    .accessibilityValue("\(Int(player.volume)) percent")
                    .overlay(alignment: .bottomLeading) {
                        if !status.casting {
                            GeometryReader { geo in
                                let x = 7 + (geo.size.width - 16) * CGFloat(100 / player.maxVolume)
                                Capsule().frame(width: 2, height: 5).offset(x: x, y: geo.size.height + 3)
                            }.allowsHitTesting(false)
                        }
                    }.help("100% is normal volume")
                Text("\(Int(player.volume))%")
                    .font(.cue(12, .semibold)).monospacedDigit().frame(width: 40)
                    .foregroundStyle(player.volume > 100 ? .orange : .white)
                Spacer(minLength: 0)
                if !status.casting {
                    Tool("audio", "Audio", size: 21) { player.panel = .audio }
                    Tool("subtitles", "Subtitles", size: 21) { player.panel = .subtitles }
                    Tool("settings", "Playback settings", size: 21) { player.panel = .settings }
                }
                Tool("arrow.up.left.and.arrow.down.right", "Toggle full screen") { NSApp.keyWindow?.toggleFullScreen(nil) }
            }
            if !compact { center }
        }
    }

    private var center: some View {
        HStack(spacing: 15) {
            if player.canSeek { Tool("back-10", "Back 10 seconds", size: 26) { player.seek(-10_000) } }
            Tool(status.paused ? "play" : "pause", player.guest ? "Ask to pause" : status.paused ? "Play" : "Pause", size: 30) {
                player.control("pause", !status.paused)
            }.foregroundStyle(.black).background(.white, in: Circle())
            if player.canSeek { Tool("forward-10", "Forward 10 seconds", size: 26) { player.seek(10_000) } }
            if status.hasNext && !player.guest { Tool("skip-next", "Next", size: 22) { player.control("next") } }
        }
    }
}

private struct HoldButton: View {
    @Environment(Playback.self) private var player
    @State private var tracking = false
    let key: Hold
    let compact: Bool
    var body: some View {
        HStack(spacing: 6) {
            Text(key.rawValue).font(.cue(13, .bold)).frame(width: 23, height: 21)
                .background(.white.opacity(0.18), in: RoundedRectangle(cornerRadius: 5))
            if !compact { Text(key.label) }
        }.padding(4).contentShape(Rectangle()).help(key.label)
            .accessibilityLabel("Hold " + key.rawValue + ": " + key.label)
            .overlay {
                GeometryReader { geo in
                    Color.clear.contentShape(Rectangle()).gesture(DragGesture(minimumDistance: 0).onChanged { value in
                        if !tracking { tracking = true; player.begin(key) }
                        if !CGRect(origin: .zero, size: geo.size).contains(value.location) { player.cancelHold() }
                    }.onEnded { _ in tracking = false; player.cancelHold() })
                }
            }.onDisappear { if tracking { player.cancelHold() } }
    }
}

private struct PlayerOptions: View {
    @Environment(Playback.self) private var player
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    let panel: PlayerPanel
    let status: Status

    var body: some View {
        VStack(spacing: 12) {
            HStack {
                Text(panel.rawValue).font(.cue(19, .bold))
                Spacer()
                Tool("close-player", "Close", action: player.closePanel)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: panel == .settings ? 7 : 12) {
                    switch panel {
                    case .audio, .subtitles: tracks
                    case .settings: settings
                    case .library: LibraryDefaults()
                    case .shortcuts: KeyboardShortcuts()
                    case .party: Together()
                    case .cast:
                        if let receivers = viewer.receivers {
                            if receivers.isEmpty { Text("No devices found") }
                            ForEach(receivers) { receiver in
                                Action(receiver.name, "cast") { player.control("cast", receiver.id); player.panel = nil }
                            }
                            Action("Refresh", "refresh") { host.send("receivers") }
                        } else { Placeholder().frame(height: 42) }
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
        }.padding(17)
    }

    @ViewBuilder private var tracks: some View {
        let audio = panel == .audio
        let choices = player.tracks.filter { $0.kind == (audio ? "Audio" : "Subtitle") }
        if !audio { trackRow("Off", id: 0, selected: status.subtitles == nil || status.subtitles == 0) }
        if audio && choices.isEmpty { Text("No audio tracks") }
        ForEach(choices) { track in
            trackRow(track.label, id: track.id, selected: track.id == (audio ? status.audio : status.subtitles))
        }
        if audio {
            adjustment("Delay", name: "audio_delay")
        } else {
            adjustment("Delay", name: "sub_delay")
            adjustment("Position", name: "sub_pos")
            adjustment("Size", name: "sub_scale")
        }
    }

    private func trackRow(_ label: String, id: Int, selected: Bool) -> some View {
        Button { player.control(panel == .audio ? "audio" : "subtitles", id) } label: {
            HStack {
                Text(label).multilineTextAlignment(.leading)
                Spacer()
                if selected { CueIcon(name: "check") }
            }.frame(minHeight: 30).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func adjustment(_ title: String, name: String) -> some View {
        HStack {
            Text(title)
            Spacer()
            Tool("minus", "Decrease " + title, size: 14) { player.control(name, -1) }
            Tool("add", "Increase " + title, size: 14) { player.control(name, 1) }
        }
    }

    @ViewBuilder private var settings: some View {
        @Bindable var player = player
        Toggle("Playback stats", isOn: $player.showStats)
        VStack(alignment: .leading, spacing: 6) {
            ShaderPicker(choice: Binding(get: { status.video?.shaderRequested ?? status.shader },
                                         set: { player.control("shader", $0) }), playback: true)
            if let info = status.video, info.shaderState != "off" {
                Text(info.effect).font(.cue(14, .medium))
                if let error = info.shaderError { Text(error).foregroundStyle(.secondary) }
            }
        }
        if !player.live {
            if player.solo {
                Picker("Speed", selection: Binding(get: { status.speed }, set: { player.control("speed", $0) })) {
                    ForEach(Set([0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, status.speed]).sorted(), id: \.self) {
                        Text($0.formatted(.number.precision(.fractionLength(0...2))) + "×").tag($0)
                    }
                }
            }
            HStack {
                Text("Chapters")
                Spacer()
                Tool("skip-previous", "Previous chapter", size: 14) { player.control("chapter_previous") }
                Tool("skip-next", "Next chapter", size: 14) { player.control("chapter_next") }
            }.disabled(!player.canSeek)
        }
        adjustment("Brightness", name: "brightness")
        adjustment("Contrast", name: "contrast")
        adjustment("Saturation", name: "saturation")
        HStack {
            if !player.live { Button("Library defaults") { player.panel = .library } }
            Button("Keyboard shortcuts") { player.panel = .shortcuts }
        }.controlSize(.large)
    }
}
