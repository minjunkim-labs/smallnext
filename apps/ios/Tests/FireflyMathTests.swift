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
        for (width, height) in [(150.0, 70.0), (150, 78), (150, 120), (150, 188), (72, 70), (92, 90)] {
            let jar = CGRect(x: 0, y: 2, width: width, height: height)
            let outline = FireflyMath.jarPath(jar)
            for k in 0..<FireflyMotion.jarCap {
                for seconds in [0.0, 1.2, 6.9, 12.0, 30.0] {
                    let point = FireflyMath.roam(jar: jar, k: k, seconds: seconds, amount: FireflyMotion.roamAmount)
                    XCTAssertTrue(outline.contains(point), "\(width)×\(height), k=\(k), seconds=\(seconds), point=\(point)")
                }
            }
        }
    }

    /// 공간이 모자라면 너비도 높이만큼만 둔다. 공간이 넉넉하면 시안 크기 그대로다. 기대값은 Android `FireflyMathTest`와 같다.
    func testJarNarrowsWithItsHeight() {
        XCTAssertEqual(JarAboveLayout.jarSize(width: 360, space: 400), CGSize(width: 150, height: 190))
        XCTAssertEqual(JarAboveLayout.jarSize(width: 200, space: 400), CGSize(width: 90, height: 190))
        XCTAssertEqual(JarAboveLayout.jarSize(width: 360, space: 100), CGSize(width: 92, height: 92))
        XCTAssertEqual(JarAboveLayout.jarSize(width: 360, space: -20), .zero)
    }

    func testStillFirefliesStayInsideTheJarBody() {
        let jar = CGRect(x: 0, y: 0, width: 150, height: 190)
        for k in 0..<FireflyMotion.jarCap {
            let at = FireflyMath.roam(jar: jar, k: k, seconds: 0, amount: 0)
            XCTAssertTrue((jar.minX...jar.maxX).contains(at.x) && (jar.minY + jar.height * 0.36...jar.maxY).contains(at.y), "\(k): \(at)")
        }
    }

    /// 옆면, 바닥, 뚜껑 선은 병 상자의 가장자리를 지난다. 바깥쪽 절반이 잘리면 이 선들만 얇게 보인다.
    @MainActor
    func testJarOutlineKeepsItsFullWidthAtTheEdges() throws {
        let jar = CGSize(width: 120, height: 160)
        let alpha = try drawnAlpha(completed: 0, jar: jar)
        // 선의 불투명도는 50%이고 병 안의 빛은 12% 이하다. 선 두께 1.5는 4배에서 6픽셀이다.
        func line(_ near: Int, _ pixel: (Int) -> Int) -> Int {
            ((near - 3) * Self.scale..<(near + 3) * Self.scale).filter { alpha[pixel($0)] > 90 }.count
        }
        let left = (Self.side - Int(jar.width)) / 2, top = (Self.side - Int(jar.height)) / 2
        let pixels = Self.side * Self.scale, middle = pixels / 2
        XCTAssertGreaterThanOrEqual(line(left) { middle * pixels + $0 }, 5, "왼쪽")
        XCTAssertGreaterThanOrEqual(line(left + Int(jar.width)) { middle * pixels + $0 }, 5, "오른쪽")
        XCTAssertGreaterThanOrEqual(line(top) { $0 * pixels + middle }, 5, "뚜껑")
        XCTAssertGreaterThanOrEqual(line(top + Int(jar.height)) { $0 * pixels + middle }, 5, "바닥")
    }

    /// 자리가 모자라면 `JarAboveLayout`이 병에 크기 0을 준다.
    @MainActor
    func testHiddenJarDrawsNothing() throws {
        XCTAssertFalse(try drawnAlpha(completed: 3, jar: .zero).contains { $0 > 0 })
    }

    private static let side = 200, scale = 4

    /// 가운데에 병을 둔 투명한 정사각형을 그려 픽셀마다 불투명도를 돌려준다.
    @MainActor
    private func drawnAlpha(completed: Int, jar: CGSize) throws -> [UInt8] {
        let view = FireflyJar(completed: completed, motion: .constant(JarMotion()), rise: false)
            .frame(width: jar.width, height: jar.height)
            .frame(width: CGFloat(Self.side), height: CGFloat(Self.side))
        let renderer = ImageRenderer(content: view)
        renderer.scale = CGFloat(Self.scale)
        let image = try XCTUnwrap(renderer.cgImage)
        let pixels = Self.side * Self.scale
        XCTAssertEqual(image.width, pixels)
        var alpha = [UInt8](repeating: 0, count: pixels * pixels)
        try alpha.withUnsafeMutableBytes { bytes in
            let context = try XCTUnwrap(CGContext(data: bytes.baseAddress, width: pixels, height: pixels, bitsPerComponent: 8, bytesPerRow: pixels,
                                                  space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.alphaOnly.rawValue))
            context.draw(image, in: CGRect(x: 0, y: 0, width: pixels, height: pixels))
        }
        return alpha
    }

    /// 병 안 움직임은 5초 뒤 멈추고, 다시 시작하면 멈춘 자리에서 이어진다(WCAG 2.2.2).
    func testJarMotionStopsAfterFiveSecondsAndResumesWhereItFroze() {
        let start = Date(timeIntervalSinceReferenceDate: 1_000)
        var motion = JarMotion()
        motion.start(at: start)
        XCTAssertEqual(motion.seconds(at: start + 2), 2, accuracy: 1e-6)
        XCTAssertEqual(motion.seconds(at: start + 60), 5, accuracy: 1e-6)
        motion.stop(startedAt: start)
        XCTAssertNil(motion.startedAt)
        XCTAssertEqual(motion.seconds(at: start + 60), 5, accuracy: 1e-6)

        // 완료 연출의 병이 움직이는 도중에 이어받으면 앞 병의 끝은 새 움직임을 멈추지 않는다.
        let second = start + 100, third = start + 102
        motion.start(at: second)
        motion.start(at: third)
        motion.stop(startedAt: second)
        XCTAssertEqual(motion.startedAt, third)
        XCTAssertEqual(motion.seconds(at: third), 7, accuracy: 1e-6)
        XCTAssertEqual(motion.seconds(at: third + 5), 12, accuracy: 1e-6)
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

    /// 완료 문구는 불티가 옅어진 뒤 나온다. 병으로 가는 0번은 뺀다. 기대값은 Android `FireflyMathTest`와 같다.
    func testCompletionEmbersAreFaintWhenTheDoneTextAppears() {
        let text = CGRect(x: 20, y: 300, width: 300, height: 60)
        for i in 1..<Embers.count(text) {
            let drawn = { (t: Double) in Embers.completion(text, jar: CGPoint(x: 200, y: 120), i, t).1 * Embers.completionOpacity }
            XCTAssertLessThan(drawn(FireflyMotion.completeText), 0.3, "\(i)")
            XCTAssertGreaterThan(drawn(0.45), 0.3, "\(i)")
        }
    }

    /// 낱말 폭으로 줄 수를 세는 가짜 글로 폭 찾기를 본다. 한 줄 높이는 40이다.
    func testBalancedWidthKeepsTheHeightAndNeverSplitsWords() {
        func height(_ words: [CGFloat], _ width: CGFloat) -> CGFloat {
            var lines = 1, x: CGFloat = 0
            for word in words {
                if x > 0, x + 10 + word > width { lines += 1; x = word } else { x += (x > 0 ? 10 : 0) + word }
            }
            return CGFloat(lines) * 40
        }
        func balanced(_ words: [CGFloat], _ full: CGFloat) -> (width: CGFloat, measured: Int) {
            var measured = 0
            let width = BalancedTextLayout.balancedWidth(full, longestWord: words.max() ?? 0) { measured += 1; return height(words, $0) }
            return (width, measured)
        }
        // 한 줄이면 그대로다.
        XCTAssertEqual(balanced([60, 60], 300).width, 300)
        // 셋과 하나로 나뉘던 낱말 넷은 둘씩 나뉜다.
        XCTAssertEqual(balanced([60, 60, 60, 60], 230).width, 130, accuracy: 1)
        // 가장 긴 낱말보다 좁아지지 않고, 낱말이 전체 폭보다 길면 그대로다.
        XCTAssertGreaterThanOrEqual(balanced([30, 200, 50], 240).width, 200)
        XCTAssertEqual(balanced([300, 50], 240).width, 240)
        let samples: [[CGFloat]] = [[60, 60, 60, 60], [80, 30, 120, 50, 90], [30, 200, 50], [40, 70, 20, 90, 60, 110, 30]]
        for words in samples {
            for full in stride(from: CGFloat(210), through: 512, by: 7) {
                let result = balanced(words, full)
                XCTAssertLessThanOrEqual(result.width, full)
                XCTAssertEqual(height(words, result.width), height(words, full), "\(words) \(full)")
                XCTAssertLessThanOrEqual(result.measured, 10)
            }
        }
    }

    /// 실제 글도 줄 수는 그대로이고 가장 긴 줄이 짧아진다.
    @MainActor
    func testBalancedTextNarrowsTheLongestLineWithoutAddingLines() throws {
        func size(_ view: some View) throws -> CGSize {
            let renderer = ImageRenderer(content: view.font(.system(size: 32, weight: .bold)))
            renderer.proposedSize = ProposedViewSize(width: 225, height: nil)
            return try XCTUnwrap(renderer.uiImage).size
        }
        let text = "가나 다라 마바 사아"
        let plain = try size(koreanText(text)), balanced = try size(BalancedText(text: text))
        XCTAssertEqual(balanced.height, plain.height, accuracy: 1)
        XCTAssertLessThan(balanced.width, plain.width - 30)
    }

    /// 예시 칩은 폭을 넘으면 다음 줄로 넘어가고 서로 겹치지 않는다.
    func testWrapLayoutMovesChipsThatDoNotFitToTheNextRow() {
        let sizes = [CGSize(width: 100, height: 48), CGSize(width: 90, height: 48), CGSize(width: 120, height: 60)]
        let oneRow = WrapLayout.frames(sizes, width: 326, spacing: 8)
        XCTAssertEqual(oneRow.frames.map(\.minX), [0, 108, 206])
        XCTAssertEqual(oneRow.size, CGSize(width: 326, height: 60))
        let twoRows = WrapLayout.frames(sizes, width: 210, spacing: 8)
        XCTAssertEqual(twoRows.frames.map(\.origin), [CGPoint(x: 0, y: 0), CGPoint(x: 108, y: 0), CGPoint(x: 0, y: 56)])
        XCTAssertEqual(twoRows.size, CGSize(width: 198, height: 116))
        XCTAssertEqual(WrapLayout.frames([], width: 210, spacing: 8).size, .zero)
    }

    /// 막대의 한 버튼이 두 줄이 돼도 `완료`의 바탕이 줄 높이를 채운다.
    @MainActor
    func testBarButtonsFillTheRowWhenOneLabelWraps() throws {
        func row(_ second: String) throws -> CGImage {
            let view = WeightedRowLayout {
                Button("완료") {}.buttonStyle(FireflyButtonStyle(kind: .primary, height: FireflySpacing.barButton, fillsHeight: true))
                Button(second) {}.buttonStyle(FireflyButtonStyle(kind: .outline, height: FireflySpacing.barButton, fillsHeight: true))
                Button("나중에") {}.buttonStyle(FireflyButtonStyle(kind: .outline, height: FireflySpacing.barButton, fillsHeight: true))
            }
            .frame(width: 360)
            return try XCTUnwrap(ImageRenderer(content: view).cgImage)
        }
        let oneLine = try row("더 작게"), threeLines = try row("더\n작\n게")
        XCTAssertEqual(oneLine.height, Int(FireflySpacing.barButton))
        XCTAssertGreaterThan(threeLines.height, oneLine.height)
        for image in [oneLine, threeLines] {
            var alpha = [UInt8](repeating: 0, count: image.width * image.height)
            try alpha.withUnsafeMutableBytes { bytes in
                let context = try XCTUnwrap(CGContext(data: bytes.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8,
                                                      bytesPerRow: image.width, space: CGColorSpaceCreateDeviceGray(),
                                                      bitmapInfo: CGImageAlphaInfo.alphaOnly.rawValue))
                context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
            }
            // 둥근 모서리를 피한 세로줄이다. 위아래 끝의 반올림 1픽셀씩은 허용한다.
            let filled = (0..<image.height).filter { alpha[$0 * image.width + 40] > 200 }.count
            XCTAssertGreaterThanOrEqual(filled, image.height - 2)
        }
    }

    /// 한글 낱말 가운데에서만 줄바꿈을 막고, 결합자를 빼면 원래 글이다.
    func testKoreanWordsStayTogetherAndKeepTheirSpaces() {
        XCTAssertEqual(KoreanWords.joined("AI에 3분 정리"), "AI\u{2060}에 3\u{2060}분 정\u{2060}리")
        XCTAssertEqual(KoreanWords.joined("https://example.com"), "https://example.com")
        XCTAssertEqual(KoreanWords.joined("‘할 일’을 (AI)로 써요"), "‘할 일’\u{2060}을 (AI)\u{2060}로 써\u{2060}요")
        let text = "‘이력서 정리하기’를 마쳤다고 확인한다."
        XCTAssertEqual(KoreanWords.joined(text).replacingOccurrences(of: "\u{2060}", with: ""), text)
    }

    /// 기기 언어가 한국어일 때처럼 구 단위 줄바꿈이 켜져도, 줄보다 짧은 낱말은 가운데에서 갈라지지 않는다.
    @MainActor
    func testKoreanTextBreaksLinesBetweenWords() throws {
        guard #available(iOS 18.0, *) else { throw XCTSkip("TextRenderer는 iOS 18부터 있다") }
        for text in ["Smallnext 서버를 거쳐요.", "앞에서 고른 한 자료로 이어서 진행해요.", "원래 목표와 관련된 첫 자료 하나 열기", "동의는 ‘목표’에서 언제든 철회할 수 있어요."] {
            let drawn = Array(KoreanWords.joined(text).utf16)
            for width in stride(from: 90.0, through: 300, by: 6) {
                let starts = LineStarts()
                let view = koreanText(text)
                    .font(.body) // 구 단위 줄바꿈은 글자 스타일 글꼴에만 걸린다. 크기를 직접 정한 글꼴로는 이 문제가 나타나지 않는다.
                    .textRenderer(LineStartReader(starts: starts))
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(width: width, alignment: .leading)
                    .typesettingLanguage(.init(languageCode: .korean))
                XCTAssertNotNil(ImageRenderer(content: view).uiImage)
                XCTAssertFalse(starts.offsets.isEmpty)
                for start in starts.offsets.dropFirst() {
                    XCTAssertEqual(drawn[start - 1], 0x20, "\(text) 폭 \(width)")
                }
            }
        }
    }
}

private final class LineStarts { var offsets: [Int] = [] }

/// 그린 글의 줄마다 첫 글자 자리를 적는다.
@available(iOS 18.0, *)
private struct LineStartReader: TextRenderer {
    let starts: LineStarts

    func draw(layout: Text.Layout, in context: inout GraphicsContext) {
        let first = layout.compactMap { line in line.flatMap { run in run.flatMap(\.characterIndices) }.min() }
        starts.offsets = first.map { first[0].distance(to: $0) }
    }
}
