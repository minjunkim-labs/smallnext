import SwiftUI
import UIKit

/// 완료 연출 하나다. `completedBefore`는 누르기 전의 완료 수로, 병에 닿기 전까지 병은 이 수를 보인다.
/// `reduced`는 연출을 시작할 때 읽은 모션 줄이기다(병이 숨어 있었어도 켠다). `text`는 사라진 행동 글의 자리다(`CoreFlowView.effectSpace` 기준).
/// `jar`는 완료를 누른 순간 병이 보였는지다. 숨어 있었으면(큰 글꼴) 연출 중에도 병을 그리지 않는다.
struct Completion: Equatable {
    let id = UUID()
    /// 완료한 행동이다. 화면 값의 변화가 이 완료에서 온 것인지 가린다.
    let actionID: Int64
    let text: CGRect?
    let completedBefore: Int
    let reduced: Bool
    let jar: Bool
    /// 완료하기 전 행동 글과 그 아래 내용의 높이다. 연출 동안 이 높이를 남겨 병이 움직이지 않는다.
    let contentHeight: CGFloat
}

/// 더 작게 연출 하나다. 옛 행동 글 자리에서 불티가 흩어진다.
struct Scatter: Equatable {
    let id = UUID()
    let text: CGRect?
}

/// 불티의 자리다. 모두 시드·번호·시간의 순수 함수이고 Android `Embers`·웹 시안과 같은 식이다. 진행 `t`는 0...1이다.
enum Embers {
    /// 완료 불티의 밝기에 곱하는 투명도다. 병으로 가는 0번 한 마리에는 쓰지 않는다.
    static let completionOpacity = 0.8

    /// 글자 상자에서 뽑는 불티 수다. 표본 간격 `sample-step`의 격자 칸 수를 6으로 나누고 `max-particles`로 자른다.
    static func count(_ text: CGRect) -> Int {
        let step = FireflyMotion.sampleStep
        return min(max(Int((text.width / step) * (text.height / step) / 6), 24), FireflyMotion.maxParticles)
    }

    static func origin(_ text: CGRect, _ i: Int) -> CGPoint {
        CGPoint(x: text.minX + text.width * FireflyMath.rnd(11, i, 1), y: text.minY + text.height * FireflyMath.rnd(11, i, 2))
    }

    /// 흩어지는 자리다. 각 불티는 제 방향으로 `reach`만큼 퍼지며 살짝 떠오른다.
    static func scatter(_ text: CGRect, _ i: Int, _ t: Double, reach: Double = 46) -> CGPoint {
        let o = origin(text, i)
        let angle = 2 * Double.pi * FireflyMath.rnd(11, i, 3)
        let r = reach * (0.35 + 0.65 * FireflyMath.rnd(11, i, 4)) * FireflyMath.easeOut(t)
        return CGPoint(x: o.x + r * cos(angle), y: o.y + r * sin(angle) - 14 * t)
    }

    /// 완료 불티 `i`의 자리와 밝기다. 0..0.35 흩어짐, 0.35..0.6 글 가운데로 모임, 그 뒤 0번 한 마리만 `jar` 입구로 들어간다.
    static func completion(_ text: CGRect, jar: CGPoint, _ i: Int, _ t: Double) -> (CGPoint, Double) {
        let gather = CGPoint(x: text.midX, y: text.midY)
        if t < 0.35 { return (scatter(text, i, t / 0.35), 1) }
        if t < 0.6 {
            let k = FireflyMath.easeInOut((t - 0.35) / 0.25)
            return (lerp(scatter(text, i, 1), gather, k), i == 0 ? 1 : 1 - k * 0.9)
        }
        guard i == 0 else { return (.zero, 0) }
        let k = FireflyMath.easeInOut(FireflyMath.clamp((t - 0.6) / (FireflyMotion.completeArrive - 0.6)))
        // 곧게 가지 않고 살짝 휘어 날아간다.
        let p = lerp(gather, jar, k)
        return (CGPoint(x: p.x + sin(k * .pi) * 26, y: p.y), t > FireflyMotion.completeArrive ? 0 : 1)
    }

    private static func lerp(_ a: CGPoint, _ b: CGPoint, _ k: Double) -> CGPoint {
        CGPoint(x: a.x + (b.x - a.x) * k, y: a.y + (b.y - a.y) * k)
    }
}

extension FireflyMath {
    static func clamp(_ x: Double) -> Double { min(max(x, 0), 1) }
    static func easeOut(_ x: Double) -> Double { 1 - pow(1 - x, 3) }
    static func easeInOut(_ x: Double) -> Double { x < 0.5 ? 4 * x * x * x : 1 - pow(-2 * x + 2, 3) / 2 }
}

/// 불티 층이다. 화면 전체를 덮지만 터치를 받지 않고 스크린리더가 건너뛴다. `key`가 바뀌면 시간을 0부터 다시 센다.
/// 층을 언제 걷을지는 부르는 쪽이 정한다.
struct EmberLayer<Key: Hashable>: View {
    let key: Key
    let draw: (inout GraphicsContext, _ seconds: Double) -> Void
    @State private var start = Date()

    var body: some View {
        TimelineView(.animation) { timeline in
            Canvas { context, _ in
                draw(&context, max(0, timeline.date.timeIntervalSince(start)))
            }
        }
        .task(id: key) { start = Date() }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

extension GraphicsContext {
    func emberDot(at point: CGPoint, radius: CGFloat, alpha: Double) {
        guard alpha > 0.001 else { return }
        var context = self
        context.blendMode = .plusLighter
        context.fill(Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: radius * 2, height: radius * 2)),
                     with: .color(FireflyColor.firefly.opacity(min(alpha, 1))))
    }

    /// 완료 불티다. 병 입구는 병 상자 위쪽 가운데다. 병이 숨었으면 글 가운데에 모였다가 그 자리에서 사라진다.
    func drawCompletion(_ completion: Completion, jar: CGRect?, seconds: Double) {
        guard let text = completion.text else { return }
        let mouth = jar.map { CGPoint(x: $0.midX, y: $0.minY + $0.height * 0.3) } ?? CGPoint(x: text.midX, y: text.midY)
        let t = seconds / FireflyMotion.complete
        for i in 0..<Embers.count(text) {
            let (at, alpha) = Embers.completion(text, jar: mouth, i, t)
            guard alpha > 0 else { continue }
            if i == 0 { firefly(at: at, alpha: alpha, flicker: 1) } else { emberDot(at: at, radius: 1.4, alpha: alpha * Embers.completionOpacity) }
        }
    }

    /// 더 작게 불티다. 글이 흩어지며 사라진다.
    func drawScatter(_ scatter: Scatter, seconds: Double) {
        guard let text = scatter.text else { return }
        let t = FireflyMath.clamp(seconds / FireflyMotion.smaller)
        for i in 0..<Embers.count(text) {
            emberDot(at: Embers.scatter(text, i, t), radius: 1.3, alpha: (1 - t) * 0.8)
        }
    }
}

/// AI를 기다리는 동안 헤매는 반딧불이 한 마리다. 장식이라 스크린리더가 건너뛴다.
/// 기다리는 화면의 진행 표시라 결과가 올 때까지 계속 움직인다. 모션 줄이기에서는 처음부터 멈춘 점이고 시스템 진행 표시가 대신한다.
struct WaitingFirefly: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var start = Date()

    var body: some View {
        TimelineView(.animation(paused: reduceMotion)) { timeline in
            let seconds = Self.elapsed(from: start, to: timeline.date, reduceMotion: reduceMotion)
            Canvas { context, size in
                let s = seconds * FireflyMotion.waitSpeed
                let at = CGPoint(x: size.width / 2 + size.width * 0.32 * sin(s * 0.9) * cos(s * 0.37),
                                 y: size.height / 2 + size.height * 0.28 * sin(s * 1.3 + 1))
                // 깜빡임은 약 0.2Hz라 초당 3회보다 훨씬 느리다.
                context.firefly(at: at, alpha: 1, flicker: reduceMotion ? 0.7 : 0.7 + 0.3 * sin(s * 1.2))
            }
        }
        .frame(height: 96)
        .frame(maxWidth: .infinity)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    /// 움직임에 쓰는 시간이다. 이 화면의 진행 표시라 기다리는 동안 끝없이 흐른다. 모션 줄이기에서는 0에 머문다.
    static func elapsed(from start: Date, to now: Date, reduceMotion: Bool) -> Double {
        reduceMotion ? 0 : max(0, now.timeIntervalSince(start))
    }
}

/// 글 앞에 두는 작은 반딧불이 빛이다. 나눈 행동의 원래 행동과 `목표` 시트의 완료 수 앞에 둔다. 장식이라 스크린리더가 건너뛰고, 뜻은 옆 글이 전한다.
struct FireflyDot: View {
    var body: some View {
        Canvas { context, size in
            let center = CGPoint(x: size.width / 2, y: size.height / 2)
            context.fireflyGlow(at: center, radius: size.width / 2, alpha: 0.35)
            context.emberDot(at: center, radius: 1.8, alpha: 0.8)
        }
        .frame(width: 14, height: 14)
        .accessibilityHidden(true)
    }
}

/// 햅틱이다. 완료(누른 직후)는 성공 알림, 더 작게와 다음 행동 도착은 가벼운 충격이다(DESIGN 햅틱 표).
/// 시스템 생성기를 써서 사용자의 햅틱 설정을 따른다. 실제 기기 확인 전의 시작값이다.
@MainActor
enum Haptics {
    static func complete() { UINotificationFeedbackGenerator().notificationOccurred(.success) }
    static func light() { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
}

/// 완료 직후에만 나오는 `하나 끝났어요.`다. 글자와 겹치지 않게 불티가 옅어진 뒤 페이드로 나오고, 불티가 없으면(`reduced`) 바로 보인다.
struct CompletionText: View {
    let reduced: Bool
    @State private var shown = false

    var body: some View {
        koreanText("하나 끝났어요.")
            .fireflyFont(.completion)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            .opacity(reduced || shown ? 1 : 0)
            .task {
                guard !reduced else { return }
                withAnimation(.easeIn(duration: FireflyMotion.textFade).delay(FireflyMotion.complete * FireflyMotion.completeText)) { shown = true }
            }
    }
}
