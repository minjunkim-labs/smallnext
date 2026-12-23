import Foundation
import SmallnextCore
import SwiftUI

/// 서버 AI로 목표·자료를 보내기 전의 명시 동의다(App Review 5.1.2(i)).
enum AIConsent {
    static let key = "ai_transfer_consent"

    static func privacyPolicyURL(info: [String: Any] = Bundle.main.infoDictionary ?? [:]) -> URL? {
        guard let value = info["SmallnextPrivacyPolicyURL"] as? String, !value.contains("$("),
              let url = URL(string: value), url.scheme?.lowercased() == "https",
              !(url.host ?? "").isEmpty, url.user == nil, url.password == nil else { return nil }
        return url
    }
}

/// 동의가 없으면 서버로 보내지 않는다. 화면 게이트와 별개로 요청마다 다시 확인한다.
struct ConsentGatedProvider: ActionSuggestionProvider {
    let base: any ActionSuggestionProvider

    func suggest(_ request: SuggestionRequest) async throws -> SuggestionCandidate {
        guard UserDefaults.standard.bool(forKey: AIConsent.key) else { throw SuggestionFailure.unavailable }
        return try await base.suggest(request)
    }
}

struct AIConsentView: View {
    let agree: () -> Void
    /// 동의 없이도 기기의 목표와 기록을 지울 수 있게 한다.
    let deleteLocalData: () throws -> Void
    /// 서버에 익명 계정이 남아 있을 때만 있다.
    let deleteAccount: (() async throws -> Void)?
    let hasLocalData: Bool
    @State private var confirmingDeletion = false
    @State private var deleting = false
    @State private var accountDeleted = false
    @State private var deletionMessage: String?
    @AccessibilityFocusState private var deletionMessageFocused: Bool

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                Text("AI 제안 전송 동의").fireflyFont(.screenTitle).accessibilityAddTraits(.isHeader)
                Text("작은 행동을 제안하려면 입력한 목표, 완료 조건, 자료 링크·발췌, 행동 기록과 답을 Smallnext 서버를 거쳐 Anthropic(Claude)으로 보냅니다.")
                Text("요청에는 익명 계정이 함께 쓰입니다. 이름이나 연락처는 묻지 않습니다.")
                Text("모든 행동 제안에 AI를 쓰므로 동의해야 시작할 수 있습니다. 동의 전에는 AI로 아무것도 보내지 않습니다. ‘목표’에서 언제든 동의를 철회할 수 있습니다.")
                if let url = AIConsent.privacyPolicyURL() {
                    Link(destination: url) {
                        Text("개인정보 처리방침").frame(minHeight: FireflySpacing.touchMin).contentShape(Rectangle())
                    }
                }
                Button("동의하고 계속", action: agree)
                    .disabled(deleting)
                    .buttonStyle(.fireflyPrimary)
                    .accessibilityHint("목표와 자료를 Anthropic으로 보내는 데 동의합니다.")
                if hasLocalData || hasAccount {
                    Button(hasAccount ? "목표·기록과 익명 계정 삭제" : "이 기기의 목표와 기록 삭제", role: .destructive) {
                        confirmingDeletion = true
                    }
                    .disabled(deleting)
                    .buttonStyle(.fireflyDestructive)
                }
                if deleting { ProgressView("삭제하는 중") }
                if let deletionMessage {
                    Text(deletionMessage)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityFocused($deletionMessageFocused)
                }
            }
            .padding(FireflySpacing.screenX)
            .frame(maxWidth: FireflySpacing.contentMaxWidth, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .background(FireflyColor.night)
        .task(id: deleting) {
            // 삭제를 시작하면 초점을 옮기지 않고 알린다. 알림이 닫히는 동안의 안내는 VoiceOver가 놓칠 수 있어 닫힌 뒤에 읽는다.
            // 그 전에 삭제가 끝나면 취소돼 결과 문구만 읽힌다.
            guard deleting, (try? await Task.sleep(for: .milliseconds(500))) != nil else { return }
            AccessibilityNotification.Announcement("삭제하는 중").post()
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            Color.clear.frame(height: 0).background(FireflyColor.night)
        }
        .alert(hasAccount ? "목표·기록과 익명 계정을 삭제할까요?" : "이 기기의 목표와 기록을 삭제할까요?",
               isPresented: $confirmingDeletion) {
            Button("삭제", role: .destructive) { Task { await delete() } }
            Button("취소", role: .cancel) { }
        } message: {
            Text(hasAccount
                 ? "모든 목표의 행동·결과·입력·완료 기록과 작성 중인 목표를 지우고, 서버의 익명 계정과 AI 사용 횟수도 지워요. 삭제 후에는 복구할 수 없어요."
                 : "모든 목표의 행동·결과·입력·완료 기록과 작성 중인 목표를 지워요. 삭제 후에는 복구할 수 없어요.")
        }
    }

    private var hasAccount: Bool { deleteAccount != nil && !accountDeleted }

    /// 기기의 기록을 먼저 지운다. 계정 삭제가 실패해도 버튼이 남아 다시 시도할 수 있다.
    private func delete() async {
        deletionMessageFocused = false
        deleting = true
        defer {
            deleting = false
            // 알림이 닫히는 동안의 안내는 VoiceOver가 놓칠 수 있어 결과 문구로 초점을 옮긴다.
            DispatchQueue.main.async { deletionMessageFocused = true }
        }
        do { try deleteLocalData() } catch {
            deletionMessage = "삭제하지 못했어요. 다시 시도해 주세요."
            return
        }
        guard hasAccount, let deleteAccount else {
            deletionMessage = "이 기기의 목표와 기록을 삭제했어요."
            return
        }
        do {
            try await deleteAccount()
            accountDeleted = true
            deletionMessage = "목표·기록과 익명 계정을 삭제했어요."
        } catch {
            deletionMessage = "이 기기의 목표와 기록은 삭제했지만 서버의 익명 계정은 삭제하지 못했어요. 잠시 후 다시 시도해 주세요."
        }
    }
}
