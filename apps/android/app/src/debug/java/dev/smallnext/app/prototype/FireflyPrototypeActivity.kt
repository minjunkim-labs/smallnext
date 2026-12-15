// PROTOTYPE (#530): 버릴 시안. main에 병합하지 않는다. 브랜치 prototype/530-native-firefly.
// 반딧불이 병 세계(늘 밤, #528·#534)의 완료·더 작게·AI 대기를 Compose Canvas+withFrameNanos로 그린다(#526).
// 기준 모양은 prototype/528-visual-worlds의 docs/prototypes/particle-worlds/index.html(#firefly)이다.
// iOS 시안 apps/ios/Sources/Prototype/FireflyPrototypeView.swift와 같은 식·같은 난수를 쓴다.
// 모든 모션·햅틱 값은 `시안 조절`에서 바꾼다. 기본값은 웹 시안의 값일 뿐이고, 소유자가 기기에서 정한다.
package dev.smallnext.app.prototype

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// ---------- 결정론적 난수: 입자는 시드와 시간의 순수 함수(웹 H·iOS FF.h와 같은 값) ----------
object FF {
    fun h(n0: Int): Double {
        var n = n0 xor 0x9e3779b9.toInt()
        n *= 0x85ebca6b.toInt(); n = n xor (n ushr 13)
        n *= 0xc2b2ae35.toInt(); n = n xor (n ushr 16)
        return (n.toLong() and 0xffffffffL).toDouble() / 4294967296.0
    }
    fun rnd(s: Int, i: Int, k: Int) = h(s * 7919 + i * 131 + k * 17)
    fun clamp(x: Double) = x.coerceIn(0.0, 1.0)
    fun eo(x: Double) = 1 - (1 - x).pow(3)
    fun eio(x: Double) = if (x < .5) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2

    /** 웹 시안에서 node로 구한 값. 시안을 열 때 한 번 확인한다. */
    fun selfCheck() {
        check(abs(h(0) - 0.11478774505667388) < 1e-12)
        check(abs(h(1) - 0.24678996880538762) < 1e-12)
        check(abs(h(12345) - 0.11008880822919309) < 1e-12)
        check(abs(rnd(2, 3, 1) - 0.1631054375320673) < 1e-12)
    }
}

// ---------- 소유자가 정할 값(iOS Tuning과 같은 이름·기본값) ----------
data class Tuning(
    val completeSeconds: Double = 1.3, val arriveAt: Double = 0.82, val textFadeSeconds: Double = 0.18,
    val doneTextDelay: Double = 0.38, val smallerSeconds: Double = 0.7, val waitSeconds: Double = 1.8,
    val waitSpeed: Double = 1.0, val roamAmount: Double = 1.0, val flickerSpeed: Double = 1.0,
    val glowRadius: Double = 22.0, val sampleStep: Double = 3.0, val maxParticles: Int = 420, val jarCap: Int = 24,
    val hapticComplete: String = "success", val hapticSmaller: String = "light", val hapticArrive: String = "light",
) {
    fun json(): String = JSONObject().apply {
        put("completeSeconds", completeSeconds); put("arriveAt", arriveAt); put("textFadeSeconds", textFadeSeconds)
        put("doneTextDelay", doneTextDelay); put("smallerSeconds", smallerSeconds); put("waitSeconds", waitSeconds)
        put("waitSpeed", waitSpeed); put("roamAmount", roamAmount); put("flickerSpeed", flickerSpeed); put("glowRadius", glowRadius)
        put("sampleStep", sampleStep); put("maxParticles", maxParticles); put("jarCap", jarCap)
        put("hapticComplete", hapticComplete); put("hapticSmaller", hapticSmaller); put("hapticArrive", hapticArrive)
    }.toString(2)
}

private data class Small(val t: String, val m: Int, val c: String)
private data class Act(val t: String, val m: Int, val c: String, val s: Small)
private val actions = listOf(
    Act("운동화를 꺼내 현관에 두기", 2, "운동화가 현관 앞에 있다", Small("신발장에서 운동화 찾기", 1, "운동화를 손에 들었다")),
    Act("집 앞 골목을 10분 걷기", 10, "걸은 시간이 10분을 넘었다", Small("현관 밖으로 나가 3분 걷기", 3, "3분을 걸었다")),
    Act("1분 뛰고 2분 걷기를 세 번 하기", 9, "세 번을 마쳤다", Small("1분만 천천히 뛰어 보기", 1, "1분을 뛰었다")),
    Act("오늘 뛴 시간을 메모에 적기", 2, "메모에 시간이 남았다", Small("메모 앱 열기", 1, "새 메모가 열렸다")),
    Act("다음 달리기 요일 하나 정하기", 3, "달력에 요일 하나가 있다", Small("이번 주 빈 저녁 하나 찾기", 2, "빈 저녁을 찾았다")),
)

private enum class Kind { Complete, Smaller }
private class Ev(val kind: Kind, val t0: Double, val dur: Double, val seed: Int, val pts: List<Offset>, val to: Offset)
private enum class Mode { Action, Done, Wait }

private val Lime = Color(0xFFD9F26B)
private val Core = Color(0xFFFAFFD2)
private val Mote = Color(0xFFEBFAAA)
private val JarLine = Color(0xFFDCF0C8)
private val Fg = Color(0xFFEEF1E2)
private val Sub = Color(0xFFA9B3A0)
private val Line = Color(0xFF5D6B5C)
private val Bg = Color(0xFF0B130F)

private fun now() = System.nanoTime() / 1e9

// ---------- 프레임 측정 ----------
private object Perf {
    val intervals = ArrayDeque<Double>(); val draws = ArrayDeque<Double>()
    var flies = 0; var particles = 0; var rm = false; private var lastLog = 0L
    fun push(a: ArrayDeque<Double>, v: Double) { a.addLast(v); while (a.size > 240) a.removeFirst() }
    fun reset() { intervals.clear(); draws.clear() }
    fun pct(a: Collection<Double>, q: Double): Double = if (a.isEmpty()) 0.0 else a.sorted().let { it[min(it.size - 1, (it.size * q).toInt())] }
    fun summary() = "firefly530 interval_ms p50=%.1f p95=%.1f max=%.1f draw_ms p50=%.2f p95=%.2f flies=%d particles=%d rm=%d n=%d".format(
        pct(intervals, .5), pct(intervals, .95), intervals.maxOrNull() ?: 0.0, pct(draws, .5), pct(draws, .95), flies, particles, if (rm) 1 else 0, intervals.size)
    fun maybeLog() { val t = SystemClock.uptimeMillis(); if (t - lastLog > 2000) { lastLog = t; Log.i("firefly530", summary()) } }
}

// ---------- 그리기(웹 WORLDS.firefly + SKINS.night 이식) ----------
private class Geo(val stage: Rect, val text: Rect, val act: Rect)

private fun jar(g: Geo, d: Float): Rect {
    val w = min(150f * d, g.stage.width * .45f); val h = min(190f * d, g.stage.height * .92f)
    return Rect(g.stage.center.x - w / 2, g.stage.bottom - h, g.stage.center.x + w / 2, g.stage.bottom)
}
private fun target(g: Geo, d: Float) = jar(g, d).let { Offset(it.center.x, it.top + 16 * d) }

private fun DrawScope.glow(p: Offset, r: Float, a: Double) {
    if (r < .5f || a <= .001) return
    drawCircle(Brush.radialGradient(listOf(Lime.copy(alpha = a.toFloat().coerceIn(0f, 1f)), Color.Transparent), p, r), r, p, blendMode = BlendMode.Plus)
}
private fun DrawScope.dot(p: Offset, r: Float, c: Color, a: Double) =
    drawCircle(c, r, p, alpha = a.toFloat().coerceIn(0f, 1f), blendMode = BlendMode.Plus)
private fun DrawScope.fly(p: Offset, a: Double, fl: Double, tn: Tuning, d: Float) {
    glow(p, (tn.glowRadius * a).toFloat() * d, .45 * fl * a); dot(p, (2.2 * a).toFloat() * d, Core, .9 * a)
}
// 병 안 반딧불이 k의 자리. 저불일치 수열로 병 몸통 전체에 고르게 두고 제자리 근처만 맴돈다(#529)
private fun roam(j: Rect, k: Int, t: Double, amt: Double, d: Float): Offset {
    val u = (.13 + k * .7548776662) % 1; val v = (.37 + k * .5698402910) % 1
    val top = j.top + j.height * .36f; val bot = j.bottom - 14 * d
    return Offset((j.left + 14 * d + (j.width - 28 * d) * u + 9 * d * amt * sin(t * (.3 + .2 * FF.rnd(5, k, 1)) + k * 2.1)).toFloat(),
        (top + (bot - top) * v + 7 * d * amt * sin(t * (.22 + .14 * FF.rnd(5, k, 2)) + k * 1.3)).toFloat())
}
private fun jarPath(j: Rect, d: Float) = Path().apply {
    val r = 18 * d; val nk = j.width * .28f; val n = j.width * .15f; val cx = j.center.x
    moveTo(cx - nk, j.top); lineTo(cx - nk, j.top + n); quadraticTo(j.left, j.top + n + 6 * d, j.left, j.top + n * 2.6f)
    lineTo(j.left, j.bottom - r); quadraticTo(j.left, j.bottom, j.left + r, j.bottom); lineTo(j.right - r, j.bottom)
    quadraticTo(j.right, j.bottom, j.right, j.bottom - r); lineTo(j.right, j.top + n * 2.6f)
    quadraticTo(j.right, j.top + n + 6 * d, cx + nk, j.top + n); lineTo(cx + nk, j.top)
    moveTo(cx - nk - 6 * d, j.top - 2 * d); lineTo(cx + nk + 6 * d, j.top - 2 * d)
}

private class Scene(
    val tn: Tuning, val rm: Boolean, val mode: Mode, val births: List<Double>, val events: List<Ev>,
    val held: Boolean, val heldT: Double, val geo: Geo,
)

private fun DrawScope.frame(s: Scene, now: Double) {
    val d = density; val tn = s.tn; val t = if (s.rm) 0.0 else now; val w = size.width; val h = size.height
    drawRect(Brush.radialGradient(listOf(Color(0xFF14241A), Color(0xFF060A08)), Offset(w / 2, h * .38f), h * .8f))
    for (i in 0 until 7) {
        val x = w * (.1 + .8 * FF.rnd(3, i, 1)) + sin(t * .3 + i) * 18 * d; val y = h * (.15 + .75 * FF.rnd(3, i, 2)) + cos(t * .23 + i * 2) * 14 * d
        glow(Offset(x.toFloat(), y.toFloat()), 10 * d, .08 + if (s.rm) 0.0 else .08 * sin(t * .8 * tn.flickerSpeed + i * 1.7))
    }
    // 병: 빛은 완료 수와 상관없이 같다(#529 해결 3번)
    val j = jar(s.geo, d)
    glow(Offset(j.center.x, j.top + j.height * .6f), j.width * .9f, .09)
    drawPath(jarPath(j, d), JarLine.copy(alpha = .5f), style = Stroke(1.5f * d))
    // 상한 뒤 완료: 보이는 수는 그대로, 무리가 한 번 함께 반짝인다(#529 해결 4번)
    val over = if (s.births.size > tn.jarCap) s.births.last() else Double.NEGATIVE_INFINITY
    val flash = if (s.rm || now < over) 0.0 else max(0.0, 1 - (now - over) / .6)
    var flies = 0
    s.births.take(max(0, tn.jarCap)).forEachIndexed { i, b ->
        if (!s.rm && now < b) return@forEachIndexed
        val a = if (s.rm) 1.0 else FF.eo(FF.clamp((now - b) / .6))
        val fl = if (s.rm) .7 else .7 + .3 * sin(t * (.6 + .4 * FF.rnd(5, i, 3)) * tn.flickerSpeed + i) + .6 * flash
        fly(roam(j, i, t, if (s.rm) 0.0 else tn.roamAmount, d), a, fl, tn, d); flies++
    }
    // 더 작게: 남은 범위가 글 옆 작은 빛 둘로 남는다
    if (s.held) {
        val a = if (s.rm) 1.0 else FF.eo(FF.clamp((now - s.heldT) / .5))
        listOf(s.geo.text.top - 6 * d, s.geo.text.top + s.geo.text.height * .55f).forEachIndexed { i, y ->
            fly(Offset((w - 30 * d - i * 16 * d + sin(t * .9 + i) * 4 * d * tn.roamAmount).toFloat(),
                (y + cos(t * .7 + i) * 4 * d * tn.roamAmount).toFloat()), a * .85, if (s.rm) .7 else .85, tn, d)
        }
    }
    Perf.flies = flies; Perf.particles = 0
    if (s.rm) return
    if (s.mode == Mode.Wait) { // 행동을 찾아 헤매는 반딧불이 한 마리. 꼬리는 같은 함수를 과거 시각으로 다시 계산한 값
        fun f(u0: Double): Offset { val u = u0 * tn.waitSpeed
            return Offset((w / 2 + sin(u * .9) * w * .32 + sin(u * 2.3) * 20 * d).toFloat(), (s.geo.act.top + 40 * d + sin(u * 1.4) * 50 * d).toFloat()) }
        for (i in 14 downTo 1) dot(f(now - i * .05), (2.2f - i * .12f) * d, Mote, .5 - i * .03)
        fly(f(now), 1.0, .75 + .25 * sin(now * 2), tn, d)
    }
    var particles = 0
    for (e in s.events) {
        val p = FF.clamp((now - e.t0) / e.dur); if (p >= 1) continue
        particles += e.pts.size
        when (e.kind) {
            Kind.Complete -> {
                e.pts.forEachIndexed { i, pt ->
                    val an = FF.rnd(e.seed, i, 1) * 6.283; val r = (18 + 30 * FF.rnd(e.seed, i, 2)) * d
                    val a = FF.eo(FF.clamp(p / .33)); val b = FF.eio(FF.clamp((p - .3) / .7))
                    val sx = pt.x + cos(an) * r * a; val sy = pt.y + sin(an) * r * a - 12 * d * a
                    val bend = (FF.rnd(e.seed, i, 3) - .5) * 120 * d * sin(b * PI)
                    dot(Offset((sx + (e.to.x - sx) * b + bend).toFloat(), (sy + (e.to.y - sy) * b).toFloat()),
                        ((1.5 * (1 - b * .6) + .3) * d).toFloat(), Mote, (1 - b * .5) * (1 - FF.clamp((p - .92) / .08)))
                }
                if (p > .85) glow(e.to, 40 * d, .5 * (1 - p) / .15)
            }
            Kind.Smaller -> e.pts.forEachIndexed { i, pt ->
                val an = FF.rnd(e.seed, i, 1) * 6.283; val r = (10 + 40 * FF.rnd(e.seed, i, 2)) * d * FF.eo(p)
                dot(Offset((pt.x + cos(an) * r).toFloat(), (pt.y + sin(an) * r).toFloat()), 1.3f * d, Mote, 1 - p)
            }
        }
    }
    Perf.particles = particles
}

// ---------- 화면 ----------
class FireflyPrototypeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FF.selfCheck()
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)) // 늘 밤(#534): 상태 막대 글자를 밝게
        // 측정 자동화용: adb shell am start -n dev.smallnext.app/dev.smallnext.app.prototype.FireflyPrototypeActivity --ez stress true [--ez forceRM true]
        val stress = intent.getBooleanExtra("stress", false); val forceRM = intent.getBooleanExtra("forceRM", false)
        setContent { MaterialTheme(colorScheme = darkColorScheme(background = Bg, surface = Color(0xFF131D17))) { FireflyPrototype(stress, forceRM) } }
    }
}

private fun actionStyle(quiet: Boolean, glow: Boolean) = TextStyle(
    fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = if (quiet) 24.sp else 28.sp, lineHeight = 1.38.em,
    color = Fg, shadow = if (glow) Shadow(Lime.copy(alpha = .28f), blurRadius = 18f) else null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FireflyPrototype(startStress: Boolean, startRM: Boolean) {
    val view = LocalView.current
    val density = LocalDensity.current
    val dir = LocalLayoutDirection.current
    val measurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()

    var tn by remember { mutableStateOf(Tuning()) }
    val queue = remember { mutableStateListOf(*actions.indices.toList().toTypedArray()) }
    val births = remember { mutableStateListOf(*Array(12) { Double.NEGATIVE_INFINITY }) } // 이미 끝낸 행동 12개(웹 PAST)
    val events = remember { mutableStateListOf<Ev>() }
    var mode by remember { mutableStateOf(Mode.Action) }
    var small by remember { mutableStateOf<Small?>(null) }
    var heldT by remember { mutableDoubleStateOf(Double.NaN) }
    var seed by remember { mutableIntStateOf(1) }
    var status by remember { mutableStateOf<String?>(null) }
    var textHidden by remember { mutableStateOf(false) }
    var lastShown by remember { mutableStateOf<Small?>(null) } // 문구가 바뀌어도 높이를 지켜 병이 움직이지 않게 한다
    var forceRM by remember { mutableStateOf(startRM) }
    var holdWait by remember { mutableStateOf(false) }
    var showHUD by remember { mutableStateOf(true) }
    var stress by remember { mutableStateOf(startStress) }
    var showTuning by remember { mutableStateOf(false) }
    var announcement by remember { mutableStateOf("") }
    var stage by remember { mutableStateOf(Rect.Zero) }
    var textRect by remember { mutableStateOf(Rect.Zero) }
    var actRect by remember { mutableStateOf(Rect.Zero) }
    var frameNanos by remember { mutableLongStateOf(0L) }
    // #527: 애니메이션 배율은 효과를 시작할 때 읽는다. 여기서는 매 프레임(모션 줄이기 중에는 0.5초마다) 다시 읽는다
    var sysRM by remember { mutableStateOf(!ValueAnimator.areAnimatorsEnabled()) }
    val rm = sysRM || forceRM

    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            if (forceRM || !ValueAnimator.areAnimatorsEnabled()) { sysRM = !ValueAnimator.areAnimatorsEnabled(); last = 0; delay(500); continue }
            sysRM = false
            withFrameNanos { t -> if (last > 0) Perf.push(Perf.intervals, (t - last) / 1e6); last = t; frameNanos = t }
            Perf.rm = rm; Perf.maybeLog()
        }
    }

    val current: Small? = small ?: queue.firstOrNull()?.let { Small(actions[it].t, actions[it].m, actions[it].c) }
    fun announce(s: String) { announcement = s }
    fun haptic(name: String) {
        when (name) {
            "success" -> view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS)
            "doubleTap" -> view.context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 16, 70, 16), -1)) // 웹 [16,70,16]
            "light" -> view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    fun geo() = Geo(stage, textRect, actRect)
    fun sample(s: String): List<Offset> {
        if (rm || textRect.width <= 0f) return emptyList()
        val layout = measurer.measure(s, actionStyle(quiet = false, glow = false), constraints = Constraints(maxWidth = textRect.width.roundToInt()))
        val bw = layout.size.width; val bh = layout.size.height
        if (bw <= 0 || bh <= 0) return emptyList()
        val img = ImageBitmap(bw, bh)
        CanvasDrawScope().draw(density, dir, androidx.compose.ui.graphics.Canvas(img), Size(bw.toFloat(), bh.toFloat())) { drawText(layout) }
        val px = IntArray(bw * bh); img.readPixels(px)
        val st = max(1, (tn.sampleStep * density.density).roundToInt())
        val pts = ArrayList<Offset>()
        for (y in 0 until bh step st) for (x in 0 until bw step st) if ((px[y * bw + x] ushr 24) > 120) pts += Offset(textRect.left + x, textRect.top + y)
        val cap = tn.maxParticles
        if (pts.size <= cap || cap <= 0) return pts
        val k = pts.size.toDouble() / cap
        return List(cap) { pts[(it * k).toInt()] }
    }
    fun after(s: Double, f: () -> Unit) { scope.launch { delay((s * 1000).toLong()); f() } }

    fun startWait() {
        if (current == null && queue.isEmpty()) { status = null; mode = Mode.Action; return }
        mode = Mode.Wait; status = "다음 행동을 찾고 있어요."; announce("다음 행동을 찾고 있어요.")
        lateinit var go: () -> Unit
        go = {
            if (holdWait) after(.3, go) else {
                status = null; mode = Mode.Action
                if (!rm) { textHidden = true; after(.02) { textHidden = false } }
                haptic(tn.hapticArrive)
                queue.firstOrNull()?.let { announce("다음 행동: ${actions[it].t}") }
            }
        }
        after(tn.waitSeconds, go)
    }
    fun complete() {
        val cur = current ?: return; if (mode != Mode.Action) return
        val t = now(); lastShown = cur
        if (!rm) { seed++; events.removeAll { t - it.t0 >= it.dur }
            events += Ev(Kind.Complete, t, tn.completeSeconds, seed, sample(cur.t), target(geo(), density.density)) }
        births += if (rm) Double.NEGATIVE_INFINITY else t + tn.completeSeconds * tn.arriveAt
        if (small == null) queue.removeAt(0)
        small = null; heldT = Double.NaN; mode = Mode.Done
        haptic(tn.hapticComplete)
        announce("하나 끝났어요. 완료한 행동 ${births.size}개.")
        if (rm) status = "하나 끝났어요." else { textHidden = true; after(tn.doneTextDelay) { status = "하나 끝났어요."; textHidden = false } }
        after(if (rm) 1.0 else tn.completeSeconds) { startWait() }
    }
    fun smaller() {
        val i = queue.firstOrNull() ?: return; if (mode != Mode.Action || small != null) return
        val t = now()
        if (!rm) { seed++; events += Ev(Kind.Smaller, t, tn.smallerSeconds, seed, sample(actions[i].t), Offset.Zero) }
        small = actions[i].s; heldT = t
        if (!rm) { textHidden = true; after(.02) { textHidden = false } }
        haptic(tn.hapticSmaller)
        announce("더 작은 행동으로 바꿨어요. ${actions[i].s.t}")
    }
    fun undo() { small = null; heldT = Double.NaN; queue.firstOrNull()?.let { announce("되돌렸어요. ${actions[it].t}") } }
    fun later() {
        if (mode != Mode.Action || queue.isEmpty()) return
        small = null; heldT = Double.NaN; queue.add(queue.removeAt(0))
        queue.firstOrNull()?.let { announce("나중에 할 행동으로 옮겼어요. ${actions[it].t}") }
    }
    // 부하 시험: 병을 상한까지 채우고 완료·더 작게·AI 대기를 한꺼번에 계속 돌린다(웹 #534 측정과 같은 순간)
    LaunchedEffect(stress) {
        if (!stress) { events.clear(); return@LaunchedEffect }
        Perf.reset()
        while (births.size < tn.jarCap) births += Double.NEGATIVE_INFINITY
        val pts = sample(actions[0].t)
        while (stress) {
            val t = now(); seed++
            events.clear()
            events += Ev(Kind.Complete, t, tn.completeSeconds, seed, pts, target(geo(), density.density))
            events += Ev(Kind.Smaller, t, tn.smallerSeconds, seed + 1000, pts, Offset.Zero)
            delay((tn.completeSeconds * 1000).toLong())
        }
    }

    val fade by animateFloatAsState(if (textHidden) 0f else 1f, if (rm) tween(0) else tween((tn.textFadeSeconds * 1000).toInt()), label = "fade")
    val scene = Scene(tn, rm, if (stress) Mode.Wait else mode, births.toList(), events.toList(), !heldT.isNaN(), heldT, geo())

    Box(Modifier.fillMaxSize().background(Bg)) {
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
            frameNanos // 매 프레임 다시 그리게 읽는다
            val t0 = System.nanoTime()
            frame(scene, now())
            Perf.push(Perf.draws, (System.nanoTime() - t0) / 1e6)
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { showTuning = true }) { Text("시안 조절", color = Fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
                Spacer(Modifier.weight(1f))
                Text("${births.size}개 완료", color = Sub, fontSize = 14.sp, modifier = Modifier.semantics { contentDescription = "완료한 행동 ${births.size}개" })
            }
            Box(Modifier.weight(1f).fillMaxWidth().heightIn(min = 96.dp).onGloballyPositioned { stage = it.boundsInRoot() })
            Column(Modifier.padding(horizontal = 24.dp).onGloballyPositioned { actRect = it.boundsInRoot() }) {
                val st = status
                if (st != null) Box {
                    lastShown?.let { l ->
                        Column(Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics { }) {
                            Text(l.t, style = actionStyle(quiet = false, glow = false))
                            Text("약 ${l.m}분", fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp))
                            Text("끝나면: ${l.c}", fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    Column {
                        Text(st, style = actionStyle(quiet = true, glow = false), modifier = Modifier.graphicsLayer { alpha = fade })
                        if (rm && mode == Mode.Wait) CircularProgressIndicator(Modifier.padding(top = 12.dp).size(24.dp), color = Sub) // #527
                    }
                } else if (current != null) {
                    Text(current.t, style = actionStyle(quiet = false, glow = true),
                        modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = fade }.onGloballyPositioned { textRect = it.boundsInRoot() })
                    Text("약 ${current.m}분", color = Sub, fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp).graphicsLayer { alpha = fade })
                    Text("끝나면: ${current.c}", color = Sub, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp).graphicsLayer { alpha = fade })
                    if (small != null) queue.firstOrNull()?.let { orig ->
                        Column(Modifier.padding(top = 16.dp)) {
                            Text("‘${actions[orig].t}’의 일부예요. 같은 작업의 남은 범위는 그대로 두었어요.", color = Sub, fontSize = 14.sp)
                            TextButton(onClick = ::undo) {
                                Text(buildAnnotatedString { withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append("되돌리기") } }, color = Fg)
                            }
                        }
                    }
                } else Text("준비한 예시 행동을 모두 끝냈어요.", style = actionStyle(quiet = true, glow = false))
            }
            Spacer(Modifier.size(16.dp))
            val on = mode == Mode.Action && current != null
            val big = density.fontScale >= 1.5f
            val buttons: @Composable (Modifier, Modifier) -> Unit = { primary, other ->
                Button(::complete, primary.heightIn(min = 52.dp), enabled = on, shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Bg)) { Text("완료", fontWeight = FontWeight.SemiBold) }
                OutlinedButton(::smaller, other.heightIn(min = 52.dp), enabled = on && small == null, shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Line)) { Text("더 작게", color = Fg, fontWeight = FontWeight.SemiBold) }
                OutlinedButton(::later, other.heightIn(min = 52.dp), enabled = on, shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Line)) { Text("나중에", color = Fg, fontWeight = FontWeight.SemiBold) }
            }
            if (big) Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons(Modifier.fillMaxWidth(), Modifier.fillMaxWidth())
            } else Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons(Modifier.weight(1.6f), Modifier.weight(1f))
            }
        }
        // 화면 읽기 안내: 효과와 별개로 한 번만 알린다(#527, liveRegion Polite)
        Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announcement })
        if (showHUD) {
            frameNanos
            Text(
                "프레임 간격 p50 %.1f / p95 %.1f / 최대 %.1f ms\n그리기 p95 %.2f ms · 반딧불이 %d · 입자 %d%s\n글꼴 FontFamily.Serif(기기 기본 명조)".format(
                    Perf.pct(Perf.intervals, .5), Perf.pct(Perf.intervals, .95), Perf.intervals.maxOrNull() ?: 0.0,
                    Perf.pct(Perf.draws, .95), Perf.flies, Perf.particles, if (rm) " · 모션 줄이기" else ""),
                color = Color.White.copy(alpha = .8f), fontSize = 10.sp, lineHeight = 13.sp,
                modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(top = 52.dp, end = 12.dp)
                    .background(Color.Black.copy(alpha = .55f), RoundedCornerShape(8.dp)).padding(6.dp).clearAndSetSemantics { },
            )
        }
    }

    if (showTuning) ModalBottomSheet(onDismissRequest = { showTuning = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            @Composable fun head(s: String) = Text(s, color = Sub, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp))
            @Composable fun slider(title: String, v: Double, r: ClosedFloatingPointRange<Float>, fmt: String, set: (Double) -> Unit) {
                Text("$title ${fmt.format(v)}", color = Fg)
                Slider(v.toFloat(), { set(it.toDouble()) }, valueRange = r, modifier = Modifier.semantics { contentDescription = title })
            }
            @Composable fun choice(title: String, v: String, opts: List<Pair<String, String>>, set: (String) -> Unit) {
                Text(title, color = Fg)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    opts.forEach { (k, label) -> if (k == v) Button({ set(k) }) { Text(label) } else OutlinedButton({ set(k) }) { Text(label) } }
                }
            }
            @Composable fun toggle(title: String, v: Boolean, set: (Boolean) -> Unit) =
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text(title, color = Fg, modifier = Modifier.weight(1f)); Switch(v, set) }
            @Composable fun stepper(title: String, v: Int, step: Int, r: IntRange, set: (Int) -> Unit) =
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("$title $v", color = Fg, modifier = Modifier.weight(1f))
                    OutlinedButton({ set((v - step).coerceIn(r)) }) { Text("−") }; OutlinedButton({ set((v + step).coerceIn(r)) }) { Text("+") }
                }

            head("완료")
            slider("연출 길이", tn.completeSeconds, .5f..2.5f, "%.2f초") { tn = tn.copy(completeSeconds = it) }
            slider("병에 들어가는 시점", tn.arriveAt, .5f..1f, "%.2f") { tn = tn.copy(arriveAt = it) }
            slider("‘하나 끝났어요.’까지", tn.doneTextDelay, 0f..1f, "%.2f초") { tn = tn.copy(doneTextDelay = it) }
            choice("햅틱", tn.hapticComplete, listOf("success" to "성공(CONFIRM)", "doubleTap" to "짧게 두 번", "none" to "없음")) { tn = tn.copy(hapticComplete = it) }
            head("더 작게")
            slider("흩어지는 길이", tn.smallerSeconds, .3f..1.5f, "%.2f초") { tn = tn.copy(smallerSeconds = it) }
            choice("햅틱", tn.hapticSmaller, listOf("light" to "가볍게(CLOCK_TICK)", "none" to "없음")) { tn = tn.copy(hapticSmaller = it) }
            head("AI 대기")
            slider("대기 시간(시안용)", tn.waitSeconds, .5f..5f, "%.1f초") { tn = tn.copy(waitSeconds = it) }
            slider("헤매는 빠르기", tn.waitSpeed, .3f..2f, "×%.2f") { tn = tn.copy(waitSpeed = it) }
            choice("다음 행동 도착 햅틱", tn.hapticArrive, listOf("light" to "가볍게(CLOCK_TICK)", "none" to "없음")) { tn = tn.copy(hapticArrive = it) }
            toggle("AI 대기 붙잡기", holdWait) { holdWait = it }
            head("반딧불이·입자")
            slider("글 페이드", tn.textFadeSeconds, 0f..0.6f, "%.2f초") { tn = tn.copy(textFadeSeconds = it) }
            slider("맴도는 폭", tn.roamAmount, 0f..2f, "×%.2f") { tn = tn.copy(roamAmount = it) }
            slider("반짝임 빠르기", tn.flickerSpeed, .3f..2f, "×%.2f") { tn = tn.copy(flickerSpeed = it) }
            slider("빛 반지름", tn.glowRadius, 8f..40f, "%.0fdp") { tn = tn.copy(glowRadius = it) }
            slider("입자 간격", tn.sampleStep, 1f..6f, "%.0fdp") { tn = tn.copy(sampleStep = it) }
            stepper("글자 입자 상한", tn.maxParticles, 60, 60..1500) { tn = tn.copy(maxParticles = it) }
            stepper("병 반딧불이 상한", tn.jarCap, 4, 4..120) { tn = tn.copy(jarCap = it) }
            stepper("병 속 기록", births.size, 1, 0..500) { n -> while (births.size < n) births += Double.NEGATIVE_INFINITY; while (births.size > n) births.removeAt(births.size - 1) }
            head("측정·접근성")
            toggle("부하 시험(상한까지 채우고 세 순간 동시)", stress) { stress = it }
            toggle("모션 줄이기 흉내", forceRM) { forceRM = it }
            toggle("프레임 표시", showHUD) { showHUD = it }
            Text(if (rm) "지금 모션 줄이기 상태입니다." else "지금 모션 줄이기가 꺼져 있습니다.", color = Sub, fontSize = 13.sp)
            TextButton({ Perf.reset() }) { Text("측정값 지우기") }
            val ctx = view.context
            TextButton({
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("firefly530", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n${Perf.summary()}\n${tn.json()}"))
            }) { Text("현재 값 복사(#530에 붙여 넣기)") }
            TextButton({ tn = Tuning() }) { Text("기본값으로") }
            TextButton({
                queue.clear(); queue.addAll(actions.indices); births.clear(); repeat(12) { births += Double.NEGATIVE_INFINITY }
                events.clear(); small = null; heldT = Double.NaN; mode = Mode.Action; status = null
            }) { Text("처음부터") }
        }
    }
}

