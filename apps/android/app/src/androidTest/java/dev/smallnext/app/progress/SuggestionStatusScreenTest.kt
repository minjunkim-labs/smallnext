package dev.smallnext.app.progress

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.smallnext.app.data.AppDatabase
import dev.smallnext.app.progress.SuggestionCandidate.Action
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 제안 대기·실패·취소·다시 시도 화면의 문구·TalkBack 의미·큰 글꼴·구성 변경을 진행 흐름 모듈과 가짜 공급자로 확인한다. */
@RunWith(AndroidJUnit4::class)
class SuggestionStatusScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "smallnext-test-${UUID.randomUUID()}.sqlite"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val database by lazy { AppDatabase.open(context, name) }

    private val goal = "통계 기초 단원 하나 학습하기"
    private val first = ProposedAction("학습 자료에서 다음 단원 열기", "단원이 화면에 보인다", 3)

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
        context.deleteDatabase(name)
    }

    /** 목표를 확인해 첫 행동을 기다리는 진행 흐름이다. */
    private fun awaitingFirstAction(provider: ActionSuggestionProvider) = runBlocking {
        ProgressFlow.open(database, goalPreparing(provider), scope).apply {
            prepareGoal(GoalInput(goal))
            awaitSuggestion()
            confirmGoal(goal)
        }
    }

    private fun show(flow: ProgressFlow, fontScale: Float? = null, reduceMotion: Boolean? = null) = compose.setContent {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
            SmallnextTheme { CoreFlowScreen(flow, reduceMotion) }
        }
    }

    private val progress = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)

    /** 투명도 전환 중에는 이전 화면도 남아 있다. 전환이 끝나 하나만 남을 때까지 기다린다. */
    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1 }

    private fun assertAnnounced(message: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(ANNOUNCEMENT) and hasContentDescription(message)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(ANNOUNCEMENT).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    /** TalkBack이 버튼 이름으로 읽는 노드다. */
    private fun button(text: String) = compose.onNode(
        hasText(text) and hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
    )

    /** 모든 글자가 줄 수 제한·말줄임 없이 제약 안에 배치됐는지 확인한다. CoreFlowScreenTest와 같은 기준이다. */
    private fun assertFullyLaidOut(text: String) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        val last = layout.lineCount - 1
        assertFalse(text, layout.didOverflowHeight || layout.isLineEllipsized(last))
        assertEquals(text, text.length, layout.getLineEnd(last))
        assertTrue(text, layout.size.width <= layout.layoutInput.constraints.maxWidth)
    }

    // 실패 이유 7종과 '부적합'·'중단'·'취소'는 iOS `reason(for:)`와 같은 문구다.
    @Test
    fun problemReasonsMatchIosWording() {
        val expected = mapOf(
            SuggestionProblem.Unsuitable to "알맞은 행동을 찾지 못했어요",
            SuggestionProblem.Interrupted to "행동을 찾다가 멈췄어요",
            SuggestionProblem.Cancelled to "행동 찾기를 취소했어요",
            SuggestionProblem.Failure(SuggestionFailure.CONNECTION_LOST) to "인터넷 연결이 끊겼어요",
            SuggestionProblem.Failure(SuggestionFailure.REJECTED) to "알맞은 행동을 찾지 못했어요",
            SuggestionProblem.Failure(SuggestionFailure.UNDECIDABLE) to "알맞은 행동을 찾지 못했어요",
            SuggestionProblem.Failure(SuggestionFailure.FAILED) to "알맞은 행동을 찾지 못했어요",
            SuggestionProblem.Failure(SuggestionFailure.TIMED_OUT) to "시간이 너무 오래 걸렸어요",
            SuggestionProblem.Failure(SuggestionFailure.BUDGET_LIMIT) to "사용 한도를 다 썼어요",
            SuggestionProblem.Failure(SuggestionFailure.UNAVAILABLE) to "지금은 행동을 받을 수 없어요",
        )
        assertEquals(SuggestionFailure.entries.size + 3, expected.size)
        for ((problem, text) in expected) assertEquals(text, context.getString(problem.reason))
        // 원인 아래 본문(다음 행동)도 iOS `hint(for:)`와 같다. `다시 시도` 버튼과 같은 말뿐이면 없다.
        val hints = mapOf(
            SuggestionProblem.Failure(SuggestionFailure.UNAVAILABLE) to "적어 둔 목표와 행동은 그대로 있어요. 잠시 뒤 다시 시도해 주세요.",
            SuggestionProblem.Failure(SuggestionFailure.BUDGET_LIMIT) to "한도가 다시 채워지면 이어서 받을 수 있어요.",
        )
        for (problem in expected.keys) assertEquals(hints[problem], problem.hint?.let(context::getString))
        // 목표 정리 단계는 iOS `goalReason(for:)`와 같다. 연결 문제·사용 한도·사용 불가는 기능 전체의 상태라 위와 같다.
        val goal = mapOf(
            SuggestionProblem.Unsuitable to "목표를 정리하지 못했어요",
            SuggestionProblem.Interrupted to "목표를 정리하다 멈췄어요",
            SuggestionProblem.Cancelled to "목표 정리를 취소했어요",
            SuggestionProblem.Failure(SuggestionFailure.CONNECTION_LOST) to "인터넷 연결이 끊겼어요",
            SuggestionProblem.Failure(SuggestionFailure.REJECTED) to "목표를 정리하지 못했어요",
            SuggestionProblem.Failure(SuggestionFailure.UNDECIDABLE) to "목표를 정리하지 못했어요",
            SuggestionProblem.Failure(SuggestionFailure.FAILED) to "목표를 정리하지 못했어요",
            SuggestionProblem.Failure(SuggestionFailure.TIMED_OUT) to "시간이 너무 오래 걸렸어요",
            SuggestionProblem.Failure(SuggestionFailure.BUDGET_LIMIT) to "사용 한도를 다 썼어요",
            SuggestionProblem.Failure(SuggestionFailure.UNAVAILABLE) to "지금은 행동을 받을 수 없어요",
        )
        assertEquals(expected.size, goal.size)
        for ((problem, text) in goal) assertEquals(text, context.getString(problem.goalReason))
    }

    // 대기 중 '취소'는 공급자까지 닿고 취소 문장을 안내한다. '다시 시도'는 다시 기다리는 상태를 안내한다.
    @Test
    fun cancelWhileWaitingAnnouncesAndRetryWaitsAgain() {
        val provider = SuspendedProvider()
        val flow = awaitingFirstAction(provider)
        show(flow, reduceMotion = true)
        waitForText("첫 행동을 찾고 있어요")
        compose.waitUntil(5_000) { provider.requests.get() == 1 }
        button("다시 시도").assertDoesNotExist()
        compose.onNode(hasContentDescription("첫 행동을 찾고 있어요") and progress).assertExists()
        button("취소").assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        waitForText("행동 찾기를 취소했어요")
        assertAnnounced("행동 찾기를 취소했어요")
        // 원인이 대기 제목을 대신한다. `다시 시도` 버튼이 말하는 것은 본문으로 되풀이하지 않는다.
        compose.onNode(hasText("행동 찾기를 취소했어요") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
        compose.onAllNodes(hasText("다시 시도", substring = true)).assertCountEquals(1)
        compose.onAllNodes(hasText("첫 행동을 찾고 있어요")).assertCountEquals(0)
        runBlocking { flow.awaitSuggestion() }
        assertTrue(provider.cancelled)

        button("취소").assertDoesNotExist()
        button("다시 시도").assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        waitForText("첫 행동을 찾고 있어요")
        assertAnnounced("첫 행동을 찾고 있어요")
        compose.waitUntil(5_000) { provider.requests.get() == 2 }
    }

    // 행동을 기다리는 화면은 병 위에 헤매는 반딧불이를, 병 아래에 제목·걸리는 시간·`취소`를 둔다. 진행 표시는 모션 줄이기에서만 그 줄 왼쪽에 작게 보인다.
    @Test
    fun waitingForAnActionKeepsTheJarAndShowsProgressOnlyInReducedMotion() {
        val flow = awaitingFirstAction(SuspendedProvider())
        val reduced = mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) { SmallnextTheme { CoreFlowScreen(flow, reduced.value) } }
        }
        waitForText("첫 행동을 찾고 있어요")
        val jar = compose.onNodeWithTag(WAITING_JAR, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val firefly = compose.onNodeWithTag(WAITING_FIREFLY, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val title = compose.onNodeWithText("첫 행동을 찾고 있어요").getUnclippedBoundsInRoot()
        val hint = compose.onNodeWithText("30초쯤 걸릴 수 있어요").getUnclippedBoundsInRoot()
        assertTrue("$jar", jar.bottom - jar.top >= 72.dp && jar.bottom <= title.top)
        assertTrue("$title $hint", title.bottom <= hint.top)
        assertEquals(240f, (firefly.right - firefly.left).value, 1f)
        assertEquals(96f, (firefly.bottom - firefly.top).value, 1f)
        assertEquals(8f, (jar.top - firefly.bottom).value, 1f)
        assertEquals((jar.left + jar.right).value / 2, (firefly.left + firefly.right).value / 2, 1f)
        assertEquals(48f, (button("취소").getUnclippedBoundsInRoot().top - hint.bottom).value, 1f)
        compose.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(0)

        compose.runOnIdle { reduced.value = true }
        compose.waitUntil(5_000) { compose.onAllNodes(progress).fetchSemanticsNodes().size == 1 }
        val indicator = compose.onNode(progress).getUnclippedBoundsInRoot()
        val moved = compose.onNodeWithText("30초쯤 걸릴 수 있어요").getUnclippedBoundsInRoot()
        assertEquals(16f, (indicator.right - indicator.left).value, 1f)
        assertTrue("$indicator $moved", indicator.right <= moved.left && indicator.top >= moved.top && indicator.bottom <= moved.bottom)
    }

    // 목표를 정리하는 동안에는 병 없이 제목, 걸리는 시간, 헤매는 반딧불이, `취소` 순서다. 목표 문구는 머리줄에만 있다.
    @Test
    fun preparingGoalShowsTheWaitInOrderWithoutTheJar() {
        val flow = runBlocking { ProgressFlow.open(database, SuspendedProvider(), scope).apply { prepareGoal(GoalInput(goal)) } }
        show(flow, fontScale = 1f, reduceMotion = false)
        waitForText("목표를 정리하고 있어요")
        val order = listOf(
            compose.onNodeWithText("목표를 정리하고 있어요"),
            compose.onNodeWithText("30초쯤 걸릴 수 있어요"),
            compose.onNodeWithTag(WAITING_FIREFLY, useUnmergedTree = true),
            button("취소"),
        ).map { it.getUnclippedBoundsInRoot() }
        for ((above, below) in order.zipWithNext()) assertTrue("$above $below", above.bottom <= below.top)
        compose.onNodeWithTag(WAITING_JAR, useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodes(hasText(goal)).assertCountEquals(0)
        compose.onAllNodes(progress, useUnmergedTree = true).assertCountEquals(0)
    }

    // 실패하면 짧은 이유를 안내하고 앱은 스스로 다시 요청하지 않는다. 큰 글꼴에서도 문장과 버튼이 잘리지 않는다.
    @Test
    fun failureAnnouncesReasonAndRetriesOnlyOnTapAtLargestFont() {
        val failure = Result.failure<SuggestionCandidate>(SuggestionException(SuggestionFailure.CONNECTION_LOST))
        val provider = ScriptedProvider(listOf(failure, Result.success(Action(first))), gated = true)
        val flow = awaitingFirstAction(provider)
        show(flow, fontScale = 2f)
        waitForText("첫 행동을 찾고 있어요")
        assertFullyLaidOut("첫 행동을 찾고 있어요")
        button("취소").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        provider.release()
        waitForText("인터넷 연결이 끊겼어요")
        assertAnnounced("인터넷 연결이 끊겼어요")
        assertFullyLaidOut("인터넷 연결이 끊겼어요")
        // 본문 없이 제목과 버튼만 있다.
        compose.onAllNodes(hasText("다시 시도", substring = true)).assertCountEquals(1)
        Thread.sleep(50)
        assertEquals(1, provider.requests.size)

        button("다시 시도").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        waitForText("첫 행동을 찾고 있어요")
        provider.release()
        waitForText(first.task)
        assertEquals(2, provider.requests.size)
    }

    // 사용 한도(#487): '다시 시도'를 쓰지 않고 한도가 다시 채워지는 때를 알린다. '행동 받기'는 누를 때만 다시 요청한다.
    // 원인은 제목, 다시 채워지는 때는 본문이고 둘을 이어 읽는다.
    @Test
    fun budgetLimitTellsWhenItRefillsWithoutRetryWording() {
        val failure = Result.failure<SuggestionCandidate>(SuggestionException(SuggestionFailure.BUDGET_LIMIT))
        val provider = ScriptedProvider(listOf(failure, Result.success(Action(first))), gated = true)
        val flow = awaitingFirstAction(provider)
        show(flow, fontScale = 2f)
        waitForText("첫 행동을 찾고 있어요")
        provider.release()
        val title = "사용 한도를 다 썼어요"
        val body = "한도가 다시 채워지면 이어서 받을 수 있어요."
        waitForText(title)
        assertAnnounced("$title. $body")
        assertFullyLaidOut(title)
        assertFullyLaidOut(body)
        compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
        compose.onNode(hasText(body) and SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading)).assertExists()
        compose.onAllNodes(hasText("다시 시도", substring = true)).assertCountEquals(0)
        Thread.sleep(50)
        assertEquals(1, provider.requests.size)

        button("행동 받기").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        waitForText("첫 행동을 찾고 있어요")
        provider.release()
        waitForText(first.task)
        assertEquals(2, provider.requests.size)
    }

    // 화면 회전처럼 Activity를 다시 만들어도 대기 요청은 취소되거나 다시 전송되지 않는다.
    @Test
    fun recreatingActivityKeepsPendingSuggestion() {
        val provider = ScriptedProvider(Action(first), gated = true)
        val flow = awaitingFirstAction(provider)
        show(flow)
        waitForText("첫 행동을 찾고 있어요")
        compose.waitUntil(5_000) { provider.requests.size == 1 }

        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { it.setContent { SmallnextTheme { CoreFlowScreen(flow) } } }
        waitForText("첫 행동을 찾고 있어요")
        button("취소").assertExists()
        provider.release()
        waitForText(first.task)
        assertEquals(1, provider.requests.size)
        assertEquals(ProgressScreen.CurrentAction::class, flow.state.value.screen::class)
    }
}
