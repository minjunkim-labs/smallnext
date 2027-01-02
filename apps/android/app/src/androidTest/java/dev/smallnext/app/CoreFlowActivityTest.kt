package dev.smallnext.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.smallnext.app.progress.ProgressFlow
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 실제 MainActivity에서 플래그 OFF 기존 화면과 Debug 인텐트 extra로 켠 ON 핵심 경로를 확인한다. */
@RunWith(AndroidJUnit4::class)
class CoreFlowActivityTest {
    // v2 규칙은 컴포지션 코루틴을 StandardTestDispatcher로 돌려 메인 스레드에서만 잇는다. v1의 UnconfinedTestDispatcher는 진행 흐름이
    // 백그라운드에서 바꾼 상태를 그 스레드에서 이어 받아 프레임과 컴포지션 적용까지 메인 밖에서 실행해 간헐 실패를 냈다(#523).
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<SmallnextApplication>()

    private fun launch(coreFlow: Boolean? = null) = ActivityScenario.launch<MainActivity>(
        Intent(app, MainActivity::class.java).apply { coreFlow?.let { putExtra(FeatureFlags.CORE_FLOW, it) } },
    )

    // CI 에뮬레이터(320x640dp)는 입력 뒤 소프트 키보드가 남아 본문 버튼을 가린다. 본문 버튼은 화면 안으로 스크롤한 뒤 누른다.
    private fun waitFor(text: String) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1 }

    /**
     * 앞선 실행과 이 클래스의 다른 테스트가 남긴 진행 기록을 비운다. 진행 흐름은 앱 수명에 묶이고 화면 상태를 메모리에 둔다.
     * 이미 열려 있으면 DB만 지워서는 화면이 바뀌지 않으므로 그 흐름으로 지운다. 플래그는 [launch]가 켜는 것과 같다.
     */
    private fun clearProgress() {
        lateinit var opening: Deferred<ProgressFlow>
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            opening = app.progressFlow(FeatureFlags(coreFlow = true, serverAI = false, crashReporting = false))
        }
        runBlocking { opening.await().deleteAllGoals(confirmed = true) }
    }

    @Test
    fun flagOffKeepsExistingStartScreen() {
        launch().use {
            compose.onNodeWithText("작은 다음 행동을 준비하고 있어요.").assertIsDisplayed()
            compose.onNodeWithText("무엇을 이루고 싶나요?").assertDoesNotExist()
        }
    }

    @Test
    fun debugLaunchExtraRunsCorePathWithDebugProviderAndSurvivesRecreation() {
        clearProgress()
        launch(coreFlow = true).use { scenario ->
            waitFor("무엇을 이루고 싶나요?")
            compose.onNode(hasSetTextAction()).performTextInput("이력서 정리하기")
            compose.onNodeWithText("첫 행동 받기").performScrollTo().performClick()
            waitFor("이대로 시작")
            compose.onNodeWithText("이대로 시작").performScrollTo().performClick()
            waitFor("이력서 파일 하나 열기")
            compose.onNodeWithText("약 3분").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("완료").performClick()
            waitFor("최근 경력 한 항목의 기간 확인하기")

            scenario.recreate()
            waitFor("최근 경력 한 항목의 기간 확인하기")
        }
    }

    // 목표 시트를 연 채 회전해 창 높이가 480dp를 넘나들어도 시트는 열린 채로 남는다. CI 화면(320x640dp)은 가로에서 높이가 320dp다.
    // 낮은 창의 시트에는 반만 펼친 상태가 없어, 넘나들 때마다 시트 상태를 새로 만든다.
    @Test
    fun goalSheetStaysOpenWhenRotationCrossesTheShortWindowHeight() {
        clearProgress()
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        // 노드가 있는 것만으로는 숨은 시트도 통과한다. 제목이 화면에 보이는지도 본다.
        fun waitForGoalSheet() {
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText("목표") and heading).fetchSemanticsNodes().size == 1 &&
                    compose.onAllNodes(hasContentDescription("목표 중단")).fetchSemanticsNodes().size == 1
            }
            compose.onNode(hasText("목표") and heading).assertIsDisplayed()
        }
        launch(coreFlow = true).use { scenario ->
            waitFor("무엇을 이루고 싶나요?")
            compose.onNode(hasSetTextAction()).performTextInput("이력서 정리하기")
            compose.onNodeWithText("첫 행동 받기").performScrollTo().performClick()
            waitFor("이대로 시작")
            compose.onNodeWithText("이대로 시작").performScrollTo().performClick()
            waitFor("이력서 파일 하나 열기")
            compose.onNode(hasText("목표") and hasClickAction() and !heading).performScrollTo().performClick()
            waitForGoalSheet()
            val turns = listOf(
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to Configuration.ORIENTATION_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to Configuration.ORIENTATION_PORTRAIT,
            )
            for ((requested, expected) in turns) {
                scenario.onActivity { it.requestedOrientation = requested }
                compose.waitUntil(10_000) {
                    var now = Configuration.ORIENTATION_UNDEFINED
                    scenario.onActivity { now = it.resources.configuration.orientation }
                    now == expected
                }
                waitForGoalSheet()
            }
        }
    }
}
