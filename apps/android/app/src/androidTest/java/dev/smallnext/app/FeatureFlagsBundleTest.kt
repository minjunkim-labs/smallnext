package dev.smallnext.app

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

// 레지스트리는 앱 asset으로 들어가므로 기기에서 확인한다. iOS FeatureFlagsBundleTests 대응.
@RunWith(AndroidJUnit4::class)
class FeatureFlagsBundleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val bundled = FeatureFlags(coreFlow = true, serverAI = true, crashReporting = true)

    @Test
    fun bundledFlagsAreOnForRelease() {
        assertEquals(bundled, FeatureFlags.forLaunch(context, null))
    }

    @Test
    fun iOSUserServerAIDoesNotChangeAndroidFlags() {
        val registry = context.assets.open("feature-flags.json").bufferedReader().use { it.readText() }
        val root = JsonParser.parseString(registry).asJsonObject
        val flags = root.getAsJsonArray("flags")
        val userServerAI = flags.map { it.asJsonObject }.single { it["key"].asString == "user_server_ai" }

        userServerAI.addProperty("default", false)
        assertEquals(bundled, FeatureFlags.resolve(root.toString(), emptyMap(), debug = false))
        flags.remove(userServerAI)
        assertEquals(bundled, FeatureFlags.resolve(root.toString(), emptyMap(), debug = false))
    }

    @Test
    fun debugLaunchExtraTurnsAndroidFlagOff() {
        val launch = Intent()
            .putExtra(FeatureFlags.CORE_FLOW, false)
            .putExtra("user_server_ai", false)
        assertEquals(bundled.copy(coreFlow = false), FeatureFlags.forLaunch(context, launch))
    }
}
