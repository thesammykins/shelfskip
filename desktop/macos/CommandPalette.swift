import SwiftUI

struct CommandPalette: View {
    @Environment(Catalog.self) private var catalog
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(Playback.self) private var player
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var query = ""
    private var index: Int { catalog.paletteIndex }
    @FocusState private var focused: Bool

    private struct Option {
        let label, icon, hint: String
        let art: String?
        let action: () -> Void
    }

    private var choices: [Option] {
        var options: [Option] = []
        func add(_ label: String, _ icon: String, _ hint: String = "", art: String? = nil,
                 match: Bool = false, action: @escaping () -> Void) {
            if query.isEmpty || match || (label + " " + hint).localizedCaseInsensitiveContains(query) {
                options.append(Option(label: label, icon: icon, hint: hint, art: art, action: action))
            }
        }
        if player.active {
            if let status = player.status {
                add(player.guest ? "Ask to pause" : status.paused ? "Play" : "Pause", status.paused ? "play" : "pause", "Space") { player.control("pause", !status.paused) }
                if !status.casting {
                    add("Audio", "audio") { player.panel = .audio }
                    add("Subtitles", "subtitles") { player.panel = .subtitles }
                    add("Playback settings", "settings") { player.panel = .settings }
                    add(player.showStats ? "Hide playback stats" : "Show playback stats", "info", "I") { player.showStats.toggle() }
                    if player.canSeek {
                        add("Next chapter", "skip-next", "Page Up") { player.control("chapter_next") }
                        add("Previous chapter", "skip-previous", "Page Down") { player.control("chapter_previous") }
                    }
                    if viewer.timeline != nil || viewer.group != nil { add("Group controls", "party") { player.panel = .party } }
                    else if player.canCast { add("Cast to a device", "cast") { player.panel = .cast } }
                    if status.hasNext && !player.guest { add("Play next", "skip-next") { player.control("next") } }
                    if !player.live { add("Library settings", "library", "⌘,") { player.panel = .library } }
                } else { add("Play here", "play") { player.control("play_here") } }
                add("Keyboard shortcuts", "keyboard") { player.panel = .shortcuts }
                add(status.muted ? "Unmute" : "Mute", status.muted ? "volume" : "mute", "M") { player.control("mute", !status.muted) }
                add("Full screen", "arrow.up.left.and.arrow.down.right", "F") { NSApp.keyWindow?.toggleFullScreen(nil) }
            }
            add("Back to library", "back", "Esc") { host.send("stop") }
            return options
        }
        if catalog.accessDenied {
            add("Downloads", "download") { catalog.go(.downloads) }
            add("Home", "home") { catalog.go(.home) }
            if !viewer.jellyfin {
                add("Switch server", "library") { host.authenticate("servers") }
                add("Switch user", "account", "Plex Home") { host.authenticate("users") }
            }
            add("Sign out", "sign-out") { host.authenticate("sign_out") }
            return options
        }
        let home = catalog.home
        var seen = Set<String>()
        let resumed = (home?.resume ?? []).sorted { ($0.lastPlayed ?? 0) > ($1.lastPlayed ?? 0) }
        let candidates = resumed + [catalog.detail?.item].compactMap { $0 } + catalog.matches
        for item in candidates where item.resume > 0 && !item.watched && seen.insert(item.id).inserted {
            let label = [item.edition, clock(item.resume)].compactMap { $0 }.joined(separator: " · ")
            add("Resume " + item.name, "play", label) { catalog.play(item) }
        }
        if let item = catalog.detail?.item ?? home?.featured.first, item.playable, !seen.contains(item.id) {
            add("Play " + item.name, "play") { catalog.play(item) }
        }
        add("Search library", "search", "⌘F") { catalog.go(.search(query)); catalog.searchFocus += 1 }
        if let title = catalog.detail?.item {
            add("Download original", "download") { viewer.download(title) }
            if player.solo { add("Cast to a device", "cast") { viewer.pendingPanel = .cast; catalog.play(title) } }
        }
        add("Library settings", "settings", "⌘,") { catalog.go(.settings) }
        add("Keyboard shortcuts", "keyboard") { catalog.go(.settings) }
        add("Adjust hold duration", "clock", "\(host.holdSeconds) s") { catalog.go(.settings) }
        add(viewer.paired ? "Manage combined libraries" : "Add a server", "library") {
            if viewer.paired { host.authenticate("sources") } else { host.login = .providers }
        }
        for page in catalog.destinations { add(page.name, page.icon, "Go to") { catalog.go(page) } }
        seen.removeAll()
        let items = catalog.matches + (home?.recent ?? []) + (home?.resume ?? []) + (catalog.page?.items ?? [])
        for title in items where seen.insert(title.id).inserted {
            add(title.name, "movies", title.metadata, art: title.poster ?? title.id,
                match: catalog.matches.contains { $0.id == title.id }) { catalog.open(title) }
        }
        var people = Set<String>()
        for person in catalog.people {
            if let id = person.id, people.insert(id).inserted {
                add(person.name, "account", person.role, art: person.portrait) { catalog.go(.related("person", id, person.name)) }
            }
        }
        return options
    }

    private func choose(_ option: Option) {
        catalog.palette = false
        option.action()
    }

    var body: some View {
        let options = choices
        ZStack {
            Color.black.opacity(0.46).onTapGesture { catalog.palette = false }
            VStack(spacing: 12) {
                HStack(spacing: 12) {
                    CueIcon(name: "search", size: 22)
                    TextField(catalog.accessDenied ? "Actions…" : "Titles, people or actions…", text: $query)
                        .font(.cue(19)).textFieldStyle(.plain)
                        .focused($focused).onAppear { focused = true }
                        .onChange(of: query) { catalog.paletteIndex = 0; if !player.active { catalog.suggest(query) } }
                        .onSubmit { if options.indices.contains(index) { choose(options[index]) } }
                        .onChange(of: options.count, initial: true) {
                            catalog.paletteCount = options.count
                            if index >= options.count { catalog.paletteIndex = 0 }
                        }
                    Tool("close-player", "Close") { catalog.palette = false }
                }.padding(.leading, 9)
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 2) {
                            if options.isEmpty {
                                if catalog.suggesting {
                                    ForEach(0..<3, id: \.self) { _ in Placeholder().frame(height: 41) }
                                } else { Text("No matches").padding(20) }
                            }
                            ForEach(options.indices, id: \.self) { i in
                                let option = options[i]
                                Button { choose(option) } label: {
                                    HStack(spacing: 12) {
                                        if let art = option.art { Picture(id: art).frame(width: 23, height: 31).clipShape(RoundedRectangle(cornerRadius: 4)) }
                                        else { CueIcon(name: option.icon, size: 19).frame(width: 23) }
                                        Text(option.label).font(.cue(15, .medium)).layoutPriority(1)
                                        Spacer()
                                        Text(option.hint).font(.cue(13)).opacity(0.8)
                                    }.lineLimit(1).padding(.horizontal, 10).frame(height: 41)
                                        .background(index == i ? Color.blue : .clear, in: RoundedRectangle(cornerRadius: 10))
                                        .contentShape(Rectangle())
                                }.buttonStyle(.plain).id(i).onContinuousHover { phase in
                                    if case .active = phase { catalog.paletteIndex = i }
                                }
                            }
                        }.animation(reduced ? nil : .easeInOut(duration: 0.22), value: catalog.suggesting)
                    }.onChange(of: index) { proxy.scrollTo(index) }
                }
            }.padding(13).frame(maxWidth: 560, maxHeight: 416)
                .background(scheme == .dark ? Color(white: 0.14) : .white, in: RoundedRectangle(cornerRadius: 23))
                .padding(26)
        }
    }
}
