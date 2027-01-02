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

/// 동의가 없으면 서버로 보내지 않는다. 동의 시트와 별개로 요청마다 다시 확인한다.
struct ConsentGatedProvider: ActionSuggestionProvider {
    let base: any ActionSuggestionProvider

    func suggest(_ request: SuggestionRequest) async throws -> SuggestionCandidate {
        guard UserDefaults.standard.bool(forKey: AIConsent.key) else { throw SuggestionFailure.unavailable }
        return try await base.suggest(request)
    }
}

/// AI에 보내는 명령을 누른 뒤 동의를 묻는 동안의 상태다. 동의하기 전에는 누른 명령을 들고만 있고 실행하지 않는다.
struct ConsentPrompt {
    var isPresented = false
    private(set) var agreeTitle = ""
    /// 동의하고 시트가 닫히는 중이다.
    private(set) var agreed = false
    /// 보내지 않고 닫았다. 다음 명령이나 입력에서 지운다.
    private(set) var declined = false
    private var command: (@MainActor () throws -> Void)?

    mutating func ask(agreeTitle: String, command: @escaping @MainActor () throws -> Void) {
        self.agreeTitle = agreeTitle
        self.command = command
        agreed = false
        declined = false
        isPresented = true
    }

    mutating func agree() {
        agreed = true
        isPresented = false
    }

    /// 시트가 닫힌 뒤 부른다. `동의`로 닫았을 때만 누른 명령을 한 번 돌려준다. 끌어내리기를 포함한 나머지는 동의가 아니다.
    mutating func close() -> (@MainActor () throws -> Void)? {
        defer {
            command = nil
            agreed = false
        }
        guard agreed else {
            declined = true
            return nil
        }
        return command
    }

    mutating func clearNotice() { declined = false }
}

/// 처음 AI에 보내려 할 때 묻는 시트다. 동의와 `나중에`는 크기가 같다.
struct AIConsentSheet: View {
    let agreeTitle: String
    let agree: () -> Void
    let later: () -> Void
    @ScaledMetric(relativeTo: .subheadline) private var labelWidth: CGFloat = 64
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.verticalSizeClass) private var verticalSizeClass

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: FireflySpacing.content) {
                koreanText("목표를 AI에 보내도 될까요?")
                    .fireflyFont(.sheetTitle)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                row("paperplane", "보내는 것", "목표와 완료 조건, 답, 행동 기록",
                    detail: "보탠 정보: 기한, 현재 상태, 막힌 점, 시간, 자료, 새 정보")
                row("server.rack", "받는 곳", "Anthropic의 AI(Claude). Smallnext 서버를 거쳐요.")
                row("sparkles", "쓰는 곳", "지금 할 작은 행동을 제안할 때")
                koreanText("이름과 연락처 대신 익명 계정을 써요. 동의는 ‘목표’에서 언제든 철회할 수 있어요.")
                    .fireflyFont(.secondary)
                    .foregroundStyle(FireflyColor.inkSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                PrivacyPolicyLink()
                if !pinsButtons { buttons }
            }
            .padding(FireflySpacing.screenX)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if pinsButtons {
                buttons
                    .padding(.horizontal, FireflySpacing.screenX)
                    .padding(.vertical, FireflySpacing.command)
                    .background(FireflyColor.sheet)
            }
        }
        .presentationDetents(dynamicTypeSize.isAccessibilitySize || verticalSizeClass == .compact
                             ? [.large] : [.fraction(0.65), .large])
        .presentationDragIndicator(.visible)
    }

    /// 접근성 글자 크기에서는 고정한 버튼이 내용을 가려서 본문과 함께 스크롤한다.
    private var pinsButtons: Bool { !dynamicTypeSize.isAccessibilitySize }

    /// 가로 화면에서는 두 버튼을 나란히 두어 스크롤하지 않아도 함께 보인다.
    private var buttons: some View {
        let layout = pinsButtons && verticalSizeClass == .compact
            ? AnyLayout(HStackLayout(spacing: FireflySpacing.command))
            : AnyLayout(VStackLayout(spacing: FireflySpacing.command))
        return layout {
            Button(action: agree) { koreanText(agreeTitle) }
                .buttonStyle(FireflyButtonStyle(kind: .primary, height: FireflySpacing.barButton))
                .accessibilityHint("목표와 자료를 Anthropic으로 보내는 데 동의해요.")
            Button(action: later) {
                // 동의 버튼의 이름이 두 줄이 돼도 높이가 같게 그 이름만큼 자리를 잡는다.
                koreanText(agreeTitle).hidden().overlay { koreanText("나중에") }
            }
            .accessibilityLabel("나중에")
            .buttonStyle(FireflyButtonStyle(kind: .outline, height: FireflySpacing.barButton))
            .accessibilityHint("보내지 않고 돌아가요.")
        }
    }

    /// 아이콘은 읽지 않고 이름과 내용을 한 번에 읽는다. `detail`이 있으면 첫 줄을 굵게 하고 그 아래에 둔다.
    private func row(_ icon: String, _ label: String, _ value: String, detail: String? = nil) -> some View {
        let stacked = dynamicTypeSize.isAccessibilitySize
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline, spacing: FireflySpacing.command))
        return layout {
            HStack(alignment: .firstTextBaseline, spacing: FireflySpacing.compact) {
                FireflyIcon(name: icon, size: 16).imageScale(.small)
                koreanText(label)
                    .foregroundStyle(FireflyColor.inkSecondary)
                    .frame(minWidth: stacked ? nil : labelWidth, alignment: .leading)
            }
            .fireflyFont(.secondary)
            VStack(alignment: .leading, spacing: 4) {
                if let detail {
                    koreanText(value)
                        .fireflyFont(.itemValue)
                        .fixedSize(horizontal: false, vertical: true)
                    koreanText(detail)
                        .fireflyFont(.secondary)
                        .foregroundStyle(FireflyColor.inkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                } else {
                    koreanText(value).fixedSize(horizontal: false, vertical: true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
    }
}

/// 처리방침 주소가 없으면 아무것도 보이지 않는다.
struct PrivacyPolicyLink: View {
    var body: some View {
        if let url = AIConsent.privacyPolicyURL() {
            Link(destination: url) { linkLabel("개인정보 처리방침") }
        }
    }
}

@MainActor
private func linkLabel(_ title: String) -> some View {
    koreanText(title)
        .underline()
        .frame(maxWidth: .infinity, minHeight: FireflySpacing.touchMin, alignment: .leading)
        .contentShape(Rectangle())
}

/// `목표` 시트에서 여는 `AI와 내 정보` 화면의 내용이다. 제목은 화면이 보인다. 동의 여부와 관계없이 기록과 익명 계정을 지울 수 있다.
struct AIInfoSection: View {
    let consented: Bool
    let withdraw: () -> Void
    let openLicenses: () -> Void
    /// 동의 없이도 기기의 목표와 기록을 지울 수 있게 한다.
    let deleteLocalData: () throws -> Void
    /// 서버에 익명 계정이 남아 있을 때만 있다.
    let deleteAccount: (() async throws -> Void)?
    let hasLocalData: Bool
    /// 지우는 동안 시트를 닫지 않게 부모도 안다.
    @Binding var deleting: Bool
    @State private var confirmingDeletion = false
    @State private var accountDeleted = false
    @State private var deletionMessage: String?
    @AccessibilityFocusState private var statusFocused: Bool
    @AccessibilityFocusState private var deletionMessageFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: FireflySpacing.content) {
            koreanText(consented
                 ? "목표를 AI에 보내는 데 동의했어요"
                 : "목표를 AI에 보내는 데 동의하지 않았어요")
                .fireflyFont(.itemValue)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityFocused($statusFocused)
            PrivacyPolicyLink()
            Button(action: openLicenses) { linkLabel("오픈소스 라이선스") }
                .disabled(deleting)
            if consented {
                Button {
                    withdraw()
                    // 누른 버튼이 사라지므로 바뀐 상태 문장으로 초점을 옮긴다.
                    DispatchQueue.main.async { statusFocused = true }
                } label: { koreanText("AI 전송 동의 철회").fireflyFont(.metaValue) }
                .disabled(deleting)
                .buttonStyle(.fireflyOutline)
                .accessibilityHint("이후 목표와 자료를 AI로 보내지 않아요. 적어 둔 목표와 기록은 그대로 있어요.")
            }
            CrashReportSetting().disabled(deleting)
            if hasLocalData || hasAccount {
                Button(role: .destructive) {
                    confirmingDeletion = true
                } label: { koreanText(hasAccount ? "목표·기록과 익명 계정 삭제" : "이 기기의 목표와 기록 삭제") }
                .disabled(deleting)
                .buttonStyle(.fireflyDestructive)
                // 지우는 버튼은 위 묶음과 24 떨어진다.
                .padding(.top, FireflySpacing.section - FireflySpacing.content)
            }
            if deleting { ProgressView("삭제하는 중") }
            if let deletionMessage {
                koreanText(deletionMessage)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityFocused($deletionMessageFocused)
            }
        }
        .task(id: deleting) {
            // 삭제를 시작하면 초점을 옮기지 않고 알린다. 알림이 닫히는 동안의 안내는 VoiceOver가 놓칠 수 있어 닫힌 뒤에 읽는다.
            // 그 전에 삭제가 끝나면 취소돼 결과 문구만 읽힌다.
            guard deleting, (try? await Task.sleep(for: .milliseconds(500))) != nil else { return }
            AccessibilityNotification.Announcement("삭제하는 중").post()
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
