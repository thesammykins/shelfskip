import SwiftUI

struct Guide: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    private enum Tab { case guide, now, tonight, tomorrow, scheduled }
    @State private var tab = Tab.guide
    @State private var cancel: Int?
    @State private var deleting: SavedRecording?
    /// The programme whose details are open.
    @State private var opened: Int?
    @State private var pending: PendingProgramme?
    @Environment(\.accessibilityReduceMotion) private var reduced

    private struct PendingProgramme {
        let channel: Int
        let period: GuidePeriod
        let generation: Int
        let show: Programme
    }
    private let channelWidth: CGFloat = 145
    private let rowHeight: CGFloat = 68
    private let rulerHeight: CGFloat = 32
    private let pointsPerSecond: CGFloat = 108 / 1800

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            let header = layout.phone ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())
            header {
                Text("Live TV").font(.cue(30, .bold))
                if !layout.phone { Spacer() }
                Picker("Live TV", selection: Binding(get: { tab }, set: { selection in
                    close()
                    tab = selection
                    if selection == .scheduled { viewer.loadBookings() }
                    else { selectDay(selection) }
                })) {
                    Text("Guide").tag(Tab.guide)
                    Text("On now").tag(Tab.now)
                    if Calendar.current.component(.hour, from: Date()) < 20 || tab == .tonight {
                        Text("Tonight").tag(Tab.tonight)
                    }
                    Text("Tomorrow").tag(Tab.tomorrow)
                    Text("Scheduled").tag(Tab.scheduled)
                }.labelsHidden().pickerStyle(.segmented).controlSize(.large).frame(maxWidth: 422)
            }
            if tab == .scheduled { scheduled }
            else if let channels = viewer.channels {
                if channels.isEmpty { EmptyState(title: "No channels available", icon: "live-tv") }
                else if tab == .now {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 228), spacing: 12)], spacing: 12) {
                        ForEach(channels.indices, id: \.self) { i in
                            station(channels[i], index: i, shows: viewer.preview(for: i, period: .today))
                        }
                    }
                }
                else {
                    if channels.indices.contains(viewer.channel) {
                        let now = Date().timeIntervalSince1970
                        let current = viewer.guidePeriod == .today
                            ? viewer.programmes?.first { $0.start <= now && now < $0.end }
                            : viewer.programmes?.first
                        VStack(alignment: .leading, spacing: 15) {
                            if viewer.programmes == nil {
                                Placeholder().frame(maxWidth: 290).frame(height: 32)
                                Placeholder().frame(width: 125, height: 17)
                            } else {
                                Text(current?.title ?? channels[viewer.channel].name).font(.cue(28, .bold)).lineLimit(2)
                                if let current { Text(times(current)) }
                            }
                            if tab == .guide {
                                Action("Watch live", "play", primary: true) { host.send("tune", ["index": viewer.channel]) }
                            }
                        }.padding(22).frame(maxWidth: .infinity, minHeight: 200, alignment: .leading)
                            .background(.blue.opacity(0.16), in: RoundedRectangle(cornerRadius: 17))
                            .background {
                                if let id = current?.art { GuideArtwork(id: id).id(id) }
                            }
                            .clipShape(RoundedRectangle(cornerRadius: 17))
                    }
                    let window = viewer.guidePeriod.rawValue
                    if viewer.guideWindows.indices.contains(window) {
                        grid(channels, window: viewer.guideWindows[window]).id(window)
                    } else { waiting }
                }
            } else { Placeholder().frame(height: 38); Placeholder().frame(height: 200); waiting }
        }
        .padding(.horizontal, layout.inset)
        .onAppear { selectDay(tab) }
        .onChange(of: viewer.guideRevision) { resolvePending() }
        .onChange(of: viewer.recorded) { opened = nil; tab = .scheduled }
        .onChange(of: overlapping) { if overlapping { opened = nil } }
        .confirmationDialog(promptTitle, isPresented: Binding(get: { overlapping }, set: { if !$0 && overlapping { viewer.recording = nil } }),
                            titleVisibility: .visible) {
            if case .conflict(let conflict) = viewer.recording {
                if conflict.replaceable, let other = conflict.items.first {
                    Button("Record \(programme(conflict.index)) instead") { viewer.record(conflict.index, series: conflict.series, replace: true) }
                    Button("Keep \(other.title)", role: .cancel) {}
                } else {
                    Button("See scheduled") { tab = .scheduled; viewer.loadBookings() }
                    Button("Back", role: .cancel) {}
                }
            }
        } message: {
            if case .conflict(let conflict) = viewer.recording {
                Text("\(programme(conflict.index)) overlaps \(conflict.items.map(\.title).formatted(.list(type: .and))).")
            }
        }
        .animation(reduced ? nil : .easeInOut(duration: 0.28), value: viewer.channels != nil)
        .animation(reduced ? nil : .easeInOut(duration: 0.28), value: viewer.programmes != nil)
        .animation(reduced ? nil : .easeInOut(duration: 0.28), value: viewer.bookings != nil)
    }

    private func selectDay(_ tab: Tab) {
        let period: GuidePeriod = tab == .tonight ? .tonight : tab == .tomorrow ? .tomorrow : .today
        guard viewer.guidePeriod != period else { return }
        close()
        viewer.guidePeriod = period
        if viewer.channels?.indices.contains(viewer.channel) == true { viewer.selectChannel(viewer.channel) }
    }

    private func station(_ channel: Channel, index: Int, shows: [Programme]?) -> some View {
        Button {
            viewer.selectChannel(index)
            opened = nil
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
        }.buttonStyle(.plain).contextMenu { pinAction(channel) }.onAppear { viewer.previewChannel(index) }
            .animation(reduced ? nil : .easeInOut(duration: 0.28), value: shows != nil)
    }

    private func pinAction(_ channel: Channel) -> some View {
        Button(channel.pinned ? "Unpin from Home" : "Pin to Home") {
            host.send("set_channel_pin", ["id": channel.id, "pinned": !channel.pinned])
        }
    }

    private func times(_ p: Programme) -> String {
        let start = Date(timeIntervalSince1970: p.start).formatted(date: .omitted, time: .shortened)
        return start + " – " + Date(timeIntervalSince1970: p.end).formatted(date: .omitted, time: .shortened)
    }

    private var overlapping: Bool { if case .conflict = viewer.recording { true } else { false } }
    private var saving: Bool { if case .saving = viewer.recording { true } else { false } }

    private var promptTitle: String {
        guard case .conflict(let conflict) = viewer.recording else { return "" }
        return conflict.replaceable ? "Which recording should stay?" : "Several recordings overlap"
    }

    private func close() {
        opened = nil
        pending = nil
        switch viewer.recording {
        case .waiting, .choose: viewer.recording = nil
        case .saving, .conflict, nil: break
        }
    }

    private func programme(_ show: Programme, at i: Int) -> some View {
        let now = Date().timeIntervalSince1970
        return VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 5) {
                Text(show.title).font(.cue(19, .bold)).lineLimit(3)
                Text(times(show)).foregroundStyle(.secondary)
            }
            HStack(spacing: 8) {
                if show.start <= now && now < show.end {
                    Action("Watch live", "play") { close(); host.send("tune", ["index": viewer.channel]) }
                }
                switch viewer.recording {
                case .waiting, .saving: ProgressView().controlSize(.small).accessibilityLabel("Checking recording")
                case .choose(let choice) where choice.index == i:
                    if choice.booked { Action("Cancel recording") { viewer.cancelRecording(programme: i) } }
                    if choice.once { Action("Record") { viewer.record(i, series: false) } }
                    if choice.series { Action("Record series") { viewer.record(i, series: true) } }
                case .choose, .conflict, nil: EmptyView()
                }
            }.frame(minHeight: 38)
        }.font(.cue()).padding(20).frame(minWidth: 260, alignment: .leading)
    }

    private func programme(_ i: Int) -> String {
        guard let shows = viewer.programmes, shows.indices.contains(i) else { return "This programme" }
        return shows[i].title
    }

    private func selectProgramme(_ show: Programme, channel: Int) {
        close()
        if channel == viewer.channel, let rows = viewer.programmes,
           let index = matchingIndex(show, in: rows) {
            opened = index
            viewer.checkRecording(index)
        } else {
            pending = PendingProgramme(channel: channel, period: viewer.guidePeriod, generation: viewer.guideGeneration, show: show)
            viewer.selectChannel(channel)
        }
    }

    private func matchingIndex(_ show: Programme, in rows: [Programme]) -> Int? {
        let matches = rows.indices.filter { rows[$0].title == show.title && rows[$0].start == show.start && rows[$0].end == show.end }
        return matches.count == 1 ? matches.first : nil
    }

    private func resolvePending() {
        guard let pending, pending.channel == viewer.channel, pending.period == viewer.guidePeriod,
              let rows = viewer.programmes else { return }
        self.pending = nil
        guard pending.generation == viewer.guideGeneration, let index = matchingIndex(pending.show, in: rows) else {
            host.notice = "Programme changed. Select it again."
            return
        }
        opened = index
        viewer.checkRecording(index)
    }

    private func grid(_ channels: [Channel], window: GuideWindow) -> some View {
        let width = CGFloat(max(0, window.end - window.start)) * pointsPerSecond
        return HStack(alignment: .top, spacing: 6) {
            LazyVStack(spacing: 6) {
                Color.clear.frame(height: rulerHeight)
                ForEach(channels.indices, id: \.self) { i in
                    Button {
                        close()
                        if viewer.channel != i { viewer.selectChannel(i) }
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(channels[i].number).foregroundStyle(.secondary)
                            Text(channels[i].name).font(.cue(15, .semibold)).lineLimit(2)
                        }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                            .padding(.horizontal, 12).contentShape(Rectangle())
                    }.buttonStyle(.plain).frame(height: rowHeight)
                        .background(.blue.opacity(viewer.channel == i ? 0.3 : 0.12), in: RoundedRectangle(cornerRadius: 8))
                        .contextMenu { pinAction(channels[i]) }
                }
            }.frame(width: channelWidth)
            ScrollView(.horizontal) {
                LazyVStack(alignment: .leading, spacing: 6) {
                    ZStack(alignment: .topLeading) {
                        ForEach(window.ticks, id: \.self) { tick in
                            Text(Date(timeIntervalSince1970: tick).formatted(date: .omitted, time: .shortened))
                                .font(.cue(13, .medium)).foregroundStyle(.secondary)
                                .offset(x: CGFloat(tick - window.start) * pointsPerSecond)
                        }
                    }.frame(width: width, height: rulerHeight, alignment: .leading)
                    ForEach(channels.indices, id: \.self) { i in
                        track(i, width: width)
                            .task(id: "\(viewer.guideGeneration)-\(viewer.guidePeriod)-\(viewer.channel)") {
                                viewer.previewChannel(i, period: viewer.guidePeriod)
                            }
                    }
                }.overlay(alignment: .topLeading) {
                    TimelineView(.periodic(from: .now, by: 60)) { context in
                        let now = context.date.timeIntervalSince1970
                        if now >= window.start && now < window.end {
                            Rectangle().fill(.red).frame(width: 2)
                                .offset(x: CGFloat(now - window.start) * pointsPerSecond)
                                .allowsHitTesting(false).accessibilityHidden(true)
                        }
                    }
                }
            }.modifier(ScrollEdges(horizontal: true))
        }
    }

    private func track(_ channel: Int, width: CGFloat) -> some View {
        let shows = viewer.preview(for: channel, period: viewer.guidePeriod)
        return ZStack(alignment: .topLeading) {
            if let shows {
                if shows.isEmpty { Text("No guide information").foregroundStyle(.secondary).padding(12) }
                ForEach(shows.indices, id: \.self) { i in
                    let show = shows[i]
                    let duration = show.duration
                    if duration > 0 {
                        Button { selectProgramme(show, channel: channel) } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(show.title).font(.cue(15, .semibold)).lineLimit(1)
                                Text(times(show)).font(.cue(12)).foregroundStyle(.secondary).lineLimit(1)
                            }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
                                .padding(.horizontal, 10).clipped().contentShape(Rectangle())
                        }.buttonStyle(.plain)
                            .frame(width: CGFloat(duration) * pointsPerSecond, height: rowHeight)
                            .background(.blue.opacity(0.14), in: RoundedRectangle(cornerRadius: 8))
                            .overlay(alignment: .topTrailing) {
                                if channel == viewer.channel && viewer.booked.contains(i) {
                                    Circle().fill(.red).frame(width: 8, height: 8).padding(7)
                                        .accessibilityLabel("Set to record")
                                }
                            }
                            .offset(x: CGFloat(show.offset) * pointsPerSecond)
                            .disabled(saving)
                            .help("\(show.title), \(times(show))")
                            .popover(isPresented: Binding(get: { channel == viewer.channel && opened == i }, set: { if !$0 && channel == viewer.channel && opened == i { close() } })) {
                                programme(show, at: i)
                            }
                    }
                }
            } else { Placeholder().frame(width: min(width, 300), height: rowHeight) }
        }.frame(width: width, height: rowHeight, alignment: .leading)
    }

    @ViewBuilder private var scheduled: some View {
        if let rows = viewer.bookings {
            if viewer.savedRecordings != nil { Text("Scheduled").font(.cue(20, .bold)) }
            if rows.isEmpty { Text("No scheduled recordings").foregroundStyle(.secondary) }
            ForEach(rows.indices, id: \.self) { i in
                HStack {
                    row(rows[i].title, details(rows[i]))
                    Button("Cancel recording") { cancel = i }
                }.frame(minHeight: 49)
            }.confirmationDialog(cancelling?.series == true ? "Cancel the series?" : "Cancel the recording?",
                                 isPresented: Binding(get: { cancel != nil }, set: { if !$0 { cancel = nil } }),
                                 titleVisibility: .visible, presenting: cancel) { index in
                Button("Cancel recording", role: .destructive) { host.send("cancel_booking", ["index": index]) }
                Button("Keep", role: .cancel) {}
            } message: { _ in Text(cancelling?.title ?? "") }
                .onChange(of: viewer.bookings) { cancel = nil }
        } else { waiting }
        if let rows = viewer.savedRecordings {
            Text("Recorded").font(.cue(20, .bold))
            if rows.isEmpty { Text("No completed recordings").foregroundStyle(.secondary) }
            ForEach(rows) { item in
                HStack {
                    row(item.title, "")
                    Tool("play", "Play \(item.title)") { host.send("play", ["id": item.id]) }
                    if item.deleteKey != nil { Tool("delete", "Delete \(item.title)") { deleting = item } }
                }.frame(minHeight: 49)
            }
            .alert("Delete recording?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { item in
                Button("Keep", role: .cancel) {}
                if let key = item.deleteKey {
                    Button("Delete", role: .destructive) { host.send("delete_recording", ["id": item.id, "title": item.title, "delete_key": key]) }
                }
            } message: { item in
                Text("This deletes \(item.title) from the server.")
            }
        }
    }

    private var cancelling: Booking? {
        guard let cancel, let rows = viewer.bookings, rows.indices.contains(cancel) else { return nil }
        return rows[cancel]
    }

    private var waiting: some View {
        ForEach(0..<5, id: \.self) { _ in Placeholder().frame(height: 49) }
    }

    private func row(_ title: String, _ note: String) -> some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.cue(16, .semibold))
            if !note.isEmpty { Text(note).foregroundStyle(.secondary) }
        }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
    }

    private func details(_ booking: Booking) -> String {
        var parts = [String]()
        if booking.series { parts.append("Series") }
        else if let start = booking.start {
            let from = Date(timeIntervalSince1970: start).formatted(date: .abbreviated, time: .shortened)
            parts.append(from + (booking.end.map { " – " + Date(timeIntervalSince1970: $0).formatted(date: .omitted, time: .shortened) } ?? ""))
        }
        if booking.refused { parts.append("Won’t record") }
        return parts.joined(separator: "   ·   ")
    }
}

/// Unlike catalogue tiles, a missing guide image leaves the existing preview untouched.
private struct GuideArtwork: View {
    @Environment(Viewer.self) private var viewer
    @Environment(\.displayScale) private var scale
    @Environment(\.colorScheme) private var scheme
    let id: String

    var body: some View {
        GeometryReader { geo in
            let key = Artwork.Key(id: id, wide: true, size: geo.size, scale: scale)
            let frame = viewer.artwork.frame(key)
            ZStack {
                if let image = frame.image {
                    Image(decorative: image, scale: 1).resizable().scaledToFill()
                    LinearGradient(colors: [(scheme == .dark ? Color.black : Color.white).opacity(0.87), .clear], startPoint: .leading, endPoint: .trailing)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height).clipped()
            .task(id: "\(viewer.artwork.generation):\(key.name)") { viewer.artwork.fetch(key, into: frame) }
        }.accessibilityHidden(true).allowsHitTesting(false)
    }
}
