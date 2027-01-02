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
        let top = JarShape(jar).bodyTop + 4
        let bottom = jar.maxY - 18
        return CGPoint(
            x: jar.minX + 18 + (jar.width - 36) * u + 7 * amount * sin(seconds * (0.3 + 0.2 * rnd(5, k, 1)) + Double(k) * 2.1),
            y: top + (bottom - top) * v + 6 * amount * sin(seconds * (0.22 + 0.14 * rnd(5, k, 2)) + Double(k) * 1.3))
    }
}

/// 뚜껑을 닫은 유리병의 모양이다. 길이는 모두 병 상자에 맞춰 정하고 Android와 같은 식이다.
struct JarShape {
    let box: CGRect
    /// 뚜껑이다. 병 상자의 맨 위에 놓인다.
    let lid: CGRect
    /// 목이 시작하는 높이와 어깨가 시작하는 높이, 어깨가 끝나 옆면이 곧아지는 높이다.
    let top: CGFloat
    let shoulderTop: CGFloat
    let bodyTop: CGFloat

    init(_ box: CGRect) {
        self.box = box
        let lidSize = CGSize(width: box.width * 0.70, height: box.height * 0.095)
        lid = CGRect(x: box.midX - lidSize.width / 2, y: box.minY, width: lidSize.width, height: lidSize.height)
        top = lid.maxY + 2.5
        shoulderTop = top + box.height * 0.03
        bodyTop = shoulderTop + box.height * 0.15
    }

    /// 목, 둥근 어깨, 곧은 옆면, 둥근 바닥으로 이어지는 닫힌 몸통 윤곽이다.
    var body: Path {
        let l = box.minX, rt = box.maxX, b = box.maxY
        let neck = box.width * 0.61
        let nl = box.midX - neck / 2, nr = box.midX + neck / 2
        let dx = nl - l, sh = bodyTop - shoulderTop
        let r = min(box.width * 0.20, box.height * 0.17)
        return Path { p in
            p.move(to: CGPoint(x: nl, y: top))
            p.addLine(to: CGPoint(x: nl, y: shoulderTop))
            p.addCurve(to: CGPoint(x: l, y: bodyTop),
                       control1: CGPoint(x: nl - dx * 0.62, y: shoulderTop + sh * 0.06),
                       control2: CGPoint(x: l, y: shoulderTop + sh * 0.42))
            p.addLine(to: CGPoint(x: l, y: b - r))
            p.addQuadCurve(to: CGPoint(x: l + r, y: b), control: CGPoint(x: l, y: b))
            p.addLine(to: CGPoint(x: rt - r, y: b))
            p.addQuadCurve(to: CGPoint(x: rt, y: b - r), control: CGPoint(x: rt, y: b))
            p.addLine(to: CGPoint(x: rt, y: bodyTop))
            p.addCurve(to: CGPoint(x: nr, y: shoulderTop),
                       control1: CGPoint(x: rt, y: shoulderTop + sh * 0.42),
                       control2: CGPoint(x: nr + dx * 0.62, y: shoulderTop + sh * 0.06))
            p.addLine(to: CGPoint(x: nr, y: top))
            p.closeSubpath()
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

    /// 가운데가 밝고 0.45 지점에서 3분의 1로 옅어지는 반딧불이 빛이다.
    private func fireflyGradient(_ alpha: Double) -> Gradient {
        Gradient(stops: [
            .init(color: FireflyColor.firefly.opacity(alpha), location: 0),
            .init(color: FireflyColor.firefly.opacity(alpha / 3), location: 0.45),
            .init(color: FireflyColor.firefly.opacity(0), location: 1),
        ])
    }

    /// 반딧불이 한 마리다. 빛 번짐 위에 가운데 원과 심을 겹친다. `flicker`는 빛 번짐의 세기다.
    func firefly(at point: CGPoint, alpha: Double, flicker: Double) {
        guard alpha > 0.001 else { return }
        var context = self
        context.blendMode = .plusLighter
        func circle(_ radius: CGFloat) -> Path {
            Path(ellipseIn: CGRect(x: point.x - radius, y: point.y - radius, width: radius * 2, height: radius * 2))
        }
        let glow: CGFloat = FireflyMotion.glowRadius * alpha
        context.fill(circle(glow), with: .radialGradient(fireflyGradient(min(0.5 * flicker * alpha, 1)),
                                                         center: point, startRadius: 0, endRadius: glow))
        context.fill(circle(4.2 * alpha), with: .color(FireflyColor.firefly.opacity(min(0.55 * alpha, 1))))
        context.fill(circle(2.4 * alpha), with: .color(FireflyColor.fireflyCore.opacity(min(alpha, 1))))
    }

    /// 빈 병이다. 아래에서 위로 바닥 빛, 유리 채움, 안쪽 빛, 유리 두께, 윤곽선, 반사광, 뚜껑을 그린다. 반딧불이는 이 위에 그린다.
    func drawJar(_ jar: CGRect) {
        let shape = JarShape(jar), outline = shape.body

        // 바닥 빛은 납작한 타원이다. 원형 그러데이션을 가로로 늘여 그린다.
        let floorRadius: CGFloat = 10
        var ground = self
        ground.translateBy(x: jar.midX, y: jar.maxY + 3)
        ground.scaleBy(x: jar.width * 0.6 / floorRadius, y: 1)
        ground.fill(Path(ellipseIn: CGRect(x: -floorRadius, y: -floorRadius, width: floorRadius * 2, height: floorRadius * 2)),
                    with: .radialGradient(Gradient(colors: [FireflyColor.firefly.opacity(0.15), FireflyColor.firefly.opacity(0)]),
                                          center: .zero, startRadius: 0, endRadius: floorRadius))

        fill(outline, with: .linearGradient(Gradient(colors: [FireflyColor.ink.opacity(0.02), FireflyColor.ink.opacity(0.07)]),
                                            startPoint: CGPoint(x: jar.midX, y: jar.minY), endPoint: CGPoint(x: jar.midX, y: jar.maxY)))

        var inside = self
        inside.clip(to: outline)
        let light = CGPoint(x: jar.midX, y: jar.minY + jar.height * 0.78), lightRadius = jar.width * 0.6
        inside.fill(Path(ellipseIn: CGRect(x: light.x - lightRadius, y: light.y - lightRadius, width: lightRadius * 2, height: lightRadius * 2)),
                    with: .radialGradient(fireflyGradient(0.13), center: light, startRadius: 0, endRadius: lightRadius))
        // 윤곽으로 잘라 내므로 안쪽 절반만 보인다.
        inside.stroke(outline, with: .color(FireflyColor.ink.opacity(0.09)), lineWidth: 9)

        stroke(outline, with: .color(FireflyColor.jarLine), style: StrokeStyle(lineWidth: 2, lineJoin: .round))

        func highlight(from start: CGFloat, to end: CGFloat, alpha: Double) {
            let x = jar.minX + 10.5
            let line = Path { p in
                p.move(to: CGPoint(x: x, y: start))
                p.addLine(to: CGPoint(x: x, y: end))
            }
            stroke(line, with: .color(FireflyColor.ink.opacity(alpha)), style: StrokeStyle(lineWidth: 3, lineCap: .round))
        }
        highlight(from: shape.bodyTop + 8, to: jar.minY + jar.height * 0.68, alpha: 0.26)
        highlight(from: jar.minY + jar.height * 0.74, to: jar.minY + jar.height * 0.78, alpha: 0.18)

        let lid = shape.lid
        fill(Path(roundedRect: lid, cornerRadius: min(4.5, lid.height / 2)),
             with: .linearGradient(Gradient(colors: [FireflyColor.jarGlass.opacity(0.66), FireflyColor.jarGlass.opacity(0.38)]),
                                   startPoint: CGPoint(x: lid.midX, y: lid.minY), endPoint: CGPoint(x: lid.midX, y: lid.maxY)))
        let groove = Path { p in
            p.move(to: CGPoint(x: lid.minX + 6, y: lid.midY))
            p.addLine(to: CGPoint(x: lid.maxX - 6, y: lid.midY))
        }
        stroke(groove, with: .color(FireflyColor.night.opacity(0.3)), style: StrokeStyle(lineWidth: 1.2, lineCap: .round))
    }
}

/// 병 안 움직임의 시계다. 한 번에 5초만 흐르고 그 자리에 멈춘다. 다시 시작하면 멈춘 자리에서 이어져 반딧불이가 튀지 않는다(Android `JarMotion`과 같음).
/// 실행·대기 화면과 완료 연출의 병이 시계 하나를 함께 써서, 병이 바뀌어도 반딧불이가 보이던 자리에 있다.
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
    /// 새 목표의 빈 병이 어둠에서 떠오를지다. 첫 행동을 기다리는 화면의 병은 떠오르고, 완료 연출과 다음 행동 대기의 병, 대기 화면에서 이어진 병은 떠오르지 않는다.
    var rise = true
    /// 상한을 넘긴 완료에서 병 안의 무리가 한 번 함께 반짝인다.
    var sparkle = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var appeared = false
    @State private var flash = 0.0
    /// 바닥 빛은 상자 밖으로 옆 15pt, 아래 13pt까지 퍼지고 옆면과 바닥 선은 상자의 가장자리를 지난다. Canvas를 이만큼 넓혀 잘리지 않게 한다.
    private static let room: CGFloat = 16

    var body: some View {
        let visible = min(max(completed, 0), FireflyMotion.jarCap)
        // 상한을 넘긴 완료도 움직임을 다시 시작하도록 보이는 수가 아니라 완료 수로 본다. 움직이지 않는 병이면 nil이다.
        let movingCount: Int? = reduceMotion || visible == 0 ? nil : completed
        TimelineView(.animation(paused: movingCount == nil || motion.startedAt == nil)) { timeline in
            let seconds = reduceMotion ? 0 : motion.seconds(at: timeline.date)
            Canvas { context, size in
                // `JarAboveLayout`은 병을 숨길 때 크기 0을 준다. 그때도 Canvas는 넓힌 만큼 남으므로 그리지 않는다.
                guard size.width > 2 * Self.room, size.height > 2 * Self.room else { return }
                context.translateBy(x: Self.room, y: Self.room)
                let jar = CGRect(x: 0, y: 0, width: size.width - 2 * Self.room, height: size.height - 2 * Self.room)
                context.drawJar(jar)
                let amount = reduceMotion ? 0 : FireflyMotion.roamAmount
                for k in 0..<visible {
                    // 깜빡임은 0.1Hz대라 초당 3회보다 훨씬 느리다.
                    let flicker = reduceMotion ? 0.7
                        : 0.7 + 0.3 * sin(seconds * (0.6 + 0.4 * FireflyMath.rnd(5, k, 3)) * FireflyMotion.flickerSpeed + Double(k))
                    context.firefly(at: FireflyMath.roam(jar: jar, k: k, seconds: seconds, amount: amount), alpha: 1, flicker: flicker + 0.6 * flash)
                }
            }
            .padding(-Self.room)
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

/// 마지막 뷰(행동 글 묶음) 위에 첫째 뷰(병)를 둔다. 병은 `available` 높이에서 글 묶음을 뺀 남는 공간의 가운데 아래쪽에 놓인다.
/// 높이는 `min(190, 공간 × 0.92)`, 너비는 `min(150, 폭 × 0.45, 높이)`다. 공간이 모자라 낮아진 병은 너비도 줄어 납작해지지 않는다.
/// 높이가 72보다 작으면 병을 숨긴다(DESIGN 큰 글꼴).
/// 둘 사이에 뷰를 하나 더 두면 `extra`에 따라 놓는다.
struct JarAboveLayout: Layout {
    enum Extra {
        /// 글 묶음의 첫 줄이다. 병이 그만큼 위로 올라간다. 병과 함께 들어가지 않으면 이 줄만 숨기고, 병이 숨으면 함께 숨긴다.
        /// 숨길 때는 높이 0을 제안하므로 뷰가 그 제안에서 비어 보여야 한다(`ViewThatFits`).
        case caption
        /// 헤매는 반딧불이다. 병 위에 떠서 자리를 차지하지 않고, 병이 숨으면 글 묶음의 맨 위에 놓인다.
        case wanderer
    }

    /// 왼쪽 위를 원점으로 한 자리다. 병이 숨으면 `jar`가 nil이다.
    struct Plan: Equatable {
        var jar: CGRect?
        var extra: CGRect?
        var rest: CGRect
    }

    var available: CGFloat
    var extra = Extra.caption
    static let minJarHeight: CGFloat = 72
    /// 병 위에 뜬 반딧불이 영역의 너비와 병 사이 간격이다.
    static let wandererWidth: CGFloat = 240
    static let wandererGap: CGFloat = 8

    static func jarSize(width: CGFloat, space: CGFloat) -> CGSize {
        let height = max(0, min(190, space * 0.92))
        return CGSize(width: min(150, width * 0.45, height), height: height)
    }

    /// `rest`와 `extraHeight`는 글 묶음과 사이에 둔 뷰의 높이다. 전체 높이는 글 묶음의 아래 끝이다.
    static func plan(width: CGFloat, available: CGFloat, rest: CGFloat, extra: Extra, extraHeight: CGFloat?) -> Plan {
        let free = available - rest - FireflySpacing.content
        var caption: CGFloat = 0
        if extra == .caption, let extraHeight {
            // 병이 숨는 기준은 이 줄이 없을 때와 같다. 이 줄까지 넣으면 병이 숨을 때는 이 줄을 뺀다.
            let needed = extraHeight + FireflySpacing.command
            if jarSize(width: width, space: free - needed).height >= minJarHeight { caption = needed }
        }
        let space = free - caption
        let size = jarSize(width: width, space: space)
        guard size.height >= minJarHeight else {
            var top: CGFloat = 0
            var shown = extraHeight
            switch extra {
            case .caption: shown = extraHeight.map { _ in 0 }
            case .wanderer: if let extraHeight { top = extraHeight + FireflySpacing.content }
            }
            return Plan(jar: nil, extra: shown.map { CGRect(x: 0, y: 0, width: width, height: $0) },
                        rest: CGRect(x: 0, y: top, width: width, height: rest))
        }
        let jar = CGRect(x: (width - size.width) / 2, y: space - size.height, width: size.width, height: size.height)
        let lower = space + FireflySpacing.content
        let extraFrame = extraHeight.map { height -> CGRect in
            switch extra {
            case .caption:
                return CGRect(x: 0, y: lower, width: width, height: caption > 0 ? height : 0)
            case .wanderer:
                let wide = min(wandererWidth, width)
                return CGRect(x: (width - wide) / 2, y: jar.minY - wandererGap - height, width: wide, height: height)
            }
        }
        return Plan(jar: jar, extra: extraFrame, rest: CGRect(x: 0, y: lower + caption, width: width, height: rest))
    }

    private func plan(_ width: CGFloat, _ subviews: Subviews) -> Plan {
        let proposal = ProposedViewSize(width: width, height: nil)
        let rest = subviews[subviews.count - 1].sizeThatFits(proposal).height
        let extraHeight = subviews.count > 2 ? subviews[1].sizeThatFits(proposal).height : nil
        return Self.plan(width: width, available: available, rest: rest, extra: extra, extraHeight: extraHeight)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 0
        return CGSize(width: width, height: plan(width, subviews).rest.maxY)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let placed = plan(bounds.width, subviews)
        func place(_ index: Int, _ frame: CGRect) {
            subviews[index].place(at: CGPoint(x: bounds.minX + frame.minX, y: bounds.minY + frame.minY), proposal: ProposedViewSize(frame.size))
        }
        // 숨긴 병은 크기 0으로 둔다.
        place(0, placed.jar ?? .zero)
        if let frame = placed.extra { place(1, frame) }
        place(subviews.count - 1, placed.rest)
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
