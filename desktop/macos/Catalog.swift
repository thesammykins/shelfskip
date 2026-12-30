import Foundation
import Observation

struct Title: Decodable, Hashable, Identifiable {
    enum Kind: String, Decodable {
        case library = "Library", movie = "Movie", series = "Series", season = "Season"
        case episode = "Episode", collection = "Collection", playlist = "Playlist", channel = "Channel"
    }

    var id: String
    var library, edition: String?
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

struct Home: Decodable {
    let libraries, resume, recent, nextUp: [Title]
    let sourceLibraries: [Title]?
    var watchlist: [Title]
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
        let provider: String?
        let playable: Bool?
        let container, codec, hdrFormat: String?
        let sizeBytes, bitrateBps, dolbyVisionProfile: Int?
        let audio: [Audio]?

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
    }
    struct Cast: Decodable {
        let name, role: String
        let id, portrait: String?
    }
    struct Cut: Decodable, Identifiable {
        let id, title: String
        let duration, resume: Int
    }
    let cast: [Cast]?
    let cuts: [Cut]?
    let item: Title
    let summary: String
    let genres, people: [String]
    let versions: [Version]
    let edition: String?
}

struct Page: Decodable {
    var items: [Title]
    let next: Int?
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
    enum Order: String {
        case title = "Title", reverse = "Reverse", added = "Newest", release = "ReleaseDate", year = "Year"
    }
    enum Filter: String, CaseIterable {
        case all = "All", unwatched = "Unwatched", inProgress = "In progress", downloaded = "Downloaded"
    }
    var screen: Destination = .home
    var order: Order = .title
    var filter: Filter = .all
}

@MainActor @Observable final class Catalog {
    private(set) var current = Query()
    private(set) var history: [Query] = []
    private(set) var forward: [Query] = []
    private var pages = [Query: Page]()
    private var details = [String: Details]()
    private var request: Int
    private var prefix: [Title] = []
    private unowned let host: Host
    private let orderKey: String
    private let sortPrefix: String
    private var order: [String]
    var home: Home?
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
    func selectedVersion(for item: Title) -> String? { choices[item.id] }
    var drawer = false
    var paletteIndex = 0
    @ObservationIgnored var paletteCount = 0

    func moveSelection(_ code: UInt16) -> Bool {
        guard code == 125 || code == 126 else { return false }
        paletteIndex = max(0, min(paletteCount - 1, paletteIndex + (code == 125 ? 1 : -1)))
        return true
    }

    var palette = false {
        didSet {
            paletteIndex = 0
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
    var destinations: [Destination] {
        if accessDenied { return [.home, .downloads] }
        let list: [Destination] = [.home, .resume, .watchlist, .downloads, .live, .together]
            + (home?.libraries.map(Destination.children) ?? []) + [.favorites, .collections, .playlists]
        let available = Dictionary(list.map { ($0.key, $0) }, uniquingKeysWith: { first, _ in first })
        var seen = Set<String>()
        return (order.compactMap { available[$0] } + list).filter { seen.insert($0.key).inserted }
    }

    init(_ host: Host, scope: String, accessDenied: Bool, homeRequest: Int? = nil) {
        self.host = host
        self.accessDenied = accessDenied
        request = homeRequest ?? 0
        let key = "sidebar." + scope
        orderKey = key
        sortPrefix = "sort.\(scope)."
        order = host.defaults.stringArray(forKey: key) ?? []
    }

    func move(_ key: String, to index: Int) {
        var keys = destinations.map(\.key)
        guard let old = keys.firstIndex(of: key), keys.indices.contains(index), old != index else { return }
        keys.insert(keys.remove(at: old), at: index)
        order = keys
        host.defaults.set(keys, forKey: orderKey)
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
        change(to: previous)
    }

    func advance() {
        guard let next = forward.popLast() else { return }
        history.append(current)
        change(to: next)
    }

    func filter(order: Query.Order, show: Query.Filter) {
        if case let .children(item) = screen, item.kind == .library, current.order != order {
            host.defaults.set(order.rawValue, forKey: sortPrefix + item.id)
        }
        change(to: Query(screen: screen, order: order, filter: show))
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

    private func change(to query: Query) {
        var query = query
        if case let .children(item) = query.screen, item.kind == .library {
            let saved = host.defaults.string(forKey: sortPrefix + item.id)
            query.order = saved.flatMap(Query.Order.init(rawValue:)) ?? .title
        }
        current = query
        refresh()
    }

    func play(_ item: Title, fromStart: Bool = false) {
        host.viewer?.player.preview = item
        var fields: Message = ["id": item.id]
        fields["version"] = selectedVersion(for: item)
        if fromStart { fields["position"] = 0 }
        if !item.playable || item.kind == .episode && host.viewer?.paired == false {
            host.viewer?.player.preparingQueue = true
            host.send("play_queue", fields)
        } else {
            host.send("play", fields)
        }
    }

    func refresh(more: Bool = false) {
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
        case .downloads: host.send("downloads"); return
        case .live: host.send("channels"); return
        case .together: return
        }
        fields["order"] = current.order.rawValue
        fields["unwatched"] = current.filter == .unwatched
        if current.filter == .downloaded { host.send("downloads") }
        fields["offset"] = more ? page?.next ?? 0 : 0
        prefix = more ? page?.items ?? [] : []
        refreshing = true
        host.send("page", fields)
    }

    func updateWatchlist(_ titles: [Title]) {
        home?.watchlist = titles
        for key in pages.keys where key.screen == .watchlist { pages[key] = Page(items: titles, next: nil) }
    }

    func receive(_ event: String, _ message: Message) throws {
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
            guard event == "home", screen == .home, message["cached"] as? Bool == false else { return }
        }
        refreshing = message["cached"] as? Bool == true
        switch event {
        case "home":
            home = try decode(message["data"])
            accessDenied = false
        case "page":
            var result: Page = try decode(message["data"])
            result.items = prefix + result.items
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
