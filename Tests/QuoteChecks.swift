import Foundation

@main struct QuoteChecks {
    static func main() throws {
        precondition(IslandQuote.priceTone(change: 1, redUp: false) == .green)
        precondition(IslandQuote.priceTone(change: -1, redUp: false) == .red)
        precondition(IslandQuote.priceTone(change: 1, redUp: true) == .red)
        precondition(IslandQuote.priceTone(change: -1, redUp: true) == .green)
        let neutralValues: [Double?] = [nil, 0, Double.nan, Double.infinity]
        for value in neutralValues {
            precondition(IslandQuote.priceTone(change: value, redUp: false) == .neutral)
            precondition(IslandQuote.priceTone(change: value, redUp: true) == .neutral)
        }

        let url = URL(fileURLWithPath: CommandLine.arguments[1])
        let data = try Data(contentsOf: url)
        struct Frame: Decodable { var quotes: [IslandQuote] }
        let frame = try JSONDecoder().decode(Frame.self, from: data)
        precondition(frame.quotes.count == 1)
        let quote = frame.quotes[0]
        precondition(quote.id == "hl:BTC" && quote.currency == "USD" && quote.basis == "mark")
        precondition(quote.staleAt.timeIntervalSince(quote.receivedAt) <= 90)
        var compact = quote
        compact.price = 78382; compact.currency = "USD"
        precondition(compact.compactPrice == "$78382.00")
        compact.price = 92.94; compact.currency = "USDT"
        precondition(compact.compactPrice == "92.94")
        compact.price = 1250000; compact.currency = "USD"
        precondition(compact.compactPrice == "$1.25M")
        compact.price = 0.00000001
        precondition(compact.compactPrice != "$0.0000")
        let receipt = Date(timeIntervalSince1970: 1700000000)
        compact.receivedAt = receipt; compact.updatedAt = receipt
        compact.delaySeconds = 0; compact.marketState = "open"
        precondition(!compact.isStale(at: receipt.addingTimeInterval(1)))
        precondition(compact.isStale(at: receipt.addingTimeInterval(90)))

        precondition(QuoteHealth(quote: nil, at: receipt) == .connecting)
        precondition(QuoteHealth(quote: compact, at: receipt) == .current)
        precondition(QuoteHealth(quote: compact, at: receipt, reconnecting: true) == .reconnecting)
        precondition(QuoteHealth(quote: compact, at: receipt.addingTimeInterval(90), reconnecting: true) == .reconnecting)
        precondition(QuoteHealth(quote: compact, at: receipt.addingTimeInterval(90)) == .outdated)
        var closed = compact
        closed.marketState = "closed"
        precondition(QuoteHealth(quote: closed, at: receipt) == .closed)
        precondition(QuoteHealth(quote: closed, at: receipt, reconnecting: true) == .reconnecting)
        precondition(QuoteHealth(quote: closed, at: receipt.addingTimeInterval(90)) == .outdated)
        compact.change = 1.25
        precondition(compact.changeWithPeriod == "24h +1.25%")

        precondition(compact.breadthDirection(at: receipt) == true)
        precondition(compact.breadthDirection(at: receipt.addingTimeInterval(90)) == nil)
        var candidate = compact
        candidate.change = -1.5
        precondition(candidate.breadthDirection(at: receipt) == false)
        candidate.basis = "last"
        precondition(candidate.breadthDirection(at: receipt) == nil)
        candidate.basis = "mark"
        candidate.marketState = "closed"
        precondition(candidate.breadthDirection(at: receipt) == nil)
        candidate.marketState = "open"
        for value in neutralValues {
            candidate.change = value
            precondition(candidate.breadthDirection(at: receipt) == nil)
        }

        compact.price = 120
        var next = compact
        next.price -= 10
        next.updatedAt = compact.updatedAt.addingTimeInterval(1)
        next.receivedAt = compact.receivedAt.addingTimeInterval(1)
        let liveMove = next.livePriceChange(from: compact, lastMovement: nil)
        precondition(liveMove.map { $0 < 0 } == true)
        precondition(next.priceTone(redUp: false) == .green)
        precondition(IslandQuote.priceTone(change: liveMove, redUp: false) == .red)
        precondition(next.livePriceChange(from: nil, lastMovement: nil) == nil)
        precondition(next.livePriceChange(from: next, lastMovement: liveMove) == liveMove)
        var changedBasis = next
        changedBasis.basis = "last"
        precondition(changedBasis.livePriceChange(from: next, lastMovement: liveMove) == nil)
        next.receivedAt = compact.receivedAt.addingTimeInterval(91)
        precondition(next.livePriceChange(from: compact, lastMovement: liveMove) == nil)

        let roundtrip = try JSONDecoder().decode(IslandQuote.self, from: JSONEncoder().encode(quote))
        precondition(roundtrip == quote)
        var object = try JSONSerialization.jsonObject(with: JSONEncoder().encode(quote)) as! [String: Any]
        object["demo"] = true
        do {
            _ = try JSONDecoder().decode(IslandQuote.self, from: JSONSerialization.data(withJSONObject: object))
            fatalError("Legacy synthetic content must not decode as genuine data")
        } catch is DecodingError { }
        object.removeValue(forKey: "demo")
        var iex = object
        iex["id"] = "stock:NASDAQ:AAPL"; iex["symbol"] = "AAPL"
        iex["source"] = "Alpaca · IEX"; iex["basis"] = "last"
        iex["delaySeconds"] = 0
        let stock = try JSONDecoder().decode(IslandQuote.self, from: JSONSerialization.data(withJSONObject: iex))
        precondition(stock.source == "Alpaca · IEX" && stock.currency == "USD")
        var lb = iex
        lb["source"] = "Longbridge · NASDAQ"
        let owner = try JSONDecoder().decode(IslandQuote.self, from: JSONSerialization.data(withJSONObject: lb))
        precondition(owner.stockProvider == "longbridge")
        lb["source"] = "Longbridge · HKEX"
        let mismatch = try? JSONDecoder().decode(IslandQuote.self, from: JSONSerialization.data(withJSONObject: lb))
        precondition(mismatch == nil)
        iex["currency"] = "HKD"
        do {
            _ = try JSONDecoder().decode(IslandQuote.self, from: JSONSerialization.data(withJSONObject: iex))
            fatalError("IEX must not decode as HK stock data")
        } catch is DecodingError { }
        object["price"] = -1
        do {
            _ = try JSONDecoder().decode(IslandQuote.self, from: JSONSerialization.data(withJSONObject: object))
            fatalError("Nonpositive market quote must be rejected")
        } catch is DecodingError { }
        print("Server/iOS quote contract checks passed")
    }
}
