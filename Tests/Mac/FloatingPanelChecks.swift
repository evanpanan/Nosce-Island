import AppKit

@main
@MainActor
struct FloatingPanelChecks {
    static func main() {
        _ = NSApplication.shared
        for width in [640, 1024, 1920] {
            let visible = NSRect(x: -width, y: 100, width: width, height: 640)
            for count in 1...8 {
                let layout = MacIslandLayout(count: count, visibleFrame: visible)
                precondition(visible.contains(layout.frame))
                precondition(abs(layout.frame.midX - visible.midX) < 1 && layout.frame.maxY == visible.maxY - 6)
                precondition((1...4).contains(layout.columns))
                let rows = (count + layout.columns - 1) / layout.columns
                precondition(layout.frame.height == CGFloat(rows) * MacIslandLayout.rowHeight)
            }
        }

        let panel = MacFloatingPanel(
            contentRect: NSRect(x: 160, y: 220, width: 252, height: 69),
            styleMask: [.titled, .closable, .resizable, .nonactivatingPanel],
            backing: .buffered, defer: false
        )
        panel.isReleasedWhenClosed = false
        panel.maxSize = MacFloatingPanel.maximumSize
        let compactFrame = panel.frame
        // Keep the top edge fixed, as a change in the number of watchlist rows would.
        let resized = NSRect(x: compactFrame.minX, y: compactFrame.maxY - 150, width: 340, height: 150)
        panel.setFrame(resized, display: false)
        precondition(panel.frame == resized)

        let oversized = NSRect(x: 0, y: 0, width: 1600, height: 1000)
        panel.setFrame(oversized, display: false)
        precondition(panel.frame == resized)
        panel.setFrame(oversized, display: false, animate: true)
        precondition(panel.frame == resized)
        precondition(panel.constrainFrameRect(oversized, to: panel.screen).size == resized.size)

        let frameName = "NosceIslandFloatingPanelTest-\(UUID().uuidString)"
        defer { NSWindow.removeFrame(usingName: frameName) }
        panel.saveFrame(usingName: frameName)
        panel.setFrame(compactFrame, display: false)
        precondition(panel.setFrameUsingName(frameName))
        precondition(panel.frame.size == resized.size)

        let savedPanel = NSPanel(contentRect: compactFrame, styleMask: [.titled, .resizable],
                                 backing: .buffered, defer: false)
        savedPanel.isReleasedWhenClosed = false
        savedPanel.setFrame(oversized, display: false)
        savedPanel.saveFrame(usingName: frameName)
        precondition(panel.setFrameUsingName(frameName))
        precondition(panel.frame.width <= MacFloatingPanel.maximumSize.width)
        precondition(panel.frame.height <= MacFloatingPanel.maximumSize.height)

        let restoredFrame = panel.frame
        panel.zoom(nil)
        panel.toggleFullScreen(nil)
        precondition(panel.frame == restoredFrame)
        precondition(!panel.styleMask.contains(.fullScreen))
        print("macOS floating panel frame checks passed")
    }
}
