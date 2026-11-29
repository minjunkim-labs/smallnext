package dev.smallnext.app.progress

import dev.smallnext.app.auth.SessionStore
import dev.smallnext.app.auth.StoreSessionManager
import dev.smallnext.app.auth.SupabaseAnonymousIdentity
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * `DELETE /v1/account` 계약을 OkHttp 인터셉터 가짜 전송으로 확인한다. 이름은 iOS `ServerSuggestionProviderTests`와 같다.
 * 신원·세션 규칙은 [dev.smallnext.app.auth.SupabaseAnonymousIdentityTest]가 확인한다.
 */
class AnonymousAccountTest {
    private class Sent(val request: Request)

    private class ApiTransport : Interceptor {
        val requests = CopyOnWriteArrayList<Sent>()

        @Volatile var handler: ((Sent) -> Int)? = null

        @Volatile var failure: IOException? = null

        override fun intercept(chain: Interceptor.Chain): Response {
            val sent = Sent(chain.request()).also(requests::add)
            failure?.let { throw it }
            val handler = handler ?: run {
                while (!chain.call().isCanceled()) Thread.sleep(10)
                throw IOException("Canceled")
            }
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(handler(sent)).message("")
                .body(ByteArray(0).toResponseBody()).build()
        }
    }

    /** Auth 서버의 가짜다. 현재 사용자 조회는 [userGone]이면 `user_not_found`로 답한다. */
    private class AuthTransport : Interceptor {
        val paths = CopyOnWriteArrayList<String>()

        @Volatile var userGone = false

        override fun intercept(chain: Interceptor.Chain): Response {
            val path = chain.request().url.encodedPath
            paths += path
            val (code, body) = when {
                path == "/auth/v1/logout" -> 204 to ""
                path == "/auth/v1/user" && userGone -> 403 to """{"msg":"synthetic","error_code":"user_not_found"}"""
                path == "/auth/v1/user" ->
                    200 to """{"id":"00000000-0000-0000-0000-000000000001","aud":"authenticated","is_anonymous":true}"""
                else -> 500 to ""
            }
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("synthetic")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private class MemoryStore : SessionStore {
        @Volatile var value: String? = null

        override fun read(): String? = value

        override fun write(value: String) {
            this.value = value
        }

        override fun delete() {
            value = null
        }
    }

    private val api = ApiTransport()
    private val auth = AuthTransport()
    private fun storedSession() = StoreSessionManager.encode(
        UserSession(
            accessToken = "synthetic-old",
            refreshToken = "synthetic-refresh",
            expiresIn = 3600,
            tokenType = "bearer",
            user = UserInfo(aud = "authenticated", id = "00000000-0000-0000-0000-000000000001", isAnonymous = true),
            expiresAt = Clock.System.now() + 3600.seconds,
        ),
    )

    private val store = MemoryStore().apply { value = storedSession() }

    private fun account(baseUrl: String = "https://api.example.invalid", client: OkHttpClient = OkHttpClient.Builder().addInterceptor(api).build()) =
        AnonymousAccount(
            baseUrl,
            SupabaseAnonymousIdentity.create(
                "https://auth.example.invalid", "sb_publishable_synthetic", store, OkHttpClient.Builder().addInterceptor(auth).build(),
            ),
            client,
        )

    private suspend fun failure(block: suspend () -> Unit): SuggestionFailure? = try {
        block()
        null
    } catch (error: SuggestionException) {
        error.failure
    }

    /** iOS testAccountDeletionSucceedsOnlyOnNoContent. 204만 성공이고 401은 거절이며 그 밖의 응답은 사용 불가다. */
    @Test
    fun testAccountDeletionSucceedsOnlyOnNoContent() = runBlocking {
        api.handler = { 204 }
        account().delete()
        val sent = api.requests.single().request
        assertEquals("DELETE", sent.method)
        assertEquals("https://api.example.invalid/v1/account", sent.url.toString())
        assertEquals("Bearer synthetic-old", sent.header("Authorization"))
        assertNull(sent.body?.takeIf { it.contentLength() > 0 })
        // 서버가 지운 뒤에만 기기의 세션을 지운다.
        assertNull(store.value)

        for (status in listOf(200, 202, 400, 403, 404, 429, 500, 503, 302)) {
            store.value = storedSession()
            api.handler = { status }
            assertEquals("$status", SuggestionFailure.UNAVAILABLE, failure { account().delete() })
            assertNotNull("$status", store.value)
        }
    }

    /** 401은 거절이다. 그래도 Auth가 계정이 있다고 하면 삭제로 보지 않고 세션을 남긴다. 계정이 없다고 확인하면 삭제로 본다(204를 잃은 경우). */
    @Test
    fun unauthorizedCountsAsDeletedOnlyWhenAuthSaysTheAccountIsGone() = runBlocking {
        api.handler = { 401 }
        assertEquals(SuggestionFailure.UNAVAILABLE, failure { account().delete() })
        assertNotNull(store.value)
        assertEquals(1, api.requests.size)

        auth.userGone = true
        account().delete()
        assertNull(store.value)
        // 401을 받아도 DELETE를 다시 보내지 않는다.
        assertEquals(2, api.requests.size)
    }

    @Test
    fun transportFailureKeepsTheSession() = runBlocking {
        for (error in listOf(IOException("offline"), SocketTimeoutException("timeout"))) {
            api.failure = error
            assertEquals(SuggestionFailure.UNAVAILABLE, failure { account().delete() })
            assertNotNull(store.value)
        }
    }

    /** 세션이 없으면 요청을 보내지 않고 계정도 만들지 않는다. */
    @Test
    fun noSessionSendsNothing() = runBlocking {
        store.value = null
        api.handler = { 204 }
        val account = account()
        assertFalse(account.exists())
        account.delete()
        assertTrue(api.requests.isEmpty())
        assertTrue(auth.paths.isEmpty())
    }

    @Test
    fun existsFollowsTheStoredSession() {
        val account = account()
        assertTrue(account.exists())
        store.value = null
        assertFalse(account.exists())
    }

    /** 경로·query가 있거나 https가 아닌 주소로는 보내지 않는다. */
    @Test
    fun invalidServerAddressNeverSends() = runBlocking {
        api.handler = { 204 }
        for (address in listOf("http://api.example.invalid", "https://api.example.invalid/v1", "https://api.example.invalid?x=1", "https://user@api.example.invalid", "")) {
            assertEquals(address, SuggestionFailure.UNAVAILABLE, failure { account(address).delete() })
        }
        assertTrue(api.requests.isEmpty())
        assertNotNull(store.value)
    }

    /**
     * iOS는 `NoRedirect`와 `timeoutInterval = 40`이다. 주입한 클라이언트의 설정과 관계없이 같은 규칙을 쓴다.
     * 가짜 전송은 OkHttp의 재시도·후속 요청 단계 바깥에 있어 설정값과 네트워크 단계 차단을 직접 확인한다.
     */
    @Test
    fun accountDeletionNeverRedirectsRetriesAndTimesOutAt40Seconds() = runBlocking {
        val resend = Authenticator { _, response -> response.request }
        val loose = OkHttpClient.Builder().followRedirects(true).retryOnConnectionFailure(true).authenticator(resend)
            .proxyAuthenticator(resend).addInterceptor(api).build()
        val account = account(client = loose)
        assertFalse(account.client.followRedirects)
        assertFalse(account.client.followSslRedirects)
        assertFalse(account.client.retryOnConnectionFailure)
        assertEquals(Authenticator.NONE, account.client.authenticator)
        assertEquals(Authenticator.NONE, account.client.proxyAuthenticator)
        assertEquals(40_000, account.client.callTimeoutMillis)
        assertEquals(40_000, account.client.readTimeoutMillis)

        api.handler = { 204 }
        account.delete()
        val sent = api.requests.single().request
        val guard = account.client.networkInterceptors.single()
        var proceeded = 0
        val chain = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Interceptor.Chain::class.java)) { _, method, _ ->
            when (method.name) {
                "request" -> sent
                "proceed" -> Response.Builder().request(sent).protocol(Protocol.HTTP_1_1).code(503).message("")
                    .header("Retry-After", "0").body(ByteArray(0).toResponseBody()).build().also { proceeded++ }
                else -> error(method.name)
            }
        } as Interceptor.Chain
        assertEquals(503, guard.intercept(chain).code)
        try {
            guard.intercept(chain)
            fail("must not resend")
        } catch (_: IOException) {
        }
        assertEquals(1, proceeded)
    }

    /** 취소하면 HTTP 호출을 끝내고 세션을 남긴다. */
    @Test
    fun cancellationStopsTheRequestAndKeepsTheSession() = runBlocking {
        val job = async(Dispatchers.Default) { runCatching { account().delete() } }
        withTimeout(2_000) { while (api.requests.isEmpty()) delay(10) }
        job.cancel()
        job.join()
        assertNotNull(store.value)
    }
}
