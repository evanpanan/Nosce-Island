import Foundation

enum MarketTrendRange: String, CaseIterable, Identifiable {
    case quarterHour = "15m", hour = "1h", fourHours = "4h", day = "1d", week = "1w"

    var id: Self { self }
    var label: String {
        switch self {
        case .quarterHour: return tr("15 分钟", "15 min")
        case .hour: return tr("1 小时", "1 hour")
        case .fourHours: return tr("4 小时", "4 hours")
        case .day: return tr("日", "Day")
        case .week: return tr("周", "Week")
        }
    }
    var interval: String { rawValue }
    var candleDuration: TimeInterval {
        switch self {
        case .quarterHour: return 15 * 60
        case .hour: return 60 * 60
        case .fourHours: return 4 * 60 * 60
        case .day: return 86_400
        case .week: return 7 * 86_400
        }
    }
    var duration: TimeInterval {
        let days: Double
        switch self {
        case .quarterHour: days = 1
        case .hour: days = 4
        case .fourHours: days = 14
        case .day: days = 90
        case .week: days = 546
        }
        return days * 86_400
    }
}

struct MarketTrendPoint: Identifiable {
    struct Candle {
        let open: Double
        let high: Double
        let low: Double
    }

    var id: Date { time }
    let time: Date
    let close: Double
    let candle: Candle?
    let volume: Double?

    init?(time: Date, close: String, open: String?, high: String?, low: String?, volume: String? = nil) {
        guard let close = Self.price(close) else { return nil }
        self.time = time
        self.close = close
        self.volume = volume.flatMap(Double.init).flatMap { $0.isFinite && $0 >= 0 ? $0 : nil }
        if let open = Self.price(open), let high = Self.price(high), let low = Self.price(low),
           low <= min(open, close), high >= max(open, close) {
            candle = Candle(open: open, high: high, low: low)
        } else {
            candle = nil
        }
    }

    private static func price(_ value: String?) -> Double? {
        guard let value, let price = Double(value), price.isFinite, price > 0 else { return nil }
        return price
    }

    /// History is sorted by close time. Exact ties choose the earlier candle.
    static func nearest(to time: Date, in points: [Self]) -> Self? {
        guard !points.isEmpty else { return nil }
        var lower = 0, upper = points.count
        while lower < upper {
            let middle = lower + (upper - lower) / 2
            if points[middle].time < time { lower = middle + 1 }
            else { upper = middle }
        }
        if lower == 0 { return points.first }
        if lower == points.count { return points.last }
        let before = points[lower - 1], after = points[lower]
        return time.timeIntervalSince(before.time) <= after.time.timeIntervalSince(time) ? before : after
    }
}

@MainActor enum MarketTrendHistory {
    private struct HyperliquidCandle: Decodable {
        let s: String
        let T: Int64
        let c: String
        let o: String?
        let h: String?
        let l: String?
        let v: String?
    }

    static func source(for id: String) -> String? {
        if id.hasPrefix("hl:") { return "Hyperliquid" }
        if id.hasPrefix("bn:") { return "Binance Futures" }
        return nil
    }

    static func currency(for item: Instrument) -> String {
        guard item.id.hasPrefix("bn:") else { return item.currency }
        let symbol = String(item.id.dropFirst(3))
        let code = symbol.dropFirst(2).dropLast(4)
        let isHongKong = symbol.hasPrefix("HK") && symbol.hasSuffix("USDT")
            && !code.isEmpty && code.allSatisfy(\.isNumber)
        return isHongKong ? "HKD" : "USDT"
    }

    static func load(_ id: String, range: MarketTrendRange) async throws -> [MarketTrendPoint] {
        guard source(for: id) != nil else { return [] }
        let instrument = String(id.dropFirst(3))
        let end = Date()
        let start = end.addingTimeInterval(-range.duration)
        let from = Int64(start.timeIntervalSince1970 * 1_000)
        let to = Int64(end.timeIntervalSince1970 * 1_000)
        var points: [Int64: MarketTrendPoint] = [:]

        func append(_ time: Int64, close: String, open: String?, high: String?, low: String?, volume: String? = nil) {
            guard (from...to).contains(time),
                  let point = MarketTrendPoint(time: Date(timeIntervalSince1970: Double(time) / 1_000),
                                               close: close, open: open, high: high, low: low, volume: volume)
            else { return }
            if let existing = points[time] {
                if existing.candle != nil && point.candle == nil { return }
                if (existing.candle != nil) == (point.candle != nil), existing.volume != nil, point.volume == nil { return }
            }
            points[time] = point
        }

        if id.hasPrefix("hl:") {
            let request: [String: Any] = [
                "coin": instrument, "interval": range.interval, "startTime": from, "endTime": to
            ]
            let candles = try await PublicMarketFeed.info(
                ["type": "candleSnapshot", "req": request], as: [HyperliquidCandle].self)
            for candle in candles where candle.s == instrument {
                append(candle.T, close: candle.c, open: candle.o, high: candle.h, low: candle.l, volume: candle.v)
            }
        } else {
            var url = URLComponents()
            url.path = "/fapi/v1/klines"
            url.queryItems = [
                URLQueryItem(name: "symbol", value: instrument),
                URLQueryItem(name: "interval", value: range.interval),
                URLQueryItem(name: "startTime", value: String(from)),
                URLQueryItem(name: "endTime", value: String(to))
            ]
            guard let path = url.string else { throw URLError(.badURL) }
            let data = try await PublicMarketFeed.get(path)
            guard let candles = try JSONSerialization.jsonObject(with: data) as? [[Any]] else {
                throw URLError(.cannotParseResponse)
            }
            for row in candles {
                guard row.count > 6, let close = row[4] as? String, let time = row[6] as? NSNumber else { continue }
                append(time.int64Value, close: close, open: row[1] as? String, high: row[2] as? String, low: row[3] as? String, volume: row[5] as? String)
            }
        }

        return points.values.sorted { $0.time < $1.time }
    }
}
