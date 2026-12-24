import SwiftUI

/// 반딧불이 병(늘 밤)의 디자인 토큰이다. 값은 `docs/DESIGN.md` frontmatter와 같다. 화면은 이 이름만 쓴다.
/// 값을 바꾸면 DESIGN의 값과 대비 계산도 같이 고친다.
enum FireflyColor {
    static let night = Color(rgb: 0x0B130F)
    static let nightGlow = Color(rgb: 0x14241A)
    static let nightDeep = Color(rgb: 0x060A08)
    static let ink = Color(rgb: 0xEEF1E2)
    static let inkSecondary = Color(rgb: 0xA9B3A0)
    static let firefly = Color(rgb: 0xD9F26B)
    static let fireflyCore = Color(rgb: 0xFAFFD2)
    static let onFirefly = Color(rgb: 0x0B130F)
    static let line = Color(rgb: 0x5D6B5C)
    static let jarLine = Color(rgb: 0xDCF0C8, opacity: 0.5)
    static let chip = Color(rgb: 0x1E2A22)
    static let sheet = Color(rgb: 0x131D17)
    static let danger = Color(rgb: 0xFFAA9C)
}

enum FireflyRadius {
    static let chip: CGFloat = 8
    static let button: CGFloat = 14
    static let sheet: CGFloat = 22
}

enum FireflySpacing {
    static let compact: CGFloat = 8
    static let command: CGFloat = 12
    static let content: CGFloat = 16
    static let section: CGFloat = 24
    static let screenX: CGFloat = 24
    /// 리뉴얼한 화면의 버튼과 터치 영역 최소 높이다.
    static let touchMin: CGFloat = 48
    /// 하단 고정 막대 버튼 높이다.
    static let barButton: CGFloat = 52
    static let contentMaxWidth: CGFloat = 560
}

/// 반딧불이 모션 값이다(#530의 '기본'). 시간은 초, 비율은 0~1이다.
enum FireflyMotion {
    static let screenFade = 0.18
    static let complete = 1.3
    static let completeArrive = 0.82
    static let textFade = 0.18
    static let smaller = 0.7
    static let emptyJarFade = 0.6
    static let waitSpeed = 1.0
    static let roamAmount = 1.0
    static let flickerSpeed = 1.0
    static let glowRadius: CGFloat = 22
    static let sampleStep: CGFloat = 3
    static let maxParticles = 420
    static let jarCap = 24
    /// 상한 뒤 완료에 병 안의 무리가 한 번 함께 반짝이는 시간이다(Android와 같음).
    static let sparkle = 0.6
    /// 모션 줄이기에서 `하나 끝났어요.`를 보이는 시간이다(DESIGN '약 1초 뒤 다음 행동').
    static let reducedCompletion = 1.0
}

/// 화면 교체 전환 값이다.
enum Motion {
    static let nextCard = FireflyMotion.screenFade
}

/// 글꼴 역할이다. 글꼴 파일은 번들하지 않고 시스템 고딕만 쓴다(명조 없음).
/// 굵은 역할은 DESIGN의 크기를 기준으로 사용자의 글꼴 크기 설정에 맞춰 늘어난다.
enum FireflyType {
    case action, actionQuiet, completion, screenTitle, sheetTitle
    /// 입력란 이름과 시트의 구역 이름이다. 늘 보조 글자 색이다.
    case fieldLabel
    /// 설명·힌트·메타 줄의 이름과 값이다. 값(`metaValue`)만 굵다.
    case secondary, metaValue

    fileprivate var base: (size: CGFloat, style: Font.TextStyle)? {
        switch self {
        case .action: (32, .largeTitle)
        case .actionQuiet: (28, .title)
        case .completion: (26, .title)
        case .screenTitle: (28, .title)
        case .sheetTitle: (24, .title2)
        case .fieldLabel: (14, .subheadline)
        case .secondary, .metaValue: nil
        }
    }
}

private struct FireflyFont: ViewModifier {
    let type: FireflyType
    @ScaledMetric private var size: CGFloat

    init(_ type: FireflyType) {
        self.type = type
        let base = type.base ?? (17, .body)
        _size = ScaledMetric(wrappedValue: base.size, relativeTo: base.style)
    }

    func body(content: Content) -> some View {
        switch type {
        case .secondary: content.font(.subheadline)
        case .metaValue: content.font(.subheadline.weight(.semibold))
        case .fieldLabel: content.font(.system(size: size, weight: .semibold)).foregroundStyle(FireflyColor.inkSecondary)
        default: content.font(.system(size: size, weight: .bold))
        }
    }
}

extension View {
    func fireflyFont(_ type: FireflyType) -> some View { modifier(FireflyFont(type)) }

    /// 늘 밤 장면이다. 기기 설정과 관계없이 어두운 구성표를 고정해 상태 막대 글자도 밝게 둔다.
    func fireflyNight() -> some View {
        preferredColorScheme(.dark)
            .foregroundStyle(FireflyColor.ink)
            .tint(FireflyColor.firefly)
    }

    /// 하단 시트의 바탕과 모서리다.
    func fireflySheet() -> some View {
        presentationBackground(FireflyColor.sheet)
            .presentationCornerRadius(FireflyRadius.sheet)
            .fireflyNight()
    }

    /// 칩 색 바탕이다. 높이가 48pt 이상이라 누르는 칩의 터치 영역이 된다.
    func fireflyChip() -> some View {
        padding(.horizontal, FireflySpacing.command)
            .padding(.vertical, FireflySpacing.compact)
            .frame(minHeight: FireflySpacing.touchMin)
            .foregroundStyle(FireflyColor.ink)
            .background(FireflyColor.chip, in: RoundedRectangle(cornerRadius: FireflyRadius.chip))
            .contentShape(RoundedRectangle(cornerRadius: FireflyRadius.chip))
    }

    /// 입력란이다. 선 색 테두리는 시트 위나 화면 아래쪽에서 3:1을 넘는다(DESIGN Colors).
    func fireflyField() -> some View {
        padding(FireflySpacing.command)
            .frame(minHeight: FireflySpacing.touchMin)
            .background {
                RoundedRectangle(cornerRadius: FireflyRadius.button)
                    .strokeBorder(FireflyColor.line, lineWidth: 1)
            }
    }
}

/// 글 앞이나 버튼 안에 두는 장식 아이콘이다. 뜻은 옆 글자가 전하므로 스크린리더가 건너뛴다. 글자 크기를 따라 커진다.
struct FireflyIcon: View {
    let name: String
    var color = FireflyColor.inkSecondary
    @ScaledMetric(relativeTo: .subheadline) private var width: CGFloat = 20

    var body: some View {
        Image(systemName: name)
            .foregroundStyle(color)
            .frame(width: width)
            .accessibilityHidden(true)
    }
}

/// 입력란의 예시(`TextField`의 `prompt:`)이다. 제목이나 이름을 되풀이하지 않고 `예: …`로 쓴다(DESIGN 입력란). 시스템 기본 placeholder 색은 밤 바탕 대비가 2.4:1이라 보조 글자 색(8.7:1)을 쓴다.
func fireflyPrompt(_ text: String) -> Text {
    Text(text).foregroundStyle(FireflyColor.inkSecondary)
}

/// 주·윤곽·삭제 버튼이다. 높이를 라벨 안에 두어 보이는 크기와 터치 영역이 같다.
struct FireflyButtonStyle: ButtonStyle {
    enum Kind { case primary, outline, destructive }
    let kind: Kind
    var height = FireflySpacing.touchMin
    var horizontalPadding = FireflySpacing.content
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        let shape = RoundedRectangle(cornerRadius: FireflyRadius.button)
        configuration.label
            .font(.headline)
            .multilineTextAlignment(.center)
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, FireflySpacing.compact)
            .frame(maxWidth: .infinity, minHeight: height)
            .foregroundStyle(kind == .primary ? FireflyColor.onFirefly
                             : kind == .destructive ? FireflyColor.danger : FireflyColor.ink)
            .background(kind == .primary ? FireflyColor.firefly : .clear, in: shape)
            .overlay { if kind != .primary { shape.strokeBorder(FireflyColor.line, lineWidth: 1) } }
            .contentShape(shape)
            // 연출 중이거나 쓸 수 없는 버튼은 DESIGN대로 투명도 0.4로 둔다.
            .opacity(isEnabled ? (configuration.isPressed ? 0.7 : 1) : 0.4)
    }
}

/// 머리줄과 문장 속 링크 같은 글자 버튼이다. 글자 크기와 관계없이 터치 영역이 48pt 이상이다.
/// 조용한 버튼(`목표`, `정보 더하기`, `되돌리기`, `설명·메모`)은 본문색이다. 행동 글 근처는 그러데이션이 밝아 선 색 테두리를 두지 않는다.
struct FireflyTextButtonStyle: ButtonStyle {
    var color = FireflyColor.firefly
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(color)
            .frame(minWidth: FireflySpacing.touchMin, minHeight: FireflySpacing.touchMin)
            .contentShape(Rectangle())
            .opacity(isEnabled ? (configuration.isPressed ? 0.7 : 1) : 0.4)
    }
}

/// 예시 칩이다. 자료 링크도 같은 바탕을 쓴다.
struct FireflyChipButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.subheadline)
            .fireflyChip()
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}

extension ButtonStyle where Self == FireflyChipButtonStyle {
    static var fireflyChip: FireflyChipButtonStyle { FireflyChipButtonStyle() }
}

extension ButtonStyle where Self == FireflyButtonStyle {
    static var fireflyPrimary: FireflyButtonStyle { FireflyButtonStyle(kind: .primary) }
    static var fireflyOutline: FireflyButtonStyle { FireflyButtonStyle(kind: .outline) }
    static var fireflyDestructive: FireflyButtonStyle { FireflyButtonStyle(kind: .destructive) }
}

extension ButtonStyle where Self == FireflyTextButtonStyle {
    static var fireflyText: FireflyTextButtonStyle { FireflyTextButtonStyle() }
    static var fireflyQuiet: FireflyTextButtonStyle { FireflyTextButtonStyle(color: FireflyColor.ink) }
}

private extension Color {
    init(rgb: UInt32, opacity: Double = 1) {
        self.init(.sRGB,
                  red: Double((rgb >> 16) & 0xFF) / 255,
                  green: Double((rgb >> 8) & 0xFF) / 255,
                  blue: Double(rgb & 0xFF) / 255,
                  opacity: opacity)
    }
}
