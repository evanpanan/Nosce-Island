import AppKit
import CryptoKit
import Security

enum MacUpdateInstallError: Error {
    case archiveUnavailable
    case archiveInvalid
    case wrongFolder
    case launchFailed
    case rollbackFailed(URL)
}

enum MacUpdateInstaller {
    fileprivate static let maximumArchiveSize = 100 * 1024 * 1024

    static func download(_ release: MacUpdateRelease, to folder: URL) async throws -> URL {
        guard let archive = release.updateArchive else { throw MacUpdateInstallError.archiveUnavailable }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 30
        configuration.timeoutIntervalForResource = 180
        let session = URLSession(configuration: configuration)
        defer { session.finishTasksAndInvalidate() }

        let (file, response) = try await session.download(
            for: URLRequest(url: archive.url), delegate: UpdateDownloadDelegate(origin: archive.url)
        )
        defer { try? FileManager.default.removeItem(at: file) }
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              let responseURL = http.url,
              UpdateDownloadDelegate.allows(responseURL, origin: archive.url)
        else { throw MacUpdateInstallError.archiveInvalid }
        let destination = folder.appendingPathComponent("Update.zip")
        try FileManager.default.moveItem(at: file, to: destination)
        return destination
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

    @MainActor static func relaunch(_ installed: URL, staged: URL) async throws {
        let manager = FileManager.default
        let stagingFolder = staged.deletingLastPathComponent()
        var keepBackup = false
        defer { if !keepBackup { try? manager.removeItem(at: stagingFolder) } }

        try swap(installed, staged)
        let configuration = NSWorkspace.OpenConfiguration()
        configuration.createsNewApplicationInstance = true
        configuration.promptsUserIfNeeded = true
        var launched: NSRunningApplication?
        do {
            let instance = try await NSWorkspace.shared.openApplication(at: installed, configuration: configuration)
            launched = instance
            // A Launch Services reply may arrive before the new process finishes starting.
            for _ in 0..<40 {
                if instance.isTerminated { break }
                if instance.isFinishedLaunching { return }
                try await Task.sleep(nanoseconds: 250_000_000)
            }
            throw MacUpdateInstallError.launchFailed
        } catch {
            launched?.terminate()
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
    let origin: URL

    init(origin: URL) { self.origin = origin }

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
        if max(totalBytesWritten, totalBytesExpectedToWrite) > Int64(MacUpdateInstaller.maximumArchiveSize) { downloadTask.cancel() }
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {}
}
