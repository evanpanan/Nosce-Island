import SwiftUI
import AppKit
import UniformTypeIdentifiers
import ServiceManagement

private struct SidebarTab: View {
    let title: String
    let symbol: String
    let selected: Bool
    let action: () -> Void
    @State private var hovered = false

    var body: some View {
        Button(action: action) {
            VStack(spacing: 9) {
                HStack(spacing: 5) {
                    Image(systemName: symbol).imageScale(.small)
                    Text(title).lineLimit(1).minimumScaleFactor(0.74)
                }
                .font(.system(size: 13, weight: selected ? .semibold : .medium))
                .foregroundStyle(selected || hovered ? MarketPalette.accent : MarketPalette.muted)
                Capsule().fill(selected ? MarketPalette.accent : .clear)
                    .frame(width: 26, height: 3)
            }
            .padding(.top, 12)
            .frame(maxWidth: .infinity, minHeight: 46)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .onHover { hovered = $0 }
    }
}

private struct QuoteSelection: ViewModifier {
    let selected: Bool
    @State private var hovered = false

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 12)
            .background(selected ? MarketPalette.tint : hovered ? MarketPalette.rule.opacity(0.68) : Color.clear,
                        in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(alignment: .leading) {
                if selected { Capsule().fill(MarketPalette.accent).frame(width: 3, height: 24) }
            }
            .contentShape(Rectangle())
            .onHover { hovered = $0 }
            .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

struct MacAssetLogo: View {
    let item: Instrument
    var size: CGFloat = 30
    var assetName: String? {
        var symbol = item.symbol.uppercased()
        if item.id.hasPrefix("bn:"), symbol.hasSuffix("USDT"), symbol.count > 4 {
            symbol = String(symbol.dropLast(4))
        }
        if item.id.hasPrefix("stock:") || item.market == "US" {
            let stocks = ["AAPL":"AAPL", "TSLA":"TSLA", "NVDA":"NVDA", "MSFT":"MSFT", "GOOG":"GOOGL", "GOOGL":"GOOGL", "AMZN":"AMZN", "META":"META"]
            return stocks[symbol].map { "Asset-" + $0 }
        }
        guard item.market == "Crypto", !item.id.hasPrefix("stock:") else { return nil }
        let coins: Set<String> = ["BTC", "ETH", "SOL", "BNB", "XRP", "DOGE", "ADA", "AVAX", "LINK", "USDT", "USDC"]
        return coins.contains(symbol) ? "Asset-" + symbol : nil
    }
    var body: some View {
        Group {
            if let issuer = IssuerLogos.image(for: item.id) {
                Image(decorative: issuer, scale: 1).resizable().scaledToFit()
                    .padding(size * 0.07).background(Color.white)
            } else if let name = assetName {
                Image(name).renderingMode(.original).resizable().scaledToFit().background(.white)
            } else if let logo = MarketAssetLogos.image(for: item.id) {
                logo.resizable().scaledToFit().background(.white)
            } else if let stock = YahooEquities(item.id) {
                StockLogo(ticker: stock.ticker, size: size)
            } else {
                Text(String(item.symbol.prefix(2))).font(.system(size: size * 0.3, weight: .semibold))
                    .frame(maxWidth: .infinity, maxHeight: .infinity).background(.quaternary)
            }
        }.frame(width: size, height: size).clipShape(Circle()).accessibilityHidden(true)
    }
}

struct MacQuoteRow: View, Equatable {
    let item: Instrument
    let compact: Bool
    let quote: IslandQuote?
    let health: QuoteHealth
    let priceColor: Color
    let changeColor: Color

    @MainActor init(store: MacMarketStore, item: Instrument, compact: Bool = false) {
        self.item = item
        self.compact = compact
        quote = store.displayedQuote(for: item.id)
        health = store.health(for: item.id)
        priceColor = store.livePriceColor(for: item.id)
        changeColor = store.color(quote?.change)
    }

    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.item == rhs.item && lhs.compact == rhs.compact && lhs.health == rhs.health
            && lhs.priceColor == rhs.priceColor && lhs.changeColor == rhs.changeColor
            && lhs.quote?.price == rhs.quote?.price && lhs.quote?.currency == rhs.quote?.currency
            && lhs.quote?.change == rhs.quote?.change && lhs.quote?.basis == rhs.quote?.basis
            && lhs.quote?.source == rhs.quote?.source && lhs.quote?.delaySeconds == rhs.quote?.delaySeconds
            && (!lhs.compact || lhs.quote?.receivedAt == rhs.quote?.receivedAt)
    }

    private var rowPrice: String {
        guard let quote else { return item.missingPrice }
        guard !compact, quote.basis != "trade" else { return quote.formattedPrice }
        let amount = quote.price < 1
            ? quote.price.formatted(.number.precision(.significantDigits(1...6)))
            : quote.price.formatted(.number.precision(.fractionLength(2)))
        return amount + " " + quote.currency
    }

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            MacAssetLogo(item: item, size: compact ? 26 : 34)
            VStack(alignment: .leading, spacing: 5) {
                Text(item.symbol).font(compact ? .headline : .system(size: 15, weight: .bold)).foregroundStyle(MarketPalette.ink).lineLimit(1)
                if !compact {
                    Text(quote?.source ?? item.quoteSourceName)
                        .font(.caption).foregroundStyle(MarketPalette.muted)
                        .lineLimit(1).minimumScaleFactor(0.8)
                    if item.market != "Crypto" {
                        Text([item.typeLabel, quote?.delayLabel].compactMap { $0 }.joined(separator: " · ")).font(.caption2).foregroundStyle(MarketPalette.muted).lineLimit(1)
                    }
                    if health != .current && (quote != nil || !item.id.hasPrefix("stock:")) {
                        Text(health.label).font(.caption2).foregroundStyle(.secondary)
                            .lineLimit(1).minimumScaleFactor(0.8)
                    }
                } else if health == .current, let quote {
                    Text(quote.delayLabel ?? quote.lastReceivedLabel)
                        .font(.caption2.monospacedDigit()).foregroundStyle(.secondary)
                        .lineLimit(1).minimumScaleFactor(0.75)
                } else {
                    Text(health.label)
                        .font(.caption2).foregroundStyle(.secondary)
                        .lineLimit(1).minimumScaleFactor(0.75)
                        .help([quote?.delayLabel, quote?.lastReceivedLabel].compactMap { $0 }.joined(separator: " · "))
                }
            }
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 5) {
                Text(rowPrice).font(compact ? .body.monospacedDigit().weight(.semibold) : .title3.monospacedDigit().weight(.semibold))
                    .foregroundStyle(priceColor).lineLimit(1).minimumScaleFactor(0.65)
                    .help(quote?.basisLabel ?? "")
                if let quote, quote.change != nil {
                    Text(quote.changeWithPeriod).font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(changeColor).lineLimit(1).minimumScaleFactor(0.8)
                        .padding(.horizontal, 7).padding(.vertical, 3)
                        .background(changeColor.opacity(0.105), in: RoundedRectangle(cornerRadius: 6))
                }
            }
        }.padding(.vertical, compact ? 0 : 12).accessibilityElement(children: .combine)
    }
}

enum MacRightTab: Hashable { case watchlist, market, settings }

private struct MacLiveQuotes<Content: View>: View {
    @ObservedObject var updates: MacQuoteUpdates
    @ViewBuilder let content: () -> Content
    var body: some View { content() }
}

// Ignore updates for other instruments. Keep the chart's own stream and UI state live.
private struct MacTrendContent: View, Equatable {
    let store: MacMarketStore
    let item: Instrument
    let redUp: Bool
    let quote: IslandQuote?
    let sidebarShown: Bool
    @Binding var sidebarVisible: Bool

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.store === rhs.store && lhs.item == rhs.item && lhs.redUp == rhs.redUp &&
            lhs.quote == rhs.quote && lhs.sidebarShown == rhs.sidebarShown
    }

    var body: some View {
        MarketTrendView(item: item, plotHeight: nil, redUp: redUp, markQuote: quote,
                        onStockQuote: store.acceptStockQuote, sidebarVisible: $sidebarVisible,
                        onLatestTrade: { id, point in
                            guard (store.trendInstrument?.id ?? store.activeIDs.first ?? store.primary.id) == id else { return }
                            store.syncChartTrade(id: id, point: point)
                        })
    }
}

struct MacMainView: View {
    @ObservedObject var store: MacMarketStore
    @Binding var rightTab: MacRightTab
    @Binding var sidebarVisible: Bool
    @FocusState private var searchFocused: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @EnvironmentObject private var updates: MacUpdateStore
    @State private var search = ""
    @State private var market = "All"
    @StateObject private var stocks = StockBrowser()
    @AppStorage("marketSort") private var marketSort = MarketSort.marketCap
    @State private var rankings = MarketRankings.cached()
    @State private var checkingRankings = false
    @State private var checkedRankings = false
    @State private var dragging: String?
    @State private var dropTarget: String?
    @State private var showMembership = false
    @State private var matches: [Instrument] = []
    @State private var filterTask: Task<Void, Never>?
    @State private var showUpdateReminder = false
    private var displayedTrend: Instrument { store.trendInstrument ?? store.activeIDs.first.map(store.instrument) ?? store.primary }
    private var readyVersion: String? { updates.installing ? nil : updates.ready?.releaseVersion }

    var body: some View {
        VStack(spacing: 0) {
            GeometryReader { geometry in
                HStack(spacing: 0) {
                    trendPane.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    if sidebarVisible {
                        Rectangle().fill(MarketPalette.rule).frame(width: 1)
                        instrumentsPane
                            .frame(width: min(416, max(300, geometry.size.width * 0.32)))
                            .background(MarketPalette.paper)
                    }
                }
            }
            if let removal = store.removal {
                Divider()
                HStack(spacing: 8) {
                    Text(tr("已删除 ", "Removed ") + removal.symbol).lineLimit(1)
                    Button(tr("撤销", "Undo")) { store.undoRemoval() }.buttonStyle(.borderless)
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 16).padding(.vertical, 8)
                .task(id: removal) {
                    do { try await Task.sleep(for: .seconds(max(0, removal.expiresAt.timeIntervalSinceNow))) }
                    catch { return }
                    store.dismissRemoval(removal)
                }
            }
        }.tint(MarketPalette.accent)
            .onChange(of: search) { _ in filterMarkets() }
            .onChange(of: market) { _ in filterMarkets() }
            .onChange(of: marketSort) { _ in filterMarkets() }
            .onChange(of: store.catalogRevision) { _ in filterMarkets() }
            .task(id: readyVersion) {
                showUpdateReminder = false
                guard readyVersion != nil else { return }
                do { try await Task.sleep(for: .seconds(15)) } catch { return }
                guard !Task.isCancelled else { return }
                showUpdateReminder = true
            }
            .sheet(isPresented: $showMembership) { MacMembershipView(commerce: store.commerce) }
    }

    private var trendPane: some View {
        let item = displayedTrend
        return MacLiveQuotes(updates: store.priceUpdates) {
            let available = item.id.hasPrefix("stock:") || store.health(for: item.id) == .current
            MacTrendContent(store: store, item: item, redUp: store.redUp, quote: available ? store.quotes[item.id] : nil,
                            sidebarShown: sidebarVisible, sidebarVisible: $sidebarVisible).equatable()
        }
            .id(item.id)
            .padding(.horizontal, 16).padding(.top, 14).padding(.bottom, 9)
            .frame(maxHeight: .infinity, alignment: .topLeading)
            .background(MarketPalette.surface)
    }

    private var instrumentsPane: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 2) {
                SidebarTab(title: tr("自选", "Watchlist"), symbol: "star", selected: rightTab == .watchlist) {
                    rightTab = .watchlist
                }
                SidebarTab(title: tr("市场", "Markets"), symbol: "chart.bar", selected: rightTab == .market) {
                    rightTab = .market
                }
                SidebarTab(title: tr("设置", "Settings"), symbol: "slider.horizontal.3", selected: rightTab == .settings) {
                    rightTab = .settings
                }
            }
            .padding(.horizontal, 8)
            .padding(.bottom, 10)

            switch rightTab {
            case .watchlist: watchlistPane
            case .market: marketPane
            case .settings: MacSettingsView(store: store, membershipPresented: showMembership)
            }

            Divider()
            VStack(alignment: .trailing, spacing: 6) {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        floatingCardToggle.fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 0)
                        footerActions
                    }
                    HStack(spacing: 8) {
                        floatingCardToggle.labelsHidden()
                        Spacer(minLength: 0)
                        footerActions
                    }
                    VStack(alignment: .trailing, spacing: 8) {
                        floatingCardToggle.frame(maxWidth: .infinity, alignment: .leading)
                        footerActions
                    }
                }
                if showUpdateReminder, readyVersion != nil, updates.notice == nil {
                    Label(tr("更新已下载，可以安装并重启。", "Update downloaded. Ready to install and restart."),
                          systemImage: "checkmark.circle")
                        .font(.caption).foregroundStyle(MarketPalette.accent).multilineTextAlignment(.trailing)
                }
                if updates.available != nil, let notice = updates.notice {
                    Text(notice).font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
                        .multilineTextAlignment(.trailing)
                }
            }.padding(12).background(MarketPalette.surface)
            if let notice = store.actionNotice {
                Text(notice).font(.caption).foregroundStyle(.secondary).padding([.horizontal, .bottom], 12)
            }
        }
    }

    private var footerActions: some View {
        HStack(spacing: 8) {
            MacUpdateControl()
            MacMembershipButton(commerce: store.commerce, isPro: store.isPro) { showMembership = true }
        }
    }

    private var floatingCardToggle: some View {
        Toggle(store.overlayTitle, isOn: $store.floatingVisible)
            .toggleStyle(.switch)
            .help(store.overlayTitle)
    }

    @ViewBuilder private func watchPriceRow(_ item: Instrument) -> some View {
        MacLiveQuotes(updates: store.priceUpdates) {
            MacQuoteRow(store: store, item: item).equatable()
                .help(item.typeLabel + " · " + (store.quotes[item.id]?.source ?? item.quoteSourceName))
        }
    }

    private var watchlistPane: some View {
        VStack(spacing: 9) {
            MacLiveQuotes(updates: store.priceUpdates) {
                let breadth = store.watchlistBreadth
                MarketBreadthHeader(total: store.activeIDs.count, rising: breadth.rising,
                                    falling: breadth.falling, redUp: store.redUp)
                    .equatable().id(IslandLanguage.code)
                    .padding(.horizontal, 12)
            }
            ScrollView {
                LazyVStack(spacing: 3) {
                    ForEach(store.savedItems) { item in
                        watchPriceRow(item)
                        .modifier(QuoteSelection(selected: displayedTrend.id == item.id))
                        .onTapGesture { store.requestTrend(item) }
                        .accessibilityAction(named: Text(tr("查看走势", "View trend"))) { store.requestTrend(item) }
                        .padding(.top, showsInsertion(before: item.id) ? 10 : 0)
                        .padding(.bottom, showsInsertion(after: item.id) ? 10 : 0)
                        .onDrag {
                            dragging = item.id
                            return NSItemProvider(object: item.id as NSString)
                        }
                        .onDrop(of: [UTType.text], isTargeted: dropBinding(for: item.id)) { providers in
                            guard let source = dragging, source != item.id, let provider = providers.first else { return false }
                            dragging = nil
                            dropTarget = nil
                            provider.loadObject(ofClass: NSString.self) { value, _ in
                                guard let payload = value as? NSString, payload as String == source else { return }
                                Task { @MainActor in
                                    withAnimation(reduceMotion ? nil : .easeOut(duration: 0.18)) {
                                        store.move(source, onto: item.id)
                                    }
                                }
                            }
                            return true
                        }
                        .contextMenu {
                            Button(tr("移到第一位", "Move to first")) {
                                if let first = store.watchlist.ids.first { store.move(item.id, before: first) }
                            }
                            Button(tr("移除", "Remove")) { store.toggle(item) }.disabled(store.watchlist.ids.count == 1)
                        }
                    }
                }.padding([.horizontal, .bottom], 12)
            }
        }
    }

    private func dropBinding(for id: String) -> Binding<Bool> {
        Binding(get: { dropTarget == id }, set: { inside in
            guard dragging != nil, dragging != id else { return }
            withAnimation(reduceMotion ? nil : .easeOut(duration: 0.16)) {
                if inside { dropTarget = id }
                else if dropTarget == id { dropTarget = nil }
            }
        })
    }

    private func showsInsertion(before id: String) -> Bool {
        guard dropTarget == id, let dragging, let source = store.watchlist.ids.firstIndex(of: dragging),
              let target = store.watchlist.ids.firstIndex(of: id) else { return false }
        return source > target
    }

    private func showsInsertion(after id: String) -> Bool {
        guard dropTarget == id, let dragging, let source = store.watchlist.ids.firstIndex(of: dragging),
              let target = store.watchlist.ids.firstIndex(of: id) else { return false }
        return source < target
    }

    private var stockPage: StockRankingPage? { stocks.page(for: market, by: marketSort) }
    private var missingRanking: Bool {
        stockMarket ? stockPage == nil && search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    : !searchingAll && !rankings.hasValues(for: marketSort)
    }

    private func rankingLabel(_ item: Instrument) -> String {
        if !item.id.hasPrefix("stock:") { return rankings.label(for: item, by: marketSort) }
        if let metrics = stockPage?.metrics, metrics.value(for: item, by: marketSort) != nil {
            return metrics.label(for: item, by: marketSort)
        }
        return item.marketStockLabel(unavailable: store.stockUnavailable)
    }

    private func loadPage(_ number: Int = 1, force: Bool = false) async {
        guard stockMarket else { return }
        await stocks.load(market, sort: marketSort, number: number, force: force)
        if !Task.isCancelled { filterMarkets() }
    }

    private func reloadRanking() async {
        if stockMarket { await loadPage(force: true) } else { await refreshRankings(force: true) }
    }

    @ViewBuilder private var stockPaging: some View {
        if let result = stockPage, search.isEmpty {
            MarketPageControls(page: result.page, more: result.more, loading: stocks.loading, failed: stocks.failed) { number in
                Task { await loadPage(number) }
            }
        }
    }

    private var stockMarket: Bool { market == "US" || market == "HK" }

    private var marketPane: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 7) {
                Image(systemName: "magnifyingglass").foregroundStyle(MarketPalette.muted)
                TextField(tr("搜索代码或名称", "Search ticker or name"), text: $search)
                    .textFieldStyle(.plain).focused($searchFocused)
                if !search.isEmpty {
                    Button { search = ""; searchFocused = true } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(MarketPalette.muted)
                    }.buttonStyle(.plain).accessibilityLabel(tr("清除搜索", "Clear search"))
                }
            }
            .padding(.horizontal, 11).frame(height: 35)
            .background(MarketPalette.surface, in: RoundedRectangle(cornerRadius: 10))
            .overlay { RoundedRectangle(cornerRadius: 10).strokeBorder(searchFocused ? MarketPalette.accent : MarketPalette.rule) }
            .padding(.horizontal, 14)
            IslandChoiceStrip(title: tr("市场", "Market"), selection: $market, options: [
                ("All", tr("全部", "All")),
                ("Crypto", tr("加密", "Crypto")),
                ("Contracts", tr("合约", "Contracts")),
                ("US", IslandLanguage.code == "zh" ? "美股" : "US"), ("HK", IslandLanguage.code == "zh" ? "港股" : "HK")
            ]).padding(.horizontal, 16).padding(.top, 12)
            Group {
                HStack {
                    IslandChoiceStrip(title: tr("排序", "Sort by"), selection: $marketSort,
                                       options: MarketSort.allCases.map { ($0, stockMarket ? $0.stockLabel : $0.label) })
                    Spacer(minLength: 4)
                    if stockMarket {
                        Text("Eastmoney").font(.caption2).foregroundStyle(.secondary)
                    } else if marketSort == .marketCap {
                        Text("CoinLore").font(.caption2).foregroundStyle(.secondary)
                            .accessibilityLabel(tr("加密市值来源 · CoinLore", "Crypto market caps · CoinLore"))
                    }
                }.padding(.horizontal, 16).padding(.vertical, 8)
            }
            if !stockMarket && store.loadingCatalog {
                ProgressView().controlSize(.small)
                    .frame(maxWidth: .infinity).padding(.bottom, 8)
            }
            if !stockMarket, let notice = store.catalogNotice {
                Text(notice).font(.caption).foregroundStyle(.secondary).padding(.horizontal, 16)
            }
            if missingRanking {
                VStack(spacing: 8) {
                    if stockMarket ? !stocks.failed : checkingRankings || !checkedRankings {
                        ProgressView(tr("正在加载排名…", "Loading rankings…"))
                    } else {
                        Text(tr("排名暂不可用", "Rankings are temporarily unavailable"))
                            .foregroundStyle(.secondary)
                        Button(tr("重试", "Retry")) { Task { await reloadRanking() } }
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding()
            } else {
                marketRows.id(stockPage?.page)
                stockPaging.padding(.horizontal, 16).padding(.vertical, 8)
            }
        }
        .onAppear(perform: filterMarkets)
        .onDisappear { filterTask?.cancel() }
        .task { await refreshRankings() }
        .task(id: market + marketSort.rawValue) { await loadPage() }
    }

    private var marketRows: some View {
        VStack(alignment: .leading, spacing: 0) {
            List(matches) { item in
                HStack(spacing: 10) {
                    Button { store.requestTrend(item) } label: {
                        HStack(spacing: 10) {
                            MacAssetLogo(item: item, size: 30)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(item.symbol).font(.headline).foregroundStyle(MarketPalette.ink)
                                Text([item.name == item.symbol ? "" : item.name, item.typeLabel, item.exchange]
                                    .filter { !$0.isEmpty }.joined(separator: " · "))
                                    .font(.caption).foregroundStyle(.secondary).lineLimit(2)
                                Text(rankingLabel(item))
                                    .font(.caption2.monospacedDigit()).foregroundStyle(.secondary)
                            }
                            Spacer(minLength: 4)
                        }.contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
                    Button { store.toggle(item) } label: {
                        Image(systemName: store.watchlist.ids.contains(item.id) ? "checkmark.circle.fill" : "plus.circle")
                            .font(.system(size: 17)).frame(width: 28, height: 28)
                    }.buttonStyle(.borderless).help(tr("添加或移除自选", "Add or remove asset"))
                        .disabled(store.watchlist.ids == [item.id])
                }.padding(.vertical, 6).listRowBackground(MarketPalette.surface)
            }.listStyle(.plain).scrollContentBackground(.hidden).background(MarketPalette.surface)
            if matches.isEmpty && !store.loadingCatalog && (!stockMarket || !search.isEmpty) {
                Text(tr("没有匹配结果", "No matches")).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity).padding()
            }
        }
    }

    private func refreshRankings(force: Bool = false) async {
        guard !checkingRankings else { return }
        checkingRankings = true
        defer { checkingRankings = false }
        rankings = await MarketRankings.refresh(force: force)
        filterMarkets()
        if !Task.isCancelled { checkedRankings = true }
    }

    private var searchingAll: Bool { market == "All" && !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private func filterMarkets() {
        filterTask?.cancel()
        guard sidebarVisible, rightTab == .market else { return }
        // Snapshot the input before leaving the main actor. A newer query always wins.
        let catalog = store.catalog
        let page = stockPage
        let sort = marketSort
        filterTask = Task { @MainActor [market, search, rankings] in
            let result = await Self.filtered(catalog, page: page, market: market, search: search,
                                             rankings: rankings, sort: sort)
            guard !Task.isCancelled else { return }
            matches = result
        }
    }

    private nonisolated static func filtered(_ catalog: [Instrument], page: StockRankingPage?, market: String,
                                             search: String, rankings: MarketRankings, sort: MarketSort) async -> [Instrument] {
        guard !Task.isCancelled else { return [] }
        if market == "US" || market == "HK" {
            return StockRankingPage.matches(page, catalog: catalog, market: market, query: search)
        }
        if market == "All", !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return USStockDirectory.bundled.matches(catalog: catalog, market: market, query: search)
        }
        guard rankings.hasValues(for: sort) else { return [] }
        let filtered = catalog.filter { item in
            (market == "All" || item.market == market) && item.matchesMarketSearch(search)
        }
        return Task.isCancelled ? [] : rankings.ordered(filtered, by: sort)
    }
}

struct MacMenuView: View {
    private static let rowHeight: CGFloat = 51
    @ObservedObject var store: MacMarketStore
    let showMain: (MacRightTab) -> Void
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack { Text("Nosce Island").font(.headline); Spacer(); if store.isPro { Text("Pro").font(.caption).foregroundStyle(.secondary) } }
            Divider()
            ScrollView { LazyVStack(spacing: 0) { ForEach(store.activeItems) { item in
                Button {
                    store.requestTrend(item)
                    showMain(.watchlist)
                } label: {
                    MacLiveQuotes(updates: store.priceUpdates) {
                        MacQuoteRow(store: store, item: item, compact: true).equatable()
                            .frame(height: Self.rowHeight).contentShape(Rectangle())
                    }
                }
                    .buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
            } } }
                .frame(height: CGFloat(min(store.activeItems.count, 7)) * Self.rowHeight)
            Divider()
            Toggle(store.overlayTitle, isOn: $store.floatingVisible)
            HStack {
                Button(tr("自选", "Watchlist")) { showMain(.watchlist) }
                Button(tr("设置", "Settings")) { showMain(.settings) }
                Spacer()
                Button(tr("退出", "Quit")) { NSApp.terminate(nil) }
            }.font(.caption).padding(.top, 6)
        }.padding(16).frame(width: 320).tint(MarketPalette.accent)
    }
}

struct MacFloatingView: View {
    static let width: CGFloat = 252
    static let minimumWidth: CGFloat = 230
    private static let rowHeight: CGFloat = 33
    private static let headerHeight: CGFloat = 20
    private static let dividerHeight: CGFloat = 1
    private static let spacing: CGFloat = 3
    private static let topPadding: CGFloat = 3
    private static let bottomPadding: CGFloat = 6

    static func contentHeight(for rows: Int) -> CGFloat {
        headerHeight + dividerHeight + 2 * spacing + topPadding + bottomPadding + CGFloat(max(1, rows)) * rowHeight
    }

    @AppStorage(IslandLanguage.preference) private var language = "system"
    @ObservedObject var store: MacMarketStore

    var body: some View {
        let _ = language
        VStack(spacing: Self.spacing) {
            HStack(spacing: 8) {
                Button { store.openWatchlist?() } label: {
                    Label("Nosce Island", systemImage: "waveform.path")
                        .font(.caption.weight(.semibold))
                }
                .help(tr("自选", "Watchlist"))
                Spacer(minLength: 4)
                Button { store.floatingPinned.toggle() } label: {
                    Image(systemName: store.floatingPinned ? "pin.fill" : "pin")
                }.help(tr("置顶", "Keep on top"))
                Button { store.floatingLocked.toggle() } label: {
                    Image(systemName: store.floatingLocked ? "lock.fill" : "lock.open")
                }.help(tr("固定／移动位置", "Lock or move position"))
            }.buttonStyle(.borderless).frame(height: Self.headerHeight)
            Divider().frame(height: Self.dividerHeight)
            if store.floatingVisible && !store.floatingIsland {
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(store.floatingItems) { item in
                            Button {
                                store.requestTrend(item)
                                store.openWatchlist?()
                            } label: {
                                MacLiveQuotes(updates: store.priceUpdates) { quoteRow(item).contentShape(Rectangle()) }
                            }.buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
                        }
                    }
                }.scrollIndicators(.hidden)
            }
        }.padding(.horizontal, 10).padding(.top, Self.topPadding).padding(.bottom, Self.bottomPadding)
            .background(.ultraThinMaterial).preferredColorScheme(store.colorScheme).tint(MarketPalette.accent)
    }

    private func quoteRow(_ item: Instrument) -> some View {
        let quote = store.displayedQuote(for: item.id)
        let health = store.health(for: item.id)
        let price = quote?.formattedPrice ?? item.missingPrice
        let change = quote?.change == nil ? nil : quote?.changeWithPeriod
        let details = [item.symbol, price, change, health.label, quote?.delayLabel, quote?.lastReceivedLabel]
            .compactMap { $0 }.joined(separator: " · ")
        return HStack(spacing: 5) {
            MacAssetLogo(item: item, size: 19)
            Text(item.symbol).font(.subheadline.weight(.semibold)).lineLimit(1)
                .minimumScaleFactor(0.7)
            if let delay = quote?.delayLabel {
                Text(delay).font(.caption2).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.65)
            }
            if health != .current && (quote != nil || !item.id.hasPrefix("stock:")) {
                Image(systemName: health == .closed || health == .outdated ? "clock" : "arrow.clockwise")
                    .font(.caption2).foregroundStyle(.secondary)
            }
            Spacer(minLength: 3)
            Text(price).font(.subheadline.monospacedDigit().weight(.semibold))
                .foregroundStyle(store.livePriceColor(for: item.id)).lineLimit(1).minimumScaleFactor(0.7).layoutPriority(1)
            if let change {
                Text(change).font(.caption2.monospacedDigit().weight(.semibold)).foregroundStyle(store.color(quote?.change))
                    .padding(.horizontal, 4).padding(.vertical, 3)
                    .background(store.color(quote?.change).opacity(0.1), in: RoundedRectangle(cornerRadius: 5))
                    .lineLimit(1).minimumScaleFactor(0.7).layoutPriority(1)
            }
        }.frame(height: Self.rowHeight)
            .help(details)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(details))
    }
}

struct MacSettingsView: View {
    @AppStorage(IslandLanguage.preference) private var language = "system"
    @ObservedObject var store: MacMarketStore
    let membershipPresented: Bool
    @State private var showFeedback = false
    var body: some View {
        Form {
            Section(tr("高级权益", "Premium access")) {
                IslandBenefitSection(commerce: store.commerce, suspended: membershipPresented)
            }
            Section(tr("显示", "Display")) {
                Picker(tr("语言", "Language"), selection: $language) {
                    Text(tr("跟随系统", "System")).tag("system")
                    ForEach(IslandLanguage.options, id: \.id) { option in Text(option.name).tag(option.id) }
                }
                Picker(tr("外观", "Appearance"), selection: $store.appearance) {
                    Text(tr("跟随系统", "System")).tag("system"); Text(tr("浅色", "Light")).tag("light"); Text(tr("深色", "Dark")).tag("dark")
                }
                Toggle(tr("红涨绿跌", "Red up, green down"), isOn: $store.redUp)
                Toggle(tr("菜单栏轮播 · Pro", "Menu bar rotation · Pro"), isOn: $store.rotate).disabled(!store.isPro)
            }
            Section(tr("悬浮卡片", "Floating card")) {
                Toggle(tr("显示卡片", "Show card"), isOn: $store.floatingVisible)
                Toggle(isOn: $store.floatingIsland) {
                    Text(tr("悬浮样式", "Overlay style"))
                    Text(store.overlayTitle).font(.caption).foregroundStyle(.secondary)
                }.toggleStyle(.switch)
                    .help(tr("悬浮卡片", "Floating card") + " / " + tr("灵动岛", "Dynamic Island"))
                if store.isPro || !store.hiddenFloating.isEmpty {
                    DisclosureGroup(tr("悬浮资产", "Floating assets")) {
                        Text(tr("按自选顺序显示前 8 个勾选资产。", "Shows the first 8 selected assets in watchlist order."))
                            .font(.caption).foregroundStyle(.secondary)
                        ForEach(store.savedItems) { item in
                            Toggle(isOn: Binding(get: { !store.hiddenFloating.contains(item.id) }, set: { visible in
                                if visible { store.hiddenFloating.remove(item.id) }
                                else { store.hiddenFloating.insert(item.id) }
                            })) {
                                Text(item.symbol)
                                Text(item.provider + " · " + item.exchange).font(.caption).foregroundStyle(.secondary)
                            }.toggleStyle(.checkbox)
                            .disabled(!store.isPro && !store.hiddenFloating.contains(item.id))
                        }
                    }
                }
                Toggle(tr("始终置顶", "Keep on top"), isOn: $store.floatingPinned)
                if !store.floatingIsland {
                    Toggle(tr("固定位置", "Lock position"), isOn: $store.floatingLocked)
                }
                HStack(spacing: 8) {
                    Text(tr("不透明度", "Opacity"))
                    Slider(value: $store.floatingOpacity, in: 0.4...1)
                        .accessibilityLabel(tr("不透明度", "Opacity"))
                    Text("\(Int(store.floatingOpacity * 100))%").monospacedDigit().frame(width: 38, alignment: .trailing)
                }
                Text(tr("悬浮卡片按自选顺序显示，免费版显示首位，Pro 最多显示 8 个。",
                        "The floating card shows the first watchlist asset on Free and up to 8 on Pro.")).font(.caption).foregroundStyle(.secondary)
            }
            Section(tr("启动", "Startup")) {
                Toggle(tr("登录 Mac 时启动", "Launch at login"), isOn: Binding(get: { store.loginEnabled }, set: { store.setLogin($0) }))
                if let notice = store.loginNotice { Text(notice).font(.caption).foregroundStyle(.secondary) }
                if store.loginApprovalRequired {
                    Text(tr("请在系统设置中允许登录时启动。", "Allow launch at login in System Settings.")).font(.caption).foregroundStyle(.secondary)
                    Button(tr("打开系统设置", "Open System Settings")) { SMAppService.openSystemSettingsLoginItems() }
                }
            }
            Section(tr("关于", "About")) {
                Button { showFeedback = true } label: { Label(tr("意见反馈", "Feedback"), systemImage: "bubble.left") }
                Text("Nosce Island · Mac " + (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—"))
                    .font(.caption).foregroundStyle(.secondary)
            }
        }.formStyle(.grouped).scrollContentBackground(.hidden).background(MarketPalette.paper)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .sheet(isPresented: $showFeedback) { NavigationStack { IslandFeedbackView() } }
            .onAppear { store.refreshLoginStatus() }
            .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in store.refreshLoginStatus() }
    }
}

private struct MacMembershipButton: View {
    @ObservedObject var commerce: CommerceStore
    let isPro: Bool
    let open: () -> Void

    var body: some View {
        let plan = commerce.deviceAccess?.accounts.first(where: \.active)?.planName
        Button(action: open) {
            Label(plan ?? tr("高级权益", "Premium access"),
                  systemImage: isPro ? "crown.fill" : "sparkles")
                .font(.caption.weight(.semibold)).lineLimit(1).fixedSize()
                .padding(.horizontal, 9).padding(.vertical, 6)
                .foregroundStyle(MarketPalette.accent)
                .background(MarketPalette.tint, in: RoundedRectangle(cornerRadius: 8))
        }.buttonStyle(.plain)
    }
}

struct MacMembershipView: View {
    @ObservedObject var commerce: CommerceStore
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 12) {
                Image(systemName: "sparkles").font(.title2)
                    .foregroundStyle(MarketPalette.accent)
                    .frame(width: 40, height: 40)
                    .background(MarketPalette.tint, in: RoundedRectangle(cornerRadius: 12))
                VStack(alignment: .leading, spacing: 3) {
                    Text(tr("高级权益", "Premium access")).font(.title2.weight(.semibold))
                    Text("Nosce Island").font(.callout).foregroundStyle(MarketPalette.muted)
                }
                Spacer()
                Button { dismiss() } label: {
                    Image(systemName: "xmark").font(.body.weight(.medium))
                        .frame(width: 28, height: 28).background(MarketPalette.surface, in: Circle())
                }.buttonStyle(.plain).keyboardShortcut(.cancelAction)
                    .accessibilityLabel(tr("完成", "Done")).help(tr("完成", "Done"))
            }.padding(.horizontal, 22).padding(.top, 20)
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    IslandBenefitSection(commerce: commerce, inSheet: true)
                    Label(tr("悬浮卡片和菜单栏轮播最多显示 8 个自选。",
                             "Up to 8 watchlist assets on the floating card, with rotation in the menu bar."),
                          systemImage: "rectangle.on.rectangle")
                        .font(.callout).foregroundStyle(MarketPalette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }.padding(20)
            }
        }.frame(width: 456, height: 446).background(MarketPalette.paper).tint(MarketPalette.accent)
    }
}

struct MacUpdateControl: View {
    @EnvironmentObject private var updates: MacUpdateStore

    var body: some View {
        if let release = updates.available {
            if let transfer = updates.transfer {
                downloadProgress(transfer)
            } else if updates.installing {
                ProgressView().controlSize(.small)
                    .help(updates.notice ?? tr("正在安装并重启…", "Installing and restarting…"))
                    .accessibilityLabel(updates.notice ?? tr("正在安装并重启…", "Installing and restarting…"))
            } else {
                let ready = updates.ready != nil
                let label = ready ? tr("安装并重启", "Install and Restart")
                    : updates.notice == nil ? tr("更新", "Update") : tr("重试更新", "Retry update")
                Button {
                    Task {
                        if ready { await updates.installReadyUpdate() } else { await updates.downloadUpdate() }
                    }
                } label: {
                    if ready {
                        Text(label).fixedSize()
                    } else {
                        ViewThatFits(in: .horizontal) {
                            Label(label, systemImage: "arrow.down.circle").fixedSize()
                            Image(systemName: "arrow.down.circle")
                        }
                    }
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
                .accessibilityLabel(label)
                .help(ready ? tr("更新已下载并验证。点击后会退出 Nosce Island，安装更新并重新打开。",
                                 "The update is downloaded and verified. Click to quit Nosce Island, install the update, and reopen it.")
                            : tr("安装 Nosce Island \(release.version)", "Install Nosce Island \(release.version)"))
            }
        }
    }

    private func downloadProgress(_ transfer: MacUpdateTransfer) -> some View {
        let label = tr("正在下载更新", "Downloading update")
        let percent = transfer.fraction.map { $0.formatted(.percent.precision(.fractionLength(0))) }
        let received = ByteCountFormatter.string(fromByteCount: transfer.received, countStyle: .file)
        let size = transfer.expected.map { received + " / " + ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) } ?? received
        let speed = transfer.bytesPerSecond.map { ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) + "/s" }
        let detail = [label, percent, size, speed].compactMap { $0 }.joined(separator: " · ")
        return HStack(spacing: 5) {
            if let fraction = transfer.fraction {
                ProgressView(value: fraction).frame(width: 40)
            } else {
                ProgressView().controlSize(.small)
            }
            if let percent { Text(percent).font(.caption.monospacedDigit()).fixedSize() }
        }.tint(MarketPalette.accent)
            .accessibilityElement(children: .ignore).accessibilityLabel(detail).help(detail)
    }
}

struct MacIslandView: View {
    @ObservedObject var store: MacMarketStore
    @AppStorage(IslandLanguage.preference) private var language = "system"
    let columns: Int

    var body: some View {
        let _ = language
        let items = store.floatingItems
        VStack(spacing: 0) {
            ForEach(0..<((items.count + columns - 1) / columns), id: \.self) { row in
                HStack(spacing: 0) {
                    ForEach(items.dropFirst(row * columns).prefix(columns)) { item in
                        Button {
                            store.requestTrend(item)
                            store.openWatchlist?()
                        } label: {
                            MacLiveQuotes(updates: store.priceUpdates) { tile(item) }
                        }.buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(MarketPalette.brandSurface, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .environment(\.colorScheme, .dark)
        .contextMenu {
            Toggle(tr("始终置顶", "Keep on top"), isOn: $store.floatingPinned)
            Button(tr("悬浮卡片", "Floating card")) { store.floatingIsland = false }
            Button(tr("关闭悬浮卡片", "Close floating card")) { store.floatingVisible = false }
        }
    }

    private func tile(_ item: Instrument) -> some View {
        let quote = store.displayedQuote(for: item.id)
        let health = store.health(for: item.id)
        let price = quote?.formattedPrice ?? item.missingPrice
        return HStack(spacing: 7) {
            MacAssetLogo(item: item, size: 21)
            VStack(alignment: .leading, spacing: 1) {
                Text(item.symbol).font(.system(size: 12, weight: .semibold))
                if let status = quote?.delayLabel ?? (health == .current ? nil : health.label) {
                    Text(status).font(.system(size: 10)).foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
            VStack(alignment: .trailing, spacing: 1) {
                Text(price).font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(store.livePriceColor(for: item.id))
                if let quote, quote.change != nil {
                    Text(quote.changeWithPeriod).font(.system(size: 10, weight: .medium))
                        .foregroundStyle(MarketPalette.price(quote.priceTone(redUp: store.redUp), darkSurface: true))
                }
            }.monospacedDigit().layoutPriority(1)
        }
        .lineLimit(1).minimumScaleFactor(0.72).padding(.horizontal, 12)
        .frame(maxWidth: 212).frame(height: MacIslandLayout.rowHeight)
        .contentShape(Rectangle()).help([item.symbol, price, health.label, quote?.lastReceivedLabel].compactMap { $0 }.joined(separator: " · "))
    }
}
