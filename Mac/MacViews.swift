import SwiftUI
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
    @State private var search = ""
    @State private var market = "All"
    @State private var dragging: String?
    @State private var showMembership = false
    @State private var trendRange: MarketTrendRange = .quarterHour
    @State private var rightTab: RightTab = .watchlist
    @State private var matches: [Instrument] = []
    @Environment(\.openWindow) private var openWindow

    private enum RightTab: Hashable { case watchlist, market }
    private var displayedTrend: Instrument { store.trendInstrument ?? store.activeItems.first ?? store.primary }

    var body: some View {
        VStack(spacing: 0) {
            MacUpdateBanner()
            HSplitView {
                trendPane.frame(minWidth: 415, idealWidth: 660, maxWidth: .infinity)
                instrumentsPane.frame(minWidth: 310, idealWidth: 355, maxWidth: 520)
            }
        }.tint(MarketPalette.accent)
            .onAppear {
                filterMarkets()
                store.openWatchlist = { openWindow(id: "watchlist"); NSApp.activate(ignoringOtherApps: true) }
            }
            .onChange(of: search) { _ in filterMarkets() }
            .onChange(of: market) { _ in filterMarkets() }
            .onChange(of: store.catalogRevision) { _ in filterMarkets() }
            .sheet(isPresented: $showMembership) { MacMembershipView(commerce: store.commerce) }
    }

    private var trendPane: some View {
        let item = displayedTrend
        return GeometryReader { geometry in
            ScrollView {
                MarketTrendView(item: item, range: $trendRange, plotHeight: max(250, geometry.size.height - 183),
                                redUp: store.redUp)
                    .id(item.id)
                    .padding(24)
            }
        }
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private var instrumentsPane: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Picker(tr("右侧视图", "Right pane"), selection: $rightTab) {
                    Text(tr("自选", "Watchlist")).tag(RightTab.watchlist)
                    Text(tr("市场", "Markets")).tag(RightTab.market)
                }
                .pickerStyle(.segmented).labelsHidden().frame(maxWidth: 220)
                Spacer()
                if rightTab == .watchlist {
                    Text("\(store.activeIDs.count)/\(store.isPro ? 8 : 3)")
                        .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                } else if store.loadingCatalog {
                    ProgressView().controlSize(.small)
                } else {
                    Button { store.reloadCatalog() } label: { Image(systemName: "arrow.clockwise") }
                        .help(tr("刷新市场列表", "Reload markets"))
                }
            }.padding(16)

            if rightTab == .watchlist { watchlistPane } else { marketPane }

            Divider()
            HStack(spacing: 8) {
                Toggle(tr("悬浮卡片", "Floating card"), isOn: $store.floatingVisible).toggleStyle(.switch)
                Spacer(minLength: 0)
                Button(store.isPro ? "Pro" : tr("查看 Pro", "View Pro")) { showMembership = true }
                Button { openWindow(id: "preferences") } label: { Image(systemName: "slider.horizontal.3") }
                    .help(tr("设置", "Settings"))
            }.padding(12)
            if let notice = store.actionNotice {
                Text(notice).font(.caption).foregroundStyle(.secondary).padding([.horizontal, .bottom], 12)
            }
        }
    }

    private var watchlistPane: some View {
        ScrollView {
            LazyVStack(spacing: 8) {
                ForEach(store.savedItems) { item in
                    VStack(alignment: .leading, spacing: 6) {
                        MacQuoteRow(store: store, item: item)
                        VStack(alignment: .leading, spacing: 4) {
                            if let quote = store.quotes[item.id] {
                                Text([quote.source, quote.basisLabel, quote.statusLabel].joined(separator: " · ")).lineLimit(2)
                                if quote.basis == "last" {
                                    Text(tr("成交 ", "Trade ") + quote.updatedAt.formatted(date: .omitted, time: .shortened))
                                        .monospacedDigit()
                                }
                            } else {
                                Text(item.exchange.isEmpty ? item.typeLabel : item.exchange)
                            }
                            if !store.activeIDs.contains(item.id) {
                                Text(tr("已保留 · Pro 启用", "Saved · needs Pro"))
                            }
                        }
                        .font(.caption2).foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 12).padding(.bottom, 10)
                    .background(.background, in: RoundedRectangle(cornerRadius: 14))
                    .overlay {
                        if displayedTrend.id == item.id {
                            RoundedRectangle(cornerRadius: 14).strokeBorder(MarketPalette.accent.opacity(0.45))
                        }
                    }
                    .opacity(store.activeIDs.contains(item.id) ? 1 : 0.6)
                    .contentShape(Rectangle())
                    .onTapGesture { store.requestTrend(item) }
                    .accessibilityAction(named: Text(tr("查看走势", "View trend"))) { store.requestTrend(item) }
                    .onDrag { dragging = item.id; return NSItemProvider(object: item.id as NSString) }
                    .onDrop(of: [UTType.text], isTargeted: nil) { providers in
                        guard let source = dragging, source != item.id, let provider = providers.first else { return false }
                        dragging = nil
                        provider.loadObject(ofClass: NSString.self) { value, _ in
                            guard let payload = value as? String, payload == source else { return }
                            Task { @MainActor in store.move(source, onto: item.id) }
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

    private var marketPane: some View {
        VStack(alignment: .leading, spacing: 0) {
            TextField(tr("搜索代码或名称", "Search ticker or name"), text: $search)
                .textFieldStyle(.roundedBorder).padding(.horizontal, 16)
            Picker(tr("市场", "Market"), selection: $market) {
                Text(tr("全部", "All")).tag("All")
                Text(tr("加密", "Crypto")).tag("Crypto")
                Text(tr("合约", "Contracts")).tag("Contracts")
                Text(tr("美股", "US")).tag("US")
            }.pickerStyle(.segmented).labelsHidden().padding(16)
            if market == "US", let notice = store.stockNotice {
                Text(notice).font(.caption).foregroundStyle(.secondary).padding(.horizontal, 16).padding(.bottom, 8)
            }
            if let notice = store.catalogNotice {
                Text(notice).font(.caption).foregroundStyle(.secondary).padding(.horizontal, 16)
            }
            List(matches) { item in
                HStack(spacing: 10) {
                    Button { store.requestTrend(item) } label: {
                        HStack(spacing: 10) {
                            MacAssetLogo(item: item, size: 26)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(item.symbol).font(.headline)
                                Text([item.name == item.symbol ? "" : item.name, item.typeLabel, item.exchange]
                                    .filter { !$0.isEmpty }.joined(separator: " · "))
                                    .font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            }
                            Spacer(minLength: 4)
                        }.contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
                    Button { store.toggle(item) } label: {
                        Image(systemName: store.watchlist.ids.contains(item.id) ? "checkmark.circle.fill" : "plus.circle")
                    }.buttonStyle(.borderless).help(tr("添加或移除自选", "Add or remove asset"))
                        .disabled(store.watchlist.ids == [item.id])
                }.padding(.vertical, 5)
            }.listStyle(.plain)
            if matches.isEmpty && !store.loadingCatalog {
                Text(tr("没有匹配结果", "No matches")).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity).padding()
            }
        }
    }

    private func filterMarkets() {
        matches = store.catalog.filter { item in
            (market == "All" || item.market == market) && (search.isEmpty ||
                [item.symbol, item.name, item.id].joined(separator: " ").localizedCaseInsensitiveContains(search))
        }
    }
}

struct MacMenuView: View {
    @ObservedObject var store: MacMarketStore
    @Environment(\.openWindow) private var openWindow
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack { Text("Nosce Island").font(.headline); Spacer(); if store.isPro { Text("Pro").font(.caption).foregroundStyle(.secondary) } }
            Divider()
            ScrollView { VStack(spacing: 0) { ForEach(store.activeItems) { item in
                Button {
                    store.requestTrend(item)
                    openWindow(id: "watchlist")
                    NSApp.activate(ignoringOtherApps: true)
                } label: { MacQuoteRow(store: store, item: item, compact: true).contentShape(Rectangle()) }
                    .buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
            } } }
                .frame(height: min(CGFloat(store.activeItems.count) * 76, 360))
            MacUpdateBanner()
            Divider()
            Toggle(tr("悬浮卡片", "Floating card"), isOn: $store.floatingVisible)
            HStack {
                Button(tr("自选", "Watchlist")) { openWindow(id: "watchlist"); NSApp.activate(ignoringOtherApps: true) }
                Button(tr("设置", "Settings")) { openWindow(id: "preferences"); NSApp.activate(ignoringOtherApps: true) }
                Spacer()
                Button(tr("退出", "Quit")) { NSApp.terminate(nil) }
            }.font(.caption).padding(.top, 6)
        }.padding(16).frame(width: 320).tint(MarketPalette.accent)
    }
}

struct MacFloatingView: View {
    static let width: CGFloat = 252
    static let minimumWidth: CGFloat = 230
    static let rowHeight: CGFloat = 33
    static func height(for rows: Int) -> CGFloat {
        61 + CGFloat(max(1, rows)) * rowHeight
    }

    @AppStorage(IslandLanguage.preference) private var language = "system"
    @ObservedObject var store: MacMarketStore

    var body: some View {
        let _ = language
        VStack(spacing: 4) {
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
            }.buttonStyle(.borderless).frame(height: 20)
            Divider()
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(store.displayItems) { item in
                        Button {
                            store.requestTrend(item)
                            store.openWatchlist?()
                        } label: {
                            quoteRow(item).contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityHint(tr("查看走势", "View trend"))
                    }
                }
            }.scrollIndicators(.hidden)
        }.padding(.horizontal, 10).padding(.top, 27).padding(.bottom, 7)
            .background(.ultraThinMaterial).preferredColorScheme(store.colorScheme).tint(MarketPalette.accent)
    }

    private func quoteRow(_ item: Instrument) -> some View {
        let quote = store.quotes[item.id]
        let health = store.health(for: item.id)
        let price = quote?.formattedPrice ?? "—"
        let change = quote?.change == nil ? nil : quote?.changeWithPeriod
        let color = health == .current ? store.color(quote?.change) : Color.secondary
        let details = [item.symbol, price, change, health.label, quote?.lastReceivedLabel, quote?.source, quote?.basisLabel]
            .compactMap { $0 }.joined(separator: " · ")
        return HStack(spacing: 5) {
            MacAssetLogo(item: item, size: 19)
            Text(item.symbol).font(.subheadline.weight(.semibold)).lineLimit(1)
                .minimumScaleFactor(0.7)
            if health != .current {
                Image(systemName: health == .outdated ? "clock" : "arrow.clockwise")
                    .font(.caption2).foregroundStyle(.secondary)
            }
            Spacer(minLength: 3)
            Text(price).font(.subheadline.monospacedDigit().weight(.semibold))
                .foregroundStyle(color).lineLimit(1).minimumScaleFactor(0.7).layoutPriority(1)
            if let change {
                Text(change).font(.caption2.monospacedDigit()).foregroundStyle(color)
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
    @EnvironmentObject private var updates: MacUpdateStore
    @ObservedObject var store: MacMarketStore
    var body: some View {
        Form {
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
        if let release = updates.available, alwaysVisible || updates.shouldShowBanner || updates.installing {
            VStack(alignment: .leading, spacing: 7) {
                if let transfer = updates.transfer {
                    downloadProgress(transfer)
                } else {
                    HStack(spacing: 10) {
                        Image(systemName: "arrow.down.circle.fill").foregroundStyle(MarketPalette.accent)
                        Text(tr("新版本 ", "Update ") + release.version).font(.callout.weight(.medium))
                        Spacer(minLength: 4)
                        if updates.installing {
                            ProgressView().controlSize(.small)
                        } else {
                            if !alwaysVisible {
                                Button(tr("稍后", "Later")) { updates.deferUpdate() }.buttonStyle(.borderless).controlSize(.small)
                            }
                            Button(tr("安装更新", "Install Update")) { Task { await updates.install() } }
                                .buttonStyle(.borderedProminent).controlSize(.small).disabled(updates.checking)
                        }
                    }
                    if let notice = updates.notice {
                        Text(notice).font(.caption).foregroundStyle(.secondary)
                            .textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }.padding(12).background(MarketPalette.accent.opacity(0.09), in: RoundedRectangle(cornerRadius: 10))
        }
    }

    private func downloadProgress(_ transfer: MacUpdateTransfer) -> some View {
        let label = tr("正在下载更新", "Downloading update")
        let percentage = transfer.fraction.map { $0.formatted(.percent.precision(.fractionLength(0))) }
        let received = ByteCountFormatter.string(fromByteCount: transfer.received, countStyle: .file)
        let size = transfer.expected.map { received + " / " + ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) } ?? received
        let speed = transfer.bytesPerSecond.map { ByteCountFormatter.string(fromByteCount: $0, countStyle: .file) + "/s" }
        return VStack(alignment: .leading, spacing: 7) {
            HStack(alignment: .top, spacing: 9) {
                Image(systemName: "arrow.down.to.line").foregroundStyle(MarketPalette.accent)
                VStack(alignment: .leading, spacing: 3) {
                    Text([label, percentage].compactMap { $0 }.joined(separator: " "))
                        .font(.callout.weight(.semibold)).monospacedDigit()
                    Text([size, speed].compactMap { $0 }.joined(separator: " · "))
                        .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
            }
            if let fraction = transfer.fraction {
                ProgressView(value: fraction).accessibilityLabel(label)
            } else {
                ProgressView().accessibilityLabel(label)
            }
        }.tint(MarketPalette.accent)
    }
}
