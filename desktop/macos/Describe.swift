import SwiftUI

struct DescribeReply: Decodable {
    struct Match: Decodable {
        let title: String
        let local: Title?
    }
    let state: String
    let items: [Match]?
    let index: Int?
    var result_set: UInt64? = nil
}

struct DescribeButton: View {
    @Environment(Host.self) private var host
    @Environment(Catalog.self) private var catalog
    @State private var open = false
    @State private var clue = ""
    @State private var selected: Int?
    @State private var rephrase = false
    @FocusState private var editing: Bool
    let seed: String

    var body: some View {
        Button("Describe a title") {
            host.describe = nil
            host.describeSaved = nil
            clue = String(seed.prefix(200))
            selected = nil
            rephrase = false
            open = true
            send("open")
        }
        .popover(isPresented: $open) {
            ViewThatFits(in: .vertical) {
                panel
                ScrollView { panel }
            }
            .frame(idealWidth: 340, maxWidth: 365)
            .onChange(of: host.describe?.state, initial: true) { _, state in if state == "ready" { editing = true } }
        }
        .onChange(of: open) { _, opened in if !opened { send("close"); clue = "" } }
        .onDisappear { if open { send("close") } }
    }

    private var panel: some View {
        VStack(alignment: .leading, spacing: 12) {
            if host.describe?.state == "consent" {
                Text("Describe a title").font(.headline)
                Text("Shelfskip looks up your words on Wikipedia, which also sees your IP address, and matches what it finds with Plex. Shelfskip doesn’t keep them.")
                    .fixedSize(horizontal: false, vertical: true)
                HStack {
                    Spacer()
                    Button("Back") { open = false }.keyboardShortcut(.cancelAction)
                    Button("Continue") { send("consent") }
                }
            } else if let selected, let items = host.describe?.items, items.indices.contains(selected) {
                absent(items[selected], index: selected)
            } else if let state = host.describe?.state {
                HStack {
                    icon("Back", "back") { open = false }
                    TextField("Describe a film or show", text: Binding(get: { clue }, set: { text in
                        clue = String(text.prefix(200))
                        host.describe = DescribeReply(state: "ready", items: nil, index: nil)
                        send("edit")
                    })).focused($editing).onSubmit(find)
                    icon("Find", "search", action: find).disabled(clue.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                if state == "looking" { ProgressView("Looking…") }
                if state == "failed" { Text("Can’t look that up right now.") }
                if rephrase { Text("Add an actor, a decade or where it’s set.") }
                if state == "results", let matches = host.describe?.items {
                    if matches.isEmpty { Text("Nothing fits. Add an actor, a decade or where it’s set.") }
                    ForEach(Array(matches.enumerated()), id: \.offset) { index, match in
                        Button {
                            if let local = match.local { open = false; catalog.open(local) }
                            else { selected = index }
                        } label: { HStack { Text(match.title); Spacer(); Image(systemName: "chevron.right").accessibilityHidden(true) } }
                        .buttonStyle(.plain)
                    }
                    if !matches.isEmpty {
                        Button("None of these") {
                            host.describe = DescribeReply(state: "ready", items: nil, index: nil)
                            send("edit")
                            rephrase = true
                            editing = true
                        }
                    }
                }
            } else {
                ProgressView()
            }
        }.padding(16)
    }

    private func absent(_ title: DescribeReply.Match, index: Int) -> some View {
        let state = host.describeSaved?.index == index ? host.describeSaved?.state : nil
        return VStack(alignment: .leading, spacing: 12) {
            Text(title.title).font(.headline)
            Text(state == "saved" ? "It’s on your Plex Watchlist." : state == "saving" ? "Adding to Plex Watchlist…" : state == "failed" ? "Couldn’t add it to your Plex Watchlist." : "This server doesn’t have it.")
            HStack {
                Spacer()
                icon("Back", "back") { selected = nil }
                if state != "saved" && state != "saving", let resultSet = host.describe?.result_set {
                    Button("Add to Plex Watchlist") { send("add", ["index": index, "result_set": resultSet]) }
                }
            }
        }
    }

    private func icon(_ label: String, _ name: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { CueIcon(name: name, size: 16).accessibilityHidden(true) }
            .accessibilityLabel(label).help(label)
    }

    private func find() {
        guard !clue.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        rephrase = false
        host.describeSaved = nil
        send("find", ["text": clue])
    }

    private func send(_ op: String, _ fields: Message = [:]) {
        host.send("describe", fields.merging(["op": op]) { _, op in op })
    }
}
