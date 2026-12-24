import Foundation
import CryptoKit

/// 신고할 수 있는 AI 글이다. 사용자가 고친 글이 아니라 AI가 보낸 글만 담는다.
public struct ReportableSuggestion: Hashable, Sendable {
    public enum Kind: String, Sendable {
        case action, question, notice
        case completionCriteria = "completion_criteria"
    }

    public let kind: Kind
    public let text: String

    public init(kind: Kind, text: String) {
        self.kind = kind
        self.text = text
    }
}

public enum ReportReason: String, CaseIterable, Sendable {
    case harmful, offensive, wrong, other
}

/// 기존 입력·응답 계약을 개발·사용자용 공급자가 공유한다.
/// 응답의 wire 계약만 검사한다. 요청 종류와 후보의 호환은 `CandidatePolicy`가 판단한다.
public struct HTTPActionSuggestionProvider: ActionSuggestionProvider {
    let baseURL: URL
    let path: String
    let token: @Sendable () async throws -> String?
    var session: URLSession = .shared
    var timeout: TimeInterval = 130
    var authApplicable = true

    #if DEBUG
    /// 개발자 Mac의 개발 서버다. http를 허용하고 고정 토큰만 보낸다.
    static func development(baseURL: URL, token: String?, session: URLSession = .shared) -> any ActionSuggestionProvider {
        guard endpoint(baseURL, schemes: ["http", "https"]) else { return UnavailableSuggestionProvider() }
        return Self(baseURL: baseURL, path: "development/suggestions", token: { token }, session: session, authApplicable: false)
    }
    #endif

    /// 사용자 서버다. https만 허용한다. 주소가 맞지 않으면 신원 토큰을 만들지 않는다.
    public static func server(baseURL: URL, token: @escaping @Sendable () async throws -> String,
                       session: URLSession = .shared) -> any ActionSuggestionProvider {
        guard endpoint(baseURL, schemes: ["https"]) else { return UnavailableSuggestionProvider() }
        return Self(baseURL: baseURL, path: "v1/suggestions", token: {
            let value = try await token()
            guard validToken(value) else { throw SuggestionFailure.rejected }
            return value
        }, session: session, timeout: 160)
    }

    /// 서버의 익명 계정과 사용 기록을 지운다(App Review 5.1.1(v)). 204만 성공이고 401은 `.rejected`다.
    public static func deleteAccount(baseURL: URL, token: String, session: URLSession = .shared) async throws {
        guard endpoint(baseURL, schemes: ["https"]), validToken(token) else { throw SuggestionFailure.unavailable }
        var http = URLRequest(url: baseURL.appendingPathComponent("v1/account"))
        http.httpMethod = "DELETE"
        http.timeoutInterval = 40
        http.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let (_, response) = try await session.data(for: http, delegate: NoRedirect())
        switch (response as? HTTPURLResponse)?.statusCode {
        case 204: return
        case 401: throw SuggestionFailure.rejected
        default: throw SuggestionFailure.unavailable
        }
    }

    /// 제안 글·종류·이유만 보내 신고한다. 204만 성공이다. 글은 서버가 받는 유니코드 문자 2,000자까지만 보낸다.
    public static func report(_ suggestion: ReportableSuggestion, reason: ReportReason, baseURL: URL, token: String,
                              session: URLSession = .shared) async throws {
        guard endpoint(baseURL, schemes: ["https"]), validToken(token) else { throw SuggestionFailure.unavailable }
        var http = URLRequest(url: baseURL.appendingPathComponent("v1/suggestion-reports"))
        http.httpMethod = "POST"
        http.timeoutInterval = 40
        http.setValue("application/json", forHTTPHeaderField: "Content-Type")
        http.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        let text = String(String.UnicodeScalarView(suggestion.text.unicodeScalars.prefix(2000)))
        http.httpBody = try JSONEncoder().encode(["kind": suggestion.kind.rawValue, "reason": reason.rawValue, "text": text])
        let (_, response) = try await session.data(for: http, delegate: NoRedirect())
        guard (response as? HTTPURLResponse)?.statusCode == 204 else { throw SuggestionFailure.unavailable }
    }

    private static func validToken(_ value: String) -> Bool {
        !value.isEmpty && value.utf8.count <= 16 * 1024 && !value.contains(where: { $0.isWhitespace || $0.isNewline })
    }

    /// 경로·자격 증명·query 없는 서버 주소만 받는다.
    public static func endpoint(_ url: URL, schemes: Set<String>) -> Bool {
        schemes.contains(url.scheme?.lowercased() ?? "") && url.host?.isEmpty == false
            && url.user == nil && url.password == nil && url.query == nil && url.fragment == nil
            && (url.path.isEmpty || url.path == "/")
    }

    public func suggest(_ request: SuggestionRequest) async throws -> SuggestionCandidate {
        try Task.checkCancellation()
        let input = Input(request)
        let bytes = try Self.requestBody(request)
        var http = URLRequest(url: baseURL.appendingPathComponent(path))
        http.httpMethod = "POST"
        http.httpBody = bytes
        http.timeoutInterval = timeout
        http.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let timing = SuggestionTiming.current
        if let timing { http.setValue(timing.id, forHTTPHeaderField: "X-Smallnext-Timing") }
        let authStart = timing.map { _ in SuggestionTiming.now }
        let token: String?
        do { token = try await self.token() }
        catch {
            if let authStart { timing?.authentication(ms: authApplicable ? (SuggestionTiming.now - authStart) * 1000 : nil, applicable: authApplicable) }
            throw error
        }
        if let authStart { timing?.authentication(ms: authApplicable ? (SuggestionTiming.now - authStart) * 1000 : nil, applicable: authApplicable) }
        try Task.checkCancellation()
        if let token, !token.isEmpty { http.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        let data: Data
        let response: URLResponse
        let httpStart = timing.map { _ in SuggestionTiming.now }
        do {
            (data, response) = try await session.data(for: http, delegate: NoRedirect())
        } catch {
            if let httpStart { timing?.http(ms: (SuggestionTiming.now - httpStart) * 1000) }
            if Task.isCancelled { throw CancellationError() }
            if let error = error as? URLError {
                switch error.code {
                case .cancelled: throw CancellationError()
                case .timedOut: throw SuggestionFailure.timedOut
                case .notConnectedToInternet, .networkConnectionLost, .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed:
                    throw SuggestionFailure.connectionLost
                default: throw SuggestionFailure.failed
                }
            }
            throw SuggestionFailure.failed
        }
        if let httpStart { timing?.http(ms: (SuggestionTiming.now - httpStart) * 1000) }
        timing?.server(data: data)
        try Task.checkCancellation()
        guard let response = response as? HTTPURLResponse else { throw SuggestionFailure.failed }
        switch response.statusCode {
        case 200: break
        case 401, 403, 400, 413: throw SuggestionFailure.rejected
        case 429: throw SuggestionFailure.budgetLimit
        case 408, 504: throw SuggestionFailure.timedOut
        case 409: throw SuggestionFailure.unavailable
        default: throw SuggestionFailure.failed
        }
        guard data.count <= 128 * 1024, let result = try? JSONDecoder().decode(Result.self, from: data)
        else { throw SuggestionFailure.failed }
        switch result.disposition {
        case "accepted": break
        case "rejected", "invalid_input", "invalid_proposal": throw SuggestionFailure.rejected
        case "uncertain": throw SuggestionFailure.undecidable
        case "timed_out": throw SuggestionFailure.timedOut
        case "budget_limit": throw SuggestionFailure.budgetLimit
        case "connection_lost": throw SuggestionFailure.connectionLost
        case "disabled", "busy", "superseded": throw SuggestionFailure.unavailable
        default: throw SuggestionFailure.failed
        }
        guard let proposal = result.proposal,
              proposal.remaining_work == input.remaining_work,
              proposal.preserved_completed_ids == input.completed_ids,
              proposal.estimated_minutes.isFinite, proposal.estimated_minutes >= 0,
              proposal.estimated_minutes < Double(Int.max),
              proposal.estimated_minutes <= input.available_minutes,
              !proposal.reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { throw SuggestionFailure.rejected }
        if proposal.status == "insufficient_info" {
            guard request.kind != .goalPreparation, proposal.action.isEmpty, proposal.completion_condition.isEmpty,
                  proposal.estimated_minutes == 0, !proposal.goal_completed, !proposal.current_action_completed
            else { throw SuggestionFailure.rejected }
            return .insufficientInfo(proposal.reason)
        }
        guard !proposal.action.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !proposal.completion_condition.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { throw SuggestionFailure.rejected }
        let action = ProposedAction(task: proposal.action, doneWhen: proposal.completion_condition,
                                    estimatedMinutes: Int(proposal.estimated_minutes.rounded(.up)),
                                    marksGoalComplete: proposal.goal_completed,
                                    marksCurrentActionComplete: proposal.current_action_completed)
        switch proposal.status {
        case "action": return .action(action)
        case "minimum": return .minimalAction(action)
        default: break
        }
        // 아래 후보 종류는 완료 표시를 담지 못한다. 표시가 있으면 여기서 거부한다.
        guard !proposal.goal_completed, !proposal.current_action_completed else { throw SuggestionFailure.rejected }
        switch proposal.status {
        case "need_info": return .question(proposal.action)
        case "goal_summary": return .goalSummary(proposal.completion_condition)
        case "no_action": return .noAction
        default: throw SuggestionFailure.rejected
        }
    }

    /// 막힘 원인의 UTF-8 바이트 상한이다. 목표 입력도 같은 값으로 검사한다.
    static let blockerLimit = 2048

    /// 답을 확정하기 전에도 실제 송신할 본문과 같은 상한을 검사한다.
    static func requestBody(_ request: SuggestionRequest) throws -> Data {
        guard (request.blocker?.utf8.count ?? 0) <= blockerLimit else { throw SuggestionFailure.rejected }
        let input = Input(request)
        guard try JSONEncoder().encode(input).count <= 32 * 1024 else { throw SuggestionFailure.rejected }
        let bytes = try JSONEncoder().encode(Payload(state_key: request.stateKey, input: input))
        guard bytes.count <= 32 * 1024 else { throw SuggestionFailure.rejected }
        return bytes
    }

    /// 줄바꿈을 `\n`으로 맞추고 바깥 공백을 지운다. 지문과 보충 입력의 같음 비교가 같은 규칙을 쓴다.
    static func normalizedText(_ text: String) -> String {
        text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// 송신할 실제 입력만 정규화한다. 원문·배열 순서는 보존하고 진단/인증/요청 키는 제외한다.
    static func inputFingerprint(_ request: SuggestionRequest) throws -> String {
        func normalized(_ value: Any) -> Any {
            if let text = value as? String {
                return normalizedText(text)
            }
            if let values = value as? [Any] { return values.map(normalized) }
            if let fields = value as? [String: Any] { return fields.mapValues(normalized) }
            return value
        }
        var request = request
        // 설명 접두사를 붙이기 전에 보충 본문의 바깥 공백을 정규화한다. 송신 원문은 바꾸지 않는다.
        request.supplementalText = normalizedText(request.supplementalText)
        let input = try JSONSerialization.jsonObject(with: JSONEncoder().encode(Input(request)))
        let bytes = try JSONSerialization.data(withJSONObject: normalized(input), options: [.sortedKeys, .withoutEscapingSlashes])
        return SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
    }

    private struct Payload: Encodable { let state_key: String; let input: Input }
    private struct Input: Encodable {
        let goal: String
        let current_blocker: String
        let user_request: String
        let available: [String]
        let unknown: [String]
        let available_minutes: Double
        let knowledge = "사용자가 제공한 정보 외에는 모름"
        let energy = "모름"
        let remaining_work: [String]
        let completed_ids: [String]
        let previous_proposals: [Proposal]
        let request_kind: String

        init(_ request: SuggestionRequest) {
            goal = request.goal
            current_blocker = request.blocker ?? ""
            request_kind = request.kind.rawValue
            switch request.kind {
            case .goalPreparation: user_request = "최종 목표의 관찰 가능한 완료 조건을 제안한다. 사용자가 확인하기 전에는 확정하지 않는다."
            case .firstAction: user_request = "지금 시작할 첫 행동 하나를 제안한다."
            case .nextAction: user_request = "완료한 행동을 반복하지 않고 남은 범위의 다음 행동 하나를 제안한다."
            case .smaller: user_request = "현재 행동을 실질적으로 줄인다. 반복 막힘이면 알려진 답을 다시 묻지 않고 첫 막힘 한 가지를 확인한다."
            case .replacement: user_request = "보류한 행동과 다른 준비된 행동 하나를 제안한다. 없으면 no_action을 반환한다."
            }
            var facts: [String] = []
            if let criteria = request.completionCriteria { facts.append("확정 완료 조건: \(criteria)") }
            if let text = request.context.currentState { facts.append("현재 상태: \(text)") }
            if let text = request.context.deadline { facts.append("기한: \(text)") }
            if let text = request.context.materialExcerpt { facts.append("사용자가 선택한 자료 발췌: \(text)") }
            if !request.supplementalText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                facts.append("사용자가 확인해 저장한 보충 내용(외부 검증 미확인): \(request.supplementalText)")
            }
            facts += request.context.materialLinks.map { "자료 링크(본문을 읽지 않음): \($0.absoluteString)" }
            facts += request.context.answers.map { "이미 답한 질문: \($0.question) / 답: \($0.answer)" }
            facts += request.actionAnswers.map { "행동 요청에서 이미 답한 질문: \($0.question) / 답: \($0.answer)" }
            facts += request.completedTasks.map { "이미 완료한 행동: \($0)" }
            facts += request.deferredTasks.map { "보류한 행동(재제안 금지): \($0)" }
            available = facts
            unknown = []
            available_minutes = Double(request.context.availableMinutes ?? 15)
            let remaining = [request.completionCriteria ?? request.goal] + request.remainingTasks
            let completed = request.completedActionIDs
            remaining_work = remaining
            completed_ids = completed
            var earlier = request.splitSources.map { task in
                Proposal(status: "action", action: task, completion_condition: "원본 범위를 아직 완료하지 않음", estimated_minutes: 0,
                         reason: "미완료 분할 원본", remaining_work: remaining, goal_completed: false,
                         current_action_completed: false, preserved_completed_ids: completed)
            }
            if request.kind == .smaller, let current = request.currentAction {
                earlier.append(Proposal(status: "action", action: current.task, completion_condition: current.doneWhen,
                                        estimated_minutes: Double(current.estimatedMinutes), reason: "현재 미완료 행동",
                                        remaining_work: remaining_work, goal_completed: false,
                                        current_action_completed: false, preserved_completed_ids: completed_ids))
            }
            previous_proposals = earlier
        }
    }
    private struct Result: Decodable { let disposition: String; let proposal: Proposal? }
    private struct Proposal: Codable {
        let status: String
        let action: String
        let completion_condition: String
        let estimated_minutes: Double
        let reason: String
        let remaining_work: [String]
        let goal_completed: Bool
        let current_action_completed: Bool
        let preserved_completed_ids: [String]
    }

    private final class NoRedirect: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }
}
