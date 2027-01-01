import SwiftUI

private func bytes(_ amount: Int64) -> String {
    ByteCountFormatter.string(fromByteCount: amount, countStyle: .file)
}

private func summary(_ copy: Copy) -> String {
    if copy.state == "Ready" { return bytes(copy.bytes) }
    let size = copy.bytes < copy.size ? "\(bytes(copy.bytes)) of \(bytes(copy.size))" : bytes(copy.bytes)
    let quality = copy.quality == .original ? [] : [copy.quality.label]
    return ([copy.state] + quality + [size]).joined(separator: "   ·   ")
}

private struct DownloadGroup: Identifiable {
    let id: String
    let title: String
    let copies: [Copy]
}

struct Downloads: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var removing: Copy?
    @State private var removingGroup: DownloadGroup?
    @State private var selected: Set<[String]> = []

    private func groups(_ copies: [Copy]) -> [DownloadGroup] {
        let ready = copies.filter { $0.state == "Ready" && $0.item.kind == .episode && $0.item.series?.isEmpty == false && $0.item.seriesTitle?.isEmpty == false }
        return Dictionary(grouping: ready, by: { $0.item.series! }).keys.sorted().flatMap { id in
            let show = ready.filter { $0.item.series == id }
            let name = show[0].item.seriesTitle! + (show[0].provider.map { " · \($0)" } ?? "")
            let count = "\(show.count) download\(show.count == 1 ? "" : "s")"
            let all = DownloadGroup(id: id, title: "\(name) · All seasons · \(count)", copies: show)
            let seasons = Set(show.compactMap(\.item.season)).sorted().map { season in
                let rows = show.filter { $0.item.season == season }
                let count = "\(rows.count) download\(rows.count == 1 ? "" : "s")"
                return DownloadGroup(id: "\(id):\(season)", title: "\(name) · Season \(season) · \(count)", copies: rows)
            }
            return [all] + seasons
        }
    }

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 18) {
            HStack {
                Text("Downloads").font(.cue(30, .bold))
                Spacer()
                if !selected.isEmpty, let copies = viewer.copies {
                    let rows = copies.filter { $0.state == "Ready" && selected.contains($0.selection) }
                    if !rows.isEmpty {
                        Text("\(rows.count) selected")
                        Tool("delete", "Remove selected downloads") {
                            let title = "\(rows.count) selected download\(rows.count == 1 ? "" : "s")"
                            removingGroup = DownloadGroup(id: "selection", title: title, copies: rows)
                        }
                    }
                }
            }
            if let copies = viewer.copies {
                if copies.isEmpty { EmptyState(title: "No downloads yet", icon: "download") }
                ForEach(groups(copies)) { group in
                    HStack {
                        Text(group.title)
                        Spacer()
                        Tool("delete", "Remove \(group.title)") { removingGroup = group }
                    }
                }
                ForEach(copies) { copy in
                    HStack(spacing: 12) {
                        if copy.state == "Ready" {
                            Toggle("Select \(copy.item.name)", isOn: Binding(
                                get: { selected.contains(copy.selection) },
                                set: { if $0 { selected.insert(copy.selection) } else { selected.remove(copy.selection) } }
                            )).toggleStyle(.checkbox).labelsHidden().help("Select \(copy.item.name)")
                        }
                        if !layout.phone && !viewer.catalog.accessDenied {
                            Thumbnail(item: copy.item, wide: true).frame(width: 114, height: 64)
                        }
                        VStack(alignment: .leading, spacing: 6) {
                            Text(copy.item.name).font(.cue(16, .semibold)).lineLimit(1)
                            if let episode = copy.item.episode { Text(episode).lineLimit(1) }
                            Text(summary(copy) + (copy.provider.map { " · \($0)" } ?? ""))
                                .font(.cue(13)).foregroundStyle(.secondary)
                            if copy.size > copy.bytes { ProgressView(value: Double(copy.bytes), total: Double(copy.size)) }
                        }
                        Spacer()
                        if copy.state == "Ready" {
                            Tool("play", "Play offline") { host.send("offline", ["key": copy.key]) }
                        } else if !["Verifying", "Removing", "Unavailable"].contains(copy.state) {
                            let paused = ["Paused", "Interrupted"].contains(copy.state)
                            Tool(paused ? "play" : "pause", paused ? "Resume" : "Pause") {
                                host.send("pause_download", ["key": copy.key, "value": !paused])
                            }
                        }
                        Tool("delete", "Remove download") { removing = copy }
                    }.frame(minHeight: 64)
                }
            } else {
                ForEach(0..<5, id: \.self) { _ in TitleRow(item: nil) }
            }
        }.padding(.horizontal, layout.inset)
            .animation(reduced ? nil : .easeInOut(duration: 0.28), value: viewer.copies?.map(\.key))
            .confirmationDialog("Remove this download?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { copy in
                Button("Remove", role: .destructive) { host.send("remove_download", ["key": copy.key, "generation": copy.generation]) }
            } message: { copy in Text(copy.item.name) }
            .confirmationDialog("Remove completed downloads?", isPresented: Binding(get: { removingGroup != nil }, set: { if !$0 { removingGroup = nil } }), presenting: removingGroup) { group in
                Button("Remove", role: .destructive) {
                    host.send("remove_ready_downloads", ["keys": group.copies.map(\.selection)])
                    selected.subtract(group.copies.map(\.selection))
                }
            } message: { group in Text("\(group.title). Unfinished downloads and saved progress are kept.") }
    }
}

struct DownloadPrompt: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var quantity = 1
    var body: some View {
        ZStack {
            Color.black.opacity(0.45).onTapGesture(perform: viewer.cancelPlan)
            VStack(alignment: .leading, spacing: 18) {
                Text("Download").font(.cue(23, .bold))
                Picker("Quality", selection: Binding(get: { viewer.downloadQuality }, set: { viewer.plan($0) })) {
                    ForEach([Quality.original, .fullHD, .hd], id: \.self) { Text($0.label).tag($0) }
                }.labelsHidden().pickerStyle(.segmented).controlSize(.large)
                if let plan = viewer.plan {
                    if plan.count == 0 { Text("Nothing new to download") }
                    else {
                        Text("\(plan.count) selected · \(bytes(plan.bytes))\(plan.quality == .original ? "" : " estimated") · \(bytes(plan.free)) available")
                        if plan.fits == 0 {
                            Text(plan.limited ? "Exceeds download storage limit" : "Not enough free space on disk")
                        } else if plan.count > 1 {
                            Stepper("Download \(quantity) of \(plan.count)", value: $quantity, in: 1...plan.fits)
                                .onAppear { quantity = plan.fits }
                        }
                    }
                    if plan.skipped > 0 { Text("Skipped: \(plan.skipped)").foregroundStyle(.secondary) }
                } else {
                    Placeholder().frame(height: 16)
                }
                HStack {
                    Button("Cancel", action: viewer.cancelPlan)
                    Spacer()
                    if let plan = viewer.plan, plan.fits > 0 {
                        Action("Download", "download", primary: true) {
                            host.send("download", ["count": min(quantity, plan.fits)])
                            viewer.plan = nil
                            viewer.catalog.go(.downloads)
                        }
                    } else if viewer.planning { Placeholder().frame(width: 138, height: 38) }
                }
            }.padding(25).frame(maxWidth: 400, minHeight: 190)
                .background(.thickMaterial, in: RoundedRectangle(cornerRadius: 21)).padding(22)
                .animation(reduced ? nil : .easeInOut(duration: 0.25), value: viewer.plan != nil)
        }
    }
}
