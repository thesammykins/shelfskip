import SwiftUI

struct HomePosterSize: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    var preview: Binding<Double>? = nil
    @State private var width = 148.0
    @State private var editing = false

    private func save(_ value: Double, scope: String) {
        guard viewer.catalog.shelves?.scope == scope else { return }
        host.send("home_poster_width", ["scope": scope, "width": Int(value)])
    }

    var body: some View {
        if let shelves = viewer.catalog.shelves {
            Slider(value: Binding(get: { width }, set: { value in
                width = value
                preview?.wrappedValue = value
                if !editing { save(value, scope: shelves.scope) }
            }), in: 108...204, step: 4, onEditingChanged: { active in
                editing = active
                if !active { save(width, scope: shelves.scope) }
            })
            .frame(width: 132)
            .accessibilityLabel("Poster size")
            .help("Poster size")
            .onChange(of: shelves.scope, initial: true) { width = Double(shelves.posterWidth ?? 148) }
            .onChange(of: shelves.posterWidth) { if !editing { width = Double(shelves.posterWidth ?? 148) } }
        }
    }
}

struct HomeShelfSettings: View {
    @Environment(Viewer.self) private var viewer
    @FocusState private var focused: String?
    @State private var expanded: String?

    private struct Drag: Codable {
        let scope: String
        let expected: [String]
        let from: Int
    }

    var body: some View {
        let catalog = viewer.catalog
        VStack(alignment: .leading, spacing: 6) {
            if let shelves = catalog.shelves {
                let expected = shelves.rows.map(\.id)
                ForEach(shelves.rows) { row in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Button {} label: { Image(systemName: "line.3.horizontal") }
                                .focused($focused, equals: row.id)
                                .help("Move \(row.title) (Option–Up or Option–Down)")
                                .accessibilityLabel("Move \(row.title)")
                                .onKeyPress(keys: [.upArrow, .downArrow]) { press in
                                    guard press.modifiers.contains(.option) else { return .ignored }
                                    catalog.editShelves("home_shelf_move", fields: ["id": row.id, "direction": press.key == .upArrow ? "up" : "down"])
                                    return .handled
                                }
                                .draggable(String(decoding: (try? JSONEncoder().encode(Drag(scope: shelves.scope, expected: expected, from: expected.firstIndex(of: row.id) ?? 0))) ?? Data(), as: UTF8.self))
                            Button {
                                if row.id != "live.channels" { expanded = expanded == row.id ? nil : row.id }
                            } label: {
                                Text(row.title).frame(maxWidth: .infinity, alignment: .leading)
                            }.buttonStyle(.plain)
                                .accessibilityAddTraits(expanded == row.id ? .isSelected : [])
                            Toggle("Show \(row.title)", isOn: Binding(get: { row.visible }, set: { visible in
                                catalog.editShelves("home_shelf_visibility", fields: ["id": row.id, "visible": visible])
                            })).toggleStyle(.checkbox).labelsHidden()
                        }
                        .contentShape(Rectangle())
                        .dropDestination(for: String.self) { items, _ in
                            guard let item = items.first, let drag = try? JSONDecoder().decode(Drag.self, from: Data(item.utf8)),
                                  drag.scope == shelves.scope, drag.expected == expected,
                                  expected.indices.contains(drag.from), let target = expected.firstIndex(of: row.id), target != drag.from,
                                  !catalog.editingShelves else { return false }
                            var order = expected
                            let moved = order.remove(at: drag.from)
                            order.insert(moved, at: target)
                            catalog.editShelves("home_shelf_reorder", fields: ["expected": expected, "order": order])
                            return true
                        }
                        if expanded == row.id, row.id != "live.channels" { options(row, catalog: catalog) }
                    }
                }
                if shelves.canUndo || shelves.canReset {
                    Button(shelves.canUndo ? "Undo reset" : "Reset Home shelves") {
                        catalog.editShelves(shelves.canUndo ? "undo_home_shelf_reset" : "reset_home_shelves")
                    }
                }
                if shelves.rows.isEmpty { Text("No Home shelves available").foregroundStyle(.secondary) }
            } else if catalog.refreshing {
                Placeholder().frame(height: 28)
            } else {
                Text("No Home shelves available").foregroundStyle(.secondary)
            }
        }
    }

    private func options(_ row: HomeShelves.Row, catalog: Catalog) -> some View {
        HStack {
            Picker("Card shape", selection: Binding(get: { row.wide }, set: { wide in
                catalog.editShelves("home_shelf_style", fields: ["id": row.id, "wide": wide])
            })) { Text("Wide").tag(true); Text("Posters").tag(false) }
            Picker("Title count", selection: Binding(get: { row.limit ?? 0 }, set: { limit in
                let value: Any = limit == 0 ? NSNull() : limit
                catalog.editShelves("home_shelf_limit", fields: ["id": row.id, "limit": value])
            })) {
                if row.sort == nil && row.pinnedView != true { Text("All").tag(0) }
                ForEach([5, 10, 15, 20], id: \.self) { Text("\($0)").tag($0) }
            }
            if let sort = row.sort {
                Picker("Order", selection: Binding(get: { sort }, set: { value in
                    catalog.editShelves("home_shelf_sort", fields: ["id": row.id, "sort": value])
                })) {
                    Text("Recently added").tag("added")
                    Text("Recently released").tag("released")
                    Text("Unwatched").tag("unwatched")
                    Text("A–Z").tag("title")
                }
            }
            if row.pinnedView == true {
                Button("Unpin from Home") { catalog.editShelves("unpin_home_view", fields: ["id": row.id]) }
            }
        }.labelsHidden().pickerStyle(.menu).controlSize(.small)
    }
}
