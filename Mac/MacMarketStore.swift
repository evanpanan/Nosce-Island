import SwiftUI
import AppKit
import Network
import ServiceManagement
import Combine

// Price ticks should invalidate quote surfaces without rebuilding the entire window.
final class MacQuoteUpdates: ObservableObject {
    let objectWillChange = ObservableObjectPublisher()
}


@MainActor final class MacMarketStore: ObservableObject {
    @Published private(set) var catalog: [Instrument] = [Instrument(id: "hl:BTC")] {
        didSet { instrumentsByID = Dictionary(catalog.map { ($0.id, $0) }, uniquingKeysWith: { _, last in last }) }
    }
    private var instrumentsByID: [String: Instrument] = [:]
    @Published private(set) var watchlist: MacWatchlist
    let priceUpdates = MacQuoteUpdates()
    private(set) var quotes: [String: IslandQuote] = [:] { willSet { priceUpdates.objectWillChange.send() } }
    private var livePriceChanges: [String: Double] = [:]
    private var pendingQuotes: [String: IslandQuote] = [:]
    private var quoteUpdate: Task<Void, Never>?
    private struct ChartTrade {
        let id: String
        let price: Double
        let change: Double?
    }
    private var chartTrade: ChartTrade? { willSet { priceUpdates.objectWillChange.send() } }
    private var chartTradeReceivedAt = Date.distantPast
    weak var chartWindow: NSWindow?
    private(set) var errors: [String: String] = [:] { willSet { priceUpdates.objectWillChange.send() } }
    @Published private(set) var catalogRevision = 0
    @Published private(set) var loadingCatalog = false
    @Published private(set) var catalogNotice: String?
    @Published private(set) var stockUnavailable = false
    @Published private(set) var isPro = false
    private var now = Date()
    @Published private var rotationSlot = 0
    @Published var appearance = UserDefaults.standard.string(forKey: "mac.appearance") ?? "system" {
        didSet { UserDefaults.standard.set(appearance, forKey: "mac.appearance") }
    }
    @Published var redUp = UserDefaults.standard.bool(forKey: "mac.redUp") {
        didSet { UserDefaults.standard.set(redUp, forKey: "mac.redUp") }
    }
    @Published var rotate = UserDefaults.standard.bool(forKey: "mac.rotate") {
        didSet { UserDefaults.standard.set(rotate, forKey: "mac.rotate") }
    }
    @Published var floatingVisible = UserDefaults.standard.bool(forKey: "mac.floatingVisible") {
        didSet { UserDefaults.standard.set(floatingVisible, forKey: "mac.floatingVisible"); panel?.update() }
    }
    @Published var floatingPinned = UserDefaults.standard.object(forKey: "mac.floatingPinned") as? Bool ?? true {
        didSet { UserDefaults.standard.set(floatingPinned, forKey: "mac.floatingPinned"); panel?.update() }
    }
    @Published var floatingLocked = UserDefaults.standard.bool(forKey: "mac.floatingLocked") {
        didSet { UserDefaults.standard.set(floatingLocked, forKey: "mac.floatingLocked"); panel?.update() }
    }
    @Published var floatingIsland = UserDefaults.standard.bool(forKey: "mac.floatingIsland") {
        didSet { UserDefaults.standard.set(floatingIsland, forKey: "mac.floatingIsland"); panel?.update() }
    }
    @Published var floatingOpacity = max(0.4, min(1, UserDefaults.standard.object(forKey: "mac.floatingOpacity") as? Double ?? 0.95)) {
        didSet { UserDefaults.standard.set(floatingOpacity, forKey: "mac.floatingOpacity"); panel?.updateOpacity() }
    }
    @Published private(set) var loginEnabled = false
    @Published private(set) var loginApprovalRequired = false
    @Published var loginNotice: String?
    @Published var actionNotice: String?
    @Published private(set) var removal: WatchlistRemoval?
    private let api = NosceAPI()
    lazy var commerce: CommerceStore = {
        let commerce = CommerceStore(api: api)
        commerce.onAccessChange = { [weak self] date in self?.applyExpiry(date) }
        commerce.readFavorites = { [weak self] in self?.watchlist.ids ?? [] }
        commerce.applyFavorites = { [weak self] ids in
            guard let self, MacWatchlist(ids).ids == ids else { return false }
            self.removal = nil
            self.watchlist = MacWatchlist(ids)
            self.saveSelection(sync: false)
            return true
        }
        return commerce
    }()
    private var expiry: Date?
    private var catalogTask: Task<Void, Never>?
    private var feedTasks: [Task<Void, Never>] = []
    private var clockTask: Task<Void, Never>?
    private var accountTask: Task<Void, Never>?
    private var observers: [NSObjectProtocol] = []
    private let monitor = NWPathMonitor()
    private var lastPath: NWPath?
    @Published private var connected = true
    @Published private var sleeping = false
    private var started = false
    private(set) var panel: FloatingPanelController?
    var openWatchlist: (() -> Void)?
    @Published private(set) var trendInstrument: Instrument?

    func requestTrend(_ item: Instrument) {
        trendInstrument = item
    }
    var activeIDs: [String] { watchlist.ids }
    var watchlistBreadth: (rising: Int, falling: Int) {
        guard connected, !sleeping else { return (0, 0) }
        return activeIDs.reduce(into: (rising: 0, falling: 0)) { result, id in
            guard errors[id] == nil, let up = quotes[id]?.breadthDirection(at: now) else { return }
            if up { result.rising += 1 } else { result.falling += 1 }
        }
    }
    var activeItems: [Instrument] { activeIDs.map(instrument) }
    @Published var hiddenFloating = Set(UserDefaults.standard.stringArray(forKey: "mac.hiddenFloating") ?? []) {
        didSet {
            UserDefaults.standard.set(Array(hiddenFloating), forKey: "mac.hiddenFloating")
            panel?.update()
        }
    }
    var overlayTitle: String {
        floatingIsland ? tr("灵动岛", "Dynamic Island") : tr("悬浮卡片", "Floating card")
    }
    var floatingItems: [Instrument] {
        watchlist.floatingIDs(isPro: isPro, excluding: hiddenFloating).map(instrument)
    }
    var savedItems: [Instrument] { watchlist.ids.map(instrument) }
    var primary: Instrument {
        let items = watchlist.floatingIDs(isPro: isPro).map(instrument)
        let index = isPro && rotate ? rotationSlot % max(items.count, 1) : 0
        return items.isEmpty ? Instrument(id: "hl:BTC") : items[index]
    }
    var colorScheme: ColorScheme? { appearance == "dark" ? .dark : appearance == "light" ? .light : nil }
    init() {
        rotationSlot = Int(now.timeIntervalSince1970 / 6)
        watchlist = MacWatchlist(UserDefaults.standard.stringArray(forKey: "mac.watchlist") ?? ["hl:BTC"])
        if let data = UserDefaults.standard.data(forKey: "mac.catalog"), let cached = try? JSONDecoder().decode([Instrument].self, from: data) { catalog = cached }
        instrumentsByID = Dictionary(catalog.map { ($0.id, $0) }, uniquingKeysWith: { _, last in last })
    }
    func health(for id: String) -> QuoteHealth {
        QuoteHealth(quote: displayedQuote(for: id), at: now,
                    reconnecting: !connected || sleeping || errors[id] != nil)
    }

    func syncChartTrade(id: String, point: MarketTrendPoint?) {
        guard chartWindowIsVisible else { return }
        guard let point else {
            if let chartTrade, chartTrade.id != id { self.chartTrade = nil }
            return
        }
        let previous = currentChartTrade(for: id)
        // Keep the receipt time current without notifying price observers on an unchanged tick.
        chartTradeReceivedAt = min(Date(), point.time)
        guard previous?.price != point.close else { return }
        chartTrade = ChartTrade(id: id, price: point.close, change: previous.map { point.close - $0.price })
    }

    func clearChartTrade(for window: NSWindow) {
        guard chartWindow === window, chartTrade != nil else { return }
        chartTrade = nil
    }

    private var chartWindowIsVisible: Bool {
        guard let chartWindow else { return false }
        return chartWindow.isVisible && !chartWindow.isMiniaturized
    }

    private func currentChartTrade(for id: String) -> ChartTrade? {
        guard chartWindowIsVisible, let trade = chartTrade, trade.id == id else { return nil }
        return trade
    }

    func displayedQuote(for id: String) -> IslandQuote? {
        guard let trade = currentChartTrade(for: id), let source = MarketTrendHistory.source(for: id) else {
            return quotes[id]
        }
        let item = instrument(id)
        let change = quotes[id].flatMap { $0.isStale(at: now) ? nil : $0.change }
        return IslandQuote(id: id, symbol: item.symbol, price: trade.price, change: change,
                           currency: MarketTrendHistory.currency(for: item),
                           updatedAt: chartTradeReceivedAt, receivedAt: chartTradeReceivedAt,
                           source: source, basis: "trade", delaySeconds: 0, marketState: "open")
    }
    func instrument(_ id: String) -> Instrument { instrumentsByID[id] ?? Instrument(id: id) }
    func start() {
        guard !started else { return }; started = true
        panel = FloatingPanelController(store: self); panel?.update()
        let center = NSWorkspace.shared.notificationCenter
        observers.append(center.addObserver(forName: NSWorkspace.willSleepNotification, object: nil, queue: .main) { [weak self] _ in Task { @MainActor in self?.setSleeping(true) } })
        observers.append(center.addObserver(forName: NSWorkspace.didWakeNotification, object: nil, queue: .main) { [weak self] _ in Task { @MainActor in self?.setSleeping(false) } })
        monitor.pathUpdateHandler = { [weak self] path in Task { @MainActor in
            guard let self else { return }
            let online = path.status == .satisfied
            let changedPath = self.lastPath.map { $0 != path } ?? false
            self.lastPath = path
            if self.connected != online || (online && changedPath) {
                self.markReconnecting(Set(self.activeIDs))
                self.connected = online
                self.restartFeeds()
            }
        } }
        monitor.start(queue: DispatchQueue(label: "NosceIsland.Network"))
        restartFeeds(); reloadCatalog()
        clockTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                let date = Date()
                let slot = Int(date.timeIntervalSince1970 / 6)
                let rotationChanged = self.isPro && self.rotate && self.rotationSlot != slot
                let freshnessChanged = self.quotes.values.contains { $0.isStale(at: self.now) != $0.isStale(at: date) }
                self.now = date
                if rotationChanged { self.rotationSlot = slot }
                else if freshnessChanged { self.priceUpdates.objectWillChange.send() }
                if self.isPro, self.expiry.map({ $0 <= date }) ?? true { self.applyExpiry(nil) }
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
        quoteUpdate?.cancel()
        quoteUpdate = nil
        pendingQuotes.removeAll()
        feedTasks.forEach { $0.cancel() }; feedTasks.removeAll()
        monitor.cancel()
        observers.forEach { NSWorkspace.shared.notificationCenter.removeObserver($0) }; observers.removeAll()
    }
    private func setSleeping(_ value: Bool) {
        if value { markReconnecting(Set(activeIDs)) }
        sleeping = value
        now = Date()
        restartFeeds()
    }
    private func applyExpiry(_ date: Date?) {
        expiry = date
        let next = expiry.map { $0 > Date() } ?? false
        if next != isPro { isPro = next; restartFeeds(); panel?.update() }
    }
    func toggle(_ item: Instrument) {
        let index = watchlist.ids.firstIndex(of: item.id)
        var next = watchlist
        guard next.toggle(item.id) else { return }
        watchlist = next; saveSelection()
        if let index {
            removal = WatchlistRemoval(id: item.id, symbol: item.symbol, index: index)
        } else if removal?.id == item.id {
            removal = nil
        }
    }

    func undoRemoval() {
        guard let removal else { return }
        if let restored = removal.restoring(to: watchlist.ids) {
            watchlist = MacWatchlist(restored)
            self.removal = nil
            saveSelection()
        } else if Date() >= removal.expiresAt {
            self.removal = nil
        }
    }

    func dismissRemoval(_ removal: WatchlistRemoval) {
        if self.removal == removal { self.removal = nil }
    }

    func move(_ id: String, before target: String) { watchlist.move(id, before: target); saveSelection() }
    func move(_ id: String, onto target: String) {
        let previous = watchlist
        watchlist.move(id, onto: target)
        if previous != watchlist { saveSelection() }
    }
    private func saveSelection(sync: Bool = true) {
        UserDefaults.standard.set(watchlist.ids, forKey: "mac.watchlist")
        if sync, commerce.deviceAccess != nil { commerce.reconcileWatchlist() }
        livePriceChanges = livePriceChanges.filter { watchlist.ids.contains($0.key) }
        actionNotice = nil; restartFeeds(); panel?.update()
    }
    func reloadCatalog() {
        guard !loadingCatalog else { return }
        loadingCatalog = true; catalogNotice = nil
        catalogTask = Task { [weak self] in
            guard let self else { return }
            defer { self.loadingCatalog = false }
            var merged = Dictionary(self.catalog.map { ($0.id, $0) }, uniquingKeysWith: { _, new in new })
            async let okx = try? PublicMarketFeed.okxDirectory()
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
            if let list = await okx, !list.isEmpty {
                merged = merged.filter { !$0.key.hasPrefix("okx:") }
                for item in list { merged[item.id] = item }
                received = true
            }
            self.publishCatalog(merged)
            do {
                let (items, enabled) = try await self.api.catalog()
                if !enabled || items.contains(where: { $0.id.hasPrefix("stock:") }) {
                    merged = merged.filter { !$0.key.hasPrefix("stock:") }
                }
                for item in items { merged[item.id] = item }
                self.stockUnavailable = ["restricted", "not_configured", "unavailable"].contains(self.api.stockStatus)
                received = true
            } catch { self.stockUnavailable = true }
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
    func acceptStockQuote(_ quote: IslandQuote) {
        guard quote.source == YahooEquities.source else { return }
        accept(quote, allowed: [quote.id])
    }
    private func accept(_ quote: IslandQuote, allowed: Set<String>) {
        guard allowed.contains(quote.id), activeIDs.contains(quote.id) else { return }
        let old = pendingQuotes[quote.id] ?? quotes[quote.id]
        if let old, !quote.supersedes(old) { return }
        livePriceChanges[quote.id] = quote.livePriceChange(from: old, lastMovement: livePriceChanges[quote.id])
        pendingQuotes[quote.id] = quote
        guard quoteUpdate == nil else { return }
        quoteUpdate = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(100)) } catch { return }
            guard let self else { return }
            let pending = pendingQuotes
            pendingQuotes.removeAll(keepingCapacity: true)
            quoteUpdate = nil
            quotes.merge(pending) { _, latest in latest }
            if pending.keys.contains(where: { self.errors[$0] != nil }) {
                errors = errors.filter { pending[$0.key] == nil }
            }
        }
    }
    func restartFeeds() {
        quoteUpdate?.cancel()
        quoteUpdate = nil
        pendingQuotes.removeAll(keepingCapacity: true)
        feedTasks.forEach { $0.cancel() }; feedTasks.removeAll()
        guard started, !sleeping, connected else { return }
        let publicItems = activeItems.filter { !$0.id.hasPrefix("stock:") }
        // Separate providers so an unavailable exchange cannot interrupt another provider.
        for prefix in ["hl:", "bn:", "okx:"] {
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
                        self?.markReconnecting(ids)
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
                        self.markReconnecting(allowed.subtracting(frame.quotes.map(\.id)))
                        delay = max(15, frame.refreshAfterSeconds ?? 15)
                    } catch {
                        guard !Task.isCancelled else { return }
                        self.markReconnecting(Set(stockIDs))
                    }
                    do { try await Task.sleep(for: .seconds(delay)) } catch { return }
                }
            })
        }
    }
    private func markReconnecting(_ ids: Set<String>) {
        let new = ids.filter { errors[$0] == nil }
        guard !new.isEmpty else { return }
        errors.merge(new.map { ($0, tr("正在重新连接", "Reconnecting")) }) { current, _ in current }
    }

    func livePriceColor(for id: String) -> Color {
        let movement = currentChartTrade(for: id).map(\.change) ?? livePriceChanges[id]
        let tone = IslandQuote.priceTone(change: movement, redUp: redUp)
        if tone == .neutral && health(for: id) == .current { return .primary }
        return MarketPalette.price(tone)
    }

    func color(_ change: Double?) -> Color {
        MarketPalette.price(IslandQuote.priceTone(change: change, redUp: redUp))
    }
    func setLogin(_ enabled: Bool) {
        loginNotice = nil
        do {
            if enabled { try SMAppService.mainApp.register() } else { try SMAppService.mainApp.unregister() }
        } catch { loginNotice = error.localizedDescription }
        refreshLoginStatus()
    }
    func refreshLoginStatus() {
        let status = SMAppService.mainApp.status
        if loginEnabled != (status == .enabled) { loginEnabled = status == .enabled }
        if loginApprovalRequired != (status == .requiresApproval) { loginApprovalRequired = status == .requiresApproval }
    }
}
