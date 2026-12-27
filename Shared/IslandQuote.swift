import Foundation

struct IslandQuote: Codable, Hashable, Identifiable {
    var id: String
    var symbol: String
    var price: Double
    var change: Double?
    var currency: String
    var updatedAt: Date
    var receivedAt: Date
    var source: String
    var basis: String
    var delaySeconds: Int
    var marketState: String
    var stockProvider: String? {
        guard basis == "last", id.hasPrefix("stock:") else { return nil }
        let parts = id.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 3, !symbol.isEmpty, parts[2] == symbol else { return nil }
        let exchange = String(parts[1])
        guard currency == (exchange == "HKEX" ? "HKD" : "USD") else { return nil }
        let listed = ["HKEX", "NASDAQ", "NYSE"].contains(exchange)
        if listed && source == "Yahoo Finance" { return "yahoo" }
        if listed && source == "Twelve Data · " + exchange { return "twelvedata" }
        if listed && source == "Longbridge · " + exchange && delaySeconds == 0 { return "longbridge" }
        if currency == "USD" && source == "Alpaca · IEX" && delaySeconds == 0 { return "alpaca" }
        return nil
    }
    /// A newly enabled delayed feed can have an earlier last trade than the previous feed.
    func supersedes(_ old: IslandQuote) -> Bool {
        if basis == "last" && (source != old.source || delaySeconds != old.delaySeconds) {
            return receivedAt > old.receivedAt
        }
        return updatedAt > old.updatedAt || (updatedAt == old.updatedAt && receivedAt >= old.receivedAt)
    }
    var staleAt: Date {
        let transport = receivedAt.addingTimeInterval(90)
        if marketState == "closed" { return transport }
        return min(transport, updatedAt.addingTimeInterval(Double(delaySeconds + 90)))
    }
    func isStale(at date: Date) -> Bool { date >= staleAt || updatedAt > date.addingTimeInterval(5) }
    var formattedPrice: String {
        if basis == "trade" {
            return price.formatted(.number.precision(.significantDigits(1...8))) + " " + currency
        }
        return currency == "USDT" ? price.formatted(.number.precision(.fractionLength(price < 1 ? 4 : 2))) + " USDT" : price.formatted(.currency(code: currency).precision(.fractionLength(price < 1 ? 4 : 2)))
    }
    /// Tight Dynamic Island price: currency and precision remain available in the expanded view.
    var compactPrice: String {
        let prefix = currency == "USD" ? "$" : currency == "HKD" ? "HK$" : ""
        let unit: Double = price >= 1_000_000_000 ? 1_000_000_000 : price >= 1_000_000 ? 1_000_000 : 1
        let suffix = unit == 1_000_000_000 ? "B" : unit == 1_000_000 ? "M" : ""
        return prefix + String(format: price < 0.0001 ? "%.2g" : price < 1 ? "%.4f" : "%.2f", locale: Locale(identifier: "en_US_POSIX"), price / unit) + suffix
    }
    var formattedChange: String {
        guard let change else { return "—" }
        return String(format: "%+.2f%%", change)
    }
    var delayLabel: String? {
        guard delaySeconds > 0 else { return stockProvider == "yahoo" ? tr("可能延迟", "May be delayed") : nil }
        if delaySeconds % 60 == 0 { return tr("延迟 \(delaySeconds / 60) 分钟", "Delayed \(delaySeconds / 60)m") }
        return tr("延迟 \(delaySeconds) 秒", "Delayed \(delaySeconds)s")
    }
    var statusLabel: String {
        let delay = delayLabel ?? tr("实时源", "Live source")
        return marketState == "closed" ? tr("休市", "Market closed") + " · " + delay : delay
    }
}

enum QuoteHealth: Equatable {
    case current, connecting, reconnecting, outdated, closed

    init(quote: IslandQuote?, at date: Date, reconnecting: Bool = false) {
        if reconnecting { self = .reconnecting }
        else if let quote, quote.isStale(at: date) { self = .outdated }
        else if quote?.marketState == "closed" { self = .closed }
        else { self = quote == nil ? .connecting : .current }
    }

    var label: String {
        switch self {
        case .current: return tr("正常更新", "Updating")
        case .connecting: return tr("正在连接", "Connecting")
        case .reconnecting: return tr("正在重连", "Reconnecting")
        case .outdated: return tr("数据暂未更新", "Quote not updated")
        case .closed: return tr("休市", "Market closed")
        }
    }
}

extension IslandQuote {

    /// Only live, directional 24h changes belong to the breadth comparison.
    func breadthDirection(at date: Date) -> Bool? {
        guard basis != "last", QuoteHealth(quote: self, at: date) == .current,
              let change, change.isFinite, change != 0 else { return nil }
        return change > 0
    }

    var changeWithPeriod: String {
        guard change != nil else { return "—" }
        let period = basis == "last" ? tr("日涨跌", "Day") : "24h"
        return period + " " + formattedChange
    }

    var basisLabel: String {
        basis == "mark" ? tr("合约标记价", "Perp mark price") : tr("最新成交价", "Last trade price")
    }

    var lastReceivedLabel: String {
        let today = Calendar.current.isDateInToday(receivedAt)
        let date = receivedAt.formatted(date: today ? .omitted : .abbreviated, time: .standard)
        return tr("收到 ", "Received ") + date
    }
}

extension IslandQuote {
    private enum CodingKeys: String, CodingKey {
        case id, symbol, price, change, currency, updatedAt, receivedAt, source, basis, delaySeconds, marketState
        case legacySynthetic = "demo"
    }
    private static func parseDate(_ string: String) throws -> Date {
        let formatter = ISO8601DateFormatter()
        if let date = formatter.date(from: string) { return date }
        formatter.formatOptions.insert(.withFractionalSeconds)
        if let date = formatter.date(from: string) { return date }
        throw DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "Invalid ISO-8601 quote time"))
    }
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        guard try values.decodeIfPresent(Bool.self, forKey: .legacySynthetic) != true else {
            throw DecodingError.dataCorruptedError(forKey: .legacySynthetic, in: values, debugDescription: "Synthetic quote rejected")
        }
        id = try values.decode(String.self, forKey: .id)
        symbol = try values.decode(String.self, forKey: .symbol)
        price = try values.decode(Double.self, forKey: .price)
        change = try values.decodeIfPresent(Double.self, forKey: .change)
        currency = try values.decode(String.self, forKey: .currency)
        updatedAt = try Self.parseDate(values.decode(String.self, forKey: .updatedAt))
        receivedAt = try Self.parseDate(values.decode(String.self, forKey: .receivedAt))
        source = try values.decode(String.self, forKey: .source)
        basis = try values.decode(String.self, forKey: .basis)
        delaySeconds = try values.decode(Int.self, forKey: .delaySeconds)
        marketState = try values.decode(String.self, forKey: .marketState)
        guard price.isFinite, price > 0, change.map({ $0.isFinite }) ?? true,
              ["USD", "HKD", "USDT"].contains(currency), ["mark", "last", "trade"].contains(basis),
              ["open", "closed", "unknown"].contains(marketState), (0...86400).contains(delaySeconds),
              (id.hasPrefix("hl:") && source == "Hyperliquid" && basis == "mark" && currency == "USD") ||
              (id.hasPrefix("okx:") && source == (id.hasSuffix("-SWAP") ? "OKX Swap" : "OKX Spot") && basis == "trade" && currency == "USDT") ||
              stockProvider != nil ||
              (id.hasPrefix("bn:") && source == "Binance Futures" && basis == "mark") else {
            throw DecodingError.dataCorruptedError(forKey: .price, in: values, debugDescription: "Invalid market quote")
        }
    }
    func encode(to encoder: Encoder) throws {
        var values = encoder.container(keyedBy: CodingKeys.self)
        try values.encode(id, forKey: .id); try values.encode(symbol, forKey: .symbol)
        try values.encode(price, forKey: .price); try values.encodeIfPresent(change, forKey: .change)
        try values.encode(currency, forKey: .currency)
        let formatter = ISO8601DateFormatter()
        try values.encode(formatter.string(from: updatedAt), forKey: .updatedAt)
        try values.encode(formatter.string(from: receivedAt), forKey: .receivedAt)
        try values.encode(source, forKey: .source); try values.encode(basis, forKey: .basis)
        try values.encode(delaySeconds, forKey: .delaySeconds); try values.encode(marketState, forKey: .marketState)
    }
}

/// Market direction and the user's color convention are independent of quote freshness.
/// A stale quote keeps its direction color; warning icons and timestamps communicate age.
enum QuotePriceTone: Equatable { case green, red, neutral }

extension IslandQuote {
    static func priceTone(change: Double?, redUp: Bool) -> QuotePriceTone {
        guard let change, change.isFinite, change != 0 else { return .neutral }
        return (change > 0) != redUp ? .green : .red
    }
    func priceTone(redUp: Bool) -> QuotePriceTone { Self.priceTone(change: change, redUp: redUp) }

    func livePriceChange(from previous: IslandQuote?, lastMovement: Double?) -> Double? {
        guard let previous, previous.id == id, previous.source == source,
              previous.currency == currency, previous.basis == basis, previous.delaySeconds == delaySeconds,
              previous.updatedAt <= updatedAt, !previous.isStale(at: receivedAt) else { return nil }
        // Identical ticks and enriched snapshots carry the last meaningful price direction.
        return price == previous.price ? lastMovement : price - previous.price
    }
}

/// Keep both routes on the same USD-M instrument and price basis. A failing route
/// gets a short break, but remains available immediately if the other route fails.
actor BinanceSnapshots {
    static let shared = BinanceSnapshots()
    private var preferRelayUntil = ContinuousClock.now

    func read(_ path: String, session: URLSession = .shared) async throws -> Data {
        guard let direct = URL(string: "https://fapi.binance.com" + path),
              direct.host == "fapi.binance.com", path.hasPrefix("/fapi/v1/"),
              let components = URLComponents(url: direct, resolvingAgainstBaseURL: false),
              ["exchangeInfo", "premiumIndex", "klines", "markPriceKlines"].contains(direct.lastPathComponent)
        else { throw URLError(.badURL) }
        let feed = direct.lastPathComponent
        let query = components.queryItems ?? []
        var relay = URLComponents(string: "https://island.nosce.xyz/api/public/binance")!
        relay.queryItems = [URLQueryItem(name: "feed", value: feed)] + query
        guard let backup = relay.url else { throw URLError(.badURL) }
        let urls = ContinuousClock.now < preferRelayUntil ? [backup, direct] : [direct, backup]
        for url in urls {
            try Task.checkCancellation()
            do {
                let request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData,
                                         timeoutInterval: url == direct ? 4 : 7)
                let (data, response) = try await session.data(for: request)
                guard (response as? HTTPURLResponse)?.statusCode == 200,
                      data.count <= 4_194_304 else { throw URLError(.badServerResponse) }
                switch feed {
                case "premiumIndex":
                    let mark = try JSONDecoder().decode(Mark.self, from: data)
                    guard mark.symbol == query.first(where: { $0.name == "symbol" })?.value,
                          let price = Double(mark.markPrice), price.isFinite, price > 0,
                          (-5..<90).contains(Date().timeIntervalSince1970 - mark.time / 1000)
                    else { throw URLError(.cannotParseResponse) }
                case "exchangeInfo":
                    let listing = try JSONSerialization.jsonObject(with: data) as? [String:Any]
                    guard let rows = listing?["symbols"] as? [[String:Any]], !rows.isEmpty
                    else { throw URLError(.cannotParseResponse) }
                default:
                    guard let rows = try JSONSerialization.jsonObject(with: data) as? [[Any]],
                          rows.isEmpty || (rows.first?.count ?? 0) >= 7 else { throw URLError(.cannotParseResponse) }
                }
                if url == direct { preferRelayUntil = .now }
                return data
            } catch {
                try Task.checkCancellation()
                if url == direct { preferRelayUntil = .now.advanced(by: .seconds(60)) }
            }
        }
        throw URLError(.resourceUnavailable)
    }

    struct Mark: Decodable {
        let symbol: String
        let markPrice: String
        let time: Double
    }
}
