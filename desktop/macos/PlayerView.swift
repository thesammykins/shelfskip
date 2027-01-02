import SwiftUI

struct PlayerView: View {
    @Environment(Host.self) private var host
    @Environment(Viewer.self) private var viewer
    @Environment(Playback.self) private var player
    @Environment(\.accessibilityReduceMotion) private var reduced
    private var waiting: Bool { !player.picture || player.item == nil }
    private var reconnecting: Bool { player.status?.reconnecting == true }
    private var controls: Bool { player.visible || waiting || reconnecting }

    var body: some View {
        GeometryReader { geo in
            let skipVisible = controls && player.showTransport && player.canSeek
                && (player.status?.skipIntroTo != nil || player.status?.skipCreditsTo != nil)
            let transportHeight: CGFloat = (geo.size.width < 750 ? 173 : 115) + (skipVisible ? 48 : 0)
            let statsWidth = min(660, geo.size.width - 24 - (player.panel == nil ? 0 : 360))
            let info = player.showStats && player.hold == nil && statsWidth >= 340 ? player.status?.video : nil
            let stats = info.map {
                VideoStats(info: $0, provider: player.item.map { viewer.provider(for: $0.id) },
                           headroom: host.headroom,
                           width: statsWidth, height: geo.size.height - 68 - transportHeight)
            }
            let statsOnly = stats?.replacesTransport == true
            let reserve = controls && player.showTransport && !statsOnly && player.status?.casting == false
                && player.status?.subtitles != nil
            let inset = reserve ? Int(ceil(100 * transportHeight / max(1, geo.size.height))) : 0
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
                        Text(viewer.castingTo.map { "Casting to " + $0 } ?? "Casting").font(.cue(25, .bold))
                        Action("Play here", "play", primary: true) { player.control("play_here") }
                    }
                } else if waiting {
                    Color.black
                    if let title = player.preview {
                        Picture(id: title.id, wide: true).opacity(0.36)
                    }
                    ProgressView().controlSize(.large).accessibilityLabel("Opening video")
                } else if player.status?.buffering == true && !reconnecting { ProgressView().controlSize(.large) }
                if controls {
                    VStack(spacing: 0) {
                        top(width: geo.size.width, statsOnly: statsOnly)
                        Spacer()
                        if player.showTransport, !statsOnly, let status = player.status {
                            Transport(status: status, width: geo.size.width)
                        }
                    }.transition(.opacity)
                }
                if let stats {
                    stats.padding(.leading, 12).padding(.top, controls ? 64 : 26)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .allowsHitTesting(false)
                }
                if reconnecting {
                    VStack(spacing: 14) {
                        ProgressView().controlSize(.large)
                        Text("Reconnecting…").font(.cue(17, .semibold))
                    }.padding(24).background { PanelBackdrop(radius: 24, video: true) }
                        .allowsHitTesting(false)
                }
                if let panel = player.panel, let status = player.status {
                    Color.clear.contentShape(Rectangle()).onTapGesture { player.panel = nil }
                    let bottom: CGFloat = player.showTransport && !statsOnly && geo.size.height > 540 ? transportHeight : 16
                    let limit = max(1, geo.size.height - bottom - 60)
                    PlayerOptions(panel: panel, status: status, limit: limit)
                        .frame(width: min(340, geo.size.width - 28))
                        .background { PanelBackdrop(radius: 19, video: true) }
                        .padding(.trailing, 14).padding(.bottom, bottom)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                        .transition(.opacity)
                }
                if viewer.hosting, player.panel != .party, let guest = viewer.timeline?.asking {
                    // Stays up without the controls until it's answered. The party panel shows it too.
                    PauseRequest(guest: guest).padding(18)
                        .background { PanelBackdrop(radius: 14, video: true) }
                        .padding(.trailing, 20 + (player.panel == nil ? 0 : 354)).padding(.bottom, transportHeight)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                }
                if let offer = player.status?.upNext {
                    // Beside an open panel when there's room. Otherwise the panel covers it.
                    let beside: CGFloat = player.panel == nil ? 0 : 354
                    let width = min(450, geo.size.width - 40 - beside)
                    if width >= 300 {
                        UpNextCard(offer: offer, still: width >= 400)
                            .frame(width: width)
                            .padding(.trailing, 20 + beside).padding(.bottom, transportHeight)
                            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                            .transition(.opacity)
                    }
                }
                if let hold = player.hold ?? player.tapped {
                    VStack(spacing: 13) {
                        ZStack {
                            Circle().stroke(.white.opacity(0.19), lineWidth: 6)
                            Circle().trim(from: 0, to: player.fraction).stroke(.white, style: .init(lineWidth: 6, lineCap: .round))
                                .rotationEffect(.degrees(-90))
                            Text(host.shortcut(hold.rawValue)?.keys.first?.label ?? "").font(.cue(36, .bold))
                                .lineLimit(1).minimumScaleFactor(0.3).padding(10)
                        }.frame(width: 79, height: 79)
                        Text(host.shortcut(hold.rawValue)?.name ?? "").font(.cue(17, .bold))
                    }.padding(25).background { PanelBackdrop(radius: 24, video: true) }
                        .allowsHitTesting(false)
                }
            }
            .animation(reduced ? nil : .easeOut(duration: 0.22), value: waiting)
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: controls)
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: player.showTransport)
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: player.panel)
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: player.status?.upNext == nil)
            .onChange(of: inset, initial: true) { subtitleInset(inset) }
            .onDisappear { subtitleInset(0) }
            .onChange(of: player.showStats) {
                if player.showStats && statsWidth < 340 && player.panel == .settings { player.closePanel() }
            }
            .environment(\.colorScheme, .dark).foregroundStyle(.white)
        }
    }

    private func subtitleInset(_ percent: Int) {
        guard let ticket = player.ticket else { return }
        // A layout change must not count as input and wake the controls.
        host.send("control", ["ticket": ticket, "name": "subtitle_inset", "value": percent])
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
            Tool("command", "Commands", tip: host.tip("Commands", "commands")) { player.cancelHold(); viewer.catalog.openPalette() }
            if viewer.timeline != nil || viewer.group != nil { Tool("party", "Group controls") { player.panel = .party } }
            else if player.canCast && host.castable { Tool("cast", "Cast") { player.panel = .cast } }
        }
        .padding(.leading, 86).padding(.trailing, 20).padding(.top, 13).padding(.bottom, 50)
        .background { ProgressiveEdge(edge: .top, video: true).gesture(WindowDragGesture()) }
    }
}

private struct UpNextCard: View {
    @Environment(Playback.self) private var player
    @Environment(Viewer.self) private var viewer
    @Environment(\.displayScale) private var scale
    let offer: UpNext
    let still: Bool

    private var heading: String {
        if offer.asking { return "Still watching?" }
        guard let left = offer.remainingMs else { return "Next episode" }
        return "Next episode in \((left + 999) / 1000) s"
    }

    var body: some View {
        HStack(spacing: 14) {
            if still, let next = player.next {
                let size = CGSize(width: 138, height: 78)
                let key = Artwork.Key(id: next.id, wide: false, revision: next.posterRevision, size: size, scale: scale)
                if !viewer.artwork.frame(key).missing {
                    Picture(id: next.id, revision: next.posterRevision)
                        .frame(width: size.width, height: size.height).clipShape(RoundedRectangle(cornerRadius: 9))
                }
            }
            VStack(alignment: .leading, spacing: 0) {
                Text(heading).font(.cue(13, .semibold)).monospacedDigit().opacity(0.8)
                if let next = player.next {
                    Text((next.number.map { "Episode \($0) · " } ?? "") + next.title)
                        .font(.cue(16, .semibold)).lineLimit(2).padding(.top, 2)
                }
                if let left = offer.remainingMs, offer.totalMs > 0 {
                    let share = CGFloat(left) / CGFloat(offer.totalMs)
                    Capsule().fill(.white.opacity(0.19)).frame(height: 3).overlay(alignment: .leading) {
                        GeometryReader { geo in Capsule().fill(.white).frame(width: geo.size.width * share) }
                    }.padding(.top, 9).accessibilityHidden(true)
                }
                HStack(spacing: 8) {
                    Action(offer.asking ? "Keep watching" : "Play now", "play", primary: true) { player.control("next") }
                    Action(offer.asking ? "Not now" : "Cancel") { player.control("cancel_next") }
                }.padding(.top, 10)
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(14).background { PanelBackdrop(radius: 14, video: true) }
        .contentShape(Rectangle()).onTapGesture {}
        .accessibilityElement(children: .contain).accessibilityLabel("Up next")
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
                    if let target = status.skipIntroTo {
                        Action("Skip intro", "skip-next", primary: true) { player.control("seek", target) }
                    } else if let target = status.skipCreditsTo {
                        Action("Skip credits", "skip-next", primary: true) { player.control("seek", target) }
                    }
                }
            }
            if player.live && status.seekBounds == nil { Text("Live").font(.cue(15, .semibold)) }
            else { timeline }
            if compact { center }
            controls
        }
        .padding(.horizontal, compact ? 16 : 34).padding(.bottom, compact ? 14 : 22).padding(.top, 40)
        .background { ProgressiveEdge(edge: .bottom, video: true) }
    }

    private var timeline: some View {
        HStack(spacing: 11) {
            let bounds = status.seekBounds ?? 0...1
            let position = min(bounds.upperBound, max(bounds.lowerBound, Int(scrubbing ?? Double(status.position))))
            let behind = bounds.upperBound - position
            Text(player.live ? (behind <= 6_000 ? "Live" : "−" + clock(behind)) : clock(position))
            Slider(value: Binding(get: { Double(position) }, set: { scrubbing = $0 }),
                   in: Double(bounds.lowerBound)...Double(bounds.upperBound)) { Text("Play position") } onEditingChanged: { editing in
                if !editing, let value = scrubbing {
                    player.control("seek", Int(value))
                    scrubbing = nil
                }
            }.labelsHidden().disabled(!player.canSeek).tint(.white)
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { player.timeline = $0 }
                .onDisappear { player.timeline = .null }
            if player.live {
                Tool("skip-next", "Go live", size: 14) { scrubbing = nil; player.control("go_live") }
                    .disabled(!player.canSeek || (!status.paused && behind <= 6_000))
            } else { Text("−" + clock(behind)) }
        }.font(.cue(13, .medium))
    }

    private var controls: some View {
        ZStack {
            HStack(spacing: 3) {
                Tool(status.muted ? "mute" : "volume", status.muted ? "Unmute" : "Mute", size: 21, tip: host.tip(status.muted ? "Unmute" : "Mute", "mute")) { player.control("mute", !status.muted) }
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
                    .opacity(player.volumeMoved || player.volume > 100 ? 1 : 0).accessibilityHidden(true)
                Spacer(minLength: 0)
                if !status.casting {
                    Tool("audio", "Audio", size: 21) { player.panel = .audio }
                    Tool("subtitles", "Subtitles", size: 21) { player.panel = .subtitles }
                    Tool("settings", "Playback settings", size: 21) { player.panel = .settings }
                }
                Tool("arrow.up.left.and.arrow.down.right", "Full screen", tip: host.tip("Full screen", "fullscreen")) { NSApp.keyWindow?.toggleFullScreen(nil) }
            }
            if !compact { center }
        }
    }

    private var center: some View {
        HStack(spacing: 15) {
            if player.canSeek { Tool("back-\(player.skipBack)", "Back \(player.skipBack) seconds", size: 26) { player.seek(-1_000 * player.skipBack) } }
            let pause = player.guest ? "Ask to pause" : status.paused ? "Play" : "Pause"
            Tool(status.paused ? "play" : "pause", pause, size: 30, tip: host.tip(pause, "pause")) {
                player.control("pause", !status.paused)
            }.foregroundStyle(.black).background(.white, in: Circle()).disabled(status.ended)
            if player.canSeek { Tool("forward-\(player.skipForward)", "Forward \(player.skipForward) seconds", size: 26) { player.seek(1_000 * player.skipForward) } }
            if status.hasNext && !player.guest { Tool("skip-next", "Next episode", size: 22, tip: host.tip("Next episode", "next")) { player.control("next") } }
        }
    }
}

private struct PlayerOptions: View {
    @Environment(Playback.self) private var player
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    let panel: PlayerPanel
    let status: Status
    let limit: CGFloat
    @State private var trackHeight: CGFloat = 0

    private var fitsContent: Bool { panel == .audio || panel == .subtitles || panel == .tracks || panel == .settings }

    var body: some View {
        VStack(spacing: 12) {
            HStack {
                Text(panel.rawValue).font(.cue(19, .bold))
                Spacer()
                if panel == .settings && player.canUsePictureInPicture {
                    Tool("pip.enter", "Picture in Picture") { (NSApp.delegate as? Desktop)?.startPictureInPicture() }
                }
                Tool("close-player", "Close", action: player.closePanel)
            }
            if panel == .party {
                ViewThatFits(in: .vertical) {
                    Together().fixedSize(horizontal: false, vertical: true)
                    ScrollView { Together() }
                }
            } else {
                ScrollViewReader { proxy in ScrollView {
                VStack(alignment: .leading, spacing: panel == .settings ? 7 : 12) {
                    switch panel {
                    case .audio, .subtitles: tracks(audio: panel == .audio)
                    case .tracks:
                        Text("Audio").font(.cue(14, .semibold)).accessibilityAddTraits(.isHeader)
                        tracks(audio: true)
                        Text("Subtitles").font(.cue(14, .semibold)).accessibilityAddTraits(.isHeader)
                        tracks(audio: false)
                    case .settings: settings
                    case .library: LibraryDefaults()
                    case .shortcuts: ShortcutEditor()
                    case .party: EmptyView()
                    case .cast:
                        ForEach(host.receivers) { receiver in
                            Action(receiver.name, "cast") { player.control("cast", receiver.id); player.panel = nil }
                        }
                        if host.networkRefused {
                            Text(Host.networkHelp)
                            Action("Open System Settings") { host.openNetworkSettings() }
                        } else {
                            if host.receivers.isEmpty { Text("No Cast devices found") }
                            Action("Search again", "refresh") { host.send("receivers") }
                        }
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                    .onGeometryChange(for: CGFloat.self, of: { $0.size.height }) {
                        if fitsContent { trackHeight = $0 }
                    }
            }.modifier(ScrollEdges()).environment(\.scroller, proxy)
                .frame(height: fitsContent && trackHeight > 0 ? min(trackHeight, max(1, limit - 76)) : nil)
                }
            }
        }.padding(17)
            .frame(height: panel == .party || fitsContent && trackHeight > 0 ? nil : min(panel == .library ? 352 : 404, limit))
            .frame(maxHeight: panel == .party ? limit : nil)
    }

    @ViewBuilder private func tracks(audio: Bool) -> some View {
        let choices = player.tracks.filter { $0.kind == (audio ? "Audio" : "Subtitle") }
        if !audio { trackRow("Off", id: 0, selected: status.subtitles == nil || status.subtitles == 0, audio: false) }
        if audio && choices.isEmpty { Text("No audio tracks") }
        ForEach(choices) { track in
            trackRow(track.label, id: track.id, selected: track.id == (audio ? status.audio : status.subtitles), audio: audio)
        }
        if audio {
            if !status.casting, status.seriesAudioAvailable {
                Button("Use audio language for series") { player.control("series_audio", true) }
                    .disabled(status.audio == nil)
                if status.seriesAudioSaved {
                    Button("Use library audio for series") { player.control("series_audio", false) }
                }
            }
            adjustment("Delay", name: "audio_delay")
        } else {
            if player.onlineSubtitles && !status.casting {
                Picker("Language", selection: Bindable(player).subtitleLanguage) {
                    ForEach(host.player?.languages ?? []) { language in
                        Text(language.name).tag(language.code)
                    }
                }
                Button("Find subtitles") { player.control("find_subtitles", player.subtitleLanguage) }
                    .disabled(["Searching…", "Downloading…"].contains(player.subtitleMessage))
                if player.stremioSubtitles {
                    Text("Stremio receives the IMDb ID and, for series, the season and episode numbers.")
                    Button("Search OpenSubtitles via Stremio") { player.control("find_stremio_subtitles", player.subtitleLanguage) }
                        .disabled(["Searching…", "Downloading…"].contains(player.subtitleMessage))
                }
                if !player.subtitleMessage.isEmpty { Text(player.subtitleMessage) }
                ForEach(Array(player.subtitleMatches.enumerated()), id: \.offset) { result in
                    Button(result.element) { player.control("use_subtitle", result.offset) }
                }
                if let websites = player.subtitleWebsites {
                    Text(websites.isEmpty ? "Browser search unavailable for this title" : "Opens in your browser and shares the title and any season and episode numbers.")
                    ForEach(websites) { site in Link("Search \(site.name)", destination: site.url) }
                }
            }
            adjustment("Delay", name: "sub_delay")
            if !status.casting, let options = host.player?.subtitleChoices {
                ForEach(options) { option in
                    option.picker(option.label, selected: status.subtitleStyle[option.id] ?? 0) {
                        player.control(option.id, $0)
                    }
                }
            }
        }
    }

    private func trackRow(_ label: String, id: Int, selected: Bool, audio: Bool) -> some View {
        Button { player.control(audio ? "audio" : "subtitles", id) } label: {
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
        if !player.qualities.isEmpty {
            if status.switching {
                HStack { Text("Quality"); Spacer(); Text("Switching…").foregroundStyle(.secondary) }
            } else {
                Picker("Quality", selection: Binding(get: { status.quality }, set: { player.control("quality", $0.rawValue) })) {
                    ForEach([.original] + player.qualities, id: \.self) { Text($0.label).tag($0) }
                }
            }
        }
        VStack(alignment: .leading, spacing: 6) {
            ShaderPicker(choice: Binding(get: { status.video?.shaderRequested ?? status.shader },
                                         set: { player.control("shader", $0) }), playback: true)
            if let info = status.video, info.shaderState != "off" {
                Text(info.effect).font(.cue(14, .medium))
                if let error = info.shaderError { Text(error).foregroundStyle(.secondary) }
            }
        }
        if !player.live {
            if player.solo && !status.casting {
                if let timers = host.player?.sleepTimers {
                    Picker("Sleep timer", selection: Binding(get: { status.sleepTimer }, set: { player.control("sleep_timer", $0) })) {
                        ForEach(timers) { Text($0.label).tag($0.value) }
                    }
                }
                Picker("Speed", selection: Binding(get: { status.speed }, set: { player.control("speed", $0) })) {
                    ForEach(Set([0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 3, 4, status.speed]).sorted(), id: \.self) {
                        Text($0.formatted(.number.precision(.fractionLength(0...2))) + "×").tag($0)
                    }
                }
            }
            HStack {
                Text("Chapters")
                Spacer()
                Tool("skip-previous", "Previous chapter", size: 14) { player.control("chapter_previous") }
                Tool("skip-next", "Next chapter", size: 14) { player.control("chapter_next") }
            }.disabled(!player.canSeek || !player.solo || status.casting)
            ForEach(Array(player.chapters.enumerated()), id: \.offset) { index, chapter in
                let name = chapter.name.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
                    ?? "Chapter \(index + 1)"
                Button { player.control("seek", chapter.start) } label: {
                    HStack {
                        if let image = chapter.image {
                            Picture(id: image, wide: true).frame(width: 96, height: 54)
                        }
                        Text("\(clock(chapter.start)) · \(name)")
                    }
                }.disabled(!player.canSeek)
            }
            if let intro = player.intro, intro.count == 2 {
                Button("\(clock(intro[0])) · Introduction") { player.control("seek", intro[0]) }.disabled(!player.canSeek)
            }
            if let credits = player.credits, credits.count == 2 {
                Button("\(clock(credits[0])) · Credits") { player.control("seek", credits[0]) }.disabled(!player.canSeek)
            }
        }
        if !status.casting {
            if let sizes = host.player?.pictureSizes {
                Picker("Picture size", selection: Binding(get: { status.pictureSize }, set: { player.control("picture_size", $0) })) {
                    ForEach(sizes, id: \.self) { Text($0).tag($0) }
                }
            }
            if status.dialogueAvailable, let levels = host.player?.dialogueLevels {
                Picker("Dialogue boost", selection: Binding(get: { status.dialogueBoost }, set: { player.control("dialogue_boost", $0) })) {
                    ForEach(levels, id: \.self) { Text($0).tag($0) }
                }
            }
            adjustment("Brightness", name: "brightness")
            adjustment("Contrast", name: "contrast")
            adjustment("Gamma", name: "gamma")
            adjustment("Saturation", name: "saturation")
        }
        HStack {
            if !player.live { Button("Library defaults") { player.panel = .library } }
            Button("Keyboard shortcuts") { player.panel = .shortcuts }
        }.controlSize(.large)
    }
}
