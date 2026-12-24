import Foundation
import XCTest
@testable import SmallnextCore
@testable import Smallnext

@MainActor
final class SuggestionReportsTests: XCTestCase {
    private let action = ReportableSuggestion(kind: .action, text: "펜 하나 옮기기")

    func testAReportIsSentOnceAndAFailedOneCanBeRetried() async {
        let server = FailingOnceServer()
        let reports = SuggestionReports { _, reason in try server.receive(reason) }
        let first = reports.send(action, reason: .wrong)
        XCTAssertEqual(reports.status(of: action), .sending)
        XCTAssertNil(reports.send(action, reason: .wrong))
        await first?.value
        XCTAssertEqual(reports.status(of: action), .failed)

        await reports.send(action, reason: .harmful)?.value
        XCTAssertEqual(reports.status(of: action), .sent)
        XCTAssertNil(reports.send(action, reason: .other))
        XCTAssertEqual(server.received, [.wrong, .harmful])
        // 다른 글은 따로 신고한다.
        XCTAssertNil(reports.status(of: ReportableSuggestion(kind: .action, text: "다른 행동")))
    }
}

@MainActor
private final class FailingOnceServer {
    private(set) var received: [ReportReason] = []

    func receive(_ reason: ReportReason) throws {
        received.append(reason)
        if received.count == 1 { throw SuggestionFailure.unavailable }
    }
}
