package dev.smallnext.app.progress

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 동의 화면의 결과 문구다. 문자열 리소스는 화면이 고른다. */
internal enum class ConsentMessage { STORAGE_FAILED, DEVICE_DATA_DELETED, ACCOUNT_DELETED, DELETION_FAILED, ACCOUNT_DELETION_FAILED }

/**
 * 동의 화면과 목표 목록 철회의 진행 상태다. 화면을 다시 만들어도(회전 등) 남아야 하는 값만 둔다.
 * [message]는 같은 문구가 이어져도 초점을 다시 옮기도록 [messageSerial]과 함께 바뀐다.
 */
internal data class ConsentState(
    val deleting: Boolean = false,
    val message: ConsentMessage? = null,
    val messageSerial: Int = 0,
    val accountDeleted: Boolean = false,
    val withdrawing: Boolean = false,
    val withdrawalFailed: Boolean = false,
) {
    /** 프로세스가 죽은 뒤에도 보여 줄 값만 남긴다. 진행 중이던 삭제와 철회는 이어지지 않는다. */
    fun afterRestart() = copy(deleting = false, withdrawing = false, withdrawalFailed = false)
}

/**
 * 계정·기기 기록 삭제와 동의 철회의 진행 상태를 화면 밖에서 갖는다. 삭제는 서버 응답을 기다리는 동안 화면이 다시 만들어져도
 * 끝까지 실행하고, 결과는 이 모델에 남아 새 화면이 보여 준다. 삭제 중에는 새 삭제를 시작하지 않아 요청이 겹치지 않는다.
 *
 * [scope]는 [ConsentViewModel]의 범위다. [onChange]는 바뀐 상태를 저장한다. 상태는 메인 스레드에서 바꾼다.
 */
internal class ConsentModel(
    private val scope: CoroutineScope,
    restored: ConsentState = ConsentState(),
    private val onChange: (ConsentState) -> Unit = {},
) {
    private val lock = Any()
    private val mutable = MutableStateFlow(restored.afterRestart())
    val state: StateFlow<ConsentState> = mutable.asStateFlow()

    private fun change(transform: (ConsentState) -> ConsentState) = synchronized(lock) {
        val next = transform(mutable.value)
        if (next != mutable.value) {
            mutable.value = next
            onChange(next)
        }
    }

    private fun ConsentState.showing(message: ConsentMessage) = copy(message = message, messageSerial = messageSerial + 1)

    /** 결과 문구를 보여 준다. 같은 문구도 다시 알린다. */
    fun show(message: ConsentMessage) = change { it.showing(message) }

    /**
     * 기기 기록을 먼저 지우고, [withAccount]이면 서버의 익명 계정도 지운다. 이미 삭제 중이면 시작하지 않고 false다.
     * 시작한 삭제는 화면이 사라져도 끝까지 실행하고 결과를 [state]에 남긴다. 기기 기록 삭제에 실패하면 계정은 건드리지 않는다.
     */
    fun delete(withAccount: Boolean, account: AccountDeletion?, deleteLocalData: suspend () -> Unit): Boolean {
        var started = false
        change {
            started = !it.deleting
            if (started) it.copy(deleting = true) else it
        }
        if (!started) return false
        // 시작 전에 범위가 닫혀도 삭제 중 표시가 남지 않도록 바로 시작한다.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var message: ConsentMessage? = null
            try {
                message = withContext(NonCancellable) {
                    try {
                        deleteLocalData()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        return@withContext ConsentMessage.DELETION_FAILED
                    }
                    if (!withAccount || account == null) return@withContext ConsentMessage.DEVICE_DATA_DELETED
                    try {
                        account.delete()
                        ConsentMessage.ACCOUNT_DELETED
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        ConsentMessage.ACCOUNT_DELETION_FAILED
                    }
                }
            } finally {
                // 결과 문구와 '삭제 중' 해제를 한 번에 바꿔 화면이 둘 사이의 중간 상태를 그리지 않게 한다.
                val finished = message
                change { current ->
                    val done = current.copy(deleting = false)
                    if (finished == null) {
                        done
                    } else {
                        (if (finished == ConsentMessage.ACCOUNT_DELETED) done.copy(accountDeleted = true) else done).showing(finished)
                    }
                }
            }
        }
        return true
    }

    /** 동의 화면을 떠나면 그 화면의 결과 문구와 계정 삭제 표시를 지운다. 철회로 돌아오면 처음 화면이다. */
    fun clearResult() = change { it.copy(message = null, messageSerial = 0, accountDeleted = false) }

    /** 철회를 시작한다. 이미 철회 중이면 시작하지 않고 false다. 이전 실패 표시는 지운다. */
    fun beginWithdrawal(): Boolean {
        var started = false
        change {
            started = !it.withdrawing
            if (started) it.copy(withdrawing = true, withdrawalFailed = false) else it
        }
        return started
    }

    /** 철회를 마친다. [failed]이면 동의를 저장하지 못한 것이고, 화면을 다시 만들어도 실패가 남아 새 화면이 알린다. */
    fun endWithdrawal(failed: Boolean) = change { it.copy(withdrawing = false, withdrawalFailed = failed) }

    /** 목록을 닫으면 철회 실패 표시를 지운다. */
    fun clearWithdrawalFailure() = change { it.copy(withdrawalFailed = false) }
}
