import SwiftUI
import XCTest
@testable import Smallnext

/// 입자 난수가 웹 시안·Android와 같은 값을 내는지 본다. 기대값은 Android `FireflyMathTest`와 같다(웹 시안의 `H`를 node로 구한 값).
final class FireflyMathTests: XCTestCase {
    func testHashMatchesTheWebPrototypeAndAndroid() {
        XCTAssertEqual(FireflyMath.h(0), 0.11478774505667388, accuracy: 1e-12)
        XCTAssertEqual(FireflyMath.h(1), 0.24678996880538762, accuracy: 1e-12)
        XCTAssertEqual(FireflyMath.h(12345), 0.11008880822919309, accuracy: 1e-12)
        XCTAssertEqual(FireflyMath.rnd(2, 3, 1), 0.1631054375320673, accuracy: 1e-12)
    }

    func testMovingFirefliesStayInsideShortJarShoulders() {
        for height in [70.0, 78.0, 120.0, 188.0] {
            let jar = CGRect(x: 0, y: 2, width: 150, height: height)
            let outline = FireflyMath.jarPath(jar)
            for k in 0..<FireflyMotion.jarCap {
                for seconds in [0.0, 1.2, 6.9, 12.0, 30.0] {
                    let point = FireflyMath.roam(jar: jar, k: k, seconds: seconds, amount: FireflyMotion.roamAmount)
                    XCTAssertTrue(outline.contains(point), "height=\(height), k=\(k), seconds=\(seconds), point=\(point)")
                }
            }
        }
    }

    func testStillFirefliesStayInsideTheJarBody() {
        let jar = CGRect(x: 0, y: 0, width: 150, height: 190)
        for k in 0..<FireflyMotion.jarCap {
            let at = FireflyMath.roam(jar: jar, k: k, seconds: 0, amount: 0)
            XCTAssertTrue((jar.minX...jar.maxX).contains(at.x) && (jar.minY + jar.height * 0.36...jar.maxY).contains(at.y), "\(k): \(at)")
        }
    }

    func testEmberCountStaysWithinDesignBounds() {
        XCTAssertEqual(Embers.count(CGRect(x: 0, y: 0, width: 10, height: 10)), 24)
        XCTAssertEqual(Embers.count(CGRect(x: 0, y: 0, width: 4000, height: 4000)), FireflyMotion.maxParticles)
    }

    func testCompletionEmbersGatherIntoOneFireflyThatReachesTheJar() {
        let text = CGRect(x: 20, y: 300, width: 300, height: 60)
        let jar = CGPoint(x: 200, y: 120)
        let (atArrive, alpha) = Embers.completion(text, jar: jar, 0, FireflyMotion.completeArrive)
        XCTAssertEqual(atArrive.x, jar.x, accuracy: 0.001)
        XCTAssertEqual(atArrive.y, jar.y, accuracy: 0.001)
        XCTAssertEqual(alpha, 1)
        XCTAssertEqual(Embers.completion(text, jar: jar, 0, 0.9).1, 0)
        XCTAssertEqual(Embers.completion(text, jar: jar, 5, 0.7).1, 0)
        XCTAssertEqual(Embers.completion(text, jar: jar, 5, 0.1).1, 1)
    }
}
