import SwiftUI

/// 반딧불이 입자의 결정론적 난수와 곡선이다. 입자는 시드와 시간의 순수 함수다.
/// 웹 시안(`H`)·Android `FireflyMath`와 같은 식이라 두 앱이 같은 자리에 같은 빛을 그린다.
enum FireflyMath {
    static func h(_ n0: Int32) -> Double {
        var n = n0 ^ Int32(bitPattern: 0x9e3779b9)
        n = n &* Int32(bitPattern: 0x85ebca6b)
        n ^= Int32(bitPattern: UInt32(bitPattern: n) >> 13)
        n = n &* Int32(bitPattern: 0xc2b2ae35)
        n ^= Int32(bitPattern: UInt32(bitPattern: n) >> 16)
        return Double(UInt32(bitPattern: n)) / 4294967296
    }

    static func rnd(_ seed: Int, _ i: Int, _ k: Int) -> Double {
        h(Int32(truncatingIfNeeded: seed &* 7919 &+ i &* 131 &+ k &* 17))
    }

    /// 병 안 반딧불이 `k`의 자리다. 저불일치 수열로 몸통 전체에 고르게 두고 제자리 근처만 맴돈다(아래부터 쌓지 않는다).
    /// `amount`가 0이면 움직이지 않는다(모션 줄이기). 단위는 pt다.
    static func roam(jar: CGRect, k: Int, seconds: Double, amount: Double) -> CGPoint {
        let u = (0.13 + Double(k) * 0.7548776662).truncatingRemainder(dividingBy: 1)
        let v = (0.37 + Double(k) * 0.5698402910).truncatingRemainder(dividingBy: 1)
        let top = jar.minY + jar.height * 0.36
        let bottom = jar.maxY - 14
        return CGPoint(
            x: jar.minX + 14 + (jar.width - 28) * u + 9 * amount * sin(seconds * (0.3 + 0.2 * rnd(5, k, 1)) + Double(k) * 2.1),
            y: top + (bottom - top) * v + 7 * amount * sin(seconds * (0.22 + 0.14 * rnd(5, k, 2)) + Double(k) * 1.3))
    }

    /// 넓은 어깨와 목, 둥근 바닥을 가진 병 윤곽 한 줄이다.
    static func jarPath(_ jar: CGRect) -> Path {
        Path { p in
            let r: CGFloat = 18, neck = jar.width * 0.28, cx = jar.midX
            // 낮은 병에서도 어깨 끝(2.6 × n)이 가장 높은 입자(몸통 시작점에서 7pt 위)를 넘지 않는다.
            let n = min(jar.width * 0.15, max(0, jar.height * 0.36 - 7) / 2.6)
            p.move(to: CGPoint(x: cx - neck, y: jar.minY))
            p.addLine(to: CGPoint(x: cx - neck, y: jar.minY + n))
            p.addQuadCurve(to: CGPoint(x: jar.minX, y: jar.minY + n * 2.6), control: CGPoint(x: jar.minX, y: jar.minY + n + 6))
            p.addLine(to: CGPoint(x: jar.minX, y: jar.maxY - r))
            p.addQuadCurve(to: CGPoint(x: jar.minX + r, y: jar.maxY), control: CGPoint(x: jar.minX, y: jar.maxY))
            p.addLine(to: CGPoint(x: jar.maxX - r, y: jar.maxY))
            p.addQuadCurve(to: CGPoint(x: jar.maxX, y: jar.maxY - r), control: CGPoint(x: jar.maxX, y: jar.maxY))
            p.addLine(to: CGPoint(x: jar.maxX, y: jar.minY + n * 2.6))
            p.addQuadCurve(to: CGPoint(x: cx + neck, y: jar.minY + n), control: CGPoint(x: jar.maxX, y: jar.minY + n + 6))
            p.addLine(to: CGPoint(x: cx + neck, y: jar.minY))
            p.move(to: CGPoint(x: cx - neck - 6, y: jar.minY - 2))
            p.addLine(to: CGPoint(x: cx + neck + 6, y: jar.minY - 2))
        }
    }
}

extension GraphicsContext {
    func fireflyGlow(at point: CGPoint, radius: CGFloat, alpha: Double) {
        guard radius >= 0.5, alpha > 0.001 else { return }
        var context = self
        context.blendMode = .plusLighter
        let rect = CGRect(x: point.x - radius, y: point.y - radius, width: radius * 2, height: radius * 2)
        context.fill(Path(ellipseIn: rect), with: .radialGradient(
            Gradient(colors: [FireflyColor.firefly.opacity(min(alpha, 1)), .clear]),
            center: point, startRadius: 0, endRadius: radius))
    }

    /// 반딧불이 한 마리다. `flicker`는 빛 번짐의 세기다.
    func firefly(at point: CGPoint, alpha: Double, flicker: Double) {
        fireflyGlow(at: point, radius: FireflyMotion.glowRadius * alpha, alpha: 0.45 * flicker * alpha)
        var context = self
        context.blendMode = .plusLighter
        let r = 2.2 * alpha
        context.fill(Path(ellipseIn: CGRect(x: point.x - r, y: point.y - r, width: r * 2, height: r * 2)),
                     with: .color(FireflyColor.fireflyCore.opacity(min(0.9 * alpha, 1))))
    }
}

/// 병 안 움직임의 시계다. 한 번에 5초만 흐르고 그 자리에 멈춘다. 다시 시작하면 멈춘 자리에서 이어져 반딧불이가 튀지 않는다(Android `JarMotion`과 같음).
/// 실행 화면과 완료 연출의 병이 시계 하나를 함께 써서, 병이 바뀌어도 반딧불이가 보이던 자리에 있다.
struct JarMotion {
    static let limitSeconds = 5.0
    private var elapsed = 0.0
    private(set) var startedAt: Date?

    func seconds(at date: Date) -> Double {
        guard let startedAt else { return elapsed }
        return elapsed + min(Self.limitSeconds, max(0, date.timeIntervalSince(startedAt)))
    }

    mutating func start(at date: Date) {
        elapsed = seconds(at: date)
        startedAt = date
    }

    /// `start`에 시작한 움직임을 끝낸다. 그사이 다른 병이 다시 시작했으면 그대로 둔다.
    mutating func stop(startedAt start: Date) {
        guard startedAt == start else { return }
        elapsed += Self.limitSeconds
        startedAt = nil
    }
}

/// 선택한 목표의 완료 기록을 반딧불이로 담는 병이다. 장식이라 터치를 받지 않고 스크린리더가 건너뛴다.
/// 보이는 수는 `jarCap`까지이고 병의 밝기는 완료 수와 관계없이 같다(가득 참 없음).
/// 반딧불이는 병이 새로 나타나거나 완료 수가 바뀐 뒤 5초 동안만 움직이고 그 자리에 멈춘다(WCAG 2.2.2). 모션 줄이기면 처음부터 움직이지 않는 점이다.
struct FireflyJar: View {
    let completed: Int
    @Binding var motion: JarMotion
    /// 새 목표의 빈 병이 어둠에서 떠오를지다. 완료 연출 화면의 병은 이미 보이던 병이라 떠오르지 않는다.
    var rise = true
    /// 상한을 넘긴 완료에서 병 안의 무리가 한 번 함께 반짝인다.
    var sparkle = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var appeared = false
    @State private var flash = 0.0
    /// 병의 옆면, 바닥, 뚜껑 선은 상자의 가장자리를 지난다. Canvas를 이만큼 넓혀 선의 바깥쪽 절반이 잘리지 않게 한다.
    private static let lineRoom: CGFloat = 1

    var body: some View {
        let visible = min(max(completed, 0), FireflyMotion.jarCap)
        // 상한을 넘긴 완료도 움직임을 다시 시작하도록 보이는 수가 아니라 완료 수로 본다. 움직이지 않는 병이면 nil이다.
        let movingCount: Int? = reduceMotion || visible == 0 ? nil : completed
        TimelineView(.animation(paused: movingCount == nil || motion.startedAt == nil)) { timeline in
            let seconds = reduceMotion ? 0 : motion.seconds(at: timeline.date)
            Canvas { context, size in
                // `JarAboveLayout`은 병을 숨길 때 크기 0을 준다. 그때도 Canvas는 넓힌 만큼 남으므로 그리지 않는다.
                guard size.width > 2 * Self.lineRoom, size.height > 2 * Self.lineRoom else { return }
                context.translateBy(x: Self.lineRoom, y: Self.lineRoom)
                let jar = CGRect(x: 0, y: 2, width: size.width - 2 * Self.lineRoom, height: size.height - 2 * Self.lineRoom - 2)
                // 빛 번짐이 Canvas 밖으로 나가면 잘려서 네모 경계가 보인다.
                context.fireflyGlow(at: CGPoint(x: jar.midX, y: jar.minY + jar.height * 0.6), radius: min(jar.width / 2, jar.height * 0.4), alpha: 0.12)
                context.stroke(FireflyMath.jarPath(jar), with: .color(FireflyColor.jarLine), lineWidth: 1.5)
                let amount = reduceMotion ? 0 : FireflyMotion.roamAmount
                for k in 0..<visible {
                    // 깜빡임은 0.1Hz대라 초당 3회보다 훨씬 느리다.
                    let flicker = reduceMotion ? 0.7
                        : 0.7 + 0.3 * sin(seconds * (0.6 + 0.4 * FireflyMath.rnd(5, k, 3)) * FireflyMotion.flickerSpeed + Double(k))
                    context.firefly(at: FireflyMath.roam(jar: jar, k: k, seconds: seconds, amount: amount), alpha: 1, flicker: flicker + 0.6 * flash)
                }
            }
            .padding(-Self.lineRoom)
        }
        // 빈 병은 입자·햅틱 없이 떠오르기만 한다. 모션 줄이기면 바로 보인다.
        .opacity(hidden ? 0 : 1)
        .offset(y: hidden ? 12 : 0)
        .onAppear {
            guard !appeared else { return }
            withAnimation(.easeOut(duration: FireflyMotion.emptyJarFade)) { appeared = true }
        }
        .task(id: movingCount) {
            guard movingCount != nil else { return }
            let start = Date()
            motion.start(at: start)
            // 병이 사라지거나 완료 수가 바뀌어 취소되면 새로 시작한 쪽이 이어받는다.
            guard (try? await Task.sleep(for: .seconds(JarMotion.limitSeconds))) != nil else { return }
            motion.stop(startedAt: start)
        }
        .task(id: sparkle) {
            guard sparkle, !reduceMotion else { return }
            withAnimation(.easeOut(duration: FireflyMotion.sparkle / 3)) { flash = 1 }
            try? await Task.sleep(for: .seconds(FireflyMotion.sparkle / 3))
            withAnimation(.easeIn(duration: FireflyMotion.sparkle * 2 / 3)) { flash = 0 }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    private var hidden: Bool { rise && !reduceMotion && completed == 0 && !appeared }
}

/// 둘째 뷰(행동 글 묶음) 위에 첫째 뷰(병)를 둔다. 병은 `available` 높이에서 글 묶음을 뺀 남는 공간의 가운데 아래쪽에 놓인다.
/// 높이는 `min(190, 공간 × 0.92)`, 너비는 `min(150, 폭 × 0.45, 높이)`다. 공간이 모자라 낮아진 병은 너비도 줄어 납작해지지 않는다.
/// 높이가 72보다 작으면 병을 숨긴다(DESIGN 큰 글꼴).
struct JarAboveLayout: Layout {
    var available: CGFloat
    static let minJarHeight: CGFloat = 72

    static func jarSize(width: CGFloat, space: CGFloat) -> CGSize {
        let height = max(0, min(190, space * 0.92))
        return CGSize(width: min(150, width * 0.45, height), height: height)
    }

    private func metrics(_ width: CGFloat, _ rest: CGSize) -> (space: CGFloat, jar: CGSize?) {
        let space = available - rest.height - FireflySpacing.content
        let jar = Self.jarSize(width: width, space: space)
        return (space, jar.height >= Self.minJarHeight ? jar : nil)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 0
        let rest = subviews[1].sizeThatFits(ProposedViewSize(width: width, height: nil))
        let m = metrics(width, rest)
        return CGSize(width: width, height: (m.jar == nil ? 0 : m.space + FireflySpacing.content) + rest.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let rest = subviews[1].sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
        let m = metrics(bounds.width, rest)
        if let jar = m.jar {
            subviews[0].place(at: CGPoint(x: bounds.midX - jar.width / 2, y: bounds.minY + m.space - jar.height),
                              proposal: ProposedViewSize(jar))
            subviews[1].place(at: CGPoint(x: bounds.minX, y: bounds.minY + m.space + FireflySpacing.content),
                              proposal: ProposedViewSize(width: bounds.width, height: rest.height))
        } else {
            subviews[0].place(at: CGPoint(x: bounds.minX, y: bounds.minY), proposal: .zero)
            subviews[1].place(at: bounds.origin, proposal: ProposedViewSize(width: bounds.width, height: rest.height))
        }
    }
}

/// 예시 칩 줄이다. 폭이 모자라면 다음 줄로 넘긴다.
struct WrapLayout: Layout {
    var spacing = FireflySpacing.compact

    /// 각 뷰의 자리(왼쪽 위 기준)와 전체 크기다.
    static func frames(_ sizes: [CGSize], width: CGFloat, spacing: CGFloat) -> (frames: [CGRect], size: CGSize) {
        var frames: [CGRect] = []
        var x: CGFloat = 0, y: CGFloat = 0, rowHeight: CGFloat = 0, used: CGFloat = 0
        for size in sizes {
            // 놓을 때 받는 폭은 화면 배율로 반올림될 수 있어 반 포인트까지는 같은 줄로 본다.
            if x > 0, x + size.width > width + 0.5 {
                x = 0
                y += rowHeight + spacing
                rowHeight = 0
            }
            frames.append(CGRect(origin: CGPoint(x: x, y: y), size: size))
            used = max(used, x + size.width)
            rowHeight = max(rowHeight, size.height)
            x += size.width + spacing
        }
        return (frames, CGSize(width: used, height: y + rowHeight))
    }

    private func frames(_ width: CGFloat, _ subviews: Subviews) -> (frames: [CGRect], size: CGSize) {
        // 한 칩이 줄보다 넓으면 줄 폭에 맞춰 글을 접는다.
        let sizes = subviews.map { $0.sizeThatFits(ProposedViewSize(width: width.isFinite ? width : nil, height: nil)) }
        return Self.frames(sizes, width: width, spacing: spacing)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        frames(proposal.width ?? .infinity, subviews).size
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for (subview, frame) in zip(subviews, frames(bounds.width, subviews).frames) {
            subview.place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
        }
    }
}

/// 하단 막대 버튼 줄이다. 첫 버튼(`완료`)은 다른 버튼보다 약 1.6배 넓다.
struct WeightedRowLayout: Layout {
    var weights: [CGFloat] = [1.6, 1, 1]
    var spacing = FireflySpacing.compact

    private func widths(_ total: CGFloat, _ count: Int) -> [CGFloat] {
        let used = weights.prefix(count).reduce(0, +)
        let room = max(total - spacing * CGFloat(count - 1), 0)
        return weights.prefix(count).map { room * $0 / used }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 360
        let w = widths(width, subviews.count)
        let height = zip(subviews, w).map { $0.sizeThatFits(ProposedViewSize(width: $1, height: nil)).height }.max() ?? 0
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX
        for (subview, width) in zip(subviews, widths(bounds.width, subviews.count)) {
            subview.place(at: CGPoint(x: x, y: bounds.minY), proposal: ProposedViewSize(width: width, height: bounds.height))
            x += width + spacing
        }
    }
}
