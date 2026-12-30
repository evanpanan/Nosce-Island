import SwiftUI
#if os(macOS)
import AppKit
#elseif os(iOS)
import UIKit
#endif

enum CandleIndicator: String, CaseIterable, Identifiable {
    case ma, bollinger, td, volume, macd, oi
    var id: Self { self }
    var shortcut: String {
        switch self {
        case .volume: return "VOL"
        case .bollinger: return "BOLL"
        case .oi: return "OI"
        default: return label
        }
    }

    func toggled(in selected: Set<Self>) -> Set<Self> {
        var next = selected
        if next.remove(self) == nil {
            if self == .ma { next.remove(.bollinger) }
            if self == .bollinger { next.remove(.ma) }
            next.insert(self)
        }
        return next
    }

    var label: String {
        switch self {
        case .oi: return "OI · " + tr("持仓量", "Open interest")
        case .volume: return tr("量能", "Volume")
        case .ma: return "MA"
        case .bollinger: return tr("布林带", "Bollinger Bands")
        case .td: return "TD"
        case .macd: return "MACD"
        }
    }
    var names: [String] {
        switch self {
        case .oi: return ["OI"]
        case .volume: return [label]
        case .ma: return ["MA 5", "MA 10", "MA 20"]
        case .bollinger: return [tr("上轨", "Upper"), "SMA 20", tr("下轨", "Lower")]
        case .macd: return ["DIF", "DEA", "MACD"]
        case .td: return []
        }
    }

    static func selection(_ value: String) -> Set<Self> {
        Set(value.split(separator: ",").compactMap { Self(rawValue: String($0)) })
    }

    var colors: [Color] {
        switch self {
        case .ma: return [.orange, .blue, .purple]
        case .bollinger: return [Color(red: 0.70, green: 0.39, blue: 0.12),
                                 Color(red: 0.28, green: 0.41, blue: 0.76), .purple]
        case .macd: return [.blue, .orange, .secondary]
        case .oi: return [.blue]
        case .volume: return [.secondary]
        case .td: return []
        }
    }

    func series(_ close: [Double]) -> [[Double?]] {
        func sma(_ period: Int) -> [Double?] {
            close.indices.map { i in
                guard i + 1 >= period else { return nil }
                return close[(i + 1 - period)...i].reduce(0, +) / Double(period)
            }
        }
        switch self {
        case .volume, .td, .oi:
            return []
        case .ma:
            return [sma(5), sma(10), sma(20)]
        case .bollinger:
            let center = sma(20)
            let width = center.enumerated().map { i, value -> Double? in
                guard let value else { return nil }
                let variance = close[(i - 19)...i].reduce(0) { $0 + ($1 - value) * ($1 - value) } / 20
                return 2 * sqrt(variance)
            }
            let upper = zip(center, width).map { center, width in center.flatMap { c in width.map { c + $0 } } }
            let lower = zip(center, width).map { center, width in center.flatMap { c in width.map { c - $0 } } }
            return [upper, center, lower]
        case .macd:
            let fast = Self.ema(close.map(Optional.some), length: 12)
            let slow = Self.ema(close.map(Optional.some), length: 26)
            let main = zip(fast, slow).map { fast, slow in fast.flatMap { f in slow.map { f - $0 } } }
            let signal = Self.ema(main, length: 9)
            let histogram = zip(main, signal).map { main, signal in main.flatMap { m in signal.map { m - $0 } } }
            return [main, signal, histogram]
        }
    }

    private static func ema(_ values: [Double?], length: Int) -> [Double?] {
        var count = 0, sum = 0.0
        var current: Double?
        let factor = 2 / Double(length + 1)
        return values.map { value in
            guard let value else { return nil }
            if let previous = current {
                current = previous + (value - previous) * factor
            } else {
                count += 1
                sum += value
                if count == length { current = sum / Double(length) }
            }
            return current
        }
    }
}

enum MACDHistogram {
    // Compare adjacent samples in the full series, including the one just off screen.
    static func hollow(_ value: Double, previous: Double?) -> Bool {
        guard let previous, previous.isFinite else { return false }
        return value != 0 && value.sign == previous.sign && abs(value) < abs(previous)
    }
}

enum CandleTD {
    static func counts(_ closes: [Double]) -> [Int] {
        var run = 0
        return closes.indices.map { index in
            guard index >= 4 else { return 0 }
            let close = closes[index], previous = closes[index - 4]
            let direction = close == previous ? 0 : close > previous ? 1 : -1
            if direction == 0 || run.signum() != direction {
                run = direction
            } else if abs(run) <= 13 {
                run += direction
            }
            return abs(run) <= 13 ? run : 0
        }
    }

    static func isMilestone(_ count: Int) -> Bool { abs(count) == 9 || abs(count) == 13 }

    static func shouldShow(_ count: Int, spacing: CGFloat) -> Bool {
        count != 0 && (spacing >= 18 || isMilestone(count))
    }
}

struct CandleViewport: Equatable {
    // Leave room for the 76-point tag without putting a gutter over the plot.
    static let mobilePadding = 0.23
    static let desktopPadding = 0.145

    private(set) var count: Int
    private(set) var first: Double
    private(set) var span: Double

    init(count: Int, trailingFraction: Double = 0) {
        self.count = count
        span = Double(min(count, 64))
        first = Double(count) - span + min(span * trailingFraction, max(0, span - 1))
    }

    var visible: Range<Int> {
        Int(first.rounded(.down))..<min(count, Int((first + span).rounded(.up)))
    }

    func position(_ slot: Double) -> Double { (slot + 0.5 - first) / max(1, span) }
    func slot(at fraction: Double) -> Double { first + fraction * span - 0.5 }

    func index(at fraction: Double) -> Int? {
        let index = Int(floor(slot(at: min(max(0, fraction), 1)) + 0.5))
        if count > 0, index == count, abs(first + span - Double(count)) < 0.000001 { return count - 1 }
        return (0..<count).contains(index) ? index : nil
    }

    mutating func zoom(by factor: Double, around fraction: Double, to target: Double? = nil) {
        let fraction = min(max(0, fraction), 1)
        let nextSpan = min(max(span * factor, Double(min(count, 8))), Double(count))
        first += fraction * span - min(max(0, target ?? fraction), 1) * nextSpan
        span = nextSpan
        clamp()
    }

    mutating func pan(by visibleFraction: Double) {
        first -= visibleFraction * span
        clamp()
    }

    var followsLatest: Bool { first + span >= Double(count) - 0.000001 }

    func fitted(to pointCount: Int) -> Self {
        guard count != pointCount else { return self }
        var copy = self
        copy.updateCount(pointCount)
        return copy
    }

    mutating func updateCount(_ newCount: Int, historicalShift: Double = 0) {
        let followingLatest = followsLatest
        let trailingSpace = first + span - Double(count)
        let wasShowingAll = span == Double(count) && count < 64
        count = newCount
        span = wasShowingAll ? Double(min(64, count)) : min(span, Double(count))
        if followingLatest { first = Double(count) - span + trailingSpace }
        else { first += historicalShift }
        clamp()
    }

    private mutating func clamp() {
        // Keep the latest candle available while leaving room to project a line beyond it.
        let rightPadding = max(0, span * 0.75 - 0.5)
        first = min(max(first, 0), Double(count) - span + rightPadding)
    }
}

struct CandleTrendAnchor: Codable, Equatable {
    let time: Date
    let price: Double
}

struct CandleTrendLine: Codable, Equatable {
    let start: CandleTrendAnchor
    let end: CandleTrendAnchor
}

struct CandleTimeline {
    let points: [MarketTrendPoint]
    let interval: TimeInterval

    func time(at slot: Double) -> Date {
        let last = points.count - 1
        if slot <= 0 { return points[0].time.addingTimeInterval(slot * interval) }
        if slot >= Double(last) { return points[last].time.addingTimeInterval((slot - Double(last)) * interval) }
        let i = Int(slot)
        let duration = points[i + 1].time.timeIntervalSince(points[i].time)
        return points[i].time.addingTimeInterval((slot - Double(i)) * duration)
    }

    func slot(for time: Date) -> Double {
        let last = points.count - 1
        if time <= points[0].time { return time.timeIntervalSince(points[0].time) / interval }
        if time >= points[last].time { return Double(last) + time.timeIntervalSince(points[last].time) / interval }
        var lower = 0, upper = last
        while upper - lower > 1 {
            let middle = (lower + upper) / 2
            if points[middle].time <= time { lower = middle } else { upper = middle }
        }
        return Double(lower) + time.timeIntervalSince(points[lower].time) / points[upper].time.timeIntervalSince(points[lower].time)
    }
}

enum CandleAxisDate {
    private static func formatter(_ pattern: String, zone: TimeZone = .autoupdatingCurrent) -> DateFormatter {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = zone
        formatter.dateFormat = pattern
        return formatter
    }

    private static let day = formatter("yyyy-MM-dd")
    private static let minute = formatter("yyyy-MM-dd HH:mm")

    private static let exchange = TimeZone(identifier: "America/New_York")!
    private static let sessionDay = formatter("yyyy-MM-dd", zone: exchange)
    private static let sessionMinute = formatter("yyyy-MM-dd HH:mm", zone: exchange)

    private static let hongKong = TimeZone(identifier: "Asia/Hong_Kong")!
    private static let hkDay = formatter("yyyy-MM-dd", zone: hongKong)
    private static let hkMinute = formatter("yyyy-MM-dd HH:mm", zone: hongKong)
    static func label(_ date: Date, includeTime: Bool, exchangeZone: String? = nil) -> String {
        if exchangeZone == hongKong.identifier { return (includeTime ? hkMinute : hkDay).string(from: date) }
        if exchangeZone == exchange.identifier { return (includeTime ? sessionMinute : sessionDay).string(from: date) }
        return (includeTime ? minute : day).string(from: date)
    }
}

struct CandleTimeMarker {
    static let width: CGFloat = 124
    let centerX: CGFloat

    init(tipX: CGFloat, axisWidth: CGFloat) {
        let inset = Self.width / 2 + 2
        centerX = min(max(inset, tipX), max(inset, axisWidth - inset))
    }

    func overlapsTick(at x: CGFloat, textWidth: CGFloat) -> Bool {
        abs(x - centerX) < (Self.width + textWidth) / 2 + 4
    }
}

struct CandlePriceMarker {
    let centerY: CGFloat

    init(tipY: CGFloat, height: CGFloat) {
        centerY = min(max(tipY, 18), max(18, height - 18))
    }

    func overlapsTick(at level: CGFloat) -> Bool {
        // Include the tick text's half-height and a small gap around the two-line badge.
        abs(level - centerY) < 24
    }
}

private struct CandlePriceScale {
    let area: CGRect
    let limits: ClosedRange<Double>

    func y(_ price: Double) -> CGFloat {
        area.maxY - (price - limits.lowerBound) / (limits.upperBound - limits.lowerBound) * area.height
    }

    func price(at y: CGFloat) -> Double {
        limits.lowerBound + (area.maxY - y) / area.height * (limits.upperBound - limits.lowerBound)
    }
}

#if os(macOS)
struct CandleMousePosition {
    let x: Double
    let y: Double

    init?(point: CGPoint, plotSize: CGSize) {
        guard plotSize.width > 0, plotSize.height > 0 else { return nil }
        let x = point.x / plotSize.width
        let y = point.y / plotSize.height
        guard (0...1).contains(x), (0...1).contains(y) else { return nil }
        self.x = x
        self.y = y
    }
}
#endif

struct MacCandleChart: View {
    let points: [MarketTrendPoint]
    let range: MarketTrendRange
    let currencySuffix: String
    let redUp: Bool
    private let fillHeight: Bool
    @Environment(\.locale) private var locale
    @Environment(\.colorScheme) private var colorScheme
    let indicators: Set<CandleIndicator>
    @Binding var drawing: Bool
    @Binding var trendLines: [CandleTrendLine]
    @State private var draftStart: CandleTrendAnchor?
    @State private var draftEnd: CandleTrendAnchor?
    @State private var pressedAt: CGPoint?
    @State private var beganLine = false
    @State private var storedViewport: CandleViewport

    // A retained Canvas or GeometryReader can see a newer @State than its points,
    // or render new points before onChange runs. Fit every read to this snapshot.
    private let loadEarlier: ((Date) -> Void)?
    private var viewport: CandleViewport {
        get { storedViewport.fitted(to: points.count) }
        nonmutating set {
            storedViewport = newValue
            if newValue.first <= max(24, newValue.span * 0.4), let first = points.first {
                loadEarlier?(first.time)
            }
        }
    }

    @State private var historicalTimes: [Date]

    private struct HistoryBounds: Equatable {
        let first: Date?
        let last: Date?
        let count: Int
    }

    private var historyBounds: HistoryBounds {
        HistoryBounds(first: points.first?.time, last: points.last?.time, count: points.count)
    }
    #if os(macOS)
    @State private var mousePosition: (pane: Pane, location: CandleMousePosition)?
    #elseif os(iOS)
    @State private var cursorFraction: Double?
    @State private var cursorPriceFraction: Double?
    #endif
    private let studies: [CandleIndicator: [[Double?]]]
    private let tdCounts: [Int]
    @State private var selectedLine: Int?
    @State private var lineEdit: LineEdit?

    private struct LineEdit {
        enum Part { case start, end, segment }
        let part: Part
        let origin: CGPoint
        let original: CandleTrendLine
        var preview: CandleTrendLine?
    }

    private enum Pane: Equatable { case price, volume, macd, oi }

    private struct PlotState: Equatable {
        let pane: Pane
        let points: [MarketTrendPoint]
        let viewport: CandleViewport
        let indicators: Set<CandleIndicator>
        let redUp: Bool
        let locale: Locale
        let colorScheme: ColorScheme
        let lines: [CandleTrendLine]
        let draftStart: CandleTrendAnchor?
        let draftEnd: CandleTrendAnchor?
        var selectedLine: Int? = nil
        var linePreview: CandleTrendLine? = nil
    }

    private struct PlotLayer: View, Equatable {
        let state: PlotState
        let render: (GraphicsContext, CGSize) -> Void

        static func == (lhs: Self, rhs: Self) -> Bool { lhs.state == rhs.state }

        var body: some View {
            Canvas { context, size in render(context, size) }
        }
    }

    private var overlays: [CandleIndicator] { [.ma, .bollinger].filter { indicators.contains($0) } }

    private var chartBackground: Color { MarketPalette.surface }

    private var edgeToEdge: Bool {
        #if os(macOS)
        true
        #else
        fillHeight
        #endif
    }

    private var gutter: CGFloat { edgeToEdge ? 0 : 76 }

    private var markerBackground: Color {
        MarketPalette.tint
    }
    private var cursor: Int? {
        #if os(macOS)
        mousePosition.flatMap { viewport.index(at: $0.location.x) }
        #else
        cursorFraction.flatMap { viewport.index(at: $0) }
        #endif
    }
    private var displayedIndex: Int { cursor ?? points.count - 1 }
    private var timeline: CandleTimeline { CandleTimeline(points: points, interval: range.candleDuration) }

    private let exchangeZone: String?
    private var sessionBar: Bool { exchangeZone != nil && (range == .day || range == .week) }

    init(points: [MarketTrendPoint], range: MarketTrendRange, currencySuffix: String, redUp: Bool,
         indicators: Set<CandleIndicator>, openInterest: [Int64:Double] = [:], drawing: Binding<Bool>, trendLines: Binding<[CandleTrendLine]>,
         fillHeight: Bool = false, exchangeZone: String? = nil, loadEarlier: ((Date) -> Void)? = nil) {
        self.loadEarlier = loadEarlier
        self.exchangeZone = exchangeZone
        self.points = points
        self.range = range
        self.currencySuffix = currencySuffix
        self.redUp = redUp
        self.fillHeight = fillHeight
        self.indicators = indicators
        let closes = points.map(\.close)
        studies = Dictionary(uniqueKeysWithValues: indicators.subtracting([.td]).map { indicator in
            if indicator == .oi {
                return (indicator, [points.map { openInterest[Int64(($0.time.timeIntervalSince1970 * 1000).rounded())] }])
            }
            return (indicator, indicator == .volume ? [points.map(\.volume)] : indicator.series(closes))
        })
        tdCounts = indicators.contains(.td) ? CandleTD.counts(closes) : []
        _drawing = drawing
        _trendLines = trendLines
        #if os(iOS)
        let trailingFraction = fillHeight ? CandleViewport.mobilePadding : 0.0
        #else
        let trailingFraction = CandleViewport.desktopPadding
        #endif
        _storedViewport = State(initialValue: CandleViewport(count: points.count, trailingFraction: trailingFraction))
        _historicalTimes = State(initialValue: points.map(\.time))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            readout
                .padding(.horizontal, edgeToEdge ? 12 : 0)
                .padding(.vertical, 6)
                .background(MarketPalette.paper, in: RoundedRectangle(cornerRadius: 10))
            GeometryReader { geometry in
                let height = fillHeight ? geometry.size.height
                    : min(geometry.size.height, max(220, geometry.size.width * 0.73))
                panels(height: max(150, height)).frame(height: max(150, height))
            }
        }
        .onChange(of: historyBounds) { bounds in
            let firstVisible = Int(storedViewport.first.rounded(.down))
            let shift = !storedViewport.followsLatest && historicalTimes.indices.contains(firstVisible)
                ? timeline.slot(for: historicalTimes[firstVisible]) - Double(firstVisible) : 0
            storedViewport.updateCount(bounds.count, historicalShift: shift)
            historicalTimes = points.map(\.time)
        }
        .onChange(of: drawing) { enabled in
            draftStart = nil
            draftEnd = nil
            pressedAt = nil
            clearCursor()
            if enabled { clearLineSelection() }
        }
        .onChange(of: trendLines.count) { count in
            if let selectedLine, selectedLine >= count { clearLineSelection() }
        }
        #if os(macOS)
        .onExitCommand { if drawing { drawing = false } }
        #endif
    }

    private var readout: some View {
        let point = points[displayedIndex]
        return VStack(alignment: .leading, spacing: 4) {
            if let candle = point.candle {
                let tone = candleTone(point)
                HStack(spacing: 6) {
                    priceCell(tr("开盘", "Open"), candle.open)
                    priceCell(tr("最低", "Low"), candle.low)
                    priceCell(tr("最高", "High"), candle.high, alignment: .trailing)
                    priceCell(point.isOpen() ? tr("最新", "Latest") : tr("收盘", "Close"), point.close,
                              alignment: .trailing, color: tone)
                }
                .overlay(alignment: .top) {
                    GeometryReader { geometry in
                        CandleRangeRail(candle: candle, close: point.close, tone: tone)
                            .frame(width: max(0, geometry.size.width * 0.5 - 88), height: 12)
                            .position(x: geometry.size.width / 2, y: 7)
                    }.allowsHitTesting(false)
                }
            }
            if edgeToEdge, cursor != nil, let candle = point.candle {
                let change = (point.close / candle.open - 1) * 100
                HStack(spacing: 10) {
                    Text(tr("涨跌", "Change") + " " + String(format: "%+.2f%%", locale: locale, change))
                        .foregroundStyle(change == 0 ? .secondary : candleColor(gain: change > 0))
                    Text(tr("量能", "Volume") + " " + (point.volume.map { price($0) } ?? "—"))
                        .foregroundStyle(.secondary)
                }
                .accessibilityIdentifier("selectedCandleStats")
                .font(.caption2.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.75)
            } else {
                Text((point.isOpen() ? tr("当前 K 线", "Current candle")
                      : exchangeZone != nil ? CandleAxisDate.label(point.time, includeTime: !sessionBar, exchangeZone: exchangeZone)
                      : point.time.formatted(.dateTime.year().month().day().hour().minute().locale(locale))) + " ·" + currencySuffix)
                    .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            }
        }
    }

    private func candleTone(_ point: MarketTrendPoint) -> Color {
        guard let candle = point.candle, point.close != candle.open else { return MarketPalette.muted }
        return candleColor(gain: point.close > candle.open)
    }

    private func priceCell(_ label: String, _ number: Double, alignment: HorizontalAlignment = .leading,
                           color: Color = MarketPalette.ink) -> some View {
        VStack(alignment: alignment, spacing: 3) {
            Text(label).font(.caption2).foregroundStyle(MarketPalette.muted)
                .lineLimit(1).minimumScaleFactor(0.7)
            Text(price(number)).font(.subheadline.weight(.semibold).monospacedDigit())
                .foregroundStyle(color)
                .lineLimit(1).minimumScaleFactor(0.65)
        }.frame(maxWidth: .infinity, alignment: alignment == .leading ? .leading : .trailing)
    }

    private func panels(height: CGFloat) -> some View {
        let subplotCount = [.volume, .macd, .oi].filter { indicators.contains($0) }.count
        let volumeHeight = min(95, height * (subplotCount == 3 ? 0.13 : subplotCount == 2 ? 0.16 : 0.27))
        let macdHeight = min(136, height * (subplotCount == 3 ? 0.18 : subplotCount == 2 ? 0.25 : 0.30))
        return VStack(spacing: 0) {
            surface(.price)
                .overlay(alignment: .topLeading) {
                    VStack(alignment: .leading, spacing: 2) {
                        ForEach(overlays) { legend($0) }
                    }.padding(6).allowsHitTesting(false)
                }
            Canvas { context, size in drawTimeAxis(context, size: size) }
                .frame(height: 21)
                .overlay {
                    if edgeToEdge, let cursor { cursorTimeLabel(at: cursor) }
                }
            if indicators.contains(.volume) {
                Divider()
                surface(.volume).frame(height: volumeHeight)
                    .overlay(alignment: .topLeading) { legend(.volume).padding(6).allowsHitTesting(false) }
            }
            if indicators.contains(.oi) {
                Divider()
                surface(.oi).frame(height: volumeHeight)
                    .overlay(alignment: .topLeading) { legend(.oi).padding(6).allowsHitTesting(false) }
            }
            if indicators.contains(.macd) {
                Divider()
                surface(.macd).frame(height: macdHeight)
                    .overlay(alignment: .topLeading) { legend(.macd).padding(6).allowsHitTesting(false) }
            }
        }
        .background(chartBackground)
        .clipShape(RoundedRectangle(cornerRadius: edgeToEdge ? 0 : 7))
        .overlay {
            if !edgeToEdge {
                RoundedRectangle(cornerRadius: 7).strokeBorder(Color.secondary.opacity(0.23)).allowsHitTesting(false)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(tr("K 线图", "Candlestick chart"))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: viewport.zoom(by: 0.8, around: 0.5)
            case .decrement: viewport.zoom(by: 1.25, around: 0.5)
            @unknown default: break
            }
            clearCursor()
        }
    }

    private func clearCursor() {
        #if os(macOS)
        mousePosition = nil
        #elseif os(iOS)
        cursorFraction = nil
        cursorPriceFraction = nil
        #endif
    }

    private func indicatorColor(_ indicator: CandleIndicator, slot: Int) -> Color {
        let dark = colorScheme == .dark
        switch indicator {
        case .bollinger:
            return (dark ? [Color(red: 1, green: 0.76, blue: 0.46), .cyan, .pink]
                         : [Color(red: 0.67, green: 0.34, blue: 0.06),
                            Color(red: 0.07, green: 0.46, blue: 0.59),
                            Color(red: 0.72, green: 0.21, blue: 0.52)])[slot]
        case .macd:
            let gold = dark ? Color(red: 1, green: 0.78, blue: 0.33) : Color(red: 0.73, green: 0.37, blue: 0)
            let violet = dark ? Color(red: 0.75, green: 0.61, blue: 1) : Color(red: 0.44, green: 0.26, blue: 0.8)
            return [gold, violet, MarketPalette.muted][slot]
        case .ma:
            let amber = dark ? Color.orange : Color(red: 0.76, green: 0.40, blue: 0.06)
            let blue = dark ? Color(red: 0.44, green: 0.69, blue: 1) : Color(red: 0.20, green: 0.36, blue: 0.80)
            return [amber, blue, dark ? .purple : .indigo][slot]
        default: return indicator.colors[slot]
        }
    }

    private func legend(_ indicator: CandleIndicator) -> some View {
        HStack(spacing: 8) {
            ForEach(Array(indicator.names.enumerated()), id: \.offset) { slot, name in
                let value = studies[indicator]?[slot][displayedIndex]
                let tint = indicator == .macd && slot == 2 && (value ?? 0) != 0
                    ? candleColor(gain: (value ?? 0) > 0) : indicatorColor(indicator, slot: slot)
                Text(name + " " + (value.map { price($0, digits: indicator == .macd ? 5 : 8) } ?? "—"))
                    .font(.caption2.monospacedDigit()).foregroundStyle(tint)
                    .lineLimit(1).minimumScaleFactor(0.7)
            }
        }.padding(.horizontal, 5).padding(.vertical, 3)
            .background(chartBackground.opacity(0.90), in: RoundedRectangle(cornerRadius: 4))
    }

    private func surface(_ pane: Pane) -> some View {
        var state = PlotState(pane: pane, points: points, viewport: viewport, indicators: indicators,
                              redUp: redUp, locale: locale, colorScheme: colorScheme,
                              lines: trendLines, draftStart: draftStart, draftEnd: draftEnd)
        state.selectedLine = selectedLine
        state.linePreview = lineEdit?.preview
        // Keep candles and indicators independent of the pointer's redraws.
        return PlotLayer(state: state) { context, size in drawPlot(context, size: size, pane: pane) }
            .equatable()
            .overlay {
                if pane == .price { latestPriceMarker }
            }
            .overlay {
                Canvas { context, size in
                    if pane == .price { drawVisibleExtrema(context, size: size) }
                    drawCrosshair(context, size: size, pane: pane)
                }
                .allowsHitTesting(false)
            }
            .overlay {
                CandlePointer(gutter: gutter,
                              drawing: drawing && pane == .price ? handleDrawing : nil,
                              zoom: { factor, at, target in
                                  viewport.zoom(by: factor, around: at, to: target)
                                  #if os(iOS)
                                  clearCursor()
                                  #endif
                              }, pan: { fraction in
                                  viewport.pan(by: fraction)
                                  #if os(iOS)
                                  clearCursor()
                                  #endif
                              })
                #if os(macOS)
                .tracking(hover: { location in
                    if let location {
                        mousePosition = (pane, location)
                    } else if mousePosition?.pane == pane {
                        clearCursor()
                    }
                }, tap: { point, size in handleDesktopTap(point, size: size, pane: pane) },
                   editing: pane == .price && !drawing ? handleLineEdit : nil)
                #elseif os(iOS)
                .interacting(tap: { point, size in handleTap(point, size: size, pane: pane) },
                             inspect: drawing ? nil : { point, size in inspect(point, size: size, pane: pane) },
                             editing: pane == .price && !drawing ? handleLineEdit : nil)
                #endif
            }
            .overlay {
                if pane == .price, !drawing, lineEdit?.preview == nil, let selectedLine,
                   trendLines.indices.contains(selectedLine) {
                    GeometryReader { geometry in
                        if let scale = scale(in: geometry.size, pane: .price),
                           let location = deleteButtonPosition(for: trendLines[selectedLine], scale: scale) {
                            Button {
                                deleteSelectedLine()
                            } label: {
                                Image(systemName: "trash")
                                    .font(.system(size: 13, weight: .medium))
                                    .foregroundStyle(Color.primary)
                                    .frame(width: deleteButtonSize.width, height: deleteButtonSize.height)
                                    .background(chartBackground, in: RoundedRectangle(cornerRadius: 6))
                                    .overlay {
                                        RoundedRectangle(cornerRadius: 6)
                                            .strokeBorder(Color.secondary.opacity(0.28))
                                            .allowsHitTesting(false)
                                    }
                            }
                            .buttonStyle(.plain)
                            .help(tr("删除趋势线", "Delete trend line"))
                            .accessibilityLabel(tr("删除趋势线", "Delete trend line"))
                            .accessibilityIdentifier("deleteTrendLine")
                            .position(location)
                        }
                    }
                }
            }
    }

    private func candleHit(at point: CGPoint, size: CGSize, pane: Pane) -> Int? {
        guard pane == .price, let scale = scale(in: size, pane: pane), scale.area.contains(point),
              let i = viewport.index(at: Double(point.x / scale.area.width)), let candle = points[i].candle else { return nil }
        let center = viewport.position(Double(i)) * scale.area.width
        let width = scale.area.width / max(viewport.span, 1)
        guard abs(point.x - center) <= min(width * 0.50, max(8, width * 0.33)),
              point.y >= scale.y(candle.high) - 9, point.y <= scale.y(candle.low) + 9 else { return nil }
        return i
    }

    #if os(macOS)
    private func handleDesktopTap(_ point: CGPoint, size: CGSize, pane: Pane) -> Bool {
        guard !drawing, candleHit(at: point, size: size, pane: pane) == nil else { return false }
        if !viewport.followsLatest {
            viewport = CandleViewport(count: points.count, trailingFraction: CandleViewport.desktopPadding)
        }
        clearCursor()
        return true
    }
    #endif

    #if os(iOS)
    private func inspect(_ point: CGPoint, size: CGSize, pane: Pane) {
        if selectedLine != nil { clearLineSelection() }
        guard let scale = scale(in: size, pane: pane),
              let first = viewport.visible.first, let last = viewport.visible.last else { return }
        let slot = viewport.slot(at: Double(point.x / scale.area.width)).rounded()
        cursorFraction = viewport.position(min(Double(last), max(Double(first), slot)))
        cursorPriceFraction = pane == .price
            ? min(1, max(0, (point.y - scale.area.minY) / scale.area.height))
            : nil
    }

    private func handleTap(_ point: CGPoint, size: CGSize, pane: Pane) {
        if pane == .price {
            if handleLineEdit(.down, point, size) {
                _ = handleLineEdit(.up, point, size)
                clearCursor()
                return
            }
        }
        cursorPriceFraction = nil
        if let index = candleHit(at: point, size: size, pane: pane) {
            cursorFraction = index == points.count - 1 ? nil : viewport.position(Double(index))
            return
        }
        if drawing { return }
        if !viewport.followsLatest {
            viewport = CandleViewport(count: points.count, trailingFraction: edgeToEdge ? CandleViewport.mobilePadding : 0)
        }
        clearCursor()
    }
    #endif

    private func cursorTimeLabel(at index: Int) -> some View {
        let openedAt = points[index].time.addingTimeInterval(sessionBar ? 0 : 0.001 - range.candleDuration)
        let label = CandleAxisDate.label(openedAt, includeTime: !sessionBar, exchangeZone: exchangeZone)
        return GeometryReader { geometry in
            let marker = timeMarker(at: index, width: geometry.size.width)
            Text(label)
                .font(.caption2.weight(.semibold).monospacedDigit())
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .frame(width: CandleTimeMarker.width, height: 19)
                .background(markerBackground, in: RoundedRectangle(cornerRadius: 4))
                .overlay { RoundedRectangle(cornerRadius: 4).strokeBorder(Color.secondary.opacity(0.25)) }
                .position(x: marker.centerX, y: geometry.size.height / 2)
                .accessibilityIdentifier("selectedCandleTime")
        }.allowsHitTesting(false)
    }

    private func timeMarker(at index: Int, width: CGFloat) -> CandleTimeMarker {
        CandleTimeMarker(tipX: viewport.position(Double(index)) * width, axisWidth: width)
    }

    private func drawTimeAxis(_ context: GraphicsContext, size: CGSize) {
        let width = max(1, size.width - gutter)
        let marker = edgeToEdge ? cursor.map { timeMarker(at: $0, width: width) } : nil
        let intraday = range != .week && range != .day
        func tickLabel(_ date: Date) -> GraphicsContext.ResolvedText {
            context.resolve(Text(CandleAxisDate.label(date, includeTime: intraday, exchangeZone: exchangeZone))
                .font(.caption2.monospacedDigit()).foregroundColor(.secondary))
        }
        // Equal-width digits allow measuring once and keeping the edges inside the plot.
        let textWidth = tickLabel(points[0].time).measure(in: CGSize(width: .infinity, height: size.height)).width
        let inset = min(width / 2, textWidth / 2 + 7)
        let intervals = min(3, Int((width - 2 * inset) / (textWidth + 14)))
        for step in 0...intervals {
            let fraction = intervals == 0 ? 0.5 : Double(step) / Double(intervals)
            let x = inset + fraction * (width - 2 * inset)
            if let marker, marker.overlapsTick(at: x, textWidth: textWidth) { continue }
            let stamp = timeline.time(at: viewport.slot(at: x / width))
                .addingTimeInterval(edgeToEdge && !sessionBar ? 0.001 - range.candleDuration : 0)
            let tick = tickLabel(stamp)
            context.draw(tick, at: CGPoint(x: x, y: 10))
        }
    }

    private func scale(in size: CGSize, pane: Pane) -> CandlePriceScale? {
        let width = max(1, size.width - gutter)
        let markerInset: CGFloat = pane == .price && indicators.contains(.td) ? 20 : 0
        let paddingTop = (pane == .price ? CGFloat(16 + overlays.count * 12) : 21) + markerInset
        let area = CGRect(x: 0, y: paddingTop, width: width, height: max(1, size.height - paddingTop - 10 - markerInset))
        let visible = viewport.visible
        let indicators = pane == .price ? overlays : pane == .macd ? [.macd] : pane == .oi ? [.oi] : [.volume]
        var extrema: [Double] = pane == .price
            ? visible.flatMap { [points[$0].candle?.low ?? points[$0].close,
                                 points[$0].candle?.high ?? points[$0].close] }
            : pane == .oi ? [] : [0]
        for indicator in indicators {
            for line in studies[indicator] ?? [] { extrema.append(contentsOf: visible.compactMap { line[$0] }) }
        }
        guard let low = extrema.min(), let high = extrema.max() else { return nil }
        let margin = max((high - low) * 0.10, max(abs(high) * 0.0001, 0.00000001))
        return CandlePriceScale(area: area, limits: (pane == .volume ? 0 : low - margin)...(high + margin))
    }

    private func drawPlot(_ context: GraphicsContext, size: CGSize, pane: Pane) {
        guard let scale = scale(in: size, pane: pane) else { return }
        let width = scale.area.width
        let visible = viewport.visible
        let limits = scale.limits
        let indicators = pane == .price ? overlays : pane == .macd ? [.macd] : pane == .oi ? [.oi] : [.volume]
        let x: (Int) -> CGFloat = { viewport.position(Double($0)) * width }
        let y = scale.y
        let ink = MarketPalette.rule.opacity(edgeToEdge ? 0.65 : 0.9)
        let intervals = pane == .price ? 3 : 1
        let marker = pane == .price ? priceMarker(in: scale, height: size.height) : nil
        for step in 0...intervals {
            let value = limits.lowerBound + (limits.upperBound - limits.lowerBound) * Double(step) / Double(intervals)
            let level = y(value)
            stroke(context, from: CGPoint(x: 0, y: level), to: CGPoint(x: width, y: level), color: ink)
            if !edgeToEdge, marker?.overlapsTick(at: level) != true {
                context.draw(Text(price(value)).font(.caption2.monospacedDigit()).foregroundColor(.secondary),
                             at: CGPoint(x: width + 7, y: level), anchor: .leading)
            }
        }
        if edgeToEdge {
            for step in 1...3 {
                let x = width * Double(step) / 4
                stroke(context, from: CGPoint(x: x, y: scale.area.minY),
                       to: CGPoint(x: x, y: scale.area.maxY), color: ink)
            }
        } else {
            stroke(context, from: CGPoint(x: width, y: 0), to: CGPoint(x: width, y: size.height), color: ink)
        }
        var plot = context
        plot.clip(to: Path(CGRect(x: 0, y: 0, width: width, height: size.height)))

        let candleWidth = max(1, width / max(viewport.span, 1) * 0.66)
        switch pane {
        case .oi:
            if let values = studies[.oi]?.first, let i = visible.last(where: { values[$0] != nil }), let value = values[i] {
                plot.fill(Path(ellipseIn: CGRect(x:x(i)-2.5, y:y(value)-2.5, width:5, height:5)), with:.color(.blue))
            }
        case .macd:
            let baseline = y(0)
            stroke(plot, from: CGPoint(x: 0, y: baseline), to: CGPoint(x: width, y: baseline), color: .secondary.opacity(0.6))
            if let histogram = studies[.macd]?[2] {
                let barWidth = min(20, max(0.65, width / max(viewport.span, 1) * 0.80))
                for i in visible {
                    guard let value = histogram[i], value.isFinite, value != 0 else { continue }
                    let hollow = MACDHistogram.hollow(value, previous: i > 0 ? histogram[i - 1] : nil)
                    let height = max(0.65, abs(y(value) - baseline))
                    let rect = CGRect(x: x(i) - barWidth / 2, y: value > 0 ? baseline - height : baseline,
                                      width: barWidth, height: height)
                    let color = candleColor(gain: value > 0)
                    let border = min(1.2, barWidth * 0.22, height * 0.25)
                    if hollow && border >= 0.45 {
                        let outline = rect.insetBy(dx: border / 2, dy: border / 2)
                        plot.stroke(Path(outline), with: .color(color), lineWidth: border)
                    } else {
                        plot.fill(Path(rect), with: .color(color.opacity(hollow ? 0.52 : 1)))
                    }
                }
            }
        case .volume:
            for i in visible {
                let point = points[i]
                guard let value = point.volume, value > 0 else { continue }
                let open = point.candle?.open ?? point.close
                let color = point.close == open ? Color.secondary : candleColor(gain: point.close > open)
                bar(plot, x: x(i), a: y(value), b: y(0), width: candleWidth, color: color.opacity(0.65))
            }
        case .price:
            for i in visible {
                let point = points[i]
                guard let candle = point.candle else { continue }
                let color = point.close == candle.open ? Color.secondary : candleColor(gain: point.close > candle.open)
                stroke(plot, from: CGPoint(x: x(i), y: y(candle.high)), to: CGPoint(x: x(i), y: y(candle.low)), color: color)
                bar(plot, x: x(i), a: y(candle.open), b: y(point.close), width: candleWidth, color: color)
            }
        }
        for indicator in indicators where indicator != .volume {
            for (slot, line) in (studies[indicator] ?? []).enumerated() where indicator != .macd || slot < 2 {
                var path = Path(), started = false
                for i in visible {
                    guard let value = line[i] else { started = false; continue }
                    let point = CGPoint(x: x(i), y: y(value))
                    if started { path.addLine(to: point) } else { path.move(to: point); started = true }
                }
                plot.stroke(path, with: .color(indicatorColor(indicator, slot: slot).opacity(edgeToEdge && pane != .macd ? 0.86 : 1)),
                            lineWidth: edgeToEdge ? 1.05 : 1.5)
            }
        }
        if pane == .price {
            if let latest = points.last, let tip = latestTradeTip(in: scale) {
                let end = edgeToEdge ? max(tip.x, width - 73) : width
                stroke(plot, from: tip, to: CGPoint(x: end, y: tip.y),
                       color: candleTone(latest).opacity(0.8), style: StrokeStyle(lineWidth: 1, dash: [4, 3]))
            }
            drawTrendLines(plot, scale: scale)
            if !tdCounts.isEmpty { drawTD(plot, scale: scale, visible: visible, x: x) }
        }
        if edgeToEdge {
            var labels = context
            labels.addFilter(.shadow(color: chartBackground, radius: 1.5))
            for step in 0...intervals {
                let value = limits.lowerBound + (limits.upperBound - limits.lowerBound) * Double(step) / Double(intervals)
                let level = y(value)
                if marker?.overlapsTick(at: level) == true { continue }
                labels.draw(Text(price(value)).font(.caption2.monospacedDigit()).foregroundColor(.secondary),
                            at: CGPoint(x: width - 7, y: level), anchor: .trailing)
            }
        }
    }

    private func drawVisibleExtrema(_ context: GraphicsContext, size: CGSize) {
        guard let scale = scale(in: size, pane: .price) else { return }
        let plot = scale.area
        let right = plot.maxX - (edgeToEdge ? 81 : 4)
        guard right > 60 else { return }

        var high: (point: CGPoint, value: Double)?
        var low: (point: CGPoint, value: Double)?
        for i in viewport.visible {
            let position = viewport.position(Double(i))
            guard (0...1).contains(position), let candle = points[i].candle else { continue }
            let x = position * plot.width
            if high.map({ candle.high > $0.value }) ?? true { high = (CGPoint(x: x, y: scale.y(candle.high)), candle.high) }
            if low.map({ candle.low < $0.value }) ?? true { low = (CGPoint(x: x, y: scale.y(candle.low)), candle.low) }
        }

        let pointer = crosshairLocation(size: size, pane: .price, scale: scale)
        var occupied: [CGRect] = []
        if !overlays.isEmpty { occupied.append(CGRect(x: 0, y: 0, width: min(right, 230), height: 17 * CGFloat(overlays.count) + 4)) }
        if edgeToEdge, let marker = priceMarker(in: scale, height: size.height) {
            occupied.append(CGRect(x: plot.maxX - 78, y: marker.centerY - 18, width: 78, height: 36))
        }
        let annotations = [(high, true), (low, false)]
        for (extremum, isHigh) in annotations {
            guard let extremum, isHigh || low?.value != high?.value else { continue }
            let point = extremum.point
            let label = context.resolve(Text(price(extremum.value)).font(.caption2.monospacedDigit()).foregroundColor(.primary))
            let width = label.measure(in: size).width + 6
            guard width < right - 4 else { continue }
            let center = min(max(point.y + (isHigh ? -9 : 9), plot.minY + 8), plot.maxY - 8)
            let xs = [point.x + 11, point.x - 11 - width]
            let offsets: [CGFloat] = [0, isHigh ? -13 : 13, isHigh ? 13 : -13]
            var chosen: CGRect?
            for offset in offsets where chosen == nil {
                for x in xs {
                    let box = CGRect(x: min(max(x, 4), right - width),
                                     y: center + offset - 7, width: width, height: 14)
                    guard box.minY >= plot.minY, box.maxY <= plot.maxY,
                          !occupied.contains(where: { $0.intersects(box) }),
                          pointer.map({ !(box.minX - 3...box.maxX + 3).contains($0.x) }) ?? true,
                          pointer?.level.map({ !(box.minY - 3...box.maxY + 3).contains($0) }) ?? true else { continue }
                    chosen = box
                    break
                }
            }
            guard let box = chosen else { continue }
            occupied.append(box.insetBy(dx: -2, dy: -2))
            let leader = CGPoint(x: min(max(point.x, box.minX), box.maxX), y: box.midY)
            stroke(context, from: point, to: leader, color: .secondary.opacity(0.65))
            context.fill(Path(roundedRect: box, cornerRadius: 2), with: .color(chartBackground.opacity(0.92)))
            context.draw(label, at: CGPoint(x: box.midX, y: box.midY))
        }
    }

    private func latestTradeTip(in scale: CandlePriceScale) -> CGPoint? {
        let position = viewport.position(Double(points.count - 1))
        guard (0...1).contains(position), let latest = points.last else { return nil }
        return CGPoint(x: position * scale.area.width, y: scale.y(latest.close))
    }

    private func priceMarker(in scale: CandlePriceScale, height: CGFloat) -> CandlePriceMarker? {
        latestTradeTip(in: scale).map { CandlePriceMarker(tipY: $0.y, height: height) }
    }

    private var latestPriceMarker: some View {
        GeometryReader { geometry in
            if let latest = points.last, let scale = scale(in: geometry.size, pane: .price),
               let marker = priceMarker(in: scale, height: geometry.size.height) {
                let y = marker.centerY
                if !cursorCoversPriceMarker(at: y, height: geometry.size.height, scale: scale) {
                    VStack(spacing: 1) {
                        Text(price(latest.close))
                            .font(.system(size: 11, weight: .semibold).monospacedDigit())
                            .accessibilityLabel(tr("最新成交价", "Last trade price") + " " + price(latest.close))
                            .accessibilityIdentifier("latestCandlePrice")
                        if latest.isOpen() {
                            TimelineView(.periodic(from: Date(timeIntervalSince1970: 0), by: 1)) { tick in
                                if let countdown = latest.closeCountdown(at: tick.date) {
                                    Text(countdown)
                                        .font(.system(size: 10).monospacedDigit())
                                        .opacity(0.93)
                                        .accessibilityLabel(tr("收盘倒计时", "Candle close countdown") + " " + countdown)
                                        .accessibilityIdentifier("candleCountdown")
                                }
                            }
                        }
                    }
                    .lineLimit(1)
                    .minimumScaleFactor(0.66)
                    .frame(width: 67, height: 30)
                    .foregroundStyle(colorScheme == .dark ? MarketPalette.paper : .white)
                    .background(candleTone(latest), in: RoundedRectangle(cornerRadius: 6))
                    .frame(width: 76, height: 34)
                    .background(edgeToEdge ? Color.clear : chartBackground)
                    .position(x: edgeToEdge ? geometry.size.width - 38 : scale.area.width + gutter / 2, y: y)
                }
            }
        }.allowsHitTesting(false)
    }

    private func cursorCoversPriceMarker(at y: CGFloat, height: CGFloat, scale: CandlePriceScale) -> Bool {
        #if os(macOS)
        guard let mousePosition, mousePosition.pane == .price else { return false }
        let level = mousePosition.location.y * height
        #else
        guard let cursor, viewport.visible.contains(cursor) else { return false }
        let level = cursorPriceFraction.map { scale.area.minY + $0 * scale.area.height }
            ?? scale.y(points[cursor].close)
        #endif
        return abs(level - y) < 26
    }

    private func crosshairLocation(size: CGSize, pane: Pane, scale: CandlePriceScale) -> (x: CGFloat, level: CGFloat?)? {
        let width = scale.area.width
        #if os(macOS)
        guard let position = mousePosition else { return nil }
        return (position.location.x * width, position.pane == pane ? position.location.y * size.height : nil)
        #elseif os(iOS)
        guard let cursor, viewport.visible.contains(cursor) else { return nil }
        let level = cursorPriceFraction.map { scale.area.minY + $0 * scale.area.height }
            ?? scale.y(points[cursor].close)
        return (viewport.position(Double(cursor)) * width, pane == .price ? level : nil)
        #else
        return nil
        #endif
    }

    private func drawCrosshair(_ context: GraphicsContext, size: CGSize, pane: Pane) {
        guard let scale = scale(in: size, pane: pane),
              let crosshair = crosshairLocation(size: size, pane: pane, scale: scale) else { return }
        let width = scale.area.width
        let style = StrokeStyle(lineWidth: 1, dash: [4, 3])
        var plot = context
        plot.clip(to: Path(CGRect(x: 0, y: 0, width: width, height: size.height)))
        stroke(plot, from: CGPoint(x: crosshair.x, y: 0), to: CGPoint(x: crosshair.x, y: size.height),
               color: .secondary, style: style)
        if let level = crosshair.level {
            stroke(plot, from: CGPoint(x: 0, y: level), to: CGPoint(x: width, y: level),
                   color: .secondary, style: style)
            let labelY = min(max(level, 8), max(8, size.height - 8))
            let text = context.resolve(Text(price(scale.price(at: level))).font(.caption2.monospacedDigit()).foregroundColor(.primary))
            let length = text.measure(in: size)
            let point = CGPoint(x: edgeToEdge ? width - length.width - 7 : width + 7, y: labelY)
            let box = CGRect(x: point.x - 3, y: point.y - 8, width: length.width + 6, height: 16)
            context.fill(Path(roundedRect: box, cornerRadius: 3), with: .color(chartBackground))
            context.draw(text, at: point, anchor: .leading)
        }
    }

    private func drawTD(_ context: GraphicsContext, scale: CandlePriceScale,
                        visible: Range<Int>, x: (Int) -> CGFloat) {
        let slotWidth = scale.area.width / max(1, viewport.span)
        for i in visible {
            let count = tdCounts[i]
            guard CandleTD.shouldShow(count, spacing: slotWidth), let candle = points[i].candle else { continue }
            let above = count > 0
            let tip = above ? scale.y(candle.high) - 3 : scale.y(candle.low) + 3
            let color = above ? MarketPalette.accent : MarketPalette.loss
            let value = abs(count)
            let milestone = CandleTD.isMilestone(count)
            let center = x(i)
            let half: CGFloat = value < 10 ? 7 : 8.5
            let direction: CGFloat = above ? -1 : 1
            func vertex(_ dx: CGFloat, _ offset: CGFloat) -> CGPoint {
                CGPoint(x: center + dx, y: tip + offset * direction)
            }
            var badge = Path()
            badge.move(to: vertex(0, 0))
            let outline: [(CGFloat, CGFloat)] = [(3, 3), (half - 1, 3), (half, 4), (half, 16), (half - 1, 17),
                                                 (1 - half, 17), (-half, 16), (-half, 4), (1 - half, 3), (-3, 3)]
            for (dx, offset) in outline {
                badge.addLine(to: vertex(dx, offset))
            }
            badge.closeSubpath()
            let fill = above ? Color(red: 0.14, green: 0.47, blue: 0.36)
                             : Color(red: 0.65, green: 0.28, blue: 0.29)
            context.fill(badge, with: .color(milestone ? fill : chartBackground))
            if !milestone { context.stroke(badge, with: .color(color), lineWidth: 0.9) }
            let label = Text(String(value)).font(.system(size: 10.5, weight: milestone ? .semibold : .medium).monospacedDigit())
                .foregroundColor(milestone ? .white : color)
            context.draw(label, at: vertex(0, 10))
        }
    }

    private func drawTrendLines(_ context: GraphicsContext, scale: CandlePriceScale) {
        var plot = context
        plot.clip(to: Path(scale.area))
        let style = StrokeStyle(lineWidth: 1.75, lineCap: .round)
        let color = Color.primary.opacity(0.82)
        for (index, line) in trendLines.enumerated() {
            if index == selectedLine { continue }
            stroke(plot, from: position(line.start, scale: scale), to: position(line.end, scale: scale),
                   color: color, style: style)
        }
        if let selectedLine, trendLines.indices.contains(selectedLine) {
            let line = lineEdit?.preview ?? trendLines[selectedLine]
            let start = position(line.start, scale: scale)
            let end = position(line.end, scale: scale)
            stroke(plot, from: start, to: end, color: MarketPalette.accent,
                   style: StrokeStyle(lineWidth: 2, lineCap: .round))
            for point in [start, end] {
                let handle = Path(ellipseIn: CGRect(x: point.x - 4, y: point.y - 4, width: 8, height: 8))
                plot.fill(handle, with: .color(chartBackground))
                plot.stroke(handle, with: .color(MarketPalette.accent), lineWidth: 1.5)
            }
        }
        if let draftStart {
            let start = position(draftStart, scale: scale)
            if let draftEnd { stroke(plot, from: start, to: position(draftEnd, scale: scale), color: color, style: style) }
            plot.fill(Path(ellipseIn: CGRect(x: start.x - 3, y: start.y - 3, width: 6, height: 6)), with: .color(color))
        }
    }

    private func position(_ anchor: CandleTrendAnchor, scale: CandlePriceScale) -> CGPoint {
        CGPoint(x: viewport.position(timeline.slot(for: anchor.time)) * scale.area.width, y: scale.y(anchor.price))
    }

    private var deleteButtonSize: CGSize {
        #if os(iOS)
        CGSize(width: 44, height: 44)
        #else
        CGSize(width: 30, height: 28)
        #endif
    }

    private func clearLineSelection() {
        selectedLine = nil
        lineEdit = nil
    }

    @discardableResult
    private func deleteSelectedLine() -> Bool {
        guard let selectedLine, trendLines.indices.contains(selectedLine) else { return false }
        clearLineSelection()
        trendLines.remove(at: selectedLine)
        return true
    }

    private func deleteButtonPosition(for line: CandleTrendLine, scale: CandlePriceScale) -> CGPoint? {
        let start = position(line.start, scale: scale)
        let end = position(line.end, scale: scale)
        let area = scale.area
        let dx = end.x - start.x, dy = end.y - start.y
        var first: CGFloat = 0, last: CGFloat = 1

        // Find the middle of the portion still visible after panning or zooming.
        for (origin, delta, minimum, maximum) in [(start.x, dx, area.minX, area.maxX),
                                                  (start.y, dy, area.minY, area.maxY)] {
            if delta == 0 {
                guard (minimum...maximum).contains(origin) else { return nil }
            } else {
                let a = (minimum - origin) / delta
                let b = (maximum - origin) / delta
                first = max(first, min(a, b))
                last = min(last, max(a, b))
            }
        }
        let horizontalInset = deleteButtonSize.width / 2 + 2
        let verticalInset = deleteButtonSize.height / 2 + 2
        guard first <= last, area.width >= horizontalInset * 2, area.height >= verticalInset * 2 else { return nil }
        let fraction = (first + last) / 2
        let midpoint = CGPoint(x: start.x + fraction * dx, y: start.y + fraction * dy)
        let length = max(hypot(dx, dy), 1)
        let side: CGFloat = dx < 0 ? -1 : 1
        let offset = CGPoint(x: side * dy / length * (horizontalInset + 11),
                             y: -side * dx / length * (horizontalInset + 11))
        let inner = area.insetBy(dx: horizontalInset, dy: verticalInset)
        let preferred = CGPoint(x: midpoint.x + offset.x, y: midpoint.y + offset.y)
        let alternative = CGPoint(x: midpoint.x - offset.x, y: midpoint.y - offset.y)
        let center = inner.contains(preferred) ? preferred : alternative
        return CGPoint(x: min(max(center.x, inner.minX), inner.maxX),
                       y: min(max(center.y, inner.minY), inner.maxY))
    }

    private func lineHit(at mouse: CGPoint, scale: CandlePriceScale) -> (index: Int, part: LineEdit.Part)? {
        guard scale.area.insetBy(dx: -2, dy: -2).contains(mouse) else { return nil }
        #if os(iOS)
        let lineRadius: CGFloat = 13, endpointRadius: CGFloat = 17
        #else
        let lineRadius: CGFloat = 7, endpointRadius: CGFloat = 9
        #endif
        var closest: (index: Int, part: LineEdit.Part, distance: CGFloat)?
        for index in trendLines.indices.reversed() {
            let line = trendLines[index]
            let start = position(line.start, scale: scale)
            let end = position(line.end, scale: scale)
            let startDistance = hypot(mouse.x - start.x, mouse.y - start.y)
            let endDistance = hypot(mouse.x - end.x, mouse.y - end.y)
            if index == selectedLine, min(startDistance, endDistance) <= endpointRadius {
                return (index, startDistance <= endDistance ? .start : .end)
            }

            let dx = end.x - start.x, dy = end.y - start.y
            let lengthSquared = dx * dx + dy * dy
            let projection = lengthSquared == 0 ? 0 : ((mouse.x - start.x) * dx + (mouse.y - start.y) * dy) / lengthSquared
            let fraction = min(max(projection, 0), 1)
            let distance = hypot(mouse.x - start.x - fraction * dx, mouse.y - start.y - fraction * dy)
            let endpointDistance = min(startDistance, endDistance)
            guard distance <= lineRadius || endpointDistance <= endpointRadius else { continue }
            #if os(iOS)
            let part = LineEdit.Part.segment
            #else
            let part: LineEdit.Part = endpointDistance <= endpointRadius ? (startDistance <= endDistance ? .start : .end) : .segment
            #endif
            if closest.map({ distance < $0.distance }) ?? true {
                closest = (index, part, distance)
            }
        }
        return closest.map { ($0.index, $0.part) }
    }

    private func movedLine(_ edit: LineEdit, at location: CGPoint, scale: CandlePriceScale) -> CandleTrendLine? {
        let dx = location.x - edit.origin.x, dy = location.y - edit.origin.y
        guard edit.preview != nil || hypot(dx, dy) >= 3 else { return nil }

        func moveEndpoint(_ endpoint: CandleTrendAnchor) -> CandleTrendAnchor {
            let original = position(endpoint, scale: scale)
            let x = min(max(original.x + dx, scale.area.minX), scale.area.maxX)
            let y = min(max(original.y + dy, scale.area.minY), scale.area.maxY)
            return CandleTrendAnchor(time: timeline.time(at: viewport.slot(at: x / scale.area.width)), price: scale.price(at: y))
        }

        let line = edit.original
        switch edit.part {
        case .start: return CandleTrendLine(start: moveEndpoint(line.start), end: line.end)
        case .end: return CandleTrendLine(start: line.start, end: moveEndpoint(line.end))
        case .segment:
            let shift = viewport.slot(at: (edit.origin.x + dx) / scale.area.width) - viewport.slot(at: edit.origin.x / scale.area.width)
            let priceShift = scale.price(at: edit.origin.y + dy) - scale.price(at: edit.origin.y)
            func translate(_ endpoint: CandleTrendAnchor) -> CandleTrendAnchor {
                CandleTrendAnchor(time: timeline.time(at: timeline.slot(for: endpoint.time) + shift),
                                  price: endpoint.price + priceShift)
            }
            return CandleTrendLine(start: translate(line.start), end: translate(line.end))
        }
    }

    private func handleLineEdit(_ action: CandleLineAction, _ location: CGPoint, _ size: CGSize) -> Bool {
        switch action {
        case .probe:
            guard let scale = scale(in: size, pane: .price) else { return false }
            return lineHit(at: location, scale: scale) != nil
        case .cancel:
            guard selectedLine != nil else { return false }
            if lineEdit != nil { lineEdit = nil } else { clearLineSelection() }
            return true
        case .delete:
            return deleteSelectedLine()
        case .down, .contextMenu:
            guard let scale = scale(in: size, pane: .price), let hit = lineHit(at: location, scale: scale) else {
                if action == .down { clearLineSelection() }
                return false
            }
            selectedLine = hit.index
            lineEdit = action == .down ? LineEdit(part: hit.part, origin: location, original: trendLines[hit.index]) : nil
            return true
        case .drag, .up:
            guard var edit = lineEdit, let selectedLine, trendLines.indices.contains(selectedLine),
                  let scale = scale(in: size, pane: .price) else { return false }
            edit.preview = movedLine(edit, at: location, scale: scale)
            if action == .up {
                lineEdit = nil
                if let preview = edit.preview { trendLines[selectedLine] = preview }
            } else {
                lineEdit = edit
            }
            return true
        }
    }

    private func handleDrawing(_ action: CandlePointerAction, _ location: CGPoint, _ size: CGSize) {
        if action == .cancel { drawing = false; return }
        if action == .exit { draftEnd = nil; return }
        guard let scale = scale(in: size, pane: .price) else { return }
        let area = scale.area
        let at = CGPoint(x: min(max(location.x, 0), area.maxX),
                         y: min(max(location.y, area.minY), area.maxY))
        let anchor = CandleTrendAnchor(time: timeline.time(at: viewport.slot(at: at.x / area.width)),
                                       price: scale.price(at: at.y))
        switch action {
        case .down:
            guard area.contains(location) else { return }
            beganLine = draftStart == nil
            if beganLine { draftStart = anchor }
            pressedAt = location
            draftEnd = anchor
        case .move, .drag:
            draftEnd = draftStart != nil && (area.contains(location) || pressedAt != nil) ? anchor : nil
        case .up:
            guard let pressedAt, let draftStart else { return }
            self.pressedAt = nil
            if beganLine && hypot(location.x - pressedAt.x, location.y - pressedAt.y) < 4 { return }
            guard draftStart != anchor else { return }
            trendLines.append(CandleTrendLine(start: draftStart, end: anchor))
            self.draftStart = nil
            draftEnd = nil
            drawing = false
        case .exit, .cancel:
            break
        }
    }

    private func candleColor(gain: Bool) -> Color {
        gain != redUp ? MarketPalette.accent : MarketPalette.loss
    }

    private func bar(_ context: GraphicsContext, x: CGFloat, a: CGFloat, b: CGFloat, width: CGFloat, color: Color) {
        let bounds = CGRect(x: x - width / 2, y: min(a, b), width: width, height: max(1, abs(a - b)))
        context.fill(Path(bounds), with: .color(color))
    }

    private func stroke(_ context: GraphicsContext, from: CGPoint, to: CGPoint, color: Color,
                        style: StrokeStyle = StrokeStyle(lineWidth: 1)) {
        var path = Path()
        path.move(to: from)
        path.addLine(to: to)
        context.stroke(path, with: .color(color), style: style)
    }

    private func price(_ value: Double, digits: Int = 8) -> String {
        value.formatted(.number.precision(.significantDigits(1...digits)).locale(locale))
    }
}

private enum CandlePointerAction { case move, down, drag, up, exit, cancel }

private enum CandleLineAction { case probe, down, drag, up, cancel, contextMenu, delete }

#if os(macOS)
private struct CandlePointer: NSViewRepresentable {
    let gutter: CGFloat
    let drawing: ((CandlePointerAction, CGPoint, CGSize) -> Void)?
    let zoom: (Double, Double, Double?) -> Void
    let pan: (Double) -> Void
    var hover: ((CandleMousePosition?) -> Void)?
    var tap: ((CGPoint, CGSize) -> Bool)?
    var editLine: ((CandleLineAction, CGPoint, CGSize) -> Bool)?

    func tracking(hover: @escaping (CandleMousePosition?) -> Void,
                  tap: @escaping (CGPoint, CGSize) -> Bool,
                  editing: ((CandleLineAction, CGPoint, CGSize) -> Bool)?) -> Self {
        var pointer = self
        pointer.hover = hover
        pointer.tap = tap
        pointer.editLine = editing
        return pointer
    }

    func makeNSView(context: Context) -> PointerView { PointerView() }
    func updateNSView(_ view: PointerView, context: Context) { view.events = self }

    final class PointerView: NSView {
        var events: CandlePointer?
        private var tracking: NSTrackingArea?
        private var previousX: CGFloat?
        private var dragOrigin: CGPoint?
        private var didPan = false
        private var previousMagnificationFocus: Double?
        private var editingLine = false
        override var isFlipped: Bool { true }
        override var acceptsFirstResponder: Bool { events?.drawing != nil || events?.editLine != nil }
        private var plotWidth: CGFloat { max(1, bounds.width - (events?.gutter ?? 0)) }

        override func updateTrackingAreas() {
            super.updateTrackingAreas()
            if let tracking { removeTrackingArea(tracking) }
            let area = NSTrackingArea(rect: .zero, options: [.activeInKeyWindow, .inVisibleRect, .mouseMoved,
                                                             .mouseEnteredAndExited, .cursorUpdate], owner: self)
            addTrackingArea(area)
            tracking = area
        }

        private func location(_ event: NSEvent) -> CGPoint { convert(event.locationInWindow, from: nil) }
        @discardableResult
        private func updateHover(_ event: NSEvent) -> CandleMousePosition? {
            let position = CandleMousePosition(point: location(event),
                                               plotSize: CGSize(width: plotWidth, height: bounds.height))
            events?.hover?(position)
            return position
        }

        override func mouseEntered(with event: NSEvent) { mouseMoved(with: event) }
        override func cursorUpdate(with event: NSEvent) { mouseMoved(with: event) }
        override func mouseMoved(with event: NSEvent) {
            let position = updateHover(event)
            if position == nil { NSCursor.arrow.set() } else { NSCursor.crosshair.set() }
            routeDrawing(.move, event: event)
        }
        override func mouseExited(with event: NSEvent) {
            NSCursor.arrow.set()
            events?.hover?(nil)
            routeDrawing(.exit, event: event)
        }
        override func mouseDown(with event: NSEvent) {
            editingLine = false
            previousX = nil
            dragOrigin = nil
            didPan = false
            if events?.drawing != nil {
                window?.makeFirstResponder(self)
                routeDrawing(.down, event: event)
            } else if routeEdit(.down, event: event) {
                window?.makeFirstResponder(self)
                editingLine = true
            } else {
                if updateHover(event) != nil {
                    dragOrigin = location(event)
                    previousX = dragOrigin?.x
                }
            }
        }
        override func mouseDragged(with event: NSEvent) {
            updateHover(event)
            if events?.drawing != nil { routeDrawing(.drag, event: event); return }
            if editingLine { routeEdit(.drag, event: event); return }
            guard let previousX, let dragOrigin else { return }
            let current = location(event)
            if !didPan {
                guard abs(current.x - dragOrigin.x) >= 3 else { return }
                didPan = true
            }
            self.previousX = current.x
            events?.pan((current.x - previousX) / plotWidth)
        }
        override func mouseUp(with event: NSEvent) {
            let clicked = dragOrigin != nil && !didPan
            previousX = nil
            dragOrigin = nil
            if editingLine {
                routeEdit(.up, event: event)
                editingLine = false
            } else if events?.drawing != nil {
                routeDrawing(.up, event: event)
            } else if clicked, events?.tap?(location(event), bounds.size) == true {
                return
            }
            mouseMoved(with: event)
        }
        override func cancelOperation(_ sender: Any?) {
            if let drawing = events?.drawing { drawing(.cancel, .zero, bounds.size) }
            else if events?.editLine?(.cancel, .zero, bounds.size) != true { super.cancelOperation(sender) }
        }
        override func keyDown(with event: NSEvent) {
            switch event.keyCode {
            case 51, 117:
                if events?.editLine?(.delete, .zero, bounds.size) == true { return }
            case 53:
                cancelOperation(nil)
                return
            default: break
            }
            super.keyDown(with: event)
        }
        override func menu(for event: NSEvent) -> NSMenu? {
            guard routeEdit(.contextMenu, event: event) else { return super.menu(for: event) }
            window?.makeFirstResponder(self)
            let menu = NSMenu()
            let item = NSMenuItem(title: tr("删除趋势线", "Delete trend line"), action: #selector(deleteLine(_:)), keyEquivalent: "")
            item.target = self
            menu.addItem(item)
            return menu
        }
        @objc private func deleteLine(_ sender: Any?) {
            _ = events?.editLine?(.delete, .zero, bounds.size)
        }
        @discardableResult private func routeEdit(_ action: CandleLineAction, event: NSEvent) -> Bool {
            events?.editLine?(action, convert(event.locationInWindow, from: nil), bounds.size) ?? false
        }
        private func routeDrawing(_ action: CandlePointerAction, event: NSEvent) {
            events?.drawing?(action, convert(event.locationInWindow, from: nil), bounds.size)
        }
        override func scrollWheel(with event: NSEvent) {
            guard !editingLine, let position = updateHover(event) else { return }
            if abs(event.scrollingDeltaX) > abs(event.scrollingDeltaY) {
                events?.pan(event.scrollingDeltaX / plotWidth)
            } else if event.momentumPhase.isEmpty, event.scrollingDeltaY != 0 {
                let factor = event.hasPreciseScrollingDeltas ? 0.011 : 0.065
                events?.zoom(exp(-min(max(event.scrollingDeltaY * factor, -0.7), 0.7)), position.x, nil)
            }
        }
        override func magnify(with event: NSEvent) {
            if event.phase == .began { previousMagnificationFocus = nil }
            defer {
                if event.phase == .ended || event.phase == .cancelled { previousMagnificationFocus = nil }
            }
            guard !editingLine, events?.drawing == nil, let position = updateHover(event) else { return }
            events?.zoom(exp(-event.magnification), previousMagnificationFocus ?? position.x, position.x)
            previousMagnificationFocus = position.x
        }
    }
}


#elseif os(iOS)
private struct CandlePointer: UIViewRepresentable {
    let gutter: CGFloat
    let drawing: ((CandlePointerAction, CGPoint, CGSize) -> Void)?
    let zoom: (Double, Double, Double?) -> Void
    let pan: (Double) -> Void

    var tap: ((CGPoint, CGSize) -> Void)?
    var inspect: ((CGPoint, CGSize) -> Void)?
    var editLine: ((CandleLineAction, CGPoint, CGSize) -> Bool)?

    func interacting(tap: @escaping (CGPoint, CGSize) -> Void,
                     inspect: ((CGPoint, CGSize) -> Void)?,
                     editing: ((CandleLineAction, CGPoint, CGSize) -> Bool)?) -> Self {
        var pointer = self
        pointer.tap = tap
        pointer.inspect = inspect
        pointer.editLine = editing
        return pointer
    }

    func makeCoordinator() -> Gestures { Gestures(events: self) }
    func updateUIView(_ view: UIView, context: Context) { context.coordinator.events = self }

    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.isMultipleTouchEnabled = true
        let target = context.coordinator
        let drag = UIPanGestureRecognizer(target: target, action: #selector(Gestures.drag(_:)))
        drag.maximumNumberOfTouches = 1
        drag.delegate = target
        let press = UILongPressGestureRecognizer(target: target, action: #selector(Gestures.inspect(_:)))
        press.allowableMovement = 8
        press.delegate = target
        let tap = UITapGestureRecognizer(target: target, action: #selector(Gestures.tap(_:)))
        let pinch = UIPinchGestureRecognizer(target: target, action: #selector(Gestures.pinch(_:)))
        drag.require(toFail: press)
        tap.require(toFail: press)
        tap.require(toFail: drag)
        view.addGestureRecognizer(press)
        view.addGestureRecognizer(drag)
        view.addGestureRecognizer(tap)
        view.addGestureRecognizer(pinch)
        return view
    }

    final class Gestures: NSObject, UIGestureRecognizerDelegate {
        var events: CandlePointer
        private var editingLine = false
        private var previousPinchFocus: Double?

        init(events: CandlePointer) { self.events = events }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            guard gestureRecognizer is UILongPressGestureRecognizer else { return true }
            return events.inspect != nil
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let drag = gestureRecognizer as? UIPanGestureRecognizer, let view = drag.view,
                  events.drawing == nil else { return true }
            if events.editLine?(.probe, dragOrigin(drag, in: view), view.bounds.size) == true { return true }
            let velocity = drag.velocity(in: view)
            return abs(velocity.x) > abs(velocity.y)
        }

        @objc func inspect(_ gesture: UILongPressGestureRecognizer) {
            guard gesture.state == .began || gesture.state == .changed,
                  let view = gesture.view else { return }
            events.inspect?(gesture.location(in: view), view.bounds.size)
        }

        @objc func tap(_ gesture: UITapGestureRecognizer) {
            guard let view = gesture.view else { return }
            let point = gesture.location(in: view)
            if let drawing = events.drawing {
                drawing(.down, point, view.bounds.size)
                drawing(.up, point, view.bounds.size)
            } else {
                events.tap?(point, view.bounds.size)
            }
        }

        @objc func drag(_ gesture: UIPanGestureRecognizer) {
            guard let view = gesture.view else { return }
            let point = gesture.location(in: view)
            if let drawing = events.drawing {
                switch gesture.state {
                case .began:
                    drawing(.down, dragOrigin(gesture, in: view), view.bounds.size)
                    drawing(.drag, point, view.bounds.size)
                case .changed: drawing(.drag, point, view.bounds.size)
                case .ended: drawing(.up, point, view.bounds.size)
                case .failed, .cancelled: drawing(.cancel, point, view.bounds.size)
                default: break
                }
                return
            }
            if gesture.state == .began {
                editingLine = events.editLine?(.down, dragOrigin(gesture, in: view), view.bounds.size) == true
            }
            if editingLine {
                switch gesture.state {
                case .began, .changed:
                    _ = events.editLine?(.drag, point, view.bounds.size)
                case .ended:
                    _ = events.editLine?(.up, point, view.bounds.size)
                    editingLine = false
                case .failed, .cancelled:
                    _ = events.editLine?(.cancel, point, view.bounds.size)
                    editingLine = false
                default: break
                }
            } else if gesture.state == .began || gesture.state == .changed {
                let width = max(1, view.bounds.width - events.gutter)
                events.pan(gesture.translation(in: view).x / width)
                gesture.setTranslation(.zero, in: view)
            }
        }

        private func dragOrigin(_ gesture: UIPanGestureRecognizer, in view: UIView) -> CGPoint {
            let point = gesture.location(in: view)
            let translation = gesture.translation(in: view)
            return CGPoint(x: point.x - translation.x, y: point.y - translation.y)
        }

        @objc func pinch(_ gesture: UIPinchGestureRecognizer) {
            guard events.drawing == nil, let view = gesture.view else { return }
            let focus = fraction(gesture.location(in: view), in: view)
            switch gesture.state {
            case .began:
                previousPinchFocus = focus
                gesture.scale = 1
            case .changed:
                guard gesture.scale > 0, gesture.numberOfTouches == 2 else { return }
                events.zoom(1 / gesture.scale, previousPinchFocus ?? focus, focus)
                previousPinchFocus = focus
                gesture.scale = 1
            default:
                previousPinchFocus = nil
            }
        }

        private func fraction(_ point: CGPoint, in view: UIView) -> Double {
            min(1, max(0, point.x / max(1, view.bounds.width - events.gutter)))
        }
    }
}
#endif

/// Uses the same inspected candle as the readout. The notch is the open,
/// and the dot is the last trade (or the close on a historical candle).
private struct CandleRangeRail: View {
    let candle: MarketTrendPoint.Candle
    let close: Double
    let tone: Color

    var body: some View {
        Canvas { context, size in
            guard size.width > 10 else { return }
            let y = size.height / 2
            let span = candle.high - candle.low
            func x(_ value: Double) -> CGFloat {
                guard span > 0 else { return size.width / 2 }
                return 4 + (value - candle.low) / span * (size.width - 8)
            }
            let open = x(candle.open)
            let last = x(close)
            let track = CGRect(x: 0, y: y - 1.5, width: size.width, height: 3)
            context.fill(Path(roundedRect: track, cornerRadius: 1.5), with: .color(MarketPalette.rule))
            context.fill(Path(CGRect(x: min(open, last), y: y - 1.5, width: abs(open - last), height: 3)),
                         with: .color(tone))
            context.fill(Path(CGRect(x: open - 0.5, y: y - 3.5, width: 1, height: 7)), with: .color(MarketPalette.muted))
            let dot = Path(ellipseIn: CGRect(x: last - 3.5, y: y - 3.5, width: 7, height: 7))
            context.fill(dot, with: .color(tone))
            context.stroke(dot, with: .color(MarketPalette.paper), lineWidth: 1)
        }
        .accessibilityHidden(true)
    }
}
