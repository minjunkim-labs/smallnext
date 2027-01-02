package dev.smallnext.app.progress

import android.animation.ValueAnimator
import android.content.res.Resources
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.Icon
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldLabelPosition
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.hintText
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.smallnext.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

/**
 * 애니메이터 배율이 0이면(개발자 옵션·'애니메이션 삭제') 분할 장식을 그리지 않는다.
 * 스크롤과 전환은 Compose가 같은 배율(MotionDurationScale)로 줄여 배율 0이면 바로 끝난다.
 */
internal fun animationsRemoved() = !ValueAnimator.areAnimatorsEnabled()

/**
 * 기다리던 다음 행동 [new]가 도착했는지 본다. 이전 화면 [shown]이 다음 행동 대기이거나 보류 목록이 있는 대기여야 한다.
 * 사용자가 보류 행동([shownDeferred])을 다시 꺼내거나 다른 목표로 옮긴 것([sameGoal]이 거짓)은 도착이 아니다.
 */
internal fun arrivedNextAction(sameGoal: Boolean, shown: ProgressScreen, shownDeferred: List<ActionCard>, new: ActionCard?): Boolean =
    new != null && sameGoal && (shown is ProgressScreen.AwaitingNextAction ||
        ((shown as? ProgressScreen.OnHold)?.status == HoldStatus.Waiting && shownDeferred.none { it.id == new.id }))

/** iOS 접근성 글꼴 크기(AX1 이상)에 대응하는 글꼴 배율이다. 이 배율부터 머리 영역을 쌓고 고정 버튼을 본문으로 옮긴다. */
internal const val LARGE_FONT_SCALE = 1.5f

/** iOS의 세로 compact 크기에 대응한다. 이보다 낮은 창에서는 고정 막대를 버튼 한 줄로 줄이고, 시트를 낮은 높이에 맞춘다. */
private const val COMPACT_HEIGHT = 480

/**
 * [consent]가 있으면(`android_server_ai` ON) 동의 없이 AI에 보내는 명령을 누를 때 동의 시트를 연다. 없으면 묻지 않는다.
 * [privacyPolicyUrl]은 검사를 마친 https 주소이고 없으면 링크를 보이지 않는다.
 * [account]와 [reports]는 흐름을 연 뒤에 읽는다. 서버 익명 계정이 있으면 `목표` 시트의 삭제 버튼이 계정까지 지운다(#360).
 */
@Composable
fun CoreFlowApp(
    flow: Deferred<ProgressFlow>,
    consent: AIConsent? = null,
    privacyPolicyUrl: String? = null,
    account: () -> AccountDeletion? = { null },
    smallerHint: SmallerHint? = null,
    reports: () -> SuggestionReports? = { null },
) {
    val opened by produceState<Result<ProgressFlow>?>(null, flow) {
        value = try {
            Result.success(flow.await())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 예외 메시지·스택에는 원문이 담길 수 있어 클래스 이름만 남긴다.
            Log.e("Smallnext", "Progress storage failed: ${error.javaClass.simpleName}")
            Result.failure(error)
        }
    }
    SmallnextTheme {
        Surface(Modifier.fillMaxSize()) {
            opened?.fold(
                onSuccess = {
                    // 삭제·철회의 진행 상태는 화면이 아니라 Activity의 ViewModel이 갖는다. 화면을 다시 만들어도 남는다.
                    val model = if (consent == null) null else viewModel<ConsentViewModel>().model
                    // 흐름을 연 뒤 서버 AI를 끄고 화면을 다시 만들면 [reports]는 남지만 [consent]는 없다.
                    CompositionLocalProvider(LocalSuggestionReports provides if (consent == null) null else reports()) {
                        CoreFlowScreen(it, privacyPolicyUrl = privacyPolicyUrl, consent = consent, consentModel = model, account = account(), smallerHint = smallerHint)
                    }
                },
                onFailure = {
                    Text(
                        stringResource(R.string.storage_error),
                        Modifier.safeDrawingPadding().padding(FireflySpacing.errorInset),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                },
            )
        }
    }
}

/**
 * 진행 흐름의 상태만 그린다. 진행 규칙은 [ProgressFlow]에 있다.
 * [consent]와 [consentModel]은 서버 AI를 켰을 때 함께 넘긴다. [smallerHint]가 없으면 `더 작게` 힌트를 보이지 않는다.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CoreFlowScreen(
    flow: ProgressFlow,
    // null이면 효과를 시작할 때마다 기기의 애니메이터 배율을 다시 읽는다. 테스트는 값을 정해 넘긴다.
    reduceMotion: Boolean? = null,
    privacyPolicyUrl: String? = null,
    consent: AIConsent? = null,
    consentModel: ConsentModel? = null,
    account: AccountDeletion? = null,
    smallerHint: SmallerHint? = null,
) {
    // 진행 흐름은 백그라운드 스레드에서 상태를 바꾼다. 수집을 메인 스레드에서 해 재구성이 늘 메인 스레드에서 돌게 한다.
    // 앱에서는 이미 메인이지만, 화면 테스트의 시계는 이 값이 바뀐 스레드에서 재구성을 이어 갈 수 있다.
    val state by flow.state.collectAsState(context = Dispatchers.Main)
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var storageFailed by remember { mutableStateOf(false) }
    val granted = consent?.state?.collectAsState()?.value ?: true
    // 동의를 묻는 중인 명령이다. 화면을 다시 만들면(회전 등) 시트가 닫히고 명령은 실행하지 않는다.
    var consentRequest by remember { mutableStateOf<ConsentRequest?>(null) }
    // 보내지 않고 동의 시트를 닫았다. 다음 명령이나 입력에서 지운다.
    var consentDeclined by remember { mutableStateOf(false) }
    var showingGoals by rememberSaveable { mutableStateOf(false) }
    var announcement by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(state.screen) }
    var shownGoalId by remember { mutableStateOf(state.goal?.id) }
    var shownDeferred by remember { mutableStateOf(state.goal?.deferredActions.orEmpty()) }
    val screen = state.screen
    val view = LocalView.current
    // 효과를 시작할 때 읽는 모션 줄이기다. 세션 중 바꾼 설정도 다음 효과부터 따른다.
    val reduced = { reduceMotion ?: animationsRemoved() }
    val anchors = remember { EffectAnchors() }
    val density = LocalDensity.current
    val largeText = isLargeText()
    val compactHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } < COMPACT_HEIGHT.dp
    // 완료 연출 동안에는 다음 화면 대신 `하나 끝났어요.`를 보인다. 진행 모델은 기다리지 않는다.
    var completion by remember { mutableStateOf<Completion?>(null) }
    var arrived by remember { mutableStateOf(false) }
    var scatter by remember { mutableStateOf<Scatter?>(null) }
    val completedNow = state.goals.firstOrNull { it.id == state.goal?.id }?.completedActionCount ?: 0
    var shownCompleted by remember { mutableStateOf(completedNow) }
    // 되돌린 원래 행동이다. 이 행동이 현재 행동인 동안 작은 행동이 보류로 간 것을 알린다.
    var undoneActionId by remember { mutableStateOf<Long?>(null) }
    // 완료 연출 중에 바뀐 화면의 안내다. 보이는 화면과 맞추고 완료 안내를 덮지 않도록 연출이 끝날 때 읽는다.
    var heldAnnouncement by remember { mutableStateOf<String?>(null) }
    // 같은 문장이 이어져도 다시 읽히도록 보이지 않는 문자로 값을 바꾼다.
    val announce = { message: String -> announcement = if (announcement == message) "$message\u200B" else message }
    // 같은 화면 값이어도 목표가 바뀌면 다시 본다.
    LaunchedEffect(screen, state.goal?.id) {
        val sameGoal = shownGoalId == state.goal?.id
        // 다른 목표로 옮기거나, 진행 화면(현재 행동·다음 행동 대기·보류)을 떠나면(예: 목표 중단·삭제) 이전 연출을 끝낸다.
        // 같은 목표의 보류 결과는 완료 연출을 끊지 않는다. 보류 화면은 연출이 끝난 뒤 나온다.
        if (!sameGoal || (screen !is ProgressScreen.CurrentAction && screen !is ProgressScreen.AwaitingNextAction && screen !is ProgressScreen.OnHold)) {
            completion = null
            scatter = null
            heldAnnouncement = null
        }
        if (shown != screen) {
            val old = (shown as? ProgressScreen.CurrentAction)?.card
            val new = (screen as? ProgressScreen.CurrentAction)?.card
            // 같은 목표에서 보이던 행동이 사라지며 완료 수가 하나 늘었으면 그 행동을 완료한 것이다.
            val completing = sameGoal && old != null && new?.id != old.id && completedNow == shownCompleted + 1
            // 목표가 바뀌면 이전 목표의 화면은 비교하지 않는다. 다른 목표의 행동을 완료·보류했다고 읽지 않도록 새 화면만 알린다.
            val deferred = state.goal?.deferredActions.orEmpty()
            val message = announcement(if (sameGoal) shown else ProgressScreen.GoalInput, screen, if (sameGoal) shownDeferred else emptyList(), deferred, resources, consentMissing = !granted)
            when {
                // 연출 중에 바뀐 화면은 연출이 끝날 때 읽는다.
                completion != null -> heldAnnouncement = message
                // 대기 화면을 거치지 않고 결과(다음 행동·오류)가 바로 왔다. 완료를 먼저 알리고 결과는 연출이 끝날 때 읽는다.
                completing && !screen.isWaitingForSuggestion -> {
                    announce(resources.getString(R.string.announce_completed))
                    heldAnnouncement = announcement(ProgressScreen.AwaitingNextAction(null), screen, shownDeferred, deferred, resources, consentMissing = !granted)
                }
                else -> message?.let(announce)
            }
            if (completing) {
                arrived = false
                // 완료를 누른 직후 햅틱을 낸다. `하나 끝났어요.`는 불티가 옅어진 뒤 나온다. 병에 닿는 순간은 병의 새 점만 켠다.
                Haptics.complete(view)
                // 병이 숨은 동안(큰 글꼴)에는 연출 중에도 병을 숨기고, 모션 줄이기처럼 불티 없이 문구와 햅틱만 남긴다(DESIGN 큰 글꼴).
                // 질문이 본문에 있었으면 연출과 함께 막대가 다시 나와 남는 공간이 달라진다. 이때는 높이를 남기지 않는다.
                val barReturns = !largeText && (shown as? ProgressScreen.CurrentAction)?.smaller is SmallerStatus.Question
                completion = Completion(
                    old.id, anchors.text, shownCompleted, reduced() || anchors.jar == null,
                    jar = anchors.jar != null, contentHeight = if (barReturns) 0 else anchors.contentHeights[old.id] ?: 0,
                    hintHeight = if (barReturns) 0 else anchors.hintHeights[old.id] ?: 0,
                )
            } else {
                if (old != null && new != null && old.id != new.id) {
                    if (new.origin?.id == old.id) {
                        if (!reduced()) scatter = Scatter(old.id, anchors.text)
                        Haptics.light(view)
                    }
                    if (old.origin?.id == new.id) undoneActionId = new.id
                }
                // 기다리던 다음 행동이 도착했다. 완료 연출 중이면 연출이 끝날 때 울린다.
                if (completion == null && arrivedNextAction(sameGoal, shown, shownDeferred, new)) Haptics.light(view)
            }
            if (new?.id != undoneActionId) undoneActionId = null
        }
        shown = screen
        shownCompleted = completedNow
        shownGoalId = state.goal?.id
        shownDeferred = state.goal?.deferredActions.orEmpty()
    }
    // 완료: 불티가 병에 닿는 순간 새 점, 연출이 끝나면 다음 화면. 모션 줄이기면 바로 새 점, 약 1초 뒤 다음 화면이다. 햅틱은 시작할 때 냈다.
    LaunchedEffect(completion) {
        val running = completion ?: return@LaunchedEffect
        if (!running.reduced) delay((FireflyMotion.COMPLETE_MILLIS * FireflyMotion.COMPLETE_ARRIVE).toLong())
        arrived = true
        delay(if (running.reduced) REDUCED_COMPLETION_MILLIS else (FireflyMotion.COMPLETE_MILLIS * (1 - FireflyMotion.COMPLETE_ARRIVE)).toLong())
        completion = null
        heldAnnouncement?.let(announce)
        heldAnnouncement = null
        // 연출 중에 도착한 다음 행동은 지금 보인다.
        if (flow.state.value.screen is ProgressScreen.CurrentAction) Haptics.light(view)
    }
    LaunchedEffect(scatter) {
        if (scatter == null) return@LaunchedEffect
        delay(FireflyMotion.SMALLER_MILLIS.toLong())
        scatter = null
    }
    val focusManager = LocalFocusManager.current
    // 이 화면의 입력 컴포저블이 자기 입력을 등록하는 곳이다. 입력 상태는 각 컴포저블이 가지고 있어 여기서 읽을 수 없기 때문이다.
    val screenDrafts = remember { ScreenDrafts() }
    var goalInputProblem by remember { mutableStateOf<String?>(null) }
    val goalFieldProblems = remember { GoalFieldProblems() }
    /** 입력 자동 저장이다. 명령은 [run]으로 실행한다. */
    val save: (suspend () -> Unit) -> Unit = { command ->
        goalInputProblem = null
        consentDeclined = false
        // 디스패치를 기다리지 않고 바로 시작한다. 시작 전에 화면이 다시 만들어져 저장이 취소되지 않게 한다.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // 화면을 다시 만들어도(회전 등) 시작한 저장과 명령은 끝까지 실행한다. 보이는 초안과 저장한 초안이 갈라지지 않게 한다.
                withContext(NonCancellable) { command() }
                storageFailed = false
            } catch (error: CancellationException) {
                throw error
            } catch (error: ProgressFlowException) {
                when (error.reason) {
                    ProgressFlowException.Reason.INVALID_GOAL_CONTEXT -> {
                        val invalid = shownFieldOrder.filter { it in error.invalidFields }
                        goalFieldProblems.show(invalid)
                        announce(invalid.joinToString(" ") { resources.getString(it.problem) })
                    }
                    ProgressFlowException.Reason.GOAL_BLOCKER_TOO_LONG ->
                        goalInputProblem = resources.getString(R.string.goal_blocker_too_long).also(announce)
                    ProgressFlowException.Reason.GOAL_INPUT_TOO_LONG ->
                        goalInputProblem = resources.getString(R.string.goal_input_too_long).also(announce)
                    ProgressFlowException.Reason.COMPLETION_CRITERIA_TOO_LONG ->
                        goalInputProblem = resources.getString(R.string.completion_criteria_too_long).also(announce)
                    // 답 초안은 명령 전에 저장했다. 답 저장만 되돌렸다.
                    ProgressFlowException.Reason.ANSWER_EXCEEDS_REQUEST_LIMIT ->
                        goalInputProblem = resources.getString(R.string.answer_too_long).also(announce)
                    // 보충 입력은 명령 전에 저장했다. 저장한 내용·초안·안내는 그대로이고 다시 제안만 하지 않았다.
                    ProgressFlowException.Reason.SUPPLEMENTAL_REQUEST_TOO_LARGE ->
                        goalInputProblem = resources.getString(R.string.supplemental_request_too_long).also(announce)
                    ProgressFlowException.Reason.SUPPLEMENTAL_CONTEXT_TOO_LARGE ->
                        goalInputProblem = resources.getString(R.string.supplemental_too_long).also(announce)
                    else -> Unit
                }
                // 그 밖에는 이미 바뀐 화면에 대한 늦은 입력이다(연타, 전환 중 사라지는 버튼). 저장은 앞 명령이 마쳤다.
            } catch (_: Exception) {
                // 자동 저장은 첫 실패만 알린다. 명령은 실패 표시를 지우고 시작하므로 매번 알린다.
                if (!storageFailed) announce(resources.getString(R.string.storage_failed))
                storageFailed = true
            }
        }
    }
    val runCommand: (Drafts?, suspend () -> Unit) -> Unit = { drafts, command ->
        // 입력을 마친 화면을 떠나므로 키보드를 닫는다. 남은 키보드가 고정 버튼과 다음 화면을 가리지 않게 한다.
        focusManager.clearFocus()
        storageFailed = false
        goalFieldProblems.clear()
        save { flow.run(drafts, command) }
    }
    // iOS `run(saving:)`와 같다. 누른 순간 화면에 남은 입력을 명령 전에 저장하고, 저장하지 못하면 명령을 실행하지 않는다(#447).
    // 자동 저장이 실패해 저장하지 못한 입력도 목표 이동·완료·답 보내기 앞에서 다시 저장한다. 입력은 [ReportDrafts]로 보고한 것만 읽는다.
    val run: (suspend () -> Unit) -> Unit = { command -> runCommand(screenDrafts.read(), command) }
    val consentGate = ConsentGate(missing = !granted, declined = consentDeclined) { agree, command ->
        if (consent == null || consent.state.value) {
            command()
        } else {
            focusManager.clearFocus()
            consentDeclined = false
            consentRequest = ConsentRequest(agree, command)
        }
    }
    // 카드별로 마지막에 입력한 초안이다. 저장하지 못했으면 완료 전에 다시 저장한다.
    val draftInputs = remember { mutableMapOf<Long, String>() }
    // 입력 초안 자동 저장이다. 키보드를 닫지 않는다. 실패는 첫 번째만 알려 입력마다 같은 안내가 반복되지 않게 한다.
    val saveDraft = { text: String, actionId: Long ->
        draftInputs[actionId] = text
        consentDeclined = false
        scope.launch {
            try {
                flow.updateDraft(text, actionId)
                storageFailed = false
            } catch (error: CancellationException) {
                throw error
            } catch (_: ProgressFlowException) {
                // 사라지는 카드에 늦게 들어온 입력이다. 다른 카드에 저장하지 않는다.
            } catch (_: Exception) {
                if (!storageFailed) announce(resources.getString(R.string.storage_failed))
                storageFailed = true
            }
        }
    }
    // '남기기'는 마지막 자동 저장을 기다린다. 그동안 누른 '완료'가 앞질러 결과를 거부하게 하지 않도록 누른 순서대로 실행한다.
    val cardCommands = remember { Mutex() }
    // iOS `run(saving:)`와 같다. 카드를 바꾸는 명령 전에 저장하지 못한 입력을 먼저 저장하고, 실패하면 명령을 실행하지 않는다.
    // 카드가 바뀐 뒤 도착한 초안 저장은 거부되므로 '완료'·'더 작게'·'되돌리기' 모두 이 경로를 쓴다.
    val saveCardInput: suspend (Long) -> Unit = { actionId ->
        val saved = (flow.state.value.screen as? ProgressScreen.CurrentAction)?.card?.takeIf { it.id == actionId }?.draft
        val input = draftInputs[actionId]
        if (saved != null && input != null && input != saved) flow.updateDraft(input, actionId)
    }
    val cardCommand = { actionId: Long, command: suspend () -> Unit ->
        run {
            cardCommands.withLock {
                saveCardInput(actionId)
                command()
            }
        }
    }
    // 막대의 명령을 한 번이라도 쓰면 `더 작게` 힌트는 다시 보이지 않는다.
    val barCommand = { actionId: Long, command: suspend () -> Unit ->
        cardCommand(actionId) {
            smallerHint?.markSeen()
            command()
        }
    }
    val completeCard = { actionId: Long -> barCommand(actionId) { flow.complete(actionId) } }
    // 답 입력은 높아서 본문에 둔다. 질문이 나타나면 고정을 풀고 질문으로 스크롤한다.
    val asking = (screen as? ProgressScreen.CurrentAction)?.smaller is SmallerStatus.Question
    // 완료 연출 동안에는 다음 화면이 오기 전이라도 막대를 그 자리에 둔다(누를 수 없음).
    // 화면 값이 바뀐 뒤 위 효과가 `completion`을 정하기 전까지는 직전 화면(`shown`)으로 본다. 그 틈에 고정을 풀면
    // 나가는 행동 화면이 본문 명령을 그려 병이 숨고, 완료 연출이 병 없이 시작된다.
    val pinned = (screen is ProgressScreen.CurrentAction || shown is ProgressScreen.CurrentAction || completion != null) &&
        !largeText && !asking
    // 행동을 기다리는 화면은 실행 화면과 같은 병과 바탕을 쓴다. 윤곽 버튼 `취소`는 그러데이션이 어두운 아래쪽에 온다.
    // 큰 글꼴과 낮은 화면(가로)에서는 병이 숨고 `취소`가 위로 올라오므로 단색 밤을 쓴다(iOS `waitsWithJar`와 같음).
    val awaitingAction = screen.isWaitingForSuggestion && (screen is ProgressScreen.AwaitingFirstAction || screen is ProgressScreen.AwaitingNextAction)
    val scroll = rememberScrollState()
    val currentCardId = (screen as? ProgressScreen.CurrentAction)?.card?.id
    // 누른 카드의 ID를 넘겨 그사이 바뀐 카드에는 실행하지 않는다.
    val smaller = { currentCardId?.let { id -> barCommand(id) { flow.makeSmaller(id) } } ?: Unit }
    val undo = { actionId: Long -> cardCommand(actionId) { flow.undoSplit(actionId) } }
    val defer = { actionId: Long -> barCommand(actionId) { flow.deferAction(actionId) } }
    // 현재 행동이 있으면 그 행동이 보류로 가므로 '완료'처럼 그 카드의 초안을 먼저 저장한다.
    val resume = { actionId: Long -> currentCardId?.let { id -> cardCommand(id) { flow.resume(actionId) } } ?: run { flow.resume(actionId) } }
    // 목표를 옮기거나 중단하면 지금 보이는 카드를 떠난다. '완료'처럼 그 카드의 저장하지 못한 초안을 먼저 저장하고, 실패하면 명령을 실행하지 않는다.
    val goalCommand = { command: suspend () -> Unit -> currentCardId?.let { id -> cardCommand(id, command) } ?: run(command) }
    val cancel = { run(flow::cancelSuggestion) }
    // 처음 받은 행동에서 `더 작게`를 누를 수 있는 동안만 힌트를 보인다.
    val firstAction = (screen as? ProgressScreen.CurrentAction)?.takeIf { it.smaller == null && it.card.origin == null } != null &&
        state.goals.all { it.completedActionCount == 0 } && state.goal?.deferredActions.isNullOrEmpty()
    val dismissHint: (() -> Unit)? = smallerHint?.takeIf { firstAction && !it.seen }?.let { it::markSeen }
    // `설명·메모` 시트를 연 행동이다. 다른 행동으로 바뀌면 닫힌다.
    var notesFor by rememberSaveable(currentCardId) { mutableStateOf<Long?>(null) }
    val completed = state.goals.firstOrNull { it.id == state.goal?.id }?.completedActionCount
    var headerHeight by remember { mutableStateOf(0) }
    // 모든 기록을 지우면 올라가 목표 입력란을 새로 만든다. 지운 입력이 화면에 남아 다음 명령에서 다시 저장되지 않게 한다.
    var inputGeneration by rememberSaveable { mutableStateOf(0) }
    Scaffold(
        // 하단 막대가 고정된 실행 화면과 완료 연출, 행동을 기다리는 화면에만 밤 그러데이션을 깐다. 나머지는 단색 밤이다(테마 참고).
        // 답 입력란이나 윤곽 버튼이 본문에 있으면 그러데이션 위에서 테두리의 대비가 3:1보다 낮아 이때도 단색 밤이다.
        Modifier.then(if (pinned || (awaitingAction && !largeText && !compactHeight)) Modifier.background(nightGradient) else Modifier),
        containerColor = Color.Transparent,
        bottomBar = {
            if (pinned) {
                // 본문과 같은 좌우 여백을 쓴다. 가로 화면에서 카메라 구멍이 한쪽에 있어도 막대와 본문의 왼쪽이 맞는다.
                val insets = ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
                Box(Modifier.testTag(PINNED_COMMANDS).windowInsetsPadding(insets).centeredContent()) {
                    val current = (screen as? ProgressScreen.CurrentAction)?.takeIf { completion == null }
                    val id = current?.card?.id
                    CompositionLocalProvider(LocalConsentGate provides consentGate) {
                        ActionBar(
                            current?.smaller,
                            dismissHint.takeIf { current != null },
                            compact = compactHeight,
                            // 시트가 열려 있으면 실패 문구는 시트 안에 있다.
                            storageFailed = storageFailed && id != null && notesFor != id,
                            // 완료·더 작게 연출이 도는 동안 잠시 누를 수 없고 투명도 0.4로 보인다(DESIGN).
                            enabled = id != null && scatter == null,
                            complete = { id?.let { completeCard(it) } },
                            smaller = smaller,
                            cancel = cancel,
                            defer = { id?.let { defer(it) } },
                            openNotes = { id?.let { notesFor = it } },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Announcement(announcement, Modifier.padding(padding))
        // 완료 불티는 글자를 덮지 않게 바탕과 글 사이에 그린다. 불티 층은 터치를 받지 않고 접근성 트리에서 빠진다.
        completion?.takeIf { !it.reduced }?.let { running -> EmberLayer(running) { seconds, origin -> drawCompletion(running, anchors.jar, seconds, origin) } }
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
        // 머리줄 아래 보이는 높이다. 실행 화면의 병은 이 안에서 행동 글과 겹치지 않게 자리를 잡는다.
        val bodyHeight = maxHeight - FireflySpacing.screenX * 2 - FireflySpacing.sectionGap - with(density) { headerHeight.toDp() }
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).centeredContent().padding(FireflySpacing.screenX),
            Arrangement.spacedBy(FireflySpacing.sectionGap),
        ) {
            Box(Modifier.onSizeChanged { headerHeight = it.height }) { Header(state.goal?.statement, completed, { showingGoals = true }) }
            // 상태별 화면을 위쪽에 맞춰 교체한다. 이동 없이 투명도 전환만 쓴다.
            CompositionLocalProvider(LocalScreenDrafts provides screenDrafts, LocalConsentGate provides consentGate) {
                AnimatedContent(
                    completion ?: screen,
                    contentAlignment = Alignment.TopStart,
                    transitionSpec = {
                        // 다음 행동은 글 줄 수가 달라 완료 화면의 문구나 병과 겹칠 수 있다. 완료 화면이 먼저 사라진 뒤 나온다.
                        if (initialState is Completion) {
                            val half = Motion.NEXT_CARD_MILLIS / 2
                            fadeIn(tween(half, delayMillis = half)) togetherWith fadeOut(tween(half))
                        } else {
                            fadeIn(tween(Motion.NEXT_CARD_MILLIS)) togetherWith fadeOut(tween(Motion.NEXT_CARD_MILLIS))
                        }
                    },
                    label = "screen",
                    contentKey = { if (it is Completion) "completion-${it.actionId}" else (it as ProgressScreen).key },
                ) { shownTarget ->
                    if (shownTarget is Completion) {
                        CompletionStage(shownTarget, arrived, bodyHeight, shownTarget.reduced, anchors)
                        return@AnimatedContent
                    }
                    when (val target = shownTarget as ProgressScreen) {
                        ProgressScreen.GoalInput -> key(inputGeneration) {
                            GoalInputContent(state.goalInput, goalFieldProblems, { input -> save { flow.updateGoalInput(input) } }) { input ->
                                // 누른 순간의 입력을 저장하고 검사하는 일을 한 명령으로 한다. 사이에 다른 입력이 끼어들지 않는다.
                                run { flow.prepareGoal(input) }
                            }
                        }
                        is ProgressScreen.PreparingGoal -> PreparingGoalContent(target, state.goal, state.suggestionInput, flow, run, save, reduced())
                        is ProgressScreen.AwaitingFirstAction -> AwaitingActionContent(R.string.first_action_title, target.problem, completed ?: 0, bodyHeight, reduced(), anchors, state.goal?.id, flow, run)
                        is ProgressScreen.CurrentAction -> ActionContent(
                            target.card,
                            smallerStatus = target.smaller,
                            dismissHint = dismissHint,
                            commandsInBody = !pinned,
                            availableHeight = bodyHeight,
                            commandsEnabled = scatter == null,
                            completed = completed ?: 0,
                            reduceMotion = reduced(),
                            undone = undoneActionId == target.card.id,
                            notesOpen = notesFor == target.card.id,
                            setNotesOpen = { open -> notesFor = target.card.id.takeIf { open } },
                            suggestionInput = state.suggestionInput,
                            smaller = smaller,
                            cancel = cancel,
                            undo = { undo(target.card.id) },
                            defer = { defer(target.card.id) },
                            save = save,
                            storageFailed = storageFailed,
                            flow = flow,
                            run = run,
                            saveDraft = saveDraft,
                            cardCommands = cardCommands,
                            draftInputs = draftInputs,
                            anchors = anchors,
                            jarRises = anchors.waitedGoal != state.goal?.id,
                        ) { completeCard(target.card.id) }
                        is ProgressScreen.AwaitingNextAction -> AwaitingActionContent(R.string.next_action_title, target.problem, completed ?: 0, bodyHeight, reduced(), anchors, state.goal?.id, flow, run)
                        is ProgressScreen.OnHold -> OnHoldContent(target, reduced(), flow, run, resume)
                        is ProgressScreen.InsufficientInfo -> InsufficientInfoContent(
                            target, state, flow, run, announce,
                            clearProblem = {
                                goalInputProblem = null
                                consentDeclined = false
                            },
                        ) { showingGoals = true }
                        is ProgressScreen.ActionQuestion -> ActionQuestionContent(target, state.suggestionInput, flow, run, save) { showingGoals = true }
                        is ProgressScreen.StoppedGoal -> StoppedGoalContent(target.card)
                    }
                }
            }
            if (storageFailed && !pinned && (currentCardId == null || notesFor != currentCardId)) StorageFailure()
            goalInputProblem?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        }
        }
        // 더 작게 불티는 화면 위에 겹친다.
        scatter?.let { running -> EmberLayer(running) { seconds, origin -> drawScatter(running, seconds, origin) } }
    }
    val consentState = consentModel?.state?.collectAsState()?.value ?: ConsentState()
    val deleting = consentState.deleting
    val withdrawalFailed = consentState.withdrawalFailed
    // 목록을 닫으면 철회 실패 표시도 지운다. 철회가 끝나기 전에 목록을 닫아 실패가 닫힌 뒤에 기록돼도 지운다.
    LaunchedEffect(showingGoals, withdrawalFailed) { if (!showingGoals) consentModel?.clearWithdrawalFailure() }
    // 삭제 결과 문구는 시트에서 본다. 시트를 닫으면 지운다.
    LaunchedEffect(showingGoals, deleting) { if (!showingGoals && !deleting) consentModel?.clearResult() }
    // 철회하는 동안 화면이 다시 만들어져 실패가 새 화면에서 드러났다면 여기서 알린다. 같은 화면에서 실패했다면 저장 실패를 이미 알렸다.
    LaunchedEffect(withdrawalFailed) {
        if (withdrawalFailed && !storageFailed) announce(resources.getString(R.string.storage_failed))
    }
    // 시트는 별도 창이라 안에서 읽은 처리기는 이 화면의 것과 다를 수 있다. 여기서 읽어 넘긴다.
    val uriHandler = LocalUriHandler.current
    if (showingGoals) {
        GoalSheet(
            state,
            screen,
            storageFailed || withdrawalFailed,
            opensFully = compactHeight || largeText,
            flow,
            goalCommand,
            run,
            // 재개는 현재 행동이나 보류 중 화면에서만 한다(iOS `canResumeFromGoal`).
            resume = { actionId -> showingGoals = false; resume(actionId) },
            onDismiss = { showingGoals = false },
            select = { id -> goalCommand { flow.selectGoal(id); showingGoals = false } },
            startNew = { goalCommand { flow.startNewGoal(); showingGoals = false } },
            deleting = deleting,
            // 동의를 묻지 않으면 하위 화면 없이 처리방침 링크만 둔다.
            policyLink = { if (consent == null && privacyPolicyUrl != null) PrivacyPolicyLink(privacyPolicyUrl, uriHandler) },
            aiInfo = if (consent == null || consentModel == null) null else ({ openLicenses ->
                AIInfoSection(
                    openLicenses = openLicenses,
                    granted = granted,
                    hasLocalData = state.goals.isNotEmpty() || state.goalInput != GoalInput(),
                    privacyPolicyUrl = privacyPolicyUrl,
                    uriHandler = uriHandler,
                    // 철회해도 시트와 화면의 입력은 그대로다. 동의를 저장하지 못하면 동의를 그대로 두고 저장 실패를 알린다.
                    // 철회 중이라는 표시와 실패는 consentModel이 갖는다. 화면이 다시 만들어져도 버튼이 다시 눌리지 않고 실패가 사라지지 않는다.
                    withdraw = {
                        runCommand(null) {
                            if (consentModel.beginWithdrawal()) {
                                var failed = true
                                try {
                                    check(consent.withdraw()) { "동의 철회를 저장하지 못했다" }
                                    failed = false
                                } finally {
                                    consentModel.endWithdrawal(failed)
                                }
                            }
                        }
                    },
                    deleteLocalData = {
                        flow.deleteAllGoals(confirmed = true)
                        draftInputs.clear()
                        inputGeneration += 1
                        smallerHint?.reset()
                        storageFailed = false
                        goalInputProblem = null
                        goalFieldProblems.clear()
                        consentDeclined = false
                    },
                    model = consentModel,
                    account = account,
                )
            }),
        )
    }
    consentRequest?.let { request ->
        AIConsentSheet(
            request,
            largeText = largeText,
            compactHeight = compactHeight,
            privacyPolicyUrl = privacyPolicyUrl,
            uriHandler = uriHandler,
            agree = {
                // 연타해도 누른 명령은 한 번만 실행한다.
                if (consent != null && consentRequest === request) {
                    if (consent.grant()) {
                        consentRequest = null
                        request.command()
                    } else {
                        request.storageFailures += 1
                    }
                }
            },
            decline = {
                if (consentRequest === request) {
                    consentRequest = null
                    consentDeclined = true
                    announce(resources.getString(R.string.ai_consent_declined))
                }
            },
        )
    }
}

/**
 * `목표` 시트다. 목표 목록과 선택한 목표 보기를 하나로 합쳤다. 머리줄은 `닫기`, `목표`, `새 목표`다.
 * 그 아래로 선택한 목표(문구 보기·수정, 완료 수, 완료 조건, `중단`·`삭제`), `나중에 할 행동`과 `다시 시작`, `다른 목표`, `AI와 내 정보`가 온다.
 * `AI와 내 정보`는 시트 안의 하위 화면([aiInfo])을 열고, 거기서 `오픈소스 라이선스`를 연다. 하위 화면이 없으면 [policyLink]만 보인다. 뒤로 가기는 한 화면씩 목록으로 돌아온다.
 * 모든 기록과 계정을 지우는 동안([deleting])에는 결과를 볼 때까지 돌아가거나 시트를 닫지 않는다.
 * 낮은 창과 큰 글꼴([opensFully])에서는 반만 펼치면 `중단`·`삭제`가 화면 밖에 있거나 잘려 처음부터 끝까지 펼친다.
 * 삭제는 확인 대화상자를 거친다. 시스템 뒤로 가기는 대화상자를 먼저, 그다음 시트를 닫고 진행 상태를 바꾸지 않는다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GoalSheet(
    state: ProgressState,
    screen: ProgressScreen,
    storageFailed: Boolean,
    opensFully: Boolean,
    flow: ProgressFlow,
    goalCommand: (suspend () -> Unit) -> Unit,
    run: (suspend () -> Unit) -> Unit,
    resume: (Long) -> Unit,
    onDismiss: () -> Unit,
    select: (Long) -> Unit,
    startNew: () -> Unit,
    deleting: Boolean,
    policyLink: @Composable () -> Unit,
    aiInfo: (@Composable (openLicenses: () -> Unit) -> Unit)?,
) {
    val goal = state.goal
    // 보여 주는 목표가 바뀌면 문구 수정·삭제 확인 상태는 처음으로 돌아간다. 이전 목표의 확인이 다른 목표에 남지 않는다.
    var editing by rememberSaveable(goal?.id) { mutableStateOf(false) }
    var confirmingDeletion by rememberSaveable(goal?.id) { mutableStateOf(false) }
    var openedInfo by rememberSaveable { mutableStateOf(false) }
    var openedLicenses by rememberSaveable { mutableStateOf(false) }
    val subscreen = when {
        !openedInfo || aiInfo == null -> null
        openedLicenses -> R.string.open_source_licenses
        else -> R.string.ai_info_heading
    }
    val back: () -> Unit = {
        if (openedLicenses) {
            openedLicenses = false
        } else {
            openedInfo = false
        }
    }
    // 창 높이나 글꼴 배율이 기준을 넘나들면 상태를 새로 만든다. 반만 펼친 상태를 그 값이 없는 시트에 되살리지 않는다.
    val sheet = key(opensFully) {
        rememberBottomSheetState(
            SheetValue.Hidden,
            if (opensFully) setOf(SheetValue.Hidden, SheetValue.Expanded) else setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded),
        )
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        sheetGesturesEnabled = !deleting,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !deleting, shouldDismissOnClickOutside = !deleting),
    ) {
        // 시트의 뒤로 가기보다 늦게 등록돼 먼저 받는다.
        BackHandler(subscreen != null && !deleting, back)
        GoalSheetBar(subscreen, enabled = !deleting, back = back, close = onDismiss, startNew = startNew)
        // 목록과 하위 화면은 스크롤 위치를 따로 둔다.
        key(subscreen) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(start = FireflySpacing.screenX, end = FireflySpacing.screenX, bottom = FireflySpacing.sectionGap),
                Arrangement.spacedBy(FireflySpacing.contentGap),
            ) {
                if (subscreen == R.string.open_source_licenses) {
                    OpenSourceNoticesSection()
                } else if (subscreen != null && aiInfo != null) {
                    aiInfo { openedLicenses = true }
                } else {
                    if (goal != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.compact)) {
                            if (editing) {
                                val statement = rememberTextFieldState(goal.statement)
                                LabeledField(stringResource(R.string.goal_statement_label), statement, placeholder = stringResource(R.string.goal_statement_example))
                                CommandButton(R.string.save_statement, enabled = statement.text.isNotBlank(), prominent = false) {
                                    val text = statement.text.toString()
                                    run {
                                        flow.editGoalStatement(text, goal.id)
                                        editing = false
                                    }
                                }
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(goal.statement, Modifier.weight(1f).semantics { heading() }, style = FireflyType.sheetTitle)
                                    EdgeIconButton(R.drawable.ic_pencil, R.string.edit_statement, 20.sp, blank = 4, atEnd = true) { editing = true }
                                }
                            }
                            state.goals.firstOrNull { it.id == goal.id }?.let { CompletedCount(it) }
                            goal.completionCriteria?.let { MetaRow(stringResource(R.string.done_when_label), it) { DecorativeIcon(R.drawable.ic_flag) } }
                        }
                        val delete = @Composable { DestructiveButton(R.string.delete, label = stringResource(R.string.delete_goal)) { confirmingDeletion = true } }
                        if (screen is ProgressScreen.StoppedGoal) {
                            delete()
                        } else {
                            TwoColumns({
                                CommandButton(R.string.stop_goal, prominent = false, label = stringResource(R.string.stop_goal_label)) {
                                    goalCommand {
                                        flow.stopGoal(goal.id)
                                        onDismiss()
                                    }
                                }
                            }, delete)
                        }
                        if (goal.deferredActions.isNotEmpty() && (screen is ProgressScreen.CurrentAction || screen is ProgressScreen.OnHold)) {
                            SectionLabel(R.string.deferred_actions)
                            for (action in goal.deferredActions) DeferredAction(action) { resume(action.id) }
                        }
                    }
                    if (state.goals.isEmpty()) Text(stringResource(R.string.no_saved_goals), style = MaterialTheme.typography.bodyLarge)
                    val others = state.goals.filter { it.id != goal?.id }
                    if (others.isNotEmpty()) {
                        SectionLabel(R.string.other_goals)
                        for (summary in others) GoalRow(summary) { select(summary.id) }
                    }
                    policyLink()
                    if (aiInfo != null) {
                        HorizontalDivider(color = FireflyColors.line)
                        SheetRow(stringResource(R.string.ai_info_heading), stringResource(R.string.ai_info_summary)) { openedInfo = true }
                    }
                }
                if (storageFailed) StorageFailure()
            }
        }
        if (confirmingDeletion && goal != null) {
            AlertDialog(
                onDismissRequest = { confirmingDeletion = false },
                title = { Text(stringResource(R.string.delete_goal_title)) },
                // 큰 글꼴이나 긴 문구에서 메시지가 잘리지 않게 스크롤한다.
                text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(stringResource(R.string.delete_goal_message, goal.statement)) } },
                confirmButton = {
                    TextButton(
                        {
                            confirmingDeletion = false
                            run {
                                flow.deleteGoal(goal.id, confirmed = true)
                                onDismiss()
                            }
                        },
                        Modifier.heightIn(min = FireflySpacing.touchMin),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.delete)) }
                },
                dismissButton = { TextButton({ confirmingDeletion = false }, Modifier.heightIn(min = FireflySpacing.touchMin)) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

/**
 * `목표` 시트의 머리줄이다. 스크롤해도 남는다. 목록에서는 `닫기`·`목표`·`새 목표`, 하위 화면([subscreen])에서는 뒤로 가기·하위 화면의 제목이다.
 * 화면을 오가면 누른 버튼이 사라지므로 초점을 제목으로 옮긴다.
 */
@Composable
private fun GoalSheetBar(@StringRes subscreen: Int?, enabled: Boolean, back: () -> Unit, close: () -> Unit, startNew: () -> Unit) {
    val focus = remember { FocusRequester() }
    var shown by remember { mutableStateOf(subscreen) }
    LaunchedEffect(subscreen) {
        if (shown != subscreen) {
            withFrameNanos {}
            focus.requestFocus()
        }
        shown = subscreen
    }
    Row(
        Modifier.padding(start = FireflySpacing.screenX, end = FireflySpacing.screenX, bottom = FireflySpacing.compact),
        Arrangement.spacedBy(FireflySpacing.compact),
        Alignment.CenterVertically,
    ) {
        if (subscreen != null) {
            EdgeIconButton(R.drawable.ic_back, R.string.back, 24.sp, blank = 8, enabled, onClick = back)
        } else {
            EdgeTextButton(R.string.close, enabled, FireflyColors.ink, onClick = close)
        }
        Heading(
            subscreen ?: R.string.goal_heading,
            MaterialTheme.typography.titleMedium.copy(textAlign = TextAlign.Center),
            Modifier.weight(1f).focusRequester(focus).focusable(),
        )
        // 하위 화면에는 오른쪽 버튼이 없다. 제목이 가운데에 오게 왼쪽 버튼만큼 비운다.
        if (subscreen != null) Spacer(Modifier.width(FireflySpacing.touchMin)) else EdgeTextButton(R.string.new_goal, enabled, atEnd = true, onClick = startNew)
    }
}

/** 글자를 화면의 앞쪽(기본)이나 끝쪽([atEnd]) 가장자리에 맞추는 글자 버튼이다. 짧은 글자도 버튼 최소 너비의 가운데로 밀리지 않는다. */
@Composable
internal fun EdgeTextButton(@StringRes title: Int, enabled: Boolean = true, color: Color = FireflyColors.firefly, atEnd: Boolean = false, onClick: () -> Unit) {
    TextButton(
        onClick,
        Modifier.heightIn(min = FireflySpacing.touchMin),
        enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = color),
        contentPadding = PaddingValues(0.dp),
    ) { Text(stringResource(title), Modifier.widthIn(min = ButtonDefaults.MinWidth), textAlign = if (atEnd) TextAlign.End else TextAlign.Start) }
}

/**
 * 아이콘만 있는 버튼이다. 누르는 영역은 48dp 그대로 두고 보이는 선을 앞쪽(기본)이나 끝쪽([atEnd]) 가장자리에 맞춘다.
 * [blank]는 24칸 그림에서 그 가장자리와 선 사이의 빈칸 수다. 그만큼 더 옮겨야 선이 여백에 닿는다.
 */
@Composable
private fun EdgeIconButton(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    size: TextUnit,
    blank: Int,
    enabled: Boolean = true,
    atEnd: Boolean = false,
    onClick: () -> Unit,
) {
    val side = scaledIcon(size)
    val shift = side * (blank / 24f)
    TextButton(
        onClick,
        Modifier.size(FireflySpacing.touchMin),
        enabled,
        // 기본 모양은 원이라 가장자리에 붙인 선이 잘린다.
        shape = FireflyShapes.button,
        colors = ButtonDefaults.textButtonColors(contentColor = FireflyColors.ink),
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(Modifier.fillMaxWidth(), if (atEnd) Alignment.CenterEnd else Alignment.CenterStart) {
            Icon(painterResource(icon), stringResource(label), Modifier.offset(x = if (atEnd) shift else -shift).size(side))
        }
    }
}

@Composable
private fun SectionLabel(@StringRes title: Int) {
    Text(stringResource(title), Modifier.semantics { heading() }, style = FireflyType.fieldLabel, color = FireflyColors.inkSecondary)
}

/** 선택한 목표의 완료 수다. 빛 점은 다섯 개까지만 그리는 장식이고, 수는 `완료한 행동 N개`로 읽힌다. */
@Composable
private fun CompletedCount(goal: GoalSummary) {
    val count = goal.completedActionCount
    val label = stringResource(R.string.completed_actions, count)
    val description = if (goal.isStopped) "${stringResource(R.string.goal_status_stopped)}, $label" else label
    Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.compact), verticalAlignment = Alignment.CenterVertically) {
        val dots = minOf(count, 5)
        if (dots > 0) {
            Canvas(Modifier.size(width = 14.dp * dots, height = 14.dp).clearAndSetSemantics {}) {
                repeat(dots) { index ->
                    val center = Offset(size.height * (index + .5f), size.height / 2)
                    fireflyGlow(center, size.height / 2, .35)
                    fireflyDot(center, 1.8f * density, FireflyColors.fireflyCore, .8)
                }
            }
        }
        Text(
            stringResource(if (goal.isStopped) R.string.stopped_completed_count else R.string.completed_count, count),
            Modifier.semantics { contentDescription = description },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** 다른 목표 하나다. 문구·중단 여부·완료한 행동 수가 한 번에 읽힌다. 중단한 목표는 흐리게 보인다. */
@Composable
private fun GoalRow(goal: GoalSummary, onClick: () -> Unit) {
    val description = listOfNotNull(
        goal.statement,
        if (goal.isStopped) stringResource(R.string.goal_status_stopped) else null,
        stringResource(R.string.completed_actions, goal.completedActionCount),
    ).joinToString(", ")
    SheetRow(
        goal.statement,
        stringResource(if (goal.isStopped) R.string.stopped_completed_count else R.string.completed_count, goal.completedActionCount),
        Modifier.semantics { contentDescription = description },
        titleColor = if (goal.isStopped) FireflyColors.inkSecondary else FireflyColors.ink,
        onClick = onClick,
    )
}

/** 누르면 다른 곳으로 가는 시트의 한 줄이다. 글로만 보인다. 카드나 테두리를 두지 않는다. */
@Composable
private fun SheetRow(title: String, detail: String, modifier: Modifier = Modifier, titleColor: Color = FireflyColors.ink, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = FireflySpacing.touchMin).clickable(role = Role.Button, onClick = onClick).then(modifier),
        Arrangement.spacedBy(FireflySpacing.compact),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = titleColor)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = FireflyColors.inkSecondary)
        }
        DecorativeIcon(R.drawable.ic_chevron)
    }
}

internal const val PINNED_COMMANDS = "pinnedCommands"
internal const val ANNOUNCEMENT = "announcement"
internal const val WAITING_FIREFLY = "waitingFirefly"

/** 행동을 기다리는 화면의 병이다. 화면이 바뀌는 동안 실행 화면의 병과 함께 있을 수 있어 이름을 나눈다. */
internal const val WAITING_JAR = "waitingJar"

/**
 * [reserve]와 [content] 중 큰 높이를 차지한다. [reserve]는 투명하고 의미 트리에서 지워 보이지도 읽히지도 않는다.
 * [reserve]의 버튼은 꺼서 초점과 입력을 받지 않게 한다. iOS는 숨긴 뷰를 겹쳐 같은 효과를 얻는다(`hidden()`).
 */
@Composable
internal fun ReservingHeight(reserve: @Composable () -> Unit, content: @Composable () -> Unit) {
    Box {
        Box(Modifier.alpha(0f).clearAndSetSemantics {}) { reserve() }
        content()
    }
}

/**
 * 더 작게 상태다. 기다리면 진행 표시와 '취소'를, 문제가 있으면 짧은 이유와 다시 시도인 '더 작게'를 보여준다.
 * 질문은 [QuestionAnswer]가 그린다.
 */
@Composable
internal fun SmallerSection(
    status: SmallerStatus?,
    smaller: () -> Unit,
    cancel: () -> Unit,
    paused: Boolean = false,
    minHeight: Dp = FireflySpacing.touchMin,
) {
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.commandGap)) {
        when (status) {
            null -> SuggestionButton(R.string.smaller, prominent = false, minHeight = minHeight, paused = paused, onClick = smaller)
            SmallerStatus.Waiting -> {
                val message = stringResource(R.string.preparing_smaller)
                Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(FireflySpacing.commandGap), Alignment.CenterVertically) {
                    InlineProgress()
                    Text(message, style = MaterialTheme.typography.bodyLarge)
                }
                CommandButton(R.string.cancel, prominent = false, minHeight = minHeight, paused = paused, onClick = cancel)
            }
            is SmallerStatus.Question -> Unit
            is SmallerStatus.Problem -> {
                Text(problemDetail(LocalResources.current, status.problem, LocalConsentGate.current.missing), style = MaterialTheme.typography.bodyLarge)
                SuggestionButton(R.string.smaller, prominent = false, minHeight = minHeight, paused = paused, onClick = smaller)
            }
        }
    }
}

/**
 * 정보 부족 안내다. 실패나 목표 중단이 아니라 정상으로 끝난 요청의 결과다. 나타나면 초점이 제목으로 옮겨져 제목·이유·'돌아가기'가 차례로 읽힌다.
 * '돌아가기'는 더 작게 요청이면 현재 행동으로, 그 밖에는 목표 목록으로 간다. 안내는 보존한다.
 *
 * 사용자는 이 목표에 보탤 내용을 쓰고 '저장'으로 확인한다(#357). 저장만으로는 AI에 보내지 않는다.
 * 저장하면 '저장' 자리에 '저장됨'과 '이 정보로 다시 제안'이 온다. 이 버튼은 확인해 저장한 내용만 보내 원래 요청 종류를 한 번 이어간다.
 * 다시 고치면 '저장'으로 돌아온다. 편집 중인 초안은 보내지 않는다. 결과 문구는 회전해도 남는다.
 */
@Composable
private fun InsufficientInfoContent(
    screen: ProgressScreen.InsufficientInfo,
    state: ProgressState,
    flow: ProgressFlow,
    run: (suspend () -> Unit) -> Unit,
    announce: (String) -> Unit,
    clearProblem: () -> Unit,
    openGoals: () -> Unit,
) {
    val notice = screen.notice
    val toAction = notice.requestKind == SuggestionKind.SMALLER
    val goalId = state.goal?.id
    val supplemental = state.supplemental
    val resources = LocalResources.current
    val focus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    val confirmed = supplemental?.confirmedText.orEmpty()
    val stored = supplemental?.draftText ?: confirmed
    // 목표가 바뀌면 입력 상태도 새로 만든다. 전환 중 사라지는 화면이 다른 목표의 글자를 이 목표의 초안으로 저장하지 않게 한다.
    val text = key(goalId) { rememberTextFieldState(stored) }
    // 방금 '저장'을 눌러 나타난 '저장됨'이면 초점을 그리로 옮긴다. 저장해 둔 안내를 다시 연 것은 옮기지 않는다.
    var justSaved by remember(goalId) { mutableStateOf(false) }
    // 0은 결과 문구가 없다는 뜻이다. 같은 문구가 이어져도 초점을 다시 옮기도록 번호를 함께 올린다.
    var feedback by rememberSaveable(goalId) { mutableStateOf(0) }
    var feedbackSerial by rememberSaveable(goalId) { mutableStateOf(0) }
    val feedbackFocus = remember { FocusRequester() }
    val showFeedback: (Int, Boolean) -> Unit = { message, focused ->
        val changed = feedback != message
        feedback = message
        // 입력 중의 알림은 초점을 옮기지 않고 안내만 한다. 같은 문구는 다시 안내하지 않는다.
        if (focused) {
            feedbackSerial += 1
        } else if (message != 0 && changed) {
            announce(resources.getString(message))
        }
    }
    LaunchedEffect(feedbackSerial) {
        if (feedbackSerial > 0 && feedback != 0) {
            withFrameNanos {}
            feedbackFocus.requestFocus()
        }
    }
    // 아직 저장하지 못한 보충 입력은 목표를 옮기기 전에도 저장한다. 고치지 않은 확인값을 초안으로 다시 저장하지 않는다.
    ReportDrafts { it.copy(supplementalText = text.text.toString().takeIf { input -> input != stored }, supplementalGoalId = goalId) }
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        Text(
            stringResource(R.string.insufficient_info_title),
            Modifier.focusRequester(focus).focusable().semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        // 쓰던 초안이 있으면 이어 쓰도록 입력란으로, 없으면 제목으로 초점을 옮긴다.
        LaunchedEffect(notice.requestId) {
            withFrameNanos {}
            (if (supplemental?.draftText == null) focus else fieldFocus).requestFocus()
        }
        Text(notice.reason, style = MaterialTheme.typography.bodyLarge)
        if (screen.isPrevious && supplemental?.hasChangesSinceNotice != true) Text(stringResource(R.string.insufficient_info_previous), style = MaterialTheme.typography.bodyLarge)
        if (goalId != null) {
            val saved = state.canRequestWithNewInformation && text.text.toString() == confirmed
            SupplementalEditor(
                goalId,
                text,
                saved = stored,
                confirmed = confirmed,
                focus = fieldFocus,
                flow = flow,
                onFeedback = showFeedback,
                onConfirm = clearProblem,
                onSaved = {
                    showFeedback(0, false)
                    // 비운 내용이나 이미 보낸 내용을 저장하면 다시 제안할 것이 없다. 저장했다는 것만 알린다.
                    if (flow.state.value.canRequestWithNewInformation) justSaved = true else announce(resources.getString(R.string.supplemental_saved))
                },
                whenSaved = if (!saved) null else ({
                    SavedNotSent(takeFocus = justSaved) { justSaved = false }
                    SuggestionButton(R.string.supplemental_request, clickLabel = stringResource(R.string.supplemental_request_hint)) {
                        showFeedback(0, false)
                        run { flow.retrySuggestion(expectedGoalId = goalId, expectedNoticeId = notice.requestId) }
                    }
                }),
            )
        }
        if (feedback != 0) Text(stringResource(feedback), Modifier.focusRequester(feedbackFocus).focusable(), style = MaterialTheme.typography.bodyLarge)
        CommandButton(
            R.string.go_back,
            prominent = false,
            clickLabel = stringResource(if (toAction) R.string.go_back_to_action_hint else R.string.go_back_to_goals_hint),
        ) {
            if (toAction) run { flow.dismissInformationNotice() } else openGoals()
        }
        ReportSuggestion(ReportableSuggestion.Kind.NOTICE, notice.reason)
    }
}

/** 확인해 저장했지만 아직 AI에 보내지 않았다는 표시다. 저장과 보내기가 다른 단계임을 알린다. */
@Composable
private fun SavedNotSent(takeFocus: Boolean, onFocused: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(takeFocus) {
        if (!takeFocus) return@LaunchedEffect
        withFrameNanos {}
        focus.requestFocus()
        onFocused()
    }
    Row(
        Modifier.focusRequester(focus).focusable().semantics(mergeDescendants = true) {},
        Arrangement.spacedBy(FireflySpacing.compact),
        Alignment.CenterVertically,
    ) {
        DecorativeIcon(R.drawable.ic_check, tint = FireflyColors.firefly)
        Text(stringResource(R.string.supplemental_saved), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.supplemental_not_sent), style = MaterialTheme.typography.bodyMedium, color = FireflyColors.inkSecondary)
    }
}

/** 확정한 목표의 행동 요청이 돌려준 미답 질문이다. 질문이 화면 제목이다. 질문에 답하면 원래 요청 종류로 한 번 이어간다. */
@Composable
private fun ActionQuestionContent(
    screen: ProgressScreen.ActionQuestion,
    input: SuggestionInput?,
    flow: ProgressFlow,
    run: (suspend () -> Unit) -> Unit,
    save: (suspend () -> Unit) -> Unit,
    openGoals: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        QuestionAnswer(screen.question, R.string.goal_question_prompt, R.string.goal_question_answer_example, input, flow, run, save, isTitle = true)
        CommandButton(R.string.go_back, prominent = false, clickLabel = stringResource(R.string.go_back_to_goals_answer_hint), onClick = openGoals)
        ReportSuggestion(ReportableSuggestion.Kind.QUESTION, screen.question)
    }
}

/**
 * 행동 요청의 확인 질문 하나다. 나타나면 초점을 질문으로 옮긴다. 더 작게의 답은 막힘 원인으로 저장된다. [isTitle]이면 질문이 화면 제목이다.
 * 질문이 입력란의 이름을 대신하므로 이름([prompt])은 읽히기만 한다.
 */
@Composable
internal fun QuestionAnswer(
    question: String,
    @StringRes prompt: Int,
    @StringRes example: Int,
    input: SuggestionInput?,
    flow: ProgressFlow,
    run: (suspend () -> Unit) -> Unit,
    save: (suspend () -> Unit) -> Unit,
    isTitle: Boolean = false,
) {
    val focus = remember { FocusRequester() }
    val visible = remember { BringIntoViewRequester() }
    Column(Modifier.bringIntoViewRequester(visible), Arrangement.spacedBy(FireflySpacing.commandGap)) {
        Text(
            question,
            Modifier.focusRequester(focus).focusable().semantics { heading() },
            style = if (isTitle) MaterialTheme.typography.titleLarge else FireflyType.question,
        )
        LaunchedEffect(question) {
            // 고정 막대가 본문으로 옮겨져 배치된 다음에 스크롤한다. 질문과 답 입력란이 함께 보이게 한다.
            // 스크롤은 Compose의 애니메이터 배율(MotionDurationScale)을 따라 배율 0이면 바로 끝난다.
            withFrameNanos {}
            visible.bringIntoView()
            focus.requestFocus()
        }
        key(input?.requestId) {
            val answer = rememberTextFieldState(input?.text.orEmpty())
            // 이전 요청의 초안은 받지 않는다. 진행 흐름도 요청 ID로 늦은 입력을 거부한다.
            AutosaveChanges(input?.text.orEmpty(), { answer.text.toString() }) { text ->
                input?.let { save { flow.updateSuggestionInput(text, it.requestId) } }
            }
            // 이동·답 보내기 전에 이 답을 저장하도록 보고한다. 질문의 요청 ID를 함께 보고해 다른 질문의 답으로 저장하지 않는다.
            if (input != null) ReportDrafts { it.copy(answer = answer.text.toString(), requestId = input.requestId) }
            LabeledField(stringResource(prompt), answer, placeholder = stringResource(example), labelShown = false)
            SuggestionButton(R.string.answer, enabled = answer.text.isNotBlank()) {
                val text = answer.text.toString()
                // 누른 순간 보던 질문의 요청 ID를 넘긴다. 그사이 다음 질문이 적용됐으면 이 답은 저장하지 않는다(#424).
                val requestId = input?.requestId
                run { flow.answerQuestion(text, requestId) }
            }
        }
    }
}

/** 폭을 모두 차지하고, 그 안의 내용은 [FireflySpacing.contentMaxWidth]까지만 넓혀 가운데에 둔다. 좁은 창에서는 아무것도 바꾸지 않는다. */
private fun Modifier.centeredContent() =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = FireflySpacing.contentMaxWidth).fillMaxWidth()

private val ProgressScreen.key: String
    get() = when (this) {
        ProgressScreen.GoalInput -> "goalInput"
        is ProgressScreen.PreparingGoal -> "preparingGoal"
        is ProgressScreen.AwaitingFirstAction -> "awaitingFirstAction-$problem"
        is ProgressScreen.CurrentAction -> "currentAction-${card.id}"
        is ProgressScreen.AwaitingNextAction -> "awaitingNextAction-$problem"
        is ProgressScreen.OnHold -> "onHold-$status"
        is ProgressScreen.InsufficientInfo -> "insufficientInfo-${notice.requestId}"
        is ProgressScreen.ActionQuestion -> "actionQuestion-$question"
        is ProgressScreen.StoppedGoal -> "stoppedGoal"
    }

/**
 * 머리줄이다. 왼쪽에 선택한 목표의 문구(없으면 `목표`)와 시트가 열린다는 뜻의 아래 화살표, 오른쪽에 그 목표의 `N개 완료`가 있다.
 * 버튼은 늘 `목표`로 읽히고 목표 문구는 그 값으로 읽힌다. `N개 완료`는 목표 완료로 읽히지 않도록 `완료한 행동 N개`로 읽힌다.
 * 목표 문구는 한 줄만 보이고, 길면 `N개 완료`를 밀지 않고 줄어들어 끝을 `…`로 자른다.
 * 줄어든 문구가 [HEADER_GOAL_MIN]만큼도 들어가지 않으면 세로로 쌓는다. 글꼴 배율만으로 정하지 않고 실제 너비를 잰다.
 */
@Composable
private fun Header(goal: String?, completed: Int?, onShowGoals: () -> Unit) {
    val gap = with(LocalDensity.current) { FireflySpacing.compact.roundToPx() }
    val heading = stringResource(R.string.goal_heading)
    Layout(
        content = {
            TextButton(
                onShowGoals,
                Modifier.heightIn(min = FireflySpacing.touchMin).then(if (goal != null) Modifier.semantics { stateDescription = goal } else Modifier),
                colors = ButtonDefaults.textButtonColors(contentColor = FireflyColors.ink),
                contentPadding = PaddingValues(0.dp),
            ) {
                Row(Modifier.widthIn(min = ButtonDefaults.MinWidth), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Text(
                        goal ?: heading,
                        Modifier.weight(1f, fill = false)
                            .then(if (goal != null) Modifier.clearAndSetSemantics { text = AnnotatedString(heading) } else Modifier),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    DecorativeIcon(R.drawable.ic_chevron_down, size = 14.sp)
                }
            }
            if (completed != null) {
                val label = stringResource(R.string.completed_actions, completed)
                Text(
                    stringResource(R.string.completed_count, completed),
                    Modifier.semantics { contentDescription = label },
                    style = MaterialTheme.typography.bodyMedium,
                    color = FireflyColors.inkSecondary,
                )
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val button = measurables.first()
        val count = measurables.drop(1).firstOrNull()?.measure(loose)
        val rest = if (count == null) width else width - count.width - gap
        val inRow = rest >= minOf(button.maxIntrinsicWidth(Constraints.Infinity), HEADER_GOAL_MIN.roundToPx())
        val placeables = listOfNotNull(button.measure(if (inRow) loose.copy(maxWidth = rest) else loose), count)
        if (inRow) {
            // 버튼은 앞에, 완료 수는 끝에 붙인다.
            val height = placeables.maxOf { it.height }
            layout(width, height) {
                placeables.first().placeRelative(0, (height - placeables.first().height) / 2)
                placeables.drop(1).firstOrNull()?.let { it.placeRelative(width - it.width, (height - it.height) / 2) }
            }
        } else {
            val height = placeables.sumOf { it.height } + gap * (placeables.size - 1)
            layout(width, height) {
                var top = 0
                for (placeable in placeables) {
                    placeable.placeRelative(0, top)
                    top += placeable.height + gap
                }
            }
        }
    }
}

/** 머리줄의 목표 문구가 `N개 완료` 옆에서 줄어드는 가장 작은 너비다. 글자 네댓 개와 화살표가 들어간다. */
private val HEADER_GOAL_MIN = 96.sp

/** TalkBack 상태 안내다. 초점을 옮기지 않고 라이브 영역으로 읽힌다. 스크롤과 관계없이 화면 안에 둔다. */
@Composable
internal fun Announcement(message: String, modifier: Modifier = Modifier, tag: String = ANNOUNCEMENT) {
    Box(
        modifier.size(1.dp).testTag(tag).semantics {
            if (message.isNotEmpty()) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = message
            }
        },
    )
}

/** 형식이 맞지 않는 선택 입력이다. 각 입력란 아래에 안내를 보이고, 그 입력을 고치면 그 안내만 지운다. */
internal class GoalFieldProblems {
    var fields by mutableStateOf(emptyList<GoalContextField>())
        private set

    /** 보일 때마다 올라간다. 같은 입력이 다시 틀려도 초점을 다시 옮긴다. */
    var shown by mutableIntStateOf(0)
        private set

    fun show(invalid: List<GoalContextField>) {
        fields = invalid
        shown++
    }

    fun clear() {
        fields = emptyList()
    }

    fun clear(field: GoalContextField) {
        fields = fields - field
    }
}

@get:StringRes
private val GoalContextField.problem: Int
    get() = when (this) {
        GoalContextField.MATERIAL_LINKS -> R.string.goal_material_links_problem
        GoalContextField.AVAILABLE_MINUTES -> R.string.goal_available_minutes_problem
    }

/** 입력란이 화면에 보이는 순서다. 오류 안내와 초점이 이 순서를 따른다. */
private val shownFieldOrder = listOf(GoalContextField.AVAILABLE_MINUTES, GoalContextField.MATERIAL_LINKS)

/** 입력은 바뀔 때마다 [save]로 초안에 저장한다. 선택 입력은 펼쳤을 때만 보인다. 예시는 목표 입력란이 비어 있을 때만 보인다. */
@Composable
private fun GoalInputContent(saved: GoalInput, problems: GoalFieldProblems, save: (GoalInput) -> Unit, prepare: (GoalInput) -> Unit) {
    // 보이는 글자가 기준이다. 제출과 자동 저장 모두 입력란 상태를 바로 읽는다.
    val statement = rememberTextFieldState(saved.statement)
    val deadline = rememberTextFieldState(saved.deadline)
    val currentState = rememberTextFieldState(saved.currentState)
    val blocker = rememberTextFieldState(saved.blocker)
    val materialLinks = rememberTextFieldState(saved.materialLinks)
    val materialExcerpt = rememberTextFieldState(saved.materialExcerpt)
    val availableMinutes = rememberTextFieldState(saved.availableMinutes)
    val read = {
        GoalInput(
            statement.text.toString(),
            deadline.text.toString(),
            currentState.text.toString(),
            blocker.text.toString(),
            materialLinks.text.toString(),
            materialExcerpt.text.toString(),
            availableMinutes.text.toString(),
        )
    }
    AutosaveChanges(saved, read, save)
    ReportDrafts { it.copy(goalInput = read()) }
    // 다시 열었을 때 선택 입력에 내용이 있으면 펼친다. 보내질 내용과 입력 오류가 가려지지 않게 한다.
    var expanded by rememberSaveable {
        mutableStateOf(listOf(saved.deadline, saved.currentState, saved.blocker, saved.materialLinks, saved.materialExcerpt, saved.availableMinutes).any { it.isNotBlank() })
    }
    val checked = mapOf(GoalContextField.MATERIAL_LINKS to materialLinks, GoalContextField.AVAILABLE_MINUTES to availableMinutes)
    val focus = remember { GoalContextField.entries.associateWith { FocusRequester() } }
    for ((field, state) in checked) {
        LaunchedEffect(field) { snapshotFlow { state.text.toString() }.drop(1).collect { problems.clear(field) } }
    }
    LaunchedEffect(problems.shown) {
        val first = problems.fields.firstOrNull() ?: return@LaunchedEffect
        // 접어 둔 선택 입력을 펼치고, 입력란이 배치된 다음 프레임에 첫 오류 입력란으로 초점을 옮긴다.
        expanded = true
        withFrameNanos {}
        focus.getValue(first).requestFocus()
    }
    val checkedField = @Composable { label: Int, example: Int, field: GoalContextField, options: KeyboardOptions ->
        LabeledField(
            stringResource(label),
            checked.getValue(field),
            Modifier.focusRequester(focus.getValue(field)),
            placeholder = stringResource(example),
            keyboardOptions = options,
            problem = if (field in problems.fields) stringResource(field.problem) else null,
        )
    }
    val titleFocus = remember { FocusRequester() }
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        Heading(R.string.goal_input_title, MaterialTheme.typography.titleLarge, Modifier.focusRequester(titleFocus).focusable())
        LabeledField(
            stringResource(R.string.goal_input_label),
            statement,
            placeholder = stringResource(R.string.goal_statement_example),
            labelShown = false,
            minLines = if (expanded) 1 else 3,
        )
        if (statement.text.isEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.compact), verticalArrangement = Arrangement.spacedBy(FireflySpacing.compact)) {
                for (example in stringArrayResource(R.array.goal_chips)) {
                    Chip(example) {
                        // 직접 입력한 것과 같이 저장된다. 누른 예시는 사라지므로 키보드를 띄우지 않고 제목으로 초점을 옮긴다.
                        statement.setTextAndPlaceCursorAtEnd(example)
                        titleFocus.requestFocus()
                    }
                }
            }
        }
        TextButton(
            { expanded = !expanded },
            Modifier.fillMaxWidth().heightIn(min = FireflySpacing.touchMin).semantics {
                if (expanded) collapse { expanded = false; true } else expand { expanded = true; true }
            },
            contentPadding = PaddingValues(0.dp),
        ) {
            if (!expanded) DecorativeIcon(R.drawable.ic_plus, Modifier.padding(end = FireflySpacing.compact), tint = FireflyColors.firefly)
            val name = stringResource(R.string.goal_context_toggle)
            // 접히면 `선택`이 보이지 않아 이름에 이어 읽힌다. 펼침·접힘은 위의 동작으로 시스템이 읽는다.
            val collapsedName = "$name, ${stringResource(R.string.goal_context_optional)}"
            Text(name, if (expanded) Modifier else Modifier.semantics { contentDescription = collapsedName }, color = FireflyColors.ink)
            if (expanded) {
                Text(
                    stringResource(R.string.goal_context_optional),
                    Modifier.padding(start = FireflySpacing.compact),
                    style = MaterialTheme.typography.bodySmall,
                    color = FireflyColors.inkSecondary,
                )
            }
            Spacer(Modifier.weight(1f))
            if (expanded) DecorativeIcon(R.drawable.ic_chevron_up)
        }
        if (expanded) {
            TwoColumns(
                { GoalField(R.string.goal_deadline_label, R.string.goal_deadline_example, deadline) },
                {
                    // 분은 숫자 하나라 Enter 대신 키보드를 닫는 완료 키를 둔다.
                    checkedField(
                        R.string.goal_available_minutes_label, R.string.goal_available_minutes_example, GoalContextField.AVAILABLE_MINUTES,
                        KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    )
                },
            )
            GoalField(R.string.goal_current_state_label, R.string.goal_current_state_example, currentState)
            GoalField(R.string.goal_blocker_label, R.string.goal_blocker_example, blocker)
            Heading(R.string.goal_material_heading, MaterialTheme.typography.titleMedium)
            // 링크는 한 줄에 하나라 Enter는 줄바꿈으로 둔다.
            checkedField(
                R.string.goal_material_links_label, R.string.goal_material_links_example, GoalContextField.MATERIAL_LINKS,
                KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            )
            GoalField(R.string.goal_material_excerpt_label, R.string.goal_material_excerpt_example, materialExcerpt)
            IconText(stringResource(R.string.goal_material_notice)) { DecorativeIcon(R.drawable.ic_link) }
        }
        SuggestionButton(R.string.prepare_goal, enabled = statement.text.isNotBlank(), agree = R.string.ai_consent_agree_first) { prepare(read()) }
    }
}

/**
 * 화면에 남은 입력을 명령 앞에서 읽는 곳이다(iOS `run(saving:)`의 `Drafts`). 입력 상태(`TextFieldState`)는 각 입력 컴포저블이 가지고 있어
 * 상위 화면은 읽을 수 없다. 그래서 입력 컴포저블이 [ReportDrafts]로 자기 입력을 읽는 방법을 등록하고, 명령은 누른 순간 [read]한 값을 저장한다.
 * 같은 값을 보고하는 컴포저블이 둘이면(화면 전환 중) 나중에 등록한 쪽을 쓴다.
 */
internal class ScreenDrafts {
    private val readers = mutableListOf<(Drafts) -> Drafts>()

    fun add(reader: (Drafts) -> Drafts) {
        readers.add(reader)
    }

    fun remove(reader: (Drafts) -> Drafts) {
        readers.remove(reader)
    }

    fun read(): Drafts = readers.fold(Drafts()) { drafts, reader -> reader(drafts) }
}

internal val LocalScreenDrafts = staticCompositionLocalOf { ScreenDrafts() }

/** 이 컴포저블이 화면에 남긴 입력을 [read]로 보고한다. 컴포지션을 떠나면 보고를 거둔다. */
@Composable
internal fun ReportDrafts(read: (Drafts) -> Drafts) {
    val screenDrafts = LocalScreenDrafts.current
    val latest by rememberUpdatedState(read)
    DisposableEffect(screenDrafts) {
        val reader: (Drafts) -> Drafts = { latest(it) }
        screenDrafts.add(reader)
        onDispose { screenDrafts.remove(reader) }
    }
}

/**
 * [read]가 저장한 값과 달라질 때마다 [save]한다. 비교 기준은 저장한 초안 [stored]에서 시작한다.
 * 그래서 다시 만든 화면의 입력이 저장한 초안보다 새로우면 바로 저장하고, 보이는 글자를 예전 값으로 덮지 않는다.
 */
@Composable
internal fun <T> AutosaveChanges(stored: T, read: () -> T, save: (T) -> Unit) {
    val latest by rememberUpdatedState(save)
    LaunchedEffect(Unit) {
        var reported = stored
        snapshotFlow(read).collect { if (it != reported) latest(it.also { reported = it }) }
    }
}

@Composable
private fun GoalField(@StringRes label: Int, @StringRes example: Int, state: TextFieldState) = LabeledField(stringResource(label), state, placeholder = stringResource(example))

/**
 * 레이블을 입력란 위에 둔다(iOS `goalField`). 떠 있는 레이블은 큰 글꼴에서 테두리와 겹친다.
 * 레이블 위치는 `TextFieldState` 입력란만 정할 수 있다. 레이블은 입력란의 이름으로 읽히고 입력한 글자는 그대로 읽힌다.
 * 화면 제목이나 질문이 이름을 대신하면 [labelShown]을 꺼 이름을 읽히기만 한다. [placeholder]는 예시라 이름으로 읽히지 않게 접근성 트리에서 뺀다.
 * [problem]은 입력란 바로 아래에 보이고, TalkBack은 이 입력란의 오류로 읽는다.
 */
@Composable
internal fun LabeledField(
    label: String,
    state: TextFieldState,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    problem: String? = null,
    labelShown: Boolean = true,
    minLines: Int = 1,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        state,
        Modifier.fillMaxWidth().then(modifier).then(if (labelShown) Modifier else Modifier.fieldName(label)).semantics { if (problem != null) error(problem) },
        labelPosition = TextFieldLabelPosition.Above(),
        shape = FireflyShapes.button,
        // Material은 위에 둔 레이블을 4dp 들여 쓴다. 입력란의 왼쪽 끝에 맞춘다.
        label = if (labelShown) ({ Text(label, Modifier.offset(x = (-4).dp), style = FireflyType.fieldLabel, color = if (problem == null) FireflyColors.inkSecondary else Color.Unspecified) }) else null,
        placeholder = placeholder?.let { { Text(it, Modifier.clearAndSetSemantics {}) } },
        trailingIcon = trailingIcon,
        // 같은 문장은 입력란의 오류로 읽힌다. 두 번 읽히지 않게 보이는 글자는 접근성 트리에서 뺀다.
        supportingText = problem?.let { { Text(it, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium) } },
        isError = problem != null,
        keyboardOptions = keyboardOptions,
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = minLines),
    )
}

/** 레이블이 보이지 않는 입력란의 이름이다. contentDescription은 TalkBack이 입력한 글 대신 읽을 수 있어 힌트로 둔다. */
internal fun Modifier.fieldName(name: String) = semantics {
    hintText = name
    text = AnnotatedString(name)
}

@Composable
internal fun isLargeText() = LocalDensity.current.fontScale >= LARGE_FONT_SCALE

/** 둘을 반씩 나란히 둔다. 큰 글꼴에서는 위아래로 쌓는다. */
@Composable
private fun TwoColumns(first: @Composable () -> Unit, second: @Composable () -> Unit) {
    if (isLargeText()) {
        Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.commandGap)) {
            first()
            second()
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.commandGap)) {
            Box(Modifier.weight(1f)) { first() }
            Box(Modifier.weight(1f)) { second() }
        }
    }
}

/** 뜻은 옆 글이 전하는 장식 아이콘이다. 읽지 않는다. 크기는 옆 글처럼 글꼴 배율을 따른다. */
@Composable
internal fun DecorativeIcon(@DrawableRes icon: Int, modifier: Modifier = Modifier, size: TextUnit = 20.sp, tint: Color = FireflyColors.inkSecondary) {
    Icon(painterResource(icon), contentDescription = null, modifier.size(scaledIcon(size)), tint)
}

/** 글꼴 배율을 따라 커지는 아이콘 크기다. 아이콘만 있는 버튼도 쓴다. */
@Composable
internal fun scaledIcon(size: TextUnit): Dp = with(LocalDensity.current) { size.toDp() }

/** 아이콘과 이름([label])·값([value]) 한 줄이다. 한 문장으로 읽힌다. [strong]이면 값을 밝고 굵게 보인다. */
@Composable
internal fun MetaRow(
    label: String,
    value: String,
    strong: Boolean = true,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    icon: @Composable () -> Unit,
) = IconText(
    buildAnnotatedString {
        append("$label ")
        withStyle(if (strong) SpanStyle(FireflyColors.ink, fontWeight = FontWeight.SemiBold) else SpanStyle()) { append(value) }
    },
    icon,
    style,
)

@Composable
private fun IconText(text: String, icon: @Composable () -> Unit) = IconText(AnnotatedString(text), icon)

/** 여러 줄이면 아이콘은 첫 줄에 맞춘다. */
@Composable
private fun IconText(text: AnnotatedString, icon: @Composable () -> Unit, style: TextStyle = MaterialTheme.typography.bodyMedium) {
    Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.compact)) {
        with(LocalDensity.current) {
            Box(Modifier.width(20.sp.toDp()).heightIn(min = style.lineHeight.toDp()), Alignment.Center) { icon() }
        }
        Text(text, style = style, color = FireflyColors.inkSecondary)
    }
}

/** 누를 수 있는 칩이다. [label]을 주면 TalkBack은 보이는 글자 대신 [label]을 읽는다. */
@Composable
internal fun Chip(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, label: String? = null, onClick: () -> Unit) {
    Button(
        onClick,
        modifier.heightIn(min = FireflySpacing.touchMin).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
        shape = FireflyShapes.chip,
        colors = ButtonDefaults.buttonColors(containerColor = FireflyColors.chip, contentColor = FireflyColors.ink),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = FireflySpacing.compact),
    ) {
        if (icon != null) DecorativeIcon(icon, Modifier.padding(end = FireflySpacing.compact), tint = FireflyColors.firefly)
        // 칩은 버튼보다 조용하게 15 그대로 둔다(iOS 칩과 같은 크기).
        Text(text, if (icon != null) Modifier.weight(1f) else Modifier, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PreparingGoalContent(
    screen: ProgressScreen.PreparingGoal,
    goal: GoalDetails?,
    input: SuggestionInput?,
    flow: ProgressFlow,
    run: (suspend () -> Unit) -> Unit,
    save: (suspend () -> Unit) -> Unit,
    reduceMotion: Boolean,
) {
    // 이전 요청의 초안은 받지 않는다. 진행 흐름도 요청 ID로 늦은 입력을 거부한다.
    val autosave = { text: String -> input?.let { save { flow.updateSuggestionInput(text, it.requestId) } } }
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        val question = screen.question
        val criteria = screen.completionCriteria
        when {
            screen.problem == null && question != null -> {
                // 새로 나타난 질문으로 입력 초점을 옮긴다. TalkBack 초점이 따라오는지는 실제 TalkBack으로 아직 확인하지 않았다. 초점을 받으면 질문이 보이도록 스크롤된다.
                val focus = remember { FocusRequester() }
                Text(question, Modifier.focusRequester(focus).focusable().semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                LaunchedEffect(question) { focus.requestFocus() }
                key(input?.requestId) {
                    val answer = rememberTextFieldState(input?.text.orEmpty())
                    AutosaveChanges(input?.text.orEmpty(), { answer.text.toString() }) { autosave(it) }
                    if (input != null) ReportDrafts { it.copy(answer = answer.text.toString(), requestId = input.requestId) }
                    LabeledField(stringResource(R.string.goal_question_answer_label), answer, placeholder = stringResource(R.string.goal_question_answer_example), labelShown = false)
                    SuggestionButton(R.string.goal_question_send, enabled = answer.text.isNotBlank()) {
                        val text = answer.text.toString()
                        run { flow.answerGoalQuestion(text) }
                    }
                }
                ReportSuggestion(ReportableSuggestion.Kind.QUESTION, question)
            }
            screen.problem == null && criteria != null -> {
                Heading(R.string.goal_review_title, MaterialTheme.typography.titleLarge)
                key(input?.requestId) {
                    val stored = input?.text ?: criteria
                    val edited = rememberTextFieldState(stored)
                    AutosaveChanges(stored, { edited.text.toString() }) { autosave(it) }
                    if (input != null) ReportDrafts { it.copy(completionCriteria = edited.text.toString(), requestId = input.requestId) }
                    LabeledField(
                        stringResource(R.string.completion_criteria),
                        edited,
                        placeholder = stringResource(R.string.completion_criteria_example),
                        labelShown = false,
                        trailingIcon = { DecorativeIcon(R.drawable.ic_pencil) },
                    )
                    goal?.context?.currentState?.takeIf { it.isNotBlank() }?.let { current ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SectionLabel(R.string.goal_current_state_label)
                            Text(current, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    SuggestionButton(R.string.confirm_goal, enabled = edited.text.isNotBlank()) {
                        val text = edited.text.toString()
                        run { flow.confirmGoal(text) }
                    }
                }
                ReportSuggestion(ReportableSuggestion.Kind.COMPLETION_CRITERIA, criteria)
            }
            else -> WaitingStatus(screen.problem, reduceMotion, flow, run, preparingGoal = true)
        }
    }
}

@Composable
internal fun ResultSection(@StringRes title: Int, results: List<ActionResult>) {
    if (results.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.compact)) {
        SectionLabel(title)
        for (result in results) {
            Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.compact)) {
                DecorativeIcon(R.drawable.ic_check, Modifier.padding(top = 2.dp), tint = FireflyColors.firefly)
                Text(result.body, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/**
 * 목표 정리와 보류 화면의 대기, 그리고 모든 대기 화면의 오류다. 기다리면 제목, 걸리는 시간 한 줄, 헤매는 반딧불이, `취소`가 보인다.
 * 제안 실패·연결 문제가 있으면 대기 제목 대신 원인을 짧은 제목으로 둔다. 버튼이 말하지 않는 것이 있을 때만 그 아래에 본문을 두고, 그 아래에 `다시 시도`가 온다.
 * [preparingGoal]이면 행동이 아니라 목표 정리라고 말한다.
 */
@Composable
private fun WaitingStatus(problem: SuggestionProblem?, reduceMotion: Boolean, flow: ProgressFlow, run: (suspend () -> Unit) -> Unit, preparingGoal: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        if (problem != null) {
            val consentMissing = LocalConsentGate.current.missing
            if (problem is SuggestionProblem.Failure && problem.failure == SuggestionFailure.CONNECTION_LOST) DecorativeIcon(R.drawable.ic_wifi_off, size = 40.sp)
            Heading(if (preparingGoal) problem.goalReason(consentMissing) else problem.reason(consentMissing), MaterialTheme.typography.titleLarge)
            problem.hint(consentMissing)?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyLarge) }
            val label = when {
                !problem.isBudgetLimit -> R.string.retry
                preparingGoal -> R.string.request_goal_preparation
                else -> R.string.request_suggestion
            }
            SuggestionButton(label) { run(flow::retrySuggestion) }
        } else {
            val title = if (preparingGoal) R.string.preparing_goal else R.string.next_action_title
            Heading(title, MaterialTheme.typography.titleLarge)
            WaitingHint(title, reduceMotion)
            WaitingFirefly(reduceMotion, Modifier.fillMaxWidth().height(WANDERER_HEIGHT).testTag(WAITING_FIREFLY))
            CommandButton(R.string.cancel, prominent = false) { run(flow::cancelSuggestion) }
        }
    }
}

/**
 * 첫 행동이나 다음 행동을 기다리는 화면이다. 실행 화면과 같은 자리에 병을 두어 병이 사라졌다가 다시 나타나지 않는다.
 * 헤매는 반딧불이는 병 위쪽을 날고, 병이 숨으면(큰 글꼴이나 낮은 화면) 제목 위에 온다. 오류는 병 없이 [WaitingStatus]가 그린다.
 */
@Composable
private fun AwaitingActionContent(
    @StringRes title: Int,
    problem: SuggestionProblem?,
    completed: Int,
    availableHeight: Dp,
    reduceMotion: Boolean,
    anchors: EffectAnchors,
    goalId: Long?,
    flow: ProgressFlow,
    run: (suspend () -> Unit) -> Unit,
) {
    if (problem != null) return WaitingStatus(problem, reduceMotion, flow, run)
    SideEffect { anchors.waitedGoal = goalId }
    JarAbove(
        availableHeight,
        // 새 목표의 빈 병은 첫 행동을 기다릴 때 떠오른다. 그 뒤 실행 화면과 다음 대기에서는 다시 떠오르지 않는다.
        jar = { FireflyJar(completed, reduceMotion, anchors.jarMotion, it.testTag(WAITING_JAR), rise = title == R.string.first_action_title) },
        wanderer = { WaitingFirefly(reduceMotion, Modifier.fillMaxSize().testTag(WAITING_FIREFLY)) },
    ) {
        Column {
            Heading(title, MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            WaitingHint(title, reduceMotion)
            Spacer(Modifier.height(48.dp))
            CommandButton(R.string.cancel, prominent = false) { run(flow::cancelSuggestion) }
        }
    }
}

/** 기다리는 화면의 제목 아래 한 줄이다. 모션 줄이기면 헤매는 반딧불이 대신 [title]로 읽히는 작은 진행 표시가 왼쪽에 보인다. */
@Composable
private fun WaitingHint(@StringRes title: Int, reduceMotion: Boolean) {
    val message = stringResource(title)
    Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.compact), verticalAlignment = Alignment.CenterVertically) {
        if (reduceMotion) InlineProgress(Modifier.semantics { contentDescription = message })
        Text(stringResource(R.string.waiting_hint), style = MaterialTheme.typography.bodyMedium, color = FireflyColors.inkSecondary)
    }
}

/** 글 한 줄 옆에 두는 작은 진행 표시다. 뜻은 옆 글이 전한다. */
@Composable
internal fun InlineProgress(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier.size(FireflySpacing.inlineProgressSize), color = FireflyColors.firefly, strokeWidth = 2.dp)
}

private fun waitingTitle(resources: Resources, problem: SuggestionProblem?, consentMissing: Boolean, @StringRes waiting: Int = R.string.next_action_title): String =
    problem?.let { problemTitle(resources, it, consentMissing) } ?: resources.getString(waiting)

/** 사용 한도는 바로 다시 해도 풀리지 않는다. 이때만 `다시 시도` 대신 한도가 다시 채워지는 때와 요청 버튼을 보인다. */
private val SuggestionProblem.isBudgetLimit get() = this is SuggestionProblem.Failure && failure == SuggestionFailure.BUDGET_LIMIT

/** 오류 낭독 문장이다. 화면처럼 원인([reason]) 뒤에, 있으면 다음 행동을 붙인다. */
private fun problemTitle(
    resources: Resources,
    problem: SuggestionProblem,
    consentMissing: Boolean,
    @StringRes reason: Int = problem.reason(consentMissing),
): String {
    val title = resources.getString(reason)
    val hint = problem.hint(consentMissing) ?: return title
    return resources.getString(R.string.problem_announcement, title, resources.getString(hint))
}

/** 동의가 없어 막힌 요청인지다. 저장 형식은 바꾸지 않고 화면 문구만 고른다. */
private fun SuggestionProblem.blockedByConsent(consentMissing: Boolean) =
    consentMissing && this is SuggestionProblem.Failure && failure == SuggestionFailure.UNAVAILABLE

@StringRes
private fun SuggestionProblem.reason(consentMissing: Boolean): Int = if (blockedByConsent(consentMissing)) R.string.failure_consent_missing else reason

@StringRes
private fun SuggestionProblem.goalReason(consentMissing: Boolean): Int = if (blockedByConsent(consentMissing)) R.string.failure_consent_missing else goalReason

@StringRes
private fun SuggestionProblem.hint(consentMissing: Boolean): Int? = if (blockedByConsent(consentMissing)) R.string.problem_hint_consent_missing else hint

/**
 * 오류 다음에 할 일이다. `다시 시도` 버튼이 이미 말하는 것은 쓰지 않아 대부분 null이다. 사용 한도는 바로 다시 해도 풀리지 않아 다시 채워지는 때를 쓴다.
 * `UNAVAILABLE`은 설정 없음 말고도 서버가 바쁜 때 같은 일시적인 원인을 함께 묶어 잠시 뒤 다시 하라고 알린다.
 */
@get:StringRes
internal val SuggestionProblem.hint: Int?
    get() = when {
        isBudgetLimit -> R.string.problem_hint_budget_limit
        this is SuggestionProblem.Failure && failure == SuggestionFailure.UNAVAILABLE -> R.string.problem_hint_unavailable
        else -> null
    }

/** `더 작게` 줄처럼 한 줄로 보이는 짧은 오류 문장이다. 사용 한도만 다시 채워지는 때를 함께 알린다. */
internal fun problemDetail(resources: Resources, problem: SuggestionProblem, consentMissing: Boolean = false): String =
    if (problem.isBudgetLimit) problemTitle(resources, problem, consentMissing) else resources.getString(problem.reason(consentMissing))

@Composable
internal fun Heading(@StringRes text: Int, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier) {
    Text(stringResource(text), modifier.semantics { heading() }, style = style)
}

@Composable
internal fun StorageFailure() {
    Text(stringResource(R.string.storage_failed), style = MaterialTheme.typography.bodyLarge)
}

/**
 * 꽉 찬 버튼의 색이다. 누를 수 없으면 투명도 대신 칩 바탕과 보조 글자색으로 보인다(대비 6.8:1).
 * 연출 동안 잠시 멈춘 버튼([paused])은 바깥에서 투명도 0.4로 흐리게 하므로 평소 색 그대로 둔다.
 */
@Composable
internal fun primaryButtonColors(paused: Boolean = false) = ButtonDefaults.buttonColors(
    disabledContainerColor = if (paused) FireflyColors.firefly else FireflyColors.chip,
    disabledContentColor = if (paused) FireflyColors.onFirefly else FireflyColors.inkSecondary,
)

/** 윤곽 버튼의 색이다. 누를 수 없으면 투명도 대신 보조 글자색으로 보인다. 테두리는 그대로다. [paused]는 [primaryButtonColors]와 같다. */
@Composable
internal fun outlineButtonColors(content: Color = FireflyColors.ink, paused: Boolean = false) =
    ButtonDefaults.outlinedButtonColors(contentColor = content, disabledContentColor = if (paused) content else FireflyColors.inkSecondary)

/** 윤곽 버튼의 테두리다. 누를 수 없어도 흐려지지 않는다. */
internal val outlineButtonBorder = BorderStroke(1.dp, FireflyColors.line)

/** [label]을 주면 TalkBack은 보이는 글자 대신 [label]을 읽는다. [clickLabel]은 TalkBack이 누를 때 일어날 일로 읽는 동작 레이블이다. [paused]면 연출 동안 평소 색 그대로 누를 수만 없다. */
@Composable
internal fun CommandButton(
    @StringRes title: Int,
    enabled: Boolean = true,
    prominent: Boolean = true,
    minHeight: Dp = FireflySpacing.touchMin,
    label: String? = null,
    clickLabel: String? = null,
    paused: Boolean = false,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    onClick: () -> Unit,
) {
    val modifier = Modifier.fillMaxWidth().heightIn(min = minHeight)
        .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
        // iOS 접근성 힌트에 대응한다. TalkBack이 누르면 일어날 일을 읽는다. 동작은 버튼의 것을 그대로 쓴다.
        .then(if (clickLabel != null) Modifier.semantics { this.onClick(label = clickLabel, action = null) } else Modifier)
    val text = @Composable {
        Text(stringResource(title), if (label != null) Modifier.clearAndSetSemantics {} else Modifier, fontSize = fontSize, fontWeight = fontWeight, textAlign = TextAlign.Center)
    }
    if (prominent) {
        Button(onClick, modifier, enabled && !paused, shape = FireflyShapes.button, colors = primaryButtonColors(paused)) { text() }
    } else {
        OutlinedButton(
            onClick, modifier, enabled && !paused, shape = FireflyShapes.button,
            colors = outlineButtonColors(paused = paused), border = outlineButtonBorder,
        ) { text() }
    }
}

/** 중단한 목표다. 마지막 행동과 남긴 결과·입력 초안을 보여주기만 한다. 더 진행하는 버튼은 없다. */
@Composable
private fun StoppedGoalContent(card: ActionCard?) {
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        Heading(R.string.stopped_goal_title, MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.goal_stopped_notice), style = MaterialTheme.typography.bodyLarge)
        if (card != null) {
            Heading(R.string.last_action, MaterialTheme.typography.titleMedium)
            Text(card.task, style = MaterialTheme.typography.bodyLarge)
            ResultSection(R.string.action_results, card.results)
            if (card.draft.isNotEmpty()) {
                Heading(R.string.input_draft, MaterialTheme.typography.titleMedium)
                Text(card.draft, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** 대체 행동을 기다리거나 받지 못한 상태와 `나중에 할 행동` 목록이다. 다른 목표로 자동 이동하지 않는다. */
@Composable
private fun OnHoldContent(screen: ProgressScreen.OnHold, reduceMotion: Boolean, flow: ProgressFlow, run: (suspend () -> Unit) -> Unit, resume: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        when (val status = screen.status) {
            HoldStatus.NoAction -> Heading(R.string.on_hold_title, MaterialTheme.typography.titleLarge)
            HoldStatus.Waiting -> WaitingStatus(null, reduceMotion, flow, run)
            is HoldStatus.Problem -> WaitingStatus(status.problem, reduceMotion, flow, run)
        }
        // 다른 행동이 없으면 화면 제목이 목록의 제목을 겸한다. 대기·오류 화면에는 소제목으로 남긴다.
        if (screen.status != HoldStatus.NoAction) Heading(R.string.deferred_actions, MaterialTheme.typography.titleMedium)
        // 화면은 평평하다. 카드나 선 없이 간격으로 나눈다.
        for (action in screen.deferred) DeferredAction(action) { resume(action.id) }
        if (screen.status == HoldStatus.NoAction) SuggestionButton(R.string.find_another_action, prominent = false) { run(flow::retrySuggestion) }
    }
}

/** 나중에 할 행동 하나와 '다시 시작'이다. '다시 시작'은 할 일과 함께, 조건은 `끝나면`과 함께 읽힌다. 큰 글꼴에서는 버튼을 아래에 쌓는다. */
@Composable
private fun DeferredAction(action: ActionCard, resume: () -> Unit) {
    val doneWhen = stringResource(R.string.done_when, action.doneWhen)
    val text = @Composable { modifier: Modifier ->
        Column(modifier) {
            Text(action.task, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                action.doneWhen,
                Modifier.semantics { contentDescription = doneWhen },
                style = MaterialTheme.typography.bodyMedium,
                color = FireflyColors.inkSecondary,
            )
        }
    }
    val label = stringResource(R.string.resume_label, action.task)
    val button = @Composable {
        TextButton(
            resume,
            Modifier.heightIn(min = FireflySpacing.touchMin).semantics { contentDescription = label },
            contentPadding = PaddingValues(0.dp),
        ) { Text(stringResource(R.string.resume), Modifier.clearAndSetSemantics {}) }
    }
    if (isLargeText()) {
        Column {
            text(Modifier)
            button()
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap), verticalAlignment = Alignment.CenterVertically) {
            text(Modifier.weight(1f))
            button()
        }
    }
}

@get:StringRes
internal val SuggestionProblem.reason: Int
    get() = when (this) {
        SuggestionProblem.Unsuitable -> R.string.problem_unsuitable
        SuggestionProblem.Interrupted -> R.string.problem_interrupted
        SuggestionProblem.Cancelled -> R.string.problem_cancelled
        is SuggestionProblem.Failure -> when (failure) {
            SuggestionFailure.CONNECTION_LOST -> R.string.failure_connection_lost
            SuggestionFailure.REJECTED -> R.string.failure_rejected
            SuggestionFailure.UNDECIDABLE -> R.string.failure_undecidable
            SuggestionFailure.FAILED -> R.string.failure_failed
            SuggestionFailure.TIMED_OUT -> R.string.failure_timed_out
            SuggestionFailure.BUDGET_LIMIT -> R.string.failure_budget_limit
            SuggestionFailure.UNAVAILABLE -> R.string.failure_unavailable
        }
    }

/** 목표 정리 단계의 원인 문장이다. 이 단계의 요청과 결과는 목표 정리라고 말한다. 연결 문제·사용 한도·사용 불가는 기능 전체의 상태라 [reason]과 같다. */
@get:StringRes
internal val SuggestionProblem.goalReason: Int
    get() = when (this) {
        SuggestionProblem.Unsuitable -> R.string.goal_problem_unsuitable
        SuggestionProblem.Interrupted -> R.string.goal_problem_interrupted
        SuggestionProblem.Cancelled -> R.string.goal_problem_cancelled
        is SuggestionProblem.Failure -> when (failure) {
            SuggestionFailure.REJECTED -> R.string.goal_failure_rejected
            SuggestionFailure.UNDECIDABLE -> R.string.goal_failure_undecidable
            SuggestionFailure.FAILED -> R.string.goal_failure_failed
            SuggestionFailure.TIMED_OUT -> R.string.goal_failure_timed_out
            SuggestionFailure.CONNECTION_LOST, SuggestionFailure.BUDGET_LIMIT, SuggestionFailure.UNAVAILABLE -> reason
        }
    }

/**
 * iOS `announceChange`와 같은 조건과 문장이다. [oldDeferred]·[deferred]는 바뀌기 전·뒤의 보류 목록이다.
 * iOS와 달리 재개한 행동이 바뀌기 전에 보류였는지도 본다. 보류 직후 대체 행동이 한 프레임 안에 오면 보류 중 화면을 건너뛰기 때문이다.
 * 그때는 재개 대신 보류를 알린다.
 */
internal fun announcement(
    old: ProgressScreen,
    new: ProgressScreen,
    oldDeferred: List<ActionCard>,
    deferred: List<ActionCard>,
    resources: Resources,
    consentMissing: Boolean = false,
): String? {
    val messages = buildList {
        if (old is ProgressScreen.CurrentAction && new is ProgressScreen.AwaitingNextAction) add(resources.getString(R.string.announce_completed))
        when (new) {
            is ProgressScreen.CurrentAction -> {
                val oldCard = (old as? ProgressScreen.CurrentAction)?.card
                if (oldCard?.id == new.card.id) {
                    // 초안 자동 저장은 같은 상태를 다시 알리지 않는다. 질문은 초점을 옮겨 읽힌다.
                    if ((old as ProgressScreen.CurrentAction).smaller != new.smaller) when (val smaller = new.smaller) {
                        SmallerStatus.Waiting -> add(resources.getString(R.string.preparing_smaller))
                        is SmallerStatus.Problem -> add(problemDetail(resources, smaller.problem, consentMissing))
                        is SmallerStatus.Question, null -> Unit
                    }
                } else {
                    if (oldCard != null && new.card.origin?.id == oldCard.id) add(resources.getString(R.string.announce_split, oldCard.task))
                    else if (oldCard?.origin?.id == new.card.id) add(resources.getString(R.string.announce_undo))
                    else if ((old as? ProgressScreen.OnHold)?.deferred?.any { it.id == new.card.id } == true) add(resources.getString(R.string.announce_resumed))
                    else if (oldCard != null && deferred.any { it.id == oldCard.id }) {
                        add(resources.getString(if (oldDeferred.any { it.id == new.card.id }) R.string.announce_resumed_swapped else R.string.announce_deferred))
                    }
                    add(resources.getString(R.string.announce_current_action, new.card.task))
                }
            }
            is ProgressScreen.OnHold -> {
                val oldCard = (old as? ProgressScreen.CurrentAction)?.card
                if (oldCard != null) add(resources.getString(if (new.deferred.any { it.id == oldCard.id }) R.string.announce_deferred else R.string.announce_completed))
                add(
                    when (val status = new.status) {
                        HoldStatus.Waiting -> waitingTitle(resources, null, consentMissing)
                        is HoldStatus.Problem -> waitingTitle(resources, status.problem, consentMissing)
                        HoldStatus.NoAction -> resources.getString(R.string.on_hold_title)
                    },
                )
            }
            // 화면 제목과 같은 문장을 읽는다.
            is ProgressScreen.AwaitingFirstAction -> add(waitingTitle(resources, new.problem, consentMissing, R.string.first_action_title))
            is ProgressScreen.AwaitingNextAction -> add(waitingTitle(resources, new.problem, consentMissing))
            // 질문은 초점을 옮겨 읽힌다. iOS는 초점을 옮기지 않고 질문을 안내한다.
            is ProgressScreen.PreparingGoal -> if (new.problem != null || new.question == null) add(
                // 오류는 화면처럼 원인 뒤에 다음 행동을 붙여 읽는다.
                new.problem?.let { problemTitle(resources, it, consentMissing, it.goalReason(consentMissing)) }
                    ?: resources.getString(if (new.completionCriteria == null) R.string.preparing_goal else R.string.goal_review_title),
            )
            // iOS와 같이 중단한 목표가 보이는 화면으로 바뀔 때마다 안내한다.
            is ProgressScreen.StoppedGoal -> add(resources.getString(R.string.announce_goal_stopped))
            // 정보 부족 안내와 행동 질문은 초점을 제목·질문으로 옮겨 읽힌다. 상태 안내를 따로 하지 않는다.
            is ProgressScreen.InsufficientInfo, is ProgressScreen.ActionQuestion, ProgressScreen.GoalInput -> Unit
        }
    }
    return messages.joinToString(" ").ifEmpty { null }
}
