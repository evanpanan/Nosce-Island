import SwiftUI

struct IslandFeedbackView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var message = ""
    @State private var contact = ""
    @State private var sending = false
    @State private var completed = false
    @State private var error = false
    @State private var submissionID = UUID()

    private var cleanMessage: String { message.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var cleanContact: String { contact.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var canSend: Bool {
        (3...1200).contains(cleanMessage.unicodeScalars.count) && cleanContact.unicodeScalars.count <= 120 && !sending
    }

    var body: some View {
        Form {
            if completed {
                Section {
                    Label(tr("感谢反馈，已收到。", "Thanks, we received your feedback."), systemImage: "checkmark.circle")
                        .foregroundStyle(MarketPalette.accent)
                    Button(tr("完成", "Done")) { dismiss() }
                }
            } else {
                Section {
                    TextEditor(text: $message)
                        .frame(minHeight: 120)
                        .disabled(sending)
                        .accessibilityLabel(tr("描述你的问题或建议", "Describe your issue or suggestion"))
                    Text("\(cleanMessage.unicodeScalars.count)/1200").font(.caption.monospacedDigit())
                        .foregroundStyle(cleanMessage.unicodeScalars.count > 1200 ? Color.red : Color.secondary)
                } header: { Text(tr("描述你的问题或建议", "Describe your issue or suggestion")) }
                Section {
                    TextField(tr("联系方式（选填）", "Contact details (optional)"), text: $contact).disabled(sending)
                    Text(tr("随反馈发送 App 版本和平台。", "Your app version and platform are sent with the feedback."))
                        .font(.caption).foregroundStyle(.secondary)
                }
                Section {
                    if error {
                        Text(tr("发送失败，内容已保留。请重试。", "Couldn’t send feedback. Your text is still here. Please try again."))
                            .foregroundStyle(.secondary)
                    }
                    Button {
                        sending = true
                        let report = Payload(id: submissionID, message: cleanMessage, contact: cleanContact)
                        Task {
                            defer { sending = false }
                            do {
                                try await report.submit()
                                completed = true
                            } catch {
                                self.error = true
                            }
                        }
                    } label: {
                        if sending { ProgressView().controlSize(.small) }
                        else { Text(tr("发送反馈", "Send feedback")) }
                    }.disabled(!canSend)
                }
            }
        }
        .interactiveDismissDisabled(sending)
        .onChange(of: message) { _ in submissionID = UUID() }
        .onChange(of: contact) { _ in submissionID = UUID() }
        .navigationTitle(tr("意见反馈", "Feedback"))
        #if os(macOS)
        .formStyle(.grouped)
        .frame(width: 455, height: 390)
        .toolbar { Button(tr("关闭", "Close")) { dismiss() }.disabled(sending) }
        #endif
    }

    private struct Payload: Encodable {
        let id: UUID
        let message: String
        let contact: String
        #if os(macOS)
        let platform = "mac"
        #else
        let platform = "ios"
        #endif
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""

        func submit() async throws {
            var request = URLRequest(url: URL(string: "https://island.nosce.xyz/v1/feedback")!, timeoutInterval: 15)
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(self)
            let (_, response) = try await URLSession.shared.data(for: request)
            guard (response as? HTTPURLResponse)?.statusCode == 201 else { throw URLError(.badServerResponse) }
        }
    }
}
