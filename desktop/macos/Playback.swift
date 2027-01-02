import AppKit
import Observation

struct Track: Decodable, Identifiable {
    let id: Int
    let kind, label: String
    let language: String?
}

enum VideoShader: String, CaseIterable {
    case original = "Off", nvScaler = "NvScaler", anime = "Anime4K"
    case art16 = "ArtCnnC4F16", art32 = "ArtCnnC4F32"

    static func family(for choice: String) -> String {
        // A profile moved from Windows can still carry this choice. Do not rewrite it.
        if choice == "RtxVsr" { return original.rawValue }
        return AnimePreset.all.contains { $0.id == choice } ? anime.rawValue : choice
    }

    var name: String {
        switch self {
        case .original: "Off"
        case .nvScaler: "NVScaler"
        case .anime: "Anime4K"
        case .art16: "ArtCNN C4F16"
        case .art32: "ArtCNN C4F32"
        }
    }
}

enum Quality: String, Decodable, CaseIterable {
    case original, fullHD = "full_hd", hd, sd
    var label: String {
        switch self {
        case .original: "Original"
        case .fullHD: "1080p"
        case .hd: "720p"
        case .sd: "480p"
        }
    }
}

struct AnimePreset: Identifiable {
    let id, mode, label: String

    static let upscale = AnimePreset(id: VideoShader.anime.rawValue, mode: "Upscale only", label: "Upscale only")
    static let rows = ["Fast", "Hq"].map { key in
        let tier = key == "Hq" ? "HQ" : key
        let presets = ["A", "B", "C", "A+A", "B+B", "C+A"].map { mode in
            let id = VideoShader.anime.rawValue + key + mode.replacingOccurrences(of: "+", with: "")
            return AnimePreset(id: id, mode: mode, label: "\(mode) (\(tier))")
        }
        return (tier: tier, presets: presets)
    }
    static let all = [upscale] + rows.flatMap(\.presets)
}

struct VideoInfo: Decodable {
    let selected, decoded, filtered, surface, picture: [Int]?
    let codec, hwdec: String?
    let fps, aspect, renderFps, displayFps, avSyncMs, bufferSeconds: Double?
    let videoBps, sampleRate, audioBps, dropped, bufferBytes, bufferLimit, bufferHolds, speedBps: UInt64?
    let audioCodec, channels, audioOutput, pixelFormat, hwFormat, matrix, primaries: String?
    let transfer, targetTransfer, player, playMethod: String?
    let hdrIn, hdrOut: Bool?
    let dolbyVisionProfile: Int?
    let shaderRequested, shaderState: String
    let shaderPasses: Int
    let shaderError: String?

    var shaderFamily: String {
        VideoShader(rawValue: VideoShader.family(for: shaderRequested))?.name ?? shaderRequested
    }
    var preset: String? { AnimePreset.all.first { $0.id == shaderRequested }?.label }
    var shaderName: String { preset.map { "\(shaderFamily) · \($0)" } ?? shaderFamily }
    var effect: String {
        switch shaderState {
        case "off": "Off"
        case "waiting": "Checking \(shaderName)…"
        case "active": "\(shaderName) · \(shaderPasses) \(shaderPasses == 1 ? "pass" : "passes")"
        case "not_needed": "\(shaderName) · No upscale needed"
        case "failed", "unsupported": "\(shaderName) unavailable · Off"
        default: "\(shaderName) · Not verified"
        }
    }
}

struct Status: Decodable {
    let position, duration: Int
    let liveWindow: [Int]?
    let paused, buffering, muted, casting, hasNext: Bool
    let speed, volume: Double
    let shader: String
    let video: VideoInfo?
    let audio, subtitles: Int?
    let seriesAudioAvailable, seriesAudioSaved: Bool
    let subtitleStyle: [String: Int]
    let pictureSize: String
    let dialogueBoost: String
    let dialogueAvailable: Bool
    let skipIntroTo: Int?
    let skipCreditsTo: Int?
    let quality: Quality
    let switching, reconnecting, ended: Bool
    let upNext: UpNext?
    let sleepTimer: Int

    var seekBounds: ClosedRange<Int>? {
        if let liveWindow, liveWindow.count == 2, liveWindow[0] < liveWindow[1] { return liveWindow[0]...liveWindow[1] }
        return duration > 0 ? 0...duration : nil
    }
}

/// The shared player's offer of the next episode. It runs the countdown.
struct UpNext: Decodable {
    /// Nil waits for the viewer.
    let remainingMs: Int?
    let totalMs: Int
    let asking: Bool
}

enum PlayerPanel: String {
    case audio = "Audio", subtitles = "Subtitles", settings = "Playback", cast = "Cast", party = "Watch Together"
    case library = "Library defaults", shortcuts = "Keyboard shortcuts", tracks = "Audio and Subtitles"
}

/// A held action, by its ID in the shared list.
enum Hold: String, CaseIterable { case stop, watched = "watched_next", unwatched = "unwatched_stop" }

struct Chapter: Decodable {
    let start: Int
    let name: String?
    let image: String?
}

struct SubtitleWebsite: Decodable, Identifiable {
    let name: String
    let url: URL
    var id: String { name }
}

@MainActor @Observable final class Playback {
    unowned let host: Host
    private(set) var ticket: Int?
    private(set) var item: Title?
    private(set) var status: Status?
    private(set) var tracks = [Track]()
    private(set) var onlineSubtitles = false
    private(set) var stremioSubtitles = false
    private(set) var subtitleWebsites: [SubtitleWebsite]?
    private(set) var subtitleMatches = [String]()
    private(set) var subtitleMessage = ""
    var subtitleLanguage = "eng"
    private(set) var intro: [Int]?
    private(set) var credits: [Int]?
    private(set) var chapters = [Chapter]()
    /// The next episode. It may never arrive.
    private(set) var next: Title?
    private(set) var qualities = [Quality]()
    private(set) var hold: Hold?
    private(set) var fraction = 0.0
    /// A key let go early. Its ring stays a moment, so a stray press explains itself.
    private(set) var tapped: Hold?
    private var pressed = Set<UInt16>()
    private var holdingKey: UInt16?
    private var holdStart = 0.0
    private var shaderWarning: String?
    private var lastInput = ProcessInfo.processInfo.systemUptime
    private var lastPresence = 0.0
    @ObservationIgnored var wheel = PlayerWheel()
    @ObservationIgnored var timeline: CGRect = .null
    private var pendingVolume: Double?
    private var pendingSeek: Int?
    private var volumeSent = 0.0
    /// The level just moved, so its number shows for a moment.
    private(set) var volumeMoved = false
    private var volumeFade: Task<Void, Never>?
    private var seekSent = 0.0
    var showStats = false
    var hideTransport = false
    var fullScreen = false
    var showTransport: Bool { fullScreen || !hideTransport }
    var maxVolume: Double { status?.casting == true ? 100 : 120 }
    var volume: Double { pendingVolume ?? status?.volume ?? 50 }
    private var parent: PlayerPanel?
    var preview: Title?
    var offline = false
    var preparingQueue = false
    var picture = false
    var visible = true
    var panel: PlayerPanel? {
        didSet {
            parent = oldValue == .settings && (panel == .shortcuts || panel == .library) ? .settings : nil
            wheel = PlayerWheel()
            interact()
            cancelHold()
        }
    }
    func closePanel() { panel = parent }
    var active: Bool { preparingQueue || ticket != nil }
    /// The picture is in its own window, so the main one shows the library.
    var floating = false {
        // The next episode waits until the viewer comes back.
        didSet { if floating != oldValue { control("offer_next", !floating) } }
    }
    var shown: Bool { active && !floating }
    var live: Bool { item?.kind == .channel }
    var guest: Bool { host.viewer?.partyActive == true && host.viewer?.hosting != true }
    var solo: Bool { host.viewer?.partyActive != true && host.viewer?.group == nil }
    var canCast: Bool { solo && !live && !offline && status?.casting == false }
    var canUsePictureInPicture: Bool { solo && picture && item != nil && ticket != nil && status?.casting == false }
    var canSeek: Bool { !guest && status?.seekBounds != nil && status?.ended == false }
    var holds: [Hold] { guest ? [] : live || status?.casting == true ? [.stop] : Hold.allCases }

    init(_ host: Host) { self.host = host }

    func reset() {
        preparingQueue = false
        ticket = nil
        panel = nil
        item = nil
        qualities = []
        showStats = false
        hideTransport = false
        pendingVolume = nil
        pendingSeek = nil
        timeline = .null
        if let shaderWarning, host.notice == shaderWarning { host.notice = nil }
        shaderWarning = nil
        picture = false
        status = nil
        tracks = []
        onlineSubtitles = false
        subtitleMatches = []
        subtitleMessage = ""
        intro = nil
        credits = nil
        chapters = []
        next = nil
        pressed.removeAll()
    }

    func receive(_ event: String, _ m: Message) throws {
        guard let id = m["ticket"] as? Int else { return }
        if event == "opening" {
            reset()
            ticket = id
            if !offline && preview?.id != m["id"] as? String { preview = nil }
            return
        }
        guard id == ticket else { return }
        switch event {
        case "ready":
            item = try decode(m["item"])
            tracks = try decode(m["tracks"])
            onlineSubtitles = m["online_subtitles"] as? Bool == true
            stremioSubtitles = m["stremio_subtitles"] as? Bool == true
            subtitleWebsites = m["subtitle_websites"] is [[String: Any]] ? try decode(m["subtitle_websites"]) : nil
            if onlineSubtitles && m["find_subtitles"] as? Bool == true { panel = .subtitles }
            subtitleMatches = []
            subtitleMessage = ""
            qualities = try decode(m["qualities"])
            intro = m["intro"] as? [Int]
            credits = m["credits"] as? [Int]
            chapters = try decode(m["chapters"])
            interact()
            if floating { control("offer_next", false) }
        case "tracks": tracks = try decode(m["tracks"])
        case "subtitle_search":
            subtitleMatches = m["matches"] as? [String] ?? []
            subtitleMessage = m["message"] as? String ?? ""
        case "next": next = try decode(m["item"])
        case "status":
            let current: Status = try decode(m)
            let now = ProcessInfo.processInfo.systemUptime
            if pendingVolume == current.volume || now - volumeSent > 0.5 || current.casting != status?.casting { pendingVolume = nil }
            if let pendingSeek, abs(current.position - pendingSeek) < 600 || now - seekSent > 0.75 { self.pendingSeek = nil }
            status = current
            let warning = current.video.flatMap { info in info.shaderError.map { info.shaderName + ": " + $0 } }
            if warning != shaderWarning {
                if host.notice == nil || host.notice == shaderWarning { host.notice = warning }
                shaderWarning = warning
            }
        case "hold":
            if let hold, let name = m["id"] as? String, name == hold.rawValue {
                fraction = max(fraction, m["fraction"] as? Double ?? 0)
            }
        default: break
        }
    }

    func interact() {
        lastInput = ProcessInfo.processInfo.systemUptime
        if !visible { visible = true }
    }

    /// The viewer moved the pointer or pressed a key, so they're still watching.
    func noticed() {
        interact()
        guard lastInput - lastPresence > 60 else { return }
        lastPresence = lastInput
        control("active")
    }

    func control(_ name: String, _ value: Any? = nil) {
        guard let ticket else { return }
        interact()
        if name == "seek", let position = value as? Int {
            pendingSeek = position
            seekSent = ProcessInfo.processInfo.systemUptime
        }
        if let viewer = host.viewer, viewer.partyActive {
            if name == "pause" { viewer.party(guest ? "request" : value as? Bool == true ? "pause" : "play"); return }
            if name == "seek" { if !guest { viewer.party("seek", value) }; return }
        }
        var fields: Message = ["ticket": ticket, "name": name]
        fields["value"] = value
        host.send("control", fields)
    }

    var skipBack: Int { host.player?.skipBack ?? 10 }
    var skipForward: Int { host.player?.skipForward ?? 10 }

    func seek(_ delta: Int) {
        guard canSeek, let status, let bounds = status.seekBounds else { return }
        control("seek", min(bounds.upperBound, max(bounds.lowerBound, (pendingSeek ?? status.position) + delta)))
    }

    func setVolume(_ value: Double) {
        let level = max(0, min(maxVolume, value.rounded()))
        pendingVolume = level
        volumeSent = ProcessInfo.processInfo.systemUptime
        control("volume", level)
        volumeMoved = true
        volumeFade?.cancel()
        volumeFade = Task {
            try? await Task.sleep(for: .seconds(1.5))
            if !Task.isCancelled { volumeMoved = false }
        }
    }

    func tick(focused: Bool) {
        if let hold {
            let down = holdingKey.map { CGEventSource.keyState(.combinedSessionState, key: $0) } == true
            guard focused, panel == nil, holds.contains(hold), down, NSEvent.pressedMouseButtons == 0 else {
                cancelHold()
                return
            }
            // Give SwiftUI a frame to show the complete ring before the sample
            // which can commit the action. Release and focus still win above.
            if fraction < 1, ProcessInfo.processInfo.systemUptime - holdStart >= Double(host.holdSeconds) {
                fraction = 1
                return
            }
            sample(hold)
        } else if visible, panel == nil, status?.paused == false, let idle = host.player?.hideAfter, idle > 0,
                  ProcessInfo.processInfo.systemUptime - lastInput > Double(idle) {
            visible = false
        }
    }

    private func sample(_ key: Hold?, fresh: Bool = false) {
        guard let ticket else { return }
        var message: Message = ["ticket": ticket, "eligible": picture && item != nil && panel == nil,
                                "fresh": fresh, "seconds": host.holdSeconds]
        message["id"] = key?.rawValue
        host.send("hold", message)
    }

    func cancelHold() {
        if hold != nil { sample(nil) }
        tapped = nil
        holdingKey = nil
        hold = nil
        fraction = 0
    }

    private func release() {
        let released = hold
        let left = 1 - (ProcessInfo.processInfo.systemUptime - holdStart)
        cancelHold()
        guard let released, left > 0 else { return }
        tapped = released
        Task {
            try? await Task.sleep(for: .seconds(left))
            if tapped == released { tapped = nil }
        }
    }

    func blurred() {
        cancelHold()
        wheel = PlayerWheel()
        pressed.removeAll()
    }

    private func begin(_ key: Hold, physical: UInt16) {
        guard hold == nil, picture, item != nil, panel == nil, holds.contains(key),
              pressed.count == 1, NSApp.keyWindow != nil else { return }
        interact()
        sample(nil)
        holdingKey = physical
        tapped = nil
        hold = key
        holdStart = ProcessInfo.processInfo.systemUptime
        sample(key, fresh: true)
    }

    func key(_ event: NSEvent, _ shortcut: Shortcut?) -> Bool {
        let code = event.keyCode
        if event.type == .keyUp {
            pressed.remove(code)
            if holdingKey == code { release() }
            return false
        }
        // macOS keeps the release of a key pressed with these, so it can't count as held.
        if !event.modifierFlags.intersection([.command, .option, .control]).isEmpty { cancelHold() }
        else if !event.isARepeat {
            pressed = pressed.filter { CGEventSource.keyState(.combinedSessionState, key: $0) }
            pressed.insert(code)
            if pressed.count > 1 { cancelHold(); return true }
        }
        if code == 53 {
            if panel != nil { closePanel() }
            else if status?.upNext != nil { control("cancel_next") }
            else if let window = NSApp.keyWindow, window.styleMask.contains(.fullScreen) { window.toggleFullScreen(nil) }
            else { host.send("stop") }
            return true
        }
        guard panel == nil, status != nil, let shortcut else { return false }
        if let hold = Hold(rawValue: shortcut.id) {
            if !event.isARepeat { begin(hold, physical: code) }
        } else if !event.isARepeat || shortcut.kind == .repeats {
            perform(shortcut)
        }
        return true
    }

    /// Whether an action can do anything with this title, here and now.
    func available(_ shortcut: Shortcut) -> Bool {
        guard let status, !shortcut.unavailableIn.contains(where: contexts.contains) else { return false }
        if let hold = Hold(rawValue: shortcut.id) { return holds.contains(hold) }
        switch shortcut.id {
        case "next": return status.hasNext && !guest
        case "controls": return !fullScreen
        case "back_1", "back_5", "back_60", "back_600", "forward_1", "forward_5", "forward_60", "forward_600", "start",
             "chapter_next", "chapter_previous", "frame_back", "frame_forward", "loop": return canSeek
        default: return true
        }
    }

    private var contexts: Set<String> {
        var contexts = Set<String>()
        if host.viewer?.partyActive == true { contexts.insert("party") }
        if host.viewer?.group != nil { contexts.insert("sync") }
        if status?.casting == true { contexts.insert("casting") }
        if live { contexts.insert("live") }
        return contexts
    }

    /// Runs a player action. The palette runs a hold at once, because opening it is already deliberate.
    func perform(_ shortcut: Shortcut) {
        guard available(shortcut), let status else { return }
        func speed(_ value: Double) { control("speed", max(0.25, min(4, value))) }
        switch shortcut.id {
        case "pause": control("pause", !status.paused)
        case "back_1": seek(-1000)
        case "back_5": seek(-5000)
        case "back_60": seek(-60_000)
        case "back_600": seek(-600_000)
        case "forward_1": seek(1000)
        case "forward_5": seek(5000)
        case "forward_60": seek(60_000)
        case "forward_600": seek(600_000)
        case "start": control("seek", 0)
        case "chapter_next", "chapter_previous", "next", "progress": control(shortcut.id)
        case "volume_down": setVolume(volume - 2)
        case "volume_up": setVolume(volume + 2)
        case "mute": control("mute", !status.muted)
        case "fullscreen": NSApp.keyWindow?.toggleFullScreen(nil)
        case "stats": showStats.toggle()
        case "controls": hideTransport.toggle(); interact()
        case "audio_next": control("cycle_audio", 1)
        case "subtitles_next": control("cycle_subtitles", 1)
        case "subtitles_previous": control("cycle_subtitles", -1)
        case "subtitles_toggle": control("sub_visibility")
        case "subtitle_delay_down": control("sub_delay", -1)
        case "subtitle_delay_up": control("sub_delay", 1)
        case "subtitle_up": control("sub_pos", -1)
        case "subtitle_down": control("sub_pos", 1)
        case "subtitle_smaller": control("sub_scale", -1)
        case "subtitle_larger": control("sub_scale", 1)
        case "audio_delay_down": control("audio_delay", -1)
        case "audio_delay_up": control("audio_delay", 1)
        case "slower": speed(status.speed / 1.1)
        case "faster": speed(status.speed * 1.1)
        case "speed_normal": speed(1)
        case "speed_half": speed(status.speed / 2)
        case "speed_double": speed(status.speed * 2)
        case "frame_back": control("frame_back_step")
        case "frame_forward": control("frame_step")
        case "loop": control("ab_loop")
        case "deband", "deinterlace": control(shortcut.id)
        case "contrast_down", "brightness_down", "gamma_down", "saturation_down": control(String(shortcut.id.dropLast(5)), -1)
        case "contrast_up", "brightness_up", "gamma_up", "saturation_up": control(String(shortcut.id.dropLast(3)), 1)
        case "stop", "watched_next", "unwatched_stop": control("finish", shortcut.id)
        default: break
        }
    }
}
