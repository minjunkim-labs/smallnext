package dev.smallnext.app.progress

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.smallnext.app.data.AppDatabase
import dev.smallnext.app.progress.SuggestionCandidate.Action
import dev.smallnext.app.progress.SuggestionCandidate.GoalSummary
import dev.smallnext.app.progress.SuggestionCandidate.InsufficientInfo
import dev.smallnext.app.progress.SuggestionCandidate.Question
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** AI가 보낸 글마다 `제안 신고`를 할 수 있고, 서버 AI가 꺼져 있거나 동의가 없으면 보이지 않는지 확인한다. */
@RunWith(AndroidJUnit4::class)
class SuggestionReportScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "smallnext-test-${UUID.randomUUID()}.sqlite"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val database by lazy { AppDatabase.open(context, name) }
    private val consent = AIConsent(MemoryConsentStore().apply { value = true })
    private val sent = CopyOnWriteArrayList<Pair<ReportableSuggestion, ReportReason>>()
    @Volatile private var failing = false
    private val reports = SuggestionReports(CoroutineScope(SupervisorJob() + Dispatchers.Main)) { suggestion, reason ->
        sent += suggestion to reason
        if (failing) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
    }
    private val first = ProposedAction("책상 위 펜 하나를 펜꽂이에 넣기", "펜이 펜꽂이에 있다", 1)

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
        context.deleteDatabase(name)
    }

    /** 목표를 확인하고 [candidate]를 첫 결과로 받은 흐름이다. */
    private fun flow(candidate: SuggestionCandidate) = runBlocking {
        ProgressFlow.open(database, goalPreparing(ScriptedProvider(candidate)), scope).also {
            it.prepareGoal(GoalInput("책상 정리하기"))
            it.awaitSuggestion()
            it.confirmGoal("책상 위에 물건이 없다")
            it.awaitSuggestion()
        }
    }

    /** 목표 준비 결과를 받은 흐름이다. */
    private fun preparing(candidate: SuggestionCandidate) = runBlocking {
        ProgressFlow.open(database, ScriptedProvider(candidate), scope).also {
            it.prepareGoal(GoalInput("책상 정리하기"))
            it.awaitSuggestion()
        }
    }

    private fun show(flow: ProgressFlow, reports: SuggestionReports? = this.reports, consent: AIConsent? = this.consent) =
        compose.setContent { CoreFlowApp(CompletableDeferred(flow), consent, reports = { reports }) }

    private fun waitForText(text: String) = compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1 }

    private fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

    private fun reportAs(reason: String) {
        waitForText("제안 신고")
        click("제안 신고")
        waitForText("어떤 점이 문제인가요?")
        click(reason)
    }

    private fun assertAnnounced(message: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasTestTag(REPORT_ANNOUNCEMENT) and hasContentDescription(message)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun anActionIsReportedFromTheNotesSheetAndTheResultStays() {
        show(flow(Action(first)))
        waitForText("설명·메모")
        compose.onAllNodes(hasText("제안 신고")).assertCountEquals(0)
        click("설명·메모")
        waitForText("제안 신고")
        compose.onNodeWithText("제안 신고").assertHeightIsAtLeast(48.dp)
        click("제안 신고")
        waitForText("AI가 처음 쓴 글과 고른 이유만 보내요.")
        for (reason in listOf("위험하거나 해로워요", "불쾌해요", "틀렸어요", "그 밖의 문제예요")) {
            compose.onNodeWithText(reason).assertHeightIsAtLeast(48.dp)
        }
        // 이유를 고르지 않고 닫으면 보내지 않는다.
        compose.onNode(hasText("취소") and hasAnyAncestor(isDialog())).performSemanticsAction(SemanticsActions.OnClick)
        reportAs("틀렸어요")
        waitForText("신고를 보냈어요.")
        assertAnnounced("신고를 보냈어요.")
        compose.onAllNodes(hasText("제안 신고")).assertCountEquals(0)
        val text = "${first.task}\n${first.doneWhen}"
        assertEquals(listOf(ReportableSuggestion(ReportableSuggestion.Kind.ACTION, text) to ReportReason.WRONG), sent)
        click("닫기")
        click("설명·메모")
        waitForText("신고를 보냈어요.")
    }

    @Test
    fun aFailedReportKeepsTheButtonForARetry() {
        failing = true
        show(flow(Question("책상에서 가장 먼저 걸리는 물건은 무엇인가요?")))
        reportAs("불쾌해요")
        waitForText("신고를 보내지 못했어요. 잠시 뒤 다시 시도해 주세요.")
        assertAnnounced("신고를 보내지 못했어요. 잠시 뒤 다시 시도해 주세요.")
        failing = false
        reportAs("불쾌해요")
        waitForText("신고를 보냈어요.")
        assertEquals(List(2) { ReportableSuggestion.Kind.QUESTION }, sent.map { it.first.kind })
    }

    @Test
    fun aNoticeIsReportable() {
        show(flow(InsufficientInfo("어떤 책상인지 알아야 해요.")))
        reportAs("그 밖의 문제예요")
        waitForText("신고를 보냈어요.")
        assertEquals(ReportableSuggestion(ReportableSuggestion.Kind.NOTICE, "어떤 책상인지 알아야 해요."), sent.single().first)
    }

    @Test
    fun aGoalQuestionIsReportable() {
        show(preparing(Question("언제까지 정리하나요?")))
        reportAs("위험하거나 해로워요")
        waitForText("신고를 보냈어요.")
        assertEquals(ReportableSuggestion(ReportableSuggestion.Kind.QUESTION, "언제까지 정리하나요?"), sent.single().first)
    }

    /** 사용자가 고친 완료 조건이 아니라 AI가 제안한 완료 조건을 보낸다. */
    @Test
    fun completionCriteriaReportTheProposalNotTheEdit() {
        val flow = preparing(GoalSummary("책상 위에 물건이 없다"))
        runBlocking { flow.updateSuggestionInput("내가 고친 조건", flow.state.value.suggestionInput!!.requestId) }
        show(flow)
        reportAs("틀렸어요")
        waitForText("신고를 보냈어요.")
        assertEquals(ReportableSuggestion(ReportableSuggestion.Kind.COMPLETION_CRITERIA, "책상 위에 물건이 없다"), sent.single().first)
    }

    @Test
    fun theButtonIsAbsentWithoutServerAI() {
        val flow = flow(Question("책상에서 가장 먼저 걸리는 물건은 무엇인가요?"))
        show(flow, reports = null)
        waitForText("답하기")
        compose.onAllNodes(hasText("제안 신고")).assertCountEquals(0)
    }

    /** 흐름을 연 뒤 서버 AI를 끄고 화면을 다시 만든 경우다. 신고 객체는 앱 수명 동안 남는다. */
    @Test
    fun theButtonIsAbsentAfterServerAIIsTurnedOff() {
        val flow = flow(Question("책상에서 가장 먼저 걸리는 물건은 무엇인가요?"))
        show(flow, consent = null)
        waitForText("답하기")
        compose.onAllNodes(hasText("제안 신고")).assertCountEquals(0)
    }

    @Test
    fun withdrawingConsentHidesTheButton() {
        show(flow(Question("책상에서 가장 먼저 걸리는 물건은 무엇인가요?")))
        waitForText("제안 신고")
        consent.withdraw()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("제안 신고")).fetchSemanticsNodes().isEmpty() }
    }
}
