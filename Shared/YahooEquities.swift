import Foundation

/// Public chart responses are fetched on the device. No account, cookies or app-server credentials.
struct YahooEquities {
    static let source = "Yahoo Finance"
    let id: String
    let symbol: String
    let ticker: String
    let hongKong: Bool
    var currency: String { hongKong ? "HKD" : "USD" }
    var zone: String { hongKong ? "Asia/Hong_Kong" : "America/New_York" }

    static func hkCode(_ query: String) -> String? {
        var code = query.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if code.hasSuffix(".HK") { code.removeLast(3) }
        guard (1...5).contains(code.count), code.utf8.allSatisfy({ (48...57).contains($0) }),
              let number = Int(code), number > 0 else { return nil }
        return String(format: "%04d", number)
    }

    init?(_ id: String) {
        guard let symbol = id.split(separator: ":").last.map(String.init) else { return nil }
        self.id = id
        self.symbol = symbol
        hongKong = id.hasPrefix("stock:HKEX:")
        if hongKong {
            guard id == "stock:HKEX:" + symbol, let code = Self.hkCode(symbol), Int(symbol) != nil else { return nil }
            ticker = code + ".HK"
        } else {
            guard PersonalEquities.ticker(id) != nil else { return nil }
            ticker = symbol.replacingOccurrences(of: ".", with: "-")
        }
    }

    struct Chart: Decodable {
        struct Meta: Decodable {
            let symbol, currency, exchangeTimezoneName: String
            let dataGranularity: String?
            let regularMarketTime: Int?
            let regularMarketPrice, regularMarketChangePercent: Double?
            let exchangeDataDelayedBy: Int?
            struct Periods: Decodable {
                struct Period: Decodable { let start, end: Int }
                let regular: Period
            }
            let currentTradingPeriod: Periods?
        }
        struct Indicators: Decodable {
            struct Series: Decodable {
                let open, high, low, close, volume: [Double?]
            }
            let quote: [Series]
        }
        let meta: Meta
        let timestamp: [Int]?
        let indicators: Indicators?
    }
    private struct Response: Decodable {
        struct Envelope: Decodable { let result: [Chart]? }
        let chart: Envelope
    }

    func decode(_ data: Data) throws -> Chart {
        guard let row = try JSONDecoder().decode(Response.self, from: data).chart.result?.first,
              row.meta.symbol == ticker, row.meta.currency == currency, row.meta.exchangeTimezoneName == zone
        else { throw URLError(.cannotParseResponse) }
        return row
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpMaximumConnectionsPerHost = 4
        config.httpShouldSetCookies = false
        config.urlCache = nil
        return URLSession(configuration: config)
    }()

    func fetch(_ range: MarketTrendRange? = nil, refreshing: Bool = false) async throws -> Chart {
        let parameters: String
        switch range {
        case nil: parameters = "interval=1d&range=5d"
        case .quarterHour: parameters = "interval=15m&range=1mo"
        case .hour: parameters = "interval=60m&range=3mo"
        case .fourHours: parameters = "interval=60m&range=" + (refreshing ? "5d" : "2y")
        case .day: parameters = "interval=1d&range=2y"
        case .week: parameters = "interval=1d&range=5y"
        }
        let url = URL(string: "https://query1.finance.yahoo.com/v8/finance/chart/" + ticker + "?" + parameters + "&includePrePost=false")!
        var request = URLRequest(url: url, timeoutInterval: 9)
        request.setValue("NosceIsland/1.0", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await Self.session.data(for: request)
        try Task.checkCancellation()
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return try decode(data)
    }

    static func snapshots(_ ids: [String]) async throws -> [IslandQuote] {
        var output: [IslandQuote] = []
        for start in stride(from: 0, to: ids.count, by: 4) {
            try Task.checkCancellation()
            await withTaskGroup(of: IslandQuote?.self) { group in
                for id in ids[start..<min(start + 4, ids.count)] {
                    group.addTask {
                        guard let stock = YahooEquities(id), let chart = try? await stock.fetch() else { return nil }
                        return stock.quote(chart)
                    }
                }
                for await quote in group { if let quote { output.append(quote) } }
            }
        }
        return output
    }

    func quote(_ chart: Chart, now: Date = Date()) -> IslandQuote? {
        let meta = chart.meta
        guard let price = meta.regularMarketPrice, price.isFinite, price > 0,
              let time = meta.regularMarketTime, time > 0, Double(time) <= now.timeIntervalSince1970 + 5 else { return nil }
        let period = meta.currentTradingPeriod?.regular
        let closed = period.map { now.timeIntervalSince1970 < Double($0.start) || now.timeIntervalSince1970 >= Double($0.end) } ?? false
        var change = meta.regularMarketChangePercent
        if change == nil, meta.dataGranularity == "1d", let values = chart.indicators?.quote.first?.close, values.count >= 2,
           let previous = values[values.count - 2], previous > 0 {
            change = (price / previous - 1) * 100
        }
        return IslandQuote(id: id, symbol: symbol, price: price, change: change, currency: currency,
                           updatedAt: Date(timeIntervalSince1970: Double(time)), receivedAt: now,
                           source: Self.source, basis: "last", delaySeconds: min(1440, max(0, meta.exchangeDataDelayedBy ?? 0)) * 60,
                           marketState: closed ? "closed" : "unknown")
    }

    func history(_ range: MarketTrendRange, existing: [MarketTrendPoint] = []) async throws
        -> (bars: [MarketTrendPoint], quote: IslandQuote?) {
        // The first request covers the full period. Re-fetch only the recent
        // sessions on a regular refresh, never on a symbol or interval change.
        let recent = range == .fourHours && (existing.last?.time.timeIntervalSinceNow ?? -.infinity) > -4 * 86400
        let chart = try await fetch(range, refreshing: recent)
        let snapshot = points(chart, range: range)
        guard recent else { return (snapshot, quote(chart)) }
        return (Self.refreshFourHours(existing, with: snapshot), quote(chart))
    }

    static func refreshFourHours(_ existing: [MarketTrendPoint], with snapshot: [MarketTrendPoint]) -> [MarketTrendPoint] {
        guard let latest = snapshot.last, let last = existing.last, latest.time >= last.time else { return [] }
        var bars = Dictionary(uniqueKeysWithValues: existing.map { ($0.time, $0) })
        for bar in snapshot { bars[bar.time] = bar }
        return Array(bars.values.sorted { $0.time < $1.time }.suffix(MarketTrendRange.fourHours.stockLimit))
    }

    /// Only change the candle containing the trade. Never invent a new session or a volume.
    static func applying(_ quote: IslandQuote, to points: [MarketTrendPoint], range: MarketTrendRange) -> [MarketTrendPoint] {
        guard let last = points.last, let candle = last.candle, quote.source == source,
              last.close != quote.price, last.time >= quote.updatedAt,
              last.time.timeIntervalSince(quote.updatedAt) < range.candleDuration,
              let updated = MarketTrendPoint(time: last.time, close: String(quote.price), open: String(candle.open),
                    high: String(max(candle.high, quote.price)), low: String(min(candle.low, quote.price)),
                    volume: last.volume.map { String($0) }) else { return points }
        return MarketTrendPoint.merging(updated, into: points)
    }

    private struct Bar {
        let open: Double
        var high, low, close, volume: Double
        mutating func append(_ other: Bar) {
            high = max(high, other.high)
            low = min(low, other.low)
            close = other.close
            volume += other.volume
        }
    }

    func points(_ chart: Chart, range: MarketTrendRange, now: Date = Date()) -> [MarketTrendPoint] {
        guard let times = chart.timestamp, let q = chart.indicators?.quote.first else { return [] }
        var calendar = Calendar(identifier: .iso8601)
        calendar.timeZone = TimeZone(identifier: zone)!
        var buckets: [Date: Bar] = [:]
        let count = min(times.count, q.open.count, q.high.count, q.low.count, q.close.count, q.volume.count)
        let intraday = range != .day && range != .week
        var previous = 0
        // Quotes are Float32 in the historical arrays. Keep seven meaningful digits.
        func clean(_ price: Double) -> Double { Double(String(Float(price))) ?? price }
        for i in 0..<count {
            let stamp = times[i]
            guard stamp > previous, Double(stamp) <= now.timeIntervalSince1970,
                  let o = q.open[i], let h = q.high[i], let l = q.low[i], let c = q.close[i], let v = q.volume[i],
                  v >= 0, l > 0, l <= min(o,c), h >= max(o,c) else { continue }
            previous = stamp
            let date = Date(timeIntervalSince1970: Double(stamp))
            let start = calendar.startOfDay(for: date)
            let regular = chart.meta.currentTradingPeriod?.regular
            let close = regular.flatMap { calendar.isDate(date, inSameDayAs: Date(timeIntervalSince1970: Double($0.start))) ? Date(timeIntervalSince1970: Double($0.end)) : nil }
                ?? start.addingTimeInterval(hongKong ? 58200 : 57600)
            let end: Date
            if range == .week {
                guard let monday = calendar.dateInterval(of: .weekOfYear, for: date)?.start,
                      let friday = calendar.date(byAdding: .day, value: 4, to: monday) else { continue }
                end = calendar.isDate(friday, inSameDayAs: date) ? close : friday.addingTimeInterval(hongKong ? 58200 : 57600)
            } else if intraday {
                // The final entry can be a live snapshot, not a new period.
                let open = start.addingTimeInterval(34200)
                guard date >= open, date < close else { continue }
                let bucket = floor(date.timeIntervalSince(open) / range.candleDuration)
                end = min(close, open.addingTimeInterval((bucket + 1) * range.candleDuration))
            } else { end = close }
            let bar = Bar(open: clean(o), high: clean(h), low: clean(l), close: clean(c), volume: v)
            if buckets[end] == nil { buckets[end] = bar }
            else if range == .week || range == .fourHours { buckets[end]?.append(bar) }
        }
        let points: [MarketTrendPoint] = buckets.keys.sorted().suffix(range.stockLimit).compactMap { end in
            guard let bar = buckets[end] else { return nil }
            return MarketTrendPoint(time: end, close: String(bar.close), open: String(bar.open),
                                    high: String(bar.high), low: String(bar.low), volume: String(bar.volume))
        }
        guard let latest = quote(chart, now: now) else { return points }
        return Self.applying(latest, to: points, range: range)
    }
}
