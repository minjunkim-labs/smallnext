import XCTest
import SmallnextCore
@testable import Smallnext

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

    /// 배포한 앱 안에 오픈소스 고지가 들어 있어야 한다. 파일이 빠지면 화면이 비어도 앱은 멈추지 않는다.
    func testBundleCarriesTheOpenSourceNotices() {
        let blocks = OpenSourceNotices.blocks()
        XCTAssertTrue(blocks.contains(.init(text: "GRDB.swift", isHeading: true)))
        XCTAssertTrue(blocks.contains(.init(text: "Copyright (C) 2015-2025 Gwendal Roué", isHeading: false)))
        XCTAssertEqual(blocks.last { $0.isHeading }?.text, "Apache License 2.0")
    }
}
