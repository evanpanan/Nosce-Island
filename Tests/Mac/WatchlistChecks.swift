import Foundation

@main enum MacChecks {
    static func main() {
        var list = MacWatchlist(["hl:BTC", "stock:NASDAQ:XMAX", "hl:ETH", "hl:SOL", "hl:BTC", "", "bad"])
        precondition(list.ids == ["hl:BTC", "stock:NASDAQ:XMAX", "hl:ETH", "hl:SOL"])
        list.move("stock:NASDAQ:XMAX", before: "hl:BTC")
        precondition(list.display(isPro: false) == ["stock:NASDAQ:XMAX"])
        precondition(list.active(isPro: false) == ["stock:NASDAQ:XMAX", "hl:BTC", "hl:ETH"])
        precondition(list.display(isPro: true) == list.ids)
        let before = list
        list.move("invalid", before: "hl:BTC"); precondition(list == before)
        list.move("hl:BTC", before: "invalid"); precondition(list == before)
        precondition(!list.toggle("hl:DOGE", isPro: false))
        precondition(list.toggle("hl:DOGE", isPro: true))
        // Expiry reduces visible items without deleting saved selections or changing priority.
        precondition(list.active(isPro: false).count == 3 && list.ids.count == 5)
        precondition(list.display(isPro: false).first == "stock:NASDAQ:XMAX")
        var single = MacWatchlist([])
        precondition(!single.toggle("hl:BTC", isPro: false))
        precondition(!single.toggle("not-an-instrument", isPro: true))
        precondition(single.ids == ["hl:BTC"])
        var reordered = MacWatchlist(["hl:BTC", "hl:ETH", "hl:SOL"])
        reordered.move("hl:BTC", onto: "hl:SOL")
        precondition(reordered.ids == ["hl:ETH", "hl:SOL", "hl:BTC"])
        reordered.move("hl:BTC", onto: "hl:ETH")
        precondition(reordered.ids == ["hl:BTC", "hl:ETH", "hl:SOL"])
        let now = Date()
        let removal = WatchlistRemoval(id: "hl:ETH", symbol: "ETH", index: 1, previousCount: 4, now: now)
        precondition(removal.restoring(to: ["hl:BTC", "hl:SOL", "hl:DOGE"], limit: 3, now: now)
                     == ["hl:BTC", "hl:ETH", "hl:SOL", "hl:DOGE"])
        precondition(removal.restoring(to: ["hl:BTC"], limit: 3, now: now.addingTimeInterval(8)) == nil)
        precondition(removal.restoring(to: ["hl:BTC", "hl:ETH"], limit: 8, now: now) == nil)
        precondition(removal.restoring(to: ["hl:BTC", "hl:SOL", "hl:DOGE", "hl:XRP"], limit: 3, now: now) == nil)
        let roundTrip = try! JSONDecoder().decode(MacWatchlist.self, from: JSONEncoder().encode(list))
        precondition(roundTrip == list)
        print("Mac watchlist policy checks passed")
    }
}
