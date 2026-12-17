import SwiftUI
import AppKit

@main struct NosceIslandMacApp: App {
    @NSApplicationDelegateAdaptor(MacAppDelegate.self) private var delegate
    @StateObject private var store = MacMarketStore()
    @StateObject private var updates = MacUpdateStore()
    @State private var sidebarVisible = true
    @State private var rightTab: MacRightTab = .watchlist
    @AppStorage(IslandLanguage.preference) private var language = "system"
    @Environment(\.openWindow) private var openWindow
    var body: some Scene {
        let locale = IslandLanguage.locale(for: language)
        Window("Nosce Island", id: "watchlist") {
            MacMainView(store: store, rightTab: $rightTab, sidebarVisible: $sidebarVisible).environmentObject(updates)
                .environment(\.locale, locale).preferredColorScheme(store.colorScheme)
                .frame(minWidth: 850, minHeight: 525)
                .background(MainWindowFrame(store: store))
                .modifier(IslandInvitationHandler(commerce: store.commerce))
                .task { startWatching() }
        }.defaultSize(width: 1180, height: 700)
            .commands { CommandGroup(replacing: .appSettings) {
                Button(tr("设置…", "Settings…")) { showMain(.settings) }
                    .keyboardShortcut(",", modifiers: [.command])
            }; CommandGroup(after: .windowArrangement) {
                Button(tr("显示／隐藏悬浮卡片", "Toggle floating card")) { store.floatingVisible.toggle() }.keyboardShortcut("f", modifiers: [.command, .shift])
            } }
        IslandMenuScene(store: store, prices: store.priceUpdates, locale: locale,
                        showMain: showMain, startWatching: startWatching)
    }

    private var showMain: (MacRightTab) -> Void {
        { [selection = $rightTab, sidebar = $sidebarVisible, openWindow] tab in
            sidebar.wrappedValue = true
            selection.wrappedValue = tab
            openWindow(id: "watchlist")
            NSApp.activate(ignoringOtherApps: true)
        }
    }

    private func startWatching() {
        guard !delegate.requiresInstallation else { return }
        delegate.store = store
        let showMain = showMain
        store.openWatchlist = { showMain(.watchlist) }
        store.start()
        updates.start()
    }

}

// Keep the native menu title live even when the main window is closed.
private struct IslandMenuScene: Scene {
    @ObservedObject var store: MacMarketStore
    @ObservedObject var prices: MacQuoteUpdates
    let locale: Locale
    let showMain: (MacRightTab) -> Void
    let startWatching: () -> Void

    var body: some Scene {
        let title = menuText
        MenuBarExtra {
            MacMenuView(store: store, showMain: showMain).environment(\.locale, locale)
                .preferredColorScheme(store.colorScheme).task { startWatching() }
        } label: {
            // MenuBarExtra bridges a native title and icon, not an arbitrary HStack.
            // Keep symbol and price in one Text so the price cannot be dropped.
            Label {
                Text(title).monospacedDigit().fixedSize()
            } icon: {
                Image(nsImage: menuIcon)
            }.labelStyle(.titleAndIcon)
                .accessibilityLabel(title + ", " + menuHealth.label).task { startWatching() }
        }.menuBarExtraStyle(.window)
    }

    private var menuIcon: NSImage {
        if let issuer = IssuerLogos.image(for: store.primary.id) {
            return NSImage(size: NSSize(width: 16, height: 16), flipped: false) { rect in
                NSColor.white.setFill()
                let circle = NSBezierPath(ovalIn: rect)
                circle.fill()
                circle.addClip()
                NSGraphicsContext.current?.cgContext.draw(issuer, in: rect.insetBy(dx: 1, dy: 1))
                return true
            }
        }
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
    private var menuHealth: QuoteHealth { store.health(for: store.primary.id) }
    private var menuText: String {
        let marker: String
        switch menuHealth {
        case .current: marker = ""
        case .connecting: marker = " …"
        case .reconnecting: marker = " ↻"
        case .outdated, .closed: marker = " ◷"
        }
        let item = store.primary
        guard let quote = store.displayedQuote(for: item.id) else { return item.symbol + " —" + marker }
        let price: String
        if quote.basis == "trade" {
            price = quote.formattedPrice
        } else if quote.price < 0.0001 {
            price = quote.compactPrice + (quote.currency == "USDT" ? " USDT" : "")
        } else {
            let amount = quote.price.formatted(.number.locale(Locale(identifier: "en_US")).precision(.fractionLength(quote.price < 1 ? 4 : 2)))
            price = (quote.currency == "USD" ? "$" : quote.currency == "HKD" ? "HK$" : "") + amount + (quote.currency == "USDT" ? " USDT" : "")
        }
        return item.symbol + " " + price + (quote.delayLabel.map { " · " + $0 } ?? "") + marker
    }
}

private struct MainWindowFrame: NSViewRepresentable {
    let store: MacMarketStore

    func makeNSView(context: Context) -> FrameView {
        let view = FrameView()
        view.store = store
        return view
    }

    func updateNSView(_ view: FrameView, context: Context) {}

    final class FrameView: NSView {
        weak var store: MacMarketStore?
        private weak var configuredWindow: NSWindow?

        override func viewWillMove(toWindow newWindow: NSWindow?) {
            super.viewWillMove(toWindow: newWindow)
            guard configuredWindow !== newWindow else { return }
            if let configuredWindow {
                NotificationCenter.default.removeObserver(self, name: NSWindow.willCloseNotification,
                                                          object: configuredWindow)
            }
            configuredWindow = newWindow
            guard let newWindow else { return }
            store?.chartWindow = newWindow
            NotificationCenter.default.addObserver(self, selector: #selector(windowWillClose(_:)),
                                                   name: NSWindow.willCloseNotification, object: newWindow)
            let name = "NosceIslandMainWindow"
            if !newWindow.isVisible { newWindow.setFrameUsingName(name) }
            newWindow.setFrameAutosaveName(name)
        }

        @objc private func windowWillClose(_ notification: Notification) {
            if let window = notification.object as? NSWindow {
                store?.clearChartTrade(for: window)
            }
        }
    }
}

@MainActor final class MacAppDelegate: NSObject, NSApplicationDelegate {
    weak var store: MacMarketStore?
    private let appURL = Bundle.main.bundleURL.resolvingSymlinksInPath()
    private lazy var installerVolume: URL? = {
        let keys: Set<URLResourceKey> = [.volumeURLKey, .volumeNameKey, .volumeIsReadOnlyKey]
        guard let values = try? appURL.resourceValues(forKeys: keys),
              values.volumeIsReadOnly == true,
              values.volumeName?.hasPrefix("Nosce Island Installer") == true,
              let volume = values.volume?.resolvingSymlinksInPath(),
              appURL.deletingLastPathComponent().path == volume.path
        else { return nil }
        return volume
    }()

    var requiresInstallation: Bool { installerVolume != nil }

    func applicationDidFinishLaunching(_ notification: Notification) {
        guard requiresInstallation else { return }
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = tr("请先安装 Nosce Island", "Install Nosce Island first")
        alert.informativeText = tr(
            "将安装磁盘里的 Nosce Island 拖入「应用程序」。退出此副本后即可推出磁盘，再从「应用程序」打开。",
            "Drag Nosce Island from the disk image into Applications. After this copy quits, eject the disk and open the app from Applications."
        )
        alert.addButton(withTitle: tr("返回安装磁盘并退出", "Show Installer and Quit"))
        alert.addButton(withTitle: tr("退出", "Quit"))
        if alert.runModal() == .alertFirstButtonReturn {
            NSWorkspace.shared.activateFileViewerSelecting([appURL])
        }
        NSApp.terminate(nil)
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }
    func applicationWillTerminate(_ notification: Notification) { store?.stop() }
}

@MainActor final class FloatingPanelController: NSObject, NSWindowDelegate {
    private weak var store: MacMarketStore?
    private var panel: NSPanel?
    private var island: NSPanel?
    private var islandColumns = 0
    private var displayedRows = 0
    private let frameName = "NosceIslandCompactFloatingCard"

    init(store: MacMarketStore) {
        self.store = store
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(screenChanged),
                                               name: NSApplication.didChangeScreenParametersNotification, object: nil)
    }

    @objc private func screenChanged() {
        if store?.floatingIsland == true { update() }
    }

    func updateOpacity() {
        guard let store else { return }
        let window = store.floatingIsland ? island : panel
        window?.alphaValue = max(0.4, min(1, store.floatingOpacity))
    }

    private func showIsland(store: MacMarketStore, count: Int) {
        guard let screen = island?.screen ?? store.chartWindow?.screen ?? NSScreen.main else { return }
        var visible = screen.visibleFrame
        visible.size.height = min(visible.maxY, screen.frame.maxY - screen.safeAreaInsets.top) - visible.minY
        let layout = MacIslandLayout(count: count, visibleFrame: visible)
        let window = island ?? NSPanel(contentRect: layout.frame, styleMask: [.borderless, .nonactivatingPanel],
                                       backing: .buffered, defer: false)
        if island == nil {
            island = window
            window.isOpaque = false
            window.backgroundColor = .clear
            window.hasShadow = true
            window.isMovable = false
            window.hidesOnDeactivate = false
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        }
        if islandColumns != layout.columns || window.contentView == nil {
            let content = NSHostingView(rootView: MacIslandView(store: store, columns: layout.columns))
            content.sizingOptions = []
            window.contentView = content
            islandColumns = layout.columns
        }
        if window.frame != layout.frame { window.setFrame(layout.frame, display: true) }
        window.level = store.floatingPinned ? .floating : .normal
        updateOpacity()
        if !window.isVisible { window.orderFrontRegardless() }
    }

    func update() {
        guard let store else { return }
        let count = store.floatingItems.count
        if !store.floatingVisible || count == 0 || !store.floatingIsland {
            island?.orderOut(nil)
            island = nil
            islandColumns = 0
        }
        guard store.floatingVisible, count > 0 else { panel?.orderOut(nil); return }
        if store.floatingIsland {
            panel?.orderOut(nil)
            showIsland(store: store, count: count)
            return
        }
        if panel == nil {
            let window = MacFloatingPanel(contentRect: NSRect(x: 160, y: 220, width: MacFloatingView.width,
                                                              height: MacFloatingView.contentHeight(for: count)),
                styleMask: [.titled, .closable, .resizable, .nonactivatingPanel], backing: .buffered, defer: false)
            window.title = "Nosce Island"
            window.titleVisibility = .hidden; window.titlebarAppearsTransparent = true
            window.hidesOnDeactivate = false; window.isReleasedWhenClosed = false
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
            window.contentMinSize = NSSize(width: MacFloatingView.minimumWidth, height: MacFloatingView.contentHeight(for: 1))
            window.maxSize = MacFloatingPanel.maximumSize
            window.standardWindowButton(.zoomButton)?.isEnabled = false
            window.delegate = self
            let content = NSHostingView(rootView: MacFloatingView(store: store))
            content.sizingOptions = []
            window.contentView = content
            let restoredFrame = window.setFrameUsingName(frameName)
            let restoredLegacyFrame = !restoredFrame && window.setFrameUsingName("NosceIslandFloatingCard")
            window.setFrameAutosaveName(frameName)
            fitContents(of: window, rows: count, keepHeight: restoredFrame, resetWidth: restoredLegacyFrame, display: false)
            displayedRows = count
            panel = window
        } else if let window = panel, count != displayedRows {
            fitContents(of: window, rows: count, keepHeight: count > displayedRows, display: true)
            displayedRows = count
        }
        panel?.level = store.floatingPinned ? .floating : .normal
        panel?.isMovable = !store.floatingLocked
        panel?.isMovableByWindowBackground = !store.floatingLocked
        updateOpacity()
        // Do not activate the app or take keyboard focus from the user's current task.
        if panel?.isVisible == false { panel?.orderFrontRegardless() }
    }

    private func fitContents(of window: NSPanel, rows: Int, keepHeight: Bool, resetWidth: Bool = false, display: Bool) {
        var frame = window.frame
        var content = window.contentRect(forFrameRect: frame)
        if resetWidth { content.size.width = MacFloatingView.width }
        let requiredHeight = MacFloatingView.contentHeight(for: rows)
        content.size.height = keepHeight ? max(content.height, requiredHeight) : requiredHeight
        let size = window.frameRect(forContentRect: content).size
        frame.origin.y = frame.maxY - size.height
        frame.size = size
        if frame != window.frame { window.setFrame(window.constrainFrameRect(frame, to: window.screen), display: display) }
    }

    func windowWillClose(_ notification: Notification) { store?.floatingVisible = false }
}


// Use the website update manifest first and the published releases when it cannot supply a usable archive.
@MainActor final class MacUpdateStore: ObservableObject {
    @Published private(set) var available: MacUpdateRelease?
    private var checking = false
    @Published private(set) var installing = false
    @Published private(set) var notice: String?
    @Published private(set) var transfer: MacUpdateTransfer?
    private var downloadID: UUID?
    private var timer: Timer?
    private var activation: NSObjectProtocol?
    private var lastCheck: Date?
    private var lastCheckFailed = false
    private let schedule = MacUpdateCheckSchedule()
    @Published private(set) var ready: MacPreparedUpdate?

    func start() {
        guard timer == nil else { return }
        let timer = Timer(timeInterval: MacUpdateCheckSchedule.timerInterval, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.checkIfDue(.background) }
        }
        timer.tolerance = 5
        self.timer = timer
        RunLoop.main.add(timer, forMode: .common)
        activation = NotificationCenter.default.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in await self?.checkIfDue(.foreground) }
        }
        Task { await check() }
    }

    private func checkIfDue(_ trigger: MacUpdateCheckSchedule.Trigger) async {
        guard schedule.shouldCheck(trigger, at: Date(), after: lastCheck, failed: lastCheckFailed) else { return }
        await check()
    }

    private func check() async {
        guard !checking, !installing else { return }
        checking = true
        defer {
            checking = false
            lastCheck = Date()
        }
        do {
            let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.0.0"
            let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0"
            let system = ProcessInfo.processInfo.operatingSystemVersion
            let release = try await MacUpdateFeed.offer(version: version, build: build, system: system)
            lastCheckFailed = false
            guard !installing else { return }
            if release?.version != available?.version {
                notice = nil
                ready = nil
            }
            available = release
        } catch {
            // A transient outage should leave an already-discovered update actionable.
            lastCheckFailed = true
        }
    }

    func downloadUpdate() async {
        guard !installing, ready == nil, let release = available,
              let bundleID = Bundle.main.bundleIdentifier else { return }
        let installed = Bundle.main.bundleURL.resolvingSymlinksInPath()
        if (try? installed.resourceValues(forKeys: [.volumeIsReadOnlyKey]).volumeIsReadOnly) == true {
            notice = tr("请先把 Nosce Island 安装到「应用程序」。", "Move Nosce Island into Applications first.")
            return
        }

        installing = true
        defer {
            installing = false
            downloadID = nil
            transfer = nil
        }
        let id = UUID()
        do {
            let update = try MacPreparedUpdate(release: release)
            downloadID = id
            transfer = MacUpdateTransfer()
            notice = nil
            let archive = try await MacUpdateInstaller.download(release, to: update.folder) { [weak self] progress in
                Task { @MainActor in
                    guard let self, self.downloadID == id,
                          progress.received >= (self.transfer?.received ?? 0) else { return }
                    self.transfer = progress
                }
            }
            downloadID = nil
            transfer = nil
            notice = tr("正在验证更新…", "Verifying update…")
            try await Task.detached(priority: .userInitiated) {
                let app = try MacUpdateInstaller.prepare(archive, in: update.folder, release: release, bundleID: bundleID)
                try FileManager.default.removeItem(at: app.deletingLastPathComponent())
            }.value
            notice = nil
            ready = update
        } catch MacUpdateInstallError.archiveInvalid {
            notice = tr("更新包验证失败。请稍后重试。", "The update could not be verified. Try again later.")
        } catch {
            notice = tr("更新下载失败，请重试。", "The update download failed. Try again.")
        }
    }

    func installReadyUpdate() async {
        guard !installing, let ready else { return }
        installing = true
        notice = tr("正在安装并重启…", "Installing and restarting…")
        let shouldRestoreVisibility = !NSApp.isHidden
        var didRelaunch = false
        defer {
            installing = false
            if !didRelaunch && shouldRestoreVisibility { NSApp.unhide(nil) }
        }

        do {
            // The installer keeps this process alive until it verifies the new instance.
            NSApp.hide(nil)
            try await MacUpdateService.install(ready)
            didRelaunch = true
            self.ready = nil
            NSApp.terminate(nil)
        } catch MacUpdateInstallError.archiveInvalid {
            self.ready = nil
            notice = tr("更新包验证失败。请稍后重试。", "The update could not be verified. Try again later.")
        } catch MacUpdateInstallError.rollbackFailed(let backup) {
            notice = tr("无法恢复更新前的版本。备份位于 ", "Couldn't restore the previous version. Backup: ") + backup.path
        } catch {
            notice = tr("无法替换当前版本。请确认 Nosce Island 安装在可写的位置。", "Could not replace the current version. Make sure Nosce Island is installed in a writable location.")
        }
    }
}
