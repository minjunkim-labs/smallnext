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
    /// 병 윤곽선이다.
    static let jarLine = Color(rgb: 0xDCF0C8, opacity: 0.62)
    /// 뚜껑이 쓰는 불투명한 병 선 색이다. 투명도는 그리는 자리에서 정한다.
    static let jarGlass = Color(rgb: 0xDCF0C8)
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
    /// 완료 문구가 나오기 시작하는 진행이다. 이때 불티의 투명도는 0.3보다 낮다(병으로 가는 한 마리 제외).
    static let completeText = 0.5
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
    /// 본문 안에서 묻는 질문(`더 작게`)이다. 화면 제목인 질문은 `screenTitle`이다.
    case question
    /// 입력란 이름과 시트의 구역 이름이다. 늘 보조 글자 색이다.
    case fieldLabel
    /// 설명·힌트·메타 줄의 이름과 값이다. 값(`metaValue`)만 굵다.
    case secondary, metaValue
    /// 동의 시트에서 보내는 것의 첫 줄과 `AI와 내 정보`의 상태 문장이다.
    case itemValue

    fileprivate var base: (size: CGFloat, style: Font.TextStyle)? {
        switch self {
        case .action: (32, .largeTitle)
        case .actionQuiet: (28, .title)
        case .completion: (26, .title)
        case .screenTitle: (28, .title)
        case .sheetTitle: (24, .title2)
        case .question: (18, .headline)
        case .fieldLabel: (14, .subheadline)
        case .itemValue: (16, .callout)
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
        case .itemValue: content.font(.system(size: size, weight: .semibold))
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

    /// 비어 있는 입력란에 예시를 보인다. 입력란의 글꼴·초점·이름을 정한 다음, 테두리 전에 붙인다.
    func fireflyExample(_ example: String, isEmpty: Bool) -> some View {
        modifier(FireflyExample(example: example, isEmpty: isEmpty))
    }

    /// 입력란이다. 선 색 테두리는 시트 위나 화면 아래쪽에서 3:1을 넘는다(DESIGN Colors). 입력하는 동안에는 반딧불이 색 2 두께 윤곽이 된다.
    func fireflyField() -> some View { modifier(FireflyField()) }
}

/// 위아래 여백은 글자 크기를 따라 커진다. 한 줄짜리 입력란(`기한`, `쓸 수 있는 시간(분)`)도 큰 글자가 테두리에 붙지 않는다.
/// 본문보다 천천히 커지는 `largeTitle`을 기준으로 삼아 입력란이 지나치게 높아지지 않게 한다.
private struct FireflyField: ViewModifier {
    @ScaledMetric(relativeTo: .largeTitle) private var verticalPadding: CGFloat = FireflySpacing.command

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, FireflySpacing.command)
            .padding(.vertical, verticalPadding)
            .frame(minHeight: FireflySpacing.touchMin)
            // 최소 높이만 정한 틀은 세로로 눌릴 수 있어, 큰 글자가 테두리에 붙지 않게 내용 높이를 지킨다.
            .fixedSize(horizontal: false, vertical: true)
            .backgroundPreferenceValue(FireflyFieldFocused.self) { focused in
                RoundedRectangle(cornerRadius: FireflyRadius.button)
                    .strokeBorder(focused ? FireflyColor.firefly : FireflyColor.line, lineWidth: focused ? 2 : 1)
            }
    }
}

/// `fireflyExample`을 붙인 입력란이 초점을 받았는지다. 테두리를 그리는 `fireflyField`에 알린다.
private struct FireflyFieldFocused: PreferenceKey {
    static let defaultValue = false
    static func reduce(value: inout Bool, nextValue: () -> Bool) { value = value || nextValue() }
}

/// 글 앞이나 버튼 안에 두는 장식 아이콘이다. 뜻은 옆 글자가 전하므로 스크린리더가 건너뛴다. 글자 크기를 따라 커진다.
struct FireflyIcon: View {
    let name: String
    let color: Color
    @ScaledMetric private var width: CGFloat

    init(name: String, color: Color = FireflyColor.inkSecondary, size: CGFloat = 20) {
        self.name = name
        self.color = color
        _width = ScaledMetric(wrappedValue: size, relativeTo: .subheadline)
    }

    var body: some View {
        Image(systemName: name)
            .foregroundStyle(color)
            .frame(width: width)
            .accessibilityHidden(true)
    }
}

/// 한글 낱말 가운데에서 줄을 바꾸지 않는 글이다(DESIGN `keep-all`). SwiftUI의 `Text`에는 한글 줄바꿈 설정이 없다.
/// 보이는 글에만 표시 없는 문자를 넣으므로 스크린리더와 테스트는 `spoken`(없으면 원래 글)을 읽는다.
func koreanText(_ text: String, spoken: String? = nil) -> Text {
    KoreanWords.text(text).accessibilityLabel(Text(verbatim: spoken ?? text))
}

/// 줄 길이를 고르게 나눈 행동 글이다(Android `LineBreak.Heading`과 같은 뜻). 글꼴은 밖에서 정한다.
struct BalancedText: View {
    let text: String

    var body: some View {
        BalancedTextLayout {
            koreanText(text).accessibilityAddTraits(.isHeader)
            // 낱말마다 줄을 바꾼 글이다. 그리지 않고, 가장 긴 낱말의 폭을 재는 데만 쓴다.
            KoreanWords.text(text.split { $0.isWhitespace && $0 != "\u{00A0}" }.joined(separator: "\n")).hidden()
        }
    }
}

/// 첫째 뷰(글)를 줄 수가 늘지 않는 가장 좁은 폭에 왼쪽부터 놓는다. SwiftUI의 `Text`에는 줄 길이를 맞추는 설정이 없다.
/// 둘째 뷰의 폭(가장 긴 낱말)보다 좁히지 않아 낱말이 가운데에서 갈라지지 않는다.
struct BalancedTextLayout: Layout {
    /// 받은 폭과 그 폭에서 고른 글의 폭이다. 글이나 글꼴이 바뀌면 새로 만든다.
    struct Cache {
        var full: CGFloat?
        var width: CGFloat = 0
    }

    /// 폭 `full`에서 잰 높이를 지키는 가장 좁은 폭이다(1pt 단위). 한 줄이면 `full` 그대로다.
    /// 절반보다 좁은 폭에서 줄 수가 같으면 두 줄씩 합쳐 `full`에 더 적은 줄로 들어가므로 절반부터 찾는다.
    static func balancedWidth(_ full: CGFloat, longestWord: CGFloat, height: (CGFloat) -> CGFloat) -> CGFloat {
        let limit = height(full) + 0.5
        guard height(.infinity) + 1 < limit else { return full }
        var narrow = max(full / 2, longestWord), wide = full
        while wide - narrow > 1 {
            let middle = (narrow + wide) / 2
            if height(middle) > limit { narrow = middle } else { wide = middle }
        }
        return wide
    }

    func makeCache(subviews: Subviews) -> Cache { Cache() }

    private func textProposal(_ proposal: ProposedViewSize, _ subviews: Subviews, _ cache: inout Cache) -> ProposedViewSize {
        guard let full = proposal.width, full.isFinite, full > 0 else { return ProposedViewSize(width: proposal.width, height: nil) }
        if cache.full != full {
            cache.full = full
            cache.width = Self.balancedWidth(full, longestWord: subviews[1].sizeThatFits(.unspecified).width) {
                subviews[0].sizeThatFits(ProposedViewSize(width: $0, height: nil)).height
            }
        }
        return ProposedViewSize(width: cache.width, height: nil)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout Cache) -> CGSize {
        subviews[0].sizeThatFits(textProposal(proposal, subviews, &cache))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout Cache) {
        subviews[0].place(at: bounds.origin, proposal: textProposal(proposal, subviews, &cache))
        subviews[1].place(at: bounds.origin, proposal: .zero)
    }
}

enum KoreanWords {
    /// 화면에 그릴 글이다. 기기 언어가 한국어면 `.body` 같은 글자 스타일의 `Text`는 구 단위 줄바꿈을 쓰고, 이때 U+2060을 넣은 낱말도 가운데에서 갈라진다.
    /// 조판 언어만 영어로 고정해 띄어쓰기와 U+2060을 따르게 한다. 글꼴과 줄 높이는 그대로다.
    static func text(_ text: String) -> Text {
        Text(verbatim: joined(text)).typesettingLanguage(.init(languageCode: .english))
    }

    /// 한글이 낀 글자·숫자 사이에 단어 결합자(U+2060)를 넣는다. 닫는 따옴표·괄호 뒤의 조사도 앞말에 붙인다. 띄어쓰기와 다른 문장부호의 줄바꿈 자리는 그대로다.
    static func joined(_ text: String) -> String {
        var result = ""
        var previous: Character?
        for character in text {
            if let previous, isWord(character), isWord(previous) && (isHangul(previous) || isHangul(character)) || "’”)」".contains(previous) && isHangul(character) {
                result.append("\u{2060}")
            }
            result.append(character)
            previous = character
        }
        return result
    }

    private static func isWord(_ character: Character) -> Bool { character.isLetter || character.isNumber }

    private static func isHangul(_ character: Character) -> Bool {
        character.unicodeScalars.first.map { (0xAC00...0xD7A3).contains($0.value) || (0x1100...0x11FF).contains($0.value) || (0x3130...0x318F).contains($0.value) } ?? false
    }
}

/// 입력란의 예시다. 제목이나 이름을 되풀이하지 않고 `예: …`로 쓴다(DESIGN 입력란).
/// `TextField`의 `prompt:`는 한 줄 높이에서 잘리므로 접힌 글을 따로 그려 입력란을 그만큼 키운다. 스크린리더는 `fireflyPrompt`로 준 예시를 읽는다.
private struct FireflyExample: ViewModifier {
    let example: String
    let isEmpty: Bool
    @FocusState private var focused: Bool

    func body(content: Content) -> some View {
        ZStack(alignment: .topLeading) {
            content.focused($focused)
            if isEmpty {
                koreanText(example)
                    .foregroundStyle(FireflyColor.inkSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
        }
        // 예시가 여러 줄이면 입력란보다 높다. 예시 아래쪽을 눌러도 입력을 시작한다.
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .contentShape(Rectangle())
        .onTapGesture { focused = true }
        .preference(key: FireflyFieldFocused.self, value: focused)
    }
}

/// `TextField`의 `prompt:`다. 보이는 예시는 `fireflyExample`이 그리므로 투명하다.
func fireflyPrompt(_ text: String) -> Text {
    Text(verbatim: text).foregroundStyle(.clear)
}

/// 주·윤곽·삭제 버튼이다. 높이를 라벨 안에 두어 보이는 크기와 터치 영역이 같다.
struct FireflyButtonStyle: ButtonStyle {
    enum Kind { case primary, outline, destructive }
    let kind: Kind
    var height = FireflySpacing.touchMin
    var horizontalPadding = FireflySpacing.content
    /// 줄이 준 높이를 채운다. 나란한 버튼 하나가 두 줄이 돼도 높이가 같다.
    var fillsHeight = false
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.fireflyEffectRunning) private var effectRunning

    /// 연출 중에는 버튼 묶음이 통째로 흐려지므로 평소 모양을 유지한다.
    private var looksEnabled: Bool { isEnabled || effectRunning }

    func makeBody(configuration: Configuration) -> some View {
        let shape = RoundedRectangle(cornerRadius: FireflyRadius.button)
        configuration.label
            .font(.headline)
            .multilineTextAlignment(.center)
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, FireflySpacing.compact)
            .frame(maxWidth: .infinity, minHeight: height, maxHeight: fillsHeight ? .infinity : nil)
            .foregroundStyle(labelColor)
            .background(kind == .primary ? (looksEnabled ? FireflyColor.firefly : FireflyColor.chip) : .clear, in: shape)
            .overlay { if kind != .primary { shape.strokeBorder(FireflyColor.line, lineWidth: 1) } }
            .contentShape(shape)
            .opacity(configuration.isPressed ? 0.7 : 1)
    }

    /// 쓸 수 없는 버튼은 흐리지 않고 보조 글자로 읽히게 둔다. 주 버튼은 바탕이 칩 색이 되고 나머지는 테두리가 그대로다(DESIGN Buttons).
    private var labelColor: Color {
        guard looksEnabled else { return FireflyColor.inkSecondary }
        return switch kind {
        case .primary: FireflyColor.onFirefly
        case .outline: FireflyColor.ink
        case .destructive: FireflyColor.danger
        }
    }
}

private struct FireflyEffectRunningKey: EnvironmentKey {
    static let defaultValue = false
}

extension EnvironmentValues {
    var fireflyEffectRunning: Bool {
        get { self[FireflyEffectRunningKey.self] }
        set { self[FireflyEffectRunningKey.self] = newValue }
    }
}

extension View {
    /// 완료·더 작게 연출이 도는 동안 명령 묶음을 누를 수 없게 하고 투명도 0.4로 보인다(DESIGN).
    func fireflyPaused(_ running: Bool) -> some View {
        disabled(running)
            .environment(\.fireflyEffectRunning, running)
            .opacity(running ? 0.4 : 1)
    }
}

/// 머리줄과 문장 속 링크 같은 글자 버튼이다. 글자 크기와 관계없이 터치 영역이 48pt 이상이다.
/// 조용한 버튼(`목표`, `정보 더하기`, `되돌리기`, `설명·메모`)은 본문색이다. 행동 글 근처는 그러데이션이 밝아 선 색 테두리를 두지 않는다.
struct FireflyTextButtonStyle: ButtonStyle {
    var color = FireflyColor.firefly
    /// 터치 영역보다 짧은 글자가 놓일 쪽이다. 화면 가장자리의 버튼은 글자를 본문 가장자리에 맞춘다.
    var alignment = Alignment.center
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(color)
            .frame(minWidth: FireflySpacing.touchMin, minHeight: FireflySpacing.touchMin, alignment: alignment)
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
    /// 왼쪽 가장자리의 `목표`·`닫기`와 오른쪽 가장자리의 글자 버튼이다.
    static var fireflyLeading: FireflyTextButtonStyle { FireflyTextButtonStyle(color: FireflyColor.ink, alignment: .leading) }
    static var fireflyTrailing: FireflyTextButtonStyle { FireflyTextButtonStyle(alignment: .trailing) }
    /// 오른쪽 가장자리의 아이콘 버튼(`문구 수정`)이다.
    static var fireflyQuietTrailing: FireflyTextButtonStyle { FireflyTextButtonStyle(color: FireflyColor.ink, alignment: .trailing) }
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
