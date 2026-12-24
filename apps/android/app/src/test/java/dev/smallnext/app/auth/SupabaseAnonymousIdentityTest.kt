package dev.smallnext.app.auth

import dev.smallnext.app.progress.SuggestionException
import dev.smallnext.app.progress.SuggestionFailure
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import java.util.Collections
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** iOS `UserServerAITests`의 신원 사례와 같은 결과를 가짜 Auth 전송과 가짜 저장소로 확인한다. 이름은 iOS 테스트 이름과 같다. */
class SupabaseAnonymousIdentityTest {
    @Test
    fun testConcurrentAnonymousSignInIsSharedAndSessionIsReused() = runBlocking {
        val f = fixture(delayMillis = 100)
        val tokens = listOf(async { f.identity.idToken() }, async { f.identity.idToken() }).awaitAll()
        assertEquals(listOf("synthetic-access", "synthetic-access"), tokens)
        assertEquals("synthetic-access", f.identity.idToken())
        assertEquals(listOf("/auth/v1/signup"), f.transport.paths)
        assertNotNull(f.store.value)
    }

    @Test
    fun testRestoredSessionRefreshesWithoutAnotherAnonymousSignUp() = runBlocking {
        val f = fixture(delayMillis = 100)
        f.store.value = StoreSessionManager.encode(session(expired = true))
        val tokens = listOf(async { f.identity.idToken() }, async { f.identity.idToken() }).awaitAll()
        assertEquals(listOf("synthetic-access", "synthetic-access"), tokens)
        assertEquals(listOf("/auth/v1/token"), f.transport.paths)
    }

    @Test
    fun testRefreshFailureDoesNotCreateAnotherAnonymousAccount() = runBlocking {
        val f = fixture(status = 401)
        f.store.value = StoreSessionManager.encode(session(expired = true))
        assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
        assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
        assertEquals(listOf("/auth/v1/token", "/auth/v1/token"), f.transport.paths)
    }

    /** 서버가 지운 계정의 세션은 버리고, 같은 요청에서 기존 경로(CAPTCHA 포함)로 한 번만 새로 가입한다. */
    @Test
    fun goneAccountIsReplacedByOneNewSignUp() = runBlocking {
        for (code in listOf("refresh_token_not_found", "session_not_found", "user_not_found")) {
            var asked = 0
            val f = fixture(captchaToken = { asked += 1; "synthetic-captcha" })
            f.transport.refreshRejection = 400 to code
            f.store.value = StoreSessionManager.encode(session(expired = true))
            val tokens = listOf(async { f.identity.idToken() }, async { f.identity.idToken() }).awaitAll()
            assertEquals(code, listOf("synthetic-access", "synthetic-access"), tokens)
            // SDK가 뒤늦게 세션을 지워도 새 세션을 계속 쓴다.
            delay(50)
            assertEquals(code, "synthetic-access", f.identity.idToken())
            assertEquals(code, listOf("/auth/v1/token", "/auth/v1/signup"), f.transport.paths)
            assertEquals(1, asked)
            assertTrue(f.transport.bodies.last().contains("\"captcha_token\":\"synthetic-captcha\""))
            assertEquals("synthetic-access", StoreSessionManager.decode(f.store.value!!).accessToken)
        }
    }

    /** 계정이 없어졌다는 답이 아니면 저장한 세션을 그대로 두고 가입하지 않는다. */
    @Test
    fun otherRefreshRejectionsKeepTheSessionAndNeverSignUp() = runBlocking {
        val rejections = listOf(
            400 to "session_expired", 400 to "refresh_token_already_used", 400 to "user_banned", 400 to "validation_failed",
            400 to "some_future_code", 400 to null, 401 to "bad_jwt", 403 to null, 404 to null,
            429 to "over_request_rate_limit", 500 to "unexpected_failure", 502 to null, 503 to null, 504 to "request_timeout",
        )
        for (rejection in rejections) {
            val f = fixture(captchaToken = { error("must not ask for CAPTCHA") })
            f.transport.refreshRejection = rejection
            val stored = StoreSessionManager.encode(session(expired = true))
            f.store.value = stored
            repeat(2) { assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() } }
            assertEquals("$rejection", listOf("/auth/v1/token", "/auth/v1/token"), f.transport.paths)
            assertEquals("$rejection", stored, f.store.value)
        }
    }

    /** 없어진 계정이어도 삭제와 신고는 가입하지 않는다. 처음에는 사용 불가로 끝나며 세션을 버리고, 다시 누른 삭제는 끝난다. 그 뒤의 제안 요청은 새로 가입한다. */
    @Test
    fun goneAccountIsNotReplacedByDeletionOrExistingSessionToken() = runBlocking {
        for (code in listOf("refresh_token_not_found", "session_not_found")) {
            val f = fixture()
            f.transport.refreshRejection = 400 to code
            f.store.value = StoreSessionManager.encode(session(expired = true))
            assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.deleteAccount { fail("an expired token must not be sent") } }
            assertNull(code, f.store.value)
            f.identity.deleteAccount { fail("no session means no account to delete") }
            assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.existingSessionToken() }
            assertFalse(f.transport.paths.contains("/auth/v1/signup"))
            delay(50)
            assertEquals(code, "synthetic-access", f.identity.idToken())
            assertEquals(1, f.transport.paths.count { it == "/auth/v1/signup" })
        }
    }

    /** 없어진 세션을 버린 뒤에도 키·저장소·CAPTCHA가 실패하면 가입하지 않는다. */
    @Test
    fun goneAccountIsNotReplacedWhenStorageOrCaptchaFails() = runBlocking {
        for (failure in listOf("prepare", "delete", "captcha")) {
            val f = fixture(captchaToken = { if (failure == "captcha") throw SuggestionException(SuggestionFailure.UNAVAILABLE) else "synthetic-captcha" })
            f.transport.refreshRejection = 400 to "refresh_token_not_found"
            f.store.failPrepare = failure == "prepare"
            f.store.ignoreDeletes = failure == "delete"
            f.store.value = StoreSessionManager.encode(session(expired = true))
            assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
            assertEquals(failure, listOf("/auth/v1/token"), f.transport.paths)
        }
    }

    /** 가입·갱신이 서버에 닿지 못하면 사용 불가가 아니라 연결 끊김이다. 저장소의 IOException과 Auth 거절은 사용 불가로 남는다. */
    @Test
    fun networkFailureDuringSignUpOrRefreshIsConnectionLost() = runBlocking {
        val failures = listOf(java.net.UnknownHostException(), java.net.ConnectException(), java.net.SocketTimeoutException())
        for (expired in listOf(false, true)) for (failure in failures) {
            val f = fixture()
            if (expired) f.store.value = StoreSessionManager.encode(session(expired = true))
            f.transport.networkFailure = failure
            assertFailure(SuggestionFailure.CONNECTION_LOST) { f.identity.idToken() }
            assertEquals("$failure", listOf(if (expired) "/auth/v1/token" else "/auth/v1/signup"), f.transport.paths)
        }
        val locked = fixture()
        locked.store.failReads = true
        assertFailure(SuggestionFailure.UNAVAILABLE) { locked.identity.idToken() }
    }

    @Test
    fun testAuthenticationFailureDoesNotRetry() = runBlocking {
        val f = fixture(status = 403, delayMillis = 100)
        val waiters = listOf(async { runCatching { f.identity.idToken() } }, async { runCatching { f.identity.idToken() } }).awaitAll()
        for (result in waiters) assertEquals(SuggestionFailure.UNAVAILABLE, (result.exceptionOrNull() as SuggestionException).failure)
        assertEquals(listOf("/auth/v1/signup"), f.transport.paths)
        // 사용자가 다시 요청했을 때만 한 번 더 보낸다.
        assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
        assertEquals(2, f.transport.paths.size)
    }

    @Test
    fun testCancellationDoesNotReturnTokenOrCancelAnotherWaiter() = runBlocking {
        val f = fixture(delayMillis = 200)
        val cancelled = async { f.identity.idToken() }
        repeat(100) { if (f.transport.paths.isEmpty()) delay(5) }
        cancelled.cancel()
        val other = async { f.identity.idToken() }
        try {
            cancelled.await()
            fail("must cancel")
        } catch (_: CancellationException) {
        }
        assertEquals("synthetic-access", other.await())
        assertEquals(listOf("/auth/v1/signup"), f.transport.paths)
    }

    @Test
    fun testStorageFailureNeverCreatesAccountOrReturnsUnpersistedToken() = runBlocking {
        for (readFailure in listOf(true, false)) {
            val f = fixture()
            f.store.failReads = readFailure
            f.store.failWrites = !readFailure
            assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
            assertEquals(if (readFailure) 0 else 1, f.transport.paths.size)
        }
    }

    /** Android 추가: 첫 실행에서 Keystore 키를 쓸 수 없으면 가입 요청을 보내지 않는다. */
    @Test
    fun unavailableKeyNeverCreatesAccount() = runBlocking {
        val f = fixture()
        f.store.failPrepare = true
        assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
        assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
        assertTrue(f.transport.paths.isEmpty())
    }

    /** Android 추가: 복호화는 됐지만 SDK가 읽지 못한 세션도 새 계정으로 바꾸지 않는다. */
    @Test
    fun unreadableStoredSessionNeverCreatesAccount() = runBlocking {
        val f = fixture()
        f.store.value = "not a session"
        assertFailure(SuggestionFailure.UNAVAILABLE) { f.identity.idToken() }
        assertTrue(f.transport.paths.isEmpty())
    }

    @Test
    fun testNonAnonymousSessionIsRejectedWithoutNetwork() = runBlocking {
        for (expired in listOf(false, true)) {
            val f = fixture()
            f.store.value = StoreSessionManager.encode(session(expired = expired, anonymous = false))
            assertFailure(SuggestionFailure.REJECTED) { f.identity.idToken() }
            assertTrue(f.transport.paths.isEmpty())
        }
    }

    /** 로컬 로그아웃은 이 기기의 세션만 지운다. 다음 요청은 새 익명 가입이다. */
    @Test
    fun localSignOutRemovesOnlyTheStoredSession() = runBlocking {
        val f = fixture()
        f.identity.idToken()
        f.identity.signOutLocally()
        assertNull(f.store.value)
        assertEquals(listOf("/auth/v1/signup", "/auth/v1/logout"), f.transport.paths)
        assertEquals("local", f.transport.logoutScope)
    }

    /** 진행 중인 가입이 끝난 뒤에 로그아웃한다. 로그아웃 뒤에 세션이 다시 저장되지 않는다. */
    @Test
    fun localSignOutWaitsForPendingSignUp() = runBlocking {
        val f = fixture(delayMillis = 200)
        val token = async { f.identity.idToken() }
        repeat(100) { if (f.transport.paths.isEmpty()) delay(5) }
        f.identity.signOutLocally()
        assertEquals("synthetic-access", token.await())
        assertNull(f.store.value)
        assertEquals(listOf("/auth/v1/signup", "/auth/v1/logout"), f.transport.paths)
    }

    /**
     * iOS testAccountDeletionNeverSignsUpAndKeepsTheSessionUntilTheServerDeletes. 세션이 없으면 가입도 삭제도 하지 않는다.
     * 서버 삭제가 실패하면 세션을 남기고, 204를 잃은 뒤의 401은 Auth가 `user_not_found`로 확인할 때만 삭제로 본다.
     */
    @Test
    fun testAccountDeletionNeverSignsUpAndKeepsTheSessionUntilTheServerDeletes() = runBlocking {
        val empty = fixture()
        assertFalse(empty.identity.hasSession())
        empty.identity.deleteAccount { fail("no session means no account to delete") }
        assertEquals(emptyList<String>(), empty.transport.paths)

        val failing = fixture()
        failing.store.value = StoreSessionManager.encode(session())
        assertFailure(SuggestionFailure.UNAVAILABLE) { failing.identity.deleteAccount { throw SuggestionException(SuggestionFailure.CONNECTION_LOST) } }
        assertTrue(failing.identity.hasSession())
        assertNotNull(failing.store.value)

        val f = fixture()
        f.store.value = StoreSessionManager.encode(session())
        val sent = mutableListOf<String>()
        f.identity.deleteAccount { sent.add(it) }
        assertEquals(listOf("synthetic-old"), sent)
        assertFalse(f.identity.hasSession())
        assertNull(f.store.value)
        assertFalse(f.transport.paths.contains("/auth/v1/signup"))

        // 204를 잃었다. 다시 시도하면 401이고, 계정이 아직 있으면 삭제로 보지 않는다. 지운 뒤에야 삭제로 본다.
        val lost = fixture()
        lost.store.value = StoreSessionManager.encode(session())
        assertFailure(SuggestionFailure.UNAVAILABLE) { lost.identity.deleteAccount { throw SuggestionException(SuggestionFailure.REJECTED) } }
        assertTrue(lost.identity.hasSession())
        lost.transport.userGone = true
        lost.identity.deleteAccount { throw SuggestionException(SuggestionFailure.REJECTED) }
        assertFalse(lost.identity.hasSession())
        assertFalse(lost.transport.paths.contains("/auth/v1/signup"))

        // 서버가 401이 아니라 다른 이유로 실패하면 계정이 없어도 확인하지 않는다.
        val other = fixture()
        other.store.value = StoreSessionManager.encode(session())
        other.transport.userGone = true
        assertFailure(SuggestionFailure.UNAVAILABLE) { other.identity.deleteAccount { throw SuggestionException(SuggestionFailure.FAILED) } }
        assertTrue(other.identity.hasSession())
        assertFalse(other.transport.paths.contains("/auth/v1/user"))
    }

    /** 읽지 못하는 세션·잠긴 저장소·비익명 세션은 세션이 있다고 보고, 삭제를 성공으로 표시하지 않고 보내지도 않는다. */
    @Test
    fun accountDeletionNeverSendsForUnreadableOrNonAnonymousSessions() = runBlocking {
        val unreadable = fixture()
        unreadable.store.value = "not a session"
        assertTrue(unreadable.identity.hasSession())
        assertFailure(SuggestionFailure.UNAVAILABLE) { unreadable.identity.deleteAccount { fail("an unreadable session must not send") } }
        assertEquals("not a session", unreadable.store.value)

        val locked = fixture()
        locked.store.value = StoreSessionManager.encode(session())
        locked.store.failReads = true
        assertTrue(locked.identity.hasSession())
        assertFailure(SuggestionFailure.UNAVAILABLE) { locked.identity.deleteAccount { fail("a locked store must not send") } }

        val named = fixture()
        named.store.value = StoreSessionManager.encode(session(anonymous = false))
        assertFailure(SuggestionFailure.UNAVAILABLE) { named.identity.deleteAccount { fail("only an anonymous account is deleted") } }
        assertTrue(named.transport.paths.isEmpty())
        assertNotNull(named.store.value)

        for (f in listOf(unreadable, locked, named)) assertFalse(f.transport.paths.contains("/auth/v1/signup"))
    }

    /** 서버에서 지운 뒤 로그아웃 요청이 닿지 못해도 지운 계정의 세션은 남기지 않는다. */
    @Test
    fun deletedAccountSessionIsClearedEvenWhenLogoutCannotReachTheServer() = runBlocking {
        val f = fixture()
        f.transport.logoutFails = true
        f.store.value = StoreSessionManager.encode(session())
        f.identity.deleteAccount { }
        assertNull(f.store.value)
        assertFalse(f.identity.hasSession())
    }

    /**
     * 204를 잃은 뒤 다시 시도하면 계정이 이미 지워져 갱신이 거절될 수 있다. 토큰이 아직 만료되지 않았으면(갱신 여유 60초 안)
     * 갱신 실패로 멈추지 않고 서버와 `user_not_found` 확인까지 간다. 이미 만료된 토큰은 삭제로 볼 수 없어 사용 불가로 끝난다. 서버에 세션이 없다는 답이면 세션만 버린다.
     */
    @Test
    fun refreshRejectionNearExpiryStillReachesTheDeletionCheck() = runBlocking {
        val near = fixture(status = 403, errorCode = "refresh_token_not_found")
        near.store.value = StoreSessionManager.encode(session(expiresInSeconds = 30))
        near.transport.userGone = true
        val sent = mutableListOf<String>()
        near.identity.deleteAccount { sent.add(it); throw SuggestionException(SuggestionFailure.REJECTED) }
        assertEquals(listOf("synthetic-old"), sent)
        assertNull(near.store.value)
        assertFalse(near.transport.paths.contains("/auth/v1/signup"))

        // 계정이 아직 있으면 같은 경로에서도 삭제로 보지 않는다.
        val alive = fixture(status = 403, errorCode = "refresh_token_not_found")
        alive.store.value = StoreSessionManager.encode(session(expiresInSeconds = 30))
        assertFailure(SuggestionFailure.UNAVAILABLE) { alive.identity.deleteAccount { throw SuggestionException(SuggestionFailure.REJECTED) } }
        assertNotNull(alive.store.value)

        val expired = fixture(status = 403, errorCode = "refresh_token_not_found")
        expired.store.value = StoreSessionManager.encode(session(expired = true))
        expired.transport.userGone = true
        assertFailure(SuggestionFailure.UNAVAILABLE) { expired.identity.deleteAccount { fail("an expired token must not be sent") } }
        assertNull(expired.store.value)
        assertFalse(expired.transport.paths.contains("/auth/v1/signup"))
    }

    /** 삭제 전에 시작해 락을 기다리던 토큰 요청은 삭제 뒤에 새 익명 계정을 만들지 않는다. 삭제 뒤의 새 요청은 가입한다. */
    @Test
    fun tokenRequestQueuedBeforeDeletionNeverSignsUpAfterIt() = runBlocking {
        val f = fixture()
        f.store.value = StoreSessionManager.encode(session())
        val gate = CompletableDeferred<Unit>()
        val deleting = async { f.identity.deleteAccount { gate.await() } }
        delay(100)
        val queued = async { runCatching { f.identity.idToken() } }
        delay(100)
        gate.complete(Unit)
        deleting.await()
        assertEquals(SuggestionFailure.UNAVAILABLE, (queued.await().exceptionOrNull() as SuggestionException).failure)
        assertNull(f.store.value)
        assertFalse(f.transport.paths.contains("/auth/v1/signup"))

        assertEquals("synthetic-access", f.identity.idToken())
        assertEquals(1, f.transport.paths.count { it == "/auth/v1/signup" })
    }

    /** iOS `UserServerAI`처럼 CAPTCHA 토큰은 신규 익명 가입에만 보낸다. 닫거나 실패하면 가입 요청을 보내지 않는다. */
    @Test
    fun captchaTokenIsSentOnlyWithNewAnonymousSignUp() = runBlocking {
        var asked = 0
        val f = fixture(captchaToken = { asked += 1; "synthetic-captcha" })
        assertEquals("synthetic-access", f.identity.idToken())
        assertEquals("synthetic-access", f.identity.idToken())
        assertEquals(1, asked)
        assertEquals(listOf("/auth/v1/signup"), f.transport.paths)
        assertTrue(f.transport.bodies.single().contains("\"captcha_token\":\"synthetic-captcha\""))

        val refresh = fixture(captchaToken = { error("refresh must not ask for CAPTCHA") })
        refresh.store.value = StoreSessionManager.encode(session(expired = true))
        assertEquals("synthetic-access", refresh.identity.idToken())
        assertEquals(listOf("/auth/v1/token"), refresh.transport.paths)

        val closed = fixture(captchaToken = { throw SuggestionException(SuggestionFailure.UNAVAILABLE) })
        assertFailure(SuggestionFailure.UNAVAILABLE) { closed.identity.idToken() }
        assertTrue(closed.transport.paths.isEmpty())
        assertNull(closed.store.value)
    }

    private suspend fun assertFailure(expected: SuggestionFailure, block: suspend () -> Unit) {
        try {
            block()
            fail("must fail with $expected")
        } catch (error: SuggestionException) {
            assertEquals(expected, error.failure)
        }
    }

    private fun session(expired: Boolean = false, anonymous: Boolean = true, expiresInSeconds: Int? = null) = UserSession(
        accessToken = "synthetic-old",
        refreshToken = "synthetic-refresh",
        expiresIn = 3600,
        tokenType = "bearer",
        user = UserInfo(aud = "authenticated", id = "00000000-0000-0000-0000-000000000001", isAnonymous = anonymous),
        expiresAt = Clock.System.now() + (expiresInSeconds ?: if (expired) -60 else 3600).seconds,
    )

    private class Fixture(val identity: SupabaseAnonymousIdentity, val transport: AuthTransport, val store: MemoryStore)

    private fun fixture(
        status: Int = 200,
        delayMillis: Long = 0,
        errorCode: String = "invalid_credentials",
        captchaToken: (suspend () -> String)? = null,
    ): Fixture {
        val transport = AuthTransport(status, delayMillis, errorCode)
        val store = MemoryStore()
        val client = OkHttpClient.Builder().addInterceptor(transport).build()
        val identity = SupabaseAnonymousIdentity.create("https://auth.example.invalid", "sb_publishable_synthetic", store, client, captchaToken)
        return Fixture(identity, transport, store)
    }

    private class AuthTransport(private val status: Int, private val delayMillis: Long, private val errorCode: String) : Interceptor {
        val paths: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val bodies: MutableList<String> = Collections.synchronizedList(mutableListOf())

        @Volatile var logoutScope: String? = null

        /** Auth가 현재 사용자를 조회하면 계정이 없다고(`user_not_found`) 답한다. */
        @Volatile var userGone = false

        @Volatile var logoutFails = false

        /** 갱신 요청만 이 상태와 `error_code`(null이면 JSON이 아닌 본문)로 거절한다. 가입은 [status]를 따른다. */
        @Volatile var refreshRejection: Pair<Int, String?>? = null

        /** 가입·갱신 요청이 서버에 닿지 못한 것처럼 던질 예외다. */
        @Volatile var networkFailure: java.io.IOException? = null

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            paths += request.url.encodedPath
            bodies += request.body?.let { body -> okio.Buffer().also(body::writeTo).readUtf8() } ?: ""
            if (request.url.encodedPath == "/auth/v1/logout") {
                logoutScope = request.url.queryParameter("scope")
                if (logoutFails) throw java.io.IOException("synthetic network failure")
                return response(chain, 204, "")
            }
            if (request.url.encodedPath == "/auth/v1/user") {
                return if (userGone) {
                    response(chain, 403, """{"msg":"synthetic","error_code":"user_not_found"}""")
                } else {
                    response(chain, 200, """{"id":"00000000-0000-0000-0000-000000000001","aud":"authenticated","is_anonymous":true}""")
                }
            }
            networkFailure?.let { throw it }
            refreshRejection?.takeIf { request.url.encodedPath == "/auth/v1/token" }?.let { (code, error) ->
                return response(chain, code, error?.let { """{"code":$code,"msg":"synthetic","error_code":"$it"}""" } ?: "<html></html>")
            }
            if (delayMillis > 0) Thread.sleep(delayMillis)
            val body = if (status == 200) {
                """{"access_token":"synthetic-access","token_type":"bearer","expires_in":3600,"refresh_token":"synthetic-refresh-new",""" +
                    """"user":{"id":"00000000-0000-0000-0000-000000000001","aud":"authenticated","is_anonymous":true}}"""
            } else {
                """{"msg":"synthetic rejection","error_code":"$errorCode"}"""
            }
            return response(chain, status, body)
        }

        private fun response(chain: Interceptor.Chain, code: Int, body: String) = Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("synthetic")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private class MemoryStore : SessionStore {
        @Volatile var value: String? = null

        @Volatile var failReads = false

        @Volatile var failWrites = false

        @Volatile var failPrepare = false

        @Volatile var ignoreDeletes = false

        override fun prepare() {
            if (failPrepare) error("synthetic key failure")
        }

        override fun read(): String? {
            if (failReads) throw java.io.IOException("synthetic read failure")
            return value
        }

        override fun write(value: String) {
            if (failWrites) throw java.io.IOException("synthetic write failure")
            this.value = value
        }

        override fun delete() {
            if (!ignoreDeletes) value = null
        }
    }
}
