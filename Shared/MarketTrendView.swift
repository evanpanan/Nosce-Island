import SwiftUI
import Charts

struct MarketTrendView: View {
    let item: Instrument
    @Binding var range: MarketTrendRange
    var plotHeight: CGFloat = 230
    var redUp = false
    #if os(macOS)
    @AppStorage("mac.trendCandlesticks") private var candlesticks = false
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
                        Text(source + " · " + (candlesticks
                            ? tr("已收盘成交 K 线", "Completed trade candles")
                            : tr("成交 K 线收盘价", "Historical traded closes")))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                #if os(macOS)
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
                Picker(tr("时间范围", "Time range"), selection: $range) {
                    ForEach(MarketTrendRange.allCases) { option in Text(option.label).tag(option) }
                }.pickerStyle(.segmented).labelsHidden().frame(maxWidth: 430)
                switch phase {
                case .loading:
                    ProgressView(tr("正在加载走势…", "Loading trend…"))
                        .frame(maxWidth: .infinity, minHeight: 200)
                case .complete(let history):
                    let points = candlesticks ? history.filter { $0.candle != nil } : history
                    if let first = points.first, let last = points.last, points.count >= (candlesticks ? 1 : 2) {
                        MarketTrendPlot(points: points, first: first, last: last, range: range,
                                        marketName: marketName, currencySuffix: currencySuffix,
                                        plotHeight: plotHeight, candlesticks: candlesticks, redUp: redUp)
                            .id(candlesticks)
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
    let plotHeight: CGFloat
    let candlesticks: Bool
    let redUp: Bool
    @State private var hovered: MarketTrendPoint?

    private var xDomain: ClosedRange<Date> {
        let padding = candlesticks ? range.candleDuration * 0.5 : 0
        return first.time.addingTimeInterval(-padding)...last.time.addingTimeInterval(padding)
    }

    private var yDomain: ClosedRange<Double> {
        let low = points.map { candlesticks ? $0.candle?.low ?? $0.close : $0.close }.min() ?? last.close
        let high = points.map { candlesticks ? $0.candle?.high ?? $0.close : $0.close }.max() ?? last.close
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
                if candlesticks, let candle = point.candle {
                    candleMarks(point, candle: candle)
                } else if !candlesticks {
                    LineMark(x: .value(tr("时间", "Time"), point.time),
                             y: .value(tr("收盘价", "Close"), point.close))
                        .lineStyle(StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                        .foregroundStyle(MarketPalette.accent)
                }
            }
            if let hovered {
                RuleMark(x: .value(tr("时间", "Time"), hovered.time))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                RuleMark(y: .value(tr("收盘价", "Close"), hovered.close))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 3])).foregroundStyle(.secondary)
                if !candlesticks {
                    PointMark(x: .value(tr("时间", "Time"), hovered.time),
                              y: .value(tr("收盘价", "Close"), hovered.close))
                        .symbolSize(42).foregroundStyle(MarketPalette.accent)
                }
            }
        }
        .chartXScale(domain: xDomain)
        .chartYScale(domain: yDomain)
        .chartYAxis { AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) }
        .chartXAxis { AxisMarks(values: .automatic(desiredCount: 3)) }
        .frame(height: plotHeight)
        .accessibilityLabel(candlesticks
            ? tr("\(marketName) \(range.label) K 线图", "\(marketName) candlestick chart for \(range.label)")
            : tr("\(marketName) \(range.label) 历史收盘价", "\(marketName) historical closes for \(range.label)"))
    }

    @ChartContentBuilder
    private func candleMarks(_ point: MarketTrendPoint, candle: MarketTrendPoint.Candle) -> some ChartContent {
        let start = point.time.addingTimeInterval(-range.candleDuration * 0.31)
        let end = point.time.addingTimeInterval(range.candleDuration * 0.31)
        let color = candleColor(open: candle.open, close: point.close)
        RuleMark(x: .value(tr("时间", "Time"), point.time),
                 yStart: .value(tr("最低", "Low"), candle.low), yEnd: .value(tr("最高", "High"), candle.high))
            .lineStyle(StrokeStyle(lineWidth: 1)).foregroundStyle(color)
        if candle.open == point.close {
            RuleMark(xStart: .value(tr("时间", "Time"), start), xEnd: .value(tr("时间", "Time"), end),
                     y: .value(tr("收盘价", "Close"), point.close))
                .lineStyle(StrokeStyle(lineWidth: 1)).foregroundStyle(color)
        } else {
            RectangleMark(xStart: .value(tr("时间", "Time"), start), xEnd: .value(tr("时间", "Time"), end),
                          yStart: .value(tr("价格", "Price"), min(candle.open, point.close)),
                          yEnd: .value(tr("价格", "Price"), max(candle.open, point.close)))
                .foregroundStyle(color)
        }
    }

    private func readout(_ point: MarketTrendPoint) -> some View {
        VStack(alignment: .leading, spacing: 9) {
            if candlesticks, let candle = point.candle {
                HStack(spacing: 10) {
                    priceCell(tr("开盘", "Open"), candle.open)
                    priceCell(tr("最高", "High"), candle.high)
                    priceCell(tr("最低", "Low"), candle.low)
                    priceCell(tr("收盘", "Close"), point.close)
                }
            } else {
                Text(price(point.close) + currencySuffix).font(.title2.monospacedDigit().weight(.semibold))
            }
            Text((hovered != nil ? tr("收盘时间", "Close time") : tr("最近收盘", "Latest close"))
                 + " · " + point.time.formatted(date: .abbreviated, time: .shortened)
                 + (candlesticks && !currencySuffix.isEmpty ? " ·" + currencySuffix : ""))
                .font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
    }

    private func priceCell(_ label: String, _ value: Double) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(label).font(.caption).foregroundStyle(.secondary)
            Text(price(value)).font(.subheadline.monospacedDigit().weight(.semibold))
                .lineLimit(1).minimumScaleFactor(0.75)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private func price(_ value: Double) -> String {
        value.formatted(.number.precision(.significantDigits(1...12)))
    }

    private func candleColor(open: Double, close: Double) -> Color {
        guard open != close else { return .secondary }
        return (redUp ? close < open : close > open) ? MarketPalette.accent : MarketPalette.loss
    }
}
