package dev.smallnext.app.progress

import androidx.annotation.StringRes
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import dev.smallnext.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * AI 전송 동의 화면이다(iOS `AIConsentView`). 동의하기 전에는 이 화면만 나오고 AI로 아무것도 보내지 않는다.
 * 기기에 목표나 작성 중인 입력이 있으면 동의 없이도 모두 지울 수 있다. 진행 규칙은 [ProgressFlow]에 있다.
 */
@Composable
internal fun AIConsentScreen(flow: ProgressFlow, consent: AIConsent, privacyPolicyUrl: String?, model: ConsentModel, account: AccountDeletion? = null) {
    val state by flow.state.collectAsState()
    AIConsentContent(
        hasLocalData = state.goals.isNotEmpty() || state.goalInput != GoalInput(),
        privacyPolicyUrl = privacyPolicyUrl,
        agree = consent::grant,
        deleteLocalData = { flow.deleteAllGoals(confirmed = true) },
        model = model,
        account = account,
    )
}

/**
 * [agree]는 동의를 저장하지 못하면 false를 돌려준다. 그때는 동의 화면에 남고 저장 실패를 알린다.
 * [account]에 서버 익명 계정의 세션이 있으면 삭제 버튼이 '목표·기록과 익명 계정 삭제'가 된다(#360). 기기 기록을 먼저 지우고
 * 서버가 204로 답한 뒤에야 기기 세션이 지워진다. 계정 삭제가 실패하면 버튼이 남아 다시 시도할 수 있다.
 * 삭제 진행 상태와 결과 문구는 화면이 아니라 [model]이 갖는다. 서버 응답을 기다리는 동안 화면이 다시 만들어져도 삭제는 끝까지 가고,
 * 새 화면이 '삭제하는 중'과 결과 문구를 이어서 보여 주며 그동안 동의·삭제 버튼은 눌리지 않는다.
 */
@Composable
internal fun AIConsentContent(
    hasLocalData: Boolean,
    privacyPolicyUrl: String?,
    agree: () -> Boolean,
    deleteLocalData: suspend () -> Unit,
    model: ConsentModel,
    account: AccountDeletion? = null,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    val consentState by model.state.collectAsState()
    val deleting = consentState.deleting
    // 세션 저장소(디스크·Keystore)는 메인 스레드 밖에서 읽는다. 읽는 동안(null)에는 삭제 버튼을 누를 수 없다. 기록만 지우고 계정을 남기지 않게 한다.
    val sessionPresent by produceState<Boolean?>(if (account == null) false else null, account) { value = account != null && withContext(Dispatchers.IO) { account.exists() } }
    val hasAccount = account != null && sessionPresent == true && !consentState.accountDeleted
    // 같은 문구가 이어져도 초점을 다시 옮기도록 문구와 함께 번호가 올라간다.
    val message = consentState.message
    val messageSerial = consentState.messageSerial
    val messageFocus = remember { FocusRequester() }
    LaunchedEffect(messageSerial) {
        // 알림이 닫히는 동안의 안내는 TalkBack이 놓칠 수 있어 결과 문구로 초점을 옮긴다. 알림이 사라진 뒤 한 프레임을 기다려 요청한다.
        if (messageSerial > 0 && message != null) {
            withFrameNanos {}
            messageFocus.requestFocus()
        }
    }
    var announcement by remember { mutableStateOf("") }
    val deletingText = stringResource(R.string.deleting)
    LaunchedEffect(deleting) {
        // 삭제를 시작하면 초점을 옮기지 않고 알린다. 결과 문구처럼 알림이 사라진 뒤 한 프레임을 기다린다.
        if (deleting) withFrameNanos {}
        announcement = if (deleting) deletingText else ""
    }
    Announcement(announcement, Modifier.safeDrawingPadding())
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(FireflySpacing.screenX),
        Arrangement.spacedBy(FireflySpacing.contentGap),
    ) {
        Heading(R.string.ai_consent_title, MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.ai_consent_sending), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.ai_consent_anonymous), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.ai_consent_required), style = MaterialTheme.typography.bodyLarge)
        if (privacyPolicyUrl != null) PrivacyPolicyLink(privacyPolicyUrl)
        CommandButton(
            R.string.ai_consent_agree,
            enabled = !deleting,
            clickLabel = stringResource(R.string.ai_consent_agree_hint),
        ) { if (!agree()) model.show(ConsentMessage.STORAGE_FAILED) }
        if (hasLocalData || hasAccount) {
            DestructiveButton(
                if (hasAccount) R.string.delete_account_data else R.string.delete_device_data,
                enabled = !deleting && sessionPresent != null,
            ) { confirming = true }
        }
        if (deleting) {
            Row(horizontalArrangement = Arrangement.spacedBy(FireflySpacing.commandGap), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(FireflySpacing.progressSize))
                Text(deletingText, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (message != null) {
            Text(stringResource(message.resource()), Modifier.focusRequester(messageFocus).focusable(), style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(if (hasAccount) R.string.delete_account_data_title else R.string.delete_device_data_title)) },
            // 큰 글꼴에서 메시지가 잘리지 않게 스크롤한다.
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(if (hasAccount) R.string.delete_account_data_message else R.string.delete_device_data_message))
                }
            },
            confirmButton = {
                TextButton(
                    {
                        confirming = false
                        // 누른 때의 안내에 맞춰 지운다. 삭제하는 동안 화면이 다시 만들어져도 같은 범위를 끝낸다.
                        model.delete(withAccount = hasAccount, account = account, deleteLocalData = deleteLocalData)
                    },
                    Modifier.heightIn(min = FireflySpacing.touchMin),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton({ confirming = false }, Modifier.heightIn(min = FireflySpacing.touchMin)) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@StringRes
private fun ConsentMessage.resource() = when (this) {
    ConsentMessage.STORAGE_FAILED -> R.string.storage_failed
    ConsentMessage.DEVICE_DATA_DELETED -> R.string.device_data_deleted
    ConsentMessage.ACCOUNT_DELETED -> R.string.account_deleted
    ConsentMessage.DELETION_FAILED -> R.string.deletion_failed
    ConsentMessage.ACCOUNT_DELETION_FAILED -> R.string.account_deletion_failed
}

/**
 * 기기 브라우저로 연다. 열 앱이 없어도 앱이 멈추지 않는다.
 * 시트·대화상자는 별도 창이라 창마다 기본 [UriHandler]를 다시 제공하므로, 창 안에서는 바깥에서 얻은 [uriHandler]를 넘긴다.
 */
@Composable
internal fun PrivacyPolicyLink(url: String, uriHandler: UriHandler = LocalUriHandler.current) {
    TextButton(
        { runCatching { uriHandler.openUri(url) } },
        Modifier.heightIn(min = FireflySpacing.touchMin),
    ) { Text(stringResource(R.string.privacy_policy)) }
}

/** 지우거나 철회하는 버튼이다. [clickLabel]은 TalkBack이 누를 때 일어날 일로 읽는 동작 레이블이다(iOS 접근성 힌트). */
@Composable
internal fun DestructiveButton(
    @StringRes title: Int,
    enabled: Boolean = true,
    clickLabel: String? = null,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick,
        Modifier.fillMaxWidth().heightIn(min = FireflySpacing.touchMin)
            .then(if (clickLabel != null) Modifier.semantics { this.onClick(label = clickLabel, action = null) } else Modifier),
        enabled,
        shape = FireflyShapes.button,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) { Text(stringResource(title)) }
}
