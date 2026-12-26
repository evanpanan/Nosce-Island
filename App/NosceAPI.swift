import Foundation
import Security
#if os(macOS)
import LocalAuthentication
import IOKit
#endif
import CryptoKit
import Combine

struct ServerStatus: Decodable {
    let ready: Bool
    let backgroundPush: Bool
    let marketCatalog: Bool
    let stocksEnabled: Bool
    let environment: String
}
struct CatalogPage: Decodable {
    let stockStatus: String?
    let instruments: [Instrument]
    let nextOffset: Int?
    let stocksEnabled: Bool
}
struct StreamFrame: Decodable { let quotes: [IslandQuote]; let refreshAfterSeconds: Int? }

enum ServiceError: LocalizedError {
    case configuration, unavailable(Int), credentials
    var errorDescription: String? {
        switch self {
        case .configuration: return tr("行情服务暂不可用，请稍后重试。", "Market data is temporarily unavailable. Please try again later.")
        case .credentials: return tr("无法安全保存设备凭证。", "Could not securely save device credentials.")
        case .unavailable(let code): return tr("行情服务暂不可用（\(code)），请稍后重试。", "The market service is unavailable (\(code)). Please retry later.")
        }
    }
}

// Keep potentially blocking Security calls off the UI actor. A Mac beta's ad-hoc
// signature changes between releases. Never ask to unlock an old secret on a timer.
actor ServiceCredentials {
    enum Failure: Error { case authorizationRequired }
    typealias Lookup = @Sendable ([String: Any], inout CFTypeRef?) -> OSStatus
    private let lookup: Lookup

    init(lookup: @escaping Lookup = { SecItemCopyMatching($0 as CFDictionary, &$1) }) {
        self.lookup = lookup
    }

    #if os(macOS)
    private var session = [String: String]()
    private var absent = Set<String>()
    private static let buildIdentity: Data? = {
        var code: SecCode?
        var executable: SecStaticCode?
        var info: CFDictionary?
        guard SecCodeCopySelf([], &code) == errSecSuccess, let code,
              SecCodeCopyStaticCode(code, [], &executable) == errSecSuccess, let executable,
              SecCodeCopySigningInformation(executable, SecCSFlags(rawValue: kSecCSSigningInformation), &info) == errSecSuccess else { return nil }
        return (info as? [String: Any])?[kSecCodeInfoUnique as String] as? Data
    }()

    // Only a code fingerprint is stored in defaults, never an account secret.
    static func canReadSecret(interactive: Bool, current: Data?, saved: Data?) -> Bool {
        interactive || (current != nil && current == saved)
    }

    private func marker(_ service: String, _ account: String) -> String {
        "mac.keychainIdentity." + service + "." + account
    }
    #endif

    private func query(_ service: String, _ account: String, interactive: Bool) -> [String: Any] {
        var query: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service,
                                    kSecAttrAccount as String: account]
        #if os(macOS)
        if !interactive {
            let context = LAContext()
            context.interactionNotAllowed = true
            query[kSecUseAuthenticationContext as String] = context
        }
        #endif
        return query
    }

    func read(_ service: String, account: String, interactive: Bool) throws -> String? {
        #if os(macOS)
        let key = marker(service, account)
        if let existing = session[key] { return existing }
        if !interactive && absent.contains(key) { return nil }
        let readData = Self.canReadSecret(interactive: interactive, current: Self.buildIdentity,
                                          saved: UserDefaults.standard.data(forKey: key))
        if !readData && account == "installation" { throw Failure.authorizationRequired }
        #endif
        var search = query(service, account, interactive: interactive)
        search[kSecMatchLimit as String] = kSecMatchLimitOne
        #if os(macOS)
        // Metadata alone distinguishes a new user from a returning member.
        search[(readData ? kSecReturnData : kSecReturnAttributes) as String] = true
        #else
        search[kSecReturnData as String] = true
        #endif
        var result: CFTypeRef?
        let status = lookup(search, &result)
        if status == errSecItemNotFound {
            #if os(macOS)
            absent.insert(key)
            #endif
            return nil
        }
        #if os(macOS)
        guard readData, status == errSecSuccess else { throw Failure.authorizationRequired }
        #endif
        guard status == errSecSuccess, let data = result as? Data,
              let value = String(data: data, encoding: .utf8), !value.isEmpty else { throw ServiceError.credentials }
        #if os(macOS)
        session[key] = value
        UserDefaults.standard.set(Self.buildIdentity, forKey: key)
        #endif
        return value
    }

    // First launch, an incoming invite and Telegram sign-in may start together.
    func existingOrSave(_ value: String, service: String, account: String) throws -> String {
        if let existing = try read(service, account: account, interactive: false) { return existing }
        try save(value, service: service, account: account)
        return value
    }

    func save(_ value: String, service: String, account: String) throws {
        let search = query(service, account, interactive: true)
        let values: [String: Any] = [kSecValueData as String: Data(value.utf8),
                                     kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        var status = SecItemUpdate(search as CFDictionary, values as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(search.merging(values) { _, new in new } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw ServiceError.credentials }
        #if os(macOS)
        let key = marker(service, account)
        absent.remove(key)
        session[key] = value
        UserDefaults.standard.set(Self.buildIdentity, forKey: key)
        #endif
    }

    func remove(_ service: String, account: String, interactive: Bool) throws {
        #if os(macOS)
        let key = marker(service, account)
        session[key] = nil
        UserDefaults.standard.removeObject(forKey: key)
        #endif
        let status = SecItemDelete(query(service, account, interactive: interactive) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw ServiceError.credentials }
    }
}

#if os(macOS)
// An Island-only, revocable device token. Never store a Telegram or trading session here.
struct MacIslandSession {
    let directory: URL
    private var file: URL { directory.appendingPathComponent("device") }

    func read() throws -> String? {
        guard FileManager.default.fileExists(atPath: file.path) else { return nil }
        let value = try String(contentsOf: file, encoding: .utf8)
        guard value.utf8.count == 64, value.allSatisfy({ $0.isHexDigit }) else { throw ServiceError.credentials }
        return value
    }

    func save(_ value: String) throws {
        let manager = FileManager.default
        try manager.createDirectory(at: directory, withIntermediateDirectories: true,
                                    attributes: [.posixPermissions: 0o700])
        var folder = directory
        var flags = URLResourceValues()
        flags.isExcludedFromBackup = true
        try folder.setResourceValues(flags)
        try Data(value.utf8).write(to: file, options: .withoutOverwriting)
        try manager.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
    }
}
#endif

@MainActor final class NosceAPI {
    private(set) var stockStatus: String?
    var isConfigured: Bool { (try? base) != nil }
    private var registration: Task<String, Error>?
    private var token: String?
    private var base: URL {
        get throws {
            guard let raw = Bundle.main.object(forInfoDictionaryKey: "NosceAPIBaseURL") as? String,
                  let url = URL(string: raw), url.scheme == "https", let host = url.host,
                  !host.hasSuffix(".invalid"), !raw.contains("$("),
                  url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
                  url.path.isEmpty || url.path == "/" else { throw ServiceError.configuration }
            return url
        }
    }
    private let secrets = ServiceCredentials()
    private var service: String {
        get throws {
            let hostHash = SHA256.hash(data: Data(try base.absoluteString.utf8)).map { String(format: "%02x", $0) }.joined()
            return (Bundle.main.bundleIdentifier ?? "NosceIsland") + ".service." + hostHash
        }
    }
    private func forgetToken() async throws {
        token = nil
        try await secrets.remove(service, account: "installation", interactive: false)
    }
    private func credentials(interactive: Bool = false) async throws -> String {
        if let token { return token }
        if let registration { return try await registration.value }
        if let saved = try await secrets.read(service, account: "installation", interactive: interactive) {
            token = saved
            return saved
        }
        #if os(macOS)
        // Public quotes and the Telegram device flow never need an installation.
        guard interactive else { throw ServiceError.credentials }
        #endif
        if let registration { return try await registration.value }
        let requestURL = try base.appendingPathComponent("v1/installations")
        let task = Task<String, Error> {
            var request = URLRequest(url: requestURL)
            request.httpMethod = "POST"
            request.timeoutInterval = 15
            let (data, response) = try await URLSession.shared.data(for: request)
            guard let http = response as? HTTPURLResponse, http.statusCode == 201 else {
                throw ServiceError.unavailable((response as? HTTPURLResponse)?.statusCode ?? 0)
            }
            struct Installation: Decodable { let token: String }
            let value = try JSONDecoder().decode(Installation.self, from: data).token
            try await secrets.save(value, service: service, account: "installation")
            token = value
            return value
        }
        registration = task
        defer { registration = nil }
        return try await task.value
    }
    private func request(_ path: String, method: String = "GET", body: Data? = nil, allow503: Bool = false) async throws -> Data {
        for attempt in 0..<2 {
            var request = URLRequest(url: try base.appendingPathComponent(path))
            request.timeoutInterval = 15
            request.httpMethod = method
            request.cachePolicy = .reloadIgnoringLocalCacheData
            request.setValue("Bearer " + (try await credentials()), forHTTPHeaderField: "Authorization")
            if let body { request.httpBody = body; request.setValue("application/json", forHTTPHeaderField: "Content-Type") }
            let (data, response) = try await URLSession.shared.data(for: request)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            if status == 401 && attempt == 0 { try await forgetToken(); continue }
            guard (200..<300).contains(status) || (allow503 && status == 503) else { throw ServiceError.unavailable(status) }
            return data
        }
        throw ServiceError.unavailable(401)
    }
    func status() async throws -> ServerStatus {
        try JSONDecoder().decode(ServerStatus.self, from: await request("readyz", allow503: true))
    }
    func foregroundHeartbeat() async throws {
        _ = try await request("v1/presence", method: "POST")
    }
    func catalog() async throws -> ([Instrument], Bool) {
        var offset: Int? = 0
        var result: [Instrument] = []
        var stocks = false
        while let next = offset {
            // Query is assembled separately; appendingPathComponent must not escape '?'.
            var components = URLComponents(url: try base.appendingPathComponent("v1/catalog"), resolvingAgainstBaseURL: false)!
            components.queryItems = [URLQueryItem(name: "offset", value: String(next))]
            var req = URLRequest(url: components.url!)
            req.setValue("Bearer " + (try await credentials()), forHTTPHeaderField: "Authorization")
            req.timeoutInterval = 20
            let (data, response) = try await URLSession.shared.data(for: req)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            if status == 401 { try await forgetToken(); throw ServiceError.unavailable(401) }
            guard status == 200 else { throw ServiceError.unavailable(status) }
            let page = try JSONDecoder().decode(CatalogPage.self, from: data)
            result += page.instruments
            stocks = page.stocksEnabled
            stockStatus = page.stockStatus
            offset = page.nextOffset
            if let offset, offset <= next { throw ServiceError.unavailable(502) }
            if result.count > 100000 { throw ServiceError.unavailable(502) }
        }
        return (result, stocks)
    }
    func stockQuotes(symbols: [String]) async throws -> StreamFrame {
        struct Selection: Encodable { let symbols: [String] }
        var quotes: [IslandQuote] = []
        var succeeded = false
        var delay: Int?
        var failure: Error?
        var symbols = symbols
        if PersonalEquities.enabled {
            let personal = symbols.filter { PersonalEquities.ticker($0) != nil }
            symbols.removeAll { PersonalEquities.ticker($0) != nil }
            for start in stride(from: 0, to: personal.count, by: 100) {
                try Task.checkCancellation()
                do {
                    let batch = Array(personal[start..<min(start + 100, personal.count)])
                    quotes += try await PersonalEquities.snapshots(batch)
                    succeeded = true
                } catch {
                    try Task.checkCancellation()
                    failure = error
                    break
                }
            }
        }
        let direct = symbols.filter { YahooEquities($0) != nil }
        if !direct.isEmpty {
            symbols.removeAll { YahooEquities($0) != nil }
            quotes += try await YahooEquities.snapshots(direct)
            succeeded = true
        }
        let batchSize = 8
        for start in stride(from: 0, to: symbols.count, by: batchSize) {
            try Task.checkCancellation()
            let batch = Array(symbols[start..<min(start + batchSize, symbols.count)])
            do {
                let frame = try JSONDecoder().decode(StreamFrame.self, from: await request("v1/quotes", method: "POST",
                    body: JSONEncoder().encode(Selection(symbols: batch))))
                quotes.append(contentsOf: frame.quotes)
                if let refresh = frame.refreshAfterSeconds { delay = max(delay ?? 0, refresh) }
                succeeded = true
            } catch {
                try Task.checkCancellation()
                failure = error
            }
        }
        if !succeeded, let failure { throw failure }
        return StreamFrame(quotes: quotes, refreshAfterSeconds: delay)
    }
    func widgetStockAccess(symbols: [String]) async throws -> WidgetStockAccess {
        struct Selection: Encodable { let symbols: [String] }
        struct Access: Decodable { let token: String; let symbols: [String]; let expiresAt: Double; let provider: String? }
        let result = try JSONDecoder().decode(Access.self, from: await request("v1/widget-access", method: "POST",
            body: JSONEncoder().encode(Selection(symbols: symbols))))
        return WidgetStockAccess(origin: try base.absoluteString, token: result.token, symbols: result.symbols,
            expiresAt: Date(timeIntervalSince1970: result.expiresAt), provider: result.provider)
    }
    func socket(symbols: [String]) async throws -> URLSessionWebSocketTask {
        var components = URLComponents(url: try base.appendingPathComponent("v1/stream"), resolvingAgainstBaseURL: false)!
        components.scheme = "wss"
        components.queryItems = [URLQueryItem(name: "symbols", value: symbols.joined(separator: ","))]
        var request = URLRequest(url: components.url!)
        request.setValue("Bearer " + (try await credentials()), forHTTPHeaderField: "Authorization")
        let socket = URLSession.shared.webSocketTask(with: request)
        socket.resume()
        return socket
    }
    func register(activityID: String, pushToken: Data, symbols: [String], redUp: Bool) async throws {
        #if DEBUG
        let environment = "development"
        #else
        let environment = "production"
        #endif
        let body: [String: Any] = ["activity_id": activityID,
            "push_token": pushToken.map { String(format: "%02x", $0) }.joined(),
            "environment": environment, "symbols": symbols, "red_up": redUp]
        _ = try await request("v1/sessions", method: "POST", body: JSONSerialization.data(withJSONObject: body))
    }
    func unregister(activityID: String) async throws {
        _ = try await request("v1/sessions/" + activityID, method: "DELETE")
    }
    #if !os(macOS)
    func deleteInstallation() async throws {
        if try await secrets.read(service, account: deviceAccount, interactive: true) != nil {
            let status = try await benefits()
            for account in status.accounts {
                if let device = account.devices.first(where: { $0.current }) {
                    _ = try await removeBenefitDevice(account: account.id, device: device.id)
                }
            }
            try await secrets.remove(service, account: deviceAccount, interactive: true)
        }
        _ = try await request("v1/installation", method: "DELETE")
        try await forgetToken()
    }
    #endif
    func widgetEntitlementAccess() async throws -> WidgetEntitlementAccess {
        struct Grant: Decodable { let token: String; let expiresAt: Double }
        let data = try await request("v1/widget-entitlement-access", method: "POST")
        let grant = try JSONDecoder().decode(Grant.self, from: data)
        return WidgetEntitlementAccess(origin: try base.absoluteString, token: grant.token, expiresAt: Date(timeIntervalSince1970: grant.expiresAt))
    }
    func profile() async throws -> AccountProfile {
        try JSONDecoder().decode(AccountProfile.self,from:await request("v1/me"))
    }
    // Dedicated device key. Never send the Island installation token or a web cookie to Nosce.
    #if os(macOS)
    private let macSession = MacIslandSession(directory: FileManager.default.urls(for: .applicationSupportDirectory,
        in: .userDomainMask)[0].appendingPathComponent(Bundle.main.bundleIdentifier ?? "NosceIsland")
        .appendingPathComponent("Telegram", isDirectory: true))
    private func deviceToken() async throws -> String? { try macSession.read() }
    #else
    private let deviceAccount = "nosce-device-v2"
    private func deviceToken() async throws -> String? {
        try await secrets.read(service, account: deviceAccount, interactive: false)
    }
    #endif
    private func deviceRequest(_ suffix: String = "", method: String = "GET", body: Data? = nil) async throws -> Data {
        var key = try await deviceToken()
        if key == nil && (suffix == "/start" || suffix == "/open") {
            let secret = SymmetricKey(size: .bits256).withUnsafeBytes { bytes in
                bytes.map { String(format: "%02x", $0) }.joined()
            }
            #if os(macOS)
            if let existing = try macSession.read() {
                key = existing
            } else {
                try macSession.save(secret)
                key = secret
            }
            #else
            key = try await secrets.existingOrSave(secret, service: service, account: deviceAccount)
            #endif
        }
        guard let key else { throw ServiceError.credentials }
        guard let url = URL(string: "https://www.nosce.xyz/api/island/device" + suffix) else {
            throw ServiceError.configuration
        }
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 12)
        req.httpShouldHandleCookies = false
        req.httpMethod = method
        req.setValue("Bearer " + key, forHTTPHeaderField: "Authorization")
        if let body { req.httpBody = body; req.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        let (data, response) = try await URLSession.shared.data(for: req)
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard code == 200 else { throw ServiceError.unavailable(code) }
        return data
    }
    // Only send an Island-specific digest when linking or accepting an invitation.
    private func referralHash() async throws -> String {
        #if os(macOS)
        let entry = IOServiceGetMatchingService(kIOMainPortDefault, IOServiceMatching("IOPlatformExpertDevice"))
        guard entry != IO_OBJECT_NULL else { throw ServiceError.configuration }
        defer { IOObjectRelease(entry) }
        guard let identifier = IORegistryEntryCreateCFProperty(entry, "IOPlatformUUID" as CFString,
            kCFAllocatorDefault, 0)?.takeRetainedValue() as? String, !identifier.isEmpty else {
            throw ServiceError.configuration
        }
        #else
        // The installation key is already device-only and survives ordinary reinstalls.
        let identifier = try await secrets.existingOrSave(
            SymmetricKey(size: .bits256).withUnsafeBytes { Data($0).map { String(format: "%02x", $0) }.joined() },
            service: service, account: deviceAccount)
        #endif
        return SHA256.hash(data: Data(("nosce-island/referral/v1/" + identifier).utf8))
            .map { String(format: "%02x", $0) }.joined()
    }

    @discardableResult
    func registerOpen(code: String? = nil) async throws -> String? {
        var payload = [String: String]()
        if let code {
            payload = ["code": code, "deviceHash": try await referralHash()]
        }
        let data = try await deviceRequest("/open", method: "POST", body: JSONEncoder().encode(payload))
        struct Receipt: Decodable { let invitationState: String? }
        return try JSONDecoder().decode(Receipt.self, from: data).invitationState
    }

    func benefits() async throws -> IslandBenefitStatus {
        if try await deviceToken() == nil {
            return IslandBenefitStatus(nosceAvailable: true, redeemAvailable: false, deviceLimit: 4,
                                       accounts: [], accessUntil: nil)
        }
        return try JSONDecoder().decode(IslandBenefitStatus.self, from: await deviceRequest())
    }
    func syncWatchlist(account: String, base: [String]?, items: [String]) async throws -> [String] {
        struct Edit: Encodable { let account: String; let base: [String]?; let items: [String] }
        struct Snapshot: Decodable { let items: [String] }
        let body = try JSONEncoder().encode(Edit(account: account, base: base, items: items))
        do {
            let data = try await deviceRequest("/watchlist", method: "POST", body: body)
            return try JSONDecoder().decode(Snapshot.self, from: data).items
        } catch ServiceError.unavailable(422) {
            // Older account services do not know OKX. Never discard local rows or block other edits.
            let synced = items.filter { !$0.hasPrefix("okx:") }
            let previous = base?.filter { !$0.hasPrefix("okx:") }
            guard synced != items || previous != base else { throw ServiceError.unavailable(422) }
            var result = try await syncWatchlist(account: account, base: previous, items: synced)
            for (index, id) in items.enumerated() where id.hasPrefix("okx:") && !result.contains(id) {
                result.insert(id, at: min(index, result.count))
            }
            return result
        }
    }

    func invitationCard(account: String) async throws -> IslandInviteCard {
        let body = try JSONEncoder().encode(["account": account])
        let data = try await deviceRequest("/invitations", method: "POST", body: body)
        let card = try JSONDecoder().decode(IslandInviteCard.self, from: data)
        guard card.link != nil else { throw ServiceError.configuration }
        return card
    }

    func startNosceLink(label: String, qr: Bool) async throws -> IslandBenefitLogin {
        var payload = ["label": label, "mode": qr ? "qr" : "telegram"]
        payload["deviceHash"] = try? await referralHash()
        let body = try JSONEncoder().encode(payload)
        let data = try await deviceRequest("/start", method: "POST", body: body)
        return try JSONDecoder().decode(IslandBenefitLogin.self, from: data)
    }
    func cancelNosceLink() async throws {
        _ = try await deviceRequest("/cancel", method: "POST")
    }
    func finishNosceLink() async throws -> IslandBenefitStatus {
        let data = try await deviceRequest("/finish", method: "POST")
        return try JSONDecoder().decode(IslandBenefitStatus.self, from: data)
    }
    func removeBenefitDevice(account: String, device: String) async throws -> IslandBenefitStatus {
        let data = try await deviceRequest("/\(account)/\(device)", method: "DELETE")
        return try JSONDecoder().decode(IslandBenefitStatus.self, from: data)
    }
    func linkAppStore(_ signed: String) async throws -> AccountProfile {
        let body = try JSONSerialization.data(withJSONObject:["signed_app_transaction":signed])
        return try JSONDecoder().decode(AccountProfile.self,from:await request("v1/app-store/identity",method:"POST",body:body))
    }
    func submitPurchase(_ signed: String) async throws -> AccountProfile {
        let body = try JSONSerialization.data(withJSONObject:["signed_transaction":signed])
        return try JSONDecoder().decode(AccountProfile.self,from:await request("v1/purchases",method:"POST",body:body))
    }

}

struct Instrument: Codable, Identifiable, Hashable {
    let id: String
    let symbol: String
    let name: String
    let market: String
    let currency: String
    let provider: String
    let exchange: String
    let delaySeconds: Int
    let region: String
    let settlementCurrency: String
    enum CodingKeys: String, CodingKey {
        case id, symbol, name, market, currency, provider, exchange
        case delaySeconds = "delay_seconds"
        case region
        case settlementCurrency = "settlement_currency"
    }
    init(listingSymbol: String, venue: String, company: String, source: String = "sec") {
        id = "stock:\(venue):\(listingSymbol)"
        symbol = listingSymbol; name = company
        market = venue == "HKEX" ? "HK" : "US"; currency = market == "HK" ? "HKD" : "USD"
        exchange = venue; provider = source; delaySeconds = 0; region = market; settlementCurrency = ""
    }
    init(id: String) {
        if id.hasPrefix("okx:") {
            let base = String(id.dropFirst(4).prefix { $0 != "-" })
            self = Instrument(publicID: id, symbol: base, market: "Crypto", currency: "USDT", provider: "okx")
            return
        }
        if id.hasPrefix("stock:") {
            if let item = USStockDirectory.bundled.byID[id] { self = item; return }
            let parts = id.components(separatedBy: ":")
            self.id = id; symbol = parts.last ?? id; name = symbol; exchange = parts[1]
            market = exchange == "HKEX" ? "HK" : "US"; currency = market == "HK" ? "HKD" : "USD"
            provider = "directory"; delaySeconds = 0; region = market; settlementCurrency = ""
            return
        }
        self.id = id
        symbol = String(id.split(separator: ":").last ?? Substring(id))
        name = id
        market = "Crypto"; currency = "USD"; provider = "hyperliquid"; exchange = ""; delaySeconds = 0
        region = "Global"; settlementCurrency = ""
    }
    init(publicID: String, symbol: String, market: String, currency: String, provider: String, region: String = "Global", settlement: String = "") {
        id = publicID; self.symbol = symbol; name = symbol; self.market = market
        self.currency = currency; self.provider = provider; self.region = region
        settlementCurrency = settlement; exchange = ""; delaySeconds = 0
    }
    var missingPrice: String { id.hasPrefix("stock:") ? tr("暂无报价", "No quote") : "—" }
    // Only exchange-qualified cash equities. Never substitute a futures or crypto ticker.
    var chartSymbol: String? {
        guard market == "US", currency == "USD", id.hasPrefix("stock:"),
              symbol.range(of: #"^[A-Z][A-Z0-9.-]{0,15}\z"#, options: .regularExpression) != nil else { return nil }
        let venue = id.split(separator: ":").dropFirst().first.map(String.init) ?? ""
        guard ["NASDAQ", "NYSE"].contains(venue), id == "stock:\(venue):\(symbol)",
              exchange.isEmpty || exchange == venue else { return nil }
        return venue + ":" + symbol.replacingOccurrences(of: "-", with: ".")
    }
    func marketStockLabel(unavailable: Bool) -> String {
        if YahooEquities(id) != nil { return tr("查看行情", "View chart") }
        return provider == "sec" || unavailable ? missingPrice : currency
    }
    func matchesMarketSearch(_ query: String) -> Bool {
        if query.isEmpty { return true }
        if market == "HK" {
            let code = query.uppercased().replacingOccurrences(of: ".HK", with: "")
            if let number = Int(code), Int(symbol) == number { return true }
        }
        return [symbol, name, id].joined(separator: " ").localizedCaseInsensitiveContains(query)
    }
    var quoteSourceName: String {
        if id.hasPrefix("okx:") { return id.hasSuffix("-SWAP") ? "OKX Swap" : "OKX Spot" }
        if id.hasPrefix("bn:") { return "Binance Futures" }
        if id.hasPrefix("hl:") { return "Hyperliquid" }
        switch provider {
        case "alpaca": return "Alpaca IEX"
        case "twelvedata": return "Twelve Data"
        case "longbridge": return "Longbridge"
        case "sec", "directory", "eastmoney": return exchange
        default: return "—"
        }
    }
    var typeLabel: String {
        if id.hasPrefix("okx:") { return id.hasSuffix("-SWAP") ? "OKX · " + tr("永续", "Swap") : "OKX · " + tr("现货", "Spot") }
        switch market {
        case "US": return tr("美股", "US stock")
        case "HK": return tr("港股", "HK stock")
        case "Contracts": return provider == "binance" ? tr("币安股票相关合约", "Binance equity perpetual") : tr("HIP-3 合约", "HIP-3 contract")
        default: return tr("加密永续合约", "Crypto perpetual")
        }
    }
}


enum MarketSort: String, CaseIterable, Identifiable {
    case marketCap, turnover

    var stockLabel: String { self == .turnover ? tr("成交额", "Turnover") : label }

    var id: Self { self }
    var label: String {
        switch self {
        case .marketCap: return tr("市值", "Market cap")
        case .turnover: return tr("24h 成交额", "24h turnover")
        }
    }
}

@MainActor final class StockBrowser: ObservableObject {
    @Published private(set) var current: StockRankingPage?
    @Published private(set) var loading = false
    @Published private(set) var failed = false
    private var generation = 0

    func page(for market: String, by sort: MarketSort) -> StockRankingPage? {
        current?.market == market && current?.sort == sort ? current : nil
    }

    func load(_ market: String, sort: MarketSort, number: Int = 1, force: Bool = false) async {
        generation += 1
        let request = generation
        failed = false
        loading = true
        if page(for: market, by: sort) == nil { current = nil }
        let result = try? await StockRankingPage.read(market: market, sort: sort, page: number, force: force)
        guard request == generation else { return }
        loading = false
        guard !Task.isCancelled else { return }
        if let result { current = result } else { failed = true }
    }
}

struct StockRankingPage {
    let market: String
    let sort: MarketSort
    let page: Int
    let more: Bool
    let items: [Instrument]
    let metrics: MarketRankings

    init(data: Data, market: String, sort: MarketSort, page: Int) throws {
        guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let payload = root["data"] as? [String: Any],
              let rows = payload["diff"] as? [[String: Any]] else { throw URLError(.cannotParseResponse) }
        self.market = market
        self.sort = sort
        self.page = page
        more = rows.count == 100 && (payload["total"] as? Int ?? 0) > page * 100
        var caps = [String: Double](), traded = [String: Double]()
        var listings = [String: Instrument]()
        for row in rows {
            guard let code = row["f12"] as? String, let venue = row["f13"] as? Int else { continue }
            let symbol: String, exchange: String
            if market == "HK" {
                guard venue == 116, let normalized = YahooEquities.hkCode(code), normalized.count == 4 else { continue }
                exchange = "HKEX"
                symbol = normalized
            } else {
                guard venue == 105 || venue == 106 else { continue }
                exchange = venue == 105 ? "NASDAQ" : "NYSE"
                symbol = code.replacingOccurrences(of: ".", with: "-")
            }
            let item = Instrument(listingSymbol: symbol, venue: exchange, company: row["f14"] as? String ?? symbol, source: "eastmoney")
            guard YahooEquities(item.id) != nil else { continue }
            if let cap = row["f20"] as? Double, cap.isFinite, cap > 0 { caps[item.id] = cap }
            if let amount = row["f6"] as? Double, amount.isFinite, amount >= 0 { traded[item.id] = amount }
            if (sort == .marketCap ? caps : traded)[item.id] != nil { listings[item.id] = item }
        }
        guard !listings.isEmpty else { throw URLError(.cannotParseResponse) }
        metrics = MarketRankings(updatedAt: Date().timeIntervalSince1970, marketCap: caps, turnover: traded)
        items = metrics.ordered(Array(listings.values), by: sort)
    }

    static func read(market: String, sort: MarketSort, page: Int, force: Bool) async throws -> Self {
        let cache = UserDefaults.standard
        let key = "stocks-v1-\(market)-\(sort.rawValue)"
        var previous: Self?
        if page == 1, let bytes = cache.data(forKey: key) {
            let age = Date().timeIntervalSince1970 - cache.double(forKey: key + "-time")
            if (0..<1800).contains(age) {
                previous = try? Self(data: bytes, market: market, sort: sort, page: page)
                if !force, age < 300, let previous { return previous }
            }
        }
        let segment = market == "HK" ? "m:116+t:3,m:116+t:4,m:116+t:1,m:116+t:2" : "m:105,m:106"
        let field = sort == .marketCap ? "f20" : "f6"
        let url = URL(string: "https://push2.eastmoney.com/api/qt/clist/get?pn=\(page)&pz=100&po=1&np=1&fltt=2&invt=2&fid=\(field)&fs=\(segment)&fields=f12,f13,f14,f6,f20,f2")!
        do {
            let (data, response) = try await URLSession.shared.data(for: URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10))
            try Task.checkCancellation()
            guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
            let result = try Self(data: data, market: market, sort: sort, page: page)
            if page == 1 {
                cache.set(data, forKey: key)
                cache.set(result.metrics.updatedAt, forKey: key + "-time")
            }
            return result
        } catch {
            if let previous { return previous }
            throw error
        }
    }

    static func matches(_ current: Self?, catalog: [Instrument], market: String, query: String) -> [Instrument] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if term.isEmpty { return current?.items ?? [] }
        let lookup = USStockDirectory.bundled.matches(catalog: catalog, market: market, query: term)
        guard let current else { return lookup }
        var seen = Set<String>()
        let ranked = current.items.filter { $0.matchesMarketSearch(term) || $0.name.uppercased().contains(term) }
        var matches = current.metrics.ordered((ranked + lookup).filter { seen.insert($0.id).inserted }, by: current.sort)
        let exact = market == "HK" ? YahooEquities.hkCode(term) ?? term : term.hasSuffix(".US") ? String(term.dropLast(3)) : term
        if let index = matches.firstIndex(where: { $0.symbol == exact }), index > 0 {
            matches.insert(matches.remove(at: index), at: 0)
        }
        return matches
    }
}

struct MarketRankings: Codable {
    let updatedAt: TimeInterval
    let marketCap: [String: Double]
    let turnover: [String: Double]

    private static let cacheKey = "market-rankings-v1"
    private static let empty = Self(updatedAt: 0, marketCap: [:], turnover: [:])

    @MainActor static func cached() -> Self {
        guard let data = UserDefaults.standard.data(forKey: cacheKey),
              let decoded = try? JSONDecoder().decode(Self.self, from: data) else { return .empty }
        return decoded
    }

    @MainActor static func refresh(force: Bool = false) async -> Self {
        let current = cached()
        if !force, !current.marketCap.isEmpty, !current.turnover.isEmpty,
           Date().timeIntervalSince1970 - current.updatedAt < 300 { return current }
        do {
            let url = URL(string: "https://island.nosce.xyz/api/public/market-rankings")!
            let request = URLRequest(url: url, timeoutInterval: 22)
            let (data, response) = try await URLSession.shared.data(for: request)
            try Task.checkCancellation()
            guard (response as? HTTPURLResponse)?.statusCode == 200 else { return current }
            let fresh = try JSONDecoder().decode(Self.self, from: data)
            let saved = cached()
            guard fresh.updatedAt >= saved.updatedAt, !fresh.marketCap.isEmpty || !fresh.turnover.isEmpty else { return saved }
            let next = Self(updatedAt: fresh.updatedAt,
                            marketCap: fresh.marketCap.isEmpty ? saved.marketCap : fresh.marketCap,
                            turnover: fresh.turnover.isEmpty ? saved.turnover : fresh.turnover)
            UserDefaults.standard.set(try JSONEncoder().encode(next), forKey: cacheKey)
            return next
        } catch { return cached() }
    }

    func hasValues(for sort: MarketSort) -> Bool {
        !(sort == .marketCap ? marketCap : turnover).isEmpty
    }

    func value(for item: Instrument, by sort: MarketSort) -> Double? {
        let amount = (sort == .marketCap ? marketCap : turnover)[item.id]
        guard let amount, amount.isFinite, amount >= 0 else { return nil }
        return amount
    }

    func ordered(_ items: [Instrument], by sort: MarketSort) -> [Instrument] {
        items.sorted { lhs, rhs in
            let first = value(for: lhs, by: sort) ?? -1
            let second = value(for: rhs, by: sort) ?? -1
            if first != second { return first > second }
            if lhs.symbol != rhs.symbol { return lhs.symbol < rhs.symbol }
            return lhs.id < rhs.id
        }
    }

    func label(for item: Instrument, by sort: MarketSort) -> String {
        guard let amount = value(for: item, by: sort) else { return "—" }
        let currency = item.market == "HK" ? "HKD" : sort == .turnover && (item.id.hasPrefix("bn:") || item.id.hasPrefix("okx:")) ? "USDT" : "USD"
        return amount.formatted(.number.notation(.compactName).precision(.fractionLength(0...2))) + " " + currency
    }
}

// Public foreground quotes are independent of Nosce's APNs and purchase services.
// No credentials, fake quotes, local timers pretending to be live, or user setup.
@MainActor enum PublicMarketFeed {
    static func info<T: Decodable>(_ body: [String:Any], as type: T.Type) async throws -> T {
        var request = URLRequest(url:URL(string:"https://api.hyperliquid.xyz/info")!)
        request.httpMethod = "POST"
        request.httpBody = try JSONSerialization.data(withJSONObject:body)
        request.setValue("application/json",forHTTPHeaderField:"Content-Type")
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.timeoutInterval = 12
        let (data,response) = try await URLSession.shared.data(for:request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return try JSONDecoder().decode(type,from:data)
    }
    static func get(_ path: String) async throws -> Data {
        var request = URLRequest(url:URL(string:"https://fapi.binance.com" + path)!)
        request.timeoutInterval = 12; request.cachePolicy = .reloadIgnoringLocalCacheData
        let (data,response) = try await URLSession.shared.data(for:request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return data
    }
    static func hlInstrument(_ name: String, dex: String) -> Instrument {
        let coin = dex.isEmpty || name.contains(":") ? name : dex + ":" + name
        // HIP-3 can include stocks, commodities and other contracts. Do not infer an exchange-stock listing.
        return Instrument(publicID:"hl:" + coin,symbol:String(coin.split(separator:":").last ?? Substring(coin)),
            market:dex.isEmpty ? "Crypto" : "Contracts",currency:"USD",provider:"hyperliquid")
    }
    struct BinanceExchange: Decodable {
        struct Asset: Decodable {
            let symbol: String; let baseAsset: String; let status: String; let contractType: String
            let quoteAsset: String; let underlyingType: String?; let marginAsset: String?
            var instrument: Instrument? {
                guard status == "TRADING", quoteAsset == "USDT", let kind = underlyingType else { return nil }
                let equity = kind == "EQUITY" || kind == "HK_EQUITY"
                let cryptoPerpetual = kind == "COIN" && contractType == "PERPETUAL"
                let equityPerpetual = equity && ["PERPETUAL", "TRADIFI_PERPETUAL"].contains(contractType)
                guard cryptoPerpetual || equityPerpetual else { return nil }
                let number = String(symbol.dropFirst(2).dropLast(4))
                let hk = kind == "HK_EQUITY" && symbol.hasPrefix("HK") && !number.isEmpty && number.allSatisfy(\.isNumber)
                return Instrument(publicID:"bn:" + symbol,symbol:baseAsset,market:kind == "COIN" ? "Crypto" : "Contracts",
                    currency:hk ? "HKD" : "USDT",provider:"binance",region:kind == "HK_EQUITY" ? "HK" : kind == "EQUITY" ? "US" : "Global",settlement:marginAsset ?? "USDT")
            }
        }
        let symbols: [Asset]
    }
    struct BinanceMark: Decodable {
        let symbol: String; let markPrice: String; let time: Double
    }
    struct BinanceMarkReference: Sendable {
        private static let day: TimeInterval = 86_400
        private let price: Double
        private let closedAt: Date

        static func endTime(for date: Date) -> Int64 {
            let previousMinute = floor((date.timeIntervalSince1970 - day) / 60)
            return Int64(previousMinute) * 60_000 - 1
        }

        init?(data: Data, endTime: Int64) {
            guard let rows = (try? JSONSerialization.jsonObject(with: data)) as? [[Any]],
                  let candle = rows.first, candle.count > 6,
                  let closeTime = candle[6] as? Int64, closeTime == endTime,
                  let rawPrice = candle[4] as? String, let price = Double(rawPrice),
                  price.isFinite, price > 0 else { return nil }
            self.price = price
            closedAt = Date(timeIntervalSince1970: Double(closeTime) / 1000)
        }

        func change(for quote: IslandQuote) -> Double? {
            let offset = quote.updatedAt.timeIntervalSince(closedAt) - Self.day
            guard (0..<180).contains(offset) else { return nil }
            let change = (quote.price / price - 1) * 100
            return change.isFinite ? change : nil
        }
    }

    static func binanceQuote(_ item: Instrument, symbol: String, price: String, milliseconds: Double) -> IslandQuote? {
        let received = Date(), timestamp = Date(timeIntervalSince1970:milliseconds / 1000)
        guard item.id == "bn:" + symbol, let price = Double(price), price.isFinite, price > 0,
              milliseconds.isFinite, milliseconds > 0, timestamp <= received.addingTimeInterval(5) else { return nil }
        return IslandQuote(id:item.id,symbol:item.symbol,price:price,change:nil,currency:item.currency,
            updatedAt:timestamp,receivedAt:received,source:"Binance Futures",basis:"mark",delaySeconds:0,marketState:"open")
    }

    static func needsBinanceMarkSnapshot(_ quote: IslandQuote?, at now: Date) -> Bool {
        guard let quote else { return true }
        return now.timeIntervalSince(quote.updatedAt) >= 10
    }

    static func hlQuote(_ coin: String, context: HLContext) -> IslandQuote? {
        guard let price = context.price else { return nil }
        let received = Date()
        return IslandQuote(id:"hl:" + coin,symbol:String(coin.split(separator:":").last ?? Substring(coin)),
            price:price,change:context.change,currency:"USD",updatedAt:received,receivedAt:received,
            source:"Hyperliquid",basis:"mark",delaySeconds:0,marketState:"open")
    }
    static func okxDirectory() async throws -> [Instrument] {
        let ids = try await IslandMarkets.read("okx-markets", as: [String].self)
        return ids.filter { $0.range(of: #"^[A-Z0-9]{1,30}-USDT(-SWAP)?$"#, options: .regularExpression) != nil }
            .map { Instrument(id: "okx:" + $0) }
    }

    private static func okxStream(_ items: [Instrument], accept: @escaping @MainActor (IslandQuote) -> Void) async throws {
        var delay = 2
        while !Task.isCancelled {
            var received = false
            for start in stride(from: 0, to: items.count, by: 24) {
                try Task.checkCancellation()
                let batch = items[start..<min(start + 24, items.count)]
                let params = ["market":"okx", "symbols":batch.map { String($0.id.dropFirst(4)) }.joined(separator:",")]
                guard let data = try? await IslandMarkets.read("chart-quotes", params: params, as: [String:IslandMarkets.Ticker].self) else { continue }
                let now = Date()
                for item in batch {
                    guard let tick = data[String(item.id.dropFirst(4))], tick.price > 0, tick.previous > 0 else { continue }
                    let stamp = Date(timeIntervalSince1970: tick.ts / 1000)
                    guard (-5...90).contains(now.timeIntervalSince(stamp)) else { continue }
                    received = true
                    accept(IslandQuote(id:item.id, symbol:item.symbol, price:tick.price, change:(tick.price/tick.previous-1)*100,
                        currency:"USDT", updatedAt:stamp, receivedAt:now, source:item.quoteSourceName, basis:"trade", delaySeconds:0, marketState:"open"))
                }
            }
            delay = received ? 2 : min(30, delay * 2)
            try await Task.sleep(for: .seconds(delay))
        }
    }

    static func stream(_ items: [Instrument], accept: @escaping @MainActor (IslandQuote) -> Void) async throws {
        let hl = items.filter { $0.id.hasPrefix("hl:") }
        let bn = items.filter { $0.id.hasPrefix("bn:") }
        let okx = items.filter { $0.id.hasPrefix("okx:") }
        guard hl.count + bn.count + okx.count == items.count else { throw ServiceError.unavailable(422) }
        try await withThrowingTaskGroup(of:Void.self) { group in
            if !okx.isEmpty { group.addTask { try await okxStream(okx, accept:accept) } }
            if !hl.isEmpty { group.addTask { try await hyperliquid(hl,accept:accept) } }
            // Keep the combined-stream URL bounded independently of the saved watchlist.
            let batchSize = 60
            for start in stride(from: 0, to: bn.count, by: batchSize) {
                let batch = Array(bn[start..<min(start + batchSize, bn.count)])
                group.addTask { try await binance(batch, accept: accept) }
            }
            defer { group.cancelAll() }
            try await group.next()
        }
    }
    private static func hyperliquid(_ items: [Instrument], accept: @escaping @MainActor (IslandQuote) -> Void) async throws {
        @MainActor final class StreamActivity {
            var lastFrame = ContinuousClock.now
            var lastMark: [String: ContinuousClock.Instant] = [:]
        }
        let coins = Set(items.map { String($0.id.dropFirst(3)) })
        func dex(for coin: String) -> String {
            coin.contains(":") ? String(coin.split(separator: ":")[0]) : ""
        }
        func snapshot(for requested: Set<String>) async throws {
            for (venue, subset) in Dictionary(grouping: requested, by: dex(for:)) {
                guard let snapshot = try? await info(["type": "metaAndAssetCtxs", "dex": venue], as: HLSnapshot.self)
                else { continue }
                try Task.checkCancellation()
                let expected = Set(subset)
                for (asset, context) in zip(snapshot.meta.universe, snapshot.contexts) where asset.isDelisted != true {
                    let coin = String(hlInstrument(asset.name, dex: venue).id.dropFirst(3))
                    if expected.contains(coin), let quote = hlQuote(coin, context: context) { accept(quote) }
                }
            }
        }
        try await snapshot(for: coins)
        try Task.checkCancellation()
        let ws = URLSession.shared.webSocketTask(with: URL(string: "wss://api.hyperliquid.xyz/ws")!)
        ws.resume()
        try await withTaskCancellationHandler(operation: {
            defer { ws.cancel(with: .goingAway, reason: nil) }
            for coin in coins.sorted() {
                let body: [String: Any] = ["method": "subscribe", "subscription": ["type": "activeAssetCtx", "coin": coin]]
                try await ws.send(.string(String(decoding: try JSONSerialization.data(withJSONObject: body), as: UTF8.self)))
            }
            let activity = StreamActivity()
            activity.lastMark = Dictionary(uniqueKeysWithValues: coins.map { ($0, activity.lastFrame) })
            let heartbeat = Task { @MainActor in
                while !Task.isCancelled {
                    do {
                        try await Task.sleep(for: .seconds(10))
                        let now = ContinuousClock.now
                        if now - activity.lastFrame > .seconds(35) {
                            ws.cancel(with: .goingAway, reason: nil)
                            return
                        }
                        try await ws.send(.string(#"{"method":"ping"}"#))
                        let quiet = Set(activity.lastMark.filter { now - $0.value > .seconds(35) }.keys)
                        if !quiet.isEmpty { try await snapshot(for: quiet) }
                    } catch {
                        ws.cancel(with: .goingAway, reason: nil)
                        return
                    }
                }
            }
            defer { heartbeat.cancel() }
            while !Task.isCancelled {
                let frame = try await ws.receive()
                try Task.checkCancellation()
                activity.lastFrame = .now
                let message = try JSONDecoder().decode(HLMessage.self, from: bytes(frame))
                if let payload = message.data, coins.contains(payload.coin),
                   let quote = hlQuote(payload.coin, context: payload.ctx) {
                    activity.lastMark[payload.coin] = activity.lastFrame
                    accept(quote)
                }
            }
        }, onCancel: { ws.cancel(with: .goingAway, reason: nil) })
    }
    private static func binance(_ items: [Instrument], accept: @escaping @MainActor (IslandQuote) -> Void) async throws {
        var references: [String: BinanceMarkReference] = [:]
        var latestQuotes: [String: IslandQuote] = [:]
        func publish(_ mark: IslandQuote) {
            guard latestQuotes[mark.id].map({ $0.updatedAt <= mark.updatedAt }) ?? true else { return }
            var quote = mark
            quote.change = references[quote.id]?.change(for: quote)
            latestQuotes[quote.id] = quote
            accept(quote)
        }

        // Keep the 24-hour reference on the same mark-price basis as the live stream.
        let refreshReferences = Task { @MainActor in
            while !Task.isCancelled {
                let end = BinanceMarkReference.endTime(for: Date())
                await withTaskGroup(of: (String, BinanceMarkReference?).self) { group in
                    for item in items {
                        group.addTask {
                            let symbol = String(item.id.dropFirst(3))
                            let data = try? await get("/fapi/v1/markPriceKlines?symbol=\(symbol)&interval=1m&startTime=\(end - 59_999)&endTime=\(end)&limit=1")
                            return (item.id, data.flatMap { BinanceMarkReference(data: $0, endTime: end) })
                        }
                    }
                    for await (id, reference) in group {
                        guard !Task.isCancelled else { return }
                        guard let reference else { continue }
                        references[id] = reference
                        // Fill in the change even if the next mark tick hasn't arrived yet.
                        if let mark = latestQuotes[id], let change = reference.change(for: mark), change != mark.change {
                            publish(mark)
                        }
                    }
                }
                do { try await Task.sleep(for: .seconds(60)) } catch { return }
            }
        }
        defer { refreshReferences.cancel() }
        // Seed missing quotes and cover individual streams that temporarily stop sending marks.
        // A slow REST response must not delay opening the WebSocket.
        let refreshSnapshots = Task { @MainActor in
            while !Task.isCancelled {
                let now = Date()
                let missing = items.filter { needsBinanceMarkSnapshot(latestQuotes[$0.id], at: now) }
                await withTaskGroup(of: IslandQuote?.self) { group in
                    for item in missing {
                        group.addTask {
                            let symbol = String(item.id.dropFirst(3))
                            guard let data = try? await get("/fapi/v1/premiumIndex?symbol=" + symbol),
                                  let mark = try? JSONDecoder().decode(BinanceMark.self, from: data) else { return nil }
                            return await binanceQuote(item, symbol: mark.symbol, price: mark.markPrice, milliseconds: mark.time)
                        }
                    }
                    for await quote in group {
                        guard !Task.isCancelled else { return }
                        if let quote { publish(quote) }
                    }
                }
                do { try await Task.sleep(for: .seconds(5)) } catch { return }
            }
        }
        defer { refreshSnapshots.cancel() }

        // A socket failure must not cancel in-flight REST quotes, references or other batches.
        var retryDelay = 1
        while !Task.isCancelled {
            do {
                try await receiveBinanceMarks(items) { mark in
                    retryDelay = 1
                    publish(mark)
                }
            } catch {
                try Task.checkCancellation()
            }
            try await Task.sleep(for: .seconds(retryDelay))
            retryDelay = min(retryDelay * 2, 30)
        }
    }

    private static func receiveBinanceMarks(_ items: [Instrument],
                                            publish: @MainActor (IslandQuote) -> Void) async throws {
        @MainActor final class StreamActivity {
            var lastMark = ContinuousClock.now
        }

        try Task.checkCancellation()
        let streams = items.map { String($0.id.dropFirst(3)).lowercased() + "@markPrice@1s" }.joined(separator:"/")
        let ws = URLSession.shared.webSocketTask(with:URL(string:"wss://fstream.binance.com/market/stream?streams=" + streams)!)
        ws.resume()
        try await withTaskCancellationHandler(operation: {
            defer { ws.cancel(with:.goingAway,reason:nil) }
            let activity = StreamActivity()
            let watchdog = Task { @MainActor in
                while !Task.isCancelled {
                    do { try await Task.sleep(for:.seconds(5)) } catch { return }
                    if activity.lastMark.duration(to: .now) >= .seconds(20) {
                        ws.cancel(with:.goingAway,reason:nil); return
                    }
                }
            }
            defer { watchdog.cancel() }
            while !Task.isCancelled {
                let message = try await ws.receive()
                try Task.checkCancellation()
                guard let body = try JSONSerialization.jsonObject(with:bytes(message)) as? [String:Any] else { continue }
                let value = body["data"] as? [String:Any] ?? body
                guard let symbol = value["s"] as? String,let price = value["p"] as? String,
                      let stamp = value["E"] as? Double,let item = items.first(where:{ $0.id == "bn:" + symbol }),
                      let quote = binanceQuote(item,symbol:symbol,price:price,milliseconds:stamp) else { continue }
                activity.lastMark = .now
                publish(quote)
            }
        },onCancel:{ ws.cancel(with:.goingAway,reason:nil) })
    }
    private static func bytes(_ message: URLSessionWebSocketTask.Message) -> Data {
        switch message {
        case .data(let data):return data
        case .string(let text):return Data(text.utf8)
        @unknown default:return Data()
        }
    }
}

/// SEC issuer directory. Keep metadata out of quote caches and never infer a price from a listing.
struct USStockDirectory {
    static let bundled: Self = {
        guard let url = Bundle.main.url(forResource: "us_listings", withExtension: "deflate"),
              let directory = try? Self(archive: url) else { return Self(tsv: "") }
        return directory
    }()

    init(archive: URL) throws {
        let compressed = try NSData(contentsOf: archive, options: [])
        let data = try compressed.decompressed(using: .zlib)
        self.init(tsv: String(decoding: data as Data, as: UTF8.self))
    }

    let byID: [String: Instrument]
    private let index: [(item: Instrument, text: String)]
    var isEmpty: Bool { index.isEmpty }

    init(tsv: String) {
        var records: [String: Instrument] = [:]
        var entries: [(Instrument, String)] = []
        for row in tsv.split(separator: "\n") {
            let fields = row.split(separator: "\t")
            guard fields.count == 3, fields[1] == "NASDAQ" || fields[1] == "NYSE" else { continue }
            let item = Instrument(listingSymbol: String(fields[0]), venue: String(fields[1]), company: String(fields[2]))
            guard records[item.id] == nil else { continue }
            records[item.id] = item
            entries.append((item, row.uppercased()))
        }
        byID = records
        index = entries
    }

    func matches(catalog: [Instrument], market: String, query: String) -> [Instrument] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        let key = term.hasSuffix(".US") && term.count > 3 ? String(term.dropLast(3)) : term
        var results: [Instrument] = []
        var online: [String: Instrument] = [:]
        for item in catalog {
            if item.market == "US" && byID[item.id] != nil {
                online[item.id] = item
            } else if (market == "All" || item.market == market) && item.matchesMarketSearch(item.market == "US" ? key : term) {
                results.append(item)
            }
        }
        if market == "HK" || market == "All" {
            if let code = YahooEquities.hkCode(term),
               !results.contains(where: { $0.market == "HK" && Int($0.symbol) == Int(code) }) {
                results.insert(Instrument(id: "stock:HKEX:" + code), at: 0)
            }
            if market == "HK" { return results.sorted { $0.symbol < $1.symbol } }
        }
        for entry in index {
            let live = online[entry.item.id]
            if key.isEmpty || entry.text.contains(key) || live?.matchesMarketSearch(key) == true {
                results.append(live ?? entry.item)
            }
        }
        if market == "US" && results.contains(where: { $0.market == "US" && byID[$0.id] == nil }) {
            results.sort { $0.symbol < $1.symbol }
        }
        if !key.isEmpty, let exact = results.firstIndex(where: { $0.symbol == key && $0.market == "US" }), exact != 0 {
            results.insert(results.remove(at: exact), at: 0)
        }
        return results
    }
}
