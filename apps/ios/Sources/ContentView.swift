import SwiftUI

/// 저장소를 여는 동안과 열지 못했을 때의 화면이다. Android 저장 실패 화면처럼 밤 바탕에 글 한 줄만 둔다.
/// 앱 이름 글자와 아이콘은 넣지 않는다(DESIGN 브랜드 자산).
struct ContentView: View {
    var storageFailed = false

    var body: some View {
        koreanText(storageFailed
             ? "저장 공간을 열 수 없어요. 앱을 다시 실행해 주세요."
             : "작은 다음 행동을 준비하고 있어요.")
            .font(.body)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .padding(32)
            .background(FireflyColor.night)
            .fireflyNight()
    }
}

#Preview {
    ContentView(storageFailed: true)
}
