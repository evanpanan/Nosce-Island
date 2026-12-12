import SwiftUI
import Charts

struct MarketTrendView: View {
    let item: Instrument
    @Binding var range: MarketTrendRange
    var plotHeight: CGFloat? = 230
    var redUp = false
    var markQuote: IslandQuote?
    var onLatestTrade: ((String, MarketTrendPoint?) -> Void)?
    #if os(macOS) || os(iOS)
    @AppStorage("mac.trendCandlesticks") private var candlesticks = false
    @AppStorage("mac.candleIndicator") private var legacyIndicator = ""
    @AppStorage("mac.candleIndicators") private var indicatorSelection: String?
    @State private var indicatorMenuOpen = false
    @State private var drawing = false
    @AppStorage("mac.candleTrendLines") private var savedTrendLines = Data()
    #else
    private let candlesticks = false
    #endif
    @State private var retry = 0
    @State private var phase = Phase.loading
    @State private var receivesLiveCandles = false
    #if os(iOS)
    @State private var chartFullScreen = false
    #endif

    private enum Phase {
        case loading, complete([MarketTrendPoint]), failed
    }

    private var marketName: String {
        item.id.hasPrefix("hl:") ? String(item.id.dropFirst(3)) : item.symbol
    }

    private var currencySuffix: String {
        let currency = MarketTrendHistory.currency(for: item)
        return currency.isEmpty ? "" : " " + currency
    }

    private var currentMark: IslandQuote? {
        guard let markQuote, markQuote.id == item.id, markQuote.basis == "mark",
              !markQuote.isStale(at: Date()) else { return nil }
        return markQuote
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 15) {
            HStack(alignment: .top, spacing: 8) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(tr("\(marketName) 走势", "\(marketName) trend")).font(.title2.weight(.semibold))
                    if let source = MarketTrendHistory.source(for: item.id) {
                        Text(historyCaption(source: source)).font(.caption).foregroundStyle(.secondary)
                    }
                }
                #if os(macOS) || os(iOS)
                if MarketTrendHistory.source(for: item.id) != nil {
                    Spacer(minLength: 0)
                    #if os(macOS)
                    MacSegmentedPicker(title: tr("图表类型", "Chart type"), selection: $candlesticks, options: [
                        (false, tr("折线", "Line")), (true, tr("K 线", "Candles"))
                    ]).frame(width: 150)
                    #else
                    Picker(tr("图表类型", "Chart type"), selection: $candlesticks) {
                        Text(tr("折线", "Line")).tag(false)
                        Text(tr("K 线", "Candles")).tag(true)
                    }.pickerStyle(.segmented).labelsHidden().frame(width: 150)
                    #endif
                }
                #endif
            }
            if MarketTrendHistory.source(for: item.id) != nil {
                #if os(iOS)
                if candlesticks { candleControls(expanded: false) }
                intervalPicker
                #else
                HStack(spacing: 8) {
                    #if os(macOS)
                    MacSegmentedPicker(title: tr("时间范围", "Time range"), selection: $range,
                                       options: MarketTrendRange.allCases.map { ($0, $0.label) })
                        .frame(maxWidth: 430)
                    #else
                    Picker(tr("时间范围", "Time range"), selection: $range) {
                        ForEach(MarketTrendRange.allCases) { option in Text(option.label).tag(option) }
                    }.pickerStyle(.segmented).labelsHidden().frame(maxWidth: 430)
                    #endif
                    #if os(macOS)
                    if candlesticks {
                        indicatorMenu
                        drawingMenu
                    }
                    #endif
                }
                #endif
                chart()
            } else {
                Text(tr("该数据源暂未提供历史走势。", "Historical prices are not available for this data source."))
                    .foregroundStyle(.secondary).frame(minHeight: 100)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        #if os(iOS)
        .fullScreenCover(isPresented: $chartFullScreen, onDismiss: { drawing = false }) {
            VStack(alignment: .leading, spacing: 8) {
                candleControls(expanded: true)
                intervalPicker
                chart(expanded: true)
                    .frame(maxHeight: .infinity, alignment: .top)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(Color(uiColor: .systemBackground).ignoresSafeArea())
            .statusBar(hidden: true)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("fullScreenCandles")
        }
        #endif
        #if os(macOS) || os(iOS)
        .onChange(of: range) { _ in drawing = false }
        .onChange(of: candlesticks) { _ in drawing = false }
        #endif
        .task(id: "\(item.id)-\(range.rawValue)-\(retry)") {
            onLatestTrade?(item.id, nil)
            guard MarketTrendHistory.source(for: item.id) != nil else { return }
            let requestedRange = range
            phase = .loading
            #if os(macOS) || os(iOS)
            await updateLiveHistory(item.id, range: requestedRange)
            #else
            do {
                let points = try await MarketTrendHistory.load(item.id, range: requestedRange)
                guard !Task.isCancelled else { return }
                phase = .complete(points)
            } catch {
                guard !Task.isCancelled else { return }
                phase = .failed
            }
            #endif
        }
    }

    @ViewBuilder private func chart(expanded: Bool = false) -> some View {
        switch phase {
        case .loading:
            ProgressView(tr("正在加载走势…", "Loading trend…"))
                .frame(maxWidth: .infinity, minHeight: 200)
        case .complete(let history):
            let points = candlesticks ? history.filter { $0.candle != nil } : history
            if let first = points.first, let last = points.last, points.count >= (candlesticks ? 1 : 2) {
                #if os(macOS) || os(iOS)
                if candlesticks {
                    MacCandleChart(points: points, range: range, currencySuffix: currencySuffix, redUp: redUp,
                                   indicators: indicators, drawing: $drawing, trendLines: trendLines,
                                   markQuote: currentMark, fillHeight: expanded)
                        .id(range)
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
            message(tr("暂时无法加载走势", "Trend is temporarily unavailable"))
        }
    }

    #if os(iOS)
    private var intervalPicker: some View {
        Picker(tr("时间范围", "Time range"), selection: $range) {
            ForEach(MarketTrendRange.allCases) { option in Text(option.label).tag(option) }
        }
        .pickerStyle(.segmented)
        .labelsHidden()
        .frame(maxWidth: 430)
    }

    private func candleControls(expanded: Bool) -> some View {
        HStack(spacing: 8) {
            if expanded {
                Text(marketName).font(.headline).lineLimit(1)
            }
            Spacer(minLength: 0)
            indicatorMenu
            drawingMenu
            Button {
                drawing = false
                chartFullScreen = !expanded
            } label: {
                Image(systemName: expanded ? "arrow.down.right.and.arrow.up.left"
                                           : "arrow.up.left.and.arrow.down.right")
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(expanded ? tr("退出全屏", "Exit full screen") : tr("全屏", "Full screen"))
            .accessibilityIdentifier(expanded ? "exitFullScreenCandles" : "showFullScreenCandles")
        }
    }
    #endif

    #if os(macOS) || os(iOS)
    private func updateLiveHistory(_ id: String, range: MarketTrendRange) async {
        var history: [MarketTrendPoint] = []
        var retryDelay = 1
        var redraw: Task<Void, Never>?
        defer { redraw?.cancel() }
        receivesLiveCandles = false

        func publishHistory() {
            phase = .complete(history)
            if let latest = history.last(where: { $0.candle != nil }) {
                onLatestTrade?(id, latest)
            }
        }

        while !Task.isCancelled {
            do {
                let snapshot = try await MarketTrendHistory.load(id, range: range, includeOpen: true)
                try Task.checkCancellation()
                if !snapshot.isEmpty || history.isEmpty {
                    if history.isEmpty {
                        history = Array(snapshot.suffix(512))
                    } else {
                        for point in snapshot { history = MarketTrendPoint.merging(point, into: history) }
                        if history.count > 512 { history = Array(history.suffix(512)) }
                    }
                    publishHistory()
                }
            } catch {
                guard !Task.isCancelled else { return }
                if history.isEmpty { phase = .failed }
            }
            do {
                try await MarketTrendHistory.stream(id, range: range) { point in
                    retryDelay = 1
                    if !receivesLiveCandles { receivesLiveCandles = true }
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
            receivesLiveCandles = false
            do { try await Task.sleep(for: .seconds(retryDelay)) } catch { return }
            retryDelay = min(retryDelay * 2, 30)
        }
    }
    #endif

    private func historyCaption(source: String) -> String {
        #if os(macOS) || os(iOS)
        return candlesticks ? tr("成交 K 线", "Trade candles") : tr("成交价格走势", "Traded prices")
        #else
        return source + " · " + tr("成交 K 线收盘价", "Historical traded closes")
        #endif
    }

    #if os(macOS) || os(iOS)
    private var indicators: Set<CandleIndicator> {
        CandleIndicator.selection(indicatorSelection ?? legacyIndicator)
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
        .fixedSize()
        #if os(iOS)
        .buttonStyle(.borderless)
        #endif
        .popover(isPresented: $indicatorMenuOpen, arrowEdge: .bottom) {
            VStack(alignment: .leading, spacing: 10) {
                ForEach(CandleIndicator.allCases) { indicator in
                    Toggle(indicator.label, isOn: Binding {
                        indicators.contains(indicator)
                    } set: { selected in
                        var choices = indicators
                        if selected { choices.insert(indicator) } else { choices.remove(indicator) }
                        indicatorSelection = CandleIndicator.allCases.filter { choices.contains($0) }
                            .map(\.rawValue).joined(separator: ",")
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
        let key = item.id + "/" + range.rawValue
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
        if case let .complete(points) = phase { return points.contains { $0.candle != nil } }
        return false
    }

    private var drawingMenu: some View {
        Button {
            drawing.toggle()
        } label: {
            drawingLabel
        }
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
        MarketTrendPlot(points: points, first: first, last: last, range: range,
                        marketName: marketName, currencySuffix: currencySuffix, plotHeight: plotHeight,
                        receivesLiveCandles: receivesLiveCandles, markQuote: currentMark)
            .id(range)
    }

    private func message(_ text: String) -> some View {
        VStack(spacing: 10) {
            Text(text).foregroundStyle(.secondary)
            Button(tr("重试", "Retry")) { retry += 1 }
        }.frame(maxWidth: .infinity, minHeight: 200)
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
    let receivesLiveCandles: Bool
    let markQuote: IslandQuote?
    @State private var hoverTime: Date?
    #if os(macOS)
    @State private var hoverLocation: CGPoint?
    #endif
    private var hovered: MarketTrendPoint? {
        hoverTime.flatMap { MarketTrendPoint.nearest(to: $0, in: points) }
    }

    private var xDomain: ClosedRange<Date> {
        first.time...tipTime
    }

    private func plottedClose(_ point: MarketTrendPoint) -> Double {
        if point.time == last.time, last.isOpen(), let markQuote { return markQuote.price }
        return point.close
    }

    private var tipTime: Date {
        if let markQuote, !last.isOpen() { return max(last.time, markQuote.updatedAt) }
        return last.time
    }

    private var tipPrice: Double { markQuote?.price ?? last.close }

    private var yDomain: ClosedRange<Double> {
        let closes = points.map(plottedClose) + [tipPrice]
        let low = closes.min() ?? last.close
        let high = closes.max() ?? last.close
        let inset = high == low ? high * 0.005 : (high - low) * 0.08
        return max(0, low - inset)...(high + inset)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            readout(hovered ?? last)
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
                    if markQuote != nil || (receivesLiveCandles && last.isOpen()),
                       let x = proxy.position(forX: tipTime), let y = proxy.position(forY: tipPrice) {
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
                               let py = proxy.position(forY: plottedClose(nearest)), hypot(x - px, y - py) <= 18 {
                                hoverTime = nearest.time == tipTime ? nil : nearest.time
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
                         y: .value(tr("收盘价", "Close"), plottedClose(point)))
                    .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                    .foregroundStyle(MarketPalette.accent)
            }
            if tipTime > last.time {
                LineMark(x: .value(tr("时间", "Time"), tipTime),
                         y: .value(tr("合约标记价", "Perp mark price"), tipPrice))
                    .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                    .foregroundStyle(MarketPalette.accent)
            }
            #if !os(macOS)
            if let hovered {
                RuleMark(x: .value(tr("时间", "Time"), hovered.time))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                RuleMark(y: .value(tr("收盘价", "Close"), plottedClose(hovered)))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                PointMark(x: .value(tr("时间", "Time"), hovered.time),
                          y: .value(tr("收盘价", "Close"), plottedClose(hovered)))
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
        .chartYAxis { AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) }
        .chartXAxis { AxisMarks(values: .automatic(desiredCount: 3)) }
        .frame(height: plotHeight)
        .accessibilityLabel(tr("\(marketName) \(range.label) 成交价格", "\(marketName) traded prices for \(range.label)"))
    }

    private func readout(_ point: MarketTrendPoint) -> some View {
        let mark = hovered == nil ? markQuote : nil
        return VStack(alignment: .leading, spacing: 9) {
            Text(mark?.formattedPrice ?? (price(point.close) + currencySuffix))
                .font(.title2.monospacedDigit().weight(.semibold))
            Text(mark != nil ? tr("合约标记价", "Perp mark price")
                 : point.isOpen() ? tr("当前 K 线 · 最新成交价", "Current candle · latest trade")
                 : (hovered != nil ? tr("收盘时间", "Close time") : tr("最近收盘", "Latest close"))
                     + " · " + point.time.formatted(date: .abbreviated, time: .shortened))
                .font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
    }

    private func price(_ value: Double) -> String {
        value.formatted(.number.precision(.significantDigits(1...12)))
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
