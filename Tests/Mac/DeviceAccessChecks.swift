import Foundation
import Security
import LocalAuthentication

@main struct DeviceAccessChecks {
    @MainActor static func main() async throws {
        // Never touch the user's keychain. Simulate an item owned by the previous build.
        let service = "test." + UUID().uuidString
        let credentials = ServiceCredentials { query, _ in
            precondition(!Thread.isMainThread)
            precondition(query[kSecAttrAccount as String] as? String == "nosce-device-v2")
            if let context = query[kSecUseAuthenticationContext as String] as? LAContext {
                precondition(context.interactionNotAllowed)
                precondition(query[kSecReturnAttributes as String] as? Bool == true)
                precondition(query[kSecReturnData as String] == nil)
                return errSecSuccess
            }
            precondition(query[kSecReturnData as String] as? Bool == true)
            return errSecUserCanceled
        }
        for (account, action) in [("installation", false), ("nosce-device-v2", false),
                                  ("nosce-device-v2", true), ("nosce-device-v2", false)] {
            do {
                _ = try await credentials.read(service, account: account, interactive: action)
                preconditionFailure("A blocked or denied item must not be treated as missing")
            } catch ServiceCredentials.Failure.authorizationRequired {}
        }
        let fresh = ServiceCredentials { _, _ in errSecItemNotFound }
        let empty = try await fresh.read(service, account: "nosce-device-v2", interactive: false)
        precondition(empty == nil)
        print("Upgrade, denied access, passive retry and fresh installation checks passed")
        let previous = Data([1]), current = Data([2])
        precondition(!ServiceCredentials.canReadSecret(interactive: false, current: current, saved: previous))
        precondition(!ServiceCredentials.canReadSecret(interactive: false, current: nil, saved: nil))
        precondition(!ServiceCredentials.canReadSecret(interactive: false, current: current, saved: nil))
        precondition(ServiceCredentials.canReadSecret(interactive: true, current: current, saved: previous))
        precondition(ServiceCredentials.canReadSecret(interactive: false, current: current, saved: current))
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let session = MacIslandSession(directory: folder)
        let initial = try session.read()
        precondition(initial == nil)
        let token = String(repeating: "a", count: 64)
        try session.save(token)
        let restored = try MacIslandSession(directory: folder).read()
        precondition(restored == token)
        let attrs = try FileManager.default.attributesOfItem(atPath: folder.appendingPathComponent("device").path)
        precondition(attrs[.posixPermissions] as? Int == 0o600)
        let store = CommerceStore(api: NosceAPI())
        let ticket = """
        {"url":"https://t.me/testbot?start=island_abc","expiresAt":2100000000,"code":"08AF1C"}
        """
        let login = try JSONDecoder().decode(IslandBenefitLogin.self, from: Data(ticket.utf8))
        precondition(login.code == "08AF1C" && login.qrImage == nil)
        store.pendingLogin = login
        store.clearLocalProfile()
        precondition(store.pendingLogin == nil)
        var observed: Date?
        store.onAccessChange = { observed = $0 }
        let share = IslandInviteCard(code: "012345abcdef", label: "Mac", qrPng: "")
        precondition(share.link?.absoluteString == "https://island.nosce.xyz/invite?invite=012345abcdef")
        precondition(IslandInviteCard(code: nil, label: nil, qrPng: "").link?.fragment == "download")
        precondition(IslandInviteCard(code: "bad&join=1", label: nil, qrPng: "").link == nil)
        let pending = IslandBenefitCopy.invitationMessage("pending")
        precondition(pending != nil && pending != IslandBenefitCopy.invitationMessage("accepted"))
        precondition(IslandBenefitCopy.invitationMessage("rejected") != pending)
        precondition(IslandBenefitCopy.invitationMessage(nil) == nil)
        let free = IslandBenefitStatus(nosceAvailable: true, redeemAvailable: false,
                                       deviceLimit: 4, accounts: [], accessUntil: nil)
        for unlocked in [false, true] {
            let payload = """
            {"nosceAvailable":true,"redeemAvailable":false,"deviceLimit":4,
            "invitationState":"accepted","accounts":[{"id":"a","kind":"nosce","active":\(unlocked),"planName":null,
            "lifetime":\(unlocked),"inviteCode":"012345abcdef","validUntil":null,"devices":[]}],
            "accessUntil":\(unlocked ? "2000000000" : "null")}
            """
            let status = try JSONDecoder().decode(IslandBenefitStatus.self, from: Data(payload.utf8))
            precondition(status.invitationState == "accepted")
            precondition(status.accounts.first?.inviteCode == "012345abcdef")
            precondition(status.accounts.first?.lifetime == unlocked)
            store.applyDeviceAccess(status)
            precondition((observed != nil) == unlocked)
        }
        for plan in ["Plus", "Pro"] {
            let payload = """
            {"nosceAvailable":true,"redeemAvailable":false,"deviceLimit":4,
            "accounts":[{"id":"a","kind":"nosce","active":true,"planName":"\(plan)",
            "validUntil":2100000000,"devices":[{"id":"a","label":"Mac","current":true}]}],
            "accessUntil":2000000000}
            """
            let status = try JSONDecoder().decode(IslandBenefitStatus.self, from: Data(payload.utf8))
            precondition(status.accounts.first?.planName == plan)
            store.applyDeviceAccess(status)
            precondition(observed?.timeIntervalSince1970 == 2_000_000_000)
            store.profile = AccountProfile(userId: "test", storeLinked: true, pro: true,
                                           expiresAt: 2_050_000_000, verificationEnabled: true,
                                           purchaseEnabled: false, productIds: [], privacyURL: nil, termsURL: nil)
            let local = status.accounts[0].devices[0]
            store.applyDeviceAccess(free)
            // A stale confirmation must never unlink the next session.
            do {
                try await store.removeDevice(accountID: status.accounts[0].id, device: local)
                preconditionFailure("A stale sign-out must be rejected before contacting the service")
            } catch ServiceError.unavailable(404) {}
            precondition(store.deviceAccess == free && observed == nil)
            store.profile = nil
            precondition(observed == nil)
        }
        print("Telegram session, Plus, Pro, removal and Mac purchase isolation passed")
    }
}
