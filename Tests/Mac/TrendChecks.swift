import Foundation

struct Instrument {
    let id: String
    let currency: String
}

@MainActor enum PublicMarketFeed {
    static var hyperliquid: Data = Data()
    static var binance: Data = Data()

    static func info<T: Decodable>(_ body: [String: Any], as: T.Type) async throws -> T {
        precondition(body["type"] as? String == "candleSnapshot")
        precondition((body["req"] as? [String: Any])?["coin"] as? String == "xyz:CRCL")
        return try JSONDecoder().decode(T.self, from: hyperliquid)
    }

    static func get(_ path: String) async throws -> Data {
        precondition(path.hasPrefix("/fapi/v1/klines?symbol=ETHUSDT"))
        return binance
    }
}

@main struct TrendChecks {
    @MainActor static func main() async throws {
        let now = Int64(Date().timeIntervalSince1970 * 1_000)
        let first = now - 900_000
        let second = now - 500_000
        let third = now - 100_000
        PublicMarketFeed.hyperliquid = Data("""
        [
          {"s":"xyz:CRCL","T":\(third),"o":"22","h":"20","l":"10","c":"21"},
          {"s":"xyz:CRCL","T":\(second),"o":"20","h":"25","l":"19","c":"24"},
          {"s":"xyz:CRCL","T":\(second),"c":"24"},
          {"s":"xyz:CRCL","T":\(first),"o":"20","h":"22","l":"18","c":"20"},
          {"s":"xyz:CRCL","T":\(now+60_000),"o":"20","h":"25","l":"15","c":"19"},
          {"s":"CRCL","T":\(second),"o":"1","h":"1","l":"1","c":"1"}
        ]
        """.utf8)

        let points = try await MarketTrendHistory.load("hl:xyz:CRCL", range: .quarterHour)
        precondition(points.map(\.close) == [20, 24, 21])
        precondition(points[0].candle?.open == 20 && points[0].candle?.high == 22 && points[0].candle?.low == 18)
        precondition(points[1].candle?.open == 20 && points[2].candle == nil)
        precondition(MarketTrendPoint.nearest(to: points[1].time, in: points)?.close == 24)
        precondition(MarketTrendPoint.nearest(to: points[1].time.addingTimeInterval(-201), in: points)?.close == 20)
        precondition(MarketTrendPoint.nearest(to: points[1].time.addingTimeInterval(201), in: points)?.close == 21)
        precondition(MarketTrendPoint.nearest(to: points[0].time.addingTimeInterval(-1), in: points)?.close == 20)
        precondition(MarketTrendPoint.nearest(to: points[2].time.addingTimeInterval(1), in: points)?.close == 21)
        precondition(MarketTrendPoint.nearest(to: Date(), in: []) == nil)
        PublicMarketFeed.binance = Data("""
        [
          [0,"12.5","14.1","10.4","11","0",\(first)],
          [0,"NaN","14.1","10.4","10","0",\(second)],
          [0,"12","15","10","NaN","0",\(third)]
        ]
        """.utf8)
        let binance = try await MarketTrendHistory.load("bn:ETHUSDT", range: .quarterHour)
        precondition(binance.map(\.close) == [11, 10])
        precondition(binance[0].candle?.open == 12.5 && binance[0].candle?.high == 14.1 && binance[0].candle?.low == 10.4)
        precondition(binance[1].candle == nil)
        print("Trend history, completed OHLC, and hover selection checks passed")
    }
}
