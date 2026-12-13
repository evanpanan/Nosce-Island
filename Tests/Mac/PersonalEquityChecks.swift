import Foundation

struct PersonalEquityChecks {
    static func main() throws {
        let id = "stock:NASDAQ:AAPL"
        precondition(PersonalEquities.ticker(id) == "AAPL")
        precondition(PersonalEquities.ticker("stock:NYSE:BRK-B") == "BRK.B")
        for other in ["stock:HKEX:0700", "bn:AAPLUSDT", "hl:AAPL", "stock:NASDAQ:AAPL?bad"] {
            precondition(PersonalEquities.ticker(other) == nil)
        }
        let bars = Data("""
        {"bars":{"AAPL":[
          {"t":"2026-07-06T04:00:00Z","o":4,"h":7,"l":3,"c":5,"v":154},
          {"t":"2026-01-05T05:00:00Z","o":3,"h":5,"l":3,"c":4,"v":11},
          {"t":"2026-03-02T05:00:00Z","o":7,"h":5,"l":3,"c":4,"v":11}
        ]}}
        """.utf8)
        let now = try Date("2026-12-13T13:00:00Z", strategy: .iso8601)
        let daily = try PersonalEquities.decodeBars(bars, ticker: "AAPL", range: .day, now: now)
        let weekly = try PersonalEquities.decodeBars(bars, ticker: "AAPL", range: .week, now: now)
        let other = try PersonalEquities.decodeBars(bars, ticker: "Y", range: .hour, now: now)
        precondition(other.isEmpty && daily.count == 2 && daily.last?.volume == 154)
        precondition(daily[0].time.ISO8601Format() == "2026-01-05T21:00:00Z")
        precondition(daily[1].time.ISO8601Format() == "2026-07-06T20:00:00Z")
        precondition(weekly[1].time.ISO8601Format() == "2026-07-10T20:00:00Z")
        let example = """
        {"AAPL":{"latestTrade":{"x":"V","t":"2026-12-11T20:57:00.123456789Z","p":5},
        "prevDailyBar":{"t":"2026-12-10T05:00:00Z","c":4}}}
        """
        let quotes = try PersonalEquities.decodeSnapshots(Data(example.utf8), ids: [id], now: now)
        let wrongVenue = try PersonalEquities.decodeSnapshots(Data(example.replacingOccurrences(of: "\"V\"", with: "\"X\"").utf8), ids: [id], now: now)
        precondition(quotes.first?.change == 25 && quotes.first?.marketState == "closed" && wrongVenue.isEmpty)
        try checkYahoo()
        print("Native US equity symbol, quote, OHLCV, DST, session and isolation checks passed")
    }

    private static func checkYahoo() throws {
        let stock = YahooEquities("stock:NASDAQ:AAPL")!
        precondition(YahooEquities("stock:NYSE:BRK.B")?.ticker == "BRK-B")
        precondition(YahooEquities("stock:HKEX:00700")?.ticker == "0700.HK")
        precondition(YahooEquities("hl:AAPL") == nil && YahooEquities("stock:NASDAQ:AAPL?bad") == nil)
        let fixture = """
        {"chart":{"result":[{"meta":{"symbol":"AAPL","currency":"USD","exchangeTimezoneName":"America/New_York",
        "regularMarketTime":1797022800,"regularMarketPrice":6.69,"regularMarketChangePercent":4.044,
        "currentTradingPeriod":{"regular":{"start":1796999400,"end":1797022800}}},
        "timestamp":[1796999400,1797003000,1797006600,1797013800,1797022800],
        "indicators":{"quote":[{"open":[6.46,6.48,null,6.52,6.69],"high":[6.55,6.60,null,6.65,6.69],
        "low":[6.37,6.44,null,6.50,6.69],"close":[6.48,6.52,null,6.63,6.69],"volume":[200,110,null,70,0]}]}}]}}
        """
        let data = Data(fixture.utf8)
        let chart = try stock.decode(data)
        let now = Date(timeIntervalSince1970: 1797023100)
        let snapshot = stock.quote(chart, now: now)!
        precondition(snapshot.price == 6.69 && snapshot.marketState == "closed" && snapshot.stockProvider == "yahoo")
        let roundTrip = try JSONDecoder().decode(IslandQuote.self, from: JSONEncoder().encode(snapshot))
        precondition(roundTrip.price == snapshot.price && roundTrip.source == snapshot.source)
        let bars = stock.points(chart, range: .fourHours, now: now)
        precondition(bars.count == 2 && bars[0].volume == 310 && bars[0].candle?.low == 6.37)
        precondition(bars[1].volume == 70 && bars[1].close == 6.69 && bars[1].time == snapshot.updatedAt)
        // A regular refresh should replace the overlapping bar while retaining
        // earlier sessions, even after more than 512 four-hour bars.
        let history = (0...600).map { offset in
            MarketTrendPoint(time: now.addingTimeInterval(Double(offset - 600) * 14400),
                             close: "10", open: "10", high: "10", low: "10", volume: "1")!
        }
        let changed = MarketTrendPoint(time: now, close: "11", open: "10", high: "11", low: "10", volume: "2")!
        let refreshed = YahooEquities.refreshFourHours(history, with: [changed])
        precondition(refreshed.count == history.count && refreshed.first == history.first && refreshed.last == changed)
        precondition(YahooEquities.refreshFourHours(history, with: [history[40]]).isEmpty)
        let other = YahooEquities("stock:NASDAQ:MSFT")!
        precondition((try? other.decode(data)) == nil)
        precondition(stock.quote(chart, now: now.addingTimeInterval(-400)) == nil)
        let listings = USStockDirectory(tsv: "")
        precondition(listings.matches(catalog: [], market: "HK", query: "700.hk").first?.id == "stock:HKEX:0700")
        print("Yahoo session, quote, market isolation, aggregation, missing candles and auction checks passed")
    }
}
