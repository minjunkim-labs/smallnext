package dev.smallnext.app.progress

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

/**
 * [ConsentModel]을 Activity 수명에 묶는다. 화면을 다시 만들어도(회전 등) 삭제·철회의 진행 상태와 결과가 남는다.
 * 결과 문구와 계정 삭제 여부는 프로세스가 죽은 뒤에도 [SavedStateHandle]로 되살린다. 진행 중인 삭제와 철회는 되살리지 않는다.
 */
internal class ConsentViewModel(handle: SavedStateHandle) : ViewModel() {
    val model = ConsentModel(
        viewModelScope,
        restored = ConsentState(
            message = handle.get<String>(MESSAGE)?.let { name -> ConsentMessage.entries.firstOrNull { it.name == name } },
            messageSerial = handle.get<Int>(SERIAL) ?: 0,
            accountDeleted = handle.get<Boolean>(ACCOUNT_DELETED) ?: false,
        ),
        onChange = { state ->
            handle[MESSAGE] = state.message?.name
            handle[SERIAL] = state.messageSerial
            handle[ACCOUNT_DELETED] = state.accountDeleted
        },
    )

    private companion object {
        const val MESSAGE = "consent_message"
        const val SERIAL = "consent_message_serial"
        const val ACCOUNT_DELETED = "consent_account_deleted"
    }
}
