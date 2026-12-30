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
                Action("Refresh", "refresh") { host.notice = nil; catalog.refresh() }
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
                }.buttonStyle(.plain)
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
                Menu { ItemActions(item: item) } label: { CueIcon(name: "more") }
                    .menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize().accessibilityLabel("More actions")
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
            Button("Cast…") { viewer.pendingPanel = .cast; catalog.play(item) }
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
        if viewer.provider(for: item.id) == "Jellyfin" {
            Button(item.favorite ? "Remove from Favourites" : "Add to Favourites") {
                host.send("favorite", ["id": item.id, "value": !item.favorite])
            }
        }
        Button("Watch Together") { catalog.go(.together) }
    }
}

struct TitlesView: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Catalog.self) private var catalog
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    private var browsingSearch: Bool {
        guard case let .search(query) = catalog.screen else { return false }
        return query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
    private var rows: Bool {
        if host.list { return true }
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
            let ready = Set(copies.filter { $0.state == "Ready" }.map { $0.item.id })
            return items.filter { ready.contains($0.id) }
        case .unwatched: return items.filter { !$0.watched }
        case .all: return items
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            HStack {
                Text(browsingSearch ? "Recently Added" : catalog.screen.name)
                    .font(.cue(29, .bold)).lineLimit(1).minimumScaleFactor(0.64)
                Spacer()
                if !browsingSearch { filters }
            }
            if case let .children(title) = catalog.screen, title.kind != .library {
                HStack {
                    Action("Play", "play") { catalog.play(title) }
                    Action("Download", "download") { viewer.download(title) }
                }
            }
            titles(items)
            if catalog.page?.next != nil {
                Button("Load more") { catalog.refresh(more: true) }.disabled(catalog.refreshing)
                    .frame(maxWidth: .infinity)
            }
        }.padding(.horizontal, layout.inset)
            .animation(reduced ? nil : .easeInOut(duration: 0.28), value: items != nil || catalog.failed)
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

    private var filters: some View {
        Menu {
            if case let .children(title) = catalog.screen, title.kind == .library {
                Picker("Sort", selection: Binding(get: { catalog.current.order }, set: {
                    catalog.filter(order: $0, show: catalog.current.filter)
                })) {
                    Text("Title").tag(Query.Order.title)
                    Text("Title, Z to A").tag(Query.Order.reverse)
                    Text("Date added").tag(Query.Order.added)
                    Text("Release date").tag(Query.Order.release)
                    Text("Year").tag(Query.Order.year)
                }
            }
            Picker("Show", selection: Binding(get: { catalog.current.filter }, set: {
                catalog.filter(order: catalog.current.order, show: $0)
            })) {
                ForEach(Query.Filter.allCases, id: \.self) { Text($0.rawValue) }
            }
            Button("Refresh") { catalog.refresh() }
        } label: { CueIcon(name: "up-down", size: 19) }
            .menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize().accessibilityLabel("Sort and filter")
    }
}

struct DetailView: View {
    @Environment(Catalog.self) private var catalog
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    let item: Title

    var body: some View {
        VStack(alignment: .leading, spacing: 15) {
            Banner(item: catalog.detail?.item ?? item, detail: true)
                .frame(height: layout.phone ? 435 : min(485, max(365, layout.window.width * 0.35)))
            VStack(alignment: .leading, spacing: 24) {
                if let detail = catalog.detail {
                    copies(detail)
                    actions(detail.item)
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
    }

    @ViewBuilder private func copies(_ detail: Details) -> some View {
        @Bindable var catalog = catalog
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
            }.modifier(ShelfEdges())
        }
        if !detail.versions.isEmpty {
            Picker("Copy", selection: $catalog.version) {
                ForEach(detail.versions) { version in
                    Text([version.label, version.provider ?? viewer.provider, version.duration > 0 ? runtime(version.duration) : nil]
                        .compactMap { $0 }.joined(separator: " · "))
                        .tag(Optional(version.id)).disabled(version.playable == false)
                }
            }.frame(maxWidth: 405).controlSize(.large)
            if let selected = detail.versions.first(where: { $0.id == catalog.version }) {
                formats(selected)
            }
        }
    }

    private func formats(_ version: Details.Version) -> some View {
        let dimensions = version.width.flatMap { w in version.height.map { "\(w) × \($0)" } }
        let size = version.sizeBytes.map { ByteCountFormatter.string(fromByteCount: Int64($0), countStyle: .file) }
        let rate = version.bitrateBps.map { String(format: "%.1f Mb/s", Double($0) / 1_000_000) }
        let video = [version.container?.uppercased(), size, dimensions, version.codec?.uppercased(), version.dynamicRange, rate]
            .compactMap { $0 }.joined(separator: " · ")
        var seen = Set<String>()
        let audio = (version.audio ?? []).map(\.description).filter { !$0.isEmpty && seen.insert($0).inserted }
        return VStack(alignment: .leading, spacing: 9) {
            if !video.isEmpty { HStack { CueIcon(name: "movies", size: 16); Text(video) } }
            if !audio.isEmpty { HStack { CueIcon(name: "audio", size: 16); Text(audio.joined(separator: "  /  ")) } }
        }.font(.cue(14, .medium)).textSelection(.enabled)
    }

    private func actions(_ title: Title) -> some View {
        ScrollView(.horizontal) {
            HStack(spacing: 9) {
                if let series = title.series { Action("All episodes", "shows") { catalog.go(.related("episodes", series, title.name)) } }
                Action("Cast", "cast") { viewer.pendingPanel = .cast; catalog.play(title) }
                Action("Watch Together", "party") { catalog.go(.together) }
                Action(title.watched ? "Mark unwatched" : "Mark watched", title.watched ? "not-watched" : "watched") {
                    host.send("watched", ["id": title.id, "value": !title.watched])
                }
                if viewer.provider(for: title.id) == "Jellyfin" {
                    Action(title.favorite ? "Unfavourite" : "Favourite", title.favorite ? "star" : "star-outline") {
                        host.send("favorite", ["id": title.id, "value": !title.favorite])
                    }
                }
            }
        }.modifier(ShelfEdges())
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
            }.modifier(ShelfEdges())
        }
    }
}
