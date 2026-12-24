import SmallnextCore
import SwiftUI

/// 제안 신고의 진행 상태다. 화면이 아니라 앱 수명에 묶어, 시트를 닫아도 보내기가 끝까지 가고 결과가 남는다. 상태는 메모리에만 있다.
@Observable @MainActor
final class SuggestionReports {
    enum Status { case sending, sent, failed }

    private var statuses: [ReportableSuggestion: Status] = [:]
    private let deliver: @MainActor (ReportableSuggestion, ReportReason) async throws -> Void

    init(deliver: @escaping @MainActor (ReportableSuggestion, ReportReason) async throws -> Void) {
        self.deliver = deliver
    }

    func status(of suggestion: ReportableSuggestion) -> Status? { statuses[suggestion] }

    /// 보내는 중이거나 보낸 글은 다시 보내지 않는다.
    @discardableResult
    func send(_ suggestion: ReportableSuggestion, reason: ReportReason) -> Task<Void, Never>? {
        guard statuses[suggestion] != .sending, statuses[suggestion] != .sent else { return nil }
        statuses[suggestion] = .sending
        return Task {
            do {
                try await deliver(suggestion, reason)
                statuses[suggestion] = .sent
            } catch {
                statuses[suggestion] = .failed
            }
        }
    }
}

/// AI가 보낸 글 하나를 신고하는 조용한 버튼이다. 누르면 이유를 고르고, 고르면 바로 보낸다.
/// 보냈으면 버튼 자리에 결과가 남는다. 보내지 못했으면 버튼이 남아 다시 고를 수 있다. 서버 AI가 꺼져 있거나 동의가 없으면 보이지 않는다.
struct SuggestionReportButton: View {
    let suggestion: ReportableSuggestion
    @Environment(SuggestionReports.self) private var reports: SuggestionReports?
    @AppStorage(AIConsent.key) private var consented = false
    @State private var choosing = false
    @AccessibilityFocusState private var resultFocused: Bool

    var body: some View {
        if let reports, consented, !suggestion.text.isEmpty {
            content(reports, status: reports.status(of: suggestion))
        }
    }

    private func content(_ reports: SuggestionReports, status: SuggestionReports.Status?) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            switch status {
            case .sending:
                ProgressView { koreanText("보내는 중") }
                    .frame(minHeight: FireflySpacing.touchMin)
            case .sent:
                result("신고를 보냈어요.")
                    .frame(minHeight: FireflySpacing.touchMin)
            case .failed, nil:
                Button { choosing = true } label: { koreanText("제안 신고") }
                    .buttonStyle(FireflyTextButtonStyle(color: FireflyColor.inkSecondary, alignment: .leading))
                if status == .failed { result("신고를 보내지 못했어요. 잠시 뒤 다시 시도해 주세요.") }
            }
        }
        .confirmationDialog("어떤 점이 문제인가요?", isPresented: $choosing, titleVisibility: .visible) {
            ForEach(ReportReason.allCases, id: \.self) { reason in
                Button(reason.label) { reports.send(suggestion, reason: reason) }
            }
            Button("취소", role: .cancel) { }
        } message: {
            Text("AI가 처음 쓴 글과 고른 이유만 보내요.")
        }
        .onChange(of: status) { _, status in
            guard status == .sent || status == .failed else { return }
            // 누른 버튼이 사라지므로 결과 문구로 초점을 옮긴다.
            DispatchQueue.main.async { resultFocused = true }
        }
    }

    private func result(_ message: String) -> some View {
        koreanText(message)
            .fireflyFont(.secondary)
            .foregroundStyle(FireflyColor.inkSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityFocused($resultFocused)
    }
}

extension ReportReason {
    var label: String {
        switch self {
        case .harmful: "위험하거나 해로워요"
        case .offensive: "불쾌해요"
        case .wrong: "틀렸어요"
        case .other: "그 밖의 문제예요"
        }
    }
}
