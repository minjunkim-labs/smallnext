// PROTOTYPE (#530): 버릴 시안. main에 병합하지 않는다. 브랜치 prototype/530-native-firefly.
// 반딧불이 병 세계(늘 밤, #528·#534)의 완료·더 작게·AI 대기를 SwiftUI Canvas+TimelineView로 그린다(#526).
// 기준 모양은 prototype/528-visual-worlds의 docs/prototypes/particle-worlds/index.html(#firefly)이다.
// 모든 모션·햅틱 값은 `시안 조절`에서 바꾼다. 기본값은 웹 시안의 값일 뿐이고, 소유자가 기기에서 정한다.
#if DEBUG
import SwiftUI
import UIKit
import OSLog

// MARK: - 결정론적 난수: 입자는 시드와 시간의 순수 함수(웹 H와 같은 값. Android FireflyPrototype.kt도 같다)

enum FF {
    static func h(_ n: Int) -> Double {
        var x = UInt32(truncatingIfNeeded: n) ^ 0x9e37_79b9
        x = x &* 0x85eb_ca6b
        x ^= x >> 13
        x = x &* 0xc2b2_ae35
        x ^= x >> 16
        return Double(x) / 4_294_967_296
    }
    static func rnd(_ s: Int, _ i: Int, _ k: Int) -> Double { h(s &* 7919 &+ i &* 131 &+ k &* 17) }
    static func clamp(_ x: Double) -> Double { min(1, max(0, x)) }
    static func eo(_ x: Double) -> Double { 1 - pow(1 - x, 3) }
    static func eio(_ x: Double) -> Double { x < 0.5 ? 4 * x * x * x : 1 - pow(-2 * x + 2, 3) / 2 }

    /// 웹 시안에서 node로 구한 값. 시안을 열 때 한 번 확인한다.
    static func selfCheck() {
        assert(abs(h(0) - 0.11478774505667388) < 1e-12)
        assert(abs(h(1) - 0.24678996880538762) < 1e-12)
        assert(abs(h(12345) - 0.11008880822919309) < 1e-12)
        assert(abs(rnd(2, 3, 1) - 0.1631054375320673) < 1e-12)
    }
}

// MARK: - 소유자가 정할 값

struct Tuning: Codable, Equatable, Sendable {
    var completeSeconds = 1.3     // 완료: 글자가 흩어져 병에 닿기까지
    var arriveAt = 0.82           // 완료 연출 중 반딧불이가 병에 생기는 시점(비율)
    var textFadeSeconds = 0.18    // 행동 글이 사라지고 나타나는 페이드
    var doneTextDelay = 0.38      // `하나 끝났어요.`로 바뀌기까지
    var smallerSeconds = 0.7      // 더 작게: 글자가 흩어지는 시간
    var waitSeconds = 1.8         // AI 대기(시안의 가짜 대기 시간)
    var waitSpeed = 1.0           // 대기 반딧불이가 헤매는 빠르기(배율)
    var roamAmount = 1.0          // 병 속 반딧불이가 맴도는 폭(배율, 9·7pt 기준)
    var flickerSpeed = 1.0        // 반짝이는 빠르기(배율)
    var glowRadius = 22.0         // 반딧불이 빛 반지름(pt)
    var sampleStep = 3.0          // 글자에서 입자를 뽑는 간격(pt). 작을수록 입자가 많다
    var maxParticles = 420        // 글자 입자 상한
    var jarCap = 24               // 병에 보이는 반딧불이 상한(#529: 프레임을 재서 정한다)
    var hapticComplete = "success"   // success | doubleTap | none
    var hapticSmaller = "light"      // light | none
    var hapticArrive = "light"       // light | none

    /// 후보 세 벌: calm(차분), lively(화려), 그 밖은 기본값.
    static func preset(_ name: String) -> Tuning {
        var t = Tuning()
        switch name {
        case "calm":
            t.completeSeconds = 1.8; t.arriveAt = 0.86; t.doneTextDelay = 0.5; t.textFadeSeconds = 0.26
            t.smallerSeconds = 0.9; t.waitSpeed = 0.7; t.roamAmount = 0.6; t.flickerSpeed = 0.7; t.glowRadius = 18
        case "lively":
            t.completeSeconds = 1.0; t.arriveAt = 0.78; t.doneTextDelay = 0.3; t.textFadeSeconds = 0.14
            t.smallerSeconds = 0.55; t.waitSpeed = 1.4; t.roamAmount = 1.5; t.flickerSpeed = 1.4; t.glowRadius = 28
            t.sampleStep = 2; t.maxParticles = 720
        default: break
        }
        return t
    }
}

struct Act { let t: String; let m: Int; let c: String; let s: (t: String, m: Int, c: String) }
let actions: [Act] = [
    Act(t: "운동화를 꺼내 현관에 두기", m: 2, c: "운동화가 현관 앞에 있다", s: ("신발장에서 운동화 찾기", 1, "운동화를 손에 들었다")),
    Act(t: "집 앞 골목을 10분 걷기", m: 10, c: "걸은 시간이 10분을 넘었다", s: ("현관 밖으로 나가 3분 걷기", 3, "3분을 걸었다")),
    Act(t: "1분 뛰고 2분 걷기를 세 번 하기", m: 9, c: "세 번을 마쳤다", s: ("1분만 천천히 뛰어 보기", 1, "1분을 뛰었다")),
    Act(t: "오늘 뛴 시간을 메모에 적기", m: 2, c: "메모에 시간이 남았다", s: ("메모 앱 열기", 1, "새 메모가 열렸다")),
    Act(t: "다음 달리기 요일 하나 정하기", m: 3, c: "달력에 요일 하나가 있다", s: ("이번 주 빈 저녁 하나 찾기", 2, "빈 저녁을 찾았다")),
]

struct Ev: Sendable { enum Kind: Sendable { case complete, smaller }
    let kind: Kind; let t0: Double; let dur: Double; let seed: Int; let pts: [CGPoint]; let to: CGPoint }

enum Mode: Sendable { case action, done, wait }

/// Canvas에 넘기는 그리기 상태. 값 타입이라 그리기 함수는 상태 객체를 건드리지 않는다.
struct Snap: Sendable {
    var tuning: Tuning; var rm: Bool; var mode: Mode
    var births: [Double]; var events: [Ev]; var held: Bool; var heldT: Double
    var stage: CGRect; var text: CGRect; var act: CGRect
}

// MARK: - 프레임 측정

@MainActor final class Perf: NSObject {
    static let shared = Perf()
    private(set) var intervals: [Double] = []
    private(set) var draws: [Double] = []
    private var link: CADisplayLink?
    private var last: CFTimeInterval = 0
    private var lastLog: CFTimeInterval = 0
    var particles = 0
    var flies = 0
    var rm = false
    private let log = Logger(subsystem: "dev.smallnext.app", category: "firefly530")

    func start() {
        guard link == nil else { return }
        let l = CADisplayLink(target: self, selector: #selector(tick(_:)))
        l.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: 120, preferred: 120)
        l.add(to: .main, forMode: .common)
        link = l
    }
    func reset() { intervals.removeAll(); draws.removeAll() }
    func draw(_ ms: Double) { push(&draws, ms) }
    @objc private func tick(_ l: CADisplayLink) {
        if last > 0 { push(&intervals, (l.timestamp - last) * 1000) }
        last = l.timestamp
        if l.timestamp - lastLog > 2 { lastLog = l.timestamp; log.notice("\(self.summary, privacy: .public)") }
    }
    private func push(_ a: inout [Double], _ v: Double) { a.append(v); if a.count > 240 { a.removeFirst(a.count - 240) } }
    static func pct(_ a: [Double], _ q: Double) -> Double {
        guard !a.isEmpty else { return 0 }
        let s = a.sorted(); return s[min(s.count - 1, Int(Double(s.count) * q))]
    }
    var summary: String {
        String(format: "firefly530 interval_ms p50=%.1f p95=%.1f max=%.1f draw_ms p50=%.2f p95=%.2f flies=%d particles=%d rm=%d n=%d",
               Self.pct(intervals, 0.5), Self.pct(intervals, 0.95), intervals.max() ?? 0,
               Self.pct(draws, 0.5), Self.pct(draws, 0.95), flies, particles, rm ? 1 : 0, intervals.count)
    }
}

// MARK: - 그리기(웹 WORLDS.firefly + SKINS.night 이식)

enum Draw {
    static let lime = Color(red: 217 / 255, green: 242 / 255, blue: 107 / 255)
    static let core = Color(red: 250 / 255, green: 1, blue: 210 / 255)
    static let mote = Color(red: 235 / 255, green: 250 / 255, blue: 170 / 255)
    static let jarLine = Color(red: 220 / 255, green: 240 / 255, blue: 200 / 255)

    static func jar(_ s: Snap) -> CGRect {
        let w = min(150, s.stage.width * 0.45), h = min(190, s.stage.height * 0.92)
        return CGRect(x: s.stage.midX - w / 2, y: s.stage.maxY - h, width: w, height: h)
    }
    static func target(_ s: Snap) -> CGPoint { let j = jar(s); return CGPoint(x: j.midX, y: j.minY + 16) }

    static func glow(_ c: inout GraphicsContext, _ p: CGPoint, _ r: Double, _ col: Color, _ a: Double) {
        guard r > 0.5, a > 0.001 else { return }
        c.fill(Path(ellipseIn: CGRect(x: p.x - r, y: p.y - r, width: r * 2, height: r * 2)),
               with: .radialGradient(Gradient(colors: [col.opacity(a), col.opacity(0)]), center: p, startRadius: 0, endRadius: r))
    }
    static func dot(_ c: inout GraphicsContext, _ p: CGPoint, _ r: Double, _ col: Color) {
        c.fill(Path(ellipseIn: CGRect(x: p.x - r, y: p.y - r, width: r * 2, height: r * 2)), with: .color(col))
    }
    static func fly(_ c: inout GraphicsContext, _ p: CGPoint, _ a: Double, _ fl: Double, _ tn: Tuning) {
        glow(&c, p, tn.glowRadius * a, lime, 0.45 * fl * a)
        dot(&c, p, 2.2 * a, core.opacity(0.9 * a))
    }
    // 병 안 반딧불이 k의 자리. 저불일치 수열로 병 몸통 전체에 고르게 두고 제자리 근처만 맴돈다(#529)
    static func roam(_ j: CGRect, _ k: Int, _ t: Double, _ amt: Double) -> CGPoint {
        let kd = Double(k)
        let u = (0.13 + kd * 0.7548776662).truncatingRemainder(dividingBy: 1)
        let v = (0.37 + kd * 0.5698402910).truncatingRemainder(dividingBy: 1)
        let top = j.minY + j.height * 0.36, bot = j.maxY - 14
        return CGPoint(x: j.minX + 14 + (j.width - 28) * u + 9 * amt * sin(t * (0.3 + 0.2 * FF.rnd(5, k, 1)) + kd * 2.1),
                       y: top + (bot - top) * v + 7 * amt * sin(t * (0.22 + 0.14 * FF.rnd(5, k, 2)) + kd * 1.3))
    }
    static func jarPath(_ j: CGRect) -> Path {
        let r = 18.0, nk = j.width * 0.28, n = j.width * 0.15
        var p = Path()
        p.move(to: CGPoint(x: j.midX - nk, y: j.minY)); p.addLine(to: CGPoint(x: j.midX - nk, y: j.minY + n))
        p.addQuadCurve(to: CGPoint(x: j.minX, y: j.minY + n * 2.6), control: CGPoint(x: j.minX, y: j.minY + n + 6))
        p.addLine(to: CGPoint(x: j.minX, y: j.maxY - r))
        p.addQuadCurve(to: CGPoint(x: j.minX + r, y: j.maxY), control: CGPoint(x: j.minX, y: j.maxY))
        p.addLine(to: CGPoint(x: j.maxX - r, y: j.maxY))
        p.addQuadCurve(to: CGPoint(x: j.maxX, y: j.maxY - r), control: CGPoint(x: j.maxX, y: j.maxY))
        p.addLine(to: CGPoint(x: j.maxX, y: j.minY + n * 2.6))
        p.addQuadCurve(to: CGPoint(x: j.midX + nk, y: j.minY + n), control: CGPoint(x: j.maxX, y: j.minY + n + 6))
        p.addLine(to: CGPoint(x: j.midX + nk, y: j.minY))
        p.move(to: CGPoint(x: j.midX - nk - 6, y: j.minY - 2)); p.addLine(to: CGPoint(x: j.midX + nk + 6, y: j.minY - 2))
        return p
    }

    static func frame(_ c: inout GraphicsContext, _ size: CGSize, _ s: Snap, _ now: Double) -> (flies: Int, particles: Int) {
        let tn = s.tuning, t = s.rm ? 0 : now
        // 배경
        let bg = Gradient(colors: [Color(red: 0x14 / 255, green: 0x24 / 255, blue: 0x1a / 255), Color(red: 6 / 255, green: 10 / 255, blue: 8 / 255)])
        c.fill(Path(CGRect(origin: .zero, size: size)),
               with: .radialGradient(bg, center: CGPoint(x: size.width / 2, y: size.height * 0.38), startRadius: 10, endRadius: size.height * 0.8))
        c.blendMode = .plusLighter // 웹의 'lighter'
        for i in 0..<7 {
            let x = size.width * (0.1 + 0.8 * FF.rnd(3, i, 1)) + sin(t * 0.3 + Double(i)) * 18
            let y = size.height * (0.15 + 0.75 * FF.rnd(3, i, 2)) + cos(t * 0.23 + Double(i) * 2) * 14
            glow(&c, CGPoint(x: x, y: y), 10, lime, 0.08 + (s.rm ? 0 : 0.08 * sin(t * 0.8 * tn.flickerSpeed + Double(i) * 1.7)))
        }
        // 병: 빛은 완료 수와 상관없이 같다(#529 해결 3번)
        let j = jar(s)
        glow(&c, CGPoint(x: j.midX, y: j.minY + j.height * 0.6), j.width * 0.9, lime, 0.09)
        c.stroke(jarPath(j), with: .color(jarLine.opacity(0.5)), lineWidth: 1.5)
        let visible = Array(s.births.prefix(max(0, tn.jarCap)))
        // 상한 뒤 완료: 보이는 수는 그대로, 무리가 한 번 함께 반짝인다(#529 해결 4번)
        let over = s.births.count > tn.jarCap ? (s.births.last ?? -.infinity) : -.infinity
        let flash = s.rm ? 0 : max(0, 1 - (now - over) / 0.6) * (now >= over ? 1 : 0)
        var flies = 0
        for (i, b) in visible.enumerated() where s.rm || now >= b {
            let a = s.rm ? 1 : FF.eo(FF.clamp((now - b) / 0.6))
            let fl = s.rm ? 0.7 : 0.7 + 0.3 * sin(t * (0.6 + 0.4 * FF.rnd(5, i, 3)) * tn.flickerSpeed + Double(i)) + 0.6 * flash
            fly(&c, roam(j, i, t, s.rm ? 0 : tn.roamAmount), a, fl, tn); flies += 1
        }
        // 더 작게: 남은 범위가 글 옆 작은 빛 둘로 남는다
        if s.held {
            let a = s.rm ? 1 : FF.eo(FF.clamp((now - s.heldT) / 0.5))
            for (i, y) in [s.text.minY - 6, s.text.minY + s.text.height * 0.55].enumerated() {
                let p = CGPoint(x: size.width - 30 - Double(i) * 16 + sin(t * 0.9 + Double(i)) * 4 * tn.roamAmount,
                                y: y + cos(t * 0.7 + Double(i)) * 4 * tn.roamAmount)
                fly(&c, p, a * 0.85, s.rm ? 0.7 : 0.85, tn)
            }
        }
        guard !s.rm else { return (flies, 0) }
        var particles = 0
        if s.mode == .wait { // 행동을 찾아 헤매는 반딧불이 한 마리. 꼬리는 같은 함수를 과거 시각으로 다시 계산한 값
            func f(_ u0: Double) -> CGPoint { let u = u0 * tn.waitSpeed
                return CGPoint(x: size.width / 2 + sin(u * 0.9) * size.width * 0.32 + sin(u * 2.3) * 20, y: s.act.minY + 40 + sin(u * 1.4) * 50) }
            for i in stride(from: 14, through: 1, by: -1) { dot(&c, f(now - Double(i) * 0.05), 2.2 - Double(i) * 0.12, mote.opacity(0.5 - Double(i) * 0.03)) }
            fly(&c, f(now), 1, 0.75 + 0.25 * sin(now * 2), tn)
        }
        for e in s.events {
            let p = FF.clamp((now - e.t0) / e.dur)
            guard p < 1 else { continue }
            particles += e.pts.count
            switch e.kind {
            case .complete:
                let tx = e.to.x, ty = e.to.y
                for (i, pt) in e.pts.enumerated() {
                    let an = FF.rnd(e.seed, i, 1) * 6.283, r = 18 + 30 * FF.rnd(e.seed, i, 2)
                    let a = FF.eo(FF.clamp(p / 0.33)), b = FF.eio(FF.clamp((p - 0.3) / 0.7))
                    let sx = pt.x + cos(an) * r * a, sy = pt.y + sin(an) * r * a - 12 * a
                    let bend = (FF.rnd(e.seed, i, 3) - 0.5) * 120 * sin(b * .pi)
                    dot(&c, CGPoint(x: sx + (tx - sx) * b + bend, y: sy + (ty - sy) * b), 1.5 * (1 - b * 0.6) + 0.3,
                        mote.opacity((1 - b * 0.5) * (1 - FF.clamp((p - 0.92) / 0.08))))
                }
                if p > 0.85 { glow(&c, e.to, 40, lime, 0.5 * (1 - p) / 0.15) }
            case .smaller:
                for (i, pt) in e.pts.enumerated() {
                    let an = FF.rnd(e.seed, i, 1) * 6.283, r = (10 + 40 * FF.rnd(e.seed, i, 2)) * FF.eo(p)
                    dot(&c, CGPoint(x: pt.x + cos(an) * r, y: pt.y + sin(an) * r), 1.3, mote.opacity(1 - p))
                }
            }
        }
        return (flies, particles)
    }
}

// MARK: - 화면

@MainActor @Observable final class Rig {
    var tn = Tuning()
    var queue = Array(actions.indices)
    var births: [Double] = Array(repeating: -.infinity, count: 12) // 이 목표에서 이미 끝낸 행동 12개(웹 PAST)
    var done = 0
    var mode = Mode.action
    var small: (t: String, m: Int, c: String)?
    var held = false
    var heldT = 0.0
    var events: [Ev] = []
    var seed = 1
    var forceRM = false
    var holdWait = false
    var showHUD = true
    var stress = false
    var status: String? // `하나 끝났어요.`, `다음 행동을 찾고 있어요.`
    var textHidden = false
    var lastShown: (t: String, m: Int, c: String)? // 문구가 바뀌어도 높이를 지켜 병이 움직이지 않게 한다
    var stage = CGRect.zero
    var text = CGRect.zero
    var act = CGRect.zero
    var current: (t: String, m: Int, c: String)? {
        if let small { return small }
        return queue.first.map { (actions[$0].t, actions[$0].m, actions[$0].c) }
    }
}

struct FireflyPrototypeView: View {
    @State private var rig = Rig()
    @State private var showTuning = false
    @Environment(\.accessibilityReduceMotion) private var sysRM
    @Environment(\.dynamicTypeSize) private var dts
    private var rm: Bool { sysRM || rig.forceRM }

    private static let myungjo = UIFont(name: "AppleMyungjo", size: 28) != nil
    static var fontName: String { myungjo ? "AppleMyungjo" : "system serif bold" }
    private static func actionFont(quiet: Bool) -> Font {
        let size: CGFloat = quiet ? 24 : 28
        // 한국어에는 시스템 명조가 없어 serif를 골라도 고딕(Apple SD Gothic Neo)으로 그려진다
        return myungjo ? .custom("AppleMyungjo", size: size, relativeTo: .title).bold() : .system(quiet ? .title2 : .title, design: .serif, weight: .bold)
    }
    private static let fg = Color(red: 0xee / 255, green: 0xf1 / 255, blue: 0xe2 / 255)
    private static let sub = Color(red: 0xa9 / 255, green: 0xb3 / 255, blue: 0xa0 / 255)
    private static let line = Color(red: 0x5d / 255, green: 0x6b / 255, blue: 0x5c / 255)

    /// 화면에 보이는 행동 글과 입자로 뽑는 글이 같은 모양이 되도록 한 곳에서 만든다
    private static func actionText(_ s: String, quiet: Bool) -> some View {
        Text(s).font(actionFont(quiet: quiet)).lineSpacing(4).foregroundStyle(fg)
            .frame(maxWidth: .infinity, alignment: .leading).fixedSize(horizontal: false, vertical: true)
    }

    var body: some View {
        let snap = Snap(tuning: rig.tn, rm: rm, mode: rig.stress ? .wait : rig.mode, births: rig.births, events: rig.events,
                        held: rig.held, heldT: rig.heldT, stage: rig.stage, text: rig.text, act: rig.act)
        ZStack {
            TimelineView(.animation(paused: rm)) { tl in
                Canvas { c, size in
                    let t0 = CACurrentMediaTime()
                    let r = Draw.frame(&c, size, snap, tl.date.timeIntervalSinceReferenceDate)
                    let ms = (CACurrentMediaTime() - t0) * 1000
                    MainActor.assumeIsolated { let p = Perf.shared; p.draw(ms); p.flies = r.flies; p.particles = r.particles; p.rm = snap.rm }
                }
            }
            .ignoresSafeArea()
            .accessibilityHidden(true)
            .allowsHitTesting(false)

            VStack(alignment: .leading, spacing: 0) {
                header
                Color.clear.frame(minHeight: 96, maxHeight: .infinity).measure { rig.stage = $0 }
                actSection.padding(.horizontal, 24).measure { rig.act = $0 }
                Spacer(minLength: 16)
                buttons.padding(.horizontal, 20).padding(.bottom, 8)
            }
            if rig.showHUD { hud }
        }
        .coordinateSpace(name: "ph")
        .preferredColorScheme(.dark) // 늘 밤(#534)
        .sheet(isPresented: $showTuning) { TuningSheet(rig: rig, rm: rm) }
        .onAppear {
            FF.selfCheck(); Perf.shared.start()
            // 측정 자동화용: `xcrun simctl launch <기기> dev.smallnext.app -stress [-forceRM]`
            let args = ProcessInfo.processInfo.arguments
            rig.forceRM = args.contains("-forceRM"); rig.stress = args.contains("-stress")
            // 후보 비교용: `-preset calm|lively` (없으면 기본값)
            if let i = args.firstIndex(of: "-preset"), i + 1 < args.count { rig.tn = Tuning.preset(args[i + 1]) }
        }
        .task(id: rig.stress) { await stressLoop() }
    }

    private var header: some View {
        HStack {
            Button("시안 조절") { showTuning = true }.font(.subheadline.weight(.semibold)).foregroundStyle(Self.fg).frame(minHeight: 44)
            Spacer()
            Text("\(rig.births.count)개 완료").font(.subheadline).foregroundStyle(Self.sub).monospacedDigit()
                .accessibilityLabel("완료한 행동 \(rig.births.count)개")
        }.padding(.horizontal, 20).padding(.top, 6).dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    private var actSection: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let status = rig.status {
                ZStack(alignment: .topLeading) {
                    if let l = rig.lastShown { placeholder(l) }
                    VStack(alignment: .leading, spacing: 0) {
                        Self.actionText(status, quiet: true).opacity(rig.textHidden ? 0 : 1)
                        if rm, rig.mode == .wait { ProgressView().tint(Self.sub).padding(.top, 12) } // #527: 모션 줄이기의 AI 대기
                    }
                }
            } else if let a = rig.current {
                Self.actionText(a.t, quiet: false).shadow(color: Draw.lime.opacity(0.28), radius: 9)
                    .opacity(rig.textHidden ? 0 : 1).measure { rig.text = $0 }
                Text("약 \(a.m)분").font(.subheadline).foregroundStyle(Self.sub).padding(.top, 10).opacity(rig.textHidden ? 0 : 1)
                Text("끝나면: \(a.c)").font(.subheadline).foregroundStyle(Self.sub).padding(.top, 4).opacity(rig.textHidden ? 0 : 1)
                    .fixedSize(horizontal: false, vertical: true)
                if rig.small != nil, let orig = rig.queue.first.map({ actions[$0].t }) {
                    (Text("‘\(orig)’의 일부예요. 같은 작업의 남은 범위는 그대로 두었어요. ").foregroundStyle(Self.sub)
                     + Text("되돌리기").underline().foregroundStyle(Self.fg))
                        .font(.footnote).padding(.top, 16)
                        .onTapGesture(perform: undo)
                        .accessibilityAddTraits(.isButton).accessibilityAction(named: "되돌리기", undo)
                }
            } else {
                Self.actionText("준비한 예시 행동을 모두 끝냈어요.", quiet: true)
            }
        }
        .animation(rm ? nil : .easeInOut(duration: rig.tn.textFadeSeconds), value: rig.textHidden)
    }

    private func placeholder(_ a: (t: String, m: Int, c: String)) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Self.actionText(a.t, quiet: false)
            Text("약 \(a.m)분").font(.subheadline).padding(.top, 10)
            Text("끝나면: \(a.c)").font(.subheadline).padding(.top, 4)
        }.hidden().accessibilityHidden(true)
    }

    @ViewBuilder private var buttons: some View {
        let on = rig.mode == .action && rig.current != nil
        let layout = dts.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        layout {
            Button(action: complete) { Text("완료").frame(maxWidth: .infinity, minHeight: 52) }
                .background(Draw.lime, in: RoundedRectangle(cornerRadius: 14)).foregroundStyle(Color(red: 0x0b / 255, green: 0x13 / 255, blue: 0x0f / 255))
            Button(action: smaller) { Text("더 작게").frame(maxWidth: .infinity, minHeight: 52) }
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(Self.line)).foregroundStyle(Self.fg).disabled(!on || rig.small != nil)
                .opacity(rig.small != nil ? 0.4 : 1)
            Button(action: later) { Text("나중에").frame(maxWidth: .infinity, minHeight: 52) }
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(Self.line)).foregroundStyle(Self.fg)
        }
        .font(.body.weight(.semibold)).disabled(!on).opacity(on ? 1 : 0.4)
    }

    private var hud: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            let p = Perf.shared
            Text(String(format: "프레임 간격 p50 %.1f / p95 %.1f / 최대 %.1f ms\n그리기 p95 %.2f ms · 반딧불이 %d · 입자 %d%@\n글꼴 %@",
                        Perf.pct(p.intervals, 0.5), Perf.pct(p.intervals, 0.95), p.intervals.max() ?? 0,
                        Perf.pct(p.draws, 0.95), p.flies, p.particles, rm ? " · 모션 줄이기" : "", Self.fontName))
                .font(.caption2.monospacedDigit()).foregroundStyle(.white.opacity(0.8))
                .padding(6).background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 8))
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing).padding(.top, 52).padding(.trailing, 12)
        .allowsHitTesting(false).accessibilityHidden(true).dynamicTypeSize(.large) // 측정 표시는 시안 도구라 글꼴 크기를 따르지 않는다
    }

    // MARK: 동작

    private var now: Double { Date().timeIntervalSinceReferenceDate }

    private func sample(_ s: String) -> [CGPoint] {
        guard !rm, rig.text.width > 0 else { return [] }
        let r = ImageRenderer(content: Self.actionText(s, quiet: false).frame(width: rig.text.width).environment(\.dynamicTypeSize, dts))
        r.scale = 1
        guard let cg = r.cgImage else { return [] }
        let w = cg.width, h = cg.height
        var alpha = [UInt8](repeating: 0, count: w * h)
        let ok: Bool = alpha.withUnsafeMutableBytes { buf in
            guard let ctx = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w,
                                      space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.alphaOnly.rawValue) else { return false }
            ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h)); return true
        }
        guard ok else { return [] }
        let st = max(1, Int(rig.tn.sampleStep.rounded()))
        var pts: [CGPoint] = []
        for y in stride(from: 0, to: h, by: st) { for x in stride(from: 0, to: w, by: st) where alpha[y * w + x] > 120 {
            pts.append(CGPoint(x: rig.text.minX + Double(x), y: rig.text.minY + Double(y)))
        } }
        let cap = rig.tn.maxParticles
        guard pts.count > cap, cap > 0 else { return pts }
        let k = Double(pts.count) / Double(cap)
        return (0..<cap).map { pts[Int(Double($0) * k)] }
    }

    private func announce(_ s: String) { AccessibilityNotification.Announcement(s).post() }

    private func complete() {
        guard rig.mode == .action, let cur = rig.current else { return }
        let t = now, tn = rig.tn
        rig.lastShown = cur
        if !rm { rig.seed += 1; rig.events = rig.events.filter { t - $0.t0 < $0.dur }
            rig.events.append(Ev(kind: .complete, t0: t, dur: tn.completeSeconds, seed: rig.seed, pts: sample(cur.t), to: Draw.target(snapNow))) }
        rig.births.append(rm ? -.infinity : t + tn.completeSeconds * tn.arriveAt)
        if rig.small == nil { rig.queue.removeFirst() }
        rig.small = nil; rig.held = false; rig.mode = .done
        Haptics.play(tn.hapticComplete)
        announce("하나 끝났어요. 완료한 행동 \(rig.births.count)개.")
        if rm { rig.status = "하나 끝났어요." } else {
            rig.textHidden = true
            after(tn.doneTextDelay) { rig.status = "하나 끝났어요."; rig.textHidden = false }
        }
        after(rm ? 1.0 : tn.completeSeconds) { startWait() }
    }

    private func startWait() {
        guard rig.current != nil else { rig.status = nil; rig.mode = .action; return }
        rig.mode = .wait; rig.status = "다음 행동을 찾고 있어요."; announce("다음 행동을 찾고 있어요.")
        func go() {
            if rig.holdWait { after(0.3, go); return }
            rig.status = nil; rig.mode = .action
            if !rm { rig.textHidden = true; after(0.02) { rig.textHidden = false } }
            Haptics.play(rig.tn.hapticArrive)
            if let c = rig.current { announce("다음 행동: \(c.t)") }
        }
        after(rig.tn.waitSeconds, go)
    }

    private func smaller() {
        guard rig.mode == .action, rig.small == nil, let i = rig.queue.first else { return }
        let t = now
        if !rm { rig.seed += 1
            rig.events.append(Ev(kind: .smaller, t0: t, dur: rig.tn.smallerSeconds, seed: rig.seed, pts: sample(actions[i].t), to: .zero)) }
        rig.small = actions[i].s; rig.held = true; rig.heldT = t
        if !rm { rig.textHidden = true; after(0.02) { rig.textHidden = false } }
        Haptics.play(rig.tn.hapticSmaller)
        announce("더 작은 행동으로 바꿨어요. \(actions[i].s.t)")
    }

    private func undo() { rig.small = nil; rig.held = false; if let c = rig.current { announce("되돌렸어요. \(c.t)") } }

    private func later() {
        guard rig.mode == .action, !rig.queue.isEmpty else { return }
        rig.small = nil; rig.held = false; rig.queue.append(rig.queue.removeFirst())
        if let c = rig.current { announce("나중에 할 행동으로 옮겼어요. \(c.t)") }
    }

    private var snapNow: Snap { Snap(tuning: rig.tn, rm: rm, mode: rig.mode, births: rig.births, events: [], held: false, heldT: 0, stage: rig.stage, text: rig.text, act: rig.act) }

    /// 부하 시험: 병을 상한까지 채우고 완료·더 작게·AI 대기를 한꺼번에 계속 돌린다(웹 #534 측정과 같은 순간)
    private func stressLoop() async {
        guard rig.stress else { return }
        Perf.shared.reset()
        if rig.births.count < rig.tn.jarCap { rig.births += Array(repeating: -.infinity, count: rig.tn.jarCap - rig.births.count) }
        let pts = sample(actions[0].t)
        while rig.stress, !Task.isCancelled {
            let t = now; rig.seed += 1
            rig.events = [Ev(kind: .complete, t0: t, dur: rig.tn.completeSeconds, seed: rig.seed, pts: pts, to: Draw.target(snapNow)),
                          Ev(kind: .smaller, t0: t, dur: rig.tn.smallerSeconds, seed: rig.seed + 1000, pts: pts, to: .zero)]
            try? await Task.sleep(for: .seconds(rig.tn.completeSeconds))
        }
        rig.events = []
    }
}

private func after(_ s: Double, _ f: @escaping @MainActor () -> Void) {
    DispatchQueue.main.asyncAfter(deadline: .now() + s) { MainActor.assumeIsolated(f) }
}

@MainActor enum Haptics {
    // shortcut: UIKit 생성기로 sensoryFeedback과 같은 시스템 패턴을 낸다. 본 구현에서는 #526 권장대로 sensoryFeedback으로 바꾼다
    static func play(_ name: String) {
        switch name {
        case "success": UINotificationFeedbackGenerator().notificationOccurred(.success)
        case "doubleTap": // 웹 시안의 [16,70,16]
            let g = UIImpactFeedbackGenerator(style: .medium); g.impactOccurred()
            after(0.086) { g.impactOccurred() }
        case "light": UIImpactFeedbackGenerator(style: .light).impactOccurred()
        default: break
        }
    }
}

private extension View {
    func measure(_ set: @escaping @MainActor (CGRect) -> Void) -> some View {
        background(GeometryReader { g in
            Color.clear.onAppear { set(g.frame(in: .named("ph"))) }.onChange(of: g.frame(in: .named("ph"))) { _, v in set(v) }
        })
    }
}

// MARK: - 조절 시트

private struct TuningSheet: View {
    @Bindable var rig: Rig
    let rm: Bool
    @State private var copied = false

    var body: some View {
        NavigationStack {
            Form {
                Section("완료") {
                    slider("연출 길이", $rig.tn.completeSeconds, 0.5...2.5, "%.2f초")
                    slider("병에 들어가는 시점", $rig.tn.arriveAt, 0.5...1, "%.2f")
                    slider("`하나 끝났어요.`까지", $rig.tn.doneTextDelay, 0...1, "%.2f초")
                    picker("햅틱", $rig.tn.hapticComplete, [("success", "성공(시스템)"), ("doubleTap", "짧게 두 번"), ("none", "없음")])
                }
                Section("더 작게") {
                    slider("흩어지는 길이", $rig.tn.smallerSeconds, 0.3...1.5, "%.2f초")
                    picker("햅틱", $rig.tn.hapticSmaller, [("light", "가볍게 한 번"), ("none", "없음")])
                }
                Section("AI 대기") {
                    slider("대기 시간(시안용)", $rig.tn.waitSeconds, 0.5...5, "%.1f초")
                    slider("헤매는 빠르기", $rig.tn.waitSpeed, 0.3...2, "×%.2f")
                    picker("다음 행동 도착 햅틱", $rig.tn.hapticArrive, [("light", "가볍게 한 번"), ("none", "없음")])
                    Toggle("AI 대기 붙잡기", isOn: $rig.holdWait)
                }
                Section("반딧불이·입자") {
                    slider("글 페이드", $rig.tn.textFadeSeconds, 0...0.6, "%.2f초")
                    slider("맴도는 폭", $rig.tn.roamAmount, 0...2, "×%.2f")
                    slider("반짝임 빠르기", $rig.tn.flickerSpeed, 0.3...2, "×%.2f")
                    slider("빛 반지름", $rig.tn.glowRadius, 8...40, "%.0fpt")
                    slider("입자 간격", $rig.tn.sampleStep, 1...6, "%.0fpt")
                    Stepper("글자 입자 상한 \(rig.tn.maxParticles)", value: $rig.tn.maxParticles, in: 60...1500, step: 60)
                    Stepper("병 반딧불이 상한 \(rig.tn.jarCap)", value: $rig.tn.jarCap, in: 4...120, step: 4)
                    Stepper("병 속 기록 \(rig.births.count)개", onIncrement: { rig.births.append(-.infinity) },
                            onDecrement: { if !rig.births.isEmpty { rig.births.removeLast() } })
                }
                Section("측정·접근성") {
                    Toggle("부하 시험(상한까지 채우고 세 순간 동시)", isOn: $rig.stress)
                    Toggle("모션 줄이기 흉내", isOn: $rig.forceRM)
                    Toggle("프레임 표시", isOn: $rig.showHUD)
                    Text(rm ? "지금 모션 줄이기 상태입니다." : "지금 모션 줄이기가 꺼져 있습니다.").font(.footnote)
                    Button("측정값 지우기") { Perf.shared.reset() }
                }
                Section {
                    Button(copied ? "복사했습니다" : "현재 값 복사(#530에 붙여 넣기)") { copy() }
                    Button("기본값으로") { rig.tn = Tuning() }
                    Button("처음부터") {
                        let tn = rig.tn; rig.queue = Array(actions.indices); rig.births = Array(repeating: -.infinity, count: 12)
                        rig.events = []; rig.small = nil; rig.held = false; rig.mode = .action; rig.status = nil; rig.tn = tn
                    }
                }
            }
            .navigationTitle("시안 조절").navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.medium, .large])
    }

    private func slider(_ title: String, _ v: Binding<Double>, _ r: ClosedRange<Double>, _ fmt: String) -> some View {
        VStack(alignment: .leading) {
            Text("\(title) \(String(format: fmt, v.wrappedValue))")
            Slider(value: v, in: r).accessibilityLabel(title)
        }
    }
    private func picker(_ title: String, _ v: Binding<String>, _ opts: [(String, String)]) -> some View {
        Picker(title, selection: v) { ForEach(opts, id: \.0) { Text($0.1).tag($0.0) } }
    }
    private func copy() {
        let enc = JSONEncoder(); enc.outputFormatting = [.prettyPrinted, .sortedKeys]
        let body = (try? String(data: enc.encode(rig.tn), encoding: .utf8)) ?? ""
        UIPasteboard.general.string = "iOS \(UIDevice.current.systemVersion), \(UIDevice.current.model), 글꼴 \(FireflyPrototypeView.fontName)\n\(Perf.shared.summary)\n\(body)"
        copied = true
    }
}
#endif
