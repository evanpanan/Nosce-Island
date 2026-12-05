import SwiftUI
import AppKit

@main struct NosceIslandMacApp: App {
    @NSApplicationDelegateAdaptor(MacAppDelegate.self) private var delegate
    @StateObject private var store = MacMarketStore()
    var body: some Scene {
        WindowGroup("Nosce Island", id: "watchlist") {
            MacMainView(store: store).preferredColorScheme(store.colorScheme)
                .frame(minWidth: 680, minHeight: 480).task { delegate.store = store; store.start() }
        }.defaultSize(width: 840, height: 590)
            .commands { CommandGroup(after: .windowArrangement) {
                Button(tr("显示／隐藏悬浮卡片", "Toggle floating card")) { store.floatingVisible.toggle() }.keyboardShortcut("f", modifiers: [.command, .shift])
            } }
        MenuBarExtra { MacMenuView(store: store).preferredColorScheme(store.colorScheme).task { delegate.store = store; store.start() } } label: {
            // MenuBarExtra bridges a native title and icon, not an arbitrary HStack.
            // Keep symbol and price in one Text so the price cannot be dropped.
            Label {
                Text(menuText).monospacedDigit().fixedSize()
            } icon: {
                Image(nsImage: menuIcon)
            }.labelStyle(.titleAndIcon)
                .accessibilityLabel(menuText).task { delegate.store = store; store.start() }
        }.menuBarExtraStyle(.window)
        Settings { MacSettingsView(store: store).preferredColorScheme(store.colorScheme) }
    }
    private var menuIcon: NSImage {
        if let name = MacAssetLogo(item: store.primary).assetName,
           let source = NSImage(named: NSImage.Name(name)),
           let icon = source.copy() as? NSImage {
            // SwiftUI frame modifiers do not set the native status item's image size.
            icon.size = NSSize(width: 16, height: 16)
            icon.isTemplate = false
            return icon
        }
        let icon = NSImage(systemSymbolName: "waveform.path", accessibilityDescription: nil) ?? NSImage()
        icon.size = NSSize(width: 16, height: 16)
        icon.isTemplate = true
        return icon
    }
    private var menuText: String {
        let item = store.primary
        guard let quote = store.quotes[item.id] else { return item.symbol + " —" }
        let price: String
        if quote.price < 0.0001 {
            price = quote.compactPrice + (quote.currency == "USDT" ? " USDT" : "")
        } else {
            let amount = quote.price.formatted(.number.locale(Locale(identifier: "en_US")).precision(.fractionLength(quote.price < 1 ? 4 : 2)))
            price = (quote.currency == "USD" ? "$" : quote.currency == "HKD" ? "HK$" : "") + amount + (quote.currency == "USDT" ? " USDT" : "")
        }
        return item.symbol + " " + price + (quote.isStale(at: store.now) ? " ◷" : "")
    }
}

@MainActor final class MacAppDelegate: NSObject, NSApplicationDelegate {
    weak var store: MacMarketStore?
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }
    func applicationWillTerminate(_ notification: Notification) { store?.stop() }
}

@MainActor final class FloatingPanelController: NSObject, NSWindowDelegate {
    private weak var store: MacMarketStore?
    private var panel: NSPanel?
    init(store: MacMarketStore) { self.store = store }
    func update() {
        guard let store else { return }
        if !store.floatingVisible { panel?.orderOut(nil); return }
        if panel == nil {
            let window = NSPanel(contentRect: NSRect(x: 160, y: 220, width: 324, height: 200),
                styleMask: [.titled, .closable, .resizable, .nonactivatingPanel, .fullSizeContentView], backing: .buffered, defer: false)
            window.title = "Nosce Island"
            window.titleVisibility = .hidden; window.titlebarAppearsTransparent = true
            window.hidesOnDeactivate = false; window.isReleasedWhenClosed = false
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
            window.minSize = NSSize(width: 280, height: 160); window.maxSize = NSSize(width: 520, height: 680)
            window.delegate = self
            window.contentView = NSHostingView(rootView: MacFloatingView(store: store))
            window.setFrameAutosaveName("NosceIslandFloatingCard")
            panel = window
        }
        panel?.level = store.floatingPinned ? .floating : .normal
        panel?.isMovable = !store.floatingLocked
        panel?.isMovableByWindowBackground = !store.floatingLocked
        panel?.alphaValue = max(0.4, min(1, store.floatingOpacity))
        // Do not activate the app or take keyboard focus from the user's current task.
        panel?.orderFrontRegardless()
    }
    func windowWillClose(_ notification: Notification) { store?.floatingVisible = false }
}
