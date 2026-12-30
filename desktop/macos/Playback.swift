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
        AnimePreset.all.contains { $0.id == choice } ? anime.rawValue : choice
    }

    var name: String {
        switch self {
        case .original: "Original"
        case .nvScaler: "NVScaler"
        case .anime: "Anime4K"
        case .art16: "ArtCNN C4F16"
        case .art32: "ArtCNN C4F32"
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
    let videoBps, sampleRate, audioBps, dropped, bufferBytes, bufferLimit, speedBps: UInt64?
    let audioCodec, channels, audioOutput, pixelFormat, hwFormat, matrix, primaries: String?
    let transfer, targetTransfer, player, playMethod: String?
    let hdrIn, hdrOut: Bool?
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
        case "off": "Original"
        case "waiting": "Checking \(shaderName)…"
        case "active": "\(shaderName) · \(shaderPasses) \(shaderPasses == 1 ? "pass" : "passes")"
        case "not_needed": "\(shaderName) · No upscale needed"
        case "failed", "unsupported": "\(shaderName) unavailable · Original"
        default: "\(shaderName) · Not verified"
        }
    }
}

struct Status: Decodable {
    let position, duration: Int
    let paused, buffering, muted, casting, hasNext: Bool
    let speed, volume: Double
    let shader: String
    let video: VideoInfo?
    let audio, subtitles: Int?
}

enum PlayerPanel: String {
    case audio = "Audio", subtitles = "Subtitles", settings = "Playback", cast = "Cast", party = "Watch Together"
    case library = "Library defaults", shortcuts = "Keyboard shortcuts"
}

enum Hold: String, CaseIterable {
    case stop = "Q", watched = "W", unwatched = "U"
    var label: String {
        switch self {
        case .stop: "Stop"
        case .watched: "Mark watched and advance"
        case .unwatched: "Mark unwatched and stop"
        }
    }
}

@MainActor @Observable final class Playback {
    unowned let host: Host
    private(set) var ticket: Int?
    private(set) var item: Title?
    private(set) var status: Status?
    private(set) var tracks = [Track]()
    private(set) var intro: [Int]?
    private(set) var credits: [Int]?
    private(set) var hold: Hold?
    private(set) var fraction = 0.0
    private var pointerDown = false
    private var pressed = Set<UInt16>()
    private var holdingKey: UInt16?
    private var holdStart = 0.0
    private var shaderWarning: String?
    private var lastInput = ProcessInfo.processInfo.systemUptime
    @ObservationIgnored var wheel = PlayerWheel()
    @ObservationIgnored var timeline: CGRect = .null
    private var pendingVolume: Double?
    private var pendingSeek: Int?
    private var volumeSent = 0.0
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
            if panel == .cast { host.send("receivers") }
        }
    }
    func closePanel() { panel = parent }
    var active: Bool { preparingQueue || ticket != nil }
    var live: Bool { item?.kind == .channel }
    var guest: Bool { host.viewer?.timeline != nil && host.viewer?.hosting != true }
    var solo: Bool { host.viewer?.timeline == nil && host.viewer?.group == nil }
    var canCast: Bool { solo && !live && !offline && status?.casting == false }
    var canSeek: Bool { !guest && !live && (status?.duration ?? 0) > 0 }
    var holds: [Hold] { guest ? [] : live || status?.casting == true ? [.stop] : Hold.allCases }

    init(_ host: Host) { self.host = host }

    func reset() {
        preparingQueue = false
        ticket = nil
        panel = nil
        item = nil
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
        intro = nil
        credits = nil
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
            intro = m["intro"] as? [Int]
            credits = m["credits"] as? [Int]
            interact()
        case "tracks": tracks = try decode(m["tracks"])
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
            if let hold, let name = m["key"] as? String, name == hold.rawValue {
                fraction = max(fraction, m["fraction"] as? Double ?? 0)
            }
        default: break
        }
    }

    func interact() {
        lastInput = ProcessInfo.processInfo.systemUptime
        if !visible { visible = true }
    }

    func control(_ name: String, _ value: Any? = nil) {
        guard let ticket else { return }
        interact()
        if name == "seek", let position = value as? Int {
            pendingSeek = position
            seekSent = ProcessInfo.processInfo.systemUptime
        }
        if let viewer = host.viewer, viewer.timeline != nil {
            if name == "pause" { viewer.party(guest ? "request" : value as? Bool == true ? "pause" : "play"); return }
            if name == "seek" { if !guest { viewer.party("seek", value) }; return }
        }
        var fields: Message = ["ticket": ticket, "name": name]
        fields["value"] = value
        host.send("control", fields)
    }

    func seek(_ delta: Int) {
        guard canSeek, let status else { return }
        control("seek", min(status.duration, max(0, (pendingSeek ?? status.position) + delta)))
    }

    func setVolume(_ value: Double) {
        let level = max(0, min(maxVolume, value.rounded()))
        pendingVolume = level
        volumeSent = ProcessInfo.processInfo.systemUptime
        control("volume", level)
    }

    func tick(focused: Bool) {
        if let hold {
            let down = holdingKey.map { CGEventSource.keyState(.combinedSessionState, key: $0) }
                ?? (pointerDown && NSEvent.pressedMouseButtons & 1 != 0)
            guard focused, panel == nil, holds.contains(hold), down else {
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
        } else if visible, panel == nil, status?.paused == false,
                  ProcessInfo.processInfo.systemUptime - lastInput > 3 {
            visible = false
        }
    }

    private func sample(_ key: Hold?, fresh: Bool = false) {
        guard let ticket else { return }
        var message: Message = ["ticket": ticket, "eligible": picture && item != nil && panel == nil,
                                "fresh": fresh, "seconds": host.holdSeconds]
        message["key"] = key?.rawValue
        host.send("hold", message)
    }

    func cancelHold() {
        if hold != nil { sample(nil) }
        holdingKey = nil
        pointerDown = false
        hold = nil
        fraction = 0
    }

    func blurred() {
        cancelHold()
        wheel = PlayerWheel()
        pressed.removeAll()
    }

    func begin(_ key: Hold, physical: UInt16? = nil) {
        guard hold == nil, picture, item != nil, panel == nil, holds.contains(key),
              pressed.count == (physical == nil ? 0 : 1), NSApp.keyWindow != nil else { return }
        interact()
        sample(nil)
        pointerDown = physical == nil
        holdingKey = physical
        hold = key
        holdStart = ProcessInfo.processInfo.systemUptime
        sample(key, fresh: true)
    }

    func key(_ event: NSEvent) -> Bool {
        let code = event.keyCode
        let symbol = event.characters?.uppercased() ?? ""
        if event.type == .keyUp {
            pressed.remove(code)
            if holdingKey == code { cancelHold() }
            return false
        }
        if !event.modifierFlags.intersection([.command, .option, .control]).isEmpty {
            cancelHold()
            return false
        }
        if !event.isARepeat {
            pressed = pressed.filter { CGEventSource.keyState(.combinedSessionState, key: $0) }
            pressed.insert(code)
            if pressed.count > 1 || pointerDown { cancelHold(); return true }
        }
        let shift = event.modifierFlags.contains(.shift)
        if code == 53 {
            if panel != nil { closePanel() }
            else if let window = NSApp.keyWindow, window.styleMask.contains(.fullScreen) { window.toggleFullScreen(nil) }
            else { host.send("stop") }
            return true
        }
        guard panel == nil, let status else { return false }
        if let key = Hold(rawValue: symbol) {
            if !event.isARepeat && !shift { begin(key, physical: code) }
            return true
        }
        if event.isARepeat && ![123, 124, 125, 126].contains(code) && !["9", "0"].contains(symbol) { return true }
        switch code {
        case 123: seek(shift ? -1000 : -5000)
        case 124: seek(shift ? 1000 : 5000)
        case 125: seek(shift ? -5000 : -60_000)
        case 126: seek(shift ? 5000 : 60_000)
        case 116, 121: if canSeek && !status.casting { control(code == 116 ? "chapter_next" : "chapter_previous") }
        case 51: if !live && !status.casting && solo { control("speed", 1) }
        case 103: NSApp.keyWindow?.toggleFullScreen(nil)
        default:
            switch symbol {
            case " ", "P": control("pause", !status.paused)
            case "F": NSApp.keyWindow?.toggleFullScreen(nil)
            case "M": control("mute", !status.muted)
            case "9", "0": setVolume(volume + (symbol == "9" ? -2 : 2))
            case "H" where !fullScreen: hideTransport.toggle(); interact()
            case _ where status.casting: return false
            case "I": showStats.toggle()
            case "O": control("progress")
            case "V": control("sub_visibility")
            case "J": control("cycle_subtitles", shift ? -1 : 1)
            case "`", "~", "#": control("cycle_audio", symbol == "~" ? -1 : 1)
            case "Z", "X": control("sub_delay", symbol == "Z" ? -1 : 1)
            case "R", "T": control("sub_pos", symbol == "R" ? -1 : 1)
            case "-", "+", "=": control("audio_delay", symbol == "-" ? -1 : 1)
            case "1", "2": control("contrast", symbol == "1" ? -1 : 1)
            case "3", "4": control("brightness", symbol == "3" ? -1 : 1)
            case "5", "6": control("gamma", symbol == "5" ? -1 : 1)
            case "7", "8": control("saturation", symbol == "7" ? -1 : 1)
            case "D": control(shift ? "deinterlace" : "deband")
            case "L": if canSeek && solo { control("ab_loop") }
            case ",": if canSeek && solo { control("frame_back_step") }
            case ".": if canSeek && solo { control("frame_step") }
            case "[", "]", "{", "}":
                if !live && solo {
                    let factor = shift ? 2.0 : 1.1
                    control("speed", max(0.5, min(2, status.speed * ("[{".contains(symbol) ? 1 / factor : factor))))
                }
            default: return false
            }
        }
        return true
    }
}
