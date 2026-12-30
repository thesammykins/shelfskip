import SwiftUI

struct Together: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var endpoint = ""
    @State private var invite = ""
    @State private var name = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if !viewer.player.active { Text("Watch Together").font(.cue(30, .bold)) }
            if let room = viewer.timeline {
                Text("\(room.ready) of \(room.seats) ready").font(.cue(18, .semibold))
                if let code = viewer.invite { Text(code).textSelection(.enabled) }
                if viewer.hosting {
                    if room.requested {
                        Text("Pause requested")
                        HStack {
                            Button("Accept") { viewer.party("answer", true) }
                            Button("Decline") { viewer.party("answer", false) }
                        }
                    }
                    if room.start == nil {
                        Button("Play together") { viewer.party("play") }
                        if room.ready < room.seats { Button("Play anyway") { viewer.party("play_anyway") } }
                    } else { Button("Pause") { viewer.party("pause") } }
                } else { Button("Ask to pause") { viewer.party("request") } }
                Button("Leave party") { host.send("leave_party") }
            } else if let group = viewer.group {
                Text(group.name).font(.cue(19, .semibold))
                Text(group.participants.joined(separator: ", "))
                Button("Next in queue") { host.send("sync", ["name": "next"]) }
                Button("Leave SyncPlay") { host.send("sync", ["name": "leave"]) }
            } else if !viewer.player.active {
                TextField("Party server address", text: $endpoint)
                TextField("Invitation code", text: $invite)
                Action(invite.isEmpty ? "Host a party" : "Join party", "party") {
                    viewer.hosting = invite.isEmpty
                    var fields: Message = ["endpoint": endpoint]
                    if !viewer.hosting { fields["invite"] = invite }
                    host.send("party", fields)
                }.disabled(endpoint.isEmpty)
                if viewer.jellyfin || viewer.paired {
                    HStack {
                        Text("Jellyfin SyncPlay").font(.cue(21, .bold))
                        Spacer()
                        Tool("refresh", "Refresh groups") { host.send("sync", ["name": "list"]) }
                    }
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
            .onAppear {
                if (viewer.jellyfin || viewer.paired) && viewer.timeline == nil && viewer.group == nil { host.send("sync", ["name": "list"]) }
            }
    }
}
