import Foundation

// Compare the manifest's beta build with the installed bundle, without lexical ordering.
struct MacUpdateRelease: Decodable {
    let version: String
    let minimum_macos: String
    let architectures: [String]
    let url: String
    let sha256: String

    var downloadURL: URL? {
        guard components != nil, architectures.contains("arm64"), architectures.contains("x86_64"),
              sha256.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil,
              let link = URL(string: url), link.scheme == "https", link.host == "github.com",
              link.user == nil, link.password == nil, link.port == nil, link.query == nil, link.fragment == nil,
              link.path == "/evanpanan/Nosce-Island/releases/download/mac-v\(version)/Nosce-Island-\(version)-mac-universal.dmg"
        else { return nil }
        return link
    }

    private var components: [Int]? {
        guard version.range(of: "^[0-9]+\\.[0-9]+\\.[0-9]+-beta\\.[0-9]+$", options: .regularExpression) != nil else { return nil }
        let parts = version.replacingOccurrences(of: "-beta.", with: ".").split(separator: ".").compactMap { Int($0) }
        return parts.count == 4 ? parts : nil
    }

    func isNewer(than installed: String, build: String) -> Bool {
        guard let candidate = components else { return false }
        let base = installed.split(separator: ".").compactMap { Int($0) }
        guard base.count == 3, let number = Int(build) else { return false }
        return (base + [number]).lexicographicallyPrecedes(candidate)
    }

    func supports(_ system: OperatingSystemVersion) -> Bool {
        guard minimum_macos.range(of: "^[0-9]+\\.[0-9]+(\\.[0-9]+)?$", options: .regularExpression) != nil else { return false }
        let parts = minimum_macos.split(separator: ".").compactMap { Int($0) }
        guard (2...3).contains(parts.count) else { return false }
        let minimum = parts + Array(repeating: 0, count: 3 - parts.count)
        return ![system.majorVersion, system.minorVersion, system.patchVersion].lexicographicallyPrecedes(minimum)
    }
}
