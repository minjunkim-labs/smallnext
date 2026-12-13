package dev.smallnext.app.progress

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.smallnext.app.data.AppDatabase
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** [ServerSuggestionProvider]를 진행 흐름에 넣어 가짜 전송으로 첫 행동을 받고, 전송 실패 뒤에도 진행이 남는지 확인한다. */
@RunWith(AndroidJUnit4::class)
class ServerSuggestionFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "smallnext-test-${UUID.randomUUID()}.sqlite"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val databases = mutableListOf<AppDatabase>()
    private val calls = AtomicInteger()

    @After
    fun tearDown() {
        scope.cancel()
        databases.forEach { it.close() }
        context.deleteDatabase(name)
    }

    /** 첫 호출은 행동을 받고, 이후 호출은 연결이 끊긴다. */
    private val transport = Interceptor { chain ->
        if (calls.incrementAndGet() > 1) throw SocketException("Connection reset")
        val body = Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
        val input = JsonParser.parseString(body).asJsonObject["input"].asJsonObject
        val proposal = JsonObject().apply {
            addProperty("status", "action")
            addProperty("action", "관련 메모 하나 열기")
            addProperty("completion_condition", "메모가 화면에 열려 있다")
            addProperty("estimated_minutes", 2.5)
            addProperty("reason", "바로 시작할 수 있다")
            add("remaining_work", input["remaining_work"])
            add("preserved_completed_ids", input["completed_ids"])
            addProperty("goal_completed", false)
            addProperty("current_action_completed", false)
        }
        val data = JsonObject().apply { addProperty("disposition", "accepted"); add("proposal", proposal) }.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(data.toResponseBody()).build()
    }

    private suspend fun makeFlow(transport: Interceptor = this.transport) = ProgressFlow.open(
        AppDatabase.open(context, name).also(databases::add),
        goalPreparing(
            ServerSuggestionProvider.create("https://api.example.invalid", { "test-token" }, OkHttpClient.Builder().addInterceptor(transport).build()),
        ),
        scope,
    )

    @Test
    fun testServerProviderGivesFirstActionAndTransportFailureKeepsProgressWithoutRetry() = runBlocking {
        val flow = makeFlow()
        flow.prepareGoal(GoalInput("주간 보고서 쓰기"))
        flow.awaitSuggestion()
        flow.confirmGoal("주간 보고서 쓰기")
        flow.awaitSuggestion()
        val card = (flow.state.value.screen as ProgressScreen.CurrentAction).card
        assertEquals(ActionCard(card.id, "관련 메모 하나 열기", "메모가 화면에 열려 있다", 3), card)

        flow.complete(card.id)
        flow.awaitSuggestion()
        assertEquals(ProgressScreen.AwaitingNextAction(SuggestionProblem.Failure(SuggestionFailure.CONNECTION_LOST)), flow.state.value.screen)
        delay(200)
        assertEquals(2, calls.get())

        databases.forEach { it.close() }
        databases.clear()
        val reopened = makeFlow()
        assertEquals(ProgressScreen.AwaitingNextAction(SuggestionProblem.Failure(SuggestionFailure.CONNECTION_LOST)), reopened.state.value.screen)
        assertEquals("주간 보고서 쓰기", reopened.state.value.goal?.statement)
        val completions = databases.single().openHelper.readableDatabase.query("SELECT COUNT(*) FROM completion").use { it.moveToFirst(); it.getLong(0) }
        assertEquals(1L, completions)
        assertEquals(2, calls.get())
    }

    // 정보 부족 안내와 행동 확인 질문(#356)의 서버 경로. 이름은 iOS `ProgressFlowTests`와 같다. Android에는 개발 경로 어댑터가 없어 서버 경로만 확인한다.

    private val first = ProposedAction("관련 메모 하나 열기", "메모가 화면에 열려 있다", 3)
    private val actionKinds = listOf(SuggestionKind.FIRST_ACTION, SuggestionKind.SMALLER, SuggestionKind.NEXT_ACTION, SuggestionKind.REPLACEMENT)

    private val probe get() = databases.first().openHelper.writableDatabase

    private fun count(sql: String) = probe.query(sql).use { it.moveToFirst(); it.getLong(0) }

    /** 요청 경로와 `input`을 [requests]에 남기고, [respond]가 만든 `proposal`을 `accepted` 응답으로 돌려준다. */
    private fun recording(requests: MutableList<Pair<String, JsonObject>>, respond: (JsonObject) -> JsonObject) = Interceptor { chain ->
        val body = Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
        val input = JsonParser.parseString(body).asJsonObject["input"].asJsonObject
        requests.add(chain.request().url.encodedPath to input)
        val data = JsonObject().apply { addProperty("disposition", "accepted"); add("proposal", respond(input)) }.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(data.toResponseBody()).build()
    }

    private fun proposal(input: JsonObject, status: String, action: String, completion: String, minutes: Double, reason: String) = JsonObject().apply {
        addProperty("status", status)
        addProperty("action", action)
        addProperty("completion_condition", completion)
        addProperty("estimated_minutes", minutes)
        addProperty("reason", reason)
        add("remaining_work", input["remaining_work"])
        add("preserved_completed_ids", input["completed_ids"])
        addProperty("goal_completed", false)
        addProperty("current_action_completed", false)
    }

    private fun insufficient(input: JsonObject) = proposal(input, "insufficient_info", "", "", 0.0, InsufficientInfoFixture.REASON)

    private suspend fun startGoal(flow: ProgressFlow, statement: String) {
        flow.prepareGoal(GoalInput(statement))
        flow.awaitSuggestion()
        flow.confirmGoal(statement)
    }

    @Test
    fun testSharedHTTPNoticeAndMetadataStayIsolatedAndDeleteAtomically() = runBlocking {
        val requests = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val transport = recording(requests, ::insufficient)
        val flow = makeFlow(transport)
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val originalScreen = flow.state.value.screen
        val shown = originalScreen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("$originalScreen")
        assertFalse(shown.isPrevious)
        val notice = shown.notice
        val originalId = flow.state.value.goal!!.id
        assertEquals(InsufficientInfoFixture.REASON, notice.reason)
        assertEquals(SuggestionKind.FIRST_ACTION, notice.requestKind)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal WHERE id = $originalId AND revision = ${notice.goalRevision}"))
        assertEquals(64, notice.inputFingerprint.length)
        assertTrue(kotlin.math.abs(System.currentTimeMillis() - notice.receivedAt) < 10_000)
        flow.startNewGoal()
        startGoal(flow, "과거 경력 사실 정리")
        flow.awaitSuggestion()
        val otherId = flow.state.value.goal!!.id
        val otherScreen = flow.state.value.screen
        flow.selectGoal(originalId)
        assertEquals(originalScreen, flow.state.value.screen)
        // 안내를 받은 뒤 목표 문구가 바뀌면 이전 입력에 대한 안내다. 문구를 되돌리면 지금 입력에 대한 안내로 돌아온다.
        flow.editGoalStatement("달라진 문구")
        val previous = flow.state.value.screen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("${flow.state.value.screen}")
        assertTrue(previous.isPrevious)
        assertEquals(notice, previous.notice)
        assertEquals(flow.state.value.screen, makeFlow(transport).state.value.screen)
        flow.editGoalStatement("과거 경력 사실 정리")
        assertEquals(originalScreen, flow.state.value.screen)

        // 안내 메타데이터를 지우지 못하면 목표 삭제 전체를 되돌린다.
        probe.execSQL(
            "CREATE TRIGGER reject_notice_delete BEFORE DELETE ON app_metadata WHEN OLD.`key` = 'supplemental_context:$originalId' " +
                "BEGIN SELECT RAISE(ABORT, 'test failure'); END",
        )
        assertTrue(runCatching { flow.deleteGoal(originalId, confirmed = true) }.isFailure)
        assertEquals(2, flow.state.value.goals.size)
        assertEquals(originalScreen, flow.state.value.screen)
        assertEquals(originalScreen, makeFlow(transport).state.value.screen)
        probe.execSQL("DROP TRIGGER reject_notice_delete")
        flow.deleteGoal(originalId, confirmed = true)
        assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` = 'supplemental_context:$originalId'"))
        flow.selectGoal(otherId)
        assertEquals(otherScreen, flow.state.value.screen)
        val reopened = makeFlow(transport)
        assertEquals(otherScreen, reopened.state.value.screen)
        assertEquals(listOf(otherId), reopened.state.value.goals.map { it.id })
        assertEquals(2, requests.size)
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
        assertEquals(0L, count("SELECT COUNT(*) FROM completion"))
        assertEquals(1L, count("SELECT COUNT(*) FROM suggestion_request WHERE kind = 'first_action' AND status = 'applied'"))
    }

    @Test
    fun testHTTPQuestionsSendConfirmedAnswersWithOriginalScopeOnBothAdapters() = runBlocking {
        val question = InsufficientInfoFixture.QUESTION
        val answer = InsufficientInfoFixture.ANSWER
        for (kind in actionKinds) {
            databases.forEach { it.close() }
            databases.clear()
            context.deleteDatabase(name)
            val requests = CopyOnWriteArrayList<Pair<String, JsonObject>>()
            val flow = makeFlow(
                recording(requests) { input ->
                    val answered = input["available"].asJsonArray.any { it.asString == "행동 요청에서 이미 답한 질문: $question / 답: $answer" }
                    val requested = input["request_kind"].asString == kind.raw
                    when {
                        requested && answered -> insufficient(input)
                        requested -> proposal(input, "need_info", question, "알고 있는 답을 전한다", 0.0, "질문이 필요해요")
                        else -> proposal(input, "action", first.task, first.doneWhen, 3.0, "바로 시작할 수 있다")
                    }
                },
            )
            startGoal(flow, "과거 경력 사실 정리")
            if (kind != SuggestionKind.FIRST_ACTION) {
                flow.awaitSuggestion()
                val card = (flow.state.value.screen as ProgressScreen.CurrentAction).card
                when (kind) {
                    SuggestionKind.SMALLER -> flow.makeSmaller()
                    SuggestionKind.NEXT_ACTION -> flow.complete(card.id)
                    else -> flow.deferAction()
                }
            }
            flow.awaitSuggestion()
            val draft = flow.state.value.suggestionInput ?: throw AssertionError("$kind: ${flow.state.value.screen}")
            flow.updateSuggestionInput(answer, draft.requestId)
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 1 else 2, requests.size)
            flow.answerQuestion(answer)
            flow.answerQuestion(answer)
            flow.awaitSuggestion()
            val screen = flow.state.value.screen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("$kind: ${flow.state.value.screen}")
            assertEquals(kind, screen.notice.requestKind)
            assertFalse("$kind", screen.isPrevious)
            assertEquals("$kind", if (kind == SuggestionKind.FIRST_ACTION) 2 else 3, requests.size)
            val (path, input) = requests.last()
            assertEquals("/v1/suggestions", path)
            assertEquals(kind.raw, input["request_kind"].asString)
            assertEquals(if (kind == SuggestionKind.SMALLER) answer else "", input["current_blocker"].asString)
            assertEquals(if (kind == SuggestionKind.NEXT_ACTION) 1 else 0, input["completed_ids"].asJsonArray.size())
            val remaining = listOf("과거 경력 사실 정리") + if (kind == SuggestionKind.NEXT_ACTION || kind == SuggestionKind.FIRST_ACTION) emptyList() else listOf(first.task)
            assertEquals("$kind", remaining, input["remaining_work"].asJsonArray.map { it.asString })
        }
    }

    // 보충 입력과 새 정보로 한 번 재요청(#357)의 서버 경로. 값은 공유 계약 `supplemental_first_action`과 같다(`InsufficientInfoFixtureDriftTest`가 대조한다).

    private val fact = InsufficientInfoFixture.SUPPLEMENTAL_FACT

    private fun availableOf(input: JsonObject) = input["available"].asJsonArray.map { it.asString }

    private fun supplementalAction(input: JsonObject) =
        proposal(input, "action", InsufficientInfoFixture.SUPPLEMENTAL_ACTION, InsufficientInfoFixture.SUPPLEMENTAL_COMPLETION, 3.0, "사용자가 제공한 구체적인 진술을 정리한다")

    @Test
    fun testHTTPFirstReproposalSendsOnlyConfirmedSelectedGoalInformation() = runBlocking {
        val requests = CopyOnWriteArrayList<Pair<String, JsonObject>>()
        val transport = recording(requests) { input -> if (fact in availableOf(input)) supplementalAction(input) else insufficient(input) }
        val flow = makeFlow(transport)
        startGoal(flow, "다른 목표")
        flow.awaitSuggestion()
        assertTrue("${flow.state.value.screen}", flow.state.value.screen is ProgressScreen.InsufficientInfo)
        flow.confirmSupplementalContext("다른 목표의 보내면 안 되는 내용", flow.state.value.goal!!.id)
        flow.startNewGoal()
        flow.updateGoalInput(
            GoalInput(statement = InsufficientInfoFixture.INPUT_GOAL, currentState = InsufficientInfoFixture.INPUT_STATE, blocker = InsufficientInfoFixture.INPUT_BLOCKER),
        )
        flow.prepareGoal()
        flow.awaitSuggestion()
        flow.confirmGoal(InsufficientInfoFixture.INPUT_GOAL)
        flow.awaitSuggestion()
        val goalId = flow.state.value.goal!!.id
        flow.confirmSupplementalContext(InsufficientInfoFixture.SUPPLEMENTAL_CONFIRMED, goalId)
        flow.updateSupplementalDraft(InsufficientInfoFixture.SUPPLEMENTAL_DRAFT, goalId)
        val reopened = makeFlow(transport)
        // 저장·복원은 보내지 않는다.
        assertEquals(2, requests.size)
        reopened.retrySuggestion()
        reopened.retrySuggestion()
        reopened.awaitSuggestion()
        assertEquals(3, requests.size)
        val (path, input) = requests.last()
        val (_, previous) = requests[1]
        assertEquals("/v1/suggestions", path)
        assertEquals("first_action", input["request_kind"].asString)
        assertEquals(availableOf(previous) + fact, availableOf(input))
        // 공유 fixture `input`에 `available_fact` 하나를 더한 값과 같다.
        assertEquals(InsufficientInfoFixture.INPUT_GOAL, input["goal"].asString)
        assertEquals(InsufficientInfoFixture.INPUT_BLOCKER, input["current_blocker"].asString)
        assertEquals(
            listOf("확정 완료 조건: ${InsufficientInfoFixture.INPUT_GOAL}", "현재 상태: ${InsufficientInfoFixture.INPUT_STATE}", fact),
            availableOf(input),
        )
        assertEquals(listOf(InsufficientInfoFixture.INPUT_GOAL), input["remaining_work"].asJsonArray.map { it.asString })
        assertEquals(previous["remaining_work"], input["remaining_work"])
        assertEquals(previous["completed_ids"], input["completed_ids"])
        // 확인하지 않은 초안과 다른 목표의 확인값은 본문 어디에도 없다.
        assertFalse(input.toString().contains(InsufficientInfoFixture.SUPPLEMENTAL_DRAFT))
        assertFalse(input.toString().contains("다른 목표의 보내면 안 되는 내용"))
        val screen = reopened.state.value.screen as? ProgressScreen.CurrentAction ?: throw AssertionError("${reopened.state.value.screen}")
        assertEquals(InsufficientInfoFixture.SUPPLEMENTAL_ACTION, screen.card.task)
        assertEquals(InsufficientInfoFixture.SUPPLEMENTAL_CONFIRMED, reopened.state.value.supplemental?.confirmedText)
        assertEquals(InsufficientInfoFixture.SUPPLEMENTAL_DRAFT, reopened.state.value.supplemental?.draftText)
    }

    @Test
    fun testHTTPNewInformationPreservesOriginalQuestionsBlockerAndProgressOnBothAdapters() = runBlocking {
        val question = InsufficientInfoFixture.QUESTION
        val answer = InsufficientInfoFixture.ANSWER
        for (kind in actionKinds) {
            for (mode in listOf("action", "insufficient_info", "need_info", "connection", "rejected")) {
                databases.forEach { it.close() }
                databases.clear()
                context.deleteDatabase(name)
                val requests = CopyOnWriteArrayList<Pair<String, JsonObject>>()
                val label = "$kind/$mode"
                val requestArrived = CountDownLatch(1)
                val releaseResponse = CountDownLatch(1)
                val transport = Interceptor { chain ->
                    val body = Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
                    val input = JsonParser.parseString(body).asJsonObject["input"].asJsonObject
                    requests.add(chain.request().url.encodedPath to input)
                    val available = availableOf(input)
                    val target = input["request_kind"].asString == kind.raw
                    val answered = "행동 요청에서 이미 답한 질문: $question / 답: $answer" in available
                    val supplemented = fact in available
                    if (supplemented && target) {
                        requestArrived.countDown()
                        if (!releaseResponse.await(10, TimeUnit.SECONDS)) {
                            throw SocketTimeoutException("$label: test did not release the new-information response")
                        }
                    }
                    if (supplemented && target && mode == "connection") throw SocketException("Connection reset")
                    val data = JsonObject().apply {
                        if (supplemented && target && mode == "rejected") {
                            addProperty("disposition", "rejected")
                        } else {
                            addProperty("disposition", "accepted")
                            add(
                                "proposal",
                                when {
                                    !target -> proposal(input, "action", first.task, first.doneWhen, 3.0, "바로 시작할 수 있다")
                                    !answered -> proposal(input, "need_info", question, "알고 있는 답을 전한다", 0.0, "질문이 필요해요")
                                    !supplemented -> insufficient(input)
                                    mode == "action" -> supplementalAction(input)
                                    mode == "need_info" ->
                                        proposal(input, "need_info", InsufficientInfoFixture.SUPPLEMENTAL_QUESTION, "알고 있는 답을 전한다", 0.0, "질문이 필요해요")
                                    else -> insufficient(input)
                                },
                            )
                        }
                    }.toString()
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(data.toResponseBody()).build()
                }
                val flow = makeFlow(transport)
                startGoal(flow, "과거 경력 사실 정리")
                if (kind != SuggestionKind.FIRST_ACTION) {
                    flow.awaitSuggestion()
                    val card = (flow.state.value.screen as ProgressScreen.CurrentAction).card
                    when (kind) {
                        SuggestionKind.SMALLER -> flow.makeSmaller()
                        SuggestionKind.NEXT_ACTION -> flow.complete(card.id)
                        else -> flow.deferAction()
                    }
                }
                flow.awaitSuggestion()
                flow.answerQuestion(answer)
                flow.awaitSuggestion()
                val goalId = flow.state.value.goal!!.id
                val notice = flow.state.value.supplemental?.lastNotice ?: throw AssertionError("$label: ${flow.state.value.screen}")
                val before = requests.size
                flow.confirmSupplementalContext(InsufficientInfoFixture.SUPPLEMENTAL_CONFIRMED, goalId)
                flow.updateSupplementalDraft("전송하지 않는 초안", goalId)
                val reopened = makeFlow(transport)
                try {
                    assertEquals(label, before, requests.size)
                    reopened.retrySuggestion()
                    assertTrue("$label: new-information request did not arrive", requestArrived.await(10, TimeUnit.SECONDS))
                    assertTrue(label, reopened.state.value.screen.isWaitingForSuggestion)
                    reopened.retrySuggestion()
                } finally {
                    releaseResponse.countDown()
                }
                reopened.awaitSuggestion()
                assertEquals(label, before + 1, requests.size)
                val input = requests.last().second
                val old = requests[before - 1].second
                assertEquals(label, kind.raw, input["request_kind"].asString)
                assertEquals(label, if (kind == SuggestionKind.SMALLER) answer else "", input["current_blocker"].asString)
                assertTrue(label, fact in availableOf(input))
                assertEquals(label, availableOf(old), availableOf(input).filter { it != fact })
                assertEquals(label, old["remaining_work"], input["remaining_work"])
                assertEquals(label, old["completed_ids"], input["completed_ids"])
                assertEquals(label, old["previous_proposals"], input["previous_proposals"])
                assertFalse(label, input.toString().contains("전송하지 않는 초안"))
                assertEquals(label, InsufficientInfoFixture.SUPPLEMENTAL_CONFIRMED, reopened.state.value.supplemental?.confirmedText)
                assertEquals(label, "전송하지 않는 초안", reopened.state.value.supplemental?.draftText)
                val screen = reopened.state.value.screen
                when (mode) {
                    "action" -> {
                        val current = screen as? ProgressScreen.CurrentAction ?: throw AssertionError("$label: $screen")
                        assertNull(label, current.smaller)
                        assertEquals(label, InsufficientInfoFixture.SUPPLEMENTAL_ACTION, current.card.task)
                    }
                    "insufficient_info" -> {
                        val latest = screen as? ProgressScreen.InsufficientInfo ?: throw AssertionError("$label: $screen")
                        assertFalse(label, latest.isPrevious)
                        assertNotEquals(label, notice.requestId, latest.notice.requestId)
                        assertFalse(label, reopened.state.value.canRequestWithNewInformation)
                    }
                    "need_info" -> {
                        assertNotNull(label, reopened.state.value.suggestionInput)
                        val shown = if (kind == SuggestionKind.SMALLER) (screen as ProgressScreen.CurrentAction).smaller else screen
                        assertEquals(
                            label,
                            if (kind == SuggestionKind.SMALLER) SmallerStatus.Question(InsufficientInfoFixture.SUPPLEMENTAL_QUESTION)
                            else ProgressScreen.ActionQuestion(InsufficientInfoFixture.SUPPLEMENTAL_QUESTION),
                            shown,
                        )
                    }
                    else -> {
                        val problem = ((screen as? ProgressScreen.CurrentAction)?.smaller as? SmallerStatus.Problem)?.problem ?: screen.problem
                        assertEquals(label, SuggestionProblem.Failure(if (mode == "connection") SuggestionFailure.CONNECTION_LOST else SuggestionFailure.REJECTED), problem)
                        assertEquals(label, notice, reopened.state.value.supplemental?.lastNotice)
                    }
                }
                assertEquals(label, screen, makeFlow(transport).state.value.screen)
                assertEquals(label, if (kind == SuggestionKind.NEXT_ACTION) 1 else 0, reopened.state.value.goals.last().completedActionCount)
            }
        }
    }
}
