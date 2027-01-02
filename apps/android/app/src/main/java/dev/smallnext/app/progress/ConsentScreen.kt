package dev.smallnext.app.progress

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.smallnext.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 동의가 필요한 명령이다. 누른 명령은 동의한 뒤에만 실행한다. [agree]는 시트의 주 버튼 이름이다. */
internal class ConsentRequest(@param:StringRes val agree: Int, val command: () -> Unit) {
    /** 동의를 저장하지 못한 횟수다. 시트에 남아 알리고 아무것도 보내지 않는다. */
    var storageFailures by mutableIntStateOf(0)
}

/**
 * AI에 보내는 버튼이 보는 동의 상태다. [missing]은 동의가 없다는 뜻이고 [declined]는 방금 보내지 않고 시트를 닫았다는 뜻이다.
 * [ask]는 동의가 있으면 명령을 바로 실행하고, 없으면 실행하지 않고 [AIConsentSheet]를 연다.
 */
internal class ConsentGate(
    val missing: Boolean = false,
    val declined: Boolean = false,
    val ask: (agree: Int, command: () -> Unit) -> Unit = { _, command -> command() },
)

internal val LocalConsentGate = compositionLocalOf { ConsentGate() }

/** AI에 보내는 명령의 버튼이다. 보내지 않고 돌아왔으면 버튼 아래에 알린다. */
@Composable
internal fun SuggestionButton(
    @StringRes title: Int,
    enabled: Boolean = true,
    prominent: Boolean = true,
    minHeight: Dp = FireflySpacing.touchMin,
    clickLabel: String? = null,
    @StringRes agree: Int = R.string.ai_consent_agree,
    paused: Boolean = false,
    onClick: () -> Unit,
) {
    val gate = LocalConsentGate.current
    CommandButton(title, enabled, prominent, minHeight, clickLabel = clickLabel, paused = paused) { gate.ask(agree, onClick) }
    if (gate.declined) ConsentDeclined()
}

@Composable
internal fun ConsentDeclined() {
    Text(stringResource(R.string.ai_consent_declined), style = MaterialTheme.typography.bodyLarge)
}

/**
 * 처음 AI에 보내려 할 때 묻는 시트다(iOS `AIConsentSheet`). 동의와 `나중에`는 크기가 같다. 뒤로 가기·바깥 탭·끌어내리기는 동의가 아니다.
 * [compactHeight](가로 화면)에서는 두 버튼을 나란히 고정해 스크롤하지 않아도 함께 보인다.
 * [largeText]에서는 고정한 버튼이 내용을 가려서 본문과 함께 스크롤한다.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AIConsentSheet(
    request: ConsentRequest,
    largeText: Boolean,
    compactHeight: Boolean,
    privacyPolicyUrl: String?,
    uriHandler: UriHandler,
    agree: () -> Unit,
    decline: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = decline,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        shape = FireflyShapes.sheet,
        containerColor = FireflyColors.sheet,
    ) {
        val buttons = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.commandGap)) {
                if (request.storageFailures > 0) {
                    // 시트는 별도 창이라 뒤 화면의 안내가 읽히지 않을 수 있다. 다시 실패하면 너비 없는 공백으로 글을 바꿔 다시 읽힌다.
                    Text(
                        stringResource(R.string.storage_failed) + if (request.storageFailures % 2 == 0) "\u200B" else "",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
                val height = FireflySpacing.barButton
                val agreeButton = @Composable {
                    CommandButton(request.agree, minHeight = height, clickLabel = stringResource(R.string.ai_consent_agree_hint), onClick = agree)
                }
                val laterButton = @Composable {
                    CommandButton(R.string.defer, prominent = false, minHeight = height, clickLabel = stringResource(R.string.ai_consent_later_hint), onClick = decline)
                }
                // 한쪽 이름이 두 줄이 돼도 높이가 같다.
                if (compactHeight && !largeText) {
                    Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(FireflySpacing.commandGap)) {
                        Box(Modifier.weight(1f).fillMaxHeight(), propagateMinConstraints = true) { agreeButton() }
                        Box(Modifier.weight(1f).fillMaxHeight(), propagateMinConstraints = true) { laterButton() }
                    }
                } else {
                    Column(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(FireflySpacing.commandGap)) {
                        Box(Modifier.weight(1f), propagateMinConstraints = true) { agreeButton() }
                        Box(Modifier.weight(1f), propagateMinConstraints = true) { laterButton() }
                    }
                }
            }
        }
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = FireflySpacing.screenX),
            Arrangement.spacedBy(FireflySpacing.contentGap),
        ) {
            Heading(R.string.ai_consent_title, FireflyType.sheetTitle)
            ConsentRow(R.drawable.ic_send, R.string.ai_consent_what_label, R.string.ai_consent_what, R.string.ai_consent_what_added)
            ConsentRow(R.drawable.ic_server, R.string.ai_consent_who_label, R.string.ai_consent_who)
            ConsentRow(R.drawable.ic_sparkle, R.string.ai_consent_why_label, R.string.ai_consent_why)
            Text(
                stringResource(R.string.ai_consent_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (privacyPolicyUrl != null) PrivacyPolicyLink(privacyPolicyUrl, uriHandler)
            if (largeText) Box(Modifier.padding(bottom = FireflySpacing.sectionGap)) { buttons() }
        }
        if (!largeText) {
            Box(Modifier.padding(horizontal = FireflySpacing.screenX, vertical = FireflySpacing.commandGap)) { buttons() }
        }
    }
}

/** 아이콘은 읽지 않고 이름과 내용을 한 번에 읽는다. [detail]이 있으면 첫 줄을 굵게 하고 그 아래에 둔다. 큰 글꼴에서는 위아래로 쌓는다. */
@Composable
private fun ConsentRow(@DrawableRes icon: Int, @StringRes label: Int, @StringRes value: Int, @StringRes detail: Int? = null) {
    val stacked = LocalDensity.current.fontScale >= LARGE_FONT_SCALE
    val name = @Composable { modifier: Modifier, textModifier: Modifier ->
        Row(modifier, Arrangement.spacedBy(FireflySpacing.compact), Alignment.CenterVertically) {
            DecorativeIcon(icon, size = 16.sp)
            Text(stringResource(label), textModifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val content = @Composable { modifier: Modifier ->
        Column(modifier, Arrangement.spacedBy(4.dp)) {
            Text(stringResource(value), style = if (detail != null) FireflyType.itemValue else MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (stacked) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
            name(Modifier, Modifier)
            content(Modifier)
        }
    } else {
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(FireflySpacing.commandGap)) {
            // 세 줄의 내용이 같은 자리에서 시작하게 이름 자리를 맞춘다.
            name(Modifier.alignByBaseline(), Modifier.widthIn(min = with(LocalDensity.current) { 64.sp.toDp() }))
            content(Modifier.weight(1f).alignByBaseline())
        }
    }
}

/** 시트는 별도 창이라 화면의 [ANNOUNCEMENT]와 함께 떠 있다. 둘을 구분한다. */
internal const val AI_INFO_ANNOUNCEMENT = "aiInfoAnnouncement"

/**
 * `목표` 시트의 하위 화면 `AI와 내 정보`의 내용이다(iOS `AIInfoSection`). 제목은 시트의 머리줄이 보인다. 동의 여부와 관계없이 기록과 익명 계정을 지울 수 있다.
 * [account]에 서버 익명 계정의 세션이 있으면 삭제 버튼이 '목표·기록과 익명 계정 삭제'가 된다(#360). 기기 기록을 먼저 지우고
 * 서버가 204로 답하거나 계정이 이미 없다고 확인된 뒤에야 기기 세션이 지워진다. 계정 삭제가 실패하면 버튼이 남아 다시 시도할 수 있다.
 * 삭제 진행 상태와 결과 문구는 화면이 아니라 [model]이 갖는다. 서버 응답을 기다리는 동안 화면이 다시 만들어져도 삭제는 끝까지 가고,
 * 새 화면이 '삭제하는 중'과 결과 문구를 이어서 보여 주며 그동안 철회·삭제 버튼은 눌리지 않는다.
 */
@Composable
internal fun AIInfoSection(
    granted: Boolean,
    hasLocalData: Boolean,
    privacyPolicyUrl: String?,
    uriHandler: UriHandler,
    withdraw: () -> Unit,
    openLicenses: () -> Unit,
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
    // 철회하면 누른 버튼이 사라지므로 바뀐 상태 문장으로 초점을 옮긴다.
    val statusFocus = remember { FocusRequester() }
    var shownGranted by remember { mutableStateOf(granted) }
    LaunchedEffect(granted) {
        if (shownGranted && !granted) {
            withFrameNanos {}
            statusFocus.requestFocus()
        }
        shownGranted = granted
    }
    var announcement by remember { mutableStateOf("") }
    val deletingText = stringResource(R.string.deleting)
    LaunchedEffect(deleting) {
        // 삭제를 시작하면 초점을 옮기지 않고 알린다. 결과 문구처럼 알림이 사라진 뒤 한 프레임을 기다린다.
        if (deleting) withFrameNanos {}
        announcement = if (deleting) deletingText else ""
    }
    Announcement(announcement, tag = AI_INFO_ANNOUNCEMENT)
    Column(verticalArrangement = Arrangement.spacedBy(FireflySpacing.contentGap)) {
        Text(
            stringResource(if (granted) R.string.ai_info_consented else R.string.ai_info_not_consented),
            Modifier.focusRequester(statusFocus).focusable(),
            style = FireflyType.itemValue,
        )
        if (privacyPolicyUrl != null) PrivacyPolicyLink(privacyPolicyUrl, uriHandler)
        LinkButton(R.string.open_source_licenses, enabled = !deleting, onClick = openLicenses)
        if (granted) {
            CommandButton(
                R.string.ai_consent_withdraw,
                enabled = !deleting && !consentState.withdrawing,
                prominent = false,
                clickLabel = stringResource(R.string.ai_consent_withdraw_hint),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                onClick = withdraw,
            )
        }
        CrashReportSetting(enabled = !deleting)
        if (hasLocalData || hasAccount) {
            // 지우는 버튼은 위 묶음과 24 떨어진다.
            Box(Modifier.padding(top = FireflySpacing.sectionGap - FireflySpacing.contentGap)) {
                DestructiveButton(
                    if (hasAccount) R.string.delete_account_data else R.string.delete_device_data,
                    enabled = !deleting && sessionPresent != null,
                ) { confirming = true }
            }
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
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton({ confirming = false }, Modifier.heightIn(min = FireflySpacing.touchMin)) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@StringRes
private fun ConsentMessage.resource() = when (this) {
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
internal fun PrivacyPolicyLink(url: String, uriHandler: UriHandler) {
    LinkButton(R.string.privacy_policy) { runCatching { uriHandler.openUri(url) } }
}

@Composable
private fun LinkButton(@StringRes title: Int, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick,
        Modifier.heightIn(min = FireflySpacing.touchMin),
        enabled,
        // 본문 글과 왼쪽을 맞춘다.
        contentPadding = PaddingValues(vertical = FireflySpacing.compact),
    ) { Text(stringResource(title), textDecoration = TextDecoration.Underline) }
}

/** 지우는 버튼이다. [label]을 주면 TalkBack은 보이는 글자 대신 [label]을 읽는다. */
@Composable
internal fun DestructiveButton(
    @StringRes title: Int,
    enabled: Boolean = true,
    label: String? = null,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick,
        Modifier.fillMaxWidth().heightIn(min = FireflySpacing.touchMin)
            .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
        enabled,
        shape = FireflyShapes.button,
        colors = outlineButtonColors(MaterialTheme.colorScheme.error),
        border = outlineButtonBorder,
    ) { Text(stringResource(title), if (label != null) Modifier.clearAndSetSemantics {} else Modifier, textAlign = TextAlign.Center) }
}
