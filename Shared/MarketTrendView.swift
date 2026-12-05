import SwiftUI
import Charts

struct MarketTrendView: View {
    let item: Instrument
    @Binding var range: MarketTrendRange
    var plotHeight: CGFloat = 230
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
            VStack(alignment: .leading, spacing: 4) {
                Text(tr("\(marketName) 走势", "\(marketName) trend")).font(.title2.weight(.semibold))
                if let source = MarketTrendHistory.source(for: item.id) {
                    Text(source + " · " + tr("成交 K 线收盘价", "Historical traded closes"))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            if MarketTrendHistory.source(for: item.id) != nil {
                Picker(tr("时间范围", "Time range"), selection: $range) {
                    ForEach(MarketTrendRange.allCases) { option in Text(option.label).tag(option) }
                }.pickerStyle(.segmented).labelsHidden().frame(maxWidth: 430)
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

    private func plot(_ points: [MarketTrendPoint], first: MarketTrendPoint, last: MarketTrendPoint) -> some View {
        let low = points.map(\.close).min() ?? last.close
        let high = points.map(\.close).max() ?? last.close
        let inset = high == low ? high * 0.005 : (high - low) * 0.08
        return VStack(alignment: .leading, spacing: 9) {
            Text(last.close.formatted(.number.precision(.significantDigits(1...9))) + currencySuffix)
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
            .frame(height: plotHeight)
            .accessibilityLabel(tr("\(marketName) \(range.label) 历史收盘价", "\(marketName) historical closes for \(range.label)"))
        }
    }
}
