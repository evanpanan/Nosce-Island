import Foundation

// The app's localization function lives in its UI target.
func tr(_ chinese: String, _ english: String) -> String { english }

@main @MainActor enum CatalogChecks {
    static func main() throws {
        let allVenues = Data("""
        [{"universe":[{"name":"BTC"}]},
         {"universe":[{"name":"xyz:CRCL"},{"name":"xyz:OLD","isDelisted":true}]},
         {"universe":[{"name":"io:CRCL","isDelisted":false}]}]
        """.utf8)
        let decoder = JSONDecoder()
        let metas = try decoder.decode([HLMeta].self, from: allVenues)
        let catalog = PublicMarketFeed.hlInstruments(in: metas)
        precondition(catalog.map(\.id) == ["hl:BTC", "hl:xyz:CRCL", "hl:io:CRCL"])

        let query = "crcl"
        let matches = catalog.filter { item in
            item.market == "Contracts" &&
                [item.symbol, item.name, item.id].joined(separator: " ").localizedCaseInsensitiveContains(query)
        }
        precondition(matches.map(\.name) == ["xyz:CRCL", "io:CRCL"])
        precondition(matches.allSatisfy { $0.symbol == "CRCL" && $0.provider == "hyperliquid" })
        let singleVenue = try decoder.decode(HLMeta.self, from: Data(#"{"universe":[{"name":"CRCL"},{"name":"xyz:AAPL"}]}"#.utf8))
        precondition(PublicMarketFeed.hlInstruments(in: [singleVenue], dex: "xyz").map(\.id) ==
                     ["hl:xyz:CRCL", "hl:xyz:AAPL"])

        var watchlist = MacWatchlist(["hl:BTC"])
        precondition(matches.allSatisfy { watchlist.toggle($0.id, isPro: false) })
        let recovered = try decoder.decode(MacWatchlist.self, from: JSONEncoder().encode(watchlist))
        precondition(recovered.ids == catalog.map(\.id))

        let context = try decoder.decode(HLContext.self, from: Data(#"{"markPx":"112.31","prevDayPx":"110"}"#.utf8))
        let quote = PublicMarketFeed.hlQuote("xyz:CRCL", context: context)
        precondition(quote?.id == matches.first?.id && quote?.basis == "mark" && quote?.price == 112.31)
        print("Mac HIP-3 catalog checks passed")
    }
}
