package dev.smallnext.app.progress

import com.google.gson.JsonParser
import dev.smallnext.app.auth.SessionStore
import dev.smallnext.app.auth.StoreSessionManager
import dev.smallnext.app.auth.SupabaseAnonymousIdentity
import io.github.jan.supabase.auth.user.UserInfo
import io.github.jan.supabase.auth.user.UserSession
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `POST /v1/suggestion-reports` 계약과 신고의 진행 상태를 확인한다. */
class SuggestionReportsTest {
    private class MemoryStore(@Volatile var value: String?) : SessionStore {
        override fun read(): String? = value

        override fun write(value: String) {
            this.value = value
        }

        override fun delete() {
            value = null
        }
    }

    private class Consent(@Volatile var granted: Boolean) : ConsentStore {
        override fun read() = granted

        override fun write(granted: Boolean): Boolean {
            this.granted = granted
            return true
        }
    }

    private class Transport(@Volatile var status: Int = 204) : Interceptor {
        val requests = CopyOnWriteArrayList<Request>()

        @Volatile var failure: IOException? = null

        override fun intercept(chain: Interceptor.Chain): Response {
            requests += chain.request()
            failure?.let { throw it }
            return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("")
                .body(ByteArray(0).toResponseBody()).build()
        }
    }

    private val api = Transport()
    private val auth = Transport(500)
    private val consent = Consent(true)
    private val store = MemoryStore(
        StoreSessionManager.encode(
            UserSession(
                accessToken = "synthetic-token",
                refreshToken = "synthetic-refresh",
                expiresIn = 3600,
                tokenType = "bearer",
                user = UserInfo(aud = "authenticated", id = "00000000-0000-0000-0000-000000000001", isAnonymous = true),
                expiresAt = Clock.System.now() + 3600.seconds,
            ),
        ),
    )

    private fun sender(baseUrl: String = "https://api.example.invalid") = SuggestionReportSender(
        baseUrl,
        SupabaseAnonymousIdentity.create(
            "https://auth.example.invalid", "sb_publishable_synthetic", store, OkHttpClient.Builder().addInterceptor(auth).build(),
        ),
        AIConsent(consent),
        OkHttpClient.Builder().addInterceptor(api).build(),
    )

    private val action = ReportableSuggestion(ReportableSuggestion.Kind.ACTION, "펜 하나 옮기기\n펜이 펜꽂이에 있다")

    private suspend fun failure(block: suspend () -> Unit): SuggestionFailure? = try {
        block()
        null
    } catch (error: SuggestionException) {
        error.failure
    }

    @Test
    fun reportSendsOnlyKindReasonAndText() = runBlocking {
        sender().send(action, ReportReason.HARMFUL)
        val sent = api.requests.single()
        assertEquals("POST", sent.method)
        assertEquals("https://api.example.invalid/v1/suggestion-reports", sent.url.toString())
        assertEquals("Bearer synthetic-token", sent.header("Authorization"))
        assertEquals("application/json", sent.body?.contentType().toString())
        val body = Buffer().also { sent.body!!.writeTo(it) }.readUtf8()
        assertEquals(
            JsonParser.parseString("""{"kind":"action","reason":"harmful","text":"펜 하나 옮기기\n펜이 펜꽂이에 있다"}"""),
            JsonParser.parseString(body),
        )
    }

    /** 서버는 유니코드 문자 2,000자까지 받는다. 이모지를 반으로 자르지 않는다. */
    @Test
    fun longTextIsCutAtTheServerLimit() = runBlocking {
        sender().send(ReportableSuggestion(ReportableSuggestion.Kind.NOTICE, "🌙".repeat(2_001)), ReportReason.OTHER)
        val body = Buffer().also { api.requests.single().body!!.writeTo(it) }.readUtf8()
        assertEquals("🌙".repeat(2_000), JsonParser.parseString(body).asJsonObject["text"].asString)
    }

    @Test
    fun onlyNoContentCountsAsSent() = runBlocking {
        for (status in listOf(200, 302, 400, 401, 403, 404, 429, 503)) {
            api.status = status
            assertEquals("$status", SuggestionFailure.UNAVAILABLE, failure { sender().send(action, ReportReason.WRONG) })
        }
        api.failure = IOException("offline")
        assertEquals(SuggestionFailure.UNAVAILABLE, failure { sender().send(action, ReportReason.WRONG) })
        // 실패마다 요청은 한 번이다.
        assertEquals(9, api.requests.size)
    }

    /** 신고 때문에 새 익명 계정을 만들거나 동의 없이 보내지 않는다. */
    @Test
    fun nothingIsSentWithoutConsentASessionOrAValidAddress() = runBlocking {
        consent.granted = false
        assertEquals(SuggestionFailure.UNAVAILABLE, failure { sender().send(action, ReportReason.WRONG) })
        consent.granted = true
        assertEquals(SuggestionFailure.UNAVAILABLE, failure { sender("http://api.example.invalid").send(action, ReportReason.WRONG) })
        store.value = null
        assertEquals(SuggestionFailure.UNAVAILABLE, failure { sender().send(action, ReportReason.WRONG) })
        assertTrue(api.requests.isEmpty())
        assertTrue(auth.requests.isEmpty())
    }

    @Test
    fun aReportIsSentOnceAndAFailedOneCanBeRetried() = runBlocking {
        val outcomes = ArrayDeque(listOf(CompletableDeferred<Unit>(), CompletableDeferred()))
        var calls = 0
        val reports = SuggestionReports(CoroutineScope(Dispatchers.Unconfined)) { _, _ -> outcomes[calls++].await() }
        reports.send(action, ReportReason.WRONG)
        reports.send(action, ReportReason.WRONG)
        assertEquals(SuggestionReports.Status.SENDING, reports.status(action))
        outcomes[0].completeExceptionally(SuggestionException(SuggestionFailure.UNAVAILABLE))
        assertEquals(SuggestionReports.Status.FAILED, reports.status(action))

        reports.send(action, ReportReason.WRONG)
        outcomes[1].complete(Unit)
        assertEquals(SuggestionReports.Status.SENT, reports.status(action))
        reports.send(action, ReportReason.WRONG)
        assertEquals(2, calls)
        // 다른 글은 따로 신고한다.
        assertEquals(null, reports.status(action.copy(text = "다른 행동")))
    }
}
