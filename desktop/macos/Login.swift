import SwiftUI

struct SignIn: View {
    @Environment(Host.self) private var host
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var address = ""
    @State private var user = ""
    @State private var password = ""
    @State private var remember = true
    @State private var allowHTTP = false
    @State private var selected: Int?
    @State private var pin = ""
    let step: Login

    private static let wall = Bundle.main.url(forResource: "wall", withExtension: "webp").flatMap(NSImage.init(contentsOf:))
    private var pairing: Bool { host.viewer != nil }
    private var page: String {
        switch step {
        case .providers: pairing ? "addServer" : "providers"
        case .link: "link"
        case .servers: "servers"
        case .members: "members"
        case .jellyfin: "jellyfin"
        case .sources: "sources"
        }
    }
    private var fields: Message {
        ["url": address.trimmingCharacters(in: .whitespacesAndNewlines), "user": user,
         "password": password, "remember": remember, "http": allowHTTP, "pair": pairing]
    }

    var body: some View {
        GeometryReader { geo in
            HStack(spacing: 0) {
                ScrollView {
                    VStack(spacing: 19) {
                        if let icon = NSApp.applicationIconImage {
                            Image(nsImage: icon).resizable().frame(width: 90, height: 90)
                        }
                        content
                            .disabled(host.busy)
                        if case .providers = step {
                            if let viewer = host.viewer {
                                Button("Continue with " + viewer.provider, action: host.cancelLogin)
                                    .controlSize(.large).keyboardShortcut(.defaultAction)
                            } else { rememberChoice }
                        } else {
                            Button("Back", action: host.cancelLogin).buttonStyle(.plain)
                        }
                    }
                    .animation(reduced ? nil : .easeInOut(duration: 0.24), value: page)
                    .frame(maxWidth: 336).padding(.horizontal, 22).padding(.vertical, 42)
                    .frame(maxWidth: .infinity, minHeight: geo.size.height)
                }
                .modifier(ScrollEdges())
                .overlay(alignment: .topTrailing) {
                    if host.busy { ProgressView().controlSize(.small).padding(24) }
                }
                if geo.size.width >= 760, let image = Self.wall {
                    Image(nsImage: image).resizable().scaledToFill()
                        .frame(width: geo.size.width * 0.5, height: geo.size.height).clipped()
                        .mask(LinearGradient(colors: [.clear, .black, .black, .black, .black, .black],
                                             startPoint: .leading, endPoint: .trailing))
                        .accessibilityHidden(true)
                }
            }
            .background(Color(red: 0.07, green: 0.075, blue: 0.085))
        }.environment(\.colorScheme, .dark)
    }

    @ViewBuilder private var content: some View {
        switch step {
        case .providers:
            if let viewer = host.viewer {
                Text("Add another server?").font(.cue(25, .bold))
                HStack {
                    CueIcon(name: "check")
                    Text(viewer.provider + " · " + viewer.name).font(.cue(16, .medium))
                }
            } else {
                Text("Shelfskip").font(.cue(35, .bold))
                Text("Connect your media server").foregroundStyle(.secondary)
            }
            HStack(spacing: 12) {
                if host.viewer?.provider != "Plex" {
                    provider("Plex", .orange) { host.authenticate("plex", ["remember": remember, "pair": pairing]) }
                }
                if host.viewer?.provider != "Jellyfin" {
                    provider("Jellyfin", .cyan) { host.login = .jellyfin }
                }
            }
        case .jellyfin:
            Text("Connect to Jellyfin").font(.cue(25, .bold))
            VStack(spacing: 12) {
                TextField("Server address", text: $address).textContentType(.URL)
                    .onChange(of: address) { allowHTTP = false }
                if address.lowercased().hasPrefix("http:") {
                    Toggle("Allow HTTP on this private network", isOn: $allowHTTP)
                }
                Button("Quick Connect") { host.authenticate("quick", fields); password = "" }
                    .disabled(address.isEmpty)
                TextField("Username", text: $user).textContentType(.username)
                SecureField("Password", text: $password).textContentType(.password)
                    .onSubmit { if !address.isEmpty && !user.isEmpty { submit() } }
            }.controlSize(.large).textFieldStyle(.roundedBorder)
            if !pairing { rememberChoice }
            Action("Sign in", "account", primary: true, action: submit).disabled(address.isEmpty || user.isEmpty)
        case let .link(provider, code):
            Text(provider == "Plex" ? "Link your Plex account" : "Quick Connect").font(.cue(24, .bold))
            if provider == "Plex" {
                Link("Enter this code at plex.tv/link", destination: URL(string: "https://plex.tv/link")!)
            } else { Text("Enter this code in Jellyfin’s Quick Connect.") }
            Text(code).font(.cue(40, .bold)).textSelection(.enabled)
            Button("Copy code") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(code, forType: .string) }
        case let .servers(servers):
            ServerChoice(servers: servers).id(servers.id)
        case let .members(users):
            Text("Plex Home").font(.cue(26, .bold))
            ForEach(users.indices, id: \.self) { i in
                Action(users[i].title, users[i].protected ? "lock-touch" : "account") {
                    if users[i].protected { selected = i; pin = "" }
                    else { host.authenticate("switch", ["index": i]) }
                }
                if selected == i {
                    SecureField("PIN", text: $pin).onSubmit {
                        host.authenticate("switch", ["index": i, "pin": pin]); pin = ""
                    }
                }
            }
        case let .sources(sources): LibraryPairing(sources: sources).id(sources.primary + sources.secondary)
        }
    }

    private func submit() {
        // Clearing a focused password makes macOS offer saved ones, in a bubble that outlives this form.
        NSApp.keyWindow?.makeFirstResponder(nil)
        host.authenticate("password", fields)
        password = ""
    }

    private var rememberChoice: some View {
        Toggle("Remember me", isOn: $remember).toggleStyle(.checkbox).font(.cue(13))
    }

    private func provider(_ name: String, _ tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: name == "Plex" ? "chevron.right" : "triangle.inset.filled")
                    .font(.system(size: 22, weight: .bold)).foregroundStyle(tint)
                Text(pairing ? "Connect " + name : name).font(.cue(18, .semibold))
            }.frame(maxWidth: .infinity, minHeight: 62)
                .background(.white.opacity(0.1), in: RoundedRectangle(cornerRadius: 15))
                .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }
}

private struct ServerChoice: View {
    @Environment(Host.self) private var host
    let servers: Login.Servers
    @State private var selected: Set<Int>

    init(servers: Login.Servers) {
        self.servers = servers
        _selected = State(initialValue: Set(servers.selected.filter { servers.names.indices.contains($0) }))
    }

    var body: some View {
        Text("Choose a Plex server").font(.cue(24, .bold))
        if servers.names.isEmpty { Text("No servers available") }
        ForEach(servers.names.indices, id: \.self) { i in
            if servers.multi {
                Toggle(servers.names[i], isOn: Binding(
                    get: { selected.contains(i) },
                    set: { if $0 { selected.insert(i) } else { selected.remove(i) } }
                )).toggleStyle(.checkbox)
            } else {
                Action(servers.names[i], "library") { host.authenticate("connect", ["index": i]) }
            }
        }
        if servers.multi {
            Action("Connect", "library", primary: true) {
                host.authenticate("connect", ["indices": servers.names.indices.filter { selected.contains($0) }])
            }.disabled(selected.isEmpty)
        }
    }
}

private struct LibraryPairing: View {
    @Environment(Host.self) private var host
    let sources: Sources
    @State private var pairs: [Sources.Pair]

    init(sources: Sources) {
        self.sources = sources
        _pairs = State(initialValue: sources.pairs)
    }

    var body: some View {
        Text("Combine libraries").font(.cue(26, .bold))
        Text(sources.primaryName + " · " + sources.primaryProvider).font(.cue(18, .bold)).accessibilityAddTraits(.isHeader)
        ForEach(sources.primary) { item in
            VStack(alignment: .leading, spacing: 10) {
                Text(item.title).font(.cue(16, .semibold))
                let matches = sources.secondary.filter { $0.libraryType != nil && $0.libraryType == item.libraryType }
                if !matches.isEmpty {
                    Picker(sources.name, selection: selection(item.id)) {
                        Text("Keep separate").tag("")
                        ForEach(matches) { second in
                            Text(second.title).tag(second.id)
                                .disabled(pairs.contains { $0.secondary == second.id && $0.primary != item.id })
                        }
                    }
                } else {
                    Text("Keep separate").foregroundStyle(.secondary)
                }
                if let i = pairs.firstIndex(where: { $0.primary == item.id }) {
                    Picker("Play from", selection: $pairs[i].prefer) {
                        Text("Best playable copy").tag("best")
                        Text("Plex").tag("Plex")
                        Text("Jellyfin").tag("Jellyfin")
                    }
                }
            }
        }
        Text(sources.name + " · " + sources.provider).font(.cue(18, .bold)).accessibilityAddTraits(.isHeader)
        ForEach(sources.secondary.filter { second in !pairs.contains { $0.secondary == second.id } }) { item in
            Text(item.title).frame(maxWidth: .infinity, alignment: .leading)
        }
        Action("Save libraries", "check", primary: true) {
            host.authenticate("set_pairs", ["pairs": pairs.map {
                ["primary": $0.primary, "secondary": $0.secondary, "prefer": $0.prefer]
            }])
        }
        if !pairs.isEmpty {
            Button("Keep all separate") { host.authenticate("set_pairs", ["pairs": []]) }
        }
    }

    private func selection(_ id: String) -> Binding<String> {
        Binding(get: { pairs.first { $0.primary == id }?.secondary ?? "" }, set: { choice in
            pairs.removeAll { $0.primary == id }
            if !choice.isEmpty { pairs.append(.init(primary: id, secondary: choice, prefer: "best")) }
        })
    }
}
