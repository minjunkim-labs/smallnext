import java.util.concurrent.TimeUnit

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    // Crashlytics SDK는 이 플러그인이 넣는 build ID가 없으면 시작할 때 앱을 종료한다. google-services 플러그인은 쓰지 않는다.
    alias(libs.plugins.crashlytics)
}

android {
    namespace = "dev.smallnext.app"
    // Compose BOM 2026.09 libraries require compiling against API 37.
    compileSdk = 37
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "dev.smallnext.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Crashlytics와 서버 AI의 공개 클라이언트 설정. Git 밖(~/.gradle/gradle.properties 또는 -P)에서만 받는다. 없으면 빈 값이다.
        // 서버 AI 값의 검증은 앱의 `ServerAI`가 한다. CAPTCHA 두 값은 하나라도 있으면 서버 AI를 `사용 불가`로 둔다.
        val keys = listOf("FIREBASE_APP_ID", "FIREBASE_SENDER_ID", "FIREBASE_PROJECT_ID", "FIREBASE_API_KEY") +
            listOf("API_BASE_URL", "SUPABASE_URL", "SUPABASE_PUBLISHABLE_KEY", "PRIVACY_POLICY_URL") +
            listOf("AUTH_CAPTCHA_URL", "TURNSTILE_SITE_KEY")
        for (key in keys) {
            val value = providers.gradleProperty("SMALLNEXT_$key").getOrElse("")
            val literal = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
            buildConfigField("String", key, "\"$literal\"")
        }
    }
    buildTypes {
        all {
            // minify OFF라 올릴 매핑이 없다. 업로드에는 google-services 설정도 필요하다.
            configure<com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension> {
                mappingFileUploadEnabled = false
            }
        }
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
}

// The app bundles the repository's single flag registry; no copy is committed.
abstract class BundleFeatureFlags : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val registry: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        registry.get().asFile.copyTo(assets.file("feature-flags.json").get().asFile, overwrite = true)
    }
}

val bundleFeatureFlags = tasks.register<BundleFeatureFlags>("bundleFeatureFlags") {
    registry.set(rootProject.layout.projectDirectory.file("../../config/feature-flags.json"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundleFeatureFlags, BundleFeatureFlags::assets)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.retrofit)
    implementation(libs.retrofit.gson)
    implementation(libs.okhttp)
    // Auth만 쓴다. Postgrest·Realtime·Storage 등 다른 모듈은 넣지 않는다.
    implementation(libs.supabase.auth)
    implementation(libs.ktor.client.okhttp)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.crashlytics)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.runner)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// Compiler outputs can be cached; CI tests must execute on each runner/device.
if (System.getenv("CI") == "true") {
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
    tasks.matching {
        it.name.startsWith("connected") && it.name.endsWith("AndroidTest")
    }.configureEach {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
}

// 기기 테스트가 실패하면 실패한 테스트 이름·시간·스택을 job 로그에 남긴다.
// "There were failing tests"만으로는 어떤 테스트가 실패했는지 알 수 없고, 리포트 artifact는 로그만 읽는 환경에서 받을 수 없다.
val deviceTestResults = layout.buildDirectory.dir("outputs/androidTest-results")
// connectedDebugAndroidTest가 실제로 시작될 때만 표시 파일을 만든다. 보고 task는 이 파일이 있을 때만 결과 폴더를 읽는다.
// connected task가 건너뛰어지거나 최신 상태로 판정돼도 finalizer는 돌 수 있고, 그때 결과 폴더에는 이전 실행의 XML이 남아 있다. 그것을 현재 결과처럼 찍지 않으려는 것이다.
// (선행 task가 실패하면 finalizer가 아예 돌지 않는다.)
val deviceTestStarted = layout.buildDirectory.file("outputs/androidTest-results.started")
val reportDeviceTestFailures = tasks.register("reportDeviceTestFailures") {
    val resultsDir = deviceTestResults
    val startedMarker = deviceTestStarted
    doLast {
        val marker = startedMarker.get().asFile
        if (!marker.exists()) {
            println("[device-tests] 기기 테스트가 시작되지 않았다. 이전 실행의 결과는 보지 않는다.")
            return@doLast
        }
        marker.delete()
        // 보고용 task라서 파싱·읽기 오류가 나도 원래 테스트 실패를 가리지 않는다. 오류는 한 줄로 남기고 넘어간다.
        val files = resultsDir.get().asFile.walkTopDown().filter { it.isFile && it.name.startsWith("TEST-") && it.extension == "xml" }.toList()
        if (files.isEmpty()) {
            println("[device-tests] 결과 XML이 없다. 테스트가 시작되기 전에 실패했다.")
            return@doLast
        }
        class Case(val name: String, val classname: String, val method: String, val seconds: Double, val skipped: Boolean, val problem: String?)
        val cases = files.flatMap { file ->
            runCatching {
                val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                val nodes = factory.newDocumentBuilder().parse(file).getElementsByTagName("testcase")
                (0 until nodes.length).map { index ->
                    val node = nodes.item(index) as org.w3c.dom.Element
                    val problem = listOf("failure", "error").firstNotNullOfOrNull { tag ->
                        node.getElementsByTagName(tag).takeIf { it.length > 0 }?.item(0)?.textContent
                    }
                    val classname = node.getAttribute("classname")
                    val method = node.getAttribute("name")
                    Case("$classname#$method", classname, method, node.getAttribute("time").toDoubleOrNull() ?: 0.0, node.getElementsByTagName("skipped").length > 0, problem)
                }
            }.getOrElse {
                println("[device-tests] ${file.name} 파싱 실패: ${it.message}")
                emptyList()
            }
        }
        val executed = cases.filter { !it.skipped }
        val failed = executed.filter { it.problem != null }
        println("[device-tests] ${executed.size}개 실행, ${failed.size}개 실패, ${cases.size - executed.size}개 건너뜀")
        println("[device-tests] 오래 걸린 테스트: " + executed.sortedByDescending { it.seconds }.take(5).joinToString { "${it.name} ${"%.1f".format(it.seconds)}초" })
        val outputs = resultsDir.get().asFile.walkTopDown().filter { it.isFile && !it.name.startsWith("TEST-") }.toList()
        failed.forEach { case ->
            println("[device-tests] 실패 ${case.name} (${"%.1f".format(case.seconds)}초)")
            case.problem!!.lineSequence().take(15).forEach { println("[device-tests]     $it") }
            // 실패한 테스트의 logcat이 따로 저장돼 있으면 마지막 40줄을 덧붙인다. 파일 이름은 클래스·메서드를 함께 맞춘다.
            outputs.filter { it.name.contains("logcat") && it.name.contains(case.classname) && it.name.contains(case.method) }.forEach { log ->
                println("[device-tests]   logcat ${log.name}")
                runCatching { log.readLines().takeLast(40) }
                    .onSuccess { lines -> lines.forEach { println("[device-tests]     $it") } }
                    .onFailure { println("[device-tests]     logcat 읽기 실패: ${it.message}") }
            }
        }
        if (failed.isNotEmpty()) {
            println("[device-tests] 결과 폴더 파일: " + outputs.take(30).joinToString { "${it.name} ${it.length()}B" })
        }
        // TEMPORARY DIAGNOSTIC: 실패 때 에뮬레이터 시스템 로그(ANR·프로세스 종료·메모리 부족)와 실패 테스트 logcat의 관련 줄을 남긴다. 원인을 찾은 뒤 되돌린다.
        if (failed.isNotEmpty()) {
            val adb = (System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT"))?.let { "$it/platform-tools/adb" }
            fun adbLines(vararg args: String): List<String> = runCatching {
                val process = ProcessBuilder(listOf(adb!!) + args).redirectErrorStream(true).start()
                val lines = process.inputStream.bufferedReader().readLines()
                process.waitFor(20, TimeUnit.SECONDS)
                lines
            }.getOrElse { listOf("adb 실패: ${it.message}") }
            val interesting = Regex("am_anr|am_crash|am_kill|am_proc_died|am_low_memory|lowmemory|lmkd|ANR in|has died|Input dispatching|keyboard|inputmethod|InputMethod|not responding|FATAL|GC_|Slow|dropped|Davey")
            listOf(listOf("-b", "events,crash,system"), listOf("-b", "main")).forEach { buffers ->
                val lines = adbLines("logcat", "-d", "-v", "time", *buffers.toTypedArray()).filter { interesting.containsMatchIn(it) }
                println("[device-tests] adb logcat ${buffers.joinToString(" ")} 관련 ${lines.size}줄(마지막 80줄)")
                lines.takeLast(80).forEach { println("[device-tests]   $it") }
            }
            println("[device-tests] meminfo: " + adbLines("shell", "cat", "/proc/meminfo").take(4).joinToString(" / "))
            println("[device-tests] loadavg: " + adbLines("shell", "cat", "/proc/loadavg").joinToString(" "))
            failed.forEach { case ->
                outputs.filter { it.name.contains("logcat") && it.name.contains(case.classname) && it.name.contains(case.method) }.forEach { log ->
                    runCatching { log.readLines() }.onSuccess { all ->
                        val hits = all.filter { interesting.containsMatchIn(it) }
                        println("[device-tests] ${case.name} logcat 전체 ${all.size}줄, 관련 ${hits.size}줄(처음 40줄)")
                        hits.take(40).forEach { println("[device-tests]   $it") }
                    }
                }
            }
        }
    }
}
tasks.matching { it.name == "connectedDebugAndroidTest" }.configureEach {
    val startedMarker = deviceTestStarted
    doFirst {
        startedMarker.get().asFile.apply { parentFile.mkdirs(); writeText("") }
        // TEMPORARY EXPERIMENT: 러너 CPU를 일부러 점유해 느린 에뮬레이터에서 같은 실패가 재현되는지 본다. 원인 확인 뒤 되돌린다.
        repeat(2) {
            runCatching {
                ProcessBuilder("python3", "-c", "import time\nend = time.time() + 420\nwhile time.time() < end:\n    pass").inheritIO().start()
            }.onFailure { println("[device-tests] 부하 프로세스 시작 실패: ${it.message}") }
        }
        println("[device-tests] 실험: CPU 부하 프로세스 2개를 420초 동안 돌린다.")
    }
    finalizedBy(reportDeviceTestFailures)
}
