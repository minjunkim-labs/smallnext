import XCTest
import FirebaseCore
@testable import Smallnext
@testable import SmallnextCore

@MainActor
final class CrashReportingTests: XCTestCase {
    func testAutomaticCollectionIsDisabledInAppBundle() {
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "FirebaseCrashlyticsCollectionEnabled") as? Bool, false)
        XCTAssertEqual(Bundle.main.object(forInfoDictionaryKey: "FirebaseDataCollectionDefaultEnabled") as? Bool, false)
    }

    private var validInfo: [String: Any] {
        ["CFBundleIdentifier": "dev.smallnext.app",
         "SmallnextFirebaseAppID": "1:123456789:ios:abc123",
         "SmallnextFirebaseSenderID": "123456789",
         "SmallnextFirebaseProjectID": "smallnext-test",
         "SmallnextFirebaseAPIKey": "AIza" + String(repeating: "A", count: 35)]
    }

    func testValidClientOptionsPreserveProjectAndAppIdentity() throws {
        let options = try XCTUnwrap(FirebaseClientConfiguration.options(info: validInfo))
        XCTAssertEqual(options.googleAppID, "1:123456789:ios:abc123")
        XCTAssertEqual(options.gcmSenderID, "123456789")
        XCTAssertEqual(options.projectID, "smallnext-test")
        XCTAssertEqual(options.bundleID, "dev.smallnext.app")
    }

    func testOffAndInvalidSettingsNeverInitializeFirebase() {
        // 개발 설정이 있으면 호스트 앱이 이미 시작했을 수 있다.
        let started = FirebaseApp.app()
        XCTAssertNil(CrashReporting.reports(enabled: false, info: validInfo))
        for key in validInfo.keys {
            for invalid: Any in ["", "$(UNSET)", "invalid value", 123] {
                var info = validInfo
                info[key] = invalid
                XCTAssertNil(CrashReporting.reports(enabled: true, info: info), key)
            }
            var missing = validInfo
            missing.removeValue(forKey: key)
            XCTAssertNil(CrashReporting.reports(enabled: true, info: missing), key)
        }
        for (key, value) in [("SmallnextFirebaseAppID", "1:123456789:android:abc123"),
                             ("SmallnextFirebaseSenderID", "987654321"),
                             ("SmallnextFirebaseAPIKey", "AIza-short"),
                             ("SmallnextFirebaseProjectID", "UPPER-case")] {
            var info = validInfo
            info[key] = value
            XCTAssertNil(CrashReporting.reports(enabled: true, info: info), key)
        }
        XCTAssertTrue(FirebaseApp.app() === started)
    }

    func testReportsNeedTheScreenThatTurnsThemOff() {
        XCTAssertTrue(CrashReporting.usesReports(crashReporting: true, coreFlow: true, serverAI: true))
        XCTAssertFalse(CrashReporting.usesReports(crashReporting: true, coreFlow: false, serverAI: true))
        XCTAssertFalse(CrashReporting.usesReports(crashReporting: true, coreFlow: true, serverAI: false))
        XCTAssertFalse(CrashReporting.usesReports(crashReporting: false, coreFlow: true, serverAI: true))
    }

    func testBundledCrashReportingFlagIsOn() throws {
        let url = try XCTUnwrap(Bundle.main.url(forResource: "feature-flags", withExtension: "json"))
        XCTAssertTrue(FeatureFlags.isEnabled("ios_crash_reporting", registry: try Data(contentsOf: url)))
    }

    // MARK: - 보낼지 고르기

    private var opened = 0

    /// 앱을 새로 켠 것과 같다. 선택은 [defaults]에만 남는다.
    private func launch(_ defaults: UserDefaults, _ reporter: FakeReporter) -> CrashReports {
        opened = 0
        return CrashReports(defaults: defaults) { [self] in
            opened += 1
            return reporter
        }
    }

    private func freshDefaults() throws -> UserDefaults {
        let suite = "crash-reports-\(UUID().uuidString)"
        addTeardownBlock { UserDefaults.standard.removePersistentDomain(forName: suite) }
        return try XCTUnwrap(UserDefaults(suiteName: suite))
    }

    func testNothingIsAskedOrSentWithoutACrash() throws {
        let reporter = FakeReporter()
        let reports = launch(try freshDefaults(), reporter)
        XCTAssertFalse(reports.asking)
        XCTAssertFalse(reports.allowed)
        XCTAssertEqual(reporter.calls, ["check"])
    }

    func testAgreeingSendsThisReportAndLaterOnesWithoutAsking() throws {
        let defaults = try freshDefaults()
        let reporter = FakeReporter(hasReports: true)
        let reports = launch(defaults, reporter)
        XCTAssertTrue(reports.asking)
        // 고르기 전에는 보내지 않는다.
        XCTAssertEqual(reporter.calls, ["check"])
        reports.answer(true)
        XCTAssertFalse(reports.asking)
        XCTAssertTrue(reports.allowed)
        XCTAssertEqual(reporter.calls, ["check", "send"])

        let next = FakeReporter(hasReports: true)
        XCTAssertFalse(launch(defaults, next).asking)
        XCTAssertEqual(next.calls, ["send"])
    }

    func testDecliningDeletesTheReportAndNeverStartsTheSDKAgain() throws {
        let defaults = try freshDefaults()
        let reporter = FakeReporter(hasReports: true)
        launch(defaults, reporter).answer(false)
        XCTAssertEqual(reporter.calls, ["check", "delete"])

        let next = FakeReporter(hasReports: true)
        let reports = launch(defaults, next)
        XCTAssertFalse(reports.asking)
        XCTAssertFalse(reports.allowed)
        XCTAssertEqual(opened, 0)

        // 설정에서 켜면 그전에 남은 기록은 지우고 이후의 기록부터 보낸다.
        reports.set(true)
        XCTAssertTrue(reports.allowed)
        XCTAssertEqual(next.calls, ["delete"])
    }

    func testTurningOffInSettingsStopsLaterReports() throws {
        let defaults = try freshDefaults()
        defaults.set(true, forKey: CrashReports.key)
        let reporter = FakeReporter()
        let reports = launch(defaults, reporter)
        reports.set(false)
        XCTAssertFalse(reports.allowed)
        XCTAssertEqual(reporter.calls, ["send", "delete"])
        _ = launch(defaults, FakeReporter(hasReports: true))
        XCTAssertEqual(opened, 0)
    }
}

@MainActor
private final class FakeReporter: CrashReporter {
    private(set) var calls: [String] = []
    private let hasReports: Bool

    init(hasReports: Bool = false) { self.hasReports = hasReports }

    func check(found: @escaping @MainActor () -> Void) {
        calls.append("check")
        if hasReports { found() }
    }

    func send() { calls.append("send") }

    func delete() { calls.append("delete") }
}
