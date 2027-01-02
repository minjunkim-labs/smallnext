import SwiftUI

/// 앱에 든 오픈소스의 고지다. 원문은 `Resources/ThirdPartyNotices.txt`에 있다. 빈 줄로 나눈 덩어리이고 `# `로 시작하면 이름이다.
enum OpenSourceNotices {
    struct Block: Equatable {
        let text: String
        let isHeading: Bool
    }

    static func blocks(bundle: Bundle = .main) -> [Block] {
        guard let url = bundle.url(forResource: "ThirdPartyNotices", withExtension: "txt"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return text.trimmingCharacters(in: .whitespacesAndNewlines).components(separatedBy: "\n\n").map { block in
            block.hasPrefix("# ") ? Block(text: String(block.dropFirst(2)), isHeading: true) : Block(text: block, isHeading: false)
        }
    }
}

/// `AI와 내 정보`에서 여는 `오픈소스 라이선스` 화면의 내용이다. 제목은 시트의 머리줄이 보인다.
struct OpenSourceNoticesSection: View {
    private let blocks = OpenSourceNotices.blocks()

    var body: some View {
        LazyVStack(alignment: .leading, spacing: FireflySpacing.content) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { _, block in
                if block.isHeading {
                    koreanText(block.text)
                        .font(.headline)
                        .padding(.top, FireflySpacing.command)
                        .accessibilityAddTraits(.isHeader)
                } else {
                    koreanText(block.text)
                        .fireflyFont(.secondary)
                        .foregroundStyle(FireflyColor.inkSecondary)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
