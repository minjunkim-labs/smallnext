package dev.smallnext.app.progress

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry

/**
 * 화면을 그리기 전에 액티비티의 글꼴 배율을 바꾼다. 시트와 대화상자는 별도 창이라 `LocalDensity`를 바꿔도 닿지 않고 액티비티의 설정을 읽는다.
 * 다음 테스트가 같은 리소스를 쓸 수 있어 끝나면 되돌린다.
 */
@Suppress("DEPRECATION")
internal fun ComponentActivity.setFontScale(scale: Float) = InstrumentationRegistry.getInstrumentation().runOnMainSync {
    resources.updateConfiguration(Configuration(resources.configuration).apply { fontScale = scale }, resources.displayMetrics)
}
