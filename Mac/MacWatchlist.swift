import Foundation

/// Presentation policy only; the server remains responsible for purchase and data access.
struct MacWatchlist: Codable, Equatable {
    static let floatingCapacity = 8
    private(set) var ids: [String]
    init(_ saved: [String] = ["hl:BTC"]) {
        var seen = Set<String>()
        ids = saved.filter { !$0.isEmpty && $0.count <= 128 && ($0.hasPrefix("hl:") || $0.hasPrefix("bn:") || $0.hasPrefix("okx:") || $0.hasPrefix("stock:")) && seen.insert($0).inserted }
        if ids.isEmpty { ids = ["hl:BTC"] }
    }
    func floatingIDs(isPro: Bool, excluding hidden: Set<String> = []) -> [String] {
        Array(ids.lazy.filter { !hidden.contains($0) }.prefix(isPro ? Self.floatingCapacity : 1))
    }
    mutating func toggle(_ id: String) -> Bool {
        if let index = ids.firstIndex(of: id) {
            guard ids.count > 1 else { return false }
            ids.remove(at: index); return true
        }
        guard MacWatchlist([id]).ids == [id] else { return false }
        ids.append(id); return true
    }
    mutating func move(_ id: String, before target: String) {
        guard id != target, ids.contains(id), ids.contains(target) else { return }
        ids.removeAll { $0 == id }
        if let index = ids.firstIndex(of: target) { ids.insert(id, at: index) }
    }
    mutating func move(_ id: String, onto target: String) {
        guard let source = ids.firstIndex(of: id), let destination = ids.firstIndex(of: target),
              source != destination else { return }
        ids.remove(at: source)
        ids.insert(id, at: destination)
    }
}
