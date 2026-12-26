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
    // Four-hour equities typically have two bars per trading day.
    var stockLimit: Int { self == .fourHours ? 1024 : 512 }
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

struct MarketTrendPoint: Identifiable, Equatable {
    struct Candle: Equatable {
        let open: Double
        let high: Double
        let low: Double
    }

    var id: Date { time }
    let time: Date
    let close: Double
    let candle: Candle?
    let volume: Double?

    /// Exchanges use the scheduled close time as the stable ID of the current candle.
    func isOpen(at date: Date = Date()) -> Bool { time > date }

    func closeCountdown(at date: Date) -> String? {
        let remaining = time.timeIntervalSince(date)
        guard remaining > 0 else { return nil }
        let seconds = Int(remaining.rounded(.up))
        let clock = String(format: "%02d:%02d", seconds / 60 % 60, seconds % 60)
        return seconds >= 3600 ? String(format: "%02d:", seconds / 3600) + clock : clock
    }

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

    // Preserve candles received while a slower history request was in flight.
    static func backfilling(_ snapshot: [Self], preserving live: [Self]) -> [Self] {
        // Both inputs are sorted by close time. Copy each candle at most once.
        guard !snapshot.isEmpty else { return live }
        guard !live.isEmpty else { return snapshot }
        var result: [Self] = []
        result.reserveCapacity(max(snapshot.count, live.count))
        var index = 0
        for point in live {
            while index < snapshot.count && snapshot[index].time < point.time {
                result.append(snapshot[index])
                index += 1
            }
            if index < snapshot.count && snapshot[index].time == point.time { index += 1 }
            result.append(point)
        }
        result.append(contentsOf: snapshot[index...])
        return result
    }

    static func merging(_ point: Self, into history: [Self]) -> [Self] {
        if let last = history.last {
            if point == last { return history }
            if point.time > last.time { return history + [point] }
            if point.time == last.time {
                var updated = history
                updated[updated.count - 1] = point
                return updated
            }
        }
        var updated = history
        let index = updated.firstIndex { $0.time >= point.time } ?? updated.endIndex
        if index < updated.count, updated[index].time == point.time {
            updated[index] = point
        } else {
            updated.insert(point, at: index)
        }
        return updated
    }
}

enum IslandMarkets {
    static func read<T: Decodable>(_ path: String, params: [String:String] = [:], as: T.Type) async throws -> T {
        var components = URLComponents(string: "https://island.nosce.xyz/api/public/" + path)!
        if !params.isEmpty {
            components.queryItems = params.keys.sorted().map { URLQueryItem(name: $0, value: params[$0]) }
        }
        guard let url = components.url else { throw URLError(.badURL) }
        let request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return try JSONDecoder().decode(T.self, from: data)
    }

    struct Snapshot: Decodable {
        let market, symbol, interval: String
        let bars: [[Double]]
    }
    struct Ticker: Decodable {
        let price, previous, ts: Double
    }
    struct Statistics: Decodable {
        let market, symbol, interval: String
        let funding: Double?
        let sampledAt: Double
        let oi: [[Double]]
    }
    static func parameters(_ id: String, _ range: MarketTrendRange) -> [String:String] {
        let okx = id.hasPrefix("okx:")
        return ["market": okx ? "okx" : id.hasPrefix("hl:") ? "crypto" : "bn",
                "symbol": String(id.dropFirst(okx ? 4 : 3)), "interval": range.rawValue]
    }
}

@MainActor enum MarketTrendHistory {
    private struct HyperliquidCandle: Decodable {
        let s: String
        let i: String?
        let T: Int64
        let c: String
        let o: String?
        let h: String?
        let l: String?
        let v: String?

        var point: MarketTrendPoint? {
            MarketTrendPoint(time: Date(timeIntervalSince1970: Double(T) / 1_000),
                             close: c, open: o, high: h, low: l, volume: v)
        }
    }

    #if os(macOS) || os(iOS)
    private struct HyperliquidMessage: Decodable {
        let channel: String
        let candles: [HyperliquidCandle]

        init(from decoder: Decoder) throws {
            enum Keys: String, CodingKey { case channel, data }
            let fields = try decoder.container(keyedBy: Keys.self)
            channel = try fields.decode(String.self, forKey: .channel)
            if channel != "candle" { candles = [] }
            else if let batch = try? fields.decode([HyperliquidCandle].self, forKey: .data) { candles = batch }
            else { candles = [try fields.decode(HyperliquidCandle.self, forKey: .data)] }
        }
    }

    private struct BinanceMessage: Decodable {
        let data: Event

        struct Event: Decodable {
            let e: String
            let k: HyperliquidCandle
        }
    }
    #endif

    static func source(for id: String) -> String? {
        if id.hasPrefix("okx:") { return id.hasSuffix("-SWAP") ? "OKX Swap" : "OKX Spot" }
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

    static let pageSize: Int64 = 300

    static func load(_ id: String, range: MarketTrendRange, includeOpen: Bool = false,
                     after lastClose: Date? = nil, before firstClose: Date? = nil) async throws -> [MarketTrendPoint] {
        guard source(for: id) != nil else { return [] }
        let instrument = String(id.dropFirst(3))
        let interval = Int64(range.candleDuration * 1_000)
        // Both feeds query by opening time but chart points store inclusive closing times.
        let to = firstClose.map { Int64(($0.timeIntervalSince1970 * 1_000).rounded()) - interval }
            ?? Int64(Date().timeIntervalSince1970 * 1_000)
        let start = to - pageSize * interval + 1
        let from = lastClose.map { max(start, Int64($0.timeIntervalSince1970 * 1_000) - 2 * interval) } ?? start
        let latestAllowedClose = includeOpen && firstClose == nil ? to + interval : to
        guard from <= latestAllowedClose else { return [] }
        var points: [Int64: MarketTrendPoint] = [:]

        func append(_ time: Int64, close: String, open: String?, high: String?, low: String?, volume: String? = nil) {
            guard (from...latestAllowedClose).contains(time),
                  let point = MarketTrendPoint(time: Date(timeIntervalSince1970: Double(time) / 1_000),
                                               close: close, open: open, high: high, low: low, volume: volume)
            else { return }
            if let existing = points[time] {
                if existing.candle != nil && point.candle == nil { return }
                if (existing.candle != nil) == (point.candle != nil), existing.volume != nil, point.volume == nil { return }
            }
            points[time] = point
        }

        if id.hasPrefix("okx:") {
            var params = IslandMarkets.parameters(id, range)
            if firstClose != nil { params["before"] = String(to + 1) }
            let page = try await IslandMarkets.read("candles", params: params, as: IslandMarkets.Snapshot.self)
            guard page.market == "okx", page.symbol == params["symbol"], page.interval == range.interval else {
                throw URLError(.cannotParseResponse)
            }
            for row in page.bars where row.count == 6 && row[0] > 0 && row[0] <= Double(to) {
                append(Int64(row[0]) + interval - 1, close: String(row[4]), open: String(row[1]),
                       high: String(row[2]), low: String(row[3]), volume: String(row[5]))
            }
        } else if id.hasPrefix("hl:") {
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

    #if os(macOS) || os(iOS)
    static func streamPoints(_ data: Data, id: String, range: MarketTrendRange, now: Date = Date()) throws -> [MarketTrendPoint] {
        let instrument = String(id.dropFirst(3))
        let candles: [HyperliquidCandle]
        if id.hasPrefix("hl:") {
            candles = try JSONDecoder().decode(HyperliquidMessage.self, from: data).candles
        } else if id.hasPrefix("bn:") {
            let message = try JSONDecoder().decode(BinanceMessage.self, from: data)
            candles = message.data.e == "kline" ? [message.data.k] : []
        } else {
            return []
        }
        return candles.compactMap { candle in
            guard candle.s == instrument, candle.i == range.interval,
                  let point = candle.point, point.candle != nil,
                  point.time >= now.addingTimeInterval(-range.duration),
                  point.time <= now.addingTimeInterval(range.candleDuration)
            else { return nil }
            return point
        }
    }

    static func stream(_ id: String, range: MarketTrendRange, accept: (MarketTrendPoint) -> Void) async throws {
        let instrument = String(id.dropFirst(3))
        let hyperliquid = id.hasPrefix("hl:")
        var endpoint = URLComponents()
        endpoint.scheme = "wss"
        if hyperliquid {
            endpoint.host = "api.hyperliquid.xyz"
            endpoint.path = "/ws"
        } else if id.hasPrefix("bn:") {
            endpoint.host = "fstream.binance.com"
            endpoint.path = "/market/stream"
            endpoint.queryItems = [URLQueryItem(name: "streams", value: instrument.lowercased() + "@kline_" + range.interval)]
        } else {
            return
        }
        guard let url = endpoint.url else { throw URLError(.badURL) }
        let socket = URLSession.shared.webSocketTask(with: url)
        socket.resume()
        try await withTaskCancellationHandler(operation: {
            defer { socket.cancel(with: .goingAway, reason: nil) }
            if hyperliquid {
                let subscription = ["type": "candle", "coin": instrument, "interval": range.interval]
                let body = try JSONSerialization.data(withJSONObject: ["method": "subscribe", "subscription": subscription])
                try await socket.send(.string(String(decoding: body, as: UTF8.self)))
            }
            var lastFrame = Date()
            let heartbeat = Task { @MainActor in
                do {
                    while !Task.isCancelled {
                        try await Task.sleep(for: .seconds(20))
                        if Date().timeIntervalSince(lastFrame) > 60 {
                            socket.cancel(with: .goingAway, reason: nil)
                            return
                        }
                        if hyperliquid { try await socket.send(.string("{\"method\":\"ping\"}")) }
                    }
                } catch {
                    if !Task.isCancelled { socket.cancel(with: .goingAway, reason: nil) }
                }
            }
            defer { heartbeat.cancel() }
            while !Task.isCancelled {
                let frame = try await socket.receive()
                try Task.checkCancellation()
                lastFrame = Date()
                let data: Data
                switch frame {
                case .data(let bytes): data = bytes
                case .string(let string): data = Data(string.utf8)
                @unknown default: continue
                }
                if let updates = try? streamPoints(data, id: id, range: range) {
                    for point in updates { accept(point) }
                }
            }
        }, onCancel: { socket.cancel(with: .goingAway, reason: nil) })
    }
    #endif
}
