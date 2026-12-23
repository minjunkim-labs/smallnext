package dev.smallnext.app.progress

import dev.smallnext.app.auth.SupabaseAnonymousIdentity
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** `목표` 시트가 보는 서버 익명 계정이다. 화면 테스트는 가짜로 바꾼다. */
interface AccountDeletion {
    /**
     * 이 기기에 익명 계정의 세션이 있는지다. 세션 저장소를 읽지 못하면 있다고 본다. 삭제 버튼을 숨기지 않기 위해서다.
     * 디스크·Keystore를 읽으므로 메인 스레드에서 부르지 않는다.
     */
    fun exists(): Boolean

    /** 서버의 익명 계정을 지운다. 세션이 없으면 계정을 만들지 않고 끝낸다. 실패하면 [SuggestionException]을 던진다. */
    suspend fun delete()
}

/**
 * 동의 여부와 관계없이 서버의 익명 계정을 지울 수 있게 한다(App Review 5.1.1(v)). iOS `AnonymousAccount`와 같은 규칙이다.
 * `DELETE /v1/account`는 204만 성공이고 401은 거절이다. 그 밖의 응답과 전송 실패는 사용 불가다.
 * 리다이렉트를 따르지 않고 연결 실패를 다시 시도하지 않으며 시간 제한은 40초다. 토큰·UID를 로그에 남기지 않는다.
 */
class AnonymousAccount(
    baseUrl: String,
    private val identity: SupabaseAnonymousIdentity,
    client: OkHttpClient = OkHttpClient(),
) : AccountDeletion {
    private val url = baseUrl.takeIf(ServerSuggestionProvider::endpoint)?.toHttpUrlOrNull()?.resolve("v1/account")

    internal val client = ServerSuggestionProvider.hardened(client, TIMEOUT_SECONDS)

    override fun exists(): Boolean = identity.hasSession()

    override suspend fun delete() {
        val target = url ?: throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        // 세션 저장소(디스크·Keystore)를 읽고 지우므로 메인 스레드 밖에서 실행한다.
        withContext(Dispatchers.IO) { identity.deleteAccount { token -> send(target, token) } }
    }

    private suspend fun send(target: HttpUrl, token: String) {
        currentCoroutineContext().ensureActive()
        if (!ServerSuggestionProvider.validToken(token)) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        val http = Request.Builder()
            .url(target)
            .delete()
            .header("Authorization", "Bearer $token")
            .tag(AtomicBoolean::class.java, AtomicBoolean())
            .build()
        val status = try {
            client.newCall(http).awaitStatus()
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        }
        currentCoroutineContext().ensureActive()
        when (status) {
            204 -> Unit
            401 -> throw SuggestionException(SuggestionFailure.REJECTED)
            else -> throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        }
    }

    /** 응답 본문은 읽지 않는다. 취소하면 HTTP 호출을 끝낸다. */
    private suspend fun Call.awaitStatus(): Int = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) = continuation.resume(response.use { it.code })
        })
    }

    internal companion object {
        const val TIMEOUT_SECONDS = 40L
    }
}
