import Foundation
import Security

/// This device talks only to the Alpaca market-data host. No orders or Island server.
enum PersonalEquities {
    static let preference = "island.personalIEX"
    static let source = "Alpaca · IEX"
    #if os(macOS)
    // Older Mac installations can still have the retired IEX preference set.
    static let enabled = false
    #else
    static var enabled: Bool { UserDefaults.standard.bool(forKey: preference) }
    #endif
    enum Failure: Error { case authentication, unavailable, storage }
    struct Keys: Codable {
        let id: String
        let secret: String
        var valid: Bool {
            [id, secret].allSatisfy { value in
                (1...256).contains(value.utf8.count) && value.utf8.allSatisfy { (33...126).contains($0) }
            }
        }
    }

    private static var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: (Bundle.main.bundleIdentifier ?? "NosceIsland") + ".marketdata",
         kSecAttrAccount as String: "alpaca.iex"]
    }

    static func save(_ keys: Keys?) throws {
        if let keys {
            guard keys.valid else { throw Failure.authentication }
            let value: [String: Any] = [kSecValueData as String: try JSONEncoder().encode(keys),
                                         kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
            var status = SecItemUpdate(query as CFDictionary, value as CFDictionary)
            if status == errSecItemNotFound {
                status = SecItemAdd(query.merging(value) { _, new in new } as CFDictionary, nil)
            }
            guard status == errSecSuccess else { throw Failure.storage }
        } else {
            let status = SecItemDelete(query as CFDictionary)
            guard status == errSecSuccess || status == errSecItemNotFound else { throw Failure.storage }
        }
        UserDefaults.standard.set(keys != nil, forKey: preference)
    }

    private static func credentials() throws -> Keys {
        var search = query
        search[kSecReturnData as String] = true
        var result: CFTypeRef?
        guard enabled, SecItemCopyMatching(search as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { throw Failure.authentication }
        return try JSONDecoder().decode(Keys.self, from: data)
    }

    private final class NoRedirect: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask,
                        willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                        completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
    }
    private static let session = URLSession(configuration: .ephemeral, delegate: NoRedirect(), delegateQueue: nil)

    private static func get(_ path: String, _ params: [String: String], keys: Keys) async throws -> Data {
        guard keys.valid else { throw Failure.authentication }
        var components = URLComponents(string: "https://data.alpaca.markets/v2/stocks/" + path)!
        components.queryItems = params.merging(["feed": "iex"]) { _, new in new }.map(URLQueryItem.init)
        var request = URLRequest(url: components.url!, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 14)
        request.setValue(keys.id, forHTTPHeaderField: "APCA-API-KEY-ID")
        request.setValue(keys.secret, forHTTPHeaderField: "APCA-API-SECRET-KEY")
        let (data, response) = try await session.data(for: request)
        try Task.checkCancellation()
        let code = (response as? HTTPURLResponse)?.statusCode
        if code == 401 || code == 403 { throw Failure.authentication }
        guard code == 200 else { throw Failure.unavailable }
        return data
    }

    static func ticker(_ id: String) -> String? {
        let parts = id.components(separatedBy: ":")
        guard parts.count == 3, parts[0] == "stock", ["NASDAQ","NYSE"].contains(parts[1]),
              parts[2].range(of: #"^[A-Z][A-Z0-9.-]{0,15}\z"#, options: .regularExpression) != nil else { return nil }
        return parts[2].replacingOccurrences(of: "-", with: ".")
    }

    private static var ny: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/New_York")!
        return calendar
    }

    private struct Bar: Decodable {
        let t: String
        let o, h, l, c, v: Double
    }
    private struct Bars: Decodable { let bars: [String: [Bar]]? }
    private struct Snapshot: Decodable {
        struct Trade: Decodable { let p: Double; let t, x: String }
        struct Previous: Decodable { let t: String; let c: Double }
        let latestTrade: Trade?
        let prevDailyBar: Previous?
    }

    static func verify(_ keys: Keys) async throws {
        let data = try await get("bars", ["symbols":"AAPL", "timeframe":"1Day", "limit":"2", "sort":"desc",
                                          "start":ISO8601DateFormatter().string(from: Date().addingTimeInterval(-14 * 86400))], keys: keys)
        guard !((try decodeBars(data, ticker: "AAPL", range: .day)).isEmpty) else { throw Failure.unavailable }
    }

    static func snapshots(_ ids: [String]) async throws -> [IslandQuote] {
        let symbols = ids.compactMap(ticker)
        guard !symbols.isEmpty else { return [] }
        let data = try await get("snapshots", ["symbols":symbols.joined(separator: ",")], keys: credentials())
        return try decodeSnapshots(data, ids: ids)
    }

    static func decodeSnapshots(_ data: Data, ids: [String], now: Date = Date()) throws -> [IslandQuote] {
        let rows = try JSONDecoder().decode([String: Snapshot?].self, from: data)
        let calendar = ny
        let weekday = calendar.component(.weekday, from: now)
        let minutes = calendar.component(.hour, from: now) * 60 + calendar.component(.minute, from: now)
        let outsideHours = weekday == 1 || weekday == 7 || minutes < 570 || minutes >= 960
        return ids.compactMap { id in
            guard let symbol = ticker(id), let row = rows[symbol] ?? nil, let trade = row.latestTrade,
                  trade.x == "V", trade.p > 0, trade.p.isFinite, let date = timestamp(trade.t),
                  date <= now.addingTimeInterval(5), date.timeIntervalSince1970 > 0 else { return nil }
            var change: Double?
            if let prev = row.prevDailyBar, prev.c > 0, let old = timestamp(prev.t),
               calendar.startOfDay(for: old) < calendar.startOfDay(for: date) {
                change = (trade.p / prev.c - 1) * 100
            }
            return IslandQuote(id: id, symbol: String(id.split(separator: ":").last!), price: trade.p,
                               change: change, currency: "USD", updatedAt: date, receivedAt: now, source: source,
                               basis: "last", delaySeconds: 0, marketState: outsideHours ? "closed" : "unknown")
        }
    }

    private static func timestamp(_ raw: String) -> Date? {
        (try? Date(raw, strategy: .iso8601)) ?? (try? Date(raw, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true)))
    }

    static func history(_ id: String, range: MarketTrendRange) async throws -> [MarketTrendPoint] {
        guard let symbol = ticker(id) else { throw Failure.unavailable }
        let frame: String
        switch range {
        case .quarterHour: frame = "15Min"
        case .hour: frame = "1Hour"
        case .fourHours: frame = "4Hour"
        case .day: frame = "1Day"
        case .week: frame = "1Week"
        }
        let lookback = range == .fourHours ? 730 * 86400 : max(range.duration * 5, 14 * 86400)
        let start = Date().addingTimeInterval(-lookback)
        let data = try await get("bars", ["symbols":symbol, "timeframe":frame, "limit":String(range.stockLimit),
                                          "sort":"desc", "adjustment":"raw",
                                          "start":ISO8601DateFormatter().string(from: start)], keys: credentials())
        return try decodeBars(data, ticker: symbol, range: range)
    }

    static func decodeBars(_ data: Data, ticker: String, range: MarketTrendRange,
                           now: Date = Date()) throws -> [MarketTrendPoint] {
        let response = try JSONDecoder().decode(Bars.self, from: data)
        var history: [Date: MarketTrendPoint] = [:]
        let calendar = ny
        for bar in response.bars?[ticker] ?? [] {
            guard let time = timestamp(bar.t), time <= now, time.timeIntervalSince1970 > 0,
                  bar.v >= 0, bar.v.isFinite else { continue }
            let end: Date
            if range == .day || range == .week {
                // Daily bars are stamped at NY midnight; a week starts on Monday.
                let date = calendar.date(byAdding: .day, value: range == .week ? 4 : 0, to: time)!
                end = calendar.date(bySettingHour: 16, minute: 0, second: 0, of: date)!
            } else {
                end = time.addingTimeInterval(range.candleDuration)
            }
            guard let point = MarketTrendPoint(time: end, close: String(bar.c), open: String(bar.o),
                                               high: String(bar.h), low: String(bar.l), volume: String(bar.v)),
                  point.candle != nil else { continue }
            history[end] = point
        }
        return history.values.sorted { $0.time < $1.time }
    }
}
