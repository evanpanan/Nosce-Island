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
    var id: Date { time }
    let time: Date
    let close: Double
}

@MainActor enum MarketTrendHistory {
    private struct HyperliquidClose: Decodable {
        let s: String
        let T: Int64
        let c: String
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
        var rows: [(Int64, String)] = []

        if id.hasPrefix("hl:") {
            let request: [String: Any] = [
                "coin": instrument, "interval": range.interval, "startTime": from, "endTime": to
            ]
            let candles = try await PublicMarketFeed.info(
                ["type": "candleSnapshot", "req": request], as: [HyperliquidClose].self)
            rows = candles.filter { $0.s == instrument }.map { ($0.T, $0.c) }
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
            rows = candles.compactMap { row in
                guard row.count > 6, let close = row[4] as? String, let time = row[6] as? NSNumber else { return nil }
                return (time.int64Value, close)
            }
        }

        var points: [Int64: MarketTrendPoint] = [:]
        for (time, rawClose) in rows {
            guard (from...to).contains(time), let close = Double(rawClose), close.isFinite, close > 0 else { continue }
            points[time] = MarketTrendPoint(time: Date(timeIntervalSince1970: Double(time) / 1_000), close: close)
        }
        return points.values.sorted { $0.time < $1.time }
    }
}
