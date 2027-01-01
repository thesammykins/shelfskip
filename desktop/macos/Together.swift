import SwiftUI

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
