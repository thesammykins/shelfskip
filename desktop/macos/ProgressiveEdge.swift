import SwiftUI

// SwiftUI materials sample the backdrop, including the separate video layer.
// macOS owns the kernel radius; vary its coverage over the 36-point strip.
struct ProgressiveEdge: View {
    @Environment(\.accessibilityReduceTransparency) private var solid
    let edge: Edge
    var video = false

    private static let ramp = Gradient(colors: (0...12).map { step in
        let t = Double(step) / 12
        return Color.black.opacity(t * t * (3 - 2 * t))
    })

    var body: some View {
        if solid {
            if video { Color.black }
        } else {
            Rectangle().fill(.ultraThinMaterial)
                .overlay { if video { Color.black.opacity(0.68) } }
                .mask {
                    GeometryReader { geo in
                        let w = min(1, 36 / max(1, geo.size.width))
                        let h = min(1, 36 / max(1, geo.size.height))
                        switch edge {
                        case .top: LinearGradient(gradient: Self.ramp, startPoint: .bottom, endPoint: .init(x: 0.5, y: 1 - h))
                        case .bottom: LinearGradient(gradient: Self.ramp, startPoint: .top, endPoint: .init(x: 0.5, y: h))
                        case .leading: LinearGradient(gradient: Self.ramp, startPoint: .trailing, endPoint: .init(x: 1 - w, y: 0.5))
                        case .trailing: LinearGradient(gradient: Self.ramp, startPoint: .leading, endPoint: .init(x: w, y: 0.5))
                        }
                    }
                }
                .accessibilityHidden(true)
        }
    }
}

struct ScrollEdges: ViewModifier {
    var horizontal = false
    var visible: Binding<HorizontalEdge.Set>?
    var header: CGFloat = 0
    @State private var edges: HorizontalEdge.Set = []

    func body(content: Content) -> some View {
        let across = horizontal
        content.onScrollGeometryChange(for: HorizontalEdge.Set.self) { geo in
            var sides: HorizontalEdge.Set = []
            let start = across ? geo.visibleRect.minX : geo.visibleRect.minY
            let end = across ? geo.visibleRect.maxX : geo.visibleRect.maxY
            let size = across ? geo.contentSize.width : geo.contentSize.height
            if start > 1 { sides.insert(.leading) }
            if end + 1 < size { sides.insert(.trailing) }
            return sides
        } action: { _, sides in
            edges = sides
            visible?.wrappedValue = sides
        }
        .overlay {
            GeometryReader { geo in
                let length = min(36, (across ? geo.size.width : geo.size.height) / 2)
                if across {
                    HStack(spacing: 0) {
                        if edges.contains(.leading) { ProgressiveEdge(edge: .leading).frame(width: length) }
                        Spacer(minLength: 0)
                        if edges.contains(.trailing) { ProgressiveEdge(edge: .trailing).frame(width: length) }
                    }
                } else {
                    VStack(spacing: 0) {
                        if edges.contains(.leading) { ProgressiveEdge(edge: .top).frame(height: length) }
                        Spacer(minLength: 0)
                        if edges.contains(.trailing) { ProgressiveEdge(edge: .bottom).frame(height: length) }
                    }.padding(.top, header)
                }
            }.allowsHitTesting(false)
        }
    }
}

struct PanelBackdrop: View {
    @Environment(\.accessibilityReduceTransparency) private var solid
    let radius: CGFloat
    var video = false
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let fill = video ? Color.black : scheme == .dark ? Color(white: 0.14) : .white
        let shape = RoundedRectangle(cornerRadius: radius)
        ZStack {
            if !solid {
                shape.fill(.regularMaterial)
                    .mask {
                        GeometryReader { geo in
                            let depth = min(36, geo.size.width / 2, geo.size.height / 2)
                            shape.inset(by: depth / 2).blur(radius: depth / 3)
                        }
                    }
            }
            shape.fill(fill.opacity(solid ? 1 : 0.83))
        }.allowsHitTesting(false)
    }
}
