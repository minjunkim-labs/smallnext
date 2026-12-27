package dev.smallnext.app

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.smallnext.app.auth.TurnstileHost
import dev.smallnext.app.progress.CoreFlowApp
import dev.smallnext.app.progress.CrashReportPrompt
import dev.smallnext.app.progress.LocalCrashReports
import dev.smallnext.app.progress.ServerAI
import dev.smallnext.app.progress.ServerAISettings

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // 시작 화면(Theme.Smallnext.Launch)이 끝나면 앱 테마로 돌아간다.
        setTheme(R.style.Theme_Smallnext)
        super.onCreate(savedInstanceState)
        val flags = FeatureFlags.forLaunch(this, intent)
        val crashReports = (application as SmallnextApplication).crashReports(flags, intent)
        if (flags.coreFlow) {
            // 늘 밤(DESIGN): 기기 설정과 관계없이 시스템 막대 글자를 밝게 둔다. OFF의 시작 화면은 그대로다.
            val night = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            enableEdgeToEdge(statusBarStyle = night, navigationBarStyle = night)
        } else {
            enableEdgeToEdge()
        }
        setContent {
            crashReports?.let { CrashReportPrompt(it) }
            if (flags.coreFlow) {
                val app = application as SmallnextApplication
                // 동의 시트는 서버 AI가 켜져 있을 때만 쓴다. OFF면 기존 흐름 그대로다.
                CompositionLocalProvider(LocalCrashReports provides crashReports) {
                    CoreFlowApp(
                        app.progressFlow(flags),
                        consent = app.consent.takeIf { flags.serverAI },
                        // 서버 익명 계정은 흐름을 연 뒤에 읽는다. 서버 AI가 꺼져 있거나 설정이 없으면 null이다.
                        account = { app.account },
                        reports = { app.reports },
                        // 처리방침 링크도 서버 AI가 켜져 있을 때만 새로 보인다. OFF의 목표 목록은 기존 그대로다.
                        privacyPolicyUrl = ServerAISettings.fromBuildConfig().privacyPolicyUrl.takeIf { flags.serverAI && ServerAI.privacyPolicy(it) },
                        smallerHint = app.smallerHint,
                    )
                }
                // 신규 익명 가입의 CAPTCHA 화면이다. 서버 AI가 꺼져 있으면 두지 않는다.
                if (flags.serverAI) TurnstileHost()
                return@setContent
            }
            var storageFailed by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                try {
                    (application as SmallnextApplication).database.metadata().initialize()
                } catch (error: Exception) {
                    // 예외 메시지·스택에는 원문이 담길 수 있어 클래스 이름만 남긴다.
                    Log.e("Smallnext", "Storage initialization failed: ${error.javaClass.simpleName}")
                    storageFailed = true
                }
            }
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.safeDrawingPadding().padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    ) {
                        Text("Smallnext", style = MaterialTheme.typography.headlineLarge)
                        Text(
                            stringResource(if (storageFailed) R.string.storage_error else R.string.welcome),
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
