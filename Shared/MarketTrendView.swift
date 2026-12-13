import SwiftUI
import Charts

struct MarketTrendView: View {
    let item: Instrument
    @AppStorage(PersonalEquities.preference) private var personalFeed = false
    private var nativeStock: Bool { personalFeed && item.chartSymbol != nil }
    private var nativeChart: Bool { nativeStock || MarketTrendHistory.source(for: item.id) != nil }
    private var chartSource: String {
        if nativeStock { return PersonalEquities.source + " · USD · ET" }
        return item.chartSymbol == nil ? item.quoteSourceName : "TradingView · USD"
    }
    @State private var range: MarketTrendRange
    var plotHeight: CGFloat? = 230
    var redUp = false
    var markQuote: IslandQuote?
    private let sidebarVisible: Binding<Bool>?
    var onLatestTrade: ((String, MarketTrendPoint?) -> Void)?
    #if os(macOS)
    @AppStorage("mac.trendCandlesticks") private var candlesticks = false
    #elseif os(iOS)
    private let candlesticks = true
    #else
    private let candlesticks = false
    #endif
    #if os(macOS) || os(iOS)
    @AppStorage("mac.candleIndicator") private var legacyIndicator = ""
    @AppStorage("mac.candleIndicators") private var previousIndicatorSelection: String?
    @State private var indicatorSelection: String?
    @State private var indicatorMenuOpen = false
    @State private var drawing = false
    @AppStorage("mac.candleTrendLines") private var savedTrendLines = Data()
    #endif
    @State private var retry = 0
    @State private var phase = Phase.loading
    @State private var candleConnectionLost = false
    @Environment(\.locale) private var locale
    #if os(iOS)
    @Environment(\.dismiss) private var dismissChart
    @Environment(\.colorScheme) private var appColorScheme
    @AppStorage("mobileChartTheme") private var chartTheme = "system"
    #endif
    var onInstrumentInfo: (() -> Void)?

    init(item: Instrument, plotHeight: CGFloat? = 230, redUp: Bool = false,
         markQuote: IslandQuote? = nil, sidebarVisible: Binding<Bool>? = nil,
         onLatestTrade: ((String, MarketTrendPoint?) -> Void)? = nil,
         onInstrumentInfo: (() -> Void)? = nil
    ) {
        self.item = item
        self.plotHeight = plotHeight
        self.redUp = redUp
        self.markQuote = markQuote
        self.sidebarVisible = sidebarVisible
        self.onLatestTrade = onLatestTrade
        let defaults = UserDefaults.standard
        let savedPeriod = defaults.string(forKey: "chart.period." + item.id)
        _range = State(initialValue: savedPeriod.flatMap(MarketTrendRange.init(rawValue:)) ?? (item.chartSymbol == nil ? .quarterHour : .day))
        #if os(macOS) || os(iOS)
        _indicatorSelection = State(initialValue: defaults.string(forKey: "chart.indicators." + item.id))
        #endif
        self.onInstrumentInfo = onInstrumentInfo
    }

    private enum Phase {
        case loading, complete([MarketTrendPoint], MarketTrendRange), failed
    }

    // The visible chart, its time scale and its drawings always belong to one interval.
    private var displayedRange: MarketTrendRange {
        if case let .complete(_, displayed) = phase { return displayed }
        return range
    }

    private var marketName: String {
        item.id.hasPrefix("hl:") ? String(item.id.dropFirst(3)) : item.symbol
    }

    private var currencySuffix: String {
        let currency = MarketTrendHistory.currency(for: item)
        return currency.isEmpty ? "" : " " + currency
    }

    private var rangeSelection: Binding<MarketTrendRange> {
        Binding {
            range
        } set: { selected in
            guard range != selected else { return }
            range = selected
            UserDefaults.standard.set(selected.rawValue, forKey: "chart.period." + item.id)
        }
    }

    var body: some View {
        chartLayout
        #if os(macOS) || os(iOS)
        .onChange(of: range) { _ in drawing = false }
        #endif
        #if os(macOS)
        .onChange(of: candlesticks) { _ in drawing = false }
        #endif
        .task(id: "\(item.id)-\(range.rawValue)-\(retry)-\(personalFeed && item.chartSymbol != nil)") {
            onLatestTrade?(item.id, nil)
            if item.chartSymbol != nil {
                if nativeStock { await loadPersonalHistory(range) }
                else { phase = .loading }
                return
            }
            guard MarketTrendHistory.source(for: item.id) != nil else { return }
            let requestedRange = range
            if latest == nil { phase = .loading }
            #if os(macOS) || os(iOS)
            await updateLiveHistory(item.id, range: requestedRange)
            #else
            do {
                let points = try await MarketTrendHistory.load(item.id, range: requestedRange)
                guard !Task.isCancelled else { return }
                phase = .complete(points, requestedRange)
            } catch {
                guard !Task.isCancelled else { return }
                phase = .failed
            }
            #endif
        }
    }

    // Stock bars have exchange sessions and do not use either crypto WebSocket.
    @MainActor private func loadPersonalHistory(_ requested: MarketTrendRange) async {
        if latest == nil { phase = .loading }
        candleConnectionLost = false
        var loaded = false
        while !Task.isCancelled {
            do {
                let points = try await PersonalEquities.history(item.id, range: requested)
                guard !Task.isCancelled, range == requested, nativeStock else { return }
                guard !points.isEmpty else { throw PersonalEquities.Failure.unavailable }
                phase = .complete(points, requested)
                candleConnectionLost = false
                loaded = true
            } catch {
                guard !Task.isCancelled, range == requested else { return }
                if loaded { candleConnectionLost = true }
                else { phase = .failed; return }
            }
            do { try await Task.sleep(for: .seconds(30)) } catch { return }
        }
    }

    @ViewBuilder private var chartLayout: some View {
        #if os(iOS)
        mobileChart
        #elseif os(macOS)
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                MacAssetLogo(item: item, size: 36)
                VStack(alignment: .leading, spacing: 3) {
                    Text(marketName).font(.system(size: 18, weight: .bold))
                        .lineLimit(1).minimumScaleFactor(0.65)
                    Text(chartSource).font(.caption)
                        .foregroundStyle(MarketPalette.muted).lineLimit(1)
                }
                if let latest {
                    Rectangle().fill(MarketPalette.rule).frame(width: 1, height: 32)
                    tradeSummary(latest)
                }
                Spacer(minLength: 0)
                if nativeChart {
                    IslandChoiceStrip(title: tr("图表类型", "Chart type"), selection: $candlesticks, options: [
                        (false, tr("折线", "Line")), (true, tr("K 线", "Candles"))
                    ]).frame(width: 128)
                }
                if let sidebarVisible {
                    Button { sidebarVisible.wrappedValue.toggle() } label: {
                        Image(systemName: "sidebar.right")
                            .frame(width: 32, height: 32)
                            .background(MarketPalette.paper, in: RoundedRectangle(cornerRadius: 9))
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .keyboardShortcut("s", modifiers: [.control, .command])
                    .accessibilityLabel(sidebarLabel)
                    .help(sidebarLabel + "  ⌃⌘S")
                }
            }
            .frame(height: 44)
            if nativeChart {
                HStack(spacing: 8) {
                    intervalPicker.frame(maxWidth: 390)
                    Spacer(minLength: 0)
                    if candlesticks {
                        indicatorMenu
                        drawingMenu
                    }
                }
                chartPanel
            } else if let symbol = item.chartSymbol {
                StockWidget(symbol: symbol, quote: false)
            } else {
                unavailableChart
            }
        }
        .foregroundStyle(MarketPalette.ink)
        .frame(maxWidth: .infinity, alignment: .leading)
        #endif
    }

    private var sidebarLabel: String {
        sidebarVisible?.wrappedValue == true ? tr("隐藏侧栏", "Hide sidebar") : tr("显示侧栏", "Show sidebar")
    }

    private var intervalPicker: some View {
        IslandChoiceStrip(title: tr("时间范围", "Time range"), selection: rangeSelection,
                          options: MarketTrendRange.allCases.map { ($0, $0.label) })
    }

    private var latest: MarketTrendPoint? {
        guard case let .complete(history, _) = phase else { return nil }
        return candlesticks ? history.last(where: { $0.candle != nil }) : history.last
    }

    private func tradeSummary(_ latest: MarketTrendPoint) -> some View {
        let amount = latest.close.formatted(.number.precision(.significantDigits(1...8)).locale(locale))
        return VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .center, spacing: 9) {
                Text(amount + currencySuffix)
                    .font(.system(size: tradeFont, weight: .bold, design: .rounded).monospacedDigit())
                    .lineLimit(1).minimumScaleFactor(0.56)
                    .foregroundStyle(MarketPalette.ink)
                if let mark = markQuote, mark.id == item.id, !mark.isStale(at: Date()), mark.change != nil {
                    let color = MarketPalette.price(mark.priceTone(redUp: redUp))
                    Text(mark.changeWithPeriod)
                        .font(.system(size: 12, weight: .semibold).monospacedDigit())
                        .foregroundStyle(color).lineLimit(1).minimumScaleFactor(0.72)
                        .padding(.horizontal, 7).padding(.vertical, 4)
                        .background(color.opacity(0.105), in: RoundedRectangle(cornerRadius: 7))
                }
            }
            HStack(spacing: 5) {
                Circle().fill(candleConnectionLost ? .orange : latest.isOpen() ? MarketPalette.accent : MarketPalette.muted)
                    .frame(width: 6, height: 6).accessibilityHidden(true)
                Text(candleConnectionLost ? tr("正在重连", "Reconnecting")
                     : latest.isOpen() ? tr("最新成交价", "Last trade price") : tr("最近收盘", "Last close"))
                    .lineLimit(1).font(.caption2).foregroundStyle(MarketPalette.muted)
            }
        }
    }

    private var tradeFont: CGFloat {
        #if os(macOS)
        23
        #else
        28
        #endif
    }

    @ViewBuilder private var unavailableChart: some View {
        if let quote = markQuote, quote.id == item.id, quote.basis == "last" {
            let stale = quote.isStale(at: Date())
            VStack(alignment: .leading, spacing: 8) {
                Text(quote.formattedPrice)
                    .font(.system(size: tradeFont, weight: .bold, design: .rounded).monospacedDigit())
                Text(quote.changeWithPeriod)
                    .foregroundStyle(stale ? MarketPalette.muted : MarketPalette.price(quote.priceTone(redUp: redUp)))
                Text(quote.source + " · " + quote.statusLabel)
                Text(quote.updatedAt.formatted(date: .abbreviated, time: .standard))
                    .monospacedDigit().foregroundStyle(.secondary)
                if stale { Text(tr("数据暂未更新", "Data not updated")).foregroundStyle(.secondary) }
            }
            .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical)
        } else if item.id.hasPrefix("stock:") {
            VStack(spacing: 8) {
                Text(item.name).font(.headline)
                Text([item.exchange, item.currency].filter { !$0.isEmpty }.joined(separator: " · "))
                Text(tr("暂无报价", "No quote")).foregroundStyle(.secondary)
            }.frame(maxWidth: .infinity, minHeight: 100)
        }
        Text(tr("该数据源暂未提供历史走势。", "Historical prices are not available for this data source."))
            .foregroundStyle(.secondary).frame(minHeight: 100)
    }

    private var chartPanel: some View {
        let switching = displayedRange != range
        return chart(expanded: true)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .allowsHitTesting(!switching)
            .overlay {
                if switching {
                    ProgressView(range.label)
                        .controlSize(.small)
                        .padding(12)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10))
                }
            }
    }

    @ViewBuilder private func chart(expanded: Bool = false) -> some View {
        switch phase {
        case .loading:
            ProgressView(tr("正在加载走势…", "Loading trend…"))
                .frame(maxWidth: .infinity, minHeight: 200, maxHeight: .infinity)
        case .complete(let history, let displayed):
            let points = candlesticks ? history.filter { $0.candle != nil } : history
            if let first = points.first, let last = points.last, points.count >= (candlesticks ? 1 : 2) {
                #if os(macOS) || os(iOS)
                if candlesticks {
                    MacCandleChart(points: points, range: displayed, currencySuffix: currencySuffix, redUp: redUp,
                                   indicators: indicators, drawing: $drawing, trendLines: trendLines, fillHeight: expanded, usStock: nativeStock)
                        .id(displayed)
                        #if os(iOS)
                        .frame(height: expanded ? nil : max(340, (plotHeight ?? 230) + 115))
                        #endif
                } else {
                    linePlot(points: points, first: first, last: last)
                }
                #else
                linePlot(points: points, first: first, last: last)
                #endif
            } else {
                message(candlesticks
                    ? tr("所选周期内的已收盘 K 线不足", "Not enough completed candles in this period")
                    : tr("所选时间段内的历史收盘数据不足", "Not enough closed data for this period"))
            }
        case .failed:
            message(nativeStock ? tr("IEX 暂无 K 线，请检查行情授权或切换周期。", "No IEX bars. Check data access or try another interval.")
                                : tr("暂时无法加载走势", "Trend is temporarily unavailable"))
        }
    }

    #if os(iOS)
    private var chartScheme: ColorScheme {
        switch chartTheme {
        case "dark": return .dark
        case "light": return .light
        default: return appColorScheme
        }
    }

    private var mobileChart: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Button { dismissChart() } label: {
                    Image(systemName: "chevron.left")
                        .frame(width: 40, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel(tr("返回", "Back"))
                AssetLogo(item: item, size: 32)
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.symbol).font(.headline).lineLimit(1)
                    Text(chartSource).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 4)
                Button { chartTheme = chartScheme == .dark ? "light" : "dark" } label: {
                    Image(systemName: chartScheme == .dark ? "sun.max" : "moon")
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel(chartScheme == .dark ? tr("切换浅色图表", "Switch to light chart")
                                                         : tr("切换深色图表", "Switch to dark chart"))
                if let onInstrumentInfo {
                    Button(action: onInstrumentInfo) {
                        Image(systemName: "info.circle").frame(width: 40, height: 44).contentShape(Rectangle())
                    }
                    .accessibilityLabel(tr("资产详情", "Asset details"))
                }
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 12)
            if let latest {
                tradeSummary(latest).padding(.horizontal, 16).padding(.top, 4).padding(.bottom, 9)
            }
            Divider()
            if nativeChart {
                HStack(spacing: 10) {
                    indicatorMenu
                    drawingMenu
                    Spacer(minLength: 0)
                }
                .frame(minHeight: 44)
                .padding(.horizontal, 12)
                intervalPicker.padding(.horizontal, 12).padding(.bottom, 9)
                chartPanel
            } else if let symbol = item.chartSymbol {
                StockWidget(symbol: symbol, quote: false)
            } else {
                unavailableChart.padding(.horizontal, 12)
                Spacer()
            }
        }
        .padding(.top, 4)
        .padding(.bottom, 6)
        .foregroundStyle(MarketPalette.ink)
        .background(MarketPalette.surface.ignoresSafeArea())
        .preferredColorScheme(chartScheme)
    }

    #endif

    #if os(macOS) || os(iOS)
    private func updateLiveHistory(_ id: String, range: MarketTrendRange) async {
        var history: [MarketTrendPoint] = []
        var retryDelay = 1
        var redraw: Task<Void, Never>?
        var lastStreamTick = ContinuousClock.now
        candleConnectionLost = false

        func publishHistory() {
            guard !Task.isCancelled, self.range == range else { return }
            phase = .complete(history, range)
            if let latest = history.last(where: { $0.candle != nil }) {
                onLatestTrade?(id, latest)
            }
        }

        func mergeSnapshot(_ snapshot: [MarketTrendPoint]) {
            let previous = history
            if history.isEmpty {
                history = Array(snapshot.suffix(512))
            } else {
                for point in snapshot { history = MarketTrendPoint.merging(point, into: history) }
                if history.count > 512 { history = Array(history.suffix(512)) }
            }
            if history != previous {
                publishHistory()
            } else if let latest = history.last, latest.candle != nil, latest.isOpen() {
                onLatestTrade?(id, latest)
            }
        }

        func loadFullHistory() async -> Bool {
            let requestedAt = ContinuousClock.now
            do {
                let snapshot = try await MarketTrendHistory.load(id, range: range, includeOpen: true)
                guard !Task.isCancelled, self.range == range else { return false }
                if snapshot.isEmpty {
                    if history.isEmpty { phase = .complete([], range) }
                } else {
                    candleConnectionLost = false
                    if lastStreamTick > requestedAt {
                        history = MarketTrendPoint.backfilling(snapshot, preserving: history)
                        publishHistory()
                    } else {
                        mergeSnapshot(snapshot)
                    }
                }
                return true
            } catch {
                if !Task.isCancelled, self.range == range, history.isEmpty { phase = .failed }
                return false
            }
        }

        // One live tick doesn't mean the initial history request succeeded.
        let loaded = await loadFullHistory()
        guard !Task.isCancelled, self.range == range else { return }
        let fallback = Task { @MainActor in
            var needsHistory = !loaded
            var delay = 3
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(delay)) }
                catch { return }
                if needsHistory {
                    needsHistory = !(await loadFullHistory())
                    delay = needsHistory ? min(delay * 2, 30) : 3
                    continue
                }
                // The transport can still respond to pings while a subscription goes quiet.
                let requestedAt = ContinuousClock.now
                guard let last = history.last, requestedAt - lastStreamTick >= .seconds(6) else { continue }
                do {
                    let snapshot = try await MarketTrendHistory.load(id, range: range, includeOpen: true, after: last.time)
                    guard !Task.isCancelled, lastStreamTick <= requestedAt else { continue }
                    if !snapshot.isEmpty {
                        if candleConnectionLost { candleConnectionLost = false }
                        mergeSnapshot(snapshot)
                    }
                } catch {
                    guard !Task.isCancelled, lastStreamTick <= requestedAt else { continue }
                    if !candleConnectionLost { candleConnectionLost = true }
                }
            }
        }
        defer { redraw?.cancel(); fallback.cancel() }

        while !Task.isCancelled {
            do {
                try await MarketTrendHistory.stream(id, range: range) { point in
                    guard !Task.isCancelled, self.range == range else { return }
                    retryDelay = 1
                    lastStreamTick = .now
                    if candleConnectionLost { candleConnectionLost = false }
                    let merged = MarketTrendPoint.merging(point, into: history)
                    if merged != history {
                        history = merged.count > 512 ? Array(merged.suffix(512)) : merged
                        if redraw == nil {
                            redraw = Task { @MainActor in
                                defer { redraw = nil }
                                do { try await Task.sleep(for: .milliseconds(100)) } catch { return }
                                publishHistory()
                            }
                        }
                    } else if redraw == nil, let latest = history.last, latest.time == point.time, latest.isOpen() {
                        onLatestTrade?(id, latest)
                    }
                }
            } catch {
                guard !Task.isCancelled else { return }
            }
            guard !Task.isCancelled else { return }
            if !candleConnectionLost { candleConnectionLost = true }
            do { try await Task.sleep(for: .seconds(retryDelay)) } catch { return }
            retryDelay = min(retryDelay * 2, 30)
        }
    }
    #endif

    #if os(macOS) || os(iOS)
    private var indicators: Set<CandleIndicator> {
        #if os(iOS)
        CandleIndicator.selection(indicatorSelection ?? previousIndicatorSelection ?? (legacyIndicator.isEmpty ? CandleIndicator.volume.rawValue : legacyIndicator))
        #else
        CandleIndicator.selection(indicatorSelection ?? previousIndicatorSelection ?? legacyIndicator)
        #endif
    }

    private var indicatorMenu: some View {
        Button {
            indicatorMenuOpen.toggle()
        } label: {
            HStack(spacing: 5) {
                Label(tr("指标", "Indicators"), systemImage: "chart.bar.xaxis").labelStyle(.titleAndIcon)
                Image(systemName: "chevron.down").font(.caption2)
            }
        }
        .buttonStyle(ChartToolStyle(active: !indicators.isEmpty || indicatorMenuOpen))
        .fixedSize()
        .popover(isPresented: $indicatorMenuOpen, arrowEdge: .bottom) {
            VStack(alignment: .leading, spacing: 10) {
                ForEach(CandleIndicator.allCases) { indicator in
                    Toggle(indicator.label, isOn: Binding {
                        indicators.contains(indicator)
                    } set: { selected in
                        var choices = indicators
                        if selected { choices.insert(indicator) } else { choices.remove(indicator) }
                        let selection = CandleIndicator.allCases.filter { choices.contains($0) }
                            .map(\.rawValue).joined(separator: ",")
                        indicatorSelection = selection
                        UserDefaults.standard.set(selection, forKey: "chart.indicators." + item.id)
                    })
                    #if os(macOS)
                    .toggleStyle(.checkbox)
                    #endif
                }
            }
            .padding(14)
            .frame(minWidth: 140, alignment: .leading)
            #if os(iOS)
            .presentationDetents([.medium])
            #endif
        }
    }
    private var trendLines: Binding<[CandleTrendLine]> {
        let key = item.id + "/" + displayedRange.rawValue
        return Binding {
            let lines = try? JSONDecoder().decode([String: [CandleTrendLine]].self, from: savedTrendLines)
            return lines?[key] ?? []
        } set: { lines in
            var saved = (try? JSONDecoder().decode([String: [CandleTrendLine]].self, from: savedTrendLines)) ?? [:]
            saved[key] = lines.isEmpty ? nil : lines
            if let data = try? JSONEncoder().encode(saved) { savedTrendLines = data }
        }
    }

    private var chartReady: Bool {
        if case let .complete(points, displayed) = phase, displayed == range { return points.contains { $0.candle != nil } }
        return false
    }

    private var drawingMenu: some View {
        Button {
            drawing.toggle()
        } label: {
            drawingLabel
        }
        .buttonStyle(ChartToolStyle(active: drawing))
        .disabled(!chartReady)
        .fixedSize()
        .help(drawing ? tr("在图中点击两个点，或拖动画线", "Click two points or drag to draw")
              : tr("画趋势线", "Draw a trend line"))
    }

    private var drawingLabel: some View {
        Label(drawing ? tr("正在画线", "Drawing") : tr("画线", "Draw"),
              systemImage: drawing ? "pencil.circle.fill" : "pencil").labelStyle(.titleAndIcon)
    }

    #endif

    private func linePlot(points: [MarketTrendPoint], first: MarketTrendPoint, last: MarketTrendPoint) -> some View {
        MarketTrendPlot(points: points, first: first, last: last, range: displayedRange,
                        marketName: marketName, currencySuffix: currencySuffix, plotHeight: plotHeight,
                        candleConnectionLost: candleConnectionLost)
            .id(displayedRange)
    }

    private func message(_ text: String) -> some View {
        VStack(spacing: 10) {
            Text(text).foregroundStyle(.secondary)
            Button(tr("重试", "Retry")) { retry += 1 }
            if nativeStock, let symbol = item.chartSymbol, let url = URL(string: "https://island.nosce.xyz/stock.html#symbol=" + symbol) {
                Link("TradingView", destination: url)
            }
        }.frame(maxWidth: .infinity, minHeight: 200, maxHeight: .infinity)
    }

}

private struct ChartToolStyle: ButtonStyle {
    let active: Bool
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12, weight: .semibold))
            .foregroundStyle(active ? MarketPalette.accent : MarketPalette.ink)
            .padding(.horizontal, 10)
            .frame(height: 32)
            .background(active ? MarketPalette.tint : MarketPalette.paper, in: RoundedRectangle(cornerRadius: 9))
            .overlay { RoundedRectangle(cornerRadius: 9).strokeBorder(active ? MarketPalette.accent.opacity(0.25) : MarketPalette.rule) }
            .opacity(!isEnabled ? 0.45 : configuration.isPressed ? 0.68 : 1)
            #if os(iOS)
            .frame(minHeight: 44)
            #endif
            .contentShape(Rectangle())
    }
}

private struct MarketTrendPlot: View {
    let points: [MarketTrendPoint]
    let first: MarketTrendPoint
    let last: MarketTrendPoint
    let range: MarketTrendRange
    let marketName: String
    let currencySuffix: String
    let plotHeight: CGFloat?
    let candleConnectionLost: Bool
    @Environment(\.locale) private var locale
    @State private var hoverTime: Date?
    #if os(macOS)
    @State private var hoverLocation: CGPoint?
    #endif
    private var hovered: MarketTrendPoint? {
        hoverTime.flatMap { MarketTrendPoint.nearest(to: $0, in: points) }
    }

    private var xDomain: ClosedRange<Date> {
        first.time...last.time
    }

    private var yDomain: ClosedRange<Double> {
        let closes = points.map(\.close)
        let low = closes.min() ?? last.close
        let high = closes.max() ?? last.close
        let inset = high == low ? high * 0.005 : (high - low) * 0.08
        return max(0, low - inset)...(high + inset)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            #if os(macOS)
            HStack(spacing: 8) {
                if let hovered { readout(hovered) }
                else {
                    Text(first.time.formatted(date: .abbreviated, time: .shortened) + " – " +
                         min(last.time, Date()).formatted(date: .abbreviated, time: .shortened))
                        .font(.caption.monospacedDigit()).foregroundStyle(MarketPalette.muted)
                }
            }.frame(height: 24)
            #else
            readout(hovered ?? last)
            #endif
            #if os(macOS) || os(iOS)
            chart.chartOverlay { proxy in
                GeometryReader { geometry in
                    let frame = geometry[proxy.plotAreaFrame]
                    #if os(macOS)
                    if let location = hoverLocation, frame.contains(location) {
                        Path { crosshair in
                            crosshair.move(to: CGPoint(x: location.x, y: frame.minY))
                            crosshair.addLine(to: CGPoint(x: location.x, y: frame.maxY))
                            crosshair.move(to: CGPoint(x: frame.minX, y: location.y))
                            crosshair.addLine(to: CGPoint(x: frame.maxX, y: location.y))
                        }
                        .stroke(.secondary, style: StrokeStyle(lineWidth: 1, dash: [4, 3]))
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                    }
                    #endif
                    if !candleConnectionLost && last.isOpen(),
                       let x = proxy.position(forX: last.time), let y = proxy.position(forY: last.close) {
                        LiveTrendPoint()
                            .position(x: frame.minX + x, y: frame.minY + y)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    }
                    Rectangle().fill(.clear).contentShape(Rectangle())
                        #if os(macOS)
                        .onContinuousHover { phase in
                            switch phase {
                            case .active(let location):
                                guard frame.contains(location) else {
                                    hoverLocation = nil
                                    hoverTime = nil
                                    return
                                }
                                hoverLocation = location
                                hoverTime = proxy.value(atX: location.x - frame.minX, as: Date.self)
                            case .ended:
                                hoverLocation = nil
                                hoverTime = nil
                            }
                        }
                        #else
                        .gesture(SpatialTapGesture().onEnded { tap in
                            let x = tap.location.x - frame.minX
                            let y = tap.location.y - frame.minY
                            let nearest = proxy.value(atX: x, as: Date.self)
                                .flatMap { MarketTrendPoint.nearest(to: $0, in: points) }
                            if let nearest, let px = proxy.position(forX: nearest.time),
                               let py = proxy.position(forY: nearest.close), hypot(x - px, y - py) <= 18 {
                                hoverTime = nearest.time == last.time ? nil : nearest.time
                            } else {
                                hoverTime = nil
                            }
                        })
                        #endif
                }
            }
            #else
            chart
            #endif
        }
    }

    private var chart: some View {
        Chart {
            ForEach(points) { point in
                LineMark(x: .value(tr("时间", "Time"), point.time),
                         y: .value(tr("收盘价", "Close"), point.close))
                    .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                    .foregroundStyle(MarketPalette.accent)
            }
            #if !os(macOS)
            if let hovered {
                RuleMark(x: .value(tr("时间", "Time"), hovered.time))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                RuleMark(y: .value(tr("收盘价", "Close"), hovered.close))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                PointMark(x: .value(tr("时间", "Time"), hovered.time),
                          y: .value(tr("收盘价", "Close"), hovered.close))
                    .symbolSize(42).foregroundStyle(MarketPalette.accent)
            }
            #endif
        }
        #if os(macOS) || os(iOS)
        .chartXScale(domain: xDomain, range: .plotDimension(endPadding: 14))
        #else
        .chartXScale(domain: xDomain)
        #endif
        .chartYScale(domain: yDomain)
        .chartBackground { proxy in
            GeometryReader { geometry in
                let frame = geometry[proxy.plotAreaFrame]
                Path { area in
                    area.move(to: CGPoint(x: frame.minX, y: frame.maxY))
                    for point in points {
                        if let position = proxy.position(for: (x: point.time, y: point.close)) {
                            area.addLine(to: CGPoint(x: frame.minX + position.x, y: frame.minY + position.y))
                        }
                    }
                    if let x = proxy.position(forX: last.time) {
                        area.addLine(to: CGPoint(x: frame.minX + x, y: frame.maxY))
                    }
                    area.closeSubpath()
                }
                .fill(LinearGradient(colors: [MarketPalette.accent.opacity(0.18), MarketPalette.accent.opacity(0.005)],
                                     startPoint: .top, endPoint: .bottom))
                .allowsHitTesting(false)
            }
        }
        .chartYAxis { AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) }
        .chartXAxis { AxisMarks(values: .automatic(desiredCount: 3)) }
        .frame(height: plotHeight)
        .accessibilityLabel(tr("\(marketName) \(range.label) 成交价格", "\(marketName) traded prices for \(range.label)"))
    }

    private func readout(_ point: MarketTrendPoint) -> some View {
        HStack(spacing: 10) {
            Text(price(point.close) + currencySuffix)
                .font(.headline.monospacedDigit().weight(.semibold))
            Text(point.isOpen() ? tr("当前 K 线 · 最新成交价", "Current candle · latest trade")
                 : (hovered != nil ? tr("收盘时间", "Close time") : tr("最近收盘", "Latest close"))
                     + " · " + point.time.formatted(date: .abbreviated, time: .shortened))
                .font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
    }

    private func price(_ value: Double) -> String {
        value.formatted(.number.precision(.significantDigits(1...8)).locale(locale))
    }

}

#if os(macOS) || os(iOS)
private struct LiveTrendPoint: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        if reduceMotion {
            point(size: 17, opacity: 0.32)
        } else {
            TimelineView(.animation(minimumInterval: 1.0 / 24)) { context in
                let cycle = context.date.timeIntervalSinceReferenceDate / 2.2
                let breath = (1 - cos(cycle * 2 * .pi)) / 2
                point(size: 13 + breath * 13, opacity: 0.20 + breath * 0.36)
            }
        }
    }

    private func point(size: Double, opacity: Double) -> some View {
        ZStack {
            Circle()
                .fill(RadialGradient(colors: [MarketPalette.accent.opacity(opacity), MarketPalette.accent.opacity(0)],
                                     center: .center, startRadius: 1, endRadius: size / 2))
                .frame(width: size, height: size)
            Circle().fill(MarketPalette.accent).frame(width: 7, height: 7)
        }
        .frame(width: 26, height: 26)
    }
}
#endif

import WebKit

// TradingView owns the rendered data and attribution. No script bridge or quote scraping.
struct StockTickerRow: View {
    let symbol: String
    var selected = false
    let openChart: () -> Void
    @State private var visible = false

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            if visible {
                StockWidget(symbol: symbol, quote: true, selected: selected)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            Button(action: openChart) {
                Image(systemName: "chart.xyaxis.line")
                    .frame(width: 42, height: 36).contentShape(Rectangle())
            }
            .accessibilityLabel(tr("查看走势", "View trend") + " " + symbol)
            .buttonStyle(.plain).foregroundStyle(MarketPalette.accent)
        }
        .frame(height: 104)
        #if os(macOS)
        .clipShape(RoundedRectangle(cornerRadius: 11, style: .continuous))
        .padding(.horizontal, -9)
        #endif
        .onAppear { visible = true }
        .onDisappear { visible = false }
    }
}

#if os(macOS)
private typealias StockPlatformView = NSViewRepresentable
#else
private typealias StockPlatformView = UIViewRepresentable
#endif

private struct StockWidget: StockPlatformView {
    let symbol: String
    let quote: Bool
    var selected = false
    @Environment(\.colorScheme) var scheme

    final class Coordinator: NSObject, WKNavigationDelegate {
        var options: String?
        var selected = false

        // Only update the host surface. Selecting a row must not reload the quote.
        func setHighlight(_ web: WKWebView) {
            let script = "document.body?.classList.toggle('selected', \(selected))"
            web.evaluateJavaScript(script, in: nil, in: .defaultClient, completionHandler: nil)
        }
        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            if options?.contains("sidebar=1") == true { setHighlight(webView) }
        }
        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            if action.targetFrame?.isMainFrame == false || (action.targetFrame != nil && action.navigationType == .other && action.request.url?.absoluteString == "https://island.nosce.xyz/") {
                decisionHandler(.allow)
                return
            }
            decisionHandler(.cancel)
            guard let url = action.request.url, url.scheme == "https", let host = url.host,
                  host == "tradingview.com" || host.hasSuffix(".tradingview.com") || host == "finance.yahoo.com" else { return }
            #if os(macOS)
            NSWorkspace.shared.open(url)
            #else
            UIApplication.shared.open(url)
            #endif
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator() }
    private func makeWeb(_ context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = context.coordinator
        #if os(iOS)
        web.scrollView.isScrollEnabled = !quote
        web.scrollView.bounces = false
        #endif
        return web
    }

    private func update(_ web: WKWebView, _ context: Context) {
        var options = "symbol=\(symbol)&amp;lang=\(IslandLanguage.code)&amp;dark=\(scheme == .dark ? 1 : 0)&amp;view=\(quote ? "quote" : "chart")"
        #if os(macOS)
        if quote { options += "&amp;sidebar=1" }
        #endif
        if context.coordinator.selected != selected {
            context.coordinator.selected = selected
            if context.coordinator.options == options { context.coordinator.setHighlight(web) }
        }
        guard context.coordinator.options != options,
              let url = Bundle.main.url(forResource: "stock", withExtension: "html"),
              let html = try? String(contentsOf: url, encoding: .utf8) else { return }
        context.coordinator.options = options
        if selected { options += "&amp;selected=1" }
        web.loadHTMLString(html.replacingOccurrences(of: "<body>", with: "<body data-options=\"\(options)\">"),
                           baseURL: URL(string: "https://island.nosce.xyz/"))
    }

    #if os(macOS)
    func makeNSView(context: Context) -> WKWebView { makeWeb(context) }
    func updateNSView(_ web: WKWebView, context: Context) { update(web, context) }
    #else
    func makeUIView(context: Context) -> WKWebView { makeWeb(context) }
    func updateUIView(_ web: WKWebView, context: Context) { update(web, context) }
    #endif
}

/// Keys are entered on the device and never sent to the Island service.
struct PersonalEquitySettings: View {
    let changed: () -> Void
    @AppStorage(PersonalEquities.preference) private var enabled = false
    @State private var editing = false
    @State private var key = ""
    @State private var secret = ""
    @State private var busy = false
    @State private var error = ""

    var body: some View {
        Section(tr("美股原生图表", "Native US stock charts")) {
            if enabled {
                Label(PersonalEquities.source, systemImage: "checkmark.circle.fill")
                    .foregroundStyle(MarketPalette.accent)
                Button(tr("断开并删除密钥", "Disconnect and delete keys"), role: .destructive) {
                    save(nil)
                }
            } else if editing {
                SecureField("API Key ID", text: $key)
                SecureField("API Secret", text: $secret)
                HStack {
                    Button(tr("验证并连接", "Verify and connect")) {
                        let keys = PersonalEquities.Keys(id: key.trimmingCharacters(in: .whitespacesAndNewlines),
                                                         secret: secret.trimmingCharacters(in: .whitespacesAndNewlines))
                        busy = true
                        error = ""
                        Task {
                            defer { busy = false }
                            do {
                                try await PersonalEquities.verify(keys)
                                save(keys)
                            } catch {
                                self.error = tr("无法验证行情，请检查密钥、权限和网络。", "Check your keys, market data access and connection.")
                            }
                        }
                    }.disabled(key.isEmpty || secret.isEmpty)
                    if busy { ProgressView().controlSize(.small) }
                    Button(tr("取消", "Cancel")) { clear() }
                }.buttonStyle(.borderless)
            } else {
                Button(tr("连接个人 Alpaca 账户", "Connect personal Alpaca account")) { editing = true }
            }
            Text(tr("仅 IEX 成交。建议使用模拟账户密钥，仅存本机，只请求行情。", "IEX trades only. Use paper account keys. Stored locally for market data only."))
                .font(.caption).foregroundStyle(.secondary)
            if !error.isEmpty { Text(error).font(.caption).foregroundStyle(.red) }
        }
        .disabled(busy)
    }

    private func clear() {
        editing = false
        key = ""
        secret = ""
        error = ""
    }

    private func save(_ keys: PersonalEquities.Keys?) {
        do {
            try PersonalEquities.save(keys)
            clear()
            changed()
        } catch {
            self.error = tr("无法更新本机钥匙串。", "Could not update the device keychain.")
        }
    }
}
