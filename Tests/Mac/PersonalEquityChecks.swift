import Foundation

struct PersonalEquityChecks {
    static func main() throws {
        let id = "stock:NASDAQ:XMAX"
        precondition(PersonalEquities.ticker(id) == "XMAX")
        precondition(PersonalEquities.ticker("stock:NYSE:BRK-B") == "BRK.B")
        for other in ["stock:HKEX:0700", "bn:XMAXUSDT", "hl:XMAX", "stock:NASDAQ:XMAX?bad"] {
            precondition(PersonalEquities.ticker(other) == nil)
        }
        let bars = Data("""
        {"bars":{"XMAX":[
          {"t":"2026-07-06T04:00:00Z","o":4,"h":7,"l":3,"c":5,"v":154},
          {"t":"2026-01-05T05:00:00Z","o":3,"h":5,"l":3,"c":4,"v":11},
          {"t":"2026-03-02T05:00:00Z","o":7,"h":5,"l":3,"c":4,"v":11}
        ]}}
        """.utf8)
        let now = try Date("2026-12-13T13:00:00Z", strategy: .iso8601)
        let daily = try PersonalEquities.decodeBars(bars, ticker: "XMAX", range: .day, now: now)
        let weekly = try PersonalEquities.decodeBars(bars, ticker: "XMAX", range: .week, now: now)
        let other = try PersonalEquities.decodeBars(bars, ticker: "Y", range: .hour, now: now)
        precondition(other.isEmpty && daily.count == 2 && daily.last?.volume == 154)
        precondition(daily[0].time.ISO8601Format() == "2026-01-05T21:00:00Z")
        precondition(daily[1].time.ISO8601Format() == "2026-07-06T20:00:00Z")
        precondition(weekly[1].time.ISO8601Format() == "2026-07-10T20:00:00Z")
        let example = """
        {"XMAX":{"latestTrade":{"x":"V","t":"2026-12-11T20:57:00.123456789Z","p":5},
        "prevDailyBar":{"t":"2026-12-10T05:00:00Z","c":4}}}
        """
        let quotes = try PersonalEquities.decodeSnapshots(Data(example.utf8), ids: [id], now: now)
        let wrongVenue = try PersonalEquities.decodeSnapshots(Data(example.replacingOccurrences(of: "\"V\"", with: "\"X\"").utf8), ids: [id], now: now)
        precondition(quotes.first?.change == 25 && quotes.first?.marketState == "closed" && wrongVenue.isEmpty)
        print("Native US equity symbol, quote, OHLCV, DST, session and isolation checks passed")
    }
}
