package dev.smallnext.app.progress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import dev.smallnext.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 정보 부족 안내의 보충 입력 편집기다(iOS `supplementalEditor`). 입력할 때마다 이 목표의 초안으로 자동 저장하고,
 * '저장'을 눌러야 확인값이 된다. 저장만으로는 AI에 보내지 않는다. 저장한 뒤에는 [whenSaved]가 '저장' 자리에 온다.
 *
 * 저장하지 못했거나 32 KiB를 넘으면 입력한 글자는 그대로 두고 [onFeedback]으로 이유를 알린다. 알림은 입력 초점을 빼앗지 않는다.
 * '저장'이 실패하면 [onFeedback]의 `focus`가 true라 호출한 쪽이 실패 문구로 초점을 옮긴다.
 * 시작한 저장은 화면을 다시 만들어도(회전 등) 끝까지 실행한다. 보이는 초안과 저장한 초안이 갈라지지 않게 한다.
 */
@Composable
internal fun SupplementalEditor(
    goalId: Long,
    text: TextFieldState,
    /** 저장한 글자다(초안, 없으면 확인한 값). 보이는 입력이 이것과 다르면 저장한다. 다시 만든 화면이 저장하지 못한 입력을 잃지 않게 한다. */
    saved: String,
    /** 확인해 저장한 값이다. 보이는 입력이 이것과 같거나, 이것이 비어 있고 공백만 입력했으면 '저장'을 누를 수 없다. */
    confirmed: String,
    focus: FocusRequester,
    flow: ProgressFlow,
    onFeedback: (message: Int, focus: Boolean) -> Unit,
    /** '저장'을 누를 때 이전 오류 문구를 지우려고 부른다. */
    onConfirm: () -> Unit,
    onSaved: () -> Unit,
    /** 확인해 저장했고 아직 보내지 않은 상태의 표시와 요청 버튼이다. 그 상태가 아니면 null이다. */
    whenSaved: (@Composable () -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    fun saving(focused: Boolean, onDone: () -> Unit = {}, command: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) { command() }
                onDone()
            } catch (error: CancellationException) {
                throw error
            } catch (error: ProgressFlowException) {
                when (error.reason) {
                    ProgressFlowException.Reason.SUPPLEMENTAL_CONTEXT_TOO_LARGE -> onFeedback(R.string.supplemental_too_long, focused)
                    // 지금 보이는 목표가 아니다. 이미 바뀐 화면에 대한 늦은 입력이라 저장하지 않았고 알릴 것도 없다.
                    ProgressFlowException.Reason.GOAL_NOT_FOUND -> Unit
                    else -> onFeedback(R.string.supplemental_storage_failed, focused)
                }
            } catch (_: Exception) {
                onFeedback(R.string.supplemental_storage_failed, focused)
            }
        }
    }
    AutosaveChanges(saved, { text.text.toString() }) { value ->
        onFeedback(0, false)
        saving(false) { flow.updateSupplementalDraft(value, goalId) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.commandGap)) {
        val hint = stringResource(R.string.supplemental_input_hint)
        LabeledField(
            stringResource(R.string.supplemental_input_label),
            text,
            // 버튼의 힌트처럼 동작 레이블로 읽힌다. hintText는 입력란의 이름이라 쓰지 않는다.
            Modifier.focusRequester(focus).semantics { onClick(label = hint, action = null) },
            placeholder = stringResource(R.string.supplemental_input_example),
            labelShown = false,
            minLines = 3,
        )
        if (whenSaved != null) return@Column whenSaved()
        val savable = text.text.toString() != confirmed && !(text.text.isBlank() && confirmed.isEmpty())
        CommandButton(R.string.supplemental_confirm, enabled = savable) {
            // 입력을 마치고 확인하므로 키보드를 닫는다. 남은 키보드가 결과 문구와 다음 버튼을 가리지 않게 한다.
            focusManager.clearFocus()
            onConfirm()
            val value = text.text.toString()
            saving(true, onSaved) { flow.confirmSupplementalContext(value, goalId) }
        }
    }
}
