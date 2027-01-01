import AVKit
import OpenGL.GL3
import SwiftUI

@MainActor final class PictureInPicture: NSObject, NSWindowDelegate,
    @preconcurrency AVPictureInPictureControllerDelegate, @preconcurrency AVPictureInPictureSampleBufferPlaybackDelegate {
    let ticket: Int
    private let player: Playback
    private weak var window: NSWindow?
    private let minimizing: Bool
    /// Ends the small window. True returns the picture to the main one.
    private let close: (Bool) -> Void
    private let inline = NSView()
    private let layer = AVSampleBufferDisplayLayer()
    private var native: AVPictureInPictureController?
    private var panel: NSPanel?
    private let timebase: CMTimebase
    private let pool: CVPixelBufferPool
    private let width, height: Int32
    private var framebuffer: GLuint = 0
    private var color: GLuint = 0
    private var seeded = false
    private var startDeadline: TimeInterval?
    private var requestedNative = false
    private var renderSize: NSSize?
    private var lastPaused: Bool?
    private var restoring = false
    /// Where the small window is, which can differ from the main window's screen.
    private(set) var screen: NSScreen?

    init?(player: Playback, window: NSWindow, minimizing: Bool, close: @escaping (Bool) -> Void) {
        guard let ticket = player.ticket, let content = window.contentView else { return nil }
        let reported = player.status?.video?.aspect ?? 16.0 / 9
        let aspect = reported.isFinite && (0.25...4).contains(reported) ? reported : 16.0 / 9
        width = Int32(min(960, 540 * aspect).rounded(.down)) & ~1
        height = Int32(min(540, 960 / aspect).rounded(.down)) & ~1
        var clock: CMTimebase?
        var buffers: CVPixelBufferPool?
        guard CMTimebaseCreateWithSourceClock(allocator: nil, sourceClock: CMClockGetHostTimeClock(), timebaseOut: &clock) == noErr,
              let clock,
              CVPixelBufferPoolCreate(nil, nil, [
                  kCVPixelBufferWidthKey: width, kCVPixelBufferHeightKey: height,
                  kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_ARGB2101010LEPacked,
                  kCVPixelBufferIOSurfacePropertiesKey: [:] as [String: Any],
              ] as CFDictionary, &buffers) == kCVReturnSuccess, let buffers else { return nil }
        timebase = clock
        pool = buffers
        self.ticket = ticket
        self.player = player
        self.window = window
        self.minimizing = minimizing
        self.close = close
        super.init()

        glGenFramebuffers(1, &framebuffer)
        glGenRenderbuffers(1, &color)
        glBindFramebuffer(GLenum(GL_FRAMEBUFFER), framebuffer)
        glBindRenderbuffer(GLenum(GL_RENDERBUFFER), color)
        glRenderbufferStorage(GLenum(GL_RENDERBUFFER), GLenum(GL_RGB10_A2), width, height)
        glFramebufferRenderbuffer(GLenum(GL_FRAMEBUFFER), GLenum(GL_COLOR_ATTACHMENT0), GLenum(GL_RENDERBUFFER), color)
        let complete = framebuffer != 0 && color != 0 && glCheckFramebufferStatus(GLenum(GL_FRAMEBUFFER)) == GLenum(GL_FRAMEBUFFER_COMPLETE)
        glBindFramebuffer(GLenum(GL_FRAMEBUFFER), 0)
        glBindRenderbuffer(GLenum(GL_RENDERBUFFER), 0)
        guard complete else { finish(); return nil }

        layer.controlTimebase = timebase
        layer.videoGravity = .resizeAspect
        if AVPictureInPictureController.isPictureInPictureSupported() {
            inline.frame = inlineFrame(in: content)
            layer.contentsScale = window.backingScaleFactor
            inline.layer = layer
            inline.wantsLayer = true
            content.addSubview(inline, positioned: .above, relativeTo: content.subviews.first)
            let source = AVPictureInPictureController.ContentSource(sampleBufferDisplayLayer: layer, playbackDelegate: self)
            let controller = AVPictureInPictureController(contentSource: source)
            controller.delegate = self
            controller.requiresLinearPlayback = !player.canSeek
            native = controller
        }
        startDeadline = ProcessInfo.processInfo.systemUptime + 1.5
    }

    func draw(_ host: Host, peak: Double) {
        guard let status = player.status else { return }
        fitNativePanel()
        if let panel { screen = panel.screen }
        let time = CMTime(value: Int64(status.position), timescale: 1000)
        let paused = status.paused || status.buffering
        if paused != lastPaused || abs(CMTimeGetSeconds(CMTimebaseGetTime(timebase) - time)) > 0.5 {
            CMTimebaseSetTime(timebase, time: time)
            CMTimebaseSetRate(timebase, rate: paused ? 0 : status.speed)
            lastPaused = paused
            native?.invalidatePlaybackState()
        } else if !paused && CMTimebaseGetRate(timebase) != status.speed {
            CMTimebaseSetRate(timebase, rate: status.speed)
        }
        if host.frameDue(force: !seeded, width: width, height: height),
           let range = host.render(framebuffer: Int32(bitPattern: framebuffer), format: GL_RGB10_A2, flip: false,
                                   width: width, height: height) { enqueue(range, peak: peak) }
        guard let deadline = startDeadline else { return }
        if let native, seeded, native.isPictureInPicturePossible, !requestedNative {
            requestedNative = true
            startDeadline = ProcessInfo.processInfo.systemUptime + 2
            native.startPictureInPicture()
        } else if ProcessInfo.processInfo.systemUptime >= deadline || (native == nil && seeded) {
            showFallback()
        }
    }

    /// Match the picture in the main window, so the transition starts and ends in place.
    private func inlineFrame(in content: NSView) -> NSRect {
        AVMakeRect(aspectRatio: NSSize(width: CGFloat(width), height: CGFloat(height)), insideRect: content.bounds)
    }

    /// AVKit resizes its panel but leaves a sample buffer source at the size it started, cropping
    /// the picture. Fill the panel, then match the source layer to the render size AVKit reports.
    private func fitNativePanel() {
        guard native?.isPictureInPictureActive == true, !restoring else { return }
        for window in NSApp.windows where window !== self.window {
            guard let content = window.contentView else { continue }
            for view in content.subviews where NSStringFromClass(type(of: view)).contains("PictureInPictureSampleBuffer") {
                screen = window.screen
                if view.frame != content.bounds { view.frame = content.bounds }
            }
        }
        // AVKit rounds down, so an exact comparison could chase it by a point.
        if let size = renderSize, abs(inline.frame.width - size.width) > 2 || abs(inline.frame.height - size.height) > 2 {
            inline.setFrameSize(size)
        }
    }

    private func floated() {
        player.floating = true
        if minimizing { window?.miniaturize(nil) }
    }

    private func enqueue(_ range: Host.Range, peak: Double) {
        let renderer = layer.sampleBufferRenderer
        if renderer.requiresFlushToResumeDecoding { renderer.flush() }
        guard renderer.isReadyForMoreMediaData else { return }
        var pixel: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBufferWithAuxAttributes(nil, pool,
                  [kCVPixelBufferPoolAllocationThresholdKey: 6] as CFDictionary, &pixel) == kCVReturnSuccess,
              let pixel, CVPixelBufferLockBaseAddress(pixel, []) == kCVReturnSuccess else { return }

        // The offscreen target uses the row order Core Video expects.
        glBindFramebuffer(GLenum(GL_READ_FRAMEBUFFER), framebuffer)
        glReadBuffer(GLenum(GL_COLOR_ATTACHMENT0))
        glPixelStorei(GLenum(GL_PACK_ROW_LENGTH), GLint(CVPixelBufferGetBytesPerRow(pixel) / 4))
        glReadPixels(0, 0, width, height, GLenum(GL_BGRA), GLenum(GL_UNSIGNED_INT_2_10_10_10_REV), CVPixelBufferGetBaseAddress(pixel))
        glPixelStorei(GLenum(GL_PACK_ROW_LENGTH), 0)
        glBindFramebuffer(GLenum(GL_READ_FRAMEBUFFER), 0)
        CVPixelBufferUnlockBaseAddress(pixel, [])
        CVBufferSetAttachment(pixel, kCVImageBufferColorPrimariesKey,
                              range == .hdr ? kCVImageBufferColorPrimaries_ITU_R_2020 : kCVImageBufferColorPrimaries_ITU_R_709_2, .shouldPropagate)
        CVBufferSetAttachment(pixel, kCVImageBufferTransferFunctionKey,
                              range == .hdr ? kCVImageBufferTransferFunction_SMPTE_ST_2084_PQ : kCVImageBufferTransferFunction_ITU_R_709_2, .shouldPropagate)
        if range == .hdr {
            // mpv has already mapped the picture to this peak. Tell the system, so it doesn't compress it again.
            let nits = UInt16(max(100, min(10_000, peak))).bigEndian
            let light = withUnsafeBytes(of: (nits, nits)) { Data($0) }
            CVBufferSetAttachment(pixel, kCVImageBufferContentLightLevelInfoKey, light as CFData, .shouldPropagate)
        } else { CVBufferRemoveAttachment(pixel, kCVImageBufferContentLightLevelInfoKey) }

        var format: CMVideoFormatDescription?
        var sample: CMSampleBuffer?
        var timing = CMSampleTimingInfo(duration: .invalid, presentationTimeStamp: CMTimebaseGetTime(timebase), decodeTimeStamp: .invalid)
        guard CMVideoFormatDescriptionCreateForImageBuffer(allocator: nil, imageBuffer: pixel, formatDescriptionOut: &format) == noErr,
              let format, CMSampleBufferCreateReadyWithImageBuffer(allocator: nil, imageBuffer: pixel,
                formatDescription: format, sampleTiming: &timing, sampleBufferOut: &sample) == noErr, let sample,
              let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true) else { return }
        let attachment = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
        CFDictionarySetValue(attachment, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                             Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        renderer.enqueue(sample)
        seeded = true
    }

    private func showFallback() {
        startDeadline = nil
        native?.delegate = nil
        native?.stopPictureInPicture()
        native = nil
        inline.removeFromSuperview()
        inline.layer = nil

        let size = NSSize(width: 384, height: min(360, 384 * CGFloat(height) / CGFloat(width)))
        let rect = NSRect(origin: .zero, size: NSSize(width: size.width, height: size.height + 80))
        // Only a panel that doesn't activate its app can float over another one in full screen.
        let panel = NSPanel(contentRect: rect, styleMask: [.titled, .closable, .resizable, .utilityWindow, .nonactivatingPanel], backing: .buffered, defer: false)
        panel.title = "Picture in Picture"
        panel.appearance = NSAppearance(named: .darkAqua)
        panel.isReleasedWhenClosed = false
        panel.hidesOnDeactivate = false
        panel.isFloatingPanel = true
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.delegate = self
        if let bounds = window?.screen?.visibleFrame {
            panel.setFrameTopLeftPoint(NSPoint(x: bounds.maxX - rect.width - 16, y: bounds.maxY - 16))
        }
        let video = NSView(frame: NSRect(x: 0, y: 80, width: size.width, height: size.height))
        video.layer = layer
        video.wantsLayer = true
        video.autoresizingMask = [.width, .height]
        let controls = NSHostingView(rootView: PictureInPictureControls(player: player) { [close] in close(true) }.preferredColorScheme(.dark))
        controls.frame = NSRect(x: 0, y: 0, width: size.width, height: 80)
        controls.autoresizingMask = .width
        panel.contentView?.addSubview(video)
        panel.contentView?.addSubview(controls)
        self.panel = panel
        floated()
        panel.orderFrontRegardless()
    }

    func finish() {
        startDeadline = nil
        native?.delegate = nil
        native?.stopPictureInPicture()
        native = nil
        panel?.delegate = nil
        panel?.close()
        panel = nil
        layer.sampleBufferRenderer.flush()
        inline.removeFromSuperview()
        glDeleteFramebuffers(1, &framebuffer)
        glDeleteRenderbuffers(1, &color)
    }

    func windowWillResize(_ sender: NSWindow, to size: NSSize) -> NSSize {
        // Keep the picture's shape above the controls.
        let extra = sender.frame.height - (sender.contentView?.bounds.height ?? 0) + 80
        let width = max(384, size.width)
        return NSSize(width: width, height: width * CGFloat(self.height) / CGFloat(self.width) + extra)
    }

    func windowWillClose(_ notification: Notification) {
        panel = nil
        close(false)
    }

    func pictureInPictureControllerDidStartPictureInPicture(_ controller: AVPictureInPictureController) {
        guard controller === native else { return }
        startDeadline = nil
        floated()
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController, failedToStartPictureInPictureWithError error: Error) {
        if controller === native { showFallback() }
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ controller: AVPictureInPictureController) {
        if controller === native { close(restoring) }
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController,
                                    restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completion: @escaping (Bool) -> Void) {
        guard controller === native, let window else { completion(false); return }
        restoring = true
        player.floating = false
        if let content = window.contentView { inline.frame = inlineFrame(in: content) }
        NSApp.activate(ignoringOtherApps: true)
        window.deminiaturize(nil)
        window.makeKeyAndOrderFront(nil)
        completion(true)
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController, setPlaying playing: Bool) {
        if controller === native, player.ticket == ticket { player.control("pause", !playing) }
    }

    func pictureInPictureControllerTimeRangeForPlayback(_ controller: AVPictureInPictureController) -> CMTimeRange {
        guard player.ticket == ticket, let status = player.status else { return .invalid }
        return CMTimeRange(start: .zero, duration: player.canSeek ? CMTime(value: Int64(status.duration), timescale: 1000) : .positiveInfinity)
    }

    func pictureInPictureControllerIsPlaybackPaused(_ controller: AVPictureInPictureController) -> Bool {
        player.status?.paused ?? true
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController, didTransitionToRenderSize size: CMVideoDimensions) {
        guard controller === native, !restoring, size.width > 0, size.height > 0 else { return }
        // Despite its pixel type, macOS reports this size in points. Resizing the source here
        // would report another size and recurse, so the next display tick does it.
        renderSize = NSSize(width: CGFloat(size.width), height: CGFloat(size.height))
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController, skipByInterval interval: CMTime,
                                    completion: @escaping () -> Void) {
        let seconds = CMTimeGetSeconds(interval)
        guard controller === native, player.ticket == ticket, player.canSeek, let status = player.status,
              seconds.isFinite else { completion(); return }
        let delta = Int(max(-Double(status.duration), min(Double(status.duration), seconds * 1000)))
        let target = max(0, min(status.duration, status.position + delta))
        player.control("seek", target)
        Task { @MainActor [weak self] in
            defer { completion() }
            for _ in 0..<20 {
                guard let self, self.native === controller, self.player.ticket == self.ticket else { return }
                if let position = self.player.status?.position, abs(position - target) < 750 {
                    CMTimebaseSetTime(self.timebase, time: CMTime(value: Int64(position), timescale: 1000))
                    return
                }
                try? await Task.sleep(for: .milliseconds(50))
            }
        }
    }
}

private struct PictureInPictureControls: View {
    let player: Playback
    let restore: () -> Void
    @State private var scrub: Double?

    var body: some View {
        VStack(spacing: 1) {
            if let status = player.status {
                if player.canSeek {
                    Slider(value: Binding(get: { scrub ?? Double(status.position) }, set: { scrub = $0 }),
                           in: 0...Double(status.duration)) { editing in
                        if !editing, let scrub { player.control("seek", Int(scrub)); self.scrub = nil }
                    }.accessibilityLabel("Position")
                }
                HStack(spacing: 0) {
                    Tool("back-\(player.skipBack)", "Back \(player.skipBack) seconds") { player.seek(-1_000 * player.skipBack) }.disabled(!player.canSeek)
                    Tool(status.paused ? "play" : "pause", status.paused ? "Play" : "Pause") { player.control("pause", !status.paused) }
                    Tool("forward-\(player.skipForward)", "Forward \(player.skipForward) seconds") { player.seek(1_000 * player.skipForward) }.disabled(!player.canSeek)
                    Spacer(minLength: 4)
                    Tool(status.muted ? "speaker.slash" : "speaker.wave.2", status.muted ? "Unmute" : "Mute") {
                        player.control("mute", !status.muted)
                    }
                    Slider(value: Binding(get: { player.volume }, set: { player.setVolume($0) }), in: 0...player.maxVolume)
                        .frame(width: 52).accessibilityLabel("Volume")
                    let audio = player.tracks.filter { $0.kind == "Audio" }
                    if !audio.isEmpty {
                        Menu {
                            ForEach(audio) { track in
                                Button { player.control("audio", track.id) } label: {
                                    if track.id == status.audio { Label(track.label, systemImage: "checkmark") }
                                    else { Text(track.label) }
                                }
                            }
                        } label: { Image(systemName: "waveform").accessibilityLabel("Audio tracks") }
                            .menuStyle(.borderlessButton).fixedSize().padding(.leading, 8)
                    }
                    Tool("pip.exit", "Return to Shelfskip", action: restore)
                }
            }
        }.padding(.horizontal, 10).frame(maxWidth: .infinity, maxHeight: .infinity)
            .foregroundStyle(.white).background(Color.black)
    }
}
