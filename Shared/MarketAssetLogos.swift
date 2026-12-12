import SwiftUI
import ImageIO

@MainActor enum MarketAssetLogos {
    private struct Index: Decodable {
        let tileSize: Int
        let columns: Int
        let indices: [String: Int]
    }

    private static let index: Index? = {
        guard let url = Bundle.main.url(forResource: "market_logo_index", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Index.self, from: data)
    }()

    private static let atlas: CGImage? = {
        guard let url = Bundle.main.url(forResource: "market_logo_atlas", withExtension: "png"),
              let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        return CGImageSourceCreateImageAtIndex(source, 0, nil)
    }()

    private static let tiles: NSCache<NSNumber, CGImage> = {
        let cache = NSCache<NSNumber, CGImage>()
        cache.countLimit = 160
        return cache
    }()

    static func image(for instrumentID: String) -> Image? {
        guard let index, let slot = index.indices[instrumentID], let atlas else { return nil }
        let key = NSNumber(value: slot)
        if let tile = tiles.object(forKey: key) { return Image(decorative: tile, scale: 1) }
        let side = index.tileSize
        let bounds = CGRect(x: slot % index.columns * side, y: slot / index.columns * side,
                            width: side, height: side)
        guard let tile = atlas.cropping(to: bounds) else { return nil }
        tiles.setObject(tile, forKey: key)
        return Image(decorative: tile, scale: 1)
    }
}
