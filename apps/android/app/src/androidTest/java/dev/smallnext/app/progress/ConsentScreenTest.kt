package dev.smallnext.app.progress

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.KeyEvent
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.smallnext.app.data.AppDatabase
import dev.smallnext.app.progress.SuggestionCandidate.Action
import dev.smallnext.app.progress.SuggestionCandidate.GoalSummary
import dev.smallnext.app.progress.SuggestionCandidate.InsufficientInfo
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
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

/**
 * AI 전송 동의 시트와 `목표` 시트의 철회·기기 기록 전체 삭제(#359)의 TalkBack 의미와 상호작용을 확인한다.
 * iOS `AIConsentSheet`·`AIInfoSection`의 문구와 같다.
 */
@RunWith(AndroidJUnit4::class)
class ConsentScreenTest {
    // v2 규칙은 컴포지션 코루틴을 StandardTestDispatcher로 돌려 메인 스레드에서만 잇는다. v1의 UnconfinedTestDispatcher는 진행 흐름이
    // 백그라운드에서 바꾼 상태를 그 스레드에서 이어 받아 프레임과 컴포지션 적용까지 메인 밖에서 실행해 간헐 실패를 냈다(#523).
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "smallnext-test-${UUID.randomUUID()}.sqlite"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val database by lazy { AppDatabase.open(context, name) }
    private val store = MemoryConsentStore()
    private val consent = AIConsent(store)
    private val openedLinks = mutableListOf<String>()
    private val privacy = "https://example.invalid/privacy"

    private val second = ProposedAction("적은 업무의 결과를 한 문장으로 적기", "결과 문장이 한 줄 남는다", 8)
    private val first = ProposedAction("주간 업무 보고서 문서에서 이번 주에 끝낸 업무 한 줄 적기", "업무 이름이 한 줄 남는다", 3)

    @After
    fun tearDown() {
        compose.activity.setFontScale(1f)
        scope.cancel()
        database.close()
        context.deleteDatabase(name)
    }

    private val goalText = "분기 업무 보고서 초안 쓰기"

    private fun open(provider: ActionSuggestionProvider) = runBlocking { ProgressFlow.open(database, ConsentGatedProvider(provider, consent), scope) }

    private fun emptyFlow() = open(UnavailableSuggestionProvider)

    /** 목표 문구를 적고 아직 요청하지 않은 흐름이다. */
    private fun flowWithInput(provider: ActionSuggestionProvider = UnavailableSuggestionProvider) =
        open(provider).also { runBlocking { it.updateGoalInput(GoalInput(goalText)) } }

    /** 목표를 확인하고 첫 행동을 받은 흐름이다. 준비하는 동안에만 저장한 동의를 켜고 테스트가 정한 값으로 되돌린다. */
    private fun flowWithGoal(provider: ActionSuggestionProvider = ScriptedProvider(Action(first))): ProgressFlow {
        val before = store.value
        store.value = true
        val flow = open(goalPreparing(provider))
        runBlocking {
            flow.prepareGoal(GoalInput(goalText))
            flow.awaitSuggestion()
            flow.confirmGoal(goalText)
            flow.awaitSuggestion()
        }
        store.value = before
        return flow
    }

    private fun content(
        flow: ProgressFlow,
        consent: AIConsent? = this.consent,
        url: String? = privacy,
        account: AccountDeletion? = null,
        smallerHint: SmallerHint? = null,
    ): @Composable () -> Unit = {
        val links = object : UriHandler {
            override fun openUri(uri: String) {
                openedLinks.add(uri)
            }
        }
        CompositionLocalProvider(LocalUriHandler provides links) {
            CoreFlowApp(CompletableDeferred(flow), consent, url, account = { account }, smallerHint = smallerHint)
        }
    }

    private fun show(
        flow: ProgressFlow,
        consent: AIConsent? = this.consent,
        url: String? = privacy,
        account: AccountDeletion? = null,
        smallerHint: SmallerHint? = null,
    ) = compose.setContent(content(flow, consent, url, account, smallerHint))

    /** 처음 설치한 상태의 `더 작게` 힌트다. */
    private fun freshHint() = SmallerHint(context.getSharedPreferences("smallnext-test-hints", 0).also { it.edit().clear().commit() })

    private fun sql(statement: String) = database.openHelper.writableDatabase.execSQL(statement)

    private fun count(query: String) = database.openHelper.writableDatabase.query(query).use { it.moveToFirst(); it.getLong(0) }

    private fun waitForText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1 }

    private fun waitUntilGone(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty() }

    /** 알림이 닫힌 뒤 초점이 결과 문구로 옮겨지는 것을 기다린다. */
    private fun waitUntilFocused(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text) and isFocused()).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(text).assertIsFocused()
    }

    private fun assertHeading(text: String) =
        compose.onNodeWithText(text).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    private fun SemanticsNodeInteraction.assertClickLabel(label: String) = assert(
        SemanticsMatcher("클릭 레이블 '$label'과 클릭 동작") {
            val click = it.config.getOrNull(SemanticsActions.OnClick)
            click?.label == label && click.action != null
        },
    )

    /** 스크롤하는 본문의 버튼을 누른다. 대화상자 버튼은 스크롤 영역이 없어 [tap]을 쓴다. */
    private fun click(text: String) = compose.onNodeWithText(text).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

    private fun tap(text: String) = compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)

    /** 글자가 실제로 [scale]로 그려졌는지다. 시트 창에 배율이 닿지 않으면 큰 글꼴 확인이 비게 된다. */
    private fun assertFontScale(text: String, scale: Float) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(scale, results.single().layoutInput.density.fontScale, 0.01f)
    }

    private fun assertFullyLaidOut(text: String) {
        val results = mutableListOf<TextLayoutResult>()
        // 이름과 합친 줄에서도 내용 글자만 본다.
        compose.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        val last = layout.lineCount - 1
        assertFalse(text, layout.didOverflowHeight || layout.isLineEllipsized(last))
        assertEquals(text, text.length, layout.getLineEnd(last))
        assertTrue(text, layout.size.width <= layout.layoutInput.constraints.maxWidth)
    }

    /** 같은 안내를 이어서 하면 다시 읽히도록 앱이 끝에 너비 없는 공백을 붙인다. */
    private fun assertAnnounced(message: String) = compose.waitUntil(5_000) {
        val announced = hasContentDescription(message) or hasContentDescription("$message\u200B")
        compose.onAllNodes(hasTestTag(ANNOUNCEMENT) and announced).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openGoals() {
        click("목표")
        waitForText("AI와 내 정보")
    }

    /** 목표 시트의 마지막 줄 `AI와 내 정보`를 눌러 하위 화면을 연다. */
    private fun openAIInfo() {
        openGoals()
        click("AI와 내 정보")
        compose.waitUntil(5_000) { compose.onAllNodes(infoTitle).fetchSemanticsNodes().size == 1 }
    }

    private val infoTitle = hasText("AI와 내 정보") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    /** 머리줄은 스크롤하지 않는다. `닫기`는 목록에만 있어 하위 화면에서는 먼저 뒤로 간다. */
    private fun closeGoals() {
        if (compose.onAllNodes(infoTitle).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithContentDescription("뒤로").performSemanticsAction(SemanticsActions.OnClick)
            waitForText("새 목표")
        }
        tap("닫기")
        waitUntilGone("AI와 내 정보")
    }

    /** 키는 초점을 가진 창으로 간다. 막 열린 시트가 초점을 받은 뒤에 누른다(#470). */
    private fun pressBack() {
        compose.waitForIdle()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            compose.waitUntil(5_000) {
                var focused = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    focused = WindowInspector.getGlobalWindowViews().lastOrNull()?.hasWindowFocus() == true
                }
                focused
            }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    }

    private val request = "첫 행동 받기"
    private val title = "목표를 AI에 보내도 될까요?"
    private val rows = listOf(
        "보내는 것" to "목표와 완료 조건, 답, 행동 기록",
        "받는 곳" to "Anthropic의 AI(Claude). Smallnext 서버를 거쳐요.",
        "쓰는 곳" to "지금 할 작은 행동을 제안할 때",
    )
    private val added = "보탠 정보: 기한, 현재 상태, 막힌 점, 시간, 자료, 새 정보"
    private val note = "이름과 연락처 대신 익명 계정을 써요. 동의는 ‘목표’에서 언제든 철회할 수 있어요."
    private val agreeFirst = "동의하고 첫 행동 받기"
    private val agree = "동의하고 계속"
    private val later = "나중에"
    private val declined = "보내지 않았어요. 적은 내용은 그대로 있어요."
    private val consented = "목표를 AI에 보내는 데 동의했어요"
    private val notConsented = "목표를 AI에 보내는 데 동의하지 않았어요"
    private val consentMissing = "AI에 보내는 데 동의하면 행동을 받을 수 있어요"
    private val storageFailed = "저장하지 못했어요. 다시 시도해 주세요."
    private val deleteButton = "이 기기의 목표와 기록 삭제"
    private val deleted = "이 기기의 목표와 기록을 삭제했어요."
    private val failed = "삭제하지 못했어요. 다시 시도해 주세요."
    private val dialogTitle = "이 기기의 목표와 기록을 삭제할까요?"
    private val accountButton = "목표·기록과 익명 계정 삭제"
    private val accountDialogTitle = "목표·기록과 익명 계정을 삭제할까요?"
    private val accountDeleted = "목표·기록과 익명 계정을 삭제했어요."
    private val accountFailed = "이 기기의 목표와 기록은 삭제했지만 서버의 익명 계정은 삭제하지 못했어요. 잠시 후 다시 시도해 주세요."

    /** 서버 익명 계정의 가짜다. 삭제하면 세션이 없어지고, [failing]이면 세션을 남긴 채 실패한다. */
    private class FakeAccount(@Volatile var present: Boolean = true) : AccountDeletion {
        @Volatile var failing = false

        @Volatile var deletions = 0

        @Volatile var beforeDelete: () -> Unit = {}

        /** 주면 서버 응답을 기다리는 것처럼 [CompletableDeferred.complete]할 때까지 삭제가 끝나지 않는다. */
        @Volatile var hold: CompletableDeferred<Unit>? = null

        override fun exists() = present

        override suspend fun delete() {
            deletions++
            beforeDelete()
            hold?.await()
            if (failing) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
            present = false
        }
    }

    // 시작할 때는 동의를 묻지 않는다. AI에 보내는 명령을 누르면 시트가 열리고 아직 보내지 않는다. 동의와 `나중에`는 크기가 같다.
    @Test
    fun theFirstRequestOpensTheConsentSheetWithAccessibleStructure() {
        val provider = ScriptedProvider(GoalSummary(goalText))
        show(flowWithInput(provider))
        waitForText(request)
        compose.onNodeWithText(title).assertDoesNotExist()
        click(request)
        waitForText(title)
        assertHeading(title)
        // 이름과 내용은 한 번에 읽히고 아이콘은 읽지 않는다.
        for ((label, value) in rows) {
            compose.onNode(hasText(label) and hasText(value)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        }
        compose.onNode(hasText(rows.first().first) and hasText(rows.first().second) and hasText(added)).assertExists()
        compose.onNodeWithText(note).assertExists()
        compose.onNodeWithText("개인정보 처리방침").assertHeightIsAtLeast(48.dp)
        val primary = compose.onNodeWithText(agreeFirst).assertHeightIsAtLeast(48.dp)
            .assertClickLabel("목표와 자료를 Anthropic으로 보내는 데 동의해요.").getUnclippedBoundsInRoot()
        val outlined = compose.onNodeWithText(later).assertHeightIsAtLeast(48.dp)
            .assertClickLabel("보내지 않고 돌아가요.").getUnclippedBoundsInRoot()
        assertEquals((primary.right - primary.left).value, (outlined.right - outlined.left).value, 1f)
        assertEquals((primary.bottom - primary.top).value, (outlined.bottom - outlined.top).value, 1f)
        assertTrue(provider.requests.isEmpty())
        assertFalse(store.value)
    }

    // 처리방침은 기기 브라우저로 연다.
    @Test
    fun privacyPolicyLinkOpensTheAddress() {
        show(flowWithInput())
        waitForText(request)
        click(request)
        waitForText(title)
        click("개인정보 처리방침")
        assertEquals(listOf(privacy), openedLinks)
    }

    // 목표 시트의 `AI와 내 정보`에도 처리방침 링크가 있고 기기 브라우저로 연다.
    @Test
    fun goalSheetPrivacyPolicyLinkOpensTheAddress() {
        show(flowWithInput())
        waitForText(request)
        openAIInfo()
        click("개인정보 처리방침")
        assertEquals(listOf(privacy), openedLinks)
    }

    @Test
    fun privacyPolicyLinkIsHiddenWithoutAnAddress() {
        show(flowWithInput(), url = null)
        waitForText(request)
        click(request)
        waitForText(title)
        compose.onNodeWithText("개인정보 처리방침").assertDoesNotExist()
    }

    // 동의하면 저장하고 누른 명령을 한 번 실행한다. 다음 요청에서는 묻지 않는다.
    @Test
    fun agreeingStoresConsentAndRunsTheCommandOnce() {
        val provider = ScriptedProvider(GoalSummary(goalText), Action(first))
        show(flowWithInput(provider))
        waitForText(request)
        click(request)
        waitForText(title)
        tap(agreeFirst)
        waitForText("이대로 시작")
        waitUntilGone(title)
        assertTrue(store.value)
        assertEquals(listOf(SuggestionKind.GOAL_PREPARATION), provider.requests.map { it.kind })
        click("이대로 시작")
        waitForText(first.task)
        assertEquals(2, provider.requests.size)
        compose.onNodeWithText(title).assertDoesNotExist()
    }

    // `나중에`와 뒤로 가기는 동의가 아니다. 보내지 않고 적은 내용을 그대로 두며, 다시 누르면 다시 묻는다. 고치면 안내를 지운다.
    @Test
    fun decliningOrGoingBackSendsNothingAndKeepsTheText() {
        val provider = ScriptedProvider(GoalSummary(goalText))
        val flow = flowWithInput(provider)
        show(flow)
        waitForText(request)
        for (dismiss in listOf({ tap(later) }, { pressBack() })) {
            click(request)
            waitForText(title)
            compose.onNodeWithText(declined).assertDoesNotExist()
            dismiss()
            waitUntilGone(title)
            waitForText(declined)
            assertAnnounced(declined)
            compose.onNode(hasText(goalText) and hasSetTextAction()).assertExists()
            assertEquals(ProgressScreen.GoalInput, flow.state.value.screen)
            assertEquals(goalText, flow.state.value.goalInput.statement)
        }
        assertTrue(provider.requests.isEmpty())
        assertFalse(store.value)
        compose.onNode(hasText(goalText) and hasSetTextAction()).performTextReplacement("고친 목표")
        waitUntilGone(declined)
    }

    // 거절한 뒤 새 정보를 고쳐 저장하면 이전 안내를 지운다. 방금 저장한 결과처럼 읽히지 않게 한다.
    @Test
    fun savingNewInformationClearsTheDeclinedNotice() {
        val resend = "이 정보로 다시 제안"
        val field = hasText("추가로 알려줄 내용") and hasSetTextAction()
        show(flowWithGoal(ScriptedProvider(InsufficientInfo(InsufficientInfoFixture.REASON))))
        waitForText("저장")
        compose.onNode(field).performScrollTo().performTextInput("자료가 있어요.")
        click("저장")
        waitForText(resend)
        click(resend)
        waitForText(title)
        tap(later)
        waitForText(declined)
        compose.onNode(field).performScrollTo().performTextReplacement("다른 자료가 있어요.")
        waitForText("저장")
        click("저장")
        waitForText(resend)
        compose.onNodeWithText(declined).assertDoesNotExist()
    }

    // 동의를 저장하지 못하면 시트에 남아 저장 실패를 알리고 아무것도 보내지 않는다.
    @Test
    fun nothingIsSentWhenStoringConsentFails() {
        val provider = ScriptedProvider(GoalSummary(goalText))
        store.failing = true
        show(flowWithInput(provider))
        waitForText(request)
        click(request)
        waitForText(title)
        tap(agreeFirst)
        waitForText(storageFailed)
        // 시트 안의 글이 직접 읽힌다. 뒤 화면의 안내는 비어 있어 두 번 읽히지 않는다.
        compose.onNodeWithText(storageFailed).assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNode(hasTestTag(ANNOUNCEMENT)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        compose.onNodeWithText(title).assertExists()
        assertFalse(store.value)
        assertTrue(provider.requests.isEmpty())
        // 다시 실패하면 글이 바뀌어 다시 읽힌다.
        tap(agreeFirst)
        waitForText("$storageFailed\u200B")
        assertTrue(provider.requests.isEmpty())
        store.failing = false
        tap(agreeFirst)
        waitForText("이대로 시작")
        assertEquals(1, provider.requests.size)
    }

    // 묻는 동안 화면이 다시 만들어지면(회전 등) 시트를 닫고 보내지 않는다. 적은 내용은 남는다.
    @Test
    fun recreatingTheScreenWhileAskingSendsNothing() {
        val provider = ScriptedProvider(GoalSummary(goalText))
        val restoration = StateRestorationTester(compose)
        restoration.setContent(content(flowWithInput(provider)))
        waitForText(request)
        click(request)
        waitForText(title)
        restoration.emulateSavedInstanceStateRestore()
        waitUntilGone(title)
        compose.onNode(hasText(goalText) and hasSetTextAction()).assertExists()
        assertTrue(provider.requests.isEmpty())
        assertFalse(store.value)
    }

    // `완료`는 동의 없이도 기기에 기록한다. 이어지는 요청만 막히고, 이유와 `다시 시도`가 나오며 그때 묻는다.
    @Test
    fun completingWorksWithoutConsentAndRetryAsks() {
        val provider = ScriptedProvider(Action(first), Action(second))
        val flow = flowWithGoal(provider)
        show(flow)
        waitForText(first.task)
        tap("완료")
        waitForText(consentMissing)
        assertHeading(consentMissing)
        compose.onNodeWithText("적어 둔 목표와 행동은 그대로 있어요. ‘다시 시도’를 누르면 동의할지 물어볼게요.").assertExists()
        assertEquals(1, flow.state.value.goals.single().completedActionCount)
        assertEquals(1, provider.requests.size)
        compose.onNodeWithText(title).assertDoesNotExist()
        click("다시 시도")
        waitForText(title)
        tap(agree)
        waitForText(second.task)
        assertEquals(2, provider.requests.size)
    }

    // 막대의 `나중에`(보류)도 동의 없이 기기에서 처리한다. 이어지는 대체 요청만 막힌다.
    @Test
    fun deferringWorksWithoutConsent() {
        val provider = ScriptedProvider(Action(first))
        val flow = flowWithGoal(provider)
        show(flow)
        waitForText(first.task)
        tap(later)
        waitForText(consentMissing)
        assertEquals(listOf(first.task), (flow.state.value.screen as ProgressScreen.OnHold).deferred.map { it.task })
        assertEquals(1, provider.requests.size)
    }

    // `더 작게`는 AI에 묻는 명령이라 시트를 연다. 보내지 않으면 행동이 그대로 있다.
    @Test
    fun smallerAsksFirstAndDecliningKeepsTheAction() {
        val provider = ScriptedProvider(Action(first))
        val flow = flowWithGoal(provider)
        val hint = freshHint()
        show(flow, smallerHint = hint)
        waitForText(first.task)
        val before = flow.state.value.screen
        tap("더 작게")
        waitForText(title)
        compose.onNodeWithText(agree).assertExists()
        pressBack()
        waitUntilGone(title)
        waitForText(declined)
        assertEquals(before, flow.state.value.screen)
        assertEquals(1, provider.requests.size)
        // 보내지 않았으면 `더 작게`를 쓴 것이 아니다. 힌트가 남는다.
        assertFalse(hint.seen)
    }

    // 동의를 이미 했다면 묻지 않는다.
    @Test
    fun grantedConsentIsNotAskedAgain() {
        consent.grant()
        val provider = ScriptedProvider(GoalSummary(goalText))
        show(flowWithInput(provider))
        waitForText(request)
        click(request)
        waitForText("이대로 시작")
        compose.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun withoutServerAINothingAsksForConsent() {
        // 플래그 OFF는 동의와 처리방침 주소를 모두 넘기지 않는다(MainActivity). 저장한 동의도 없어 공급자는 바로 연다.
        val flow = runBlocking { ProgressFlow.open(database, ScriptedProvider(GoalSummary(goalText)), scope) }
        runBlocking { flow.updateGoalInput(GoalInput(goalText)) }
        show(flow, consent = null, url = null)
        waitForText(request)
        click(request)
        waitForText("이대로 시작")
        click("목표")
        waitForText("새 목표")
        for (text in listOf("AI와 내 정보", "AI 전송 동의 철회", "개인정보 처리방침", deleteButton)) compose.onNodeWithText(text).assertDoesNotExist()
    }

    // `AI와 내 정보`는 시트 안의 하위 화면이다. 뒤로 버튼과 시스템 뒤로 가기는 시트를 닫지 않고 목록으로 돌아온다.
    @Test
    fun aiInfoOpensInsideTheSheetAndGoesBackToTheList() {
        show(flowWithGoal())
        waitForText(first.task)
        openGoals()
        compose.onNode(hasText("AI와 내 정보") and hasText("동의 철회, 기록·계정 삭제, 처리방침")).assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(notConsented).assertDoesNotExist()
        click("AI와 내 정보")
        val backs = listOf(
            { compose.onNodeWithContentDescription("뒤로").assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick); Unit },
            { pressBack() },
        )
        for ((index, back) in backs.withIndex()) {
            waitForText(notConsented)
            compose.waitUntil(5_000) { compose.onAllNodes(infoTitle and isFocused()).fetchSemanticsNodes().size == 1 }
            for (text in listOf("새 목표", "닫기")) compose.onNodeWithText(text).assertDoesNotExist()
            back()
            waitForText("새 목표")
            compose.onNodeWithText(notConsented).assertDoesNotExist()
            if (index == 0) click("AI와 내 정보")
        }
        pressBack()
        waitUntilGone("AI와 내 정보")
        compose.onNodeWithText(first.task).assertExists()
    }

    // `오픈소스 라이선스`는 `AI와 내 정보`의 하위 화면이다. 고지 원문이 앱 안에 있고, 뒤로 가면 한 화면씩 돌아온다.
    @Test
    fun openSourceLicensesShowTheNoticesAndGoBackToAIInfo() {
        show(flowWithGoal())
        waitForText(first.task)
        openAIInfo()
        compose.onNodeWithText("오픈소스 라이선스").performScrollTo().assertHeightIsAtLeast(48.dp)
        click("오픈소스 라이선스")
        waitForText("supabase-kt")
        waitUntilFocused("오픈소스 라이선스")
        assertHeading("Apache License 2.0")
        compose.onNodeWithText("Copyright (c) 2025 Jan Tennert").assertExists()
        pressBack()
        waitForText(notConsented)
        waitUntilFocused("AI와 내 정보")
        compose.onNodeWithText("supabase-kt").assertDoesNotExist()
        pressBack()
        waitForText("새 목표")
    }

    // 뒤로는 누르는 영역이 48dp이고, 보이는 선의 왼쪽 끝이 본문 왼쪽 끝에 닿는다. 그림 24칸 가운데 왼쪽 8칸은 비어 있다.
    @Test
    fun backLineTouchesTheContentEdge() {
        show(flowWithGoal())
        waitForText(first.task)
        openAIInfo()
        val button = compose.onNodeWithContentDescription("뒤로").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        val icon = compose.onNodeWithContentDescription("뒤로", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val line = icon.left + (icon.right - icon.left) * (8 / 24f)
        assertEquals(button.left.value, line.value, 1f)
        assertEquals(compose.onNodeWithText(notConsented).getUnclippedBoundsInRoot().left.value, line.value, 1f)
    }

    // 철회해도 목표 시트와 목표가 그대로 보인다. 바뀐 상태 문장이 초점을 받고, 다음 요청에서 다시 묻는다.
    @Test
    fun withdrawingKeepsTheGoalsAndTheNextRequestAsksAgain() {
        consent.grant()
        val provider = ScriptedProvider(Action(first))
        val flow = flowWithGoal(provider)
        show(flow)
        waitForText(first.task)
        openAIInfo()
        assertHeading("AI와 내 정보")
        compose.onNodeWithText(consented).assertExists()
        compose.onNodeWithText("AI 전송 동의 철회").performScrollTo().assertHeightIsAtLeast(48.dp)
            .assertClickLabel("이후 목표와 자료를 AI로 보내지 않아요. 적어 둔 목표와 기록은 그대로 있어요.")
        click("AI 전송 동의 철회")
        waitForText(notConsented)
        waitUntilFocused(notConsented)
        assertFalse(consent.isGranted())
        compose.onNodeWithText("AI 전송 동의 철회").assertDoesNotExist()
        // 뒤로 가면 목표가 그대로 있다.
        compose.onNodeWithContentDescription("뒤로").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription("목표 삭제")).fetchSemanticsNodes().size == 1 }
        assertEquals(1L, count("SELECT COUNT(*) FROM goal"))
        closeGoals()
        waitForText(first.task)
        tap("더 작게")
        waitForText(title)
        assertEquals(1, provider.requests.size)
    }

    // 철회를 저장하지 못하면 동의를 그대로 두고 저장 실패를 알린다.
    @Test
    fun withdrawalStaysGrantedWhenStoringFails() {
        consent.grant()
        show(flowWithGoal())
        waitForText(first.task)
        openAIInfo()
        store.failing = true
        click("AI 전송 동의 철회")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(storageFailed)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(consented).assertExists()
        assertTrue(consent.isGranted())
    }

    // 철회는 화면의 입력을 건드리지 않는다. 저장하지 못한 입력이 있어도 막히지 않고, 그 입력은 다음 명령에서 저장한다.
    @Test
    fun withdrawalIsNotBlockedByAnUnsavedDraft() {
        consent.grant()
        show(flowWithGoal())
        waitForText(first.task)
        click("설명·메모")
        val input = hasText("결과나 메모") and hasSetTextAction()
        compose.waitUntil(5_000) { compose.onAllNodes(input).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(input).performScrollTo().performTextInput("가")
        compose.waitUntil(5_000) { count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '가'") == 1L }
        sql("CREATE TRIGGER reject_draft_update BEFORE UPDATE ON action_note BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        compose.onNode(input).performTextReplacement("가나")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("입력 다시 저장")).fetchSemanticsNodes().isNotEmpty() }
        tap("닫기")
        waitUntilGone("남기기")
        openAIInfo()
        click("AI 전송 동의 철회")
        waitForText(notConsented)
        assertFalse(consent.isGranted())
        closeGoals()
        sql("DROP TRIGGER reject_draft_update")
        tap(later)
        waitForText(consentMissing)
        assertEquals(1L, count("SELECT COUNT(*) FROM action_note WHERE is_draft AND body = '가나'"))
    }

    // 삭제는 확인 대화상자를 거친다. 취소하면 아무것도 지우지 않는다. 확인하면 모두 지우고 결과 문구가 초점을 받는다. 동의는 그대로다.
    @Test
    fun deletingAllRecordsAsksFirstAndMovesFocusToTheResult() {
        val flow = flowWithGoal()
        val hint = freshHint().apply { markSeen() }
        show(flow, smallerHint = hint)
        waitForText(first.task)
        openAIInfo()
        waitForText(deleteButton)
        compose.onNodeWithText(deleteButton).performScrollTo().assertHeightIsAtLeast(48.dp)
        click(deleteButton)
        waitForText(dialogTitle)
        compose.onNodeWithText("삭제").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("취소").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("모든 목표의 행동·결과·입력·완료 기록과 작성 중인 목표를 지워요. 삭제 후에는 복구할 수 없어요.").assertExists()
        tap("취소")
        waitUntilGone(dialogTitle)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal"))

        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)
        waitUntilFocused(deleted)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(0L, count("SELECT COUNT(*) FROM action"))
        assertTrue(flow.state.value.goals.isEmpty())
        // 처음 상태로 돌아가므로 힌트도 다시 보일 수 있다.
        assertFalse(hint.seen)
        // 기록이 없으므로 삭제 버튼은 사라지고 결과를 볼 수 있게 시트는 남는다. 동의를 하지 않았다.
        compose.onNodeWithText(deleteButton).assertDoesNotExist()
        compose.onNodeWithText(notConsented).assertExists()
        assertFalse(store.value)
    }

    // 작성 중인 새 목표 입력만 있어도 삭제할 수 있다.
    @Test
    fun unsubmittedGoalInputAlsoShowsDelete() {
        val flow = emptyFlow()
        runBlocking { flow.updateGoalInput(GoalInput(statement = "아직 제출하지 않은 목표")) }
        show(flow)
        waitForText(request)
        openAIInfo()
        compose.onNodeWithText(deleteButton).assertExists()
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)
        assertEquals(GoalInput(), flow.state.value.goalInput)
        assertEquals(0L, count("SELECT COUNT(*) FROM app_metadata WHERE `key` != 'schema_version'"))
        // 입력란도 비운다. 지운 글이 다음 명령에서 다시 저장되지 않는다.
        closeGoals()
        compose.onNodeWithText("아직 제출하지 않은 목표").assertDoesNotExist()
        compose.onNodeWithText(request).assertIsNotEnabled()
    }

    // 형식 오류가 보이는 입력을 지우면 오류도 지운다. 남은 오류는 비운 선택 입력을 다시 펼친다.
    @Test
    fun deletingGoalInputAlsoClearsItsFieldProblems() {
        consent.grant()
        val flow = emptyFlow()
        runBlocking { flow.updateGoalInput(GoalInput(goalText, materialLinks = "file:///tmp/plant")) }
        show(flow)
        waitForText(request)
        click(request)
        val links = hasText("링크 (한 줄에 하나)") and hasSetTextAction()
        val problem = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
        compose.waitUntil(5_000) { compose.onAllNodes(links and problem).fetchSemanticsNodes().size == 1 }
        openAIInfo()
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)
        closeGoals()
        compose.onNode(links).assertDoesNotExist()
        compose.onNode(problem).assertDoesNotExist()
    }

    // 동의한 상태에서도 지운다. 동의는 그대로 두고 철회 버튼이 남는다.
    @Test
    fun deletingWorksWithConsentAndKeepsIt() {
        consent.grant()
        show(flowWithGoal())
        waitForText(first.task)
        openAIInfo()
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)
        waitUntilFocused(deleted)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
        assertTrue(consent.isGranted())
        compose.onNodeWithText("AI 전송 동의 철회").assertExists()
    }

    // 삭제하지 못하면 아무것도 지우지 않고 다시 시도할 수 있다. 결과 문구가 초점을 받는다.
    @Test
    fun deletionFailureKeepsRecordsAndAllowsRetry() {
        val flow = flowWithGoal()
        sql("CREATE TRIGGER block_goal_delete BEFORE DELETE ON goal BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        show(flow)
        waitForText(first.task)
        openAIInfo()
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(failed)
        waitUntilFocused(failed)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal"))
        compose.onNodeWithText(deleteButton).assertExists()
        sql("DROP TRIGGER block_goal_delete")
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)
        waitUntilFocused(deleted)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
    }

    // 최대 글꼴에서도 시트 문구가 잘리지 않고 버튼까지 스크롤해 닿는다.
    @Test
    fun largestFontKeepsConsentCopyAndButtonsUsable() {
        compose.activity.setFontScale(2f)
        show(flowWithInput())
        waitForText(request)
        click(request)
        waitForText(title)
        assertFontScale(title, 2f)
        for (text in listOf(title) + rows.map { it.second } + listOf(added, note)) {
            compose.onNodeWithText(text).performScrollTo()
            assertFullyLaidOut(text)
        }
        for (text in listOf("개인정보 처리방침", agreeFirst, later)) compose.onNodeWithText(text).performScrollTo().assertHeightIsAtLeast(48.dp)
        // 한쪽 이름만 두 줄이 돼도 두 버튼의 높이가 같다.
        val (agreeSize, laterSize) = listOf(agreeFirst, later).map { compose.onNodeWithText(it).fetchSemanticsNode().size }
        assertEquals(agreeSize.height.toFloat(), laterSize.height.toFloat(), 1f)
        assertEquals(agreeSize.width.toFloat(), laterSize.width.toFloat(), 1f)
    }

    // 가로 화면에서는 두 버튼을 나란히 고정한다. 스크롤하지 않아도 `나중에`까지 온전히 보인다.
    @Test
    fun landscapeShowsBothConsentButtonsWithoutScrolling() {
        compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        compose.waitUntil(10_000) { compose.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        show(flowWithInput())
        waitForText(request)
        click(request)
        waitForText(title)
        val (agreeNode, laterNode) = listOf(agreeFirst, later).map { compose.onNodeWithText(it).fetchSemanticsNode() }
        for (node in listOf(agreeNode, laterNode)) {
            // boundsInRoot는 화면과 스크롤 영역에 가려진 부분을 뺀 크기다.
            assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f)
            assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        }
        assertEquals(agreeNode.boundsInRoot.top, laterNode.boundsInRoot.top, 1f)
        assertEquals(agreeNode.size.width.toFloat(), laterNode.size.width.toFloat(), 1f)
        assertEquals(agreeNode.size.height.toFloat(), laterNode.size.height.toFloat(), 1f)
        tap(later)
        waitForText(declined)
        assertFalse(store.value)
    }

    // 익명 세션이 있으면 삭제 버튼이 '목표·기록과 익명 계정 삭제'가 된다. 기기 기록을 먼저 지운 뒤 서버 계정을 지우고, 결과 문구가 초점을 받는다.
    // iOS testAccountDeletionNeverSignsUpAndKeepsTheSessionUntilTheServerDeletes의 화면 흐름이다.
    @Test
    fun accountVariantDeletesDeviceRecordsThenTheAccount() {
        val account = FakeAccount()
        var recordsLeftWhenAccountWasDeleted = -1L
        account.beforeDelete = { recordsLeftWhenAccountWasDeleted = count("SELECT COUNT(*) FROM goal") }
        show(flowWithGoal(), account = account)
        waitForText(first.task)
        openAIInfo()
        waitForText(accountButton)
        compose.onNodeWithText(deleteButton).assertDoesNotExist()
        compose.onNodeWithText(accountButton).performScrollTo().assertHeightIsAtLeast(48.dp)
        click(accountButton)
        waitForText(accountDialogTitle)
        compose.onNodeWithText(
            "모든 목표의 행동·결과·입력·완료 기록과 작성 중인 목표를 지우고, 서버의 익명 계정과 AI 사용 횟수도 지워요. 삭제 후에는 복구할 수 없어요.",
        ).assertExists()
        compose.onNodeWithText("삭제").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("취소").assertHeightIsAtLeast(48.dp)
        // 취소하면 아무것도 지우지 않는다.
        tap("취소")
        waitUntilGone(accountDialogTitle)
        assertEquals(1L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(0, account.deletions)

        click(accountButton)
        waitForText(accountDialogTitle)
        tap("삭제")
        waitForText(accountDeleted)
        waitUntilFocused(accountDeleted)
        assertEquals(0L, recordsLeftWhenAccountWasDeleted)
        assertEquals(1, account.deletions)
        assertFalse(account.exists())
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
        // 기록도 계정도 없으므로 삭제 버튼은 사라진다. 동의는 하지 않았다.
        compose.onNodeWithText(accountButton).assertDoesNotExist()
        compose.onNodeWithText(deleteButton).assertDoesNotExist()
        assertFalse(consent.isGranted())
    }

    // 서버 계정 삭제가 실패하면 이 기기의 기록은 지운 채 안내하고 버튼이 남는다. 다시 시도하면 지운다.
    @Test
    fun accountDeletionFailureKeepsTheButtonAndCanBeRetried() {
        val account = FakeAccount().apply { failing = true }
        show(flowWithGoal(), account = account)
        waitForText(first.task)
        openAIInfo()
        waitForText(accountButton)
        click(accountButton)
        waitForText(accountDialogTitle)
        tap("삭제")
        waitForText(accountFailed)
        waitUntilFocused(accountFailed)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
        assertEquals(1, account.deletions)
        assertTrue(account.exists())
        compose.onNodeWithText(accountButton).assertExists()

        account.failing = false
        click(accountButton)
        waitForText(accountDialogTitle)
        tap("삭제")
        waitForText(accountDeleted)
        waitUntilFocused(accountDeleted)
        assertEquals(2, account.deletions)
        assertFalse(account.exists())
        compose.onNodeWithText(accountButton).assertDoesNotExist()
    }

    // 세션이 없으면 계정을 지우려 하지 않고, 버튼은 기기 기록 삭제다.
    @Test
    fun withoutASessionTheDeviceVariantNeverTouchesTheAccount() {
        val account = FakeAccount(present = false)
        show(flowWithGoal(), account = account)
        waitForText(first.task)
        openAIInfo()
        // 세션을 확인하는 동안에는 버튼을 누를 수 없다.
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(deleteButton) and isEnabled()).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(accountButton).assertDoesNotExist()
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)
        assertEquals(0, account.deletions)
        assertEquals(0L, count("SELECT COUNT(*) FROM goal"))
    }

    // 동의를 철회한 뒤에도, 목표가 없을 때도 계정을 지울 수 있다. 기록이 없어도 계정이 있으면 버튼이 있다.
    @Test
    fun accountCanBeDeletedAfterWithdrawingConsent() {
        consent.grant()
        val account = FakeAccount()
        show(emptyFlow(), account = account)
        waitForText(request)
        openAIInfo()
        click("AI 전송 동의 철회")
        waitForText(notConsented)
        assertFalse(consent.isGranted())
        waitForText(accountButton)
        click(accountButton)
        waitForText(accountDialogTitle)
        tap("삭제")
        waitForText(accountDeleted)
        assertEquals(1, account.deletions)
        compose.onNodeWithText(accountButton).assertDoesNotExist()
        assertFalse(consent.isGranted())
    }

    private val deleting = "삭제하는 중"
    private val deletingAnnounced = hasContentDescription(deleting) and
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    // 서버 응답을 기다리는 동안 화면이 다시 만들어져도(회전 등) 시트와 '삭제하는 중'이 남고, 철회·삭제·뒤로 버튼은 눌리지 않고 시스템 뒤로 가기로도 나갈 수 없으며, 결과가 새 화면에 나온다.
    // 삭제 상태를 화면이 갖던 때(#445 리뷰)는 새 화면의 버튼이 다시 켜지고 결과 문구가 나오지 않았다.
    @Test
    fun accountDeletionInProgressSurvivesRecreatingTheScreen() {
        consent.grant()
        val account = FakeAccount().apply { hold = CompletableDeferred() }
        val restoration = StateRestorationTester(compose)
        restoration.setContent(content(flowWithGoal(), account = account))
        waitForText(first.task)
        openAIInfo()
        waitForText(accountButton)
        click(accountButton)
        waitForText(accountDialogTitle)
        tap("삭제")
        waitForText(deleting)
        compose.waitUntil(5_000) { account.deletions == 1 }
        // 삭제를 시작하면 초점을 옮기지 않고 라이브 영역으로 알린다.
        compose.waitUntil(5_000) { compose.onAllNodes(deletingAnnounced).fetchSemanticsNodes().size == 1 }

        restoration.emulateSavedInstanceStateRestore()
        waitForText(deleting)
        // 세션 확인을 마치면 삭제 버튼이 다시 보이지만 삭제 중이라 눌리지 않는다.
        waitForText(accountButton)
        for (text in listOf("AI 전송 동의 철회", accountButton)) compose.onNodeWithText(text).assertIsNotEnabled()
        compose.onNodeWithContentDescription("뒤로").assertIsNotEnabled()
        pressBack()
        compose.waitForIdle()
        compose.onNode(infoTitle).assertExists()
        compose.onNodeWithText(deleting).assertExists()

        account.hold?.complete(Unit)
        waitForText(accountDeleted)
        waitUntilFocused(accountDeleted)
        waitUntilGone(deleting)
        compose.onAllNodes(deletingAnnounced).assertCountEquals(0)
        assertEquals(1, account.deletions)
        assertFalse(account.exists())
        compose.onNodeWithText(accountButton).assertDoesNotExist()
        assertTrue(consent.isGranted())
    }

    // 삭제가 끝난 뒤 화면이 다시 만들어져도 결과 문구가 남는다.
    @Test
    fun deletionResultSurvivesRecreatingTheScreen() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent(content(flowWithGoal()))
        waitForText(first.task)
        openAIInfo()
        waitForText(deleteButton)
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)

        restoration.emulateSavedInstanceStateRestore()
        waitForText(deleted)
        compose.onNodeWithText(deleting).assertDoesNotExist()
    }

    // 결과 문구는 시트를 닫으면 사라진다.
    @Test
    fun resultIsClearedAfterClosingTheGoalSheet() {
        show(flowWithGoal())
        waitForText(first.task)
        openAIInfo()
        click(deleteButton)
        waitForText(dialogTitle)
        tap("삭제")
        waitForText(deleted)
        closeGoals()
        openAIInfo()
        compose.onNodeWithText(deleted).assertDoesNotExist()
    }

    // 철회를 저장하지 못한 실패는 화면이 다시 만들어져도 목록에 남는다. 동의는 그대로다.
    @Test
    fun withdrawalFailureSurvivesRecreatingTheScreen() {
        consent.grant()
        val restoration = StateRestorationTester(compose)
        restoration.setContent(content(flowWithGoal()))
        waitForText(first.task)
        openAIInfo()
        store.failing = true
        click("AI 전송 동의 철회")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(storageFailed)).fetchSemanticsNodes().isNotEmpty() }

        restoration.emulateSavedInstanceStateRestore()
        // 열려 있던 하위 화면이 다시 나오고 철회 실패가 그 안에 남는다.
        compose.waitUntil(5_000) { compose.onAllNodes(infoTitle).fetchSemanticsNodes().size == 1 }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(storageFailed)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(consent.isGranted())
        // 저장소가 돌아오면 다시 철회할 수 있다.
        store.failing = false
        click("AI 전송 동의 철회")
        waitForText(notConsented)
        assertFalse(consent.isGranted())
    }

    // 최대 글꼴에서도 계정 삭제 문구가 잘리지 않고 버튼은 48dp 이상이다.
    @Test
    fun largestFontKeepsAccountDeletionUsable() {
        compose.activity.setFontScale(2f)
        show(flowWithGoal(), account = FakeAccount())
        waitForText(first.task)
        openAIInfo()
        waitForText(accountButton)
        compose.onNodeWithText(accountButton).performScrollTo().assertHeightIsAtLeast(48.dp)
        assertFontScale(accountButton, 2f)
        assertFullyLaidOut(accountButton)
        click(accountButton)
        waitForText(accountDialogTitle)
        tap("삭제")
        waitForText(accountDeleted)
        compose.onNodeWithText(accountDeleted).performScrollTo()
        assertFullyLaidOut(accountDeleted)
    }
}
