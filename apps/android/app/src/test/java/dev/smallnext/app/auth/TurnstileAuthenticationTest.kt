package dev.smallnext.app.auth

import dev.smallnext.app.progress.SuggestionException
import dev.smallnext.app.progress.SuggestionFailure
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/** iOS `TurnstileAuthenticationTests`와 같은 사례다. */
class TurnstileAuthenticationTest {
    private val nonce = "00000000-0000-4000-8000-000000000001"
    private val config = TurnstileConfiguration.create("https://captcha.example.invalid", "synthetic-site")

    @Test
    fun testConfigurationPairIsOptionalButPartialOrUnsafeSettingsFailClosed() {
        assertNull(TurnstileConfiguration.load("", ""))
        for (origin in listOf(
            "http://captcha.example.invalid", "https://user:pass@captcha.example.invalid",
            "https://captcha.example.invalid/path", "https://captcha.example.invalid?query=1",
        )) {
            assertUnavailable { TurnstileConfiguration.create(origin, "synthetic") }
        }
        for ((address, key) in listOf(
            "https://captcha.example.invalid" to "", "" to "synthetic",
            "https://captcha.example.invalid" to "invalid key", "https://captcha.example.invalid" to "x".repeat(257),
        )) {
            assertUnavailable { TurnstileConfiguration.load(address, key) }
        }
        val canonical = TurnstileConfiguration.create("https://CAPTCHA.example.invalid:443/", "synthetic")
        assertEquals("https://captcha.example.invalid", canonical.origin)
        assertEquals("https://captcha.example.invalid:8443", TurnstileConfiguration.create("https://captcha.example.invalid:8443", "k").origin)
        assertEquals(
            "https://captcha.example.invalid/auth/captcha/?sitekey=synthetic-site&nonce=$nonce",
            config.pageUrl(nonce),
        )
    }

    @Test
    fun testBridgeAcceptsOnlyExactHTTPSOriginMainFramePageAndNonce() {
        val page = config.pageUrl(nonce)
        val body = mapOf("type" to "success", "token" to "synthetic-captcha", "nonce" to nonce, "origin" to config.origin)
        assertEquals("synthetic-captcha", config.messageToken(json(body), page, config.origin, true, nonce))
        assertUnavailable { config.messageToken(json(body), page, config.origin, false, nonce) }
        for (address in listOf(
            "https://other.example.invalid", "https://sub.captcha.example.invalid",
            "http://captcha.example.invalid", "https://captcha.example.invalid:444",
        )) {
            assertUnavailable { config.messageToken(json(body), page, address, true, nonce) }
            assertUnavailable { config.messageToken(json(body), address, config.origin, true, nonce) }
        }
        assertUnavailable { config.messageToken(json(body), "$page&extra=1", config.origin, true, nonce) }
        for ((key, value) in listOf(
            "nonce" to "00000000-0000-4000-8000-000000000002", "origin" to "https://other.example.invalid",
            "type" to "error", "token" to "", "token" to "invalid token", "token" to "x".repeat(4097),
        )) {
            assertUnavailable { config.messageToken(json(body + (key to value)), page, config.origin, true, nonce) }
        }
        for (data in listOf(null, "", "[]", "not json", """{"type":"success","token":1}""")) {
            assertUnavailable { config.messageToken(data, page, config.origin, true, nonce) }
        }
    }

    @Test
    fun testChallengeCompletesOnceAndIgnoresStalePage() = runBlocking {
        val challenge = TurnstileChallenge()
        val task = async { challenge.token(config) }
        val first = awaitRequest(challenge)
        challenge.finish(first.id, "synthetic-captcha")
        challenge.finish(first.id, null)
        assertEquals("synthetic-captcha", task.await())
        assertNull(challenge.request.value)

        val next = async { runCatching { challenge.token(config) } }
        val second = awaitRequest(challenge)
        assertNotEquals(first.id, second.id)
        challenge.finish(first.id, null)
        assertEquals(second.id, challenge.request.value?.id)
        challenge.finish(second.id, null)
        assertEquals(SuggestionFailure.UNAVAILABLE, (next.await().exceptionOrNull() as SuggestionException).failure)
        assertNull(challenge.request.value)

        // 기다리던 쪽이 취소되면 화면도 닫힌다.
        val cancelled = async { challenge.token(config) }
        awaitRequest(challenge)
        cancelled.cancel()
        try {
            cancelled.await()
            fail("must cancel")
        } catch (_: CancellationException) {
        }
        assertNull(challenge.request.value)
    }

    @Test
    fun testChallengeTimeoutFailsClosed() = runBlocking {
        val challenge = TurnstileChallenge()
        assertUnavailable { challenge.token(config, timeout = 1.milliseconds) }
        assertNull(challenge.request.value)
    }

    private suspend fun awaitRequest(challenge: TurnstileChallenge): TurnstileChallenge.Request {
        repeat(100) { challenge.request.value?.let { return it }; delay(5) }
        error("challenge never opened")
    }

    private fun json(body: Map<String, String>) =
        body.entries.joinToString(",", "{", "}") { (key, value) -> "\"$key\":\"$value\"" }

    private inline fun assertUnavailable(block: () -> Unit) {
        try {
            block()
            fail("must fail closed")
        } catch (error: SuggestionException) {
            assertEquals(SuggestionFailure.UNAVAILABLE, error.failure)
        }
    }
}
