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
        if instrumentID.hasPrefix("okx:") {
            let base = String(instrumentID.dropFirst(4).prefix { $0 != "-" })
            return image(for: "hl:" + base) ?? image(for: "bn:" + base + "USDT")
        }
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

/// Native stock symbols use a different namespace from the crypto atlas.
struct StockLogo: View {
    let ticker: String
    let size: CGFloat

    var body: some View {
        AsyncImage(url: URL(string: "https://images.financialmodelingprep.com/symbol/\(ticker).png")) { phase in
            if let image = phase.image {
                image.resizable().scaledToFit().padding(size * 0.12)
                    .frame(width: size, height: size).background(Color.white)
            } else {
                Text(ticker.hasSuffix(".HK") ? String(ticker.dropLast(3)) : String(ticker.prefix(2)))
                    .font(.system(size: size * 0.32, weight: .semibold))
                    .minimumScaleFactor(0.65).lineLimit(1).padding(2)
                    .frame(width: size, height: size).background(.quaternary)
            }
        }.id(ticker)
    }
}
