package dev.smallnext.app.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.smallnext.app.progress.SuggestionException
import dev.smallnext.app.progress.SuggestionFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** CAPTCHA 화면의 열기·취소다. 실제 Turnstile 위젯과 도메인은 범위 밖이라 페이지 자리는 빈 화면으로 둔다. */
@RunWith(AndroidJUnit4::class)
class TurnstileScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cancellingTheChallengeClosesItAndFailsTheSignUp() {
        val challenge = TurnstileChallenge()
        compose.setContent { TurnstileHost(challenge) { _, _ -> Box(Modifier) } }
        compose.onNodeWithText("익명 로그인 확인").assertDoesNotExist()

        val config = TurnstileConfiguration.create("https://captcha.example.invalid", "synthetic-site")
        val token = CoroutineScope(Dispatchers.Default).async { runCatching { challenge.token(config) } }
        compose.waitUntil(5_000) { challenge.request.value != null }
        compose.onNodeWithText("익명 로그인 확인").assertExists()
        compose.onNodeWithText("취소").performClick()

        val failure = runBlocking { token.await() }.exceptionOrNull() as SuggestionException
        assertEquals(SuggestionFailure.UNAVAILABLE, failure.failure)
        compose.waitForIdle()
        assertNull(challenge.request.value)
        compose.onNodeWithText("익명 로그인 확인").assertDoesNotExist()
    }
}
