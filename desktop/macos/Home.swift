import SwiftUI

struct HomeView: View {
    @Environment(Catalog.self) private var catalog
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var preview: Title?
    @State private var posterWidth = 148.0

    var body: some View {
        let home = catalog.home
        VStack(alignment: .leading, spacing: 14) {
            if home == nil && catalog.failed || home?.libraries.isEmpty == true && home?.featured.isEmpty == true && home?.rows?.contains(where: { $0.failed || !($0.channels ?? []).isEmpty }) != true {
                EmptyState(title: catalog.failed ? "Can't reach your server" : "No libraries available", icon: "offline")
            } else {
                if home?.featured.isEmpty != true {
                    Spotlight(titles: home?.featured ?? [], preview: preview).frame(height: layout.banner)
                }
                VStack(alignment: .leading, spacing: 21) {
                    if catalog.shelves != nil {
                        HStack {
                            Spacer()
                            HomePosterSize(preview: $posterWidth)
                        }
                    }
                    if let rows = home?.rows {
                        ForEach(rows) { row in
                            if row.failed {
                                Button("\(row.title) couldn't load. Try again") { catalog.refresh() }
                                    .disabled(catalog.refreshing)
                            }
                            if row.id == "live.channels" {
                                if let channels = row.channels, !channels.isEmpty {
                                    ChannelShelf(title: row.title, channels: channels)
                                }
                            } else {
                                let destination: Destination? = row.id == "resume" ? .resume : row.id == "next_up" ? .nextUp : nil
                                Shelf(destination: destination, items: row.items, wide: row.wide ?? (destination != nil), heading: row.title)
                            }
                        }
                    } else {
                        if let home { Shelf(destination: .resume, items: home.resume, wide: true) }
                        Shelf(destination: .recent, items: home?.recent, wide: false)
                        Shelf(destination: .nextUp, items: home?.nextUp, wide: true)
                    }
                    if let watchlist = home?.watchlist { Shelf(destination: .watchlist, items: watchlist, wide: false) }
                    if let home, home.featured.isEmpty { Libraries() }
                }.padding(.horizontal, layout.inset)
                    .environment(\.bannerPreview, $preview)
                    .environment(\.homePosterWidth, CGFloat(posterWidth))
                    // A first connection has no shelf order yet. Fade the group
                    // into place rather than sliding rows past one another.
                    .id(home != nil).transition(.opacity)
            }
        }
        .environment(\.openingHome, true)
        .onChange(of: catalog.shelves?.scope, initial: true) { posterWidth = Double(catalog.shelves?.posterWidth ?? 148) }
        .onChange(of: catalog.shelves?.posterWidth) { posterWidth = Double(catalog.shelves?.posterWidth ?? 148) }
        .animation(reduced ? nil : .easeInOut(duration: 0.28), value: home != nil || catalog.failed)
    }
}

extension Home {
    var openingPosters: [Title] {
        let shelves = rows?.filter { $0.id != "live.channels" }.map(\.items) ?? [resume, recent, nextUp]
        let titles = shelves + [watchlist]
        var seen = Set<String>()
        var posters = [Title]()
        // Sample across shelves instead of letting the first two fill the wall.
        for index in 0..<(titles.map(\.count).max() ?? 0) {
            for shelf in titles where shelf.indices.contains(index) {
                let item = shelf[index]
                guard !item.homePoster.isEmpty, seen.insert(item.homePoster).inserted else { continue }
                posters.append(item)
                if posters.count == 12 { return posters }
            }
        }
        return posters
    }
}

extension Title {
    var homePoster: String { spoilersHidden == true ? series ?? "" : poster ?? id }
    var homePosterRevision: String? { spoilersHidden == true ? nil : posterRevision }
}

private struct ChannelShelf: View {
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    let title: String
    let channels: [Channel]

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(.cue(layout.phone ? 19 : 21, .bold)).accessibilityAddTraits(.isHeader).frame(height: 30)
            ScrollView(.horizontal) {
                LazyHStack(spacing: layout.gap) {
                    ForEach(channels) { channel in
                        Button { host.send("tune", ["pin": channel.id]) } label: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text(channel.number).font(.cue(14, .medium)).foregroundStyle(.secondary)
                                Text(channel.name).font(.cue(18, .bold)).lineLimit(2)
                            }.padding(16).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                                .background(.blue.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                                .contentShape(Rectangle())
                        }.buttonStyle(.plain)
                            .frame(width: layout.tile(wide: true), height: layout.tile(wide: true) * 9 / 16)
                            .contextMenu {
                                Button("Unpin from Home") { host.send("set_channel_pin", ["id": channel.id, "pinned": false]) }
                            }
                    }
                }
            }.frame(width: layout.inner).modifier(ScrollEdges(horizontal: true))
        }
    }
}

private struct Spotlight: View {
    @Environment(Catalog.self) private var catalog
    @Environment(Viewer.self) private var viewer
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var rotating = true
    @State private var hovering = false
    @FocusState private var focused: Bool
    let titles: [Title]
    let preview: Title?

    private var index: Int { titles.firstIndex { $0.id == catalog.featuredSelection } ?? 0 }
    private var running: Bool {
        titles.count > 1 && preview == nil && !reduced && rotating && !hovering && !focused && !viewer.player.shown && !catalog.palette && viewer.opening == nil
    }

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            if !titles.isEmpty {
                let title = preview ?? titles[index]
                Banner(item: title, detail: false).id(title.id).transition(.opacity)
                if titles.count > 1 {
                    HStack(spacing: 0) {
                        if !reduced {
                            Tool(rotating ? "pause" : "play", rotating ? "Pause banner" : "Rotate banner", size: 12) { rotating.toggle() }
                        }
                        ForEach(titles.indices, id: \.self) { i in
                            Button { catalog.featuredSelection = titles[i].id } label: {
                                Circle().fill(.white.opacity(titles[i].id == title.id ? 1 : 0.43)).frame(width: 7, height: 7)
                                    .frame(width: 18, height: 28).contentShape(Rectangle())
                            }.buttonStyle(.plain).accessibilityLabel(titles[i].name)
                                .accessibilityAddTraits(titles[i].id == title.id ? .isSelected : [])
                        }
                    }
                    .padding(.trailing, 7).background(.black.opacity(0.23), in: Capsule()).foregroundStyle(.white)
                    .padding(.bottom, layout.phone ? 6 : 28).padding(.trailing, layout.phone ? 0 : layout.inset)
                    .frame(maxWidth: .infinity, alignment: layout.phone ? .center : .trailing)
                }
            } else {
                ZStack(alignment: .bottomLeading) {
                    Color(red: 0.08, green: 0.13, blue: 0.17)
                    VStack(alignment: layout.phone ? .center : .leading, spacing: 16) {
                        Placeholder().frame(width: min(layout.inner * 0.7, 380), height: 48)
                        Placeholder().frame(width: 185, height: 15)
                        HStack { ForEach([117, 105, 38, 39], id: \.self) { w in Placeholder().frame(width: CGFloat(w), height: 38).clipShape(Capsule()) } }
                    }.frame(maxWidth: .infinity, alignment: layout.phone ? .center : .leading)
                        .padding(.horizontal, layout.inset).padding(.bottom, layout.phone ? 46 : 26)
                }
            }
        }
        .animation(reduced ? nil : .easeInOut(duration: 0.35), value: preview?.id ?? (titles.isEmpty ? nil : titles[index].id))
        .focused($focused)
        .onHover { hovering = $0 }
        .task(id: running ? titles.map(\.id) : []) {
            guard running else { return }
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(8)) } catch { return }
                guard titles.count > 1 else { return }
                catalog.featuredSelection = titles[(index + 1) % titles.count].id
            }
        }
    }
}

struct Banner: View {
    @Environment(Catalog.self) private var catalog
    @Environment(Host.self) private var host
    @Environment(Viewer.self) private var viewer
    @Environment(\.displayScale) private var scale
    @Environment(\.layout) private var layout
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var retainedLogo: (id: String, image: CGImage)?
    let item: Title
    let detail: Bool
    private var centered: Bool { !detail && layout.phone }
    private var saved: Bool {
        catalog.home?.watchlist.contains { $0.id == item.id } == true
    }
    private var metadata: String {
        var parts = [item.metadata]
        if !detail, let timeLeft = item.timeLeft { parts.append(timeLeft) }
        if let edition = item.edition, !edition.isEmpty { parts.append(edition) }
        if detail, let genre = catalog.detail?.genres.first { parts.append(genre) }
        return parts.filter { !$0.isEmpty }.joined(separator: "     ·     ")
    }

    var body: some View {
        let picture = item.spoilersHidden == true ? item.series ?? "" : item.id
        let revision = item.spoilersHidden == true ? nil : item.backdropRevision
        ZStack(alignment: .bottomLeading) {
            Picture(id: picture, wide: true, revision: revision, openingTile: false)
                .overlay {
                    Picture(id: picture, wide: true, revision: revision).blur(radius: 13, opaque: true)
                        .mask(LinearGradient(colors: [.black, .clear], startPoint: .bottom, endPoint: UnitPoint(x: 0.5, y: 0.58)))
                }
                .background(Color(red: 0.08, green: 0.13, blue: 0.17))
            if !centered {
                LinearGradient(colors: [.black.opacity(0.67), .clear], startPoint: .leading, endPoint: UnitPoint(x: 0.8, y: 0.5))
            }
            LinearGradient(stops: [
                .init(color: scheme == .dark ? Color(red: 0.071, green: 0.075, blue: 0.082) : .black.opacity(0.64), location: 0),
                .init(color: .black.opacity(centered ? 0.64 : 0.22), location: 0.32),
                .init(color: .clear, location: 0.87)
            ], startPoint: .bottom, endPoint: .top)
            VStack(alignment: centered ? .center : .leading, spacing: 11) {
                if let series = item.series, item.kind == .episode {
                    Button { catalog.go(.related("episodes", series, item.name)) } label: { titleArt }
                        .buttonStyle(.plain).accessibilityLabel("All episodes of " + item.name)
                } else if detail { titleArt }
                else { Button { catalog.open(item) } label: { titleArt }.buttonStyle(.plain).accessibilityLabel(item.name) }
                if detail, let ratings = catalog.detail?.ratings, !ratings.isEmpty {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 10) {
                            Text(metadata).fixedSize()
                            ratingScores(ratings)
                        }
                        VStack(alignment: .leading, spacing: 4) {
                            Text(metadata)
                            ratingScores(ratings)
                        }
                    }.font(.cue(14, .medium))
                } else {
                    Text(metadata).font(.cue(14, .medium)).lineLimit(1).minimumScaleFactor(0.8)
                }
                if detail {
                    Group {
                        if let details = catalog.detail {
                            Text(details.summary).font(.cue(15)).lineSpacing(3).lineLimit(layout.phone ? 3 : 2)
                        } else if !catalog.failed {
                            VStack(alignment: .leading) { Placeholder().frame(height: 14); Placeholder().frame(maxWidth: 280, maxHeight: 14) }
                        }
                    }.frame(maxWidth: 520, minHeight: layout.phone ? 62 : 43, alignment: .leading)
                }
                Group { if detail { TitleActions(item: item) } else { actions } }.padding(.top, 4)
            }
            .frame(maxWidth: .infinity, alignment: centered ? .center : .leading)
            .padding(.horizontal, layout.inset).padding(.bottom, centered ? 46 : 25).padding(.top, 62)
            .environment(\.colorScheme, .dark).foregroundStyle(.white)
        }.clipped().animation(reduced ? nil : .easeInOut(duration: 0.3), value: catalog.detail != nil)
    }

    private var titleArt: some View {
        let size: CGFloat = layout.phone ? 39 : min(66, layout.window.width * 0.049)
        let bounds = CGSize(width: min(680, layout.inner), height: size * (detail ? 1.75 : 1.4))
        let key = item.logo.map { Artwork.Key(id: $0, wide: false, size: bounds, scale: scale) }
        let frame = key.map(viewer.artwork.frame)
        let logo = frame?.image ?? (retainedLogo?.id == item.logo ? retainedLogo?.image : nil)
        let align: Alignment = centered ? .center : .leading
        return Text(item.name).font(.cue(size, .bold))
            .lineLimit(detail ? 2 : 1).minimumScaleFactor(0.48).multilineTextAlignment(centered ? .center : .leading)
            .opacity(logo == nil ? 1 : 0)
            .frame(maxWidth: min(680, layout.inner), alignment: align)
            .frame(height: size * (detail ? 1.75 : 1.4), alignment: align)
            .overlay(alignment: align) {
                if let logo {
                    Image(decorative: logo, scale: 1).resizable().scaledToFit().transition(.opacity)
                }
            }
            .shadow(color: .black.opacity(0.3), radius: 12)
            .animation(reduced ? nil : .easeInOut(duration: 0.32), value: logo != nil)
            .openingPicture(key, frame, active: !detail && viewer.opening != nil)
            .onChange(of: frame?.image.map(ObjectIdentifier.init), initial: true) {
                if let key, let image = frame?.image { retainedLogo = (key.id, image) }
            }
            .task(id: "\(viewer.artwork.generation):\(key?.name ?? "")") {
                guard let key, let frame else { return }
                if logo != nil, frame.image == nil {
                    do { try await Task.sleep(for: .milliseconds(110)) } catch { return }
                }
                viewer.artwork.fetch(key, into: frame)
            }
    }

    private var actions: some View {
        HStack(spacing: layout.phone ? 6 : 9) {
            Action(item.action, "play", primary: true) { catalog.play(item) }
            Action("Details", "info") { catalog.open(item) }
            Tool(saved ? "check" : "add", saved ? "Remove from Watchlist" : "Add to Watchlist") {
                host.send("watchlist", ["id": item.id, "value": !saved])
            }.background(.white.opacity(0.16), in: Circle())
            Menu { ItemActions(item: item) } label: {
                CueIcon(name: "more").padding(9).background(.white.opacity(0.16), in: Circle())
                    .accessibilityElement().accessibilityLabel("More actions")
            }.menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize()
        }
    }
}

struct Shelf: View {
    @Environment(Catalog.self) private var catalog
    @Environment(\.layout) private var layout
    @Environment(\.homePosterWidth) private var posterWidth
    @Environment(\.accessibilityReduceMotion) private var reduced
    let destination: Destination?
    let items: [Title]?
    let wide: Bool
    var heading: String?
    @State private var offset = 0
    @State private var edges: HorizontalEdge.Set = []

    private var tileWidth: CGFloat { (!wide ? posterWidth : nil) ?? layout.tile(wide: wide) }
    private var visibleCount: Int { max(1, Int((layout.inner + layout.gap) / (tileWidth + layout.gap))) }

    var body: some View {
        if items?.isEmpty != true {
            ScrollViewReader { proxy in
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 4) {
                        if items == nil {
                            Placeholder().frame(width: 145, height: 19)
                        } else if let destination {
                            Button { catalog.go(destination) } label: {
                                HStack(spacing: 5) {
                                    Text(heading ?? destination.name).font(.cue(layout.phone ? 19 : 21, .bold))
                                    CueIcon(name: "chevron", size: 15).foregroundStyle(.secondary)
                                }
                            }.buttonStyle(.plain)
                        } else if let heading {
                            Text(heading).font(.cue(layout.phone ? 19 : 21, .bold)).accessibilityAddTraits(.isHeader)
                        }
                        Spacer()
                        let count = visibleCount
                        if let items, items.count > count {
                            if edges.contains(.leading) { Tool("chevron.left", "Scroll left", size: 14) { scroll(proxy, by: -count, limit: items.count - count) } }
                            if edges.contains(.trailing) { Tool("chevron", "Scroll right", size: 14) { scroll(proxy, by: count, limit: items.count - count) } }
                        }
                    }.frame(height: 30)
                    ScrollView(.horizontal) {
                        LazyHStack(alignment: .top, spacing: layout.gap) {
                            ForEach(0..<(items?.count ?? visibleCount), id: \.self) { index in
                                Tile(item: items?[index], wide: wide).frame(width: tileWidth).id(index)
                            }
                        }
                    }.frame(width: layout.inner)
                        .modifier(ScrollEdges(horizontal: true, visible: $edges))
                        .onScrollGeometryChange(for: Int.self) { geo in
                            Int((geo.contentOffset.x / (tileWidth + layout.gap)).rounded())
                        } action: { _, value in offset = max(0, value) }
                }
            }
        }
    }

    private func scroll(_ proxy: ScrollViewProxy, by delta: Int, limit: Int) {
        let target = min(limit, max(0, offset + delta))
        withAnimation(reduced ? nil : .default) { proxy.scrollTo(target, anchor: .leading) }
    }
}

extension EnvironmentValues {
    @Entry var bannerPreview: Binding<Title?>? = nil
    @Entry var homePosterWidth: CGFloat? = nil
}

struct Tile: View {
    @Environment(Catalog.self) private var catalog
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.bannerPreview) private var preview
    @Environment(\.homePosterWidth) private var posterWidth
    let item: Title?
    let wide: Bool
    @State private var hovering = false

    var body: some View {
        Button { if let item { catalog.open(item) } } label: {
            VStack(alignment: .leading, spacing: 8) {
                Thumbnail(item: item, wide: wide, topAligned: !wide && posterWidth != nil)
                    .aspectRatio(wide ? 16 / 9 : posterWidth == nil ? 2 / 3 : 5 / 8, contentMode: .fit)
                    .overlay {
                        if hovering && item?.playable == true {
                            CueIcon(name: "play", size: 22).padding(13).background(.black.opacity(0.55), in: Circle()).foregroundStyle(.white)
                        }
                    }
                TitleCaption(item: item)
            }.contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(item == nil)
            .overlay {
                if hovering, let item, item.playable {
                    VStack {
                        Button { catalog.play(item) } label: { Color.clear.frame(width: 50, height: 50).contentShape(Circle()) }
                            .buttonStyle(.plain).accessibilityLabel(item.action + " " + item.name)
                    }.padding(.bottom, 47)
                }
            }
            .onHover { hovering = $0 }
            .task(id: hovering ? item?.id : nil) {
                guard let preview, let item else { return }
                do { try await Task.sleep(for: .milliseconds(hovering ? 145 : 350)) } catch { return }
                if hovering { preview.wrappedValue = item }
                else if preview.wrappedValue?.id == item.id { preview.wrappedValue = nil }
            }
            .onDisappear { if preview?.wrappedValue?.id == item?.id { preview?.wrappedValue = nil } }
            .animation(reduced ? nil : .easeOut(duration: 0.2), value: hovering)
            .contextMenu { if let item { ItemActions(item: item) } }
    }
}

struct Thumbnail: View {
    let item: Title?
    let wide: Bool
    var topAligned = false
    var body: some View {
        ZStack(alignment: .bottomLeading) {
            if let item {
                Picture(id: wide && item.spoilersHidden != true ? item.id : item.homePoster, wide: wide,
                        revision: wide && item.spoilersHidden != true ? item.backdropRevision : item.homePosterRevision,
                        openingTile: true, topAligned: topAligned)
                    .overlay(alignment: .topTrailing) {
                        if let remaining = item.unwatchedEpisodes, remaining > 0 {
                            Text(remaining, format: .number).font(.cue(14, .bold)).monospacedDigit()
                                .foregroundStyle(.white).padding(.horizontal, 8).padding(.vertical, 4)
                                .background(.black.opacity(0.85), in: Capsule()).padding(7)
                                .accessibilityLabel("\(remaining) unwatched")
                        }
                    }
                if item.progress > 0 && item.progress < 1 {
                    GeometryReader { geo in
                        Capsule().fill(Color(red: 0.65, green: 0.84, blue: 1)).frame(width: geo.size.width * item.progress)
                    }.frame(height: 5).background(.black.opacity(0.55), in: Capsule()).padding(8)
                        .accessibilityElement().accessibilityLabel("Watched").accessibilityValue(Text(item.progress, format: .percent))
                } else if item.watched || item.progress == 1 {
                    CueIcon(name: "check", size: 13).padding(5).foregroundStyle(.white).background(.black.opacity(0.55), in: Circle()).padding(7)
                        .accessibilityLabel("Watched")
                }
            } else { Placeholder() }
        }.clipShape(RoundedRectangle(cornerRadius: 10))
    }
}

struct TitleCaption: View {
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(Catalog.self) private var catalog
    let item: Title?
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let item {
                Text(item.name).font(.cue(14, .semibold))
                Group {
                    if case let .children(parent) = catalog.screen, parent.kind == .library {
                        Text(item.year.map(String.init) ?? "")
                    } else if [.release, .oldestRelease].contains(catalog.current.order), let date = item.releaseDate {
                        Text(date)
                    } else {
                        Text(item.episode ?? item.timeLeft ?? item.metadata)
                    }
                }.font(.cue(12)).foregroundStyle(.secondary)
            } else {
                Placeholder().frame(maxWidth: 118).frame(height: 14)
                Placeholder().frame(maxWidth: 75).frame(height: 11)
            }
        }.lineLimit(1).frame(maxWidth: .infinity, minHeight: 37, maxHeight: 37, alignment: .leading)
            .id(item?.id).transition(.opacity)
            .animation(reduced ? nil : .easeInOut(duration: 0.25), value: item?.id)
    }
}
