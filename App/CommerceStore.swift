import Foundation
import Combine
#if !os(macOS)
import StoreKit
#endif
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
        didSet { onAccessChange?(accessExpiry); reconcileWatchlist() }
    }
    // A device binding has a different public ID after a change of account.
    var readFavorites: (() -> [String])?
    var applyFavorites: (([String]) -> Bool)?
    private var syncingFavorites = false
    private var favoritesChanged = false

    func reconcileWatchlist() {
        guard let local = readFavorites?(), let applyFavorites else { return }
        let defaults = UserDefaults.standard
        let owner = "island.watchlist.owner", base = "island.watchlist.base", guest = "island.watchlist.guest"
        let previous = defaults.string(forKey: owner)
        let account = deviceAccess?.accounts.first?.id
        if previous != account {
            // Only import the original guest list once. Signing in again must not revive deletions.
            let firstImport = defaults.object(forKey: guest) == nil && previous == nil
            if previous == nil { defaults.set(local, forKey: guest) }
            if !firstImport {
                let fallback = account == nil ? defaults.stringArray(forKey: guest) ?? ["hl:BTC"] : ["hl:BTC"]
                guard local == fallback || applyFavorites(fallback) else { return }
            }
            defaults.set(account, forKey: owner)
            defaults.removeObject(forKey: base)
        }
        guard let account, let items = readFavorites?() else { return }
        if syncingFavorites { favoritesChanged = true; return }
        syncingFavorites = true
        let baseline = defaults.stringArray(forKey: base)
        Task { [weak self] in
            guard let self else { return }
            defer {
                self.syncingFavorites = false
                if self.favoritesChanged {
                    self.favoritesChanged = false
                    self.reconcileWatchlist()
                }
            }
            // On failure retain the last acknowledged snapshot and retry on the next refresh.
            guard let remote = try? await self.api.syncWatchlist(account: account, base: baseline, items: items),
                  self.deviceAccess?.accounts.first?.id == account,
                  defaults.string(forKey: owner) == account else { return }
            if self.readFavorites?() != items {
                defaults.set(items, forKey: base)
                self.favoritesChanged = true
            } else if !remote.isEmpty, remote == items || applyFavorites(remote) {
                defaults.set(remote, forKey: base)
            }
        }
    }

    var accessExpiry: Date? {
        #if os(macOS)
        return deviceAccess?.accessUntil.map(Date.init(timeIntervalSince1970:))
        #else
        let original = profile?.pro == true ? profile?.expiresAt : nil
        return [original, deviceAccess?.accessUntil].compactMap { $0 }.max().map(Date.init(timeIntervalSince1970:))
        #endif
    }
    func applyDeviceAccess(_ status: IslandBenefitStatus) {
        deviceAccess = status
    }
    func refreshDeviceAccess() async throws {
        let previous = deviceAccess
        let result = try await api.benefits()
        // An explicit link or removal may have completed during this read.
        if previous == deviceAccess { applyDeviceAccess(result) }
    }
    // Sign out by releasing only this binding. Keep the installation identity
    // so a later login can recover an invitation earned on this device.
    func removeDevice(accountID: String, device: IslandBenefitStatus.Account.Device) async throws {
        guard deviceAccess?.accounts.first(where: { $0.id == accountID })?.devices.contains(device) == true else {
            throw ServiceError.unavailable(404)
        }
        let result = try await api.removeBenefitDevice(account: accountID, device: device.id)
        applyDeviceAccess(result)
    }

    #if os(macOS)
    let api: NosceAPI
    init(api: NosceAPI) { self.api = api }
    func start() async { await refresh() }
    func refresh() async { try? await refreshDeviceAccess() }
    #else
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
    #endif
    // Keep the one-time link in memory only, including while navigating between tabs.
    @Published var pendingLogin: IslandBenefitLogin?
    func clearLocalProfile() {
        pendingLogin = nil
        #if os(macOS)
        UserDefaults.standard.removeObject(forKey: "macTelegramLoginUntil")
        #else
        UserDefaults.standard.removeObject(forKey: "islandDeviceLoginUntilV2")
        #endif
        deviceAccess = nil
        profile = nil
        #if !os(macOS)
        products = []
        notice = nil
        #endif
    }
}

struct IslandBenefitLogin: Decodable {
    let url: URL
    let expiresAt: Double
    let code: String
    let qrPng: String?

    var qrImage: Image? { islandQRImage(qrPng) }
}

private func islandQRImage(_ encoded: String?) -> Image? {
    guard let encoded, let data = Data(base64Encoded: encoded) else { return nil }
    #if os(macOS)
    return NSImage(data: data).map { Image(nsImage: $0) }
    #else
    return UIImage(data: data).map { Image(uiImage: $0) }
    #endif
}

struct IslandInviteCard: Decodable {
    let code: String?
    let label: String?
    let qrPng: String
    var link: URL? {
        guard let code else { return URL(string: "https://island.nosce.xyz/#download") }
        guard code.utf8.count == 12, code.allSatisfy({ $0.isHexDigit }) else { return nil }
        return URL(string: "https://island.nosce.xyz/invite?invite=" + code)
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
        let inviteCode: String?
        let lifetime: Bool?
        let active: Bool
        let devices: [Device]
    }
    let nosceAvailable: Bool
    let redeemAvailable: Bool
    let deviceLimit: Int
    let accounts: [Account]
    let accessUntil: Double?
    var invitationState: String? = nil
}

enum IslandBenefitCopy {
    static func invitationMessage(_ state: String?) -> String? {
        switch state {
        case "pending": return tr("邀请码已保存。请在「设置 → 高级权益」用 Telegram 登录，完成邀请。",
                                  "Code saved. Sign in with Telegram in Settings → Premium access to complete the invitation.")
        case "accepted": return tr("邀请成功，好友的设备已解锁。", "Invitation confirmed. Your friend’s device is unlocked.")
        case "rejected": return tr("邀请码无效或本机不符合条件。", "Invalid code or this installation is not eligible.")
        default: return nil
        }
    }

    static var eligibility: String {
        tr("邀请 1 位新好友用 Telegram 首次登录 Island，本机永久解锁。Nosce Pro / Plus 登录后，最多 4 台设备永久解锁。",
           "Invite a friend to sign in to Island for the first time with Telegram to unlock this device for life. Nosce Pro / Plus includes lifetime access on up to four devices after sign-in.")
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
    #if os(macOS)
    @AppStorage("macTelegramLoginUntil") private var deadlineSeconds: Double = 0
    #else
    @AppStorage("islandDeviceLoginUntilV2") private var deadlineSeconds: Double = 0
    #endif
    private var expires: Date? {
        get { deadlineSeconds > 0 ? Date(timeIntervalSince1970: deadlineSeconds) : nil }
        nonmutating set { deadlineSeconds = newValue?.timeIntervalSince1970 ?? 0 }
    }
    @State private var busy = false

    private var label: String {
        #if os(macOS)
        "Mac"
        #else
        "iOS"
        #endif
    }

    @State private var invitation = ""
    @State private var switching = false
    private var active: Bool { status?.accounts.contains(where: \.active) == true }

    @State private var showingInvite = false
    @State private var inviteAfterLogin = false
    @State private var card: IslandInviteCard?
    @State private var cardFailed = false
    @State private var copied = false

    private func signInButton(qr: Bool, fromInvite: Bool = false) -> some View {
        Button {
            inviteAfterLogin = fromInvite
            if fromInvite { showingInvite = false }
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
        panel
            .task(id: suspended) { if !suspended { await load() } }
            .task(id: suspended ? nil : expires) {
                if !suspended { await checkLogin() }
            }
    }

    var inSheet = false
    @State private var pendingRemoval: Removal?
    @State private var enteringCode = false
    @FocusState private var codeFocused: Bool
    private struct Removal: Identifiable {
        let account: String
        let device: IslandBenefitStatus.Account.Device
        var id: String { device.id }
    }

    private var inviteButton: some View {
        Button {
            card = nil
            copied = false
            cardFailed = false
            showingInvite = true
        } label: {
            Label(tr("邀请好友", "Invite a friend"), systemImage: "person.badge.plus")
                .font(.subheadline.weight(.semibold)).foregroundStyle(MarketPalette.accent)
                .frame(maxWidth: .infinity, minHeight: 44)
                .background(MarketPalette.tint, in: RoundedRectangle(cornerRadius: 11))
                .contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(busy)
    }

    private func fetchCard(for account: String) async {
        cardFailed = false
        card = nil
        copied = false
        do {
            let result = try await commerce.api.invitationCard(account: account)
            guard !Task.isCancelled, status?.accounts.first?.id == account else { return }
            card = result
        } catch {
            if !Task.isCancelled { cardFailed = true }
        }
    }

    private var inviteSheet: some View {
        VStack(spacing: 16) {
            HStack {
                Text(tr("邀请好友", "Invite a friend")).font(.title2.bold())
                Spacer()
                Button(tr("完成", "Done")) { showingInvite = false }.buttonStyle(.borderless)
            }
            ScrollView {
                VStack(spacing: 14) {
                    if let account = status?.accounts.first {
                        if let card, let link = card.link {
                            if let image = islandQRImage(card.qrPng) {
                                image.resizable().interpolation(.none).scaledToFit().frame(width: 180, height: 180)
                                    .padding(6).background(.white, in: RoundedRectangle(cornerRadius: 14))
                                    .accessibilityLabel(tr("邀请好友", "Invite a friend"))
                            }
                            if let code = card.code {
                                Text(code).font(.title2.monospaced().bold()).textSelection(.enabled)
                                if let target = card.label {
                                    Text(tr("解锁设备", "Device to unlock") + " · " +
                                         (account.inviteCode == code ? tr("本机", "This device") : target))
                                        .font(.subheadline.weight(.medium)).foregroundStyle(MarketPalette.accent)
                                }
                                Text(tr("扫码下载 Island，用 Telegram 首次登录后确认邀请。", "Scan to download Island. Sign in for the first time with Telegram to confirm the invitation."))
                            } else {
                                Text(tr("邀请已确认。可继续分享下载链接。", "Invitation confirmed. You can still share the download link."))
                            }
                            HStack(spacing: 12) {
                                Button {
                                    #if os(macOS)
                                    NSPasteboard.general.clearContents()
                                    NSPasteboard.general.setString(link.absoluteString, forType: .string)
                                    #else
                                    UIPasteboard.general.string = link.absoluteString
                                    #endif
                                    copied = true
                                } label: {
                                    Label(copied ? tr("已复制", "Copied") : tr("复制链接", "Copy link"),
                                          systemImage: copied ? "checkmark" : "doc.on.doc")
                                }.buttonStyle(.bordered)
                                ShareLink(item: link) {
                                    Label(tr("分享链接", "Share link"), systemImage: "square.and.arrow.up")
                                }.buttonStyle(.borderedProminent)
                            }.controlSize(.large)
                        } else if cardFailed {
                            Text(IslandBenefitCopy.serviceUnavailable)
                            Button(tr("重试", "Retry")) { Task { await fetchCard(for: account.id) } }
                        } else {
                            ProgressView().padding(.vertical, 30)
                        }
                    } else {
                        Text(tr("登录后即可生成专属邀请卡。已在浏览器登录 Nosce？也可以直接打开官网邀请页。", "Sign in to get your invitation card. Already signed in to Nosce in your browser? Open the invitation page directly."))
                        HStack { signInButton(qr: false, fromInvite: true); signInButton(qr: true, fromInvite: true) }
                    }
                    if let url = URL(string: "https://island.nosce.xyz/invite") {
                        Link(tr("打开官网邀请页", "Open the invitation page"), destination: url)
                            .font(.callout).padding(.vertical, 4)
                    }
                }.font(.callout).multilineTextAlignment(.center).frame(maxWidth: .infinity)
            }
        }.padding(20).background(MarketPalette.paper).tint(MarketPalette.accent)
        #if os(macOS)
        .frame(width: 392, height: status?.accounts.first == nil ? 252 : 490)
        #else
        .presentationDetents([.height(status?.accounts.first == nil ? 300 : 530), .large])
        #endif
        .task(id: status?.accounts.first?.id) {
            if let account = status?.accounts.first { await fetchCard(for: account.id) }
        }
    }

    private var panel: some View {
        VStack(alignment: .leading, spacing: 16) {
            if let expires {
                confirmation(until: expires)
            } else if let status {
                if switching || status.accounts.isEmpty {
                    if status.nosceAvailable {
                        loginOptions
                        if !switching { inviteButton }
                    } else {
                        Text(tr("Nosce 会员登录尚未开放。", "Nosce member sign-in is not available yet."))
                    }
                } else {
                    ForEach(status.accounts) { account in accountPanel(account) }
                }
            } else if busy || notice == nil {
                ProgressView(tr("正在检查高级权益…", "Checking premium access…")).controlSize(.small)
            } else {
                Button(tr("重试", "Retry")) { Task { await load() } }.buttonStyle(.borderless)
                inviteButton
            }
            if expires == nil && !active && !switching {
                Divider()
                invitationEntry
            }
            if let notice = notice ?? IslandBenefitCopy.invitationMessage(status?.invitationState) {
                Text(notice).font(.callout).foregroundStyle(MarketPalette.muted)
                    .fixedSize(horizontal: false, vertical: true).textSelection(.enabled)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(inSheet ? 18 : 4)
        .background(inSheet ? MarketPalette.surface : Color.clear, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(inSheet ? MarketPalette.rule : .clear))
        .sheet(isPresented: $showingInvite) { inviteSheet }
        .alert(item: $pendingRemoval) { target in
            let local = target.device.current
            let action = local ? tr("退出登录", "Sign out") : tr("移除", "Remove")
            return Alert(title: Text(local ? tr("退出本机登录？", "Sign out on this device?")
                                          : tr("移除设备", "Remove device") + " · " + target.device.label),
                         message: Text(local
                            ? tr("仅退出本机的 Nosce 账号，自选和设置会保留，其他设备不受影响。", "Only this device will be signed out of Nosce. Your watchlist, settings and other devices are unaffected.")
                            : tr("这台设备需要重新登录才能使用高级权益。", "This device will need to sign in again for premium access.")),
                         primaryButton: .destructive(Text(action)) { Task { await remove(target) } },
                         secondaryButton: .cancel(Text(tr("取消", "Cancel"))))
        }
    }

    private var loginOptions: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack {
                Text(tr("用 Telegram 登录 Nosce", "Sign in to Nosce with Telegram"))
                    .font(.system(size: inSheet ? 16 : 14, weight: .semibold))
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                if busy { ProgressView().controlSize(.small) }
                if switching {
                    Button(tr("取消", "Cancel")) { switching = false; notice = nil }
                        .buttonStyle(.borderless).disabled(busy)
                }
            }
            if !switching {
                VStack(alignment: .leading, spacing: 9) {
                    Label(tr("邀请 1 位新好友用 Telegram 首次登录 Island，本机永久解锁。", "Invite a friend to sign in to Island for the first time with Telegram to unlock this device for life."), systemImage: "person.badge.plus")
                    Label(tr("Nosce Pro / Plus 登录后，最多 4 台设备永久可用。", "Sign in with Nosce Pro or Plus for lifetime access on up to 4 devices."), systemImage: "desktopcomputer")
                }
                .font(.callout).foregroundStyle(MarketPalette.muted)
                .fixedSize(horizontal: false, vertical: true)
            }
            HStack(spacing: 10) { signInButton(qr: false); signInButton(qr: true) }
        }
    }

    private var invitationEntry: some View {
        let showField = inSheet && status?.accounts.isEmpty == true
        return VStack(alignment: .leading, spacing: 10) {
            if showField {
                Label(tr("填写好友邀请码", "Enter a friend’s code"), systemImage: "ticket")
                    .fontWeight(.medium).foregroundStyle(MarketPalette.accent)
            } else {
                Button {
                    enteringCode.toggle()
                    codeFocused = enteringCode
                } label: {
                    HStack {
                        Image(systemName: "ticket").foregroundStyle(MarketPalette.accent)
                        Text(tr("填写好友邀请码", "Enter a friend’s code")).fontWeight(.medium)
                        Spacer()
                        Image(systemName: enteringCode ? "chevron.up" : "chevron.down")
                            .font(.caption.bold()).foregroundStyle(.secondary)
                    }.contentShape(Rectangle())
                }.buttonStyle(.plain)
            }
            if showField || enteringCode {
                Text(tr("首次打开后 24 小时内填码并用 Telegram 登录。每个新账号和设备只能接受一次邀请。", "Enter the code and sign in with Telegram within 24 hours of first launch. One invitation per new account and device."))
                    .font(.caption).foregroundStyle(MarketPalette.muted).fixedSize(horizontal: false, vertical: true)
                #if os(iOS)
                let layout = AnyLayout(VStackLayout(alignment: .leading, spacing: 10))
                #else
                let layout = inSheet ? AnyLayout(HStackLayout(spacing: 8))
                                     : AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
                #endif
                layout {
                    TextField(tr("12 位邀请码", "12-character code"), text: $invitation)
                        .labelsHidden().textFieldStyle(.plain).font(.body.monospaced())
                        #if os(iOS)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .submitLabel(.done).frame(minHeight: 44)
                        #endif
                        .focused($codeFocused).onSubmit(confirmCode)
                        .padding(.horizontal, 10).frame(minWidth: 72, minHeight: 34)
                        .background(MarketPalette.paper, in: RoundedRectangle(cornerRadius: 8))
                        .overlay(RoundedRectangle(cornerRadius: 8)
                            .stroke(codeFocused ? MarketPalette.accent : MarketPalette.rule))
                        .disabled(busy)
                    Button(tr("确认邀请", "Confirm invitation"), action: confirmCode)
                        .buttonStyle(.borderedProminent).fixedSize()
                        .disabled(busy || invitation.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }.controlSize(.large)
            }
        }
    }

    private func confirmCode() {
        guard !busy, !invitation.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        let code = invitation
        busy = true
        Task {
            defer { busy = false }
            notice = await commerce.acceptInvitation(code)
        }
    }

    // Keep actions legible in the narrow sidebar and with longer translations.
    private func accountRow<L: View, R: View>(@ViewBuilder leading: () -> L,
                                             @ViewBuilder trailing: () -> R) -> some View {
        let first = leading().fixedSize()
        let last = trailing().fixedSize()
        return ViewThatFits(in: .horizontal) {
            HStack { first; Spacer(minLength: 8); last }
            VStack(alignment: .leading, spacing: 12) { first; last }
        }
    }

    private func accountPanel(_ account: IslandBenefitStatus.Account) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                Image(systemName: account.active ? "checkmark.seal.fill" : "person.crop.circle.fill")
                    .font(.title).foregroundStyle(MarketPalette.accent)
                VStack(alignment: .leading, spacing: 4) {
                    Text(account.planName.map { "Nosce " + $0 } ?? "Nosce Island")
                        .font(.title3.weight(.semibold))
                    if account.lifetime == true {
                        Text(account.inviteCode == nil ? tr("永久有效 · 最多 4 台设备", "Lifetime · Up to 4 devices") : tr("永久有效 · 仅限本机", "Lifetime · This device only"))
                    } else if account.active, let until = account.validUntil {
                        Text(tr("有效至 ", "Active through ") + Date(timeIntervalSince1970: until).formatted(date: .abbreviated, time: .shortened))
                    } else {
                        Text(tr("已登录", "Signed in"))
                    }
                }.font(.callout)
                Spacer(minLength: 0)
                if busy { ProgressView().controlSize(.small) }
            }.padding(12).background(MarketPalette.tint, in: RoundedRectangle(cornerRadius: 12))

            inviteButton
            if !account.active, let code = account.inviteCode {
                Text(tr("邀请 1 位新好友用 Telegram 首次登录 Island，本机永久解锁。其他设备需分别邀请。", "Invite a friend to sign in to Island for the first time with Telegram to unlock this device for life. Each device needs its own invitation."))
                    .fixedSize(horizontal: false, vertical: true)
                accountRow {
                    Text(code).font(.headline.monospaced()).textSelection(.enabled)
                } trailing: {
                    Button(tr("刷新权益", "Refresh access")) { Task { await load() } }
                        .buttonStyle(.borderless).disabled(busy)
                }
            }
            if account.inviteCode == nil {
                Text(tr("已激活设备", "Active devices") + "  \(account.devices.count)/\(status?.deviceLimit ?? 4)")
                    .font(.subheadline.weight(.semibold))
                ForEach(account.devices) { device in
                    HStack {
                        Label(device.label, systemImage: device.label == "Mac" ? "desktopcomputer" : "iphone")
                        Spacer()
                        if device.current {
                            Text(tr("本机", "This device")).foregroundStyle(.secondary)
                        } else {
                            Button(tr("移除", "Remove")) { pendingRemoval = Removal(account: account.id, device: device) }
                                .buttonStyle(.borderless).disabled(busy)
                        }
                    }
                }
            }
            Divider()
            accountRow {
                Button(tr("切换账号", "Switch account")) { switching = true; notice = nil }
            } trailing: {
                Button(role: .destructive) {
                    if let current = account.devices.first(where: \.current) {
                        pendingRemoval = Removal(account: account.id, device: current)
                    } else {
                        Task { await load() }
                    }
                } label: {
                    Label(tr("退出登录", "Sign out"), systemImage: "rectangle.portrait.and.arrow.right")
                }.tint(MarketPalette.loss)
            }.buttonStyle(.borderless).disabled(busy)
        }
    }

    private func remove(_ target: Removal) async {
        guard !busy, expires == nil else { return }
        busy = true
        defer { busy = false }
        notice = nil
        do {
            try await commerce.removeDevice(accountID: target.account, device: target.device)
            if target.device.current {
                endLogin()
                enteringCode = false
                invitation = ""
            }
        } catch ServiceError.unavailable(404) {
            do { try await commerce.refreshDeviceAccess() }
            catch { notice = IslandBenefitCopy.serviceUnavailable }
        } catch { show(error) }
    }

    private func load() async {
        guard !busy else { return }
        busy = true
        notice = nil
        defer { busy = false }
        do {
            try await commerce.refreshDeviceAccess()
        } catch {
            if !Task.isCancelled {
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
                notice = IslandBenefitCopy.invitationMessage(result.invitationState)
                endLogin()
                if inviteAfterLogin && !result.accounts.isEmpty {
                    inviteAfterLogin = false
                    showingInvite = true
                }
                return
            } catch {
                guard expires == deadline, !Task.isCancelled else { return }
                switch error {
                case ServiceError.credentials:
                    endLogin()
                    return
                case ServiceError.unavailable(404):
                    notice = nil
                case ServiceError.unavailable(410):
                    notice = tr("登录已取消或过期，请重新登录。", "Sign-in canceled or expired. Try again.")
                    endLogin()
                    return
                case ServiceError.unavailable(403):
                    notice = tr("当前账号无法登录。", "This account cannot sign in.")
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

    private func show(_ error: Error) {
        switch error {
        case ServiceError.unavailable(409):
            notice = tr("已达设备上限，请先在已激活的设备上移除一台。", "Device limit reached. Remove a device from an activated installation first.")
        case ServiceError.unavailable(404):
            notice = tr("权益未生效", "Access is inactive")
        default:
            notice = IslandBenefitCopy.serviceUnavailable
        }
    }
}

extension CommerceStore {
    func acceptInvitation(_ raw: String) async -> String {
        let code = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let invalid = tr("邀请码无效或本机不符合条件。", "Invalid code or this installation is not eligible.")
        guard code.count == 12, code.allSatisfy({ $0.isHexDigit }) else { return invalid }
        do {
            let state = try await api.registerOpen(code: code)
            return IslandBenefitCopy.invitationMessage(state) ?? IslandBenefitCopy.serviceUnavailable
        } catch ServiceError.unavailable(let code) where [400,409,422].contains(code) {
            return invalid
        } catch { return IslandBenefitCopy.serviceUnavailable }
    }
}

struct IslandInvitationHandler: ViewModifier {
    let commerce: CommerceStore
    @AppStorage("island.firstOpen.v1") private var recorded = false
    @State private var result: String?
    func body(content: Content) -> some View {
        content.task {
            guard !recorded else { return }
            do {
                try await commerce.api.registerOpen()
                recorded = true
            } catch ServiceError.unavailable(409) { recorded = true }
            catch { /* Retry next launch. */ }
        }
        .onOpenURL { url in
            guard url.scheme == "nosceisland", url.host == "invite" else { return }
            Task { result = await commerce.acceptInvitation(url.lastPathComponent) }
        }
        .alert("Nosce Island", isPresented: Binding(get: { result != nil }, set: { if !$0 { result = nil } })) {
            Button("OK") { result = nil }
        } message: { Text(result ?? "") }
    }
}
