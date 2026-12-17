import CryptoKit
import Foundation
import ImageIO

/// Use the same venue-qualified key as the web chart. No network or user cache is involved.
@MainActor enum IssuerLogos {
    static func filename(for id: String) -> String? {
        guard id.hasPrefix("stock:") else { return nil }
        let parts = id.split(separator: ":")
        guard parts.count == 3 else { return nil }
        let key: String
        switch parts[1] {
        case "NASDAQ", "NYSE":
            key = "us:" + parts[2].uppercased()
        case "HKEX":
            guard let code = Int(parts[2]), (1...99999).contains(code) else { return nil }
            key = String(format: "hk:%05d", code)
        default:
            return nil
        }
        let digest = SHA256.hash(data: Data(key.utf8))
        let hex = digest.prefix(12).map { String(format: "%02x", $0) }.joined()
        return "issuer-" + hex + ".png"
    }

    private static let files = Dictionary(uniqueKeysWithValues:
        (Bundle.main.urls(forResourcesWithExtension: "png", subdirectory: "IssuerLogos") ?? [])
            .map { ($0.lastPathComponent, $0) })
    private static let misses: NSCache<NSString, NSString> = {
        let cache = NSCache<NSString, NSString>()
        cache.countLimit = 512
        return cache
    }()
    private static let images = NSCache<NSString, CGImage>()

    static func image(for id: String) -> CGImage? {
        guard id.hasPrefix("stock:") else { return nil }
        let key = id as NSString
        if let cached = images.object(forKey: key) { return cached }
        if misses.object(forKey: key) != nil { return nil }
        guard let name = filename(for: id), let url = files[name] else {
            misses.setObject(key, forKey: key)
            return nil
        }
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        images.setObject(image, forKey: key)
        return image
    }
}
