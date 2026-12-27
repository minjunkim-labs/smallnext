package dev.smallnext.app

import android.app.Application
import android.content.Intent
import dev.smallnext.app.auth.KeystoreSessionStore
import dev.smallnext.app.auth.SupabaseAnonymousIdentity
import dev.smallnext.app.auth.TurnstileChallenge
import dev.smallnext.app.data.AppDatabase
import dev.smallnext.app.progress.AIConsent
import dev.smallnext.app.progress.AccountDeletion
import dev.smallnext.app.progress.AnonymousAccount
import dev.smallnext.app.progress.ProgressFlow
import dev.smallnext.app.progress.ServerAI
import dev.smallnext.app.progress.ServerAISettings
import dev.smallnext.app.progress.SharedPreferencesConsentStore
import dev.smallnext.app.progress.SmallerHint
import dev.smallnext.app.progress.SuggestionReportSender
import dev.smallnext.app.progress.SuggestionReports
import dev.smallnext.app.progress.defaultSuggestionProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class SmallnextApplication : Application() {
    val database: AppDatabase by lazy { AppDatabase.open(this) }

    /** AI 전송 동의다. 동의 시트와 서버 공급자가 같은 값을 쓴다. */
    val consent: AIConsent by lazy { AIConsent(SharedPreferencesConsentStore(this)) }

    val smallerHint: SmallerHint by lazy { SmallerHint(this) }

    /**
     * 서버 익명 계정이다. `android_server_ai`가 켜져 있고 설정이 유효해 공급자가 만들어졌을 때만 있다.
     * [progressFlow]가 끝난 뒤에 읽는다. 동의 여부와 관계없이 계정을 지울 수 있게 앱 수명에 묶는다.
     */
    @Volatile
    var account: AccountDeletion? = null
        private set

    /** AI 제안 신고다. [account]와 같은 때에만 있다. */
    @Volatile
    var reports: SuggestionReports? = null
        private set

    private var openedCrashReports: CrashReports? = null

    /** 오류 기록의 선택과 SDK는 앱 수명에 묶는다. 화면을 다시 만들어도 SDK를 다시 시작하거나 다시 묻지 않는다. 메인 스레드에서만 부른다. */
    fun crashReports(flags: FeatureFlags, launch: Intent?): CrashReports? {
        if (!flags.usesCrashReports) return null
        return openedCrashReports ?: CrashReporting.reports(this, true, launch).also { openedCrashReports = it }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var openedFlow: Deferred<ProgressFlow>? = null

    /**
     * `android_core_flow` 경로에서만 연다. 진행 흐름과 대기 요청은 Activity가 아니라 앱 수명에 묶는다.
     * 처음 연 실행의 `android_server_ai`로 공급자를 고른다. 메인 스레드에서만 부른다.
     */
    fun progressFlow(flags: FeatureFlags): Deferred<ProgressFlow> = openedFlow ?: appScope.async {
        val settings = ServerAISettings.fromBuildConfig()
        val server = ServerAI.provider(flags.serverAI, settings, consent) { url, key, captcha ->
            val file = File(File(filesDir, KeystoreSessionStore.DIRECTORY), "session")
            val token: (suspend () -> String)? = captcha?.let { { TurnstileChallenge.shared.token(it) } }
            SupabaseAnonymousIdentity.create(url, key, KeystoreSessionStore(file), captchaToken = token).also {
                account = AnonymousAccount(settings.apiBaseUrl, it)
                val sender = SuggestionReportSender(settings.apiBaseUrl, it, consent)
                reports = SuggestionReports(CoroutineScope(SupervisorJob() + Dispatchers.Main), sender::send)
            }
        }
        ProgressFlow.open(database, server ?: defaultSuggestionProvider(), appScope)
    }.also { openedFlow = it }
}
