package dev.smallnext.app.progress

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.google.gson.Gson
import dev.smallnext.app.R
import dev.smallnext.app.auth.SupabaseAnonymousIdentity
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 신고할 수 있는 AI 글이다. 사용자가 고친 글이 아니라 AI가 보낸 글만 담는다. */
data class ReportableSuggestion(val kind: Kind, val text: String) {
    enum class Kind(val raw: String) { ACTION("action"), QUESTION("question"), COMPLETION_CRITERIA("completion_criteria"), NOTICE("notice") }
}

enum class ReportReason(val raw: String, @param:StringRes val label: Int) {
    HARMFUL("harmful", R.string.report_harmful),
    OFFENSIVE("offensive", R.string.report_offensive),
    WRONG("wrong", R.string.report_wrong),
    OTHER("other", R.string.report_other),
}

/**
 * 제안 신고의 진행 상태다(iOS `SuggestionReports`). 화면이 아니라 앱 수명에 묶어, 시트를 닫거나 화면을 다시 만들어도 보내기가 끝까지 가고 결과가 남는다.
 * 상태는 메모리에만 있고 [scope]의 스레드에서 바꾼다.
 */
class SuggestionReports(
    private val scope: CoroutineScope,
    private val deliver: suspend (ReportableSuggestion, ReportReason) -> Unit,
) {
    enum class Status { SENDING, SENT, FAILED }

    private val statuses = mutableStateMapOf<ReportableSuggestion, Status>()

    fun status(suggestion: ReportableSuggestion): Status? = statuses[suggestion]

    /** 보내는 중이거나 보낸 글은 다시 보내지 않는다. */
    fun send(suggestion: ReportableSuggestion, reason: ReportReason) {
        if (statuses[suggestion].let { it == Status.SENDING || it == Status.SENT }) return
        statuses[suggestion] = Status.SENDING
        scope.launch {
            statuses[suggestion] = try {
                deliver(suggestion, reason)
                Status.SENT
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Status.FAILED
            }
        }
    }
}

/**
 * `POST /v1/suggestion-reports`로 제안 글·종류·이유만 보낸다(iOS `HTTPActionSuggestionProvider.report`). 204만 성공이다.
 * 이미 있는 익명 세션만 쓴다. 세션이 없으면 새로 가입하지 않고 실패한다. 동의를 철회했으면 보내지 않는다.
 * 리다이렉트를 따르지 않고 다시 보내지 않으며 시간 제한은 40초다. 글·토큰을 로그에 남기지 않는다.
 */
class SuggestionReportSender(
    baseUrl: String,
    private val identity: SupabaseAnonymousIdentity,
    private val consent: AIConsent,
    client: OkHttpClient = OkHttpClient(),
) {
    private val url = baseUrl.takeIf(ServerSuggestionProvider::endpoint)?.toHttpUrlOrNull()?.resolve("v1/suggestion-reports")
    private val client = ServerSuggestionProvider.hardened(client, AnonymousAccount.TIMEOUT_SECONDS)

    suspend fun send(suggestion: ReportableSuggestion, reason: ReportReason) = withContext(Dispatchers.IO) {
        val target = url ?: throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        if (!consent.isGranted()) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        val token = identity.existingSessionToken()
        // 토큰을 갱신하는 동안 동의를 철회했을 수 있다.
        if (!consent.isGranted() || !ServerSuggestionProvider.validToken(token)) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        val text = suggestion.text.run { if (codePointCount(0, length) > TEXT_LIMIT) substring(0, offsetByCodePoints(0, TEXT_LIMIT)) else this }
        val body = Gson().toJson(mapOf("kind" to suggestion.kind.raw, "reason" to reason.raw, "text" to text))
        val http = Request.Builder()
            .url(target)
            .post(body.toByteArray().toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer $token")
            .tag(AtomicBoolean::class.java, AtomicBoolean())
            .build()
        val status = try {
            client.newCall(http).awaitStatus()
        } catch (_: IOException) {
            throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        }
        if (status != 204) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
    }

    internal companion object {
        /** 서버가 받는 글자 수다. */
        const val TEXT_LIMIT = 2_000
    }
}

/** 서버 AI가 켜져 있을 때만 있다. 없으면 신고 버튼을 보이지 않는다. */
internal val LocalSuggestionReports = staticCompositionLocalOf<SuggestionReports?> { null }

/** 시트는 별도 창이라 화면의 [ANNOUNCEMENT]와 함께 떠 있다. 둘을 구분한다. */
internal const val REPORT_ANNOUNCEMENT = "reportAnnouncement"

/**
 * AI가 보낸 글 하나를 신고하는 조용한 버튼이다. 누르면 이유를 고르고, 고르면 바로 보낸다.
 * 보냈으면 버튼 자리에 결과가 남는다. 보내지 못했으면 버튼이 남아 다시 고를 수 있다. 동의가 없으면 보이지 않는다.
 */
@Composable
internal fun ReportSuggestion(kind: ReportableSuggestion.Kind, text: String) {
    val reports = LocalSuggestionReports.current ?: return
    if (LocalConsentGate.current.missing || text.isBlank()) return
    val suggestion = ReportableSuggestion(kind, text)
    val status = reports.status(suggestion)
    var choosing by rememberSaveable(kind, text) { mutableStateOf(false) }
    val result = when (status) {
        SuggestionReports.Status.SENT -> stringResource(R.string.report_sent)
        SuggestionReports.Status.FAILED -> stringResource(R.string.report_failed)
        SuggestionReports.Status.SENDING, null -> null
    }
    Column {
        Announcement(result.orEmpty(), tag = REPORT_ANNOUNCEMENT)
        if (status != SuggestionReports.Status.SENT) {
            TextButton(
                { choosing = true },
                Modifier.heightIn(min = FireflySpacing.touchMin),
                enabled = status != SuggestionReports.Status.SENDING,
                colors = ButtonDefaults.textButtonColors(contentColor = FireflyColors.inkSecondary, disabledContentColor = FireflyColors.inkSecondary),
                // 본문 글과 왼쪽을 맞춘다.
                contentPadding = PaddingValues(vertical = FireflySpacing.compact),
            ) { Text(stringResource(if (status == SuggestionReports.Status.SENDING) R.string.report_sending else R.string.report_suggestion)) }
        }
        if (result != null) Text(result, style = MaterialTheme.typography.bodyMedium, color = FireflyColors.inkSecondary)
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(R.string.report_title)) },
            // 큰 글꼴에서 이유가 잘리지 않게 스크롤한다.
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.report_note))
                    for (reason in ReportReason.entries) {
                        TextButton(
                            {
                                choosing = false
                                reports.send(suggestion, reason)
                            },
                            Modifier.fillMaxWidth().heightIn(min = FireflySpacing.touchMin),
                            contentPadding = PaddingValues(vertical = FireflySpacing.compact),
                        ) { Text(stringResource(reason.label), Modifier.fillMaxWidth(), color = FireflyColors.ink, textAlign = TextAlign.Start) }
                    }
                }
            },
            confirmButton = { TextButton({ choosing = false }, Modifier.heightIn(min = FireflySpacing.touchMin)) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
