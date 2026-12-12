import Foundation

struct WatchlistRemoval: Equatable {
    let id: String
    let symbol: String
    let index: Int
    let expiresAt: Date

    init(id: String, symbol: String, index: Int, now: Date = Date()) {
        self.id = id
        self.symbol = symbol
        self.index = index
        self.expiresAt = now.addingTimeInterval(8)
    }

    func restoring(to ids: [String], now: Date = Date()) -> [String]? {
        guard now < expiresAt, !ids.contains(id) else { return nil }
        var restored = ids
        restored.insert(id, at: min(index, ids.count))
        return restored
    }
}
