package dev.smallnext.app.progress

import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.smallnext.app.data.AppDatabase
import dev.smallnext.app.progress.SuggestionCandidate.Action
import dev.smallnext.app.progress.SuggestionCandidate.GoalSummary
import dev.smallnext.app.progress.SuggestionCandidate.InsufficientInfo
import dev.smallnext.app.progress.SuggestionCandidate.NoAction
import dev.smallnext.app.progress.SuggestionCandidate.Question
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 진행 흐름 모듈의 공개 명령과 화면 상태를 실제 Room 임시 DB와 가짜 공급자로 확인한다. 이름은 iOS `ProgressFlowTests`와 같다. */
@RunWith(AndroidJUnit4::class)
class ProgressFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "smallnext-test-${UUID.randomUUID()}.sqlite"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val databases = mutableListOf<AppDatabase>()
    private var probeDatabase: AppDatabase? = null
    /** 직접 조회하는 DB다. [closeAll]로 닫혔으면 다시 연다. */
    private val probe get() = (probeDatabase?.takeIf { it.isOpen } ?: open().also { probeDatabase = it }).openHelper.writableDatabase

    private val first = ProposedAction("관련 메모 하나 열기", "메모가 화면에 열려 있다", 3)
    private val second = ProposedAction("첫 문단 한 줄 쓰기", "문장 한 줄이 저장돼 있다", 5)
    private val third = ProposedAction("제목 한 줄 정하기", "제목이 적혀 있다", 2)
    private val smaller = ProposedAction("메모 제목만 확인하기", "메모 제목을 읽었다", 1)
    private val question = "가장 먼저 막히는 지점은 무엇인가요?"

    @After
    fun tearDown() {
        scope.cancel()
        databases.forEach { it.close() }
        context.deleteDatabase(name)
    }

    private fun open() = AppDatabase.open(context, name).also(databases::add)

    /** 목표 준비 요청은 [goalPreparing]이 답한다. 준비 결과를 직접 검사하는 테스트는 `preparing = false`를 쓴다. */
    private suspend fun makeFlow(provider: ActionSuggestionProvider, preparing: Boolean = true) =
        ProgressFlow.open(open(), if (preparing) goalPreparing(provider) else provider, scope)

    /** 앱 종료처럼 열린 DB를 모두 닫는다. 다음 [makeFlow]가 같은 파일을 다시 연다. */
    private fun closeAll() {
        databases.forEach { it.close() }
        databases.clear()
    }

    /** 사용자 경로로 목표를 준비하고 완료 조건을 확인한다. 첫 행동 요청이 시작된 상태로 끝난다. */
    private suspend fun startGoal(flow: ProgressFlow, statement: String) {
        flow.prepareGoal(GoalInput(statement))
        flow.awaitSuggestion()
        flow.confirmGoal(statement)
    }

    private fun ProgressFlow.card() = (state.value.screen as ProgressScreen.CurrentAction).card

    private suspend fun firstCard(flow: ProgressFlow): ActionCard {
        startGoal(flow, "주간 업무 보고서 초안 쓰기")
        flow.awaitSuggestion()
        return flow.card()
    }

    private fun count(sql: String) = probe.query(sql).use { it.moveToFirst(); it.getLong(0) }

    private fun status(ofTask: String): String? =
        probe.query("SELECT status FROM action WHERE task = ?", arrayOf(ofTask)).use { if (it.moveToFirst()) it.getString(0) else null }

    /** 요청에 담는 현재 행동은 할 일·완료 기준·예상 시간만 있다. iOS `card(_:)`와 같다. */
    private fun card(action: ProposedAction) = ProposedAction(action.task, action.doneWhen, action.estimatedMinutes)

    private fun ProgressFlow.smaller() = (state.value.screen as ProgressScreen.CurrentAction).smaller

    private fun current(card: ActionCard, smaller: SmallerStatus? = null) = ProgressScreen.CurrentAction(card, smaller)

    private suspend fun failure(command: suspend () -> Unit) = runCatching { command() }.exceptionOrNull()

    /** iOS `startNewGoal`은 아직 Android에 없다. 선택한 목표만 풀고 새 흐름을 열어 목표 입력부터 시작한다. */
    private suspend fun newGoalFlow(provider: ActionSuggestionProvider): ProgressFlow {
        probe.execSQL("DELETE FROM app_metadata WHERE `key` = 'selected_goal_id'")
        return makeFlow(provider)
    }

    /** 공급자가 요청을 받을 때까지 기다린다. 취소·늦은 응답이 실제로 공급자 안에서 일어나게 한다. */
    private suspend fun awaitRequest(requests: AtomicInteger) = withTimeout(5_000) { while (requests.get() == 0) delay(10) }

    private fun failures(vararg failures: SuggestionFailure) = failures.map { Result.failure<SuggestionCandidate>(SuggestionException(it)) }

    // 정보 부족 안내와 행동 확인 질문(#356)

    private val actionKinds = listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.NEXT_ACTION, SuggestionKind.REPLACEMENT)
    private val followupKinds = actionKinds.drop(1)

    /** 첫 행동이 아닌 요청은 먼저 행동 [first]를 받아야 한다. [rest]는 그다음 결과를 차례로 돌려준다. */
    private fun scripted(kind: SuggestionKind, vararg rest: SuggestionCandidate) =
        ScriptedProvider(*((if (kind == SuggestionKind.FIRST_ACTION) emptyList() else listOf<SuggestionCandidate>(Action(first))) + rest).toTypedArray())

    /** iOS `beginActionRequest`와 같다. 목표를 확인하고 [kind] 요청의 결과가 적용될 때까지 기다린다. */
    private suspend fun beginActionRequest(kind: SuggestionKind, provider: ActionSuggestionProvider): ProgressFlow {
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        if (kind != SuggestionKind.FIRST_ACTION) {
            flow.awaitSuggestion()
            when (kind) {
                SuggestionKind.SMALLER -> flow.makeSmaller()
                SuggestionKind.NEXT_ACTION -> flow.complete(flow.card().id)
                SuggestionKind.REPLACEMENT -> flow.deferAction()
                else -> throw AssertionError("행동 요청만 사용한다")
            }
        }
        flow.awaitSuggestion()
        return flow
    }

    /** 반복하는 테스트가 회차마다 빈 DB로 시작하게 한다. 이전 회차의 흐름은 더 쓰지 않는다. */
    private fun resetDatabase() {
        closeAll()
        context.deleteDatabase(name)
    }

    private fun ProgressFlow.notice() = (state.value.screen as ProgressScreen.InsufficientInfo)

    @Test
    fun testBlankGoalCannotStart() = runBlocking {
        val provider = ScriptedProvider(Action(first))
        val flow = makeFlow(provider, preparing = false)
        val error = failure { flow.prepareGoal(GoalInput(statement = " \n ")) }
        assertEquals(ProgressFlowException.Reason.EMPTY_GOAL, (error as ProgressFlowException).reason)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertTrue(provider.requests.isEmpty())
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
    }

    @Test
    fun testGoalPreparationCannotApplyActionBeforeConfirmation() = runBlocking {
        val provider = ScriptedProvider(Action(first), GoalSummary("메모를 정리했다"))
        val flow = makeFlow(provider, preparing = false)
        flow.prepareGoal(GoalInput(statement = "메모 정리"))
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(null, null, SuggestionProblem.Unsuitable), flow.state.value.screen)
        assertTrue(failure { flow.confirmGoal("확인되지 않은 조건") } is ProgressFlowException)
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(null, "메모를 정리했다", null), flow.state.value.screen)
        assertNull(flow.state.value.goal?.context?.currentState)
        assertNull(flow.state.value.goal?.completionCriteria)
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
    }

    // 선택 입력과 목표 확인 질문(#350)

    @Test
    fun testGoalInputDraftSurvivesReopenBeforeSubmission() = runBlocking {
        val input = GoalInput(
            "화분 옮기기", "이번 주", "화분은 골랐다", "흙이 있는지 모른다", "https://example.com/plant", "사용자가 고른 요약", "15",
        )
        val flow = makeFlow(UnavailableSuggestionProvider)
        flow.updateGoalInput(input)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider)
        assertEquals(input, reopened.state.value.goalInput)
        assertNull(reopened.state.value.goal)
    }

    @Test
    fun testGoalContextIsSentAndFirstActionWaitsForConfirmation() = runBlocking {
        val provider = ScriptedProvider(GoalSummary("화분 하나를 옮겼다"), Action(first))
        val flow = makeFlow(provider, preparing = false)
        flow.updateGoalInput(
            GoalInput(" 화분 옮기기 ", "이번 주", "화분은 골랐다", "흙이 있는지 모른다", "https://example.com/plant", "고른 발췌만 보낸다", "15"),
        )
        flow.prepareGoal()
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(null, "화분 하나를 옮겼다", null), flow.state.value.screen)
        assertNull(flow.state.value.goal?.completionCriteria)
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION), provider.requests.map { it.kind })
        val context = provider.requests[0].context
        assertEquals("화분은 골랐다", context.currentState)
        assertEquals("이번 주", context.deadline)
        assertEquals(listOf("https://example.com/plant"), context.materialLinks)
        assertEquals("고른 발췌만 보낸다", context.materialExcerpt)
        assertEquals(15, context.availableMinutes)
        assertEquals("흙이 있는지 모른다", provider.requests[0].blocker)
        flow.confirmGoal("화분 하나가 새 자리에 있다")
        flow.awaitSuggestion()
        assertEquals(first.task, flow.card().task)
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION, SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
        assertEquals("화분 하나가 새 자리에 있다", provider.requests[1].completionCriteria)
        assertEquals(context, provider.requests[1].context)
        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertEquals("화분 옮기기", reopened.state.value.goal?.statement)
        assertEquals("화분 하나가 새 자리에 있다", reopened.state.value.goal?.completionCriteria)
        assertEquals(context, reopened.state.value.goal?.context)
    }

    @Test
    fun testGoalQuestionAnswerSurvivesReopenAndIsNotAskedAgain() = runBlocking {
        val question = "무엇을 정리하려고 하나요?"
        val flow = makeFlow(ScriptedProvider(Question(question)), preparing = false)
        flow.updateGoalInput(GoalInput("정리하기"))
        flow.prepareGoal()
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(question, null, null), flow.state.value.screen)
        closeAll()
        val provider = ScriptedProvider(Question(question), GoalSummary("화분 자리를 정했다"))
        val reopened = makeFlow(provider, preparing = false)
        assertEquals(ProgressScreen.PreparingGoal(question, null, null), reopened.state.value.screen)
        assertTrue(failure { reopened.answerGoalQuestion(" \n") } is ProgressFlowException)
        reopened.answerGoalQuestion("화분 자리")
        reopened.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(null, null, SuggestionProblem.Unsuitable), reopened.state.value.screen)
        reopened.retrySuggestion()
        reopened.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(null, "화분 자리를 정했다", null), reopened.state.value.screen)
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION, SuggestionKind.GOAL_PREPARATION), provider.requests.map { it.kind })
        assertEquals(listOf(GoalAnswer(question, "화분 자리")), provider.requests[1].context.answers)
        assertNull(provider.requests[1].context.currentState)
        assertNull(provider.requests[1].blocker)
        closeAll()
        val again = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertEquals(reopened.state.value.screen, again.state.value.screen)
        assertEquals(provider.requests[1].context.answers, again.state.value.goal?.context?.answers)
        assertNull(again.state.value.goal?.completionCriteria)
    }

    // iOS testSuggestionInputDraftsSurviveGoalSwitchAndReopenAndRejectStaleInput 중 목표 전환을 뺀 부분이다(목표 전환은 아래 `...GoalSwitchAndReopen...` 테스트가 한다).
    @Test
    fun testSuggestionInputDraftsSurviveReopenAndRejectStaleInput() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Question("어떤 자료인가요?"), GoalSummary("자료를 정리했다")), preparing = false)
        flow.prepareGoal(GoalInput("학습 자료 정리"))
        flow.awaitSuggestion()
        val questionRequest = flow.state.value.suggestionInput!!.requestId
        flow.updateSuggestionInput("질문 답을 작성 중", questionRequest)
        closeAll()
        val reopened = makeFlow(ScriptedProvider(Action(first)), preparing = false)
        assertEquals(SuggestionInput(questionRequest, "질문 답을 작성 중"), reopened.state.value.suggestionInput)
        reopened.run(Drafts(answer = "자료 목록")) { reopened.answerGoalQuestion("자료 목록") }
        assertNull(reopened.state.value.suggestionInput)
        reopened.awaitSuggestion()
        closeAll()
        val provider = ScriptedProvider(GoalSummary("자료를 정리했다"), Action(first))
        val again = makeFlow(provider, preparing = false)
        again.retrySuggestion()
        again.awaitSuggestion()
        val criteriaRequest = again.state.value.suggestionInput!!.requestId
        assertTrue(failure { again.updateSuggestionInput("다른 질문의 늦은 입력", questionRequest) } is ProgressFlowException)
        again.run(Drafts(completionCriteria = "자료 목록이 한 곳에 있다")) {}
        closeAll()
        val last = makeFlow(provider, preparing = false)
        assertEquals(SuggestionInput(criteriaRequest, "자료 목록이 한 곳에 있다"), last.state.value.suggestionInput)
        last.confirmGoal("자료 목록이 한 곳에 있다")
        last.awaitSuggestion()
        assertNull(last.state.value.suggestionInput)
        assertTrue(failure { last.updateSuggestionInput("이전 완료 조건", criteriaRequest) } is ProgressFlowException)
        assertEquals("자료 목록이 한 곳에 있다", last.state.value.goal?.completionCriteria)
    }

    @Test
    fun testInvalidOptionalInputStaysInDraftWithoutRequestingProvider() = runBlocking {
        val provider = ScriptedProvider(GoalSummary("정리를 마쳤다"))
        val flow = makeFlow(provider, preparing = false)
        val links = GoalContextField.MATERIAL_LINKS
        val minutes = GoalContextField.AVAILABLE_MINUTES
        for ((input, invalid) in listOf(
            GoalInput("정리", materialLinks = "file:///private/tmp/file") to listOf(links),
            GoalInput("정리", availableMinutes = "-3") to listOf(minutes),
            GoalInput("정리", materialLinks = "https://example.com", availableMinutes = "abc") to listOf(minutes),
            GoalInput("정리", materialLinks = "file:///private/tmp/file", availableMinutes = "0") to listOf(links, minutes),
        )) {
            flow.updateGoalInput(input)
            val error = failure { flow.prepareGoal() }
            assertEquals(ProgressFlowException.Reason.INVALID_GOAL_CONTEXT, (error as ProgressFlowException).reason)
            assertEquals(invalid, error.invalidFields)
            assertEquals(input, flow.state.value.goalInput)
            assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        }
        assertTrue(provider.requests.isEmpty())
    }

    // 저장한 목표의 맥락은 고칠 수 없다. 보낼 수 없는 길이는 목표로 저장하기 전에 막는다.
    @Test
    fun testOversizedBlockerStaysInDraftWithoutStoringGoal() = runBlocking {
        val provider = ScriptedProvider(GoalSummary("정리를 마쳤다"))
        val flow = makeFlow(provider, preparing = false)
        val limit = "가".repeat(682) + "xx"
        assertGoalInputRejected(GoalInput("정리", blocker = limit + "x"), ProgressFlowException.Reason.GOAL_BLOCKER_TOO_LONG, flow, provider)

        flow.prepareGoal(GoalInput("정리", blocker = " $limit\n"))
        flow.awaitSuggestion()
        assertEquals(listOf<String?>(limit), provider.requests.map { it.blocker })
        assertEquals(ProgressScreen.PreparingGoal(null, "정리를 마쳤다", null), flow.state.value.screen)
    }

    @Test
    fun testOversizedGoalInputStaysInDraftWithoutStoringGoal() = runBlocking {
        val provider = ScriptedProvider(GoalSummary("정리를 마쳤다"))
        val flow = makeFlow(provider, preparing = false)
        // 첫 목표의 준비 요청과 같은 본문에서 발췌만 늘려 24 KiB 경계를 만든다.
        val base = SuggestionRequest(SuggestionKind.GOAL_PREPARATION, "정리", context = GoalContext(materialExcerpt = "x"), stateKey = "1:0")
        val limit = "x".repeat(24 * 1024 - ServerSuggestionProvider.requestBody(base).size + 1)
        assertGoalInputRejected(GoalInput("정리", materialExcerpt = limit + "x"), ProgressFlowException.Reason.GOAL_INPUT_TOO_LONG, flow, provider)
        // 요청 본문 상한 32 KiB까지 넘는 붙여넣기도 같은 안내다.
        assertGoalInputRejected(GoalInput("정리", materialExcerpt = "가".repeat(12_000)), ProgressFlowException.Reason.GOAL_INPUT_TOO_LONG, flow, provider)

        flow.prepareGoal(GoalInput("정리", materialExcerpt = limit))
        flow.awaitSuggestion()
        assertEquals(listOf(24 * 1024), provider.requests.map { ServerSuggestionProvider.requestBody(it).size })
        assertEquals(ProgressScreen.PreparingGoal(null, "정리를 마쳤다", null), flow.state.value.screen)
    }

    // 확정한 완료 조건은 고칠 수 없다. 첫 행동 요청에 담아 보낼 수 없는 길이는 확정하기 전에 막는다.
    @Test
    fun testOversizedCompletionCriteriaKeepsReviewAndDraftAndAllowsCorrection() = runBlocking {
        val provider = ScriptedProvider(GoalSummary("정리를 마쳤다"), Action(first))
        val flow = makeFlow(provider, preparing = false)
        flow.prepareGoal(GoalInput("정리"))
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(null, "정리를 마쳤다", null), flow.state.value.screen)
        val requestId = flow.state.value.suggestionInput!!.requestId
        // 첫 행동 요청과 같은 본문에서 완료 조건만 늘려 32 KiB 경계를 만든다. 완료 조건은 본문에 두 번 들어간다.
        val base = SuggestionRequest(SuggestionKind.FIRST_ACTION, "정리", completionCriteria = "x", stateKey = "1:1")
        val limit = "x".repeat((32 * 1024 - ServerSuggestionProvider.requestBody(base).size) / 2 + 1)
        // 한글은 한 글자가 3바이트다. 글자 수나 한 번 담은 크기로는 상한 안이다.
        for (text in listOf("가".repeat(6_000), limit + "x")) {
            flow.updateSuggestionInput(text, requestId)
            val before = flow.state.value
            val revision = count("SELECT revision FROM goal")
            val error = failure { flow.confirmGoal(text) }
            assertEquals(ProgressFlowException.Reason.COMPLETION_CRITERIA_TOO_LONG, (error as? ProgressFlowException)?.reason)
            assertEquals(before, flow.state.value)
            val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false).state.value
            assertEquals(before.screen, reopened.screen)
            assertEquals(text, reopened.suggestionInput?.text)
            assertEquals(GoalInput("정리"), reopened.goalInput)
            assertNull(reopened.goal?.completionCriteria)
            assertEquals(0L, count("SELECT COUNT(*) FROM goal WHERE is_confirmed"))
            assertEquals(revision, count("SELECT revision FROM goal"))
            assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE kind = 'first_action'"))
        }
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION), provider.requests.map { it.kind })

        flow.confirmGoal(limit)
        flow.awaitSuggestion()
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION, SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
        assertEquals(limit, provider.requests.last().completionCriteria)
        assertEquals(limit, flow.state.value.goal?.completionCriteria)
        assertEquals(first.task, flow.card().task)
    }

    private suspend fun assertGoalInputRejected(
        input: GoalInput, reason: ProgressFlowException.Reason, flow: ProgressFlow, provider: ScriptedProvider,
    ) {
        assertEquals(reason, (failure { flow.prepareGoal(input) } as? ProgressFlowException)?.reason)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertEquals(input, reopened.state.value.goalInput)
        assertEquals(ProgressScreen.GoalInput, reopened.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request"))
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun testWhitespaceOnlyOptionalLinkIsTreatedAsEmpty() = runBlocking {
        val provider = ScriptedProvider(GoalSummary("메모를 정리했다"))
        val flow = makeFlow(provider, preparing = false)
        flow.updateGoalInput(GoalInput("메모 정리", materialLinks = " \n\t "))
        flow.prepareGoal()
        flow.awaitSuggestion()
        assertEquals(1, provider.requests.size)
        assertTrue(provider.requests[0].context.materialLinks.isEmpty())
    }

    @Test
    fun testNonWebMaterialLinkIsRejected() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first.copy(materialLinks = listOf("file:///private/tmp/report")))))
        startGoal(flow, "보고서 정리")
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.AwaitingFirstAction("보고서 정리", SuggestionProblem.Unsuitable), flow.state.value.screen)
    }

    @Test
    fun testRunSavesGoalInputDraftBeforeCommand() = runBlocking {
        val flow = makeFlow(UnavailableSuggestionProvider, preparing = false)
        flow.run(Drafts(GoalInput("자료 정리"))) { flow.prepareGoal() }
        assertEquals("자료 정리", flow.state.value.goal?.statement)
    }

    // iOS는 행동 메모 초안과 '나중에'로 확인한다. 여기서는 목표 입력 초안으로 같은 계약을 확인한다.
    @Test
    fun testRunDoesNotRunCommandWhenDraftSaveFails() = runBlocking {
        val flow = makeFlow(UnavailableSuggestionProvider, preparing = false)
        probe.execSQL("CREATE TRIGGER reject_draft BEFORE INSERT ON app_metadata BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        var ran = false
        assertTrue(failure { flow.run(Drafts(GoalInput("다시 볼 목표"))) { ran = true } } is SQLiteException)
        assertFalse(ran)
        assertEquals(GoalInput(), flow.state.value.goalInput)
        probe.execSQL("DROP TRIGGER reject_draft")
        flow.run(Drafts(GoalInput("다시 볼 목표"))) { flow.prepareGoal() }
        assertEquals("다시 볼 목표", flow.state.value.goal?.statement)
    }

    // 화면이 보고하지 않은 입력은 저장하지도 지우지도 않는다. 입력란이 아직 없는 전환 중에 누른 명령이 저장한 초안을 빈 값으로 덮지 않는다(#447).
    @Test
    fun testRunWithoutReportedInputsKeepsSavedDrafts() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Question("어떤 자료인가요?"), GoalSummary("자료를 정리했다")), preparing = false)
        flow.updateGoalInput(GoalInput("학습 자료 정리"))
        flow.run(Drafts()) {}
        assertEquals(GoalInput("학습 자료 정리"), flow.state.value.goalInput)
        flow.prepareGoal()
        flow.awaitSuggestion()
        val request = flow.state.value.suggestionInput!!.requestId
        flow.updateSuggestionInput("작성 중인 답", request)
        flow.run(Drafts()) {}
        assertEquals(SuggestionInput(request, "작성 중인 답"), flow.state.value.suggestionInput)
    }

    @Test
    fun testRunWithoutReportedInputsKeepsSavedCompletionCriteria() = runBlocking {
        val flow = makeFlow(ScriptedProvider(GoalSummary("자료를 정리했다")), preparing = false)
        flow.prepareGoal(GoalInput("학습 자료 정리"))
        flow.awaitSuggestion()
        val request = flow.state.value.suggestionInput!!.requestId
        flow.updateSuggestionInput("고쳐 쓴 기준", request)
        flow.run(Drafts()) {}
        assertEquals(SuggestionInput(request, "고쳐 쓴 기준"), flow.state.value.suggestionInput)
    }

    @Test
    fun testGoalToFirstActionToCompletionToNextActionSurvivesReopen() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), gated = true)
        val flow = makeFlow(provider)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)

        startGoal(flow, "  주간 업무 보고서 초안 쓰기 ")
        assertEquals(ProgressScreen.AwaitingFirstAction("주간 업무 보고서 초안 쓰기", null), flow.state.value.screen)
        provider.release()
        flow.awaitSuggestion()
        assertEquals(ActionCard(flow.card().id, first.task, first.doneWhen, first.estimatedMinutes), flow.card())

        val firstCard = flow.card()
        flow.complete(firstCard.id)
        flow.complete(firstCard.id)
        assertEquals(ProgressScreen.AwaitingNextAction(null), flow.state.value.screen)
        provider.release()
        flow.awaitSuggestion()
        val secondCard = flow.card()
        assertEquals(second.task, secondCard.task)
        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.NEXT_ACTION), provider.requests.map { it.kind })
        assertEquals("주간 업무 보고서 초안 쓰기", provider.requests[0].goal)
        assertEquals(listOf(first.task), provider.requests[1].completedTasks)

        closeAll()
        val nextProvider = ScriptedProvider(Action(third))
        val reopened = makeFlow(nextProvider)
        assertEquals(ProgressScreen.CurrentAction(secondCard), reopened.state.value.screen)
        assertEquals("주간 업무 보고서 초안 쓰기", reopened.state.value.goal?.completionCriteria)
        reopened.complete(secondCard.id)
        reopened.awaitSuggestion()
        assertEquals(listOf(listOf(first.task, second.task)), nextProvider.requests.map { it.completedTasks })
        assertEquals(2L, count("SELECT COUNT(*) FROM completion"))
    }

    // 저장 실패: iOS testGoalConfirmationFailureKeepsReviewAndInputAndCanRetry
    @Test
    fun testGoalConfirmationFailureKeepsReviewAndInputAndCanRetry() = runBlocking {
        val provider = ScriptedProvider(GoalSummary("메모를 정리했다"), Action(first))
        val flow = makeFlow(provider, preparing = false)
        val input = GoalInput(statement = "메모 정리", materialExcerpt = "선택한 한 줄")
        flow.prepareGoal(input)
        flow.awaitSuggestion()
        val before = flow.state.value
        probe.execSQL(
            "CREATE TRIGGER fail_goal_confirmation BEFORE INSERT ON suggestion_request WHEN NEW.kind = 'first_action' " +
                "BEGIN SELECT RAISE(ABORT, 'test failure'); END",
        )
        assertTrue(failure { flow.confirmGoal("사용자가 확인한 조건") } is SQLiteException)
        assertEquals(before, flow.state.value)
        val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertEquals(before.screen, reopened.state.value.screen)
        assertEquals(input, reopened.state.value.goalInput)

        probe.execSQL("DROP TRIGGER fail_goal_confirmation")
        flow.confirmGoal("사용자가 확인한 조건")
        flow.awaitSuggestion()
        assertEquals("사용자가 확인한 조건", flow.state.value.goal?.completionCriteria)
        assertEquals(GoalInput(), flow.state.value.goalInput)
        assertEquals(first.task, flow.card().task)
    }

    // '완료' 연타와 동시 호출. iOS testGoalToFirstActionToCompletionToNextActionSurvivesReopen의 연속 완료를 넓힌다.
    @Test
    fun testRepeatedAndConcurrentCompletionLeavesOneRecord() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), gated = true)
        val flow = makeFlow(provider)
        startGoal(flow, "방 한 칸 정리하기")
        provider.release()
        flow.awaitSuggestion()
        val firstCard = flow.card()

        coroutineScope { repeat(20) { launch(Dispatchers.Default) { flow.complete(firstCard.id) } } }
        assertEquals(ProgressScreen.AwaitingNextAction(null), flow.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE kind = 'next_action'"))

        provider.release()
        flow.awaitSuggestion()
        // 이미 완료한 행동에 대한 늦은 호출은 새 현재 행동을 완료하지 않는다.
        flow.complete(firstCard.id)
        assertEquals(second.task, flow.card().task)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
    }

    // iOS testUnsavedSuggestionResultShowsFailureAndCanBeRetried. iOS는 DB 잠금으로, 여기서는 트리거로 결과 저장을 막는다.
    @Test
    fun testUnsavedSuggestionResultShowsFailureAndCanBeRetried() = runBlocking {
        probe.execSQL("CREATE TRIGGER fail_action BEFORE INSERT ON action BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        val flow = makeFlow(ScriptedProvider(Action(first), Action(first)))
        startGoal(flow, "주간 업무 보고서 초안 쓰기")
        flow.awaitSuggestion()
        val failed = ProgressScreen.AwaitingFirstAction("주간 업무 보고서 초안 쓰기", SuggestionProblem.Failure(SuggestionFailure.FAILED))
        assertEquals(failed, flow.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'pending'"))

        probe.execSQL("DROP TRIGGER fail_action")
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(first.task, flow.card().task)
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'pending'"))
    }

    // 공급자가 자기 취소가 아닌 취소 예외(내부 시간 제한 등)를 던져도 요청이 pending으로 남지 않는다.
    @Test
    fun testProviderCancellationExceptionEndsRequestAsFailure() = runBlocking {
        val flow = makeFlow(ActionSuggestionProvider { kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.awaitCancellation() } })
        startGoal(flow, "방 한 칸 정리하기")
        flow.awaitSuggestion()
        val failed = ProgressScreen.AwaitingFirstAction("방 한 칸 정리하기", SuggestionProblem.Failure(SuggestionFailure.FAILED))
        assertEquals(failed, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'pending'"))
    }

    @Test
    fun testDelayedResultIsAppliedAndRetryWhileWaitingIsIgnored() = runBlocking {
        val provider = HeldProvider(Action(first))
        val flow = makeFlow(provider)
        startGoal(flow, "통계 강의 1장 끝내기")
        assertEquals(ProgressScreen.AwaitingFirstAction("통계 강의 1장 끝내기", null), flow.state.value.screen)

        flow.retrySuggestion()
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE kind != 'goal_preparation'"))

        provider.release()
        flow.awaitSuggestion()
        assertEquals(first.task, flow.card().task)
        assertEquals(1, provider.requests.get())
    }

    @Test
    fun testResultForChangedRevisionIsNotApplied() = runBlocking {
        val provider = HeldProvider(Action(first))
        val flow = makeFlow(provider)
        startGoal(flow, "방 한 칸 정리하기")
        probe.execSQL("UPDATE goal SET revision = revision + 1")
        provider.release()
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.AwaitingFirstAction("방 한 칸 정리하기", SuggestionProblem.Interrupted), flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
    }

    // 같은 목표에 pending 요청은 하나다. 다른 종류의 대기 요청은 완료를 막지 않고 끝난다.
    @Test
    fun testCompletionWhileAnotherSuggestionIsPendingSucceeds() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), gated = true)
        val flow = makeFlow(provider)
        startGoal(flow, "주간 업무 보고서 초안 쓰기")
        provider.release()
        flow.awaitSuggestion()
        probe.execSQL(
            "INSERT INTO suggestion_request (goal_id, kind, goal_revision, status, created_at) " +
                "SELECT id, 'smaller', revision, 'pending', 0 FROM goal",
        )

        flow.complete(flow.card().id)
        assertEquals(ProgressScreen.AwaitingNextAction(null), flow.state.value.screen)
        provider.release()
        flow.awaitSuggestion()
        assertEquals(second.task, flow.card().task)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE kind = 'smaller' AND status = 'interrupted'"))
    }

    // 행동 결과·입력 초안·카드 상세(#351). 이름은 iOS `ProgressFlowTests`와 같다.

    @Test
    fun testDraftAutosavesAndSurvivesReopenWithoutBecomingResult() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first)))
        val card = firstCard(flow)
        flow.updateDraft("첫 문장\n작성 중", card.id)
        flow.updateDraft("고친 문장\n작성 중", card.id)

        val restored = makeFlow(UnavailableSuggestionProvider).card()
        assertEquals("고친 문장\n작성 중", restored.draft)
        assertTrue(restored.results.isEmpty())
        assertEquals(card.id, restored.id)
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note"))
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))
    }

    @Test
    fun testCardRestoresTargetLinksAndEarlierResultsForSameTarget() = runBlocking {
        val initial = first.copy(targetName = "업무 보고서")
        val other = second.copy(targetName = "다른 문서")
        val next = third.copy(
            targetName = "업무 보고서",
            targetDescription = "이번 주 업무를 적은 문서",
            materialLinks = listOf("https://example.com/report"),
        )
        val flow = makeFlow(ScriptedProvider(Action(initial), Action(other), Action(next)))
        val firstCard = firstCard(flow)
        flow.recordResult("확인한 기간: 10월 첫째 주", firstCard.id)
        flow.updateDraft("이 초안은 앞선 결과가 아니다", firstCard.id)
        flow.complete(firstCard.id)
        flow.awaitSuggestion()
        val secondCard = flow.card()
        flow.recordResult("다른 문서의 결과", secondCard.id)
        flow.complete(secondCard.id)
        flow.awaitSuggestion()

        val restored = makeFlow(UnavailableSuggestionProvider).card()
        assertEquals("업무 보고서", restored.targetName)
        assertEquals("이번 주 업무를 적은 문서", restored.targetDescription)
        assertEquals(listOf("https://example.com/report"), restored.materialLinks)
        assertEquals(listOf("확인한 기간: 10월 첫째 주"), restored.previousResults.map { it.body })
        assertTrue(restored.results.isEmpty())
        assertEquals("", restored.draft)
    }

    @Test
    fun testFailedResultCommitKeepsDraftAndScreenAndCanRetry() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first)))
        val card = firstCard(flow)
        flow.updateDraft("지우면 안 되는 초안", card.id)
        val before = flow.state.value.screen
        probe.execSQL("CREATE TRIGGER reject_draft_delete BEFORE DELETE ON action_note BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        assertTrue(failure { flow.recordResult("지우면 안 되는 초안", card.id) } is SQLiteException)
        assertEquals(before, flow.state.value.screen)
        assertEquals(before, makeFlow(UnavailableSuggestionProvider).state.value.screen)

        probe.execSQL("DROP TRIGGER reject_draft_delete")
        flow.recordResult("지우면 안 되는 초안", card.id)
        val saved = flow.card()
        assertEquals(listOf("지우면 안 되는 초안"), saved.results.map { it.body })
        assertEquals("", saved.draft)
    }

    // 사라지는 카드에 늦게 들어온 입력이 새 카드나 DB에 섞이지 않는다.
    @Test
    fun testStaleActionCannotSaveDraftIntoAnotherCard() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(second)))
        val old = firstCard(flow)
        flow.complete(old.id)
        flow.awaitSuggestion()
        val current = flow.state.value.screen
        val stale = failure { flow.updateDraft("늦은 입력", old.id) }
        assertEquals(ProgressFlowException.Reason.ACTION_NOT_CURRENT, (stale as ProgressFlowException).reason)
        assertTrue(failure { flow.recordResult("늦은 결과", old.id) } is ProgressFlowException)
        assertEquals(current, flow.state.value.screen)
        assertEquals(current, makeFlow(UnavailableSuggestionProvider).state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM action_note"))
    }

    @Test
    fun testSameTargetNameInDifferentGoalDoesNotShareResults() = runBlocking {
        val proposed = first.copy(targetName = "같은 이름의 자료")
        val flow = makeFlow(ScriptedProvider(Action(proposed)))
        val card = firstCard(flow)
        flow.recordResult("이 목표에만 남긴 결과", card.id)

        val other = newGoalFlow(ScriptedProvider(Action(proposed)))
        startGoal(other, "다른 목표")
        other.awaitSuggestion()
        val current = other.card()
        assertEquals("같은 이름의 자료", current.targetName)
        assertTrue(current.previousResults.isEmpty())
        assertTrue(current.results.isEmpty())
        assertEquals("", current.draft)
    }

    // iOS testDraftSaveAfterUnsavedSuggestionResultKeepsRetryAvailable은 '더 작게' 대기 중에 카드가 남는 경로다.
    // Android에는 아직 '더 작게'가 없어 #353에서 옮긴다. 초안 저장도 다른 명령처럼 `perform`을 거쳐 실패 상태를 함께 저장한다.

    @Test
    fun testBlankResultIsNotRecorded() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first)))
        val card = firstCard(flow)
        flow.updateDraft(" \n ", card.id)
        val error = failure { flow.recordResult(" \n ", card.id) }
        assertEquals(ProgressFlowException.Reason.EMPTY_RESULT, (error as ProgressFlowException).reason)
        assertEquals(" \n ", flow.card().draft)
        assertEquals(0L, count("SELECT COUNT(*) FROM action_note WHERE NOT is_draft"))
    }

    @Test
    fun testFirstActionFailureKeepsGoalWithoutAutomaticRetry() = runBlocking {
        val all = SuggestionFailure.entries
        val provider = ScriptedProvider(failures(*all.toTypedArray()))
        for (failure in all) {
            val goal = "목표 ${failure.raw}"
            val flow = newGoalFlow(provider)
            startGoal(flow, goal)
            flow.awaitSuggestion()
            assertEquals(ProgressScreen.AwaitingFirstAction(goal, SuggestionProblem.Failure(failure)), flow.state.value.screen)
            assertEquals(goal, flow.state.value.goal?.statement)
        }
        delay(50)
        assertEquals(all.size, provider.requests.size)
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
    }

    @Test
    fun testNextActionFailureKeepsCompletionOffline() = runBlocking {
        val all = SuggestionFailure.entries
        val provider = ScriptedProvider(all.flatMap { listOf(Result.success(Action(first))) + failures(it) }, gated = true)
        for (failure in all) {
            val flow = newGoalFlow(provider)
            startGoal(flow, "목표 ${failure.raw}")
            provider.release()
            flow.awaitSuggestion()
            flow.complete(flow.card().id)
            assertEquals(ProgressScreen.AwaitingNextAction(null), flow.state.value.screen)
            provider.release()
            flow.awaitSuggestion()
            assertEquals(ProgressScreen.AwaitingNextAction(SuggestionProblem.Failure(failure)), flow.state.value.screen)
        }
        delay(50)
        assertEquals(all.size * 2, provider.requests.size)

        val reopened = makeFlow(ScriptedProvider())
        assertEquals(ProgressScreen.AwaitingNextAction(SuggestionProblem.Failure(all.last())), reopened.state.value.screen)
        assertEquals(all.size.toLong(), count("SELECT COUNT(*) FROM completion"))
    }

    @Test
    fun testCancelReachesProviderAndKeepsGoal() = runBlocking {
        val provider = SuspendedProvider()
        val flow = makeFlow(provider)
        startGoal(flow, "통계 강의 1장 끝내기")
        awaitRequest(provider.requests)
        flow.cancelSuggestion()
        val cancelled = ProgressScreen.AwaitingFirstAction("통계 강의 1장 끝내기", SuggestionProblem.Cancelled)
        assertEquals(cancelled, flow.state.value.screen)
        flow.awaitSuggestion()
        assertTrue(provider.cancelled)
        assertEquals(cancelled, flow.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'cancelled'"))
        // 취소한 뒤의 취소는 무시한다. 다시 시도는 같은 종류로 한 번만 요청한다.
        flow.cancelSuggestion()
        flow.retrySuggestion()
        assertEquals(ProgressScreen.AwaitingFirstAction("통계 강의 1장 끝내기", null), flow.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'cancelled'"))
        withTimeout(5_000) { while (provider.requests.get() < 2) delay(10) }
    }

    @Test
    fun testResultArrivingAfterCancelIsNotApplied() = runBlocking {
        val provider = HeldProvider(Action(first))
        val flow = makeFlow(provider)
        startGoal(flow, "방 한 칸 정리하기")
        awaitRequest(provider.requests)
        flow.cancelSuggestion()
        provider.release()
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.AwaitingFirstAction("방 한 칸 정리하기", SuggestionProblem.Cancelled), flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
    }

    @Test
    fun testPendingSuggestionIsInterruptedAfterReopenAndCanBeRetried() = runBlocking {
        val waiting = makeFlow(SuspendedProvider())
        startGoal(waiting, "통계 강의 1장 끝내기")
        assertEquals(ProgressScreen.AwaitingFirstAction("통계 강의 1장 끝내기", null), waiting.state.value.screen)
        closeAll()

        val provider = ScriptedProvider(Action(first))
        val reopened = makeFlow(provider)
        assertEquals(ProgressScreen.AwaitingFirstAction("통계 강의 1장 끝내기", SuggestionProblem.Interrupted), reopened.state.value.screen)
        assertTrue(provider.requests.isEmpty())

        reopened.retrySuggestion()
        reopened.awaitSuggestion()
        assertEquals(first.task, reopened.card().task)
        assertEquals(listOf(SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
    }

    @Test
    fun testPendingNextActionIsInterruptedAfterReopenAndKeepsCompletion() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first)))
        startGoal(flow, "주간 업무 보고서 초안 쓰기")
        flow.awaitSuggestion()
        closeAll()
        val waiting = makeFlow(SuspendedProvider())
        waiting.complete(waiting.card().id)
        assertEquals(ProgressScreen.AwaitingNextAction(null), waiting.state.value.screen)
        closeAll()

        val reopened = makeFlow(ScriptedProvider())
        assertEquals(ProgressScreen.AwaitingNextAction(SuggestionProblem.Interrupted), reopened.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
    }

    @Test
    fun testGoalPreparationInterruptedOnReopenKeepsInputAndCanRetry() = runBlocking {
        val input = GoalInput(statement = "기초 단원 학습하기", availableMinutes = "10")
        val held = HeldProvider(GoalSummary("기초 개념을 설명할 수 있다"))
        val flow = makeFlow(held, preparing = false)
        flow.prepareGoal(input)
        assertTrue(flow.state.value.screen.isWaitingForSuggestion)
        assertTrue(failure { flow.confirmGoal("아직 확인하지 않았다") } is ProgressFlowException)
        val provider = ScriptedProvider(GoalSummary("학습한 내용을 설명할 수 있다"))
        val reopened = makeFlow(provider, preparing = false)
        assertEquals(input, reopened.state.value.goalInput)
        assertEquals(ProgressScreen.PreparingGoal(null, null, SuggestionProblem.Interrupted), reopened.state.value.screen)
        assertTrue(provider.requests.isEmpty())

        held.release()
        flow.awaitSuggestion()
        assertEquals(reopened.state.value.screen, flow.state.value.screen)
        reopened.retrySuggestion()
        reopened.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(null, "학습한 내용을 설명할 수 있다", null), reopened.state.value.screen)
        assertNull(reopened.state.value.goal?.context?.currentState)
        assertNull(reopened.state.value.goal?.completionCriteria)
    }

    // JVM CandidatePolicyTest의 같은 이름 테스트가 규칙을, 이 테스트는 요청의 완료 목록이 채워지는 실제 경로를 확인한다.
    @Test
    fun testRepeatedCompletedActionIsNotApplied() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(first.copy(task = "  ${first.task}\n"))))
        startGoal(flow, "방 한 칸 정리하기")
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.AwaitingNextAction(SuggestionProblem.Unsuitable), flow.state.value.screen)
    }

    // 더 작게(#353). 이름은 iOS ProgressFlowTests와 같다.

    @Test
    fun testSmallerThenCompleteKeepsSplitSourceAndGoalOpen() = runBlocking {
        val provider = ScriptedProvider(Action(first), SuggestionCandidate.MinimalAction(smaller), Action(second), gated = true)
        val flow = makeFlow(provider)
        startGoal(flow, "주간 업무 보고서 초안 쓰기")
        provider.release()
        flow.awaitSuggestion()
        val source = flow.card()
        probe.execSQL("UPDATE goal SET blocker = '시간이 부족함', completion_criteria = '초안 한 쪽'")

        flow.makeSmaller()
        // 질문 없이 바로 요청한다.
        assertEquals(current(source, SmallerStatus.Waiting), flow.state.value.screen)
        provider.release()
        flow.awaitSuggestion()
        val small = flow.card()
        assertNull(flow.smaller())
        assertEquals(smaller.task, small.task)
        assertEquals(ActionCard.Origin(source.id, first.task), small.origin)
        assertEquals("split", status(first.task))

        flow.complete(small.id)
        provider.release()
        flow.awaitSuggestion()
        assertEquals("done", status(smaller.task))
        assertEquals("split", status(first.task))
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE status = 'active' AND completion_criteria = '초안 한 쪽'"))

        val requests = provider.requests
        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.NEXT_ACTION), requests.map { it.kind })
        assertEquals(card(first), requests[1].currentAction)
        assertEquals("시간이 부족함", requests[1].blocker)
        // 작은 행동을 완료한 뒤에도 분할 원본의 남은 범위를 다음 요청에 전달한다.
        assertEquals(card(first), requests[2].currentAction)
        assertEquals(listOf(smaller.task), requests[2].completedTasks)
    }

    @Test
    fun testSmallerThenUndoRestoresSourceAndKeepsResults() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(smaller)))
        val source = firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val small = flow.card()
        probe.execSQL("INSERT INTO action_note (action_id, body, is_draft, updated_at) VALUES (${small.id}, '제목: 주간 보고', 0, 0)")

        flow.undoSplit()
        assertEquals(current(source), flow.state.value.screen)
        assertEquals("deferred", status(smaller.task))
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note"))
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))

        // 분할 원본은 되돌릴 대상이 없다.
        flow.undoSplit()
        assertEquals(current(source), flow.state.value.screen)

        closeAll()
        assertEquals(current(source), makeFlow(ScriptedProvider()).state.value.screen)
    }

    @Test
    fun testRepeatedSmallerSendsSplitSourcesAndUndoesOneStep() = runBlocking {
        val smallest = ProposedAction("메모 앱 열기", "메모 앱이 열려 있다", 1)
        val provider = ScriptedProvider(Action(first), Action(smaller), Action(smallest))
        val flow = makeFlow(provider)
        firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val small = flow.card()
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(ActionCard.Origin(small.id, smaller.task), flow.card().origin)

        // 공급자가 같은 행동을 이미 나눴는지 알 수 있게 분할 원본을 처음 것부터 담는다.
        assertEquals(emptyList<String>(), provider.requests[1].splitSources)
        assertEquals(card(smaller), provider.requests[2].currentAction)
        assertEquals(listOf(first.task), provider.requests[2].splitSources)

        flow.undoSplit()
        assertEquals(current(small), flow.state.value.screen)
    }

    @Test
    fun testQuestionAnswerIsSavedAsBlockerAndSentWithNextRequest() = runBlocking {
        // 답한 뒤 `Waiting`을 보기 전에 결과가 적용되지 않도록 마지막 요청만 붙잡는다(#521).
        val provider = ScriptedProvider(Action(first), Question(question), Action(smaller), gated = true)
        repeat(2) { provider.release() }
        val flow = makeFlow(provider)
        val source = firstCard(flow)

        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(current(source, SmallerStatus.Question(question)), flow.state.value.screen)
        assertEquals("current", status(first.task))
        val requestId = flow.state.value.suggestionInput!!.requestId
        flow.updateSuggestionInput(" 어떤 자료를 봐야 할지 모름 ", requestId)

        closeAll()
        val reopened = makeFlow(provider)
        assertEquals(current(source, SmallerStatus.Question(question)), reopened.state.value.screen)
        assertEquals(" 어떤 자료를 봐야 할지 모름 ", reopened.state.value.suggestionInput?.text)
        assertEquals(ProgressFlowException.Reason.EMPTY_ANSWER, (failure { reopened.answerQuestion("  ") } as ProgressFlowException).reason)
        reopened.answerQuestion(" 어떤 자료를 봐야 할지 모름 ")
        assertEquals(SmallerStatus.Waiting, reopened.smaller())
        assertNull(reopened.state.value.suggestionInput)
        provider.release()
        reopened.awaitSuggestion()
        assertEquals(smaller.task, reopened.card().task)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE blocker = '어떤 자료를 봐야 할지 모름'"))

        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.SMALLER), provider.requests.map { it.kind })
        assertNull(provider.requests[1].blocker)
        assertEquals("어떤 자료를 봐야 할지 모름", provider.requests[2].blocker)
    }

    // #424: 화면이 '답하기'를 누른 순간 보던 질문의 요청 ID를 넘긴다. iOS는 명령이 메인 스레드에서 끊김 없이 실행돼 이 틈이 없다.
    @Test
    fun testAnswerToAnEarlierQuestionIsNotSavedAfterTheNextQuestionIsApplied() = runBlocking {
        val next = "어떤 자료가 먼저 필요한가요?"
        val provider = ScriptedProvider(Action(first), Question(question), Question(next), Action(smaller))
        val flow = makeFlow(provider)
        val source = firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val earlier = flow.state.value.suggestionInput!!.requestId

        // 답하기를 누른 뒤 명령이 처리되기 전에 같은 행동의 다음 '더 작게' 질문이 먼저 적용된다.
        flow.makeSmaller()
        flow.awaitSuggestion()
        val latest = flow.state.value.suggestionInput!!.requestId
        assertTrue(earlier != latest)
        assertEquals(current(source, SmallerStatus.Question(next)), flow.state.value.screen)

        flow.run(Drafts(answer = "앞 질문의 답", requestId = earlier)) { flow.answerQuestion("앞 질문의 답", earlier) }
        // 새 질문과 그 입력 초안, 막힘 원인은 그대로이고 새 요청도 보내지 않는다.
        assertEquals(current(source, SmallerStatus.Question(next)), flow.state.value.screen)
        assertEquals(SuggestionInput(latest, null), flow.state.value.suggestionInput)
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE answer IS NOT NULL"))
        assertEquals(0L, count("SELECT COUNT(*) FROM goal WHERE blocker IS NOT NULL"))
        assertEquals(3, provider.requests.size)

        // 지금 질문의 요청 ID로는 저장한다. `Waiting` 전이는 ungated 공급자 결과와 경쟁하므로 여기서 보지 않는다
        // (testQuestionAnswerIsSavedAsBlockerAndSentWithNextRequest가 확인한다). 결과 적용을 기다린 뒤 최종 상태를 본다.
        flow.run(Drafts(answer = "자료 위치를 모름", requestId = latest)) { flow.answerQuestion("자료 위치를 모름", latest) }
        flow.awaitSuggestion()
        assertEquals(smaller.task, flow.card().task)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE blocker = '자료 위치를 모름'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE answer = '자료 위치를 모름'"))
        assertEquals("자료 위치를 모름", provider.requests[3].blocker)
    }

    @Test
    fun testUndoWhileWaitingEndsRequestAndSmallerCanStartAgain() = runBlocking {
        val setup = makeFlow(ScriptedProvider(Action(first), Action(smaller)))
        firstCard(setup)
        setup.makeSmaller()
        setup.awaitSuggestion()
        closeAll()
        val held = HeldProvider(Action(smaller))
        val flow = makeFlow(held)
        val origin = flow.card().origin!!
        flow.makeSmaller()
        awaitRequest(held.requests)
        flow.undoSplit()
        val source = flow.card()
        assertEquals(origin.id, source.id)
        held.release()
        flow.awaitSuggestion()
        // 되돌린 뒤 도착한 결과는 적용하지 않는다.
        assertEquals(current(source), flow.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'interrupted'"))

        // HeldProvider는 한 번만 풀린다. 다시 나누는 요청은 결과를 따로 붙잡는 공급자로 다시 연다.
        closeAll()
        val provider = ScriptedProvider(Action(smaller), gated = true)
        val again = makeFlow(provider)
        again.makeSmaller()
        assertEquals(current(source, SmallerStatus.Waiting), again.state.value.screen)
        provider.release()
        again.awaitSuggestion()
        assertEquals(source.id, again.card().origin?.id)
    }

    @Test
    fun testAnsweredQuestionIsNotAskedAgain() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Question(question), Question(" $question")))
        val source = firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        flow.answerQuestion("자료 위치를 모름")
        flow.awaitSuggestion()
        assertEquals(current(source, SmallerStatus.Problem(SuggestionProblem.Unsuitable)), flow.state.value.screen)
    }

    @Test
    fun testUnansweredQuestionCanBeAskedAgain() = runBlocking {
        val skipped = "어떤 자료가 먼저 필요한가요?"
        val flow = makeFlow(
            ScriptedProvider(Action(first), Question(question), Action(smaller), Action(second), Question(skipped), Action(third), Question(skipped)),
        )
        firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        flow.answerQuestion("자료 위치를 모름")
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(SmallerStatus.Question(skipped), flow.smaller())
        // 질문에 답하지 않고 완료한다. 같은 질문을 다시 받으면 보여준다.
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(SmallerStatus.Question(skipped), flow.smaller())
        assertEquals(third.task, flow.card().task)
    }

    @Test
    fun testUndoWhileWaitingCancelsProvider() = runBlocking {
        val setup = makeFlow(ScriptedProvider(Action(first), Action(smaller)))
        firstCard(setup)
        setup.makeSmaller()
        setup.awaitSuggestion()
        closeAll()
        val provider = SuspendedProvider()
        val flow = makeFlow(provider)
        flow.makeSmaller()
        awaitRequest(provider.requests)
        flow.undoSplit()
        flow.awaitSuggestion()
        assertTrue(provider.cancelled)
    }

    // iOS는 DB 잠금으로, 여기서는 트리거로 결과 저장을 막는다.
    @Test
    fun testUnsavedSmallerResultCanBeRetried() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(smaller), Action(smaller)))
        val source = firstCard(flow)
        probe.execSQL("CREATE TRIGGER fail_action BEFORE INSERT ON action BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(current(source, SmallerStatus.Problem(SuggestionProblem.Failure(SuggestionFailure.FAILED))), flow.state.value.screen)

        probe.execSQL("DROP TRIGGER fail_action")
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(smaller.task, flow.card().task)
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'pending'"))
    }

    @Test
    fun testSmallerFailureAndCancelKeepCurrentAction() = runBlocking {
        val provider = ScriptedProvider(
            listOf(Result.success(Action(first))) + failures(SuggestionFailure.TIMED_OUT) + Result.success(Question(" ")),
        )
        val flow = makeFlow(provider)
        val source = firstCard(flow)

        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(current(source, SmallerStatus.Problem(SuggestionProblem.Failure(SuggestionFailure.TIMED_OUT))), flow.state.value.screen)
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(current(source, SmallerStatus.Problem(SuggestionProblem.Unsuitable)), flow.state.value.screen)

        closeAll()
        val waiting = makeFlow(SuspendedProvider())
        waiting.makeSmaller()
        waiting.makeSmaller()
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'pending'"))
        waiting.cancelSuggestion()
        assertEquals(current(source, SmallerStatus.Problem(SuggestionProblem.Cancelled)), waiting.state.value.screen)
        assertEquals("current", status(first.task))
    }

    @Test
    fun testRemainingSplitWorkSurvivesTwoNextActionsAndReopen() = runBlocking {
        val fourth = ProposedAction("자료 저장하기", "자료가 저장됐다", 1)
        val fifth = ProposedAction("자료 위치 확인하기", "위치를 확인했다", 1)
        val provider = ScriptedProvider(Action(first), Action(second), Action(third), Action(fourth), Action(fifth))
        val flow = makeFlow(provider)
        startGoal(flow, "학습 자료 정리")
        flow.awaitSuggestion()
        flow.makeSmaller()
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        assertTrue(first.task in provider.requests.last().remainingTasks)
        assertEquals(2, provider.requests.last().completedActionIds.size)
        assertFalse(provider.requests.last().stateKey.isEmpty())

        closeAll()
        val reopened = makeFlow(provider)
        reopened.complete(reopened.card().id)
        reopened.awaitSuggestion()
        assertTrue(first.task in provider.requests.last().remainingTasks)
        assertEquals(3, provider.requests.last().completedActionIds.size)
    }

    @Test
    fun testSplitInheritsTargetAndNotesSurviveUndoAndResume() = runBlocking {
        val initial = first.copy(targetName = "업무 보고서", targetDescription = "내가 작성 중인 보고서", materialLinks = listOf("https://example.com/report"))
        val flow = makeFlow(ScriptedProvider(Action(initial), Action(smaller)))
        val source = firstCard(flow)
        flow.recordResult("원본에 남긴 결과", source.id)
        flow.updateDraft("원본 초안", source.id)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val small = flow.card()
        assertEquals(initial.targetName, small.targetName)
        assertEquals(initial.targetDescription, small.targetDescription)
        assertEquals(initial.materialLinks, small.materialLinks)
        assertEquals(listOf("원본에 남긴 결과"), small.previousResults.map { it.body })
        flow.recordResult("작은 행동의 결과", small.id)
        flow.updateDraft("작은 행동 초안", small.id)
        flow.undoSplit()

        closeAll()
        val restored = makeFlow(UnavailableSuggestionProvider).card()
        assertEquals("원본 초안", restored.draft)
        assertEquals(listOf("원본에 남긴 결과"), restored.results.map { it.body })
        assertEquals(listOf("작은 행동의 결과"), restored.previousResults.map { it.body })
        val reopened = makeFlow(UnavailableSuggestionProvider)
        reopened.deferAction()
        reopened.awaitSuggestion()
        reopened.resume(small.id)
        val resumed = reopened.card()
        assertEquals(listOf("작은 행동의 결과"), resumed.results.map { it.body })
        assertEquals("작은 행동 초안", resumed.draft)
    }

    // 화면이 누른 카드의 ID를 넘기면 그사이 바뀐 현재 행동에는 더 작게·되돌리기를 실행하지 않는다.
    @Test
    fun testSmallerAndUndoIgnoreAStaleCard() = runBlocking {
        val smallest = ProposedAction("메모 앱 열기", "메모 앱이 열려 있다", 1)
        val provider = ScriptedProvider(Action(first), Action(smaller), Action(smallest))
        val flow = makeFlow(provider)
        val source = firstCard(flow)
        flow.makeSmaller(source.id)
        flow.awaitSuggestion()
        val small = flow.card()
        flow.makeSmaller(source.id)
        assertEquals(current(small), flow.state.value.screen)
        flow.makeSmaller(small.id)
        flow.awaitSuggestion()
        val tiny = flow.card()
        // 작은 행동 카드에서 누른 되돌리기가 더 작은 행동에 닿지 않는다.
        flow.undoSplit(small.id)
        assertEquals(current(tiny), flow.state.value.screen)
        flow.undoSplit(tiny.id)
        assertEquals(current(small), flow.state.value.screen)
        assertEquals(3, provider.requests.size)
    }

    // 나중에·보류 중·재개(#354). 이름은 iOS ProgressFlowTests와 같다.
    // iOS는 명령이 메인 스레드에서 동기로 끝난다. 대기 화면을 확인하는 테스트는 gated 공급자로 결과 도착을 늦춘다.

    private fun onHold(vararg deferred: ActionCard, status: HoldStatus) =
        ProgressScreen.OnHold(deferred.map { ActionCard(it.id, it.task, it.doneWhen, it.estimatedMinutes) }, status)

    @Test
    fun testDeferRequestsReplacementAndKeepsDeferredAction() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), gated = true)
        provider.release()
        val flow = makeFlow(provider)
        val deferred = firstCard(flow)
        probe.execSQL(
            "INSERT INTO action_note (action_id, body, is_draft, updated_at) VALUES (?, '메모 위치 확인', 0, ?)",
            arrayOf(deferred.id, System.currentTimeMillis()),
        )

        flow.deferAction()
        assertEquals(onHold(deferred, status = HoldStatus.Waiting), flow.state.value.screen)
        provider.release()
        flow.awaitSuggestion()
        val replacement = flow.card()
        assertEquals(second.task, replacement.task)
        assertNull(replacement.origin)
        assertEquals("deferred", status(first.task))
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note"))
        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.REPLACEMENT), provider.requests.map { it.kind })
        assertEquals(listOf(first.task), provider.requests[1].deferredTasks)
    }

    @Test
    fun testDeferWithoutReplacementShowsOnHoldWithoutSwitchingGoal() = runBlocking {
        val provider = ScriptedProvider(Action(third), Action(first), NoAction, Action(first), gated = true)
        repeat(3) { provider.release() }
        val other = makeFlow(provider)
        startGoal(other, "다른 목표")
        other.awaitSuggestion()
        // iOS는 같은 흐름에서 새 목표를 시작한다. Android에는 아직 새 목표 명령이 없어 [newGoalFlow]를 쓴다.
        val flow = newGoalFlow(provider)
        val deferred = firstCard(flow)

        flow.deferAction()
        flow.awaitSuggestion()
        assertEquals(onHold(deferred, status = HoldStatus.NoAction), flow.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` = 'selected_goal_id' AND value = (SELECT MAX(id) FROM goal)"))

        // 같은 행동을 대체 후보로 받으면 적용하지 않는다.
        flow.retrySuggestion()
        assertEquals(onHold(deferred, status = HoldStatus.Waiting), flow.state.value.screen)
        provider.release()
        flow.awaitSuggestion()
        assertEquals(onHold(deferred, status = HoldStatus.Problem(SuggestionProblem.Unsuitable)), flow.state.value.screen)
    }

    @Test
    fun testResumeRestoresDeferredActionWithoutResolvingAnything() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), NoAction))
        val deferred = firstCard(flow)
        probe.execSQL("UPDATE goal SET blocker = '자료가 없음'")
        flow.deferAction()
        flow.awaitSuggestion()

        flow.resume(deferred.id)
        assertEquals(current(deferred), flow.state.value.screen)
        assertEquals("current", status(first.task))
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE blocker = '자료가 없음'"))
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))
    }

    @Test
    fun testResumeFromCurrentActionDefersTheCurrentOne() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(second)))
        val deferred = firstCard(flow)
        flow.deferAction()
        flow.awaitSuggestion()
        val replacement = flow.card()
        assertEquals(listOf(deferred.id), flow.state.value.goal?.deferredActions?.map { it.id })

        flow.resume(deferred.id)
        assertEquals(deferred.id, flow.card().id)
        assertEquals("deferred", status(second.task))
        assertEquals(listOf(replacement.id), flow.state.value.goal?.deferredActions?.map { it.id })
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(ProgressFlowException.Reason.DEFERRED_ACTION_NOT_FOUND, (failure { flow.resume(deferred.id) } as ProgressFlowException).reason)
        // 재개할 행동이 없으면 현재 행동을 보류한 쓰기도 되돌린다.
        assertTrue(failure { flow.resume(Long.MAX_VALUE) } is ProgressFlowException)
        assertEquals("current", status(first.task))
        val reopened = makeFlow(SuspendedProvider())
        assertEquals(deferred.id, reopened.card().id)
        assertEquals(listOf(replacement.id), reopened.state.value.goal?.deferredActions?.map { it.id })
    }

    @Test
    fun testResumeWhileSmallerWaitsEndsTheRequest() = runBlocking {
        val before = makeFlow(ScriptedProvider(Action(first), Action(second)))
        val deferredId = firstCard(before).id
        before.deferAction()
        before.awaitSuggestion()
        closeAll()

        val provider = SuspendedProvider()
        val flow = makeFlow(provider)
        flow.makeSmaller()
        awaitRequest(provider.requests)
        flow.resume(deferredId)
        flow.awaitSuggestion()
        assertTrue(provider.cancelled)
        assertEquals(deferredId, flow.card().id)
        assertNull(flow.smaller())
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'pending'"))
    }

    @Test
    fun testOnHoldSurvivesReopenAndPendingReplacementCanBeRetried() = runBlocking {
        val before = makeFlow(ScriptedProvider(Action(first), NoAction))
        val deferred = firstCard(before)
        before.deferAction()
        before.awaitSuggestion()
        closeAll()
        assertEquals(onHold(deferred, status = HoldStatus.NoAction), makeFlow(SuspendedProvider()).state.value.screen)

        val waiting = makeFlow(SuspendedProvider())
        waiting.resume(deferred.id)
        waiting.deferAction()
        assertEquals(onHold(deferred, status = HoldStatus.Waiting), waiting.state.value.screen)
        closeAll()

        val provider = ScriptedProvider(Action(second))
        val reopened = makeFlow(provider)
        assertEquals(onHold(deferred, status = HoldStatus.Problem(SuggestionProblem.Interrupted)), reopened.state.value.screen)
        reopened.retrySuggestion()
        reopened.awaitSuggestion()
        assertEquals(second.task, reopened.card().task)
        assertEquals(listOf(SuggestionKind.REPLACEMENT), provider.requests.map { it.kind })
    }

    @Test
    fun testDeferredActionCanBeResumedAfterNextActionFails() = runBlocking {
        val provider = ScriptedProvider(
            listOf(Result.success(Action(first)), Result.success(Action(second))) + failures(SuggestionFailure.TIMED_OUT), gated = true,
        )
        repeat(2) { provider.release() }
        val flow = makeFlow(provider)
        val deferred = firstCard(flow)
        flow.deferAction()
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        // 다음 행동을 기다리는 동안에도 보류한 행동을 보여준다.
        assertEquals(onHold(deferred, status = HoldStatus.Waiting), flow.state.value.screen)
        provider.release()
        flow.awaitSuggestion()
        val failed = onHold(deferred, status = HoldStatus.Problem(SuggestionProblem.Failure(SuggestionFailure.TIMED_OUT)))
        assertEquals(failed, flow.state.value.screen)
        assertEquals(failed, makeFlow(SuspendedProvider()).state.value.screen)

        flow.resume(deferred.id)
        assertEquals(current(deferred), flow.state.value.screen)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
    }

    @Test
    fun testFailedNextActionIsRetriedAsNextActionWhileOnHold() = runBlocking {
        val provider = ScriptedProvider(
            listOf(Result.success(Action(first)), Result.success(Action(second))) + failures(SuggestionFailure.TIMED_OUT) +
                Result.success(Action(third)),
        )
        val flow = makeFlow(provider)
        firstCard(flow)
        flow.deferAction()
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(third.task, flow.card().task)
        // 실패한 다음 행동은 같은 종류로 다시 요청한다. 보류 목록은 계속 담는다.
        assertEquals(
            listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.REPLACEMENT, SuggestionKind.NEXT_ACTION, SuggestionKind.NEXT_ACTION),
            provider.requests.map { it.kind },
        )
        assertEquals(listOf(first.task), provider.requests[3].deferredTasks)
    }

    @Test
    fun testNextActionMatchingDeferredActionIsNotApplied() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), Action(first))
        val flow = makeFlow(provider)
        val deferred = firstCard(flow)
        flow.deferAction()
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        assertEquals(onHold(deferred, status = HoldStatus.Problem(SuggestionProblem.Unsuitable)), flow.state.value.screen)
        assertEquals(SuggestionKind.NEXT_ACTION, provider.requests[2].kind)
        assertEquals(listOf(first.task), provider.requests[2].deferredTasks)
    }

    @Test
    fun testResumedUndoneSmallActionHasNoUndo() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(smaller), NoAction))
        firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val small = flow.card()
        flow.undoSplit()
        flow.deferAction()
        flow.awaitSuggestion()
        val screen = flow.state.value.screen as ProgressScreen.OnHold
        assertEquals(HoldStatus.NoAction, screen.status)
        assertEquals(listOf(first.task, smaller.task), screen.deferred.map { it.task })

        // 분할 원본이 이미 보류라서 작은 행동을 재개해도 되돌릴 원본이 없다.
        flow.resume(small.id)
        assertNull(flow.card().origin)
    }

    // #428: 되돌린 뒤 원본을 다시 나누면 원본이 다시 `split`이 된다. 그래도 되돌려 보류한 작은 행동은 재개해도 되돌릴 수 없다.
    @Test
    fun testResumedUndoneSmallActionHasNoUndoAfterSourceIsSplitAgain() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(smaller), Action(third)))
        val source = firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val undone = flow.card()
        flow.undoSplit()
        flow.makeSmaller()
        flow.awaitSuggestion()
        val latest = flow.card()
        assertEquals(third.task, latest.task)
        assertEquals(source.id, latest.origin?.id)

        flow.resume(undone.id)
        assertEquals(undone.id, flow.card().id)
        assertNull(flow.card().origin)

        // 되돌리지 않고 보류만 한 가장 최근 분할은 재개한 뒤에도 되돌릴 수 있다.
        flow.resume(latest.id)
        assertEquals(source.id, flow.card().origin?.id)
        flow.undoSplit()
        assertEquals(source.id, flow.card().id)
    }

    /** #435: 되돌려 보류한 작은 행동을 재개해 완료하면, 원본이 다시 나뉜 동안에도 다음 행동 요청에 원본을 담지 않는다. */
    @Test
    fun testNextActionAfterResumedUndoneSmallActionHasNoSourceContext() = runBlocking {
        val fourth = ProposedAction("메모 한 줄 덧붙이기", "한 줄이 적혀 있다", 1)
        val fifth = ProposedAction("메모 날짜 적기", "날짜가 적혀 있다", 1)
        val provider = ScriptedProvider(Action(first), Action(smaller), Action(third), Action(fourth), Action(fifth))
        val flow = makeFlow(provider)
        val source = firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val undone = flow.card()
        flow.undoSplit()
        flow.makeSmaller()
        flow.awaitSuggestion()
        val latest = flow.card()

        // 카드와 요청 맥락이 같은 기준을 쓴다. 되돌려 보류한 작은 행동에는 원본 관계가 없다.
        flow.resume(undone.id)
        assertNull(flow.card().origin)
        flow.complete(undone.id)
        flow.awaitSuggestion()

        // 되돌리지 않고 보류만 한 가장 최근 분할을 완료하면 원본이 맥락에 실린다.
        flow.resume(latest.id)
        assertEquals(source.id, flow.card().origin?.id)
        flow.complete(latest.id)
        flow.awaitSuggestion()

        assertEquals(
            listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.SMALLER, SuggestionKind.NEXT_ACTION, SuggestionKind.NEXT_ACTION),
            provider.requests.map { it.kind },
        )
        assertNull(provider.requests[3].currentAction)
        assertEquals(card(first), provider.requests[4].currentAction)
    }

    /** #435: 되돌려 보류한 작은 행동을 재개해 더 작게 하면, 원본이 다시 나뉜 동안에도 분할 원본 목록에 원본을 담지 않는다. */
    @Test
    fun testSmallerAfterResumedUndoneSmallActionSendsNoSplitSource() = runBlocking {
        val fourth = ProposedAction("메모 한 줄 덧붙이기", "한 줄이 적혀 있다", 1)
        val fifth = ProposedAction("메모 날짜 적기", "날짜가 적혀 있다", 1)
        val provider = ScriptedProvider(Action(first), Action(smaller), Action(third), Action(fourth), Action(fifth))
        val flow = makeFlow(provider)
        val source = firstCard(flow)
        flow.makeSmaller()
        flow.awaitSuggestion()
        val undone = flow.card()
        flow.undoSplit()
        flow.makeSmaller()
        flow.awaitSuggestion()
        val latest = flow.card()

        flow.resume(undone.id)
        assertNull(flow.card().origin)
        flow.makeSmaller()
        flow.awaitSuggestion()

        // 되돌리지 않고 보류만 한 가장 최근 분할은 재개한 뒤에도 분할 원본을 담는다.
        flow.resume(latest.id)
        assertEquals(source.id, flow.card().origin?.id)
        flow.makeSmaller()
        flow.awaitSuggestion()

        assertEquals(
            listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.SMALLER, SuggestionKind.SMALLER, SuggestionKind.SMALLER),
            provider.requests.map { it.kind },
        )
        assertEquals(card(smaller), provider.requests[3].currentAction)
        assertEquals(emptyList<String>(), provider.requests[3].splitSources)
        assertEquals(card(third), provider.requests[4].currentAction)
        assertEquals(listOf(first.task), provider.requests[4].splitSources)
    }

    @Test
    fun testRecordedResultAndNewDraftSurviveDeferAndResume() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), NoAction))
        val card = firstCard(flow)
        flow.updateDraft("남긴 문장", card.id)
        flow.recordResult("남긴 문장", card.id)
        val saved = flow.card()
        assertEquals(listOf("남긴 문장"), saved.results.map { it.body })
        assertEquals("", saved.draft)
        flow.updateDraft("다음 문장 작성 중", card.id)
        flow.deferAction()
        flow.awaitSuggestion()

        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider)
        reopened.resume(card.id)
        val restored = reopened.card()
        assertEquals(listOf("남긴 문장"), restored.results.map { it.body })
        assertEquals("다음 문장 작성 중", restored.draft)
    }

    // 화면이 누른 카드의 ID를 넘기면 그사이 바뀐 현재 행동은 보류하지 않는다. iOS에는 없는 Android 규칙이다(#353 패턴).
    @Test
    fun testDeferIgnoresAStaleCard() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second))
        val flow = makeFlow(provider)
        val deferred = firstCard(flow)
        flow.deferAction(deferred.id)
        flow.awaitSuggestion()
        val replacement = flow.card()
        flow.deferAction(deferred.id)
        assertEquals(current(replacement), flow.state.value.screen)
        assertEquals(2, provider.requests.size)
    }

    // 여러 목표: 목록·전환·문구 수정·중단·삭제(#355). 이름은 iOS `ProgressFlowTests`와 같다.

    /** 사용자 경로로 새 목표를 시작해 완료 조건까지 확인한다. 첫 행동 요청이 시작된 상태로 끝난다. */
    private suspend fun startAnotherGoal(flow: ProgressFlow, statement: String) {
        flow.startNewGoal()
        startGoal(flow, statement)
    }

    private fun ProgressFlow.goalId() = state.value.goal!!.id

    private fun ProgressFlow.completedCount(goalId: Long) = state.value.goals.first { it.id == goalId }.completedActionCount

    @Test
    fun testSwitchingGoalsPreservesActionsDraftsResultsAndSelection() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(second), Action(third)))
        startGoal(flow, "학습 자료 정리")
        flow.awaitSuggestion()
        val firstGoal = flow.goalId()
        val card = flow.card()
        flow.recordResult("첫 자료 확인", card.id)
        flow.complete(card.id)
        flow.awaitSuggestion()
        val next = flow.card()
        flow.updateDraft("학습 목표 초안", next.id)
        val firstScreen = flow.state.value.screen
        startAnotherGoal(flow, "화분 옮기기")
        flow.awaitSuggestion()
        val secondGoal = flow.goalId()
        flow.updateDraft("화분 목표 초안", flow.card().id)
        val secondScreen = flow.state.value.screen
        flow.selectGoal(firstGoal)
        assertEquals(firstScreen, flow.state.value.screen)
        assertEquals(1, flow.completedCount(firstGoal))
        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider)
        assertEquals(firstGoal, reopened.goalId())
        assertEquals(firstScreen, reopened.state.value.screen)
        reopened.selectGoal(secondGoal)
        assertEquals(secondScreen, reopened.state.value.screen)
        assertEquals(2, reopened.state.value.goals.size)
    }

    @Test
    fun testNewGoalInputSurvivesSwitchingAndConfirmationOfAnotherGoal() = runBlocking {
        val flow = makeFlow(ScriptedProvider(GoalSummary("학습을 끝냈다"), Action(first)), preparing = false)
        val input = GoalInput(statement = "학습하기", currentState = "첫 단원 선택")
        flow.updateGoalInput(input)
        flow.prepareGoal()
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        flow.startNewGoal()
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertEquals(GoalInput(), flow.state.value.goalInput)
        val newInput = GoalInput(statement = "화분 옮기기", blocker = "흙이 없다")
        flow.updateGoalInput(newInput)
        flow.selectGoal(goalId)
        assertEquals(input, flow.state.value.goalInput)
        flow.confirmGoal("첫 단원을 설명한다")
        flow.awaitSuggestion()
        flow.startNewGoal()
        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertEquals(ProgressScreen.GoalInput, reopened.state.value.screen)
        assertEquals(newInput, reopened.state.value.goalInput)
        assertEquals(1, reopened.state.value.goals.size)
    }

    @Test
    fun testGoalStatementEditKeepsProgressAndRejectsLateSuggestion() = runBlocking {
        val seed = makeFlow(ScriptedProvider(Action(first), Action(second)))
        startGoal(seed, "메모 정리")
        seed.awaitSuggestion()
        seed.complete(seed.card().id)
        seed.awaitSuggestion()
        val card = seed.card()
        seed.recordResult("이미 남긴 결과", card.id)
        seed.updateDraft("작성 중", card.id)
        closeAll()
        val held = HeldProvider(Action(third))
        val flow = makeFlow(held)
        flow.makeSmaller()
        awaitRequest(held.requests)
        val error = failure { flow.editGoalStatement(" \n ") }
        assertEquals(ProgressFlowException.Reason.EMPTY_GOAL, (error as ProgressFlowException).reason)
        flow.editGoalStatement("  학습 메모 정리  ")
        held.release()
        flow.awaitSuggestion()
        val screen = flow.state.value.screen as ProgressScreen.CurrentAction
        assertEquals(SmallerStatus.Problem(SuggestionProblem.Interrupted), screen.smaller)
        assertEquals(card.id, screen.card.id)
        assertEquals("작성 중", screen.card.draft)
        assertEquals(listOf("이미 남긴 결과"), screen.card.results.map { it.body })
        assertEquals(1, flow.state.value.goals.first().completedActionCount)
        assertEquals("학습 메모 정리", flow.state.value.goal?.statement)
        assertEquals(0L, count("SELECT COUNT(*) FROM action WHERE task = '${third.task}'"))
        closeAll()
        assertEquals(screen, makeFlow(UnavailableSuggestionProvider).state.value.screen)
    }

    @Test
    fun testSwitchingGoalsInterruptsPreviousRequestWithoutApplyingLateResponse() = runBlocking {
        val seed = makeFlow(ScriptedProvider(Action(first), Action(second)))
        startGoal(seed, "학습")
        seed.awaitSuggestion()
        val firstId = seed.goalId()
        startAnotherGoal(seed, "화분")
        seed.awaitSuggestion()
        val secondId = seed.goalId()
        val secondScreen = seed.state.value.screen
        closeAll()
        val held = HeldProvider(Action(third))
        val flow = makeFlow(held)
        flow.selectGoal(firstId)
        flow.complete(flow.card().id)
        awaitRequest(held.requests)
        flow.selectGoal(secondId)
        held.release()
        flow.awaitSuggestion()
        assertEquals(secondScreen, flow.state.value.screen)
        flow.selectGoal(firstId)
        assertEquals(ProgressScreen.AwaitingNextAction(SuggestionProblem.Interrupted), flow.state.value.screen)
        assertEquals(1, flow.completedCount(firstId))
        assertEquals(0L, count("SELECT COUNT(*) FROM action WHERE task = '${third.task}'"))
    }

    @Test
    fun testStoppingGoalKeepsRecordsAndPreventsLateResponseAndFurtherProgress() = runBlocking {
        val seed = makeFlow(ScriptedProvider(Action(first), Action(second)))
        startGoal(seed, "학습 자료 정리")
        seed.awaitSuggestion()
        seed.complete(seed.card().id)
        seed.awaitSuggestion()
        val card = seed.card()
        seed.recordResult("보관할 결과", card.id)
        seed.updateDraft("보관할 초안", card.id)
        closeAll()
        val held = HeldProvider(Action(third))
        val flow = makeFlow(held)
        flow.makeSmaller()
        awaitRequest(held.requests)
        flow.stopGoal()
        held.release()
        flow.awaitSuggestion()
        val saved = (flow.state.value.screen as ProgressScreen.StoppedGoal).card
        assertEquals(card.id, saved?.id)
        assertEquals("보관할 초안", saved?.draft)
        assertEquals(listOf("보관할 결과"), saved?.results?.map { it.body })
        assertEquals(1, flow.state.value.goals.first().completedActionCount)
        assertTrue(flow.state.value.goals.first().isStopped)
        val stopped = flow.state.value.screen
        flow.complete(card.id)
        flow.retrySuggestion()
        flow.makeSmaller()
        assertEquals(stopped, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM action WHERE task = '${third.task}'"))
        closeAll()
        assertEquals(stopped, makeFlow(UnavailableSuggestionProvider).state.value.screen)
    }

    @Test
    fun testDeletingGoalRequiresConfirmationAndPreservesOtherGoalAndNewInput() = runBlocking {
        val seed = makeFlow(ScriptedProvider(Action(first), Action(second)))
        seed.prepareGoal(GoalInput("삭제할 목표"))
        seed.awaitSuggestion()
        val deletedId = seed.goalId()
        seed.confirmGoal("자료가 정리됐다")
        seed.awaitSuggestion()
        startAnotherGoal(seed, "보관할 목표")
        seed.awaitSuggestion()
        val keptId = seed.goalId()
        val keptCard = seed.card()
        seed.recordResult("다른 목표의 결과", keptCard.id)
        seed.updateDraft("다른 목표의 초안", keptCard.id)
        val keptScreen = seed.state.value.screen
        seed.startNewGoal()
        val newInput = GoalInput(statement = "아직 제출하지 않은 목표")
        seed.updateGoalInput(newInput)
        closeAll()
        val held = HeldProvider(Action(third))
        val flow = makeFlow(held, preparing = false)
        flow.selectGoal(deletedId)
        flow.complete(flow.card().id)
        awaitRequest(held.requests)
        val unconfirmed = failure { flow.deleteGoal(deletedId) }
        assertEquals(ProgressFlowException.Reason.DELETION_NOT_CONFIRMED, (unconfirmed as ProgressFlowException).reason)
        assertTrue(flow.state.value.screen.isWaitingForSuggestion)
        assertEquals(2, flow.state.value.goals.size)
        flow.deleteGoal(deletedId, confirmed = true)
        held.release()
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertEquals(newInput, flow.state.value.goalInput)
        assertEquals(listOf(keptId), flow.state.value.goals.map { it.id })
        assertEquals(ProgressFlowException.Reason.GOAL_NOT_FOUND, (failure { flow.selectGoal(deletedId) } as ProgressFlowException).reason)
        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertTrue(failure { reopened.selectGoal(deletedId) } is ProgressFlowException)
        reopened.selectGoal(keptId)
        assertEquals(keptScreen, reopened.state.value.screen)
    }

    @Test
    fun testFailedGoalChangesKeepSelectionRecordsAndLiveRequest() = runBlocking {
        val seed = makeFlow(ScriptedProvider(Action(first), Action(second)))
        startGoal(seed, "수정 실패 시 보관할 목표")
        seed.awaitSuggestion()
        val goalId = seed.goalId()
        startAnotherGoal(seed, "다른 목표")
        seed.awaitSuggestion()
        closeAll()
        val held = HeldProvider(Action(third))
        val flow = makeFlow(held)
        flow.selectGoal(goalId)
        flow.complete(flow.card().id)
        awaitRequest(held.requests)
        val before = flow.state.value.screen
        val goals = flow.state.value.goals
        probe.execSQL("CREATE TRIGGER reject_goal_update BEFORE UPDATE ON goal BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        probe.execSQL(
            "CREATE TRIGGER reject_selection_delete BEFORE DELETE ON app_metadata WHEN OLD.`key` = 'selected_goal_id' " +
                "BEGIN SELECT RAISE(ABORT, 'test failure'); END",
        )
        assertEquals(ProgressFlowException.Reason.GOAL_NOT_FOUND, (failure { flow.selectGoal(-1) } as ProgressFlowException).reason)
        assertTrue(failure { flow.editGoalStatement("적용하면 안 되는 문구") } is SQLiteException)
        assertTrue(failure { flow.stopGoal() } is SQLiteException)
        assertTrue(failure { flow.deleteGoal(goalId, confirmed = true) } is SQLiteException)
        assertTrue(failure { flow.startNewGoal() } is SQLiteException)
        assertEquals(before, flow.state.value.screen)
        assertEquals(goals, flow.state.value.goals)
        assertEquals(goalId, flow.goalId())
        probe.execSQL("DROP TRIGGER reject_goal_update")
        probe.execSQL("DROP TRIGGER reject_selection_delete")
        held.release()
        flow.awaitSuggestion()
        assertEquals(third.task, flow.card().task)
        assertEquals(1, flow.completedCount(goalId))
        closeAll()
        assertEquals(flow.state.value.screen, makeFlow(UnavailableSuggestionProvider).state.value.screen)
    }

    @Test
    fun testDeletingUnconfirmedGoalKeepsNewDraftAndRejectsLateSummary() = runBlocking {
        val held = HeldProvider(GoalSummary("삭제한 목표의 요약"))
        val flow = makeFlow(held, preparing = false)
        flow.updateGoalInput(GoalInput(statement = "삭제할 입력", materialExcerpt = "삭제할 발췌"))
        flow.prepareGoal()
        awaitRequest(held.requests)
        val goalId = flow.goalId()
        flow.startNewGoal()
        val draft = GoalInput(statement = "보관할 새 입력")
        flow.updateGoalInput(draft)
        flow.deleteGoal(goalId, confirmed = true)
        held.release()
        flow.awaitSuggestion()
        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertEquals(ProgressScreen.GoalInput, reopened.state.value.screen)
        assertEquals(draft, reopened.state.value.goalInput)
        assertTrue(reopened.state.value.goals.isEmpty())
        assertTrue(failure { reopened.selectGoal(goalId) } is ProgressFlowException)
    }

    @Test
    fun testSuggestionInputDraftsSurviveGoalSwitchAndReopenAndRejectStaleInput() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Question("어떤 자료인가요?"), GoalSummary("자료를 정리했다")), preparing = false)
        flow.prepareGoal(GoalInput("학습 자료 정리"))
        flow.awaitSuggestion()
        val firstId = flow.goalId()
        val firstRequest = flow.state.value.suggestionInput!!.requestId
        flow.updateSuggestionInput("질문 답을 작성 중", firstRequest)
        flow.startNewGoal()
        flow.prepareGoal(GoalInput("화분 옮기기"))
        flow.awaitSuggestion()
        val secondId = flow.goalId()
        val secondRequest = flow.state.value.suggestionInput!!.requestId
        flow.updateSuggestionInput("화분이 새 자리에 있다", secondRequest)
        assertTrue(failure { flow.updateSuggestionInput("다른 질문의 늦은 입력", firstRequest) } is ProgressFlowException)
        flow.selectGoal(firstId)
        closeAll()
        val reopened = makeFlow(ScriptedProvider(Action(first)))
        assertEquals("질문 답을 작성 중", reopened.state.value.suggestionInput?.text)
        reopened.selectGoal(secondId)
        assertEquals("화분이 새 자리에 있다", reopened.state.value.suggestionInput?.text)
        reopened.confirmGoal("화분이 새 자리에 있다")
        reopened.awaitSuggestion()
        assertNull(reopened.state.value.suggestionInput)
        assertTrue(failure { reopened.updateSuggestionInput("이전 완료 조건", secondRequest) } is ProgressFlowException)
        assertEquals("화분이 새 자리에 있다", reopened.state.value.goal?.completionCriteria)
    }

    // iOS에는 없는 확인이다. 목표를 지우면 외래 키로 그 목표의 기록이 함께 지워지고 다른 목표의 기록과 입력 초안 키는 남는다.
    @Test
    fun testDeletingGoalRemovesItsRecordsAndMetadataButKeepsOtherGoalRecords() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(second), Action(third)))
        startGoal(flow, "삭제할 목표")
        flow.awaitSuggestion()
        flow.recordResult("지울 결과", flow.card().id)
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        flow.updateDraft("지울 초안", flow.card().id)
        val deletedId = flow.goalId()
        startAnotherGoal(flow, "보관할 목표")
        flow.awaitSuggestion()
        val keptId = flow.goalId()
        flow.recordResult("보관할 결과", flow.card().id)
        probe.execSQL("INSERT INTO app_metadata (`key`, value) VALUES ('suggestion_input:$deletedId', '지울 답')")
        probe.execSQL("INSERT INTO app_metadata (`key`, value) VALUES ('goal_input:$deletedId', '{}')")
        probe.execSQL("INSERT INTO app_metadata (`key`, value) VALUES ('suggestion_input:$keptId', '보관할 답')")
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))

        flow.selectGoal(deletedId)
        flow.deleteGoal(deletedId, confirmed = true)

        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal WHERE id = $deletedId"))
        assertEquals(0L, count("SELECT COUNT(*) FROM action WHERE goal_id = $deletedId"))
        assertEquals(0L, count("SELECT COUNT(*) FROM action_note WHERE body IN ('지울 결과', '지울 초안')"))
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE goal_id = $deletedId"))
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` IN ('suggestion_input:$deletedId', 'goal_input:$deletedId')"))
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE id = $keptId"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action WHERE goal_id = $keptId"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE body = '보관할 결과'"))
        assertTrue(count("SELECT COUNT(*) FROM suggestion_request WHERE goal_id = $keptId") > 0)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` = 'suggestion_input:$keptId'"))
    }

    // iOS에는 없는 확인이다. 중단한 목표는 어떤 명령으로도 진행 상태가 바뀌지 않고, 다시 열거나 다른 목표를 다녀와도 중단이다.
    @Test
    fun testStoppedGoalIgnoresEveryProgressCommandAndStaysStoppedAfterReopenAndSwitching() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), Action(third))
        val flow = makeFlow(provider)
        firstCard(flow)
        flow.deferAction()
        flow.awaitSuggestion()
        val card = flow.card()
        val deferredId = flow.state.value.goal!!.deferredActions.single().id
        val stoppedId = flow.goalId()
        flow.stopGoal()
        val before = flow.state.value
        assertEquals(ProgressScreen.StoppedGoal(card), before.screen)

        flow.complete(card.id)
        flow.makeSmaller(card.id)
        flow.undoSplit(card.id)
        flow.deferAction(card.id)
        flow.resume(deferredId)
        flow.retrySuggestion()
        flow.cancelSuggestion()
        flow.answerQuestion("답")
        for (command in listOf<suspend () -> Unit>({ flow.updateDraft("초안", card.id) }, { flow.recordResult("결과", card.id) })) {
            assertEquals(ProgressFlowException.Reason.ACTION_NOT_CURRENT, (failure(command) as ProgressFlowException).reason)
        }
        assertEquals(before, flow.state.value)
        assertEquals(2, provider.requests.size)

        closeAll()
        val reopened = makeFlow(ScriptedProvider(Action(third)))
        assertEquals(before.screen, reopened.state.value.screen)
        startAnotherGoal(reopened, "다른 목표")
        reopened.awaitSuggestion()
        reopened.selectGoal(stoppedId)
        assertEquals(before.screen, reopened.state.value.screen)
        assertTrue(reopened.state.value.goals.first { it.id == stoppedId }.isStopped)
    }

    // 확인하기 전에 중단한 목표도 중단 화면이다. 완료 조건을 확인해 시작할 수 없다.
    @Test
    fun testStoppingUnconfirmedGoalShowsStoppedGoalWithoutCard() = runBlocking {
        val flow = makeFlow(ScriptedProvider(GoalSummary("메모를 정리했다"), Action(first)), preparing = false)
        flow.prepareGoal(GoalInput("메모 정리"))
        flow.awaitSuggestion()
        flow.stopGoal()
        assertEquals(ProgressScreen.StoppedGoal(null), flow.state.value.screen)
        assertTrue(failure { flow.confirmGoal("메모가 정리돼 있다") } is ProgressFlowException)
        flow.retrySuggestion()
        assertEquals(ProgressScreen.StoppedGoal(null), flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
        closeAll()
        assertEquals(ProgressScreen.StoppedGoal(null), makeFlow(UnavailableSuggestionProvider, preparing = false).state.value.screen)
    }

    // 같은 목표를 다시 선택해도 그 목표의 대기 요청은 중단하지 않는다.
    @Test
    fun testSelectingTheSelectedGoalKeepsItsPendingRequest() = runBlocking {
        val held = HeldProvider(Action(first))
        val flow = makeFlow(held)
        startGoal(flow, "방 한 칸 정리하기")
        awaitRequest(held.requests)
        flow.selectGoal(flow.goalId())
        assertTrue(flow.state.value.screen.isWaitingForSuggestion)
        held.release()
        flow.awaitSuggestion()
        assertEquals(first.task, flow.card().task)
    }

    // 확인 중인 목표의 문구를 고치면 다시 열었을 때도 고친 문구로 복구하고, 답하지 않은 질문은 이전 문구에 대한 것이라 중단한다.
    @Test
    fun testEditingGoalUnderReviewKeepsSavedInputAndInterruptsUnansweredQuestion() = runBlocking {
        val question = "무엇을 정리하려고 하나요?"
        val flow = makeFlow(ScriptedProvider(Question(question)), preparing = false)
        flow.prepareGoal(GoalInput("정리하기", currentState = "시작 전"))
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.PreparingGoal(question, null, null), flow.state.value.screen)
        flow.editGoalStatement(" 책상 정리하기 ")
        assertEquals(ProgressScreen.PreparingGoal(question, null, SuggestionProblem.Interrupted), flow.state.value.screen)
        assertEquals("책상 정리하기", flow.state.value.goal?.statement)
        assertEquals("시작 전", flow.state.value.goal?.context?.currentState)
        closeAll()
        val reopened = makeFlow(UnavailableSuggestionProvider, preparing = false)
        assertEquals(GoalInput("책상 정리하기", currentState = "시작 전"), reopened.state.value.goalInput)
        assertEquals(ProgressScreen.PreparingGoal(question, null, SuggestionProblem.Interrupted), reopened.state.value.screen)
    }

    @Test
    fun testDeletingUnknownGoalOrWithoutConfirmationChangesNothing() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first)))
        firstCard(flow)
        val goalId = flow.goalId()
        val before = flow.state.value
        val unknown = failure { flow.deleteGoal(999_999, confirmed = true) }
        assertEquals(ProgressFlowException.Reason.GOAL_NOT_FOUND, (unknown as ProgressFlowException).reason)
        val unconfirmed = failure { flow.deleteGoal(goalId) }
        assertEquals(ProgressFlowException.Reason.DELETION_NOT_CONFIRMED, (unconfirmed as ProgressFlowException).reason)
        assertEquals(before, flow.state.value)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(1L, count("SELECT COUNT(*) FROM action WHERE goal_id = $goalId"))
    }

    // 화면이 보여 준 목표가 이미 다른 목표로 바뀌었으면 문구 수정·중단은 아무것도 쓰지 않는다(목표를 옮기는 중에 시트가 남은 경우).
    @Test
    fun testEditingOrStoppingWithStaleGoalIdChangesNothing() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(second)))
        startGoal(flow, "학습 자료 정리")
        flow.awaitSuggestion()
        val firstGoal = flow.goalId()
        startAnotherGoal(flow, "화분 옮기기")
        flow.awaitSuggestion()
        val secondGoal = flow.goalId()
        val before = flow.state.value
        val edit = failure { flow.editGoalStatement("다른 목표에 들어가면 안 되는 문구", expectedGoalId = firstGoal) }
        assertEquals(ProgressFlowException.Reason.GOAL_NOT_FOUND, (edit as ProgressFlowException).reason)
        val stop = failure { flow.stopGoal(expectedGoalId = firstGoal) }
        assertEquals(ProgressFlowException.Reason.GOAL_NOT_FOUND, (stop as ProgressFlowException).reason)
        assertEquals(before, flow.state.value)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal WHERE status = 'stopped'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE id = $secondGoal AND statement = '화분 옮기기'"))
        // 선택한 목표의 ID이면 고치고 중단한다.
        flow.editGoalStatement("화분 가져오기", expectedGoalId = secondGoal)
        assertEquals("화분 가져오기", flow.state.value.goal?.statement)
        flow.stopGoal(expectedGoalId = secondGoal)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE id = $secondGoal AND status = 'stopped'"))
    }

    // 정보 부족 안내와 행동 확인 질문(#356). 아래 테스트 이름은 iOS `ProgressFlowTests`와 같다. iOS 쪽 확인은 각 주석에 적는다.

    @Test
    fun testFirstInsufficientInfoEndsNormallyAndRestoresWithoutCallingProvider() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo(InsufficientInfoFixture.REASON))
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val screen = flow.state.value.screen
        assertTrue("$screen", screen is ProgressScreen.InsufficientInfo)
        assertNull(screen.problem)
        assertFalse(screen.isWaitingForSuggestion)
        assertEquals(InsufficientInfoFixture.REASON, flow.notice().notice.reason)
        assertFalse(flow.notice().isPrevious)
        val goalId = flow.goalId()
        flow.retrySuggestion()
        assertEquals(screen, flow.state.value.screen)
        flow.startNewGoal()
        flow.selectGoal(goalId)
        assertEquals(screen, flow.state.value.screen)
        val reopened = makeFlow(provider)
        assertEquals(screen, reopened.state.value.screen)
        assertEquals("과거 경력 사실 정리", reopened.state.value.goal?.statement)
        assertEquals(0, reopened.state.value.goals.first().completedActionCount)
        assertEquals(listOf(SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
        // 안내는 실패가 아니라 정상으로 끝난 요청이다. 행동·완료·보류를 만들지 않는다.
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE kind = 'first_action' AND status = 'applied'"))
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))
    }

    @Test
    fun testFollowupNoticesRestoreWithoutRepeatingCompletionOrDeferral() = runBlocking {
        for (kind in followupKinds) {
            resetDatabase()
            val provider = ScriptedProvider(Action(first), InsufficientInfo(InsufficientInfoFixture.REASON))
            val flow = beginActionRequest(kind, provider)
            val screen = flow.state.value.screen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("$kind: ${flow.state.value.screen}")
            assertEquals(kind, screen.notice.requestKind)
            assertFalse(screen.isPrevious)
            val goalId = flow.goalId()
            val expectedCompleted = if (kind == SuggestionKind.NEXT_ACTION) 1 else 0
            assertEquals(expectedCompleted, flow.state.value.goals.last().completedActionCount)
            flow.retrySuggestion()
            flow.startNewGoal()
            flow.selectGoal(goalId)
            assertEquals("$kind", screen, flow.state.value.screen)
            assertEquals("$kind", screen, makeFlow(provider).state.value.screen)
            assertEquals(listOf(SuggestionKind.FIRST_ACTION, kind), provider.requests.map { it.kind })
            val last = provider.requests.last()
            assertEquals(if (kind == SuggestionKind.NEXT_ACTION) emptyList<String>() else listOf(first.task), last.remainingTasks)
            assertEquals(expectedCompleted, last.completedActionIds.size)
            assertEquals(if (kind == SuggestionKind.REPLACEMENT) listOf(first.task) else emptyList<String>(), last.deferredTasks)
        }
    }

    @Test
    fun testActionQuestionsRestoreDraftAndSubmitOnceWithOriginalKind() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, Question(InsufficientInfoFixture.QUESTION), InsufficientInfo(InsufficientInfoFixture.REASON))
            val flow = beginActionRequest(kind, provider)
            val input = flow.state.value.suggestionInput ?: throw AssertionError("$kind: ${flow.state.value.screen}")
            val questionScreen = flow.state.value.screen
            // 첫 행동·다음 행동·대체는 행동 질문 화면이고, 더 작게는 현재 행동에 질문을 보인다.
            if (kind == SuggestionKind.SMALLER) {
                assertEquals(SmallerStatus.Question(InsufficientInfoFixture.QUESTION), (questionScreen as ProgressScreen.CurrentAction).smaller)
            } else {
                assertEquals(ProgressScreen.ActionQuestion(InsufficientInfoFixture.QUESTION), questionScreen)
            }
            val goalId = flow.goalId()
            flow.updateSuggestionInput(InsufficientInfoFixture.ANSWER, input.requestId)
            flow.startNewGoal()
            flow.selectGoal(goalId)
            assertEquals("$kind", questionScreen, flow.state.value.screen)
            val reopened = makeFlow(provider)
            assertEquals(InsufficientInfoFixture.ANSWER, reopened.state.value.suggestionInput?.text)
            assertEquals(input.requestId, reopened.state.value.suggestionInput?.requestId)
            assertEquals(ProgressFlowException.Reason.EMPTY_ANSWER, (failure { reopened.answerQuestion(" \n") } as ProgressFlowException).reason)
            reopened.answerQuestion(InsufficientInfoFixture.ANSWER)
            reopened.answerQuestion(InsufficientInfoFixture.ANSWER)
            assertTrue(failure { reopened.updateSuggestionInput("늦은 입력", input.requestId) } is ProgressFlowException)
            reopened.awaitSuggestion()
            val screen = reopened.state.value.screen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("$kind: ${reopened.state.value.screen}")
            assertEquals(kind, screen.notice.requestKind)
            assertFalse("$kind", screen.isPrevious)
            assertEquals(
                (if (kind == SuggestionKind.FIRST_ACTION) emptyList() else listOf(SuggestionKind.FIRST_ACTION)) + listOf(kind, kind),
                provider.requests.map { it.kind },
            )
            val last = provider.requests.last()
            assertEquals(if (kind == SuggestionKind.SMALLER) InsufficientInfoFixture.ANSWER else null, last.blocker)
            assertEquals(emptyList<GoalAnswer>(), last.context.answers)
            assertEquals(listOf(GoalAnswer(InsufficientInfoFixture.QUESTION, InsufficientInfoFixture.ANSWER)), last.actionAnswers)
            assertEquals(if (kind == SuggestionKind.NEXT_ACTION) 1 else 0, last.completedActionIds.size)
            assertEquals(if (kind == SuggestionKind.REPLACEMENT) listOf(first.task) else emptyList<String>(), last.deferredTasks)
        }
    }

    @Test
    fun testSmallerNoticeReturnsToPreservedActionAndKeepsDraftThroughCommands() = runBlocking {
        val provider = ScriptedProvider(Action(first), InsufficientInfo(InsufficientInfoFixture.REASON), Action(second), Action(third))
        val flow = makeFlow(provider)
        startGoal(flow, "경력 정리")
        flow.awaitSuggestion()
        val card = flow.card()
        flow.recordResult("자료 미기재를 확인함", card.id)
        flow.updateDraft("기억나는 내용 초안", card.id)
        val original = flow.state.value.screen
        flow.makeSmaller()
        flow.awaitSuggestion()
        val notice = flow.state.value.screen
        assertTrue("$notice", notice is ProgressScreen.InsufficientInfo)
        flow.dismissInformationNotice()
        assertEquals(original, flow.state.value.screen)
        flow.updateDraft("바꾼 초안", card.id)
        val restored = flow.state.value.screen as ProgressScreen.CurrentAction
        assertNull(restored.smaller)
        assertEquals(listOf("자료 미기재를 확인함"), restored.card.results.map { it.body })
        assertEquals("바꾼 초안", restored.card.draft)
        // 닫은 상태는 이번 실행에서만 유지한다. 다시 열면 보존한 안내가 복구된다.
        assertEquals(notice, makeFlow(provider).state.value.screen)
        val goalId = flow.goalId()
        flow.startNewGoal()
        flow.selectGoal(goalId)
        assertEquals(notice, flow.state.value.screen)
        flow.dismissInformationNotice()
        assertEquals(restored, flow.state.value.screen)
        // 다른 목표를 만들었다 돌아와도 닫은 안내가 다시 보인다.
        startAnotherGoal(flow, "다른 경력 정리")
        flow.awaitSuggestion()
        val otherId = flow.goalId()
        assertTrue(otherId != goalId)
        flow.selectGoal(goalId)
        assertEquals(notice, flow.state.value.screen)
        flow.dismissInformationNotice()
        assertEquals(restored, flow.state.value.screen)
        // selectGoal만으로도 닫은 상태가 풀린다. 닫은 뒤 다른 목표로 갔다가 돌아오면 안내가 다시 보인다.
        flow.selectGoal(otherId)
        assertEquals(otherId, flow.goalId())
        flow.selectGoal(goalId)
        assertEquals(notice, flow.state.value.screen)
        flow.dismissInformationNotice()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        assertEquals(1, flow.completedCount(goalId))
        assertEquals(
            listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.FIRST_ACTION, SuggestionKind.NEXT_ACTION),
            provider.requests.map { it.kind },
        )
    }

    // iOS에는 없는 확인이다. 닫기는 더 작게 요청의 안내에만 있고, 다른 종류의 안내는 닫아도 화면과 안내가 그대로다.
    @Test
    fun testOnlySmallerNoticeCanBeDismissed() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, InsufficientInfo(InsufficientInfoFixture.REASON))
            val flow = beginActionRequest(kind, provider)
            val screen = flow.state.value.screen
            assertEquals(kind, flow.notice().notice.requestKind)
            flow.dismissInformationNotice()
            if (kind == SuggestionKind.SMALLER) {
                assertTrue("$kind", flow.state.value.screen is ProgressScreen.CurrentAction)
            } else {
                assertEquals("$kind", screen, flow.state.value.screen)
            }
            assertEquals("$kind", screen, makeFlow(provider).state.value.screen)
        }
    }

    @Test
    fun testOversizedActionAnswerKeepsQuestionDraftAndAllowsCorrection() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, Question("기록이 있나요?"), Action(second))
            val flow = beginActionRequest(kind, provider)
            val original = flow.state.value.screen
            val input = flow.state.value.suggestionInput!!
            // 더 작게의 답은 막힘 원인으로 저장돼 2KiB, 다른 답은 요청 본문 32KiB를 넘으면 보낼 수 없다.
            val text = "가".repeat(if (kind == SuggestionKind.SMALLER) 700 else 11_000)
            flow.updateSuggestionInput(text, input.requestId)
            val error = failure { flow.answerQuestion(text) }
            assertEquals("$kind", ProgressFlowException.Reason.ANSWER_EXCEEDS_REQUEST_LIMIT, (error as ProgressFlowException).reason)
            assertEquals("$kind", original, flow.state.value.screen)
            val reopened = makeFlow(provider)
            assertEquals("$kind", original, reopened.state.value.screen)
            assertEquals(text, reopened.state.value.suggestionInput?.text)
            assertEquals(if (kind == SuggestionKind.FIRST_ACTION) 1 else 2, provider.requests.size)
            assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE answer IS NOT NULL"))
            reopened.answerQuestion("기억나지 않고 자료도 없어요")
            reopened.awaitSuggestion()
            val action = reopened.state.value.screen as? ProgressScreen.CurrentAction ?: throw AssertionError("$kind: ${reopened.state.value.screen}")
            assertNull(action.smaller)
            assertEquals(second.task, action.card.task)
            assertEquals(listOf("기억나지 않고 자료도 없어요"), provider.requests.last().actionAnswers.map { it.answer })
        }
    }

    @Test
    fun testAnsweredQuestionsCannotRepeatOrBecomeOtherKindsOfAnswers() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val repeated = "어느 자료를 확인할 수 있나요?"
            val provider = scripted(kind, Question(repeated), Question(" $repeated "))
            val flow = beginActionRequest(kind, provider)
            flow.answerQuestion("확인할 자료가 없어요")
            flow.awaitSuggestion()
            val screen = flow.state.value.screen
            if (screen is ProgressScreen.CurrentAction) {
                assertEquals("$kind", SmallerStatus.Problem(SuggestionProblem.Unsuitable), screen.smaller)
            } else {
                assertEquals("$kind: $screen", SuggestionProblem.Unsuitable, screen.problem)
            }
            assertNull(flow.state.value.suggestionInput)
            assertEquals(if (kind == SuggestionKind.FIRST_ACTION) 2 else 3, provider.requests.size)
        }
    }

    @Test
    fun testPendingQuestionAnswerNeverReplaysOrAppliesAfterLeavingItsState() = runBlocking {
        for (kind in actionKinds) {
            for (event in listOf("cancel", "switch", "edit", "reopen", "stop")) {
                resetDatabase()
                val provider = scripted(kind, Question("확인할 자료가 있나요?"))
                beginActionRequest(kind, provider)
                val held = HeldProvider(Action(second))
                val flow = makeFlow(held)
                flow.answerQuestion("모르고 자료도 없어요")
                flow.answerQuestion("중복 답")
                awaitRequest(held.requests)
                when (event) {
                    "cancel" -> flow.cancelSuggestion()
                    "switch" -> flow.startNewGoal()
                    "edit" -> flow.editGoalStatement("다른 경력 정리")
                    "reopen" -> makeFlow(UnavailableSuggestionProvider)
                    else -> flow.stopGoal()
                }
                held.release()
                flow.awaitSuggestion()
                (flow.state.value.screen as? ProgressScreen.CurrentAction)?.let { assertNotEquals("$kind/$event", second.task, it.card.task) }
                (makeFlow(provider).state.value.screen as? ProgressScreen.CurrentAction)?.let { assertNotEquals("$kind/$event", second.task, it.card.task) }
                assertEquals("$kind/$event", 1, held.requests.get())
            }
        }
    }

    @Test
    fun testLateInsufficientInfoCannotReplaceCancelledSwitchedChangedOrInterruptedState() = runBlocking {
        for (event in listOf("cancel", "switch", "revision", "reopen", "stop", "delete")) {
            resetDatabase()
            val held = HeldProvider(InsufficientInfo(InsufficientInfoFixture.REASON))
            val flow = makeFlow(held)
            startGoal(flow, "늦은 안내 $event")
            awaitRequest(held.requests)
            when (event) {
                "cancel" -> flow.cancelSuggestion()
                "switch" -> flow.startNewGoal()
                "revision" -> probe.execSQL("UPDATE goal SET revision = revision + 1")
                "reopen" -> makeFlow(UnavailableSuggestionProvider)
                "stop" -> flow.stopGoal()
                else -> flow.deleteGoal(flow.goalId(), confirmed = true)
            }
            held.release()
            flow.awaitSuggestion()
            assertFalse("late notice applied after $event", flow.state.value.screen is ProgressScreen.InsufficientInfo)
            assertFalse("late notice restored after $event", makeFlow(UnavailableSuggestionProvider).state.value.screen is ProgressScreen.InsufficientInfo)
            assertEquals(event, 1, held.requests.get())
            assertEquals(event, 0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` LIKE 'supplemental_context:%'"))
        }
    }

    @Test
    fun testUnsavedInsufficientInfoRemainsFailureUntilSuccessfullySaved() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo(InsufficientInfoFixture.REASON), InsufficientInfo(InsufficientInfoFixture.REASON))
        val flow = makeFlow(provider)
        // iOS는 공급자가 DB 잠금을 쥐어 저장을 막는다. 여기서는 안내 메타데이터 저장만 거부하는 트리거로 같은 실패를 만든다.
        probe.execSQL(
            "CREATE TRIGGER reject_notice_save BEFORE INSERT ON app_metadata WHEN NEW.`key` LIKE 'supplemental_context:%' " +
                "BEGIN SELECT RAISE(ABORT, 'test failure'); END",
        )
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        assertEquals(
            ProgressScreen.AwaitingFirstAction("과거 경력 사실 정리", SuggestionProblem.Failure(SuggestionFailure.FAILED)),
            flow.state.value.screen,
        )
        probe.execSQL("DROP TRIGGER reject_notice_save")
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` LIKE 'supplemental_context:%'"))
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request WHERE status = 'applied' AND kind = 'first_action'"))
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertTrue("${flow.state.value.screen}", flow.state.value.screen is ProgressScreen.InsufficientInfo)
        assertEquals(flow.state.value.screen, makeFlow(UnavailableSuggestionProvider).state.value.screen)
        assertEquals(2, provider.requests.size)
    }

    // 보충 입력과 새 정보로 한 번 재요청(#357). 아래 테스트 이름은 iOS `ProgressFlowTests`와 같다. iOS와 달라지는 확인은 각 주석에 적는다.
    // Android는 요청을 다른 스레드에서 보내므로, iOS가 "아직 공급자를 부르지 않았다"를 단언하던 곳은 HeldProvider로 요청 시점을 고정하거나
    // 순서에 의존하지 않는 단언(최종 화면·저장값·요청 수 상한)으로 바꿨다.

    private val confirmedText = "제가 첫 문단을 썼어요."

    private fun revision(goalId: Long) = count("SELECT revision FROM goal WHERE id = $goalId")

    private val ProgressFlow.supplemental get() = state.value.supplemental

    @Test
    fun testSupplementalDraftAndConfirmationRestoreSeparatelyWithoutCallingProvider() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo(InsufficientInfoFixture.REASON))
        val flow = makeFlow(provider)
        flow.prepareGoal(GoalInput("과거 경력 사실 정리"))
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        assertNull(flow.supplemental)
        flow.confirmGoal("경력 사실을 정리했다")
        flow.awaitSuggestion()
        val notice = flow.supplemental!!.lastNotice!!
        assertNull(flow.supplemental?.draftText)
        flow.updateSupplementalDraft("", goalId)
        assertEquals("", flow.supplemental?.draftText)
        val text = "당시 제가 작성한 것은 첫 문단이에요.\n자료는 직접 골랐어요."
        flow.updateSupplementalDraft(text, goalId)
        val reopened = makeFlow(provider)
        assertEquals(text, reopened.supplemental?.draftText)
        assertEquals("", reopened.supplemental?.confirmedText)
        assertFalse(reopened.supplemental!!.hasChangesSinceNotice)
        assertEquals(notice.goalRevision.toLong(), revision(goalId))
        reopened.confirmSupplementalContext(text, goalId)
        assertEquals(text, reopened.supplemental?.confirmedText)
        assertNull(reopened.supplemental?.draftText)
        assertEquals(notice, reopened.supplemental?.lastNotice)
        assertTrue(reopened.supplemental!!.hasChangesSinceNotice)
        assertEquals(notice.goalRevision + 1L, revision(goalId))
        // 같은 값을 다시 확인해도 리비전은 그대로다.
        reopened.confirmSupplementalContext(text, goalId)
        assertEquals(notice.goalRevision + 1L, revision(goalId))
        reopened.updateSupplementalDraft("편집 중", goalId)
        reopened.startNewGoal()
        assertNull(reopened.supplemental)
        reopened.selectGoal(goalId)
        val restored = makeFlow(provider)
        assertEquals(text, restored.supplemental?.confirmedText)
        assertEquals("편집 중", restored.supplemental?.draftText)
        assertEquals(notice, restored.supplemental?.lastNotice)
        assertEquals("과거 경력 사실 정리", restored.state.value.goal?.statement)
        // 저장·복원은 AI를 부르지 않는다.
        assertEquals(listOf(SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
    }

    @Test
    fun testConfirmedNewInformationExplicitlyRequestsFirstActionOnlyOnce() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo(InsufficientInfoFixture.REASON), Action(first))
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        val notice = flow.supplemental!!.lastNotice
        flow.updateSupplementalDraft(confirmedText, goalId)
        flow.confirmSupplementalContext(confirmedText, goalId)
        // 저장만으로는 보내지 않는다.
        assertEquals(1, provider.requests.size)
        flow.updateSupplementalDraft("아직 확인하지 않은 편집 중 내용", goalId)
        flow.retrySuggestion()
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.FIRST_ACTION), provider.requests.map { it.kind })
        assertNotEquals(provider.requests.first().stateKey, provider.requests.last().stateKey)
        assertEquals(confirmedText, provider.requests.last().supplementalText)
        val screen = flow.state.value.screen as? ProgressScreen.CurrentAction ?: throw AssertionError("${flow.state.value.screen}")
        assertNull(screen.smaller)
        assertEquals(first.task, screen.card.task)
        assertEquals(notice, flow.supplemental?.lastNotice)
        val reopened = makeFlow(provider)
        assertEquals(flow.state.value.screen, reopened.state.value.screen)
        assertEquals(confirmedText, reopened.supplemental?.confirmedText)
        assertEquals("아직 확인하지 않은 편집 중 내용", reopened.supplemental?.draftText)
        assertEquals(0, reopened.state.value.goals.last().completedActionCount)
    }

    @Test
    fun testAllReproposalsIgnoresWhitespaceDraftsAndRevertedInformation() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, InsufficientInfo("이전 안내"), InsufficientInfo("새 정보를 확인한 안내"))
            val flow = beginActionRequest(kind, provider)
            val goalId = flow.goalId()
            for (blank in listOf("", " \r\n\t")) {
                flow.confirmSupplementalContext(blank, goalId)
                assertFalse("$kind", flow.canRequestWithNewInformation())
                flow.retrySuggestion()
            }
            val text = "제가 첫 문단을 썼어요.\r\n資料を選びました。"
            flow.confirmSupplementalContext(text, goalId)
            assertTrue("$kind", flow.canRequestWithNewInformation())
            assertTrue("$kind", flow.state.value.canRequestWithNewInformation)
            flow.retrySuggestion()
            flow.awaitSuggestion()
            val notice = flow.supplemental!!.lastNotice!!
            assertEquals("새 정보를 확인한 안내", notice.reason)
            assertFalse("$kind", flow.canRequestWithNewInformation())
            val padded = "  제가 첫 문단을 썼어요.\n資料を選びました。  "
            for (unchanged in listOf(text, padded, "중간에 다른 내용", text)) flow.confirmSupplementalContext(unchanged, goalId)
            flow.updateSupplementalDraft("보내면 안 되는 새 초안", goalId)
            assertFalse("$kind", flow.canRequestWithNewInformation())
            flow.confirmSupplementalContext(padded, goalId)
            assertFalse("$kind", flow.canRequestWithNewInformation())
            flow.retrySuggestion()
            flow.awaitSuggestion()
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 2 else 3, provider.requests.size)
            assertEquals("$kind", notice, flow.supplemental?.lastNotice)
            assertEquals("$kind", padded, flow.supplemental?.confirmedText)
            assertFalse("$kind", makeFlow(provider).state.value.canRequestWithNewInformation)
        }
    }

    // iOS `testAllReproposalsRechecksPendingBeforeCallingProvider`는 요청을 시작하기 전에 상태가 바뀌는 순서를 단언한다.
    // Android는 retry가 요청을 바로 보내므로 같은 순서를 만들 수 없다. 요청 중에 바뀌는 경우는 아래 `testAllReproposalsLateResults...`가 확인한다.

    @Test
    fun testAllReproposalsLateResultsNeverOverrideChangedOrInterruptedProgress() = runBlocking {
        for (kind in actionKinds) {
            for (change in listOf("cancel", "switch", "edit", "confirm", "reopen", "stop", "draft")) {
                resetDatabase()
                val initial = beginActionRequest(kind, scripted(kind, InsufficientInfo("이전 안내")))
                val goalId = initial.goalId()
                initial.confirmSupplementalContext(confirmedText, goalId)
                val held = HeldProvider(Action(second))
                val flow = makeFlow(held)
                flow.updateSupplementalDraft("남겨둘 초안", goalId)
                flow.retrySuggestion()
                awaitRequest(held.requests)
                // 요청 중 다시 눌러도 두 번째 요청은 없다.
                flow.retrySuggestion()
                when (change) {
                    "cancel" -> flow.cancelSuggestion()
                    "switch" -> flow.startNewGoal()
                    "edit" -> flow.editGoalStatement("바뀐 목표 문구")
                    "confirm" -> flow.confirmSupplementalContext("두 번째 확인 내용", goalId)
                    "reopen" -> makeFlow(UnavailableSuggestionProvider)
                    "stop" -> flow.stopGoal()
                    else -> flow.updateSupplementalDraft("요청 중 바꾼 초안", goalId)
                }
                held.release()
                flow.awaitSuggestion()
                val restored = makeFlow(UnavailableSuggestionProvider)
                if (restored.state.value.goal?.id != goalId) restored.selectGoal(goalId)
                val label = "$kind/$change"
                if (change == "draft") {
                    val screen = restored.state.value.screen as? ProgressScreen.CurrentAction ?: throw AssertionError("$label: ${restored.state.value.screen}")
                    assertNull(label, screen.smaller)
                    assertEquals(label, second.task, screen.card.task)
                } else {
                    (restored.state.value.screen as? ProgressScreen.CurrentAction)?.let { assertNotEquals(label, second.task, it.card.task) }
                }
                assertEquals(label, if (change == "confirm") "두 번째 확인 내용" else confirmedText, restored.supplemental?.confirmedText)
                assertEquals(label, if (change == "confirm") null else if (change == "draft") "요청 중 바꾼 초안" else "남겨둘 초안", restored.supplemental?.draftText)
                assertEquals(label, "이전 안내", restored.supplemental?.lastNotice?.reason)
                assertEquals(label, if (kind == SuggestionKind.NEXT_ACTION) 1 else 0, restored.state.value.goals.last().completedActionCount)
                assertEquals(label, 1, held.requests.get())
            }
        }
    }

    @Test
    fun testAllReproposalsOversizedInputPreservesConfirmedTextDraftAndNotice() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, InsufficientInfo("이전 안내"), Action(second))
            val flow = beginActionRequest(kind, provider)
            val goalId = flow.goalId()
            val notice = flow.supplemental?.lastNotice
            // 32 KiB 이하라 저장은 되지만, 요청 본문에 더하면 상한을 넘는다.
            val oversized = "가".repeat(10_922)
            flow.confirmSupplementalContext(oversized, goalId)
            flow.updateSupplementalDraft("수정 중인 초안", goalId)
            val before = flow.state.value.screen
            val error = failure { flow.retrySuggestion() }
            assertEquals("$kind", ProgressFlowException.Reason.SUPPLEMENTAL_REQUEST_TOO_LARGE, (error as ProgressFlowException).reason)
            assertEquals("$kind", before, flow.state.value.screen)
            val reopened = makeFlow(provider)
            assertEquals("$kind", before, reopened.state.value.screen)
            assertEquals("$kind", oversized, reopened.supplemental?.confirmedText)
            assertEquals("$kind", "수정 중인 초안", reopened.supplemental?.draftText)
            assertEquals("$kind", notice, reopened.supplemental?.lastNotice)
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 1 else 2, provider.requests.size)
            reopened.confirmSupplementalContext(confirmedText, goalId)
            reopened.retrySuggestion()
            reopened.awaitSuggestion()
            assertTrue("$kind: ${reopened.state.value.screen}", reopened.state.value.screen is ProgressScreen.CurrentAction)
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 2 else 3, provider.requests.size)
        }
    }

    @Test
    fun testFirstReproposalFailureKeepsNoticeAndRequiresSeparateManualRetry() = runBlocking {
        val provider = ScriptedProvider(
            listOf<Result<SuggestionCandidate>>(Result.success(InsufficientInfo("이전 안내"))) +
                failures(SuggestionFailure.CONNECTION_LOST) +
                listOf<Result<SuggestionCandidate>>(Result.success(InsufficientInfo("새 안내"))),
        )
        val flow = makeFlow(provider)
        startGoal(flow, "경력 사실 정리")
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        val notice = flow.supplemental?.lastNotice
        flow.confirmSupplementalContext(confirmedText, goalId)
        flow.updateSupplementalDraft("남겨둘 편집 초안", goalId)
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(SuggestionProblem.Failure(SuggestionFailure.CONNECTION_LOST), flow.state.value.screen.problem)
        assertEquals(notice, flow.supplemental?.lastNotice)
        val reopened = makeFlow(provider)
        assertEquals(flow.state.value.screen, reopened.state.value.screen)
        assertEquals("남겨둘 편집 초안", reopened.supplemental?.draftText)
        assertFalse(reopened.state.value.canRequestWithNewInformation)
        assertEquals(2, provider.requests.size)
        // 실패 뒤에는 알림에서 자동으로 다시 보내지 않는다. 사용자가 다시 시도할 때만 한 번 보낸다.
        reopened.retrySuggestion()
        reopened.retrySuggestion()
        reopened.awaitSuggestion()
        val latest = reopened.state.value.screen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("${reopened.state.value.screen}")
        assertFalse(latest.isPrevious)
        assertEquals("새 안내", latest.notice.reason)
        assertNotEquals(notice?.requestId, latest.notice.requestId)
        assertFalse(reopened.state.value.canRequestWithNewInformation)
        reopened.retrySuggestion()
        assertEquals(3, provider.requests.size)
        assertEquals(provider.requests[1].supplementalText, provider.requests[2].supplementalText)
    }

    @Test
    fun testSupplementalReproposalResumesOriginalKindWithoutRepeatingProgress() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, InsufficientInfo("이전 안내"), Action(second))
            val flow = beginActionRequest(kind, provider)
            val goalId = flow.goalId()
            val notice = flow.supplemental!!.lastNotice
            flow.confirmSupplementalContext(confirmedText, goalId)
            val reopened = makeFlow(provider)
            assertTrue("$kind", reopened.state.value.canRequestWithNewInformation)
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 1 else 2, provider.requests.size)
            reopened.retrySuggestion()
            reopened.retrySuggestion()
            reopened.awaitSuggestion()
            val requests = provider.requests.toList()
            assertEquals(
                "$kind",
                (if (kind == SuggestionKind.FIRST_ACTION) emptyList() else listOf(SuggestionKind.FIRST_ACTION)) + listOf(kind, kind),
                requests.map { it.kind },
            )
            assertEquals("$kind", confirmedText, requests.last().supplementalText)
            assertEquals("$kind", requests[requests.size - 2].completedActionIds, requests.last().completedActionIds)
            assertEquals("$kind", if (kind == SuggestionKind.REPLACEMENT) listOf(first.task) else emptyList<String>(), requests.last().deferredTasks)
            val screen = reopened.state.value.screen as? ProgressScreen.CurrentAction ?: throw AssertionError("$kind: ${reopened.state.value.screen}")
            assertNull("$kind", screen.smaller)
            assertEquals("$kind", second.task, screen.card.task)
            assertEquals("$kind", if (kind == SuggestionKind.SMALLER) first.task else null, screen.card.origin?.task)
            assertEquals("$kind", notice, reopened.supplemental?.lastNotice)
            assertEquals("$kind", reopened.state.value.screen, makeFlow(provider).state.value.screen)
            assertEquals("$kind", if (kind == SuggestionKind.NEXT_ACTION) 1 else 0, reopened.state.value.goals.last().completedActionCount)
        }
    }

    // #452: 확인값은 명시적인 재제안(과 질문의 답)과 그 수동 재시도에만 담는다. 그 밖의 요청에는 호출 의도가 없으므로 담지 않는다.
    @Test
    fun testOnlyExplicitReproposalAndItsManualRetryCarryConfirmedSupplemental() = runBlocking {
        val provider = ScriptedProvider(
            listOf<Result<SuggestionCandidate>>(Result.success(InsufficientInfo("이전 안내"))) +
                failures(SuggestionFailure.CONNECTION_LOST) +
                listOf<Result<SuggestionCandidate>>(Result.success(Action(first)), Result.success(Action(second))),
        )
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        flow.confirmSupplementalContext(confirmedText, flow.goalId())
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(confirmedText, provider.requests[1].supplementalText)
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(confirmedText, provider.requests[2].supplementalText)
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        assertEquals(SuggestionKind.NEXT_ACTION, provider.requests[3].kind)
        assertEquals("", provider.requests[3].supplementalText)
    }

    // #452: 더 작게를 재제안한 요청이 실패한 뒤의 '다시 시도'도 확인값을 담는다. 일반 '더 작게'는 계속 빈 값을 보낸다.
    @Test
    fun testSmallerReproposalManualRetryCarriesConfirmedSupplementalButPlainSmallerDoesNot() = runBlocking {
        val provider = ScriptedProvider(
            listOf<Result<SuggestionCandidate>>(Result.success(Action(first)), Result.success(InsufficientInfo("이전 안내"))) +
                failures(SuggestionFailure.CONNECTION_LOST) +
                listOf<Result<SuggestionCandidate>>(Result.success(Action(second)), Result.success(Action(first))),
        )
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        flow.makeSmaller()
        flow.awaitSuggestion()
        flow.confirmSupplementalContext(confirmedText, flow.goalId())
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertTrue(
            "${flow.state.value.screen}",
            (flow.state.value.screen as? ProgressScreen.CurrentAction)?.smaller is SmallerStatus.Problem,
        )
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.SMALLER, SuggestionKind.SMALLER), provider.requests.map { it.kind })
        assertEquals(confirmedText, provider.requests[2].supplementalText)
        assertEquals(confirmedText, provider.requests[3].supplementalText)
        assertEquals(second.task, flow.card().task)
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(SuggestionKind.SMALLER, provider.requests[4].kind)
        assertEquals("", provider.requests[4].supplementalText)
    }

    // #452: 확인 질문(need_info)에 답하는 요청과 그 수동 재시도도 확인값을 담는다. 질문을 낳은 일반 요청은 빈 값이다.
    @Test
    fun testQuestionAnswerRequestAndItsManualRetryCarryConfirmedSupplemental() = runBlocking {
        val provider = ScriptedProvider(
            listOf<Result<SuggestionCandidate>>(Result.success(InsufficientInfo("이전 안내")), Result.success(Action(first)), Result.success(Question(question))) +
                failures(SuggestionFailure.CONNECTION_LOST) +
                listOf<Result<SuggestionCandidate>>(Result.success(Action(smaller))),
        )
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        flow.confirmSupplementalContext(confirmedText, flow.goalId())
        flow.retrySuggestion()
        flow.awaitSuggestion()
        flow.makeSmaller()
        flow.awaitSuggestion()
        flow.answerQuestion("자료 위치를 모름")
        flow.awaitSuggestion()
        assertEquals(
            listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.SMALLER),
            provider.requests.map { it.kind },
        )
        assertEquals("", provider.requests[2].supplementalText)
        assertEquals(confirmedText, provider.requests[3].supplementalText)
        flow.makeSmaller()
        flow.awaitSuggestion()
        assertEquals(5, provider.requests.size)
        assertEquals(confirmedText, provider.requests[4].supplementalText)
        assertEquals(smaller.task, flow.card().task)
    }

    // #452: 확인값을 바꿨다가 안내를 받은 요청에 담은 값으로 되돌리면 '새 정보를 저장했어요'가 남지 않는다.
    @Test
    fun testChangeNoticeDisappearsWhenConfirmedTextReturnsToTheValueTheNoticeWasMadeFrom() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo("이전 안내"), InsufficientInfo("새 정보를 확인한 안내"))
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        flow.confirmSupplementalContext(confirmedText, goalId)
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(confirmedText, flow.supplemental!!.lastNotice!!.supplementalText)
        assertFalse(flow.supplemental!!.hasChangesSinceNotice)
        flow.confirmSupplementalContext("중간에 다른 내용", goalId)
        assertTrue(flow.supplemental!!.hasChangesSinceNotice)
        flow.confirmSupplementalContext("  제가 첫 문단을 썼어요.\r\n", goalId)
        assertFalse(flow.supplemental!!.hasChangesSinceNotice)
        assertFalse(makeFlow(provider).supplemental!!.hasChangesSinceNotice)
    }

    // #452: 목표 문구만 바꿔도 이미 보낸 확인값을 다시 보내지 않는다.
    @Test
    fun testEditingOnlyTheGoalStatementDoesNotOfferTheSameConfirmedTextAgain() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo("이전 안내"), InsufficientInfo("새 정보를 확인한 안내"))
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        flow.confirmSupplementalContext(confirmedText, goalId)
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(2, provider.requests.size)
        flow.editGoalStatement("과거 경력 사실을 더 자세히 정리", goalId)
        assertFalse(flow.canRequestWithNewInformation())
        assertFalse(flow.state.value.canRequestWithNewInformation)
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(2, provider.requests.size)
    }

    // #452: 재제안이 실패한 뒤 확인값이 커져 보낼 수 없게 되면 정보 부족 안내로 돌아가 확인값을 줄일 수 있다. 완료 기록은 그대로다.
    @Test
    fun testOversizedManualRetryReturnsToTheNoticeWhereTheConfirmedTextCanBeReduced() = runBlocking {
        val provider = ScriptedProvider(
            listOf<Result<SuggestionCandidate>>(Result.success(InsufficientInfo("이전 안내"))) +
                failures(SuggestionFailure.CONNECTION_LOST) +
                listOf<Result<SuggestionCandidate>>(Result.success(Action(first))),
        )
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        val notice = flow.supplemental!!.lastNotice!!
        flow.confirmSupplementalContext("가".repeat(10_000), goalId)
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(SuggestionProblem.Failure(SuggestionFailure.CONNECTION_LOST), flow.state.value.screen.problem)
        val oversized = "가".repeat(10_922)
        flow.confirmSupplementalContext(oversized, goalId)
        val error = failure { flow.retrySuggestion() }
        assertEquals(ProgressFlowException.Reason.SUPPLEMENTAL_REQUEST_TOO_LARGE, (error as ProgressFlowException).reason)
        val screen = flow.state.value.screen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("${flow.state.value.screen}")
        assertEquals(notice.requestId, screen.notice.requestId)
        assertEquals(oversized, flow.supplemental?.confirmedText)
        assertEquals(2, provider.requests.size)
        assertEquals(screen, makeFlow(provider).state.value.screen)
        flow.confirmSupplementalContext(confirmedText, goalId)
        assertTrue(flow.canRequestWithNewInformation())
        flow.retrySuggestion()
        flow.awaitSuggestion()
        assertEquals(first.task, flow.card().task)
        assertEquals(confirmedText, provider.requests.last().supplementalText)
    }

    @Test
    fun testSupplementalReproposalCannotStartForStoppedGoal() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo("이전 안내"))
        val flow = makeFlow(provider)
        startGoal(flow, "새 경력 사실 정리")
        flow.awaitSuggestion()
        flow.confirmSupplementalContext(confirmedText, flow.goalId())
        flow.stopGoal()
        assertFalse(flow.canRequestWithNewInformation())
        flow.retrySuggestion()
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun testFirstReproposalStorageFailurePreservesEditableInputWithoutCallingProvider() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo("이전 안내"), Action(first))
        val flow = makeFlow(provider)
        startGoal(flow, "경력 사실 정리")
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        flow.confirmSupplementalContext(confirmedText, goalId)
        flow.updateSupplementalDraft("남겨둘 초안", goalId)
        val before = flow.state.value.screen
        probe.execSQL("CREATE TRIGGER reject_reproposal BEFORE INSERT ON suggestion_request BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        assertTrue(failure { flow.retrySuggestion() } != null)
        assertEquals(before, flow.state.value.screen)
        val reopened = makeFlow(provider)
        assertEquals(before, reopened.state.value.screen)
        assertEquals(confirmedText, reopened.supplemental?.confirmedText)
        assertEquals("남겨둘 초안", reopened.supplemental?.draftText)
        assertTrue(reopened.state.value.canRequestWithNewInformation)
        assertEquals(1, provider.requests.size)
        probe.execSQL("DROP TRIGGER reject_reproposal")
        reopened.retrySuggestion()
        reopened.awaitSuggestion()
        assertTrue("${reopened.state.value.screen}", reopened.state.value.screen is ProgressScreen.CurrentAction)
    }

    @Test
    fun testStaleFirstReproposalCannotCreateAnotherActionAfterProgressChanged() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo("이전 안내"), Action(first))
        val stale = makeFlow(provider)
        startGoal(stale, "경력 사실 정리")
        stale.awaitSuggestion()
        stale.confirmSupplementalContext(confirmedText, stale.goalId())
        val active = makeFlow(provider)
        active.retrySuggestion()
        active.awaitSuggestion()
        val expected = active.state.value.screen
        assertFalse(stale.canRequestWithNewInformation())
        stale.retrySuggestion()
        assertEquals(expected, stale.state.value.screen)
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun testStaleNoticeCannotRequestAnotherSelectedGoalsNewInformation() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, InsufficientInfo("목표 A 안내"), InsufficientInfo("목표 B 안내"), Action(second))
            val stale = beginActionRequest(kind, provider)
            val originalId = stale.goalId()
            stale.confirmSupplementalContext("목표 A 확인값", originalId)
            // 다른 흐름이 새 목표를 만들어 선택한다. Android에는 iOS와 달리 열 때 새 목표 입력으로 가는 경로가 없어 선택을 먼저 푼다.
            val selected = newGoalFlow(provider)
            startGoal(selected, "과거 경력 사실 정리")
            selected.awaitSuggestion()
            val selectedId = selected.goalId()
            assertNotEquals("$kind", originalId, selectedId)
            selected.confirmSupplementalContext("목표 B 확인값", selectedId)
            val expected = selected.state.value.screen
            assertFalse("$kind", stale.canRequestWithNewInformation())
            stale.retrySuggestion()
            stale.awaitSuggestion()
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 2 else 3, provider.requests.size)
            val reopened = makeFlow(provider)
            assertEquals("$kind", expected, reopened.state.value.screen)
            assertEquals("$kind", selectedId, reopened.goalId())
            assertEquals("$kind", "목표 B 확인값", reopened.supplemental?.confirmedText)
            reopened.selectGoal(originalId)
            assertEquals("$kind", "목표 A 확인값", reopened.supplemental?.confirmedText)
            assertEquals("$kind", if (kind == SuggestionKind.NEXT_ACTION) 1 else 0, reopened.completedCount(originalId))
        }
    }

    // 화면에서 누른 목표·안내와 실행 시점의 것이 다르면 다른 목표의 확인값을 보내지 않는다. 목표 전환이 끼어든 경우를 흉내 낸다.
    @Test
    fun testReproposalBoundToClickedGoalAndNoticeIgnoresLaterSelectedGoal() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo("목표 A 안내"), InsufficientInfo("목표 B 안내"), Action(first))
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val clickedGoal = flow.goalId()
        val clickedNotice = (flow.state.value.screen as ProgressScreen.InsufficientInfo).notice.requestId
        flow.confirmSupplementalContext("목표 A 확인값", clickedGoal)
        startAnotherGoal(flow, "화분 옮기기")
        flow.awaitSuggestion()
        flow.confirmSupplementalContext("목표 B 확인값", flow.goalId())
        assertTrue(flow.state.value.canRequestWithNewInformation)
        assertEquals(2, provider.requests.size)
        flow.retrySuggestion(expectedGoalId = clickedGoal, expectedNoticeId = clickedNotice)
        flow.awaitSuggestion()
        assertEquals(2, provider.requests.size)
        flow.retrySuggestion(expectedGoalId = flow.goalId(), expectedNoticeId = (flow.state.value.screen as ProgressScreen.InsufficientInfo).notice.requestId)
        flow.awaitSuggestion()
        assertEquals(3, provider.requests.size)
        assertEquals("목표 B 확인값", provider.requests.last().supplementalText)
    }

    // 편집하던 목표와 저장 시점에 선택한 목표가 다르면 보충 초안을 저장하지 않는다. 목표 전환이 끼어든 경우를 흉내 낸다.
    @Test
    fun testSupplementalDraftIsNotSavedToAnotherSelectedGoal() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo("목표 A 안내"), InsufficientInfo("목표 B 안내"))
        val flow = makeFlow(provider)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val editedGoal = flow.goalId()
        startAnotherGoal(flow, "화분 옮기기")
        flow.awaitSuggestion()
        val selectedGoal = flow.goalId()
        flow.updateSupplementalDraft("목표 B 초안", selectedGoal)
        var ran = false
        flow.run(Drafts(supplementalText = "목표 A에서 쓰던 글", supplementalGoalId = editedGoal)) { ran = true }
        assertTrue(ran)
        assertEquals("목표 B 초안", flow.supplemental?.draftText)
        flow.run(Drafts(supplementalText = "목표 B 새 글", supplementalGoalId = selectedGoal)) { }
        assertEquals("목표 B 새 글", flow.supplemental?.draftText)
    }

    @Test
    fun testSmallerNoticeCannotRetryAfterUndoChangesItsCurrentAction() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), InsufficientInfo("이전 안내"))
        val flow = beginActionRequest(SuggestionKind.SMALLER, provider)
        flow.makeSmaller()
        flow.awaitSuggestion()
        flow.confirmSupplementalContext("새로 확인한 사실", flow.goalId())
        val stale = makeFlow(provider)
        flow.dismissInformationNotice()
        flow.undoSplit()
        assertFalse(stale.canRequestWithNewInformation())
        stale.retrySuggestion()
        assertEquals(3, provider.requests.size)
        assertEquals("새로 확인한 사실", stale.supplemental?.confirmedText)
        assertEquals(0, stale.state.value.goals.last().completedActionCount)
    }

    @Test
    fun testConfirmedSupplementalChangeInvalidatesUnansweredQuestionsWithoutCallingAgain() = runBlocking {
        for (kind in actionKinds) {
            resetDatabase()
            val provider = scripted(kind, Question("기록이 있나요?"))
            val flow = beginActionRequest(kind, provider)
            val input = flow.state.value.suggestionInput!!
            flow.updateSuggestionInput("작성 중인 답", input.requestId)
            flow.confirmSupplementalContext("새로 확인한 사용자 진술", flow.goalId())
            assertNull("$kind", flow.state.value.suggestionInput)
            val screen = flow.state.value.screen
            if (kind == SuggestionKind.SMALLER) {
                assertNull("$kind", (screen as? ProgressScreen.CurrentAction)?.smaller)
                assertTrue("$kind: $screen", screen is ProgressScreen.CurrentAction)
            } else {
                assertEquals("$kind: $screen", SuggestionProblem.Interrupted, screen.problem)
            }
            assertEquals("$kind", screen, makeFlow(provider).state.value.screen)
            assertEquals("$kind", "새로 확인한 사용자 진술", flow.supplemental?.confirmedText)
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 1 else 2, provider.requests.size)
        }
    }

    @Test
    fun testSupplementalByteLimitAndStorageFailuresKeepSavedValuesAndPreventNavigation() = runBlocking {
        val provider = ScriptedProvider(InsufficientInfo(InsufficientInfoFixture.REASON))
        val flow = makeFlow(provider)
        startGoal(flow, "크기와 저장 실패")
        flow.awaitSuggestion()
        val goalId = flow.goalId()
        // 4바이트 문자 8192개가 정확히 32 KiB다.
        val boundary = "😀".repeat(8192)
        flow.confirmSupplementalContext(boundary, goalId)
        flow.updateSupplementalDraft("이전 초안", goalId)
        val saved = flow.supplemental
        val screen = flow.state.value.screen
        val revision = revision(goalId)
        val oversized = boundary + "가"
        assertEquals(
            ProgressFlowException.Reason.SUPPLEMENTAL_CONTEXT_TOO_LARGE,
            (failure { flow.updateSupplementalDraft(oversized, goalId) } as ProgressFlowException).reason,
        )
        assertEquals(
            ProgressFlowException.Reason.SUPPLEMENTAL_CONTEXT_TOO_LARGE,
            (failure { flow.confirmSupplementalContext(oversized, goalId) } as ProgressFlowException).reason,
        )
        // 메타데이터는 INSERT OR REPLACE로 저장하므로 INSERT 트리거로 저장 실패를 만든다.
        // 화면을 떠나는 명령은 초안을 먼저 저장한다. 저장하지 못하면 이동하지 않는다.
        assertTrue(failure { flow.run(Drafts(supplementalText = oversized)) { flow.startNewGoal() } } != null)
        assertEquals(goalId, flow.goalId())
        assertEquals(saved, flow.supplemental)
        assertEquals(screen, flow.state.value.screen)
        probe.execSQL(
            "CREATE TRIGGER reject_supplemental_save BEFORE INSERT ON app_metadata WHEN NEW.`key` = 'supplemental_context:$goalId' " +
                "BEGIN SELECT RAISE(ABORT, 'test failure'); END",
        )
        assertTrue(failure { flow.confirmSupplementalContext("수정한 확인값", goalId) } != null)
        assertTrue(failure { flow.run(Drafts(supplementalText = "현재 편집 내용")) { flow.startNewGoal() } } != null)
        assertEquals(goalId, flow.goalId())
        assertEquals(saved, flow.supplemental)
        assertEquals(saved, makeFlow(provider).supplemental)
        assertEquals(revision, revision(goalId))
        probe.execSQL("DROP TRIGGER reject_supplemental_save")
        flow.updateSupplementalDraft(boundary, goalId)
        assertEquals(boundary, makeFlow(provider).supplemental?.draftText)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun testOnlyChangedConfirmationInvalidatesPendingResponseAndDeletionCannotReviveInput() = runBlocking {
        for (event in listOf("draft", "same", "changed", "delete")) {
            resetDatabase()
            val held = HeldProvider(Action(first))
            val flow = makeFlow(held)
            startGoal(flow, "진행 중 보충 입력 $event")
            awaitRequest(held.requests)
            val goalId = flow.goalId()
            flow.updateSupplementalDraft("편집 중", goalId)
            when (event) {
                "same" -> flow.confirmSupplementalContext("", goalId)
                "changed" -> flow.confirmSupplementalContext("확인한 새 내용", goalId)
                "delete" -> flow.deleteGoal(goalId, confirmed = true)
            }
            held.release()
            flow.awaitSuggestion()
            val reopened = makeFlow(UnavailableSuggestionProvider)
            when (event) {
                "draft", "same" -> {
                    val screen = reopened.state.value.screen as? ProgressScreen.CurrentAction ?: throw AssertionError("$event: ${reopened.state.value.screen}")
                    assertEquals(event, first.task, screen.card.task)
                    assertEquals(event, if (event == "draft") "편집 중" else null, reopened.supplemental?.draftText)
                }
                "changed" -> {
                    assertEquals(ProgressScreen.AwaitingFirstAction("진행 중 보충 입력 changed", SuggestionProblem.Interrupted), reopened.state.value.screen)
                    assertEquals("확인한 새 내용", reopened.supplemental?.confirmedText)
                }
                else -> {
                    assertEquals(ProgressScreen.GoalInput, reopened.state.value.screen)
                    assertTrue(reopened.state.value.goals.none { it.id == goalId })
                    assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` = 'supplemental_context:$goalId'"))
                    assertTrue(failure { flow.updateSupplementalDraft("늦은 초안", goalId) } != null)
                }
            }
            assertEquals(event, 1, held.requests.get())
        }
    }

    @Test
    fun testSupplementalInputPreservesOriginalContextProgressAndSameNamedGoalOnDeletion() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), NoAction, InsufficientInfo(InsufficientInfoFixture.REASON))
        val flow = makeFlow(provider)
        flow.updateGoalInput(
            GoalInput(
                statement = "같은 목표", currentState = "기존 상태", blocker = "기존 막힘",
                materialLinks = "https://example.com/original", materialExcerpt = "직접 고른 자료",
            ),
        )
        flow.prepareGoal()
        flow.awaitSuggestion()
        val originalId = flow.goalId()
        flow.confirmGoal("완료 기준")
        flow.awaitSuggestion()
        val card = flow.card()
        flow.recordResult("원래 행동 결과", card.id)
        flow.complete(card.id)
        flow.awaitSuggestion()
        flow.deferAction()
        flow.awaitSuggestion()
        val progress = flow.state.value.screen
        val details = flow.state.value.goal
        flow.updateSupplementalDraft("첫 목표 초안", originalId)
        flow.confirmSupplementalContext("첫 목표 확인값", originalId)
        flow.updateSupplementalDraft("수정 중", originalId)
        // 보충 입력은 원래 맥락·진행·보류 목록을 바꾸지 않는다.
        assertEquals(progress, flow.state.value.screen)
        assertEquals(details?.statement, flow.state.value.goal?.statement)
        assertEquals(details?.context, flow.state.value.goal?.context)
        assertEquals(details?.deferredActions, flow.state.value.goal?.deferredActions)
        startAnotherGoal(flow, "같은 목표")
        flow.awaitSuggestion()
        val otherId = flow.goalId()
        assertNotEquals(originalId, otherId)
        assertEquals("", flow.supplemental?.confirmedText)
        flow.confirmSupplementalContext("다른 목표 확인값", otherId)
        flow.updateSupplementalDraft("다른 목표 초안", otherId)
        val otherContext = flow.supplemental
        flow.startNewGoal()
        val newInput = GoalInput(statement = "새 목표 초안", materialLinks = "https://example.com/original")
        flow.updateGoalInput(newInput)
        flow.selectGoal(originalId)
        // 이름이 같아도 다른 목표의 입력은 선택한 목표에 들어가지 않는다.
        assertTrue(failure { flow.updateSupplementalDraft("다른 목표의 늦은 입력", otherId) } != null)
        assertEquals("수정 중", flow.supplemental?.draftText)
        assertEquals(1, flow.state.value.goals.first().completedActionCount)
        // 안내 메타데이터를 지우지 못하면 삭제 전체를 되돌린다.
        probe.execSQL(
            "CREATE TRIGGER reject_context_delete BEFORE DELETE ON app_metadata WHEN OLD.`key` = 'supplemental_context:$originalId' " +
                "BEGIN SELECT RAISE(ABORT, 'test failure'); END",
        )
        assertTrue(failure { flow.deleteGoal(originalId, confirmed = true) } != null)
        assertEquals(flow.supplemental, makeFlow(provider).supplemental)
        assertEquals(progress, flow.state.value.screen)
        probe.execSQL("DROP TRIGGER reject_context_delete")
        flow.deleteGoal(originalId, confirmed = true)
        assertEquals(newInput, flow.state.value.goalInput)
        flow.selectGoal(otherId)
        val reopened = makeFlow(provider)
        assertEquals(otherContext, reopened.supplemental)
        assertEquals(listOf(otherId), reopened.state.value.goals.map { it.id })
        assertEquals(4, provider.requests.size)
    }

    // AI 전송 동의·기기 기록 전체 삭제(#359)

    /** iOS `testDeleteAllGoalsClearsGoalsRecordsAndDrafts`와 같은 결과다. 목표별 키와 새 목표 입력 키를 모두 지운다. */
    @Test
    fun testDeleteAllGoalsClearsGoalsRecordsAndDrafts() = runBlocking {
        val provider = ScriptedProvider(Action(first), Action(second), Action(third))
        val flow = makeFlow(provider)
        startGoal(flow, "첫 번째 목표")
        flow.awaitSuggestion()
        flow.complete(flow.card().id)
        flow.awaitSuggestion()
        flow.updateDraft("작성 중", flow.card().id)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))
        startAnotherGoal(flow, "두 번째 목표")
        flow.awaitSuggestion()
        assertEquals(2, flow.state.value.goals.size)
        for (goal in flow.state.value.goals) {
            for (prefix in listOf("goal_input", "suggestion_input", "supplemental_context")) {
                probe.execSQL("INSERT OR REPLACE INTO app_metadata (`key`, value) VALUES ('$prefix:${goal.id}', '남은 입력')")
            }
        }
        val requestsBefore = provider.requests.size

        // 확인하지 않은 명령은 아무것도 지우지 않는다.
        val unconfirmed = failure { flow.deleteAllGoals() }
        assertEquals(ProgressFlowException.Reason.DELETION_NOT_CONFIRMED, (unconfirmed as ProgressFlowException).reason)
        assertEquals(2, flow.state.value.goals.size)
        assertEquals(1L, count("SELECT COUNT(*) FROM completion"))

        flow.deleteAllGoals(confirmed = true)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertTrue(flow.state.value.goals.isEmpty())
        assertEquals(GoalInput(), flow.state.value.goalInput)
        for (table in listOf("goal", "action", "action_note", "completion", "suggestion_request")) {
            assertEquals(table, 0L, count("SELECT COUNT(*) FROM $table"))
        }
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` != 'schema_version'"))

        // 제출하지 않은 새 목표 입력도 지운다.
        val input = GoalInput(statement = "제출하지 않은 목표")
        flow.updateGoalInput(input)
        assertEquals(1L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` = 'goal_input'"))
        flow.deleteAllGoals(confirmed = true)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` != 'schema_version'"))
        assertEquals(GoalInput(), flow.state.value.goalInput)
        closeAll()
        assertEquals(GoalInput(), makeFlow(SuspendedProvider()).state.value.goalInput)
        assertEquals(requestsBefore, provider.requests.size)
    }

    /** iOS `testDeleteAllGoalsWhileWaitingCancelsAndIgnoresTheLateResult`. 취소가 공급자 코루틴까지 닿는다. */
    @Test
    fun testDeleteAllGoalsWhileWaitingCancelsAndIgnoresTheLateResult() = runBlocking {
        val seed = makeFlow(ScriptedProvider(Action(first)))
        firstCard(seed)
        closeAll()
        val provider = SuspendedProvider()
        val flow = makeFlow(provider, preparing = false)
        flow.makeSmaller()
        awaitRequest(provider.requests)
        flow.deleteAllGoals(confirmed = true)
        flow.awaitSuggestion()
        assertTrue(provider.cancelled)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request"))
    }

    /** iOS `testDeleteAllGoalsIgnoresALateSuccess`. 취소를 무시하고 늦게 도착한 성공도 적용하지 않는다. */
    @Test
    fun testDeleteAllGoalsIgnoresALateSuccess() = runBlocking {
        val seed = makeFlow(ScriptedProvider(Action(first)))
        firstCard(seed)
        closeAll()
        val held = HeldProvider(Action(smaller))
        val flow = makeFlow(held, preparing = false)
        flow.makeSmaller()
        awaitRequest(held.requests)
        flow.deleteAllGoals(confirmed = true)
        held.release()
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertTrue(flow.state.value.goals.isEmpty())
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
        assertEquals(0L, count("SELECT COUNT(*) FROM suggestion_request"))
    }

    /** 지운 뒤에도 같은 흐름으로 새 목표를 다시 시작할 수 있다(iOS에는 없는 확인). */
    @Test
    fun testGoalsCanBeStartedAgainAfterDeletingAll() = runBlocking {
        val flow = makeFlow(ScriptedProvider(Action(first), Action(second)))
        firstCard(flow)
        flow.deleteAllGoals(confirmed = true)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        startGoal(flow, "다시 시작한 목표")
        flow.awaitSuggestion()
        assertEquals(second, flow.card().let { ProposedAction(it.task, it.doneWhen, it.estimatedMinutes) })
        assertEquals(listOf("다시 시작한 목표"), flow.state.value.goals.map { it.statement })
    }
}
