import SwiftUI
import AppKit
import Network
import ServiceManagement

func tr(_ chinese: String, _ english: String) -> String {
    Locale.preferredLanguages.first?.hasPrefix("zh") == true ? chinese : english
}

@MainActor final class MacMarketStore: ObservableObject {
    @Published private(set) var catalog: [Instrument] = [Instrument(id: "hl:BTC")]
    @Published private(set) var watchlist: MacWatchlist
    @Published private(set) var quotes: [String: IslandQuote] = [:]
    @Published private(set) var errors: [String: String] = [:]
    @Published private(set) var catalogRevision = 0
    @Published private(set) var loadingCatalog = false
    @Published private(set) var catalogNotice: String?
    @Published private(set) var stockNotice: String?
    @Published private(set) var isPro = false
    @Published private(set) var now = Date()
    @Published var appearance = UserDefaults.standard.string(forKey: "mac.appearance") ?? "system" { didSet { persistPreferences() } }
    @Published var redUp = UserDefaults.standard.bool(forKey: "mac.redUp") { didSet { persistPreferences() } }
    @Published var rotate = UserDefaults.standard.bool(forKey: "mac.rotate") { didSet { persistPreferences() } }
    @Published var floatingVisible = UserDefaults.standard.bool(forKey: "mac.floatingVisible") { didSet { persistPreferences(); panel?.update() } }
    @Published var floatingPinned = UserDefaults.standard.object(forKey: "mac.floatingPinned") as? Bool ?? true { didSet { persistPreferences(); panel?.update() } }
    @Published var floatingLocked = UserDefaults.standard.bool(forKey: "mac.floatingLocked") { didSet { persistPreferences(); panel?.update() } }
    @Published var floatingOpacity = max(0.4, min(1, UserDefaults.standard.object(forKey: "mac.floatingOpacity") as? Double ?? 0.95)) { didSet { persistPreferences(); panel?.update() } }
    @Published var loginEnabled = SMAppService.mainApp.status == .enabled
    @Published var loginNotice: String?
    @Published var actionNotice: String?
    private let api = NosceAPI()
    lazy var commerce: CommerceStore = {
        let commerce = CommerceStore(api: api)
        commerce.onProfileChange = { [weak self] profile in self?.applyProfile(profile) }
        return commerce
    }()
    private var expiry: Date?
    private var catalogTask: Task<Void, Never>?
    private var feedTasks: [Task<Void, Never>] = []
    private var clockTask: Task<Void, Never>?
    private var accountTask: Task<Void, Never>?
    private var observers: [NSObjectProtocol] = []
    private let monitor = NWPathMonitor()
    private var connected = true
    private var sleeping = false
    private var started = false
    private(set) var panel: FloatingPanelController?
    var openWatchlist: (() -> Void)?
    var activeIDs: [String] { watchlist.active(isPro: isPro) }
    var activeItems: [Instrument] { activeIDs.map(instrument) }
    var displayItems: [Instrument] { watchlist.display(isPro: isPro).map(instrument) }
    var savedItems: [Instrument] { watchlist.ids.map(instrument) }
    var primary: Instrument {
        let items = displayItems
        let index = isPro && rotate ? Int(now.timeIntervalSince1970 / 6) % max(items.count, 1) : 0
        return items.isEmpty ? Instrument(id: "hl:BTC") : items[index]
    }
    var colorScheme: ColorScheme? { appearance == "dark" ? .dark : appearance == "light" ? .light : nil }
    init() {
        watchlist = MacWatchlist(UserDefaults.standard.stringArray(forKey: "mac.watchlist") ?? ["hl:BTC"])
        if let data = UserDefaults.standard.data(forKey: "mac.catalog"), let cached = try? JSONDecoder().decode([Instrument].self, from: data) { catalog = cached }
    }
    func health(for id: String) -> QuoteHealth {
        guard connected, !sleeping else { return .outdated }
        return QuoteHealth(quote: quotes[id], at: now, reconnecting: errors[id] != nil)
    }
    func instrument(_ id: String) -> Instrument { catalog.first { $0.id == id } ?? Instrument(id: id) }
    func start() {
        guard !started else { return }; started = true
        panel = FloatingPanelController(store: self); panel?.update()
        let center = NSWorkspace.shared.notificationCenter
        observers.append(center.addObserver(forName: NSWorkspace.willSleepNotification, object: nil, queue: .main) { [weak self] _ in Task { @MainActor in self?.setSleeping(true) } })
        observers.append(center.addObserver(forName: NSWorkspace.didWakeNotification, object: nil, queue: .main) { [weak self] _ in Task { @MainActor in self?.setSleeping(false) } })
        monitor.pathUpdateHandler = { [weak self] path in Task { @MainActor in
            guard let self else { return }
            let online = path.status == .satisfied
            if self.connected != online { self.connected = online; self.restartFeeds() }
        } }
        monitor.start(queue: DispatchQueue(label: "NosceIsland.Network"))
        restartFeeds(); reloadCatalog()
        clockTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                self.now = Date()
                if self.isPro, self.expiry.map({ $0 <= self.now }) ?? true { self.applyProfile(nil) }
                do { try await Task.sleep(for: .seconds(1)) } catch { return }
            }
        }
        accountTask = Task { [weak self] in
            guard let self else { return }
            await self.commerce.start()
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(60)) } catch { return }
                guard !self.sleeping, self.connected else { continue }
                await self.commerce.refresh()
                if NSApp.isActive { try? await self.api.foregroundHeartbeat() }
            }
        }
    }
    func stop() {
        catalogTask?.cancel(); clockTask?.cancel(); accountTask?.cancel()
        feedTasks.forEach { $0.cancel() }; feedTasks.removeAll()
        monitor.cancel()
        observers.forEach { NSWorkspace.shared.notificationCenter.removeObserver($0) }; observers.removeAll()
    }
    private func setSleeping(_ value: Bool) { sleeping = value; now = Date(); restartFeeds() }
    private func applyProfile(_ profile: AccountProfile?) {
        expiry = profile?.pro == true ? profile?.expiresAt.map(Date.init(timeIntervalSince1970:)) : nil
        let next = expiry.map { $0 > Date() } ?? false
        if next != isPro { isPro = next; restartFeeds() }
    }
    private func persistPreferences() {
        let defaults = UserDefaults.standard
        defaults.set(appearance, forKey: "mac.appearance"); defaults.set(redUp, forKey: "mac.redUp")
        defaults.set(rotate, forKey: "mac.rotate"); defaults.set(floatingVisible, forKey: "mac.floatingVisible")
        defaults.set(floatingPinned, forKey: "mac.floatingPinned"); defaults.set(floatingLocked, forKey: "mac.floatingLocked")
        defaults.set(floatingOpacity, forKey: "mac.floatingOpacity")
    }
    func toggle(_ item: Instrument) {
        var next = watchlist
        guard next.toggle(item.id, isPro: isPro) else {
            actionNotice = tr("免费版最多 3 个自选，Pro 最多 8 个。", "Free supports 3 watchlist assets; Pro supports 8."); return
        }
        watchlist = next; saveSelection()
    }
    func move(_ id: String, before target: String) { watchlist.move(id, before: target); saveSelection() }
    private func saveSelection() {
        UserDefaults.standard.set(watchlist.ids, forKey: "mac.watchlist")
        actionNotice = nil; restartFeeds()
    }
    func reloadCatalog() {
        guard !loadingCatalog else { return }
        loadingCatalog = true; catalogNotice = nil
        catalogTask = Task { [weak self] in
            guard let self else { return }
            defer { self.loadingCatalog = false }
            var merged = Dictionary(self.catalog.map { ($0.id, $0) }, uniquingKeysWith: { _, new in new })
            var received = false
            if let meta = try? await PublicMarketFeed.info(["type":"meta"], as: HLMeta.self) {
                for asset in meta.universe where asset.isDelisted != true {
                    let item = PublicMarketFeed.hlInstrument(asset.name, dex: ""); merged[item.id] = item
                }; received = true
            }
            guard !Task.isCancelled else { return }
            self.publishCatalog(merged)
            if let data = try? await PublicMarketFeed.get("/fapi/v1/exchangeInfo"), let exchange = try? JSONDecoder().decode(PublicMarketFeed.BinanceExchange.self, from: data) {
                for asset in exchange.symbols { if let item = asset.instrument { merged[item.id] = item } }; received = true
            }
            guard !Task.isCancelled else { return }
            self.publishCatalog(merged)
            do {
                let (items, _) = try await self.api.catalog()
                for item in items { merged[item.id] = item }
                switch self.api.stockStatus {
                case "restricted": self.stockNotice = tr("这台 Mac 尚未获得美股个人测试权限。请在设置中复制用户编号并在后台授权。", "This Mac is not authorized for personal US testing. Copy its user ID in Settings and authorize it in admin.")
                case "not_configured": self.stockNotice = tr("美股个人测试尚未配置。", "Personal US stock testing is not configured.")
                case "unavailable": self.stockNotice = tr("美股目录暂不可用，请在后台检查 Alpaca 连接。", "The US stock catalog is unavailable. Check the Alpaca connection in admin.")
                default: self.stockNotice = nil
                }
                received = true
            } catch { self.stockNotice = tr("美股个人测试暂不可用，请在设置中查看设备编号。", "Personal US stock testing is unavailable. Check the device ID in Settings.") }
            guard !Task.isCancelled else { return }
            self.publishCatalog(merged)
            self.catalogNotice = received ? nil : tr("市场列表更新失败，稍后可重试。", "Could not update markets. Please retry later.")
            self.restartFeeds()
        }
    }
    private func publishCatalog(_ values: [String: Instrument]) {
        catalogRevision += 1
        catalog = values.values.sorted { $0.symbol == $1.symbol ? $0.id < $1.id : $0.symbol < $1.symbol }
        if let data = try? JSONEncoder().encode(catalog) { UserDefaults.standard.set(data, forKey: "mac.catalog") }
    }
    private func accept(_ quote: IslandQuote, allowed: Set<String>) {
        guard allowed.contains(quote.id), activeIDs.contains(quote.id) else { return }
        if let old = quotes[quote.id], old.updatedAt > quote.updatedAt { return }
        quotes[quote.id] = quote; errors[quote.id] = nil
    }
    func restartFeeds() {
        feedTasks.forEach { $0.cancel() }; feedTasks.removeAll()
        guard started, !sleeping, connected else { return }
        let publicItems = activeItems.filter { !$0.id.hasPrefix("stock:") }
        // Separate providers so an unavailable exchange cannot interrupt another provider.
        for prefix in ["hl:", "bn:"] {
            let items = publicItems.filter { $0.id.hasPrefix(prefix) }
            guard !items.isEmpty else { continue }
            let ids = Set(items.map(\.id))
            feedTasks.append(Task { [weak self] in
                var attempt = 0
                while !Task.isCancelled {
                    do {
                        try await PublicMarketFeed.stream(items) { [weak self] quote in
                            guard !Task.isCancelled else { return }; self?.accept(quote, allowed: ids)
                        }
                        try Task.checkCancellation()
                    } catch {
                        guard !Task.isCancelled else { return }
                        for id in ids { self?.errors[id] = tr("正在重新连接", "Reconnecting") }
                    }
                    attempt = min(attempt + 1, 5)
                    do { try await Task.sleep(for: .seconds(min(pow(2, Double(attempt)), 30))) } catch { return }
                }
            })
        }
        let stockIDs = activeIDs.filter { $0.hasPrefix("stock:") }
        if !stockIDs.isEmpty {
            feedTasks.append(Task { [weak self] in
                guard let self else { return }
                while !Task.isCancelled {
                    var delay = 15
                    do {
                        let frame = try await self.api.stockQuotes(symbols: stockIDs)
                        try Task.checkCancellation()
                        let allowed = Set(stockIDs)
                        for quote in frame.quotes { self.accept(quote, allowed: allowed) }
                        for id in allowed.subtracting(frame.quotes.map(\.id)) {
                            self.errors[id] = tr("美股行情暂不可用", "US stock data unavailable")
                        }
                        delay = max(15, frame.refreshAfterSeconds ?? 15)
                    } catch {
                        guard !Task.isCancelled else { return }
                        for id in stockIDs { self.errors[id] = tr("美股行情暂不可用", "US stock data unavailable") }
                    }
                    do { try await Task.sleep(for: .seconds(delay)) } catch { return }
                }
            })
        }
    }
    func color(_ change: Double?) -> Color {
        guard let change, change != 0 else { return .secondary }
        return (redUp ? change < 0 : change > 0) ? MarketPalette.accent : MarketPalette.loss
    }
    func setLogin(_ enabled: Bool) {
        loginNotice = nil
        do {
            if enabled { try SMAppService.mainApp.register() } else { try SMAppService.mainApp.unregister() }
        } catch { loginNotice = error.localizedDescription }
        refreshLoginStatus()
    }
    func refreshLoginStatus() {
        loginEnabled = SMAppService.mainApp.status == .enabled
        if SMAppService.mainApp.status == .requiresApproval {
            loginNotice = tr("请在系统设置中允许登录时启动。", "Allow launch at login in System Settings.")
        }
    }
}

enum MacTrendRange: String, CaseIterable, Identifiable {
    case day, week

    var id: Self { self }
    var label: String {
        self == .day ? tr("24 小时", "24 hours") : tr("7 天", "7 days")
    }
    var interval: String { self == .day ? "15m" : "4h" }
    var duration: TimeInterval { (self == .day ? 1 : 7) * 86_400 }
}

struct MacTrendPoint: Identifiable {
    var id: Date { time }
    let time: Date
    let close: Double
}

@MainActor enum MacTrendHistory {
    private struct HyperliquidClose: Decodable {
        let s: String
        let T: Int64
        let c: String
    }

    static func source(for id: String) -> String? {
        if id.hasPrefix("hl:") { return "Hyperliquid" }
        if id.hasPrefix("bn:") { return "Binance Futures" }
        return nil
    }

    static func load(_ id: String, range: MacTrendRange) async throws -> [MacTrendPoint] {
        guard source(for: id) != nil else { return [] }
        let instrument = String(id.dropFirst(3))
        let end = Date()
        let start = end.addingTimeInterval(-range.duration)
        let from = Int64(start.timeIntervalSince1970 * 1_000)
        let to = Int64(end.timeIntervalSince1970 * 1_000)
        var rows: [(Int64, String)] = []

        if id.hasPrefix("hl:") {
            let request: [String: Any] = [
                "coin": instrument, "interval": range.interval, "startTime": from, "endTime": to
            ]
            let candles = try await PublicMarketFeed.info(
                ["type": "candleSnapshot", "req": request], as: [HyperliquidClose].self)
            rows = candles.filter { $0.s == instrument }.map { ($0.T, $0.c) }
        } else {
            var url = URLComponents()
            url.path = "/fapi/v1/klines"
            url.queryItems = [
                URLQueryItem(name: "symbol", value: instrument),
                URLQueryItem(name: "interval", value: range.interval),
                URLQueryItem(name: "startTime", value: String(from)),
                URLQueryItem(name: "endTime", value: String(to))
            ]
            guard let path = url.string else { throw URLError(.badURL) }
            let data = try await PublicMarketFeed.get(path)
            guard let candles = try JSONSerialization.jsonObject(with: data) as? [[Any]] else {
                throw URLError(.cannotParseResponse)
            }
            rows = candles.compactMap { row in
                guard row.count > 6, let close = row[4] as? String, let time = row[6] as? NSNumber else { return nil }
                return (time.int64Value, close)
            }
        }

        var points: [Int64: MacTrendPoint] = [:]
        for (time, rawClose) in rows {
            guard (from...to).contains(time), let close = Double(rawClose), close.isFinite, close > 0 else { continue }
            points[time] = MacTrendPoint(time: Date(timeIntervalSince1970: Double(time) / 1_000), close: close)
        }
        return points.values.sorted { $0.time < $1.time }
    }
}
