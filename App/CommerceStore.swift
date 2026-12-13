import Foundation
import Combine
import StoreKit
import SwiftUI

struct AccountProfile: Decodable {
    let userId: String
    let storeLinked: Bool
    let pro: Bool
    let expiresAt: Double?
    let verificationEnabled: Bool
    let purchaseEnabled: Bool
    let productIds: [String]
    let privacyURL: String?
    let termsURL: String?
}

@MainActor final class CommerceStore: ObservableObject {
    var onAccessChange: ((Date?) -> Void)?
    @Published var profile: AccountProfile? { didSet { onAccessChange?(accessExpiry) } }
    @Published private(set) var deviceAccess: IslandBenefitStatus? {
        didSet { onAccessChange?(accessExpiry) }
    }
    var accessExpiry: Date? {
        let original = profile?.pro == true ? profile?.expiresAt : nil
        return [original, deviceAccess?.accessUntil].compactMap { $0 }.max().map(Date.init(timeIntervalSince1970:))
    }
    func applyDeviceAccess(_ status: IslandBenefitStatus) {
        deviceAccess = status
    }
    func refreshDeviceAccess(interactive: Bool = false) async throws {
        let previous = deviceAccess
        let result = try await api.benefits(interactive: interactive)
        // An explicit link or removal may have completed during this read.
        if previous == deviceAccess { applyDeviceAccess(result) }
    }
    @Published var products: [Product] = []
    @Published var busy = false
    @Published var notice: String?
    let api: NosceAPI
    private var updates: Task<Void, Never>?
    private var started = false
    private var refreshTask: Task<Void,Never>?
    init(api: NosceAPI) { self.api = api }
    func start() async {
        if !started {
            started = true
            updates = Task { [weak self] in
                for await result in StoreKit.Transaction.updates {
                    guard let self, !Task.isCancelled else { return }
                    do { try await self.deliver(result) }
                    catch { self.notice = tr("购买验证尚未完成，请稍后点击恢复购买。", "Purchase verification is pending. Please restore purchases later.") }
                }
            }
        }
        await refresh()
        if profile?.storeLinked == true { await synchronize() }
    }
    func refresh() async {
        if let refreshTask { await refreshTask.value; return }
        let task=Task { @MainActor in
            do {
                try? await self.refreshDeviceAccess()
                self.profile = try await self.api.profile()
                if self.profile?.verificationEnabled == true { try await self.linkStore() }
                if let profile=self.profile, profile.purchaseEnabled, profile.storeLinked {
                    self.products = try await Product.products(for:profile.productIds).filter { product in
                        guard product.type == .autoRenewable, let period = product.subscription?.subscriptionPeriod else { return false }
                        return period.value == 1 && (period.unit == .month || period.unit == .year)
                    }.sorted { ($0.subscription?.subscriptionPeriod.unit == .month ? 0 : 1) < ($1.subscription?.subscriptionPeriod.unit == .month ? 0 : 1) }
                } else { self.products = [] }
            } catch { self.products = [] }
        }
        refreshTask=task
        await task.value
        refreshTask=nil
    }
    private func linkStore() async throws {
        let result = try await AppTransaction.shared
        guard case .verified = result else { throw ServiceError.unavailable(422) }
        // StoreKit verifies this device's App Store identity. No separate app login.
        profile = try await api.linkAppStore(result.jwsRepresentation)
    }
    func purchase(_ product: Product) async {
        guard !busy else { return }
        busy = true
        notice = nil
        defer { busy = false }
        await refresh()
        guard let profile, profile.storeLinked, profile.purchaseEnabled,
              profile.productIds.contains(product.id), products.contains(where: { $0.id == product.id }),
              let token = UUID(uuidString:profile.userId) else {
            notice = tr("购买服务暂不可用，请稍后重试。", "Purchases are temporarily unavailable. Please try again later.")
            return
        }
        do {
            switch try await product.purchase(options:[.appAccountToken(token)]) {
            case .success(let result): try await deliver(result)
            case .pending: notice = tr("购买等待批准，批准后将自动更新。", "Purchase is awaiting approval. Access updates after approval.")
            case .userCancelled: break
            @unknown default: notice = tr("购买状态待确认。", "Purchase status is pending.")
            }
        } catch { notice = error.localizedDescription }
    }
    private func deliver(_ result: VerificationResult<StoreKit.Transaction>) async throws {
        guard case .verified(let transaction) = result else { throw ServiceError.unavailable(422) }
        if profile?.storeLinked != true { await refresh() }
        guard let profile, profile.storeLinked else { throw ServiceError.credentials }
        guard profile.productIds.contains(transaction.productID) else { return }
        // Never finish before the server verifies and records the transaction.
        self.profile = try await api.submitPurchase(result.jwsRepresentation)
        await transaction.finish()
    }
    func synchronize() async {
        guard profile?.storeLinked == true else { return }
        do {
            for await result in StoreKit.Transaction.currentEntitlements { try await deliver(result) }
            for await result in StoreKit.Transaction.unfinished { try await deliver(result) }
            await refresh()
        } catch { notice = error.localizedDescription }
    }
    func restore() async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        do {
            notice = nil
            #if os(macOS)
            try await api.authorizeInstallation()
            #endif
            await refresh()
            guard profile?.verificationEnabled == true else {
                notice = tr("购买服务暂不可用，请稍后重试。", "Purchases are temporarily unavailable. Please try again later.")
                return
            }
            try await AppStore.sync()
            try await linkStore()
            await synchronize()
            if notice == nil { notice = profile?.pro == true ? tr("购买已恢复。", "Purchases restored.") : tr("没有可恢复的有效购买。", "No active purchases to restore.") }
        }
        catch { notice = error.localizedDescription }
    }
    // Keep the one-time link in memory only, including while navigating between tabs.
    @Published var pendingLogin: IslandBenefitLogin?
    func clearLocalProfile() {
        pendingLogin = nil
        UserDefaults.standard.removeObject(forKey: "islandDeviceLoginUntilV2")
        deviceAccess = nil
        profile = nil
        products = []
        notice = nil
    }
}

struct IslandBenefitLogin: Decodable {
    let url: URL
    let expiresAt: Double
    let code: String
    let qrPng: String?

    var qrImage: Image? {
        guard let qrPng, let data = Data(base64Encoded: qrPng) else { return nil }
        #if os(macOS)
        return NSImage(data: data).map { Image(nsImage: $0) }
        #else
        return UIImage(data: data).map { Image(uiImage: $0) }
        #endif
    }
}

struct IslandBenefitStatus: Decodable, Equatable {
    struct Account: Decodable, Identifiable, Equatable {
        struct Device: Decodable, Identifiable, Equatable {
            let id: String
            let label: String
            let current: Bool
        }
        let id: String
        let kind: String
        let planName: String?
        let validUntil: Double?
        let active: Bool
        let devices: [Device]
    }
    let nosceAvailable: Bool
    let redeemAvailable: Bool
    let deviceLimit: Int
    let accounts: [Account]
    let accessUntil: Double?
}

enum IslandBenefitCopy {
    static var eligibility: String {
        tr("Nosce Plus 和 Pro 会员可免费激活高级权益，最多用于 4 台设备。",
           "Nosce Plus and Pro members can activate premium access on up to 4 devices at no extra cost.")
    }

    static var settingsGuide: String {
        tr("打开「设置」里的「高级权益」，用 Telegram 本机登录，或用另一台手机扫码。",
           "In Settings, open Premium access. Sign in with Telegram here or scan the QR code with another phone.")
    }

    static var serviceUnavailable: String {
        tr("权益服务暂不可用，请稍后重试。", "Access is temporarily unavailable. Try again later.")
    }
}

struct IslandBenefitSection: View {
    @ObservedObject var commerce: CommerceStore
    // Only the foreground surface should claim the one-time Telegram approval.
    var suspended = false
    @Environment(\.openURL) private var openURL
    private var status: IslandBenefitStatus? { commerce.deviceAccess }
    @State private var notice: String?
    @AppStorage("islandDeviceLoginUntilV2") private var deadlineSeconds: Double = 0
    private var expires: Date? {
        get { deadlineSeconds > 0 ? Date(timeIntervalSince1970: deadlineSeconds) : nil }
        nonmutating set { deadlineSeconds = newValue?.timeIntervalSince1970 ?? 0 }
    }
    @State private var code = ""
    @State private var busy = false

    private var label: String {
        #if os(macOS)
        "Mac"
        #else
        "iOS"
        #endif
    }

    @State private var needsAuthorization = false
    @State private var switching = false
    private var active: Bool { status?.accounts.contains(where: \.active) == true }

    private func signInButton(qr: Bool) -> some View {
        Button {
            Task { await start(qr: qr) }
        } label: {
            HStack(spacing: 6) {
                Image(systemName: qr ? "qrcode" : "paperplane.fill")
                Text(qr ? tr("扫码登录", "Scan QR") : tr("本机登录", "This device"))
                    .multilineTextAlignment(.center)
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(qr ? Color.primary : Color(red: 0.05, green: 0.17, blue: 0.18))
            .padding(.horizontal, 6).frame(maxWidth: .infinity, minHeight: 44)
            .background(qr ? Color.clear : Color(red: 0.32, green: 0.88, blue: 0.69),
                        in: RoundedRectangle(cornerRadius: 11))
            .overlay(RoundedRectangle(cornerRadius: 11).stroke(qr ? Color.secondary.opacity(0.4) : .clear))
            .contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(busy)
    }

    private func confirmation(until deadline: Date) -> some View {
        VStack(spacing: 10) {
            if let qr = commerce.pendingLogin?.qrImage {
                qr.resizable().interpolation(.none).scaledToFit().frame(width: 184, height: 184)
                    .padding(4).background(.white, in: RoundedRectangle(cornerRadius: 12))
                    .accessibilityLabel(tr("扫码登录", "Scan QR"))
                Text(tr("用另一台手机扫码，在 Telegram 中核对并确认。", "Scan with another phone and confirm the code in Telegram."))
            } else {
                Text(tr("请在 Telegram 中核对并确认。", "Check the code and confirm in Telegram."))
            }
            HStack(spacing: 8) {
                if let check = commerce.pendingLogin?.code {
                    Text(tr("核对码", "Code")).foregroundStyle(.secondary)
                    Text(check).font(.system(.headline, design: .monospaced)).tracking(2)
                }
                TimelineView(.periodic(from: .now, by: 1)) { time in
                    let left = max(0, Int(ceil(deadline.timeIntervalSince(time.date))))
                    Text(String(format: "%02d:%02d", left / 60, left % 60))
                        .monospacedDigit().foregroundStyle(.secondary)
                }
            }
            Button(tr("取消登录", "Cancel sign-in")) { Task { await cancelLogin() } }
                .buttonStyle(.borderless).disabled(busy)
        }.font(.subheadline).multilineTextAlignment(.center)
            .frame(maxWidth: .infinity).padding(.vertical, 6)
    }

    var body: some View {
        Section(tr("高级权益", "Premium access")) {
            if needsAuthorization {
                Text(tr("更新后，macOS 可能要求授权读取本机登录凭证。行情可直接使用。", "After an update, macOS may ask to access your saved sign-in. Quotes work without it."))
                    .font(.caption).foregroundStyle(.secondary)
                Button(tr("恢复本机登录", "Restore saved sign-in")) {
                    Task { await load(interactive: true) }
                }.disabled(busy)
            } else if let expires {
                confirmation(until: expires)
            } else if status?.nosceAvailable == true {
                if !active || switching {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Text(tr("用 Telegram 登录 Nosce", "Sign in to Nosce with Telegram")).font(.headline)
                            Spacer()
                            if busy { ProgressView().controlSize(.small) }
                            if active {
                                Button(tr("取消", "Cancel")) { switching = false }.buttonStyle(.borderless).disabled(busy)
                            }
                        }
                        Text(IslandBenefitCopy.eligibility).font(.subheadline).foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                        HStack(spacing: 10) { signInButton(qr: false); signInButton(qr: true) }
                    }.padding(.vertical, 5)
                }
            } else if status != nil {
                Text(tr("Nosce 会员登录尚未开放。", "Nosce member sign-in is not available yet."))
                    .font(.caption).foregroundStyle(.secondary)
            } else if notice == nil {
                ProgressView(tr("正在检查高级权益…", "Checking premium access…")).controlSize(.small)
            } else {
                Button(tr("重试", "Retry")) { Task { await load() } }.disabled(busy)
            }
            #if os(macOS)
            if status?.redeemAvailable == true {
                TextField(tr("兑换码", "Redemption code"), text: $code)
                Button(tr("兑换权益", "Redeem access")) {
                    Task {
                        await update {
                            let result = try await commerce.api.redeemBenefit(code: code, label: label)
                            code = ""
                            return result
                        }
                    }
                }.disabled(busy || code.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            #endif
            if let notice { Text(notice).font(.caption).foregroundStyle(.secondary) }
            ForEach(status?.accounts ?? []) { account in
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Text("NOSCE  ·  ISLAND").font(.caption.weight(.bold)).tracking(1.6)
                        Spacer()
                        Image(systemName: "crown.fill").font(.title2)
                    }.foregroundStyle(Color(red: 0.97, green: 0.85, blue: 0.62))
                    Text(account.planName.map { "Nosce " + $0 } ?? tr("Nosce 会员", "Nosce membership"))
                        .font(.system(size: 26, weight: .semibold, design: .rounded))
                    if account.active, let until = account.validUntil {
                        Text(tr("有效至 ", "Active through ") + Date(timeIntervalSince1970: until).formatted(date: .abbreviated, time: .shortened))
                            .font(.caption).foregroundStyle(.white.opacity(0.8))
                    }
                }.padding(16).foregroundStyle(.white)
                    .background(LinearGradient(colors: [Color(red: 0.04, green: 0.14, blue: 0.17),
                        Color(red: 0.08, green: 0.29, blue: 0.28)], startPoint: .leading, endPoint: .bottomTrailing),
                        in: RoundedRectangle(cornerRadius: 15))
                    .overlay(RoundedRectangle(cornerRadius: 15).stroke(.yellow.opacity(0.22)))
                HStack {
                    Text(tr("已激活设备", "Active devices") + "  \(account.devices.count)/\(status?.deviceLimit ?? 4)")
                        .font(.subheadline.weight(.semibold))
                    Spacer()
                    if account.active && !switching && expires == nil {
                        Button(tr("切换账号", "Switch account")) { switching = true }.buttonStyle(.borderless)
                    }
                }
                if !account.active {
                    Text(tr("权益未生效", "Access is inactive")).font(.caption)
                }
                ForEach(account.devices) { device in
                    HStack {
                        Text(device.label + (device.current ? " · " + tr("本机", "This device") : ""))
                        Spacer()
                        Button(tr("移除", "Remove")) {
                            Task {
                                await update {
                                    try await commerce.api.removeBenefitDevice(account: account.id, device: device.id)
                                }
                            }
                        }.buttonStyle(.borderless).disabled(busy || expires != nil)
                    }
                }
            }
        }
        .task(id: suspended) { if !suspended { await load() } }
        .task(id: suspended || needsAuthorization ? nil : expires) {
            if !suspended && !needsAuthorization { await checkLogin() }
        }
    }

    private func load(interactive: Bool = false) async {
        guard !busy else { return }
        busy = true
        notice = nil
        defer { busy = false }
        do {
            try await commerce.refreshDeviceAccess(interactive: interactive)
            needsAuthorization = false
        } catch ServiceCredentials.Failure.authorizationRequired {
            needsAuthorization = true
        } catch {
            if !Task.isCancelled {
                needsAuthorization = false
                notice = IslandBenefitCopy.serviceUnavailable
            }
        }
    }

    private func start(qr: Bool) async {
        guard !busy, expires == nil else { return }
        busy = true
        defer { busy = false }
        notice = nil
        do {
            let login = try await commerce.api.startNosceLink(label: label, qr: qr)
            guard login.url.scheme == "https", login.url.host == "t.me",
                  !qr || login.qrImage != nil else { throw ServiceError.configuration }
            commerce.pendingLogin = login
            expires = Date(timeIntervalSince1970: login.expiresAt)
            if !qr {
                openURL(login.url) { accepted in
                    if !accepted && commerce.pendingLogin?.url == login.url {
                        notice = tr("无法打开 Telegram，请改用扫码登录。", "Could not open Telegram. Try QR sign-in.")
                        endLogin()
                    }
                }
            }
        } catch { notice = IslandBenefitCopy.serviceUnavailable }
    }

    private func endLogin() {
        commerce.pendingLogin = nil
        expires = nil
        switching = false
    }

    private func cancelLogin() async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        do {
            try await commerce.api.cancelNosceLink()
            endLogin()
            notice = nil
            try await commerce.refreshDeviceAccess()
        } catch { notice = IslandBenefitCopy.serviceUnavailable }
    }

    private func checkLogin() async {
        guard let deadline = expires else { return }
        while !Task.isCancelled && Date() < deadline {
            do {
                let result = try await commerce.api.finishNosceLink()
                guard expires == deadline else { return }
                commerce.applyDeviceAccess(result)
                notice = nil
                endLogin()
                return
            } catch {
                guard expires == deadline, !Task.isCancelled else { return }
                switch error {
                case ServiceCredentials.Failure.authorizationRequired:
                    needsAuthorization = true
                    return
                case ServiceError.unavailable(404):
                    notice = nil
                case ServiceError.unavailable(410):
                    notice = tr("登录已取消或过期，请重新登录。", "Sign-in canceled or expired. Try again.")
                    endLogin()
                    return
                case ServiceError.unavailable(403):
                    notice = tr("尚未检测到有效的 Nosce Pro 或 Plus 会员。", "No active Nosce Pro or Plus membership was found.")
                    endLogin()
                    return
                case ServiceError.unavailable(409):
                    show(error)
                    endLogin()
                    return
                default:
                    notice = IslandBenefitCopy.serviceUnavailable
                }
            }
            do { try await Task.sleep(for: .seconds(3)) } catch { return }
        }
        if !Task.isCancelled && expires == deadline {
            endLogin()
            notice = tr("登录已过期，请重新登录。", "Sign-in expired. Please sign in again.")
        }
    }

    private func update(_ action: () async throws -> IslandBenefitStatus) async {
        busy = true
        defer { busy = false }
        notice = nil
        do {
            commerce.applyDeviceAccess(try await action())
        } catch { show(error) }
    }

    private func show(_ error: Error) {
        switch error {
        case ServiceError.unavailable(409):
            notice = tr("已达设备上限，请先在已激活的设备上移除一台。", "Device limit reached. Remove a device from an activated installation first.")
        case ServiceError.unavailable(404):
            notice = tr("兑换码无效或权益已失效。", "The code is invalid or access has expired.")
        default:
            notice = IslandBenefitCopy.serviceUnavailable
        }
    }
}
