import SwiftUI
import OpenGL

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

@MainActor final class Desktop: NSObject, NSApplicationDelegate, NSWindowDelegate {
    let host: Host
    private(set) var window: NSWindow!
    private(set) var video: NSOpenGLView?
    private var timer: Timer?
    private var monitor: Any?
    private var playing = false
    private var nextDownloadPoll = 0.0

    init(host: Host) { self.host = host }

    func applicationDidFinishLaunching(_ notification: Notification) {
        for url in Bundle.main.urls(forResourcesWithExtension: "ttf", subdirectory: "Cue") ?? [] {
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
        }
        let rect = NSRect(x: 0, y: 0, width: 1220, height: 780)
        window = NSWindow(contentRect: rect, styleMask: [.titled, .resizable, .closable, .miniaturizable, .fullSizeContentView], backing: .buffered, defer: false)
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
        app.addItem(withTitle: "Settings…", action: #selector(settings), keyEquivalent: ",").target = self
        app.addItem(withTitle: "Hide Shelfskip", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        app.addItem(withTitle: "Quit Shelfskip", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        let edit = NSMenu(title: "Edit")
        bar.addItem(withTitle: "Edit", action: nil, keyEquivalent: "").submenu = edit
        for (name, key, selector) in [("Undo", "z", "undo:"), ("Cut", "x", "cut:"), ("Copy", "c", "copy:"),
                                       ("Paste", "v", "paste:"), ("Select All", "a", "selectAll:")] {
            edit.addItem(withTitle: name, action: NSSelectorFromString(selector), keyEquivalent: key)
        }
        let view = NSMenu(title: "View")
        bar.addItem(withTitle: "View", action: nil, keyEquivalent: "").submenu = view
        for (title, key) in [("Search", "f"), ("Command Palette", "k"), ("Back", "["), ("Forward", "]"), ("Refresh", "r")] {
            view.addItem(withTitle: title, action: #selector(navigate(_:)), keyEquivalent: key).target = self
        }
        view.addItem(withTitle: "Toggle Full Screen", action: #selector(NSWindow.toggleFullScreen(_:)), keyEquivalent: "f").keyEquivalentModifierMask = [.command, .control]
        let windows = NSMenu(title: "Window")
        bar.addItem(withTitle: "Window", action: nil, keyEquivalent: "").submenu = windows
        windows.addItem(withTitle: "Minimize", action: #selector(NSWindow.performMiniaturize(_:)), keyEquivalent: "m")
        windows.addItem(withTitle: "Close", action: #selector(NSWindow.performClose(_:)), keyEquivalent: "w")
        NSApp.windowsMenu = windows
        NSApp.mainMenu = bar
    }

    @objc private func settings() {
        guard host.login == nil, let viewer = host.viewer, !viewer.planning, viewer.plan == nil else { return }
        viewer.catalog.palette = false
        if viewer.player.active { viewer.player.panel = .library }
        else { viewer.catalog.go(.settings) }
    }

    @objc private func navigate(_ item: NSMenuItem) {
        guard host.login == nil, let viewer = host.viewer, !viewer.planning, viewer.plan == nil else { return }
        let catalog = viewer.catalog
        if item.keyEquivalent == "k" {
            viewer.player.cancelHold()
            catalog.palette.toggle()
        } else if !viewer.player.active {
            switch item.keyEquivalent {
            case "f": catalog.go(.search("")); catalog.searchFocus += 1
            case "[": catalog.back()
            case "]": catalog.advance()
            case "r": catalog.refresh()
            default: break
            }
        }
    }

    private func handle(_ event: NSEvent) -> Bool {
        guard window.isKeyWindow, event.window == window, let viewer = host.viewer, host.login == nil else { return false }
        let catalog = viewer.catalog
        let player = viewer.player
        if event.type == .mouseMoved {
            if player.active { player.interact() }
            return false
        }
        if event.type == .flagsChanged { player.cancelHold(); return false }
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
            if !player.active, event.buttonNumber == 3 { catalog.back(); return true }
            if !player.active, event.buttonNumber == 4 { catalog.advance(); return true }
            return false
        }
        if event.type == .keyDown, event.keyCode == 53 {
            if catalog.palette { catalog.palette = false; return true }
            if catalog.drawer { catalog.drawer = false; return true }
            if host.notice != nil { host.notice = nil; return true }
        }
        if catalog.palette {
            guard event.type == .keyDown, (window.firstResponder as? NSTextView)?.hasMarkedText() != true,
                  event.modifierFlags.intersection([.command, .control, .option, .shift]).isEmpty else { return false }
            return catalog.moveSelection(event.keyCode)
        }
        if window.firstResponder is NSTextView { return false }
        if player.active { return player.key(event) }
        if event.type == .keyDown, event.keyCode == 53 { catalog.back(); return true }
        if event.type == .keyDown, event.keyCode == 96 { catalog.refresh(); return true }
        return false
    }

    private func installVideo() {
        guard let content = window.contentView else { return }
        let attrs: [NSOpenGLPixelFormatAttribute] = [
            UInt32(NSOpenGLPFAOpenGLProfile), UInt32(NSOpenGLProfileVersion3_2Core),
            UInt32(NSOpenGLPFAAccelerated), UInt32(NSOpenGLPFADoubleBuffer),
            UInt32(NSOpenGLPFAColorSize), 24, 0,
        ]
        guard let format = NSOpenGLPixelFormat(attributes: attrs),
              let surface = NSOpenGLView(frame: content.bounds, pixelFormat: format),
              let context = surface.openGLContext else {
            host.notice = "OpenGL video output is unavailable on this Mac."
            host.send("stop")
            return
        }
        surface.autoresizingMask = [.width, .height]
        surface.wantsBestResolutionOpenGLSurface = true
        content.addSubview(surface, positioned: .below, relativeTo: nil)
        video = surface
        context.makeCurrentContext()
        var sync: GLint = 1
        context.setValues(&sync, for: .swapInterval)
    }

    private func schedule(playing: Bool) {
        self.playing = playing
        timer?.invalidate()
        let timer = Timer(timeInterval: playing ? 1.0 / 60 : 0.035, target: self, selector: #selector(tick), userInfo: nil, repeats: true)
        self.timer = timer
        RunLoop.main.add(timer, forMode: .common)
    }

    @objc private func tick() {
        video?.openGLContext?.makeCurrentContext()
        host.drain()
        let viewer = host.viewer
        let active = viewer?.player.active == true
        if active != playing {
            if active {
                window.makeFirstResponder(nil)
                viewer?.player.fullScreen = window.styleMask.contains(.fullScreen)
                if video == nil { installVideo() }
            }
            schedule(playing: active)
        }
        drawVideo()
        if let viewer, active { viewer.player.tick(focused: window.isKeyWindow && !viewer.catalog.palette) }
        if !active, viewer?.catalog.screen == .downloads {
            let now = ProcessInfo.processInfo.systemUptime
            if now >= nextDownloadPoll { nextDownloadPoll = now + 1; host.send("downloads") }
        }
    }

    private func drawVideo() {
        guard let surface = video, let context = surface.openGLContext else { return }
        context.makeCurrentContext()
        let size = surface.convertToBacking(surface.bounds).size
        if host.render(width: Int32(size.width), height: Int32(size.height)) {
            context.flushBuffer()
            if let player = host.viewer?.player, !player.picture { player.picture = true }
        }
    }

    func windowDidResize(_ notification: Notification) {
        // Updating the drawable clears it, even while the video is paused.
        guard playing else { return }
        video?.openGLContext?.update()
        drawVideo()
    }

    func windowDidEnterFullScreen(_ notification: Notification) { host.viewer?.player.fullScreen = true }
    func windowDidExitFullScreen(_ notification: Notification) { host.viewer?.player.fullScreen = false }
    func windowDidResignKey(_ notification: Notification) { host.viewer?.player.blurred() }
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }
    func applicationWillTerminate(_ notification: Notification) {
        if let monitor { NSEvent.removeMonitor(monitor) }
        timer?.invalidate()
        video?.openGLContext?.makeCurrentContext()
        host.close()
    }
}
