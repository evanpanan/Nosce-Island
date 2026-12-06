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
        check(next.updateArchive == nil)
        var withArchive = next
        withArchive.zip_sha256 = String(repeating: "b", count: 64)
        check(withArchive.updateArchive?.url.absoluteString == next.url.replacingOccurrences(of: ".dmg", with: ".zip"))
        check(withArchive.updateArchive?.sha256 == withArchive.zip_sha256)
        check(withArchive.bundleVersion?.version == "0.9.2")
        check(withArchive.bundleVersion?.build == "5")
        withArchive.zip_sha256 = "bad"
        check(withArchive.updateArchive == nil)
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
        func published(_ beta: String, draft: Bool = false, prerelease: Bool = true,
                       digest: String? = "sha256:" + String(repeating: "a", count: 64),
                       state: String = "uploaded", size: Int = 100, body: String? = nil, installer: Bool = false) -> [String: Any] {
            let version = "0.9.2-beta." + beta
            let tag = "mac-v" + version
            let name = "Nosce-Island-\(version)-mac-universal.dmg"
            var asset: [String: Any] = [
                "name": name, "state": state, "size": size,
                "browser_download_url": "https://github.com/evanpanan/Nosce-Island/releases/download/\(tag)/\(name)"
            ]
            if let digest { asset["digest"] = digest }
            var assets = [asset]
            if installer {
                assets.append(["name": name.replacingOccurrences(of: ".dmg", with: ".zip"),
                               "state": "uploaded", "size": 100,
                               "browser_download_url": "https://github.com/other/project/file.zip",
                               "digest": "sha256:" + String(repeating: "c", count: 64)])
            }
            var release: [String: Any] = ["tag_name": tag, "draft": draft, "prerelease": prerelease, "assets": assets]
            if let body { release["body"] = body }
            return release
        }
        let response = try JSONSerialization.data(withJSONObject: [
            published("2"), published("20", draft: true), published("10", body: "Release notes\n<!-- nosce-macos-minimum: 13.0 -->", installer: true),
            published("25", body: "<!-- nosce-macos-minimum: unknown -->"),
            published("21", prerelease: false), published("22", digest: nil),
            published("23", state: "new"), published("24", size: 0)
        ])
        let betas = try MacUpdateRelease.publishedBetas(in: response)
        check(betas.map(\.version) == ["0.9.2-beta.10", "0.9.2-beta.2"])
        check(betas[0].updateArchive?.sha256 == String(repeating: "c", count: 64))
        check(betas[0].updateArchive?.url.host == "github.com")
        check(betas[0].updateArchive?.url.path.hasPrefix("/evanpanan/Nosce-Island/") == true)
        check(betas[1].updateArchive == nil)
        check(betas[0].supports(OperatingSystemVersion(majorVersion: 13, minorVersion: 0, patchVersion: 0)))
        check(!betas[1].supports(OperatingSystemVersion(majorVersion: 13, minorVersion: 0, patchVersion: 0)))
        check(!next.isNewer(than: "0.bad.9.1", build: "1"))
        let schedule = MacUpdateCheckSchedule()
        let time = Date(timeIntervalSince1970: 1_700_000_000)
        check(schedule.shouldCheck(.background, at: time, after: nil, failed: false))
        check(!schedule.shouldCheck(.foreground, at: time.addingTimeInterval(30), after: time, failed: false))
        check(schedule.shouldCheck(.foreground, at: time.addingTimeInterval(60), after: time, failed: false))
        check(!schedule.shouldCheck(.background, at: time.addingTimeInterval(299), after: time, failed: false))
        check(schedule.shouldCheck(.background, at: time.addingTimeInterval(300), after: time, failed: false))
        check(!schedule.shouldCheck(.background, at: time.addingTimeInterval(119), after: time, failed: true))
        check(schedule.shouldCheck(.background, at: time.addingTimeInterval(120), after: time, failed: true))
        check(schedule.shouldCheck(.background, at: time.addingTimeInterval(-1), after: time, failed: false))
        let ventura = OperatingSystemVersion(majorVersion: 13, minorVersion: 7, patchVersion: 8)
        check(betas[0].isInstallable(on: ventura))
        check(!betas[1].isInstallable(on: ventura))
        print("Mac update polling, version, compatibility and archive validation passed")
    }
}
