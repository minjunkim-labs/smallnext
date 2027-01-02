package dev.smallnext.app.progress

import android.database.Cursor
import android.util.Log
import androidx.annotation.Keep
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dev.smallnext.app.data.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 필드 이름이 기기 DB에 저장하는 JSON 키다. R8이 이름을 바꾸면 이전 판이 저장한 입력을 읽지 못하므로 [Keep]으로 고정한다. */
@Keep
data class GoalInput(
    val statement: String = "",
    val deadline: String = "",
    val currentState: String = "",
    val blocker: String = "",
    val materialLinks: String = "",
    val materialExcerpt: String = "",
    val availableMinutes: String = "",
)

/**
 * 화면에 남은 입력 초안이다. 명령 전에 현재 화면에 해당하는 값만 저장한다(iOS `Drafts`).
 * 값이 null이면 그 입력은 화면에 없다는 뜻이다. 저장한 초안을 지우지 않고 저장도 하지 않는다.
 * [requestId]를 주면 화면이 본 질문의 요청 ID다. 그사이 질문이 바뀌었으면 [answer]·[completionCriteria]를 저장하지 않는다.
 */
data class Drafts(
    val goalInput: GoalInput? = null,
    val answer: String? = null,
    val completionCriteria: String? = null,
    val requestId: Long? = null,
    /** 보충 입력을 편집 중이면 그 초안이다. 편집 중이 아니면 null이다. 명령 전에 현재 목표의 초안으로 저장한다. */
    val supplementalText: String? = null,
    /** [supplementalText]를 편집하던 목표다. 저장하는 순간 선택한 목표가 다르면 다른 목표의 초안을 덮어쓰지 않으려고 저장하지 않는다. null이면 확인하지 않는다. */
    val supplementalGoalId: Long? = null,
)

/** 확인 질문의 답이나 수정 중인 완료 조건의 초안이다. [text]가 null이면 아직 저장한 초안이 없다. */
data class SuggestionInput(val requestId: Long, val text: String?)

data class GoalDetails(
    val id: Long,
    val statement: String,
    val completionCriteria: String?,
    val context: GoalContext,
    /** 보류한 행동이다. 현재 행동이 있어도 재개할 수 있다. */
    val deferredActions: List<ActionCard> = emptyList(),
)

data class ActionCard(
    val id: Long,
    val task: String,
    val doneWhen: String,
    val estimatedMinutes: Int,
    val draft: String = "",
    val results: List<ActionResult> = emptyList(),
    val targetName: String? = null,
    val targetDescription: String? = null,
    val materialLinks: List<String> = emptyList(),
    /** 같은 목표에서 같은 대상에 남긴 다른 행동의 결과다. */
    val previousResults: List<ActionResult> = emptyList(),
    /** 이 행동을 나눈 분할 원본이다. 원본이 `split`일 때만 있다. 되돌리기는 이 원본으로 돌아간다. */
    val origin: Origin? = null,
) {
    data class Origin(val id: Long, val task: String)
}

data class ActionResult(val id: Long, val body: String)

/** 목표 목록의 한 줄이다. 중단한 목표도 담는다. iOS `GoalSummary`와 같다. */
data class GoalSummary(val id: Long, val statement: String, val isStopped: Boolean, val completedActionCount: Int)

sealed interface SuggestionProblem {
    data class Failure(val failure: SuggestionFailure) : SuggestionProblem
    /** 구조 검사를 통과하지 못했거나 아직 화면이 없는 후보다. */
    data object Unsuitable : SuggestionProblem
    /** 앱 종료 등으로 끝나지 않았거나 이전 상태에 대한 요청이다. */
    data object Interrupted : SuggestionProblem
    /** 사용자가 취소한 요청이다. */
    data object Cancelled : SuggestionProblem
}

/** 현재 행동의 '더 작게' 요청 상태다. iOS `SmallerStatus`와 같다. */
sealed interface SmallerStatus {
    data object Waiting : SmallerStatus
    /** 공급자가 행동 대신 확인 질문 하나를 돌려줬다. 답은 막힘 원인으로 저장한다. */
    data class Question(val question: String) : SmallerStatus
    data class Problem(val problem: SuggestionProblem) : SmallerStatus
}

/** 현재 행동이 없고 보류한 행동이 있을 때의 제안 상태다. iOS `HoldStatus`와 같다. */
sealed interface HoldStatus {
    data object Waiting : HoldStatus
    data class Problem(val problem: SuggestionProblem) : HoldStatus
    /** 공급자가 선행 조건이 준비된 다른 행동이 없다고 답했다. */
    data object NoAction : HoldStatus
}

/**
 * iOS `ProgressScreen`과 같은 화면 상태다. 대기 화면의 `problem`이 null이면 제안을 기다리는 중이다.
 */
sealed interface ProgressScreen {
    data object GoalInput : ProgressScreen
    data class PreparingGoal(val question: String?, val completionCriteria: String?, override val problem: SuggestionProblem?) : ProgressScreen
    /** 첫 행동을 받기 전이다. 입력한 목표를 유지한다. */
    data class AwaitingFirstAction(val goal: String, override val problem: SuggestionProblem?) : ProgressScreen
    data class CurrentAction(val card: ActionCard, val smaller: SmallerStatus? = null) : ProgressScreen

    /**
     * 공급자가 근거가 부족하다고 알렸다. 실패나 목표 중단이 아니라 정상으로 끝난 요청이다(`applied`).
     * 안내를 받은 뒤 목표 입력이 바뀌었으면 [isPrevious]가 true다.
     */
    data class InsufficientInfo(val notice: InformationNotice, val isPrevious: Boolean) : ProgressScreen

    /** 확정한 목표의 행동 요청이 돌려준 미답 질문이다. 더 작게의 질문은 [SmallerStatus.Question]으로 현재 행동에 표시한다. */
    data class ActionQuestion(val question: String) : ProgressScreen
    /** 완료 후 다음 행동을 받기 전이다. 완료 기록을 유지한다. */
    data class AwaitingNextAction(override val problem: SuggestionProblem?) : ProgressScreen
    /** 현재 행동이 없고 보류한 행동이 있다. 보류한 행동을 생성 순서대로 담아 재개할 수 있게 한다. */
    data class OnHold(val deferred: List<ActionCard>, val status: HoldStatus) : ProgressScreen {
        override val problem: SuggestionProblem? get() = (status as? HoldStatus.Problem)?.problem
    }

    /**
     * 중단한 목표다. 마지막 행동(현재 행동이 있으면 그 행동, 입력 초안·결과 포함)을 보여주기만 한다.
     * 이 화면에서는 어떤 명령도 진행 상태를 바꾸지 않는다.
     */
    data class StoppedGoal(val card: ActionCard?) : ProgressScreen

    /** 실패·중단·취소한 제안의 문제다. '다시 시도'를 보여줄 때만 값이 있다. */
    val problem: SuggestionProblem? get() = null
}

/** 제안을 기다리는 중인지 나타낸다. 결과 저장에 실패한 요청은 실패로 보여 취소할 수 없다. */
val ProgressScreen.isWaitingForSuggestion: Boolean
    get() = when (this) {
        is ProgressScreen.PreparingGoal -> this == ProgressScreen.PreparingGoal(null, null, null)
        is ProgressScreen.AwaitingFirstAction, is ProgressScreen.AwaitingNextAction -> problem == null
        is ProgressScreen.CurrentAction -> smaller == SmallerStatus.Waiting
        is ProgressScreen.OnHold -> status == HoldStatus.Waiting
        ProgressScreen.GoalInput, is ProgressScreen.StoppedGoal, is ProgressScreen.InsufficientInfo, is ProgressScreen.ActionQuestion -> false
    }

data class ProgressState(
    val screen: ProgressScreen,
    val goalInput: GoalInput,
    val goal: GoalDetails?,
    val suggestionInput: SuggestionInput? = null,
    /** 저장한 모든 목표다. 생성 순서다. */
    val goals: List<GoalSummary> = emptyList(),
    /** 선택한 목표의 보충 입력이다. null은 이 목표에 저장 레코드가 없다는 뜻이다. 빈 초안과 구분한다. */
    val supplemental: SupplementalContext? = null,
    /**
     * 정보 부족 안내에서 '이 정보로 다시 제안'을 할 수 있는지다. 마지막으로 읽은 상태 기준이다.
     * 다른 흐름이 진행 상태를 바꿨을 수 있으면 [ProgressFlow.canRequestWithNewInformation]이 DB를 다시 읽는다.
     */
    val canRequestWithNewInformation: Boolean = false,
)

/** 목표 입력에서 형식을 검사하는 선택 입력이다. */
enum class GoalContextField { MATERIAL_LINKS, AVAILABLE_MINUTES }

/** [invalidFields]는 [Reason.INVALID_GOAL_CONTEXT]일 때 형식이 맞지 않는 입력이다. */
class ProgressFlowException(val reason: Reason, val invalidFields: List<GoalContextField> = emptyList()) : RuntimeException(reason.name) {
    enum class Reason { EMPTY_GOAL, EMPTY_ANSWER, GOAL_INPUT_NOT_ACTIVE, INVALID_GOAL_CONTEXT, GOAL_NOT_READY, GOAL_NOT_FOUND, EMPTY_RESULT, ACTION_NOT_CURRENT,
        SPLIT_SOURCE_NOT_FOUND, ANSWER_EXCEEDS_REQUEST_LIMIT, DEFERRED_ACTION_NOT_FOUND, DELETION_NOT_CONFIRMED,
        /** 보충 입력이 UTF-8 32 KiB를 넘는다. 저장하지 않는다. */
        SUPPLEMENTAL_CONTEXT_TOO_LARGE,
        /** 확인해 저장한 보충 내용을 더하면 보낼 전체 본문이 상한을 넘는다. 저장한 내용·초안·안내는 그대로다. */
        SUPPLEMENTAL_REQUEST_TOO_LARGE,
        /** 막힌 점이 요청의 막힘 상한을 넘는다. 목표를 만들지 않고 입력 초안은 그대로다. */
        GOAL_BLOCKER_TOO_LONG,
        /** 목표 입력 전체가 [GOAL_INPUT_BODY_LIMIT]를 넘는다. 목표를 만들지 않고 입력 초안은 그대로다. */
        GOAL_INPUT_TOO_LONG,
        /** 완료 조건을 담은 첫 행동 요청이 본문 상한을 넘는다. 확정하지 않고 입력 초안은 그대로다. */
        COMPLETION_CRITERIA_TOO_LONG,
    }
}

/**
 * 화면이 호출하는 진행 흐름의 유일한 진입점이다. iOS `ProgressFlow`의 명령·조회·상태 규칙을 옮긴다.
 * - 명령마다 Room 트랜잭션 하나로 저장한다. 저장에 실패하면 [state]를 바꾸지 않는다.
 * - 명령과 제안 결과 적용은 한 번에 하나씩 차례로 실행한다. iOS는 메인 스레드 동기 실행으로 같은 효과를 얻는다.
 * - 제안 작업은 [scope]에서 돈다. 앱은 애플리케이션 수명의 scope를 넘겨 회전해도 요청이 이어지게 한다.
 */
class ProgressFlow private constructor(
    private val database: AppDatabase,
    private val provider: ActionSuggestionProvider,
    private val scope: CoroutineScope,
    initial: ProgressState,
) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<ProgressState> = _state.asStateFlow()
    private val serial = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var suggestionJob: Job? = null
    /** 결과 저장 실패로 DB에 pending이 남은 요청이다. 다음 성공한 명령에서 실패 상태도 저장한다. */
    private var unsavedSuggestionId: Long? = null
    /** 이번 실행에서 닫은 정보 부족 안내의 요청 ID다. 안내는 저장해 두므로 다시 열면 복구된다. 목표를 옮기면 지운다. */
    private var dismissedNoticeId: Long? = null

    /**
     * 사용자 명령 하나를 실행한다. 입력 초안을 먼저 저장한다(iOS `run(saving:)`).
     * 초안 저장에 실패하면 명령을 실행하지 않는다.
     * iOS와 달리 저장과 명령 사이에 제안 결과 적용이 끼어들 수 있다. 명령은 화면 상태를 다시 검사한다.
     */
    suspend fun run(drafts: Drafts? = null, command: suspend () -> Unit) {
        drafts?.let { save(it) }
        command()
    }

    private suspend fun save(drafts: Drafts) {
        drafts.supplementalText?.let { text ->
            val goalId = state.value.goal?.id
            if (drafts.supplementalGoalId != null && drafts.supplementalGoalId != goalId) return@let
            if (goalId != null && state.value.supplemental?.draftText != text) updateSupplementalDraft(text, goalId)
        }
        state.value.suggestionInput?.takeIf { drafts.requestId == null || drafts.requestId == it.requestId }?.let { input ->
            val criteria = (state.value.screen as? ProgressScreen.PreparingGoal)?.completionCriteria
            val (text, saved) = if (criteria != null) drafts.completionCriteria to (input.text ?: criteria) else drafts.answer to (input.text ?: "")
            if (text != null && text != saved) updateSuggestionInput(text, input.requestId)
        }
        if (state.value.screen == ProgressScreen.GoalInput) {
            drafts.goalInput?.takeIf { it != state.value.goalInput }?.let { updateGoalInput(it) }
        }
    }

    /**
     * 목표 하나를 선택한다. 이전 목표의 대기 요청은 중단하고 늦은 응답은 적용하지 않는다.
     * 각 목표의 행동·입력 초안·결과·진행 상태와 작성 중인 새 목표 입력은 그대로 남는다.
     * 같은 목표를 다시 선택해도 그 목표의 제안은 중단하지 않는다. 없는 목표는 [ProgressFlowException]을 던지고 아무것도 바꾸지 않는다.
     */
    suspend fun selectGoal(goalId: Long) = serially {
        if (state.value.goal?.id == goalId) return@serially
        perform(resetsDismissal = true) { db ->
            if (db.long("SELECT EXISTS (SELECT 1 FROM goal WHERE id = ?)", goalId) != 1L) fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            selectedGoalId(db)?.let { endPendingRequests(db, it, "interrupted") }
            db.setMetadata(SELECTED_GOAL_ID, goalId.toString())
            null
        }
        suggestionJob?.cancel()
    }

    /** 새 목표 입력으로 이동한다. 작성 중인 새 목표 입력은 따로 보존한다. 이전 목표의 대기 요청은 중단한다. */
    suspend fun startNewGoal() = serially {
        perform(resetsDismissal = true) { db ->
            selectedGoalId(db)?.let { endPendingRequests(db, it, "interrupted") }
            db.update("DELETE FROM app_metadata WHERE `key` = ?", SELECTED_GOAL_ID)
            null
        }
        suggestionJob?.cancel()
    }

    /**
     * 선택한 목표의 문구만 고친다. 완료 조건과 행동·입력·완료 기록은 유지한다.
     * [expectedGoalId]를 주면 화면이 보여 준 목표가 아직 선택한 목표일 때만 고친다. 다르면 아무것도 쓰지 않고 GOAL_NOT_FOUND를 던진다.
     * 문구가 바뀌었으므로 대기 요청과 답하지 않은 질문은 이전 문구에 대한 것이라 중단한다. 늦은 응답은 적용하지 않는다.
     */
    suspend fun editGoalStatement(text: String, expectedGoalId: Long? = null) = serially {
        val statement = nonempty(text) ?: fail(ProgressFlowException.Reason.EMPTY_GOAL)
        perform { db ->
            val goalId = selectedGoalId(db)?.takeIf { expectedGoalId == null || it == expectedGoalId }
                ?: fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            db.update("UPDATE goal SET statement = ?, updated_at = ? WHERE id = ?", statement, System.currentTimeMillis(), goalId)
            endPendingRequests(db, goalId, "interrupted")
            // 확인 중인 목표도 다시 열었을 때 고친 문구로 복구한다.
            db.string("SELECT value FROM app_metadata WHERE `key` = ?", "$GOAL_INPUT:$goalId")?.let { saved ->
                val input = gson.fromJson(saved, GoalInput::class.java).copy(statement = statement)
                db.update("UPDATE app_metadata SET value = ? WHERE `key` = ?", gson.toJson(input), "$GOAL_INPUT:$goalId")
            }
            db.update(
                "UPDATE suggestion_request SET status = 'interrupted' WHERE goal_id = ? AND status = 'applied' AND question IS NOT NULL AND answer IS NULL",
                goalId,
            )
            null
        }
        suggestionJob?.cancel()
    }

    /**
     * 선택한 목표의 수행을 중단한다. 행동·입력·결과·완료 기록은 보관한다. 대기 요청은 중단하고 늦은 응답은 적용하지 않는다.
     * [expectedGoalId]는 [editGoalStatement]와 같다. 화면이 보여 준 목표가 아니면 아무것도 쓰지 않는다.
     */
    suspend fun stopGoal(expectedGoalId: Long? = null) = serially {
        perform { db ->
            val goalId = selectedGoalId(db)?.takeIf { expectedGoalId == null || it == expectedGoalId }
                ?: fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            db.update("UPDATE goal SET status = 'stopped', updated_at = ? WHERE id = ?", System.currentTimeMillis(), goalId)
            endPendingRequests(db, goalId, "interrupted")
            null
        }
        suggestionJob?.cancel()
    }

    /**
     * 확인한 목표 하나만 삭제한다. 소속 행동·입력·완료·제안 요청은 외래 키로, 입력 초안·정보 부족 안내 메타데이터는 같은 트랜잭션에서 함께 지운다.
     * 다른 목표와 작성 중인 새 목표 입력은 남는다. 선택한 목표를 지우면 새 목표 입력으로 이동한다.
     * [confirmed]가 아니거나 없는 목표이면 [ProgressFlowException]을 던지고 아무것도 지우지 않는다.
     */
    suspend fun deleteGoal(goalId: Long, confirmed: Boolean = false) = serially {
        if (!confirmed) fail(ProgressFlowException.Reason.DELETION_NOT_CONFIRMED)
        val deletingSelected = state.value.goal?.id == goalId
        perform { db ->
            if (db.update("DELETE FROM goal WHERE id = ?", goalId) != 1) fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            db.update(
                "DELETE FROM app_metadata WHERE `key` IN (?, ?, ?)",
                "$GOAL_INPUT:$goalId", "$SUGGESTION_INPUT:$goalId", "$SUPPLEMENTAL_CONTEXT:$goalId",
            )
            if (selectedGoalId(db) == goalId) db.update("DELETE FROM app_metadata WHERE `key` = ?", SELECTED_GOAL_ID)
            null
        }
        if (deletingSelected) suggestionJob?.cancel()
    }

    /**
     * 기기의 모든 목표와 그 기록, 제출하지 않은 새 목표 입력과 보충 입력 메타데이터를 한 트랜잭션에서 지운다(iOS `deleteAllGoals`).
     * AI 전송 동의 없이도 쓸 수 있다. 대기 중인 제안은 취소하고, 이미 지난 요청의 늦은 결과는 적용하지 않는다.
     * [confirmed]가 아니면 [ProgressFlowException]을 던지고 아무것도 지우지 않는다. 지운 뒤에는 새 목표 입력 화면이다.
     */
    suspend fun deleteAllGoals(confirmed: Boolean = false) = serially {
        if (!confirmed) fail(ProgressFlowException.Reason.DELETION_NOT_CONFIRMED)
        perform(resetsDismissal = true) { db ->
            db.update("DELETE FROM goal")
            // 남는 키는 스키마 버전뿐이다. 목표별 키만이 아니라 새 목표 입력(`goal_input`)과 선택한 목표도 지운다.
            db.update(
                "DELETE FROM app_metadata WHERE `key` IN (?, ?) OR `key` LIKE ? OR `key` LIKE ? OR `key` LIKE ?",
                SELECTED_GOAL_ID, GOAL_INPUT, "$GOAL_INPUT:%", "$SUGGESTION_INPUT:%", "$SUPPLEMENTAL_CONTEXT:%",
            )
            null
        }
        suggestionJob?.cancel()
    }

    /** 제출하기 전의 입력도 그대로 저장한다. 입력 초안은 확인한 목표가 아니다. */
    suspend fun updateGoalInput(input: GoalInput) = serially { saveGoalInput(input) }

    private fun saveGoalInput(input: GoalInput) {
        if (state.value.screen != ProgressScreen.GoalInput) fail(ProgressFlowException.Reason.GOAL_INPUT_NOT_ACTIVE)
        database.write { db -> db.setMetadata(GOAL_INPUT, gson.toJson(input)) }
        _state.update { it.copy(goalInput = input) }
    }

    /** 확인 질문의 답과 수정 중인 완료 조건도 초안으로 보존한다. 이전 요청의 늦은 입력은 거부한다. */
    suspend fun updateSuggestionInput(text: String, requestId: Long) = serially {
        perform { db ->
            val goalId = selectedGoalId(db)
            if (goalId == null || loadSuggestionInput(db, goalId, loadScreen(db, goalId))?.requestId != requestId) {
                fail(ProgressFlowException.Reason.GOAL_NOT_READY)
            }
            db.setMetadata("$SUGGESTION_INPUT:$goalId", text)
            null
        }
    }

    /**
     * 보충 입력의 초안을 그대로 저장한다. 확인한 값은 바꾸지 않고 AI에 보내지 않는다. 선택한 목표가 [goalId]일 때만 저장한다.
     * UTF-8 32 KiB를 넘으면 [ProgressFlowException]을 던지고 저장하지 않는다.
     */
    suspend fun updateSupplementalDraft(text: String, goalId: Long) = serially {
        requireSupplementalSize(text)
        perform { db ->
            if (selectedGoalId(db) != goalId) fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            saveSupplementalContext(db, goalId, (loadSupplementalContext(db, goalId) ?: StoredSupplementalContext()).copy(draftText = text))
            null
        }
    }

    /**
     * 보충 입력을 확인해 저장한다. 초안은 비우고, 확인값이 바뀐 때만 목표 리비전을 올린다. 같은 값을 다시 확인해도 리비전은 그대로다.
     * 리비전이 오르면 대기 요청과 답하지 않은 질문은 이전 입력에 대한 것이라 중단하고 늦은 응답은 적용하지 않는다.
     * 저장만으로는 AI에 보내지 않는다. UTF-8 32 KiB를 넘으면 [ProgressFlowException]을 던지고 저장한 값과 초안을 그대로 둔다.
     */
    suspend fun confirmSupplementalContext(text: String, goalId: Long) = serially {
        requireSupplementalSize(text)
        var changed = false
        perform { db ->
            if (selectedGoalId(db) != goalId) fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            var context = loadSupplementalContext(db, goalId) ?: StoredSupplementalContext()
            if (context.confirmedText != text) {
                bumpRevision(db, goalId)
                endPendingRequests(db, goalId, "interrupted")
                context = context.copy(confirmedText = text, confirmedRevision = db.long("SELECT revision FROM goal WHERE id = ?", goalId)?.toInt())
                changed = true
            }
            saveSupplementalContext(db, goalId, context.copy(draftText = null))
            null
        }
        if (changed) suggestionJob?.cancel()
    }

    /**
     * 지금 DB 기준으로 '이 정보로 다시 제안'을 할 수 있는지다. 화면의 안내가 아직 마지막 요청의 안내이고, 확인해 저장한 내용이 있고,
     * 안내를 받은 입력과 지금 보낼 입력이 다를 때만 true다. 다른 흐름이 진행 상태를 바꿨으면 [state]보다 정확하다.
     */
    suspend fun canRequestWithNewInformation(): Boolean = serially {
        val notice = (state.value.screen as? ProgressScreen.InsufficientInfo)?.notice ?: return@serially false
        val goalId = state.value.goal?.id ?: return@serially false
        database.write { db -> canRepropose(db, goalId, notice.requestId) }
    }

    /**
     * 선택 입력을 검사해 저장한다. 확인용 요약만 요청한다. 너무 길면 목표를 만들지 않는다.
     * [draft]를 주면 검사 전에 초안으로 먼저 저장한다. 검사에 실패해도 초안은 남는다. 없으면 저장한 초안을 쓴다.
     */
    suspend fun prepareGoal(draft: GoalInput? = null) = serially {
        if (state.value.screen != ProgressScreen.GoalInput) fail(ProgressFlowException.Reason.GOAL_INPUT_NOT_ACTIVE)
        if (draft != null && draft != state.value.goalInput) saveGoalInput(draft)
        val input = state.value.goalInput
        val statement = input.statement.trim().ifEmpty { fail(ProgressFlowException.Reason.EMPTY_GOAL) }
        val links = input.materialLinks.lines().mapNotNull(::nonempty)
        val minutesText = input.availableMinutes.trim()
        val minutes = minutesText.toIntOrNull()
        val invalid = buildList {
            if (!links.all(CandidatePolicy::isWebLink)) add(GoalContextField.MATERIAL_LINKS)
            if (minutesText.isNotEmpty() && (minutes ?: 0) <= 0) add(GoalContextField.AVAILABLE_MINUTES)
        }
        if (invalid.isNotEmpty()) throw ProgressFlowException(ProgressFlowException.Reason.INVALID_GOAL_CONTEXT, invalid)
        val blocker = nonempty(input.blocker)
        if ((blocker?.toByteArray()?.size ?: 0) > ServerSuggestionProvider.BLOCKER_LIMIT) fail(ProgressFlowException.Reason.GOAL_BLOCKER_TOO_LONG)
        perform { db ->
            selectedGoalId(db)?.let { endPendingRequests(db, it, "interrupted") }
            val now = System.currentTimeMillis()
            val goalId = db.insert(
                """
                INSERT INTO goal (statement, deadline, current_state, blocker, materials, material_excerpt, available_minutes,
                                  completion_criteria, proposed_completion_criteria, is_confirmed, status, revision, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL, 0, 'active', 0, ?, ?)
                """,
                statement, nonempty(input.deadline), nonempty(input.currentState), blocker,
                gson.toJson(links), nonempty(input.materialExcerpt), minutes, now, now,
            )
            db.update("UPDATE app_metadata SET `key` = ? WHERE `key` = ?", "$GOAL_INPUT:$goalId", GOAL_INPUT)
            db.setMetadata(SELECTED_GOAL_ID, goalId.toString())
            insertRequest(db, goalId, SuggestionKind.GOAL_PREPARATION).also {
                // 실제 송신할 본문으로 잰다. 넘으면 예외로 트랜잭션을 되돌려 목표를 남기지 않는다.
                val size = try {
                    ServerSuggestionProvider.requestBody(it.request).size
                } catch (_: SuggestionException) {
                    fail(ProgressFlowException.Reason.GOAL_INPUT_TOO_LONG)
                }
                if (size > GOAL_INPUT_BODY_LIMIT) fail(ProgressFlowException.Reason.GOAL_INPUT_TOO_LONG)
            }
        }
    }

    /** 사용자가 확인한 완료 조건만 확정한다. 그 뒤 첫 행동을 요청한다. */
    suspend fun confirmGoal(completionCriteria: String) = serially {
        val screen = state.value.screen
        if (screen !is ProgressScreen.PreparingGoal || screen.completionCriteria == null || screen.problem != null) {
            fail(ProgressFlowException.Reason.GOAL_NOT_READY)
        }
        val criteria = nonempty(completionCriteria) ?: fail(ProgressFlowException.Reason.GOAL_NOT_READY)
        perform { db ->
            val goalId = selectedGoalId(db) ?: fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            val changed = db.update(
                "UPDATE goal SET completion_criteria = ?, is_confirmed = 1, proposed_completion_criteria = NULL " +
                    "WHERE id = ? AND NOT is_confirmed AND proposed_completion_criteria IS NOT NULL",
                criteria, goalId,
            )
            if (changed != 1) fail(ProgressFlowException.Reason.GOAL_NOT_READY)
            db.update("DELETE FROM app_metadata WHERE `key` = ?", "$GOAL_INPUT:$goalId")
            bumpRevision(db, goalId)
            insertRequest(db, goalId, SuggestionKind.FIRST_ACTION).also {
                // 확정한 완료 조건은 고칠 수 없다. 보낼 수 없으면 예외로 트랜잭션을 되돌려 확인 화면에 남긴다.
                if (!isSendable(it.request)) fail(ProgressFlowException.Reason.COMPLETION_CRITERIA_TOO_LONG)
            }
        }
    }

    /** 목표의 확인 질문 하나에 답한다. 답은 원래 질문과 함께 목표 맥락으로 보존한다. */
    suspend fun answerGoalQuestion(text: String) = serially {
        val screen = state.value.screen
        if (screen !is ProgressScreen.PreparingGoal || screen.question == null || screen.completionCriteria != null || screen.problem != null) {
            fail(ProgressFlowException.Reason.GOAL_NOT_READY)
        }
        val answer = nonempty(text) ?: fail(ProgressFlowException.Reason.EMPTY_ANSWER)
        perform { db ->
            val goalId = selectedGoalId(db) ?: fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            val changed = db.update(
                "UPDATE suggestion_request SET answer = ? WHERE id = (SELECT MAX(id) FROM suggestion_request WHERE goal_id = ?) " +
                    "AND kind = ? AND question IS NOT NULL AND answer IS NULL AND status = 'applied'",
                answer, goalId, SuggestionKind.GOAL_PREPARATION.raw,
            )
            if (changed != 1) fail(ProgressFlowException.Reason.GOAL_NOT_READY)
            bumpRevision(db, goalId)
            insertRequest(db, goalId, SuggestionKind.GOAL_PREPARATION)
        }
    }

    /** 입력 초안을 그대로 자동 저장한다. 결과나 완료 기록으로 바꾸지 않는다. 지금 보이는 현재 행동에만 저장한다. */
    suspend fun updateDraft(text: String, actionId: Long) = serially {
        perform { db ->
            requireCurrentAction(db, actionId)
            val draftId = db.long("SELECT id FROM action_note WHERE action_id = ? AND is_draft", actionId)
            val now = System.currentTimeMillis()
            // 행동당 초안 하나는 트리거로 지킨다. 트리거에는 UPSERT가 닿지 않아 읽은 뒤 고치거나 넣는다.
            if (draftId == null) {
                db.insert("INSERT INTO action_note (action_id, body, is_draft, updated_at) VALUES (?, ?, 1, ?)", actionId, text, now)
            } else {
                db.update("UPDATE action_note SET body = ?, updated_at = ? WHERE id = ?", text, now, draftId)
            }
            null
        }
    }

    /** 사용자가 남긴 행동 결과를 기록하고 입력 초안을 비운다. 행동을 완료하지 않는다. */
    suspend fun recordResult(text: String, actionId: Long) = serially {
        if (text.isBlank()) fail(ProgressFlowException.Reason.EMPTY_RESULT)
        perform { db ->
            requireCurrentAction(db, actionId)
            db.insert("INSERT INTO action_note (action_id, body, is_draft, updated_at) VALUES (?, ?, 0, ?)", actionId, text, System.currentTimeMillis())
            db.update("DELETE FROM action_note WHERE action_id = ? AND is_draft", actionId)
            null
        }
    }

    /** 사라지는 카드에 늦게 들어온 입력이 다른 카드나 목표에 저장되지 않게 한다. */
    private fun requireCurrentAction(db: SupportSQLiteDatabase, actionId: Long) {
        val goalId = selectedGoalId(db)
        if ((state.value.screen as? ProgressScreen.CurrentAction)?.card?.id != actionId || goalId == null ||
            db.long("SELECT EXISTS (SELECT 1 FROM action WHERE id = ? AND goal_id = ? AND status = 'current')", actionId, goalId) != 1L
        ) {
            fail(ProgressFlowException.Reason.ACTION_NOT_CURRENT)
        }
    }

    /** 현재 행동만 완료한다. 이미 완료한 행동이나 지금 보이지 않는 행동에 대한 호출은 무시한다. */
    suspend fun complete(actionId: Long) = serially {
        if ((state.value.screen as? ProgressScreen.CurrentAction)?.card?.id != actionId) return@serially
        perform { db ->
            if (db.update("UPDATE action SET status = 'done' WHERE id = ? AND status = 'current'", actionId) != 1) return@perform null
            val goalId = db.long("SELECT goal_id FROM action WHERE id = ?", actionId) ?: return@perform null
            db.insert("INSERT INTO completion (action_id, completed_at) VALUES (?, ?)", actionId, System.currentTimeMillis())
            bumpRevision(db, goalId)
            // 다른 종류의 대기 요청은 이전 상태에 대한 요청이다. 완료를 막지 않도록 끝낸다.
            endPendingRequests(db, goalId, "interrupted")
            insertRequest(db, goalId, SuggestionKind.NEXT_ACTION)
        }
    }

    /**
     * 현재 행동보다 쉬운 행동 하나를 바로 요청한다. 질문을 먼저 하지 않는다. 기다리는 중이면 무시한다.
     * [actionId]를 주면 그 행동이 지금 보이는 현재 행동일 때만 실행한다. 화면은 누른 카드의 ID를 넘긴다.
     */
    suspend fun makeSmaller(actionId: Long? = null) = serially {
        val screen = state.value.screen
        if (screen !is ProgressScreen.CurrentAction || screen.smaller == SmallerStatus.Waiting) return@serially
        if (actionId != null && screen.card.id != actionId) return@serially
        var tooLarge = false
        perform { db ->
            val goalId = selectedGoalId(db) ?: return@perform null
            val latestId = db.long("SELECT MAX(id) FROM suggestion_request WHERE goal_id = ?", goalId)
            // 결과 저장에 실패해 pending으로 남은 요청을 끝낸다. 늦게 온 결과는 적용하지 않는다.
            endPendingRequests(db, goalId, "interrupted")
            // 실패한 더 작게의 '다시 시도'다. 그 요청이 새 정보로 다시 제안한 것이었으면 확인값을 다시 담는다. 일반 '더 작게'는 빈 값이다.
            if (screen.smaller is SmallerStatus.Problem) insertRetry(db, goalId, SuggestionKind.SMALLER, latestId) { tooLarge = true }
            else insertRequest(db, goalId, SuggestionKind.SMALLER)
        }
        // 안내로 돌아간 상태를 저장한 뒤 이유를 알린다.
        if (tooLarge) fail(ProgressFlowException.Reason.SUPPLEMENTAL_REQUEST_TOO_LARGE)
    }

    /**
     * 실제 질문의 답을 원래 요청에 저장하고 같은 종류를 한 번 요청한다. 더 작게의 답만 막힘으로 확정한다.
     * 이 요청에는 확인한 보충 내용도 담는다. 그 수동 재시도도 다시 담는다.
     * [requestId]를 주면 그 요청의 질문일 때만 저장한다. 화면은 '답하기'를 누른 순간 보던 질문의 요청 ID를 넘긴다.
     * 그사이 다음 질문이 먼저 적용됐으면 앞 질문의 답은 저장하지 않고 새 질문과 막힘 원인도 바꾸지 않는다(#424).
     */
    suspend fun answerQuestion(text: String, requestId: Long? = null) = serially {
        val screen = state.value.screen
        if (screen !is ProgressScreen.ActionQuestion && (screen as? ProgressScreen.CurrentAction)?.smaller !is SmallerStatus.Question) return@serially
        if (requestId != null && requestId != state.value.suggestionInput?.requestId) return@serially
        val answer = nonempty(text) ?: fail(ProgressFlowException.Reason.EMPTY_ANSWER)
        val input = state.value.suggestionInput ?: fail(ProgressFlowException.Reason.GOAL_NOT_READY)
        perform { db ->
            val goalId = selectedGoalId(db)
            val kind = goalId?.takeIf { loadSuggestionInput(db, it, loadScreen(db, it))?.requestId == input.requestId }?.let {
                SuggestionKind.of(
                    db.string(
                        "SELECT r.kind FROM suggestion_request r JOIN goal g ON g.id = r.goal_id WHERE r.id = ? AND r.goal_id = ? " +
                            "AND r.goal_revision = g.revision AND r.status = 'applied' AND r.question IS NOT NULL AND r.answer IS NULL " +
                            "AND g.status = 'active'",
                        input.requestId, it,
                    ),
                )
            }
            if (goalId == null || kind == null || kind == SuggestionKind.GOAL_PREPARATION) fail(ProgressFlowException.Reason.GOAL_NOT_READY)
            if (kind == SuggestionKind.SMALLER) db.update("UPDATE goal SET blocker = ? WHERE id = ?", answer, goalId)
            db.update("UPDATE suggestion_request SET answer = ? WHERE id = ?", answer, input.requestId)
            bumpRevision(db, goalId)
            // 질문에 답하는 요청에는 확인한 보충 내용도 담는다. 같은 요청의 수동 재시도도 다시 담도록 기록한다.
            // 확인값 때문에 본문 상한을 넘으면 답이 막다른 길에 놓이지 않도록 확인값 없이 보낸다(질문 화면에는 확인값을 줄일 곳이 없다).
            val revision = db.long("SELECT revision FROM goal WHERE id = ?", goalId)?.toInt() ?: fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            val confirmed = loadSupplementalContext(db, goalId)?.confirmedText.orEmpty()
                .takeIf { it.isNotBlank() && isSendable(makeRequest(db, goalId, revision, kind, it)) }.orEmpty()
            insertRequest(db, goalId, kind, confirmed).also {
                // 보낼 수 없는 답은 저장하지 않는다. 예외로 트랜잭션을 되돌린다.
                try {
                    ServerSuggestionProvider.requestBody(it.request)
                } catch (_: SuggestionException) {
                    fail(ProgressFlowException.Reason.ANSWER_EXCEEDS_REQUEST_LIMIT)
                }
                if (confirmed.isNotBlank()) markReproposal(db, goalId, it.id)
            }
        }
    }

    /**
     * 분할 직전 행동을 현재 행동으로 되돌린다. 작은 행동은 보류로 남긴다. 행동 결과는 지우지 않는다.
     * [actionId]를 주면 그 행동이 지금 보이는 현재 행동일 때만 되돌린다.
     */
    suspend fun undoSplit(actionId: Long? = null) = serially {
        val card = (state.value.screen as? ProgressScreen.CurrentAction)?.card ?: return@serially
        if (actionId != null && card.id != actionId) return@serially
        val origin = card.origin ?: return@serially
        perform { db ->
            val goalId = selectedGoalId(db) ?: return@perform null
            if (db.update("UPDATE action SET status = 'deferred' WHERE id = ? AND status = 'current'", card.id) != 1) return@perform null
            if (db.update("UPDATE action SET status = 'current' WHERE id = ? AND status = 'split'", origin.id) != 1) {
                fail(ProgressFlowException.Reason.SPLIT_SOURCE_NOT_FOUND)
            }
            bumpRevision(db, goalId)
            // 작은 행동에 대한 대기 요청은 이전 상태에 대한 요청이다.
            endPendingRequests(db, goalId, "interrupted")
            null
        }
        // 되돌린 뒤 결과를 버릴 공급자 작업은 취소한다.
        if ((state.value.screen as? ProgressScreen.CurrentAction)?.card?.id == origin.id) suggestionJob?.cancel()
    }

    /**
     * 현재 행동을 보류하고 대체 행동을 요청한다. 완료 기록을 만들지 않고 행동 결과를 지우지 않는다.
     * [actionId]를 주면 그 행동이 지금 보이는 현재 행동일 때만 보류한다.
     */
    suspend fun deferAction(actionId: Long? = null) = serially {
        val card = (state.value.screen as? ProgressScreen.CurrentAction)?.card ?: return@serially
        if (actionId != null && card.id != actionId) return@serially
        perform { db ->
            val goalId = selectedGoalId(db) ?: return@perform null
            if (db.update("UPDATE action SET status = 'deferred' WHERE id = ? AND goal_id = ? AND status = 'current'", card.id, goalId) != 1) {
                return@perform null
            }
            bumpRevision(db, goalId)
            // 보류한 행동에 대한 대기 요청은 이전 상태에 대한 요청이다.
            endPendingRequests(db, goalId, "interrupted")
            insertRequest(db, goalId, SuggestionKind.REPLACEMENT)
        }
    }

    /**
     * 보류한 행동 하나를 현재 행동으로 되돌린다. 현재 행동이 있으면 그 행동을 보류한다.
     * 재개를 선행 조건 해결로 기록하지 않는다. 재개할 행동이 없으면 [ProgressFlowException]을 던지고 아무것도 바꾸지 않는다.
     */
    suspend fun resume(actionId: Long) = serially {
        val screen = state.value.screen
        if (screen !is ProgressScreen.CurrentAction && screen !is ProgressScreen.OnHold) return@serially
        perform { db ->
            val goalId = selectedGoalId(db) ?: return@perform null
            // 현재 행동이 하나뿐이어야 하므로 먼저 보류한다. 재개할 행동이 없으면 던져서 되돌린다.
            db.update("UPDATE action SET status = 'deferred' WHERE goal_id = ? AND status = 'current' AND id != ?", goalId, actionId)
            if (db.update("UPDATE action SET status = 'current' WHERE id = ? AND goal_id = ? AND status = 'deferred'", actionId, goalId) != 1) {
                fail(ProgressFlowException.Reason.DEFERRED_ACTION_NOT_FOUND)
            }
            bumpRevision(db, goalId)
            endPendingRequests(db, goalId, "interrupted")
            null
        }
        // 재개한 뒤 결과를 버릴 공급자 작업은 취소한다.
        if ((state.value.screen as? ProgressScreen.CurrentAction)?.card?.id == actionId) suggestionJob?.cancel()
    }

    /**
     * 실패·중단·취소한 제안과 대체 후보가 없는 보류 중 화면만 다시 요청한다. 기다리는 중이면 무시한다.
     * 정보 부족 안내에서는 확인해 저장한 새 정보로 원래 요청 종류를 한 번 이어간다(iOS `retrySuggestion`). 초안은 보내지 않는다.
     * 새 정보가 없거나 공백뿐이거나 되돌렸거나, 안내가 이미 지난 요청의 것이면 아무것도 보내지 않는다.
     * 보낼 전체 내용이 상한을 넘으면 [ProgressFlowException]을 던지고 저장한 내용·초안·안내를 그대로 둔다.
     * 확인값은 이 재제안, 질문의 답([answerQuestion]), 그 수동 재시도(마지막 요청이 그런 요청일 때의 실패 화면 재시도)에만 담는다. 그 밖의 요청에는 담지 않는다.
     * 재시도에서 확인값이 커져 보낼 수 없으면 그 재제안 요청을 거두고 안내로 돌아가 확인값을 줄이게 한다(완료 기록·확인값·초안은 그대로). 질문의 답 뒤 재시도처럼 돌아갈 안내가 없으면 확인값 없이 보낸다.
     */
    suspend fun retrySuggestion(expectedGoalId: Long? = null, expectedNoticeId: Long? = null) = serially {
        val screen = state.value.screen
        if (screen is ProgressScreen.InsufficientInfo) {
            val goalId = state.value.goal?.id ?: return@serially
            // 누른 뒤 목표나 안내가 바뀌었으면 다른 목표의 새 정보를 보내지 않는다.
            if (expectedGoalId != null && expectedGoalId != goalId) return@serially
            if (expectedNoticeId != null && expectedNoticeId != screen.notice.requestId) return@serially
            perform { db ->
                if (!canRepropose(db, goalId, screen.notice.requestId)) return@perform null
                // 확인값은 이 명시적 재제안에 담는다. 이 요청과 그 수동 재시도를 재제안으로 기록한다.
                val confirmed = loadSupplementalContext(db, goalId)?.confirmedText.orEmpty()
                insertRequest(db, goalId, screen.notice.requestKind, confirmed).also { requireSendable(it); markReproposal(db, goalId, it.id) }
            }
            return@serially
        }
        if (screen.problem == null && (screen as? ProgressScreen.OnHold)?.status != HoldStatus.NoAction) return@serially
        var tooLarge = false
        perform { db ->
            val goalId = selectedGoalId(db) ?: return@perform null
            val (latestId, latest) = db.query(
                "SELECT id, kind FROM suggestion_request WHERE goal_id = ? ORDER BY id DESC LIMIT 1", goalId,
            ) { it.getLong(0) to SuggestionKind.of(it.getString(1)) }.firstOrNull() ?: (null to null)
            // 결과 저장에 실패해 pending으로 남은 요청을 끝낸다. 늦게 온 결과는 적용하지 않는다.
            endPendingRequests(db, goalId, "interrupted")
            // 첫 행동·다음 행동은 같은 종류로 다시 요청해 분할 원본 문맥을 유지한다.
            // 그 밖에는 현재 행동이 없을 때 대체 요청이다. 모든 요청은 보류한 행동을 제외한다.
            val kind = when (latest) {
                SuggestionKind.GOAL_PREPARATION -> SuggestionKind.GOAL_PREPARATION
                SuggestionKind.FIRST_ACTION, SuggestionKind.NEXT_ACTION, null ->
                    if (hasCompletion(db, goalId)) SuggestionKind.NEXT_ACTION else SuggestionKind.FIRST_ACTION
                SuggestionKind.SMALLER, SuggestionKind.REPLACEMENT -> SuggestionKind.REPLACEMENT
            }
            insertRetry(db, goalId, kind, latestId) { tooLarge = true }
        }
        // 안내로 돌아간 상태를 저장한 뒤 이유를 알린다.
        if (tooLarge) fail(ProgressFlowException.Reason.SUPPLEMENTAL_REQUEST_TOO_LARGE)
    }

    /**
     * 실패 화면의 수동 재시도 요청을 만든다. 새 정보로 다시 제안한 요청([latestId]가 그 요청 ID일 때)의 재시도만 확인값을 다시 담고,
     * 그 밖의 요청에는 담지 않는다. 더 작게의 수동 재시도도 같다(일반 '더 작게'는 [latestId]가 재제안이 아니므로 빈 값이다).
     * 확인값이 커져 보낼 수 없으면 실패한 재제안 요청을 거두고 안내로 돌아가 [onTooLarge]를 부른다. 이때 null을 돌려준다.
     * 안내 뒤에 정상으로 끝난 요청이 끼어 있어 돌아갈 수 없으면 확인값 없이 보낸다.
     */
    private fun insertRetry(db: SupportSQLiteDatabase, goalId: Long, kind: SuggestionKind, latestId: Long?, onTooLarge: () -> Unit): PendingSuggestion? {
        val context = loadSupplementalContext(db, goalId)
        val confirmed = context?.confirmedText.orEmpty().takeIf { context?.reproposalRequestId == latestId && kind != SuggestionKind.GOAL_PREPARATION }.orEmpty()
        if (confirmed.isBlank()) return insertRequest(db, goalId, kind)
        val revision = db.long("SELECT revision FROM goal WHERE id = ?", goalId)?.toInt() ?: fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
        if (!isSendable(makeRequest(db, goalId, revision, kind, confirmed))) {
            // 목표 문구를 늘려 확인값을 더는 보낼 수 없다. 실패 화면에는 확인값을 줄일 곳이 없으므로 재제안 요청을 거두고
            // 정보 부족 안내로 돌아가 '추가로 알려줄 내용'에서 줄이게 한다. 완료 기록과 확인값·초안은 그대로다.
            // 안내 뒤에 정상으로 끝난 요청(질문 등)이 끼어 있으면 돌아갈 안내가 없다. 그때는 막다른 길을 피해 확인값 없이 다시 보낸다.
            val noticeId = context?.lastNotice?.requestId
            if (noticeId == null || !withdrawReproposal(db, goalId, noticeId)) return insertRequest(db, goalId, kind)
            onTooLarge()
            return null
        }
        return insertRequest(db, goalId, kind, confirmed).also { markReproposal(db, goalId, it.id) }
    }

    /** 기다리는 중인 제안만 취소한다. 취소는 공급자 코루틴까지 전달하고, 그 뒤 도착한 결과는 적용하지 않는다. */
    suspend fun cancelSuggestion() = serially {
        if (!state.value.screen.isWaitingForSuggestion) return@serially
        perform { db ->
            selectedGoalId(db)?.let { endPendingRequests(db, it, "cancelled") }
            null
        }
        suggestionJob?.cancel()
    }

    /**
     * 더 작게 요청의 정보 부족 안내를 닫고 현재 미완료 행동으로 돌아간다. 안내는 보존하므로 다시 열면 복구된다.
     * 다른 종류의 안내는 닫지 않는다. 화면은 목표 목록을 연다.
     */
    suspend fun dismissInformationNotice() = serially {
        val notice = (state.value.screen as? ProgressScreen.InsufficientInfo)?.notice?.takeIf { it.requestKind == SuggestionKind.SMALLER }
            ?: return@serially
        val restored = database.write { db -> loadState(db, hidingNotice = notice.requestId) }
        if (restored.screen !is ProgressScreen.CurrentAction) return@serially
        dismissedNoticeId = notice.requestId
        _state.value = restored
    }

    /** 진행 중인 제안 요청이 끝날 때까지 기다린다. 테스트에서 쓴다. */
    internal suspend fun awaitSuggestion() {
        suggestionJob?.join()
    }

    // 제안 요청

    private class PendingSuggestion(val id: Long, val goalId: Long, val revision: Int, val request: SuggestionRequest)

    private suspend fun <T> serially(block: () -> T): T = withContext(serial) { block() }

    /**
     * [resetsDismissal]이면 목표를 옮기는 명령이다. 닫은 안내를 숨기지 않고 상태를 읽고, 커밋에 성공한 뒤에만 닫힘 상태를 지운다.
     * 그래야 옮겨 온 목표의 보존한 안내가 바로 복구되고, 쓰기에 실패하면 닫힘 상태가 그대로 남는다.
     */
    private fun perform(resetsDismissal: Boolean = false, command: (SupportSQLiteDatabase) -> PendingSuggestion?) {
        val failedId = unsavedSuggestionId
        val (pending, state) = database.write { db ->
            failedId?.let {
                db.update(
                    "UPDATE suggestion_request SET status = 'failed', failure_reason = ? WHERE id = ? AND status = 'pending'",
                    SuggestionFailure.FAILED.raw, it,
                )
            }
            command(db) to loadState(db, if (resetsDismissal) null else dismissedNoticeId)
        }
        if (resetsDismissal) dismissedNoticeId = null
        unsavedSuggestionId = null
        _state.value = state
        pending?.let(::start)
    }

    private fun start(pending: PendingSuggestion) {
        suggestionJob?.cancel()
        suggestionJob = scope.launch {
            val outcome = try {
                Result.success(provider.suggest(pending.request))
            } catch (error: CancellationException) {
                // 공급자 안의 시간 제한 등 이 작업의 취소가 아닌 취소 예외는 실패로 끝내 요청이 pending으로 남지 않게 한다.
                ensureActive()
                Result.failure(SuggestionException(SuggestionFailure.FAILED))
            } catch (error: SuggestionException) {
                Result.failure(error)
            } catch (_: Exception) {
                Result.failure(SuggestionException(SuggestionFailure.FAILED))
            }
            withContext(serial) { finish(pending, outcome) }
        }
    }

    private fun finish(pending: PendingSuggestion, outcome: Result<SuggestionCandidate>) {
        try {
            _state.value = database.write { db ->
                apply(db, pending, outcome)
                loadState(db, dismissedNoticeId)
            }
        } catch (error: Exception) {
            // 예외 메시지에는 원문이 담길 수 있어 클래스 이름만 남긴다.
            Log.e(TAG, "Suggestion result was not saved: ${error.javaClass.simpleName}")
            unsavedSuggestionId = pending.id
            val failed = SuggestionProblem.Failure(SuggestionFailure.FAILED)
            _state.update {
                it.copy(
                    screen = when (val screen = it.screen) {
                        is ProgressScreen.PreparingGoal -> if (screen == ProgressScreen.PreparingGoal(null, null, null)) screen.copy(problem = failed) else screen
                        is ProgressScreen.AwaitingFirstAction -> if (screen.problem == null) screen.copy(problem = failed) else screen
                        is ProgressScreen.AwaitingNextAction -> if (screen.problem == null) screen.copy(problem = failed) else screen
                        is ProgressScreen.CurrentAction ->
                            if (screen.smaller == SmallerStatus.Waiting) screen.copy(smaller = SmallerStatus.Problem(failed)) else screen
                        is ProgressScreen.OnHold -> if (screen.status == HoldStatus.Waiting) screen.copy(status = HoldStatus.Problem(failed)) else screen
                        else -> screen
                    },
                )
            }
        }
    }

    companion object {
        private const val TAG = "Smallnext"
        private const val GOAL_INPUT = "goal_input"
        private const val SUGGESTION_INPUT = "suggestion_input"
        private const val SELECTED_GOAL_ID = "selected_goal_id"
        private const val SUPPLEMENTAL_CONTEXT = "supplemental_context"
        private const val UNSUITABLE = "unsuitable"

        /**
         * 행동 `a`와 그 분할 원본 `p`가 카드의 `origin`·다음 행동 맥락·분할 원본 목록에서 관계로 인정되는 조건이다.
         * 원본이 `split`이고 `a`가 원본의 가장 최근 분할일 때만 인정한다. 되돌려 보류한 작은 행동(원본에 더 새로운
         * 분할이 있는 경우)과 보류·완료한 원본은 뺀다. 세 조회가 같은 기준을 쓰도록 한곳에 둔다.
         */
        private const val SPLIT_SOURCE_LINK =
            "p.status = 'split' AND NOT EXISTS (SELECT 1 FROM action n WHERE n.split_from_id = p.id AND n.id > a.id)"
        private val gson = Gson()
        private val stringList = object : TypeToken<List<String>>() {}.type

        /** 대기 중이던 요청은 앱 종료·프로세스 회수로 끝나지 않은 요청이다. `interrupted`로 바꾼다. */
        suspend fun open(database: AppDatabase, provider: ActionSuggestionProvider, scope: CoroutineScope): ProgressFlow {
            val state = withContext(Dispatchers.IO) {
                database.write { db ->
                    db.update("UPDATE suggestion_request SET status = 'interrupted' WHERE status = 'pending'")
                    loadState(db)
                }
            }
            return ProgressFlow(database, provider, scope, state)
        }

        private fun fail(reason: ProgressFlowException.Reason): Nothing = throw ProgressFlowException(reason)

        private const val SUPPLEMENTAL_LIMIT = 32 * 1024

        /**
         * 목표 입력에서 받는 목표 준비 요청 본문의 상한이다. 요청 상한 32 KiB보다 작다.
         * 저장한 목표의 맥락은 고칠 수 없으므로, 뒤 요청에 더해질 완료 조건·답·기록의 자리를 남긴다.
         */
        private const val GOAL_INPUT_BODY_LIMIT = 24 * 1024

        private fun requireSupplementalSize(text: String) {
            if (text.toByteArray().size > SUPPLEMENTAL_LIMIT) fail(ProgressFlowException.Reason.SUPPLEMENTAL_CONTEXT_TOO_LARGE)
        }

        /** 보충 내용을 더한 요청이 실제 송신 본문의 상한을 넘으면 던진다. 공급자를 부르기 전에 막는다. */
        private fun requireSendable(pending: PendingSuggestion) {
            if (!isSendable(pending.request)) fail(ProgressFlowException.Reason.SUPPLEMENTAL_REQUEST_TOO_LARGE)
        }

        private fun isSendable(request: SuggestionRequest): Boolean =
            try {
                ServerSuggestionProvider.requestBody(request)
                true
            } catch (_: SuggestionException) {
                false
            }

        /**
         * 정보 부족 안내([noticeId])에서 새 정보로 원래 요청을 다시 보낼 수 있는지다(iOS `canRepropose`).
         * 선택한 활성 목표의 마지막 요청이 그 안내이고 정상으로 끝났으며, 행동 맥락이 안내를 받은 때와 같은 종류이고,
         * 확인해 저장한 내용이 비어 있지 않고, 정규화한 확인값이 안내를 받은 요청에 담아 보낸 값과 다를 때만 true다.
         * 담아 보낸 값을 모르는 이전 안내는 지금 보낼 입력의 지문이 안내를 받은 입력의 지문과 다른지로 정한다.
         */
        private fun canRepropose(db: SupportSQLiteDatabase, goalId: Long, noticeId: Long): Boolean {
            if (selectedGoalId(db) != goalId) return false
            val revision = db.long("SELECT revision FROM goal WHERE id = ? AND is_confirmed = 1 AND status = 'active'", goalId)?.toInt() ?: return false
            val context = loadSupplementalContext(db, goalId) ?: return false
            if (context.confirmedText.isBlank()) return false
            val notice = context.lastNotice?.takeIf { it.requestId == noticeId }?.toNotice() ?: return false
            val latest = db.query(
                "SELECT id, kind, status FROM suggestion_request WHERE goal_id = ? ORDER BY id DESC LIMIT 1", goalId,
            ) { Triple(it.getLong(0), it.getString(1), it.getString(2)) }.firstOrNull() ?: return false
            if (latest.first != notice.requestId || latest.second != notice.requestKind.raw || latest.third != "applied") return false
            if (!validActionContext(db, goalId, notice.requestKind)) return false
            if (notice.requestKind == SuggestionKind.SMALLER) {
                val originalId = notice.currentActionId ?: return false
                if (db.long("SELECT id FROM action WHERE goal_id = ? AND status = 'current'", goalId) != originalId) return false
            }
            val sent = notice.supplementalText
                ?: return ServerSuggestionProvider.inputFingerprint(makeRequest(db, goalId, revision, notice.requestKind, context.confirmedText)) != notice.inputFingerprint
            return ServerSuggestionProvider.normalizedText(context.confirmedText) != sent
        }

        /** 안내를 받은 요청 종류가 지금 진행 상태에서도 그대로 이어갈 수 있는 요청인지다. */
        private fun validActionContext(db: SupportSQLiteDatabase, goalId: Long, kind: SuggestionKind): Boolean {
            val hasCurrent = db.long("SELECT EXISTS (SELECT 1 FROM action WHERE goal_id = ? AND status = 'current')", goalId) == 1L
            return when (kind) {
                SuggestionKind.GOAL_PREPARATION -> false
                SuggestionKind.FIRST_ACTION -> db.long("SELECT COUNT(*) FROM action WHERE goal_id = ?", goalId) == 0L
                SuggestionKind.SMALLER -> hasCurrent
                SuggestionKind.NEXT_ACTION -> !hasCurrent && hasCompletion(db, goalId)
                SuggestionKind.REPLACEMENT -> !hasCurrent && deferredCards(db, goalId).isNotEmpty()
            }
        }

        private fun nonempty(text: String) = text.trim().ifEmpty { null }

        /**
         * 요청이 아직 `pending`이고 목표 리비전이 같을 때만 결과를 적용한다. 리비전이 바뀐 요청은 `interrupted`로 끝낸다.
         * 정보 부족 안내는 같은 트랜잭션에서 목표별 메타데이터에 저장하고 요청을 `applied`로 끝낸다. 행동·완료·보류·중단을 만들지 않는다.
         */
        private fun apply(db: SupportSQLiteDatabase, pending: PendingSuggestion, outcome: Result<SuggestionCandidate>) {
            val (status, revision) = db.query(
                "SELECT r.status, g.revision FROM suggestion_request r JOIN goal g ON g.id = r.goal_id WHERE r.id = ?",
                pending.id,
            ) { it.getString(0) to it.getInt(1) }.firstOrNull() ?: return
            if (status != "pending") return
            if (revision != pending.revision || selectedGoalId(db) != pending.goalId ||
                db.long("SELECT MAX(id) FROM suggestion_request WHERE goal_id = ?", pending.goalId) != pending.id
            ) {
                return finishRequest(db, pending.id, "interrupted", null)
            }
            val proposed = outcome.getOrElse {
                return finishRequest(db, pending.id, "failed", (it as SuggestionException).failure.raw)
            }
            val isSmaller = pending.request.kind == SuggestionKind.SMALLER
            var action = when (val candidate = CandidatePolicy.accept(proposed, pending.request)) {
                is SuggestionCandidate.GoalSummary -> {
                    db.update("UPDATE goal SET proposed_completion_criteria = ? WHERE id = ? AND NOT is_confirmed", candidate.criteria, pending.goalId)
                    return finishRequest(db, pending.id, "applied", null)
                }
                is SuggestionCandidate.Question -> {
                    // 이미 답한 질문은 다시 묻지 않는다.
                    val answered = db.long(
                        "SELECT EXISTS (SELECT 1 FROM suggestion_request WHERE goal_id = ? AND question = ? AND answer IS NOT NULL)",
                        pending.goalId, candidate.question,
                    ) == 1L
                    if (answered) return finishRequest(db, pending.id, "failed", UNSUITABLE)
                    db.update("UPDATE suggestion_request SET status = 'applied', question = ? WHERE id = ?", candidate.question, pending.id)
                    return
                }
                is SuggestionCandidate.Action -> candidate.action
                is SuggestionCandidate.MinimalAction -> candidate.action
                // 보류 중 화면을 보여준다. 정책은 대체 요청의 후보 없음만 받는다.
                SuggestionCandidate.NoAction -> return finishRequest(db, pending.id, "applied", null)
                is SuggestionCandidate.InsufficientInfo -> {
                    val notice = StoredNotice(
                        requestId = pending.id,
                        requestKind = pending.request.kind.raw,
                        goalRevision = pending.revision,
                        inputFingerprint = ServerSuggestionProvider.inputFingerprint(pending.request),
                        reason = candidate.reason,
                        receivedAt = System.currentTimeMillis(),
                        currentActionId = db.long("SELECT id FROM action WHERE goal_id = ? AND status = 'current'", pending.goalId),
                        supplementalText = ServerSuggestionProvider.normalizedText(pending.request.supplementalText),
                    )
                    saveSupplementalContext(db, pending.goalId, (loadSupplementalContext(db, pending.goalId) ?: StoredSupplementalContext()).copy(lastNotice = notice))
                    return finishRequest(db, pending.id, "applied", null)
                }
                null -> return finishRequest(db, pending.id, "failed", UNSUITABLE)
            }
            // 분할 원본은 내용을 바꾸지 않고 `split`으로 남긴다. 남은 범위와 목표의 완료 조건을 유지한다.
            var sourceId: Long? = null
            if (isSmaller) {
                val source = db.query(
                    "SELECT id, target_name, target_description, material_links FROM action WHERE goal_id = ? AND status = 'current'",
                    pending.goalId,
                ) { listOf(it.getLong(0), it.optString(1), it.optString(2), it.getString(3)) }.firstOrNull()
                    ?: return finishRequest(db, pending.id, "interrupted", null)
                sourceId = source[0] as Long
                val (name, description, links) = Triple(source[1] as String?, source[2] as String?, source[3] as String)
                // 같은 작업을 나눈 행동에서 생략한 대상 정보는 분할 원본의 정보를 유지한다.
                if (action.targetName == null) action = action.copy(targetName = name)
                if (action.targetName == name) {
                    action = action.copy(
                        targetDescription = action.targetDescription ?: description,
                        materialLinks = action.materialLinks.ifEmpty { gson.fromJson(links, stringList) },
                    )
                }
                db.update("UPDATE action SET status = 'split' WHERE id = ?", sourceId)
            }
            db.insert(
                """
                INSERT INTO action (goal_id, task, done_when, estimated_minutes, reason, target_name, target_description,
                                    material_links, status, split_from_id, remaining_summary, sequence)
                VALUES (?, ?, ?, ?, NULL, ?, ?, ?, 'current', ?, NULL, (SELECT COALESCE(MAX(sequence), 0) + 1 FROM action WHERE goal_id = ?))
                """,
                pending.goalId, action.task, action.doneWhen, action.estimatedMinutes, action.targetName, action.targetDescription,
                gson.toJson(action.materialLinks), sourceId, pending.goalId,
            )
            bumpRevision(db, pending.goalId)
            finishRequest(db, pending.id, "applied", null)
        }

        private fun finishRequest(db: SupportSQLiteDatabase, id: Long, status: String, reason: String?) {
            db.update("UPDATE suggestion_request SET status = ?, failure_reason = ? WHERE id = ?", status, reason, id)
        }

        private fun endPendingRequests(db: SupportSQLiteDatabase, goalId: Long, status: String) {
            db.update("UPDATE suggestion_request SET status = ? WHERE goal_id = ? AND status = 'pending'", status, goalId)
        }

        private fun bumpRevision(db: SupportSQLiteDatabase, goalId: Long) {
            db.update("UPDATE goal SET revision = revision + 1, updated_at = ? WHERE id = ?", System.currentTimeMillis(), goalId)
        }

        /** [supplementalText]는 이 요청에 담을 확인값이다. 명시적인 재제안·질문의 답·그 수동 재시도만 담고, 그 밖의 요청은 빈 문자열이다. */
        private fun insertRequest(db: SupportSQLiteDatabase, goalId: Long, kind: SuggestionKind, supplementalText: String = ""): PendingSuggestion {
            val revision = db.long("SELECT revision FROM goal WHERE id = ?", goalId)?.toInt() ?: fail(ProgressFlowException.Reason.GOAL_NOT_FOUND)
            db.update("DELETE FROM app_metadata WHERE `key` = ?", "$SUGGESTION_INPUT:$goalId")
            val id = db.insert(
                "INSERT INTO suggestion_request (goal_id, kind, goal_revision, status, failure_reason, question, answer, created_at) " +
                    "VALUES (?, ?, ?, 'pending', NULL, NULL, NULL, ?)",
                goalId, kind.raw, revision, System.currentTimeMillis(),
            )
            return PendingSuggestion(id, goalId, revision, makeRequest(db, goalId, revision, kind, supplementalText))
        }

        /** 확인값을 담은 요청(재제안·질문의 답)의 ID를 기록한다. 이 요청이 마지막 요청인 동안 수동 재시도가 확인값을 다시 담는다. */
        private fun markReproposal(db: SupportSQLiteDatabase, goalId: Long, requestId: Long) {
            saveSupplementalContext(db, goalId, (loadSupplementalContext(db, goalId) ?: StoredSupplementalContext()).copy(reproposalRequestId = requestId))
        }

        /**
         * 안내([noticeId]) 뒤에 만든 실패·중단·취소한 재제안 요청을 지워 안내가 마지막 요청이 되게 한다. 안내가 마지막 요청이 됐으면 true다.
         * 정상으로 끝난 요청이 끼어 있으면 아무것도 지우지 않고 false다.
         */
        private fun withdrawReproposal(db: SupportSQLiteDatabase, goalId: Long, noticeId: Long): Boolean {
            val applied = db.long("SELECT EXISTS (SELECT 1 FROM suggestion_request WHERE goal_id = ? AND id > ? AND status NOT IN ('failed', 'interrupted', 'cancelled'))", goalId, noticeId)
            if (applied == 1L) return false
            db.update("DELETE FROM suggestion_request WHERE goal_id = ? AND id > ?", goalId, noticeId)
            if (db.long("SELECT MAX(id) FROM suggestion_request WHERE goal_id = ?", goalId) != noticeId) return false
            saveSupplementalContext(db, goalId, (loadSupplementalContext(db, goalId) ?: StoredSupplementalContext()).copy(reproposalRequestId = null))
            return true
        }

        private fun makeRequest(db: SupportSQLiteDatabase, goalId: Long, revision: Int, kind: SuggestionKind, supplementalText: String = ""): SuggestionRequest {
            val details = loadGoalDetails(db, goalId)!!
            val completed = "FROM completion c JOIN action a ON a.id = c.action_id WHERE a.goal_id = ? ORDER BY c.id"
            return SuggestionRequest(
                kind = kind,
                goal = details.statement,
                currentAction = contextAction(db, goalId, kind),
                completedTasks = db.strings("SELECT a.task $completed", goalId),
                blocker = db.string("SELECT blocker FROM goal WHERE id = ?", goalId),
                splitSources = if (kind == SuggestionKind.SMALLER) splitSources(db, goalId) else emptyList(),
                deferredTasks = deferredCards(db, goalId).map { it.task },
                context = details.context,
                completionCriteria = details.completionCriteria,
                stateKey = "$goalId:$revision",
                remainingTasks = db.strings(
                    "SELECT task FROM action WHERE goal_id = ? AND status IN ('current', 'split', 'deferred') ORDER BY sequence", goalId,
                ),
                completedActionIds = db.strings("SELECT a.id $completed", goalId),
                actionAnswers = answers(db, goalId, goalPreparation = false),
                // 호출한 쪽이 담기로 한 확인값만 담는다. 초안은 보내지 않는다. 목표 준비 요청에는 담지 않는다.
                supplementalText = if (kind == SuggestionKind.GOAL_PREPARATION) "" else supplementalText,
            )
        }

        /** 더 작게는 현재 행동을, 다음 행동은 방금 완료한 작은 행동의 분할 원본을 담는다. 원본은 카드의 `origin`과 같은 기준으로만 담는다. */
        private fun contextAction(db: SupportSQLiteDatabase, goalId: Long, kind: SuggestionKind): ProposedAction? {
            val sql = when (kind) {
                SuggestionKind.SMALLER -> "SELECT task, done_when, estimated_minutes FROM action WHERE goal_id = ? AND status = 'current'"
                SuggestionKind.NEXT_ACTION ->
                    """
                    SELECT p.task, p.done_when, p.estimated_minutes FROM completion c
                    JOIN action a ON a.id = c.action_id
                    LEFT JOIN action p ON p.id = a.split_from_id AND $SPLIT_SOURCE_LINK
                    WHERE a.goal_id = ? ORDER BY c.id DESC LIMIT 1
                    """
                SuggestionKind.GOAL_PREPARATION, SuggestionKind.FIRST_ACTION, SuggestionKind.REPLACEMENT -> return null
            }
            return db.query(sql, goalId) { if (it.isNull(0)) null else ProposedAction(it.getString(0), it.getString(1), it.getInt(2)) }.firstOrNull()
        }

        /** 현재 행동을 나눈 분할 원본을 가장 처음 원본부터 담는다. */
        private fun splitSources(db: SupportSQLiteDatabase, goalId: Long) = db.strings(
            """
            WITH RECURSIVE source(id, task, depth) AS (
                SELECT p.id, p.task, 1 FROM action a JOIN action p ON p.id = a.split_from_id AND $SPLIT_SOURCE_LINK
                WHERE a.goal_id = ? AND a.status = 'current'
                UNION ALL
                SELECT p.id, p.task, s.depth + 1 FROM source s
                JOIN action a ON a.id = s.id JOIN action p ON p.id = a.split_from_id AND $SPLIT_SOURCE_LINK
            )
            SELECT task FROM source ORDER BY depth DESC
            """,
            goalId,
        )

        /** 목표 준비 질문의 답과 행동 요청 질문의 답을 나눠 읽는다. */
        private fun answers(db: SupportSQLiteDatabase, goalId: Long, goalPreparation: Boolean) = db.query(
            "SELECT question, answer FROM suggestion_request WHERE goal_id = ? AND (kind = ?) = ? AND answer IS NOT NULL ORDER BY id",
            goalId, SuggestionKind.GOAL_PREPARATION.raw, goalPreparation,
        ) { GoalAnswer(it.getString(0), it.getString(1)) }

        // 화면 상태

        /** [hidingNotice]는 이번 실행에서 닫은 안내의 요청 ID다. 그 안내는 화면 상태로 바꾸지 않는다. */
        private fun loadState(db: SupportSQLiteDatabase, hidingNotice: Long? = null): ProgressState {
            val goalId = selectedGoalId(db)
            val screen = loadScreen(db, goalId, hidingNotice)
            return ProgressState(
                screen, loadGoalInput(db, goalId), goalId?.let { loadGoalDetails(db, it) }, goalId?.let { loadSuggestionInput(db, it, screen) },
                loadGoals(db),
                supplemental = goalId?.let { loadSupplementalContext(db, it) }?.toPublic(),
                canRequestWithNewInformation = screen is ProgressScreen.InsufficientInfo && goalId != null && canRepropose(db, goalId, screen.notice.requestId),
            )
        }

        private fun loadGoals(db: SupportSQLiteDatabase) = db.query(
            "SELECT g.id, g.statement, g.status, " +
                "(SELECT COUNT(*) FROM completion c JOIN action a ON a.id = c.action_id WHERE a.goal_id = g.id) FROM goal g ORDER BY g.id",
        ) { GoalSummary(it.getLong(0), it.getString(1), it.getString(2) == "stopped", it.getInt(3)) }

        /** 확인 질문(목표·행동)이나 확인할 완료 조건이 보이는 동안만 초안을 받는다. */
        private fun loadSuggestionInput(db: SupportSQLiteDatabase, goalId: Long, screen: ProgressScreen): SuggestionInput? {
            val asking = when (screen) {
                is ProgressScreen.PreparingGoal -> screen.problem == null && (screen.question != null || screen.completionCriteria != null)
                is ProgressScreen.CurrentAction -> screen.smaller is SmallerStatus.Question
                is ProgressScreen.ActionQuestion -> true
                else -> false
            }
            if (!asking) return null
            val requestId = db.long("SELECT MAX(id) FROM suggestion_request WHERE goal_id = ?", goalId) ?: return null
            return SuggestionInput(requestId, db.string("SELECT value FROM app_metadata WHERE `key` = ?", "$SUGGESTION_INPUT:$goalId"))
        }

        private fun selectedGoalId(db: SupportSQLiteDatabase) =
            db.string("SELECT value FROM app_metadata WHERE `key` = ?", SELECTED_GOAL_ID)?.toLongOrNull()

        /** 확인 중인 목표는 그 목표의 입력을, 그 밖에는 새 목표 입력을 복구한다. */
        private fun loadGoalInput(db: SupportSQLiteDatabase, goalId: Long?): GoalInput {
            val reviewing = goalId != null && db.long("SELECT NOT is_confirmed FROM goal WHERE id = ?", goalId) == 1L
            val text = db.string("SELECT value FROM app_metadata WHERE `key` = ?", if (reviewing) "$GOAL_INPUT:$goalId" else GOAL_INPUT)
            return text?.let { gson.fromJson(it, GoalInput::class.java) } ?: GoalInput()
        }

        private fun loadGoalDetails(db: SupportSQLiteDatabase, goalId: Long): GoalDetails? = db.query(
            "SELECT statement, completion_criteria, deadline, current_state, materials, material_excerpt, available_minutes FROM goal WHERE id = ?",
            goalId,
        ) {
            GoalDetails(
                id = goalId,
                statement = it.getString(0),
                completionCriteria = it.optString(1),
                context = GoalContext(
                    deadline = it.optString(2),
                    currentState = it.optString(3),
                    materialLinks = it.optString(4)?.let { links -> gson.fromJson<List<String>>(links, stringList) }.orEmpty(),
                    materialExcerpt = it.optString(5),
                    availableMinutes = if (it.isNull(6)) null else it.getInt(6),
                ),
            )
        }.firstOrNull()?.let {
            it.copy(context = it.context.copy(answers = answers(db, goalId, goalPreparation = true)), deferredActions = deferredCards(db, goalId))
        }

        private fun deferredCards(db: SupportSQLiteDatabase, goalId: Long) = db.query(
            "SELECT id, task, done_when, estimated_minutes FROM action WHERE goal_id = ? AND status = 'deferred' ORDER BY sequence", goalId,
        ) { ActionCard(it.getLong(0), it.getString(1), it.getString(2), it.getInt(3)) }

        private fun hasCompletion(db: SupportSQLiteDatabase, goalId: Long) =
            db.long("SELECT EXISTS (SELECT 1 FROM action WHERE goal_id = ? AND status = 'done')", goalId) == 1L

        private fun loadScreen(db: SupportSQLiteDatabase, goalId: Long?, hidingNotice: Long? = null): ProgressScreen {
            goalId ?: return ProgressScreen.GoalInput
            val (statement, confirmed, proposed, stopped, revision) = db.query(
                "SELECT statement, is_confirmed, proposed_completion_criteria, status = 'stopped', revision FROM goal WHERE id = ?", goalId,
            ) { GoalRow(it.getString(0), it.getInt(1) == 1, it.optString(2), it.getInt(3) == 1, it.getInt(4)) }.firstOrNull()
                ?: return ProgressScreen.GoalInput
            val latest = db.query(
                "SELECT r.id, r.status, r.failure_reason, r.question, r.kind, r.goal_revision = g.revision, r.answer IS NOT NULL " +
                    "FROM suggestion_request r JOIN goal g ON g.id = r.goal_id WHERE r.goal_id = ? ORDER BY r.id DESC LIMIT 1",
                goalId,
            ) {
                LatestRequest(
                    it.getLong(0), it.getString(1), it.optString(2), it.optString(3), SuggestionKind.of(it.getString(4)), it.getInt(5) == 1, it.getInt(6) == 1,
                )
            }.firstOrNull()
            // 요청이 없으면 이전 상태에 대한 요청처럼 다시 시도를 기다린다.
            val problem = if (latest == null) SuggestionProblem.Interrupted else requestProblem(latest.status, latest.failureReason)
            if (!confirmed) return if (stopped) ProgressScreen.StoppedGoal(null) else ProgressScreen.PreparingGoal(latest?.question, proposed, problem)
            // 마지막 요청이 정상으로 끝난 정보 부족 안내이면 현재 행동보다 먼저 보여준다. 안내 뒤 입력이 바뀌었으면 이전 입력에 대한 안내다.
            if (!stopped && latest != null && latest.status == "applied") {
                val context = loadSupplementalContext(db, goalId)
                context?.lastNotice?.takeIf { it.requestId == latest.id && it.requestId != hidingNotice }
                    ?.toNotice()?.let { notice ->
                        // 안내를 받은 요청에 담은 값으로 지문을 다시 만든다. 담은 값을 모르는 이전 안내는 지금 확인값으로 만든다.
                        val sent = notice.supplementalText ?: context?.confirmedText.orEmpty()
                        val fingerprint = ServerSuggestionProvider.inputFingerprint(makeRequest(db, goalId, revision, notice.requestKind, sent))
                        return ProgressScreen.InsufficientInfo(notice, notice.goalRevision != revision || notice.inputFingerprint != fingerprint)
                    }
            }
            val card = loadCard(db, goalId)
            // 중단한 목표는 마지막 행동만 보여준다. 대기 요청이나 보류 목록을 화면 상태로 바꾸지 않는다.
            if (stopped) return ProgressScreen.StoppedGoal(card)
            if (card != null) {
                // 같은 리비전의 더 작게 요청만 현재 행동에 대한 요청이다.
                val smaller = latest?.takeIf { it.kind == SuggestionKind.SMALLER && it.currentRevision }?.let {
                    when {
                        problem != null -> SmallerStatus.Problem(problem)
                        it.question != null -> SmallerStatus.Question(it.question)
                        it.status == "pending" -> SmallerStatus.Waiting
                        else -> null
                    }
                }
                return ProgressScreen.CurrentAction(card, smaller)
            }
            // 현재 행동이 없을 때 같은 리비전의 실제 미답 질문은 행동 질문 화면이다. 더 작게의 질문은 위에서 현재 행동에 표시했다.
            if (latest != null && latest.status == "applied" && latest.question != null && !latest.answered && latest.currentRevision) {
                return ProgressScreen.ActionQuestion(latest.question)
            }
            // 답하지 못한 채 목표가 바뀐 질문은 이전 상태에 대한 요청이다.
            val waitingProblem = if (latest?.question != null && !latest.currentRevision) SuggestionProblem.Interrupted else problem
            // 보류한 행동이 있으면 어떤 요청을 기다리거나 실패해도 재개할 수 있게 보류 목록을 보여준다.
            val deferred = deferredCards(db, goalId)
            if (deferred.isNotEmpty()) {
                val status = when {
                    waitingProblem != null -> HoldStatus.Problem(waitingProblem)
                    latest?.status == "pending" -> HoldStatus.Waiting
                    else -> HoldStatus.NoAction
                }
                return ProgressScreen.OnHold(deferred, status)
            }
            if (hasCompletion(db, goalId)) return ProgressScreen.AwaitingNextAction(waitingProblem)
            return ProgressScreen.AwaitingFirstAction(statement, waitingProblem)
        }

        private data class GoalRow(val statement: String, val confirmed: Boolean, val proposed: String?, val stopped: Boolean, val revision: Int)

        private class LatestRequest(
            val id: Long, val status: String, val failureReason: String?, val question: String?, val kind: SuggestionKind?,
            val currentRevision: Boolean, val answered: Boolean,
        )

        private fun saveSupplementalContext(db: SupportSQLiteDatabase, goalId: Long, context: StoredSupplementalContext) {
            db.setMetadata("$SUPPLEMENTAL_CONTEXT:$goalId", gson.toJson(context))
        }

        private fun loadSupplementalContext(db: SupportSQLiteDatabase, goalId: Long): StoredSupplementalContext? =
            db.string("SELECT value FROM app_metadata WHERE `key` = ?", "$SUPPLEMENTAL_CONTEXT:$goalId")
                ?.let { gson.fromJson(it, StoredSupplementalContext::class.java) }

        private fun loadCard(db: SupportSQLiteDatabase, goalId: Long): ActionCard? {
            val card = db.query(
                "SELECT a.id, a.task, a.done_when, a.estimated_minutes, a.target_name, a.target_description, a.material_links, " +
                    "a.split_from_id, p.task FROM action a LEFT JOIN action p ON p.id = a.split_from_id AND $SPLIT_SOURCE_LINK " +
                    "WHERE a.goal_id = ? AND a.status = 'current'",
                goalId,
            ) {
                ActionCard(
                    it.getLong(0), it.getString(1), it.getString(2), it.getInt(3),
                    targetName = it.optString(4),
                    targetDescription = it.optString(5),
                    materialLinks = gson.fromJson(it.getString(6), stringList),
                    // 분할 원본이 `split`이고 이 행동이 원본의 가장 최근 분할일 때만 되돌릴 수 있다. 보류·완료한 원본과,
                    // 되돌린 뒤 원본이 다시 나뉘어 더 새로운 작은 행동이 생긴 오래된 작은 행동은 관계에서 뺀다.
                    origin = it.optString(8)?.let { task -> ActionCard.Origin(it.getLong(7), task) },
                )
            }.firstOrNull() ?: return null
            val notes = { sql: String, args: Array<Any?> -> db.query(sql, *args) { ActionResult(it.getLong(0), it.getString(1)) } }
            return card.copy(
                draft = db.string("SELECT body FROM action_note WHERE action_id = ? AND is_draft", card.id).orEmpty(),
                results = notes("SELECT id, body FROM action_note WHERE action_id = ? AND NOT is_draft ORDER BY id", arrayOf(card.id)),
                // 대상 이름이 없으면 비교하지 않는다(SQL `= NULL`은 참이 아니다). 다른 목표의 같은 이름은 섞지 않는다.
                previousResults = notes(
                    "SELECT n.id, n.body FROM action_note n JOIN action a ON a.id = n.action_id " +
                        "WHERE a.goal_id = ? AND a.target_name = ? AND a.id != ? AND NOT n.is_draft ORDER BY n.id",
                    arrayOf(goalId, card.targetName, card.id),
                ),
            )
        }

        /** 끝나지 않았거나 적용한 요청이면 null이다. */
        private fun requestProblem(status: String, reason: String?): SuggestionProblem? = when (status) {
            "pending", "applied" -> null
            "failed" -> SuggestionFailure.of(reason)?.let(SuggestionProblem::Failure) ?: SuggestionProblem.Unsuitable
            "cancelled" -> SuggestionProblem.Cancelled
            else -> SuggestionProblem.Interrupted
        }

        // SQL 도우미. iOS GRDB의 SQL을 그대로 옮기려고 Room DAO 대신 SupportSQLiteDatabase를 쓴다.

        private fun <T> AppDatabase.write(block: (SupportSQLiteDatabase) -> T): T =
            runInTransaction<T> { block(openHelper.writableDatabase) }

        private fun SupportSQLiteDatabase.update(sql: String, vararg args: Any?): Int =
            compileStatement(sql).use { SimpleSQLiteQuery.bind(it, args); it.executeUpdateDelete() }

        private fun SupportSQLiteDatabase.insert(sql: String, vararg args: Any?): Long =
            compileStatement(sql).use { SimpleSQLiteQuery.bind(it, args); it.executeInsert() }

        /** `app_metadata`에는 트리거가 없어 덮어쓰기를 쓴다. API 26의 SQLite는 UPSERT 문법이 없다. */
        private fun SupportSQLiteDatabase.setMetadata(key: String, value: String) {
            update("INSERT OR REPLACE INTO app_metadata (`key`, value) VALUES (?, ?)", key, value)
        }

        private fun <T> SupportSQLiteDatabase.query(sql: String, vararg args: Any?, row: (Cursor) -> T): List<T> =
            query(SimpleSQLiteQuery(sql, args)).use { cursor -> buildList { while (cursor.moveToNext()) add(row(cursor)) } }

        private fun SupportSQLiteDatabase.long(sql: String, vararg args: Any?): Long? =
            query(sql, *args) { if (it.isNull(0)) null else it.getLong(0) }.firstOrNull()

        private fun SupportSQLiteDatabase.string(sql: String, vararg args: Any?): String? =
            query(sql, *args) { it.optString(0) }.firstOrNull()

        private fun SupportSQLiteDatabase.strings(sql: String, vararg args: Any?): List<String> = query(sql, *args) { it.getString(0) }

        private fun Cursor.optString(index: Int): String? = if (isNull(index)) null else getString(index)
    }
}
