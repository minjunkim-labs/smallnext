package dev.smallnext.app.progress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.smallnext.app.R

/**
 * `AI와 내 정보`에서 여는 `오픈소스 라이선스` 화면의 내용이다(iOS `OpenSourceNoticesSection`). 제목은 시트의 머리줄이 보인다.
 * 원문은 `res/raw/third_party_notices.txt`에 있다. 빈 줄로 나눈 덩어리이고 `# `로 시작하면 이름이다.
 */
@Composable
internal fun OpenSourceNoticesSection() {
    val resources = LocalResources.current
    val blocks = remember(resources) {
        resources.openRawResource(R.raw.third_party_notices).bufferedReader().use { it.readText() }.trim().split("\n\n")
    }
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        for (block in blocks) {
            if (block.startsWith("# ")) {
                Text(
                    block.removePrefix("# "),
                    Modifier.padding(top = FireflySpacing.commandGap).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
            } else {
                Text(block, style = MaterialTheme.typography.bodyMedium, color = FireflyColors.inkSecondary)
            }
        }
    }
}
