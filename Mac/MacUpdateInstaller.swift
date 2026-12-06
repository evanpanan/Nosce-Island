import AppKit
import CryptoKit
import Security

enum MacUpdateInstallError: Error {
    case archiveUnavailable
    case archiveInvalid
    case serviceUnavailable
    case launchFailed
    case rollbackFailed(URL)
}

struct MacUpdateTransfer: Sendable {
    var received: Int64 = 0
    var expected: Int64?
    var bytesPerSecond: Int64?

    var fraction: Double? {
        guard let expected, expected > 0 else { return nil }
        return min(1, Double(received) / Double(expected))
    }
}

enum MacUpdateInstaller {
    static let maximumArchiveSize = 100 * 1024 * 1024

    static func download(_ release: MacUpdateRelease, to folder: URL,
                         onProgress: @escaping @Sendable (MacUpdateTransfer) -> Void) async throws -> URL {
        guard let archive = release.updateArchive else { throw MacUpdateInstallError.archiveUnavailable }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 30
        configuration.timeoutIntervalForResource = 180
        return try await withCheckedThrowingContinuation { continuation in
            let destination = folder.appendingPathComponent("Update.zip")
            let delegate = UpdateDownloadDelegate(origin: archive.url, destination: destination, onProgress: onProgress,
                                                  completion: { continuation.resume(with: $0) })
            let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
            session.downloadTask(with: URLRequest(url: archive.url)).resume()
        }
    }

    static func prepare(_ archive: URL, in folder: URL, release: MacUpdateRelease, bundleID: String) throws -> URL {
        guard let expected = release.updateArchive?.sha256,
              let size = try archive.resourceValues(forKeys: [.fileSizeKey]).fileSize,
              (1...maximumArchiveSize).contains(size), try digest(of: archive) == expected
        else { throw MacUpdateInstallError.archiveInvalid }

        let extracted = folder.appendingPathComponent("Payload", isDirectory: true)
        let extractor = Process()
        extractor.executableURL = URL(fileURLWithPath: "/usr/bin/ditto")
        extractor.arguments = ["-x", "-k", archive.path, extracted.path]
        extractor.standardOutput = FileHandle.nullDevice
        extractor.standardError = FileHandle.nullDevice
        try extractor.run()
        extractor.waitUntilExit()
        guard extractor.terminationStatus == 0 else { throw MacUpdateInstallError.archiveInvalid }
        let app = extracted.appendingPathComponent("Nosce Island.app", isDirectory: true)
        try validate(app, release: release, bundleID: bundleID)
        return app
    }

    static func stage(_ app: URL, nextTo installedApp: URL, release: MacUpdateRelease, bundleID: String) throws -> URL {
        let folder = installedApp.deletingLastPathComponent()
            .appendingPathComponent(".Nosce-Island-Update-\(UUID().uuidString)", isDirectory: true)
        let staged = folder.appendingPathComponent(installedApp.lastPathComponent, isDirectory: true)
        let manager = FileManager.default
        try manager.createDirectory(at: folder, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        do {
            try manager.copyItem(at: app, to: staged)
            try validate(staged, release: release, bundleID: bundleID)
            return staged
        } catch {
            try? manager.removeItem(at: folder)
            throw error
        }
    }

    // The staging directory is alongside the installed app, ensuring one filesystem.
    // After the swap, the old copy remains available at staged until launch succeeds.
    static func swap(_ installed: URL, _ staged: URL) throws {
        let status = installed.withUnsafeFileSystemRepresentation { installedPath in
            staged.withUnsafeFileSystemRepresentation { stagedPath in
                renameatx_np(AT_FDCWD, installedPath, AT_FDCWD, stagedPath, UInt32(RENAME_SWAP))
            }
        }
        if status != 0 {
            let error = errno
            throw POSIXError(POSIXErrorCode(rawValue: error) ?? .EIO)
        }
    }

    @MainActor static func relaunch(_ installed: URL, staged: URL, replacing processID: pid_t) async throws {
        let manager = FileManager.default
        let stagingFolder = staged.deletingLastPathComponent()
        var keepBackup = false
        defer { if !keepBackup { try? manager.removeItem(at: stagingFolder) } }

        try swap(installed, staged)
        let configuration = NSWorkspace.OpenConfiguration()
        configuration.createsNewApplicationInstance = true
        configuration.promptsUserIfNeeded = false
        var launched: NSRunningApplication?
        do {
            let instance = try await NSWorkspace.shared.openApplication(at: installed, configuration: configuration)
            launched = instance
            // Verify that Launch Services started a different, surviving process.
            guard instance.processIdentifier != processID else { throw MacUpdateInstallError.launchFailed }
            try await Task.sleep(nanoseconds: 1_500_000_000)
            guard !instance.isTerminated, kill(instance.processIdentifier, 0) == 0 else {
                throw MacUpdateInstallError.launchFailed
            }
        } catch {
            if launched?.processIdentifier != processID { launched?.terminate() }
            do { try swap(installed, staged) } catch {
                keepBackup = true
                throw MacUpdateInstallError.rollbackFailed(staged)
            }
            throw error
        }
    }

    private static func digest(of archive: URL) throws -> String {
        let input = try FileHandle(forReadingFrom: archive)
        defer { try? input.close() }
        var hash = SHA256()
        while let block = try input.read(upToCount: 1024 * 1024), !block.isEmpty {
            hash.update(data: block)
        }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }

    private static func validate(_ app: URL, release: MacUpdateRelease, bundleID: String) throws {
        let values = try app.resourceValues(forKeys: [.isDirectoryKey, .isSymbolicLinkKey])
        guard values.isDirectory == true, values.isSymbolicLink == false,
              let bundle = Bundle(url: app), bundle.bundleIdentifier == bundleID,
              let version = release.bundleVersion,
              bundle.infoDictionary?["CFBundleShortVersionString"] as? String == version.version,
              bundle.infoDictionary?["CFBundleVersion"] as? String == version.build,
              bundle.infoDictionary?["LSMinimumSystemVersion"] as? String == release.minimum_macos,
              bundle.infoDictionary?["CFBundlePackageType"] as? String == "APPL"
        else { throw MacUpdateInstallError.archiveInvalid }

        var code: SecStaticCode?
        let flags = SecCSFlags(rawValue: kSecCSStrictValidate | kSecCSCheckAllArchitectures | kSecCSCheckNestedCode)
        guard SecStaticCodeCreateWithPath(app as CFURL, [], &code) == errSecSuccess,
              let code, SecStaticCodeCheckValidity(code, flags, nil) == errSecSuccess
        else { throw MacUpdateInstallError.archiveInvalid }
    }
}

private final class UpdateDownloadDelegate: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let origin: URL
    private let destination: URL
    private let onProgress: @Sendable (MacUpdateTransfer) -> Void
    private let completion: @Sendable (Result<URL, Error>) -> Void
    // URLSession invokes these callbacks on its serial delegate queue.
    private var result: Result<URL, Error>?
    private var sampledAt = ProcessInfo.processInfo.systemUptime
    private var sampledBytes: Int64 = 0

    init(origin: URL, destination: URL, onProgress: @escaping @Sendable (MacUpdateTransfer) -> Void,
         completion: @escaping @Sendable (Result<URL, Error>) -> Void) {
        self.origin = origin
        self.destination = destination
        self.onProgress = onProgress
        self.completion = completion
    }

    static func allows(_ url: URL, origin: URL) -> Bool {
        guard url.scheme == "https", url.user == nil, url.password == nil, url.port == nil else { return false }
        return url == origin || url.host == "release-assets.githubusercontent.com"
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(request.url.map { Self.allows($0, origin: origin) } == true ? request : nil)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask,
                    didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        if max(totalBytesWritten, totalBytesExpectedToWrite) > Int64(MacUpdateInstaller.maximumArchiveSize) {
            downloadTask.cancel()
            return
        }
        let now = ProcessInfo.processInfo.systemUptime
        let duration = now - sampledAt
        guard sampledBytes == 0 || duration >= 0.2 || totalBytesWritten == totalBytesExpectedToWrite else { return }
        let speed = Double(totalBytesWritten - sampledBytes) / max(0.1, duration)
        onProgress(MacUpdateTransfer(received: totalBytesWritten,
                                     expected: totalBytesExpectedToWrite > 0 ? totalBytesExpectedToWrite : nil,
                                     bytesPerSecond: speed > 0 ? Int64(speed) : nil))
        sampledAt = now
        sampledBytes = totalBytesWritten
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        guard let response = downloadTask.response as? HTTPURLResponse, response.statusCode == 200,
              let finalURL = response.url, Self.allows(finalURL, origin: origin)
        else {
            result = .failure(MacUpdateInstallError.archiveInvalid)
            return
        }
        result = Result {
            // URLSession removes its temporary file when this callback returns.
            try FileManager.default.moveItem(at: location, to: destination)
            return destination
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        session.finishTasksAndInvalidate()
        if let error { completion(.failure(error)) }
        else { completion(result ?? .failure(MacUpdateInstallError.archiveInvalid)) }
    }
}
