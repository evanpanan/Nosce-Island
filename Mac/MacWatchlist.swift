import Foundation

/// Presentation policy only; the server remains responsible for purchase and data access.
struct MacWatchlist: Codable, Equatable {
    private(set) var ids: [String]
    init(_ saved: [String] = ["hl:BTC"]) {
        var seen = Set<String>()
        ids = Array(saved.filter { !$0.isEmpty && $0.count <= 128 && ($0.hasPrefix("hl:") || $0.hasPrefix("bn:") || $0.hasPrefix("stock:")) && seen.insert($0).inserted }.prefix(8))
        if ids.isEmpty { ids = ["hl:BTC"] }
    }
    func active(isPro: Bool) -> [String] { Array(ids.prefix(isPro ? 8 : 3)) }
    func display(isPro: Bool) -> [String] { Array(active(isPro: isPro).prefix(isPro ? 8 : 1)) }
    mutating func toggle(_ id: String, isPro: Bool) -> Bool {
        if let index = ids.firstIndex(of: id) {
            guard ids.count > 1 else { return false }
            ids.remove(at: index); return true
        }
        guard ids.count < (isPro ? 8 : 3), MacWatchlist([id]).ids == [id] else { return false }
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
