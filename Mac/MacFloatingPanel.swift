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
