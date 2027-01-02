import SwiftUI

struct SeasonTogetherResponse: Decodable, Equatable {
    struct Source: Decodable, Equatable, Identifiable {
        struct Episode: Decodable, Equatable {
            let name: String
            let seriesName: String?
            let season, episode: Int?

            var caption: String {
                guard let season, let episode else { return name }
                return String(format: "S%02d E%02d · %@", season, episode, name)
            }
        }
        let id, provider, server: String
        let episode: Episode
    }
    let ticket: String
    let sources: [Source]?
    let error: String?
    let submitted: Bool?
}

struct SeasonTogetherButton: View {
    @Environment(Host.self) private var host
    @Environment(Viewer.self) private var viewer
    @Environment(\.layout) private var layout
    let season: String
    let episodes: [String]
    let copy: String?
    let response: SeasonTogetherResponse?

    private enum Form { case host, guest, sync }
    @State private var ticket: String?
    @State private var sources: [SeasonTogetherResponse.Source] = []
    @State private var selected = ""
    @State private var form: Form?
    @State private var endpoint = ""
    @State private var invite = ""
    @State private var name = ""
    @State private var busy = false
    @State private var error: String?
    @State private var contentHeight: CGFloat = 100
    @FocusState private var anchor: Bool

    private var source: SeasonTogetherResponse.Source? { sources.first { $0.id == selected } }
    private var trimmedInvite: String { invite.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var trimmedEndpoint: String { endpoint.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var trimmedName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        Tool("party", "Watch Together", action: open).focused($anchor)
            .popover(isPresented: Binding(get: { ticket != nil }, set: { if !$0 { close() } })) {
                let height = max(100, layout.window.height - 130)
                ScrollView {
                    content
                        .onGeometryChange(for: CGFloat.self, of: { $0.size.height }) { contentHeight = $0 }
                }.frame(width: 315, height: min(height, contentHeight))
                    .onExitCommand { if form != nil && !busy { form = nil } else { close() } }
            }
            .onChange(of: response) { _, event in
                guard let event, event.ticket == ticket else { return }
                if let sources = event.sources { self.sources = sources; selected = sources.first?.id ?? "" }
                error = event.error
                busy = event.submitted == true && !viewer.partyActive && viewer.group == nil
                if event.submitted == true { form = nil }
            }
            .onChange(of: viewer.partyActive) { _, _ in busy = false }
            .onChange(of: viewer.group != nil) { _, _ in busy = false }
            .onChange(of: host.notice) { _, notice in
                if busy, let notice { error = notice; busy = false }
            }
            .onDisappear { close(restoreFocus: false) }
    }

    private var content: some View {
        VStack(alignment: .leading, spacing: 12) {
                    HStack {
                        Text("Watch Together").font(.cue(18, .semibold))
                        Spacer()
                        Tool("close", "Close Watch Together") { close() }
                    }
                    if let error { Text(error).foregroundStyle(.secondary) }
                    if viewer.partyActive || viewer.group != nil {
                        if let room = viewer.timeline {
                            Text("\(room.ready) of \(room.seats) ready")
                            if viewer.hosting {
                                if let guest = room.asking { PauseRequest(guest: guest) }
                                if room.item != nil {
                                    Button(room.requested ? "Pause" : "Play together") {
                                        viewer.party(room.requested ? "pause" : "play")
                                    }
                                }
                            } else if room.request == "Pending" { Text("Asked to pause") }
                            else if room.requested { Button("Ask to pause") { viewer.party("request") } }
                        } else if let group = viewer.group { Text(group.name).font(.headline) }
                        else { Text("Connecting to party…") }
                        if viewer.hosting, let invite = viewer.invite {
                            Button("Copy invite") {
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(invite, forType: .string)
                            }
                        }
                        if viewer.partyActive { Button("Leave party") { host.send("leave_party"); close() } }
                        else { Button("Leave SyncPlay") { host.send("sync", ["name": "leave"]); close() } }
                    } else if let source {
                        if let show = source.episode.seriesName { Text(show).font(.headline) }
                        Text(source.episode.caption)
                        if sources.count == 1 {
                            LabeledContent("Play from", value: "\(source.provider) · \(source.server)")
                        } else {
                            Picker("Play from", selection: $selected) {
                                ForEach(sources) { Text("\($0.provider) · \($0.server)").tag($0.id) }
                            }.disabled(busy || form != nil)
                        }
                        controls(source).disabled(busy)
                    } else if error == nil { ProgressView() }
        }.padding(16)
    }

    @ViewBuilder private func controls(_ source: SeasonTogetherResponse.Source) -> some View {
        switch form {
        case .host, .guest:
            let guest = form == .guest
            let direct = guest && trimmedInvite.hasPrefix("shelfskip:")
            if guest { TextField("Direct invite or server code", text: $invite) }
            if !direct { TextField("Party server address", text: $endpoint) }
            HStack {
                Button(guest ? "Join party" : "Start party") {
                    var command: Message = ["action": "party", "endpoint": trimmedEndpoint]
                    if guest { command["invite"] = trimmedInvite }
                    run(command)
                }.disabled((guest && trimmedInvite.isEmpty) || (!direct && trimmedEndpoint.isEmpty))
                Button("Cancel") { form = nil }
            }
        case .sync:
            TextField("Group name", text: $name)
            HStack {
                Button("Create") { run(["action": "sync", "name": "create", "value": trimmedName]) }
                    .disabled(trimmedName.isEmpty)
                Button("Cancel") { form = nil }
            }
        case nil:
            VStack(alignment: .leading) {
                Button("Host directly") { run(["action": "party", "direct": true]) }
                Button("Host a party") { form = .host }
                Button("Join a party") { form = .guest }
                if source.provider == "Jellyfin" { Button("Jellyfin SyncPlay") { form = .sync } }
            }
        }
    }

    private func open() {
        guard ticket == nil else { return }
        let id = UUID().uuidString
        ticket = id
        var fields: Message = ["ticket": id, "season": season, "episodes": episodes]
        if let copy { fields["copy"] = copy }
        host.send("season_together_open", fields)
    }

    private func close(restoreFocus: Bool = true) {
        guard let ticket else { return }
        self.ticket = nil
        host.send("season_together_close", ["ticket": ticket])
        sources = []; selected = ""; form = nil; endpoint = ""; invite = ""; name = ""; busy = false; error = nil
        if restoreFocus { anchor = true }
    }

    private func run(_ command: Message) {
        guard let ticket, let source, !busy else { return }
        busy = true
        error = nil
        host.send("season_together_run", ["ticket": ticket, "source": source.id, "command": command])
    }
}

struct Together: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var endpoint = ""
    @State private var invite = ""
    @State private var name = ""
    private enum Role { case host, guest }
    private enum Field { case endpoint, invite }
    /// Hosting needs an address. Joining needs a code too.
    @State private var role: Role?
    @FocusState private var focused: Field?
    private var canSync: Bool { (viewer.jellyfin || viewer.paired) && !viewer.partyActive && viewer.group == nil }
    private var directInvite: Bool { invite.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("shelfskip:") }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if !viewer.player.shown { Text("Watch Together").font(.cue(30, .bold)) }
            if let room = viewer.timeline {
                Text("\(room.ready) of \(room.seats) ready").font(.cue(18, .semibold))
                if let code = viewer.invite {
                    HStack {
                        Text(code).textSelection(.enabled)
                        Tool("doc.on.doc", "Copy invite") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(code, forType: .string) }
                    }
                }
                if viewer.hosting {
                    if let guest = room.asking { PauseRequest(guest: guest) }
                    if room.item != nil {
                        if room.requested {
                            Button("Pause") { viewer.party("pause") }
                            if room.start == nil && room.ready < room.seats { Button("Play anyway") { viewer.party("play_anyway") } }
                        } else { Button("Play together") { viewer.party("play") } }
                    }
                } else if room.request == "Pending" { Text("Asked to pause") }
                else if room.requested { Button("Ask to pause") { viewer.party("request") } }
                Button("Leave party") { host.send("leave_party") }
            } else if viewer.partyActive {
                Text("Connecting to party…")
                Button("Leave party") { host.send("leave_party") }
            } else if let group = viewer.group {
                Text(group.name).font(.cue(19, .semibold))
                Text(group.participants.joined(separator: ", "))
                Button("Next in queue") { host.send("sync", ["name": "next"]) }
                Button("Leave SyncPlay") { host.send("sync", ["name": "leave"]) }
            } else if !viewer.player.shown {
                if let role {
                    if role == .guest { TextField("Direct invite or server code", text: $invite).focused($focused, equals: .invite).onAppear { focused = .invite } }
                    if role == .host || !directInvite {
                        TextField("Party server address", text: $endpoint).focused($focused, equals: .endpoint)
                            .onAppear { if role == .host { focused = .endpoint } }
                    }
                    HStack {
                        Action(role == .host ? "Start party" : "Join party", "party") {
                            var fields: Message = ["endpoint": endpoint]
                            if role == .guest { fields["invite"] = invite }
                            host.send("party", fields)
                        }.disabled(role == .host ? endpoint.isEmpty : invite.isEmpty || !directInvite && endpoint.isEmpty)
                        Action("Cancel") { self.role = nil }
                    }
                } else {
                    HStack {
                        Action("Host directly", "party") { host.send("party", ["direct": true]) }
                        Action("Host a party", "party") { role = .host }
                        Action("Join a party") { role = .guest }
                    }
                }
                if viewer.jellyfin || viewer.paired {
                    Text("Jellyfin SyncPlay").font(.cue(21, .bold))
                    HStack {
                        TextField("Group name", text: $name)
                        Button("Create") { host.send("sync", ["name": "create", "value": name]) }.disabled(name.isEmpty)
                    }
                    if let groups = viewer.groups {
                        ForEach(groups) { group in
                            Button("Join " + group.name) { host.send("sync", ["name": "join", "value": group.id]) }
                        }
                    } else { Placeholder().frame(height: 36) }
                }
            }
        }.textFieldStyle(.roundedBorder).controlSize(.large)
            .frame(maxWidth: 520, alignment: .leading).padding(.horizontal, layout.inset)
            .animation(reduced ? nil : .easeInOut(duration: 0.25), value: viewer.groups != nil)
            .task(id: canSync) {
                // Pause while an error is up, so an unreachable server doesn't repeat it.
                while canSync && !Task.isCancelled {
                    if viewer.groups == nil || host.notice == nil { host.send("sync", ["name": "list"]) }
                    do { try await Task.sleep(for: .seconds(10)) } catch { return }
                }
            }
    }
}

/// A guest is waiting for the host to answer.
struct PauseRequest: View {
    @Environment(Viewer.self) private var viewer
    let guest: String

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(guest.isEmpty ? "A guest asked to pause" : guest + " asked to pause").font(.cue(16, .semibold))
            HStack {
                Button("Allow") { viewer.party("answer", true) }
                Button("Decline") { viewer.party("answer", false) }
            }.controlSize(.large)
        }
    }
}
