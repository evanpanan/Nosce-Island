import AppKit
import OSLog

@main final class InstallerService: NSObject, NSXPCListenerDelegate, MacUpdateInstalling {
    private let log = Logger(subsystem: "com.cooper.nosceisland", category: "update")
    private let installed = Bundle.main.bundleURL.deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent().resolvingSymlinksInPath()
    @MainActor private var installing = false

    static func main() {
        let listener = NSXPCListener.service()
        let service = InstallerService()
        listener.delegate = service
        listener.resume()
    }

    func listener(_ listener: NSXPCListener, shouldAcceptNewConnection connection: NSXPCConnection) -> Bool {
        guard let bundleID = Bundle(url: installed)?.bundleIdentifier,
              Bundle.main.bundleIdentifier == bundleID + ".updater",
              NSRunningApplication(processIdentifier: connection.processIdentifier)?.bundleURL?
                .resolvingSymlinksInPath().path == installed.path else { return false }
        connection.setCodeSigningRequirement("identifier \"\(bundleID)\"")
        connection.exportedInterface = NSXPCInterface(with: MacUpdateInstalling.self)
        connection.exportedObject = self
        connection.resume()
        return true
    }

    func install(_ archive: FileHandle, version: String, reply: @escaping (Int, String?) -> Void) {
        let processID = NSXPCConnection.current()?.processIdentifier
        Task { @MainActor in
            guard let processID, !installing else { reply(3, nil); return }
            installing = true
            defer { installing = false }
            do {
                guard let bundle = Bundle(url: installed), let bundleID = bundle.bundleIdentifier,
                      let oldVersion = bundle.infoDictionary?["CFBundleShortVersionString"] as? String,
                      let build = bundle.infoDictionary?["CFBundleVersion"] as? String,
                      let release = try await MacUpdateFeed.offer(version: oldVersion, build: build,
                                                                   system: ProcessInfo.processInfo.operatingSystemVersion),
                      release.version == version else { throw MacUpdateInstallError.archiveInvalid }
                let staged = try await Task.detached(priority: .userInitiated) { [installed] in
                    // Receive only an open archive handle. The caller cannot control any installation path.
                    let update = try MacPreparedUpdate(release: release)
                    let archiveURL = update.folder.appendingPathComponent("Update.zip")
                    FileManager.default.createFile(atPath: archiveURL.path, contents: nil)
                    let output = try FileHandle(forWritingTo: archiveURL)
                    defer { try? output.close() }
                    var size = 0
                    while let block = try archive.read(upToCount: 1024 * 1024), !block.isEmpty {
                        size += block.count
                        guard size <= MacUpdateInstaller.maximumArchiveSize else { throw MacUpdateInstallError.archiveInvalid }
                        try output.write(contentsOf: block)
                    }
                    try output.synchronize()
                    let app = try MacUpdateInstaller.prepare(archiveURL, in: update.folder, release: release, bundleID: bundleID)
                    return try MacUpdateInstaller.stage(app, nextTo: installed, release: release, bundleID: bundleID)
                }.value
                try await MacUpdateInstaller.relaunch(installed, staged: staged, replacing: processID)
                reply(0, nil)
            } catch MacUpdateInstallError.archiveInvalid {
                reply(1, nil)
            } catch MacUpdateInstallError.rollbackFailed(let backup) {
                reply(2, backup.path)
            } catch {
                log.error("Update installation failed: \(error.localizedDescription, privacy: .public)")
                reply(3, nil)
            }
        }
    }
}
