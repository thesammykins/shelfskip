import SwiftUI
import ImageIO

@MainActor @Observable final class Artwork {
    struct Key: Hashable {
        let id: String
        let wide: Bool
        let revision: String?
        let width, height: Int
        var name: NSString { "\(id.count):\(id):\(wide):\(width)x\(height):\(revision ?? "")" as NSString }

        init(id: String, wide: Bool, revision: String? = nil, size: CGSize, scale: CGFloat) {
            self.id = id
            self.wide = wide
            self.revision = revision
            width = Int(ceil(max(1, size.width * scale)))
            height = Int(ceil(max(1, size.height * scale)))
        }
    }

    @Observable final class Frame {
        var image: CGImage?
        var missing = false
        var request: Int?
        var loadedAt: Int?
        var settled: Bool { image != nil || missing }
    }

    private unowned let host: Host
    // Each connected viewer owns a fresh Artwork, including during a Home switch.
    private let cache = NSCache<NSString, Frame>()
    @ObservationIgnored private var pending = [Int: (Key, Frame)]()
    private(set) var generation = 0

    init(_ host: Host) {
        self.host = host
        cache.totalCostLimit = 128 << 20
        cache.countLimit = 160
    }

    func frame(_ key: Key) -> Frame {
        if let existing = cache.object(forKey: key.name) { return existing }
        let frame = Frame()
        cache.setObject(frame, forKey: key.name)
        return frame
    }

    func fetch(_ key: Key, into frame: Frame) {
        guard let viewer = host.viewer, viewer.artwork === self, !viewer.catalog.accessDenied,
              frame.request == nil, frame.loadedAt != generation else { return }
        if let image = frame.image, image.width >= key.width, image.height >= key.height { return }
        let id = host.serial()
        frame.request = id
        pending[id] = (key, frame)
        host.send("art", ["id": key.id, "wide": key.wide, "request": id, "width": key.width, "height": key.height])
    }

    func invalidateRequests() {
        for (_, frame) in pending.values { frame.request = nil }
        pending.removeAll()
        generation += 1
    }

    func receive(_ m: Message) {
        guard let id = m["request"] as? Int, let (key, frame) = pending[id] else { return }
        let matches = m["id"] as? String == key.id && m["wide"] as? Bool == key.wide
        let path = m["path"] as? String
        let inline = m["inline"] as? String
        guard matches, path != nil || inline != nil else {
            pending[id] = nil
            frame.missing = true
            frame.request = nil
            // Keep the placeholder; let the next appearance task try again. Don't reschedule it here.
            let retryable = matches && (m["retryable"] as? Bool == true)
            frame.loadedAt = retryable ? nil : generation
            return
        }
        Task { [weak self] in
            let image = await Task.detached(priority: .userInitiated) { () -> CGImage? in
                let source: CGImageSource?
                if let path {
                    source = CGImageSourceCreateWithURL(URL(fileURLWithPath: path) as CFURL, nil)
                } else if let inline, let data = Data(base64Encoded: inline) {
                    source = CGImageSourceCreateWithData(data as CFData, nil)
                } else { return nil }
                guard let source,
                      let metadata = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                      let w = metadata[kCGImagePropertyPixelWidth] as? Int, w > 0,
                      let h = metadata[kCGImagePropertyPixelHeight] as? Int, h > 0 else { return nil }
                let crop = max(Double(key.width) / Double(w), Double(key.height) / Double(h))
                let zoom = Double(w) * crop < 1280 ? 1.1 : 1
                let extent = min(5760, ceil(Double(max(w, h)) * min(1, crop * zoom)))
                let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                    kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
                    kCGImageSourceThumbnailMaxPixelSize: Int(extent)]
                return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
            }.value
            guard let self, host.viewer?.artwork === self, pending.removeValue(forKey: id) != nil, frame.request == id else { return }
            frame.request = nil
            frame.loadedAt = generation
            frame.missing = image == nil
            if let image {
                frame.image = image
                cache.setObject(frame, forKey: key.name, cost: image.bytesPerRow * image.height)
            }
        }
    }
}

struct OpeningPicture {
    struct ID: Equatable {
        let slot: UUID
        let art: String
        let revision: String?
    }

    let id: ID
    let bounds: Anchor<CGRect>
    let frame: Artwork.Frame
    let tile: Bool
}

enum OpeningPictures: PreferenceKey {
    static var defaultValue: [OpeningPicture] { [] }

    static func reduce(value: inout [OpeningPicture], nextValue: () -> [OpeningPicture]) {
        value.append(contentsOf: nextValue())
    }
}

extension EnvironmentValues {
    @Entry var openingHome = false
}

private struct OpeningPictureAnchor: ViewModifier {
    @State private var slot = UUID()
    let key: Artwork.Key?
    let frame: Artwork.Frame?
    let tile: Bool
    let active: Bool

    func body(content: Content) -> some View {
        let id = active ? key.map { OpeningPicture.ID(slot: slot, art: $0.id, revision: $0.revision) } : nil
        return content.anchorPreference(key: OpeningPictures.self, value: .bounds) { [frame, tile] bounds in
            guard let id, let frame else { return [] }
            return [OpeningPicture(id: id, bounds: bounds, frame: frame, tile: tile)]
        }
    }
}

extension View {
    @MainActor func openingPicture(_ key: Artwork.Key?, _ frame: Artwork.Frame?, tile: Bool = false, active: Bool) -> some View {
        modifier(OpeningPictureAnchor(key: key, frame: frame, tile: tile, active: active))
    }
}

struct Picture: View {
    @Environment(Viewer.self) private var viewer
    @Environment(\.displayScale) private var scale
    @Environment(\.accessibilityReduceMotion) private var reduced
    @Environment(\.openingHome) private var openingHome
    let id: String
    var wide = false
    var revision: String?
    var openingTile: Bool? = nil
    var topAligned = false
    var body: some View {
        Rectangle().fill(.primary.opacity(0.09)).overlay {
            GeometryReader { geo in
                let key = Artwork.Key(id: id, wide: wide, revision: revision, size: geo.size, scale: scale)
                let frame = viewer.artwork.frame(key)
                ArtSlot(key: key, frame: frame, size: geo.size, topAligned: topAligned).id(id)
                    .frame(width: geo.size.width, height: geo.size.height)
                    .transition(.opacity)
                    .animation(reduced ? nil : .easeInOut(duration: 0.25), value: id)
                    .openingPicture(key, frame, tile: openingTile == true,
                                    active: openingTile != nil && openingHome && viewer.opening != nil)
            }
        }.clipped().accessibilityHidden(true)
    }
}

private struct ArtSlot: View {
    @Environment(Viewer.self) private var viewer
    @Environment(\.accessibilityReduceMotion) private var reduced
    let key: Artwork.Key
    let frame: Artwork.Frame
    let size: CGSize
    let topAligned: Bool
    @State private var previous: CGImage?

    var body: some View {
        let image = frame.image ?? previous
        ZStack {
            if let image {
                Image(decorative: image, scale: 1).resizable().scaledToFill()
                    .frame(width: size.width, height: size.height, alignment: topAligned ? .top : .center)
                    .id(ObjectIdentifier(image)).transition(.opacity)
            } else if frame.missing {
                CueIcon(name: key.wide ? "wide" : "poster", size: 30).foregroundStyle(.secondary).transition(.opacity)
            }
        }
        .animation(reduced ? nil : .easeInOut(duration: 0.32), value: image.map(ObjectIdentifier.init))
        .animation(reduced ? nil : .easeInOut(duration: 0.32), value: frame.missing)
        .onChange(of: frame.image.map(ObjectIdentifier.init), initial: true) { if let image = frame.image { previous = image } }
        .task(id: "\(viewer.artwork.generation):\(key.name)") {
            // During live resize keep the last good crop until the replacement decodes.
            if previous != nil, frame.image == nil {
                do { try await Task.sleep(for: .milliseconds(110)) } catch { return }
            }
            viewer.artwork.fetch(key, into: frame)
        }
    }
}
