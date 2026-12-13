import Foundation

@main struct BinanceQuoteChecks {
    @MainActor static func main() {
        try! PersonalEquityChecks.main()
        let now = Date(timeIntervalSince1970: 1_700_000_025)
        let end = PublicMarketFeed.BinanceMarkReference.endTime(for: now)
        precondition(end == 1_699_913_579_999)

        func candle(_ price: String, endingAt: Int64) -> Data {
            Data("""
            [[\(endingAt - 59_999),"100","101","99","\(price)","0",\(endingAt)]]
            """.utf8)
        }

        typealias Reference = PublicMarketFeed.BinanceMarkReference
        let reference = Reference(data: candle("100", endingAt: end), endTime: end)!
        precondition(Reference(data: candle("0", endingAt: end), endTime: end) == nil)
        precondition(Reference(data: candle("NaN", endingAt: end), endTime: end) == nil)
        precondition(Reference(data: candle("100", endingAt: end - 60_000), endTime: end) == nil)
        precondition(Reference(data: Data("[]".utf8), endTime: end) == nil)

        let ether = Instrument(publicID: "bn:ETHUSDT", symbol: "ETH", market: "Crypto",
                               currency: "USDT", provider: "binance")
        func quote(_ price: String, at stamp: Date = now) -> IslandQuote {
            PublicMarketFeed.binanceQuote(ether, symbol: "ETHUSDT", price: price,
                                        milliseconds: stamp.timeIntervalSince1970 * 1000)!
        }
        let gain = reference.change(for: quote("125"))
        let loss = reference.change(for: quote("75"))
        precondition(gain == 25 && loss == -25 && reference.change(for: quote("100")) == 0)
        precondition(IslandQuote.priceTone(change: gain, redUp: false) == .green)
        precondition(IslandQuote.priceTone(change: loss, redUp: false) == .red)
        precondition(IslandQuote.priceTone(change: gain, redUp: true) == .red)
        precondition(reference.change(for: quote("110", at: now.addingTimeInterval(-60))) == nil)
        precondition(reference.change(for: quote("110", at: now.addingTimeInterval(180))) == nil)
        precondition(IslandQuote.priceTone(change: nil, redUp: false) == .neutral)
        precondition(PublicMarketFeed.needsBinanceMarkSnapshot(nil, at: now))
        precondition(!PublicMarketFeed.needsBinanceMarkSnapshot(quote("100"), at: now))
        precondition(!PublicMarketFeed.needsBinanceMarkSnapshot(quote("100"), at: now.addingTimeInterval(9)))
        precondition(PublicMarketFeed.needsBinanceMarkSnapshot(quote("100"), at: now.addingTimeInterval(10)))
        let tencent = Instrument(publicID: "stock:HKEX:0700", symbol: "0700", market: "HK",
                                 currency: "HKD", provider: "twelvedata")
        precondition(["700", "0700", "00700", "0700.hk"].allSatisfy(tencent.matchesMarketSearch))
        precondition(!tencent.matchesMarketSearch("AAPL"))
        let listings = try! USStockDirectory(archive: URL(fileURLWithPath: "Shared/us_listings.deflate"))
        precondition(listings.byID.count > 5000)
        let aapl = listings.byID["stock:NASDAQ:AAPL"]!
        precondition(aapl.chartSymbol == "NASDAQ:AAPL" && tencent.chartSymbol == nil)
        precondition(Instrument(id: "stock:NYSE:BRK-B").chartSymbol == "NYSE:BRK.B")
        precondition(Instrument(id: "stock:NASDAQ:AAPL&bad").chartSymbol == nil)
        precondition(Instrument(id: "hl:AAPL").chartSymbol == nil)
        precondition(aapl.name == "Apple Inc." && aapl.exchange == "NASDAQ" && aapl.currency == "USD")
        for term in ["aapl", " AAPL.US ", "apple inc."] {
            precondition(listings.matches(catalog: [], market: "US", query: term).first == aapl)
        }
        let actual = Instrument(publicID: aapl.id, symbol: aapl.symbol, market: "US", currency: "USD", provider: "longbridge")
        precondition(listings.matches(catalog: [actual], market: "All", query: "aapl") == [actual])
        precondition(Instrument(id: aapl.id).market == "US")
        let bitcoin = Instrument(id: "hl:BTC")
        let stock = Instrument(publicID: "stock:NYSE:TEST", symbol: "TEST", market: "US",
                               currency: "USD", provider: "alpaca")
        let rankings = MarketRankings(updatedAt: now.timeIntervalSince1970,
                                      marketCap: [bitcoin.id: 1_000, ether.id: 450],
                                      turnover: [bitcoin.id: 50, ether.id: 80])
        precondition(rankings.ordered([stock, ether, bitcoin], by: .marketCap) == [bitcoin, ether, stock])
        precondition(rankings.ordered([stock, bitcoin, ether], by: .turnover) == [ether, bitcoin, stock])
        precondition(rankings.label(for: stock, by: .marketCap) == "—")
        precondition(rankings.label(for: ether, by: .turnover).hasSuffix(" USDT"))
        let pageData = Data("""
        {"data":{"diff":[
          {"f13":116,"f12":"00700","f6":4,"f20":70},
          {"f13":116,"f12":"80700","f6":8,"f20":80},
          {"f13":105,"f12":"AAPL","f6":10,"f20":90},
          {"f13":106,"f12":"BRK.B","f6":11,"f20":60},
          {"f13":105,"f12":"MSFT","f6":7,"f20":"-"}]}}
        """.utf8)
        let hkCap = try! StockRankingPage(data: pageData, market: "HK", sort: .marketCap, page: 1)
        precondition(hkCap.items.map(\.id) == ["stock:HKEX:0700"] && !hkCap.more)
        precondition(hkCap.metrics.label(for: hkCap.items[0], by: .turnover).hasSuffix(" HKD"))
        precondition(YahooEquities(hkCap.items[0].id)?.ticker == "0700.HK")
        let usCap = try! StockRankingPage(data: pageData, market: "US", sort: .marketCap, page: 1)
        let usTurn = try! StockRankingPage(data: pageData, market: "US", sort: .turnover, page: 1)
        precondition(usCap.items.map(\.symbol) == ["AAPL", "BRK-B"])
        precondition(usTurn.items.map(\.symbol) == ["BRK-B", "AAPL", "MSFT"])
        precondition(StockRankingPage.matches(usCap, catalog: [listings.byID["stock:NASDAQ:MSFT"]!], market: "US", query: "MSFT").first?.symbol == "MSFT")
        let cacheKey = "market-rankings-v1"
        let defaults = UserDefaults.standard
        let previous = defaults.object(forKey: cacheKey)
        defer {
            if let previous { defaults.set(previous, forKey: cacheKey) }
            else { defaults.removeObject(forKey: cacheKey) }
        }
        // The fixture timestamp is expired for refresh but must still determine the first visible order.
        defaults.set(try! JSONEncoder().encode(rankings), forKey: cacheKey)
        let cached = MarketRankings.cached()
        precondition(cached.hasValues(for: .marketCap) && cached.hasValues(for: .turnover))
        precondition(cached.ordered([stock, ether, bitcoin], by: .marketCap) == [bitcoin, ether, stock])
        precondition(cached.ordered([stock, bitcoin, ether], by: .turnover) == [ether, bitcoin, stock])
        precondition(ether.quoteSourceName == "Binance Futures" && stock.quoteSourceName == "Alpaca IEX")
        print("Binance 24h mark-price reference and up/down color checks passed")
    }
}
