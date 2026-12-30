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
        guard let path = m["path"] as? String, m["id"] as? String == key.id,
              m["wide"] as? Bool == key.wide else {
            pending[id] = nil
            frame.missing = true
            frame.request = nil
            frame.loadedAt = generation
            return
        }
        Task { [weak self] in
            let image = await Task.detached(priority: .userInitiated) { () -> CGImage? in
                let url = URL(fileURLWithPath: path)
                guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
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

struct Picture: View {
    @Environment(Viewer.self) private var viewer
    @Environment(\.displayScale) private var scale
    @Environment(\.accessibilityReduceMotion) private var reduced
    let id: String
    var wide = false
    var revision: String?
    var body: some View {
        Rectangle().fill(.primary.opacity(0.09)).overlay {
            GeometryReader { geo in
                let key = Artwork.Key(id: id, wide: wide, revision: revision, size: geo.size, scale: scale)
                ArtSlot(key: key, frame: viewer.artwork.frame(key)).id(id)
                    .frame(width: geo.size.width, height: geo.size.height)
                    .transition(.opacity)
                    .animation(reduced ? nil : .easeInOut(duration: 0.25), value: id)
            }
        }.clipped().accessibilityHidden(true)
    }
}

private struct ArtSlot: View {
    @Environment(Viewer.self) private var viewer
    @Environment(\.accessibilityReduceMotion) private var reduced
    let key: Artwork.Key
    let frame: Artwork.Frame
    @State private var previous: CGImage?

    var body: some View {
        let image = frame.image ?? previous
        ZStack {
            if let image {
                Image(decorative: image, scale: 1).resizable().scaledToFill()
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
