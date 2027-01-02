import Network
import UIKit
import XCTest
import CryptoKit

/// 별도 TimingValidation scheme에서 고정 공급자 또는 모의 Rust 서버와 실행한다.
@MainActor
final class ScreenTimingTests: XCTestCase {
    func testLocalCoreFlowRestoresDraftThroughActionsAndRelaunch() {
        continueAfterFailure = false
        let app = localApp()
        startLocalGoal(app, goal: "분기 업무 보고서 초안 쓰기", firstAction: "업무 보고서 문서 하나 열기")
        app.buttons["완료"].tap()
        let nextAction = "이번 분기에 끝낸 업무 하나 적기"
        XCTAssertTrue(app.staticTexts[nextAction].waitForExistence(timeout: 10))
        let draft = "분기 보고서 검증 메모"
        typeResult(app, draft)
        XCTAssertEqual(resultValue(app), draft)

        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts[nextAction].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), draft)
        XCTAssertNotNil(attach(app, name: "local-core-restored-draft"))

        app.buttons["더 작게"].tap()
        XCTAssertTrue(app.staticTexts["첫 부분만: \(nextAction)"].waitForExistence(timeout: 10))
        app.buttons["되돌리기"].tap()
        XCTAssertTrue(app.staticTexts[nextAction].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), draft)
        XCTAssertNotNil(attach(app, name: "local-core-undo"))
        app.buttons["나중에"].tap()
        XCTAssertTrue(app.staticTexts["목표에 대해 떠오르는 생각 한 줄 적기"].waitForExistence(timeout: 10))
        app.buttons["나중에"].tap()
        XCTAssertTrue(app.staticTexts["미뤄 둔 행동만 남았어요"].waitForExistence(timeout: 10))
        XCTAssertNotNil(attach(app, name: "local-core-on-hold"))
        app.buttons["다시 시작: \(nextAction)"].tap()
        XCTAssertTrue(app.staticTexts[nextAction].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), draft)
        XCTAssertNotNil(attach(app, name: "local-core-resumed-draft"))
    }

    func testLocalCoreFlowKeepsLearningAndPersonalGoalsSeparate() {
        continueAfterFailure = false
        let app = localApp()
        let learning = "통계 기초 단원 하나 학습하기"
        let personal = "개인 프로젝트로 베란다 화분 옮겨 심기"
        startLocalGoal(app, goal: learning, firstAction: "학습 자료에서 다음 단원 열기")
        typeResult(app, "학습 메모")
        startLocalGoal(app, goal: personal, firstAction: "옮길 화분 하나 정하기")
        typeResult(app, "화분 메모")

        selectLocalGoal(app, goal: learning)
        XCTAssertTrue(app.staticTexts["학습 자료에서 다음 단원 열기"].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), "학습 메모")
        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts["학습 자료에서 다음 단원 열기"].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), "학습 메모")
        XCTAssertNotNil(attach(app, name: "local-core-learning-restored"))

        selectLocalGoal(app, goal: personal)
        XCTAssertTrue(app.staticTexts["옮길 화분 하나 정하기"].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), "화분 메모")
        XCTAssertNotNil(attach(app, name: "local-core-personal-restored"))
    }

    func testLocalCoreFlowRestoresInputBeforeGoalPreparation() {
        continueAfterFailure = false
        let app = localApp()
        newGoal(app)
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText("정리하기")
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["목표"].waitForExistence(timeout: 10))
        newGoal(app)
        XCTAssertEqual(app.textFields["목표 한 문장"].value as? String, "정리하기")
        app.buttons["첫 행동 받기"].tap()
        let answer = app.textFields["목표 확인 질문 답"]
        XCTAssertTrue(answer.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["이대로 시작"].exists)
        XCTAssertNotNil(attach(app, name: "local-core-preparation-question"))
        answer.tap()
        answer.typeText("집 책상 위 물건을 정리해요.")
        app.buttons["답 보내기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        XCTAssertFalse(answer.exists)
        XCTAssertNotNil(attach(app, name: "local-core-preparation-summary"))
        app.buttons["이대로 시작"].tap()
        XCTAssertTrue(app.staticTexts["목표와 관련된 첫 자료 하나 열기"].waitForExistence(timeout: 10))
        XCTAssertNotNil(attach(app, name: "local-core-preparation-first-action"))
    }

    /// 힌트가 있을 때와 없을 때 행동 글의 자리가 같다. 힌트를 본 기록은 실행 인자로 고정한다.
    func testSmallerHintDoesNotMoveTheAction() {
        continueAfterFailure = false
        // 완료하거나 미룬 행동이 남아 있으면 힌트가 나오지 않는다.
        deleteLocalData()
        let action = "목표와 관련된 첫 자료 하나 열기"
        let app = localApp()
        startLocalGoal(app, goal: "보고서 쓰기", firstAction: action)
        func actionFrame(hintSeen: Bool) -> CGRect {
            app.terminate()
            app.launchArguments += ["-smaller_hint_seen", hintSeen ? "YES" : "NO"]
            app.launch()
            XCTAssertTrue(app.staticTexts[action].waitForExistence(timeout: 10))
            XCTAssertEqual(app.buttons["힌트 닫기"].exists, !hintSeen)
            return app.staticTexts[action].frame
        }
        XCTAssertEqual(actionFrame(hintSeen: false), actionFrame(hintSeen: true))
    }

    /// 가로 화면에서도 `완료`·`더 작게`·`나중에`가 스크롤하지 않아도 아래 한 줄에 있다.
    func testLandscapePinsTheThreeCommandsInOneRow() {
        continueAfterFailure = false
        // 완료하거나 미룬 행동이 남아 있으면 힌트가 나오지 않는다.
        deleteLocalData()
        let app = localApp()
        startLocalGoal(app, goal: "보고서 쓰기", firstAction: "목표와 관련된 첫 자료 하나 열기")
        let hint = app.buttons["힌트 닫기"]
        XCTAssertTrue(hint.waitForExistence(timeout: 10))
        XCUIDevice.shared.orientation = .landscapeLeft
        // 버튼은 세로 화면에도 있으므로 화면이 가로로 바뀐 것을 먼저 기다린다.
        let window = app.windows.firstMatch
        let deadline = Date().addingTimeInterval(10)
        while window.frame.width <= window.frame.height, Date() < deadline {
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        }
        XCTAssertGreaterThan(window.frame.width, window.frame.height)
        XCTAssertTrue(hint.waitForNonExistence(timeout: 10))
        let complete = app.buttons["완료"]
        for title in ["완료", "더 작게", "나중에"] {
            let button = app.buttons[title]
            XCTAssertTrue(button.isHittable, title)
            XCTAssertEqual(button.frame.minY, complete.frame.minY, accuracy: 1, title)
            XCTAssertEqual(button.frame.height, 52, accuracy: 1, title)
        }
        XCTAssertEqual(complete.frame.width / app.buttons["나중에"].frame.width, 1.6, accuracy: 0.05)
        XCTAssertNotNil(attach(app, name: "action-landscape"))
        XCUIDevice.shared.orientation = .portrait
        // 보이지 않은 힌트는 본 것으로 치지 않아 세로 화면에서 다시 나온다.
        XCTAssertTrue(hint.waitForExistence(timeout: 10))
    }

    func testLocalCoreFlowPreservesProgressDuringGoalManagement() throws {
        continueAfterFailure = false
        let app = localApp()
        let runID = UUID().uuidString
        let original = "목표 관리 검증 \(runID)"
        let retained = "보존할 검증 목표 \(runID)"
        let firstAction = "목표와 관련된 첫 자료 하나 열기"
        let nextAction = "연 자료에서 지금 할 한 가지를 고르기"
        startLocalGoal(app, goal: original, firstAction: firstAction)
        app.buttons["완료"].tap()
        XCTAssertTrue(app.staticTexts[nextAction].waitForExistence(timeout: 10))
        typeResult(app, "수정 전 진행 메모")
        startLocalGoal(app, goal: retained, firstAction: firstAction)
        typeResult(app, "남길 목표의 메모")
        selectLocalGoal(app, goal: original)
        openGoalView(app)
        app.buttons["문구 수정"].tap()
        let statement = app.textFields["목표 문구"]
        // 문구 수정은 지금 문구에서 시작한다.
        XCTAssertEqual(statement.value as? String, original)
        statement.tap()
        statement.typeText("(수정)")
        let edited = try XCTUnwrap(statement.value as? String)
        XCTAssertNotEqual(edited, original)
        XCTAssertTrue(edited.contains("(수정)"))
        app.buttons["문구 저장"].tap()
        XCTAssertTrue(app.staticTexts[edited].waitForExistence(timeout: 10))
        app.buttons["닫기"].tap()
        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts[nextAction].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), "수정 전 진행 메모")
        openGoalView(app)
        XCTAssertTrue(app.staticTexts[edited].waitForExistence(timeout: 10))
        app.buttons["목표 삭제"].tap()
        let confirmation = app.alerts["목표를 삭제할까요?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 10))
        // 확인창은 지울 목표와 복구할 수 없다는 경고를 함께 보인다.
        let warning = confirmation.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "삭제 후에는 복구할 수 없어요.")).firstMatch
        XCTAssertTrue(warning.exists)
        XCTAssertTrue(warning.label.contains(edited))
        confirmation.buttons["취소"].tap()
        XCTAssertTrue(app.buttons["문구 수정"].waitForExistence(timeout: 10))
        XCTAssertNotNil(attach(app, name: "local-core-delete-cancelled"))
        scrollTo(app, app.buttons["목표 중단"]).tap()
        XCTAssertTrue(app.staticTexts["진행 상태와 입력·기록을 보관했어요."].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["중단한 목표"].exists)
        XCTAssertTrue(app.staticTexts["수정 전 진행 메모"].exists)
        XCTAssertNotNil(attach(app, name: "local-core-stopped-records"))
        // 중단한 목표를 보고 있으면 선택한 목표 자리에 중단과 완료 수가 나오고 다시 중단할 수 없다.
        openGoalView(app)
        XCTAssertTrue(app.staticTexts[edited].exists)
        XCTAssertTrue(app.staticTexts["중단, 완료한 행동 1개"].exists)
        XCTAssertFalse(app.buttons["목표 중단"].exists)
        app.buttons["닫기"].tap()
        // 다른 목표를 보고 있으면 `다른 목표`의 한 줄로 나온다.
        selectLocalGoal(app, goal: retained)
        XCTAssertTrue(app.staticTexts[firstAction].waitForExistence(timeout: 10))
        app.buttons["목표"].tap()
        let editedEntry = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", edited + ","))
        let stoppedEntry = goalEntry(app, goal: edited)
        XCTAssertTrue(stoppedEntry.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["다른 목표"].exists)
        XCTAssertTrue(stoppedEntry.label.contains(", 중단,"))
        XCTAssertTrue(stoppedEntry.label.contains("완료한 행동 1개"))
        stoppedEntry.tap()
        XCTAssertTrue(app.staticTexts["중단한 목표"].waitForExistence(timeout: 10))
        openGoalView(app)
        app.buttons["목표 삭제"].tap()
        XCTAssertTrue(confirmation.waitForExistence(timeout: 10))
        confirmation.buttons["삭제"].tap()
        app.buttons["목표"].tap()
        XCTAssertEqual(editedEntry.count, 0)
        XCTAssertFalse(app.staticTexts[edited].exists)
        let retainedEntry = goalEntry(app, goal: retained)
        XCTAssertTrue(retainedEntry.waitForExistence(timeout: 10))
        retainedEntry.tap()
        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts[firstAction].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), "남길 목표의 메모")
        XCTAssertNotNil(attach(app, name: "local-core-retained-after-delete"))
        app.buttons["목표"].tap()
        XCTAssertEqual(editedEntry.count, 0)
        XCTAssertFalse(app.staticTexts[edited].exists)
    }

    func testActualMockScreensWithTimingOnAndOff() throws {
        continueAfterFailure = false
        let url = try XCTUnwrap(ProcessInfo.processInfo.environment["SMALLNEXT_TIMING_TEST_URL"])
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-development_ai_url", url, "-suggestion_timing", "NO"]
        app.launch()
        // 매 실행 새 목표를 사용한다. 기존 목표와 완료 기록은 지우지 않는다.
        newGoal(app)
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText("모의 책상 정리")
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        XCTAssertEqual(markers(app).count, 0)
        attach(app, name: "OFF-goal-summary")
        app.terminate()
        app.launchArguments = ["-ios_core_flow", "YES", "-development_ai_url", url, "-suggestion_timing", "YES"]
        app.launch()
        observe(app, button: "이대로 시작", kind: "first_action", outcome: "action")
        observe(app, button: "더 작게", kind: "smaller", outcome: "action")
        observe(app, button: "더 작게", kind: "smaller", outcome: "question")
        observe(app, button: "완료", kind: "next_action", outcome: "failed")
        XCTAssertTrue(app.staticTexts["알맞은 행동을 찾지 못했어요"].exists)
        // `다시 시도` 버튼이 말하는 것을 본문으로 되풀이하지 않는다.
        XCTAssertFalse(app.staticTexts["다시 시도해 주세요."].exists)
    }

    func testDelayedNormalMockScreen() throws {
        try XCTSkipUnless(ProcessInfo.processInfo.environment["SMALLNEXT_TIMING_DELAYED_TEST"] == "1",
                          "별도로 지정한 35초 모의 사례만 1회 실행한다.")
        continueAfterFailure = false
        let url = try XCTUnwrap(ProcessInfo.processInfo.environment["SMALLNEXT_TIMING_TEST_URL"])
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-development_ai_url", url, "-suggestion_timing", "NO"]
        app.launch()
        newGoal(app)
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText("35초 모의 펜 정리")
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        app.terminate()
        app.launchArguments = ["-ios_core_flow", "YES", "-development_ai_url", url, "-suggestion_timing", "YES"]
        app.launch()
        observe(app, button: "이대로 시작", kind: "first_action", outcome: "action",
                budget: 60, expectedAction: "펜 다섯 개 정리하기")
    }

    func testApprovedSingleScreen() throws {
        let environment = ProcessInfo.processInfo.environment
        try XCTSkipUnless(environment["SMALLNEXT_SCREEN_ONCE"] == "1",
                          "승인된 화면 측정의 현재 슬롯에서만 실행한다.")
        continueAfterFailure = false
        let kind = try XCTUnwrap(environment["SMALLNEXT_SCREEN_KIND"])
        XCTAssertTrue(["first_action", "smaller"].contains(kind))
        let url = try XCTUnwrap(environment["SMALLNEXT_TIMING_TEST_URL"])
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO",
                               "-development_ai_url", url, "-suggestion_timing", "YES"]
        app.launch()
        let button = kind == "first_action" ? "이대로 시작" : "더 작게"
        XCTAssertTrue(app.buttons[button].waitForExistence(timeout: 10))
        observe(app, button: button, kind: kind, outcome: "normal", budget: 180,
                mockOnly: environment["SMALLNEXT_SCREEN_MOCK"] == "1")
        app.terminate()
    }

    func testFirstInsufficientInfoRestoresAndReturnsToGoalList() throws {
        continueAfterFailure = false
        let url = try XCTUnwrap(ProcessInfo.processInfo.environment["SMALLNEXT_TIMING_TEST_URL"])
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-development_ai_url", url, "-suggestion_timing", "NO"]
        app.launch()
        newGoal(app)
        let goal = "정보 부족 안내 검증 \(UUID().uuidString)"
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText(goal)
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        app.buttons["이대로 시작"].tap()
        let title = "조금만 더 알려 주세요"
        let reason = "현재 제공된 정보로는 **당시 역할**을 확인할 수 없어요."
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts[reason].exists)
        XCTAssertTrue(app.buttons["돌아가기"].isHittable)
        XCTAssertFalse(app.buttons["완료"].exists)
        XCTAssertFalse(app.buttons["다시 시도"].exists)
        let editor = app.textFields["추가로 알려줄 내용"]
        XCTAssertTrue(editor.isHittable)
        // 버튼은 하나다. 적기 전에는 저장할 것도 보낼 것도 없다.
        XCTAssertFalse(app.buttons["저장"].isEnabled)
        XCTAssertFalse(app.buttons["이 정보로 다시 제안"].exists)
        XCTAssertNotNil(attach(app, name: "first-insufficient-info"))
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = "first-insufficient-info-accessibility-tree"
        tree.lifetime = .keepAlways
        add(tree)
        XCTAssertLessThan(app.staticTexts[title].frame.maxY, app.staticTexts[reason].frame.minY)
        XCTAssertLessThan(app.staticTexts[reason].frame.maxY, app.buttons["돌아가기"].frame.minY)
        app.buttons["돌아가기"].tap()
        assertSelectedGoal(app, goal: goal, completed: 0)
        app.buttons["닫기"].tap()
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
        typeAtEnd(editor, "제가 첫 문단을 작성했어요.")
        app.terminate()
        app.launch()
        XCTAssertTrue(editor.waitForExistence(timeout: 10))
        XCTAssertEqual(editor.value as? String, "제가 첫 문단을 작성했어요.")
        app.swipeUp()
        // 저장하지 않은 초안이 있는 동안에는 보내는 버튼이 없다.
        XCTAssertFalse(app.buttons["이 정보로 다시 제안"].exists)
        app.buttons["저장"].tap()
        XCTAssertTrue(savedStatus(app).waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["이 정보로 다시 제안"].exists)
        XCTAssertFalse(app.buttons["저장"].exists)
        XCTAssertNotNil(attach(app, name: "supplemental-confirmed-with-previous-notice"))
        let savedTree = XCTAttachment(string: app.debugDescription)
        savedTree.name = "supplemental-saved-accessibility-tree"
        savedTree.lifetime = .keepAlways
        add(savedTree)
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts[reason].exists)
        XCTAssertTrue(savedStatus(app).exists)
        XCTAssertEqual(editor.value as? String, "제가 첫 문단을 작성했어요.")
        scrollTo(app, editor)
        typeAtEnd(editor, " 수정 중")
        // 저장한 뒤 다시 고치면 `저장`으로 돌아가고 보낼 수 없다.
        XCTAssertTrue(app.buttons["저장"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["이 정보로 다시 제안"].exists)
        XCTAssertFalse(savedStatus(app).exists)
        XCTAssertNotNil(attach(app, name: "first-insufficient-info-large-text-restored"))
        scrollTo(app, app.buttons["돌아가기"]).tap()
        assertSelectedGoal(app, goal: goal, completed: 0)
        app.buttons["닫기"].tap()
        XCTAssertTrue(editor.waitForExistence(timeout: 10))
        XCTAssertEqual(editor.value as? String, "제가 첫 문단을 작성했어요. 수정 중")
    }

    func testConfirmedSupplementalFirstActionWaitsForExplicitRequestAndRestores() throws {
        continueAfterFailure = false
        let url = try XCTUnwrap(ProcessInfo.processInfo.environment["SMALLNEXT_TIMING_TEST_URL"])
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        let shared = try JSONSerialization.jsonObject(with: Data(contentsOf: root.appendingPathComponent("contracts/fixtures/insufficient-info.json"))) as! [String: Any]
        let scenario = shared["supplemental_first_action"] as! [String: Any]
        let confirmed = (scenario["confirmed_text"] as! String).replacingOccurrences(of: "\r\n", with: "\n")
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-development_ai_url", url, "-suggestion_timing", "NO"]
        app.launch()
        newGoal(app)
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText("정보 부족 안내 검증 \(UUID().uuidString)")
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        app.buttons["이대로 시작"].tap()
        let title = "조금만 더 알려 주세요"
        XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["이 정보로 다시 제안"].exists)
        let editor = app.textFields["추가로 알려줄 내용"]
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        typeAtEnd(editor, confirmed)
        XCTAssertFalse(app.buttons["이 정보로 다시 제안"].exists)
        app.swipeUp()
        app.buttons["저장"].tap()
        XCTAssertTrue(app.buttons["이 정보로 다시 제안"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts[title].exists)
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["이 정보로 다시 제안"].waitForExistence(timeout: 10))
        XCTAssertNotNil(attach(app, name: "confirmed-supplemental-awaiting-explicit-request"))
        if !app.buttons["이 정보로 다시 제안"].isHittable { app.swipeUp() }
        app.buttons["이 정보로 다시 제안"].tap()
        let response = scenario["response"] as! [String: Any]
        let task = (response["proposal"] as! [String: Any])["action"] as! String
        XCTAssertTrue(app.staticTexts[task].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["완료"].exists)
        XCTAssertFalse(app.buttons["이 정보로 다시 제안"].exists)
        XCTAssertNotNil(attach(app, name: "supplemental-first-action"))
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = "supplemental-first-action-accessibility-tree"
        tree.lifetime = .keepAlways
        add(tree)
        app.terminate()
        app.launch()
        XCTAssertTrue(app.staticTexts[task].waitForExistence(timeout: 10))
    }

    func testActionQuestionsRestoreAndRetryOriginalKindWithNewInformation() throws {
        continueAfterFailure = false
        let url = try XCTUnwrap(ProcessInfo.processInfo.environment["SMALLNEXT_TIMING_TEST_URL"])
        let question = "직접 확인할 수 있는 기록이 있나요?"
        let title = "조금만 더 알려 주세요"
        for kind in ["first_action", "smaller", "next_action", "replacement"] {
            let app = XCUIApplication()
            app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-development_ai_url", url, "-suggestion_timing", "NO"]
            app.launch()
            newGoal(app)
            let goal = "후속 질문 검증 \(kind) \(UUID().uuidString)"
            app.textFields["목표 한 문장"].tap()
            app.textFields["목표 한 문장"].typeText(goal)
            app.buttons["첫 행동 받기"].tap()
            XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
            app.buttons["이대로 시작"].tap()
            if kind != "first_action" {
                XCTAssertTrue(app.staticTexts["펜 다섯 개 정리하기"].waitForExistence(timeout: 10))
                if kind == "replacement" {
                    app.buttons["나중에"].tap()
                } else { app.buttons[kind == "smaller" ? "더 작게" : "완료"].tap() }
            }
            // 더 작게의 입력란은 읽히는 이름이 따로 있고, 그 밖의 질문은 질문이 입력란의 이름이다.
            let field = app.textFields[kind == "smaller" ? "가장 먼저 막히는 지점" : question]
            XCTAssertTrue(field.waitForExistence(timeout: 10))
            if !field.isHittable { app.swipeUp() }
            field.tap()
            field.typeText("모르고 확인할 자료도 없어요.")
            app.terminate()
            app.launch()
            XCTAssertTrue(field.waitForExistence(timeout: 10))
            XCTAssertEqual(field.value as? String, "모르고 확인할 자료도 없어요.")
            if !field.isHittable { app.swipeUp() }
            XCTAssertNotNil(attach(app, name: "\(kind)-question-restored"))
            if !app.buttons["답하기"].isHittable { app.swipeUp() }
            app.buttons["답하기"].tap()
            XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
            XCTAssertFalse(app.buttons["다시 시도"].exists)
            XCTAssertFalse(app.buttons["완료"].exists)
            XCTAssertNotNil(attach(app, name: "\(kind)-information-notice"))
            let tree = XCTAttachment(string: app.debugDescription)
            tree.name = "\(kind)-question-notice-accessibility-tree"
            tree.lifetime = .keepAlways
            add(tree)
            app.buttons["돌아가기"].tap()
            if kind == "smaller" {
                XCTAssertTrue(app.staticTexts["펜 다섯 개 정리하기"].waitForExistence(timeout: 10))
                XCTAssertTrue(app.buttons["완료"].exists)
                app.buttons["목표"].tap()
            }
            assertSelectedGoal(app, goal: goal, completed: kind == "next_action" ? 1 : 0)
            app.terminate()
            app.launch()
            XCTAssertTrue(app.staticTexts[title].waitForExistence(timeout: 10))
            let supplemental = app.textFields["추가로 알려줄 내용"]
            XCTAssertTrue(supplemental.waitForExistence(timeout: 5))
            typeAtEnd(supplemental, "제가 첫 문단을 작성했어요.")
            if !app.buttons["저장"].isHittable { app.swipeUp() }
            app.buttons["저장"].tap()
            XCTAssertTrue(savedStatus(app).waitForExistence(timeout: 5))
            app.terminate()
            app.launch()
            let retry = app.buttons["이 정보로 다시 제안"]
            XCTAssertTrue(retry.waitForExistence(timeout: 10))
            if !retry.isHittable { app.swipeUp() }
            XCTAssertNotNil(attach(app, name: "\(kind)-supplemental-restored"))
            retry.tap()
            let action = "확인한 첫 문단을 메모에 옮기기"
            XCTAssertTrue(app.staticTexts[action].waitForExistence(timeout: 10))
            XCTAssertTrue(app.buttons["완료"].exists)
            XCTAssertFalse(retry.exists)
            XCTAssertNotNil(attach(app, name: "\(kind)-supplemental-action"))
            let retryTree = XCTAttachment(string: app.debugDescription)
            retryTree.name = "\(kind)-supplemental-accessibility-tree"
            retryTree.lifetime = .keepAlways
            add(retryTree)
            app.terminate()
            app.launch()
            XCTAssertTrue(app.staticTexts[action].waitForExistence(timeout: 10))
            app.buttons["목표"].tap()
            assertSelectedGoal(app, goal: goal, completed: kind == "next_action" ? 1 : 0)
            app.terminate()
        }
    }

    func testSupplementalFocusAndDeletionKeepSameNamedGoal() throws {
        continueAfterFailure = false
        let url = try XCTUnwrap(ProcessInfo.processInfo.environment["SMALLNEXT_TIMING_TEST_URL"])
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-development_ai_url", url, "-suggestion_timing", "NO"]
        app.launch()
        let goal = "정보 부족 안내 검증 삭제 \(UUID().uuidString)"
        let editor = app.textFields["추가로 알려줄 내용"]
        for text in ["남길 목표의 보충 내용", "삭제할 목표의 보충 내용"] {
            newGoal(app)
            app.textFields["목표 한 문장"].tap()
            app.textFields["목표 한 문장"].typeText(goal)
            app.buttons["첫 행동 받기"].tap()
            XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
            app.buttons["이대로 시작"].tap()
            XCTAssertTrue(editor.waitForExistence(timeout: 10))
            typeAtEnd(editor, text)
            if !app.buttons["저장"].isHittable { app.swipeUp() }
            app.buttons["저장"].tap()
            XCTAssertTrue(savedStatus(app).waitForExistence(timeout: 5))
        }
        typeAtEnd(editor, " 편집")
        app.terminate()
        app.launch()
        XCTAssertTrue(editor.waitForExistence(timeout: 10))
        XCTAssertEqual(editor.value as? String, "삭제할 목표의 보충 내용 편집")
        // 저장하지 않은 초안으로 다시 열면 자동 초점으로 이어 쓸 수 있어야 한다. 탭으로 초점 누락을 가리지 않는다.
        editor.typeText(" 중")
        XCTAssertEqual(editor.value as? String, "삭제할 목표의 보충 내용 편집 중")
        openGoalView(app)
        app.buttons["목표 삭제"].tap()
        let confirmation = app.alerts["목표를 삭제할까요?"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 5))
        confirmation.buttons["취소"].tap()
        app.buttons["닫기"].tap()
        XCTAssertEqual(editor.value as? String, "삭제할 목표의 보충 내용 편집 중")
        XCTAssertNotNil(attach(app, name: "supplemental-delete-cancelled"))
        openGoalView(app)
        app.buttons["목표 삭제"].tap()
        confirmation.buttons["삭제"].tap()
        app.buttons["목표"].tap()
        let entries = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", goal + ","))
        XCTAssertTrue(entries.firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(entries.count, 1)
        entries.firstMatch.tap()
        XCTAssertTrue(editor.waitForExistence(timeout: 5))
        XCTAssertEqual(editor.value as? String, "남길 목표의 보충 내용")
        app.terminate()
        app.launch()
        XCTAssertTrue(editor.waitForExistence(timeout: 10))
        XCTAssertEqual(editor.value as? String, "남길 목표의 보충 내용")
        XCTAssertNotNil(attach(app, name: "supplemental-same-name-retained"))
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = "supplemental-same-name-retained-accessibility-tree"
        tree.lifetime = .keepAlways
        add(tree)
    }

    func testObservationRejectsMissingScreenshotAndLateCapture() {
        XCTAssertEqual(termination(elapsed: 59, budget: 60, screenshotHash: nil), "missing")
        XCTAssertEqual(termination(elapsed: 60.1, budget: 60, screenshotHash: "hash"), "time_exceeded")
        XCTAssertEqual(termination(elapsed: 59, budget: 60, screenshotHash: "hash"), "observed")
    }

    /// 늘 밤 토큰으로 바꾼 버튼이 라벨 그대로 48pt 이상의 터치 영역을 갖는다.
    func testLocalCoreFlowFireflyButtonsKeepLabelsAndTouchTargets() {
        continueAfterFailure = false
        let app = localApp()
        newGoal(app)
        for label in ["목표", "첫 행동 받기"] { assertTouchTarget(app.buttons[label], label) }
        startLocalGoal(app, goal: "터치 영역 확인 \(UUID().uuidString)", firstAction: "목표와 관련된 첫 자료 하나 열기")
        for label in ["목표", "설명·메모", "완료", "더 작게", "나중에"] { assertTouchTarget(app.buttons[label], label) }
        XCTAssertNotNil(attach(app, name: "local-core-firefly-action"))
        openGoalView(app)
        for label in ["문구 수정", "목표 중단", "목표 삭제"] { assertTouchTarget(scrollTo(app, app.buttons[label]), label) }
        XCTAssertNotNil(attach(app, name: "local-core-firefly-goal"))
    }

    /// `목표` 시트 하나: 선택한 목표의 문구·완료 조건·`중단`·`삭제`, `나중에 할 행동`과 `다시 시작`, `다른 목표`가 한 시트에 있다.
    /// 다른 목표로 갔다 와도 각 목표의 진행과 입력 초안이 남는다.
    func testGoalSheetCombinesGoalsAndSelectedGoalAndKeepsEachGoalsProgress() {
        continueAfterFailure = false
        let app = localApp()
        let runID = UUID().uuidString
        let goal = "목표 시트 확인 \(runID)"
        let other = "다른 목표 확인 \(runID)"
        let first = "목표와 관련된 첫 자료 하나 열기"
        let replacement = "목표에 대해 떠오르는 생각 한 줄 적기"
        startLocalGoal(app, goal: goal, firstAction: first)
        typeResult(app, "첫 행동 메모")
        app.buttons["나중에"].tap()
        XCTAssertTrue(app.staticTexts[replacement].waitForExistence(timeout: 10))

        app.buttons["목표"].tap()
        XCTAssertTrue(sheetTitle(app, "목표").waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["목표 보기"].exists)
        XCTAssertFalse(app.staticTexts["목표 목록"].exists)
        XCTAssertFalse(app.staticTexts["목표 보기"].exists)
        // 선택한 목표는 맨 위에 한 번만 나온다. 다른 목표의 줄로 되풀이하지 않는다.
        XCTAssertTrue(app.staticTexts[goal].exists)
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", goal + ",")).count, 0)
        let resume = scrollTo(app, app.buttons["다시 시작: \(first)"])
        XCTAssertTrue(app.staticTexts["끝나면 ‘\(goal)’ 목표를 다 마쳤어요"].exists)
        XCTAssertTrue(app.staticTexts["나중에 할 행동"].exists)
        XCTAssertFalse(app.staticTexts["다시 시작하면 하던 행동은 나중에 할 행동으로 옮겨요."].exists)
        XCTAssertTrue(app.staticTexts["끝나면 자료가 화면에 보여요"].exists)
        assertTouchTarget(resume, "다시 시작")
        for label in ["문구 수정", "목표 중단", "목표 삭제"] { assertTouchTarget(scrollTo(app, app.buttons[label]), label) }
        assertTouchTarget(app.buttons["닫기"], "닫기")
        assertTouchTarget(app.buttons["새 목표"], "새 목표")
        XCTAssertNotNil(attach(app, name: "goal-sheet-selected-goal"))
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = "goal-sheet-accessibility-tree"
        tree.lifetime = .keepAlways
        add(tree)
        scrollTo(app, app.buttons["다시 시작: \(first)"]).tap()
        XCTAssertTrue(app.staticTexts[first].waitForExistence(timeout: 10))
        XCTAssertFalse(sheetTitle(app, "목표").exists)
        XCTAssertEqual(resultValue(app), "첫 행동 메모")

        startLocalGoal(app, goal: other, firstAction: first)
        typeResult(app, "다른 목표 메모")
        selectLocalGoal(app, goal: goal)
        XCTAssertTrue(app.staticTexts[first].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), "첫 행동 메모")
        openGoalView(app)
        // 고른 목표의 `나중에 할 행동`은 그 목표의 것이다.
        XCTAssertTrue(scrollTo(app, app.buttons["다시 시작: \(replacement)"]).exists)
        app.buttons["닫기"].tap()
        selectLocalGoal(app, goal: other)
        XCTAssertTrue(app.staticTexts[first].waitForExistence(timeout: 10))
        XCTAssertEqual(resultValue(app), "다른 목표 메모")
        openGoalView(app)
        XCTAssertFalse(app.buttons["다시 시작: \(replacement)"].exists)
    }

    /// 시작할 때는 동의를 묻지 않는다. AI에 보내는 명령을 누르면 시트로 묻고, `나중에`와 끌어내리기는 아무것도 보내지 않는다.
    /// 동의하면 누른 명령이 실행된다. 철회하면 목표를 그대로 보여 주고 다음 요청에서 다시 묻는다.
    func testConsentSheetOpensOnRequestAndDecliningKeepsTheGoal() {
        continueAfterFailure = false
        let app = serverApp()
        let title = app.staticTexts["목표를 AI에 보내도 될까요?"]
        let declined = app.staticTexts["보내지 않았어요. 적은 내용은 그대로 있어요."]
        newGoal(app)
        XCTAssertFalse(title.exists)
        let field = app.textFields["목표 한 문장"]
        field.tap()
        field.typeText("동의 확인 \(UUID().uuidString)")
        let goal = field.value as? String ?? ""

        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(title.waitForExistence(timeout: 10))
        let agree = app.buttons["동의하고 첫 행동 받기"]
        let later = app.buttons["나중에"]
        assertTouchTarget(agree, "동의하고 첫 행동 받기")
        assertTouchTarget(later, "나중에")
        XCTAssertEqual(agree.frame.size.width, later.frame.size.width, accuracy: 1)
        XCTAssertEqual(agree.frame.size.height, later.frame.size.height, accuracy: 1)
        XCTAssertNotNil(attach(app, name: "consent-sheet"))
        // 가로 화면에서도 스크롤하지 않고 두 버튼이 함께 보인다.
        XCUIDevice.shared.orientation = .landscapeLeft
        XCTAssertTrue(later.waitForExistence(timeout: 10))
        XCTAssertTrue(agree.isHittable)
        XCTAssertTrue(later.isHittable)
        XCTAssertEqual(agree.frame.size.width, later.frame.size.width, accuracy: 1)
        XCTAssertNotNil(attach(app, name: "consent-sheet-landscape"))
        XCUIDevice.shared.orientation = .portrait
        later.tap()
        XCTAssertTrue(declined.waitForExistence(timeout: 10))
        XCTAssertEqual(field.value as? String, goal)
        XCTAssertNotNil(attach(app, name: "consent-declined"))

        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(title.waitForExistence(timeout: 10))
        XCTAssertFalse(declined.exists)
        // 60pt와 200pt를 끌어서는 닫히지 않는다. 화면 아래까지 충분히 끈다.
        let grip = title.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        grip.press(forDuration: 0.1, thenDragTo: grip.withOffset(CGVector(dx: 0, dy: 450)))
        XCTAssertTrue(declined.waitForExistence(timeout: 10))
        XCTAssertFalse(title.exists)
        XCTAssertEqual(field.value as? String, goal)

        // 서버 설정이 없는 빌드라 동의하고 실행한 명령은 `사용 불가`로 끝난다.
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(agree.waitForExistence(timeout: 10))
        agree.tap()
        XCTAssertTrue(app.staticTexts["지금은 행동을 받을 수 없어요"].waitForExistence(timeout: 10))
        XCTAssertFalse(title.exists)

        openGoalSheet(app)
        XCTAssertFalse(app.buttons["AI 전송 동의 철회"].exists)
        openAIInfo(app)
        let withdraw = scrollTo(app, app.buttons["AI 전송 동의 철회"])
        assertTouchTarget(withdraw, "AI 전송 동의 철회")
        XCTAssertNotNil(attach(app, name: "goal-sheet-withdraw"))
        withdraw.tap()
        XCTAssertTrue(app.staticTexts[Self.notConsented].waitForExistence(timeout: 10))
        XCTAssertFalse(withdraw.exists)
        // 뒤로 가면 목표가 그대로 있다.
        backToGoalList(app)
        XCTAssertTrue(app.staticTexts[goal].exists)
        app.buttons["닫기"].tap()
        XCTAssertTrue(app.staticTexts["AI에 보내는 데 동의하면 행동을 받을 수 있어요"].waitForExistence(timeout: 10))
        XCTAssertFalse(title.exists)
        app.buttons["다시 시도"].tap()
        XCTAssertTrue(title.waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["동의하고 계속"].exists)
        XCTAssertNotNil(attach(app, name: "consent-after-withdraw"))
        later.tap()
        XCTAssertTrue(declined.waitForExistence(timeout: 10))
        app.terminate()
    }

    /// 기록 삭제는 동의가 없을 때도 있을 때도 `목표` 시트의 `AI와 내 정보`에서 하고, 그 화면에 남아 결과를 보여 준다.
    func testGoalSheetDeletesRecordsWithAndWithoutConsent() {
        continueAfterFailure = false
        let app = serverApp()
        for consented in [false, true] {
            newGoal(app)
            app.textFields["목표 한 문장"].tap()
            app.textFields["목표 한 문장"].typeText("삭제 확인 \(UUID().uuidString)")
            if consented {
                app.buttons["첫 행동 받기"].tap()
                XCTAssertTrue(app.buttons["동의하고 첫 행동 받기"].waitForExistence(timeout: 10))
                app.buttons["동의하고 첫 행동 받기"].tap()
                XCTAssertTrue(app.staticTexts["지금은 행동을 받을 수 없어요"].waitForExistence(timeout: 10))
            }
            openGoalSheet(app)
            openAIInfo(app)
            XCTAssertEqual(app.buttons["AI 전송 동의 철회"].exists, consented)
            let licenses = scrollTo(app, app.buttons["오픈소스 라이선스"])
            assertTouchTarget(licenses, "오픈소스 라이선스")
            licenses.tap()
            XCTAssertTrue(sheetTitle(app, "오픈소스 라이선스").waitForExistence(timeout: 10))
            XCTAssertTrue(app.staticTexts["GRDB.swift"].exists)
            app.buttons["뒤로"].tap()
            XCTAssertTrue(sheetTitle(app, "AI와 내 정보").waitForExistence(timeout: 10))
            let delete = scrollTo(app, app.buttons["이 기기의 목표와 기록 삭제"])
            assertTouchTarget(delete, "이 기기의 목표와 기록 삭제")
            delete.tap()
            XCTAssertTrue(app.alerts.buttons["삭제"].waitForExistence(timeout: 10))
            app.alerts.buttons["삭제"].tap()
            XCTAssertTrue(app.staticTexts["이 기기의 목표와 기록을 삭제했어요."].waitForExistence(timeout: 10))
            XCTAssertNotNil(attach(app, name: "goal-sheet-deleted-\(consented)"))
            backToGoalList(app)
            XCTAssertTrue(app.staticTexts["저장한 목표가 없어요."].exists)
            app.buttons["닫기"].tap()
            // 지운 입력이 남지 않아 요청 버튼을 누를 수 없다.
            XCTAssertTrue(app.buttons["첫 행동 받기"].waitForExistence(timeout: 10))
            XCTAssertFalse(app.buttons["첫 행동 받기"].isEnabled)
        }
        app.terminate()
    }

    /// 시작 경로: 목표 입력의 `첫 행동 받기` → 완료 조건 확인 → 대기 제목 `첫 행동을 찾고 있어요`.
    /// 취소·연결 문제에서는 대기 제목 대신 원인이 제목이고 `다시 시도`가 있다. 버튼이 말하는 것을 본문으로 되풀이하지 않는다.
    func testStartPathTitlesWaitingAndErrors() {
        continueAfterFailure = false
        let app = localApp()
        newGoal(app)
        XCTAssertFalse(app.buttons["목표 정리"].exists)
        assertTouchTarget(app.buttons["첫 행동 받기"], "첫 행동 받기")
        let goal = "시작 경로 확인 \(UUID().uuidString)"
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText(goal)
        XCTAssertNotNil(attach(app, name: "start-goal-input"))
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        XCTAssertNotNil(attach(app, name: "start-completion-criteria"))
        app.terminate()

        // 응답하지 않는 주소(TEST-NET-1)로 대기 화면을 붙잡는다.
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-suggestion_timing", "NO",
                               "-development_ai_url", "http://192.0.2.1:9"]
        app.launch()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        app.buttons["이대로 시작"].tap()
        let waiting = "첫 행동을 찾고 있어요"
        XCTAssertTrue(app.staticTexts[waiting].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["30초쯤 걸릴 수 있어요"].exists)
        XCTAssertFalse(app.staticTexts["다음 행동을 찾고 있어요"].exists)
        // 시스템 진행 표시는 모션 줄이기에서만 보인다. 평소에는 헤매는 반딧불이가 대신한다.
        XCTAssertEqual(app.activityIndicators.firstMatch.exists, UIAccessibility.isReduceMotionEnabled)
        assertTouchTarget(app.buttons["취소"], "취소")
        XCTAssertNotNil(attach(app, name: "start-waiting"))
        app.buttons["취소"].tap()
        let cancelled = "행동 찾기를 취소했어요"
        XCTAssertTrue(app.staticTexts[cancelled].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["원할 때 다시 시도할 수 있어요."].exists)
        XCTAssertFalse(app.staticTexts[waiting].exists)
        assertTouchTarget(app.buttons["다시 시도"], "다시 시도")
        app.terminate()

        // 닫힌 포트는 연결 문제다.
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-suggestion_timing", "NO",
                               "-development_ai_url", "http://127.0.0.1:9"]
        app.launch()
        XCTAssertTrue(app.buttons["다시 시도"].waitForExistence(timeout: 10))
        app.buttons["다시 시도"].tap()
        let connection = "인터넷 연결이 끊겼어요"
        XCTAssertTrue(app.staticTexts[connection].waitForExistence(timeout: 20))
        // 제목이 원인을 말하므로 본문이 없다.
        XCTAssertFalse(app.staticTexts["인터넷 연결을 확인한 뒤 다시 시도해 주세요."].exists)
        XCTAssertFalse(app.staticTexts[waiting].exists)
        XCTAssertFalse(app.buttons["취소"].exists)
        assertTouchTarget(app.buttons["다시 시도"], "다시 시도")
        XCTAssertNotNil(attach(app, name: "start-connection-error"))
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = "start-connection-error-accessibility-tree"
        tree.lifetime = .keepAlways
        add(tree)
        app.terminate()

        // Debug 공급자로 돌아오면 다시 시도로 첫 행동을 받는다.
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-suggestion_timing", "NO"]
        app.launch()
        XCTAssertTrue(app.buttons["다시 시도"].waitForExistence(timeout: 10))
        app.buttons["다시 시도"].tap()
        XCTAssertTrue(app.staticTexts["목표와 관련된 첫 자료 하나 열기"].waitForExistence(timeout: 10))
    }

    /// 다른 행동이 없는 보류 화면은 제목 `미뤄 둔 행동만 남았어요` 하나이고 `하나 끝났어요.`가 나오지 않는다. 중단한 목표의 제목은 `중단한 목표`다.
    func testOnHoldAndStoppedGoalScreensUseTheirTitles() {
        continueAfterFailure = false
        let app = localApp()
        let first = "목표와 관련된 첫 자료 하나 열기"
        let replacement = "목표에 대해 떠오르는 생각 한 줄 적기"
        startLocalGoal(app, goal: "상태 화면 확인 \(UUID().uuidString)", firstAction: first)
        app.buttons["나중에"].tap()
        XCTAssertTrue(app.staticTexts[replacement].waitForExistence(timeout: 10))
        app.buttons["나중에"].tap()
        let title = app.staticTexts.matching(NSPredicate(format: "label == %@", "미뤄 둔 행동만 남았어요"))
        XCTAssertTrue(title.firstMatch.waitForExistence(timeout: 10))
        // 제목 하나로 합쳤다. 같은 소제목을 다시 두지 않는다.
        XCTAssertEqual(title.count, 1)
        XCTAssertFalse(app.staticTexts["나중에 할 행동"].exists)
        XCTAssertLessThan(title.firstMatch.frame.maxY, app.staticTexts[first].frame.minY)
        XCTAssertFalse(app.staticTexts["보류 중"].exists)
        XCTAssertFalse(app.staticTexts["하나 끝났어요."].exists)
        XCTAssertFalse(app.buttons["완료"].exists)
        XCTAssertTrue(app.staticTexts["끝나면 자료가 화면에 보여요"].exists)
        XCTAssertTrue(app.staticTexts["끝나면 생각 한 줄이 남아요"].exists)
        assertTouchTarget(scrollTo(app, app.buttons["다른 행동 찾기"]), "다른 행동 찾기")
        for task in [first, replacement] { assertTouchTarget(scrollTo(app, app.buttons["다시 시작: \(task)"]), "다시 시작") }
        XCTAssertNotNil(attach(app, name: "state-on-hold"))
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = "state-on-hold-accessibility-tree"
        tree.lifetime = .keepAlways
        add(tree)
        app.terminate()
        app.launch()
        XCTAssertTrue(title.firstMatch.waitForExistence(timeout: 10))
        XCTAssertEqual(title.count, 1)
        scrollTo(app, app.buttons["다시 시작: \(first)"]).tap()
        XCTAssertTrue(app.buttons["완료"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts[first].exists)
        XCTAssertFalse(app.staticTexts["하나 끝났어요."].exists)

        openGoalView(app)
        scrollTo(app, app.buttons["목표 중단"]).tap()
        XCTAssertTrue(app.staticTexts["중단한 목표"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["진행 상태와 입력·기록을 보관했어요."].exists)
        XCTAssertFalse(app.buttons["완료"].exists)
        XCTAssertNotNil(attach(app, name: "state-stopped-goal"))
    }

    /// 사용 한도(HTTP 429)는 바로 다시 해도 풀리지 않는다. 제목은 원인, 본문은 다시 채워지는 때이고 `다시 시도해 주세요.`를 붙이지 않으며 버튼은 `행동 받기`다.
    func testBudgetLimitTellsWhenItRefillsWithoutRetryWording() throws {
        continueAfterFailure = false
        let server = try StatusServer(status: 429)
        defer { server.stop() }
        let app = localApp()
        newGoal(app)
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText("사용 한도 확인 \(UUID().uuidString)")
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        app.terminate()

        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-suggestion_timing", "NO",
                               "-development_ai_url", "http://127.0.0.1:\(server.port)"]
        app.launch()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        app.buttons["이대로 시작"].tap()
        let notice = "사용 한도를 다 썼어요"
        XCTAssertTrue(app.staticTexts[notice].waitForExistence(timeout: 20))
        // 원인은 제목, 다시 채워지는 때는 제목 아래의 따로 된 본문이다.
        let refill = app.staticTexts["한도가 다시 채워지면 이어서 받을 수 있어요."]
        XCTAssertTrue(refill.exists)
        XCTAssertGreaterThanOrEqual(refill.frame.minY, app.staticTexts[notice].frame.maxY)
        XCTAssertFalse(app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", "다시 시도해 주세요")).firstMatch.exists)
        XCTAssertFalse(app.buttons["다시 시도"].exists)
        assertTouchTarget(app.buttons["행동 받기"], "행동 받기")
        XCTAssertNotNil(attach(app, name: "start-budget-limit"))
        // 누를 때만 다시 요청한다. 한도가 그대로면 같은 안내가 다시 나온다.
        app.buttons["행동 받기"].tap()
        XCTAssertTrue(app.staticTexts[notice].waitForExistence(timeout: 20))
        XCTAssertGreaterThanOrEqual(server.requests, 2)
    }

    /// 실행 화면: 머리줄의 목표 문구(스크린리더 이름은 `목표`)와 `N개 완료`, 빈 병 아래 한 줄, `약 N분`·`끝나면`, 막대 `완료`·`더 작게`·`나중에`, 글 아래 `되돌리기`, `설명·메모` 시트.
    func testLocalCoreFlowActionScreenCompletesSplitsUndoesDefersAndOpensNotes() {
        continueAfterFailure = false
        let app = localApp()
        let first = "목표와 관련된 첫 자료 하나 열기"
        let next = "연 자료에서 지금 할 한 가지를 고르기"
        let goal = "실행 화면 확인 \(UUID().uuidString)"
        startLocalGoal(app, goal: goal, firstAction: first)
        XCTAssertEqual(app.buttons["목표"].value as? String, goal)
        // 목표 문구가 길어도 완료 수와 겹치거나 화면 밖으로 밀지 않는다.
        let count = app.staticTexts["완료한 행동 0개"]
        XCTAssertLessThanOrEqual(app.buttons["목표"].frame.maxX, count.frame.minX)
        XCTAssertLessThanOrEqual(count.frame.maxX, app.windows.firstMatch.frame.maxX)
        let emptyJar = app.staticTexts["끝낸 행동이 반딧불이로 모여요"]
        XCTAssertTrue(emptyJar.waitForExistence(timeout: 10))
        XCTAssertLessThanOrEqual(emptyJar.frame.maxY, app.staticTexts[first].frame.minY)
        XCTAssertTrue(app.staticTexts["완료한 행동 0개"].exists)
        XCTAssertTrue(app.staticTexts["약 3분"].exists)
        XCTAssertTrue(app.staticTexts["끝나면 자료가 화면에 보여요"].exists)
        XCTAssertFalse(app.buttons["더 보기"].exists)
        XCTAssertFalse(app.staticTexts["지금 할 행동"].exists)
        XCTAssertNotNil(attach(app, name: "action-empty-jar"))
        let actionTop = app.staticTexts[first].frame.minY
        app.buttons["완료"].tap()
        // 완료 직후에만 `하나 끝났어요.`가 나오고, 연출 동안 막대는 누를 수 없다.
        let done = app.staticTexts["하나 끝났어요."]
        XCTAssertTrue(appearsDuringCompletion(done))
        // 문구가 행동 글 자리에 나온다. 병은 글 위에 놓이므로 병도 움직이지 않는다. 문구는 잠깐만 보이므로 자리를 먼저 본다.
        XCTAssertEqual(done.frame.minY, actionTop, accuracy: 4)
        XCTAssertFalse(app.buttons["완료"].isEnabled)
        XCTAssertNotNil(attach(app, name: "action-completion"))
        XCTAssertTrue(app.staticTexts[next].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["하나 끝났어요."].exists)
        XCTAssertTrue(app.buttons["완료"].isEnabled)
        XCTAssertTrue(app.staticTexts["완료한 행동 1개"].waitForExistence(timeout: 10))
        XCTAssertFalse(emptyJar.exists)
        XCTAssertNotNil(attach(app, name: "action-one-done"))
        app.buttons["더 작게"].tap()
        XCTAssertTrue(app.staticTexts["첫 부분만: \(next)"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["원래 \(next)"].exists)
        assertTouchTarget(app.buttons["되돌리기"], "되돌리기")
        XCTAssertNotNil(attach(app, name: "action-smaller"))
        app.buttons["되돌리기"].tap()
        XCTAssertTrue(app.staticTexts[next].waitForExistence(timeout: 10))
        openNotes(app)
        XCTAssertNotNil(attach(app, name: "action-notes"))
        closeNotes(app)
        app.buttons["나중에"].tap()
        XCTAssertTrue(app.staticTexts[next].waitForNonExistence(timeout: 10))
        XCTAssertTrue(app.buttons["완료"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts["하나 끝났어요."].exists)
        // 보류 직후 대체 행동에서도 `설명·메모`가 열린다(#491).
        openNotes(app)
        closeNotes(app)
    }

    /// 가장 큰 접근성 글꼴에서도 행동 글이 머리줄 아래 첫 화면에 있다(병은 줄거나 숨는다).
    func testLocalCoreFlowLargestTextKeepsActionBelowHeaderOnFirstScreen() {
        continueAfterFailure = false
        let app = localApp()
        let first = "목표와 관련된 첫 자료 하나 열기"
        startLocalGoal(app, goal: "큰 글꼴 확인 \(UUID().uuidString)", firstAction: first)
        app.terminate()
        app.launchArguments += ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let action = app.staticTexts[first]
        XCTAssertTrue(action.waitForExistence(timeout: 10))
        XCTAssertTrue(action.isHittable)
        XCTAssertGreaterThanOrEqual(action.frame.minY, app.buttons["목표"].frame.maxY)
        XCTAssertLessThan(action.frame.minY, app.windows.firstMatch.frame.maxY)
        XCTAssertFalse(app.staticTexts["끝낸 행동이 반딧불이로 모여요"].exists)
        XCTAssertNotNil(attach(app, name: "action-largest-text"))
        // 병이 숨은 채 완료하면 연출 중에도 병을 다시 보이지 않는다. `하나 끝났어요.`는 바로 행동 글 자리에 나온다.
        let actionTop = action.frame.minY
        app.buttons["완료"].tap()
        // 병이 숨으면 모션 줄이기처럼 약 1초만 보이므로 누른 직후 바로 본다.
        let done = app.staticTexts["하나 끝났어요."]
        XCTAssertTrue(done.exists)
        XCTAssertLessThan(abs(done.frame.minY - actionTop), 24)
        XCTAssertNotNil(attach(app, name: "completion-largest-text"))
    }

    /// 연출 중에 같은 목표의 보류 결과(제안 실패)가 와도 연출을 끊지 않고, 보류 화면은 연출이 끝난 뒤 나온다.
    func testHoldProblemDuringTheCompletionWaitsForItToEnd() {
        continueAfterFailure = false
        let app = localApp()
        let first = "목표와 관련된 첫 자료 하나 열기"
        let replacement = "목표에 대해 떠오르는 생각 한 줄 적기"
        startLocalGoal(app, goal: "완료 중 보류 확인 \(UUID().uuidString)", firstAction: first)
        app.buttons["나중에"].tap()
        XCTAssertTrue(app.staticTexts[replacement].waitForExistence(timeout: 10))
        app.terminate()
        // 닫힌 포트라 다음 제안은 연출 중에 바로 연결 문제로 끝난다.
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-suggestion_timing", "NO",
                               "-development_ai_url", "http://127.0.0.1:9"]
        app.launch()
        XCTAssertTrue(app.staticTexts[replacement].waitForExistence(timeout: 10))
        app.buttons["완료"].tap()
        let done = app.staticTexts["하나 끝났어요."]
        let problem = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "인터넷 연결이 끊겼어요")).firstMatch
        // 연결 문제는 바로 오지만 연출이 끝날 때까지 보류 화면은 나오지 않는다.
        // 문구가 나온 뒤(0.65초)까지 지켜보고, 연출이 끝나기 전(약 1.3초)에 문구가 남아 있는지 본다.
        let watched = Date(timeIntervalSinceNow: 0.8)
        while Date() < watched { XCTAssertFalse(problem.exists) }
        XCTAssertTrue(done.exists)
        XCTAssertNotNil(attach(app, name: "completion-before-hold"))
        XCTAssertTrue(problem.waitForExistence(timeout: 10))
        XCTAssertFalse(done.exists)
        XCTAssertTrue(app.staticTexts["완료한 행동 1개"].exists)
        XCTAssertNotNil(attach(app, name: "hold-after-completion"))
    }

    /// 목표 입력의 예시 칩은 입력란이 비어 있을 때만 보이고, 누르면 적은 것처럼 채워져 초안으로 저장된다.
    func testGoalExampleChipsFillAndSaveTheDraft() {
        continueAfterFailure = false
        deleteLocalData()
        let app = localApp()
        let field = app.textFields["목표 한 문장"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        let examples = ["방 청소하기", "시험 공부하기", "보고서 쓰기"]
        for example in examples { assertTouchTarget(app.buttons[example], example) }
        XCTAssertFalse(app.buttons["첫 행동 받기"].isEnabled)
        XCTAssertNotNil(attach(app, name: "goal-example-chips"))
        app.buttons["시험 공부하기"].tap()
        XCTAssertEqual(field.value as? String, "시험 공부하기")
        for example in examples { XCTAssertFalse(app.buttons[example].exists, example) }
        XCTAssertTrue(app.buttons["첫 행동 받기"].isEnabled)

        app.terminate()
        app.launch()
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        XCTAssertEqual(field.value as? String, "시험 공부하기")
        XCTAssertFalse(app.buttons["방 청소하기"].exists)
        app.terminate()
        // 남은 초안이 다음 테스트의 목표 입력에 섞이지 않게 지운다.
        deleteLocalData()
    }

    /// `더 작게` 힌트는 처음 받은 행동에서 한 번만 보인다. 닫거나 막대의 명령을 쓰면 다시 나오지 않고, 기록을 모두 지우면 처음으로 돌아간다.
    func testSmallerHintShowsOnlyOnce() {
        continueAfterFailure = false
        let first = "목표와 관련된 첫 자료 하나 열기"
        let text = "버거우면 ‘더 작게’를 눌러요"
        for dismissal in ["힌트 닫기", "더 작게"] {
            deleteLocalData()
            let app = localApp()
            let goal = "힌트 확인 \(UUID().uuidString)"
            startLocalGoal(app, goal: goal, firstAction: first)
            let hint = app.staticTexts[text]
            XCTAssertTrue(hint.waitForExistence(timeout: 10))
            assertTouchTarget(app.buttons["힌트 닫기"], "힌트 닫기")
            XCTAssertNotNil(attach(app, name: "smaller-hint"))
            // 새 목표를 시작하거나 다른 목표로 옮기는 것은 힌트를 닫거나 명령을 쓴 것이 아니다.
            startLocalGoal(app, goal: "힌트 확인 \(UUID().uuidString)", firstAction: first)
            XCTAssertTrue(hint.waitForExistence(timeout: 10))
            selectLocalGoal(app, goal: goal)
            XCTAssertTrue(hint.waitForExistence(timeout: 10))
            app.buttons[dismissal].tap()
            XCTAssertTrue(hint.waitForNonExistence(timeout: 10))
            if dismissal == "더 작게" {
                XCTAssertTrue(app.buttons["되돌리기"].waitForExistence(timeout: 10))
                app.buttons["되돌리기"].tap()
                XCTAssertTrue(app.staticTexts[first].waitForExistence(timeout: 10))
                XCTAssertFalse(hint.exists)
            }
            app.terminate()
            app.launch()
            XCTAssertTrue(app.buttons["더 작게"].waitForExistence(timeout: 10))
            XCTAssertFalse(hint.exists)
            app.terminate()
        }
    }

    private func resultField(_ app: XCUIApplication) -> XCUIElement { app.textFields["결과나 메모"] }

    /// 결과 메모는 `설명·메모` 시트에 있다. 시트를 열어 적고 닫는다.
    private func typeResult(_ app: XCUIApplication, _ text: String) {
        openNotes(app)
        resultField(app).tap()
        resultField(app).typeText(text)
        closeNotes(app)
    }

    private func resultValue(_ app: XCUIApplication) -> String? {
        openNotes(app)
        defer { closeNotes(app) }
        return resultField(app).value as? String
    }

    private func openNotes(_ app: XCUIApplication) {
        app.buttons["설명·메모"].tap()
        XCTAssertTrue(resultField(app).waitForExistence(timeout: 10))
    }

    private func closeNotes(_ app: XCUIApplication) {
        app.buttons["닫기"].tap()
        XCTAssertTrue(app.buttons["완료"].waitForExistence(timeout: 10))
    }

    /// 머리줄의 `목표`는 목표 목록과 선택한 목표를 합친 `목표` 시트 하나를 연다. 선택한 목표 부분은 맨 위에 있다.
    private func openGoalView(_ app: XCUIApplication) {
        app.buttons["목표"].tap()
        XCTAssertTrue(app.buttons["목표 삭제"].waitForExistence(timeout: 10))
        scrollTo(app, app.buttons["목표 삭제"])
    }

    /// 화면 밖 요소가 보일 때까지 쓸어 올린다.
    @discardableResult
    private func scrollTo(_ app: XCUIApplication, _ element: XCUIElement) -> XCUIElement {
        for _ in 0..<20 where !(element.exists && element.isHittable) { app.swipeUp() }
        return element
    }

    /// 완료 연출(약 1.3초) 안에 나오는 글을 기다린다. `waitForExistence`는 처음 확인하기까지 약 1초가 걸릴 수 있어 연출을 넘긴다. 그래서 바로바로 본다.
    private func appearsDuringCompletion(_ element: XCUIElement) -> Bool {
        let deadline = Date(timeIntervalSinceNow: 1.2)
        repeat {
            if element.exists { return true }
        } while Date() < deadline
        return false
    }

    /// 프레임은 화면 배율로 반올림되어 48pt가 47.99…로 올 수 있다.
    private func assertTouchTarget(_ element: XCUIElement, _ label: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(element.waitForExistence(timeout: 10), label, file: file, line: line)
        XCTAssertGreaterThanOrEqual(element.frame.height, 47.5, label, file: file, line: line)
        XCTAssertGreaterThanOrEqual(element.frame.width, 47.5, label, file: file, line: line)
    }

    private func localApp() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "NO", "-suggestion_timing", "NO"]
        app.launch()
        XCTAssertTrue(app.buttons["목표"].waitForExistence(timeout: 10))
        return app
    }
    /// `목표` 시트 머리줄의 제목이다. 같은 이름의 버튼 속 글자와 섞이지 않게 식별자로 찾는다.
    private func sheetTitle(_ app: XCUIApplication, _ title: String) -> XCUIElement {
        app.staticTexts.matching(identifier: "sheet-title").matching(NSPredicate(format: "label == %@", title)).firstMatch
    }

    private func openGoalSheet(_ app: XCUIApplication) {
        app.buttons["목표"].tap()
        XCTAssertTrue(sheetTitle(app, "목표").waitForExistence(timeout: 10))
    }

    /// `목표` 시트 맨 아래 줄로 `AI와 내 정보` 화면을 연다.
    private func openAIInfo(_ app: XCUIApplication) {
        let row = scrollTo(app, app.buttons["AI와 내 정보"])
        assertTouchTarget(row, "AI와 내 정보")
        row.tap()
        XCTAssertTrue(sheetTitle(app, "AI와 내 정보").waitForExistence(timeout: 10))
    }

    private func backToGoalList(_ app: XCUIApplication) {
        assertTouchTarget(app.buttons["뒤로"], "뒤로")
        app.buttons["뒤로"].tap()
        XCTAssertTrue(sheetTitle(app, "목표").waitForExistence(timeout: 10))
    }

    /// 기기의 목표와 기록을 모두 지워 처음 쓰는 상태로 만든다. 지우는 버튼은 서버 AI를 켰을 때만 있다.
    private func deleteLocalData() {
        let app = serverApp()
        // 지울 것이 있어야 버튼이 보인다.
        newGoal(app)
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText("지울 목표")
        openGoalSheet(app)
        openAIInfo(app)
        scrollTo(app, app.buttons["이 기기의 목표와 기록 삭제"]).tap()
        XCTAssertTrue(app.alerts.buttons["삭제"].waitForExistence(timeout: 10))
        app.alerts.buttons["삭제"].tap()
        XCTAssertTrue(app.staticTexts["이 기기의 목표와 기록을 삭제했어요."].waitForExistence(timeout: 10))
        app.terminate()
    }

    /// `목표` 시트 맨 위의 선택한 목표와 완료한 행동 수를 본다.
    private func assertSelectedGoal(_ app: XCUIApplication, goal: String, completed: Int,
                                    file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(sheetTitle(app, "목표").waitForExistence(timeout: 10), file: file, line: line)
        XCTAssertTrue(app.staticTexts[goal].waitForExistence(timeout: 10), file: file, line: line)
        XCTAssertTrue(app.staticTexts["완료한 행동 \(completed)개"].exists, file: file, line: line)
    }

    /// 저장했지만 보내지 않은 새 정보의 상태다. 두 글이 한 문장으로 읽힌다.
    private func savedStatus(_ app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any)["저장됨. 아직 AI에 안 보냈어요"].firstMatch
    }

    /// 이미 적은 글의 가운데를 누르지 않게 입력란의 오른쪽 아래를 누르고 이어 적는다.
    private func typeAtEnd(_ field: XCUIElement, _ text: String) {
        field.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.9)).tap()
        field.typeText(text)
    }

    private static let notConsented = "목표를 AI에 보내는 데 동의하지 않았어요"

    /// 서버 AI를 켜고 동의하지 않은 상태로 시작한다. 서버 설정이 없는 빌드라 공급자는 `사용 불가`다.
    private func serverApp() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-ios_core_flow", "YES", "-user_server_ai", "YES", "-suggestion_timing", "NO"]
        app.launch()
        XCTAssertTrue(app.buttons["목표"].waitForExistence(timeout: 10))
        openGoalSheet(app)
        openAIInfo(app)
        // 앞선 실행에서 동의했으면 철회한다.
        let withdraw = app.buttons["AI 전송 동의 철회"]
        if withdraw.exists { scrollTo(app, withdraw).tap() }
        XCTAssertTrue(app.staticTexts[Self.notConsented].waitForExistence(timeout: 10))
        backToGoalList(app)
        app.buttons["닫기"].tap()
        return app
    }
    private func startLocalGoal(_ app: XCUIApplication, goal: String, firstAction: String) {
        newGoal(app)
        app.textFields["목표 한 문장"].tap()
        app.textFields["목표 한 문장"].typeText(goal)
        app.buttons["첫 행동 받기"].tap()
        XCTAssertTrue(app.buttons["이대로 시작"].waitForExistence(timeout: 10))
        app.buttons["이대로 시작"].tap()
        XCTAssertTrue(app.staticTexts[firstAction].waitForExistence(timeout: 10))
        XCTAssertNotNil(attach(app, name: "local-core-\(goal)"))
    }
    private func selectLocalGoal(_ app: XCUIApplication, goal: String) {
        app.buttons["목표"].tap()
        let entry = goalEntry(app, goal: goal)
        XCTAssertTrue(entry.waitForExistence(timeout: 10))
        entry.tap()
    }
    private func goalEntry(_ app: XCUIApplication, goal: String) -> XCUIElement {
        let entry = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", goal + ",")).firstMatch
        for _ in 0..<20 {
            if entry.exists && entry.isHittable { break }
            app.swipeUp()
        }
        return entry
    }
    private func newGoal(_ app: XCUIApplication) {
        if !app.textFields["목표 한 문장"].exists {
            app.buttons["목표"].tap()
            app.buttons["새 목표"].tap()
        }
    }
    private func markers(_ app: XCUIApplication) -> XCUIElementQuery {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "timing:"))
    }
    private func observe(_ app: XCUIApplication, button: String, kind: String, outcome: String,
                         budget: Double = 10, expectedAction: String? = nil, mockOnly: Bool = true) {
        let previous = markers(app).firstMatch.exists ? markers(app).firstMatch.identifier : ""
        let clock = ContinuousClock()
        let started = clock.now
        var last = started
        var maxInterval = 0.0
        app.buttons[button].tap()
        var observed: String?
        var screenshotHash: String?
        var stabilization = 0.0
        var unstableSamples = 0
        while seconds(started.duration(to: clock.now)) < budget {
            let marker = markers(app).firstMatch
            if marker.exists, marker.isHittable {
                let id = marker.identifier
                let matches = outcome == "normal"
                    ? ["action", "question"].contains { id.hasSuffix(":\(kind):\($0)") }
                    : id.hasSuffix(":\(kind):\(outcome)")
                if id != previous, matches { observed = id }
                if outcome == "normal", id != previous, id.hasSuffix(":\(kind):failed") { break }
            }
            if let id = observed {
                // 전환 중 접근성 표식도 먼저 생긴다. 사진을 확인할 상한에 안정화 대기를 포함한다.
                let stabilizationStart = clock.now
                Thread.sleep(forTimeInterval: 0.5)
                let stable = marker.exists && marker.isHittable && marker.identifier == id
                let expectedVisible = expectedAction.map { app.staticTexts[$0].exists && app.staticTexts[$0].isHittable } ?? true
                stabilization = seconds(stabilizationStart.duration(to: clock.now))
                if stable && expectedVisible && seconds(started.duration(to: clock.now)) < budget {
                    screenshotHash = attach(app, name: "\(kind)-\(outcome)-\(id)")
                } else {
                    unstableSamples += 1
                    observed = nil
                }
            }
            let now = clock.now
            maxInterval = max(maxInterval, seconds(last.duration(to: now)))
            last = now
            if screenshotHash != nil { break }
            Thread.sleep(forTimeInterval: 0.1)
        }
        // UI 조회나 사진 처리 자체가 budget을 넘을 수 있다. 늦은 사진도 성공으로 바꾸지 않는다.
        let ended = clock.now
        maxInterval = max(maxInterval, seconds(last.duration(to: ended)))
        let elapsed = seconds(started.duration(to: ended))
        let status = termination(elapsed: elapsed, budget: budget, screenshotHash: screenshotHash)
        let parts = observed?.split(separator: ":")
        let observedOutcome = outcome == "normal" ? parts.map { String($0[3]) } ?? "" : outcome
        let report: [String: Any] = [
            "run_id": parts.map { String($0[1]) } as Any? ?? NSNull(),
            "request_kind": kind, "expected_outcome": observedOutcome,
            "expected_action": expectedAction as Any? ?? NSNull(),
            "observed_upper_seconds": elapsed, "budget_seconds": budget,
            "max_sample_interval_seconds": maxInterval,
            "stabilization_requested_seconds": 0.5, "stabilization_actual_seconds": stabilization,
            "unstable_samples": unstableSamples, "missing_screenshot": screenshotHash == nil,
            "evidence_sha256": screenshotHash as Any? ?? NSNull(), "termination": status,
            "method": "XCTest-visible-accessibility+result-screenshot; manual pixel verification required",
            "mock_only": mockOnly
        ]
        let data = try! JSONSerialization.data(withJSONObject: report, options: [.sortedKeys])
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = "observation-\(kind)-\(outcome)"
        attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertEqual(status, "observed")
        XCTAssertNotNil(observed)
    }

    private func termination(elapsed: Double, budget: Double, screenshotHash: String?) -> String {
        if elapsed > budget { return "time_exceeded" }
        return screenshotHash == nil ? "missing" : "observed"
    }
    private func seconds(_ duration: Duration) -> Double {
        Double(duration.components.seconds) + Double(duration.components.attoseconds) / 1e18
    }
    @discardableResult
    private func attach(_ app: XCUIApplication, name: String) -> String? {
        let png = app.screenshot().pngRepresentation
        guard !png.isEmpty else { return nil }
        let attachment = XCTAttachment(data: png, uniformTypeIdentifier: "public.png")
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
        return SHA256.hash(data: png).map { String(format: "%02x", $0) }.joined()
    }
}

/// 모든 요청에 같은 HTTP 상태로 답하는 로컬 서버다. 모의 서버 없이 사용 한도(429) 화면을 만든다.
private final class StatusServer: @unchecked Sendable {
    private final class Counter: @unchecked Sendable {
        private let lock = NSLock()
        private var value = 0
        func add() { lock.withLock { value += 1 } }
        var current: Int { lock.withLock { value } }
    }

    private let listener: NWListener
    private let counter: Counter
    let port: UInt16
    var requests: Int { counter.current }

    init(status: Int) throws {
        let listener = try NWListener(using: .tcp, on: .any)
        let counter = Counter()
        let ready = DispatchSemaphore(value: 0)
        listener.stateUpdateHandler = { if case .ready = $0 { ready.signal() } }
        listener.newConnectionHandler = { connection in
            connection.start(queue: .global())
            connection.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { _, _, _, _ in
                counter.add()
                let body = "{}"
                let response = "HTTP/1.1 \(status) Status\r\nContent-Type: application/json\r\nContent-Length: \(body.utf8.count)\r\nConnection: close\r\n\r\n\(body)"
                connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in connection.cancel() })
            }
        }
        listener.start(queue: .global())
        guard ready.wait(timeout: .now() + 5) == .success, let port = listener.port?.rawValue else {
            listener.cancel()
            throw URLError(.cannotConnectToHost)
        }
        self.listener = listener
        self.counter = counter
        self.port = port
    }

    func stop() { listener.cancel() }
}
