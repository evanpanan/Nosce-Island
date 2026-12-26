import Foundation

@main enum MacChecks {
    static func main() {
        let markets = ["okx:BTC-USDT", "okx:BTC-USDT-SWAP", "bn:BTCUSDT", "hl:BTC"]
        precondition(MacWatchlist(markets).ids == markets)
        var list = MacWatchlist(["hl:BTC", "stock:NASDAQ:AAPL", "hl:ETH", "hl:SOL", "hl:BTC", "", "bad"])
        precondition(list.ids == ["hl:BTC", "stock:NASDAQ:AAPL", "hl:ETH", "hl:SOL"])
        list.move("stock:NASDAQ:AAPL", before: "hl:BTC")
        precondition(list.floatingIDs(isPro: false) == ["stock:NASDAQ:AAPL"])
        precondition(list.floatingIDs(isPro: true) == list.ids)
        let before = list
        list.move("invalid", before: "hl:BTC"); precondition(list == before)
        list.move("hl:BTC", before: "invalid"); precondition(list == before)
        for id in ["hl:DOGE", "hl:AVAX", "hl:LINK", "hl:XRP"] {
            precondition(list.toggle(id))
        }
        precondition(list.toggle("hl:SUI"))
        for index in 0..<20 { precondition(list.toggle("bn:FIXTURE\(index)USDT")) }
        precondition(list.ids.count == 29)
        let hidden = Set(list.ids.prefix(2))
        precondition(list.floatingIDs(isPro: true, excluding: hidden) == Array(list.ids[2..<10]))
        precondition(list.floatingIDs(isPro: true, excluding: Set(list.ids)).isEmpty)
        precondition(list.floatingIDs(isPro: false, excluding: hidden) == [list.ids[2]])
        precondition(list.floatingIDs(isPro: true) == Array(list.ids.prefix(8)))
        precondition(list.floatingIDs(isPro: false) == ["stock:NASDAQ:AAPL"])
        var single = MacWatchlist([])
        precondition(!single.toggle("hl:BTC"))
        precondition(!single.toggle("not-an-instrument"))
        precondition(single.ids == ["hl:BTC"])
        var reordered = MacWatchlist(["hl:BTC", "hl:ETH", "hl:SOL"])
        reordered.move("hl:BTC", onto: "hl:SOL")
        precondition(reordered.ids == ["hl:ETH", "hl:SOL", "hl:BTC"])
        reordered.move("hl:BTC", onto: "hl:ETH")
        precondition(reordered.ids == ["hl:BTC", "hl:ETH", "hl:SOL"])
        let now = Date()
        let removal = WatchlistRemoval(id: "hl:ETH", symbol: "ETH", index: 1, now: now)
        precondition(removal.restoring(to: ["hl:BTC", "hl:SOL", "hl:DOGE"], now: now)
                     == ["hl:BTC", "hl:ETH", "hl:SOL", "hl:DOGE"])
        precondition(removal.restoring(to: ["hl:BTC"], now: now.addingTimeInterval(8)) == nil)
        precondition(removal.restoring(to: ["hl:BTC", "hl:ETH"], now: now) == nil)
        precondition(removal.restoring(to: ["hl:BTC", "hl:SOL", "hl:DOGE", "hl:XRP"], now: now)
                     == ["hl:BTC", "hl:ETH", "hl:SOL", "hl:DOGE", "hl:XRP"])
        let roundTrip = try! JSONDecoder().decode(MacWatchlist.self, from: JSONEncoder().encode(list))
        precondition(roundTrip == list)
        print("Mac watchlist policy checks passed")
    }
}
