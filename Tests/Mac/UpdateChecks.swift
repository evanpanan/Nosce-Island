import Foundation

@main struct UpdateChecks {
    static func main() throws {
        func check(_ condition: Bool) { precondition(condition) }
        func release(_ version: String = "0.9.2-beta.5", url: String? = nil, minimum: String = "14.0") throws -> MacUpdateRelease {
            let values: [String: Any] = ["version": version, "minimum_macos": minimum, "architectures": ["arm64", "x86_64"], "sha256": String(repeating: "a", count: 64), "url": url ?? "https://github.com/evanpanan/Nosce-Island/releases/download/mac-v\(version)/Nosce-Island-\(version)-mac-universal.dmg"]
            return try JSONDecoder().decode(MacUpdateRelease.self, from: JSONSerialization.data(withJSONObject: values))
        }
        let next = try release()
        check(next.downloadURL != nil)
        check(next.isNewer(than: "0.9.1", build: "99"))
        check(!next.isNewer(than: "0.9.2", build: "5"))
        check(!next.isNewer(than: "0.9.3", build: "1"))
        check(next.isNewer(than: "0.9.2", build: "4"))
        check(try release("0.10.0-beta.1").isNewer(than: "0.9.9", build: "99"))
        check(try release("0.9.2-beta.10").isNewer(than: "0.9.2", build: "9"))
        check(try release("invalid").downloadURL == nil)
        check(try release(url: "https://github.com.evil.test/file.dmg").downloadURL == nil)
        check(try release(url: "https://github.com/other/project/file.dmg").downloadURL == nil)
        check(try release(url: next.url + "?redirect=evil").downloadURL == nil)
        check(next.supports(OperatingSystemVersion(majorVersion: 14, minorVersion: 0, patchVersion: 0)))
        check(!next.supports(OperatingSystemVersion(majorVersion: 13, minorVersion: 6, patchVersion: 0)))
        check(try !release(minimum: "14.a.0").supports(OperatingSystemVersion(majorVersion: 15, minorVersion: 0, patchVersion: 0)))
        print("Mac update version, compatibility and download validation passed")
    }
}
