import SwiftUI

struct EmptyState: View {
    @Environment(Catalog.self) private var catalog
    @Environment(Host.self) private var host
    let title: String
    let icon: String

    var body: some View {
        VStack(spacing: 18) {
            CueIcon(name: icon, size: 40).foregroundStyle(.secondary)
            Text(title).font(.cue(23, .bold))
            HStack {
                if catalog.failed || [.home, .live].contains(catalog.screen) {
                    Action("Refresh", "refresh") { host.notice = nil; catalog.refresh() }
                }
                if catalog.screen == .home { Action("Downloads", "download") { catalog.go(.downloads) } }
            }
        }.frame(maxWidth: .infinity, minHeight: 350)
    }
}

struct Libraries: View {
    @Environment(\.layout) private var layout
    @Environment(Catalog.self) private var catalog
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Library").font(.cue(30, .bold))
            ForEach(catalog.destinations.filter { !Destination.tabs.contains($0) }, id: \.key) { destination in
                Button { catalog.go(destination) } label: {
                    HStack(spacing: 16) {
                        CueIcon(name: destination.icon, size: 23).foregroundStyle(.blue)
                        Text(destination.name).font(.cue(17, .medium))
                        Spacer()
                        CueIcon(name: "chevron", size: 17).foregroundStyle(.secondary)
                    }.frame(height: 37).contentShape(Rectangle())
                }.buttonStyle(.plain).contextMenu {
                    if case let .children(item) = destination, item.kind == .library, catalog.home?.navigationScope != nil {
                        let pinned = catalog.home?.navigationLibraries?.contains(where: { $0.id == item.id }) == true
                        Button(pinned ? "Unpin from Navigation" : "Pin to Navigation") {
                            catalog.setLibraryPin(item, pinned: !pinned)
                        }.disabled(catalog.pinningLibrary)
                    }
                }
            }
        }.padding(.horizontal, layout.inset)
    }
}

struct TitleRow: View {
    @Environment(Catalog.self) private var catalog
    let item: Title?
    var body: some View {
        HStack(spacing: 13) {
            Button { if let item { catalog.open(item) } } label: {
                HStack(spacing: 14) {
                    Thumbnail(item: item, wide: true).frame(width: 106, height: 60)
                    TitleCaption(item: item)
                }.contentShape(Rectangle())
            }.buttonStyle(.plain)
            if let item {
                Tool("play", item.action) { catalog.play(item) }
                Menu { ItemActions(item: item) } label: { CueIcon(name: "more").accessibilityElement().accessibilityLabel("More actions") }
                    .menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize()
            }
        }.contextMenu { if let item { ItemActions(item: item) } }
    }
}

struct ItemActions: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Catalog.self) private var catalog
    @Environment(Host.self) private var host
    let item: Title

    var body: some View {
        Button(item.action) { catalog.play(item) }
        if item.resume > 0 { Button("Start over") { catalog.play(item, fromStart: true) } }
        Button("Download") { viewer.download(item) }
        if item.playable {
            Button(item.watched ? "Mark unwatched" : "Mark watched") {
                host.send("watched", ["id": item.id, "value": !item.watched])
            }
            if let series = item.series {
                Button("All episodes") { catalog.go(.related("episodes", series, item.name)) }
            }
        }
        let saved = catalog.home?.watchlist.contains { $0.id == item.id } == true
        Button(saved ? "Remove from Watchlist" : "Add to Watchlist") {
            host.send("watchlist", ["id": item.id, "value": !saved])
        }
        if viewer.provider(for: item.id) == "Plex", item.kind == .movie || item.kind == .series {
            let listed = (catalog.detail?.item.id == item.id && catalog.detail?.plexWatchlisted == true)
            Button(listed ? "Remove from Plex Watchlist" : "Add to Plex Watchlist") {
                host.send("plex_watchlist", ["id": item.id, "value": !listed])
            }
        }
        RemoveFromContinueWatching(item: item)
        if viewer.provider(for: item.id) == "Jellyfin" {
            Button(item.favorite ? "Remove from Favourites" : "Add to Favourites") {
                host.send("favorite", ["id": item.id, "value": !item.favorite])
            }
        }
        Button("Watch Together") { catalog.go(.together) }
    }
}

private struct RemoveFromContinueWatching: View {
    @Environment(Catalog.self) private var catalog
    @Environment(Host.self) private var host
    let item: Title

    var body: some View {
        if catalog.home?.resume.contains(where: { $0.id == item.id }) == true
            || catalog.screen == .resume && catalog.page?.items.contains(where: { $0.id == item.id }) == true {
            Button("Remove from Continue Watching") { host.send("remove_resume", ["id": item.id]) }
        }
    }
}

/// A title page's one row. When space runs out, buttons move into the menu from the right.
struct TitleActions: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Catalog.self) private var catalog
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    let item: Title

    private struct Entry {
        let icon, label: String
        var on = false
        let action: () -> Void
    }

    private var entries: [Entry] {
        let saved = catalog.home?.watchlist.contains { $0.id == item.id } == true
        var entries = [
            Entry(icon: "watched", label: item.watched ? "Mark unwatched" : "Mark watched", on: item.watched) {
                host.send("watched", ["id": item.id, "value": !item.watched])
            },
            Entry(icon: saved ? "bookmark" : "bookmark-add", label: saved ? "Remove from Watchlist" : "Add to Watchlist", on: saved) {
                host.send("watchlist", ["id": item.id, "value": !saved])
            },
            Entry(icon: "download", label: "Download") { viewer.download(item) }
        ]
        if item.resume > 0 {
            entries.insert(Entry(icon: "start-over", label: "Start over") { catalog.play(item, fromStart: true) }, at: 0)
        }
        return entries
    }

    var body: some View {
        let entries = entries
        let gap: CGFloat = layout.phone ? 6 : 9
        let canCast = viewer.castableTitle != nil
        // "Resume 1:23:45" and the menu always fit. ViewThatFits can build its
        // choices off the main thread during an animation, which traps in Swift 6.
        let room = layout.inner - 165 - (gap + 36) * (canCast ? 2 : 1)
        let shown = min(entries.count, max(0, Int(room / (gap + 36))))
        HStack(spacing: gap) {
            Action(item.action == "Resume" ? "Resume " + clock(item.resume) : item.action, "play", primary: true) {
                catalog.play(item)
            }.disabled(catalog.detail?.versions.allSatisfy { $0.playable == false } == true)
            ForEach(entries.prefix(shown), id: \.icon) { entry in
                Tool(entry.icon, entry.label, action: entry.action)
                    .foregroundStyle(entry.on ? .black : .white)
                    .background(.white.opacity(entry.on ? 1 : 0.16), in: Circle())
            }
            if canCast {
                Menu {
                    ForEach(host.receivers) { receiver in
                        Button(receiver.name) { viewer.castTitle(to: receiver.id) }
                    }
                } label: {
                    CueIcon(name: "cast").padding(9).background(.white.opacity(0.16), in: Circle())
                }.menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize()
                    .accessibilityLabel("Cast").help("Cast")
            }
            Menu {
                ForEach(entries.dropFirst(shown), id: \.icon) { Button($0.label, action: $0.action) }
                if viewer.provider(for: item.id) == "Plex", let listed = catalog.detail?.plexWatchlisted, item.kind == .movie || item.kind == .series {
                    Button(listed ? "Remove from Plex Watchlist" : "Add to Plex Watchlist") {
                        host.send("plex_watchlist", ["id": item.id, "value": !listed])
                    }
                }
                if [.movie, .episode, .series].contains(item.kind) {
                    Button("Add to playlist") { viewer.openPlaylist(item, adding: true) }
                }
                if [.movie, .series].contains(item.kind), viewer.canEditCollection(item) {
                    Button("Add to collection") { viewer.openPlaylist(item, adding: true, collection: true) }
                }
                Button("Watch Together") { catalog.go(.together) }
                if item.playable && catalog.detail?.versions.contains(where: { $0.playable != false }) == true {
                    Button("Find subtitles") {
                        var fields = catalog.playFields(for: item, fromStart: false)
                        fields["find_subtitles"] = true
                        viewer.player.preview = item
                        host.send("play", fields)
                    }
                }
                RemoveFromContinueWatching(item: item)
                if viewer.provider(for: item.id) == "Jellyfin" {
                    Button(item.favorite ? "Remove from Favourites" : "Add to Favourites") {
                        host.send("favorite", ["id": item.id, "value": !item.favorite])
                    }
                }
                if let series = item.series {
                    Button("All episodes") { catalog.go(.related("episodes", series, item.name)) }
                }
                if catalog.copy?.described == true { Button("File details") { catalog.fileDetails.toggle() } }
                SpoilerActions(enabled: catalog.detail?.hideSpoilers, hidden: catalog.detail?.spoilersHidden)
            } label: {
                CueIcon(name: "more").padding(9).background(.white.opacity(0.16), in: Circle())
                    .accessibilityElement().accessibilityLabel("More actions")
            }.menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize().help("More actions")
        }
    }
}

struct TitleCastPrompt: View {
    @Environment(Viewer.self) private var viewer
    let cast: Viewer.TitleCast

    var body: some View {
        ZStack {
            Color.black.opacity(0.45).ignoresSafeArea()
            VStack(alignment: .leading, spacing: 16) {
                HStack(spacing: 12) {
                    if cast.failure == nil { ProgressView().controlSize(.small) }
                    else { CueIcon(name: "cast", size: 21) }
                    Text(cast.failure == nil ? "Connecting to \(cast.receiver.name)…" : "Couldn’t cast to \(cast.receiver.name)")
                        .font(.cue(21, .bold)).accessibilityAddTraits(.isHeader)
                }
                if let failure = cast.failure { Text(failure) }
                HStack {
                    Button(cast.failure == nil ? "Cancel" : "Dismiss", action: viewer.cancelTitleCast)
                    if cast.failure != nil {
                        Spacer()
                        Action("Play here", "play", primary: true, action: viewer.playTitleHere)
                    }
                }
            }.padding(24).frame(maxWidth: 400, alignment: .leading)
                .background(.thickMaterial, in: RoundedRectangle(cornerRadius: 21)).padding(22)
        }
    }
}

struct TitlesView: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Catalog.self) private var catalog
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var checkedCollectionItem: Title?
    @State private var filtersOpen = false
    private var browsingSearch: Bool {
        guard case let .search(query) = catalog.screen else { return false }
        return query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
    private var library: Title? {
        guard case let .children(title) = catalog.screen, title.kind == .library else { return nil }
        return title
    }
    private var rows: Bool {
        if library != nil { return host.list }
        if case .related("episodes", _, _) = catalog.screen { return true }
        if case let .children(title) = catalog.screen { return [.season, .playlist].contains(title.kind) }
        return false
    }

    private var items: [Title]? {
        if browsingSearch { return catalog.home?.recent }
        guard let items = catalog.page?.items else { return nil }
        switch catalog.current.filter {
        case .inProgress: return items.filter { !$0.watched && ($0.resume > 0 || $0.progress > 0 && $0.progress < 1) }
        case .downloaded:
            guard let copies = viewer.copies else { return nil }
            let ready = Set(copies.filter { $0.state == "Ready" }.flatMap { copy in
                [copy.item.id, copy.item.series].compactMap { $0 }
            })
            return items.filter { ready.contains($0.id) }
        case .unwatched: return items.filter { !$0.watched }
        case .all: return items
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            let header = layout.phone ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout())
            header {
                Text(browsingSearch ? "Recently Added" : catalog.screen.name)
                    .font(.cue(29, .bold)).lineLimit(1).minimumScaleFactor(0.64)
                if !layout.phone { Spacer() }
                if !browsingSearch { toolbar }
                if let library, catalog.page?.libraryPlayback == true, items?.isEmpty == false,
                   catalog.current.filter == .all || catalog.current.filter == .unwatched {
                    HStack(spacing: 4) {
                        if library.series == nil {
                            Tool("play", "Play these titles") { catalog.playLibrary(library, shuffle: false) }
                        }
                        Tool("shuffle", "Shuffle") { catalog.playLibrary(library, shuffle: true) }
                    }
                }
                if let page = catalog.page, page.hideSpoilers != nil {
                    Menu {
                        SpoilerActions(enabled: page.hideSpoilers, hidden: page.spoilersHidden)
                    } label: {
                        CueIcon(name: "more").padding(9).accessibilityLabel("More actions")
                    }.menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).help("More actions")
                }
            }
            if let ratings = catalog.page?.ratings, !ratings.isEmpty {
                ratingScores(ratings).font(.cue(14, .medium))
            }
            if library != nil && filtersOpen { facets }
            if case let .children(title) = catalog.screen, title.kind != .library {
                HStack {
                    Action("Play", "play") { catalog.play(title) }
                    Action("Download", "download") { viewer.download(title) }
                    if title.kind == .playlist {
                        Menu("More actions") {
                            Button("Shuffle") { catalog.play(title, fields: ["id": title.id, "shuffle": true]) }
                            Button("Edit playlist") { viewer.openPlaylist(title, adding: false) }
                        }
                    }
                    if title.kind == .collection {
                        Menu("More actions") {
                            Button("Shuffle") { catalog.play(title, fields: ["id": title.id, "shuffle": true]) }
                            if viewer.canEditCollection(title) {
                                Button("Edit collection") { viewer.openPlaylist(title, adding: false) }
                            }
                        }
                    }
                    if title.kind == .series && viewer.canEditCollection(title) {
                        Button("Add to collection") { viewer.openPlaylist(title, adding: true, collection: true) }
                    }
                }
            }
            if case .search = catalog.screen, !browsingSearch {
                searchGroups("People", kind: "person_search")
                searchGroups("Collections & Playlists", kind: "collection")
                searchGroups("Genres", kind: "genre")
            }
            if case let .search(query) = catalog.screen, host.describeAllowed, !catalog.accessDenied,
               browsingSearch || (!catalog.refreshing && items?.isEmpty == true && catalog.page?.groups?.isEmpty != false) {
                DescribeButton(seed: query)
            }
            ExtraShelf(extras: catalog.page?.extras ?? [])
            if items?.isEmpty != true || catalog.page?.groups?.isEmpty != false {
                titles(items)
            }
            if let next = catalog.page?.next, library != nil {
                Color.clear.frame(height: 12).accessibilityHidden(true).id(next)
                    .onScrollVisibilityChange(threshold: 0.1) { visible in
                        if visible && catalog.failure == nil { catalog.refresh(more: true) }
                    }
                if catalog.refreshing { ProgressView("Loading titles…") }
                if catalog.failure != nil {
                    Button("Couldn't load more titles. Try again") { catalog.refresh(more: true) }
                }
            } else if catalog.page?.next != nil {
                Button("Load more") { catalog.refresh(more: true) }.disabled(catalog.refreshing)
                    .frame(maxWidth: .infinity)
            }
        }.padding(.horizontal, layout.inset)
            .task(id: library?.id) {
                filtersOpen = false
                if library != nil { catalog.loadFacets() }
            }
            .animation(reduced ? nil : .easeInOut(duration: 0.28), value: items != nil || catalog.failed)
            .task(id: catalog.screen.key) {
                if let item = checkedCollectionItem { viewer.clearCollectionAccess(item) }
                checkedCollectionItem = nil
                if case let .children(title) = catalog.screen {
                    checkedCollectionItem = title
                    viewer.checkCollectionAccess(title)
                }
            }
            .onDisappear { if let item = checkedCollectionItem { viewer.clearCollectionAccess(item) } }
    }

    private var facets: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 142), alignment: .leading)], alignment: .leading, spacing: 8) {
            ForEach(["Genre", "Year", "Resolution", "Collection"], id: \.self) { name in
                let key = name.lowercased()
                let values = catalog.facetChoices[key] ?? []
                Menu {
                    Picker(name, selection: Binding(get: { catalog.current.facets[key] ?? "" }, set: {
                        catalog.facet(key, $0.isEmpty ? nil : $0)
                    })) {
                        Text("Any").tag("")
                        ForEach(values, id: \.self) { Text($0).tag($0) }
                    }.pickerStyle(.inline).labelsHidden()
                } label: { ToolbarLabel(text: catalog.current.facets[key] ?? name) }
                    .accessibilityLabel("\(name): \(catalog.current.facets[key] ?? "Any")")
                    .disabled(values.isEmpty)
            }
            if library?.series == nil {
                let durations = ["": "Duration", "short": "Under an hour", "medium": "1–2 hours", "long": "Over 2 hours"]
                let duration = catalog.current.facets["duration"] ?? ""
                Menu {
                    Picker("Duration", selection: Binding(get: { duration }, set: { catalog.facet("duration", $0.isEmpty ? nil : $0) })) {
                        Text("All").tag("")
                        ForEach(["short", "medium", "long"], id: \.self) { Text(durations[$0] ?? "") }
                    }.pickerStyle(.inline).labelsHidden()
                } label: { ToolbarLabel(text: durations[duration]) }.help("Duration").accessibilityLabel("Duration: \(durations[duration] ?? "All")")
            }
            let statuses = ["": "Watch status", "unwatched": "Unwatched", "watched": "Watched", "progress": "In progress", "downloaded": "Downloaded"]
            let status = catalog.current.filter == .downloaded ? "downloaded" : catalog.current.filter == .unwatched ? "unwatched" : catalog.current.facets["status"] ?? ""
            Menu {
                Picker("Watch status", selection: Binding(get: { status }, set: { catalog.libraryStatus($0) })) {
                    Text("All").tag("")
                    ForEach(library?.series == nil ? ["unwatched", "watched", "progress", "downloaded"] : ["unwatched", "watched", "downloaded"], id: \.self) { Text(statuses[$0] ?? "") }
                }.pickerStyle(.inline).labelsHidden()
            } label: { ToolbarLabel(text: statuses[status]) }.help("Watch status").accessibilityLabel("Watch status: \(statuses[status] ?? "All")")
            Toggle("HDR", isOn: Binding(get: { catalog.current.facets["hdr"] == "true" }, set: {
                catalog.facet("hdr", $0 ? "true" : nil)
            })).toggleStyle(.checkbox)
            HStack {
                Tool("undo", "Clear filters") { catalog.clearFilters() }
                Tool("close-player", "Close filters") { filtersOpen = false }
            }
            if catalog.facetFailure { Button("Retry filters") { catalog.loadFacets() } }
        }.menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden)
    }

    @ViewBuilder private func searchGroups(_ label: String, kind: String) -> some View {
        if let groups = catalog.page?.groups?.filter({ $0.kind == kind }), !groups.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text(label).font(.cue(19, .bold))
                ForEach(groups, id: \.id) { group in
                    Button(group.title) {
                        if let item = group.item { catalog.open(item) }
                        else { catalog.go(.related(kind, group.id, group.title)) }
                    }
                }
            }
        }
    }

    @ViewBuilder private func titles(_ items: [Title]?) -> some View {
        if items?.isEmpty == true || items == nil && catalog.failed {
            EmptyState(title: catalog.failed ? "Couldn't load titles" : "No matching titles", icon: catalog.screen.icon)
        } else if rows {
            LazyVStack(spacing: 13) {
                ForEach(0..<(items?.count ?? 8), id: \.self) { i in TitleRow(item: items?[i]) }
            }
        } else {
            let count = layout.columns(wide: false)
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: layout.gap), count: count), spacing: 23) {
                ForEach(0..<(items?.count ?? count * 3), id: \.self) { i in Tile(item: items?[i], wide: false) }
            }
        }
    }

    private var refreshKey: KeyboardShortcut? {
        host.shortcut("refresh")?.menuKey.map { key in
            var modifiers: EventModifiers = []
            for (flag, modifier) in [(NSEvent.ModifierFlags.command, EventModifiers.command), (.control, .control), (.option, .option), (.shift, .shift)]
            where key.modifiers.contains(flag) { modifiers.insert(modifier) }
            return KeyboardShortcut(KeyEquivalent(Character(key.character)), modifiers: modifiers)
        }
    }

    private var toolbar: some View {
        HStack(spacing: 8) {
            if library != nil {
                Menu {
                    Picker("Sort", selection: Binding(get: { catalog.current.order }, set: {
                        catalog.filter(order: $0, show: catalog.current.filter)
                    })) {
                        ForEach(Query.Order.allCases, id: \.self) { Text($0.name) }
                    }.pickerStyle(.inline).labelsHidden()
                } label: {
                    ToolbarLabel(icon: "up-down").accessibilityElement()
                        .accessibilityLabel("Sort by: " + catalog.current.order.name)
                }.help("Sort by: " + catalog.current.order.name)
                Tool("settings", "Filters") { filtersOpen.toggle() }
                    .background(filtersOpen ? Color.accentColor.opacity(0.25) : Color.clear, in: Circle())
            } else {
                Menu {
                    Picker("Show", selection: Binding(get: { catalog.current.filter }, set: {
                        catalog.filter(order: catalog.current.order, show: $0)
                    })) {
                        ForEach(Query.Filter.allCases, id: \.self) { Text($0.rawValue) }
                    }.pickerStyle(.inline).labelsHidden()
                } label: { ToolbarLabel(text: catalog.current.filter == .all ? "Filter" : catalog.current.filter.rawValue) }
                    .accessibilityLabel("Filter: " + catalog.current.filter.rawValue)
            }
            if let library {
                @Bindable var host = host
                Menu {
                    Picker("View", selection: $host.list) {
                        Text("Grid").tag(false)
                        Text("List").tag(true)
                    }.pickerStyle(.inline).labelsHidden()
                } label: {
                    ToolbarLabel(icon: host.list ? "list" : "grid")
                        .accessibilityElement().accessibilityLabel("View: " + (host.list ? "List" : "Grid"))
                }.help("View")
                Menu {
                    Button("Refresh") { catalog.refresh() }.keyboardShortcut(refreshKey)
                    Button("Library settings") { viewer.showSettings(for: library.id) }
                    if catalog.canPinHomeView {
                        Button("Pin this view to Home") { catalog.pinHomeView(library) }
                    }
                } label: {
                    ToolbarLabel(icon: "more").accessibilityElement().accessibilityLabel("More actions")
                }.help("More actions")
            }
        }.menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize()
    }
}

private struct ToolbarLabel: View {
    var text: String?
    var icon: String?
    @State private var hovering = false
    var body: some View {
        HStack(spacing: 7) {
            if let icon { CueIcon(name: icon, size: 17) }
            if let text {
                Text(text).font(.cue(14, .semibold)).lineLimit(1)
                CueIcon(name: "chevron", size: 12).rotationEffect(.degrees(90))
            }
        }.padding(.horizontal, text == nil ? 9 : 14).frame(height: 35)
            .background(.primary.opacity(hovering ? 0.22 : 0.13), in: Capsule())
            .contentShape(Capsule()).onHover { hovering = $0 }
    }
}

struct PlaylistEditor: View {
    @Environment(Viewer.self) private var viewer
    @State private var name = ""
    @State private var confirmingDelete = false
    let panel: Viewer.PlaylistPanel

    private var rows: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(panel.rows) { row in
                if panel.adding {
                    Button(row.title) { viewer.editPlaylist(panel, row) }
                } else {
                    HStack {
                        Text(row.title)
                        Spacer()
                        if panel.ordered {
                            Button { viewer.movePlaylist(panel, row, by: -1) } label: { Image(systemName: "arrow.up") }
                                .disabled(row.id == panel.rows.first?.id).help("Move up").accessibilityLabel("Move up: \(row.title)")
                            Button { viewer.movePlaylist(panel, row, by: 1) } label: { Image(systemName: "arrow.down") }
                                .disabled(row.id == panel.rows.last?.id).help("Move down").accessibilityLabel("Move down: \(row.title)")
                        }
                        Button { viewer.editPlaylist(panel, row) } label: { Image(systemName: "minus") }
                            .help("Remove").accessibilityLabel("Remove \(row.title)")
                    }
                }
            }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(panel.collection ? (panel.adding ? "Add to collection" : "Edit collection") : (panel.adding ? "Add to playlist" : "Edit playlist")).font(.headline)
            if panel.adding {
                HStack {
                    TextField(panel.collection ? "Collection name" : "Playlist name", text: $name)
                    let label = panel.collection ? "New collection" : "New playlist"
                    Button { viewer.createPlaylist(panel, name: name) } label: { Image(systemName: "plus") }
                        .help(label).accessibilityLabel(label)
                        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || name.count > 128)
                }
            }
            if panel.rows.isEmpty {
                Text(panel.collection ? (panel.adding ? "No editable collections" : "This collection is empty") : (panel.adding ? "No editable playlists" : "This playlist is empty"))
            } else if panel.rows.count <= 6 {
                rows
            } else {
                ScrollView { rows }.modifier(ScrollEdges()).frame(height: 240)
            }
            HStack {
                if panel.deleteVersion != nil {
                    let label = panel.collection ? "Delete collection…" : "Delete playlist…"
                    Button { confirmingDelete = true } label: { Image(systemName: "trash") }
                        .help(label).accessibilityLabel(label)
                }
                Spacer()
                Button { viewer.playlistPanel = nil } label: { Image(systemName: "xmark") }
                    .help("Close").accessibilityLabel("Close").keyboardShortcut(.cancelAction)
            }
        }.padding(20).frame(width: 400)
            .alert(panel.collection ? "Delete collection?" : "Delete playlist?", isPresented: $confirmingDelete) {
                Button("Cancel", role: .cancel) {}
                Button(panel.collection ? "Delete collection" : "Delete playlist", role: .destructive) { viewer.deletePlaylist(panel) }
            } message: {
                Text("Delete “\(panel.title)”? The titles will stay in your library.")
            }
    }
}

struct DetailView: View {
    @Environment(\.scroller) private var scroller
    @Environment(Catalog.self) private var catalog
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    let item: Title

    private var placeholder: Title {
        var placeholder = item
        if item.kind == .episode { placeholder.spoilersHidden = true }
        return placeholder
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 15) {
            Banner(item: catalog.detail?.item ?? placeholder, detail: true)
                .frame(height: layout.phone ? 435 : min(485, max(365, layout.window.width * 0.35)))
            VStack(alignment: .leading, spacing: 24) {
                if let detail = catalog.detail {
                    copies(detail)
                    ExtraShelf(extras: detail.extras ?? [])
                    if !detail.people.isEmpty || detail.cast?.isEmpty == false { credits(detail) }
                    if let recent = catalog.home?.recent, let library = detail.item.library,
                       let source = catalog.home?.libraries.first(where: { $0.id == library }) {
                        Shelf(destination: .children(source), items: recent.filter { $0.id != detail.item.id && $0.library == library }, wide: false, heading: "More in this library")
                    }
                } else if catalog.failed {
                    EmptyState(title: "Couldn't load details", icon: "offline")
                } else {
                    Placeholder().frame(maxWidth: 280).frame(height: 32)
                    HStack { ForEach(0..<3, id: \.self) { _ in Placeholder().frame(maxWidth: 142).frame(height: 38) } }
                    Placeholder().frame(width: 175, height: 22)
                    HStack { ForEach(0..<4, id: \.self) { _ in Placeholder().aspectRatio(1, contentMode: .fit).frame(maxWidth: 96).clipShape(Circle()) } }
                }
            }.padding(.horizontal, layout.inset)
        }.animation(reduced ? nil : .easeInOut(duration: 0.28), value: catalog.detail != nil || catalog.failed)
            .task(id: catalog.screen.key) { viewer.checkCollectionAccess(item) }
            .onDisappear { viewer.clearCollectionAccess(item) }
            .onChange(of: catalog.fileDetails) {
                // The menu can open them below the window's edge.
                if catalog.fileDetails { withAnimation(reduced ? nil : .default) { scroller?.scrollTo("file-details") } }
            }
    }

    @ViewBuilder private func copies(_ detail: Details) -> some View {
        if let cuts = detail.cuts, cuts.count > 1 {
            ScrollView(.horizontal) {
                HStack {
                    ForEach(cuts) { cut in
                        Button { catalog.select(cut) } label: {
                            HStack {
                                Text(cut.title).font(.cue(14, .semibold))
                                Text(runtime(cut.duration)).foregroundStyle(.secondary)
                            }.padding(.horizontal, 14).frame(height: 36)
                                .background(.blue.opacity(detail.item.id == cut.id ? 0.24 : 0), in: Capsule())
                        }.buttonStyle(.plain).help(cut.resume > 0 ? "Resume at " + clock(cut.resume) : "Play")
                    }
                }
            }.modifier(ScrollEdges(horizontal: true))
        }
        if !detail.versions.isEmpty {
            let row = layout.phone ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 16))
            VStack(alignment: .leading, spacing: 14) {
                row {
                    picker(detail)
                    if let badges = catalog.copy?.formatBadges, !badges.isEmpty {
                        Button { catalog.fileDetails.toggle() } label: {
                            HStack(spacing: 5) {
                                ForEach(badges, id: \.self) { name in
                                    HStack(spacing: 3) {
                                        if name.hasPrefix("Dolby ") || name == "TrueHD" {
                                            CueIcon(name: "format-dolby", size: 14)
                                        }
                                        Text(name).font(.cue(11, .semibold))
                                    }.padding(.horizontal, 5).frame(minHeight: 22)
                                        .overlay { RoundedRectangle(cornerRadius: 4).strokeBorder(.secondary) }
                                }
                            }.frame(minHeight: 28).contentShape(Rectangle()).accessibilityHidden(true)
                        }.buttonStyle(.plain).pointerStyle(.link).help("File details")
                            .accessibilityLabel(badges.joined(separator: ", ") + ". File details")
                            .accessibilityValue(catalog.fileDetails ? "Open" : "Closed")
                    }
                }
                if catalog.fileDetails, let copy = catalog.copy { formats(copy) }
            }.id("file-details")
        }
    }

    private func picker(_ detail: Details) -> some View {
        @Bindable var catalog = catalog
        return Picker("Copy", selection: $catalog.version) {
            ForEach(detail.versions) { version in
                Text(copyName(version, among: detail.versions))
                    .tag(Optional(version.id)).disabled(version.playable == false)
            }
        }.labelsHidden().fixedSize().controlSize(.large)
    }

    /// Two copies with the same name also say their size.
    private func copyName(_ copy: Details.Version, among copies: [Details.Version]) -> String {
        func name(_ copy: Details.Version) -> String {
            copy.name + " · " + (copy.serverName.flatMap { $0.isEmpty ? nil : $0 } ?? copy.provider ?? viewer.provider)
        }
        let same = copies.filter { name($0) == name(copy) }.count > 1
        return [name(copy), same ? copy.size : nil].compactMap { $0 }.joined(separator: " · ")
    }

    private func formats(_ copy: Details.Version) -> some View {
        VStack(alignment: .leading, spacing: 9) {
            if !copy.video.isEmpty { HStack { CueIcon(name: "movies", size: 16); Text(copy.video) } }
            if !copy.sound.isEmpty { HStack { CueIcon(name: "audio", size: 16); Text(copy.sound) } }
            if !copy.subtitles.isEmpty { HStack { CueIcon(name: "subtitles", size: 16); Text(copy.subtitles) } }
        }.font(.cue(14, .medium)).textSelection(.enabled)
    }

    private func credits(_ detail: Details) -> some View {
        let people = detail.cast.flatMap { $0.isEmpty ? nil : $0 } ?? detail.people.map { Details.Cast(name: $0, role: "", id: nil, portrait: nil) }
        return VStack(alignment: .leading, spacing: 14) {
            Text("Cast & Crew").font(.cue(21, .bold))
            ScrollView(.horizontal) {
                LazyHStack(spacing: 15) {
                    ForEach(people.indices, id: \.self) { i in
                        let person = people[i]
                        Button {
                            if let id = person.id { catalog.go(.related("person", id, person.name)) }
                        } label: {
                            VStack(spacing: 5) {
                                ZStack {
                                    if let portrait = person.portrait { Picture(id: portrait) }
                                    else { Circle().fill(.primary.opacity(0.08)); CueIcon(name: "account", size: 35) }
                                }.frame(width: 88, height: 88).clipShape(Circle()).padding(.bottom, 5)
                                Text(person.name).font(.cue(13, .semibold))
                                Text(person.role).font(.cue(12)).foregroundStyle(.secondary)
                            }.lineLimit(1).frame(width: 119)
                        }.buttonStyle(.plain).allowsHitTesting(person.id != nil)
                    }
                }
            }.modifier(ScrollEdges(horizontal: true))
        }
    }
}

private struct SpoilerActions: View {
    @Environment(Host.self) private var host
    @Environment(Catalog.self) private var catalog
    let enabled, hidden: Bool?

    var body: some View {
        if let enabled {
            Button(enabled ? "Stop hiding pictures and plots" : "Hide unwatched pictures and plots") {
                host.send("hide_spoilers", ["value": !enabled])
                catalog.refresh()
            }
        }
        if hidden == true {
            Button("Show pictures and plots") {
                host.send("reveal_spoilers")
                catalog.refresh()
            }
        }
    }
}

private struct ExtraShelf: View {
    @Environment(Host.self) private var host
    let extras: [Details.Extra]

    var body: some View {
        if !extras.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("Trailers & Extras").font(.cue(21, .bold)).accessibilityAddTraits(.isHeader)
                ScrollView(.horizontal) {
                    HStack {
                        ForEach(extras) { extra in
                            Action(extra.title + " · " + extra.kind, "play") {
                                host.send("play_extra", ["id": extra.id])
                            }
                        }
                    }
                }.modifier(ScrollEdges(horizontal: true))
            }
        }
    }
}

@ViewBuilder func ratingScores(_ ratings: [Details.Rating]) -> some View {
    HStack(spacing: 10) {
        ForEach(Array(ratings.enumerated()), id: \.offset) { _, rating in
            if let url = rating.reviewUrl {
                Link(rating.label, destination: url).accessibilityLabel(rating.label + ", open reviews")
            } else {
                Text(rating.label)
            }
        }
    }
}
