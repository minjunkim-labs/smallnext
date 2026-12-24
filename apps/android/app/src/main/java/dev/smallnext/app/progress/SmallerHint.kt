package dev.smallnext.app.progress

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 첫 행동에서 한 번만 보이는 `더 작게` 힌트를 이미 봤는지다. 이 기기의 기록을 모두 지우면 다시 처음이다. 메인 스레드에서만 쓴다. */
class SmallerHint(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    var seen by mutableStateOf(preferences.getBoolean(KEY, false))
        private set

    fun markSeen() {
        if (seen) return
        seen = true
        preferences.edit().putBoolean(KEY, true).apply()
    }

    fun reset() {
        seen = false
        preferences.edit().remove(KEY).apply()
    }

    companion object {
        const val FILE = "smallnext_hints"
        private const val KEY = "smaller_hint_seen"
    }
}
