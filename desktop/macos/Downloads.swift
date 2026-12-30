import SwiftUI

private func bytes(_ amount: Int64) -> String {
    ByteCountFormatter.string(fromByteCount: amount, countStyle: .file)
}

struct Downloads: View {
    @Environment(Viewer.self) private var viewer
    @Environment(Host.self) private var host
    @Environment(\.layout) private var layout
    @Environment(\.accessibilityReduceMotion) private var reduced
    @State private var removing: Copy?

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 18) {
            Text("Downloads").font(.cue(30, .bold))
            if let copies = viewer.copies {
                if copies.isEmpty { EmptyState(title: "No downloads yet", icon: "download") }
                ForEach(copies) { copy in
                    HStack(spacing: 12) {
                        if !layout.phone && !viewer.catalog.accessDenied {
                            Thumbnail(item: copy.item, wide: true).frame(width: 114, height: 64)
                        }
                        VStack(alignment: .leading, spacing: 6) {
                            Text(copy.item.name).font(.cue(16, .semibold)).lineLimit(1)
                            if let episode = copy.item.episode { Text(episode).lineLimit(1) }
                            Text(copy.state + "   ·   " + bytes(copy.bytes) + (copy.bytes < copy.size ? " of " + bytes(copy.size) : ""))
                                .font(.cue(13)).foregroundStyle(.secondary)
                            if copy.size > copy.bytes { ProgressView(value: Double(copy.bytes), total: Double(copy.size)) }
                        }
                        Spacer()
                        if copy.state == "Ready" {
                            Tool("play", "Play offline") { host.send("offline", ["key": copy.key]) }
                        } else if !["Verifying", "Removing"].contains(copy.state) {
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
                Button("Remove", role: .destructive) { host.send("remove_download", ["key": copy.key]) }
            } message: { copy in Text(copy.item.name) }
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
                Text("Download originals").font(.cue(23, .bold))
                if let plan = viewer.plan {
                    if plan.count == 0 { Text("No new originals to download") }
                    else {
                        Text("\(plan.count) selected · \(bytes(plan.bytes)) · \(bytes(plan.free)) available")
                        if plan.fits == 0 { Text("Not enough space") }
                        else if plan.count > 1 {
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
