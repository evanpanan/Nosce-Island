import Foundation

struct MacUpdateCheckSchedule {
    enum Trigger { case foreground, background }
    static let timerInterval: TimeInterval = 60

    func shouldCheck(_ trigger: Trigger, at now: Date, after lastCheck: Date?, failed: Bool) -> Bool {
        guard let lastCheck else { return true }
        let elapsed = now.timeIntervalSince(lastCheck)
        let interval: TimeInterval
        switch trigger {
        case .foreground: interval = 60
        case .background: interval = failed ? 120 : 300
        }
        return elapsed < 0 || elapsed >= interval
    }
}

// Compare the manifest's beta build with the installed bundle, without lexical ordering.
struct MacUpdateRelease: Decodable {
    let version: String
    let minimum_macos: String
    let architectures: [String]
    let url: String
    let sha256: String
    var zip_sha256: String? = nil

    var updateArchive: (url: URL, sha256: String)? {
        guard let dmg = downloadURL, let digest = zip_sha256,
              digest.range(of: "^[a-f0-9]{64}$", options: .regularExpression) != nil
        else { return nil }
        return (dmg.deletingPathExtension().appendingPathExtension("zip"), digest)
    }

    var bundleVersion: (version: String, build: String)? {
        guard let parts = components else { return nil }
        return (parts.prefix(3).map(String.init).joined(separator: "."), String(parts[3]))
    }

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
        guard installed.range(of: "^[0-9]+\\.[0-9]+\\.[0-9]+$", options: .regularExpression) != nil else { return false }
        let base = installed.split(separator: ".").compactMap { Int($0) }
        guard base.count == 3, let number = Int(build), number >= 0 else { return false }
        return (base + [number]).lexicographicallyPrecedes(candidate)
    }

    func supports(_ system: OperatingSystemVersion) -> Bool {
        guard minimum_macos.range(of: "^[0-9]+\\.[0-9]+(\\.[0-9]+)?$", options: .regularExpression) != nil else { return false }
        let parts = minimum_macos.split(separator: ".").compactMap { Int($0) }
        guard (2...3).contains(parts.count) else { return false }
        let minimum = parts + Array(repeating: 0, count: 3 - parts.count)
        return ![system.majorVersion, system.minorVersion, system.patchVersion].lexicographicallyPrecedes(minimum)
    }

    func isInstallable(on system: OperatingSystemVersion) -> Bool {
        supports(system) && updateArchive != nil
    }

    // Older releases had a fixed minimum of macOS 14. The release workflow now
    // declares the minimum alongside the Universal DMG.
    static func publishedBetas(in data: Data) throws -> [Self] {
        let releases = try JSONDecoder().decode([GitHubRelease].self, from: data)
        return releases.compactMap { release -> Self? in
            guard release.prerelease, !release.draft, release.tag_name.hasPrefix("mac-v") else { return nil }
            let version = String(release.tag_name.dropFirst("mac-v".count))
            let imageName = "Nosce-Island-\(version)-mac-universal.dmg"
            guard let image = release.assets.first(where: { $0.name == imageName && $0.state == "uploaded" && $0.size > 0 }),
                  let digest = image.digest, digest.hasPrefix("sha256:")
            else { return nil }
            guard let minimum = release.minimumSystemVersion else { return nil }
            let archive = release.assets.first {
                $0.name == "Nosce-Island-\(version)-mac-universal.zip" && $0.state == "uploaded" && $0.size > 0
            }
            let archiveDigest = archive?.digest.flatMap { digest in
                digest.hasPrefix("sha256:") ? String(digest.dropFirst("sha256:".count)) : nil
            }
            let candidate = Self(version: version, minimum_macos: minimum, architectures: ["arm64", "x86_64"],
                                 url: image.browser_download_url, sha256: String(digest.dropFirst("sha256:".count)),
                                 zip_sha256: archiveDigest)
            return candidate.downloadURL == nil ? nil : candidate
        }.sorted { first, second in
            guard let lhs = first.components, let rhs = second.components else { return false }
            return rhs.lexicographicallyPrecedes(lhs)
        }
    }

    private struct GitHubRelease: Decodable {
        struct Asset: Decodable {
            let name: String
            let state: String
            let size: Int
            let browser_download_url: String
            let digest: String?
        }

        let tag_name: String
        let draft: Bool
        let prerelease: Bool
        let assets: [Asset]
        let body: String?

        var minimumSystemVersion: String? {
            let prefix = "<!-- nosce-macos-minimum: "
            let markers = (body ?? "").split(whereSeparator: \.isNewline).filter { $0.hasPrefix(prefix) }
            if markers.isEmpty { return "14.0" }
            guard markers.count == 1, let marker = markers.first, marker.hasSuffix(" -->") else { return nil }
            let version = String(marker.dropFirst(prefix.count).dropLast(" -->".count))
            return version.range(of: #"^[0-9]+\.[0-9]+(\.[0-9]+)?$"#, options: .regularExpression) == nil ? nil : version
        }
    }
}

enum MacUpdateFeed {
    private static let releasesURL = URL(string: "https://api.github.com/repos/evanpanan/Nosce-Island/releases?per_page=50")!
    private static let manifestURL = URL(string: "https://island.nosce.xyz/site-assets/mac-release.json")!

    static func offer(version: String, build: String, system: OperatingSystemVersion) async throws -> MacUpdateRelease? {
        if let data = try? await fetch(Self.manifestURL, limit: 65536),
           let release = try? JSONDecoder().decode(MacUpdateRelease.self, from: data),
           release.isInstallable(on: system) {
            // The manifest advances only after the public installer and its update archive have been verified.
            return release.isNewer(than: version, build: build) ? release : nil
        }

        let data = try await fetch(Self.releasesURL, limit: 2 * 1024 * 1024)
        return try MacUpdateRelease.publishedBetas(in: data).first {
            $0.isNewer(than: version, build: build) && $0.isInstallable(on: system)
        }
    }

    private static func fetch(_ url: URL, limit: Int) async throws -> Data {
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        request.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
        request.setValue(url == Self.releasesURL ? "application/vnd.github+json" : "application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await URLSession.shared.data(for: request)
        guard let response = response as? HTTPURLResponse, response.statusCode == 200, response.url == url, data.count <= limit else {
            throw URLError(.badServerResponse)
        }
        return data
    }

}
