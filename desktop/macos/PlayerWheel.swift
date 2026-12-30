import AppKit

struct PlayerWheel {
    private var onTimeline: Bool?
    private var remainder: CGFloat = 0
    private var lastEvent = 0.0

    // A gesture belongs to its initial surface. Crossing the timeline or
    // lifting the fingers ends it, even when macOS keeps sending momentum.
    mutating func steps(_ event: NSEvent, timeline: Bool) -> Int {
        guard event.momentumPhase.isEmpty, event.phase != .cancelled, event.phase != .ended else {
            self = PlayerWheel()
            return 0
        }
        let delta = event.scrollingDeltaY
        guard abs(delta) > abs(event.scrollingDeltaX) else { return 0 }
        guard event.hasPreciseScrollingDeltas else {
            self = PlayerWheel()
            return delta > 0 ? 1 : -1
        }
        if event.phase == .began || event.phase.isEmpty && event.timestamp - lastEvent > 0.24 {
            onTimeline = timeline
            remainder = 0
        }
        lastEvent = event.timestamp
        guard onTimeline == timeline else { onTimeline = nil; return 0 }
        if remainder.sign != delta.sign { remainder = 0 }
        remainder += delta
        let steps = Int(remainder / 36)
        remainder -= CGFloat(steps) * 36
        return steps
    }
}

extension Playback {
    func scroll(_ event: NSEvent, at point: CGPoint) -> Bool {
        guard active, status != nil, panel == nil, hold == nil,
              event.modifierFlags.intersection([.control, .option, .command, .shift]).isEmpty else {
            wheel = PlayerWheel()
            return false
        }
        let onTimeline = visible && showTransport && timeline.contains(point)
        let steps = wheel.steps(event, timeline: onTimeline)
        if steps != 0 {
            if onTimeline { seek(steps * 5000) }
            else { setVolume(volume + Double(steps * 2)) }
        }
        return true
    }
}
