import SwiftUI
import Charts

struct MarketTrendView: View {
    let item: Instrument
    @Binding var range: MarketTrendRange
    var plotHeight: CGFloat? = 230
    var redUp = false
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
                    Picker(tr("图表类型", "Chart type"), selection: $candlesticks) {
                        Text(tr("折线", "Line")).tag(false)
                        Text(tr("K 线", "Candles")).tag(true)
                    }.pickerStyle(.segmented).labelsHidden().frame(width: 150)
                }
                #endif
            }
            if MarketTrendHistory.source(for: item.id) != nil {
                HStack(spacing: 8) {
                    Picker(tr("时间范围", "Time range"), selection: $range) {
                        ForEach(MarketTrendRange.allCases) { option in Text(option.label).tag(option) }
                    }.pickerStyle(.segmented).labelsHidden().frame(maxWidth: 430)
                    #if os(macOS)
                    if candlesticks {
                        indicatorMenu
                        drawingMenu
                    }
                    #endif
                }
                #if os(iOS)
                if candlesticks {
                    HStack(spacing: 10) { indicatorMenu; drawingMenu }
                        .frame(maxWidth: .infinity, alignment: .trailing)
                }
                #endif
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
                                           indicators: indicators, drawing: $drawing, trendLines: trendLines)
                                .id(range)
                                #if os(iOS)
                                .frame(height: max(340, (plotHeight ?? 230) + 115))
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
            } else {
                Text(tr("该数据源暂未提供历史走势。", "Historical prices are not available for this data source."))
                    .foregroundStyle(.secondary).frame(minHeight: 100)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        #if os(macOS) || os(iOS)
        .onChange(of: range) { _ in drawing = false }
        .onChange(of: candlesticks) { _ in drawing = false }
        #endif
        .task(id: "\(item.id)-\(range.rawValue)-\(retry)") {
            guard MarketTrendHistory.source(for: item.id) != nil else { return }
            let requestedRange = range
            phase = .loading
            do {
                let points = try await MarketTrendHistory.load(item.id, range: requestedRange)
                guard !Task.isCancelled else { return }
                phase = .complete(points)
            } catch {
                guard !Task.isCancelled else { return }
                phase = .failed
            }
        }
    }

    private func historyCaption(source: String) -> String {
        #if os(macOS) || os(iOS)
        return candlesticks ? tr("已收盘成交 K 线", "Completed trade candles")
            : tr("成交 K 线收盘价", "Historical traded closes")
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
        Menu {
            Button(drawing ? tr("取消画线", "Cancel drawing") : tr("趋势线", "Trend line")) {
                drawing.toggle()
            }.disabled(!chartReady)
            Button(tr("撤销上一条趋势线", "Undo last trend line")) {
                var lines = trendLines.wrappedValue
                if !lines.isEmpty { lines.removeLast(); trendLines.wrappedValue = lines }
            }.disabled(trendLines.wrappedValue.isEmpty)
        } label: {
            Label(drawing ? tr("正在画线", "Drawing") : tr("画线", "Draw"),
                  systemImage: drawing ? "pencil.circle.fill" : "pencil").labelStyle(.titleAndIcon)
        }
        .fixedSize()
        .help(drawing ? tr("在图中点击两个点，或拖动画线", "Click two points or drag to draw")
              : tr("画趋势线", "Draw a trend line"))
    }

    #endif

    private func linePlot(points: [MarketTrendPoint], first: MarketTrendPoint, last: MarketTrendPoint) -> some View {
        MarketTrendPlot(points: points, first: first, last: last, range: range,
                        marketName: marketName, currencySuffix: currencySuffix, plotHeight: plotHeight)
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
    @State private var hovered: MarketTrendPoint?

    private var xDomain: ClosedRange<Date> {
        first.time...last.time
    }

    private var yDomain: ClosedRange<Double> {
        let low = points.map(\.close).min() ?? last.close
        let high = points.map(\.close).max() ?? last.close
        let inset = high == low ? high * 0.005 : (high - low) * 0.08
        return max(0, low - inset)...(high + inset)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            readout(hovered ?? last)
            #if os(macOS)
            chart.chartOverlay { proxy in
                GeometryReader { geometry in
                    Rectangle().fill(.clear).contentShape(Rectangle())
                        .onContinuousHover { phase in
                            switch phase {
                            case .active(let location):
                                let frame = geometry[proxy.plotAreaFrame]
                                guard frame.contains(location),
                                      let date = proxy.value(atX: location.x - frame.minX, as: Date.self)
                                else { hovered = nil; return }
                                let point = MarketTrendPoint.nearest(to: date, in: points)
                                if point?.id != hovered?.id { hovered = point }
                            case .ended:
                                hovered = nil
                            }
                        }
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
            if let hovered {
                RuleMark(x: .value(tr("时间", "Time"), hovered.time))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                RuleMark(y: .value(tr("收盘价", "Close"), hovered.close))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                PointMark(x: .value(tr("时间", "Time"), hovered.time),
                          y: .value(tr("收盘价", "Close"), hovered.close))
                    .symbolSize(42).foregroundStyle(MarketPalette.accent)
            }
        }
        .chartXScale(domain: xDomain)
        .chartYScale(domain: yDomain)
        .chartYAxis { AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) }
        .chartXAxis { AxisMarks(values: .automatic(desiredCount: 3)) }
        .frame(height: plotHeight)
        .accessibilityLabel(tr("\(marketName) \(range.label) 历史收盘价", "\(marketName) historical closes for \(range.label)"))
    }

    private func readout(_ point: MarketTrendPoint) -> some View {
        VStack(alignment: .leading, spacing: 9) {
            Text(price(point.close) + currencySuffix).font(.title2.monospacedDigit().weight(.semibold))
            Text((hovered != nil ? tr("收盘时间", "Close time") : tr("最近收盘", "Latest close"))
                 + " · " + point.time.formatted(date: .abbreviated, time: .shortened))
                .font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
    }

    private func price(_ value: Double) -> String {
        value.formatted(.number.precision(.significantDigits(1...12)))
    }

}
