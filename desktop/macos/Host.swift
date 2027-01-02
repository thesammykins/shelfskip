import AppKit
import Network
import Observation
import SwiftUI

typealias Message = [String: Any]

func decode<T: Decodable>(_ value: Any?) throws -> T {
    let decoder = JSONDecoder()
    decoder.keyDecodingStrategy = .convertFromSnakeCase
    let data = try JSONSerialization.data(withJSONObject: value ?? NSNull(), options: .fragmentsAllowed)
    return try decoder.decode(T.self, from: data)
}

enum Login {
    struct Member: Decodable {
        let title: String
        let protected: Bool
    }
    struct Servers {
        let id = UUID()
        let names: [String]
        let selected: [Int]
        let multi: Bool
    }
    case providers, jellyfin, link(String, String), servers(Servers), members([Member])
    case sources(Sources)
}

struct Sources: Decodable {
    struct Pair: Decodable {
        let primary, secondary: String
        var prefer: String
    }
    let primary, secondary: [Title]
    let primaryName, primaryProvider: String
    let provider, name: String
    let pairs: [Pair]
}

/// Settings every Shelfskip player on this Mac shares. Rust keeps them.
struct PlayerSettings: Decodable {
    struct Buffer: Decodable, Identifiable {
        let mb: Int
        let holds: String
        var id: Int { mb }
        /// How long it lasts at 20 Mb/s, a high-quality 1080p film.
        var example: String {
            let seconds = mb * 8 / 20
            return seconds < 60 ? "\(seconds) s" : "\(seconds / 60) min"
        }
    }
    struct Language: Decodable, Identifiable {
        let code, name: String
        var id: String { code }
    }
    struct Choice: Decodable, Identifiable {
        let id, label: String
        let values: [String]
        let selected: Int

        func picker(_ label: String, selected: Int, choose: @escaping (Int) -> Void) -> some View {
            Picker(label, selection: Binding(get: { selected }, set: choose)) {
                ForEach(values.indices, id: \.self) { Text(values[$0]).tag($0) }
            }
        }
    }
    let nextAfter, stillWatching, hideAfter, bufferMb: Int
    let skipBack, skipForward, resumeRewind: Int
    let skips, rewinds: [Int]
    struct SleepTimer: Decodable, Identifiable {
        let value: Int
        let label: String
        var id: Int { value }
    }
    let sleepTimers: [SleepTimer]
    let buffers: [Buffer]
    let languages: [Language]
    struct DownloadLimit: Decodable, Identifiable {
        let gb: Int
        let label: String
        var id: Int { gb }
    }
    let downloadLimitGb: Int
    let savedArtwork: String
    let artworkBytes: Int64
    let artworkBusy: Bool
    let downloadLimits: [DownloadLimit]
    let downloadFolder: String?
    let subtitleChoices: [Choice]
    let pictureSize: String
    let pictureSizes: [String]
    let dialogueBoost: String
    let dialogueLevels: [String]
    let skipIntros: String
    let skipCredits: String
    let markerModes: [String]
    struct Speed: Decodable, Identifiable {
        let value: Int
        let label: String
        var id: Int { value }
    }
    let defaultSpeed: Int
    let defaultSpeeds: [Speed]
    let downloadQuality: Quality
}

@MainActor @Observable final class Host {
    private let artworkNetwork = NWPathMonitor()
    @ObservationIgnored private var pointer: OpaquePointer?
    @ObservationIgnored private var sequence = 0
    @ObservationIgnored private var catalogRequest: Int?
    let defaults: UserDefaults
    var viewer: Viewer?
    var login: Login?
    var busy = true
    var notice: String? { didSet { undoResume = nil } }
    var describeAllowed = false
    var describe: DescribeReply?
    var describeSaved: DescribeReply?
    var undoResume: Int?
    var list: Bool { didSet { defaults.set(list, forKey: "compactList") } }
    var showWatchlist: Bool { didSet { defaults.set(showWatchlist, forKey: "showWatchlist") } }
    var holdSeconds: Int { didSet { defaults.set(holdSeconds, forKey: "holdSeconds") } }
    var passthrough: Bool { didSet { defaults.set(passthrough, forKey: "passthrough"); setOutput() } }
    /// Off keeps every title in SDR. On still needs a screen that can show HDR.
    var hdr: Bool { didSet { defaults.set(hdr, forKey: "hdr"); setOutput() } }
    /// How far the video's screen can currently go above SDR white.
    var headroom = 1.0
    var appearance: String { didSet { defaults.set(appearance, forKey: "appearance") } }
    var sidebar = true
    private(set) var player: PlayerSettings?
    struct Updates: Decodable {
        let available, checking: Bool
        let status: String?
    }
    private(set) var updates: Updates?
    private(set) var shortcuts = [Shortcut]()
    /// The action whose next key press becomes its shortcut.
    var capturing: String?
    /// Why the last key can't be used.
    var refusal: String?
    var clash: ShortcutClash?
    /// Cast devices on this network, whichever server is connected.
    private(set) var receivers = [Receiver]()
    /// macOS stops Shelfskip reaching the local network.
    private(set) var networkRefused = false
    var castable: Bool { !receivers.isEmpty }

    init(data: String? = nil, cache: String? = nil, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        list = defaults.bool(forKey: "compactList")
        showWatchlist = defaults.bool(forKey: "showWatchlist")
        let seconds = defaults.integer(forKey: "holdSeconds")
        holdSeconds = (1...5).contains(seconds) ? seconds : 3
        passthrough = defaults.bool(forKey: "passthrough")
        hdr = defaults.object(forKey: "hdr") as? Bool ?? true
        appearance = defaults.string(forKey: "appearance") ?? "Dark"
        pointer = shelfskip_new(data, cache, 0)
        if pointer == nil {
            busy = false
            login = .providers
            notice = "Cannot open Shelfskip’s data folder. Check storage and permissions, then reopen Shelfskip."
        } else {
            setOutput()
            artworkNetwork.pathUpdateHandler = { [weak self] path in
                let allowed = path.status == .satisfied && !path.isExpensive && !path.isConstrained
                Task { @MainActor [weak self] in self?.send("artwork_network", ["unmetered": allowed]) }
            }
            artworkNetwork.start(queue: .main)
            send("player_settings")
            send("updates")
            send("shortcuts")
        }
    }

    static let networkHelp = "macOS is stopping Shelfskip reaching your local network."

    func openNetworkSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_LocalNetwork") { NSWorkspace.shared.open(url) }
    }

    private func setOutput() { send("output", ["output": hdr ? "Auto" : "Sdr", "passthrough": passthrough]) }

    func serial() -> Int {
        sequence += 1
        return sequence
    }

    func authenticate(_ action: String, _ fields: Message = [:]) {
        busy = true
        notice = nil
        send(action, fields)
    }

    func cancelLogin() {
        send("cancel_auth")
        busy = false
        notice = nil
        login = viewer == nil ? .providers : nil
    }

    func send(_ action: String, _ fields: Message = [:]) {
        guard let pointer else { return }
        var request = fields
        request["action"] = action
        do {
            let bytes = try JSONSerialization.data(withJSONObject: request)
            shelfskip_send(pointer, String(decoding: bytes, as: UTF8.self))
            if ["page", "home", "details"].contains(action) {
                catalogRequest = fields["request"] as? Int
                viewer?.artwork.invalidateRequests()
            }
            if action == "stop" { viewer?.player.preparingQueue = false }
            if action == "offline" {
                viewer?.player.offline = true
                viewer?.player.preview = viewer?.copies?.first { $0.key == fields["key"] as? String }?.item
            }
        } catch { notice = "Shelfskip couldn’t send that request." }
    }

    // The GL context stays current across both poll (which may retire a viewer)
    // and render. Never call back into the host until it has returned ownership.
    func drain() {
        guard let pointer else { return }
        for _ in 0..<64 {
            guard let response = shelfskip_poll(pointer) else { break }
            defer { shelfskip_free(response) }
            do {
                let data = Data(bytes: response, count: strlen(response))
                guard let message = try JSONSerialization.jsonObject(with: data) as? Message,
                      let event = message["event"] as? String else { throw CocoaError(.coderInvalidValue) }
                try receive(event, message)
            } catch {
                busy = false
                if viewer == nil && login == nil { login = .providers }
                notice = "Shelfskip received an unreadable response. Try refreshing."
            }
        }
    }

    /// The colours a drawn frame uses. Its surface needs the matching tag.
    enum Range { case sdr, hdr }

    func frameDue(force: Bool, width: Int32, height: Int32) -> Bool {
        shelfskip_frame_due(pointer, force ? 1 : 0, width, height) != 0
    }

    @discardableResult func render(framebuffer: Int32, format: Int32, flip: Bool, width: Int32, height: Int32) -> Range? {
        switch shelfskip_render(pointer, framebuffer, UInt32(format), flip ? 1 : 0, width, height) {
        case 1: return .sdr
        case 2: return .hdr
        case 0: return nil
        default:
            notice = "The video surface couldn’t draw the picture."
            send("stop")
            return nil
        }
    }

    func close() {
        artworkNetwork.cancel()
        shelfskip_drop(pointer)
        pointer = nil
    }

    private func receive(_ event: String, _ m: Message) throws {
        switch event {
        case "signed_out":
            describeAllowed = false
            describe = nil
            describeSaved = nil
            viewer = nil
            login = .providers
            busy = false
        case "connected":
            describeAllowed = false
            describe = nil
            describeSaved = nil
            undoResume = nil
            guard let name = m["name"] as? String, let provider = m["provider"] as? String,
                  let scope = m["scope"] as? String else { throw CocoaError(.coderInvalidValue) }
            let paired = m["paired"] as? Bool == true
            let denied = m["denied"] as? Bool == true
            let firstSignIn = viewer == nil && login != nil && !paired && !denied
            let next = Viewer(self, name: name, provider: provider, scope: scope, paired: paired, denied: denied)
            if !denied {
                if viewer == nil {
                    next.opening = login == nil ? .launch : .wall
                } else if viewer?.scope == scope {
                    // Pairing a second server during onboarding must not consume the wall.
                    next.opening = viewer?.opening
                }
            }
            viewer = next
            login = firstSignIn ? .providers : nil
            busy = false
            notice = m["warning"] as? String
            viewer?.catalog.refresh()
        case "describe_allowed": describeAllowed = m["allowed"] as? Bool == true
        case "describe": describe = try decode(m)
        case "describe_saved": describeSaved = try decode(m)
        case "player_settings": player = try decode(m)
        case "updates": updates = try decode(m)
        case "shortcuts":
            shortcuts = try decode(m["actions"])
            startCapture(nil)
            viewer?.player.cancelHold()
        case "receivers":
            receivers = try decode(m["receivers"])
            networkRefused = m["refused"] as? Bool == true
            if m["asked"] as? Bool == true, receivers.isEmpty {
                notice = networkRefused ? Self.networkHelp : "No Cast devices found"
            }
        case "shortcut_clash": try receiveClash(m)
        case "code":
            login = .link(try decode(m["provider"]), try decode(m["code"]))
            busy = false
        case "servers":
            let names: [String] = try decode(m["names"])
            let selected: [Int] = try m["selected"].map { try decode($0) } ?? (names.isEmpty ? [] : [0])
            login = .servers(.init(names: names, selected: selected, multi: m["multi"] as? Bool ?? true))
            busy = false
        case "users": login = .members(try decode(m["users"])); busy = false
        case "sources":
            guard viewer?.catalog.accessDenied != true else { cancelLogin(); return }
            login = .sources(try decode(m))
            busy = false
        case "error":
            let action = m["action"] as? String ?? ""
            if action == "art" { viewer?.artwork.receive(m); return }
            if ["set_shortcut", "reset_shortcut"].contains(action), capturing != nil {
                refusal = m["message"] as? String
                return
            }
            if action == "library_choices" {
                try viewer?.catalog.receive(event, m)
                return
            }
            let revocation = m["revocation"] as? Bool == true
            if ["home", "page", "details"].contains(action), revocation || m["request"] is Int {
                let request = m["request"] as? Int
                guard let viewer, revocation || request == catalogRequest else { return }
                if m["status"] as? Int == 403 || m["reason"] as? String == "viewer_changed" {
                    // The host reports a source refusal on its last read, even
                    // if the window has since switched to local Downloads.
                    viewer.denyAccess(homeRequest: action == "home" && viewer.paired ? request : nil,
                                      replacement: m["replacement_request"] as? Int,
                                      healthySources: m["healthy_sources"] as? Bool == true)
                    switch login {
                    case .sources, .providers, .jellyfin, .link: cancelLogin()
                    case .members, .servers, nil: break
                    }
                    busy = false
                    notice = nil
                    return
                }
                guard let request, viewer.catalog.accepts(request) else { return }
                try viewer.catalog.receive(event, m)
            }
            busy = false
            if viewer == nil && login == nil { login = .providers }
            viewer?.failed(action)
            notice = m["message"] as? String ?? "Something went wrong. Try again."
        default: try viewer?.receive(event, m)
        }
    }
}

struct Copy: Decodable, Identifiable {
    let key, state: String
    let generation: String
    let provider: String?
    var selection: [String] { [key, generation] }
    let item: Title
    let size, bytes: Int64
    let quality: Quality
    var id: String { key }
}

struct Plan: Decodable {
    let quality: Quality
    let count, fits, skipped: Int
    let bytes, free: Int64
    let limited: Bool
}

struct Channel: Decodable, Identifiable {
    let id, name, number: String
    var pinned: Bool
}
struct GuideWindow: Decodable {
    let start, end: TimeInterval
    let ticks: [TimeInterval]
}
struct Programme: Decodable, Equatable {
    let title: String
    let start, end: TimeInterval
    let offset, duration: TimeInterval
    let art: String?
}
enum GuidePeriod: Int { case today, tomorrow, tonight }
private struct GuidePreview: Hashable { let index: Int; let period: GuidePeriod }
struct Booking: Decodable, Equatable {
    let title: String
    let start, end: TimeInterval?
    let series, refused: Bool
}
struct SavedRecording: Decodable, Identifiable {
    let id, title: String
    let deleteKey: String?
    enum CodingKeys: String, CodingKey { case id, title; case deleteKey = "delete_key" }
}
struct RecordingChoice: Decodable {
    let index: Int
    let once, series, booked: Bool
}
struct RecordingConflict: Decodable {
    let index: Int
    let series, replaceable: Bool
    let items: [Booking]
}
enum RecordingPrompt {
    /// The server is checking what this viewer can do with this programme.
    case waiting(Int)
    /// The server is booking or cancelling it.
    case saving(Int)
    case choose(RecordingChoice)
    case conflict(RecordingConflict)
}
struct Receiver: Decodable, Identifiable { let id, name: String }
struct SyncGroup: Decodable, Identifiable {
    let id, name: String
    let participants: [String]
}
struct Timeline: Decodable {
    let sequence, ready, seats: Int
    struct Item: Decodable { let title: String? }
    let item: Item?
    /// The host wants the title playing. It starts once everyone is ready.
    let requested: Bool
    let start: Int64?
    /// What became of this guest's own request to pause.
    let request: String?
    /// The guest waiting for the host to answer their pause request.
    let asking: String?
}

@MainActor @Observable final class Viewer {
    unowned let host: Host
    let name, provider, scope: String
    let paired: Bool
    private(set) var catalog: Catalog
    private(set) var artwork: Artwork
    enum Opening { case launch, wall }
    var opening: Opening?
    let player: Playback
    struct TitleCast {
        let item: Title
        let receiver: Receiver
        let playFields: Message
        var failure: String?
    }
    private(set) var titleCast: TitleCast?
    struct PlaylistPanel: Identifiable {
        struct Row: Decodable, Identifiable { let id, title: String }
        let id, scope, title: String
        let adding, collection, ordered: Bool
        let deleteVersion: String?
        let rows: [Row]
    }
    var playlistPanel: PlaylistPanel?
    private var collectionRequest: String?
    private var collectionScreen: String?
    private var collectionItem: String?
    private var collectionEditable = false

    func checkCollectionAccess(_ item: Title) {
        switch catalog.screen {
        case let .details(current) where current.id == item.id: break
        case let .children(current) where current.id == item.id: break
        default: return
        }
        collectionEditable = false
        collectionScreen = catalog.screen.key
        collectionItem = item.id
        let request = UUID().uuidString
        collectionRequest = request
        guard [.movie, .series, .collection].contains(item.kind) else { return }
        host.send("collection_access", ["id": item.id, "request": ["screen": catalog.screen.key, "id": item.id, "token": request]])
    }

    func canEditCollection(_ item: Title) -> Bool {
        !catalog.accessDenied && collectionEditable && collectionScreen == catalog.screen.key && collectionItem == item.id
    }

    func clearCollectionAccess(_ item: Title) {
        if collectionItem == item.id {
            collectionEditable = false
            collectionRequest = nil
        }
    }

    func deletePlaylist(_ panel: PlaylistPanel) {
        guard let version = panel.deleteVersion else { return }
        playlistPanel = nil
        host.send("playlist_delete", ["id": panel.id, "scope": panel.scope,
            "delete_version": version, "request": ["screen": catalog.screen.key]])
    }

    func createPlaylist(_ panel: PlaylistPanel, name: String) {
        playlistPanel = nil
        host.send("playlist_create", ["id": panel.id, "scope": panel.scope, "name": name, "collection": panel.collection])
    }

    func openPlaylist(_ item: Title, adding: Bool, collection: Bool = false) {
        var fields: Message = ["id": item.id, "request": ["screen": catalog.screen.key, "id": item.id]]
        if adding { fields["collection"] = collection }
        host.send(adding ? "playlist_choices" : "playlist_entries", fields)
    }

    func editPlaylist(_ panel: PlaylistPanel, _ row: PlaylistPanel.Row) {
        playlistPanel = nil
        var fields: Message = [
            "id": panel.id, "scope": panel.scope, panel.adding ? "playlist" : "entry": row.id,
            "request": ["screen": catalog.screen.key, "id": panel.id]
        ]
        if panel.adding { fields["collection"] = panel.collection }
        host.send(panel.adding ? "playlist_add" : "playlist_remove", fields)
    }
    func movePlaylist(_ panel: PlaylistPanel, _ row: PlaylistPanel.Row, by delta: Int) {
        guard let index = panel.rows.firstIndex(where: { $0.id == row.id }),
              panel.rows.indices.contains(index + delta) else { return }
        playlistPanel = nil
        host.send("playlist_move", ["id": panel.id, "scope": panel.scope,
            "entry": row.id, "neighbor": panel.rows[index + delta].id, "down": delta > 0,
            "request": ["screen": catalog.screen.key, "id": panel.id]])
    }
    private var cancellingCast = false
    private(set) var castingTo: String?
    var copies: [Copy]?
    var plan: Plan?
    var planning = false
    private var planned: Message = [:]
    private(set) var downloadQuality = Quality.original
    var channels: [Channel]?
    var guideWindows: [GuideWindow] = []
    var channel = 0
    var programmes: [Programme]?
    private(set) var guideRevision = 0
    private(set) var guideGeneration = 0
    private var previews: [GuidePreview: [Programme]] = [:]
    private var loadingPreviews = Set<GuidePreview>()
    private var queuedPreviews: [GuidePreview] = []
    var bookings: [Booking]?
    var savedRecordings: [SavedRecording]?
    var recording: RecordingPrompt?
    /// Counts bookings made or cancelled from the guide, which opens the schedule.
    private(set) var recorded = 0
    /// Programmes on the open guide that will record.
    var booked = Set<Int>()
    var groups: [SyncGroup]?
    var group: SyncGroup?
    var seasonTogether: SeasonTogetherResponse?
    var timeline: Timeline?
    var invite: String?
    var partyActive = false
    var hosting = false
    var profile: Message?
    var profileLibrary: String?
    var jellyfin: Bool { provider == "Jellyfin" }
    func provider(for id: String) -> String {
        if paired && id.hasPrefix("b:") { return jellyfin ? "Plex" : "Jellyfin" }
        return provider
    }
    private var pendingReports = Set<String>()
    let savedLocally = "Progress saved on this device"

    init(_ host: Host, name: String, provider: String, scope: String, paired: Bool, denied: Bool) {
        self.host = host
        self.name = name
        self.provider = provider
        self.scope = scope
        self.paired = paired
        catalog = Catalog(host, scope: scope, accessDenied: denied)
        artwork = Artwork(host)
        player = Playback(host)
    }

    func denyAccess(homeRequest: Int?, replacement: Int?, healthySources: Bool) {
        // Routes, search results and in-flight artwork can all retain a title.
        // Retire them together without dropping this viewer's offline copies.
        cancelTitleCast()
        let inDownloads = catalog.screen == .downloads
        let current = catalog.current
        let eligible = replacement.flatMap { catalog.replacingCurrent($0) ? $0 : nil }
        opening = nil
        catalog = Catalog(host, scope: scope, accessDenied: true, homeRequest: homeRequest)
        let waiting = eligible.map { catalog.awaitReplacement($0, for: current) } ?? false
        artwork = Artwork(host)
        if player.preparingQueue { host.send("stop") }
        player.preview = nil
        profileLibrary = nil
        profile = nil
        if planning || plan != nil { cancelPlan() }
        channels = nil
        guideWindows = []
        programmes = nil
        bookings = nil
        savedRecordings = nil
        recording = nil
        loadingPreviews.removeAll()
        queuedPreviews.removeAll()
        previews.removeAll()
        // A paired Home may still receive fresh results from its permitted source.
        if inDownloads { catalog.go(.downloads) }
        else if !waiting && (paired || healthySources) && homeRequest == nil { catalog.refresh() }
    }

    var castableTitle: Title? {
        host.castable ? castSearchTitle : nil
    }

    var castSearchTitle: Title? {
        guard host.login == nil, !catalog.accessDenied, !player.active, player.solo, !cancellingCast,
              titleCast == nil, !planning, plan == nil,
              case let .details(route) = catalog.screen,
              catalog.detail?.versions.allSatisfy({ $0.playable == false }) != true else { return nil }
        let item = catalog.detail?.item ?? route
        return item.playable ? item : nil
    }

    func castTitle(to id: String) {
        guard let item = castableTitle, let receiver = host.receivers.first(where: { $0.id == id }) else { return }
        let fields = catalog.playFields(for: item)
        titleCast = TitleCast(item: item, receiver: receiver, playFields: fields)
        catalog.palette = false
        host.notice = nil
        var request = fields
        request["receiver"] = receiver.id
        host.send("play", request)
    }

    func cancelTitleCast() {
        guard let cast = titleCast else { return }
        titleCast = nil
        if cast.failure == nil {
            cancellingCast = true
            host.send("stop")
        }
    }

    func playTitleHere() {
        guard let cast = titleCast, cast.failure != nil else { return }
        titleCast = nil
        catalog.play(cast.item, fields: cast.playFields)
    }

    func download(_ item: Title) {
        planned = ["id": item.id]
        planned["version"] = catalog.selectedVersion(for: item)
        plan(host.player?.downloadQuality ?? .original)
    }

    func plan(_ quality: Quality) {
        downloadQuality = quality
        plan = nil
        planning = true
        planned["quality"] = quality.rawValue
        host.send("plan", planned)
    }

    func cancelPlan() {
        host.send("cancel_plan")
        planning = false
        plan = nil
    }

    func saveProfile(_ value: Message, for library: String) {
        guard profileLibrary == library else { return }
        // Merge rapid picker changes immediately. Only the display tick polls
        // the host, with its GL context current, even in playback settings.
        profile = value
        host.send("set_profile", ["library": library, "profile": value])
    }

    var guidePeriod = GuidePeriod.today

    func selectChannel(_ i: Int) {
        channel = i
        programmes = nil
        booked = []
        recording = nil
        host.send("guide", ["index": i, "window": guidePeriod.rawValue])
    }

    func checkRecording(_ i: Int) {
        recording = .waiting(i)
        host.send("recording", ["index": i])
    }

    func loadBookings() { host.send("bookings") }

    func showSettings(for library: String) {
        profile = nil
        profileLibrary = library
        catalog.settingsPage = .libraries
        catalog.go(.settings)
    }

    func record(_ i: Int, series: Bool, replace: Bool = false) {
        recording = .saving(i)
        host.send("record", ["index": i, "series": series, "replace": replace])
    }

    func cancelRecording(programme i: Int) {
        recording = .saving(i)
        host.send("cancel_booking", ["programme": i])
    }

    func preview(for i: Int, period: GuidePeriod) -> [Programme]? {
        if channel == i && guidePeriod == period { return programmes }
        return previews[GuidePreview(index: i, period: period)]
    }

    func previewChannel(_ i: Int, period: GuidePeriod = .today) {
        let request = GuidePreview(index: i, period: period)
        guard !(channel == i && guidePeriod == period), previews[request] == nil,
              !loadingPreviews.contains(request), !queuedPreviews.contains(request) else { return }
        queuedPreviews.append(request)
        loadPreviews()
    }

    private func loadPreviews() {
        while loadingPreviews.count < 4, let next = queuedPreviews.popLast() {
            if (channel == next.index && guidePeriod == next.period) || previews[next] != nil { continue }
            loadingPreviews.insert(next)
            host.send("preview", ["index": next.index, "window": next.period.rawValue])
        }
    }

    func party(_ name: String, _ value: Any? = nil) {
        guard let timeline else { return }
        var fields: Message = ["name": name, "sequence": timeline.sequence]
        fields["value"] = value
        host.send("party_action", fields)
    }

    func failed(_ action: String) {
        switch action {
        case "set_library_pin": catalog.libraryPinFailed()
        case "home_shelf_visibility", "home_shelf_move", "home_shelf_reorder", "home_shelf_style", "home_shelf_limit", "home_shelf_sort",
             "reset_home_shelves", "undo_home_shelf_reset", "pin_home_view", "unpin_home_view":
            catalog.shelvesFailed()
        case "set_profile":
            profile = nil
            if let profileLibrary { host.send("profile", ["library": profileLibrary]) }
        case "plan" where downloadQuality != .original: plan(.original)
        case "plan", "download": planning = false
        case "play_queue", "play": player.preparingQueue = false
        case "offline", "playback": if !player.active { player.offline = false; player.preview = nil }
        case "downloads": if copies == nil { copies = [] }
        case "channels": if channels == nil { channels = [] }
        case "recording", "record", "cancel_booking": recording = nil
        case "bookings": if bookings == nil { bookings = [] }
        case "guide": programmes = []; guideRevision += 1
        case "sync": groups = []
        default: break
        }
    }

    func receive(_ event: String, _ m: Message) throws {
        if catalog.accessDenied && ["channels", "channel_pin", "guide", "guide_booked", "preview", "bookings", "saved_recordings", "recording", "record_conflict"].contains(event) { return }
        switch event {
        case "home", "page", "details", "library_choices": try catalog.receive(event, m)
        case "navigation_libraries": try catalog.receiveLibraryPins(m)
        case "channel_pin":
            let id: String = try decode(m["id"])
            let pinned: Bool = try decode(m["pinned"])
            if let index = channels?.firstIndex(where: { $0.id == id }) { channels?[index].pinned = pinned }
            if !pinned { catalog.removePinnedChannel(id) }
        case "home_shelves": try catalog.receiveShelves(m)
        case "home_view_pinned" where m["scope"] as? String == catalog.shelves?.scope: host.notice = "View pinned to Home"
        case "art": artwork.receive(m)
        case "collection_access":
            guard !catalog.accessDenied, let request = m["request"] as? [String: String],
                  request["screen"] == catalog.screen.key, request["screen"] == collectionScreen,
                  request["id"] == collectionItem, m["id"] as? String == collectionItem,
                  request["token"] == collectionRequest else { return }
            collectionEditable = m["editable"] as? Bool == true
        case "playlist_choices", "playlist_entries", "playlist_remove", "playlist_move":
            guard !catalog.accessDenied, let request = m["request"] as? [String: String],
                  request["screen"] == catalog.screen.key, let id = request["id"],
                  let scope = m["scope"] as? String else { return }
            playlistPanel = PlaylistPanel(id: id, scope: scope, title: m["title"] as? String ?? "",
                adding: event == "playlist_choices", collection: m["collection"] as? Bool == true,
                ordered: m["ordered"] as? Bool != false, deleteVersion: m["delete_version"] as? String,
                rows: try decode(m["items"]))
            if event == "playlist_remove" || event == "playlist_move" { catalog.refresh() }
        case "playlist_add": host.notice = m["collection"] as? Bool == true ? "Added to collection" : "Added to playlist"
        case "playlist_create": host.notice = m["collection"] as? Bool == true ? "Collection created" : "Playlist created"
        case "playlist_delete":
            let collection = m["collection"] as? Bool == true
            if (m["request"] as? [String: String])?["screen"] == catalog.screen.key { catalog.go(collection ? .collections : .playlists) }
            host.notice = collection ? "Collection deleted" : "Playlist deleted"
        case "changed":
            if let items = m["watchlist"] { catalog.updateWatchlist(try decode(items)) }
            else {
                if m["removed_from_resume"] as? Bool == true, let id = m["id"] as? String {
                    catalog.removeResume(id)
                    if let undo = m["undo_resume"] as? Int {
                        host.notice = "Removed from Continue Watching on this device"
                        host.undoResume = undo
                    }
                }
                catalog.refresh()
            }
        case "downloads": copies = try decode(m["items"])
        case "plan":
            let reply: Plan = try decode(m)
            if planning, reply.quality == downloadQuality { plan = reply; planning = false }
        case "channels":
            channels = try decode(m["channels"])
            guideWindows = try decode(m["windows"])
            guideGeneration += 1
            loadingPreviews.removeAll()
            queuedPreviews.removeAll()
            previews.removeAll()
            if let channels, !channels.isEmpty {
                selectChannel(min(channel, channels.count - 1))
            }
        case "guide":
            if m["index"] as? Int == channel, m["window"] as? Int == guidePeriod.rawValue {
                programmes = try decode(m["programmes"])
                previews[GuidePreview(index: channel, period: guidePeriod)] = programmes
                guideRevision += 1
            }
        case "guide_booked":
            if m["index"] as? Int == channel, m["window"] as? Int == guidePeriod.rawValue { booked = try decode(m["booked"]) }
        case "preview":
            let index: Int = try decode(m["index"])
            guard let raw = m["window"] as? Int, let period = GuidePeriod(rawValue: raw) else { return }
            let request = GuidePreview(index: index, period: period)
            guard loadingPreviews.remove(request) != nil else { return }
            defer { loadPreviews() }
            if index != channel || period != guidePeriod {
                previews[request] = m["programmes"] is NSNull ? [] : try decode(m["programmes"])
            }
        case "bookings":
            bookings = try decode(m["items"])
            booked = try decode(m["booked"])
            if case .saving = recording { recording = nil; recorded += 1 }
        case "saved_recordings":
            savedRecordings = m["items"] is NSNull ? nil : try decode(m["items"])
        case "recording":
            let choice: RecordingChoice = try decode(m)
            guard case .waiting(choice.index) = recording else { return }
            recording = .choose(choice)
        case "record_conflict":
            let conflict: RecordingConflict = try decode(m)
            if case .saving(conflict.index) = recording { recording = .conflict(conflict) }
            else { host.notice = "Not scheduled. It overlaps another recording." }
        case "groups": groups = try decode(m["groups"])
        case "season_together": seasonTogether = try decode(m)
        case "group": group = try decode(m["group"])
        case "party":
            partyActive = m["active"] as? Bool == true
            hosting = m["host"] as? Bool == true
            invite = m["invite"] as? String
            timeline = try decode(m["timeline"])
        case "profile": if m["library"] as? String == profileLibrary { profile = m["profile"] as? Message }
        case "cast_failed":
            cancellingCast = false
            if let cast = titleCast, cast.item.id == m["id"] as? String, cast.failure == nil {
                titleCast?.failure = m["message"] as? String ?? "Couldn’t start Cast."
            }
        case "opening":
            if cancellingCast { return }
            castingTo = nil
            if let cast = titleCast, cast.failure == nil {
                castingTo = cast.receiver.name
                player.preview = cast.item
                titleCast = nil
            }
            if host.notice == savedLocally { host.notice = nil }
            try player.receive(event, m)
        case "closed":
            if cancellingCast { cancellingCast = false; return }
            castingTo = nil
            player.reset()
            player.offline = false
            player.preview = nil
            catalog.refresh()
            if !pendingReports.isEmpty, host.notice == nil { host.notice = savedLocally }
        case "pending":
            pendingReports.insert(try decode(m["id"]))
            if !player.active, host.notice == nil { host.notice = savedLocally }
        case "saved":
            pendingReports.remove(try decode(m["id"]))
            if pendingReports.isEmpty, host.notice == savedLocally { host.notice = nil }
            if !player.active && !catalog.palette { catalog.refresh() }
        case "ready":
            if cancellingCast { return }
            // A quality change repeats this for the same viewing. Keep its open panel.
            let refreshed = player.item != nil
            try player.receive(event, m)
            if refreshed { return }
            player.panel = nil
        case "status":
            try player.receive(event, m)
            if castingTo != nil, player.status?.casting == false { castingTo = nil }
        default: try player.receive(event, m)
        }
    }
}
