package dev.smallnext.app.auth

import dev.smallnext.app.progress.ServerSuggestionProvider
import dev.smallnext.app.progress.SuggestionException
import dev.smallnext.app.progress.SuggestionFailure
import java.net.URI
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** 신규 익명 가입의 CAPTCHA 설정이다. iOS `TurnstileConfiguration`과 같은 검사다. 토큰·페이지 query는 로그에 남기지 않는다. */
class TurnstileConfiguration private constructor(
    /** `https://host[:port]` 형태의 정규화한 원점이다. 끝에 `/`가 없다. */
    val origin: String,
    val siteKey: String,
) {
    private val host = URI(origin).host
    private val port = URI(origin).port.takeIf { it != -1 } ?: HTTPS_PORT

    fun pageUrl(nonce: String) = "$origin/auth/captcha/?sitekey=$siteKey&nonce=$nonce"

    fun sameOrigin(address: String?): Boolean = try {
        val uri = URI(address)
        uri.scheme?.lowercase() == "https" && uri.host?.lowercase() == host &&
            (uri.port.takeIf { it != -1 } ?: HTTPS_PORT) == port && uri.rawUserInfo == null
    } catch (_: Exception) {
        false
    }

    /** main frame·정확한 페이지·원점·nonce가 맞는 성공 메시지의 토큰만 돌려준다. 아니면 [SuggestionFailure.UNAVAILABLE]이다. */
    fun messageToken(data: String?, frameUrl: String?, sourceOrigin: String?, mainFrame: Boolean, nonce: String): String {
        val message = try {
            Json.parseToJsonElement(data!!).jsonObject.mapValues { (_, value) ->
                (value as JsonPrimitive).takeIf { it.isString }!!.content
            }
        } catch (_: Exception) {
            throw unavailable()
        }
        val token = message["token"]
        if (!mainFrame || !sameOrigin(frameUrl) || !sameOrigin(sourceOrigin) || frameUrl != pageUrl(nonce) ||
            message["origin"] != origin || message["nonce"] != nonce || message["type"] != "success" ||
            token.isNullOrEmpty() || token.toByteArray().size > TOKEN_LIMIT || token.any(Char::isWhitespace)
        ) {
            throw unavailable()
        }
        return token
    }

    companion object {
        private const val HTTPS_PORT = 443
        private const val TOKEN_LIMIT = 4096
        private val siteKeyPattern = Regex("^[A-Za-z0-9_-]{1,256}$")

        private fun unavailable() = SuggestionException(SuggestionFailure.UNAVAILABLE)

        fun create(origin: String, siteKey: String): TurnstileConfiguration {
            if (!ServerSuggestionProvider.endpoint(origin) || !siteKeyPattern.matches(siteKey)) throw unavailable()
            val uri = URI(origin)
            val port = if (uri.port == -1 || uri.port == HTTPS_PORT) "" else ":${uri.port}"
            return TurnstileConfiguration("https://${uri.host.lowercase()}$port", siteKey)
        }

        /** 둘 다 비어 있으면 null이다. 하나만 있거나 값이 잘못되면 [SuggestionFailure.UNAVAILABLE]이다. */
        fun load(address: String, siteKey: String): TurnstileConfiguration? {
            if (address.isEmpty() && siteKey.isEmpty()) return null
            if (address.isEmpty() || siteKey.isEmpty()) throw unavailable()
            return create(address, siteKey)
        }
    }
}

/** 열려 있는 CAPTCHA 화면 하나를 앱 화면에 알린다. iOS `TurnstileChallenge`와 같다. 한 번에 하나만 연다. */
class TurnstileChallenge {
    class Request(val id: String, val configuration: TurnstileConfiguration)

    private val current = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = current
    private var pending: CompletableDeferred<String>? = null

    /** 사용자가 닫거나, 페이지가 실패하거나, [timeout]이 지나면 [SuggestionFailure.UNAVAILABLE]이다. */
    suspend fun token(configuration: TurnstileConfiguration, timeout: Duration = 120.seconds): String {
        val result = CompletableDeferred<String>()
        synchronized(this) {
            if (pending != null) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
            pending = result
            current.value = Request(UUID.randomUUID().toString(), configuration)
        }
        try {
            return withTimeout(timeout) { result.await() }
        } catch (_: TimeoutCancellationException) {
            throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        } finally {
            synchronized(this) {
                if (pending === result) {
                    pending = null
                    current.value = null
                }
            }
        }
    }

    /** [token]이 null이면 실패다. 지난 화면([id]가 다름)의 결과와 두 번째 결과는 무시한다. */
    fun finish(id: String, token: String?) = synchronized(this) {
        if (current.value?.id != id) return@synchronized
        val result = pending ?: return@synchronized
        if (token != null) result.complete(token) else result.completeExceptionally(SuggestionException(SuggestionFailure.UNAVAILABLE))
    }

    companion object {
        val shared = TurnstileChallenge()
    }
}
