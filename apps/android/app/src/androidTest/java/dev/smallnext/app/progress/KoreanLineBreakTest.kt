package dev.smallnext.app.progress

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 앱의 글꼴 역할은 한국어를 글자 중간이 아니라 띄어쓰기에서 끊는다. 어절 단위 줄바꿈은 API 33부터 된다. */
@RunWith(AndroidJUnit4::class)
class KoreanLineBreakTest {
    @get:Rule
    val compose = createComposeRule()

    // 리뉴얼 뒤 평가에서 글자 중간에서 끊겼던 행동 글이다("지 / 금", "한 가 / 지를").
    private val sentence = "연 자료에서 지금 할 한 가지를 고르기"

    @Test
    fun everyTextStyleBreaksKoreanAtSpaces() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        val layouts = mutableMapOf<String, TextLayoutResult>()
        var styleCount = 0
        compose.setContent {
            SmallnextTheme {
                val type = MaterialTheme.typography
                val styles = mapOf(
                    "action" to FireflyType.action,
                    "actionQuiet" to FireflyType.actionQuiet,
                    "completion" to FireflyType.completion,
                    "sheetTitle" to FireflyType.sheetTitle,
                    "question" to FireflyType.question,
                    "fieldLabel" to FireflyType.fieldLabel,
                    "itemValue" to FireflyType.itemValue,
                    "titleLarge" to type.titleLarge,
                    "titleMedium" to type.titleMedium,
                    "bodyLarge" to type.bodyLarge,
                    "bodyMedium" to type.bodyMedium,
                    "bodySmall" to type.bodySmall,
                    "labelLarge" to type.labelLarge,
                )
                styleCount = styles.size
                Column {
                    for ((name, style) in styles) {
                        // 글자 크기에 맞춰 여러 줄이 되도록 폭을 좁힌다.
                        Text(sentence, Modifier.width((style.fontSize.value * 5).dp), style = style, onTextLayout = { layouts[name] = it })
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue(styleCount > 0)
        assertEquals(styleCount, layouts.size)
        for ((name, layout) in layouts) {
            assertTrue("$name: 여러 줄이어야 한다", layout.lineCount > 1)
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                assertEquals("$name ${line + 1}번째 줄이 '${sentence.substring(layout.getLineStart(line), end)}'에서 끝난다", ' ', sentence[end - 1])
            }
        }
    }
}
