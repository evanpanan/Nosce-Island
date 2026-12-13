import Foundation

@main struct DeviceAccessChecks {
    @MainActor static func main() throws {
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
        let free = IslandBenefitStatus(nosceAvailable: true, redeemAvailable: false,
                                       deviceLimit: 4, accounts: [], accessUntil: nil)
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
            store.applyDeviceAccess(free)
            precondition(observed?.timeIntervalSince1970 == 2_050_000_000)
            store.profile = nil
            precondition(observed == nil)
        }
        print("Plus, Pro, removal and independent purchase access passed")
    }
}
