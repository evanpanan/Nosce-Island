import SwiftUI
import AppKit

@main struct NosceIslandMacApp: App {
    @NSApplicationDelegateAdaptor(MacAppDelegate.self) private var delegate
    @StateObject private var store = MacMarketStore()
    @StateObject private var updates = MacUpdateStore()
    @AppStorage(IslandLanguage.preference) private var language = "system"
    @Environment(\.openWindow) private var openWindow
    var body: some Scene {
        let locale = IslandLanguage.locale(for: language)
        Window("Nosce Island", id: "watchlist") {
            MacMainView(store: store).environmentObject(updates).environment(\.locale, locale).preferredColorScheme(store.colorScheme)
                .frame(minWidth: 750, minHeight: 480).task { startWatching() }
        }.defaultSize(width: 1050, height: 650)
            .commands { CommandGroup(after: .appInfo) {
                Button(tr("检查更新…", "Check for Updates…")) { Task { await updates.check(manual: true) } }.disabled(updates.checking)
            }; CommandGroup(replacing: .appSettings) {
                Button(tr("设置…", "Settings…")) { openWindow(id: "preferences") }
                    .keyboardShortcut(",", modifiers: [.command])
            }; CommandGroup(after: .windowArrangement) {
                Button(tr("显示／隐藏悬浮卡片", "Toggle floating card")) { store.floatingVisible.toggle() }.keyboardShortcut("f", modifiers: [.command, .shift])
            } }
        MenuBarExtra { MacMenuView(store: store).environmentObject(updates).environment(\.locale, locale).preferredColorScheme(store.colorScheme).task { startWatching() } } label: {
            // MenuBarExtra bridges a native title and icon, not an arbitrary HStack.
            // Keep symbol and price in one Text so the price cannot be dropped.
            Label {
                Text(menuText + (updates.shouldShowBanner ? " ↑" : "")).monospacedDigit().fixedSize()
            } icon: {
                Image(nsImage: menuIcon)
            }.labelStyle(.titleAndIcon)
                .accessibilityLabel(menuText + ", " + menuHealth.label + (updates.shouldShowBanner ? tr("，有软件更新", ", update available") : "")).task { startWatching() }
        }.menuBarExtraStyle(.window)
        Window(tr("Nosce Island 设置", "Nosce Island Settings"), id: "preferences") {
            MacSettingsView(store: store).environmentObject(updates).environment(\.locale, locale).preferredColorScheme(store.colorScheme)
        }.windowResizability(.contentSize)
    }
    private func startWatching() {
        guard !delegate.requiresInstallation else { return }
        delegate.store = store
        store.start()
        updates.start()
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
    private var menuHealth: QuoteHealth { store.health(for: store.primary.id) }
    private var menuText: String {
        let marker: String
        switch menuHealth {
        case .current: marker = ""
        case .connecting: marker = " …"
        case .reconnecting: marker = " ↻"
        case .outdated: marker = " ◷"
        }
        let item = store.primary
        guard let quote = store.quotes[item.id] else { return item.symbol + " —" + marker }
        let price: String
        if quote.price < 0.0001 {
            price = quote.compactPrice + (quote.currency == "USDT" ? " USDT" : "")
        } else {
            let amount = quote.price.formatted(.number.locale(Locale(identifier: "en_US")).precision(.fractionLength(quote.price < 1 ? 4 : 2)))
            price = (quote.currency == "USD" ? "$" : quote.currency == "HKD" ? "HK$" : "") + amount + (quote.currency == "USDT" ? " USDT" : "")
        }
        return item.symbol + " " + price + marker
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
    private var displayedRows = 0
    private let frameName = "NosceIslandCompactFloatingCard"

    init(store: MacMarketStore) { self.store = store }

    func update() {
        guard let store else { return }
        if !store.floatingVisible { panel?.orderOut(nil); return }
        let count = store.displayItems.count
        let height = MacFloatingView.height(for: count)
        if panel == nil {
            let window = NSPanel(contentRect: NSRect(x: 160, y: 220, width: MacFloatingView.width, height: height),
                styleMask: [.titled, .closable, .resizable, .nonactivatingPanel, .fullSizeContentView], backing: .buffered, defer: false)
            window.title = "Nosce Island"
            window.titleVisibility = .hidden; window.titlebarAppearsTransparent = true
            window.hidesOnDeactivate = false; window.isReleasedWhenClosed = false
            window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
            window.minSize = NSSize(width: MacFloatingView.minimumWidth, height: MacFloatingView.height(for: 1))
            window.maxSize = NSSize(width: 520, height: 680)
            window.delegate = self
            let content = NSHostingView(rootView: MacFloatingView(store: store))
            content.sizingOptions = []
            window.contentView = content
            if !window.setFrameUsingName(frameName), window.setFrameUsingName("NosceIslandFloatingCard") {
                var frame = window.frame
                frame.origin.y = frame.maxY - height
                frame.size = NSSize(width: MacFloatingView.width, height: height)
                window.setFrame(window.constrainFrameRect(frame, to: window.screen), display: false)
            }
            window.setFrameAutosaveName(frameName)
            displayedRows = count
            panel = window
        } else if let window = panel, count != displayedRows {
            var frame = window.frame
            frame.origin.y = frame.maxY - height
            frame.size.height = height
            displayedRows = count
            window.setFrame(window.constrainFrameRect(frame, to: window.screen), display: true)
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


// Checks published GitHub betas, with the website manifest as a fallback.
@MainActor final class MacUpdateStore: ObservableObject {
    @Published private(set) var available: MacUpdateRelease?
    @Published private(set) var checking = false
    @Published private(set) var installing = false
    @Published private(set) var notice: String?
    @Published private(set) var transfer: MacUpdateTransfer?
    private var downloadID: UUID?
    @Published private var deferredUntil = UserDefaults.standard.object(forKey: "mac.deferredUpdateUntil") as? Date
    private var deferredVersion = UserDefaults.standard.string(forKey: "mac.deferredUpdate")

    var shouldShowBanner: Bool {
        guard let available else { return false }
        return available.version != deferredVersion || Date() >= (deferredUntil ?? .distantPast)
    }

    private var timer: Timer?
    private var activation: NSObjectProtocol?
    private var lastCheck: Date?
    private var lastCheckFailed = false
    private let interval: TimeInterval = 6 * 60 * 60
    private let retryInterval: TimeInterval = 15 * 60
    private static let releasesURL = URL(string: "https://api.github.com/repos/evanpanan/Nosce-Island/releases?per_page=50")!
    private static let manifestURL = URL(string: "https://island.nosce.xyz/site-assets/mac-release.json")!

    func start() {
        guard timer == nil else { return }
        Task { await check() }
        timer = Timer.scheduledTimer(withTimeInterval: retryInterval, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.checkIfDue() }
        }
        activation = NotificationCenter.default.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in await self?.checkIfDue() }
        }
    }

    private func checkIfDue() async {
        let delay = lastCheckFailed ? retryInterval : interval
        guard Date().timeIntervalSince(lastCheck ?? .distantPast) >= delay else { return }
        await check()
    }

    func check(manual: Bool = false) async {
        guard !checking, !installing else { return }
        checking = true
        defer {
            checking = false
            lastCheck = Date()
        }
        do {
            let releases = try await fetchReleases()
            let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0.0.0"
            let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0"
            let system = ProcessInfo.processInfo.operatingSystemVersion
            let newer = releases.filter { $0.isNewer(than: version, build: build) }
            available = newer.first { $0.supports(system) }
            if available != nil {
                notice = nil
            } else if let incompatible = newer.first {
                notice = tr("新版需要 macOS ", "The update requires macOS ") + incompatible.minimum_macos
            } else {
                notice = lastCheckFailed ? unavailableNotice : tr("已是最新版本", "You're up to date")
            }
        } catch {
            // Keep an already discovered update visible during a transient outage.
            lastCheckFailed = true
            notice = unavailableNotice
        }
        if manual { showResult() }
    }

    private var unavailableNotice: String {
        tr("暂时无法检查更新，请稍后重试。", "Couldn't check for updates. Try again later.")
    }

    private func fetchReleases() async throws -> [MacUpdateRelease] {
        do {
            let data = try await fetch(Self.releasesURL, limit: 2 * 1024 * 1024)
            let releases = try MacUpdateRelease.publishedBetas(in: data)
            lastCheckFailed = false
            return releases
        } catch {
            lastCheckFailed = true
            if let available { return [available] }
            let data = try await fetch(Self.manifestURL, limit: 65536)
            let release = try JSONDecoder().decode(MacUpdateRelease.self, from: data)
            guard release.downloadURL != nil else { throw URLError(.badServerResponse) }
            return [release]
        }
    }

    private func fetch(_ url: URL, limit: Int) async throws -> Data {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        request.setValue(url == Self.releasesURL ? "application/vnd.github+json" : "application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await URLSession.shared.data(for: request)
        guard let response = response as? HTTPURLResponse, response.statusCode == 200, response.url == url, data.count <= limit else {
            throw URLError(.badServerResponse)
        }
        return data
    }

    func deferUpdate() {
        guard let version = available?.version else { return }
        deferredVersion = version
        let until = Date().addingTimeInterval(24 * 60 * 60)
        deferredUntil = until
        UserDefaults.standard.set(version, forKey: "mac.deferredUpdate")
        UserDefaults.standard.set(until, forKey: "mac.deferredUpdateUntil")
    }

    func install() async {
        guard !installing, !checking, let release = available,
              let bundleID = Bundle.main.bundleIdentifier else { return }
        guard release.updateArchive != nil else {
            notice = tr("此版本的应用内更新包尚未就绪。", "The in-app update is not ready yet.")
            return
        }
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
        let work = FileManager.default.temporaryDirectory.appendingPathComponent(id.uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: work) }

        do {
            try FileManager.default.createDirectory(at: work, withIntermediateDirectories: false,
                                                    attributes: [.posixPermissions: 0o700])
            downloadID = id
            transfer = MacUpdateTransfer()
            notice = nil
            let archive = try await MacUpdateInstaller.download(release, to: work) { [weak self] progress in
                Task { @MainActor in
                    guard let self, self.downloadID == id,
                          progress.received >= (self.transfer?.received ?? 0) else { return }
                    self.transfer = progress
                }
            }
            downloadID = nil
            transfer = nil
            notice = tr("正在验证更新…", "Verifying update…")
            let validated = try await Task.detached(priority: .userInitiated) {
                try MacUpdateInstaller.prepare(archive, in: work, release: release, bundleID: bundleID)
            }.value

            let folder = installed.deletingLastPathComponent()
            notice = tr("等待确认安装位置…", "Waiting for installation permission…")
            guard let selected = await authorizeInstallation(in: folder) else {
                notice = nil
                return
            }
            guard selected.resolvingSymlinksInPath().path == folder.path else { throw MacUpdateInstallError.wrongFolder }
            let hasScope = selected.startAccessingSecurityScopedResource()
            defer { if hasScope { selected.stopAccessingSecurityScopedResource() } }

            notice = tr("正在安装并重启…", "Installing and restarting…")
            let staged = try await Task.detached(priority: .userInitiated) {
                try MacUpdateInstaller.stage(validated, nextTo: installed, release: release, bundleID: bundleID)
            }.value
            try await MacUpdateInstaller.relaunch(installed, staged: staged)
            NSApp.terminate(nil)
        } catch MacUpdateInstallError.wrongFolder {
            notice = tr("请选择当前 Nosce Island 所在的文件夹。", "Choose the folder containing the current copy of Nosce Island.")
        } catch MacUpdateInstallError.archiveInvalid {
            notice = tr("更新包验证失败。请稍后重试。", "The update could not be verified. Try again later.")
        } catch MacUpdateInstallError.rollbackFailed(let backup) {
            notice = tr("无法恢复更新前的版本。备份位于 ", "Couldn't restore the previous version. Backup: ") + backup.path
        } catch {
            notice = tr("更新未完成，当前版本已保留。请重试或确认安装权限。", "The current version was kept. Try again or check the installation permissions.")
        }
    }

    private func authorizeInstallation(in folder: URL) async -> URL? {
        let panel = NSOpenPanel()
        panel.directoryURL = folder
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.canCreateDirectories = false
        panel.prompt = tr("授权并安装", "Allow and Install")
        panel.message = tr("授权更新此文件夹中的 Nosce Island。", "Allow the update to replace Nosce Island in this folder.")
        NSApp.activate(ignoringOtherApps: true)
        let response = await withCheckedContinuation { continuation in
            panel.begin { continuation.resume(returning: $0) }
        }
        return response == .OK ? panel.url : nil
    }

    private func showResult() {
        let alert = NSAlert()
        if let release = available {
            alert.messageText = tr("发现新版本 ", "Update available: ") + release.version
            alert.informativeText = tr("更新会在 Nosce Island 内下载和验证，安装完成后重新打开。", "Nosce Island will download and verify the update, then reopen after installation.")
            alert.addButton(withTitle: tr("安装更新", "Install Update"))
            alert.addButton(withTitle: tr("稍后", "Later"))
        } else {
            alert.messageText = notice ?? tr("已是最新版本", "You're up to date")
            alert.addButton(withTitle: tr("好", "OK"))
        }
        NSApp.activate(ignoringOtherApps: true)
        let result = alert.runModal()
        guard available != nil else { return }
        if result == .alertFirstButtonReturn { Task { await install() } }
        if result == .alertSecondButtonReturn { deferUpdate() }
    }
}
