import AppKit
import OpenGL.GL3

/// Draws the player's frames, tagged for the colours each frame uses.
@MainActor final class VideoSurface: NSView {
    private let host: Host
    private let video: VideoLayer
    /// SDR frames are already in the screen's own colours.
    private var screenSpace: CGColorSpace?
    private var drawn: Host.Range?
    var context: CGLContextObj { video.context }

    init?(host: Host, frame: NSRect) {
        guard let video = VideoLayer.make() else { return nil }
        self.host = host
        self.video = video
        super.init(frame: frame)
        autoresizingMask = [.width, .height]
        wantsLayer = true
        video.paint = { [weak self] in self?.paint($0) }
    }

    required init?(coder: NSCoder) { nil }

    override func makeBackingLayer() -> CALayer { video }

    override func viewDidMoveToWindow() { matchScale() }
    override func viewDidChangeBackingProperties() { matchScale() }

    private func matchScale() {
        if let window {
            video.contentsScale = window.backingScaleFactor
            screenSpace = window.screen?.colorSpace?.cgColorSpace
        }
        draw(force: true)
    }

    /// Returns the drawn frame's colours, or nil when nothing new reached the screen.
    @discardableResult func draw(force: Bool = false) -> Host.Range? {
        CGLSetCurrentContext(video.context)
        let size = video.pixels
        guard host.frameDue(force: force, width: size.width, height: size.height) else { return nil }
        drawn = nil
        video.due = true
        video.display()
        guard video.due else { return drawn }
        // Core Animation skips a hidden layer. Take the frame, so playback doesn't wait for it.
        video.due = false
        CGLSetCurrentContext(video.context)
        host.render(framebuffer: -1, format: video.format, flip: true, width: size.width, height: size.height)
        return nil
    }

    private func paint(_ framebuffer: GLint) {
        let size = video.pixels
        guard let range = host.render(framebuffer: framebuffer, format: video.format, flip: true,
                                      width: size.width, height: size.height) else { return }
        drawn = range
        let space = range == .hdr ? CGColorSpace(name: CGColorSpace.itur_2100_PQ) : screenSpace
        if video.colorspace != space { video.colorspace = space }
        if video.wantsExtendedDynamicRangeContent != (range == .hdr) { video.wantsExtendedDynamicRangeContent = range == .hdr }
    }
}

private final class VideoLayer: CAOpenGLLayer {
    let context: CGLContextObj
    private let pixelFormat: CGLPixelFormatObj
    /// Half float holds HDR. Older or virtual GPUs can fall back to eight bits, which stays SDR.
    let format: Int32
    var due = false
    var paint: (@MainActor (GLint) -> Void)?

    var pixels: (width: Int32, height: Int32) {
        (Int32((bounds.width * contentsScale).rounded()), Int32((bounds.height * contentsScale).rounded()))
    }

    static func make() -> VideoLayer? {
        let core = [kCGLPFAOpenGLProfile, CGLPixelFormatAttribute(UInt32(kCGLOGLPVersion_3_2_Core.rawValue)), kCGLPFADoubleBuffer]
        let deep = [kCGLPFAColorSize, CGLPixelFormatAttribute(64), kCGLPFAColorFloat]
        let software = [kCGLPFARendererID, CGLPixelFormatAttribute(UInt32(kCGLRendererGenericFloatID))]
        var found: (CGLPixelFormatObj, Int32)?
        for (attributes, format) in [(core + [kCGLPFAAccelerated] + deep, GL_RGBA16F), (core + [kCGLPFAAccelerated], GL_RGBA8),
                                     (core + software + deep, GL_RGBA16F), (core + software, GL_RGBA8)] {
            var pixelFormat: CGLPixelFormatObj?
            var count: GLint = 0
            if CGLChoosePixelFormat(attributes + [CGLPixelFormatAttribute(0)], &pixelFormat, &count) == kCGLNoError, let pixelFormat {
                found = (pixelFormat, format)
                break
            }
        }
        var context: CGLContextObj?
        guard let (pixelFormat, format) = found,
              CGLCreateContext(pixelFormat, nil, &context) == kCGLNoError, let context else { return nil }
        return VideoLayer(context: context, pixelFormat: pixelFormat, format: format)
    }

    private init(context: CGLContextObj, pixelFormat: CGLPixelFormatObj, format: Int32) {
        self.pixelFormat = pixelFormat
        self.format = format
        self.context = context
        super.init()
        isOpaque = true
        backgroundColor = .black
        if format == GL_RGBA16F { contentsFormat = .RGBA16Float }
        var interval: GLint = 1
        CGLSetParameter(context, kCGLCPSwapInterval, &interval)
    }

    /// Core Animation copies a layer to present it. The copy never draws.
    override init(layer: Any) {
        let layer = layer as! VideoLayer
        context = layer.context
        pixelFormat = layer.pixelFormat
        format = layer.format
        super.init(layer: layer)
    }

    required init?(coder: NSCoder) { nil }

    override func copyCGLPixelFormat(forDisplayMask mask: UInt32) -> CGLPixelFormatObj { pixelFormat }
    override func releaseCGLPixelFormat(_ pf: CGLPixelFormatObj) {}
    override func copyCGLContext(forPixelFormat pf: CGLPixelFormatObj) -> CGLContextObj { context }
    override func releaseCGLContext(_ ctx: CGLContextObj) {}

    override func canDraw(inCGLContext ctx: CGLContextObj, pixelFormat pf: CGLPixelFormatObj,
                          forLayerTime t: CFTimeInterval, displayTime ts: UnsafePointer<CVTimeStamp>?) -> Bool { due }

    override func draw(inCGLContext ctx: CGLContextObj, pixelFormat pf: CGLPixelFormatObj,
                       forLayerTime t: CFTimeInterval, displayTime ts: UnsafePointer<CVTimeStamp>?) {
        due = false
        var target: GLint = 0
        glGetIntegerv(GLenum(GL_DRAW_FRAMEBUFFER_BINDING), &target)
        // `display` runs this on the caller's thread, which is always the main one.
        let paint = paint, framebuffer = target
        MainActor.assumeIsolated { paint?(framebuffer) }
        glFlush()
    }
}
