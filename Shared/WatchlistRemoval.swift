import Foundation

struct WatchlistRemoval: Equatable {
    let id: String
    let symbol: String
    let index: Int
    let previousCount: Int
    let expiresAt: Date

    init(id: String, symbol: String, index: Int, previousCount: Int, now: Date = Date()) {
        self.id = id
        self.symbol = symbol
        self.index = index
        self.previousCount = previousCount
        self.expiresAt = now.addingTimeInterval(8)
    }

    func restoring(to ids: [String], limit: Int, now: Date = Date()) -> [String]? {
        guard now < expiresAt, !ids.contains(id), ids.count < max(limit, previousCount) else { return nil }
        var restored = ids
        restored.insert(id, at: min(index, ids.count))
        return restored
    }
}
