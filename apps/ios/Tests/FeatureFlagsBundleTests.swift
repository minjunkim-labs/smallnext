import XCTest
import SmallnextCore

// The registry ships in the app bundle, so this check stays in the app-hosted tests.
final class FeatureFlagsBundleTests: XCTestCase {
    func testBundledCoreFlowIsOff() throws {
        let url = try XCTUnwrap(Bundle.main.url(forResource: "feature-flags", withExtension: "json"))
        let data = try Data(contentsOf: url)
        XCTAssertFalse(FeatureFlags.isEnabled("ios_core_flow", registry: data))
    }

    /// 화면 글이 모두 한국어라 기기 언어와 관계없이 앱의 언어는 한국어다. VoiceOver가 이 언어로 읽는다.
    func testBundleResolvesToKorean() {
        XCTAssertEqual(Bundle.main.developmentLocalization, "ko")
        XCTAssertEqual(Bundle.main.preferredLocalizations.first, "ko")
    }
}
