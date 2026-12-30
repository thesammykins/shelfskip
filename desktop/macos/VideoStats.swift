import SwiftUI

struct VideoStats: View {
    let info: VideoInfo
    let provider: String?
    let width, height: CGFloat

    // The two arrangements have different minimum heights. If neither the
    // controls nor a shorter label set can fit, keep all six groups together.
    var replacesTransport: Bool { height < (narrow ? 320 : 220) }
    private var narrow: Bool { width < 550 }
    private var compact: Bool { height < (narrow ? 550 : 370) }
    private var inset: CGFloat { compact ? 8 : 12 }
    private var gap: CGFloat { compact ? 10 : 18 }

    var body: some View {
        Grid(alignment: .topLeading, horizontalSpacing: gap, verticalSpacing: compact ? 6 : 12) {
            if narrow {
                GridRow { video; audio }
                GridRow { color; performance }
                GridRow { buffer; app }
            } else {
                GridRow { video; audio; color }
                GridRow { performance; buffer; app }
            }
        }
        .font(.cue(compact ? 11 : 12, .medium)).monospacedDigit().lineLimit(1)
        .padding(inset).background(.black.opacity(0.82), in: RoundedRectangle(cornerRadius: 13))
    }

    private func group(_ title: String, @ViewBuilder readings: () -> some View) -> some View {
        let columns: CGFloat = narrow ? 2 : 3
        return VStack(alignment: .leading, spacing: 0) {
            Text(title).font(.cue(compact ? 12 : 14, .bold)).frame(height: compact ? 17 : 22)
            readings()
        }.frame(width: (width - 2 * inset - (columns - 1) * gap) / columns, alignment: .leading)
    }

    private func row(_ name: String, _ value: String?) -> some View {
        HStack(spacing: 3) {
            Text(name).foregroundStyle(.white.opacity(0.76))
            Spacer(minLength: 0)
            Text(value.flatMap { $0.isEmpty ? nil : $0 } ?? "Unknown").layoutPriority(1)
        }.minimumScaleFactor(0.78).frame(height: compact ? 14 : 18)
            .accessibilityElement(children: .combine)
    }

    private var video: some View {
        group("Video") {
            row("Source", dimensions(info.selected))
            row("Rendered", dimensions(info.picture))
            row("Codec", info.codec?.uppercased())
            row("FPS", info.fps.map { number($0) })
            row("Bitrate", info.videoBps.map { scaled($0, unit: "bps") })
            row("Decoder", info.hwdec)
            if !compact {
                row("Aspect", info.aspect.map { number($0) + ":1" })
                row("Decoded", dimensions(info.decoded))
                row("Filtered", dimensions(info.filtered))
                row("Surface", dimensions(info.surface))
            }
        }
    }

    private var audio: some View {
        group("Audio") {
            row("Codec", info.audioCodec?.uppercased())
            row("Sample rate", info.sampleRate.map { number(Double($0) / 1000) + " kHz" })
            row("Channels", info.channels)
            row("Bitrate", info.audioBps.map { scaled($0, unit: "bps") })
            row("Output", info.audioOutput)
        }
    }

    private var color: some View {
        group("Color") {
            row("Pixel format", info.pixelFormat)
            row("HW format", info.hwFormat)
            row("Primaries", info.primaries?.uppercased())
            row("Transfer", info.transfer?.uppercased())
            row("Source", info.hdrIn.map { $0 ? "HDR" : "SDR" })
            row("Output", info.hdrOut.map { $0 ? "HDR" : "SDR" })
            if !compact {
                row("Matrix", info.matrix?.uppercased())
                row("Target transfer", info.targetTransfer?.uppercased())
            }
        }
    }

    private var performance: some View {
        group("Performance") {
            row("Render FPS", info.renderFps.map { number($0) })
            row("Display FPS", info.displayFps.map { number($0) })
            row("A/V sync", info.avSyncMs.map { number($0) + " ms" })
            row("Dropped", info.dropped.map(String.init))
        }
    }

    private var buffer: some View {
        group("Buffer") {
            row("Duration", info.bufferSeconds.map { number($0) + " s" })
            row("Used", info.bufferBytes.map { scaled($0, unit: "B") })
            row("Limit", info.bufferLimit.map { scaled($0, unit: "B") })
            row("Speed", info.speedBps.map { scaled($0, unit: "B/s") })
        }
    }

    private var app: some View {
        group("App") {
            row("Player", info.player?.split(separator: " ").prefix(2).joined(separator: " "))
            if !compact { row("Provider", provider) }
            row("Method", info.playMethod)
            switch info.shaderState {
            case "active":
                row("Shader", info.shaderFamily)
                row("Active preset", info.preset ?? "None")
            case "off", "not_needed", "failed", "unsupported":
                row("Shader", "Original")
                row("Active preset", "None")
            default:
                row("Shader", info.shaderState == "waiting" ? "Checking" : "Not verified")
                row("Active preset", nil)
            }
            row("Passes", ["active", "off", "not_needed"].contains(info.shaderState) ? String(info.shaderPasses) : nil)
        }
    }

    private func dimensions(_ size: [Int]?) -> String? {
        guard let size, size.count == 2 else { return nil }
        return "\(size[0])×\(size[1])"
    }

    private func number(_ value: Double) -> String {
        value.formatted(.number.precision(.fractionLength(0...2)))
    }

    private func scaled(_ value: UInt64, unit: String) -> String {
        if value >= 1_000_000_000 { return number(Double(value) / 1_000_000_000) + " G" + unit }
        if value >= 1_000_000 { return number(Double(value) / 1_000_000) + " M" + unit }
        if value >= 1_000 { return number(Double(value) / 1_000) + " k" + unit }
        return "\(value) \(unit)"
    }
}
