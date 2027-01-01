import SwiftUI

extension Font {
    enum Face: String { case regular = "Regular", medium = "Medium", semibold = "SemiBold", bold = "Bold", heavy = "ExtraBold" }
    static func cue(_ size: CGFloat = 14, _ face: Face = .regular) -> Font {
        .custom("ShelfskipCue-" + face.rawValue, size: size)
    }
}

struct CueIcon: View {
    let name: String
    var size: CGFloat = 18

    private static var icons = [String: NSImage]()
    private var image: Image {
        if let saved = Self.icons[name] { return Image(nsImage: saved) }
        if let url = Bundle.main.url(forResource: name, withExtension: "svg", subdirectory: "Cue"),
           let icon = NSImage(contentsOf: url) {
            icon.isTemplate = true
            Self.icons[name] = icon
            return Image(nsImage: icon)
        }
        return Image(systemName: name)
    }

    var body: some View {
        image.renderingMode(.template).resizable().scaledToFit()
            .frame(width: size, height: size).accessibilityHidden(true)
    }
}

struct Tool: View {
    let icon: String
    let label: String
    var size: CGFloat = 18
    /// The label with its shortcut.
    var tip: String?
    var action: () -> Void
    @State private var hovering = false

    init(_ icon: String, _ label: String, size: CGFloat = 18, tip: String? = nil, action: @escaping () -> Void) {
        self.icon = icon
        self.label = label
        self.size = size
        self.tip = tip
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            CueIcon(name: icon, size: size).padding(9)
                .background(.primary.opacity(hovering ? 0.14 : 0), in: Circle()).contentShape(Circle())
        }.buttonStyle(.plain).help(tip ?? label).accessibilityLabel(label).onHover { hovering = $0 }
    }
}

struct Action: View {
    let label: String
    let icon: String?
    let primary: Bool
    let action: () -> Void
    @State private var hovering = false

    init(_ label: String, _ icon: String? = nil, primary: Bool = false, action: @escaping () -> Void) {
        self.label = label
        self.icon = icon
        self.primary = primary
        self.action = action
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 7) {
                if let icon { CueIcon(name: icon, size: 17) }
                Text(label).font(.cue(14, .semibold)).lineLimit(1)
            }.padding(.horizontal, 16).frame(height: 38)
                .foregroundStyle(primary ? Color.black : Color.primary)
                .background(primary ? Color.white : Color.primary.opacity(hovering ? 0.22 : 0.13), in: Capsule())
                .contentShape(Capsule())
        }.buttonStyle(.plain).onHover { hovering = $0 }
    }
}

struct Placeholder: View {
    var body: some View { RoundedRectangle(cornerRadius: 8).fill(.primary.opacity(0.09)).accessibilityHidden(true) }
}
