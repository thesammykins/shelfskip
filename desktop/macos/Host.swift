import AppKit
import Observation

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
    case providers, jellyfin, link(String, String), servers([String]), members([Member])
    case sources(Sources)
}

struct Sources: Decodable {
    struct Pair: Decodable {
        let primary, secondary: String
        var prefer: String
    }
    let primary, secondary: [Title]
    let provider, name: String
    let pairs: [Pair]
}

@MainActor @Observable final class Host {
    @ObservationIgnored private var pointer: OpaquePointer?
    @ObservationIgnored private var sequence = 0
    @ObservationIgnored private var catalogRequest: Int?
    let defaults: UserDefaults
    var viewer: Viewer?
    var login: Login?
    var busy = true
    var notice: String?
    var list: Bool { didSet { defaults.set(list, forKey: "compactList") } }
    var holdSeconds: Int { didSet { defaults.set(holdSeconds, forKey: "holdSeconds") } }
    var passthrough: Bool { didSet { defaults.set(passthrough, forKey: "passthrough"); setOutput() } }
    var appearance: String { didSet { defaults.set(appearance, forKey: "appearance") } }
    var sidebar = true

    init(data: String? = nil, cache: String? = nil, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        list = defaults.bool(forKey: "compactList")
        let seconds = defaults.integer(forKey: "holdSeconds")
        holdSeconds = (1...5).contains(seconds) ? seconds : 3
        passthrough = defaults.bool(forKey: "passthrough")
        appearance = defaults.string(forKey: "appearance") ?? "Dark"
        pointer = shelfskip_new(data, cache, 0)
        if pointer == nil {
            busy = false
            login = .providers
            notice = "Cannot open Shelfskip’s data folder. Check storage and permissions, then reopen Shelfskip."
        } else {
            setOutput()
        }
    }

    private func setOutput() { send("output", ["output": "Sdr", "passthrough": passthrough]) }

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

    func render(width: Int32, height: Int32) -> Bool {
        let result = shelfskip_render(pointer, width, height)
        if result < 0 {
            notice = "The video surface couldn’t draw the picture."
            send("stop")
        }
        return result > 0
    }

    func close() {
        shelfskip_drop(pointer)
        pointer = nil
    }

    private func receive(_ event: String, _ m: Message) throws {
        switch event {
        case "signed_out":
            viewer = nil
            login = .providers
            busy = false
        case "connected":
            guard let name = m["name"] as? String, let provider = m["provider"] as? String,
                  let scope = m["scope"] as? String else { throw CocoaError(.coderInvalidValue) }
            let paired = m["paired"] as? Bool == true
            let denied = m["denied"] as? Bool == true
            let firstSignIn = viewer == nil && login != nil && !paired && !denied
            viewer = Viewer(self, name: name, provider: provider, scope: scope, paired: paired, denied: denied)
            login = firstSignIn ? .providers : nil
            busy = false
            notice = m["warning"] as? String
            viewer?.catalog.refresh()
        case "code":
            login = .link(try decode(m["provider"]), try decode(m["code"]))
            busy = false
        case "servers": login = .servers(try decode(m["names"])); busy = false
        case "users": login = .members(try decode(m["users"])); busy = false
        case "sources":
            guard viewer?.catalog.accessDenied != true else { cancelLogin(); return }
            login = .sources(try decode(m))
            busy = false
        case "error":
            let action = m["action"] as? String ?? ""
            if action == "art" { viewer?.artwork.receive(m); return }
            if ["home", "page", "details"].contains(action), let request = m["request"] as? Int {
                guard let viewer, request == catalogRequest else { return }
                if m["status"] as? Int == 403 || m["reason"] as? String == "viewer_changed" {
                    // The host reports a source refusal on its last read, even
                    // if the window has since switched to local Downloads.
                    viewer.denyAccess(homeRequest: action == "home" && viewer.paired ? request : nil)
                    switch login {
                    case .sources, .providers, .jellyfin, .link: cancelLogin()
                    case .members, .servers, nil: break
                    }
                    busy = false
                    notice = nil
                    return
                }
                guard viewer.catalog.accepts(request) else { return }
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
    let item: Title
    let size, bytes: Int64
    var id: String { key }
}

struct Plan: Decodable {
    let count, fits, skipped: Int
    let bytes, free: Int64
}

struct Channel: Decodable { let name, number: String }
struct Programme: Decodable {
    let title: String
    let start, end: TimeInterval
}
struct Receiver: Decodable, Identifiable { let id, name: String }
struct SyncGroup: Decodable, Identifiable {
    let id, name: String
    let participants: [String]
}
struct Timeline: Decodable {
    let sequence, ready, seats: Int
    let requested: Bool
    let start: Int64?
}

@MainActor @Observable final class Viewer {
    unowned let host: Host
    let name, provider, scope: String
    let paired: Bool
    private(set) var catalog: Catalog
    private(set) var artwork: Artwork
    let player: Playback
    var copies: [Copy]?
    var plan: Plan?
    var planning = false
    var channels: [Channel]?
    var channel = 0
    var programmes: [Programme]?
    var previews: [Int: [Programme]] = [:]
    private var loadingPreviews = Set<Int>()
    private var queuedPreviews: [Int] = []
    var bookings: [Programme]?
    var receivers: [Receiver]?
    var groups: [SyncGroup]?
    var group: SyncGroup?
    var pendingPanel: PlayerPanel?
    var timeline: Timeline?
    var invite: String?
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

    func denyAccess(homeRequest: Int?) {
        // Routes, search results and in-flight artwork can all retain a title.
        // Retire them together without dropping this viewer's offline copies.
        let inDownloads = catalog.screen == .downloads
        catalog = Catalog(host, scope: scope, accessDenied: true, homeRequest: homeRequest)
        artwork = Artwork(host)
        if player.preparingQueue { host.send("stop") }
        player.preview = nil
        pendingPanel = nil
        profileLibrary = nil
        profile = nil
        if planning || plan != nil { cancelPlan() }
        channels = nil
        programmes = nil
        bookings = nil
        loadingPreviews.removeAll()
        queuedPreviews.removeAll()
        previews.removeAll()
        // A paired Home may still receive fresh results from its permitted source.
        if inDownloads { catalog.go(.downloads) }
        else if paired && homeRequest == nil { catalog.refresh() }
    }

    func download(_ item: Title) {
        var fields: Message = ["id": item.id]
        fields["version"] = catalog.selectedVersion(for: item)
        planning = true
        host.send("plan", fields)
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

    func selectChannel(_ i: Int) {
        channel = i
        programmes = nil
        host.send("guide", ["index": i])
    }

    func previewChannel(_ i: Int) {
        guard channel != i, previews[i] == nil, !loadingPreviews.contains(i), !queuedPreviews.contains(i) else { return }
        queuedPreviews.append(i)
        loadPreviews()
    }

    private func loadPreviews() {
        while loadingPreviews.count < 4, let next = queuedPreviews.popLast() {
            if channel == next || previews[next] != nil { continue }
            loadingPreviews.insert(next)
            host.send("preview", ["index": next])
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
        case "set_profile":
            profile = nil
            if let profileLibrary { host.send("profile", ["library": profileLibrary]) }
        case "plan", "download": planning = false
        case "play_queue", "play": player.preparingQueue = false; pendingPanel = nil
        case "offline", "playback": if !player.active { player.offline = false; player.preview = nil }
        case "downloads": if copies == nil { copies = [] }
        case "channels": if channels == nil { channels = [] }
        case "bookings", "record": if bookings == nil { bookings = [] }
        case "guide": programmes = []
        case "receivers": receivers = []
        case "sync": groups = []
        default: break
        }
    }

    func receive(_ event: String, _ m: Message) throws {
        if catalog.accessDenied && ["channels", "guide", "preview", "bookings"].contains(event) { return }
        switch event {
        case "home", "page", "details": try catalog.receive(event, m)
        case "art": artwork.receive(m)
        case "changed":
            if let items = m["watchlist"] { catalog.updateWatchlist(try decode(items)) }
            else { catalog.refresh() }
        case "downloads": copies = try decode(m["items"])
        case "plan": if planning { plan = try decode(m); planning = false }
        case "channels":
            channels = try decode(m["channels"])
            loadingPreviews.removeAll()
            queuedPreviews.removeAll()
            previews.removeAll()
            if let channels, !channels.isEmpty {
                selectChannel(min(channel, channels.count - 1))
                for i in channels.indices.prefix(5) { previewChannel(i) }
            }
        case "guide":
            if m["index"] as? Int == channel {
                programmes = try decode(m["programmes"])
                previews[channel] = programmes
            }
        case "preview":
            let index: Int = try decode(m["index"])
            guard loadingPreviews.remove(index) != nil else { return }
            defer { loadPreviews() }
            if index != channel { previews[index] = m["programmes"] is NSNull ? [] : try decode(m["programmes"]) }
        case "bookings": bookings = try decode(m["items"])
        case "receivers": receivers = try decode(m["receivers"])
        case "groups": groups = try decode(m["groups"])
        case "group": group = try decode(m["group"])
        case "party": invite = m["invite"] as? String; timeline = try decode(m["timeline"])
        case "profile": if m["library"] as? String == profileLibrary { profile = m["profile"] as? Message }
        case "opening":
            if host.notice == savedLocally { host.notice = nil }
            try player.receive(event, m)
        case "closed":
            player.reset()
            player.offline = false
            player.preview = nil
            pendingPanel = nil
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
            try player.receive(event, m)
            player.panel = pendingPanel
            pendingPanel = nil
        default: try player.receive(event, m)
        }
    }
}
