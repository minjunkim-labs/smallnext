package dev.smallnext.app.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.smallnext.app.R
import dev.smallnext.app.progress.FireflyColors
import dev.smallnext.app.progress.FireflySpacing
import dev.smallnext.app.progress.SmallnextTheme

/**
 * [challenge]에 열린 요청이 있을 때만 전체 화면 CAPTCHA를 띄운다. 닫기·뒤로 가기·화면 사라짐은 모두 실패다.
 * 회전 등 설정 변경으로 Activity가 다시 만들어질 때는 실패로 치지 않는다. 요청은 앱 수명의 [challenge]에 남아 새 화면이 다시 연다.
 */
@Composable
fun TurnstileHost(
    challenge: TurnstileChallenge = TurnstileChallenge.shared,
    page: @Composable (TurnstileChallenge.Request, (String?) -> Unit) -> Unit = { request, finish -> TurnstileWebView(request, finish) },
) {
    val request by challenge.request.collectAsState()
    val open = request ?: return
    val activity = LocalActivity.current
    key(open.id) {
        val finish: (String?) -> Unit = { challenge.finish(open.id, it) }
        DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) finish(null) } }
        Dialog({ finish(null) }, DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
            SmallnextTheme {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Row(Modifier.padding(horizontal = FireflySpacing.contentGap), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.captcha_title),
                            Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        val cancelHint = stringResource(R.string.captcha_cancel_hint)
                        TextButton(
                            { finish(null) },
                            Modifier.heightIn(min = FireflySpacing.touchMin).semantics { onClick(label = cancelHint, action = null) },
                        ) { Text(stringResource(R.string.cancel)) }
                    }
                    page(open, finish)
                }
            }
        }
    }
}

/**
 * `/auth/captcha/` 페이지만 연다. main frame은 그 페이지 밖으로 이동하지 않는다.
 * JavaScript 다리 `smallnextTurnstile`은 그 원점의 frame에만 들어가고, main frame의 토큰 메시지 하나만 받는다.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TurnstileWebView(request: TurnstileChallenge.Request, finish: (String?) -> Unit) {
    val configuration = request.configuration
    val page = configuration.pageUrl(request.id)
    val title = stringResource(R.string.captcha_title)
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                contentDescription = title
                // 페이지를 읽기 전에 흰 바탕이 비치지 않게 한다.
                setBackgroundColor(FireflyColors.night.toArgb())
                settings.javaScriptEnabled = true
                // Turnstile 모바일 구현 요구 사항이다. 저장소는 화면을 닫을 때 지운다.
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, navigation: WebResourceRequest): Boolean {
                        if (!navigation.isForMainFrame) return false
                        val allowed = navigation.url.toString() == page && navigation.method == "GET"
                        if (!allowed) finish(null)
                        return !allowed
                    }

                    // POST 등 shouldOverrideUrlLoading을 거치지 않는 main frame 이동도 막는다.
                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        if (url != page) {
                            view.stopLoading()
                            finish(null)
                        }
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) finish(null)
                    }

                    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                        handler.cancel()
                        finish(null)
                    }

                    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                        finish(null)
                        return true
                    }
                }
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    finish(null)
                    return@apply
                }
                WebViewCompat.addWebMessageListener(this, BRIDGE, setOf(configuration.origin)) { view, message, origin, mainFrame, _ ->
                    val token = try {
                        configuration.messageToken(message.data, view.url, origin.toString(), mainFrame, request.id)
                    } catch (_: Exception) {
                        null
                    }
                    finish(token)
                }
                loadUrl(page)
            }
        },
        modifier = Modifier.fillMaxSize(),
        onRelease = { view ->
            // 해제 중 콜백이 요청을 실패시키지 않게 한다. 설정 변경 뒤 새 화면이 같은 요청을 이어 연다.
            view.webViewClient = WebViewClient()
            view.stopLoading()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) WebViewCompat.removeWebMessageListener(view, BRIDGE)
            // iOS의 비영구 저장소처럼 실행 사이에 쿠키·웹 저장소·캐시를 남기지 않는다. 앱의 WebView는 이 화면 하나뿐이다.
            view.clearCache(true)
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
            view.destroy()
        },
    )
}

private const val BRIDGE = "smallnextTurnstile"
