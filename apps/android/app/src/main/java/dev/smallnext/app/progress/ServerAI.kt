package dev.smallnext.app.progress

import dev.smallnext.app.BuildConfig
import dev.smallnext.app.auth.SupabaseAnonymousIdentity
import dev.smallnext.app.auth.TurnstileConfiguration
import java.net.URI
import okhttp3.OkHttpClient

/** Git 밖 Gradle 설정(`SMALLNEXT_*`)이 빌드 값으로 넣은 공개 client 설정이다. 없으면 빈 문자열이다. */
data class ServerAISettings(
    val apiBaseUrl: String,
    val supabaseUrl: String,
    val publishableKey: String,
    val privacyPolicyUrl: String,
    val captchaUrl: String = "",
    val turnstileSiteKey: String = "",
) {
    companion object {
        fun fromBuildConfig() = ServerAISettings(
            BuildConfig.API_BASE_URL, BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_PUBLISHABLE_KEY,
            BuildConfig.PRIVACY_POLICY_URL, BuildConfig.AUTH_CAPTCHA_URL, BuildConfig.TURNSTILE_SITE_KEY,
        )
    }
}

/** `android_server_ai`로 사용자 서버 공급자를 고른다. iOS `UserServerAI.configured`와 같은 검사다. iOS `user_server_ai`는 읽지 않는다. */
object ServerAI {
    private val publishableKey = Regex("^sb_publishable_[A-Za-z0-9_-]+$")

    /**
     * OFF면 null이다. 호출한 쪽이 빌드별 기본 공급자(Debug 고정, Release `사용 불가`)를 쓴다.
     * 설정이 없거나 잘못되면 [identity]를 부르지 않고 `사용 불가` 공급자를 돌려준다.
     * 서버 공급자는 [consent]가 요청마다 허락할 때만 보낸다. 토큰을 받은 뒤 보내기 직전에도 확인한다.
     */
    fun provider(
        enabled: Boolean,
        settings: ServerAISettings,
        consent: AIConsent,
        client: () -> OkHttpClient = { OkHttpClient() },
        identity: (projectUrl: String, publishableKey: String, captcha: TurnstileConfiguration?) -> SupabaseAnonymousIdentity,
    ): ActionSuggestionProvider? {
        if (!enabled) return null
        fun value(text: String) = text.takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) }
        val api = value(settings.apiBaseUrl)?.takeIf(ServerSuggestionProvider::endpoint)
        val project = value(settings.supabaseUrl)?.takeIf(ServerSuggestionProvider::endpoint)
        val key = value(settings.publishableKey)?.takeIf(publishableKey::matches)
        // CAPTCHA 두 값은 둘 다 없거나 둘 다 유효해야 한다. 하나만 있거나 잘못되면 Auth client를 만들지 않는다.
        val captcha = runCatching { TurnstileConfiguration.load(settings.captchaUrl, settings.turnstileSiteKey) }
        if (api == null || project == null || key == null || !privacyPolicy(settings.privacyPolicyUrl) || captcha.isFailure) {
            return UnavailableSuggestionProvider
        }
        val account = identity(project, key, captcha.getOrNull())
        val token: suspend () -> String = {
            val value = account.idToken()
            // 가입·갱신을 기다리는 동안 철회할 수 있어 보내기 직전에 다시 확인한다.
            if (!consent.isGranted()) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
            value
        }
        return ConsentGatedProvider(ServerSuggestionProvider.create(api, token, client()), consent)
    }

    /** 사용자 정보가 없는 https 처리방침 주소만 받는다. iOS `AIConsent.privacyPolicyURL`과 같다. */
    fun privacyPolicy(address: String): Boolean = try {
        val uri = URI(address)
        address.none(Char::isWhitespace) && uri.scheme?.lowercase() == "https" && !uri.host.isNullOrEmpty() && uri.rawUserInfo == null
    } catch (_: Exception) {
        false
    }
}
