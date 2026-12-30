import SwiftUI

struct Guide: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    private enum Tab { case guide, now, scheduled }
    @State private var tab = Tab.guide
    @State private var cancel: Int?
    @State private var preview = 0
    @Environment(\.accessibilityReduceMotion) private var reduced

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            let header = layout.phone ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())
            header {
                Text("Live TV").font(.cue(30, .bold))
                if !layout.phone { Spacer() }
                Picker("Live TV", selection: Binding(get: { tab }, set: { selection in
                    tab = selection
                    if selection == .scheduled { host.send("bookings") }
                })) {
                    Text("Guide").tag(Tab.guide)
                    Text("On now").tag(Tab.now)
                    if viewer.jellyfin { Text("Scheduled").tag(Tab.scheduled) }
                }.labelsHidden().pickerStyle(.segmented).controlSize(.large).frame(maxWidth: 335)
            }
            if tab == .scheduled { schedule(viewer.bookings) }
            else if let channels = viewer.channels {
                if channels.isEmpty { EmptyState(title: "No channels available", icon: "live-tv") }
                else if tab == .now {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 228), spacing: 12)], spacing: 12) {
                        ForEach(channels.indices, id: \.self) { i in
                            station(channels[i], index: i, shows: viewer.previews[i])
                        }
                    }
                }
                else {
                    ScrollView(.horizontal) {
                        LazyHStack(spacing: 9) {
                            ForEach(channels.indices, id: \.self) { i in
                                let channel = channels[i]
                                Button { viewer.selectChannel(i); preview = 0 } label: {
                                    Text((channel.number + "  " + channel.name).trimmingCharacters(in: .whitespaces))
                                        .font(.cue(15, .medium)).padding(.horizontal, 14).frame(height: 38)
                                        .background(.blue.opacity(viewer.channel == i ? 0.3 : 0), in: Capsule())
                                }.buttonStyle(.plain)
                            }
                        }
                    }.modifier(ShelfEdges())
                    if channels.indices.contains(viewer.channel) {
                        let current = viewer.programmes.flatMap { $0.indices.contains(preview) ? $0[preview] : nil }
                        VStack(alignment: .leading, spacing: 15) {
                            if viewer.programmes == nil {
                                Placeholder().frame(maxWidth: 290).frame(height: 32)
                                Placeholder().frame(width: 125, height: 17)
                            } else {
                                Text(current?.title ?? channels[viewer.channel].name).font(.cue(28, .bold)).lineLimit(2)
                                if let current { Text(times(current)) }
                            }
                            Action("Watch live", "play", primary: true) { host.send("tune", ["index": viewer.channel]) }
                        }.padding(22).frame(maxWidth: .infinity, minHeight: 200, alignment: .leading)
                            .background(.blue.opacity(0.16), in: RoundedRectangle(cornerRadius: 17))
                    }
                    schedule(viewer.programmes)
                }
            } else { Placeholder().frame(height: 38); Placeholder().frame(height: 200); schedule(nil) }
        }
        .padding(.horizontal, layout.inset)
        .animation(reduced ? nil : .easeInOut(duration: 0.28), value: viewer.channels != nil)
        .animation(reduced ? nil : .easeInOut(duration: 0.28), value: viewer.programmes != nil)
        .animation(reduced ? nil : .easeInOut(duration: 0.28), value: viewer.bookings != nil)
    }

    private func station(_ channel: Channel, index: Int, shows: [Programme]?) -> some View {
        Button {
            viewer.selectChannel(index)
            preview = 0
            tab = .guide
        } label: {
            VStack(alignment: .leading, spacing: 10) {
                Text((channel.number + "  " + channel.name).trimmingCharacters(in: .whitespaces)).font(.cue(14, .semibold))
                if let shows {
                    let now = Date().timeIntervalSince1970
                    if let live = shows.first(where: { $0.start <= now && now < $0.end }) {
                        Text(live.title).font(.cue(19, .bold))
                        Text(times(live)).foregroundStyle(.secondary)
                    } else { Text("No guide information").foregroundStyle(.secondary) }
                } else {
                    Placeholder().frame(height: 21)
                    Placeholder().frame(width: 115, height: 16)
                }
            }.lineLimit(1).padding(16).frame(maxWidth: .infinity, minHeight: 120, alignment: .leading)
                .background(.blue.opacity(0.14), in: RoundedRectangle(cornerRadius: 16))
                .contentShape(Rectangle())
        }.buttonStyle(.plain).onAppear { viewer.previewChannel(index) }
            .animation(reduced ? nil : .easeInOut(duration: 0.28), value: shows != nil)
    }

    private func times(_ p: Programme) -> String {
        let start = Date(timeIntervalSince1970: p.start).formatted(date: .omitted, time: .shortened)
        return start + " – " + Date(timeIntervalSince1970: p.end).formatted(date: .omitted, time: .shortened)
    }

    @ViewBuilder private func schedule(_ rows: [Programme]?) -> some View {
        let booked = tab == .scheduled
        if let rows {
            if rows.isEmpty { Text(booked ? "No scheduled recordings" : "No guide information").foregroundStyle(.secondary) }
            ForEach(rows.indices, id: \.self) { i in
                let show = rows[i]
                HStack {
                    Button { preview = i } label: {
                        VStack(alignment: .leading, spacing: 5) {
                            Text(show.title).font(.cue(16, .semibold))
                            Text(times(show)).foregroundStyle(.secondary)
                        }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).allowsHitTesting(!booked)
                    if booked {
                        Button("Cancel recording") { cancel = i }
                    } else if viewer.jellyfin {
                        Button("Record") { host.send("record", ["index": i]); tab = .scheduled }
                    }
                }.frame(minHeight: 49)
            }.confirmationDialog("Cancel recording?", isPresented: Binding(get: { cancel != nil }, set: { if !$0 { cancel = nil } }), presenting: cancel) { index in
                Button("Cancel recording", role: .destructive) { host.send("cancel_booking", ["index": index]) }
            }
        } else {
            ForEach(0..<5, id: \.self) { _ in Placeholder().frame(height: 49) }
        }
    }
}
