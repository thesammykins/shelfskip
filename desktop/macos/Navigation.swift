import SwiftUI

struct Root: View {
    @Environment(Host.self) private var host
    @Environment(\.colorScheme) private var system
    @Environment(\.accessibilityReduceMotion) private var reduced
    private let playerFade = 0.21

    var body: some View {
        ZStack {
            if let step = host.login {
                SignIn(step: step)
            } else if let viewer = host.viewer {
                let opening = viewer.opening
                ZStack {
                    LibraryWindow()
                        .opacity(viewer.player.shown ? 0 : 1)
                        .allowsHitTesting(opening == nil && !viewer.player.shown && viewer.titleCast == nil)
                        .disabled(opening != nil || viewer.titleCast != nil)
                        .accessibilityHidden(opening != nil || viewer.player.shown || viewer.titleCast != nil)
                    if viewer.player.shown { PlayerView() }
                    if viewer.planning || viewer.plan != nil { DownloadPrompt() }
                    if viewer.catalog.palette { CommandPalette().id(viewer.catalog.paletteHelp) }
                    if let cast = viewer.titleCast { TitleCastPrompt(cast: cast) }
                }
                .overlayPreferenceValue(OpeningPictures.self) { pictures in
                    if let opening {
                        HomeOpening(mode: opening, pictures: pictures).transition(.identity)
                    }
                }
                .environment(viewer).environment(viewer.catalog).environment(viewer.player)
                .animation(reduced ? nil : .easeInOut(duration: 0.21), value: viewer.catalog.palette)
                .animation(reduced ? nil : .easeInOut(duration: playerFade), value: viewer.player.shown)
                .animation(reduced ? nil : .easeInOut(duration: 0.21), value: viewer.planning || viewer.plan != nil)
                .id(ObjectIdentifier(viewer.catalog))
            } else {
                OpeningCover(message: "Restoring sign-in").transition(.identity)
            }
        }
        .overlay(alignment: .bottom) {
            ZStack {
                if let notice = host.notice, host.login != nil || host.viewer?.opening == nil {
                    // The save notice shares the bottom edge with the outgoing player controls.
                    let saved = notice == host.viewer?.savedLocally
                    let afterPlayer = Animation.easeInOut(duration: 0.25).delay(playerFade)
                    HStack(spacing: 12) {
                        CueIcon(name: "info")
                        Text(notice).lineLimit(3)
                        if let catalog = host.viewer?.catalog, catalog.failure == notice {
                            Button("Retry") { catalog.refresh() }
                        }
                        if let undo = host.undoResume {
                            Button("Undo") { host.send("undo_resume", ["undo": undo]); host.notice = nil }
                        }
                        Tool("close-player", "Dismiss") { host.notice = nil }
                    }.padding(.leading, 15).padding(5).frame(maxWidth: 520)
                        .background(.thickMaterial, in: RoundedRectangle(cornerRadius: 16))
                        .padding(18).transition(saved && !reduced
                            ? .asymmetric(insertion: .opacity.animation(afterPlayer), removal: .identity)
                            : .opacity)
                }
            }.animation(reduced || host.viewer?.catalog.accessDenied == true ? nil : .easeInOut(duration: 0.25), value: host.notice)
        }
        .font(.cue()).tint(.blue)
        .scrollIndicators(.never)
        .environment(\.colorScheme, host.appearance == "System" ? system : host.appearance == "Light" ? .light : .dark)
        .animation(reduced || host.viewer?.opening != nil || host.viewer?.catalog.accessDenied == true ? nil : .easeInOut(duration: 0.25), value: host.login != nil)
        .animation(reduced || host.viewer?.opening != nil ? nil : .easeInOut(duration: 0.25), value: host.viewer != nil)
    }
}

struct LayoutSize {
    let window: CGSize
    let sidebar: Bool
    var phone: Bool { window.width < 620 }
    var tablet: Bool { window.width >= 620 && window.width < 990 }
    var rail: CGFloat { min(255, max(232, window.width * 0.18)) }
    var fixed: Bool { sidebar && window.width >= 990 }
    var width: CGFloat { window.width - (fixed ? rail : 0) }
    var inset: CGFloat { phone ? 17 : min(44, max(24, width * 0.033)) }
    var inner: CGFloat { max(1, width - 2 * inset) }
    var gap: CGFloat { phone ? 11 : 15 }
    var banner: CGFloat {
        phone ? min(510, max(340, window.height * 0.52)) : min(490, max(270, min(window.width * 0.35, window.height * 0.42)))
    }
    func columns(wide: Bool) -> Int {
        let count = width >= 930 ? 6 : width >= 705 ? 5 : width >= 530 ? 4 : 3
        return wide ? max(2, count - 2) : count
    }
    func tile(wide: Bool) -> CGFloat {
        let n = CGFloat(columns(wide: wide))
        return (inner - (n - 1) * gap) / n
    }
}

extension EnvironmentValues {
    @Entry var layout = LayoutSize(window: .zero, sidebar: false)
}

private struct LibraryWindow: View {
    @Environment(Host.self) private var host
    @Environment(Viewer.self) private var viewer
    @Environment(Catalog.self) private var catalog
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.colorScheme) private var scheme
    @State private var scrolled = false
    @State private var libraryPosition = ScrollPosition()
    private var cinematic: Bool {
        if catalog.accessDenied { return false }
        if case .details = catalog.screen { return true }
        return catalog.screen == .home && catalog.home?.featured.isEmpty != true
    }

    var body: some View {
        GeometryReader { geo in
            let size = LayoutSize(window: geo.size, sidebar: host.sidebar)
            ZStack(alignment: .leading) {
                HStack(spacing: 0) {
                    if size.fixed { Sidebar().frame(width: size.rail) }
                    ScrollViewReader { proxy in ScrollView {
                        VStack(alignment: .leading, spacing: 0) {
                            if !cinematic { Color.clear.frame(height: 70) }
                            content
                        }.frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.bottom, size.phone ? 96 : 35)
                    }
                    .scrollPosition($libraryPosition)
                    .modifier(ScrollEdges(header: cinematic && !scrolled ? 0 : 61))
                    .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y + $0.contentInsets.top } action: { _, value in
                        scrolled = value > 32
                        if libraryPosition.isPositionedByUser { catalog.rememberScroll(value) }
                    }
                    .task(id: catalog.screen.key) {
                        libraryPosition = ScrollPosition()
                        if catalog.restoreScroll > 0 { libraryPosition.scrollTo(y: catalog.restoreScroll) }
                    }
                    .id(catalog.screen.key)
                    .environment(\.scroller, proxy)
                    }
                    .overlay(alignment: .top) { Header(over: cinematic && !scrolled) }
                    .overlay(alignment: .bottom) { if size.phone { Tabs().padding(12) } }
                    .background(scheme == .dark ? Color(red: 0.071, green: 0.075, blue: 0.082) : .white)
                }
                if !size.fixed && catalog.drawer {
                    Color.black.opacity(0.4).onTapGesture { catalog.drawer = false }
                    Sidebar().frame(width: 238)
                        .overlay(alignment: .trailing) {
                            ProgressiveEdge(edge: .leading).frame(width: 36).offset(x: 36).allowsHitTesting(false)
                        }.transition(.move(edge: .leading))
                }
            }
            .environment(\.layout, size)
            .animation(reduced ? nil : .easeOut(duration: 0.18), value: catalog.drawer)
            .onChange(of: catalog.screen.key) { scrolled = false; host.notice = nil; viewer.playlistPanel = nil }
            .sheet(item: Binding(get: { viewer.playlistPanel }, set: { viewer.playlistPanel = $0 })) { panel in
                PlaylistEditor(panel: panel)
            }
        }
    }

    @ViewBuilder private var content: some View {
        switch catalog.screen {
        case .home where catalog.accessDenied:
            VStack(spacing: 18) {
                CueIcon(name: "lock.fill", size: 38).foregroundStyle(.secondary)
                Text("You can’t open this library").font(.cue(23, .bold))
                HStack {
                    AccountMenu(style: .recovery)
                    Action("Downloads", "download") { catalog.go(.downloads) }
                }
            }.frame(maxWidth: .infinity, minHeight: 350)
        case .home: HomeView()
        case .library: Libraries()
        case .downloads: Downloads()
        case .live: Guide()
        case .together: Together()
        case .settings: Preferences()
        case let .details(item): DetailView(item: item)
        default: TitlesView()
        }
    }
}

private struct Header: View {
    @Environment(Host.self) private var host
    @Environment(Catalog.self) private var catalog
    @Environment(\.layout) private var layout
    @Environment(\.colorScheme) private var scheme
    @FocusState private var focused: Bool
    let over: Bool

    private var searching: Bool { if case .search = catalog.screen { return true }; return false }
    private var query: Binding<String> {
        Binding(get: { if case let .search(text) = catalog.screen { return text }; return "" },
                set: { text in
                    if !catalog.palette && (searching || !text.isEmpty) { catalog.go(.search(text)) }
                })
    }

    var body: some View {
        HStack(spacing: layout.window.width < 720 ? 4 : 10) {
            if !layout.fixed { Color.clear.frame(width: 70) }
            if !layout.fixed {
                Tool("sidebar.left", "Show sidebar") {
                    if layout.phone || layout.tablet { catalog.drawer = true } else { host.sidebar = true }
                }.background(.thinMaterial, in: Circle())
            }
            if !layout.phone && !layout.tablet || !catalog.history.isEmpty {
                HStack(spacing: 0) {
                    Tool("back", "Back", tip: host.tip("Back", "back"), action: catalog.back).disabled(catalog.history.isEmpty)
                    if !layout.phone && !layout.tablet { Tool("chevron", "Forward", tip: host.tip("Forward", "forward"), action: catalog.advance).disabled(catalog.forward.isEmpty) }
                }.background(.thinMaterial, in: Capsule())
            }
            if layout.phone && catalog.screen == .home && catalog.history.isEmpty {
                Text("Home").font(.cue(23, .bold))
            }
            Spacer(minLength: 0)
            if layout.tablet && !searching { Tabs(); Spacer(minLength: 0) }
            if catalog.accessDenied {
                Tool("refresh", "Refresh") { catalog.refresh() }.disabled(catalog.refreshing)
            }
            if !catalog.accessDenied && (searching || !layout.phone && !layout.tablet) {
                HStack(spacing: 7) {
                    CueIcon(name: "search", size: 16)
                    TextField("Search", text: query).textFieldStyle(.plain).focused($focused)
                        .onSubmit { if !searching { catalog.go(.search("")) } }
                    if searching { Tool("close-player", "Clear search", size: 13) { query.wrappedValue = "" } }
                }
                .padding(.horizontal, 13).frame(maxWidth: searching ? 460 : 224, minHeight: 36)
                .background(.thinMaterial, in: Capsule()).help(host.tip("Search", "search"))
                .onChange(of: catalog.searchFocus, initial: true) { if searching { focused = true } }
                .onChange(of: searching) { if !searching { focused = false } }
            }
            Tool("command", "Commands", size: 16, tip: host.tip("Commands", "commands")) { catalog.openPalette() }
                .frame(width: 36, height: 36).background(.thinMaterial, in: Circle()).layoutPriority(1)
            if !layout.fixed { AccountMenu(style: .avatar) }
        }
        .padding(.horizontal, 14).frame(height: 61)
        .background { if !over { Rectangle().fill(.regularMaterial) } }
        .environment(\.colorScheme, over ? .dark : scheme)
    }
}

private struct Tabs: View {
    @Environment(Catalog.self) private var catalog
    @Environment(\.layout) private var layout
    var body: some View {
        HStack(spacing: 1) {
            ForEach(catalog.accessDenied ? catalog.destinations : Destination.tabs, id: \.self) { tab in
                let active = catalog.screen.tab == tab
                Button { catalog.go(tab); if tab == .search("") { catalog.searchFocus += 1 } } label: {
                    VStack(spacing: 3) {
                        if layout.phone || tab == .search("") { CueIcon(name: tab.icon, size: 20) }
                        if layout.phone || tab != .search("") { Text(tab.name).font(.cue(layout.phone ? 11 : 13, .semibold)).lineLimit(1).minimumScaleFactor(0.82) }
                    }
                    .padding(.horizontal, layout.phone ? 1 : 10)
                    .frame(maxWidth: layout.phone ? .infinity : nil, minHeight: layout.phone ? 50 : 36)
                    .background(.blue.opacity(active ? 0.24 : 0), in: Capsule())
                    .contentShape(Capsule())
                }.buttonStyle(.plain).accessibilityLabel(tab.name).accessibilityAddTraits(active ? .isSelected : [])
            }
        }.padding(4).background(.regularMaterial, in: Capsule())
    }
}

private struct Sidebar: View {
    @Environment(Host.self) private var host
    @Environment(Catalog.self) private var catalog
    @Environment(\.layout) private var layout
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var hovered: String?
    @State private var menu: String?
    @FocusState private var focused: String?
    var body: some View {
        VStack(spacing: 4) {
            HStack {
                Spacer()
                Tool("sidebar.left", "Hide sidebar") {
                    if layout.fixed { host.sidebar = false } else { catalog.drawer = false }
                }
            }.frame(height: 56)
            ScrollView {
                VStack(alignment: .leading, spacing: 2) {
                    let list = catalog.destinations
                    ForEach(Array(list.enumerated()), id: \.element.key) { index, page in
                        row(page, index, list.count)
                    }
                }.animation(reduced ? nil : .easeInOut(duration: 0.28), value: catalog.home?.libraries.map(\.id))
            }.modifier(ScrollEdges())
            HStack {
                AccountMenu(style: .sidebar)
                Spacer(minLength: 0)
                if !catalog.accessDenied { Tool("settings", "Settings", tip: host.tip("Settings", "settings")) { catalog.go(.settings) } }
            }.padding(.bottom, 13)
        }.padding(.horizontal, 10)
            .onChange(of: focused) { catalog.sidebarFocus = focused }
            .background(scheme == .dark ? Color(red: 0.124, green: 0.151, blue: 0.186) : Color(red: 0.91, green: 0.94, blue: 0.96))
    }

    private func row(_ page: Destination, _ index: Int, _ count: Int) -> some View {
        let active = page.key == catalog.screen.key
        let show = hovered == page.key || menu == page.key || focused == page.key
        let movable = catalog.canMove(page.key, to: index - 1) || catalog.canMove(page.key, to: index + 1)
        return HStack(spacing: 1) {
            Button { catalog.go(page) } label: {
                HStack(spacing: 9) {
                    CueIcon(name: page.icon).foregroundStyle(scheme == .dark ? Color(red: 0.46, green: 0.71, blue: 1) : .blue)
                    Text(page.name).font(.cue(14, active ? .semibold : .medium)).lineLimit(1).minimumScaleFactor(0.9)
                    Spacer(minLength: 0)
                }.padding(.leading, 9).frame(height: 35).contentShape(Rectangle())
            }.buttonStyle(.plain).focused($focused, equals: page.key).accessibilityAddTraits(active ? .isSelected : [])
            Button { menu = page.key } label: { CueIcon(name: "handle", size: 17).frame(width: 28, height: 34).contentShape(Rectangle()) }
                .buttonStyle(.plain).accessibilityLabel("Move " + page.name).opacity(show && movable ? 1 : 0)
                .disabled(!movable)
                .draggable(page.key)
                .popover(isPresented: Binding(get: { menu == page.key }, set: { if !$0 { menu = nil } })) {
                    VStack(alignment: .leading, spacing: 10) { moveOptions(page, index, count) }.padding()
                }
        }
        .background(.primary.opacity(active ? 0.14 : show ? 0.065 : 0), in: RoundedRectangle(cornerRadius: 10))
        .onHover { hovering in hovered = hovering ? page.key : nil }
        .dropDestination(for: String.self) { keys, _ in
            guard !catalog.accessDenied, let key = keys.first, catalog.canMove(key, to: index) else { return false }
            catalog.move(key, to: index)
            return true
        }
        .contextMenu { if movable { moveOptions(page, index, count) } }
    }

    @ViewBuilder private func moveOptions(_ page: Destination, _ index: Int, _ count: Int) -> some View {
        Button("Move up") { menu = nil; catalog.move(page.key, to: index - 1) }.disabled(!catalog.canMove(page.key, to: index - 1))
        Button("Move down") { menu = nil; catalog.move(page.key, to: index + 1) }.disabled(!catalog.canMove(page.key, to: index + 1))
    }
}

struct AccountActions: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Binding var unpair: Bool

    var body: some View {
        if !viewer.jellyfin {
            Button("Switch server") { host.authenticate("servers") }
            Button("Plex Home") { host.authenticate("users") }
        }
        if viewer.paired {
            if !viewer.catalog.accessDenied { Button("Manage combined libraries") { host.authenticate("sources") } }
            Button("Disconnect second server") { unpair = true }
        } else if !viewer.catalog.accessDenied {
            Button(viewer.jellyfin ? "Connect Plex" : "Connect Jellyfin") { host.login = .providers }
        }
        Button("Sign out") { host.authenticate("sign_out") }
    }
}

private struct AccountMenu: View {
    enum Style { case avatar, sidebar, recovery }
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.colorScheme) private var scheme
    let style: Style
    @State private var unpair = false
    var body: some View {
        Menu {
            if !viewer.catalog.accessDenied {
                Button("Settings") { viewer.catalog.go(.settings) }
            }
            AccountActions(unpair: $unpair)
        } label: {
            if style == .recovery {
                Label { Text("Switch user").font(.cue(14, .semibold)) } icon: { CueIcon(name: "account", size: 17) }
                    .padding(.horizontal, 16).frame(height: 38)
                    .foregroundStyle(scheme == .dark ? .black : .white).background(.primary, in: Capsule())
            } else {
                HStack(spacing: 9) {
                    Text(String(viewer.name.prefix(1)).uppercased()).font(.cue(16, .bold)).frame(width: 34, height: 34)
                        .foregroundStyle(.white).background(Color(red: 0.24, green: 0.41, blue: 0.65), in: Circle())
                    if style == .sidebar {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(viewer.name).font(.cue(14, .semibold)).lineLimit(1)
                            Text(viewer.paired ? "Plex + Jellyfin" : viewer.provider).font(.cue(12)).foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }.menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize(horizontal: style != .sidebar, vertical: true)
            .accessibilityLabel(style == .recovery ? "Switch user" : "Account: " + viewer.name)
            .confirmationDialog("Disconnect second server?", isPresented: $unpair) {
                Button("Disconnect", role: .destructive) { host.authenticate("unpair") }
            }
    }
}
