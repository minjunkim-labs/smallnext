package dev.smallnext.app

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.crashlytics.FirebaseCrashlytics
import dev.smallnext.app.progress.SharedPreferencesConsentStore

/** Firebase 공개 클라이언트 설정. iOS `FirebaseClientConfiguration`과 같은 형식 검사를 한다. */
data class FirebaseConfig(val appId: String, val senderId: String, val projectId: String, val apiKey: String) {
    /** 하나라도 비었거나 형식이 틀리면 null이다. 잘못된 프로젝트로 보내지 않는다. */
    fun options(): FirebaseOptions? {
        val app = Regex("1:([0-9]+):android:[0-9a-f]+").matchEntire(appId) ?: return null
        if (app.groupValues[1] != senderId ||
            !Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]").matches(projectId) ||
            !Regex("AIza[A-Za-z0-9_-]{35}").matches(apiKey)
        ) return null
        return FirebaseOptions.Builder()
            .setApplicationId(appId)
            .setGcmSenderId(senderId)
            .setProjectId(projectId)
            .setApiKey(apiKey)
            .build()
    }

    companion object {
        val build = FirebaseConfig(
            BuildConfig.FIREBASE_APP_ID,
            BuildConfig.FIREBASE_SENDER_ID,
            BuildConfig.FIREBASE_PROJECT_ID,
            BuildConfig.FIREBASE_API_KEY,
        )
    }
}

/** 기기에 남은 오류 기록을 다루는 SDK 호출이다. 테스트는 가짜로 바꾼다. */
interface CrashReporter {
    /** 보내지 않은 오류 기록이 있을 때만 메인 스레드에서 [found]를 부른다. */
    fun check(found: () -> Unit)
    fun send()
    fun delete()
}

/** 오류 기록을 보낼지에 대한 선택을 담는다. null은 아직 고르지 않은 것이다. [write]는 저장에 성공했을 때만 true다. */
interface CrashReportStore {
    fun read(): Boolean?
    fun write(allowed: Boolean): Boolean
}

/** AI 전송 동의와 같은 파일에 둔다. 그 파일은 백업·기기 간 이전에서 빠져 새 기기에서는 다시 고른다. */
class SharedPreferencesCrashReportStore(private val preferences: SharedPreferences) : CrashReportStore {
    constructor(context: Context) : this(context.getSharedPreferences(SharedPreferencesConsentStore.FILE, Context.MODE_PRIVATE))

    override fun read(): Boolean? = if (preferences.contains(KEY)) preferences.getBoolean(KEY, false) else null

    override fun write(allowed: Boolean): Boolean {
        val previous = read()
        if (preferences.edit().putBoolean(KEY, allowed).commit()) return true
        // commit()은 실패해도 메모리 값을 이미 바꾼 채 둔다. 저장하지 못한 값을 읽지 않도록 되돌린다.
        preferences.edit().apply { if (previous == null) remove(KEY) else putBoolean(KEY, previous) }.apply()
        return false
    }

    companion object {
        const val KEY = "crash_report_consent"
    }
}

/**
 * 오류 기록을 보낼지에 대한 선택이다(iOS `CrashReports`). 앱이 꺼진 적이 없으면 묻지 않는다.
 * 고르기 전에는 기록을 기기에만 두고, 다음 실행에서 한 번 묻는다. 꺼 두면 Firebase를 시작하지 않는다. 메인 스레드에서만 쓴다.
 */
class CrashReports(private val store: CrashReportStore, private val start: () -> CrashReporter?) {
    var allowed by mutableStateOf(false)
        private set

    /** 지난 실행의 오류 기록을 보낼지 묻는 중이다. */
    var asking by mutableStateOf(false)
        private set

    private var reporter: CrashReporter? = null

    init {
        when (store.read()) {
            true -> {
                allowed = true
                opened()?.send()
            }
            null -> opened()?.check { asking = true }
            false -> Unit
        }
    }

    /** 지난 실행의 기록에 대한 답이다. 이후의 기록에도 같은 선택을 쓴다. 저장하지 못하면 이번 기록에만 쓰고 다음에 다시 묻는다. */
    fun answer(allow: Boolean) {
        if (!asking) return
        asking = false
        if (store.write(allow)) allowed = allow
        if (allow) reporter?.send() else reporter?.delete()
    }

    /** 고르지 않고 닫았다. 보내지도 지우지도 않고 다음 실행에서 다시 묻는다. */
    fun postpone() {
        asking = false
    }

    /** `AI와 내 정보`에서 켜고 끈다. 끄면 이후의 기록을 보내지 않는다. SDK가 이미 보내기 시작한 기록은 취소하지 못한다. 켜도 그전에 남은 기록은 보내지 않는다. 저장하지 못하면 바꾸지 않고 false다. */
    fun set(allow: Boolean): Boolean {
        if (!store.write(allow)) return false
        allowed = allow
        if (allow) opened()?.delete() else reporter?.delete()
        return true
    }

    private fun opened(): CrashReporter? = reporter ?: start().also { reporter = it }
}

object CrashReporting {
    const val TEST_CRASH = "crashlytics_test_crash"

    /** 플래그가 꺼져 있거나 설정이 잘못되면 null이다. 그때는 묻지 않고 설정도 보이지 않는다. */
    fun reports(context: Context, enabled: Boolean, launch: Intent? = null, config: FirebaseConfig = FirebaseConfig.build): CrashReports? {
        val options = (if (enabled) config.options() else null) ?: return null
        val reports = CrashReports(SharedPreferencesCrashReportStore(context)) { start(context, options) }
        // Release는 외부 앱이 넣은 extra Bundle을 풀지도 않는다.
        if (launch?.takeIf { BuildConfig.DEBUG }?.getBooleanExtra(TEST_CRASH, false) == true) {
            Handler(Looper.getMainLooper()).postDelayed({
                throw IllegalStateException("Smallnext Crashlytics synthetic validation")
            }, 3_000)
        }
        return reports
    }

    private fun start(context: Context, options: FirebaseOptions): CrashReporter? {
        val app = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            ?: FirebaseApp.initializeApp(context, options)
        if (app.options != options) return null
        app.setDataCollectionDefaultEnabled(false)
        // true는 사용자가 끈 다음 실행에도 남는다. 보낼 때마다 따로 요청한다.
        FirebaseCrashlytics.getInstance().setCrashlyticsCollectionEnabled(false)
        return CrashlyticsReporter
    }
}

private object CrashlyticsReporter : CrashReporter {
    override fun check(found: () -> Unit) {
        FirebaseCrashlytics.getInstance().checkForUnsentReports().addOnSuccessListener { if (it) found() }
    }

    override fun send() = FirebaseCrashlytics.getInstance().sendUnsentReports()

    override fun delete() = FirebaseCrashlytics.getInstance().deleteUnsentReports()
}
