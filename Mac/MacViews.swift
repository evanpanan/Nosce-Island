import SwiftUI
import Charts
import AppKit
import UniformTypeIdentifiers
import ServiceManagement
import StoreKit

struct MacAssetLogo: View {
    let item: Instrument
    var size: CGFloat = 30
    var assetName: String? {
        let symbol = item.symbol.uppercased()
        if item.id.hasPrefix("stock:") || item.market == "US" {
            let stocks = ["XMAX":"XMAX", "AAPL":"AAPL", "TSLA":"TSLA", "NVDA":"NVDA", "MSFT":"MSFT", "GOOG":"GOOGL", "GOOGL":"GOOGL", "AMZN":"AMZN", "META":"META"]
            return stocks[symbol].map { "Asset-" + $0 }
        }
        guard item.market == "Crypto", !item.id.hasPrefix("stock:") else { return nil }
        let coins: Set<String> = ["BTC", "ETH", "SOL", "BNB", "XRP", "DOGE", "ADA", "AVAX", "LINK", "USDT", "USDC"]
        return coins.contains(symbol) ? "Asset-" + symbol : nil
    }
    var body: some View {
        Group {
            if let name = assetName { Image(name).renderingMode(.original).resizable().scaledToFit().background(.white) }
            else { Text(String(item.symbol.prefix(2))).font(.system(size: size * 0.3, weight: .semibold)).frame(maxWidth: .infinity, maxHeight: .infinity).background(.quaternary) }
        }.frame(width: size, height: size).clipShape(Circle()).accessibilityHidden(true)
    }
}

struct MacQuoteRow: View {
    @ObservedObject var store: MacMarketStore
    let item: Instrument
    var compact = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        let quote = store.quotes[item.id]
        let health = store.health(for: item.id)
        HStack(alignment: .center, spacing: 12) {
            MacAssetLogo(item: item, size: compact ? 26 : 34)
            VStack(alignment: .leading, spacing: 5) {
                Text(item.symbol).font(compact ? .headline : .title3.weight(.semibold)).lineLimit(1)
                if !compact { Text(item.typeLabel).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                if store.activeIDs.contains(item.id) {
                    Label(health.label, systemImage: health == .outdated ? "clock" : "circle.fill")
                        .font(.caption2).foregroundStyle(health == .current ? MarketPalette.accent : Color.secondary)
                        .lineLimit(1)
                    if let quote {
                        Text(quote.lastReceivedLabel).font(.caption2.monospacedDigit()).foregroundStyle(.secondary)
                            .lineLimit(1).minimumScaleFactor(0.75)
                    }
                }
            }
            Spacer(minLength: 8)
            VStack(alignment: .trailing, spacing: 5) {
                Text(quote?.formattedPrice ?? "—").font(compact ? .body.monospacedDigit().weight(.semibold) : .title3.monospacedDigit().weight(.semibold))
                    .foregroundStyle(store.color(quote?.change)).lineLimit(1).minimumScaleFactor(0.65)
                    .contentTransition(.numericText())
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.25), value: quote?.formattedPrice)
                if let quote, let _ = quote.change {
                    Text(quote.changeWithPeriod).font(.caption.monospacedDigit()).foregroundStyle(store.color(quote.change))
                }
                if compact, let quote {
                    Text(quote.source + " · " + quote.basisLabel)
                        .font(.caption2).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.7)
                }
            }
        }.padding(.vertical, compact ? 7 : 12).accessibilityElement(children: .combine)
    }
}

struct MacMainView: View {
    @ObservedObject var store: MacMarketStore
    @Environment(\.openSettings) private var openSettings
    @State private var search = ""
    @State private var market = "All"
    @State private var dragging: String?
    @State private var showMembership = false
    @State private var trendItem: Instrument?
    @State private var trendRange: MacTrendRange = .day
    @State private var rightTab: RightTab = .market
    private enum RightTab: Hashable { case market, trend }
    @State private var matches: [Instrument] = []
    @Environment(\.openWindow) private var openWindow
    private func showTrend(_ item: Instrument) {
        trendItem = item
        rightTab = .trend
    }

    private func filterMarkets() {
        matches = store.catalog.filter { item in
            (market == "All" || item.market == market) && (search.isEmpty || [item.symbol, item.name, item.id].joined(separator: " ").localizedCaseInsensitiveContains(search))
        }
    }
    var body: some View {
        VStack(spacing: 0) {
            MacUpdateBanner()
            HSplitView {
            VStack(alignment: .leading, spacing: 0) {
                HStack {
                    Text(tr("我的自选", "Watchlist")).font(.title2.weight(.semibold))
                    Spacer()
                    Text("\(store.activeIDs.count)/\(store.isPro ? 8 : 3)").font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }.padding(20)
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(store.savedItems) { item in
                            VStack(alignment: .leading, spacing: 6) {
                                MacQuoteRow(store: store, item: item)
                                HStack {
                                    if let quote = store.quotes[item.id] {
                                        Text([quote.source, quote.basisLabel, quote.statusLabel].joined(separator: " · ")).lineLimit(2)
                                        Spacer()
                                        if quote.basis == "last" {
                                            Text(tr("成交 ", "Trade ") + quote.updatedAt.formatted(date: .omitted, time: .shortened))
                                                .monospacedDigit().lineLimit(1)
                                        }
                                    } else { Text(item.exchange.isEmpty ? item.typeLabel : item.exchange) }
                                    Button(tr("走势", "Trend")) { showTrend(item) }
                                        .buttonStyle(.borderless)
                                    Image(systemName: "line.3.horizontal").accessibilityLabel(tr("拖动排序", "Drag to reorder"))
                                }.font(.caption2).foregroundStyle(.secondary)
                                if !store.activeIDs.contains(item.id) { Text(tr("已保留 · Pro 启用", "Saved · needs Pro")).font(.caption).foregroundStyle(.secondary) }
                            }.padding(.horizontal, 14).padding(.bottom, 12)
                                .background(.background, in: RoundedRectangle(cornerRadius: 18))
                                .opacity(store.activeIDs.contains(item.id) ? 1 : 0.6)
                                .onDrag { dragging = item.id; return NSItemProvider(object: item.id as NSString) }
                                .onDrop(of: [UTType.text], isTargeted: nil) { providers in
                                    guard let source = dragging, let provider = providers.first else { return false }
                                    provider.loadObject(ofClass: NSString.self) { value, _ in
                                        guard let payload = value as? String, payload == source else { return }
                                        Task { @MainActor in store.move(source, before: item.id) }
                                    }
                                    dragging = nil; return true
                                }
                                .contextMenu {
                                    Button(tr("移到第一位", "Move to first")) { if let first = store.watchlist.ids.first { store.move(item.id, before: first) } }
                                    Button(tr("移除", "Remove")) { store.toggle(item) }.disabled(store.watchlist.ids.count == 1)
                                }
                        }
                    }.padding(.horizontal, 16).padding(.bottom, 16)
                }
                Divider()
                HStack {
                    Toggle(tr("悬浮卡片", "Floating card"), isOn: $store.floatingVisible).toggleStyle(.switch)
                    Spacer()
                    Button { openSettings() } label: { Image(systemName: "slider.horizontal.3") }.help(tr("设置", "Settings"))
                }.padding(16)
                if let notice = store.actionNotice { Text(notice).font(.caption).foregroundStyle(.secondary).padding([.horizontal, .bottom], 16) }
            }.frame(minWidth: 330, idealWidth: 390).background(Color(nsColor: .windowBackgroundColor))
            VStack(alignment: .leading, spacing: 0) {
                HStack {
                    Picker(tr("右侧视图", "Right pane"), selection: $rightTab) {
                        Text(tr("市场", "Markets")).tag(RightTab.market)
                        Text(tr("走势", "Trend")).tag(RightTab.trend)
                    }
                    .pickerStyle(.segmented).labelsHidden().frame(maxWidth: 220)
                    Spacer()
                    if rightTab == .market {
                        if store.loadingCatalog { ProgressView().controlSize(.small) }
                        else { Button { store.reloadCatalog() } label: { Image(systemName: "arrow.clockwise") }.help(tr("刷新市场列表", "Reload markets")) }
                    }
                }.padding(20)
                if rightTab == .trend {
                    let item = trendItem ?? store.activeItems.first ?? store.primary
                    ScrollView {
                        MacTrendView(item: item, range: $trendRange)
                            .id(item.id)
                            .padding([.horizontal, .bottom], 20)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                } else {
                    TextField(tr("搜索代码或名称", "Search ticker or name"), text: $search).textFieldStyle(.roundedBorder).padding(.horizontal, 16)
                    Picker(tr("市场", "Market"), selection: $market) {
                        Text(tr("全部", "All")).tag("All"); Text(tr("加密", "Crypto")).tag("Crypto")
                        Text(tr("合约", "Contracts")).tag("Contracts"); Text(tr("美股", "US")).tag("US")
                    }.pickerStyle(.segmented).labelsHidden().padding(16)
                    if market == "US", let notice = store.stockNotice {
                        Text(notice).font(.caption).foregroundStyle(.secondary).padding(.horizontal, 16).padding(.bottom, 8)
                    }
                    if let notice = store.catalogNotice { Text(notice).font(.caption).foregroundStyle(.secondary).padding(.horizontal, 16) }
                    List {
                        ForEach(matches) { item in
                            HStack(spacing: 10) {
                                MacAssetLogo(item: item, size: 26)
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(item.symbol).font(.headline)
                                    Text([item.name == item.symbol ? "" : item.name, item.typeLabel, item.exchange].filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                                }
                                Spacer(minLength: 4)
                                Button(tr("走势", "Trend")) { showTrend(item) }.buttonStyle(.borderless)
                                Button { store.toggle(item) } label: { Image(systemName: store.watchlist.ids.contains(item.id) ? "checkmark.circle.fill" : "plus.circle") }
                                    .buttonStyle(.borderless).help(tr("添加或移除自选", "Add or remove asset"))
                                    .disabled(store.watchlist.ids == [item.id])
                            }.padding(.vertical, 5)
                        }
                    }.listStyle(.plain)
                    if matches.isEmpty && !store.loadingCatalog { Text(tr("没有匹配结果", "No matches")).foregroundStyle(.secondary).frame(maxWidth: .infinity).padding() }
                }
                Divider()
                HStack {
                    Button(store.isPro ? "Pro" : tr("查看 Pro", "View Pro")) { showMembership = true }
                    Spacer()
                    Text(tr("价格来自实时数据源", "Prices from live sources")).font(.caption2).foregroundStyle(.secondary)
                }.padding(16)
            }.frame(minWidth: 310, idealWidth: 380)
            }
        }.tint(MarketPalette.accent)
            .onAppear { filterMarkets(); store.openWatchlist = { openWindow(id: "watchlist"); NSApp.activate(ignoringOtherApps: true) } }
            .onChange(of: search) { _, _ in filterMarkets() }
            .onChange(of: market) { _, _ in filterMarkets() }
            .onChange(of: store.catalogRevision) { _, _ in filterMarkets() }
            .sheet(isPresented: $showMembership) { MacMembershipView(commerce: store.commerce) }
    }
}

struct MacMenuView: View {
    @ObservedObject var store: MacMarketStore
    @Environment(\.openWindow) private var openWindow
    @Environment(\.openSettings) private var openSettings
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack { Text("Nosce Island").font(.headline); Spacer(); if store.isPro { Text("Pro").font(.caption).foregroundStyle(.secondary) } }
            Divider()
            ScrollView { VStack(spacing: 0) { ForEach(store.activeItems) { item in MacQuoteRow(store: store, item: item, compact: true) } } }
                .frame(height: min(CGFloat(store.activeItems.count) * 76, 360))
            MacUpdateBanner()
            Divider()
            Toggle(tr("悬浮卡片", "Floating card"), isOn: $store.floatingVisible)
            HStack {
                Button(tr("自选", "Watchlist")) { openWindow(id: "watchlist"); NSApp.activate(ignoringOtherApps: true) }
                Button(tr("设置", "Settings")) { openSettings(); NSApp.activate(ignoringOtherApps: true) }
                Spacer()
                Button(tr("退出", "Quit")) { NSApp.terminate(nil) }
            }.font(.caption).padding(.top, 6)
        }.padding(16).frame(width: 320).tint(MarketPalette.accent)
    }
}

struct MacFloatingView: View {
    @ObservedObject var store: MacMarketStore
    @Environment(\.openWindow) private var openWindow
    var body: some View {
        VStack(spacing: 8) {
            HStack {
                Image(systemName: "waveform.path").foregroundStyle(MarketPalette.accent)
                Text("NOSCE ISLAND").font(.caption.weight(.semibold))
                Spacer()
                Button { store.floatingPinned.toggle() } label: { Image(systemName: store.floatingPinned ? "pin.fill" : "pin") }.help(tr("置顶", "Keep on top"))
                Button { store.floatingLocked.toggle() } label: { Image(systemName: store.floatingLocked ? "lock.fill" : "lock.open") }.help(tr("固定／移动位置", "Lock or move position"))
            }.buttonStyle(.borderless).padding(.bottom, 4)
            ScrollView {
                LazyVStack(spacing: 2) { ForEach(store.displayItems) { item in MacQuoteRow(store: store, item: item, compact: true) } }
            }
            HStack {
                Text(tr("第一位优先", "Watchlist order")).font(.caption2).foregroundStyle(.secondary)
                Spacer()
                Button(tr("自选", "Watchlist")) { store.openWatchlist?() }.font(.caption2).buttonStyle(.plain)
            }
        }.padding(.horizontal, 16).padding(.top, 30).padding(.bottom, 14)
            .background(.ultraThinMaterial).preferredColorScheme(store.colorScheme).tint(MarketPalette.accent)
    }
}

struct MacSettingsView: View {
    @EnvironmentObject private var updates: MacUpdateStore
    @ObservedObject var store: MacMarketStore
    var body: some View {
        Form {
            Section(tr("显示", "Display")) {
                Picker(tr("外观", "Appearance"), selection: $store.appearance) {
                    Text(tr("跟随系统", "System")).tag("system"); Text(tr("浅色", "Light")).tag("light"); Text(tr("深色", "Dark")).tag("dark")
                }
                Toggle(tr("红涨绿跌", "Red up, green down"), isOn: $store.redUp)
                Toggle(tr("菜单栏轮播 · Pro", "Menu bar rotation · Pro"), isOn: $store.rotate).disabled(!store.isPro)
            }
            Section(tr("悬浮卡片", "Floating card")) {
                Toggle(tr("显示卡片", "Show card"), isOn: $store.floatingVisible)
                Toggle(tr("始终置顶", "Keep on top"), isOn: $store.floatingPinned)
                Toggle(tr("固定位置", "Lock position"), isOn: $store.floatingLocked)
                HStack { Text(tr("不透明度", "Opacity")); Slider(value: $store.floatingOpacity, in: 0.4...1); Text("\(Int(store.floatingOpacity * 100))%").monospacedDigit().frame(width: 40) }
                Text(tr("免费版显示第一个自选；Pro 可显示全部有效自选。", "Free shows the first asset; Pro shows all active watchlist assets.")).font(.caption).foregroundStyle(.secondary)
            }
            Section(tr("启动", "Startup")) {
                Toggle(tr("登录 Mac 时启动", "Launch at login"), isOn: Binding(get: { store.loginEnabled }, set: { store.setLogin($0) }))
                if let notice = store.loginNotice { Text(notice).font(.caption).foregroundStyle(.secondary) }
                if SMAppService.mainApp.status == .requiresApproval { Button(tr("打开系统设置", "Open System Settings")) { SMAppService.openSystemSettingsLoginItems() } }
            }
            Section(tr("美股个人测试", "Personal US stock testing")) {
                if let userID = store.commerce.profile?.userId {
                    LabeledContent(tr("用户编号", "User ID")) { Text(userID).font(.caption.monospaced()).textSelection(.enabled) }
                    Button(tr("复制编号", "Copy ID")) { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(userID, forType: .string) }
                } else { Text(tr("连接服务后显示用户编号。", "The device ID appears after connecting.")).font(.caption).foregroundStyle(.secondary) }
                Text(tr("后台需授权这台 Mac 的编号。IEX 个人测试资格与 Pro 分开。", "Authorize this Mac's ID in the admin console. Personal IEX testing is separate from Pro.")).font(.caption).foregroundStyle(.secondary)
                Button(tr("重新检查", "Check again")) { Task { await store.commerce.refresh(); store.reloadCatalog() } }
            }
            Section(tr("软件更新", "Software Update")) {
                MacUpdateBanner(alwaysVisible: true)
                Button(updates.checking ? tr("正在检查…", "Checking…") : tr("检查更新…", "Check for Updates…")) { Task { await updates.check(manual: true) } }.disabled(updates.checking)
                if let notice = updates.notice { Text(notice).font(.caption).foregroundStyle(.secondary) }
            }
            Section { Text("Nosce Island · Mac " + (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—")).font(.caption).foregroundStyle(.secondary) }
        }.formStyle(.grouped).frame(width: 480, height: 650).onAppear { store.refreshLoginStatus() }
            .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in store.refreshLoginStatus() }
    }
}

struct MacMembershipView: View {
    @ObservedObject var commerce: CommerceStore
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            HStack { Text("Nosce Island Pro").font(.title2.weight(.semibold)); Spacer(); Button(tr("完成", "Done")) { dismiss() } }
            Text(tr("8 个自选。菜单栏轮播。多资产悬浮卡片。", "8 assets. Menu bar rotation. Multi-asset floating card.")).foregroundStyle(.secondary)
            VStack(alignment: .leading, spacing: 6) {
                Text(tr("NOSCE 会员包含 Island Pro", "Island Pro is included with NOSCE membership")).font(.headline)
                Text(tr("会员互通准备中，尚未开放绑定与领取。上线后，NOSCE 付费会员无需另购 Island Pro。", "Membership linking is coming. Once available, paid NOSCE members can use Island Pro without a separate subscription.")).font(.callout).foregroundStyle(.secondary)
            }
            if commerce.profile?.pro == true { Label(tr("Pro 已启用", "Pro is active"), systemImage: "checkmark.seal") }
            Button(tr("恢复购买", "Restore purchases")) { Task { await commerce.restore() } }.disabled(commerce.busy)
            if let notice = commerce.notice { Text(notice).font(.caption).foregroundStyle(.secondary) }
            HStack {
                if let raw = commerce.profile?.privacyURL, let url = URL(string: raw) { Link(tr("隐私政策", "Privacy"), destination: url) }
                if let raw = commerce.profile?.termsURL, let url = URL(string: raw) { Link(tr("订阅条款", "Terms"), destination: url) }
                if commerce.profile?.pro == true { Link(tr("管理订阅", "Manage subscription"), destination: URL(string: "https://apps.apple.com/account/subscriptions")!) }
            }.font(.caption)
        }.padding(28).frame(width: 440).task { await commerce.refresh() }
    }
}


struct MacUpdateBanner: View {
    @EnvironmentObject private var updates: MacUpdateStore
    var alwaysVisible = false

    var body: some View {
        if let release = updates.available, alwaysVisible || updates.shouldShowBanner {
            HStack(spacing: 10) {
                Image(systemName: "arrow.down.circle.fill").foregroundStyle(MarketPalette.accent)
                Text(tr("新版本 ", "Update ") + release.version).font(.callout.weight(.medium))
                Spacer(minLength: 4)
                if !alwaysVisible {
                    Button(tr("稍后", "Later")) { updates.deferUpdate() }.buttonStyle(.borderless).controlSize(.small)
                }
                Button(tr("下载更新", "Download")) { updates.download() }.buttonStyle(.borderedProminent).controlSize(.small)
            }.padding(12).background(MarketPalette.accent.opacity(0.09), in: RoundedRectangle(cornerRadius: 10))
        }
    }
}

struct MacTrendView: View {
    let item: Instrument
    @Binding var range: MacTrendRange
    @State private var retry = 0
    @State private var phase = Phase.loading

    private enum Phase {
        case loading, complete([MacTrendPoint]), failed
    }

    private var marketName: String {
        item.id.hasPrefix("hl:") ? String(item.id.dropFirst(3)) : item.symbol
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 15) {
            VStack(alignment: .leading, spacing: 4) {
                Text(tr("\(marketName) 走势", "\(marketName) trend")).font(.title2.weight(.semibold))
                if let source = MacTrendHistory.source(for: item.id) {
                    Text(source + " · " + tr("成交 K 线收盘价", "Historical traded closes"))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            if MacTrendHistory.source(for: item.id) != nil {
                Picker(tr("时间范围", "Time range"), selection: $range) {
                    ForEach(MacTrendRange.allCases) { option in Text(option.label).tag(option) }
                }.pickerStyle(.segmented).labelsHidden().frame(width: 190)
                switch phase {
                case .loading:
                    ProgressView(tr("正在加载走势…", "Loading trend…"))
                        .frame(maxWidth: .infinity, minHeight: 200)
                case .complete(let points):
                    if let first = points.first, let last = points.last, points.count >= 2 {
                        plot(points, first: first, last: last)
                    } else {
                        message(tr("所选时间段内的历史收盘数据不足", "Not enough closed data for this period"))
                    }
                case .failed:
                    message(tr("暂时无法加载走势", "Trend is temporarily unavailable"))
                }
            } else {
                Text(tr("该数据源暂未提供历史走势。", "Historical prices are not available for this data source."))
                    .foregroundStyle(.secondary).frame(minHeight: 100)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: "\(range.rawValue)-\(retry)") {
            guard MacTrendHistory.source(for: item.id) != nil else { return }
            phase = .loading
            do {
                let points = try await MacTrendHistory.load(item.id, range: range)
                guard !Task.isCancelled else { return }
                phase = .complete(points)
            } catch {
                guard !Task.isCancelled else { return }
                phase = .failed
            }
        }
    }

    private func message(_ text: String) -> some View {
        VStack(spacing: 10) {
            Text(text).foregroundStyle(.secondary)
            Button(tr("重试", "Retry")) { retry += 1 }
        }.frame(maxWidth: .infinity, minHeight: 200)
    }

    private func plot(_ points: [MacTrendPoint], first: MacTrendPoint, last: MacTrendPoint) -> some View {
        let low = points.map(\.close).min() ?? last.close
        let high = points.map(\.close).max() ?? last.close
        let inset = high == low ? high * 0.005 : (high - low) * 0.08
        return VStack(alignment: .leading, spacing: 9) {
            Text(last.close.formatted(.number.precision(.significantDigits(1...9))) + (item.currency.isEmpty ? "" : " " + item.currency))
                .font(.title2.monospacedDigit().weight(.semibold))
            Text(tr("最近收盘", "Latest close") + " · " + last.time.formatted(date: .abbreviated, time: .shortened))
                .font(.caption).foregroundStyle(.secondary)
            Chart(points) { point in
                LineMark(x: .value(tr("时间", "Time"), point.time),
                         y: .value(tr("收盘价", "Close"), point.close))
                    .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                    .foregroundStyle(MarketPalette.accent)
            }
            .chartXScale(domain: first.time...last.time)
            .chartYScale(domain: max(0, low - inset)...(high + inset))
            .chartYAxis { AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) }
            .chartXAxis { AxisMarks(values: .automatic(desiredCount: 3)) }
            .frame(height: 230)
            .accessibilityLabel(tr("\(marketName) \(range.label) 历史收盘价", "\(marketName) historical closes for \(range.label)"))
        }
    }
}
