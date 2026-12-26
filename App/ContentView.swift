import SwiftUI
import StoreKit

struct ContentView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    @EnvironmentObject var store: MarketStore
    @EnvironmentObject var commerce: CommerceStore
    @State private var tab = 0
    @AppStorage(IslandLanguage.preference) private var language = "system"
    @AppStorage("appearanceV1") private var appearance = "dark"
    @State private var search = ""
    @State private var market = "All"
    @StateObject private var stocks = StockBrowser()
    @State private var showSavedInMarkets = false
    @State private var marketMatches: [Instrument] = []
    @AppStorage("marketSort") private var marketSort = MarketSort.marketCap
    @State private var rankings = MarketRankings.cached()
    @State private var checkingRankings = false
    @State private var checkedRankings = false
    @State private var activityActionPending = false
    @State private var endingWatch = false
    @State private var activityError: String?
    @State private var confirmDeletion = false
    @State private var deleting = false
    @State private var detailInstrument: Instrument?
    @State private var showInstrumentInfo = false
    @StateObject private var softwareUpdate = IOSSoftwareUpdate()

    var body: some View {
        VStack(spacing: 0) {
            TabView(selection: $tab) {
                NavigationStack { dashboard.toolbar(.hidden, for: .tabBar) }.tag(0)
                NavigationStack { instruments.toolbar(.hidden, for: .tabBar) }.tag(1)
                NavigationStack { settings.toolbar(.hidden, for: .tabBar) }.tag(2)
            }
            IslandTabBar(selection: $tab)
        }
        .onOpenURL { url in
            if url.scheme == "nosceisland", url.host == "watch" { tab = 0 }
            if url.scheme == "nosceisland", url.host == "membership" { store.showPro = true }
            if let id = IslandRoute.trendAsset(from: url) {
                tab = 0
                store.showPro = false
                detailInstrument = store.catalog.first { $0.id == id } ?? Instrument(id: id)
            }
        }
        .sheet(isPresented: $store.showPro) { ProMembershipView() }
        .fullScreenCover(item: $detailInstrument) { item in
            MarketTrendView(item: item, redUp: store.redUp,
                            markQuote: store.selected.contains(item.id) ? store.quotes[item.id] : nil,
                            onStockQuote: store.acceptQuote,
                            onInstrumentInfo: { showInstrumentInfo = true })
                .id(item.id)
                .sheet(isPresented: $showInstrumentInfo) {
                    NavigationStack {
                        instrumentDetails(item)
                            .toolbar {
                                ToolbarItem(placement: .confirmationAction) {
                                    Button(tr("完成", "Done")) { showInstrumentInfo = false }
                                }
                            }
                    }
                }
        }
        .tint(MarketPalette.accent)
        .task { store.startRefreshing(); await commerce.start() }
        .task(id: scenePhase) {
            if scenePhase == .active { await softwareUpdate.check() }
        }
        .task { await refreshRankings() }
        .alert(tr("提示", "Notice"), isPresented: Binding(get: { store.message != nil }, set: { if !$0 { store.message = nil } })) {
            Button(tr("好", "OK")) { store.message = nil }
        } message: { Text(store.message ?? "") }
        .confirmationDialog(tr("删除设备服务数据？", "Delete device service data?"), isPresented: $confirmDeletion, titleVisibility: .visible) {
            Button(tr("删除", "Delete"), role: .destructive) {
                deleting = true
                Task { defer { deleting = false }; await store.deleteServiceData() }
            }
            Button(tr("取消", "Cancel"), role: .cancel) { }
        } message: {
            Text(tr("将结束盯盘并删除此设备的服务端记录，自选列表保留。此操作不会取消 Apple 订阅。", "This ends watching and deletes this device's server records. Your watchlist stays saved. Apple subscriptions are not cancelled."))
        }
    }
    private var dashboard: some View {
        List {
            watchlistBreadth
                .listRowInsets(EdgeInsets(top: 4, leading: 18, bottom: 10, trailing: 18))
                .listRowSeparator(.hidden).listRowBackground(Color.clear)
            if let version = softwareUpdate.newVersion, let url = softwareUpdate.releaseURL {
                Link(destination: url) {
                    Label(tr("新版本 \(version)", "Update \(version) available"), systemImage: "arrow.down.circle")
                }.font(.subheadline).listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
            Section {
                ForEach(store.chosen) { item in
                    watchlistActions(item) {
                        Button { detailInstrument = item } label: { quoteRow(item) }
                            .buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
                    }
                    .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 0, trailing: 20))
                    .listRowBackground(MarketPalette.surface)
                    .listRowSeparatorTint(MarketPalette.rule)
                }.onMove { commitMove(from: $0, to: $1) }
            }
        }
        .listStyle(.plain).scrollContentBackground(.hidden)
        .background(MarketPalette.surface)
        .navigationTitle("Nosce Island")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                HStack(spacing: 16) {
                    NavigationLink { marketDetails } label: { Image(systemName: "info.circle") }
                        .accessibilityLabel(tr("行情与更新说明", "Market and update information"))
                    Button { tab = 1 } label: { Image(systemName: "plus") }
                        .accessibilityLabel(tr("管理自选", "Manage watchlist"))
                }
            }
        }
        .refreshable {
            // Keep healthy quote streams connected while checking for a new build.
            if !store.loading && store.selected.contains(where: { store.errors[$0] != nil || store.quotes[$0]?.isStale(at: .now) != false }) {
                store.startRefreshing()
            }
            await softwareUpdate.check(force: true)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) { watchControls }
    }
    private var watchlistBreadth: some View {
        // Reevaluate at actual quote expiry even when a connection falls silent.
        let now = Date()
        let moves = store.selected.compactMap { id -> (expiry: Date, up: Bool)? in
            guard store.errors[id] == nil, let quote = store.quotes[id],
                  let up = quote.breadthDirection(at: now) else { return nil }
            return (quote.staleAt, up)
        }
        return TimelineView(.explicit([Date.distantPast] + moves.map(\.expiry).sorted())) { _ in
            let current = Date()
            let counts = moves.reduce(into: (up: 0, down: 0)) { counts, move in
                guard move.expiry > current else { return }
                if move.up { counts.up += 1 } else { counts.down += 1 }
            }
            MarketBreadthHeader(total: store.selected.count, rising: counts.up, falling: counts.down,
                                redUp: store.redUp).equatable().id(language)
        }
    }
    private var watchControls: some View {
        VStack(spacing: 8) {
            watchlistUndo
            Button {
                guard !activityActionPending else { return }
                activityError = nil
                endingWatch = store.activityRunning
                activityActionPending = true
                Task {
                    defer { activityActionPending = false }
                    if endingWatch {
                        await store.endActivity()
                    } else {
                        await store.startActivity(reportInline: true)
                        if !store.activityRunning { activityError = store.lastActivityResult }
                    }
                }
            } label: {
                HStack(spacing: 8) {
                    if activityActionPending { ProgressView().tint(store.activityRunning ? Color.primary : (colorScheme == .light ? .white : .black)) }
                    else { Image(systemName: store.activityRunning ? "checkmark.circle.fill" : "waveform.path") }
                    Text(activityControlTitle)
                }.font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity, minHeight: 48).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .foregroundStyle(store.activityRunning ? MarketPalette.accent : (colorScheme == .light ? .white : .black))
            .background(store.activityRunning ? MarketPalette.tint : MarketPalette.accent,
                        in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .disabled(store.activityStarting || activityActionPending)
            if let activityError {
                Text(activityError).font(.caption).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }.padding(.horizontal, 18).padding(.vertical, 10).frame(maxWidth: .infinity)
            .background(MarketPalette.surface)
            .overlay(alignment: .top) { MarketPalette.rule.frame(height: 0.5) }
    }

    private var activityControlTitle: String {
        if activityActionPending {
            return endingWatch ? tr("正在结束…", "Stopping…") : tr("正在开启…", "Starting…")
        }
        if store.activityRunning { return tr("灵动岛已开启 · 结束盯盘", "Island active · Stop watching") }
        if activityError != nil { return tr("重试开启灵动岛", "Retry starting Dynamic Island") }
        return tr("显示到灵动岛", "Show on Dynamic Island")
    }

    @ViewBuilder private var watchlistUndo: some View {
        if let removal = store.removal {
            HStack {
                Text(tr("已删除 ", "Removed ") + removal.symbol).lineLimit(1)
                Spacer(minLength: 8)
                Button(tr("撤销", "Undo")) { store.undoRemoval() }
                    .buttonStyle(.borderless).disabled(store.activityStarting)
                    .padding(.vertical, 5)
            }
            .font(.subheadline)
            .padding(.horizontal, 12).padding(.vertical, 5)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            .task(id: removal) {
                do { try await Task.sleep(for: .seconds(max(0, removal.expiresAt.timeIntervalSinceNow))) }
                catch { return }
                store.dismissRemoval(removal)
            }
        }
    }
    private func watchlistActions<Row: View>(_ item: Instrument, @ViewBuilder row: () -> Row) -> some View {
        let ids = store.selected
        return row()
            .moveDisabled(store.activityStarting)
            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                if !store.activityStarting && store.selected.count > 1 {
                    Button(role: .destructive) { store.toggle(item) } label: {
                        Label(tr("删除", "Remove"), systemImage: "trash")
                    }
                }
            }
            .accessibilityActions {
                if !store.activityStarting, let index = ids.firstIndex(of: item.id) {
                    if index > 0 {
                        Button(tr("向上移动", "Move up")) { moveAsset(item.id, by: -1) }
                    }
                    if index < ids.count - 1 {
                        Button(tr("向下移动", "Move down")) { moveAsset(item.id, by: 1) }
                    }
                    if store.selected.count > 1 {
                        Button(tr("删除", "Remove")) { store.toggle(item) }
                    }
                }
            }
    }
    private func quoteIdentity(_ item: Instrument) -> some View {
        HStack(spacing: 12) {
            AssetLogo(item: item, size: 36)
            VStack(alignment: .leading, spacing: 4) {
                Text(item.symbol).font(.headline.bold()).foregroundStyle(MarketPalette.ink).lineLimit(1)
                let quote = store.quotes[item.id]
                Text(quote?.source ?? item.quoteSourceName)
                    .font(.caption).foregroundStyle(MarketPalette.muted).lineLimit(1)
                TimelineView(.explicit([Date.distantPast] + (quote.map { [$0.staleAt] } ?? []))) { _ in
                    let health = QuoteHealth(quote: quote, at: Date(),
                                             reconnecting: store.errors[item.id] != nil)
                    if (quote != nil || !item.id.hasPrefix("stock:")) && (health != .current || quote?.delayLabel != nil) {
                        Text([health == .current ? nil : health.label, quote?.delayLabel].compactMap { $0 }.joined(separator: " · ")).font(.caption2.weight(.medium))
                            .foregroundStyle(MarketPalette.muted).lineLimit(1)
                    }
                }
            }
        }
    }
    private func quotePrice(_ item: Instrument) -> some View {
        let quote = store.quotes[item.id]
        let priceColor = store.livePriceColor(for: item.id)
        return VStack(alignment: .trailing, spacing: 5) {
            Text(quote?.formattedPrice ?? item.missingPrice).font(.title3.weight(.semibold).monospacedDigit())
                .foregroundStyle(priceColor == .secondary ? MarketPalette.ink : priceColor)
                .lineLimit(1).minimumScaleFactor(0.7)
            if let quote, quote.change != nil {
                let tint = store.color(quote.change)
                Text(quote.changeWithPeriod)
                    .font(.caption.weight(.semibold).monospacedDigit()).foregroundStyle(tint)
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background(tint.opacity(0.11), in: RoundedRectangle(cornerRadius: 7))
            }
        }
    }
    private func quoteRow(_ item: Instrument) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) {
                quoteIdentity(item)
                Spacer(minLength: 8)
                quotePrice(item)
            }
            VStack(alignment: .leading, spacing: 6) { quoteIdentity(item); quotePrice(item) }
        }
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, minHeight: 72, alignment: .leading)
        .contentShape(Rectangle())
    }
    private func quoteNotes(_ quote: IslandQuote) -> String {
        var notes: [String] = []
        if quote.marketState == "closed" { notes.append(tr("休市", "Market closed")) }
        if let delay = quote.delayLabel { notes.append(delay) }
        return notes.joined(separator: " · ")
    }
    private var instruments: some View {
        List {
            marketPickerSection
            if !stockMarket { catalogStatusSection }
            if search.isEmpty && market == "All" { selectedAssetsSection }
            availableAssetsSection
        }
        .id(stockPage?.page ?? 1)
        .listStyle(.plain).scrollContentBackground(.hidden)
        .background(MarketPalette.surface)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 0) {
                stockPaging.padding(.horizontal, 20).padding(.vertical, 12).background(MarketPalette.surface)
                watchlistUndo.padding(.horizontal, 20)
            }
        }
        .navigationTitle(tr("市场", "Markets"))
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $search, placement: .navigationBarDrawer(displayMode: .always), prompt: tr("搜索代码或名称", "Symbol or name"))
        .scrollDismissesKeyboard(.interactively)
        .onAppear(perform: filterMarkets)
        .onChange(of: search) { _ in filterMarkets() }
        .onChange(of: market) { _ in filterMarkets() }
        .onChange(of: marketSort) { _ in filterMarkets() }
        .task(id: market + marketSort.rawValue) { await loadPage() }
        .onChange(of: store.catalog) { _ in filterMarkets() }
        .task(id: tab) {
            if tab == 1 { await refreshRankings() }
        }
        .refreshable {
            Task { await softwareUpdate.check(force: true) }
            async let refreshedRankings: Void = reloadRanking()
            await store.refreshCatalog()
            await refreshedRankings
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
        return item.marketStockLabel(unavailable: store.stockNotice != nil)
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
    private var marketPickerSection: some View {
        VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 4) {
                ForEach(["All", "Crypto", "Contracts", "OKX", "US", "HK"], id: \.self) { key in
                    let active = market == key
                    Button { market = key } label: {
                        Text(marketLabel(key)).font(.subheadline.weight(.semibold)).lineLimit(1)
                            .minimumScaleFactor(0.75).foregroundStyle(active ? MarketPalette.accent : MarketPalette.muted)
                            .frame(maxWidth: .infinity, minHeight: 36)
                            .background(active ? MarketPalette.tint : Color.clear, in: Capsule())
                            .padding(.vertical, 4).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
            }
            Group {
                HStack(spacing: 14) {
                    ForEach(MarketSort.allCases) { sort in
                        let active = marketSort == sort
                        Button { marketSort = sort } label: {
                            Text(stockMarket ? sort.stockLabel : sort.label).font(.subheadline.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.75)
                                .foregroundStyle(active ? MarketPalette.ink : MarketPalette.muted)
                                .frame(minWidth: 44, minHeight: 44)
                                .overlay(alignment: .bottom) {
                                    if active { Capsule().fill(MarketPalette.accent).frame(height: 3) }
                                }
                                .contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityAddTraits(active ? .isSelected : [])
                    }
                    Spacer(minLength: 0)
                    if stockMarket {
                        Text("Eastmoney").font(.caption2).foregroundStyle(.secondary)
                    } else if marketSort == .marketCap {
                        let source = tr("加密市值来源 · CoinLore", "Crypto market caps · CoinLore")
                        ViewThatFits(in: .horizontal) {
                            Text(source).fixedSize()
                            Text("CoinLore").lineLimit(1).minimumScaleFactor(0.75)
                        }.font(.caption2).foregroundStyle(MarketPalette.muted).accessibilityLabel(source)
                    }
                }
            }
        }
        .listRowBackground(Color.clear)
        .listRowSeparatorTint(MarketPalette.rule)
        .listRowSeparator(.hidden, edges: .top)
    }
    private func marketLabel(_ key: String) -> String {
        switch key {
        case "OKX": return "OKX"
        case "Crypto": return tr("加密", "Crypto")
        case "Contracts": return tr("合约", "Perps")
        case "US": return IslandLanguage.code == "zh" ? "美股" : "US"
        case "HK": return IslandLanguage.code == "zh" ? "港股" : "HK"
        case "All": return tr("全部", "All")
        default: return key
        }
    }
    @ViewBuilder private var catalogStatusSection: some View {
        if let notice = store.catalogNotice {
            Section {
                Text(notice).font(.caption).foregroundStyle(.secondary)
                if !store.catalogLoading { Button(tr("重新加载", "Reload")) { store.reloadCatalog() } }
            }
        }
    }
    private func commitMove(from offsets: IndexSet, to destination: Int) {
        withAnimation(reduceMotion ? nil : .spring(response: 0.26, dampingFraction: 0.86)) {
            store.moveSelected(from: offsets, to: destination)
        }
    }

    private func moveAsset(_ id: String, by delta: Int) {
        guard let index = store.selected.firstIndex(of: id) else { return }
        let target = index + delta
        guard store.selected.indices.contains(target) else { return }
        commitMove(from: IndexSet(integer: index), to: delta > 0 ? target + 1 : target)
    }
    private var selectedAssetsSection: some View {
        Section {
            Button {
                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.18)) { showSavedInMarkets.toggle() }
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: "star.fill").foregroundStyle(MarketPalette.accent)
                    Text(tr("我的自选", "My watchlist")).foregroundStyle(MarketPalette.ink)
                    Text(String(store.selected.count)).monospacedDigit().foregroundStyle(MarketPalette.muted)
                    Spacer()
                    Image(systemName: showSavedInMarkets ? "chevron.up" : "chevron.down")
                        .font(.caption.weight(.semibold)).foregroundStyle(MarketPalette.muted)
                }
                .font(.subheadline.weight(.semibold)).frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain).listRowBackground(MarketPalette.surface)
            .listRowInsets(EdgeInsets(top: 2, leading: 20, bottom: 2, trailing: 20))
            if showSavedInMarkets {
                ForEach(store.savedInstruments) { item in
                    watchlistActions(item) { assetTrendButton(item, saved: true) }
                        .listRowBackground(MarketPalette.surface)
                        .listRowSeparatorTint(MarketPalette.rule)
                }.onMove { commitMove(from: $0, to: $1) }
            }
        } footer: {
            if showSavedInMarkets {
                Text(store.isPro ? tr("灵动岛与小组件按此顺序显示。", "The Island and widgets follow this order.") : tr("第一位显示在灵动岛和小号小组件。", "The first asset appears in the Island and small widget."))
            }
        }
    }
    // Keep ranking work off the live quote path.
    private var searchingAll: Bool { market == "All" && !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private func filterMarkets() {
        if stockMarket {
            marketMatches = StockRankingPage.matches(stockPage, catalog: store.catalog, market: market, query: search)
            return
        }
        if searchingAll {
            marketMatches = USStockDirectory.bundled.matches(catalog: store.catalog, market: market, query: search)
            return
        }
        guard rankings.hasValues(for: marketSort) else { marketMatches = []; return }
        let filtered = store.catalog.filter { item in
            (market == "All" || item.market == market || (market == "OKX" && item.id.hasPrefix("okx:"))) && item.matchesMarketSearch(search)
        }
        marketMatches = rankings.ordered(filtered, by: marketSort)
    }
    private var availableAssetsSection: some View {
        Section {
            if missingRanking {
                if stockMarket ? !stocks.failed : checkingRankings || !checkedRankings {
                    ProgressView(tr("正在加载排名…", "Loading rankings…"))
                } else {
                    Text(tr("排名暂不可用", "Rankings are temporarily unavailable")).foregroundStyle(.secondary)
                    Button(tr("重试", "Retry")) { Task { await reloadRanking() } }
                }
            } else if marketMatches.isEmpty {
                if store.catalogLoading { ProgressView(tr("更新列表…", "Updating markets…")) }
                else { emptySearchHint }
            } else {
                ForEach(marketMatches) { item in
                    assetSelectionButton(item)
                        .listRowBackground(MarketPalette.surface)
                        .listRowSeparatorTint(MarketPalette.rule)
                }
            }
        }
    }
    private var emptySearchHint: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(tr("没有匹配结果", "No matches")).foregroundStyle(.secondary)
            if market != "US" { Button(tr("查看美股", "Browse US stocks")) { market = "US"; search = "" } }
            Button(tr("清除筛选", "Clear filters")) { market = "All"; search = "" }
        }.font(.subheadline)
    }
    private func assetDescription(_ item: Instrument) -> String {
        let venue = item.exchange.isEmpty ? item.quoteSourceName : item.exchange
        return [venue, item.name == item.symbol || item.name == item.id ? "" : item.name]
            .filter { !$0.isEmpty }.joined(separator: " · ")
    }
    private func assetTrendButton(_ item: Instrument, saved: Bool = false) -> some View {
        Button { detailInstrument = item } label: {
            HStack(spacing: 12) {
                AssetLogo(item: item)
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 6) {
                        Text(item.symbol).font(.headline).foregroundStyle(MarketPalette.ink)
                            .lineLimit(1).minimumScaleFactor(0.78).layoutPriority(1)
                        ViewThatFits(in: .horizontal) {
                            Text(item.typeLabel).fixedSize()
                            Text(marketLabel(item.market)).lineLimit(1)
                        }
                        .font(.caption2).foregroundStyle(MarketPalette.muted)
                        .accessibilityLabel(item.typeLabel)
                    }
                    Text(assetDescription(item)).font(.caption).foregroundStyle(MarketPalette.muted).lineLimit(2)
                }.frame(maxWidth: .infinity, alignment: .leading)
                if !saved {
                    Text(rankingLabel(item))
                        .font(.subheadline.weight(.medium).monospacedDigit()).foregroundStyle(MarketPalette.ink)
                        .lineLimit(1).minimumScaleFactor(0.75).multilineTextAlignment(.trailing)
                }
            }.frame(minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
    }
    private func assetSelectionButton(_ item: Instrument) -> some View {
        let selected = store.selected.contains(item.id)
        return HStack(spacing: 8) {
            assetTrendButton(item)
            Button { store.toggle(item) } label: {
                Image(systemName: selected ? "checkmark" : "plus")
                    .font(.system(size: 14, weight: .bold)).foregroundStyle(MarketPalette.accent)
                    .frame(width: 30, height: 30)
                    .background(selected ? MarketPalette.tint : Color.clear, in: Circle())
                    .overlay { if !selected { Circle().stroke(MarketPalette.rule, lineWidth: 1) } }
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }.buttonStyle(.borderless)
                .disabled(store.activityStarting || (selected && store.selected.count == 1))
                .accessibilityLabel(Text(item.symbol + (selected ? tr("，移除", ", remove") : tr("，添加", ", add"))))
        }
    }
    private func instrumentDetails(_ item: Instrument) -> some View {
        Form {
            Section {
                LabeledContent(tr("名称", "Name"), value: item.name)
                LabeledContent(tr("类型", "Type"), value: item.typeLabel)
                if !item.exchange.isEmpty { LabeledContent(tr("交易所", "Exchange"), value: item.exchange) }
                LabeledContent(tr("计价币种", "Price currency"), value: item.currency)
                if !item.settlementCurrency.isEmpty { LabeledContent(tr("结算币种", "Settlement currency"), value: item.settlementCurrency) }
            }
            if let quote = store.quotes[item.id] {
                Section(tr("报价", "Quote")) {
                    LabeledContent(quote.basisLabel, value: quote.formattedPrice)
                    if quote.change != nil { LabeledContent(tr("涨跌", "Change"), value: quote.changeWithPeriod) }
                    TimelineView(.periodic(from: .now, by: 5)) { context in
                        let health = QuoteHealth(quote: quote, at: context.date, reconnecting: store.errors[item.id] != nil)
                        LabeledContent(tr("状态", "Status"), value: health.label)
                    }
                    LabeledContent(tr("报价时间", "Quote time"), value: quote.updatedAt.formatted(date: .abbreviated, time: .standard))
                    Text(quote.lastReceivedLabel).font(.footnote).foregroundStyle(.secondary)
                    if !quoteNotes(quote).isEmpty { Text(quoteNotes(quote)).font(.footnote).foregroundStyle(.secondary) }
                }
            }
            if store.selected.contains(item.id) {
                Section {
                    Button { moveAsset(item.id, by: -1) } label: { Label(tr("上移", "Move up"), systemImage: "arrow.up") }
                        .disabled(store.selected.first == item.id)
                    Button { moveAsset(item.id, by: 1) } label: { Label(tr("下移", "Move down"), systemImage: "arrow.down") }
                        .disabled(store.selected.last == item.id)
                }
            }
        }.navigationTitle(item.symbol).navigationBarTitleDisplayMode(.inline)
    }
    private var settings: some View {
        Form {
            membershipSection
            Section(tr("高级权益", "Premium access")) {
                IslandBenefitSection(commerce: commerce, suspended: store.showPro)
            }.listRowBackground(MarketPalette.surface)
            PersonalEquitySettings { store.personalFeedChanged() }
            Section(tr("外观", "Appearance")) {
                Picker(selection: $language) {
                    Text(tr("跟随系统", "System")).tag("system")
                    ForEach(IslandLanguage.options, id: \.id) { option in Text(option.name).tag(option.id) }
                } label: {
                    Label(tr("语言", "Language"), systemImage: "globe")
                }
                Picker(selection: $appearance) {
                    Text(tr("跟随系统", "System")).tag("system")
                    Text(tr("深色", "Dark")).tag("dark")
                    Text(tr("浅色", "Light")).tag("light")
                } label: {
                    Label(tr("主题", "Theme"), systemImage: "circle.lefthalf.filled")
                }
                Toggle(isOn: $store.redUp) {
                    Label {
                        Text(tr("红涨绿跌", "Red for gains"))
                    } icon: {
                        HStack(spacing: 1) {
                            Image(systemName: "arrow.up").foregroundStyle(store.color(1))
                            Image(systemName: "arrow.down").foregroundStyle(store.color(-1))
                        }.font(.caption.weight(.bold)).accessibilityHidden(true)
                    }
                }.onChange(of: store.redUp) { value in
                    UserDefaults.standard.set(value, forKey: "redUp")
                    Task { await store.updateActivity() }
                }
            }.listRowBackground(MarketPalette.surface)
            Section(tr("软件更新", "Software Update")) {
                LabeledContent(tr("当前版本", "Installed version"), value: softwareUpdate.installedVersion)
                Button {
                    if softwareUpdate.newVersion != nil, let url = softwareUpdate.releaseURL {
                        openURL(url)
                    } else {
                        Task { await softwareUpdate.check(force: true) }
                    }
                } label: {
                    HStack {
                        Text(softwareUpdate.checking ? tr("正在检查…", "Checking…") : tr("检查更新", "Check for Updates"))
                        Spacer()
                        if let version = softwareUpdate.newVersion {
                            Circle().fill(Color.red).frame(width: 7, height: 7).accessibilityHidden(true)
                            Text(version).font(.footnote.monospacedDigit()).foregroundStyle(.secondary)
                        }
                    }
                }
                .accessibilityValue(softwareUpdate.newVersion.map { tr("发现新版本 ", "Update available ") + $0 } ?? "")
                .disabled(softwareUpdate.checking)
                if let status = softwareUpdate.notice { Text(status).font(.footnote).foregroundStyle(.secondary) }
                if let url = softwareUpdate.releaseURL {
                    Link(url.host == "testflight.apple.com" ? "TestFlight" : "App Store", destination: url)
                }
            }.listRowBackground(MarketPalette.surface)
            Section {
                NavigationLink { widgetHelp } label: { Label(tr("桌面小组件", "Home Screen widgets"), systemImage: "square.grid.2x2") }
                NavigationLink { marketDetails } label: { Label(tr("行情与更新", "Market & updates"), systemImage: "waveform.path") }
                NavigationLink { personalTesting } label: { Label(tr("美股个人测试", "Personal US testing"), systemImage: "person.crop.circle") }
                NavigationLink { IslandFeedbackView() } label: { Label(tr("意见反馈", "Feedback"), systemImage: "bubble.left") }
                NavigationLink { about } label: { Label(tr("关于", "About"), systemImage: "info.circle") }
            }.listRowBackground(MarketPalette.surface)
        }
        .scrollContentBackground(.hidden)
        .background(MarketPalette.paper)
        .foregroundStyle(MarketPalette.ink)
        .navigationTitle(tr("设置", "Settings"))
        .navigationBarTitleDisplayMode(.inline)
        .task { await softwareUpdate.check() }
        .refreshable { await softwareUpdate.check(force: true) }
    }
    private var membershipSection: some View {
        Section {
            Button { store.showPro = true } label: {
                HStack(spacing: 14) {
                    Image("WaveMark").resizable().scaledToFit()
                        .frame(width: 44, height: 44).accessibilityHidden(true)
                        .background(.white.opacity(0.10), in: RoundedRectangle(cornerRadius: 14))
                    VStack(alignment: .leading, spacing: 5) {
                        HStack(spacing: 6) {
                            Text("Nosce Island").font(.headline).foregroundStyle(.white)
                            Text(store.isPro ? tr("高级权益", "Premium access") : tr("基础权益", "Basic access"))
                                .font(.caption2.weight(.bold)).foregroundStyle(MarketPalette.mint)
                                .padding(.horizontal, 7).padding(.vertical, 3)
                                .background(MarketPalette.mint.opacity(0.13), in: Capsule())
                        }
                        Text(store.isPro ? tr("全尺寸小组件", "All widget sizes") : tr("权益对比", "Compare plans"))
                            .font(.caption).foregroundStyle(.white.opacity(0.8))
                    }
                    Spacer(minLength: 4)
                    Image(systemName: "chevron.right").font(.caption.weight(.semibold))
                        .foregroundStyle(MarketPalette.mint)
                }.padding(.vertical, 8).contentShape(Rectangle())
            }.buttonStyle(.plain)
                .listRowBackground(MarketPalette.brandSurface)
        }
    }
    private var widgetHelp: some View {
        Form {
            Section {
                Label(tr("小号 · 1 个资产", "Small · 1 asset"), systemImage: "square")
                Label(tr("Pro 中号 · 最多 3 个", "Pro medium · up to 3"), systemImage: "rectangle")
                Label(tr("Pro 大号 · 最多 8 个", "Pro large · up to 8"), systemImage: "rectangle.portrait")
            }
            Section(tr("添加到桌面", "Add to Home Screen")) {
                Text(tr("长按主屏幕，添加 Nosce Island 小组件，再选择尺寸。", "Touch and hold the Home Screen, add a Nosce Island widget, then choose a size."))
                Text(tr("内容跟随自选顺序。刷新由 iOS 调度，不保证逐秒更新。", "Widgets follow your watchlist order. iOS schedules refreshes; updates are not guaranteed every second.")).foregroundStyle(.secondary)
            }
            Section(tr("更新状态", "Update status")) { Text(store.widgetStockStatus).font(.footnote).foregroundStyle(.secondary) }
        }.navigationTitle(tr("桌面小组件", "Widgets")).navigationBarTitleDisplayMode(.inline)
    }
    private var marketDetails: some View {
        Form {
            Section(tr("连接", "Connection")) {
                LabeledContent(tr("App 行情", "App feed")) { Text(store.connection).multilineTextAlignment(.trailing) }
                LabeledContent(tr("灵动岛", "Dynamic Island"), value: store.activityRunning ? tr("已开启", "Active") : tr("未开启", "Inactive"))
                if store.activityRunning { Text(store.lastActivityResult).font(.footnote).foregroundStyle(.secondary) }
            }
            Section(tr("后台更新", "Background updates")) {
                Text(tr("离开 App 后，灵动岛持续更新需要服务器推送；未启用时返回 App 更新。小组件由 iOS 调度刷新。", "After leaving the app, continuous Island updates need server push. Without it, open the app for updates. iOS schedules widget refreshes."))
                Text(tr("实时活动由 iOS 管理，单次最长 8 小时。", "iOS manages Live Activities, with a maximum of 8 hours per activity.")).font(.footnote).foregroundStyle(.secondary)
            }
        }.navigationTitle(tr("行情与更新", "Market & updates")).navigationBarTitleDisplayMode(.inline)
    }
    private var personalTesting: some View {
        Form {
            Section {
                Text(tr("Alpaca IEX 仅供指定用户个人测试，不属于 Pro 权益。", "Alpaca IEX access is limited to personal testing and is separate from Pro.")).font(.subheadline).foregroundStyle(.secondary)
            }
            Section {
                if let user = commerce.profile?.userId {
                    Text(user).font(.footnote.monospaced()).textSelection(.enabled)
                    ShareLink(item: user) { Label(tr("分享编号", "Share ID"), systemImage: "square.and.arrow.up") }
                } else { Button(tr("获取编号", "Load ID")) { Task { await commerce.refresh() } } }
            } header: { Text(tr("测试用户编号", "Test user ID")) }
              footer: { Text(tr("在管理后台选择此编号并保存，即可启用个人测试。", "Select this ID in admin services to enable personal testing.")) }
            if let notice = store.stockNotice { Section { Text(notice).font(.footnote).foregroundStyle(.secondary) } }
        }.navigationTitle(tr("美股个人测试", "Personal US testing")).navigationBarTitleDisplayMode(.inline)
    }
    private var about: some View {
        Form {
            Section {
                LabeledContent("Nosce Island", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—")
                LabeledContent(tr("构建", "Build"), value: Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "—")
            }
            Section {
                if let raw = commerce.profile?.privacyURL, let url = URL(string: raw) { Link(tr("隐私政策", "Privacy policy"), destination: url) }
                if let raw = commerce.profile?.termsURL, let url = URL(string: raw) { Link(tr("使用条款", "Terms"), destination: url) }
            }
            Section {
                Button(tr("删除设备服务数据", "Delete device service data"), role: .destructive) { confirmDeletion = true }.disabled(deleting)
            } header: { EmptyView() }
              footer: { Text(tr("自选列表保留。删除设备服务数据不会取消 Apple 订阅。", "Your watchlist is retained. Deleting device data does not cancel Apple subscriptions.")) }
        }.navigationTitle(tr("关于", "About")).navigationBarTitleDisplayMode(.inline)
    }
}

struct ProMembershipView: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var colorScheme
    @EnvironmentObject private var store: MarketStore
    @EnvironmentObject private var commerce: CommerceStore
    private var surface: Color { MarketPalette.surface }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    introduction
                    IslandBenefitSection(commerce: commerce, inSheet: true)
                    comparison
                    details
                }.padding(24)
            }
            .background(MarketPalette.paper)
            .navigationTitle(tr("会员", "Membership"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(tr("完成", "Done")) { dismiss() } } }
        }
        .tint(MarketPalette.accent)
        .task { await commerce.refresh() }
    }
    private var introduction: some View {
        VStack(alignment: .leading, spacing: 12) {
            Image(systemName: "sparkles").font(.largeTitle).foregroundStyle(MarketPalette.accent).accessibilityHidden(true)
            Text(tr("高级权益", "Premium access")).font(.largeTitle.bold())
            Text(tr("多资产轮播，全尺寸小组件。", "Multi-asset rotation. Every widget size."))
                .font(.subheadline).foregroundStyle(.secondary)
            if commerce.deviceAccess?.accounts.first?.lifetime == true {
                Label(tr("永久有效", "Lifetime access"), systemImage: "checkmark.seal")
            } else if store.isPro, let expiry = commerce.deviceAccess?.accounts.first?.validUntil.map(Date.init(timeIntervalSince1970:)) ?? store.proExpiresAt {
                Label(tr("有效至 ", "Active through ") + expiry.formatted(date: .abbreviated, time: .omitted), systemImage: "checkmark.seal")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }
    private var comparison: some View {
        VStack(spacing: 0) {
            HStack {
                Text(tr("权益对比", "Compare plans")).font(.subheadline.bold())
                Spacer()
                if !dynamicTypeSize.isAccessibilitySize {
                    Text(tr("基础权益", "Basic access")).font(.caption).frame(width: 68)
                    Text(tr("高级权益", "Premium access")).font(.caption.bold()).foregroundStyle(MarketPalette.accent).frame(width: 84)
                }
            }.padding(.bottom, 18)
            benefitRow(tr("自选资产", "Watchlist"), free: tr("不限", "Unlimited"), pro: tr("不限", "Unlimited"))
            Divider().padding(.vertical, 14)
            benefitRow(tr("灵动岛 / 锁屏", "Island / Lock Screen"), free: tr("单资产", "Single"), pro: tr("最多 8 个轮播", "Rotate 8"))
            Divider().padding(.vertical, 14)
            benefitRow(tr("桌面小组件", "Widgets"), free: tr("小号", "Small"), pro: tr("小 · 中 · 大", "S · M · L"))
        }.padding(20).background(surface, in: RoundedRectangle(cornerRadius: 24))
    }
    private func benefitRow(_ title: String, free: String, pro: String) -> some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                VStack(alignment: .leading, spacing: 10) {
                    Text(title).font(.headline)
                    Text(tr("基础权益", "Basic access") + "  " + free).foregroundStyle(.secondary)
                    Text(tr("高级权益", "Premium access") + "  " + pro).foregroundStyle(MarketPalette.accent)
                }.frame(maxWidth: .infinity, alignment: .leading)
            } else {
                HStack(alignment: .center, spacing: 6) {
                    Text(title).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
                    Text(free).font(.caption).foregroundStyle(.secondary).frame(width: 68)
                    Text(pro).font(.caption.bold()).foregroundStyle(MarketPalette.accent).multilineTextAlignment(.center).frame(width: 84)
                }
            }
        }.fixedSize(horizontal: false, vertical: true)
    }
    private var details: some View {
        VStack(alignment: .leading, spacing: 18) {
            Label(tr("两版采用相同的行情刷新策略。", "Both plans share the same refresh policy."), systemImage: "checkmark.shield")
                .font(.caption).foregroundStyle(.secondary)
            DisclosureGroup(tr("关于权益与更新", "About access and updates")) {
                VStack(alignment: .leading, spacing: 12) {
                    Text(tr("基础权益可使用全部自选。多资产轮播和中、大号小组件需高级权益。", "Watchlists are unlimited. Rotation and larger widgets require premium access."))
                    Text(tr("后台推送和小组件刷新受 iOS 调度影响，不承诺逐秒送达。两版均可调整自选顺序、涨跌配色与外观。", "iOS controls background delivery and widget refreshes; second-by-second delivery is not guaranteed. Both plans support reordering, gain/loss colors and themes."))
                    Text(tr("本期不含价格提醒、持仓盈亏、跨设备同步和公开美股数据服务。个人 Alpaca IEX 测试资格与 Pro 分开。", "Price alerts, portfolio P&L, cross-device sync and public US stock data are not included. Personal Alpaca IEX testing is separate from Pro."))
                }.font(.caption).foregroundStyle(.secondary).padding(.top, 12)
            }.font(.subheadline)
            if commerce.profile?.verificationEnabled == true {
                Button(tr("恢复历史 Apple 购买", "Restore past Apple purchases")) { Task { await commerce.restore() } }
                    .font(.subheadline).disabled(commerce.busy)
                if let notice = commerce.notice { Text(notice).font(.caption).foregroundStyle(.secondary) }
            }
            HStack(spacing: 20) {
                if let raw = commerce.profile?.privacyURL, let url = URL(string: raw) { Link(tr("隐私政策", "Privacy"), destination: url) }
                if let raw = commerce.profile?.termsURL, let url = URL(string: raw) { Link(tr("订阅条款", "Terms"), destination: url) }
            }.font(.caption)
        }
    }
}

/// Curated local marks: resolve by asset class, never guess a company from a domain.
struct AssetLogo: View {
    let item: Instrument
    var size: CGFloat = 32
    private var assetName: String? {
        let symbol = item.symbol.uppercased()
        if item.id.hasPrefix("stock:") || item.market == "US" {
            let stocks = ["AAPL": "AAPL", "TSLA": "TSLA", "NVDA": "NVDA", "MSFT": "MSFT", "GOOG": "GOOGL", "GOOGL": "GOOGL", "AMZN": "AMZN", "META": "META"]
            return stocks[symbol].map { "Asset-" + $0 }
        }
        guard item.market == "Crypto", !item.id.hasPrefix("stock:") else { return nil }
        var base = symbol
        if item.id.hasPrefix("bn:"), base.hasSuffix("USDT") { base = String(base.dropLast(4)) }
        let coins: Set<String> = ["BTC", "ETH", "SOL", "BNB", "XRP", "DOGE", "ADA", "AVAX", "LINK", "USDT", "USDC"]
        return coins.contains(base) ? "Asset-" + base : nil
    }
    var body: some View {
        Group {
            if let issuer = IssuerLogos.image(for: item.id) {
                Image(decorative: issuer, scale: 1).resizable().scaledToFit()
                    .padding(size * 0.07).background(Color.white)
            } else if let name = assetName {
                Image(name).renderingMode(.original).resizable().scaledToFit().background(Color.white)
            } else if let logo = MarketAssetLogos.image(for: item.id) {
                logo.resizable().scaledToFit().background(Color.white)
            } else if let stock = YahooEquities(item.id) {
                StockLogo(ticker: stock.ticker, size: size)
            } else {
                ZStack {
                    Circle().fill(MarketPalette.tint)
                    Text(String(item.symbol.prefix(3))).font(.system(size: size * 0.32, weight: .semibold))
                        .foregroundStyle(MarketPalette.accent).minimumScaleFactor(0.7).lineLimit(1).padding(3)
                }
            }
        }.frame(width: size, height: size).clipShape(Circle()).accessibilityHidden(true)
    }
}

private struct IslandTabBar: View {
    @Binding var selection: Int
    @GestureState private var fingerX: CGFloat?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var labels: [(String, String)] {
        [(tr("自选", "Watchlist"), "star"), (tr("市场", "Markets"), "chart.bar.xaxis"),
         (tr("设置", "Settings"), "slider.horizontal.3")]
    }

    var body: some View {
        GeometryReader { geometry in
            let cell = geometry.size.width / CGFloat(labels.count)
            let settled = (CGFloat(selection) + 0.5) * cell
            let center = min(geometry.size.width - cell / 2, max(cell / 2, fingerX ?? settled))
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(MarketPalette.tint)
                    .frame(width: cell - 8 + (fingerX == nil || reduceMotion ? 0 : 7), height: 48)
                    .position(x: center, y: geometry.size.height / 2)
                    .allowsHitTesting(false)
                HStack(spacing: 0) {
                    ForEach(labels.indices, id: \.self) { index in
                        let title = labels[index]
                        Button { selection = index } label: {
                            VStack(spacing: 3) {
                                Image(systemName: title.1).font(.system(size: 17, weight: .semibold))
                                    .symbolVariant(selection == index ? .fill : .none)
                                Text(title.0).font(.caption2.weight(.semibold)).lineLimit(1).minimumScaleFactor(0.8)
                            }
                            .foregroundStyle(selection == index ? MarketPalette.accent : MarketPalette.muted)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(title.0)
                        .accessibilityAddTraits(selection == index ? .isSelected : [])
                    }
                }
            }
            .contentShape(Rectangle())
            .highPriorityGesture(DragGesture(minimumDistance: 8)
                .updating($fingerX) { value, state, _ in state = value.location.x }
                .onEnded { value in
                    guard cell > 0 else { return }
                    selection = max(0, min(labels.count - 1, Int(value.location.x / cell)))
                })
            .animation(reduceMotion || fingerX != nil ? nil : .spring(response: 0.28, dampingFraction: 0.84), value: center)
        }
        .frame(height: 54)
        .padding(.horizontal, 14)
        .padding(.vertical, 5)
        .background(MarketPalette.surface)
        .overlay(alignment: .top) { MarketPalette.rule.frame(height: 0.5) }
    }
}
