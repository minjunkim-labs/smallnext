package dev.smallnext.app.auth

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.hasText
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** CAPTCHA 화면의 열기·취소다. 실제 Turnstile 위젯과 도메인은 범위 밖이라 페이지 자리는 빈 화면으로 둔다. */
@RunWith(AndroidJUnit4::class)
class TurnstileScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun cancellingTheChallengeClosesItAndFailsTheSignUp() {
        val challenge = TurnstileChallenge()
        compose.setContent { TurnstileHost(challenge) { _, _ -> Box(Modifier) } }
        compose.onNodeWithText("사람인지 확인할게요").assertDoesNotExist()

        val config = TurnstileConfiguration.create("https://captcha.example.invalid", "synthetic-site")
        val token = CoroutineScope(Dispatchers.Default).async { runCatching { challenge.token(config) } }
        compose.waitUntil(5_000) { challenge.request.value != null }
        compose.onNodeWithText("사람인지 확인할게요").assertExists()
        compose.onNodeWithText("취소").assert(
            SemanticsMatcher("클릭 레이블과 클릭 동작") {
                val click = it.config.getOrNull(SemanticsActions.OnClick)
                click?.label == "로그인 확인을 중단해요." && click.action != null
            },
        ).performClick()

        val failure = runBlocking { token.await() }.exceptionOrNull() as SuggestionException
        assertEquals(SuggestionFailure.UNAVAILABLE, failure.failure)
        compose.waitForIdle()
        assertNull(challenge.request.value)
        compose.onNodeWithText("사람인지 확인할게요").assertDoesNotExist()
    }

    // 회전처럼 Activity를 다시 만들어도 열린 CAPTCHA는 실패하지 않고 같은 요청을 다시 띄운다. 진짜 취소는 여전히 실패다.
    @Test
    fun recreatingActivityKeepsThePendingChallenge() {
        val challenge = TurnstileChallenge()
        val host: @Composable () -> Unit = { TurnstileHost(challenge) { _, _ -> Box(Modifier) } }
        compose.setContent(host)

        val config = TurnstileConfiguration.create("https://captcha.example.invalid", "synthetic-site")
        val token = CoroutineScope(Dispatchers.Default).async { runCatching { challenge.token(config) } }
        compose.waitUntil(5_000) { challenge.request.value != null }
        val id = challenge.request.value!!.id
        compose.onNodeWithText("사람인지 확인할게요").assertExists()

        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { it.setContent(content = host) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("사람인지 확인할게요")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(id, challenge.request.value?.id)
        assertFalse(token.isCompleted)

        compose.onNodeWithText("취소").performClick()
        val failure = runBlocking { token.await() }.exceptionOrNull() as SuggestionException
        assertEquals(SuggestionFailure.UNAVAILABLE, failure.failure)
    }
}
