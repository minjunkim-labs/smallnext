package dev.smallnext.app.progress

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.smallnext.app.data.AppDatabase
import dev.smallnext.app.progress.SuggestionCandidate.Action
import dev.smallnext.app.progress.SuggestionCandidate.GoalSummary
import dev.smallnext.app.progress.SuggestionCandidate.InsufficientInfo
import dev.smallnext.app.progress.SuggestionCandidate.NoAction
import dev.smallnext.app.progress.SuggestionCandidate.Question
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Compose 화면의 TalkBack 의미·상호작용·큰 글꼴을 진행 흐름 모듈과 가짜 공급자로 확인한다. */
@RunWith(AndroidJUnit4::class)
class CoreFlowScreenTest {
    // v2 규칙은 컴포지션 코루틴을 StandardTestDispatcher로 돌려 메인 스레드에서만 잇는다. v1의 UnconfinedTestDispatcher는 진행 흐름이
    // 백그라운드에서 바꾼 상태를 그 스레드에서 이어 받아 프레임과 컴포지션 적용까지 메인 밖에서 실행해 간헐 실패를 냈다(#523).
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "smallnext-test-${UUID.randomUUID()}.sqlite"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val database by lazy { AppDatabase.open(context, name) }

    private val first = ProposedAction("주간 업무 보고서 문서에서 이번 주에 끝낸 업무 한 줄 적기", "업무 이름이 한 줄 남는다", 3)
    private val second = ProposedAction("적은 업무의 결과를 한 문장으로 적기", "결과 문장이 한 줄 남는다", 8)

    @After
    fun tearDown() {
        compose.activity.setFontScale(1f)
        scope.cancel()
        database.close()
        context.deleteDatabase(name)
    }

    private fun flow(provider: ActionSuggestionProvider) = runBlocking { ProgressFlow.open(database, provider, scope) }

    private val openedLinks = mutableListOf<String>()
    private lateinit var view: View

    /** 애니메이터 배율은 기기 설정과 관계없이 [reduceMotion]으로 정한다. */
    private fun show(flow: ProgressFlow, fontScale: Float? = null, reduceMotion: Boolean = false, smallerHint: SmallerHint? = null) = compose.setContent {
        val density = LocalDensity.current
        view = LocalView.current
        val links = object : UriHandler {
            override fun openUri(uri: String) {
                openedLinks.add(uri)
            }
        }
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale), LocalUriHandler provides links) {
            SmallnextTheme { CoreFlowScreen(flow, reduceMotion, smallerHint = smallerHint) }
        }
    }

    private fun sql(statement: String) = database.openHelper.writableDatabase.execSQL(statement)

    private fun count(query: String) = database.openHelper.writableDatabase.query(query).use { it.moveToFirst(); it.getLong(0) }

    private val resultInput = hasText("결과나 메모") and hasSetTextAction()

    /** 결과 입력란은 `설명·메모` 시트에 있다. 시트가 닫혀 있으면 화면의 `설명·메모` 버튼으로 연다. */
    private val resultField: SemanticsNodeInteraction
        get() {
            if (compose.onAllNodes(resultInput).fetchSemanticsNodes().isEmpty()) {
                compose.onNode(hasText("설명·메모") and hasClickAction()).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(5_000) { compose.onAllNodes(resultInput).fetchSemanticsNodes().isNotEmpty() }
            }
            return compose.onNode(resultInput)
        }

    /** `설명·메모` 시트가 열려 있으면 시트의 `닫기`로 닫는다. 다른 시트와 `닫기`가 겹치지 않게 한다. */
    private fun closeNotes() {
        if (compose.onAllNodes(hasText("남기기")).fetchSemanticsNodes().isEmpty()) return
        compose.onNode(hasText("닫기") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("남기기")).fetchSemanticsNodes().isEmpty() }
    }

    private val goalButton get() = compose.onNode(hasText("목표") and hasClickAction() and !SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    /** 목표를 확인하고 첫 행동을 받은 흐름이다. */
    private fun flowWithCard(vararg actions: ProposedAction) = flow(goalPreparing(ScriptedProvider(*actions.map(::Action).toTypedArray()))).also {
        runBlocking {
            it.prepareGoal(GoalInput("분기 업무 보고서 초안 쓰기"))
            it.awaitSuggestion()
            it.confirmGoal("분기 업무 보고서 초안 쓰기")
            it.awaitSuggestion()
        }
    }

    /** 투명도 전환 중에는 이전 화면도 남아 있다. 전환이 끝나 하나만 남을 때까지 기다린다. */
    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1 }

    private fun assertAnnounced(message: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(ANNOUNCEMENT) and hasContentDescription(message)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(ANNOUNCEMENT).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    private fun assertHeading(text: String) =
        compose.onNodeWithText(text).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    /** 입력 뒤 남은 소프트 키보드가 버튼을 가려도 누를 수 있게 터치 대신 클릭 동작을 보낸다(CI 320×640). */
    private fun SemanticsNodeInteraction.clickAfterTyping() = performSemanticsAction(SemanticsActions.OnClick)

    private fun bounds(text: String) = compose.onNodeWithText(text).getUnclippedBoundsInRoot()

    /** 두 상자가 겹치지 않는다. 맞닿는 것은 겹침이 아니고, 픽셀을 dp로 바꾸는 부동소수 오차는 허용한다. */
    private fun apart(a: DpRect, b: DpRect): Boolean {
        val slack = 0.01f
        return a.right.value <= b.left.value + slack || b.right.value <= a.left.value + slack ||
            a.bottom.value <= b.top.value + slack || b.bottom.value <= a.top.value + slack
    }

    /**
     * 모든 글자가 줄 수 제한·말줄임 없이 제약 안에 배치됐는지 확인한다.
     * `hasVisualOverflow`는 문단 폭(실수)과 크기(정수)의 반올림 차이만으로도 참이 돼 쓰지 않는다.
     */
    /** 같은 글자가 여러 곳에 있으면(예: 목표 시트의 목록 줄과 선택한 목표 문구) 모두 확인한다. */
    private fun assertFullyLaidOut(text: String, unmerged: Boolean = false, singleLine: Boolean = false) {
        val nodes = compose.onAllNodes(hasText(text) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = unmerged)
        val count = nodes.fetchSemanticsNodes().size
        assertTrue(text, count > 0)
        for (index in 0 until count) {
            val results = mutableListOf<TextLayoutResult>()
            nodes[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            val last = layout.lineCount - 1
            assertFalse(text, layout.didOverflowHeight || layout.isLineEllipsized(last))
            if (singleLine) assertEquals(text, 1, layout.lineCount)
            assertEquals(text, text.length, layout.getLineEnd(last))
            assertTrue(text, layout.size.width <= layout.layoutInput.constraints.maxWidth)
        }
    }

    // 핵심 경로의 TalkBack 의미: heading·레이블·상태 안내·카드 읽기 순서·48dp·목표 시트·뒤로 가기
    @Test
    fun corePathAnnouncesChangesAndExposesAccessibleStructure() {
        val provider = ScriptedProvider(GoalSummary("보고서 초안이 저장돼 있다"), Action(first), Action(second), gated = true)
        show(flow(provider))
        goalButton.assertHeightIsAtLeast(48.dp)
        assertHeading("무엇을 이루고 싶나요?")
        compose.onNodeWithText("목표 한 문장").assertExists()
        compose.onNodeWithText("첫 행동 받기").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("분기 업무 보고서 초안 쓰기")
        compose.onNodeWithText("첫 행동 받기").assertIsEnabled().assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        assertAnnounced("목표를 정리하고 있어요")

        provider.release()
        waitForText("이대로 시작")
        assertAnnounced("이렇게 되면 끝일까요?")
        assertHeading("이렇게 되면 끝일까요?")
        compose.onNodeWithText("이대로 시작").assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        waitForText("첫 행동을 찾고 있어요")
        assertAnnounced("첫 행동을 찾고 있어요")

        provider.release()
        waitForText(first.task)
        assertAnnounced("지금 할 행동: ${first.task}")
        assertHeading(first.task)
        // 행동 글 → 예상 시간 → 완료 조건 순서로 읽힌다(같은 열의 위에서 아래 순서).
        val task = bounds(first.task)
        val estimate = bounds("약 3분")
        val doneWhen = bounds("끝나면 ${first.doneWhen}")
        assertTrue(task.bottom <= estimate.top && estimate.bottom <= doneWhen.top)
        // 실행 화면에는 입력란·대상 이름이 없다. 최종 목표 문구는 머리줄 버튼의 값으로만 읽힌다. 병은 누를 수 없고 접근성 트리에서 빠진다.
        assertEquals(0, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        compose.onAllNodes(hasText("분기 업무 보고서 초안 쓰기")).assertCountEquals(0)
        goalButton.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "분기 업무 보고서 초안 쓰기"))
        compose.onNodeWithTag(FIREFLY_JAR, useUnmergedTree = true).assertExists()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
        for (label in listOf("완료", "더 작게", "나중에")) compose.onNodeWithText(label).assertHeightIsAtLeast(48.dp)
        compose.onAllNodes(hasContentDescription("더 보기")).assertCountEquals(0)
        // 머리줄의 완료 수는 목표 완료로 읽히지 않게 '완료한 행동 N개'로 읽힌다. 보통 글꼴에서는 한 줄이다.
        compose.onNodeWithContentDescription("완료한 행동 0개").assertExists()
        assertTrue(bounds("0개 완료").top < bounds("목표").bottom)

        openGoalView()
        waitForText("끝나면 보고서 초안이 저장돼 있다")
        compose.onNode(hasText("목표") and isHeading).assertExists()
        // 목표 시트에서는 최종 목표 문구가 제목이다.
        assertHeading("분기 업무 보고서 초안 쓰기")
        // 문구를 고치기 전에는 시트에 입력란이 없다.
        assertEquals(0, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        // 시스템 뒤로 가기는 시트를 먼저 닫고 진행 상태를 바꾸지 않는다.
        pressBack()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("끝나면 보고서 초안이 저장돼 있다")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(first.task).assertIsDisplayed()

        compose.onNodeWithText("완료").performClick()
        waitForText("다음 행동을 찾고 있어요")
        assertAnnounced("행동을 완료했어요. 다음 행동을 찾고 있어요")
        assertHeading("다음 행동을 찾고 있어요")
        provider.release()
        waitForText(second.task)
        assertAnnounced("지금 할 행동: ${second.task}")
    }

    // 선택 입력(최대 글꼴): 펼친 입력란 레이블·자료 안내·자동 저장. 잘못된 입력은 요청 없이 그 입력란의 오류로 읽히고, 첫 오류 입력란이 초점을 받는다.
    @Test
    fun optionalInputsAutosaveAndInvalidInputShowsGuidanceWithoutRequest() {
        val provider = ScriptedProvider(GoalSummary("화분이 새 자리에 있다"))
        val flow = flow(provider)
        show(flow, fontScale = 2f)
        assertEquals(1, compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        val toggle = compose.onNodeWithText("정보 더하기")
        // 접혀 있어 보이지 않는 `선택`도 읽힌다. 펼치면 보이는 글자로 한 번만 읽힌다.
        toggle.assert(hasContentDescription("정보 더하기, 선택"))
        toggle.assertHeightIsAtLeast(48.dp).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).performScrollTo().performClick()
        toggle.assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)).assert(hasText("선택"))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        val labels = listOf(
            "기한", "쓸 수 있는 시간(분)", "현재 상태", "막힌 점", "링크 (한 줄에 하나)", "필요한 부분",
        )
        for (label in labels) {
            // 접근성 이름은 레이블로 붙는다. contentDescription은 입력한 글자를 가려 쓰지 않는다.
            compose.onNode(hasSetTextAction() and hasText(label))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription)).performScrollTo()
            assertFullyLaidOut(label, unmerged = true)
        }
        val notice = "링크 속 내용은 읽지 않아요"
        compose.onNodeWithText(notice).performScrollTo()
        assertFullyLaidOut(notice)

        compose.onNode(hasSetTextAction() and hasText("목표 한 문장")).performTextInput("화분 옮기기")
        val links = compose.onNode(hasSetTextAction() and hasText("링크 (한 줄에 하나)"))
        val minutes = compose.onNode(hasSetTextAction() and hasText("쓸 수 있는 시간(분)"))
        links.performScrollTo().performTextInput("file:///tmp/plant")
        minutes.performScrollTo().performTextInput("0")
        val invalid = GoalInput("화분 옮기기", materialLinks = "file:///tmp/plant", availableMinutes = "0")
        compose.waitUntil(5_000) { flow.state.value.goalInput == invalid }
        compose.onNodeWithText("첫 행동 받기").performScrollTo().clickAfterTyping()
        val linksProblem = "자료 링크는 http:// 또는 https://로 입력해 주세요."
        val minutesProblem = "시간은 1 이상의 정수로 입력해 주세요."
        // 화면에 보이는 순서대로 읽고, 위에 있는 시간 입력란이 초점을 받는다.
        assertAnnounced("$minutesProblem $linksProblem")
        minutes.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, minutesProblem)).assertIsFocused().assertIsDisplayed()
        links.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, linksProblem))
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertEquals(invalid, flow.state.value.goalInput)
        assertTrue(provider.requests.isEmpty())

        // 고친 입력란의 오류만 사라진다. 남은 오류 하나로 다시 누르면 그 입력란이 초점을 받는다.
        minutes.performScrollTo().performTextReplacement("15")
        compose.waitForIdle()
        minutes.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        links.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, linksProblem))
        compose.onNodeWithText("첫 행동 받기").performScrollTo().clickAfterTyping()
        assertAnnounced(linksProblem)
        links.assertIsFocused().performScrollTo().performTextClearance()
        compose.waitForIdle()
        links.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        compose.onNodeWithText("첫 행동 받기").performScrollTo().clickAfterTyping()
        waitForText("이대로 시작")
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION), provider.requests.map { it.kind })
    }

    // 너무 긴 입력(최대 글꼴): 목표를 만들거나 요청하지 않고 줄일 칸과 길이를 보이고 읽어 준다. 줄이면 요청한다.
    @Test
    fun tooLongInputShowsWhatToShortenWithoutRequest() {
        val provider = ScriptedProvider(GoalSummary("화분이 새 자리에 있다"))
        val flow = flow(provider)
        val blocker = "가".repeat(683)
        val excerpt = "가".repeat(12_000)
        runBlocking { flow.updateGoalInput(GoalInput("화분 옮기기", blocker = blocker, materialExcerpt = excerpt)) }
        show(flow, fontScale = 2f)

        fun assertProblem(problem: String, input: GoalInput) {
            compose.onNodeWithText("첫 행동 받기").performScrollTo().clickAfterTyping()
            assertAnnounced(problem)
            compose.onNodeWithText(problem).performScrollTo().assertIsDisplayed()
            assertFullyLaidOut(problem)
            assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
            assertEquals(input, flow.state.value.goalInput)
            assertTrue(provider.requests.isEmpty())
        }
        assertProblem(
            "막힌 점이 너무 길어요. 한글 약 680자까지 줄여 주세요. 적은 내용은 그대로 있어요.",
            GoalInput("화분 옮기기", blocker = blocker, materialExcerpt = excerpt),
        )
        compose.onNode(hasSetTextAction() and hasText("막힌 점")).performScrollTo().performTextClearance()
        assertProblem(
            "적은 내용이 너무 길어요. 긴 자료부터 줄여 주세요. 모두 합쳐 한글 약 7,500자까지예요. 적은 내용은 그대로 있어요.",
            GoalInput("화분 옮기기", materialExcerpt = excerpt),
        )
        compose.onNode(hasSetTextAction() and hasText("필요한 부분")).performScrollTo().performTextClearance()
        compose.onNodeWithText("첫 행동 받기").performScrollTo().clickAfterTyping()
        waitForText("이대로 시작")
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION), provider.requests.map { it.kind })
    }

    // 너무 긴 완료 조건(최대 글꼴): 확정하거나 요청하지 않고 안내를 보이고 읽어 준다. 고치면 안내가 사라지고 첫 행동을 요청한다.
    @Test
    fun tooLongCompletionCriteriaShowsGuidanceAndKeepsTheReview() {
        val provider = ScriptedProvider(GoalSummary("화분이 새 자리에 있다"), Action(first))
        val flow = flow(provider)
        runBlocking {
            flow.prepareGoal(GoalInput("화분 옮기기"))
            flow.awaitSuggestion()
        }
        // 긴 글을 입력란에 직접 넣지 않고 저장한 초안으로 연다.
        val long = "가".repeat(6_000)
        runBlocking { flow.updateSuggestionInput(long, flow.state.value.suggestionInput!!.requestId) }
        val review = flow.state.value.screen
        show(flow, fontScale = 2f)
        waitForText("이대로 시작")
        compose.onNodeWithText("이대로 시작").performScrollTo().clickAfterTyping()
        val message = "완료 조건이 너무 길어요. 조금 줄여 주세요. 적은 내용은 그대로 있어요."
        assertAnnounced(message)
        compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
        assertFullyLaidOut(message)
        assertEquals(review, flow.state.value.screen)
        assertEquals(long, flow.state.value.suggestionInput?.text)
        assertFieldText("목표 완료 조건", long)
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION), provider.requests.map { it.kind })

        compose.onNode(hasSetTextAction() and hasText("목표 완료 조건")).performScrollTo().performTextReplacement("화분이 창가에 있다")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(message)).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("이대로 시작").performScrollTo().clickAfterTyping()
        waitForText(first.task)
        assertEquals("화분이 창가에 있다", provider.requests.last().completionCriteria)
    }

    // 목표 예시: 누르면 직접 입력한 것처럼 입력란을 채우고 초안으로 저장한다. 입력란이 비어 있을 때만 보인다.
    @Test
    fun goalExampleFillsTheFieldAndIsSavedAsADraft() {
        val provider = ScriptedProvider(GoalSummary("방이 정리돼 있다"))
        val flow = flow(provider)
        show(flow)
        val examples = listOf("방 청소하기", "시험 공부하기", "보고서 쓰기")
        for (example in examples) compose.onNode(hasText(example) and hasClickAction()).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(examples.first()).performScrollTo().performClick()
        compose.waitUntil(5_000) { flow.state.value.goalInput == GoalInput(examples.first()) }
        assertFieldText("목표 한 문장", examples.first())
        // 누른 예시가 사라지므로 초점은 제목에 있다.
        compose.onNodeWithText("무엇을 이루고 싶나요?").assertIsFocused()
        for (example in examples.drop(1)) compose.onNodeWithText(example).assertDoesNotExist()
        compose.onNodeWithText("첫 행동 받기").assertIsEnabled()
        assertTrue(provider.requests.isEmpty())

        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.waitForIdle()
        compose.onNodeWithText(examples.last()).assertExists()
    }

    // 목표 확인의 현재 상태는 사용자가 적었을 때만 보인다.
    @Test
    fun goalReviewShowsCurrentStateOnlyWhenEntered() {
        val flow = flow(ScriptedProvider(GoalSummary("서류를 정리했다"), GoalSummary("화분이 새 자리에 있다")))
        runBlocking {
            flow.prepareGoal(GoalInput("정리하기"))
            flow.awaitSuggestion()
        }
        show(flow)
        waitForText("이대로 시작")
        // 목표 문구는 머리줄에 있고 `목표` 버튼의 값으로 읽힌다.
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "정리하기")).assertExists()
        compose.onNodeWithText("현재 상태").assertDoesNotExist()
        runBlocking {
            flow.startNewGoal()
            flow.prepareGoal(GoalInput("화분 옮기기", currentState = "베란다에 있어요"))
            flow.awaitSuggestion()
        }
        waitForText("베란다에 있어요")
        assertHeading("현재 상태")
    }

    // `더 작게` 힌트는 처음 받은 행동에서 한 번만 보인다. 닫으면 다시 만든 화면에서도 보이지 않고, 버튼은 움직이지 않는다.
    private val hintText = "버거우면 ‘더\u00A0작게’를 눌러요"
    private val hintPreferences by lazy { context.getSharedPreferences("smallnext-test-hints", 0).also { it.edit().clear().commit() } }

    @Test
    fun smallerHintShowsOnceAndStaysDismissed() {
        val flow = flowWithCard(first)
        val hint = mutableStateOf(SmallerHint(hintPreferences))
        compose.setContent { SmallnextTheme { CoreFlowScreen(flow, false, smallerHint = hint.value) } }
        waitForText(hintText)
        val complete = bounds("완료")
        compose.onNodeWithContentDescription("힌트 닫기").assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(hintText).assertDoesNotExist()
        assertEquals(complete, bounds("완료"))
        // 앱을 다시 연 것처럼 저장한 값을 새로 읽는다.
        compose.runOnIdle { hint.value = SmallerHint(hintPreferences) }
        compose.waitForIdle()
        compose.onNodeWithText(hintText).assertDoesNotExist()
    }

    // 막대의 버튼을 쓰면 닫지 않아도 다시 보이지 않는다. 큰 글꼴에서는 본문 명령 위에 있다.
    @Test
    fun usingABarActionEndsTheSmallerHint() {
        val flow = flowWithCard(first, second)
        show(flow, fontScale = 2f, smallerHint = SmallerHint(hintPreferences))
        waitForText(first.task)
        compose.onNodeWithText(hintText).performScrollTo()
        assertFullyLaidOut(hintText)
        compose.onNodeWithText("나중에").performScrollTo().performClick()
        waitForText(second.task)
        compose.onNodeWithText(hintText).assertDoesNotExist()
        assertTrue(SmallerHint(hintPreferences).seen)
    }

    // 다시 연 목표 입력 초안에 선택 입력이 있으면 펼쳐서 보여준다. 보내질 자료와 입력 오류가 가려지지 않는다.
    @Test
    fun restoredOptionalDraftShowsOptionalFields() {
        val flow = flow(UnavailableSuggestionProvider)
        runBlocking { flow.updateGoalInput(GoalInput("화분 옮기기", materialLinks = "file:///tmp/plant")) }
        show(flow)
        compose.onNode(hasSetTextAction() and hasText("링크 (한 줄에 하나)")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("file:///tmp/plant")).assertExists()
    }

    // 자동 저장 수집이 돌기 전에 눌러도 화면에 보이는 선택 입력을 제출한다.
    @Test
    fun submitSendsTheVisibleOptionalTextBeforeAutosaveRuns() {
        val provider = ScriptedProvider(GoalSummary("화분이 새 자리에 있다"))
        val flow = flow(provider)
        show(flow)
        compose.onNode(hasSetTextAction() and hasText("목표 한 문장")).performTextInput("화분 옮기기")
        compose.waitUntil(5_000) { flow.state.value.goalInput.statement == "화분 옮기기" }
        compose.onNodeWithText("정보 더하기").performScrollTo().performClick()
        val setLink = compose.onNode(hasSetTextAction() and hasText("링크 (한 줄에 하나)"))
            .performScrollTo().fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val submit = compose.onNodeWithText("첫 행동 받기").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            setLink(AnnotatedString("https://example.com/plant"))
            submit()
        }
        waitForText("이대로 시작")
        assertEquals(listOf("https://example.com/plant"), provider.requests.single().context.materialLinks)
    }

    // 목표 확인 질문(최대 글꼴): 질문으로 초점이 옮겨지고, 답 입력란 레이블과 답 초안 자동 저장을 확인한다.
    @Test
    fun goalQuestionTakesFocusAndAnswerDraftIsSaved() {
        val question = "무엇을 정리하려고 하나요? 책상 위 서류인지 컴퓨터의 파일인지 알려 주세요."
        val provider = ScriptedProvider(Question(question), GoalSummary("서류를 정리했다"))
        val flow = flow(provider)
        runBlocking {
            flow.prepareGoal(GoalInput("정리하기"))
            flow.awaitSuggestion()
        }
        show(flow, fontScale = 2f)
        waitForText(question)
        compose.onNodeWithText(question).assertIsFocused()
        assertHeading(question)
        assertFullyLaidOut(question)
        compose.onNode(hasSetTextAction() and hasText("목표 확인 질문 답")).performScrollTo().performTextInput("책상 위 서류")
        compose.waitUntil(5_000) { flow.state.value.suggestionInput?.text == "책상 위 서류" }
        compose.onNodeWithText("답 보내기").assertHeightIsAtLeast(48.dp).performScrollTo().clickAfterTyping()
        waitForText("이대로 시작")
        assertHeading("이렇게 되면 끝일까요?")
        compose.onNode(hasSetTextAction() and hasText("목표 완료 조건")).assertExists()
        assertEquals(listOf(GoalAnswer(question, "책상 위 서류")), provider.requests[1].context.answers)
    }

    // 답 자동 저장이 돌기 전에 보내도 화면에 보이는 답을 요청에 담는다.
    @Test
    fun submitSendsTheVisibleAnswerBeforeAutosaveRuns() {
        val question = "무엇을 정리하려고 하나요?"
        val provider = ScriptedProvider(Question(question), GoalSummary("서류를 정리했다"))
        val flow = flow(provider)
        runBlocking {
            flow.prepareGoal(GoalInput("정리하기"))
            flow.awaitSuggestion()
        }
        show(flow)
        waitForText(question)
        val field = compose.onNode(hasSetTextAction() and hasText("목표 확인 질문 답")).performScrollTo()
        field.performTextInput("책상")
        compose.waitUntil(5_000) { flow.state.value.suggestionInput?.text == "책상" }
        val setText = field.fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val send = compose.onNodeWithText("답 보내기").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            setText(AnnotatedString("책상 위 서류"))
            send()
        }
        waitForText("이대로 시작")
        assertEquals(listOf(GoalAnswer(question, "책상 위 서류")), provider.requests[1].context.answers)
    }

    // 큰 글꼴: 머리 버튼이 제목과 겹치지 않고 하단 고정 버튼을 본문으로 옮긴다. 최대 배율에서 카드 글자가 잘리지 않는다.
    @Test
    fun largestFontKeepsHeaderApartAndMovesCompleteIntoBody() {
        val provider = ScriptedProvider(Action(first))
        val flow = flow(goalPreparing(provider))
        runBlocking {
            flow.prepareGoal(GoalInput("분기 업무 보고서 초안 쓰기"))
            flow.awaitSuggestion()
            flow.confirmGoal("분기 업무 보고서 초안 쓰기")
            flow.awaitSuggestion()
        }
        show(flow, fontScale = 2f)
        waitForText(first.task)
        compose.onNodeWithTag(PINNED_COMMANDS).assertDoesNotExist()
        // 윤곽 버튼이 본문에 있어 테두리 대비를 위해 그러데이션 대신 단색 밤을 깐다(WCAG 1.4.11).
        assertEquals(FireflyColors.night.toArgb(), backgroundColor())
        // 이 화면 폭에서 한 줄이든 쌓든 서로 겹치지 않는지를 본다. 배치 선택은 아래 폭 테스트가 본다.
        assertTrue(apart(bounds("목표"), bounds("0개 완료")))
        // '목표' 오른쪽에 간격 4와 글꼴을 따라 커진 화살표가 온전히 들어간다. 화살표는 읽히지 않아 버튼과 글자의 오른쪽 끝으로 잰다.
        // Android는 큰 글꼴을 비례로 키우지 않으므로 화면과 같은 Density로 크기를 구한다.
        val goalText = compose.onNode(hasText("목표"), useUnmergedTree = true).getUnclippedBoundsInRoot()
        val arrow = with(Density(compose.activity.resources.displayMetrics.density, 2f)) { 14.sp.toDp() }
        assertEquals((4.dp + arrow).value, (bounds("목표").right - goalText.right).value, 1f)
        for (text in listOf(first.task, "끝나면 ${first.doneWhen}", "약 3분")) {
            assertFullyLaidOut(text)
        }
        // 병은 공간이 모자라면 줄거나 숨는다. 보이면 머리줄·행동 글과 겹치지 않는다.
        val box = compose.onNodeWithTag(FIREFLY_JAR, useUnmergedTree = true).getUnclippedBoundsInRoot()
        // 숨긴 병은 배치되지 않아 크기가 0이다.
        if (box.right > box.left) for (text in listOf("목표", "0개 완료", first.task)) assertTrue(text, apart(box, bounds(text)))
        compose.onNodeWithText("완료").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        // 이 제공자에는 다음 행동이 없어 대기 화면은 원인이 제목인 오류 화면이 된다.
        waitForText("알맞은 행동을 찾지 못했어요")
        waitForText("다시 시도")
    }

    // 최대 글꼴: 아이콘만 있는 버튼의 아이콘도 글자처럼 커진다.
    @Test
    fun largestFontScalesIconOnlyButtons() {
        val flow = flowWithCard(first)
        compose.activity.setFontScale(2f)
        show(flow, smallerHint = SmallerHint(hintPreferences))
        waitForText(hintText)
        // 합치지 않은 트리에서는 48dp 버튼이 아니라 그 안의 아이콘이 잡힌다.
        // Android는 큰 글꼴을 비례로 키우지 않으므로 정확한 배수 대신 기본 크기 20dp보다 뚜렷이 큰지 본다.
        fun assertIconGrew(name: String) =
            assertTrue(name, compose.onNodeWithContentDescription(name, useUnmergedTree = true).getUnclippedBoundsInRoot().run { right - left } > 28.dp)
        assertIconGrew("힌트 닫기")
        openGoalView()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("문구 수정")).fetchSemanticsNodes().size == 1 }
        assertIconGrew("문구 수정")
    }

    // 머리줄은 한 줄에 들어가면 한 줄로 두고, 모자라면 위에서 아래로 쌓는다('목표', 'N개 완료' 순서).
    // 폭만 바꿔 두 배치를 모두 본다. 항상 쌓거나 항상 한 줄이 되는 회귀를 잡는다.
    @Test
    fun headerStaysInOneRowWhenItFitsAndStacksInOrderWhenItDoesNot() {
        val flow = flowWithCard(first)
        val width = mutableStateOf(600.dp)
        compose.setContent { SmallnextTheme { Box(Modifier.width(width.value)) { CoreFlowScreen(flow, false) } } }
        waitForText(first.task)
        val labels = listOf("목표", "0개 완료")
        val title = bounds("목표")
        for (label in labels.drop(1)) {
            val button = bounds(label)
            assertTrue("넓으면 한 줄: $label", button.top < title.bottom && title.top < button.bottom)
        }

        compose.runOnIdle { width.value = 120.dp }
        compose.waitForIdle()
        var previous = bounds(labels.first())
        for (label in labels.drop(1)) {
            val box = bounds(label)
            assertTrue("좁으면 쌓는다: $label 위쪽 ${box.top} 앞 항목 아래쪽 ${previous.bottom}", box.top.value >= previous.bottom.value - 0.01f)
            previous = box
        }
    }

    // 머리줄의 목표 버튼과 'N개 완료'는 320dp 폭에서 글꼴 배율 1.0, 1.15, 1.3, 1.4, 1.49 각각에서 한 줄이고 서로 겹치지 않는다. 'N개 완료'는 잘리지 않는다.
    // 한 줄에 모자라면 세로로 쌓는다. 1.5 이상은 위 테스트가 본다.
    @Test
    fun headerKeepsTitleAndBothButtonsWholeAt320dpUpToTheLargeFontThreshold() {
        val flow = flowWithCard(first)
        val scale = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.value)) {
                SmallnextTheme { Box(Modifier.width(320.dp)) { CoreFlowScreen(flow, false) } }
            }
        }
        waitForText(first.task)
        val labels = listOf("목표", "0개 완료")
        for (value in listOf(1f, 1.15f, 1.3f, 1.4f, 1.49f)) {
            compose.runOnIdle { scale.value = value }
            compose.waitForIdle()
            val name = "글꼴 배율 $value"
            for (label in labels) {
                // 목표 문구는 모자라면 끝이 잘린다. 버튼 높이로 한 줄인지 본다.
                if (label == "목표") goalButton.assertHeightIsEqualTo(48.dp) else assertFullyLaidOut(label, unmerged = true, singleLine = true)
                val box = bounds(label)
                assertTrue("$name: $label 왼쪽 ${box.left}", box.left >= 0.dp)
                assertTrue("$name: $label 오른쪽 ${box.right}", box.right <= 321.dp)
            }
            goalButton.assertHeightIsAtLeast(48.dp)
            for ((index, a) in labels.withIndex()) {
                for (b in labels.drop(index + 1)) {
                    val x = bounds(a)
                    val y = bounds(b)
                    assertTrue("$name: $a 와 $b 가 겹친다", apart(x, y))
                }
            }
        }
    }

    // 머리줄: 선택한 목표의 문구가 길어도 한 줄로 줄어들고 'N개 완료'는 오른쪽 끝에 그대로 있다. 스크린리더 이름은 `목표`이고 문구는 값이다.
    @Test
    fun headerShrinksALongGoalBesideTheCompletedCount() {
        val long = "분기 업무 보고서 초안을 이번 주 금요일까지 다 쓰고 팀 사람들에게 보내서 의견 받기"
        val flow = flow(goalPreparing(ScriptedProvider(Action(first))))
        runBlocking {
            flow.prepareGoal(GoalInput(long))
            flow.awaitSuggestion()
            flow.confirmGoal(long)
            flow.awaitSuggestion()
        }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) {
                SmallnextTheme { Box(Modifier.requiredWidth(320.dp)) { CoreFlowScreen(flow, true) } }
            }
        }
        waitForText(first.task)
        goalButton.assertHeightIsEqualTo(48.dp).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, long))
        assertFullyLaidOut("0개 완료", unmerged = true, singleLine = true)
        val goal = bounds("목표")
        val count = bounds("0개 완료")
        assertTrue("$goal $count", goal.right <= count.left && count.top < goal.bottom && goal.top < count.bottom)
        // 좌우 여백 24씩을 뺀 폭의 양 끝에 맞는다.
        assertEquals(272f, (count.right - goal.left).value, 1f)
        // 남는 폭을 모두 쓴다. 짧은 이름 `목표`가 아니라 문구가 그려진다.
        assertEquals(8f, (count.left - goal.right).value, 2f)
    }

    // 목표를 고르기 전에는 머리줄이 `목표`이고 값이 없다.
    @Test
    fun headerWithoutAGoalHasNoValue() {
        show(flow(UnavailableSuggestionProvider))
        waitForText("무엇을 이루고 싶나요?")
        goalButton.assertHeightIsAtLeast(48.dp).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        assertFullyLaidOut("목표", unmerged = true, singleLine = true)
    }

    private val emptyJarHint = "끝낸 행동이 반딧불이로 모여요"

    // 빈 병 아래 한 줄은 완료한 행동이 없을 때만 병과 행동 글 사이에 보인다. 완료 연출과 그 뒤에는 없다.
    @Test
    fun emptyJarHintShowsOnlyBeforeTheFirstCompletion() {
        // 병과 이 줄이 함께 들어가도록 짧은 행동과 조금 작은 글꼴을 쓴다(CI 320×640).
        val short = ProposedAction("파일 열기", "파일이 열려요", 1)
        val flow = flowWithCard(short, second)
        show(flow, fontScale = .85f)
        waitForText(short.task)
        waitForText(emptyJarHint)
        val hint = bounds(emptyJarHint)
        val jar = compose.onNodeWithTag(FIREFLY_JAR, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("$jar $hint", jar.bottom > jar.top && jar.bottom <= hint.top && hint.bottom <= bounds(short.task).top)
        val taskTop = bounds(short.task).top

        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            embersShown
        }
        // 화면 교체 페이드가 끝나면 안내는 없고, 완료 문구는 행동 글이 있던 자리에 온다.
        compose.mainClock.advanceTimeBy(Motion.NEXT_CARD_MILLIS + 100L)
        compose.onAllNodes(hasText(emptyJarHint)).assertCountEquals(0)
        assertEquals(taskTop.value, bounds("하나 끝났어요.").top.value, 1f)
        compose.mainClock.advanceTimeBy(FireflyMotion.COMPLETE_MILLIS.toLong())
        compose.mainClock.autoAdvance = true
        waitForText(second.task)
        compose.onAllNodes(hasText(emptyJarHint)).assertCountEquals(0)
    }

    // 큰 글꼴에서는 병이 보이든 숨든 빈 병 안내를 두지 않는다.
    @Test
    fun emptyJarHintIsHiddenInLargeFonts() {
        val flow = flowWithCard(ProposedAction("파일 열기", "파일이 열려요", 1))
        show(flow, fontScale = LARGE_FONT_SCALE)
        waitForText("파일 열기")
        compose.onAllNodes(hasText(emptyJarHint)).assertCountEquals(0)
    }

    /** 화면에 그린 글자의 크기(sp)와 굵기다. */
    private fun textStyle(text: String): Pair<Float, FontWeight?> {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single().layoutInput.style.let { it.fontSize.value to it.fontWeight }
    }

    // 폭 320dp, 보통 글꼴에서 막대 버튼의 글자는 한 줄이고 높이는 52dp다. 완료 조건은 `약 N분`보다 크고, 글 아래 버튼은 막대 버튼보다 작고 가늘다.
    @Test
    fun barLabelsStayOnOneLineAt320dpAndTheDoneConditionOutranksQuietButtons() {
        val flow = flowWithCard(first)
        val scale = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.value)) {
                SmallnextTheme { Box(Modifier.requiredWidth(320.dp)) { CoreFlowScreen(flow, true) } }
            }
        }
        waitForText(first.task)
        compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
        for (label in listOf("완료", "더 작게", "나중에")) {
            assertFullyLaidOut(label, unmerged = true, singleLine = true)
            assertEquals(label, 52f, bounds(label).run { bottom - top }.value, 1f)
            assertEquals(label, 16f to FontWeight.SemiBold, textStyle(label))
        }
        assertEquals(15f to FontWeight.Medium, textStyle("설명·메모"))
        assertEquals(17f, textStyle("끝나면 ${first.doneWhen}").first)
        assertEquals(15f, textStyle("약 ${first.estimatedMinutes}분").first)
        // 배율 1.3에서도 띄어쓰기가 없는 `나중에`는 갈라지지 않는다.
        scale.value = 1.3f
        compose.waitForIdle()
        assertFullyLaidOut("나중에", unmerged = true, singleLine = true)
    }

    // 넓은 창(태블릿, 펼친 접이식)에서 본문과 하단 막대의 내용은 좌우 여백을 포함해 560dp를 넘지 않고 가운데에 놓인다. 그보다 좁으면 창 폭을 다 쓴다.
    // 작은 기기(CI 320×640)에서도 보도록 화면 밖까지 넓힌다. 자리는 창 폭을 채우는 막대 상자를 기준으로 잰다.
    @Test
    fun wideWindowCapsAndCentersBodyAndPinnedCommands() {
        // 병이 보이도록 행동 글이 짧은 행동을 쓴다.
        val short = ProposedAction("보고서 파일 열기", "파일이 열린다", 1)
        val flow = flowWithCard(short)
        val width = mutableStateOf(360.dp)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) {
                SmallnextTheme { Box(Modifier.requiredWidth(width.value)) { CoreFlowScreen(flow, true) } }
            }
        }
        waitForText(short.task)
        for ((window, content) in listOf(360.dp to 312.dp, 560.dp to 512.dp, 816.dp to 512.dp)) {
            compose.runOnIdle { width.value = window }
            compose.waitForIdle()
            val bar = compose.onNodeWithTag(PINNED_COMMANDS).getUnclippedBoundsInRoot()
            assertEquals("막대 상자 $window", window.value, (bar.right - bar.left).value, 1f)
            val center = (bar.left + bar.right).value / 2
            val left = center - content.value / 2
            val right = center + content.value / 2
            val handle = compose.onNodeWithTag(NOTES_HANDLE, useUnmergedTree = true).getUnclippedBoundsInRoot()
            for ((name, box) in listOf("행동 글" to bounds(short.task), "막대" to handle)) {
                assertEquals("$window $name 왼쪽", left, box.left.value, 1f)
                assertEquals("$window $name 오른쪽", right, box.right.value, 1f)
            }
            // 머리줄과 막대 버튼도 같은 폭의 양 끝에 맞는다.
            assertEquals("$window 목표", left, bounds("목표").left.value, 1f)
            assertEquals("$window 완료 수", right, bounds("0개 완료").right.value, 1f)
            assertEquals("$window 완료", left, bounds("완료").left.value, 1f)
            assertEquals("$window 나중에", right, bounds("나중에").right.value, 1f)
            val jar = compose.onNodeWithTag(FIREFLY_JAR, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("$window 병이 보인다", jar.right > jar.left)
            assertEquals("$window 병 가운데", center, (jar.left + jar.right).value / 2, 1f)
        }
    }

    // 폭 320dp에서 글자가 두 줄이 되는 버튼이 있어도 막대의 세 버튼은 위아래 끝이 같다.
    @Test
    fun barButtonsShareOneHeightWhenALabelWraps() {
        val flow = flowWithCard(first)
        val scale = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.value)) {
                SmallnextTheme { Box(Modifier.requiredWidth(320.dp)) { CoreFlowScreen(flow, true) } }
            }
        }
        waitForText(first.task)
        // 배율 1.5부터는 막대를 고정하지 않고 버튼을 본문에 쌓는다.
        for (value in listOf(1f, 1.3f, 1.49f)) {
            compose.runOnIdle { scale.value = value }
            compose.waitForIdle()
            compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
            val (complete, smaller, defer) = listOf("완료", "더 작게", "나중에").map(::bounds)
            for ((name, box) in listOf("더 작게" to smaller, "나중에" to defer)) {
                assertEquals("배율 $value $name 위", complete.top.value, box.top.value, 1f)
                assertEquals("배율 $value $name 아래", complete.bottom.value, box.bottom.value, 1f)
            }
            // 배율 1.49에서는 글자가 두 줄이 돼 기본 높이(52dp)를 넘는다. 넘지 않으면 이 테스트가 보는 것이 없다.
            if (value == 1.49f) assertTrue("높이 ${smaller.bottom - smaller.top}", (smaller.bottom - smaller.top).value > 60f)
        }
    }

    // 구성 변경(회전 등)으로 화면을 다시 만들어도 대기 요청은 앱 수명의 진행 흐름에서 이어진다.
    @Test
    fun pendingSuggestionSurvivesRecreatingTheScreen() {
        val provider = HeldProvider(Action(first))
        val flow = flow(goalPreparing(provider))
        runBlocking {
            flow.prepareGoal(GoalInput("통계 기초 단원 하나 학습하기"))
            flow.awaitSuggestion()
            flow.confirmGoal("통계 기초 단원 하나 학습하기")
        }
        val restoration = StateRestorationTester(compose)
        restoration.setContent { SmallnextTheme { CoreFlowScreen(flow) } }
        waitForText("첫 행동을 찾고 있어요")
        restoration.emulateSavedInstanceStateRestore()
        waitForText("첫 행동을 찾고 있어요")
        provider.release()
        waitForText(first.task)
        assertEquals(1, provider.requests.get())
    }

    // 행동 결과·초안·카드 상세(#351): 대상·설명과 자료·앞선 결과, 링크 열기, 초안 자동 저장, '남기기', 다음 카드의 빈 입력란
    @Test
    fun cardShowsDetailsSavesDraftAndRecordsResult() {
        val initial = first.copy(targetName = "업무 보고서")
        val next = second.copy(
            targetName = "업무 보고서",
            targetDescription = "이번 주 업무를 적은 문서",
            materialLinks = listOf("https://example.com/report"),
        )
        val third = ProposedAction("보고서 제목 한 줄 정하기", "제목이 적혀 있다", 2)
        val flow = flowWithCard(initial, next, third)
        runBlocking {
            val card = (flow.state.value.screen as ProgressScreen.CurrentAction).card
            flow.recordResult("확인한 기간: 10월 첫째 주", card.id)
            flow.complete(card.id)
            flow.awaitSuggestion()
        }
        show(flow)
        waitForText(next.task)
        // 실행 화면에는 대상과 앞선 결과가 없다. `설명·메모` 시트를 열면 대상 이름이 제목이다.
        for (text in listOf("업무 보고서", "이번 주 업무를 적은 문서", "확인한 기간: 10월 첫째 주")) compose.onAllNodes(hasText(text)).assertCountEquals(0)
        compose.onNode(hasText("설명·메모") and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        waitForText("앞서 남긴 결과")
        assertHeading("업무 보고서")
        compose.onNodeWithText("확인한 기간: 10월 첫째 주").performScrollTo().assertIsDisplayed()
        // 링크는 기기 브라우저로 연다.
        compose.onNodeWithText("이번 주 업무를 적은 문서").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("example.com") and hasContentDescription("링크: example.com")).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("https://example.com/report"), openedLinks)

        // 입력 초안은 결과로 바뀌지 않고 저장된다.
        compose.onNodeWithText("남기기").performScrollTo().assertIsNotEnabled()
        resultField.performScrollTo().performTextInput("보고서 첫 줄 작성")
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '보고서 첫 줄 작성'") == 1L }
        assertEquals(0L, count("SELECT COUNT(*) FROM action_note WHERE NOT is_draft AND body = '보고서 첫 줄 작성'"))

        // 키보드가 열리는 중이면 터치 주입이 키보드에 떨어질 수 있어 클릭 동작을 직접 실행한다.
        compose.onNodeWithText("남기기").performScrollTo().assertIsEnabled().assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("이 행동에 남긴 결과")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("보고서 첫 줄 작성").assertExists()
        resultField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        assertEquals(0L, count("SELECT COUNT(*) FROM action_note WHERE is_draft"))

        // 남은 초안은 이 카드에 남고 다음 카드의 입력란에 섞이지 않는다.
        resultField.performScrollTo().performTextInput("다음 카드에 섞이면 안 되는 초안")
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft") == 1L }
        // 키보드가 열려 있으면 '완료'는 본문 아래쪽에 있다. 터치 주입이 키보드에 떨어지지 않게 클릭 동작을 직접 실행한다.
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        waitForText(third.task)
        // 다른 행동이 되면 시트가 닫힌다. 다시 열면 입력란이 비어 있다.
        compose.waitUntil(5_000) { compose.onAllNodes(resultInput).fetchSemanticsNodes().isEmpty() }
        resultField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithText("앞서 남긴 결과").assertDoesNotExist()
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE is_draft"))
    }

    // 설명·메모 시트는 처음부터 펼쳐져, 작은 화면에서도 끌어올리거나 스크롤하지 않고 입력란과 '남기기'가 보인다.
    @Test
    fun notesSheetOpensWithTheFieldAndRecordButtonVisible() {
        show(flowWithCard(first))
        waitForText(first.task)
        resultField.assertIsDisplayed()
        compose.onNodeWithText("남기기").assertIsDisplayed()
    }

    // '남기기'를 다시 그리기 전에 두 번 눌러도 결과는 하나만 기록된다.
    @Test
    fun doubleTapOnRecordResultRecordsOnce() {
        val flow = flowWithCard(first)
        show(flow)
        waitForText(first.task)
        resultField.performScrollTo().performTextInput("한 번만 남길 결과")
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft") == 1L }
        val click = compose.onNodeWithText("남기기").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            click()
            click()
        }
        // 두 탭의 명령이 차례 대기열에 들어간 뒤, 뒤에 넣은 명령이 끝나면 두 명령 모두 끝났다.
        compose.waitForIdle()
        runBlocking { flow.retrySuggestion() }
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE NOT is_draft"))
        assertEquals(0L, count("SELECT COUNT(*) FROM action_note WHERE is_draft"))
    }

    @Test
    fun recordingFailureIsVisibleEvenWhenDraftIsSaved() {
        val flow = flowWithCard(first)
        show(flow)
        waitForText(first.task)
        resultField.performScrollTo().performTextInput("저장한 초안")
        compose.waitUntil(5_000) { (flow.state.value.screen as? ProgressScreen.CurrentAction)?.card?.draft == "저장한 초안" }
        sql("CREATE TRIGGER reject_result BEFORE INSERT ON action_note WHEN NEW.is_draft = 0 BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        compose.onNodeWithText("남기기").performSemanticsAction(SemanticsActions.OnClick)
        waitForText("저장하지 못했어요. 다시 시도해 주세요.")
        compose.onNodeWithText("입력 다시 저장").assertDoesNotExist()
        sql("DROP TRIGGER reject_result")
        compose.onNodeWithText("남기기").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE NOT is_draft") == 1L }
    }

    @Test
    fun draggingNotesHandleUsesCurrentCardAfterSplit() {
        val flow = flowWithCard(first, small)
        show(flow)
        waitForText(first.task)
        fun dragOpen() {
            compose.onNodeWithTag(NOTES_HANDLE, useUnmergedTree = true).performTouchInput {
                swipeUp(startY = centerY, endY = centerY - 96.dp.toPx())
            }
            waitForText("남기기")
        }
        dragOpen()
        closeNotes()
        compose.onNodeWithText("더 작게").performClick()
        waitForText(small.task)
        dragOpen()
    }

    // 초안 저장 실패: 문구를 보이고 첫 실패만 알린다. 입력은 그대로 두고 '입력 다시 저장'으로 다시 저장한다.
    @Test
    fun draftSaveFailureIsShownAnnouncedOnceAndCanBeRetried() {
        val flow = flowWithCard(first)
        show(flow)
        waitForText(first.task)
        sql("CREATE TRIGGER reject_note BEFORE INSERT ON action_note BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        resultField.performScrollTo().performTextInput("가")
        assertAnnounced("저장하지 못했어요. 다시 시도해 주세요.")
        resultField.performTextReplacement("가나")
        // 화면의 두 번째 저장이 차례 대기열에 들어간 뒤, 뒤에 넣은 저장이 끝나면 그 시도도 끝났다.
        compose.waitForIdle()
        runBlocking { runCatching { flow.updateDraft("가나", (flow.state.value.screen as ProgressScreen.CurrentAction).card.id) } }
        compose.waitForIdle()
        // 같은 안내를 다시 보내면 끝에 보이지 않는 문자가 붙는다. 붙지 않았으면 한 번만 알린 것이다.
        compose.onNodeWithTag(ANNOUNCEMENT).assert(hasContentDescription("저장하지 못했어요. 다시 시도해 주세요."))
        compose.onNodeWithText("저장하지 못했어요. 다시 시도해 주세요.").assertExists()
        resultField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("가나")))

        sql("DROP TRIGGER reject_note")
        compose.onNodeWithText("입력 다시 저장").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '가나'") == 1L }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("저장하지 못했어요. 다시 시도해 주세요.")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("입력 다시 저장").assertDoesNotExist()
    }

    // iOS testRunDoesNotRunCommandWhenDraftSaveFails. 저장하지 못한 입력이 있으면 '완료'가 먼저 다시 저장하고, 실패하면 완료하지 않는다.
    @Test
    fun completeDoesNotRunWhenUnsavedDraftCannotBeSaved() {
        val flow = flowWithCard(first, second)
        show(flow)
        waitForText(first.task)
        sql("CREATE TRIGGER reject_note BEFORE INSERT ON action_note BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        resultField.performScrollTo().performTextInput("다시 볼 메모")
        assertAnnounced("저장하지 못했어요. 다시 시도해 주세요.")

        val complete = compose.onNodeWithText("완료")
        complete.performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        runBlocking { flow.retrySuggestion() }
        compose.waitForIdle()
        assertEquals(first.task, (flow.state.value.screen as ProgressScreen.CurrentAction).card.task)
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))

        sql("DROP TRIGGER reject_note")
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        waitForText(second.task)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '다시 볼 메모'"))
    }

    // 화면을 다시 만들면 복구한 입력을 다시 저장한다. 끝나지 않은 자동 저장이 취소돼도 입력이 DB에 남는다.
    @Test
    fun recreatingTheScreenSavesTheRestoredDraft() {
        val flow = flowWithCard(first)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { SmallnextTheme { CoreFlowScreen(flow) } }
        waitForText(first.task)
        sql("CREATE TRIGGER reject_note BEFORE INSERT ON action_note BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        resultField.performScrollTo().performTextInput("복구할 입력")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("입력 다시 저장")).fetchSemanticsNodes().isNotEmpty() }
        sql("DROP TRIGGER reject_note")

        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '복구할 입력'") == 1L }
        resultField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("복구할 입력")))
    }

    // 자동 저장이 끝나기 전에 '남기기'와 '완료'를 차례로 눌러도 결과가 먼저 기록되고 거부되지 않는다.
    @Test
    fun completeRightAfterRecordResultKeepsTheResult() {
        val flow = flowWithCard(first, second)
        show(flow)
        waitForText(first.task)
        resultField.performScrollTo().performTextInput("완료 전에 남긴 결과")
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft") == 1L }
        val edit = resultField.fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val record = compose.onNodeWithText("남기기").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val complete = compose.onNodeWithText("완료").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        // 다른 스레드가 트랜잭션을 잡고 있는 동안 자동 저장이 끝나지 않는다. 그 사이에 두 버튼을 누른다.
        val holding = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread { database.runInTransaction { holding.countDown(); release.await(10, java.util.concurrent.TimeUnit.SECONDS) } }
            .apply { start() }
        try {
            assertTrue(holding.await(5, java.util.concurrent.TimeUnit.SECONDS))
            compose.runOnUiThread {
                edit(AnnotatedString("완료 전에 남긴 결과."))
                record()
                complete()
            }
            // 세 코루틴이 메인 스레드에서 각자의 대기 지점까지 간다.
            compose.waitForIdle()
        } finally {
            release.countDown()
            holder.join()
        }
        waitForText(second.task)
        compose.waitForIdle()
        runBlocking { flow.retrySuggestion() }
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note n JOIN action a ON a.id = n.action_id WHERE NOT n.is_draft AND a.status = 'done' AND n.body = '완료 전에 남긴 결과.'"))
        assertEquals(0L, count("SELECT COUNT(*) FROM action_note WHERE is_draft"))
    }

    // 시트의 결과 입력란에 초점이 있고 키보드가 열려도 입력란과 '남기기'에 닿는다.
    @Test
    fun keyboardOnResultFieldKeepsRecordReachable() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun shell(command: String) = automation.executeShellCommand(command).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).reader().readText().trim() }
        val previous = shell("settings get secure show_ime_with_hard_keyboard")
        shell("settings put secure show_ime_with_hard_keyboard 1")
        try {
            show(flowWithCard(first))
            waitForText(first.task)
            resultField.performScrollTo().performClick()
            fun imeBottom() = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            compose.waitUntil(10_000) { imeBottom() > 0 }
            resultField.performTextInput("키보드 위 결과")
            compose.onNodeWithText("남기기").performScrollTo().assertIsDisplayed().assertIsEnabled()
        } finally {
            shell(if (previous == "null") "settings delete secure show_ime_with_hard_keyboard" else "settings put secure show_ime_with_hard_keyboard $previous")
        }
    }

    // 최대 글꼴: `설명·메모` 시트의 대상·설명·결과·입력 안내가 잘리지 않고 버튼은 48dp 이상이다.
    @Test
    fun largestFontKeepsCardDetailsAndResultControlsReadable() {
        val flow = flowWithCard(
            first.copy(
                targetName = "업무 보고서",
                targetDescription = "이번 주 업무를 적은 문서",
                materialLinks = listOf("https://example.com/report"),
            ),
        )
        runBlocking {
            val card = (flow.state.value.screen as ProgressScreen.CurrentAction).card
            flow.recordResult("확인한 기간: 10월 첫째 주", card.id)
        }
        show(flow, fontScale = 2f)
        waitForText(first.task)
        compose.onNode(hasText("설명·메모") and hasClickAction()).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        waitForText("이번 주 업무를 적은 문서")
        compose.onNodeWithContentDescription("링크: example.com").performScrollTo().assertHeightIsAtLeast(48.dp)
        for (text in listOf("업무 보고서", "이번 주 업무를 적은 문서", "이 행동에 남긴 결과", "확인한 기간: 10월 첫째 주")) {
            compose.onNodeWithText(text).performScrollTo()
            assertFullyLaidOut(text)
        }
        compose.onNodeWithText("남기기").performScrollTo().assertHeightIsAtLeast(48.dp)
        resultField.performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    // 완료(#485): 불티가 옅어진 뒤 `하나 끝났어요.`가 나오고, 불티 층은 접근성 트리에서 빠진다. 연출이 끝나면 다음 행동이 나온다.
    @Test
    fun completionShowsDoneTextAndEmbersThenTheNextAction() {
        // 병이 보이도록 행동 글이 짧은 행동에서 시작한다(CI 320×640).
        val short = ProposedAction("보고서 파일 열기", "파일이 열린다", 1)
        val flow = flowWithCard(short, second)
        show(flow)
        waitForText(short.task)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            embersShown
        }
        compose.onNodeWithTag(EMBERS, useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        // 연출 중에도 막대는 그 자리에 있지만 누를 수 없다.
        compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
        for (label in listOf("완료", "더 작게", "나중에")) compose.onNode(hasText(label) and hasClickAction()).assertIsNotEnabled()
        // 문구는 불티가 옅어질 때까지 투명하고 그 뒤 페이드로 나온다. 이때 불티는 글 가운데로 모여 첫 글자 자리에는 없다.
        compose.mainClock.advanceTimeBy(doneTextStartMillis - 10)
        assertTrue(brightest(doneFirstLetter()) < .05f)
        compose.mainClock.advanceTimeBy(FireflyMotion.TEXT_FADE_MILLIS + 50L)
        compose.onNodeWithText("하나 끝났어요.").assertIsDisplayed()
        assertTrue(brightest(doneFirstLetter()) > .5f)
        compose.onNodeWithContentDescription("완료한 행동 1개").assertExists()
        compose.mainClock.advanceTimeBy(FireflyMotion.COMPLETE_MILLIS.toLong())
        compose.mainClock.autoAdvance = true
        waitForText(second.task)
        compose.waitUntil(5_000) { !embersShown }
        compose.onAllNodes(hasText("하나 끝났어요.")).assertCountEquals(0)
        compose.onNode(hasText("완료") and hasClickAction()).assertIsEnabled()
    }

    // 완료 뒤 다음 제안을 기다리는 화면으로 바뀐 첫 프레임부터 연출이 시작될 때까지도 막대는 그 자리에 있고,
    // `완료`가 본문에 생기지 않으며, 병이 숨지 않는다. 그래서 연출은 불티가 병으로 들어가는 쪽으로 돈다.
    @Test
    fun completionKeepsTheBarPinnedAndTheJarShownWhileWaitingForTheNextAction() {
        // 병이 보이도록 행동 글이 짧은 행동에서 시작한다(CI 320×640).
        val short = ProposedAction("보고서 파일 열기", "파일이 열린다", 1)
        val provider = ScriptedProvider(Action(short), Action(second), gated = true)
        val flow = flow(goalPreparing(provider))
        runBlocking {
            flow.prepareGoal(GoalInput("분기 업무 보고서 초안 쓰기"))
            flow.awaitSuggestion()
            flow.confirmGoal("분기 업무 보고서 초안 쓰기")
            provider.release()
            flow.awaitSuggestion()
        }
        // 큰 글꼴에서는 막대가 원래 본문에 있다. 기기 설정과 관계없이 보통 글꼴로 본다.
        show(flow, fontScale = 1f)
        waitForText(short.task)
        val jarShown = { compose.onAllNodes(hasTestTag(FIREFLY_JAR), useUnmergedTree = true).fetchSemanticsNodes().any { it.size.height > 0 } }
        assertTrue(jarShown())
        val jars = { compose.onAllNodes(hasTestTag(FIREFLY_JAR), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.distinct() }
        val jarBefore = jars()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { flow.state.value.screen is ProgressScreen.AwaitingNextAction }
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
            compose.onAllNodes(hasText("완료") and hasClickAction()).assertCountEquals(1)
            assertTrue(jarShown())
            embersShown
        }
        // 짧은 문구로 바뀌어도 병은 그 자리에 있다.
        compose.mainClock.advanceTimeBy(FireflyMotion.TEXT_FADE_MILLIS.toLong())
        assertEquals(jarBefore, jars())
        // 다음 행동을 기다리는 동안에도 바탕은 단색으로 바뀌지 않고 그러데이션이다.
        assertNotEquals(FireflyColors.night.toArgb(), backgroundColor())
        provider.release()
        compose.mainClock.autoAdvance = true
        waitForText(second.task)
    }

    // 다음 행동은 글 줄 수가 많으면 완료 화면의 문구보다 위에서 시작한다. 완료 화면이 사라지기 전에는 그 자리에 글자를 그리지 않는다.
    @Test
    fun nextActionIsDrawnOnlyAfterTheCompletionScreenIsGone() {
        val flow = flowWithCard(ProposedAction("보고서 파일 열기", "파일이 열린다", 1), second)
        show(flow, fontScale = 1f)
        waitForText("보고서 파일 열기")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        val box = { text: String -> compose.onAllNodes(hasText(text)).fetchSemanticsNodes().firstOrNull()?.boundsInRoot }
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            box("하나 끝났어요.") != null
        }
        val done = box("하나 끝났어요.")!!
        compose.waitUntil(10_000) {
            compose.mainClock.advanceTimeByFrame()
            // 연출이 시작되기 전 한 프레임 동안 다음 행동이 먼저 나올 수 있다. 연출이 끝난 뒤의 것만 본다.
            box(second.task) != null && !embersShown
        }
        val next = box(second.task)!!
        assertTrue("$next $done", next.top < done.top)
        // 병과 머리줄이 없는 왼쪽에서 다음 행동의 첫 줄을 본다.
        val firstLine = Rect(next.left, next.top, next.left + next.width / 5, minOf(done.top, next.bottom))
        compose.mainClock.advanceTimeBy(Motion.NEXT_CARD_MILLIS / 2 - 10L)
        assertTrue(brightest(firstLine) < .05f)
        compose.mainClock.autoAdvance = true
        waitForText(second.task)
        compose.waitUntil(5_000) { box("하나 끝났어요.") == null }
        compose.waitForIdle()
        assertTrue(brightest(firstLine) > .5f)
    }

    /** 완료를 누른 뒤 문구가 나오기 시작하는 때다. */
    private val doneTextStartMillis = (FireflyMotion.COMPLETE_MILLIS * FireflyMotion.COMPLETE_TEXT).toLong()

    /** `하나 끝났어요.`의 첫 글자가 있는 자리다. */
    private fun doneFirstLetter() = compose.onNodeWithText("하나 끝났어요.").fetchSemanticsNode().boundsInRoot.let { Rect(it.left, it.top, it.left + it.width / 8, it.bottom) }

    /** 화면의 [area]에서 가장 밝은 픽셀의 휘도다. */
    private fun brightest(area: Rect): Float {
        val pixels = compose.onRoot().captureToImage().toPixelMap(area.left.toInt(), area.top.toInt(), area.width.toInt(), area.height.toInt())
        return (0 until pixels.height).maxOf { y -> (0 until pixels.width).maxOf { x -> pixels[x, y].luminance() } }
    }

    // 완료 연출 중에 다른 목표로 옮기면 연출을 끝내고 그 목표의 화면을 바로 보인다.
    @Test
    fun switchingGoalsEndsTheCompletion() {
        val flow = flowWithTwoGoals()
        val other = flow.state.value.goals.first { it.id != flow.state.value.goal?.id }.id
        show(flow)
        waitForText(third.task)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(hasText("하나 끝났어요.")).fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { flow.selectGoal(other) }
        assertCompletionCancelledBeforeItsNaturalEnd()
        compose.mainClock.autoAdvance = true
    }

    // 완료 연출 중에 목표를 중단하면 연출을 끝내고 중단한 목표 화면을 바로 보인다.
    @Test
    fun stoppingTheGoalEndsTheCompletion() {
        val flow = flowWithCard(first, second)
        show(flow)
        waitForText(first.task)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(hasText("하나 끝났어요.")).fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { flow.stopGoal() }
        assertCompletionCancelledBeforeItsNaturalEnd()
        compose.mainClock.autoAdvance = true
    }

    // 병이 숨은 큰 글꼴의 완료: 모션 줄이기처럼 불티 없이 `하나 끝났어요.`만 보인다.
    @Test
    fun hiddenJarCompletionShowsDoneTextWithoutEmbers() {
        val flow = flowWithCard(first, second)
        show(flow, fontScale = 2f)
        waitForText(first.task)
        compose.onNodeWithText("완료").performScrollTo()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            assertFalse(embersShown)
            compose.onAllNodes(hasText("하나 끝났어요.")).fetchSemanticsNodes().isNotEmpty()
        }
        // 짧은 완료 문구 위로 병이 다시 나오지 않는다.
        assertTrue(compose.onAllNodes(hasTestTag(FIREFLY_JAR), useUnmergedTree = true).fetchSemanticsNodes().all { it.size.height == 0 })
        compose.mainClock.advanceTimeBy(REDUCED_COMPLETION_MILLIS + 200)
        compose.mainClock.autoAdvance = true
        waitForText(second.task)
    }

    // 완료 연출 중에 같은 목표의 보류 결과(제안 실패)가 와도 `하나 끝났어요.`는 남고, 보류 화면의 오류는 연출이 끝난 뒤 나온다.
    @Test
    fun onHoldProblemDuringTheCompletionWaitsForItToEnd() {
        // 보류한 행동이 있어 완료 뒤 화면은 보류 중 대기다. 다음 제안은 대본이 없어 실패한다.
        val (flow, provider) = gatedFlowWithCard(Action(second))
        runBlocking {
            flow.deferAction((flow.state.value.screen as ProgressScreen.CurrentAction).card.id)
            provider.release()
            flow.awaitSuggestion()
        }
        show(flow)
        waitForText(second.task)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(hasText("하나 끝났어요.")).fetchSemanticsNodes().isNotEmpty()
        }
        provider.release()
        runBlocking { flow.awaitSuggestion() }
        val status = (flow.state.value.screen as ProgressScreen.OnHold).status as HoldStatus.Problem
        val heading = problemHeading(status.problem)
        val problem = problemAnnouncement(status.problem)
        compose.mainClock.advanceTimeBy(doneTextStartMillis + FireflyMotion.TEXT_FADE_MILLIS)
        compose.onNodeWithText("하나 끝났어요.").assertIsDisplayed()
        compose.onAllNodes(hasText(heading)).assertCountEquals(0)
        assertFalse(problem in currentAnnouncement())
        compose.mainClock.advanceTimeBy(FireflyMotion.COMPLETE_MILLIS.toLong())
        compose.mainClock.autoAdvance = true
        waitForText(heading)
        compose.onAllNodes(hasText("하나 끝났어요.")).assertCountEquals(0)
        assertAnnounced(problem)
    }

    // 대기 화면을 그리기 전에 제안 결과(실패)가 와도 완료를 먼저 알리고, 결과는 연출이 끝난 뒤 읽는다.
    @Test
    fun fastProblemAfterCompletionIsAnnouncedAfterTheCompletion() {
        // 다음 제안은 대본이 없어 바로 실패한다.
        val flow = flowWithCard(first)
        show(flow)
        waitForText(first.task)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        // 완료 명령과 제안은 다른 스레드에서 돈다. 프레임을 넘기지 않고 실패 결과까지 기다려 대기 화면을 그리지 않게 한다.
        compose.waitUntil(5_000) { flow.state.value.screen.problem != null }
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(hasText("하나 끝났어요.")).fetchSemanticsNodes().isNotEmpty()
        }
        val problem = problemAnnouncement(flow.state.value.screen.problem!!)
        compose.mainClock.advanceTimeByFrame()
        assertTrue(currentAnnouncement().startsWith("행동을 완료했어요."))
        assertFalse(problem in currentAnnouncement())
        compose.mainClock.advanceTimeBy(FireflyMotion.COMPLETE_MILLIS.toLong())
        compose.mainClock.autoAdvance = true
        assertAnnounced(problem)
    }

    /** 대기·보류 화면의 오류 제목(원인)이다. */
    private fun problemHeading(problem: SuggestionProblem) = InstrumentationRegistry.getInstrumentation().targetContext.getString(problem.reason)

    /** 대기·보류 화면의 오류 낭독 문장이다(원인과, 있으면 다음 행동). */
    private fun problemAnnouncement(problem: SuggestionProblem) = InstrumentationRegistry.getInstrumentation().targetContext.let {
        val reason = it.getString(problem.reason)
        problem.hint?.let { hint -> it.getString(dev.smallnext.app.R.string.problem_announcement, reason, it.getString(hint)) } ?: reason
    }

    private fun currentAnnouncement() =
        compose.onNodeWithTag(ANNOUNCEMENT).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()

    // 모션 줄이기의 완료: 불티 없이 `하나 끝났어요.`가 바로 보이고 약 1초 뒤 다음 행동이 나온다.
    @Test
    fun reducedMotionCompletionShowsDoneTextWithoutEmbers() {
        val flow = flowWithCard(first, second)
        show(flow, reduceMotion = true)
        waitForText(first.task)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            assertFalse(embersShown)
            compose.onAllNodes(hasText("하나 끝났어요.")).fetchSemanticsNodes().isNotEmpty()
        }
        // 화면 교체 페이드가 끝나면 보인다. 불티가 있을 때처럼 기다리지 않는다.
        compose.mainClock.advanceTimeBy(Motion.NEXT_CARD_MILLIS + 50L)
        assertTrue(brightest(doneFirstLetter()) > .5f)
        compose.mainClock.advanceTimeBy(REDUCED_COMPLETION_MILLIS + 200)
        compose.mainClock.autoAdvance = true
        waitForText(second.task)
        compose.onAllNodes(hasText("하나 끝났어요.")).assertCountEquals(0)
    }

    // AI 대기의 헤매는 반딧불이는 장식이라 접근성 트리에서 빠지고, 대기 문구가 뜻을 전한다.
    @Test
    fun waitingFireflyIsDecorative() {
        val (flow, provider) = gatedFlowWithCard(Action(second))
        show(flow)
        waitForText(first.task)
        compose.onNodeWithText("완료").performSemanticsAction(SemanticsActions.OnClick)
        waitForText("다음 행동을 찾고 있어요")
        compose.onNodeWithText("30초쯤 걸릴 수 있어요").assertExists()
        compose.onNodeWithTag(WAITING_FIREFLY, useUnmergedTree = true).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
        compose.onAllNodes(hasText("하나 끝났어요.")).assertCountEquals(0)
        provider.release()
        waitForText(second.task)
    }

    // 더 작게(#353)

    private val small = ProposedAction("메모 제목만 확인하기", "메모 제목을 읽었다", 1)

    /** 첫 행동을 받은 흐름이다. 이후 결과는 [ScriptedProvider.release]로 하나씩 푼다. */
    private fun gatedFlowWithCard(vararg later: SuggestionCandidate): Pair<ProgressFlow, ScriptedProvider> {
        val provider = ScriptedProvider(Action(first), *later, gated = true)
        val flow = flow(goalPreparing(provider))
        runBlocking {
            flow.prepareGoal(GoalInput("분기 업무 보고서 초안 쓰기"))
            flow.awaitSuggestion()
            flow.confirmGoal("분기 업무 보고서 초안 쓰기")
            provider.release()
            flow.awaitSuggestion()
        }
        return flow to provider
    }

    // 시계를 멈춘 채 한 프레임씩 넘기며 연출이 사라지는지 본다. 연출이 저절로 끝나는 시간(COMPLETE_MILLIS)의 절반 안에 사라져야 취소다.
    // 연출은 이 함수를 부르기 몇 프레임 전에 시작했으므로 절반으로 잡아 자연 종료와 겹치지 않게 한다.
    private fun assertCompletionCancelledBeforeItsNaturalEnd() {
        val start = compose.mainClock.currentTime
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(hasText("하나 끝났어요.")).fetchSemanticsNodes().isEmpty() && !embersShown
        }
        val elapsed = compose.mainClock.currentTime - start
        assertTrue("연출이 ${elapsed}ms 뒤에 사라졌다. 취소가 아니라 저절로 끝났다.", elapsed < FireflyMotion.COMPLETE_MILLIS / 2)
    }

    private val embersShown get() = compose.onAllNodes(hasTestTag(EMBERS), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    // '완료'는 '더 작게' 앞에 있고, 기다리는 동안 움직이지 않으며 '취소'가 '더 작게' 자리에 오지 않는다(#64).
    // 더 작게 불티는 터치를 받지 않고 접근성 트리에서 빠진다. 분할·되돌리기를 TalkBack으로 알린다.
    @Test
    fun smallerKeepsCompleteInPlaceSplitsWithHiddenMotionAndUndoes() {
        val (flow, provider) = gatedFlowWithCard(Action(small))
        show(flow)
        waitForText(first.task)
        val complete = bounds("완료")
        val smaller = bounds("더 작게")
        assertTrue(complete.right <= smaller.left)
        compose.onNodeWithText("더 작게").assertHeightIsAtLeast(48.dp)
        // 되돌릴 분할 원본이 없으면 '되돌리기'가 없다.
        compose.onAllNodes(hasText("되돌리기")).assertCountEquals(0)

        compose.onNodeWithText("더 작게").performClick()
        waitForText("더 작은 행동을 찾고 있어요")
        assertAnnounced("더 작은 행동을 찾고 있어요")
        assertEquals(complete, bounds("완료"))
        assertTrue(bounds("취소").bottom <= complete.top && apart(bounds("취소"), smaller))
        compose.onNodeWithText("취소").assertHeightIsAtLeast(48.dp)

        compose.mainClock.autoAdvance = false
        provider.release()
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            embersShown
        }
        compose.onNodeWithTag(EMBERS, useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        compose.mainClock.advanceTimeBy(FireflyMotion.SMALLER_MILLIS.toLong() + 100)
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5_000) { !embersShown }
        waitForText(small.task)
        assertAnnounced("더 작은 행동으로 나눴어요. ‘${first.task}’의 일부예요. 지금 할 행동: ${small.task}")
        compose.onNodeWithText("원래 ${first.task}").assertIsDisplayed()

        // 안내와 '되돌리기'는 행동 글 아래에 있다.
        assertTrue(bounds(small.task).bottom <= bounds("되돌리기").top)
        compose.onNodeWithText("되돌리기").assertHeightIsAtLeast(48.dp).performClick()
        waitForText(first.task)
        assertAnnounced("나누기 전 행동으로 되돌렸어요. 작은 행동은 나중에 할 행동에 남겼어요. 지금 할 행동: ${first.task}")
        compose.onNodeWithText("나눴던 작은 행동은 나중에 할 행동에 남겼어요. 목표에서 다시 시작할 수 있어요.").assertIsDisplayed()
        assertEquals(1L, count("SELECT COUNT(*) FROM action WHERE status = 'deferred'"))
    }

    // 모션 줄이기면 더 작게 불티를 그리지 않는다.
    @Test
    fun removedAnimationsSkipSplitMotion() {
        val (flow, provider) = gatedFlowWithCard(Action(small))
        show(flow, reduceMotion = true)
        waitForText(first.task)
        compose.onNodeWithText("더 작게").performClick()
        waitForText("더 작은 행동을 찾고 있어요")
        compose.mainClock.autoAdvance = false
        provider.release()
        compose.waitUntil(5_000) {
            compose.mainClock.advanceTimeByFrame()
            assertFalse(embersShown)
            compose.onAllNodes(hasText(small.task)).fetchSemanticsNodes().isNotEmpty()
        }
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            assertFalse(embersShown)
        }
        compose.mainClock.autoAdvance = true
    }

    /** 화면 왼쪽 여백의 바탕색이다. 여백에는 글자와 입력란이 없다. */
    private fun backgroundColor(): Int =
        compose.onRoot().captureToImage().let { image -> image.toPixelMap(0, image.height * 2 / 5, 1, 1)[0, 0].toArgb() }

    // 확인 질문(최대 글꼴): 하단 고정을 풀고 질문으로 초점을 옮긴다. 답은 초안으로 저장되고 막힘 원인으로 보낸다.
    @Test
    fun smallerQuestionUnpinsCommandsTakesFocusAndSendsAnswer() {
        val question = "가장 먼저 막히는 지점은 무엇인가요? 자료를 찾는 일인지 글을 시작하는 일인지 알려 주세요."
        val (flow, provider) = gatedFlowWithCard(Question(question), Action(small))
        show(flow)
        waitForText(first.task)
        compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
        assertNotEquals(FireflyColors.night.toArgb(), backgroundColor())
        compose.onNodeWithText("더 작게").performClick()
        provider.release()
        waitForText(question)
        compose.onAllNodes(hasTestTag(PINNED_COMMANDS)).assertCountEquals(0)
        compose.onNodeWithText(question).assertIsFocused().assertIsDisplayed()
        // 답 입력란의 테두리 대비를 위해 그러데이션 대신 단색 밤을 깐다(WCAG 1.4.11).
        assertEquals(FireflyColors.night.toArgb(), backgroundColor())
        assertHeading(question)
        assertEquals(18f to FontWeight.Bold, textStyle(question))
        // 질문과 같은 말인 이름은 보이지 않고 입력란의 접근성 이름으로만 남는다.
        val field = compose.onNode(hasSetTextAction() and hasText("가장 먼저 막히는 지점"))
        compose.onAllNodes(hasText("가장 먼저 막히는 지점") and !hasSetTextAction(), useUnmergedTree = true).assertCountEquals(0)
        assertEquals(12f, (field.getUnclippedBoundsInRoot().top - bounds(question).bottom).value, 1f)
        field.performTextInput("자료 위치를 모름")
        compose.waitUntil(5_000) { flow.state.value.suggestionInput?.text == "자료 위치를 모름" }
        compose.onNodeWithText("답하기").assertHeightIsAtLeast(48.dp).performScrollTo().clickAfterTyping()
        waitForText("더 작은 행동을 찾고 있어요")
        provider.release()
        waitForText(small.task)
        assertEquals("자료 위치를 모름", provider.requests.last().blocker)
    }

    // 최대 글꼴: 더 작게 상태와 질문이 본문에서 잘리지 않고 48dp 이상이다.
    @Test
    fun largestFontKeepsSmallerStatesInBody() {
        val question = "가장 먼저 막히는 지점은 무엇인가요?"
        val (flow, provider) = gatedFlowWithCard(SuggestionCandidate.Question(question))
        show(flow, fontScale = 2f)
        waitForText(first.task)
        compose.onAllNodes(hasTestTag(PINNED_COMMANDS)).assertCountEquals(0)
        compose.onNodeWithText("더 작게").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        waitForText("더 작은 행동을 찾고 있어요")
        compose.onNodeWithText("더 작은 행동을 찾고 있어요", useUnmergedTree = true).performScrollTo()
        assertFullyLaidOut("더 작은 행동을 찾고 있어요", unmerged = true)
        provider.release()
        waitForText(question)
        assertFullyLaidOut(question)
        compose.onNodeWithText("답하기").performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    // '더 작게'와 '되돌리기'도 '완료'처럼 카드를 바꾸기 전에 아직 저장하지 않은 결과 초안을 저장한다.
    @Test
    fun smallerAndUndoSaveTheVisibleDraftFirst() {
        val (flow, provider) = gatedFlowWithCard(Action(small))
        show(flow)
        waitForText(first.task)
        val setText = resultField.fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val makeSmaller = compose.onNodeWithText("더 작게").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread {
            setText(AnnotatedString("원본 초안"))
            makeSmaller()
        }
        provider.release()
        waitForText(small.task)
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '원본 초안'"))

        resultField.performTextInput("작은 초안")
        val undo = compose.onNodeWithText("되돌리기").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { undo() }
        waitForText(first.task)
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '작은 초안'"))
    }

    // 보낼 수 없는 길이의 답은 저장하지 않고 이유를 보이고 읽힌다. 작성 중인 답은 남는다.
    @Test
    fun tooLongAnswerShowsGuidanceAndKeepsTheDraft() {
        val question = "가장 먼저 막히는 지점은 무엇인가요?"
        val (flow, provider) = gatedFlowWithCard(Question(question))
        runBlocking { flow.makeSmaller() }
        provider.release()
        runBlocking { flow.awaitSuggestion() }
        show(flow)
        waitForText(question)
        val long = "가".repeat(1_000)
        compose.onNode(hasSetTextAction() and hasText("가장 먼저 막히는 지점")).performTextReplacement(long)
        compose.onNodeWithText("답하기").performScrollTo().clickAfterTyping()
        val message = "답이 너무 길어요. 조금 줄여 주세요. 적은 내용은 그대로 있어요."
        assertAnnounced(message)
        compose.onNodeWithText(message).performScrollTo().assertIsDisplayed()
        assertEquals(long, flow.state.value.suggestionInput?.text)
        assertEquals(SmallerStatus.Question(question), (flow.state.value.screen as ProgressScreen.CurrentAction).smaller)
    }

    // 나중에·보류 중·다시 시작(#354, #486)

    private fun openMenuAndDefer() {
        compose.onNodeWithText("나중에").assertHeightIsAtLeast(48.dp).clickAfterTyping()
    }

    // '나중에'로 보류하면 대기 → 보류 중을 알리고, '다시 시작'은 할 일과 함께 읽히며 48dp 이상이다.
    @Test
    fun deferShowsOnHoldAndResumeIsReadWithTheTask() {
        val (flow, provider) = gatedFlowWithCard(NoAction, Action(second))
        show(flow)
        waitForText(first.task)
        openMenuAndDefer()
        waitForText("다음 행동을 찾고 있어요")
        assertAnnounced("나중에 할 행동으로 옮겼어요. 다음 행동을 찾고 있어요")
        // 보류는 완료가 아니다. `하나 끝났어요.`가 나오지 않는다.
        compose.onAllNodes(hasText("하나 끝났어요.")).assertCountEquals(0)
        assertHeading("다음 행동을 찾고 있어요")
        assertHeading("나중에 할 행동")
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))

        provider.release()
        waitForText("미뤄 둔 행동만 남았어요")
        assertAnnounced("미뤄 둔 행동만 남았어요")
        // 다른 행동이 없으면 화면 제목이 목록의 제목을 겸한다. 소제목이 겹치지 않고 `하나 끝났어요.`도 없다.
        assertHeading("미뤄 둔 행동만 남았어요")
        compose.onAllNodes(hasText("나중에 할 행동")).assertCountEquals(0)
        compose.onAllNodes(hasText("다음 행동을 찾고 있어요")).assertCountEquals(0)
        compose.onAllNodes(hasText("하나 끝났어요.")).assertCountEquals(0)
        // 조건은 글로는 조건만 보이고 '끝나면'과 함께 읽힌다.
        compose.onNode(hasText(first.doneWhen) and hasContentDescription("끝나면 ${first.doneWhen}")).assertIsDisplayed()
        compose.onNodeWithText("다른 행동 찾기").assertHeightIsAtLeast(48.dp)
        val resume = compose.onNode(hasContentDescription("다시 시작: ${first.task}"))
        resume.assertHeightIsAtLeast(48.dp)
        // 다른 목표로 자동 이동하지 않는다.
        assertEquals(1L, count("SELECT COUNT(*) FROM goal"))

        resume.performScrollTo().performClick()
        compose.waitUntil(5_000) { flow.state.value.screen is ProgressScreen.CurrentAction }
        assertAnnounced("나중에 할 행동을 다시 시작했어요. 지금 할 행동: ${first.task}")
        assertEquals(0L, count("SELECT COUNT(*) FROM action WHERE status = 'deferred'"))
    }

    // 목표 시트에서 '다시 시작'하면 하던 행동이 나중에 할 행동으로 가고, 그 행동의 보이는 초안을 먼저 저장한다.
    @Test
    fun goalViewResumesDeferredActionAfterSavingTheVisibleDraft() {
        val (flow, provider) = gatedFlowWithCard(Action(second))
        show(flow)
        waitForText(first.task)
        openMenuAndDefer()
        waitForText("다음 행동을 찾고 있어요")
        provider.release()
        waitForText(second.task)
        assertAnnounced("지금 할 행동: ${second.task}")

        val setText = resultField.fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        compose.runOnUiThread { setText(AnnotatedString("대체 행동 초안")) }
        openGoalView()
        waitForText("나중에 할 행동")
        assertHeading("나중에 할 행동")
        compose.onNode(hasContentDescription("다시 시작: ${first.task}")).assertHeightIsAtLeast(48.dp).performScrollTo().performClick()
        waitForSheetTitleGone("목표")
        waitForText(first.task)
        assertAnnounced("나중에 할 행동을 다시 시작했어요. 하던 행동은 나중에 할 행동으로 옮겼어요. 지금 할 행동: ${first.task}")
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '대체 행동 초안'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action WHERE status = 'deferred' AND task = '${second.task}'"))
    }

    // 최대 글꼴: 보류 중 화면의 문장이 잘리지 않고 버튼이 48dp 이상이다.
    @Test
    fun largestFontKeepsOnHoldReadable() {
        val (flow, provider) = gatedFlowWithCard(NoAction)
        runBlocking {
            flow.deferAction()
            provider.release()
            flow.awaitSuggestion()
        }
        show(flow, fontScale = 2f)
        waitForText("미뤄 둔 행동만 남았어요")
        for (text in listOf("미뤄 둔 행동만 남았어요", first.task, first.doneWhen)) {
            compose.onNodeWithText(text).performScrollTo()
            assertFullyLaidOut(text)
        }
        compose.onNodeWithText("다른 행동 찾기").performScrollTo().assertHeightIsAtLeast(48.dp)
        assertFullyLaidOut("다른 행동 찾기", unmerged = true)
        compose.onNode(hasContentDescription("다시 시작: ${first.task}")).performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    // 목표 확인 중 오류는 화면처럼 목표 정리를 말하는 원인을 읽고, 화면에 본문이 있으면 이어 읽는다. 사용 한도는 다시 채워지는 때를 이어 읽는다.
    @Test
    fun goalPreparationProblemAnnouncesReasonAndNextStep() {
        val resources = context.resources
        val preparing = ProgressScreen.PreparingGoal(null, null, null)
        fun announced(failure: SuggestionFailure) =
            announcement(preparing, ProgressScreen.PreparingGoal(null, null, SuggestionProblem.Failure(failure)), emptyList(), emptyList(), resources)
        assertEquals("인터넷 연결이 끊겼어요", announced(SuggestionFailure.CONNECTION_LOST))
        assertEquals("목표를 정리하지 못했어요", announced(SuggestionFailure.FAILED))
        assertEquals("지금은 행동을 받을 수 없어요. 적어 둔 목표와 행동은 그대로 있어요. 잠시 뒤 다시 시도해 주세요.", announced(SuggestionFailure.UNAVAILABLE))
        assertEquals("사용 한도를 다 썼어요. 한도가 다시 채워지면 이어서 받을 수 있어요.", announced(SuggestionFailure.BUDGET_LIMIT))
    }

    // 보류 직후 대체 행동이 한 프레임 안에 오면 보류 중 화면을 건너뛴다. 그때도 다시 시작이 아니라 나중에를 알린다.
    @Test
    fun deferAnnouncedWhenReplacementSkipsOnHold() {
        val old = ActionCard(1, first.task, first.doneWhen, first.estimatedMinutes)
        val replacement = ActionCard(2, second.task, second.doneWhen, second.estimatedMinutes)
        val resources = context.resources
        assertEquals(
            "나중에 할 행동으로 옮겼어요. 지금 할 행동: ${second.task}",
            announcement(ProgressScreen.CurrentAction(old), ProgressScreen.CurrentAction(replacement), emptyList(), listOf(old), resources),
        )
        // 바뀌기 전에도 보류였던 행동이 현재 행동이 되면 재개다.
        assertEquals(
            "나중에 할 행동을 다시 시작했어요. 하던 행동은 나중에 할 행동으로 옮겼어요. 지금 할 행동: ${old.task}",
            announcement(ProgressScreen.CurrentAction(replacement), ProgressScreen.CurrentAction(old), listOf(old), listOf(replacement), resources),
        )
    }

    // 여러 목표(#355). iOS 대응: ProgressFlowTests의 목표 전환·수정·중단·삭제 사례. 흐름 규칙은 ProgressFlowTest가 확인한다.

    private val third = ProposedAction("제목 한 줄 정하기", "제목이 적혀 있다", 2)
    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val firstGoal = "분기 업무 보고서 초안 쓰기"
    private val secondGoal = "화분 옮기기"

    private fun ProgressFlow.currentCard() = (state.value.screen as ProgressScreen.CurrentAction).card

    /**
     * 목표 둘을 만든 흐름이다. 첫째 목표는 행동 [first]를 완료해 [second]가 현재 행동이다.
     * 둘째 목표 '화분 옮기기'는 현재 행동 [third]이고 선택돼 있다.
     */
    private fun flowWithTwoGoals(): ProgressFlow {
        val flow = flow(goalPreparing(ScriptedProvider(Action(first), Action(second), Action(third))))
        runBlocking {
            flow.prepareGoal(GoalInput(firstGoal))
            flow.awaitSuggestion()
            flow.confirmGoal(firstGoal)
            flow.awaitSuggestion()
            flow.complete(flow.currentCard().id)
            flow.awaitSuggestion()
            flow.startNewGoal()
            flow.prepareGoal(GoalInput(secondGoal))
            flow.awaitSuggestion()
            flow.confirmGoal(secondGoal)
            flow.awaitSuggestion()
        }
        return flow
    }

    private fun goalIds(flow: ProgressFlow) = flow.state.value.goals.map { it.id }

    /** 머리줄의 '목표'로 목표 시트를 연다. */
    private fun openGoalList() {
        closeNotes()
        goalButton.performScrollTo().clickAfterTyping()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("목표") and isHeading).fetchSemanticsNodes().size == 1 }
    }

    /** 목표 시트는 하나다(#486). 목록과 선택한 목표 보기가 같은 시트에 있다. */
    private fun openGoalView() = openGoalList()

    private fun waitForSheetTitleGone(title: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(title) and isHeading).fetchSemanticsNodes().isEmpty() }

    private fun goalRow(statement: String) = compose.onNode(hasText(statement) and hasClickAction())

    private fun pressBack() {
        compose.waitForIdle()
        // 키는 초점을 가진 창으로 간다. 막 열린 대화상자·시트가 아직 초점을 받지 못했으면 그 아래 창이 키를 받아 엉뚱한 창이 닫힌다(#470).
        compose.waitUntil("맨 위 창(막 연 대화상자·시트)이 5초 안에 초점을 받지 못했다. 뒤로 키가 아래 창으로 갈 수 있다", 5_000) { topWindowHasFocus() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    }

    // 이 프로세스에서 가장 나중에 붙은 창이 초점을 가졌는지 본다. API 29 미만에서는 창 목록을 읽을 수 없어 확인하지 않는다.
    private fun topWindowHasFocus(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        var focused = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            focused = WindowInspector.getGlobalWindowViews().lastOrNull()?.hasWindowFocus() == true
        }
        return focused
    }

    // 목표 시트: 선택한 목표와 다른 목표의 완료한 행동 수·중단 상태가 보이고 읽힌다. 행과 버튼은 48dp 이상이다.
    @Test
    fun goalListShowsCompletedCountSelectionAndStoppedState() {
        val flow = flowWithTwoGoals()
        val firstId = goalIds(flow).first()
        runBlocking {
            flow.selectGoal(firstId)
            flow.stopGoal()
            flow.selectGoal(goalIds(flow).last())
        }
        show(flow)
        waitForText(third.task)
        openGoalList()
        // 선택한 목표는 문구가 제목이고 완료 수가 그 아래에 있다. 머리줄의 완료 수와 두 곳이다.
        assertHeading(secondGoal)
        compose.onAllNodes(hasText("0개 완료") and hasContentDescription("완료한 행동 0개")).assertCountEquals(2)
        // 다른 목표는 문구·중단·완료 수가 한 번에 읽힌다.
        assertHeading("다른 목표")
        goalRow(firstGoal).assertHeightIsAtLeast(48.dp).assert(hasText("중단 · 1개 완료")).assert(hasContentDescription("$firstGoal, 중단, 완료한 행동 1개"))
        compose.onAllNodes(hasText(secondGoal) and hasClickAction()).assertCountEquals(0)
        compose.onNodeWithText("새 목표").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("닫기").assertHeightIsAtLeast(48.dp)
    }

    // 목표가 없으면 안내를 보이고, '새 목표'는 시트를 닫는다.
    @Test
    fun goalListWithoutGoalsShowsEmptyMessage() {
        val flow = flow(UnavailableSuggestionProvider)
        show(flow)
        compose.onAllNodes(hasText("목표") and isHeading).assertCountEquals(0)
        openGoalList()
        compose.onNodeWithText("저장한 목표가 없어요.").assertIsDisplayed()
        compose.onNodeWithText("새 목표").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
    }

    // 목록에서 고르면 그 목표의 화면으로 바뀌고 시트가 닫힌다. 각 목표의 결과 입력 초안은 그대로 남는다.
    @Test
    fun selectingGoalSwitchesScreenAndKeepsEachGoalsDraft() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        resultField.performScrollTo().performTextInput("화분 초안")
        compose.waitUntil(5_000) { flow.currentCard().draft == "화분 초안" }
        val secondId = goalIds(flow).last()

        openGoalList()
        goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText(second.task)
        assertAnnounced("지금 할 행동: ${second.task}")
        assertEquals(goalIds(flow).first(), flow.state.value.goal?.id)
        resultField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))

        openGoalList()
        goalRow(secondGoal).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText(third.task)
        assertEquals(secondId, flow.state.value.goal?.id)
        resultField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("화분 초안")))
    }

    // 새 목표 입력은 목표를 옮겨 다녀도 남는다.
    @Test
    fun newGoalInputSurvivesSwitchingGoalsInTheScreen() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        openGoalList()
        compose.onNodeWithText("새 목표").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText("무엇을 이루고 싶나요?")
        compose.onNode(hasSetTextAction() and hasText("목표 한 문장")).performTextInput("아직 제출하지 않은 목표")
        compose.waitUntil(5_000) { flow.state.value.goalInput.statement == "아직 제출하지 않은 목표" }

        openGoalList()
        goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText(second.task)

        openGoalList()
        compose.onNodeWithText("새 목표").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText("무엇을 이루고 싶나요?")
        compose.onNode(hasSetTextAction() and hasText("아직 제출하지 않은 목표")).assertExists()
    }

    // TalkBack: 시트 제목과 선택한 목표의 문구·'다른 목표'는 heading이다.
    @Test
    fun goalSheetsMarkTitleAndSectionsAsHeadings() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        openGoalList()
        compose.onNodeWithText("닫기").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")

        openGoalView()
        for (section in listOf(secondGoal, "다른 목표")) assertHeading(section)
        compose.onNodeWithText("끝나면 $secondGoal").assertExists()
        compose.onNode(hasContentDescription("목표 중단")).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("목표 삭제").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("문구 수정").assertHeightIsAtLeast(48.dp)
    }

    // 문구만 고친다. 현재 행동·완료 조건·진행은 그대로다. 빈 문구는 저장할 수 없다.
    @Test
    fun goalViewEditsOnlyTheStatement() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        val before = flow.currentCard()
        openGoalView()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("문구 수정")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("문구 수정").performSemanticsAction(SemanticsActions.OnClick)
        val field = compose.onNode(hasSetTextAction() and hasText("목표 문구"))
        field.performTextReplacement("")
        compose.onNodeWithText("문구 저장").assertIsNotEnabled()
        field.performTextReplacement("화분을 베란다로 옮기기")
        compose.onNodeWithText("문구 저장").assertIsEnabled().assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { flow.state.value.goal?.statement == "화분을 베란다로 옮기기" }
        // 저장하면 수정 모드가 끝나 '문구 수정'이 다시 보인다.
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("문구 수정")).fetchSemanticsNodes().size == 1 }
        assertHeading("화분을 베란다로 옮기기")
        assertEquals(before, flow.currentCard())
        assertEquals(2L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action WHERE status = 'current' AND task = '${third.task}'"))
    }

    // 목표 중단: 안내를 읽어 주고 마지막 행동·결과·입력 초안을 보여준다. 더 진행하는 버튼은 없다. 기록은 남는다.
    @Test
    fun stoppingGoalShowsArchivedRecordsAndNoFurtherProgress() {
        val flow = flowWithTwoGoals()
        runBlocking {
            flow.recordResult("보관할 결과", flow.currentCard().id)
            flow.updateDraft("보관할 초안", flow.currentCard().id)
        }
        show(flow)
        waitForText(third.task)
        openGoalView()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("목표 중단") and hasClickAction()).fetchSemanticsNodes().size == 1 }
        compose.onNode(hasContentDescription("목표 중단") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitForText("진행 상태와 입력·기록을 보관했어요.")
        waitForSheetTitleGone("목표")
        assertAnnounced("목표를 중단했어요. 기록은 보관했어요.")
        assertHeading("중단한 목표")
        for (section in listOf("마지막 행동", "이 행동에 남긴 결과", "입력 초안")) assertHeading(section)
        compose.onNodeWithText(third.task).assertExists()
        compose.onNodeWithText("보관할 결과").assertExists()
        compose.onNodeWithText("보관할 초안").assertExists()
        for (text in listOf("완료", "더 작게")) compose.onAllNodes(hasText(text) and hasClickAction()).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription("더 보기")).assertCountEquals(0)
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE body = '보관할 결과' AND NOT is_draft"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE body = '보관할 초안' AND is_draft"))
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))

        // 이미 중단했으므로 목표 시트에 '중단' 버튼이 없다.
        openGoalView()
        compose.onAllNodes(hasContentDescription("목표 중단") and hasClickAction()).assertCountEquals(0)
    }

    // 삭제는 확인 대화상자를 거친다. 취소하면 아무것도 지우지 않는다. 삭제하면 다른 목표와 새 목표 입력이 남는다.
    @Test
    fun deletingGoalAsksConfirmationAndKeepsOtherGoalAndNewInput() {
        val flow = flowWithTwoGoals()
        runBlocking {
            val secondId = goalIds(flow).last()
            flow.startNewGoal()
            flow.updateGoalInput(GoalInput("아직 제출하지 않은 목표"))
            flow.selectGoal(secondId)
        }
        show(flow)
        waitForText(third.task)
        openGoalView()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("목표 삭제")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("목표 삭제").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("목표를 삭제할까요?")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("‘$secondGoal’의 행동·결과·입력·완료 기록을 지워요. 삭제 후에는 복구할 수 없어요.").assertExists()
        compose.onNodeWithText("삭제").assertHeightIsAtLeast(48.dp)
        compose.onNode(hasText("취소") and hasClickAction()).assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("목표를 삭제할까요?")).fetchSemanticsNodes().isEmpty() }
        assertEquals(2L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(third.task, flow.currentCard().task)

        compose.onNodeWithContentDescription("목표 삭제").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("목표를 삭제할까요?")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("삭제").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText("무엇을 이루고 싶나요?")
        assertEquals(1L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(1, flow.state.value.goals.size)
        assertEquals(firstGoal, flow.state.value.goals.single().statement)
        compose.onNode(hasSetTextAction() and hasText("아직 제출하지 않은 목표")).assertExists()
        // 삭제 뒤 다른 목표를 골라도 목표 시트가 저절로 열리지 않는다.
        openGoalList()
        goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText(second.task)
        compose.onAllNodes(hasText("목표") and isHeading).assertCountEquals(0)
    }

    // 시스템 뒤로 가기는 대화상자를 먼저, 그다음 시트를 닫는다. 진행 상태는 바뀌지 않는다. 목표 시트 하나다.
    @Test
    fun systemBackClosesDialogThenSheetsWithoutChangingProgress() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        val before = flow.state.value
        val rows = count("SELECT COUNT(*) FROM goal") to count("SELECT COUNT(*) FROM action")

        openGoalList()
        pressBack()
        waitForSheetTitleGone("목표")
        assertEquals(before, flow.state.value)

        openGoalView()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("목표 삭제")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithContentDescription("목표 삭제").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("목표를 삭제할까요?")).fetchSemanticsNodes().size == 1 }
        pressBack()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("목표를 삭제할까요?")).fetchSemanticsNodes().isEmpty() }
        // 대화상자만 닫히고 시트는 남는다.
        compose.onAllNodes(hasText("목표") and isHeading).assertCountEquals(1)
        assertEquals(before, flow.state.value)
        pressBack()
        waitForSheetTitleGone("목표")
        assertEquals(before, flow.state.value)
        assertEquals(rows, count("SELECT COUNT(*) FROM goal") to count("SELECT COUNT(*) FROM action"))
        compose.onNodeWithText(third.task).assertIsDisplayed()
    }

    // 최대 글꼴: 목표 시트·삭제 확인의 글자가 잘리지 않고 버튼이 48dp 이상이다.
    @Test
    fun largestFontKeepsGoalSheetsReadable() {
        val flow = flowWithTwoGoals()
        compose.activity.setFontScale(2f)
        show(flow)
        waitForText(third.task)
        openGoalList()
        for (text in listOf(secondGoal, "다른 목표", firstGoal, "1개 완료")) {
            compose.onAllNodes(hasText(text), useUnmergedTree = true).onFirst().performScrollTo()
            assertFullyLaidOut(text, unmerged = true)
        }
        compose.onNodeWithText("새 목표").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("닫기").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("닫기").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")

        openGoalView()
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("목표 삭제")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("닫기").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription("목표 삭제").performScrollTo().assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("목표를 삭제할까요?")).fetchSemanticsNodes().size == 1 }
        val message = "‘$secondGoal’의 행동·결과·입력·완료 기록을 지워요. 삭제 후에는 복구할 수 없어요."
        compose.onNodeWithText(message).assertExists()
        assertFullyLaidOut(message, unmerged = true)
        compose.onNodeWithText("삭제").assertHeightIsAtLeast(48.dp)
    }

    // 낮은 창(가로 화면)에서도 버튼 세 개가 스크롤 없이 아래 한 줄에 보인다. 손잡이와 힌트는 자리를 차지하지 않는다.
    // 더 작게를 기다리는 동안 상태 줄이 버튼 위에 나와도 버튼은 움직이지 않는다.
    @Test
    fun shortWindowPinsTheCommandsInOneRow() {
        compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        val (flow, provider) = gatedFlowWithCard(Action(small))
        show(flow, fontScale = 1f, smallerHint = SmallerHint(hintPreferences))
        waitForText(first.task)
        compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
        compose.onNodeWithTag(NOTES_HANDLE, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(hintText).assertDoesNotExist()
        // 보이지 않은 힌트는 본 것으로 치지 않는다.
        assertFalse(SmallerHint(hintPreferences).seen)
        // 윤곽 버튼이 하단 막대에 있으므로 바탕은 세로 화면과 같은 그러데이션이다.
        assertNotEquals(FireflyColors.night.toArgb(), backgroundColor())
        val labels = listOf("완료", "더 작게", "나중에")
        val before = labels.map(::bounds)
        for ((label, box) in labels.zip(before)) {
            assertFullyVisible(label)
            assertEquals(label, before[0].top.value, box.top.value, 1f)
            assertEquals(label, 52f, (box.bottom - box.top).value, 1f)
        }
        assertEquals(1.6f, (before[0].right - before[0].left) / (before[1].right - before[1].left), .02f)
        // 행동 글과 `설명·메모`는 막대 위 본문에서 볼 수 있다.
        compose.onNodeWithText(first.task).assertIsDisplayed()
        compose.onNode(hasText("설명·메모") and hasClickAction()).performScrollTo().assertIsDisplayed()

        compose.onNodeWithText("더 작게").performClick()
        waitForText("더 작은 행동을 찾고 있어요")
        assertFullyVisible("취소")
        assertEquals(before, labels.map(::bounds))
        provider.release()
        waitForText(small.task)
        assertEquals(before, labels.map(::bounds))
    }

    // 좁고 낮은 창(접이식 커버 화면, 창 나누기)에서도 막대 버튼의 글자가 한 줄로 온전히 보인다.
    @Test
    fun narrowShortWindowKeepsPinnedLabelsOnOneLine() {
        val flow = flowWithCard(first)
        compose.setContent {
            val density = LocalDensity.current
            val window = object : WindowInfo {
                override val isWindowFocused = true
                override val containerSize = with(density) { IntSize(320.dp.roundToPx(), 400.dp.roundToPx()) }
            }
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1f), LocalWindowInfo provides window) {
                SmallnextTheme { Box(Modifier.requiredWidth(320.dp)) { CoreFlowScreen(flow, true) } }
            }
        }
        waitForText(first.task)
        compose.onNodeWithTag(PINNED_COMMANDS).assertExists()
        compose.onNodeWithTag(NOTES_HANDLE, useUnmergedTree = true).assertDoesNotExist()
        for (label in listOf("완료", "더 작게", "나중에")) assertFullyLaidOut(label, unmerged = true, singleLine = true)
    }

    /** 화면이나 스크롤 영역에 가려진 부분이 없다. `boundsInRoot`는 가려진 부분을 뺀 크기다. */
    private fun assertFullyVisible(text: String) {
        val node = compose.onNode(hasText(text) and hasClickAction()).fetchSemanticsNode()
        assertEquals(text, node.size.height.toFloat(), node.boundsInRoot.height, 1f)
        assertEquals(text, node.size.width.toFloat(), node.boundsInRoot.width, 1f)
    }

    // 낮은 창(가로 화면)에서는 목표 시트가 처음부터 끝까지 펼쳐져 '중단'과 '삭제'를 온전히 볼 수 있다. 반만 펼치면 제목이 화면 절반 아래에 있다.
    @Test
    fun shortWindowOpensTheGoalSheetFullySoItsCommandsAreReachable() {
        compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        assertGoalSheetOpensFully()
    }

    // 높은 창이라도 큰 글꼴이면 반만 펼친 시트에서 '중단'과 '삭제'가 잘린다. 처음부터 끝까지 펼친다.
    @Test
    fun largestFontOpensTheGoalSheetFullySoItsCommandsAreReachable() {
        compose.activity.setFontScale(2f)
        assertGoalSheetOpensFully()
    }

    private fun assertGoalSheetOpensFully() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        openGoalView()
        compose.waitForIdle()
        val title = compose.onNode(hasText("목표") and isHeading).getUnclippedBoundsInRoot()
        assertTrue("제목 $title", title.top.value < compose.activity.resources.configuration.screenHeightDp / 2f)
        for (command in listOf("목표 중단", "목표 삭제")) {
            val node = compose.onNode(hasContentDescription(command) and hasClickAction()).performScrollTo().fetchSemanticsNode()
            // boundsInRoot는 화면과 스크롤 영역에 가려진 부분을 뺀 크기다.
            assertEquals(command, node.size.height.toFloat(), node.boundsInRoot.height, 1f)
            assertEquals(command, node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        }
    }

    // 연필은 누르는 영역이 48dp이고, 보이는 선의 오른쪽 끝이 본문 오른쪽 끝에 닿는다. 그림 24칸 가운데 오른쪽 4칸은 비어 있다.
    @Test
    fun pencilLineTouchesTheContentEdge() {
        show(flowWithTwoGoals())
        waitForText(third.task)
        openGoalView()
        val button = compose.onNode(hasContentDescription("문구 수정") and hasClickAction())
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        val icon = compose.onNodeWithContentDescription("문구 수정", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val line = icon.right - (icon.right - icon.left) * (4 / 24f)
        assertEquals(button.right.value, line.value, 1f)
        assertEquals(compose.onNodeWithContentDescription("목표 삭제").getUnclippedBoundsInRoot().right.value, line.value, 1f)
    }

    // 목표 시트의 '닫기'는 iOS 시트와 같다. 48dp 이상이고 누르면 시트만 닫으며 진행 상태를 바꾸지 않는다.
    @Test
    fun goalViewHasACloseButtonThatLeavesProgressUnchanged() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        val before = flow.state.value
        openGoalView()
        compose.onNodeWithText("닫기").assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        assertEquals(before.screen, flow.state.value.screen)
        assertEquals(before.goal?.id, flow.state.value.goal?.id)
        assertEquals(2L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(0L, count("SELECT COUNT(*) FROM goal WHERE status = 'stopped'"))
    }

    /** 목표를 옮기거나 중단하는 명령(goalCommand)은 보이는 카드의 저장하지 못한 입력을 먼저 저장한다. 둘째 목표의 현재 행동에서 초안 '가'가 저장된 뒤 고친 '가나'가 저장되지 않은 상태로 만든다. [rejecting]이면 저장을 계속 막는다. */
    private fun leaveUnsavedDraft(rejecting: Boolean) {
        resultField.performScrollTo().performTextInput("가")
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '가'") == 1L }
        sql("CREATE TRIGGER reject_draft_update BEFORE UPDATE ON action_note BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        resultField.performTextReplacement("가나")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("입력 다시 저장")).fetchSemanticsNodes().isNotEmpty() }
        if (!rejecting) sql("DROP TRIGGER reject_draft_update")
    }

    private val savedDraftCount get() = count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '가나'")

    @Test
    fun selectingGoalSavesTheUnsavedDraftFirst() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        leaveUnsavedDraft(rejecting = false)
        assertEquals(0L, savedDraftCount)
        openGoalList()
        goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText(second.task)
        assertEquals(1L, savedDraftCount)
    }

    @Test
    fun startingNewGoalSavesTheUnsavedDraftFirst() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        leaveUnsavedDraft(rejecting = false)
        openGoalList()
        compose.onNodeWithText("새 목표").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText("무엇을 이루고 싶나요?")
        assertEquals(1L, savedDraftCount)
    }

    @Test
    fun stoppingGoalSavesTheUnsavedDraftFirstAndArchivesIt() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        leaveUnsavedDraft(rejecting = false)
        openGoalView()
        compose.onNode(hasContentDescription("목표 중단") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitForText("진행 상태와 입력·기록을 보관했어요.")
        waitForSheetTitleGone("목표")
        assertEquals(1L, savedDraftCount)
        compose.onNodeWithText("가나").assertExists()
    }

    /**
     * 저장 실패로 막힌 명령을 누르고, 그 실패 처리가 끝날 때까지 기다린다. 화면의 명령 잠금과 입출력 코루틴은 흐름의 순서 장벽
     * (retrySuggestion)이 기다려 주지 않으므로, 명령은 실패 표시를 지우고 시작해 실패하면 안내를 다시 보낸다는 점을 신호로 쓴다.
     * 같은 문장이 이어지면 보이지 않는 문자가 붙어 값이 바뀐다. 누르기 전 값에서 바뀔 때까지 기다린 뒤 장벽을 지난다.
     */
    private fun clickBlockedCommand(flow: ProgressFlow, click: () -> Unit) {
        val before = announcedText()
        click()
        compose.waitUntil(5_000) { announcedText() != before }
        compose.waitForIdle()
        runBlocking { flow.retrySuggestion() }
        compose.waitForIdle()
    }

    // 저장하지 못하면 명령을 실행하지 않는다. 목표를 옮기지도 중단하지도 않고 마지막에 저장한 초안이 남는다.
    @Test
    fun goalCommandsDoNotRunWhenTheUnsavedDraftCannotBeSaved() {
        val flow = flowWithTwoGoals()
        show(flow)
        waitForText(third.task)
        val goalId = flow.state.value.goal?.id
        leaveUnsavedDraft(rejecting = true)

        openGoalList()
        clickBlockedCommand(flow) { goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick) }
        assertEquals(goalId, flow.state.value.goal?.id)
        compose.onAllNodes(hasText("목표") and isHeading).assertCountEquals(1)
        compose.onNodeWithText("닫기").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")

        openGoalView()
        clickBlockedCommand(flow) { compose.onNode(hasContentDescription("목표 중단") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick) }
        assertEquals(0L, count("SELECT COUNT(*) FROM goal WHERE status = 'stopped'"))
        assertEquals(third.task, flow.currentCard().task)
        assertEquals(0L, savedDraftCount)
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '가'"))
    }

    // 목표 시트가 보여 준 goal.id를 넘기는 약속(눌리기 전에 선택이 바뀌면 다른 목표를 고치거나 중단하지 않는다)은
    // ProgressFlowTest의 expectedGoalId 검사가 본다. 화면 쪽 눌림은 의미 동작으로 흉내 낼 수 없다:
    // clickable 노드는 다시 그릴 때 onClick을 제자리에서 바꿔서, 받아 둔 동작도 최신 목표의 동작을 실행하고 떨어진 노드의 동작은 던진다.

    // 다른 목표의 현재 행동에서 보류·다음 행동 대기 화면으로 옮겨도 '행동을 완료했어요.'를 읽지 않는다. 새 화면만 알린다.

    private fun announcedText() =
        compose.onNodeWithTag(ANNOUNCEMENT).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("").orEmpty()

    /** 첫째 목표는 [firstGoalOutcomes]로 만든 화면에 있고 둘째 목표는 현재 행동 [third]이다. */
    private fun flowWithFirstGoalElsewhere(firstGoalOutcomes: List<Result<SuggestionCandidate>>, leave: suspend (ProgressFlow) -> Unit): ProgressFlow {
        val flow = flow(goalPreparing(ScriptedProvider(firstGoalOutcomes + Result.success(Action(third)))))
        runBlocking {
            flow.prepareGoal(GoalInput(firstGoal))
            flow.awaitSuggestion()
            flow.confirmGoal(firstGoal)
            flow.awaitSuggestion()
            leave(flow)
            flow.startNewGoal()
            flow.prepareGoal(GoalInput(secondGoal))
            flow.awaitSuggestion()
            flow.confirmGoal(secondGoal)
            flow.awaitSuggestion()
        }
        return flow
    }

    private fun selectFirstGoalFromList() {
        openGoalList()
        goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
    }

    @Test
    fun switchingToAnotherGoalsOnHoldScreenDoesNotAnnounceCompletion() {
        val flow = flowWithFirstGoalElsewhere(listOf(Result.success(Action(first)), Result.success(NoAction))) {
            it.deferAction()
            it.awaitSuggestion()
        }
        show(flow)
        waitForText(third.task)
        selectFirstGoalFromList()
        waitForText("미뤄 둔 행동만 남았어요")
        assertAnnounced("미뤄 둔 행동만 남았어요")
        assertFalse(announcedText(), announcedText().contains("행동을 완료했어요."))
    }

    @Test
    fun switchingToAnotherGoalsAwaitingNextActionScreenDoesNotAnnounceCompletion() {
        val flow = flowWithFirstGoalElsewhere(listOf(Result.success(Action(first)), Result.failure(SuggestionException(SuggestionFailure.FAILED)))) {
            it.complete(it.currentCard().id)
            it.awaitSuggestion()
        }
        show(flow)
        waitForText(third.task)
        selectFirstGoalFromList()
        waitForText("알맞은 행동을 찾지 못했어요")
        assertAnnounced("알맞은 행동을 찾지 못했어요")
        assertFalse(announcedText(), announcedText().contains("행동을 완료했어요."))
    }

    // 정보 부족 안내와 행동 확인 질문(#356)

    private val noticeTitle = "조금만 더 알려 주세요"
    private val goBack = "돌아가기"

    /** 첫 행동 요청부터 [candidates]를 받는 흐름이다. 목표를 확인하고 결과가 적용될 때까지 기다린다. */
    private fun flowWithFirstResult(vararg candidates: SuggestionCandidate): Pair<ProgressFlow, ScriptedProvider> {
        val provider = ScriptedProvider(*candidates)
        val flow = flow(goalPreparing(provider))
        runBlocking {
            flow.prepareGoal(GoalInput("분기 업무 보고서 초안 쓰기"))
            flow.awaitSuggestion()
            flow.confirmGoal("분기 업무 보고서 초안 쓰기")
            flow.awaitSuggestion()
        }
        return flow to provider
    }

    /** 누르면 일어날 일을 읽는 클릭 레이블이 iOS 접근성 힌트와 같고, 버튼 자체의 클릭 동작도 남아 있다. */
    private fun SemanticsNodeInteraction.assertClickLabel(label: String) = assert(
        SemanticsMatcher("클릭 레이블 '$label'과 클릭 동작") {
            val click = it.config.getOrNull(SemanticsActions.OnClick)
            click?.label == label && click.action != null
        },
    )

    // 안내 화면: 제목이 heading이고 초점을 받는다. 사유와 돌아가기 버튼은 48dp 이상이고, 돌아가기는 목표 시트를 열며 안내를 보존한다.
    @Test
    fun insufficientInfoNoticeTakesFocusAndGoesBackToGoalListKeepingTheNotice() {
        val (flow, _) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON))
        show(flow)
        waitForText(noticeTitle)
        assertHeading(noticeTitle)
        compose.onNodeWithText(noticeTitle).assertIsFocused()
        compose.onNodeWithText(InsufficientInfoFixture.REASON).assertIsDisplayed()
        // 지금 입력에 대한 안내이므로 이전 입력 안내문은 없다. 안내는 실패가 아니므로 다시 시도·취소 버튼도 없다.
        compose.onAllNodes(hasText("이전 입력에 대한 안내예요")).assertCountEquals(0)
        compose.onAllNodes(hasText("다시 시도")).assertCountEquals(0)
        compose.onNodeWithText(goBack).assertHeightIsAtLeast(48.dp)
            .assertClickLabel("목표로 돌아가요. 저장한 목표와 안내를 유지해요.")
            .performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("새 목표")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` LIKE 'supplemental_context:%'"))
        assertTrue(flow.state.value.screen is ProgressScreen.InsufficientInfo)
    }

    // 더 작게 요청의 안내는 돌아가기로 보존한 현재 행동으로 간다. 안내는 남아 있어 다시 열면 복구된다.
    @Test
    fun smallerNoticeGoBackReturnsToTheCurrentActionAndKeepsTheNotice() {
        val (flow, provider) = gatedFlowWithCard(InsufficientInfo(InsufficientInfoFixture.REASON))
        show(flow)
        waitForText(first.task)
        compose.onNodeWithText("더 작게").performClick()
        provider.release()
        waitForText(noticeTitle)
        assertHeading(noticeTitle)
        compose.onNodeWithText(noticeTitle).assertIsFocused()
        compose.onNodeWithText(goBack).assertHeightIsAtLeast(48.dp)
            .assertClickLabel("현재 행동으로 돌아가요. 저장한 행동과 안내를 유지해요.")
            .performScrollTo().performClick()
        waitForText(first.task)
        compose.onAllNodes(hasText(noticeTitle)).assertCountEquals(0)
        assertTrue(flow.state.value.screen is ProgressScreen.CurrentAction)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` LIKE 'supplemental_context:%'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action WHERE task = '${first.task}' AND status = 'current'"))
    }

    // 안내를 받은 뒤 목표 문구가 바뀌었으면 이전 입력에 대한 안내임을 함께 읽힌다.
    @Test
    fun previousInputNoticeIsLabeled() {
        val (flow, _) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON))
        runBlocking { flow.editGoalStatement("달라진 목표 문구") }
        show(flow)
        waitForText(noticeTitle)
        compose.onNodeWithText("이전 입력에 대한 안내예요").assertIsDisplayed()
        compose.onNodeWithText(InsufficientInfoFixture.REASON).assertIsDisplayed()
    }

    // 행동 확인 질문: 질문이 heading이고 초점을 받는다. 답은 초안으로 저장되고 원래 요청에 붙어 한 번 다시 간다. 돌아가기는 작성 중인 답을 보존한다.
    @Test
    fun actionQuestionTakesFocusSavesDraftAndSendsAnswerWithTheOriginalRequest() {
        val (flow, provider) = flowWithFirstResult(Question(InsufficientInfoFixture.QUESTION), InsufficientInfo(InsufficientInfoFixture.REASON))
        show(flow)
        waitForText(InsufficientInfoFixture.QUESTION)
        assertHeading(InsufficientInfoFixture.QUESTION)
        compose.onNodeWithText(InsufficientInfoFixture.QUESTION).assertIsFocused()
        compose.onNode(hasSetTextAction() and hasText("알고 있는 답")).performTextInput(InsufficientInfoFixture.ANSWER)
        compose.waitUntil(5_000) { flow.state.value.suggestionInput?.text == InsufficientInfoFixture.ANSWER }
        compose.onNodeWithText(goBack).performScrollTo().assertHeightIsAtLeast(48.dp)
            .assertClickLabel("목표로 돌아가요. 작성 중인 답은 보존해요.")
        compose.onNodeWithText("답하기").assertHeightIsAtLeast(48.dp).performScrollTo().clickAfterTyping()
        waitForText(noticeTitle)
        assertHeading(noticeTitle)
        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
        assertEquals(listOf(GoalAnswer(InsufficientInfoFixture.QUESTION, InsufficientInfoFixture.ANSWER)), provider.requests.last().actionAnswers)
    }

    // 최대 글꼴: 안내 제목·사유·질문이 본문에서 잘리지 않고, 돌아가기·답하기는 48dp 이상이다.
    @Test
    fun largestFontKeepsNoticeInBody() {
        val (notice, _) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON))
        show(notice, fontScale = 2f)
        waitForText(noticeTitle)
        compose.onNodeWithText(noticeTitle).performScrollTo()
        assertFullyLaidOut(noticeTitle)
        compose.onNodeWithText(InsufficientInfoFixture.REASON).performScrollTo()
        assertFullyLaidOut(InsufficientInfoFixture.REASON)
        compose.onNodeWithText(goBack).performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun largestFontKeepsActionQuestionInBody() {
        val (flow, _) = flowWithFirstResult(Question(InsufficientInfoFixture.QUESTION))
        show(flow, fontScale = 2f)
        waitForText(InsufficientInfoFixture.QUESTION)
        assertFullyLaidOut(InsufficientInfoFixture.QUESTION)
        compose.onNodeWithText("답하기").performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(goBack).performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    // 보충 입력과 새 정보로 한 번 재요청(#357)

    private val supplementalConfirm = "저장"
    private val supplementalRequest = "이 정보로 다시 제안"
    private val supplementalSaved = "저장됨"
    private val supplementalTooLong = "내용이 너무 길어요. 조금 줄여 주세요. 적은 내용은 그대로 있어요."
    private val supplementalHint = "작성 중인 초안은 이 목표에만 저장하며 AI에 보내지 않아요."
    private val supplementalField get() = compose.onNode(hasText("추가로 알려줄 내용") and hasSetTextAction())

    // 입력은 초안으로만 자동 저장된다. 저장 전에는 다시 제안 버튼도 요청도 없다. 고치지 않거나 공백만 적으면 저장할 것도 없다.
    @Test
    fun supplementalInputAutosavesDraftWithoutSending() {
        val (flow, provider) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON), Action(second))
        show(flow)
        waitForText(noticeTitle)
        compose.onAllNodes(hasText(supplementalRequest)).assertCountEquals(0)
        compose.onNodeWithText(supplementalConfirm).assertIsNotEnabled()
        supplementalField.assertClickLabel(supplementalHint)
        supplementalField.performScrollTo().performTextInput(" \n ")
        compose.waitUntil(5_000) { flow.state.value.supplemental?.draftText == " \n " }
        compose.onNodeWithText(supplementalConfirm).assertIsNotEnabled()
        supplementalField.performTextReplacement("직접 고른 자료가 있어요.")
        compose.waitUntil(5_000) { flow.state.value.supplemental?.draftText == "직접 고른 자료가 있어요." }
        assertEquals("", flow.state.value.supplemental?.confirmedText)
        // 힌트는 입력란의 이름과 입력한 글자를 가리지 않는다.
        supplementalField.assertClickLabel(supplementalHint)
        assertFieldText("추가로 알려줄 내용", "직접 고른 자료가 있어요.")
        compose.onNodeWithText(supplementalConfirm).assertIsEnabled()
        compose.onAllNodes(hasText(supplementalRequest)).assertCountEquals(0)
        assertEquals(1, provider.requests.size)
    }

    // 저장한 뒤 다시 고치면 '저장'으로 돌아온다. 저장과 보내기는 늘 두 단계이고, 저장하지 않은 글은 보낼 수 없다.
    @Test
    fun editingAfterSavingReturnsToSaveAndNeverSendsTheDraft() {
        val (flow, provider) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON), Action(second))
        show(flow)
        waitForText(noticeTitle)
        supplementalField.performScrollTo().performTextInput("경력은 3년이에요")
        compose.onNodeWithText(supplementalConfirm).performScrollTo().clickAfterTyping()
        waitForText(supplementalRequest)
        compose.onNodeWithText(supplementalConfirm).assertDoesNotExist()

        supplementalField.performScrollTo().performTextReplacement("경력은 4년이에요")
        waitForText(supplementalConfirm)
        for (text in listOf(supplementalRequest, supplementalSaved)) compose.onNodeWithText(text).assertDoesNotExist()
        compose.waitUntil(5_000) { flow.state.value.supplemental?.draftText == "경력은 4년이에요" }
        assertEquals("경력은 3년이에요", flow.state.value.supplemental?.confirmedText)
        assertEquals(1, provider.requests.size)

        compose.onNodeWithText(supplementalConfirm).performScrollTo().clickAfterTyping()
        waitForText(supplementalRequest)
        assertEquals(1, provider.requests.size)
        compose.onNodeWithText(supplementalRequest).performScrollTo().clickAfterTyping()
        waitForText(second.task)
        assertEquals("경력은 4년이에요", provider.requests.last().supplementalText)
    }

    // 확인해 저장하면 초점이 '저장됨'으로 옮겨지고, 그때서야 '이 정보로 다시 제안'이 나타난다. 누르면 확인한 내용만 담아 한 번 보낸다.
    @Test
    fun confirmingSavesMovesFocusToTheResultAndRequestsOnlyConfirmedInformation() {
        val (flow, provider) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON), Action(second))
        show(flow)
        waitForText(noticeTitle)
        supplementalField.performTextInput("제가 첫 문단을 썼어요.")
        compose.onNodeWithText(supplementalConfirm).assertHeightIsAtLeast(48.dp).performScrollTo().clickAfterTyping()
        waitForText(supplementalSaved)
        compose.onNodeWithText(supplementalSaved).assertIsFocused()
        assertEquals("제가 첫 문단을 썼어요.", flow.state.value.supplemental?.confirmedText)
        assertEquals(null, flow.state.value.supplemental?.draftText)
        compose.onNode(hasText(supplementalSaved) and hasText("아직 AI에 안 보냈어요")).assertExists()
        assertEquals(1, provider.requests.size)
        compose.onNodeWithText(supplementalRequest).assertHeightIsAtLeast(48.dp)
            .assertClickLabel("확인해 저장한 새 정보로 원래 요청을 한 번 이어가요. 작성 중인 초안은 보내지 않아요.")
            .performScrollTo().performClick()
        waitForText(second.task)
        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
        assertEquals("제가 첫 문단을 썼어요.", provider.requests.last().supplementalText)
    }

    // 32 KiB를 넘으면 입력은 그대로 두고 iOS와 같은 문구를 알린다. 확인해도 저장하지 않고 결과 문구로 초점이 옮겨진다.
    @Test
    fun oversizedSupplementalInputKeepsTextAnnouncesAndFocusesTheMessage() {
        val (flow, provider) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON))
        show(flow)
        waitForText(noticeTitle)
        val oversized = "가".repeat(11_000)
        supplementalField.performTextInput(oversized)
        assertAnnounced(supplementalTooLong)
        compose.onNodeWithText(supplementalTooLong).assertExists()
        supplementalField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(oversized)))
        compose.onNodeWithText(supplementalConfirm).performScrollTo().clickAfterTyping()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText(supplementalTooLong).assertIsFocused() }.isSuccess }
        assertEquals(null, flow.state.value.supplemental?.draftText)
        assertEquals("", flow.state.value.supplemental?.confirmedText)
        assertEquals(1, provider.requests.size)
        compose.onAllNodes(hasText(supplementalRequest)).assertCountEquals(0)
    }

    // 화면을 다시 만들어도 저장하지 못한 입력을 잃지 않는다. 다시 만든 화면이 저장한 초안과 다르면 다시 저장한다.
    @Test
    fun recreatingTheScreenKeepsTheSupplementalDraft() {
        val (flow, _) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { SmallnextTheme { CoreFlowScreen(flow) } }
        waitForText(noticeTitle)
        // 첫 자동 저장을 거절해, 입력란에만 있고 저장되지 않은 초안이 회전 뒤에도 남아 다시 저장되는지 확인한다.
        sql("CREATE TRIGGER reject_draft BEFORE INSERT ON app_metadata WHEN NEW.key LIKE 'supplemental_context:%' BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        supplementalField.performTextInput("회전 전 초안")
        compose.waitForIdle()
        waitForText("저장하지 못했어요. 현재 편집 내용을 유지했어요. 다시 시도해 주세요.")
        assertEquals(null, flow.state.value.supplemental?.draftText)
        sql("DROP TRIGGER reject_draft")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("추가로 알려줄 내용") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        supplementalField.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("회전 전 초안")))
        compose.waitUntil(5_000) { flow.state.value.supplemental?.draftText == "회전 전 초안" }
    }

    // 최대 글꼴: 저장 표시·버튼이 잘리지 않고 버튼은 48dp 이상이다.
    @Test
    fun largestFontKeepsSupplementalEditorInBody() {
        val (flow, _) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON))
        show(flow, fontScale = 2f)
        waitForText(noticeTitle)
        supplementalField.performScrollTo().performTextInput("경력은 3년이에요")
        compose.onNodeWithText(supplementalConfirm).performScrollTo().assertHeightIsAtLeast(48.dp).clickAfterTyping()
        waitForText(supplementalSaved)
        for (text in listOf(supplementalSaved, "아직 AI에 안 보냈어요")) assertFullyLaidOut(text, unmerged = true)
        compose.onNodeWithText(supplementalRequest).performScrollTo().assertHeightIsAtLeast(48.dp)
    }

    // 저장하지 못한 입력은 목표를 옮기기 전에 다시 저장한다. 저장하지 못하면 옮기지 않고 입력을 둔다(#447, iOS `run(saving:)`).

    private fun rejectInputWrites() = sql(
        "CREATE TRIGGER reject_input BEFORE INSERT ON app_metadata " +
            "WHEN NEW.key = 'goal_input' OR NEW.key LIKE 'suggestion_input:%' OR NEW.key LIKE 'supplemental_context:%' " +
            "BEGIN SELECT RAISE(ABORT, 'test failure'); END",
    )

    private fun allowInputWrites() = sql("DROP TRIGGER reject_input")

    /** 화면이 보낸 저장과 명령이 차례 대기열에서 모두 끝날 때까지 기다린다. */
    private fun settle(flow: ProgressFlow) {
        compose.waitForIdle()
        runBlocking { flow.canRequestWithNewInformation() }
        compose.waitForIdle()
    }

    /** 저장하지 못한 뒤에도 입력란의 글자는 그대로 남는다. */
    private fun assertFieldText(label: String, text: String) =
        compose.onNode(hasText(label) and hasSetTextAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text)))

    /** 목표 시트를 열어 '새 목표'를 누른다. 옮기지 못하면 시트는 열려 있다. */
    private fun pressNewGoal(flow: ProgressFlow) {
        openGoalList()
        compose.onNodeWithText("새 목표").performSemanticsAction(SemanticsActions.OnClick)
        settle(flow)
    }

    /** 저장하지 못해 열려 있는 목록에서 저장이 돌아온 뒤 '새 목표'를 다시 눌러 옮긴다. */
    private fun pressNewGoalAgain(flow: ProgressFlow) {
        compose.onNodeWithText("새 목표").performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        settle(flow)
    }

    // iOS testRunDoesNotMoveGoalWhenGoalInputDraftSaveFails
    @Test
    fun goalInputIsSavedBeforeSwitchingGoalsAndBlocksTheMoveWhenItCannotBeSaved() {
        val flow = flowWithTwoGoals()
        runBlocking { flow.startNewGoal() }
        show(flow)
        waitForText("무엇을 이루고 싶나요?")
        rejectInputWrites()
        compose.onNode(hasSetTextAction() and hasText("목표 한 문장")).performTextInput("저장하지 못한 새 목표")
        settle(flow)
        openGoalList()
        goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick)
        settle(flow)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE key = 'goal_input' AND value LIKE '%저장하지 못한 새 목표%'"))
        compose.onNode(hasSetTextAction() and hasText("저장하지 못한 새 목표")).assertExists()

        allowInputWrites()
        goalRow(firstGoal).performSemanticsAction(SemanticsActions.OnClick)
        waitForSheetTitleGone("목표")
        waitForText(second.task)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE key = 'goal_input' AND value LIKE '%저장하지 못한 새 목표%'"))
    }

    // iOS testRunDoesNotMoveGoalWhenGoalQuestionAnswerSaveFails
    @Test
    fun goalQuestionAnswerIsSavedBeforeLeavingAndBlocksTheMoveWhenItCannotBeSaved() {
        val question = "무엇을 정리하려고 하나요?"
        // 목표 준비 요청의 질문을 보려면 goalPreparing으로 감싸지 않는다. 감싸면 준비 요청이 질문 없이 끝난다.
        val flow = flow(ScriptedProvider(Question(question), GoalSummary("서류를 정리했다")))
        runBlocking {
            flow.prepareGoal(GoalInput("정리하기"))
            flow.awaitSuggestion()
        }
        show(flow)
        waitForText(question)
        val before = flow.state.value.screen
        rejectInputWrites()
        compose.onNode(hasSetTextAction() and hasText("목표 확인 질문 답")).performScrollTo().performTextInput("책상 위 서류")
        settle(flow)
        pressNewGoal(flow)
        assertEquals(before, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '책상 위 서류'"))
        assertFieldText("목표 확인 질문 답", "책상 위 서류")

        allowInputWrites()
        pressNewGoalAgain(flow)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '책상 위 서류'"))
    }

    // iOS testRunDoesNotMoveGoalWhenCompletionCriteriaSaveFails
    @Test
    fun editedCompletionCriteriaIsSavedBeforeLeavingAndBlocksTheMoveWhenItCannotBeSaved() {
        val flow = flow(goalPreparing(ScriptedProvider(Action(first))))
        runBlocking {
            flow.prepareGoal(GoalInput("정리하기"))
            flow.awaitSuggestion()
        }
        show(flow)
        waitForText("이대로 시작")
        val before = flow.state.value.screen
        rejectInputWrites()
        compose.onNode(hasSetTextAction() and hasText("목표 완료 조건")).performScrollTo().performTextReplacement("고쳐 쓴 기준")
        settle(flow)
        pressNewGoal(flow)
        assertEquals(before, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '고쳐 쓴 기준'"))
        assertFieldText("목표 완료 조건", "고쳐 쓴 기준")

        allowInputWrites()
        pressNewGoalAgain(flow)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '고쳐 쓴 기준'"))
    }

    // iOS testRunDoesNotMoveGoalWhenActionQuestionAnswerSaveFails
    @Test
    fun actionQuestionAnswerIsSavedBeforeLeavingAndBlocksTheMoveWhenItCannotBeSaved() {
        val (flow, _) = flowWithFirstResult(Question(InsufficientInfoFixture.QUESTION))
        show(flow)
        waitForText(InsufficientInfoFixture.QUESTION)
        val before = flow.state.value.screen
        rejectInputWrites()
        compose.onNode(hasSetTextAction() and hasText("알고 있는 답")).performScrollTo().performTextInput(InsufficientInfoFixture.ANSWER)
        settle(flow)
        pressNewGoal(flow)
        assertEquals(before, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '${InsufficientInfoFixture.ANSWER}'"))
        assertFieldText("알고 있는 답", "${InsufficientInfoFixture.ANSWER}")

        allowInputWrites()
        pressNewGoalAgain(flow)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '${InsufficientInfoFixture.ANSWER}'"))
    }

    // iOS testRunDoesNotMoveGoalWhenSmallerQuestionAnswerSaveFails
    @Test
    fun smallerQuestionAnswerIsSavedBeforeLeavingAndBlocksTheMoveWhenItCannotBeSaved() {
        val question = "가장 먼저 막히는 지점은 무엇인가요?"
        val (flow, provider) = gatedFlowWithCard(Question(question))
        runBlocking { flow.makeSmaller() }
        provider.release()
        runBlocking { flow.awaitSuggestion() }
        show(flow)
        waitForText(question)
        val before = flow.state.value.screen
        rejectInputWrites()
        compose.onNode(hasSetTextAction() and hasText("가장 먼저 막히는 지점")).performScrollTo().performTextInput("자료 위치를 모름")
        settle(flow)
        pressNewGoal(flow)
        assertEquals(before, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '자료 위치를 모름'"))
        assertFieldText("가장 먼저 막히는 지점", "자료 위치를 모름")

        allowInputWrites()
        pressNewGoalAgain(flow)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'suggestion_input:%' AND value = '자료 위치를 모름'"))
    }

    // iOS testRunDoesNotMoveGoalWhenSupplementalDraftSaveFails
    @Test
    fun supplementalDraftIsSavedBeforeLeavingAndBlocksTheMoveWhenItCannotBeSaved() {
        val (flow, _) = flowWithFirstResult(InsufficientInfo(InsufficientInfoFixture.REASON))
        show(flow)
        waitForText(noticeTitle)
        val before = flow.state.value.screen
        rejectInputWrites()
        supplementalField.performTextInput("저장하지 못한 보충 글")
        settle(flow)
        pressNewGoal(flow)
        assertEquals(before, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'supplemental_context:%' AND value LIKE '%저장하지 못한 보충 글%'"))
        assertFieldText("추가로 알려줄 내용", "저장하지 못한 보충 글")

        allowInputWrites()
        pressNewGoalAgain(flow)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE key LIKE 'supplemental_context:%' AND value LIKE '%저장하지 못한 보충 글%'"))
    }
}
