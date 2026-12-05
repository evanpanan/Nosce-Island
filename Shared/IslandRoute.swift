import Foundation

enum IslandRoute {
    static let watch = URL(string: "nosceisland://watch")!

    static func trend(_ id: String) -> URL {
        var components = URLComponents()
        components.scheme = "nosceisland"
        components.host = "trend"
        components.queryItems = [URLQueryItem(name: "asset", value: id)]
        return components.url ?? watch
    }

    static func trendAsset(from url: URL) -> String? {
        guard let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              components.scheme == "nosceisland", components.host == "trend",
              components.user == nil, components.password == nil, components.port == nil,
              components.path.isEmpty, components.fragment == nil,
              let items = components.queryItems, items.count == 1,
              items[0].name == "asset", let id = items[0].value,
              !id.isEmpty, id.utf8.count <= 128,
              id.utf8.allSatisfy({ (48...57).contains($0) || (65...90).contains($0) ||
                  (97...122).contains($0) || [45, 46, 58, 64, 95].contains($0) })
        else { return nil }
        return id
    }
}
