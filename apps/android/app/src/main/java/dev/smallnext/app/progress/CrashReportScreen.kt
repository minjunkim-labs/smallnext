package dev.smallnext.app.progress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.smallnext.app.CrashReports
import dev.smallnext.app.R

/** 크래시 보고 플래그가 꺼져 있거나 설정이 없으면 null이다. 그때는 설정을 보이지 않는다. */
internal val LocalCrashReports = staticCompositionLocalOf<CrashReports?> { null }

/** 지난번에 앱이 꺼졌고 아직 고르지 않았을 때만 묻는다(iOS `crashReportPrompt`). 뒤로 가기와 바깥 누르기는 보내지 않고 다음 실행에서 다시 묻는다. */
@Composable
internal fun CrashReportPrompt(reports: CrashReports) {
    if (!reports.asking) return
    SmallnextTheme {
        AlertDialog(
            onDismissRequest = reports::postpone,
            title = { Text(stringResource(R.string.crash_report_title)) },
            // 큰 글꼴에서 메시지가 잘리지 않게 스크롤한다.
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(stringResource(R.string.crash_report_message)) } },
            confirmButton = {
                TextButton({ reports.answer(true) }, Modifier.heightIn(min = FireflySpacing.touchMin)) { Text(stringResource(R.string.crash_report_send)) }
            },
            dismissButton = {
                TextButton({ reports.answer(false) }, Modifier.heightIn(min = FireflySpacing.touchMin)) { Text(stringResource(R.string.crash_report_decline)) }
            },
        )
    }
}

/** `AI와 내 정보`에서 오류 기록 보내기를 켜고 끈다(iOS `CrashReportSetting`). 버튼은 그대로 있고 상태 문장을 다시 읽는다. */
@Composable
internal fun CrashReportSetting(enabled: Boolean) {
    val reports = LocalCrashReports.current ?: return
    var failed by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.commandGap)) {
        Text(
            stringResource(if (reports.allowed) R.string.crash_report_on else R.string.crash_report_off),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge,
        )
        CommandButton(
            if (reports.allowed) R.string.crash_report_turn_off else R.string.crash_report_turn_on,
            enabled = enabled,
            prominent = false,
            clickLabel = stringResource(R.string.crash_report_hint),
        ) { failed = !reports.set(!reports.allowed) }
        if (failed) {
            Text(
                stringResource(R.string.storage_failed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}
