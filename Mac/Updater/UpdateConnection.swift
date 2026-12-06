import Foundation

@objc protocol MacUpdateInstalling {
    func install(_ archive: FileHandle, version: String, reply: @escaping (Int, String?) -> Void)
}

final class MacPreparedUpdate: Sendable {
    let releaseVersion: String
    let folder: URL

    init(release: MacUpdateRelease) throws {
        releaseVersion = release.version
        folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false,
                                                attributes: [.posixPermissions: 0o700])
    }

    deinit { try? FileManager.default.removeItem(at: folder) }
}

enum MacUpdateService {
    static func install(_ update: MacPreparedUpdate) async throws {
        guard let bundleID = Bundle.main.bundleIdentifier else { throw MacUpdateInstallError.serviceUnavailable }
        let archive = try FileHandle(forReadingFrom: update.folder.appendingPathComponent("Update.zip"))
        defer { try? archive.close() }
        let connection = NSXPCConnection(serviceName: bundleID + ".updater")
        connection.remoteObjectInterface = NSXPCInterface(with: MacUpdateInstalling.self)
        connection.resume()
        defer { connection.invalidate() }
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            let remote = connection.remoteObjectProxyWithErrorHandler { error in
                continuation.resume(throwing: error)
            } as! MacUpdateInstalling
            remote.install(archive, version: update.releaseVersion) { status, backup in
                switch status {
                case 0: continuation.resume()
                case 1: continuation.resume(throwing: MacUpdateInstallError.archiveInvalid)
                case 2:
                    let url = URL(fileURLWithPath: backup ?? "")
                    continuation.resume(throwing: MacUpdateInstallError.rollbackFailed(url))
                default: continuation.resume(throwing: MacUpdateInstallError.serviceUnavailable)
                }
            }
        }
    }
}
