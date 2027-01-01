import SwiftUI

struct CommandPalette: View {
    @Environment(Catalog.self) private var catalog
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(Playback.self) private var player
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var query = ""
    private var index: Int { catalog.paletteIndex }
    @FocusState private var focused: Bool
    @State private var pointer = NSEvent.mouseLocation

    private struct Option {
        let group, label, icon, hint: String
        let art: String?
        /// Shows the shortcut list instead of closing.
        var help = false
        let action: () -> Void
    }

    /// The player actions worth showing before anyone types. The rest wait for a search.
    private static let common: Set = ["pause", "next", "mute", "fullscreen", "stats", "slower", "faster", "stop", "watched_next", "unwatched_stop"]

    private var choices: [Option] {
        var options: [Option] = []
        let terms = query.lowercased().split(separator: " ")
        func add(_ group: String, _ label: String, _ icon: String, _ hint: String = "", words: String = "", art: String? = nil,
                 match: Bool = false, help: Bool = false, action: @escaping () -> Void) {
            let text = [label, hint, group, words].joined(separator: " ").lowercased()
            if match || terms.allSatisfy(text.contains) {
                options.append(Option(group: group, label: label, icon: icon, hint: hint, art: art, help: help, action: action))
            }
        }
        if catalog.paletteHelp {
            let places: [Shortcut.Place] = player.shown ? [.player, .everywhere, .browsing] : [.browsing, .everywhere, .player]
            for place in places {
                for shortcut in host.shortcuts where shortcut.place == place && (!player.shown || place != .player || player.available(shortcut)) {
                    add(place.name, shortcut.name, "keyboard", shortcut.label, words: shortcut.words + " change") { edit(shortcut.id) }
                }
            }
            return options
        }
        let list = host.shortcut("shortcuts")
        add("Help", "Keyboard shortcuts", "keyboard", list?.hint ?? "", words: "shortcuts rebind " + (list?.words ?? ""), help: true) {}
        if player.shown {
            let group = "Now playing"
            if let status = player.status {
                for shortcut in host.shortcuts where shortcut.place == .player && player.available(shortcut) {
                    guard !terms.isEmpty || Self.common.contains(shortcut.id) else { continue }
                    add(group, name(shortcut, status), icon(shortcut, status), shortcut.hint, words: shortcut.name + " " + shortcut.words) { player.perform(shortcut) }
                }
                if status.casting { add(group, "Play here", "play") { player.control("play_here") } }
                else {
                    add(group, "Audio", "audio") { player.panel = .audio }
                    add(group, "Subtitles", "subtitles") { player.panel = .subtitles }
                    add(group, "Playback settings", "settings") { player.panel = .settings }
                    if viewer.timeline != nil || viewer.group != nil { add(group, "Watch Together", "party", words: "group party") { player.panel = .party } }
                }
                if player.canCast { cast { player.control("cast", $0) } }
                if !player.live && !status.casting {
                    add("Settings", "Library settings", "library", host.shortcut("settings")?.hint ?? "", words: "preferences options") { player.panel = .library }
                }
            }
            add("Go to", "Back to library", "back", "Esc") { host.send("stop") }
            return options
        }
        if catalog.accessDenied {
            add("Go to", "Downloads", "download") { catalog.go(.downloads) }
            add("Go to", "Home", "home") { catalog.go(.home) }
            if !viewer.jellyfin {
                add("Account", "Switch server", "library") { host.authenticate("servers") }
                add("Account", "Switch user", "account", "Plex Home") { host.authenticate("users") }
            }
            add("Account", "Sign out", "sign-out") { host.authenticate("sign_out") }
            return options
        }
        let home = catalog.home
        var seen = Set<String>()
        if let title = catalog.detail?.item {
            seen.insert(title.id)
            let saved = home?.watchlist.contains { $0.id == title.id } == true
            add(title.name, title.action, "play", title.action == "Resume" ? clock(title.resume) : "", words: "play " + title.title) { catalog.play(title) }
            if title.resume > 0 { add(title.name, "Start over", "start-over", words: "beginning restart") { catalog.play(title, fromStart: true) } }
            add(title.name, title.watched ? "Mark unwatched" : "Mark watched", "watched", words: "seen") {
                host.send("watched", ["id": title.id, "value": !title.watched])
            }
            add(title.name, saved ? "Remove from Watchlist" : "Add to Watchlist", saved ? "bookmark" : "bookmark-add", words: "save") {
                host.send("watchlist", ["id": title.id, "value": !saved])
            }
            add(title.name, "Download", "download", words: "offline save") { viewer.download(title) }
        }
        if viewer.castSearchTitle != nil { cast { viewer.castTitle(to: $0) } }
        let resumed = (home?.resume ?? []).sorted { ($0.lastPlayed ?? 0) > ($1.lastPlayed ?? 0) }
        for item in resumed + catalog.matches where item.resume > 0 && !item.watched && seen.insert(item.id).inserted {
            let label = [item.edition, clock(item.resume)].compactMap { $0 }.joined(separator: " · ")
            add("Resume", "Resume " + item.name, "play", label) { catalog.play(item) }
        }
        for page in catalog.destinations { add("Go to", page.name, page.icon, words: "open") { catalog.go(page) } }
        for (id, icon) in [("search", "search"), ("refresh", "refresh"), ("back", "back"), ("forward", "chevron")] {
            guard let shortcut = host.shortcut(id), id != "back" || !catalog.history.isEmpty, id != "forward" || !catalog.forward.isEmpty else { continue }
            add("Go to", shortcut.name, icon, shortcut.hint, words: shortcut.words) {
                switch id {
                case "search": catalog.go(.search(query)); catalog.searchFocus += 1
                case "refresh": catalog.refresh()
                case "back": catalog.back()
                default: catalog.advance()
                }
            }
        }
        let settings = host.shortcut("settings")
        add("Settings", "Settings", "settings", settings?.hint ?? "", words: "buffer theme video output library " + (settings?.words ?? "")) { catalog.go(.settings) }
        add("Settings", "Hold time", "clock", "\(host.holdSeconds) s", words: "adjust duration") {
            catalog.settingsPage = .accessibility
            catalog.go(.settings)
        }
        add("Settings", viewer.paired ? "Manage combined libraries" : "Add a server", "library") {
            if viewer.paired { host.authenticate("sources") } else { host.login = .providers }
        }
        guard !terms.isEmpty else { return options }
        seen.removeAll()
        let items = catalog.matches + (home?.recent ?? []) + (home?.resume ?? []) + (catalog.page?.items ?? [])
        for title in items where seen.insert(title.id).inserted {
            add("Titles", title.name, "movies", title.metadata, art: title.poster ?? title.id,
                match: catalog.matches.contains { $0.id == title.id }) { catalog.open(title) }
        }
        var people = Set<String>()
        for person in catalog.people {
            if let id = person.id, people.insert(id).inserted {
                add("People", person.name, "account", person.role, art: person.portrait) { catalog.go(.related("person", id, person.name)) }
            }
        }
        return options

        func cast(_ start: @escaping (String) -> Void) {
            for receiver in host.receivers { add("Cast", "Cast to " + receiver.name, "cast", words: "device tv") { start(receiver.id) } }
            if host.receivers.isEmpty { add("Cast", "Look for Cast devices", "cast", words: "tv") { host.send("receivers") } }
        }
    }

    private func name(_ shortcut: Shortcut, _ status: Status) -> String {
        switch shortcut.id {
        case "pause": player.guest ? "Ask to pause" : status.paused ? "Play" : "Pause"
        case "mute": status.muted ? "Unmute" : "Mute"
        case "stats": player.showStats ? "Hide playback stats" : "Show playback stats"
        default: shortcut.name
        }
    }

    private func icon(_ shortcut: Shortcut, _ status: Status) -> String {
        switch shortcut.id {
        case "pause": status.paused ? "play" : "pause"
        case "mute": status.muted ? "volume" : "mute"
        case "next", "chapter_next": "skip-next"
        case "chapter_previous": "skip-previous"
        case "fullscreen": "arrow.up.left.and.arrow.down.right"
        case "slower", "faster", "speed_normal", "speed_half", "speed_double": "speed"
        case "stop": "close-player"
        case "watched_next": "watched"
        case "unwatched_stop": "not-watched"
        case let id where id.hasPrefix("subtitle"): "subtitles"
        case let id where id.hasPrefix("audio") || id.hasPrefix("volume"): "audio"
        default: "info"
        }
    }

    private func edit(_ id: String) {
        if player.shown { player.panel = .shortcuts } else { catalog.go(.settings) }
        host.startCapture(id)
    }

    private func choose(_ option: Option) {
        if option.help {
            query = ""
            catalog.openPalette(help: true)
            return
        }
        catalog.palette = false
        option.action()
    }

    private func announce(_ options: [Option]) {
        guard options.indices.contains(index) else { return }
        let option = options[index]
        AccessibilityNotification.Announcement("\(option.label), \(option.hint), \(index + 1) of \(options.count)").post()
    }

    var body: some View {
        let options = choices
        ZStack {
            Color.black.opacity(0.46).onTapGesture { catalog.palette = false }
            VStack(spacing: 12) {
                HStack(spacing: 12) {
                    CueIcon(name: "search", size: 22)
                    TextField(catalog.paletteHelp ? "Find a shortcut" : catalog.accessDenied || player.shown ? "Actions" : "Titles, places and actions", text: $query)
                        .font(.cue(19)).textFieldStyle(.plain)
                        .focused($focused).onAppear { focused = true }
                        .onChange(of: query) { catalog.paletteIndex = 0; if !player.shown && !catalog.paletteHelp { catalog.suggest(query) } }
                        .onSubmit { if options.indices.contains(index) { choose(options[index]) } }
                        .onChange(of: options.count, initial: true) {
                            catalog.paletteCount = options.count
                            if index >= options.count { catalog.paletteIndex = 0 }
                            AccessibilityNotification.Announcement(options.count == 1 ? "1 result" : "\(options.count) results").post()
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
                                if i == 0 || options[i - 1].group != option.group {
                                    Text(option.group).font(.cue(12, .semibold)).foregroundStyle(.secondary).lineLimit(1)
                                        .frame(maxWidth: .infinity, alignment: .leading).padding(.leading, 10).padding(.top, i == 0 ? 0 : 10)
                                        .accessibilityAddTraits(.isHeader)
                                }
                                Button { choose(option) } label: {
                                    HStack(spacing: 12) {
                                        if let art = option.art { Picture(id: art).frame(width: 23, height: 31).clipShape(RoundedRectangle(cornerRadius: 4)) }
                                        else { CueIcon(name: option.icon, size: 19).frame(width: 23) }
                                        Text(option.label).font(.cue(15, .medium)).layoutPriority(1)
                                        Spacer()
                                        Text(option.hint).font(.cue(13)).opacity(0.8)
                                    }.lineLimit(1).padding(.horizontal, 10).frame(height: 41)
                                        .foregroundStyle(index == i ? Color.white : .primary)
                                        .background(index == i ? Color.blue : .clear, in: RoundedRectangle(cornerRadius: 10))
                                        .contentShape(Rectangle())
                                }.buttonStyle(.plain).id(i).accessibilityLabel(option.hint.isEmpty ? option.label : option.label + ", " + option.hint)
                                    .accessibilityAddTraits(index == i ? .isSelected : []).onContinuousHover { phase in
                                    // Rows opening or scrolling under a still pointer must not take the selection from the keyboard.
                                    if case .active = phase, NSEvent.mouseLocation != pointer {
                                        pointer = NSEvent.mouseLocation
                                        catalog.paletteIndex = i
                                    }
                                }
                            }
                        }.animation(reduced ? nil : .easeInOut(duration: 0.22), value: catalog.suggesting)
                    }.modifier(ScrollEdges()).onChange(of: index) { proxy.scrollTo(index); announce(options) }
                }
            }.padding(13).frame(maxWidth: 560, maxHeight: 416)
                .background { PanelBackdrop(radius: 23) }
                .padding(26)
        }
    }
}
