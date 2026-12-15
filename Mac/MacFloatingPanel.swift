import AppKit

@MainActor
final class MacFloatingPanel: NSPanel {
    static let maximumSize = NSSize(width: 520, height: 680)

    override func setFrame(_ frameRect: NSRect, display flag: Bool) {
        super.setFrame(boundedFrame(frameRect), display: flag)
    }

    override func setFrame(_ frameRect: NSRect, display displayFlag: Bool, animate animateFlag: Bool) {
        let bounded = boundedFrame(frameRect)
        super.setFrame(bounded, display: displayFlag, animate: animateFlag && bounded == frameRect)
    }

    override func constrainFrameRect(_ frameRect: NSRect, to screen: NSScreen?) -> NSRect {
        super.constrainFrameRect(boundedFrame(frameRect), to: screen)
    }

    // Keep the card available over full-screen Spaces without letting it fill one.
    override func zoom(_ sender: Any?) {}
    override func toggleFullScreen(_ sender: Any?) {}

    private func boundedFrame(_ proposed: NSRect) -> NSRect {
        // Restored or system-proposed frames can bypass the native resize limits.
        let maximum = Self.maximumSize
        guard proposed.width <= maximum.width, proposed.height <= maximum.height else { return frame }
        return proposed
    }
}

/// The island has its own frame so it cannot overwrite the movable card's saved position.
struct MacIslandLayout {
    static let rowHeight: CGFloat = 44
    let columns: Int
    let frame: NSRect

    init(count: Int, visibleFrame: NSRect) {
        let width = max(1, visibleFrame.width - 24)
        let capacity = max(1, min(4, Int(width / 188)))
        let items = max(1, count)
        let rows = (items + capacity - 1) / capacity
        columns = (items + rows - 1) / rows
        let size = NSSize(width: min(width, CGFloat(columns) * 212), height: CGFloat(rows) * Self.rowHeight)
        frame = NSRect(x: floor(visibleFrame.midX - size.width / 2), y: visibleFrame.maxY - size.height - 6,
                       width: size.width, height: size.height)
    }
}
