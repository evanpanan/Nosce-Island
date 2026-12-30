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
        let usClose = try Date("2026-12-11T21:00:00Z", strategy: .iso8601)
        precondition(CandleAxisDate.label(usClose, includeTime: true, exchangeZone: "America/New_York") == "2026-12-11 16:00")
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .autoupdatingCurrent
        let newYear = calendar.date(from: DateComponents(year: 2027, month: 1, day: 1, hour: 0))!
        precondition(CandleAxisDate.label(newYear, includeTime: false) == "2027-01-01")
        precondition(CandleAxisDate.label(newYear.addingTimeInterval(-60), includeTime: true) == "2026-12-31 23:59")
        let time = CandleTimeMarker(tipX: 185, axisWidth: 390)
        precondition(time.overlapsTick(at: 130, textWidth: 36))
        precondition(!time.overlapsTick(at: 275, textWidth: 36))
        precondition(time.overlapsTick(at: 275, textWidth: 56))
        precondition(CandleTimeMarker(tipX: 3, axisWidth: 390).overlapsTick(at: 110, textWidth: 36))
        precondition(CandleTimeMarker(tipX: 390, axisWidth: 390).overlapsTick(at: 290, textWidth: 36))
        let marker = CandlePriceMarker(tipY: 88, height: 320)
        precondition(marker.overlapsTick(at: 103) && marker.overlapsTick(at: 65))
        precondition(!marker.overlapsTick(at: 112))
        precondition(CandlePriceMarker(tipY: 1, height: 320).overlapsTick(at: 40))
        precondition(CandlePriceMarker(tipY: 319, height: 320).overlapsTick(at: 280))
        let now = Int64(Date().timeIntervalSince1970 * 1_000)
        let close = Date(timeIntervalSince1970: 2_000_000)
        let live = MarketTrendPoint(time: close, close: "100", open: "99", high: "101", low: "98")!
        precondition(live.closeCountdown(at: close.addingTimeInterval(-14.2)) == "00:15")
        precondition(live.closeCountdown(at: close.addingTimeInterval(-0.05)) == "00:01")
        precondition(live.closeCountdown(at: close.addingTimeInterval(-3601)) == "01:00:01")
        precondition(live.closeCountdown(at: close.addingTimeInterval(-604799)) == "167:59:59")
        precondition(live.closeCountdown(at: close) == nil)
        precondition(live.closeCountdown(at: close.addingTimeInterval(5)) == nil)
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

        let day: Int64 = 86_400_000
        let edge = (now / day - 300) * day - 1
        let before = Date(timeIntervalSince1970: Double(edge) / 1000)
        let fixture = PublicMarketFeed.hyperliquid
        PublicMarketFeed.hyperliquid = Data("""
        [{"s":"xyz:CRCL","T":\(edge-day),"c":"10"},{"s":"xyz:CRCL","T":\(edge),"c":"11"}]
        """.utf8)
        let earlier = try await MarketTrendHistory.load("hl:xyz:CRCL", range: .day, before: before)
        precondition(earlier.map(\.close) == [10])
        PublicMarketFeed.binance = Data("[[0,0,0,0,\"10\",0,\(edge-day)],[0,0,0,0,\"11\",0,\(edge)]]".utf8)
        let earlierBN = try await MarketTrendHistory.load("bn:ETHUSDT", range: .day, before: before)
        precondition(earlierBN.map(\.time) == earlier.map(\.time))
        PublicMarketFeed.hyperliquid = fixture
        let points = try await MarketTrendHistory.load("hl:xyz:CRCL", range: .quarterHour)
        precondition(points.map(\.close) == [20, 24, 21])
        precondition(points[0].candle?.open == 20 && points[0].candle?.high == 22 && points[0].candle?.low == 18)
        precondition(points[1].candle?.open == 20 && points[2].candle == nil)
        let withOpen = try await MarketTrendHistory.load("hl:xyz:CRCL", range: .quarterHour, includeOpen: true)
        let open = withOpen.last!
        precondition(withOpen.count == 4 && open.isOpen() && open.close == 19)
        let tick = "{\"s\":\"xyz:CRCL\",\"i\":\"15m\",\"T\":\(now + 60_000),\"o\":\"20\",\"h\":\"26\",\"l\":\"15\",\"c\":\"25\",\"v\":\"7\"}"
        let single = Data("{\"channel\":\"candle\",\"data\":\(tick)}".utf8)
        let batch = Data("{\"channel\":\"candle\",\"data\":[\(tick)]}".utf8)
        let updates = try MarketTrendHistory.streamPoints(single, id: "hl:xyz:CRCL", range: .quarterHour)
        let batchUpdates = try MarketTrendHistory.streamPoints(batch, id: "hl:xyz:CRCL", range: .quarterHour)
        let wrongRange = try MarketTrendHistory.streamPoints(batch, id: "hl:xyz:CRCL", range: .day)
        precondition(updates == batchUpdates && wrongRange.isEmpty)
        let liveTick = updates.first!
        let revised = MarketTrendPoint.merging(liveTick, into: withOpen)
        precondition(revised.count == 4 && revised.last?.close == 25 && revised.last?.volume == 7
                     && revised.last?.candle?.high == 26 && revised.last?.id == open.id)
        let next = MarketTrendPoint(time: open.time.addingTimeInterval(900), close: "26",
                                    open: "26", high: "26", low: "26", volume: "1")!
        precondition(MarketTrendPoint.merging(next, into: revised).map(\.close) == [20, 24, 21, 25, 26])
        let restoredHistory = MarketTrendPoint.backfilling(withOpen, preserving: [liveTick, next])
        precondition(restoredHistory == revised + [next])
        precondition(MarketTrendPoint.backfilling(withOpen, preserving: [next]) == withOpen + [next])
        precondition(MarketTrendPoint.backfilling([withOpen[1], open, next],
                                                  preserving: [withOpen[0], withOpen[2], liveTick]) == restoredHistory)
        precondition(MarketTrendPoint.backfilling([], preserving: revised) == revised)
        precondition(MarketTrendPoint.backfilling(revised, preserving: []) == revised)
        let binanceTick = Data("""
        {"stream":"ethusdt@kline_15m","data":{"e":"kline","k":{"s":"ETHUSDT","i":"15m","T":\(now+60_000),
          "o":"11","h":"12","l":"10","c":"11.5","v":"3","x":false}}}
        """.utf8)
        let binanceUpdates = try MarketTrendHistory.streamPoints(binanceTick, id: "bn:ETHUSDT", range: .quarterHour)
        precondition(binanceUpdates.first?.close == 11.5 && binanceUpdates.first?.volume == 3)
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
        precondition(MACDHistogram.hollow(1, previous: 2) && MACDHistogram.hollow(-1, previous: -2))
        precondition(!MACDHistogram.hollow(2, previous: 1) && !MACDHistogram.hollow(-2, previous: -1))
        precondition(!MACDHistogram.hollow(-1, previous: 2) && !MACDHistogram.hollow(1, previous: -2))
        precondition(!MACDHistogram.hollow(1, previous: nil) && !MACDHistogram.hollow(1, previous: 1))
        precondition(!MACDHistogram.hollow(0, previous: -1))
        precondition(CandleIndicator.allCases.map(\.shortcut) == ["MA", "BOLL", "TD", "VOL", "MACD", "OI"])
        let studies: Set<CandleIndicator> = [.td, .volume, .macd, .oi]
        let withMA = CandleIndicator.ma.toggled(in: studies)
        let withBands = CandleIndicator.bollinger.toggled(in: withMA)
        precondition(withBands == studies.union([.bollinger]))
        precondition(CandleIndicator.ma.toggled(in: withBands) == withMA)
        precondition(CandleIndicator.ma.toggled(in: withMA) == studies)
        precondition(CandleIndicator.selection("none").isEmpty)
        precondition(CandleIndicator.selection("ma,volume,bollinger,macd") == [.ma, .volume, .bollinger, .macd])
        precondition(CandleIndicator.selection("ma,volume,bollinger,macd,td,oi") == Set(CandleIndicator.allCases))
        precondition(MarketTrendHistory.source(for:"okx:BTC-USDT") == "OKX Spot")
        precondition(MarketTrendHistory.source(for:"okx:BTC-USDT-SWAP") == "OKX Swap")
        precondition(IslandMarkets.parameters("okx:BTC-USDT-SWAP", .fourHours) == ["market":"okx","symbol":"BTC-USDT-SWAP","interval":"4h"])
        let rising = (1...19).map(Double.init)
        let td = CandleTD.counts(rising)
        precondition(td == Array(repeating: 0, count: 4) + Array(1...13) + [0, 0])
        precondition(CandleTD.counts(rising.map { 20 - $0 }) == td.map { -$0 })
        precondition(CandleTD.counts(rising + [16, 1, 2]).suffix(3) == [0, -1, -2])
        precondition(CandleTD.counts(Array(rising.prefix(12)) + [13]).last == 9)
        precondition(CandleTD.counts(Array(rising.prefix(12)) + [9]).last == 0)
        precondition(td.filter(CandleTD.isMilestone) == [9, 13])
        precondition(td.filter { CandleTD.shouldShow($0, spacing: 17.9) } == [9, 13])
        precondition(td.filter { CandleTD.shouldShow($0, spacing: 18) } == Array(1...13))
        precondition(CandleTD.shouldShow(-13, spacing: 9))
        precondition(points[1].volume == 4.25 && points[2].volume == nil)
        precondition(binance[0].volume == 18.5 && binance[1].volume == nil)

        var pinchViewport = CandleViewport(count: 100)
        let anchoredSlot = pinchViewport.slot(at: 0.45)
        pinchViewport.zoom(by: 0.8, around: 0.45, to: 0.61)
        precondition(abs(pinchViewport.slot(at: 0.61) - anchoredSlot) < 0.000001)
        // A refresh can render an older chart with one fewer bar than the shared viewport.
        for count in [84, 97] {
            let shared = CandleViewport(count: count + 1, trailingFraction: CandleViewport.desktopPadding)
            precondition(shared.visible.contains(count))
            let snapshot = shared.fitted(to: count)
            precondition(snapshot.visible.last == count - 1 && snapshot.followsLatest)
            precondition(snapshot.index(at: shared.position(Double(count))) == count - 1)
            precondition(shared.count == count + 1)
            var scrolled = shared
            scrolled.pan(by: 0.3)
            precondition(scrolled.fitted(to: count).first == scrolled.first)
            precondition(scrolled.fitted(to: 1).visible == 0..<1)
            precondition(shared.fitted(to: 0).visible.isEmpty)
            precondition(snapshot.fitted(to: count + 1).visible == shared.visible)
        }
        let desktop = CandleViewport(count: 100, trailingFraction: CandleViewport.desktopPadding)
        precondition((1 - desktop.position(99)) * 517 >= 76)
        var phoneViewport = CandleViewport(count: 100, trailingFraction: CandleViewport.mobilePadding)
        precondition((1 - phoneViewport.position(99)) * 320 >= 76)
        precondition(phoneViewport.visible.contains(99))
        precondition((0.75...0.77).contains(phoneViewport.position(99)))
        phoneViewport.updateCount(101)
        precondition(phoneViewport.visible.contains(100) && (0.75...0.77).contains(phoneViewport.position(100)))
        phoneViewport.pan(by: 0.5)
        precondition(!phoneViewport.visible.contains(100))
        var viewport = CandleViewport(count: 100)
        precondition(viewport.visible == 36..<100 && viewport.index(at: 1) == 99)
        viewport.pan(by: -1)
        precondition(viewport.visible.contains(99) && viewport.index(at: 1) == nil)
        precondition(viewport.position(99) > 0 && viewport.position(99) <= 0.26)
        precondition(abs(viewport.slot(at: viewport.position(99)) - 99) < 0.000001)
        precondition(viewport.slot(at: 0.75) > 99)
        let latestPosition = viewport.position(99)
        viewport.updateCount(101)
        precondition(abs(viewport.position(100) - latestPosition) < 0.000001)
        let timeline = CandleTimeline(points: points, interval: .init(15 * 60))
        for slot in [-2.75, 0, 0.5, 2, 3.25] {
            precondition(abs(timeline.slot(for: timeline.time(at: slot)) - slot) < 0.000001)
        }
        let line = CandleTrendLine(start: CandleTrendAnchor(time: timeline.time(at: 1), price: 20),
                                   end: CandleTrendAnchor(time: timeline.time(at: 4), price: 27))
        let restored = try JSONDecoder().decode(CandleTrendLine.self, from: JSONEncoder().encode(line))
        precondition(line == restored && timeline.slot(for: restored.end.time) == 4)

        var history = CandleViewport(count: 100, trailingFraction: 0.12)
        history.pan(by: 0.24)
        precondition(!history.followsLatest)
        let timeIndex = 61.0
        let beforeRollover = history.position(timeIndex)
        history.updateCount(100, historicalShift: -1)
        precondition(abs(history.position(timeIndex - 1) - beforeRollover) < 0.000001)

        viewport = CandleViewport(count: 100)
        let anchor = viewport.index(at: 0.25)
        viewport.zoom(by: 0.5, around: 0.25)
        precondition(viewport.span == 32 && viewport.index(at: 0.25) == anchor)
        viewport.pan(by: 100)
        precondition(viewport.visible == 0..<32)
        viewport.updateCount(101)
        precondition(viewport.visible == 0..<32)
        viewport.zoom(by: 0.001, around: 0.5)
        precondition(viewport.span == 8)
        viewport.zoom(by: 100, around: 0.5)
        precondition(viewport.visible == 0..<101)
        let short = CandleViewport(count: 1)
        precondition(short.visible == 0..<1 && short.index(at: 1) == 0)

        let plotSize = CGSize(width: 640, height: 360)
        let upper = CandleMousePosition(point: CGPoint(x: 101, y: 60), plotSize: plotSize)!
        let lower = CandleMousePosition(point: CGPoint(x: 108, y: 225), plotSize: plotSize)!
        let recent = CandleViewport(count: 100)
        precondition(recent.index(at: upper.x) == recent.index(at: lower.x))
        precondition(upper.x * plotSize.width == 101 && lower.x * plotSize.width == 108)
        precondition(upper.y * plotSize.height == 60 && lower.y * plotSize.height == 225)
        let future = CandleMousePosition(point: CGPoint(x: 600, y: 180), plotSize: plotSize)!
        var panned = recent
        panned.pan(by: -1)
        precondition(panned.index(at: future.x) == nil && future.x == 0.9375)
        precondition(CandleMousePosition(point: CGPoint(x: 655, y: 180), plotSize: plotSize) == nil)
        precondition(CandleMousePosition(point: CGPoint(x: 100, y: 361), plotSize: plotSize) == nil)
        print("Completed OHLCV, multiple indicators, hover, moving averages, Bollinger Bands, MACD, anchored zoom, future space and trend-line coordinates passed")
    }
}
