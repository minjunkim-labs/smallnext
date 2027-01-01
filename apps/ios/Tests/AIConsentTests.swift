import Foundation
import XCTest
@testable import SmallnextCore
@testable import Smallnext

final class AIConsentTests: XCTestCase {
    func testBundleDeclaresBetaReleaseRequirements() throws {
        let info = try XCTUnwrap(Bundle.main.infoDictionary)
        XCTAssertEqual(info["ITSAppUsesNonExemptEncryption"] as? Bool, false)
        let icons = try XCTUnwrap(info["CFBundleIcons"] as? [String: Any])
        let primary = try XCTUnwrap(icons["CFBundlePrimaryIcon"] as? [String: Any])
        XCTAssertEqual(primary["CFBundleIconName"] as? String, "AppIcon")
        let manifestURL = try XCTUnwrap(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
        let manifest = try XCTUnwrap(PropertyListSerialization.propertyList(from: Data(contentsOf: manifestURL), format: nil) as? [String: Any])
        XCTAssertEqual(manifest["NSPrivacyTracking"] as? Bool, false)
        let collected = try XCTUnwrap(manifest["NSPrivacyCollectedDataTypes"] as? [[String: Any]])
        for type in ["OtherUserContent", "OtherDataTypes"] {
            XCTAssertTrue(collected.contains { $0["NSPrivacyCollectedDataType"] as? String == "NSPrivacyCollectedDataType\(type)" }, type)
        }
    }

    func testPrivacyPolicyURLAcceptsOnlyHTTPSPages() {
        XCTAssertEqual(AIConsent.privacyPolicyURL(info: ["SmallnextPrivacyPolicyURL": "https://example.invalid/privacy"]),
                       URL(string: "https://example.invalid/privacy"))
        for value in [nil, "", "$(SMALLNEXT_PRIVACY_POLICY_URL)", "http://example.invalid/privacy",
                      "https://user:password@example.invalid/privacy", "privacy", "https:///privacy"] as [String?] {
            XCTAssertNil(AIConsent.privacyPolicyURL(info: value.map { ["SmallnextPrivacyPolicyURL": $0] } ?? [:]), value ?? "nil")
        }
    }

    func testProviderSendsOnlyWhileConsentIsGranted() async throws {
        let previous = UserDefaults.standard.object(forKey: AIConsent.key)
        defer {
            if let previous { UserDefaults.standard.set(previous, forKey: AIConsent.key) }
            else { UserDefaults.standard.removeObject(forKey: AIConsent.key) }
        }
        let base = CountingProvider()
        let provider = ConsentGatedProvider(base: base)
        let request = SuggestionRequest(kind: .firstAction, goal: "정리", currentAction: nil, completedTasks: [])
        for consent in [nil, true, false] as [Bool?] {
            if let consent { UserDefaults.standard.set(consent, forKey: AIConsent.key) }
            else { UserDefaults.standard.removeObject(forKey: AIConsent.key) }
            do {
                let candidate = try await provider.suggest(request)
                XCTAssertEqual(consent, true)
                XCTAssertEqual(candidate, .noAction)
            } catch {
                XCTAssertNotEqual(consent, true)
                XCTAssertEqual(error as? SuggestionFailure, .unavailable)
            }
        }
        let calls = await base.calls
        XCTAssertEqual(calls, 1)
    }

    @MainActor
    func testConsentPromptRunsTheTappedCommandOnceOnlyAfterAgreeing() throws {
        let counter = Counter()
        var prompt = ConsentPrompt()
        XCTAssertFalse(prompt.isPresented)

        // `나중에`와 끌어내리기는 시트만 닫는다. 누른 명령을 돌려주지 않는다.
        prompt.ask(agreeTitle: "동의하고 첫 행동 받기") { counter.runs += 1 }
        XCTAssertTrue(prompt.isPresented)
        XCTAssertEqual(prompt.agreeTitle, "동의하고 첫 행동 받기")
        prompt.isPresented = false
        let declined = prompt.close()
        XCTAssertNil(declined)
        XCTAssertTrue(prompt.declined)
        prompt.clearNotice()
        XCTAssertFalse(prompt.declined)

        // 다시 누르면 다시 묻고, 동의하면 그 명령을 한 번만 돌려준다.
        prompt.ask(agreeTitle: "동의하고 계속") { counter.runs += 1 }
        prompt.agree()
        XCTAssertFalse(prompt.isPresented)
        XCTAssertTrue(prompt.agreed)
        XCTAssertEqual(counter.runs, 0)
        let agreed = prompt.close()
        try XCTUnwrap(agreed)()
        XCTAssertFalse(prompt.agreed)
        XCTAssertFalse(prompt.declined)
        let again = prompt.close()
        XCTAssertNil(again)
        XCTAssertEqual(counter.runs, 1)
    }

    @MainActor
    func testCompletingAndDeletingWorkWithoutConsentAndSendNothing() async throws {
        let previous = UserDefaults.standard.object(forKey: AIConsent.key)
        let path = NSTemporaryDirectory() + "consent-\(UUID().uuidString).sqlite"
        defer {
            if let previous { UserDefaults.standard.set(previous, forKey: AIConsent.key) }
            else { UserDefaults.standard.removeObject(forKey: AIConsent.key) }
            for suffix in ["", "-wal", "-shm"] { try? FileManager.default.removeItem(atPath: path + suffix) }
        }
        UserDefaults.standard.set(true, forKey: AIConsent.key)
        let base = CountingProvider(first: ProposedAction(
            task: "책상 위 종이 모으기", doneWhen: "종이가 한곳에 있다", estimatedMinutes: 3))
        let flow = try ProgressFlow(database: try AppDatabase(path: path), provider: ConsentGatedProvider(base: base))
        try flow.updateGoalInput(GoalInput(statement: "책상 정리"))
        try flow.prepareGoal()
        await flow.waitForSuggestion()
        try flow.confirmGoal(completionCriteria: "책상이 비어 있다")
        await flow.waitForSuggestion()
        guard case .currentAction = flow.screen else { return XCTFail("\(flow.screen)") }
        let sent = await base.calls

        UserDefaults.standard.set(false, forKey: AIConsent.key)
        try flow.complete()
        await flow.waitForSuggestion()
        XCTAssertEqual(flow.goals.first?.completedActionCount, 1)
        XCTAssertEqual(flow.screen, .awaitingNextAction(problem: .failure(.unavailable)))
        let sentAfterCompleting = await base.calls
        XCTAssertEqual(sentAfterCompleting, sent)

        try flow.deleteAllGoals(confirmed: true)
        XCTAssertTrue(flow.goals.isEmpty)
        XCTAssertEqual(flow.screen, .goalInput)
    }
}

/// 화면이 쓰는 규칙이다. 화면 자체는 `TimingUITests`가 본다.
final class CoreFlowRulesTests: XCTestCase {
    /// 예시 칩은 적은 글과 같은 길로 저장된다. 비어 있을 때만 보이고 입력란의 예시와 겹치지 않는다.
    @MainActor
    func testGoalExampleChipIsSavedLikeTypedTextAndThenHidden() throws {
        let path = temporaryDatabasePath()
        let provider = ScriptedProvider([])
        let flow = try ProgressFlow(database: try AppDatabase(path: path), provider: provider)
        let chips = GoalExample.chips(for: flow.goalInput)
        XCTAssertEqual(chips, ["방 청소하기", "시험 공부하기", "보고서 쓰기"])
        XCTAssertFalse(chips.contains { GoalExample.prompt.contains($0) })

        var input = flow.goalInput
        input.statement = chips[1]
        try flow.updateGoalInput(input)
        let reopened = try ProgressFlow(database: try AppDatabase(path: path), provider: provider)
        XCTAssertEqual(reopened.goalInput.statement, chips[1])
        XCTAssertTrue(GoalExample.chips(for: reopened.goalInput).isEmpty)
        // 다른 칸을 적어도 목표가 비어 있으면 칩은 남는다.
        XCTAssertEqual(GoalExample.chips(for: GoalInput(deadline: "금요일")), chips)
    }

    func testSmallerHintShowsOnlyOnTheFirstUntouchedAction() {
        XCTAssertTrue(SmallerHint.shows(seen: false, isSplit: false, completed: 0, deferred: 0))
        XCTAssertFalse(SmallerHint.shows(seen: true, isSplit: false, completed: 0, deferred: 0))
        XCTAssertFalse(SmallerHint.shows(seen: false, isSplit: true, completed: 0, deferred: 0))
        XCTAssertFalse(SmallerHint.shows(seen: false, isSplit: false, completed: 1, deferred: 0))
        XCTAssertFalse(SmallerHint.shows(seen: false, isSplit: false, completed: 0, deferred: 1))
    }

    /// 저장과 보내기는 따로다. 저장만으로는 보내지 않고, 저장하지 않은 초안이 있으면 보내는 버튼이 없으며 초안은 요청에 들어가지 않는다.
    @MainActor
    func testSupplementalInformationIsSavedThenSentInTwoSteps() async throws {
        let provider = ScriptedProvider([
            .goalSummary("책상이 비어 있다"), .insufficientInfo("역할을 알 수 없어요."),
            .action(ProposedAction(task: "종이 모으기", doneWhen: "종이가 한곳에 있다", estimatedMinutes: 3))
        ])
        let flow = try ProgressFlow(database: try AppDatabase(path: temporaryDatabasePath()), provider: provider)
        try flow.updateGoalInput(GoalInput(statement: "책상 정리"))
        try flow.prepareGoal()
        await flow.waitForSuggestion()
        try flow.confirmGoal(completionCriteria: "책상이 비어 있다")
        await flow.waitForSuggestion()
        guard case .insufficientInfo = flow.screen else { return XCTFail("\(flow.screen)") }
        let goalID = try XCTUnwrap(flow.goalDetails?.id)
        XCTAssertEqual(SupplementalStep(flow: flow, text: "", editing: false), .save(enabled: false))
        XCTAssertEqual(SupplementalStep(flow: flow, text: " ", editing: true), .save(enabled: false))

        try flow.updateSupplementalDraft("경력은 3년이에요", for: goalID)
        XCTAssertEqual(SupplementalStep(flow: flow, text: "경력은 3년이에요", editing: true), .save(enabled: true))
        try flow.confirmSupplementalContext("경력은 3년이에요", for: goalID)
        await flow.waitForSuggestion()
        XCTAssertEqual(SupplementalStep(flow: flow, text: "경력은 3년이에요", editing: false), .send)
        let sentAfterSaving = await provider.requests.count
        XCTAssertEqual(sentAfterSaving, 2)

        // 다시 고치면 `저장`으로 돌아간다. 저장하지 않은 글은 보내지 않는다.
        try flow.updateSupplementalDraft("저장하지 않은 글", for: goalID)
        XCTAssertEqual(SupplementalStep(flow: flow, text: "저장하지 않은 글", editing: true), .save(enabled: true))
        try flow.retrySuggestion()
        await flow.waitForSuggestion()
        let requests = await provider.requests
        XCTAssertEqual(requests.count, 3)
        let sent = String(describing: try XCTUnwrap(requests.last))
        XCTAssertTrue(sent.contains("경력은 3년이에요"))
        XCTAssertFalse(sent.contains("저장하지 않은 글"))
        guard case .currentAction = flow.screen else { return XCTFail("\(flow.screen)") }
    }

    private func temporaryDatabasePath() -> String {
        let path = NSTemporaryDirectory() + "core-flow-\(UUID().uuidString).sqlite"
        addTeardownBlock {
            for suffix in ["", "-wal", "-shm"] { try? FileManager.default.removeItem(atPath: path + suffix) }
        }
        return path
    }
}

private actor ScriptedProvider: ActionSuggestionProvider {
    private var candidates: [SuggestionCandidate]
    private(set) var requests: [SuggestionRequest] = []

    init(_ candidates: [SuggestionCandidate]) { self.candidates = candidates }

    func suggest(_ request: SuggestionRequest) async throws -> SuggestionCandidate {
        requests.append(request)
        return candidates.isEmpty ? .noAction : candidates.removeFirst()
    }
}

@MainActor
private final class Counter { var runs = 0 }

private actor CountingProvider: ActionSuggestionProvider {
    private let first: ProposedAction?
    var calls = 0

    init(first: ProposedAction? = nil) { self.first = first }

    func suggest(_ request: SuggestionRequest) async throws -> SuggestionCandidate {
        calls += 1
        guard let first else { return .noAction }
        return request.kind == .goalPreparation ? .goalSummary("책상이 비어 있다") : .action(first)
    }
}
