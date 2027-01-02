import AppKit
import Observation

struct Title: Decodable, Hashable, Identifiable {
    enum Kind: String, Decodable {
        case library = "Library", movie = "Movie", series = "Series", season = "Season"
        case episode = "Episode", collection = "Collection", playlist = "Playlist", channel = "Channel"
        case clip = "Clip"
    }

    var id: String
    var library, edition: String?
    var libraryType: String?
    var sidebarProviders: [String]?
    var sidebarServer: String?
    let title: String
    let kind: Kind
    let series, seriesTitle, poster: String?
    let posterRevision, backdropRevision: String?
    var logo: String?
    let season, number, episodeEnd, year, lastPlayed: Int?
    let releaseDate: String?
    let totalEpisodes, unwatchedEpisodes: Int?
    var duration, resume: Int
    let watched, favorite: Bool
    var spoilersHidden: Bool? = nil

    var playable: Bool { kind == .movie || kind == .episode }
    var name: String { kind == .episode ? seriesTitle ?? title : title }
    var episode: String? {
        guard kind == .episode, let season, let number else { return nil }
        var code = String(format: "S%02d E%02d", season, number)
        if let episodeEnd, episodeEnd > number { code += String(format: "–%02d", episodeEnd) }
        return code + " · " + title
    }
    var metadata: String {
        [episode, year.map(String.init), duration > 0 ? runtime(duration) : nil]
            .compactMap { $0 }.joined(separator: "     ·     ")
    }
    var progress: Double {
        if kind == .series || kind == .season {
            guard let totalEpisodes, totalEpisodes > 0, let unwatchedEpisodes, (0...totalEpisodes).contains(unwatchedEpisodes) else { return 0 }
            return Double(totalEpisodes - unwatchedEpisodes) / Double(totalEpisodes)
        }
        return duration > 0 ? min(1, Double(resume) / Double(duration)) : 0
    }
    var timeLeft: String? {
        guard resume > 0, duration > resume else { return nil }
        let remaining = duration - resume
        return remaining < 60_000 ? "Under 1 min left" : runtime(remaining) + " left"
    }
    var action: String { resume > 0 && !watched ? "Resume" : "Play" }
}

func runtime(_ ms: Int) -> String {
    let minutes = ms / 60_000
    return minutes < 60 ? "\(minutes) min" : "\(minutes / 60)h \(minutes % 60)m"
}

func clock(_ ms: Int) -> String {
    let seconds = max(0, ms / 1000)
    let rest = String(format: "%02d:%02d", seconds / 60 % 60, seconds % 60)
    return seconds >= 3600 ? "\(seconds / 3600):" + rest : rest
}

struct HomeShelves: Decodable {
    struct Row: Decodable, Identifiable {
        let id, title: String
        let visible, wide: Bool
        let limit: Int?
        let sort: String?
        let pinnedView: Bool?
    }
    let scope: String
    let rows: [Row]
    let canReset, canUndo: Bool
    let posterWidth: Int?
}

struct Home: Decodable {
    struct Row: Decodable, Identifiable {
        let id, title: String
        var items: [Title]
        let failed: Bool
        let wide: Bool?
        var channels: [Channel]?
    }
    let libraries, recent, nextUp: [Title]
    var rows: [Row]?
    let sourceLibraries: [Title]?
    var navigationLibraries: [Title]?
    let navigationScope: String?
    var resume, watchlist: [Title]
    let shelves: HomeShelves?
    var featured: [Title] {
        var seen = Set<String>()
        return Array((resume + nextUp + recent).filter { seen.insert($0.id).inserted }.prefix(5))
    }
}

struct Details: Decodable {
    struct Version: Decodable, Identifiable {
        let id, label: String
        let duration: Int
        let width, height: Int?
        let provider, serverName: String?
        let playable: Bool?
        let container, codec, hdrFormat: String?
        let sizeBytes, bitrateBps, dolbyVisionProfile: Int?
        let audio: [Audio]?
        let subtitleTracks: [Subtitle]?
        let formatBadges: [String]?
        let formatResolution: String?

        struct Audio: Decodable {
            let codec, layout: String?
            let channels: Int?
            let atmos, dtsX: Bool?

            var description: String {
                [codec?.uppercased(), layout ?? channels.map { "\($0) ch" },
                 atmos == true ? "Dolby Atmos" : nil, dtsX == true ? "DTS:X" : nil]
                    .compactMap { $0 }.joined(separator: " · ")
            }
        }

        struct Subtitle: Decodable {
            let codec, language: String?
            let forced, external: Bool

            var description: String {
                let name = language.map { Locale.current.localizedString(forLanguageCode: $0) ?? $0.uppercased() }
                return [name ?? "Unknown language", codec?.uppercased(), forced ? "Forced" : nil, external ? "Separate file" : nil]
                    .compactMap { $0 }.joined(separator: " · ")
            }
        }

        var dynamicRange: String? {
            switch hdrFormat {
            case "Sdr": "SDR"
            case "Hdr": "HDR"
            case "Hdr10": "HDR10"
            case "Hdr10Plus": "HDR10+"
            case "Hlg": "HLG"
            case "DolbyVision": "Dolby Vision" + (dolbyVisionProfile.map { " P\($0)" } ?? "")
            default: nil
            }
        }

        /// Names this copy in the picker, such as "4K".
        var name: String { formatResolution ?? label.components(separatedBy: " · ")[0] }
        var size: String? { sizeBytes.map { ByteCountFormatter.string(fromByteCount: Int64($0), countStyle: .file) } }

        var video: String {
            let dimensions = width.flatMap { w in height.map { "\(w) × \($0)" } }
            let rate = bitrateBps.map { String(format: "%.1f Mb/s", Double($0) / 1_000_000) }
            return [container?.uppercased(), size, dimensions, codec?.uppercased(), dynamicRange, rate]
                .compactMap { $0 }.joined(separator: " · ")
        }
        var sound: String { (audio ?? []).map(\.description).filter { !$0.isEmpty }.joined(separator: "  /  ") }
        var subtitles: String { (subtitleTracks ?? []).map(\.description).joined(separator: "  /  ") }
        var described: Bool { !video.isEmpty || !sound.isEmpty || !subtitles.isEmpty }
    }
    struct Cast: Decodable {
        let name, role: String
        let id, portrait: String?
    }
    struct Cut: Decodable, Identifiable {
        let id, title: String
        let duration, resume: Int
    }
    struct Rating: Decodable {
        let label: String
        let reviewUrl: URL?
    }
    struct Extra: Decodable, Identifiable {
        let id, title, kind: String
    }
    let cast: [Cast]?
    let cuts: [Cut]?
    let ratings: [Rating]?
    let extras: [Extra]?
    let hideSpoilers, spoilersHidden: Bool?
    let item: Title
    let summary: String
    let genres, people: [String]
    let versions: [Version]
    let edition: String?
    let plexWatchlisted: Bool?
}

struct Page: Decodable {
    struct Group: Decodable {
        let id, title, kind: String
        let item: Title?
    }
    var items: [Title]
    let next: Int?
    var groups: [Group]?
    var ratings: [Details.Rating]? = nil
    var extras: [Details.Extra]? = nil
    var hideSpoilers: Bool? = nil
    var spoilersHidden: Bool? = nil
    var libraryPlayback: Bool? = nil
}

enum Destination: Hashable {
    case home, library, downloads, live, together, settings
    case titles(String, String), children(Title), details(Title), search(String)
    case related(String, String, String)

    static let resume = Self.titles("resume", "Continue Watching")
    static let watchlist = Self.titles("watchlist", "Watchlist")
    static let recent = Self.titles("recent", "Recently Added")
    static let nextUp = Self.titles("next_up", "Up Next")
    static let favorites = Self.titles("favorites", "Favourites")
    static let collections = Self.titles("collections", "Collections")
    static let playlists = Self.titles("playlists", "Playlists")
    static let tabs: [Self] = [.home, .library, .downloads, .live, .search("")]

    var sidebarGroup: Int {
        switch self {
        case .home: 0
        case .children: 2
        case .favorites, .collections, .playlists: 3
        default: 1
        }
    }

    var sidebarLabel: String {
        guard case let .children(item) = self else { return name }
        return ([name] + (item.sidebarProviders ?? []) + [item.sidebarServer].compactMap { $0 }).joined(separator: ", ")
    }

    var name: String {
        switch self {
        case .home: "Home"
        case .library: "Library"
        case .downloads: "Downloads"
        case .live: "Live TV"
        case .together: "Watch Together"
        case .settings: "Settings"
        case let .related(_, _, name): name
        case let .titles(_, name): name
        case let .children(item), let .details(item): item.title
        case .search: "Search"
        }
    }

    var icon: String {
        switch self {
        case .home: "home"
        case .library: "library"
        case .downloads: "download"
        case .live: "live-tv"
        case .together: "party"
        case .settings: "settings"
        case .related: "account"
        case .search: "search"
        case .titles("resume", _): "clock"
        case .titles("watchlist", _): "bookmark"
        case .titles("recent", _): "released"
        case .titles("next_up", _): "skip-next"
        case .titles("favorites", _): "star-outline"
        case .titles("collections", _): "grid"
        case .titles: "queue"
        case let .children(item): item.title.localizedCaseInsensitiveContains("TV") ? "shows" : "movies"
        case .details: "info"
        }
    }

    var key: String {
        if case let .related(kind, id, _) = self { return kind + ":" + id }
        if case let .children(item) = self { return "library:" + item.id }
        if case let .details(item) = self { return "details:" + item.id }
        if case let .search(query) = self { return "search:" + query }
        return name
    }

    var tab: Destination {
        switch self {
        case .home, .downloads, .live: self
        case .search: .search("")
        default: .library
        }
    }
}

struct Query: Hashable {
    enum Order: String, CaseIterable {
        case title = "Title", reverse = "Reverse", added = "Newest", release = "ReleaseDate", year = "Year"
        case oldestAdded = "Newest:ascending", oldestRelease = "ReleaseDate:ascending", oldestYear = "Year:ascending"
        case rating = "Rating", lowestRating = "Rating:ascending"
        case lastWatched = "LastWatched", firstWatched = "LastWatched:ascending"
        var name: String {
            switch self {
            case .title: "Title"
            case .reverse: "Title, Z to A"
            case .added: "Date added ↓"
            case .oldestAdded: "Date added ↑"
            case .release: "Release date ↓"
            case .oldestRelease: "Release date ↑"
            case .year: "Year ↓"
            case .oldestYear: "Year ↑"
            case .rating: "Rating ↓"
            case .lowestRating: "Rating ↑"
            case .lastWatched: "Last watched ↓"
            case .firstWatched: "Last watched ↑"
            }
        }
    }
    enum Filter: String, CaseIterable {
        case all = "All", unwatched = "Unwatched", inProgress = "In progress", downloaded = "Downloaded"
    }
    var screen: Destination = .home
    var order: Order = .title
    var filter: Filter = .all
    var facets: [String: String] = [:]
}

@MainActor @Observable final class Catalog {
    private(set) var current = Query()
    private(set) var history: [Query] = []
    private(set) var forward: [Query] = []
    private var pages = [Query: Page]()
    private var details = [String: Details]()
    private var request: Int
    private var facetRequest: Int?
    private(set) var facetChoices: [String: [String]] = [:]
    private(set) var facetFailure = false
    private var replacementRequest: Int?
    private var replacementLibrary = false
    private var prefix: [Title] = []
    @ObservationIgnored private var scrollByQuery: [Query: CGFloat] = [:]
    private(set) var restoreScroll: CGFloat = 0
    private unowned let host: Host
    private let orderKey: String
    private let sortPrefix: String
    private var order: [String]
    private var hidden: Set<String>
    var customizeSidebar = false
    var sidebarMenu: String?
    var shortcutInIndex = false
    var restoreShortcut: String?
    var settingsTarget: String?
    var lastHidden: Destination?
    private var beforeReset: (order: [String], hidden: Set<String>, watchlist: Bool)?
    var canUndoSidebarReset: Bool { beforeReset != nil }
    var home: Home?
    var featuredSelection: String?
    var featured: Title? { home?.featured.first { $0.id == featuredSelection } ?? home?.featured.first }
    private(set) var pinningLibrary = false
    private(set) var shelves: HomeShelves?
    private(set) var editingShelves = false
    private(set) var accessDenied: Bool
    var refreshing = false
    private(set) var failure: String?
    var failed: Bool { accessDenied || failure != nil }
    var searchFocus = 0
    private var choices: [String: String] = [:]
    var version: String? {
        get {
            guard let detail else { return nil }
            return choices[detail.item.id] ?? detail.versions.first(where: { $0.playable != false })?.id
        }
        set { if let detail { choices[detail.item.id] = newValue } }
    }
    var copy: Details.Version? { detail?.versions.first { $0.id == version } }
    /// The open title page shows everything the server says about the chosen copy.
    var fileDetails = false
    func selectedVersion(for item: Title) -> String? { choices[item.id] }
    var drawer = false
    var settingsPage: Preferences.Page = .libraries
    var paletteIndex = 0
    @ObservationIgnored var paletteCount = 0

    func moveSelection(_ code: UInt16) -> Bool {
        guard code == 125 || code == 126 else { return false }
        paletteIndex = max(0, min(paletteCount - 1, paletteIndex + (code == 125 ? 1 : -1)))
        return true
    }

    /// The palette lists shortcuts instead of actions.
    private(set) var paletteHelp = false
    @ObservationIgnored private weak var returnFocus: NSView?

    func openPalette(help: Bool = false) {
        if !palette {
            // While someone types, the window's responder is a shared editor. Its field is the delegate.
            let responder = NSApp.keyWindow?.firstResponder
            returnFocus = (responder as? NSTextView)?.delegate as? NSView ?? responder as? NSView
        }
        paletteHelp = help
        paletteIndex = 0
        palette = true
    }

    private func restoreFocus() {
        guard let view = returnFocus, let window = view.window else { return }
        returnFocus = nil
        Task { if !palette, view.window === window { window.makeFirstResponder(view) } }
    }

    /// The sidebar row with keyboard focus, for moving it.
    var sidebarFocus: String?
    func moveFocusedRow(_ delta: Int) -> Bool {
        guard !accessDenied, let key = sidebarFocus, let index = destinations.firstIndex(where: { $0.key == key }),
              canMove(key, to: index + delta) else { return false }
        move(key, to: index + delta)
        return true
    }

    var palette = false {
        didSet {
            paletteIndex = 0
            if oldValue && !palette { restoreFocus() }
            if !palette, paletteRequest != nil {
                paletteRequest = nil
                matches = []
                suggesting = false
                if refreshing { refresh() }
            }
        }
    }
    private var paletteRequest: Int?
    private(set) var suggesting = false
    var matches: [Title] = []
    var people: [Details.Cast] { details.values.flatMap { $0.cast ?? [] } }
    var screen: Destination { current.screen }
    var page: Page? { pages[current] }
    var detail: Details? {
        guard case let .details(item) = screen else { return nil }
        return details[item.id]
    }
    var allShortcuts: [Destination] {
        if accessDenied { return [.home, .downloads] }
        let pinned = home?.navigationLibraries?.map(Destination.children) ?? []
        var seen = Set<String>()
        func ordered(_ rows: [Destination]) -> [Destination] {
            rows.filter { seen.insert($0.key).inserted }.sorted {
                (order.firstIndex(of: $0.key) ?? .max) < (order.firstIndex(of: $1.key) ?? .max)
            }
        }
        return [.home] + ordered(pinned) + ordered([.library, .resume, .watchlist, .downloads, .live, .together])
            + ordered(home?.libraries.map(Destination.children) ?? []) + ordered([.favorites, .collections, .playlists])
    }

    var destinations: [Destination] { allShortcuts.filter(isShown) }

    func isShown(_ page: Destination) -> Bool {
        if accessDenied || page == .home { return true }
        return page == .watchlist ? host.showWatchlist : !hidden.contains(page.key)
    }

    func showShortcut(_ page: Destination, _ shown: Bool) {
        guard !accessDenied, page != .home else { return }
        beforeReset = nil
        lastHidden = nil
        if page == .watchlist { host.showWatchlist = shown }
        else if shown { hidden.remove(page.key) }
        else { hidden.insert(page.key) }
        host.defaults.set(Array(hidden), forKey: orderKey + ".hidden")
    }

    func resetSidebar() {
        guard !accessDenied else { return }
        lastHidden = nil
        if let backup = beforeReset {
            order = backup.order
            hidden = backup.hidden
            host.showWatchlist = backup.watchlist
            beforeReset = nil
        } else {
            beforeReset = (order, hidden, host.showWatchlist)
            order = []
            hidden = []
            host.showWatchlist = false
        }
        host.defaults.set(order, forKey: orderKey)
        host.defaults.set(Array(hidden), forKey: orderKey + ".hidden")
    }

    init(_ host: Host, scope: String, accessDenied: Bool, homeRequest: Int? = nil) {
        self.host = host
        self.accessDenied = accessDenied
        request = homeRequest ?? 0
        let key = "sidebar." + scope
        orderKey = key
        sortPrefix = "sort.\(scope)."
        order = host.defaults.stringArray(forKey: key) ?? []
        hidden = Set(host.defaults.stringArray(forKey: key + ".hidden") ?? [])
    }

    func canMove(_ key: String, to index: Int) -> Bool {
        let rows = destinations
        guard !accessDenied, let old = rows.firstIndex(where: { $0.key == key }), old != index,
              rows.indices.contains(index), rows[old] != .home else { return false }
        return rows[min(old, index)...max(old, index)].allSatisfy { $0.sidebarGroup == rows[old].sidebarGroup }
    }

    func awaitReplacement(_ id: Int, for query: Query) -> Bool {
        guard id != paletteRequest else { return false }
        switch query.screen {
        case let .children(item) where item.kind == .library:
            // Keep preferences, not a Title or artwork from the denied view.
            current = Query(screen: .library, order: query.order, filter: query.filter)
            replacementLibrary = true
        case .home, .library, .titles, .search:
            current = query
        default: return false
        }
        request = id
        replacementRequest = id
        return true
    }

    func replacingCurrent(_ id: Int) -> Bool { request == id && paletteRequest != id }

    func move(_ key: String, to index: Int) {
        var visible = destinations.map(\.key)
        guard canMove(key, to: index), let old = visible.firstIndex(of: key) else { return }
        let current = Set(visible)
        visible.insert(visible.remove(at: old), at: index)
        var moved = visible.makeIterator()
        order = allShortcuts.map { current.contains($0.key) ? moved.next()! : $0.key }
        host.defaults.set(order, forKey: orderKey)
        restoreShortcut = key
    }

    func setLibraryPin(_ item: Title, pinned: Bool) {
        guard !accessDenied, !pinningLibrary, let scope = home?.navigationScope else { return }
        pinningLibrary = true
        host.send("set_library_pin", ["scope": scope, "id": item.id, "pinned": pinned])
    }

    func libraryPinFailed() { pinningLibrary = false }

    func receiveLibraryPins(_ message: Message) throws {
        guard !accessDenied, pinningLibrary, home?.navigationScope != nil else { return }
        home?.navigationLibraries = try decode(message["libraries"])
        pinningLibrary = false
    }

    func open(_ item: Title) { go(item.playable ? .details(item) : .children(item)) }

    func select(_ cut: Details.Cut) {
        guard var title = detail?.item, title.id != cut.id else { return }
        title.id = cut.id
        // The other cut may live on a different server. Let the host resolve its library.
        title.library = nil
        title.logo = nil
        title.edition = cut.title
        title.duration = cut.duration
        title.resume = cut.resume
        change(to: Query(screen: .details(title)))
    }

    func go(_ screen: Destination) {
        drawer = false
        palette = false
        guard !accessDenied || screen == .home || screen == .downloads else { return }
        guard screen.key != current.screen.key else { return }
        if case .search = screen, case .search = current.screen {} else {
            history.append(current)
            if history.count > 60 { history.removeFirst() }
        }
        forward.removeAll()
        change(to: Query(screen: screen))
    }

    func back() {
        guard let previous = history.popLast() else { return }
        forward.append(current)
        change(to: previous, restore: true)
    }

    func advance() {
        guard let next = forward.popLast() else { return }
        history.append(current)
        change(to: next, restore: true)
    }

    func filter(order: Query.Order, show: Query.Filter) {
        if case let .children(item) = screen, item.kind == .library, current.order != order {
            host.defaults.set(order.rawValue, forKey: sortPrefix + item.id)
        }
        change(to: Query(screen: screen, order: order, filter: show, facets: current.facets))
    }

    func facet(_ key: String, _ value: String?) {
        var query = current
        query.facets[key] = value
        change(to: query)
    }

    func libraryStatus(_ value: String) {
        var query = current
        switch value {
        case "unwatched": query.filter = .unwatched
        case "downloaded": query.filter = .downloaded
        default: query.filter = .all
        }
        query.facets["status"] = query.filter == .all && !value.isEmpty ? value : nil
        change(to: query)
    }

    func clearFilters() {
        change(to: Query(screen: screen, order: current.order))
    }

    func loadFacets() {
        guard !accessDenied, case let .children(item) = screen, item.kind == .library else { return }
        facetFailure = false
        let id = host.serial()
        facetRequest = id
        host.send("library_choices", ["id": item.id, "request": id])
    }

    var canPinHomeView: Bool {
        !accessDenied && !editingShelves && shelves != nil && current.filter != .downloaded
            && (current.filter == .unwatched || !current.facets.isEmpty)
    }

    func pinHomeView(_ library: Title) {
        guard canPinHomeView, library.kind == .library else { return }
        var fields = libraryQuery
        fields["id"] = library.id
        editShelves("pin_home_view", fields: fields)
    }

    func suggest(_ query: String) {
        guard !accessDenied else { return }
        matches = []
        suggesting = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let id = host.serial()
        paletteRequest = id
        guard suggesting else { return }
        host.send("page", ["kind": "search", "query": query, "request": id])
    }

    func rememberScroll(_ y: CGFloat) {
        guard case let .children(item) = screen, item.kind == .library else { return }
        scrollByQuery[current] = y
    }

    private func change(to query: Query, restore: Bool = false) {
        if query.screen != current.screen {
            facetRequest = nil
            facetChoices = [:]
            facetFailure = false
        }
        host.send("leave_spoilers")
        if case let .details(item) = query.screen, item.kind == .episode { details[item.id] = nil }
        if pages[query]?.hideSpoilers != nil { pages[query] = nil }
        var query = query
        if case let .children(item) = query.screen, item.kind == .library {
            let saved = host.defaults.string(forKey: sortPrefix + item.id)
            query.order = saved.flatMap(Query.Order.init(rawValue:)) ?? .title
        }
        current = query
        fileDetails = false
        restoreScroll = 0
        if restore, case let .children(item) = current.screen, item.kind == .library, pages[current] != nil {
            restoreScroll = scrollByQuery[current] ?? 0
            request = host.serial()
            failure = nil
            refreshing = false
            host.send("stop_page_retries")
            return
        }
        refresh()
    }

    func playFields(for item: Title, fromStart: Bool = false) -> Message {
        var fields: Message = ["id": item.id]
        fields["version"] = selectedVersion(for: item)
        if fromStart { fields["position"] = 0 }
        return fields
    }

    func play(_ item: Title, fromStart: Bool = false) {
        play(item, fields: playFields(for: item, fromStart: fromStart))
    }

    func play(_ item: Title, fields: Message) {
        host.viewer?.player.preview = item
        if !item.playable || item.kind == .episode && host.viewer?.paired == false {
            host.viewer?.player.preparingQueue = true
            host.send("play_queue", fields)
        } else {
            host.send("play", fields)
        }
    }

    func playLibrary(_ item: Title, shuffle: Bool) {
        var fields = libraryQuery
        fields["id"] = item.id
        fields["kind"] = "children"
        fields["shuffle"] = shuffle
        host.viewer?.player.preparingQueue = true
        host.send("play_queue", fields)
    }

    private var libraryQuery: Message {
        var fields: Message = ["order": current.order.rawValue, "unwatched": current.filter == .unwatched]
        if !current.facets.isEmpty {
            var values: Message = [:]
            for (key, value) in current.facets {
                switch key {
                case "hdr": values[key] = value == "true"
                case "year": values[key] = Int(value)
                default: values[key] = value
                }
            }
            fields["filters"] = values
        }
        return fields
    }

    func refresh(more: Bool = false) {
        if more && (refreshing || page?.next == nil) { return }
        replacementRequest = nil
        replacementLibrary = false
        request = host.serial()
        if let failure, host.notice == failure { host.notice = nil }
        failure = nil
        refreshing = false
        var fields: Message = ["request": request]
        switch screen {
        case .home, .library, .settings:
            if screen == .settings && home != nil { return }
            refreshing = true
            host.send("home", fields)
            return
        case let .details(item):
            fields["id"] = item.id
            fields["library"] = item.library
            refreshing = true
            host.send("details", fields)
            return
        case let .children(item):
            fields["id"] = item.id
            fields["kind"] = "children"
        case let .related(kind, id, _):
            fields["id"] = id
            fields["kind"] = kind
        case let .titles(kind, _): fields["kind"] = kind
        case let .search(query):
            if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                if home == nil {
                    refreshing = true
                    host.send("home", fields)
                }
                return
            }
            fields["kind"] = "search"
            fields["query"] = query
            fields["groups"] = true
        case .downloads: host.send("downloads"); return
        case .live: host.send("channels"); return
        case .together: return
        }
        fields.merge(libraryQuery) { _, query in query }
        if current.filter == .downloaded { host.send("downloads") }
        fields["offset"] = more ? page?.next ?? 0 : 0
        prefix = more ? page?.items ?? [] : []
        refreshing = true
        host.send("page", fields)
    }

    func updateWatchlist(_ titles: [Title]) {
        home?.watchlist = titles
        for key in pages.keys where key.screen == .watchlist { pages[key] = nil }
        if screen == .watchlist { refresh() }
    }

    func removePinnedChannel(_ id: String) {
        guard let index = home?.rows?.firstIndex(where: { $0.id == "live.channels" }) else { return }
        home?.rows?[index].channels?.removeAll { $0.id == id }
    }

    func removeResume(_ id: String) {
        home?.resume.removeAll { $0.id == id }
        if let index = home?.rows?.firstIndex(where: { $0.id == "resume" }) {
            home?.rows?[index].items.removeAll { $0.id == id }
        }
        for key in pages.keys where key.screen == .resume { pages[key]?.items.removeAll { $0.id == id } }
    }

    func editShelves(_ action: String, fields: Message = [:]) {
        guard !accessDenied, !editingShelves, let shelves else { return }
        var request = fields
        request["scope"] = shelves.scope
        editingShelves = true
        host.send(action, request)
    }

    func shelvesFailed() { editingShelves = false }

    func receiveShelves(_ message: Message) throws {
        guard !accessDenied, let shelves, message["scope"] as? String == shelves.scope else { return }
        let next: HomeShelves = try decode(message)
        guard editingShelves || next.posterWidth != shelves.posterWidth else { return }
        self.shelves = next
        guard editingShelves else { return }
        editingShelves = false
        // Home is the only foreground catalogue read that can be replaced here.
        // Other screens will fetch the new arrangement when Home is opened.
        guard !palette, screen == .home || screen == .settings else { return }
        request = host.serial()
        refreshing = true
        host.send("home", ["request": request])
    }

    func receive(_ event: String, _ message: Message) throws {
        if event == "library_choices" || message["action"] as? String == "library_choices" {
            guard !accessDenied, let facetRequest, message["request"] as? Int == facetRequest else { return }
            self.facetRequest = nil
            if event == "error" { facetFailure = true }
            else { facetChoices = try decode(message["choices"]) }
            return
        }
        if let paletteRequest, message["request"] as? Int == paletteRequest {
            suggesting = message["cached"] as? Bool == true
            if event == "page" {
                let results: Page = try decode(message["data"])
                matches = results.items
            }
            return
        }
        guard message["request"] as? Int == request else { return }
        if accessDenied && event != "error" {
            guard message["cached"] as? Bool == false else { return }
            if event == "home", screen == .home {
                replacementRequest = nil
            } else {
                guard message["replacement"] as? Bool == true, replacementRequest == request else { return }
                if replacementLibrary {
                    guard event == "page", let payload = message["data"] as? Message,
                          let item: Title = try? decode(payload["library"]), item.kind == .library else { return }
                    current.screen = .children(item)
                }
                replacementRequest = nil
                replacementLibrary = false
                prefix = []
                accessDenied = false
            }
        }
        refreshing = message["cached"] as? Bool == true
        switch event {
        case "home":
            home = try decode(message["data"])
            if !editingShelves { shelves = home?.shelves }
            accessDenied = false
        case "page":
            var result: Page = try decode(message["data"])
            if case let .children(item) = current.screen, item.kind == .library {
                var seen = Set(prefix.map(\.id))
                result.items = prefix + result.items.filter { seen.insert($0.id).inserted }
            } else {
                result.items = prefix + result.items
            }
            if !prefix.isEmpty { result.groups = pages[current]?.groups }
            if pages.count >= 24, let old = pages.keys.first { pages[old] = nil }
            pages[current] = result
        case "details":
            guard case let .details(requested) = screen else { return }
            let result: Details = try decode(message["data"])
            if !refreshing, let choice = choices[result.item.id],
               !result.versions.contains(where: { $0.id == choice && $0.playable != false }) {
                choices[result.item.id] = nil
                host.notice = "Your chosen copy is no longer available. Check the copy before playing."
            }
            if details.count >= 48, let old = details.keys.first { details[old] = nil }
            details[requested.id] = result
        case "error": failure = try decode(message["message"])
        default: break
        }
    }

    func accepts(_ id: Int) -> Bool { request == id || paletteRequest == id }
}
