import SwiftUI
import AppKit

@main struct NosceIslandMacApp: App {
    @NSApplicationDelegateAdaptor(MacAppDelegate.self) private var delegate
    @StateObject private var store = MacMarketStore()
    @StateObject private var updates = MacUpdateStore()
    var body: some Scene {
        WindowGroup("Nosce Island", id: "watchlist") {
            MacMainView(store: store).environmentObject(updates).preferredColorScheme(store.colorScheme)
                .frame(minWidth: 680, minHeight: 480).task { delegate.store = store; store.start(); updates.start() }
        }.defaultSize(width: 840, height: 590)
            .commands { CommandGroup(after: .appInfo) {
                Button(tr("检查更新…", "Check for Updates…")) { Task { await updates.check(manual: true) } }.disabled(updates.checking)
            }; CommandGroup(after: .windowArrangement) {
                Button(tr("显示／隐藏悬浮卡片", "Toggle floating card")) { store.floatingVisible.toggle() }.keyboardShortcut("f", modifiers: [.command, .shift])
            } }
        MenuBarExtra { MacMenuView(store: store).environmentObject(updates).preferredColorScheme(store.colorScheme).task { delegate.store = store; store.start(); updates.start() } } label: {
            // MenuBarExtra bridges a native title and icon, not an arbitrary HStack.
            // Keep symbol and price in one Text so the price cannot be dropped.
            Label {
                Text(menuText + (updates.available == nil ? "" : " ↑")).monospacedDigit().fixedSize()
            } icon: {
                Image(nsImage: menuIcon)
            }.labelStyle(.titleAndIcon)
                .accessibilityLabel(menuText).task { delegate.store = store; store.start(); updates.start() }
        }.menuBarExtraStyle(.window)
        Settings { MacSettingsView(store: store).environmentObject(updates).preferredColorScheme(store.colorScheme) }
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


// Checks public CDN metadata only; no user identity or database is required.
@MainActor final class MacUpdateStore: ObservableObject {
    @Published private(set) var available: MacUpdateRelease?
    @Published private(set) var checking = false
    @Published private(set) var notice: String?
    private var timer: Timer?
    private var activation: NSObjectProtocol?
    private var lastCheck: Date?
    private let interval: TimeInterval = 6 * 60 * 60

    func start() {
        guard timer == nil else { return }
        Task { await check() }
        timer = Timer.scheduledTimer(withTimeInterval: interval, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.check() }
        }
        activation = NotificationCenter.default.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in
                guard let self, Date().timeIntervalSince(self.lastCheck ?? .distantPast) >= self.interval else { return }
                await self.check()
            }
        }
    }

    func check(manual: Bool = false) async {
        guard !checking else { return }
        checking = true
        defer { checking = false }
        do {
            var request = URLRequest(url: URL(string: "https://island.nosce.xyz/site-assets/mac-release.json")!)
            request.cachePolicy = .reloadIgnoringLocalCacheData
            request.timeoutInterval = 15
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let response = response as? HTTPURLResponse, response.statusCode == 200, data.count < 65536 else { throw URLError(.badServerResponse) }
            let release = try JSONDecoder().decode(MacUpdateRelease.self, from: data)
            guard release.downloadURL != nil else { throw URLError(.badServerResponse) }
            let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.0.0"
            let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0"
            let newer = release.isNewer(than: version, build: build)
            let supported = release.supports(ProcessInfo.processInfo.operatingSystemVersion)
            available = newer && supported ? release : nil
            notice = newer && !supported
                ? tr("新版需要 macOS ", "The update requires macOS ") + release.minimum_macos
                : newer ? nil : tr("已是最新版本", "You're up to date")
            lastCheck = Date()
        } catch {
            // Keep an already discovered update visible during a transient outage.
            notice = tr("暂时无法检查更新，请稍后重试。", "Couldn't check for updates. Try again later.")
        }
        if manual { showResult() }
    }

    func download() {
        guard let url = available?.downloadURL else { return }
        if !NSWorkspace.shared.open(url) { notice = tr("无法打开下载链接。", "Couldn't open the download link.") }
    }

    private func showResult() {
        let alert = NSAlert()
        if let release = available {
            alert.messageText = tr("发现新版本 ", "Update available: ") + release.version
            alert.informativeText = tr("下载后替换「应用程序」中的 Nosce Island。", "Download and replace Nosce Island in Applications.")
            alert.addButton(withTitle: tr("下载更新", "Download Update"))
            alert.addButton(withTitle: tr("稍后", "Later"))
        } else {
            alert.messageText = notice ?? tr("已是最新版本", "You're up to date")
            alert.addButton(withTitle: tr("好", "OK"))
        }
        NSApp.activate(ignoringOtherApps: true)
        if alert.runModal() == .alertFirstButtonReturn, available != nil { download() }
    }
}
