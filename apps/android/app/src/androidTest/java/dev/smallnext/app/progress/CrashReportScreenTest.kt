package dev.smallnext.app.progress

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.smallnext.app.CrashReportStore
import dev.smallnext.app.CrashReporter
import dev.smallnext.app.CrashReports
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 앱이 꺼진 뒤 묻는 창과 `AI와 내 정보`의 설정이다. SDK 대신 가짜를 쓴다. 문구는 iOS `CrashReporting`과 같다. */
@RunWith(AndroidJUnit4::class)
class CrashReportScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var stored: Boolean? = null

    private fun launch(crashed: Boolean) = CrashReports(
        object : CrashReportStore {
            override fun read() = stored
            override fun write(allowed: Boolean): Boolean {
                stored = allowed
                return true
            }
        },
    ) {
        object : CrashReporter {
            override fun check(found: () -> Unit) {
                if (crashed) found()
            }
            override fun send() { calls += "send" }
            override fun delete() { calls += "delete" }
        }
    }

    private fun tap(text: String) {
        compose.onNodeWithText(text).assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private val title = "오류 기록을 보낼까요?"

    @Test
    fun nothingIsAskedWithoutACrash() {
        val reports = launch(crashed = false)
        compose.setContent { CrashReportPrompt(reports) }
        compose.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun agreeingAfterACrashSendsItAndClosesThePrompt() {
        val reports = launch(crashed = true)
        compose.setContent { CrashReportPrompt(reports) }
        compose.onNodeWithText(title).assertExists()
        compose.onNodeWithText("보내지 않기").assertHeightIsAtLeast(48.dp)
        assertEquals(emptyList<String>(), calls)
        tap("보내기")
        compose.onNodeWithText(title).assertDoesNotExist()
        assertEquals(listOf("send"), calls)
        assertEquals(true, stored)
    }

    @Test
    fun decliningAfterACrashDeletesIt() {
        val reports = launch(crashed = true)
        compose.setContent { CrashReportPrompt(reports) }
        tap("보내지 않기")
        compose.onNodeWithText(title).assertDoesNotExist()
        assertEquals(listOf("delete"), calls)
        assertEquals(false, stored)
    }

    @Test
    fun aiInfoTurnsReportsOnAndOff() {
        stored = false
        val reports = launch(crashed = false)
        val model = ConsentModel(CoroutineScope(SupervisorJob() + Dispatchers.Main))
        compose.setContent {
            SmallnextTheme {
                CompositionLocalProvider(LocalCrashReports provides reports) {
                    AIInfoSection(
                        granted = false, hasLocalData = false, privacyPolicyUrl = null, uriHandler = LocalUriHandler.current,
                        withdraw = {}, openLicenses = {}, deleteLocalData = {}, model = model,
                    )
                }
            }
        }
        val off = "앱에 문제가 생겨도 오류 기록을 보내지 않아요"
        val on = "앱에 문제가 생기면 오류 기록을 보내요"
        compose.onNodeWithText(off).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        tap("오류 기록 보내기 켜기")
        compose.onNodeWithText(on).assertExists()
        assertEquals(true, stored)
        tap("오류 기록 보내기 끄기")
        compose.onNodeWithText(off).assertExists()
        assertEquals(false, stored)
    }

    // 철회, 오류 기록 설정, 삭제 순서다. 삭제 버튼은 위 묶음과 24dp 떨어져 철회와 붙어 보이지 않는다.
    @Test
    fun aiInfoSeparatesDeletionFromWithdrawal() {
        stored = true
        val reports = launch(crashed = false)
        val model = ConsentModel(CoroutineScope(SupervisorJob() + Dispatchers.Main))
        compose.setContent {
            SmallnextTheme {
                CompositionLocalProvider(LocalCrashReports provides reports) {
                    AIInfoSection(
                        granted = true, hasLocalData = true, privacyPolicyUrl = null, uriHandler = LocalUriHandler.current,
                        withdraw = {}, openLicenses = {}, deleteLocalData = {}, model = model,
                    )
                }
            }
        }
        val (withdraw, setting, delete) = listOf("AI 전송 동의 철회", "오류 기록 보내기 끄기", "이 기기의 목표와 기록 삭제")
            .map { compose.onNodeWithText(it).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot() }
        assertTrue(withdraw.bottom < setting.top)
        assertEquals(24f, (delete.top - setting.bottom).value, 1f)
    }

    @Test
    fun aiInfoHasNoSettingWithoutCrashReporting() {
        val model = ConsentModel(CoroutineScope(SupervisorJob() + Dispatchers.Main))
        compose.setContent {
            SmallnextTheme {
                AIInfoSection(
                    granted = false, hasLocalData = false, privacyPolicyUrl = null, uriHandler = LocalUriHandler.current,
                    withdraw = {}, openLicenses = {}, deleteLocalData = {}, model = model,
                )
            }
        }
        compose.onNodeWithText("오류 기록 보내기 켜기").assertDoesNotExist()
    }
}
