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
          {"s":"xyz:CRCL","T":\(second),"o":"20","h":"25","l":"19","c":"24","v":"4.25"},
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
          [0,"12.5","14.1","10.4","11","18.5",\(first)],
          [0,"NaN","14.1","10.4","10","-1",\(second)],
          [0,"12","15","10","NaN","0",\(third)]
        ]
        """.utf8)
        let binance = try await MarketTrendHistory.load("bn:ETHUSDT", range: .quarterHour)
        precondition(binance.map(\.close) == [11, 10])
        precondition(binance[0].candle?.open == 12.5 && binance[0].candle?.high == 14.1 && binance[0].candle?.low == 10.4)
        precondition(binance[1].candle == nil)
        let closes = (1...80).map(Double.init)
        let averages = CandleIndicator.ma.series(closes)
        precondition(averages[0][3] == nil && averages[0][4] == 3)
        precondition(averages[2][19] == 10.5)
        let bands = CandleIndicator.bollinger.series(closes)
        precondition(bands[0][18] == nil && bands[1][19] == 10.5)
        precondition(abs((bands[0][19]! - 10.5) - 2 * sqrt(33.25)) < 0.00001)
        precondition(abs((10.5 - bands[2][19]!) - 2 * sqrt(33.25)) < 0.00001)
        let macd = CandleIndicator.macd.series(closes)
        precondition(macd[0][24] == nil && macd[0][25] == 7)
        precondition(macd[1][32] == nil && macd[1][33] == 7 && macd[2][33] == 0)
        precondition(CandleIndicator.selection("none").isEmpty)
        precondition(CandleIndicator.selection("ma,volume,bollinger,macd") == Set(CandleIndicator.allCases))
        precondition(points[1].volume == 4.25 && points[2].volume == nil)
        precondition(binance[0].volume == 18.5 && binance[1].volume == nil)

        var viewport = CandleViewport(count: 100)
        precondition(viewport.visible == 36..<100 && viewport.index(at: 1) == 99)
        viewport.pan(by: -1)
        precondition(viewport.visible.contains(99) && viewport.index(at: 1) == nil)
        precondition(viewport.position(99) > 0 && viewport.position(99) <= 0.26)
        precondition(abs(viewport.slot(at: viewport.position(99)) - 99) < 0.000001)
        precondition(viewport.slot(at: 0.75) > 99)
        let timeline = CandleTimeline(points: points, interval: .init(15 * 60))
        for slot in [-2.75, 0, 0.5, 2, 3.25] {
            precondition(abs(timeline.slot(for: timeline.time(at: slot)) - slot) < 0.000001)
        }
        let line = CandleTrendLine(start: CandleTrendAnchor(time: timeline.time(at: 1), price: 20),
                                   end: CandleTrendAnchor(time: timeline.time(at: 4), price: 27))
        let restored = try JSONDecoder().decode(CandleTrendLine.self, from: JSONEncoder().encode(line))
        precondition(line == restored && timeline.slot(for: restored.end.time) == 4)

        viewport = CandleViewport(count: 100)
        let anchor = viewport.index(at: 0.25)
        viewport.zoom(by: 0.5, around: 0.25)
        precondition(viewport.span == 32 && viewport.index(at: 0.25) == anchor)
        viewport.pan(by: 100)
        precondition(viewport.visible == 0..<32)
        viewport.zoom(by: 0.001, around: 0.5)
        precondition(viewport.span == 8)
        viewport.zoom(by: 100, around: 0.5)
        precondition(viewport.visible == 0..<100)
        let short = CandleViewport(count: 1)
        precondition(short.visible == 0..<1 && short.index(at: 1) == 0)
        print("Completed OHLCV, multiple indicators, hover, moving averages, Bollinger Bands, MACD, anchored zoom, future space and trend-line coordinates passed")
    }
}
