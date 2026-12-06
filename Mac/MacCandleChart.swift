import AppKit
import SwiftUI

enum CandleIndicator: String, CaseIterable, Identifiable {
    case none, ma, bollinger, macd
    var id: Self { self }
    var label: String {
        switch self {
        case .none: return tr("无指标", "None")
        case .ma: return "MA"
        case .bollinger: return tr("布林带", "Bollinger Bands")
        case .macd: return "MACD"
        }
    }
    var names: [String] {
        switch self {
        case .none: return []
        case .ma: return ["MA 5", "MA 10", "MA 20"]
        case .bollinger: return [tr("上轨", "Upper"), "SMA 20", tr("下轨", "Lower")]
        case .macd: return ["MACD", tr("信号线", "Signal"), tr("柱状图", "Histogram")]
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
        case .none:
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

struct CandleViewport: Equatable {
    let count: Int
    private(set) var first: Double
    private(set) var span: Double

    init(count: Int) {
        self.count = count
        span = Double(min(count, 64))
        first = Double(count) - span
    }

    var visible: Range<Int> {
        Int(first.rounded(.down))..<min(count, Int((first + span).rounded(.up)))
    }

    func position(_ index: Int) -> Double { (Double(index) + 0.5 - first) / max(1, span) }

    func index(at fraction: Double) -> Int {
        min(max(0, Int(first + min(max(0, fraction), 1) * span)), count - 1)
    }

    mutating func zoom(by factor: Double, around fraction: Double) {
        let fraction = min(max(0, fraction), 1)
        let nextSpan = min(max(span * factor, Double(min(count, 8))), Double(count))
        first += fraction * (span - nextSpan)
        span = nextSpan
        clamp()
    }

    mutating func pan(by visibleFraction: Double) {
        first -= visibleFraction * span
        clamp()
    }

    private mutating func clamp() { first = min(max(first, 0), Double(count) - span) }
}

struct MacCandleChart: View {
    let points: [MarketTrendPoint]
    let range: MarketTrendRange
    let currencySuffix: String
    let redUp: Bool
    @Environment(\.locale) private var locale
    @AppStorage("mac.candleIndicator") private var indicator = CandleIndicator.none
    @State private var viewport: CandleViewport
    @State private var cursor: Int?
    @State private var studies: [[Double?]] = []

    private let gutter: CGFloat = 68
    private let colors: [Color] = [Color(red: 0.70, green: 0.39, blue: 0.12),
                                   Color(red: 0.28, green: 0.41, blue: 0.76), .purple]
    private var displayedIndex: Int { cursor ?? min(viewport.visible.upperBound - 1, points.count - 1) }

    init(points: [MarketTrendPoint], range: MarketTrendRange, currencySuffix: String, redUp: Bool) {
        self.points = points
        self.range = range
        self.currencySuffix = currencySuffix
        self.redUp = redUp
        _viewport = State(initialValue: CandleViewport(count: points.count))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Picker(tr("指标", "Indicator"), selection: $indicator) {
                    ForEach(CandleIndicator.allCases) { value in Text(value.label).tag(value) }
                }.pickerStyle(.segmented).labelsHidden().frame(maxWidth: 420)
                Spacer(minLength: 5)
                Button { viewport = CandleViewport(count: points.count); cursor = nil } label: {
                    Image(systemName: "arrow.counterclockwise")
                }
                .help(tr("重置 K 线视图", "Reset chart view"))
                .accessibilityLabel(tr("重置 K 线视图", "Reset chart view"))
                .disabled(viewport == CandleViewport(count: points.count))
            }
            readout
            GeometryReader { geometry in
                let height = min(geometry.size.height, max(220, geometry.size.width * 0.73))
                panels.frame(height: max(150, height))
            }
        }
        .onAppear(perform: computeStudies)
        .onChange(of: indicator) { _ in computeStudies() }
    }

    private var readout: some View {
        let point = points[displayedIndex]
        return VStack(alignment: .leading, spacing: 4) {
            if let candle = point.candle {
                HStack(spacing: 12) {
                    priceCell(tr("开盘", "Open"), candle.open)
                    priceCell(tr("最高", "High"), candle.high)
                    priceCell(tr("最低", "Low"), candle.low)
                    priceCell(tr("收盘", "Close"), point.close)
                }
            }
            Text(point.time.formatted(.dateTime.year().month().day().hour().minute().locale(locale)) + " ·" + currencySuffix)
                .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
        }
    }

    private func priceCell(_ label: String, _ number: Double) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption2).foregroundStyle(.secondary)
            Text(price(number)).font(.subheadline.weight(.semibold).monospacedDigit())
                .lineLimit(1).minimumScaleFactor(0.72)
        }.frame(maxWidth: .infinity, alignment: .leading)
    }

    private var panels: some View {
        VStack(spacing: 0) {
            surface(oscillator: false)
                .overlay(alignment: .topLeading) {
                    if ![.none, .macd].contains(indicator) { legend.padding(8).allowsHitTesting(false) }
                }
            if indicator == .macd {
                Divider()
                surface(oscillator: true).frame(height: 95)
                    .overlay(alignment: .topLeading) { legend.padding(8).allowsHitTesting(false) }
            }
            Canvas { context, size in drawTimeAxis(context, size: size) }.frame(height: 21)
        }
        .background(Color(nsColor: .controlBackgroundColor))
        .clipShape(RoundedRectangle(cornerRadius: 7))
        .overlay { RoundedRectangle(cornerRadius: 7).strokeBorder(Color.secondary.opacity(0.23)).allowsHitTesting(false) }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(tr("K 线图", "Candlestick chart"))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: viewport.zoom(by: 0.8, around: 0.5)
            case .decrement: viewport.zoom(by: 1.25, around: 0.5)
            @unknown default: break
            }
            cursor = nil
        }
    }

    private var legend: some View {
        HStack(spacing: 8) {
            ForEach(Array(indicator.names.enumerated()), id: \.offset) { slot, name in
                let value = studies.indices.contains(slot) ? studies[slot][displayedIndex] : nil
                Text(name + " " + (value.map { price($0) } ?? "—"))
                    .font(.caption2.monospacedDigit()).foregroundStyle(colors[slot])
                    .lineLimit(1).minimumScaleFactor(0.7)
            }
        }.padding(.horizontal, 5).padding(.vertical, 3)
            .background(Color(nsColor: .controlBackgroundColor).opacity(0.90), in: RoundedRectangle(cornerRadius: 4))
    }

    private func surface(oscillator: Bool) -> some View {
        Canvas { context, size in drawPlot(context, size: size, oscillator: oscillator) }
            .overlay {
                CandlePointer(gutter: gutter, hover: { cursor = $0.map { viewport.index(at: $0) } },
                              zoom: { factor, at in
                                  viewport.zoom(by: factor, around: at)
                                  cursor = viewport.index(at: at)
                              }, pan: { fraction, at in
                                  viewport.pan(by: fraction)
                                  cursor = viewport.index(at: at)
                              })
            }
    }

    private func drawTimeAxis(_ context: GraphicsContext, size: CGSize) {
        let width = max(1, size.width - gutter)
        for step in 0...3 {
            let i = viewport.index(at: Double(step) / 3)
            let stamp = points[i].time
            let format = range == .week || range == .day ? Date.FormatStyle().month().day() : .dateTime.hour().minute()
            let text = stamp.formatted(format.locale(locale))
            let x = min(max(36, viewport.position(i) * width), max(width - 30, 36))
            context.draw(Text(text).font(.caption2).foregroundColor(.secondary), at: CGPoint(x: x, y: 10))
        }
    }

    private func drawPlot(_ context: GraphicsContext, size: CGSize, oscillator: Bool) {
        let width = max(1, size.width - gutter)
        let paddingTop: CGFloat = oscillator ? 24 : 16
        let area = CGRect(x: 0, y: paddingTop, width: width, height: max(1, size.height - paddingTop - 12))
        let visible = viewport.visible
        let drawsOverlay = indicator == .ma || indicator == .bollinger
        var extrema: [Double] = oscillator ? [0] : visible.flatMap { [points[$0].candle?.low ?? points[$0].close,
                                                                    points[$0].candle?.high ?? points[$0].close] }
        if oscillator || drawsOverlay {
            for line in studies { extrema.append(contentsOf: visible.compactMap { line[$0] }) }
        }
        guard let low = extrema.min(), let high = extrema.max() else { return }
        let margin = max((high - low) * 0.10, max(abs(high) * 0.0001, 0.00000001))
        let limits = (low - margin)...(high + margin)
        let x: (Int) -> CGFloat = { viewport.position($0) * width }
        let y: (Double) -> CGFloat = { area.maxY - ($0 - limits.lowerBound) / (limits.upperBound - limits.lowerBound) * area.height }
        let ink = Color.secondary.opacity(0.23)
        for step in 0...3 {
            let value = limits.lowerBound + (limits.upperBound - limits.lowerBound) * Double(step) / 3
            let level = y(value)
            stroke(context, from: CGPoint(x: 0, y: level), to: CGPoint(x: width, y: level), color: ink)
            context.draw(Text(price(value)).font(.caption2.monospacedDigit()).foregroundColor(.secondary),
                         at: CGPoint(x: width + 7, y: level), anchor: .leading)
        }
        stroke(context, from: CGPoint(x: width, y: 0), to: CGPoint(x: width, y: size.height), color: ink)
        var plot = context
        plot.clip(to: Path(CGRect(x: 0, y: 0, width: width, height: size.height)))

        let candleWidth = max(1, width / max(viewport.span, 1) * 0.66)
        if oscillator {
            stroke(plot, from: CGPoint(x: 0, y: y(0)), to: CGPoint(x: width, y: y(0)), color: .secondary.opacity(0.55))
            if studies.count == 3 {
                for i in visible {
                    if let value = studies[2][i] {
                        bar(plot, x: x(i), a: y(value), b: y(0), width: candleWidth,
                            color: candleColor(gain: value >= 0).opacity(0.55))
                    }
                }
            }
        } else {
            for i in visible {
                let point = points[i]
                guard let candle = point.candle else { continue }
                let color = point.close == candle.open ? Color.secondary : candleColor(gain: point.close > candle.open)
                stroke(plot, from: CGPoint(x: x(i), y: y(candle.high)), to: CGPoint(x: x(i), y: y(candle.low)), color: color)
                bar(plot, x: x(i), a: y(candle.open), b: y(point.close), width: candleWidth, color: color)
            }
        }
        if oscillator || drawsOverlay {
            for (slot, line) in studies.enumerated() where !oscillator || slot < 2 {
                var path = Path(), started = false
                for i in visible {
                    guard let value = line[i] else { started = false; continue }
                    let point = CGPoint(x: x(i), y: y(value))
                    if started { path.addLine(to: point) } else { path.move(to: point); started = true }
                }
                plot.stroke(path, with: .color(colors[slot]), lineWidth: 1.5)
            }
        }
        if let cursor, visible.contains(cursor) {
            let style = StrokeStyle(lineWidth: 1, dash: [4, 3])
            stroke(plot, from: CGPoint(x: x(cursor), y: 0), to: CGPoint(x: x(cursor), y: size.height),
                   color: .secondary, style: style)
            if !oscillator {
                let close = points[cursor].close
                stroke(plot, from: CGPoint(x: 0, y: y(close)), to: CGPoint(x: width, y: y(close)),
                       color: .secondary, style: style)
                let point = CGPoint(x: width + 7, y: y(close))
                let text = context.resolve(Text(price(close)).font(.caption2.monospacedDigit()).foregroundColor(.primary))
                let length = text.measure(in: size)
                let box = CGRect(x: point.x - 3, y: point.y - 8, width: length.width + 6, height: 16)
                context.fill(Path(roundedRect: box, cornerRadius: 3), with: .color(Color(nsColor: .windowBackgroundColor)))
                context.draw(text, at: point, anchor: .leading)
            }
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

    private func computeStudies() { studies = indicator.series(points.map(\.close)) }

    private func price(_ value: Double) -> String {
        value.formatted(.number.precision(.significantDigits(1...8)).locale(locale))
    }
}

private struct CandlePointer: NSViewRepresentable {
    let gutter: CGFloat
    let hover: (Double?) -> Void
    let zoom: (Double, Double) -> Void
    let pan: (Double, Double) -> Void

    func makeNSView(context: Context) -> PointerView { PointerView() }
    func updateNSView(_ view: PointerView, context: Context) { view.events = self }

    final class PointerView: NSView {
        var events: CandlePointer?
        private var tracking: NSTrackingArea?
        private var previousX: CGFloat?
        private var plotWidth: CGFloat { max(1, bounds.width - (events?.gutter ?? 0)) }

        override func updateTrackingAreas() {
            super.updateTrackingAreas()
            if let tracking { removeTrackingArea(tracking) }
            let area = NSTrackingArea(rect: .zero, options: [.activeInKeyWindow, .inVisibleRect, .mouseMoved,
                                                             .mouseEnteredAndExited, .cursorUpdate], owner: self)
            addTrackingArea(area)
            tracking = area
        }

        private func x(_ event: NSEvent) -> CGFloat { convert(event.locationInWindow, from: nil).x }
        private func fraction(_ event: NSEvent) -> Double? {
            let value = x(event) / plotWidth
            return (0...1).contains(value) ? value : nil
        }

        override func mouseEntered(with event: NSEvent) { mouseMoved(with: event) }
        override func cursorUpdate(with event: NSEvent) { mouseMoved(with: event) }
        override func mouseMoved(with event: NSEvent) {
            let position = fraction(event)
            if position == nil { NSCursor.arrow.set() } else { NSCursor.crosshair.set() }
            events?.hover(position)
        }
        override func mouseExited(with event: NSEvent) { NSCursor.arrow.set(); events?.hover(nil) }
        override func mouseDown(with event: NSEvent) { previousX = fraction(event) == nil ? nil : x(event) }
        override func mouseDragged(with event: NSEvent) {
            guard let previousX else { return }
            let current = x(event)
            self.previousX = current
            events?.pan((current - previousX) / plotWidth, min(max(current / plotWidth, 0), 1))
        }
        override func mouseUp(with event: NSEvent) { previousX = nil; mouseMoved(with: event) }
        override func scrollWheel(with event: NSEvent) {
            guard let position = fraction(event) else { return }
            if abs(event.scrollingDeltaX) > abs(event.scrollingDeltaY) {
                events?.pan(event.scrollingDeltaX / plotWidth, position)
            } else if event.momentumPhase.isEmpty, event.scrollingDeltaY != 0 {
                let factor = event.hasPreciseScrollingDeltas ? 0.011 : 0.065
                events?.zoom(exp(-min(max(event.scrollingDeltaY * factor, -0.7), 0.7)), position)
            }
        }
        override func magnify(with event: NSEvent) {
            if let position = fraction(event) { events?.zoom(exp(-event.magnification), position) }
        }
    }
}
