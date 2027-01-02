import SwiftUI
import OpenGL
import MediaPlayer

/// System transport is independent of the window and never synthesizes keyboard input.
@MainActor private final class NowPlaying {
    private unowned let host: Host
    private let center = MPRemoteCommandCenter.shared()
    private var player: Playback?
    private var ticket: Int?
    private var targets: [(MPRemoteCommand, Any)] = []
    private var artFrame: Artwork.Frame?
    private var artImage: CGImage?
    private var artwork: MPMediaItemArtwork?
    private var lastUpdate = 0.0

    init(_ host: Host) { self.host = host }

    private func clear() {
        guard player != nil || !targets.isEmpty else { return }
        for (command, target) in targets { command.removeTarget(target) }
        targets.removeAll()
        center.playCommand.isEnabled = false
        center.pauseCommand.isEnabled = false
        center.togglePlayPauseCommand.isEnabled = false
        center.changePlaybackPositionCommand.isEnabled = false
        center.nextTrackCommand.isEnabled = false
        let playing = MPNowPlayingInfoCenter.default()
        playing.playbackState = .stopped
        playing.nowPlayingInfo = nil
        player = nil
        ticket = nil
        artFrame = nil
        artImage = nil
        artwork = nil
        lastUpdate = 0
    }

    func update() {
        guard let viewer = host.viewer, let id = viewer.player.ticket,
              let item = viewer.player.item, let status = viewer.player.status else { clear(); return }
        let current = viewer.player
        if player !== current || ticket != id {
            clear()
            player = current
            ticket = id
            let key = Artwork.Key(id: item.id, wide: false, revision: item.posterRevision,
                                  size: CGSize(width: 400, height: 600), scale: 1)
            let frame = viewer.artwork.frame(key)
            artFrame = frame
            viewer.artwork.fetch(key, into: frame)
            register(current, ticket: id)
        }
        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastUpdate >= 0.1 else { return }
        lastUpdate = now
        if let image = artFrame?.image, artImage !== image {
            artImage = image
            let size = NSSize(width: image.width, height: image.height)
            // MediaPlayer can encode artwork on its own queue, outside the main actor.
            artwork = MPMediaItemArtwork(boundsSize: size) { @Sendable _ in
                NSImage(cgImage: image, size: size)
            }
        }
        let allowed = !current.guest && !status.ended
        center.playCommand.isEnabled = allowed && status.paused
        center.pauseCommand.isEnabled = allowed && !status.paused
        center.togglePlayPauseCommand.isEnabled = allowed
        center.changePlaybackPositionCommand.isEnabled = allowed && current.canSeek
        center.nextTrackCommand.isEnabled = !current.guest && status.hasNext
        var info: [String: Any] = [MPMediaItemPropertyTitle: item.name,
                                   MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(status.position) / 1000,
                                   MPNowPlayingInfoPropertyPlaybackRate: status.paused || status.buffering || status.ended ? 0 : status.speed]
        if status.duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = Double(status.duration) / 1000 }
        if let episode = item.episode { info[MPMediaItemPropertyAlbumTitle] = episode }
        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        let playing = MPNowPlayingInfoCenter.default()
        playing.nowPlayingInfo = info
        let state: MPNowPlayingPlaybackState = status.ended ? .stopped : status.paused ? .paused : .playing
        if playing.playbackState != state { playing.playbackState = state }
    }

    private func register(_ player: Playback, ticket: Int) {
        func add(_ command: MPRemoteCommand, _ action: @escaping @MainActor (Playback, MPRemoteCommandEvent) -> Void) {
            let target = command.addTarget { [weak self, weak player] event in
                DispatchQueue.main.async {
                    guard let self, let player, self.host.viewer?.player === player,
                          player.ticket == ticket, !player.guest, player.status != nil else { return }
                    action(player, event)
                }
                return .success
            }
            targets.append((command, target))
        }
        add(center.playCommand) { player, _ in
            if player.status?.ended == false, player.status?.paused == true { player.control("pause", false) }
        }
        add(center.pauseCommand) { player, _ in
            if player.status?.ended == false, player.status?.paused == false { player.control("pause", true) }
        }
        add(center.togglePlayPauseCommand) { player, _ in
            if let status = player.status, !status.ended { player.control("pause", !status.paused) }
        }
        add(center.changePlaybackPositionCommand) { player, event in
            guard player.canSeek, let status = player.status, let event = event as? MPChangePlaybackPositionCommandEvent,
                  event.positionTime.isFinite else { return }
            let seconds = max(0, min(Double(status.duration) / 1000, event.positionTime))
            player.control("seek", Int(seconds * 1000))
        }
        add(center.nextTrackCommand) { player, _ in
            if player.status?.hasNext == true { player.control("next") }
        }
    }

    func stop() { clear() }
}

@main @MainActor enum Shelfskip {
    static func main() {
        if CommandLine.arguments.contains("--check-mpv") {
            guard let version = shelfskip_check_mpv() else {
                FileHandle.standardError.write(Data("Bundled libmpv unavailable\n".utf8))
                exit(1)
            }
            print(String(cString: version))
            shelfskip_free(version)
            return
        }
        let app = NSApplication.shared
        let delegate = Desktop(host: Host())
        app.delegate = delegate
        app.setActivationPolicy(.regular)
        withExtendedLifetime(delegate) { app.run() }
    }
}

@MainActor private final class PlayerWindow: NSWindow {
    var floatPicture: (() -> Bool)?

    override func miniaturize(_ sender: Any?) {
        // Let AVKit attach to the visible source before the window moves to the Dock.
        if floatPicture?() != true { super.miniaturize(sender) }
    }
}

@MainActor final class Desktop: NSObject, NSApplicationDelegate, NSWindowDelegate, NSMenuDelegate, NSMenuItemValidation {
    let host: Host
    private(set) var window: NSWindow!
    private(set) var video: VideoSurface?
    private var timer: Timer?
    private var monitor: Any?
    private var playing = false
    private var nextDownloadPoll = 0.0
    private var nextDisplayCheck = 0.0
    private var hdrSince = 0.0
    private var peak = 0.0
    private var pictureInPicture: PictureInPicture?
    private var returnsToFullScreen = false
    private var menuKeys = [NSMenuItem]()
    private var shownKeys = [String]()
    private var watchingDevices = false
    private lazy var nowPlaying = NowPlaying(host)

    init(host: Host) { self.host = host }

    func applicationDidFinishLaunching(_ notification: Notification) {
        for url in Bundle.main.urls(forResourcesWithExtension: "ttf", subdirectory: "Cue") ?? [] {
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
        }
        let rect = NSRect(x: 0, y: 0, width: 1220, height: 780)
        let playerWindow = PlayerWindow(contentRect: rect, styleMask: [.titled, .resizable, .closable, .miniaturizable, .fullSizeContentView], backing: .buffered, defer: false)
        playerWindow.floatPicture = { [weak self] in self?.floatWhenMinimizing() == true }
        window = playerWindow
        window.title = "Shelfskip"
        window.titleVisibility = .hidden
        window.titlebarAppearsTransparent = true
        window.isMovableByWindowBackground = true
        window.isReleasedWhenClosed = false
        window.collectionBehavior = .fullScreenPrimary
        window.delegate = self
        window.minSize = NSSize(width: 370, height: 410)
        window.backgroundColor = .black
        window.acceptsMouseMovedEvents = true
        window.center()
        window.setFrameAutosaveName("Shelfskip")
        let content = NSView(frame: rect)
        window.contentView = content
        // Apply an already-restored viewer before SwiftUI lays out the first frame.
        host.drain()
        let ui = NSHostingView(rootView: Root().environment(host))
        ui.sizingOptions = []
        ui.safeAreaRegions = []
        ui.frame = content.bounds
        ui.autoresizingMask = [.width, .height]
        content.addSubview(ui)
        configureMenus()
        window.makeKeyAndOrderFront(nil)
        monitor = NSEvent.addLocalMonitorForEvents(matching: [.keyDown, .keyUp, .flagsChanged, .mouseMoved, .otherMouseDown, .scrollWheel]) { [weak self] event in
            self?.handle(event) == true ? nil : event
        }
        schedule(playing: false)
        tick()
    }

    private func configureMenus() {
        let bar = NSMenu()
        let app = NSMenu()
        bar.addItem(withTitle: "Shelfskip", action: nil, keyEquivalent: "").submenu = app
        app.addItem(withTitle: "About Shelfskip", action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        app.addItem(.separator())
        app.addItem(action("settings", title: "Settings…"))
        app.addItem(action("accounts", title: "Accounts…"))
        app.addItem(withTitle: "Hide Shelfskip", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        app.addItem(withTitle: "Quit Shelfskip", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        let file = NSMenu(title: "File")
        bar.addItem(withTitle: "File", action: nil, keyEquivalent: "").submenu = file
        for (id, title) in [("search", "Search"), ("commands", "Commands"), ("refresh", "Refresh"), ("downloads", "Downloads")] {
            file.addItem(action(id, title: title))
        }
        let edit = NSMenu(title: "Edit")
        bar.addItem(withTitle: "Edit", action: nil, keyEquivalent: "").submenu = edit
        for (name, key, selector) in [("Undo", "z", "undo:"), ("Cut", "x", "cut:"), ("Copy", "c", "copy:"),
                                       ("Paste", "v", "paste:"), ("Select All", "a", "selectAll:")] {
            edit.addItem(withTitle: name, action: NSSelectorFromString(selector), keyEquivalent: key)
        }
        let view = NSMenu(title: "View")
        bar.addItem(withTitle: "View", action: nil, keyEquivalent: "").submenu = view
        for (id, title) in [("sidebar", "Show Sidebar"), ("grid", "Grid"), ("list", "List"),
                            ("appearance", "Switch to Light Mode"), ("back", "Back"), ("forward", "Forward")] {
            view.addItem(action(id, title: title))
        }
        // With its own action, macOS would add a second full-screen item.
        let fullScreen = action("fullscreen", title: "Enter Full Screen")
        fullScreen.target = nil
        fullScreen.action = #selector(NSWindow.toggleFullScreen(_:))
        view.addItem(fullScreen)
        let playback = NSMenu(title: "Playback")
        playback.delegate = self
        bar.addItem(withTitle: "Playback", action: nil, keyEquivalent: "").submenu = playback
        for (id, title) in [("featured_play", "Play"), ("library_settings", "Library Settings…"), ("pause", "Pause"),
                            ("playback_options", "Playback Options…"), ("tracks", "Audio and Subtitles…"),
                            ("chapter_previous", "Previous Chapter"), ("chapter_next", "Next Chapter"), ("mute", "Mute")] {
            playback.addItem(action(id, title: title))
        }
        let windows = NSMenu(title: "Window")
        bar.addItem(withTitle: "Window", action: nil, keyEquivalent: "").submenu = windows
        windows.addItem(withTitle: "Minimize", action: #selector(NSWindow.performMiniaturize(_:)), keyEquivalent: "m")
        windows.addItem(withTitle: "Close", action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")
        let help = NSMenu(title: "Help")
        bar.addItem(withTitle: "Help", action: nil, keyEquivalent: "").submenu = help
        help.addItem(action("shortcuts", title: "Keyboard Shortcuts"))
        help.addItem(action("release_notes", title: "Release Notes"))
        NSApp.windowsMenu = windows
        NSApp.helpMenu = help
        NSApp.mainMenu = bar
    }

    private func action(_ id: String, title: String) -> NSMenuItem {
        let item = NSMenuItem(title: title, action: #selector(choose(_:)), keyEquivalent: "")
        item.target = self
        item.representedObject = id
        menuKeys.append(item)
        return item
    }

    private func syncMenus() {
        let keys = menuKeys.map { host.shortcut($0.representedObject as? String ?? "")?.label ?? "" }
        guard keys != shownKeys else { return }
        shownKeys = keys
        // Clear first, so a key that moved is never on two items.
        for item in menuKeys { item.keyEquivalent = "" }
        for item in menuKeys {
            guard let key = host.shortcut(item.representedObject as? String ?? "")?.menuKey else { continue }
            item.keyEquivalent = key.character
            item.keyEquivalentModifierMask = key.modifiers
        }
    }

    @objc private func choose(_ item: NSMenuItem) {
        guard let id = item.representedObject as? String, validateMenuItem(item), let viewer = host.viewer else { return }
        let catalog = viewer.catalog
        let player = viewer.player
        switch id {
        case "accounts": catalog.settingsPage = .accounts; catalog.go(.settings)
        case "downloads": catalog.go(.downloads)
        case "sidebar":
            if compactSidebar { catalog.drawer.toggle() } else { host.sidebar.toggle() }
        case "grid", "list": host.list = id == "list"
        case "appearance": host.appearance = lightAppearance ? "Dark" : "Light"
        case "featured_play": if let title = menuTitle { catalog.play(title) }
        case "library_settings":
            if case let .children(library) = catalog.screen, library.kind == .library {
                viewer.showSettings(for: library.id)
            } else if let library = menuTitle?.library {
                viewer.showSettings(for: library)
            } else {
                catalog.settingsPage = .libraries; catalog.go(.settings)
            }
        case "playback_options": player.panel = .settings
        case "tracks": player.panel = .tracks
        case "pause", "chapter_previous", "chapter_next", "mute":
            if let shortcut = host.shortcut(id) { player.perform(shortcut) }
        case "release_notes": catalog.settingsPage = .notes; catalog.go(.settings)
        default: perform(id)
        }
    }

    private var compactSidebar: Bool { (window.contentView?.bounds.width ?? 0) < 990 }
    private var lightAppearance: Bool {
        host.appearance == "System" ? NSApp.effectiveAppearance.bestMatch(from: [.aqua, .darkAqua]) == .aqua : host.appearance == "Light"
    }

    private var menuTitle: Title? {
        guard let catalog = host.viewer?.catalog else { return nil }
        switch catalog.screen {
        case .home: return catalog.featured
        case let .details(title): return catalog.detail?.item ?? title
        default: return nil
        }
    }

    func menuNeedsUpdate(_ menu: NSMenu) {
        let playing = host.viewer?.player.shown == true
        for item in menu.items {
            let browsing = ["featured_play", "library_settings"].contains(item.representedObject as? String ?? "")
            item.isHidden = playing == browsing
        }
    }

    func validateMenuItem(_ item: NSMenuItem) -> Bool {
        guard let id = item.representedObject as? String else { return true }
        guard host.login == nil, let viewer = host.viewer, !viewer.planning, viewer.plan == nil,
              viewer.titleCast == nil, viewer.opening == nil, viewer.playlistPanel == nil,
              window.attachedSheet == nil, host.capturing == nil else { return false }
        let catalog = viewer.catalog
        let player = viewer.player
        switch id {
        case "commands", "shortcuts": return true
        case "pause", "chapter_previous", "chapter_next", "mute":
            if id == "pause" { item.title = player.status?.paused == true ? "Play" : "Pause" }
            if id == "mute" { item.title = player.status?.muted == true ? "Unmute" : "Mute" }
            if id.hasPrefix("chapter_"), player.chapters.isEmpty { return false }
            return player.shown && host.shortcut(id).map(player.available) == true
        case "playback_options", "tracks": return player.shown && player.status?.casting == false
        default: break
        }
        guard !player.shown else { return false }
        switch id {
        case "sidebar":
            item.title = (compactSidebar ? catalog.drawer : host.sidebar) ? "Hide Sidebar" : "Show Sidebar"
            return true
        case "grid", "list":
            item.state = host.list == (id == "list") ? .on : .off
            if case let .children(library) = catalog.screen { return !catalog.accessDenied && library.kind == .library }
            return false
        case "appearance": item.title = lightAppearance ? "Switch to Dark Mode" : "Switch to Light Mode"; return true
        case "back": return !catalog.history.isEmpty
        case "forward": return !catalog.forward.isEmpty
        case "search", "library_settings": return !catalog.accessDenied
        case "featured_play":
            let title = menuTitle
            item.title = title.map { "\($0.action) \($0.title)" } ?? "Play"
            return !catalog.accessDenied && title?.playable == true
        default: return true
        }
    }

    /// Actions that work everywhere or while browsing. The player runs its own.
    @discardableResult private func perform(_ id: String) -> Bool {
        guard host.login == nil, let viewer = host.viewer, !viewer.planning, viewer.plan == nil,
              viewer.titleCast == nil, viewer.opening == nil else { return false }
        let catalog = viewer.catalog
        switch id {
        case "commands", "shortcuts":
            viewer.player.cancelHold()
            let help = id == "shortcuts"
            if catalog.palette && catalog.paletteHelp == help { catalog.palette = false } else { catalog.openPalette(help: help) }
            return true
        case "settings":
            catalog.palette = false
            if viewer.player.shown { viewer.player.panel = .settings } else { catalog.go(.settings) }
            return true
        default: break
        }
        guard !viewer.player.shown else { return false }
        switch id {
        case "search": catalog.go(.search("")); catalog.searchFocus += 1
        case "back": catalog.back()
        case "forward": catalog.advance()
        case "refresh": catalog.refresh()
        case "sidebar_up": return catalog.moveFocusedRow(-1)
        case "sidebar_down": return catalog.moveFocusedRow(1)
        default: return false
        }
        return true
    }

    private func handle(_ event: NSEvent) -> Bool {
        if event.type == .keyDown, host.capturing != nil, let sheet = window.attachedSheet, event.window == sheet {
            return host.capture(event)
        }
        guard window.isKeyWindow, event.window == window, let viewer = host.viewer,
              host.login == nil, viewer.opening == nil else { return false }
        let catalog = viewer.catalog
        let player = viewer.player
        if event.type == .mouseMoved {
            if player.shown { player.noticed() }
            return false
        }
        if viewer.titleCast != nil {
            if event.type == .keyDown && event.keyCode == 53 { viewer.cancelTitleCast(); return true }
            return event.type == .otherMouseDown
        }
        if event.type == .flagsChanged { player.cancelHold(); return false }
        if event.type == .keyDown, host.capturing != nil { return host.capture(event) }
        if event.type == .scrollWheel {
            guard !catalog.palette, !viewer.planning, viewer.plan == nil, !(window.firstResponder is NSTextView),
                  let ui = window.contentView?.subviews.last else { return false }
            return player.scroll(event, at: ui.convert(event.locationInWindow, from: nil))
        }
        if viewer.planning || viewer.plan != nil {
            if event.type == .keyDown && event.keyCode == 53 { viewer.cancelPlan(); return true }
            return false
        }
        if event.type == .otherMouseDown {
            if !player.shown, event.buttonNumber == 3 { catalog.back(); return true }
            if !player.shown, event.buttonNumber == 4 { catalog.advance(); return true }
            return false
        }
        if event.type == .keyDown, !player.shown, !catalog.palette, !catalog.accessDenied,
           let key = catalog.sidebarFocus, event.keyCode == 110 || (event.keyCode == 109 && event.modifierFlags.contains(.shift)) {
            catalog.sidebarMenu = key
            return true
        }
        if event.type == .keyDown, event.keyCode == 53 {
            if let key = catalog.sidebarMenu { catalog.sidebarMenu = nil; catalog.restoreShortcut = key; return true }
            if catalog.palette { catalog.palette = false; return true }
            if catalog.drawer { catalog.drawer = false; return true }
            if host.notice != nil { host.notice = nil; return true }
        }
        if catalog.palette {
            guard event.type == .keyDown, (window.firstResponder as? NSTextView)?.hasMarkedText() != true else { return false }
            if !event.isARepeat, let shortcut = host.shortcut(for: event, playing: player.shown), shortcut.id == "shortcuts" {
                return perform(shortcut.id)
            }
            guard event.modifierFlags.intersection([.command, .control, .option, .shift]).isEmpty else { return false }
            return catalog.moveSelection(event.keyCode)
        }
        if window.firstResponder is NSTextView { return false }
        let shortcut = event.type == .keyDown ? host.shortcut(for: event, playing: player.shown) : nil
        if let shortcut, shortcut.place != .player, !event.isARepeat {
            player.cancelHold()
            return perform(shortcut.id)
        }
        if player.shown {
            if event.type == .keyDown { player.noticed() }
            return player.key(event, shortcut)
        }
        if event.type == .keyDown, event.keyCode == 53 { catalog.back(); return true }
        return false
    }

    private func installVideo() {
        guard let content = window.contentView else { return }
        guard let surface = VideoSurface(host: host, frame: content.bounds) else {
            host.notice = "OpenGL video output is unavailable on this Mac."
            host.send("stop")
            return
        }
        content.addSubview(surface, positioned: .below, relativeTo: nil)
        video = surface
        CGLSetCurrentContext(surface.context)
    }

    /// Tell the player how bright this screen can go. mpv maps HDR to that peak.
    private func fitDisplay() {
        guard let screen = pictureInPicture?.screen ?? window.screen else { return }
        let now = ProcessInfo.processInfo.systemUptime
        guard now >= nextDisplayCheck else { return }
        nextDisplayCheck = now + 0.5
        let potential = screen.maximumPotentialExtendedDynamicRangeColorComponentValue
        host.headroom = screen.maximumExtendedDynamicRangeColorComponentValue
        // The current headroom only opens once HDR is on screen, and moves with brightness.
        if host.viewer?.player.status?.video?.targetTransfer != "pq" { hdrSince = now }
        let headroom = now - hdrSince > 3 ? host.headroom : potential
        // PQ measures SDR white as 100 nits. Ignore drift too small to see.
        let next = potential > 1.05 ? max(100, headroom * 100) : 0
        guard abs(next - peak) > peak * 0.05 else { return }
        peak = next
        host.send("display", ["peak": next])
    }

    private func schedule(playing: Bool) {
        self.playing = playing
        timer?.invalidate()
        let timer = Timer(timeInterval: playing ? 1.0 / 60 : 0.035, target: self, selector: #selector(tick), userInfo: nil, repeats: true)
        self.timer = timer
        RunLoop.main.add(timer, forMode: .common)
    }

    @objc private func tick() {
        if let video { CGLSetCurrentContext(video.context) }
        host.drain()
        nowPlaying.update()
        syncMenus()
        let viewer = host.viewer
        let active = viewer?.player.active == true
        if let pictureInPicture, viewer?.player.canUsePictureInPicture != true || viewer?.player.ticket != pictureInPicture.ticket {
            // Another title opens in the main window. A finished one leaves that window alone.
            endPictureInPicture(returning: active)
        }
        if active != playing {
            if active {
                window.makeFirstResponder(nil)
                viewer?.player.fullScreen = window.styleMask.contains(.fullScreen)
                if video == nil { installVideo() }
            }
            schedule(playing: active)
        }
        if active { fitDisplay() }
        drawVideo()
        if let viewer, active { viewer.player.tick(focused: window.isKeyWindow && viewer.player.shown && !viewer.catalog.palette) }
        watchDevices(viewer)
        if viewer?.player.shown == false, viewer?.catalog.screen == .downloads {
            let now = ProcessInfo.processInfo.systemUptime
            if now >= nextDownloadPoll { nextDownloadPoll = now + 1; host.send("downloads") }
        }
    }

    /// Shared code looks for Cast devices while one could be used.
    private func watchDevices(_ viewer: Viewer?) {
        let showingTitle: Bool
        if case .details? = viewer?.catalog.screen { showingTitle = true } else { showingTitle = false }
        let watching = (viewer?.player.shown == true || showingTitle) && host.login == nil && window.isKeyWindow
        guard watching != watchingDevices else { return }
        watchingDevices = watching
        host.send("watch_receivers", ["value": watching])
    }

    private func drawVideo(force: Bool = false) {
        guard let surface = video else { return }
        if let pictureInPicture {
            CGLSetCurrentContext(surface.context)
            pictureInPicture.draw(host, peak: peak)
        } else if surface.draw(force: force) != nil, let player = host.viewer?.player, !player.picture {
            player.picture = true
        }
    }

    @discardableResult func startPictureInPicture(minimizing: Bool = false) -> Bool {
        guard pictureInPicture == nil, let player = host.viewer?.player, player.canUsePictureInPicture,
              let context = video?.context else { return false }
        CGLSetCurrentContext(context)
        pictureInPicture = PictureInPicture(player: player, window: window, minimizing: minimizing) { [weak self] returning in
            self?.endPictureInPicture(returning: returning)
        }
        guard pictureInPicture != nil else { return false }
        returnsToFullScreen = window.styleMask.contains(.fullScreen)
        player.panel = nil
        return true
    }

    /// A paused title minimizes with its window. A finished episode floats, so the next one can't start unseen.
    private func floatWhenMinimizing() -> Bool {
        guard let status = host.viewer?.player.status, !status.paused || status.ended else { return false }
        return startPictureInPicture(minimizing: true)
    }

    private func endPictureInPicture(returning: Bool) {
        guard let previous = pictureInPicture else { return }
        pictureInPicture = nil
        if let video { CGLSetCurrentContext(video.context) }
        previous.finish()
        let player = host.viewer?.player
        player?.floating = false
        guard returning else {
            if player?.ticket == previous.ticket { host.send("stop") }
            if !window.isVisible && !window.isMiniaturized { NSApp.terminate(nil) }
            return
        }
        showWindow()
        if returnsToFullScreen && !window.styleMask.contains(.fullScreen) { window.toggleFullScreen(nil) }
        drawVideo(force: true)
    }

    private func showWindow() {
        NSApp.activate(ignoringOtherApps: true)
        window.deminiaturize(nil)
        window.makeKeyAndOrderFront(nil)
    }

    func windowWillMiniaturize(_ notification: Notification) { _ = floatWhenMinimizing() }

    func windowDidDeminiaturize(_ notification: Notification) { drawVideo(force: true) }

    func windowDidResize(_ notification: Notification) {
        // Keep the picture filling the window, even while the video is paused.
        if playing { drawVideo(force: true) }
    }

    func windowDidChangeScreen(_ notification: Notification) { nextDisplayCheck = 0 }

    func windowDidEnterFullScreen(_ notification: Notification) { host.viewer?.player.fullScreen = true }
    func windowDidExitFullScreen(_ notification: Notification) { host.viewer?.player.fullScreen = false }
    func windowDidResignKey(_ notification: Notification) {
        host.viewer?.player.blurred()
        if host.capturing != nil && window.attachedSheet == nil { host.startCapture(nil) }
    }
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { pictureInPicture == nil }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        // The floating picture counts as visible, but the Dock icon should bring back the library.
        if !window.isVisible { showWindow() }
        return true
    }
    func applicationWillTerminate(_ notification: Notification) {
        nowPlaying.stop()
        if let monitor { NSEvent.removeMonitor(monitor) }
        timer?.invalidate()
        if let video { CGLSetCurrentContext(video.context) }
        pictureInPicture?.finish()
        host.close()
    }
}
