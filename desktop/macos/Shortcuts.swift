import SwiftUI

/// One action from the shared list, with this Mac's keys for it. Rust owns the list.
struct Shortcut: Decodable, Identifiable {
    enum Place: String, Decodable, CaseIterable {
        case everywhere, browsing, player
        var name: String {
            switch self {
            case .everywhere: "Everywhere"
            case .browsing: "Browsing"
            case .player: "Player"
            }
        }
    }
    enum Kind: String, Decodable { case press, repeats = "repeat", hold }
    struct Key: Decodable { let key, label: String }

    let id, name, words: String
    let place: Place
    let kind: Kind
    let unavailableIn: [String]
    let keys: [Key]
    let changed: Bool

    /// Every key, as people read it.
    var label: String {
        keys.isEmpty ? "Not set" : (kind == .hold ? "Hold " : "") + keys.map(\.label).joined(separator: ", ")
    }
    var hint: String { keys.first.map { (kind == .hold ? "Hold " : "") + $0.label } ?? "" }
    func works(whilePlaying playing: Bool) -> Bool { place == .everywhere || place == (playing ? .player : .browsing) }

    /// The first key a menu can show. A plain letter there would swallow typing.
    var menuKey: (character: String, modifiers: NSEvent.ModifierFlags)? {
        for key in keys {
            let (name, flags) = KeyName.split(key.key)
            let function = name.count > 1 && name.hasPrefix("F") ? Int(name.dropFirst()) : nil
            guard function != nil || !flags.intersection([.command, .control, .option]).isEmpty else { continue }
            if let function { return (String(UnicodeScalar(UInt16(NSF1FunctionKey + function - 1))!), flags) }
            if let scalar = KeyName.menu[name] { return (String(UnicodeScalar(UInt16(scalar))!), flags) }
            if name.count == 1 { return (name.lowercased(), flags) }
        }
        return nil
    }
}

/// Names keys the way the shared list does, such as `Shift+PageUp`, `Cmd+K` or `?`.
enum KeyName {
    private static let modifiers: [(String, NSEvent.ModifierFlags)] =
        [("Ctrl+", .control), ("Alt+", .option), ("Shift+", .shift), ("Cmd+", .command)]
    private static let codes: [UInt16: String] = [
        123: "Left", 124: "Right", 125: "Down", 126: "Up", 116: "PageUp", 121: "PageDown", 115: "Home", 119: "End",
        49: "Space", 51: "Backspace", 117: "Delete", 114: "Insert", 36: "Enter", 76: "Enter", 48: "Tab", 53: "Escape",
        122: "F1", 120: "F2", 99: "F3", 118: "F4", 96: "F5", 97: "F6", 98: "F7", 100: "F8", 101: "F9", 109: "F10",
        103: "F11", 111: "F12", 105: "F13", 107: "F14", 113: "F15", 106: "F16", 64: "F17", 79: "F18", 80: "F19", 90: "F20"
    ]
    static let menu: [String: Int] = [
        "Left": NSLeftArrowFunctionKey, "Right": NSRightArrowFunctionKey, "Up": NSUpArrowFunctionKey,
        "Down": NSDownArrowFunctionKey, "PageUp": NSPageUpFunctionKey, "PageDown": NSPageDownFunctionKey,
        "Home": NSHomeFunctionKey, "End": NSEndFunctionKey, "Space": 0x20, "Backspace": 0x08, "Enter": 0x0D,
        "Delete": NSDeleteFunctionKey
    ]

    static func of(_ event: NSEvent) -> String? {
        var held = event.modifierFlags
        let name: String
        if let named = codes[event.keyCode] { name = named }
        else {
            guard let typed = event.charactersIgnoringModifiers?.uppercased(), typed.count == 1, let character = typed.first else { return nil }
            name = typed
            // A symbol already says whether Shift was down.
            if !character.isLetter { held.remove(.shift) }
        }
        return modifiers.filter { held.contains($0.1) }.map(\.0).joined() + name
    }

    static func split(_ key: String) -> (name: String, flags: NSEvent.ModifierFlags) {
        var name = key[...]
        var flags: NSEvent.ModifierFlags = []
        while let (text, flag) = modifiers.first(where: { name.hasPrefix($0.0) }) {
            name = name.dropFirst(text.count)
            flags.insert(flag)
        }
        return (String(name), flags)
    }
}

/// Another action already uses the key someone chose.
struct ShortcutClash {
    let id: String
    let question: String
    let request: Message
}

extension Host {
    func shortcut(_ id: String) -> Shortcut? { shortcuts.first { $0.id == id } }

    func shortcut(for event: NSEvent, playing: Bool) -> Shortcut? {
        guard let key = KeyName.of(event) else { return nil }
        return shortcuts.first { $0.works(whilePlaying: playing) && $0.keys.contains { $0.key == key } }
    }

    /// A control's name with its key, for a tooltip.
    func tip(_ name: String, _ id: String) -> String {
        guard let hint = shortcut(id)?.hint, !hint.isEmpty else { return name }
        return "\(name) (\(hint))"
    }

    func startCapture(_ id: String?) {
        capturing = id
        refusal = nil
        clash = nil
    }

    /// Takes the next key for the action being changed. False lets Tab leave.
    func capture(_ event: NSEvent) -> Bool {
        guard let id = capturing else { return false }
        if event.keyCode == 48 { startCapture(nil); return false }
        if event.keyCode == 53 { startCapture(nil); return true }
        if !event.isARepeat, let key = KeyName.of(event) {
            refusal = nil
            send("set_shortcut", ["id": id, "key": key])
        }
        return true
    }

    func receiveClash(_ m: Message) throws {
        struct Action: Decodable { let id, name: String }
        guard let request = m["request"] as? Message, let id = request["id"] as? String else { throw CocoaError(.coderInvalidValue) }
        let with: [Action] = try decode(m["with"])
        let names = with.map(\.name).formatted(.list(type: .and))
        let key = request["key"] as? String
        let label = with.lazy.compactMap { self.shortcut($0.id)?.keys.first { $0.key == key }?.label }.first
        startCapture(nil)
        clash = ShortcutClash(id: id, question: label.map { "\($0) is already \(names). Move it here?" }
            ?? "\(names) uses that key now. Move it here?", request: request)
    }

    func moveClash() {
        guard let clash, let action = clash.request["action"] as? String else { return }
        self.clash = nil
        send(action, clash.request.merging(["move": true]) { _, new in new })
    }
}

extension EnvironmentValues {
    /// Brings a row into view in the nearest scrolling page.
    @Entry var scroller: ScrollViewProxy? = nil
}

/// Every action and its keys. Choosing a row waits for a new key.
struct ShortcutEditor: View {
    @Environment(Host.self) private var host
    @Environment(\.scroller) private var scroller

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            ForEach(Shortcut.Place.allCases, id: \.self) { place in
                VStack(alignment: .leading, spacing: 2) {
                    Text(place.name).font(.cue(13, .semibold)).foregroundStyle(.secondary).padding(.leading, 10).padding(.bottom, 4)
                        .accessibilityAddTraits(.isHeader)
                    ForEach(host.shortcuts.filter { $0.place == place }) { row($0) }
                }
            }
            if host.shortcuts.contains(where: \.changed) {
                Action("Reset all") { host.startCapture(nil); host.send("reset_shortcut") }
            }
        }
        .onChange(of: host.capturing, initial: true) {
            guard let id = host.capturing, let scroller else { return }
            // Opening from the palette lays out this page first.
            Task { scroller.scrollTo("shortcut:" + id, anchor: .center) }
        }
        .onDisappear { host.startCapture(nil) }
    }

    @ViewBuilder private func row(_ shortcut: Shortcut) -> some View {
        let waiting = host.capturing == shortcut.id
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 4) {
                Button { host.startCapture(waiting ? nil : shortcut.id) } label: {
                    HStack(spacing: 12) {
                        Text(shortcut.name).multilineTextAlignment(.leading)
                        Spacer(minLength: 0)
                        Text(waiting ? shortcut.kind == .hold ? "Press a key to hold" : "Press new keys" : shortcut.label)
                            .opacity(waiting ? 1 : 0.7).multilineTextAlignment(.trailing)
                    }.padding(.horizontal, 10).frame(minHeight: 34)
                        .background(waiting ? Color.blue.opacity(0.35) : .clear, in: RoundedRectangle(cornerRadius: 9))
                        .contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityHint("Changes this shortcut")
                if shortcut.changed {
                    Tool("undo", "Reset " + shortcut.name, size: 15) {
                        host.startCapture(nil)
                        host.send("reset_shortcut", ["id": shortcut.id])
                    }
                }
            }
            if let refusal = host.refusal, waiting { Text(refusal).foregroundStyle(.red).padding(.leading, 10).padding(.bottom, 6) }
            if let clash = host.clash, clash.id == shortcut.id {
                VStack(alignment: .leading, spacing: 8) {
                    Text(clash.question)
                    HStack {
                        Action("Move it") { host.moveClash() }
                        Action("Cancel") { host.clash = nil }
                    }
                }.padding(.leading, 10).padding(.bottom, 8)
            }
        }.id("shortcut:" + shortcut.id)
    }
}
