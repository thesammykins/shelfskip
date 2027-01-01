import SwiftUI

struct HomeOpening: View {
    @Environment(Host.self) private var host
    @Environment(Viewer.self) private var viewer
    @Environment(Catalog.self) private var catalog
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.displayScale) private var scale
    @State private var markShown = false
    @State private var wallShown = false
    @State private var headStartOver = false
    @State private var deadline = false
    @State private var reveal: OpeningReveal?
    let mode: Viewer.Opening
    let pictures: [OpeningPicture]

    var body: some View {
        GeometryReader { geo in
            content(in: geo)
        }
    }

    private func content(in geo: GeometryProxy) -> some View {
        let window = CGRect(origin: .zero, size: geo.size)
        let layout = LayoutSize(window: geo.size, sidebar: host.sidebar)
        let tileArea = CGRect(x: (layout.fixed ? layout.rail : 0) + layout.inset, y: 0,
                              width: layout.inner, height: window.height)
        let viewport = CGRect(x: layout.fixed ? layout.rail : 0, y: 0, width: layout.width, height: window.height)
        let visible = pictures.compactMap { picture -> VisiblePicture? in
            let rect = geo[picture.bounds]
            let clip = picture.tile ? tileArea : viewport
            let intersection = rect.intersection(clip)
            guard !intersection.isNull, intersection.width > 1, intersection.height > 1 else { return nil }
            return VisiblePicture(picture: picture, rect: rect,
                                  canLand: picture.tile && clip.insetBy(dx: -0.5, dy: -0.5).contains(rect))
        }
        let wall = mode == .wall
        let wallSize = OpeningWallSize(window: geo.size)
        let posters = wall ? makePosters(size: wallSize.cell) : []
        let landingBounds = visible.first { $0.canLand && $0.picture.id == reveal?.landing?.id }?.rect
        let ready = catalog.home != nil
        let visiblePending = visible.filter { !$0.picture.frame.settled }.count
        let wallPending = posters.filter { !$0.frame.settled }.count
        let wallSettled = wall && ready && visiblePending == 0 && wallPending == 0
        let hasLanding = visible.contains { $0.canLand && $0.picture.frame.image != nil }
        let canReveal = catalog.failed || ready && (wall ? wallSettled && wallShown : hasLanding || visiblePending == 0 || headStartOver)
        let count = posters.count + visible.count
        let progress = ready ? 1 - Double(visiblePending + wallPending) / Double(max(count, 1)) : nil
        let message = ready ? (wall ? "Setting up \(viewer.name)" : "Opening Home") : "Connecting to \(viewer.name)"

        return OpeningCover(message: message, wall: wall, posters: posters, progress: progress,
                            reveal: reveal, landingBounds: landingBounds, skip: wall ? { begin(with: visible) } : nil)
            .task {
                do { try await Task.sleep(for: .milliseconds(wall ? 850 : 640)) } catch { return }
                markShown = true
            }
            .task(id: ready) {
                guard ready, !wall else { return }
                do { try await Task.sleep(for: .milliseconds(800)) } catch { return }
                headStartOver = true
            }
            .task {
                do { try await Task.sleep(for: .seconds(15)) } catch { return }
                deadline = true
            }
            .task(id: wallSettled) {
                wallShown = false
                guard wallSettled else { return }
                // Give the final decoded poster time to fade in before leaving the wall.
                if posters.contains(where: { $0.frame.image != nil }) {
                    do { try await Task.sleep(for: .milliseconds(reduced ? 95 : 420)) } catch { return }
                }
                wallShown = true
            }
            .onChange(of: deadline || markShown && canReveal, initial: true) { _, go in
                if go { begin(with: visible) }
            }
            .onChange(of: reduced) { _, enabled in
                if enabled, reveal?.landing != nil { reveal = OpeningReveal(landing: nil, reduced: true) }
            }
            .task(id: reveal?.start) {
                guard let reveal else { return }
                do { try await Task.sleep(for: .milliseconds(reveal.duration)) } catch { return }
                guard !Task.isCancelled, host.viewer === viewer, host.login == nil, viewer.catalog === catalog else { return }
                viewer.opening = nil
            }
    }

    private func makePosters(size: CGSize) -> [OpeningPoster] {
        // Keep the wall from starting twelve new requests at each point of a live resize.
        let bucket = CGSize(width: ceil(size.width * scale / 64) * 64, height: ceil(size.height * scale / 64) * 64)
        return (catalog.home?.openingPosters ?? []).map { item in
            let key = Artwork.Key(id: item.homePoster, wide: false, revision: item.homePosterRevision, size: bucket, scale: 1)
            return OpeningPoster(key: key, frame: viewer.artwork.frame(key))
        }
    }

    private func begin(with visible: [VisiblePicture]) {
        guard reveal == nil, !catalog.accessDenied else { return }
        let landing = reduced || !markShown ? nil : visible.compactMap { picture -> OpeningReveal.Landing? in
            guard picture.canLand, let image = picture.picture.frame.image else { return nil }
            return OpeningReveal.Landing(id: picture.picture.id, image: image)
        }.randomElement()
        reveal = OpeningReveal(landing: landing, reduced: reduced)
    }
}

private struct VisiblePicture {
    let picture: OpeningPicture
    let rect: CGRect
    let canLand: Bool
}

struct OpeningReveal {
    struct Landing {
        let id: OpeningPicture.ID
        let image: CGImage
    }
    let landing: Landing?
    let reduced: Bool
    let start = ProcessInfo.processInfo.systemUptime
    var duration: Int { landing != nil ? 920 : reduced ? 95 : 160 }
}

struct OpeningPoster {
    let key: Artwork.Key
    let frame: Artwork.Frame
}

private struct OpeningWallSize {
    let window: CGSize
    var columns: Int { window.width < 425 ? 4 : 6 }
    var gap: CGFloat { min(12, max(6, window.width * 0.011)) }
    var corner: CGFloat { min(13, max(6, window.width * 0.013)) }
    var cell: CGSize {
        let span = window.width * (window.width >= 616 ? 1.02 : 1)
        let width = max(1, (span - CGFloat(columns - 1) * gap) / CGFloat(columns))
        let height: CGFloat = window.width >= 425 && window.width < 616 ? 173 : width * 1.5
        return CGSize(width: width, height: height)
    }
}

struct OpeningCover: View {
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var mark = CGRect.zero
    let message: String
    var wall = false
    var posters: [OpeningPoster] = []
    var progress: Double?
    var reveal: OpeningReveal?
    var landingBounds: CGRect?
    var skip: (() -> Void)?
    private nonisolated static let space = "shelfskip.opening"

    var body: some View {
        GeometryReader { geo in
            TimelineView(.animation(paused: reveal == nil)) { _ in
                let beat = reveal.map { CGFloat((ProcessInfo.processInfo.systemUptime - $0.start) * 1000) } ?? 0
                let flying = reveal?.landing != nil
                let opacity = reveal.map {
                    1 - OpeningMark.smooth(beat, $0.landing == nil ? 0 : 700, CGFloat($0.duration))
                } ?? 1
                ZStack {
                    background(in: geo.size)
                    if wall {
                        PosterWall(size: OpeningWallSize(window: geo.size), posters: posters)
                            .opacity(flying ? 1 - OpeningMark.smooth(beat, 0, 300) : 1)
                        veil(in: geo.size)
                    }
                    lockup(width: geo.size.width)
                        .opacity(flying ? 1 - OpeningMark.smooth(beat, 0, 108) : 1)
                    if flying && landingBounds != nil { markCanvas(beat: beat) }
                    if let skip, reveal == nil {
                        VStack {
                            Spacer()
                            Button(action: skip) {
                                Text("Skip").font(.cue(14, .semibold)).foregroundStyle(.black)
                                    .frame(minWidth: 88, minHeight: 35)
                                    .background(Color(white: 0.95), in: Capsule())
                                    .contentShape(Capsule())
                            }.buttonStyle(.plain).keyboardShortcut(.cancelAction)
                        }.padding(.bottom, min(24, max(13, geo.size.width * 0.025)))
                    }
                }
                .frame(width: geo.size.width, height: geo.size.height)
                .clipped().compositingGroup().opacity(opacity)
            }
        }
        .coordinateSpace(name: Self.space)
        .environment(\.colorScheme, .dark)
    }

    private func markCanvas(beat: CGFloat) -> some View {
        let anchor = mark, image = reveal?.landing?.image, destination = landingBounds
        return TimelineView(.animation(paused: reduced || reveal != nil)) { _ in
            let phase = reduced ? nil : ProcessInfo.processInfo.systemUptime
            Canvas { context, size in
                OpeningMark.draw(context, size: size, mark: anchor, phase: phase, beat: beat, image: image, destination: destination)
            }
        }.allowsHitTesting(false).accessibilityHidden(true)
    }

    private func background(in size: CGSize) -> some View {
        ZStack {
            Color(red: 0.071, green: 0.082, blue: 0.098)
            if !wall {
                RadialGradient(colors: [Color(red: 0.141, green: 0.2, blue: 0.275), Color(red: 0.082, green: 0.098, blue: 0.122)],
                               center: UnitPoint(x: 0.58, y: 0.11), startRadius: 0, endRadius: max(size.width * 0.58, size.height * 0.89))
            }
        }
    }

    private func veil(in size: CGSize) -> some View {
        let ink = Color(red: 0.067, green: 0.078, blue: 0.094)
        let span: CGFloat = size.width < 616 ? 1.18 : size.width < 741 ? 0.94 : 0.74
        return ZStack {
            ink.opacity(0.09)
            EllipticalGradient(stops: [.init(color: ink.opacity(0.97), location: 0.03),
                                       .init(color: ink.opacity(0.87), location: 0.34),
                                       .init(color: ink.opacity(0.48), location: 0.65),
                                       .init(color: ink.opacity(0), location: 1)])
                .frame(width: size.width * span, height: size.height * (size.width < 616 ? 1.14 : 1.36))
            LinearGradient(colors: [ink.opacity(0.53), .clear], startPoint: .bottom, endPoint: UnitPoint(x: 0.5, y: 0.74))
        }.frame(width: size.width, height: size.height).clipped().allowsHitTesting(false).accessibilityHidden(true)
    }

    private func lockup(width: CGFloat) -> some View {
        let type = min(43, max(28, width * 0.049))
        return VStack(spacing: min(18, max(11, width * 0.0165))) {
            HStack(spacing: 10) {
                TimelineView(.animation(paused: reduced || reveal != nil)) { _ in
                    let phase = reduced ? nil : ProcessInfo.processInfo.systemUptime
                    Canvas { context, size in
                        OpeningMark.draw(context, size: size, mark: CGRect(origin: .zero, size: size),
                                         phase: phase, beat: 0, image: nil, destination: nil)
                    }
                }
                    .frame(width: type * 1.46, height: type * 1.36)
                    .opacity(reveal?.landing == nil ? 1 : 0)
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { mark = $0 }
                    .accessibilityHidden(true)
                Text("Shelfskip").font(.cue(type, .bold)).accessibilityAddTraits(.isHeader)
            }
            ProgressView(value: progress)
                .progressViewStyle(.linear).controlSize(.regular)
                .tint(Color(red: 0.04, green: 0.52, blue: 1))
                .frame(width: min(210, max(164, width * 0.25)))
                .accessibilityLabel("Loading Home")
            Text(message).font(.cue(min(18, max(14, width * 0.021))))
                .foregroundStyle(Color(white: 0.91)).lineLimit(1)
                .padding(.horizontal, 18)
        }.foregroundStyle(.white)
    }
}

private struct PosterWall: View {
    let size: OpeningWallSize
    let posters: [OpeningPoster]
    private let order = [0, 5, 8, 10, 2, 4, 7, 3, 11, 9, 6, 1]

    var body: some View {
        VStack(spacing: size.gap) {
            ForEach(0..<(12 / size.columns), id: \.self) { row in
                HStack(spacing: size.gap) {
                    ForEach(0..<size.columns, id: \.self) { column in
                        let index = order[row * size.columns + column]
                        PosterCell(poster: posters.indices.contains(index) ? posters[index] : nil)
                            .frame(width: size.cell.width, height: size.cell.height)
                            .clipShape(RoundedRectangle(cornerRadius: size.corner))
                    }
                }
            }
        }
        .fixedSize().accessibilityHidden(true).allowsHitTesting(false)
    }
}

private struct PosterCell: View {
    @Environment(Viewer.self) private var viewer
    @Environment(\.accessibilityReduceMotion) private var reduced
    let poster: OpeningPoster?

    var body: some View {
        let image = poster?.frame.image
        Color(red: 0.125, green: 0.141, blue: 0.165)
            .overlay {
                if let image {
                    Image(decorative: image, scale: 1).resizable().scaledToFill()
                        .opacity(0.75).id(ObjectIdentifier(image))
                        .transition(reduced ? .opacity : .opacity.combined(with: .scale(scale: 0.9)))
                }
            }
            .animation(.easeInOut(duration: reduced ? 0.095 : 0.42), value: image.map(ObjectIdentifier.init))
            .task(id: "\(viewer.artwork.generation):\(poster?.key.name ?? "")") {
                if let poster { viewer.artwork.fetch(poster.key, into: poster.frame) }
            }
    }
}

private enum OpeningMark {
    private static let ink = Color(red: 0.616, green: 0.792, blue: 1)
    private static let bars: [(start: CGFloat, width: CGFloat, half: CGFloat)] = [(-16.5, 5, 9.5), (-9.5, 5, 12.5), (0, 17.5, 13.5)]
    private static let stops: [CGFloat] = [0, 0.25, 0.55, 1]
    private static let lifts: [CGFloat] = [6, 17, 10]
    private static let alphas: [CGFloat] = [0.4, 0.7, 1]

    static func draw(_ context: GraphicsContext, size: CGSize, mark: CGRect, phase: Double?,
                     beat: CGFloat, image: CGImage?, destination: CGRect?) {
        guard mark.width > 0 else { return }
        let unit = mark.width / 36
        let gather = ease(beat, 64, 304)
        let open = ease(beat, 136, 480)
        let land = ease(beat, 390, 720)
        let join = smooth(beat, 455, 720)
        let portrait = destination.map { $0.height > $0.width } ?? false
        let span = portrait ? min(203, size.width * 0.55, size.height * 0.51) : min(360, size.width * 0.78, size.height * 1.4)
        let height = span * (portrait ? 1.5 : 0.5)
        let target = destination ?? .zero
        let x = mix((size.width - span) / 2, target.minX, land)
        let y = mix((size.height - height) / 2, target.minY, land)
        let w = mix(span, target.width, land)
        let h = mix(height, target.height, land)
        let cx = mix(mark.midX, size.width / 2, gather)
        let cy = mix(mark.midY, size.height / 2, gather)
        let gap = 12 * (1 - join)
        let paneWidth = max(0, w - 2 * gap)
        var mask = Path()
        for (i, bar) in bars.enumerated() {
            let cycle = (CGFloat(phase ?? 0) * 1000 + 1530 - CGFloat(i) * 113).truncatingRemainder(dividingBy: 1530)
            let wave = phase == nil || cycle >= 506 ? 0 : sin(.pi * cycle / 506)
            let pulse = wave * wave * (1 - smooth(beat, 0, 180))
            let offset = CGFloat(i) * 35
            let lift = sin(.pi * smooth(beat, 112 + offset, 412 + offset)) * lifts[i]
            let half = (bar.half + (i == 2 ? 0 : 3 * pulse)) * unit
            let left = mix(cx + (bar.start + pulse * (i == 2 ? 3.5 : -1)) * unit, x + CGFloat(i) * gap + stops[i] * paneWidth, open)
            let top = mix(cy - half, y, open) - lift
            let width = mix(bar.width * unit, (stops[i + 1] - stops[i]) * paneWidth, open)
            let height = mix(half * 2, h, open)
            let rect = CGRect(x: left, y: top, width: width, height: height)
            let radius = min(width / 2, height / 2, mix(2.5 * unit, 24, open))
            let inside = radius * (1 - join)
            let outer = mix(radius, 10, land)
            let pane = path(rect, open: open, left: i == 0 ? outer : inside, right: i == 2 ? outer : inside, point: i == 2)
            if open == 0 {
                let alpha = mix(alphas[i], 1, max(pulse * 0.6, smooth(beat, 36, 136)))
                context.fill(pane, with: .color(ink.opacity(Double(alpha))))
            } else { mask.addPath(pane) }
        }
        guard open > 0, let image else { return }
        let opacity = smooth(beat, 162, 358)
        context.fill(mask, with: .color(ink.opacity(Double(1 - opacity))))
        // All three panes clip the same crop, not three separately scaled pictures.
        let imageWidth = CGFloat(image.width), imageHeight = CGFloat(image.height)
        let scale = max(w / imageWidth, (h + 44 * (1 - land)) / imageHeight)
        let iw = imageWidth * scale, ih = imageHeight * scale
        var picture = context
        picture.clip(to: mask)
        picture.opacity = Double(opacity)
        picture.draw(Image(decorative: image, scale: 1), in: CGRect(x: x + (w - iw) / 2, y: y + (h - ih) / 2, width: iw, height: ih))
    }

    private static func path(_ rect: CGRect, open: CGFloat, left: CGFloat, right: CGFloat, point: Bool) -> Path {
        let l = rect.minX, t = rect.minY, r = rect.maxX, b = rect.maxY
        return Path { p in
            if point {
                let w = rect.width, h = rect.height
                let a = mix(w * 3 / 17.5, left, open), inset = mix(h / 18, left, open)
                let corner = (1 - open) * h / 18, edge = (1 - open) * 10.5 * h / 27
                let near = mix(w * 1.5 / 17.5, right, open), tip = mix(h / 2, right, open)
                p.move(to: CGPoint(x: l, y: t + inset))
                p.addQuadCurve(to: CGPoint(x: l + a, y: t + corner / 3), control: CGPoint(x: l, y: t - corner))
                p.addLine(to: CGPoint(x: r - near, y: t + edge))
                p.addQuadCurve(to: CGPoint(x: r, y: t + tip), control: CGPoint(x: r, y: t + edge + corner))
                p.addLine(to: CGPoint(x: r, y: b - tip))
                p.addQuadCurve(to: CGPoint(x: r - near, y: b - edge), control: CGPoint(x: r, y: b - edge - corner))
                p.addLine(to: CGPoint(x: l + a, y: b - corner / 3))
                p.addQuadCurve(to: CGPoint(x: l, y: b - inset), control: CGPoint(x: l, y: b + corner))
            } else {
                p.move(to: CGPoint(x: l, y: t + left))
                p.addQuadCurve(to: CGPoint(x: l + left, y: t), control: CGPoint(x: l, y: t))
                p.addLine(to: CGPoint(x: r - right, y: t))
                p.addQuadCurve(to: CGPoint(x: r, y: t + right), control: CGPoint(x: r, y: t))
                p.addLine(to: CGPoint(x: r, y: b - right))
                p.addQuadCurve(to: CGPoint(x: r - right, y: b), control: CGPoint(x: r, y: b))
                p.addLine(to: CGPoint(x: l + left, y: b))
                p.addQuadCurve(to: CGPoint(x: l, y: b - left), control: CGPoint(x: l, y: b))
            }
            p.closeSubpath()
        }
    }

    static func smooth(_ time: CGFloat, _ start: CGFloat, _ end: CGFloat) -> CGFloat {
        let t = min(1, max(0, (time - start) / (end - start)))
        return t * t * (3 - 2 * t)
    }

    private static func ease(_ time: CGFloat, _ start: CGFloat, _ end: CGFloat) -> CGFloat {
        guard time > start else { return 0 }
        guard time < end else { return 1 }
        let x = (time - start) / (end - start)
        var lo: CGFloat = 0, hi: CGFloat = 1
        for _ in 0..<13 {
            let v = (lo + hi) / 2, u = 1 - v
            let midpoint = 3 * u * v * (0.3 * u + 0.22 * v) + v * v * v
            if midpoint < x { lo = v } else { hi = v }
        }
        return smooth((lo + hi) / 2, 0, 1)
    }

    private static func mix(_ a: CGFloat, _ b: CGFloat, _ t: CGFloat) -> CGFloat { a + (b - a) * t }
}
