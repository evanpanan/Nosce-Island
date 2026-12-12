import Foundation
import SwiftUI

@MainActor final class IOSSoftwareUpdate: ObservableObject {
    let installedVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "—"
    @Published private(set) var checking = false
    @Published private(set) var notice: String?
    @Published private(set) var releaseURL: URL?
    @Published private(set) var newVersion: String?
    private var request: Task<Void, Never>?
    private var nextAutomaticCheck = Date.distantPast

    private struct Channels: Decodable { let ios: URL? }
    private struct StoreListing: Decodable {
        let results: [App]
        struct App: Decodable {
            let bundleId: String
            let version: String
        }
    }

    func check(force: Bool = false) async {
        if let request {
            await request.value
            return
        }
        guard force || Date() >= nextAutomaticCheck else { return }
        checking = true
        let request = Task {
            await loadRelease()
            checking = false
            self.request = nil
        }
        self.request = request
        await request.value
    }

    private func loadRelease() async {
        nextAutomaticCheck = .now.addingTimeInterval(6 * 60 * 60)
        do {
            let downloads = URL(string: "https://island.nosce.xyz/api/public/downloads")!
            let channel = try await fetch(downloads, as: Channels.self).ios
            guard let channel, channel.scheme == "https",
                  channel.user == nil, channel.password == nil, channel.port == nil else {
                noChannel()
                return
            }
            if channel.host == "testflight.apple.com" && channel.path.hasPrefix("/join/") {
                releaseURL = channel
                newVersion = nil
                notice = tr("在 TestFlight 中查看可用版本。", "Check TestFlight for available builds.")
            } else if channel.host == "apps.apple.com",
                      let idPart = channel.pathComponents.last, idPart.hasPrefix("id"),
                      let appID = UInt64(idPart.dropFirst(2)), appID > 0 {
                var request = URLComponents(string: "https://itunes.apple.com/lookup")!
                request.queryItems = [URLQueryItem(name: "id", value: String(appID)), URLQueryItem(name: "entity", value: "software")]
                if let country = channel.pathComponents.dropFirst().first,
                   country.count == 2, country.utf8.allSatisfy({ (97...122).contains($0) }) {
                    request.queryItems?.append(URLQueryItem(name: "country", value: country))
                }
                guard let url = request.url, let app = try await fetch(url, as: StoreListing.self).results
                    .first(where: { $0.bundleId == Bundle.main.bundleIdentifier }) else {
                    noChannel()
                    return
                }
                releaseURL = channel
                newVersion = app.version.compare(installedVersion, options: .numeric) == .orderedDescending ? app.version : nil
                notice = newVersion.map { tr("可更新至 \($0)", "Update \($0) is available") }
                    ?? tr("已安装最新版本。", "You are up to date.")
            } else {
                noChannel()
            }
        } catch is CancellationError {
            nextAutomaticCheck = .distantPast
            return
        } catch {
            nextAutomaticCheck = .now.addingTimeInterval(60)
            if !Task.isCancelled {
                notice = tr("暂时无法检查更新，请重试。", "Could not check for updates. Try again.")
            }
        }
    }

    private func noChannel() {
        releaseURL = nil
        newVersion = nil
        notice = tr("iPhone 版本尚未开放公开下载。", "The iPhone version is not publicly available yet.")
    }

    private func fetch<T: Decodable>(_ url: URL, as type: T.Type) async throws -> T {
        let request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return try JSONDecoder().decode(type, from: data)
    }
}
