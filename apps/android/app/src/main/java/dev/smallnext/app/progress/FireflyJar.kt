package dev.smallnext.app.progress

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * 반딧불이 입자의 결정론적 난수와 곡선이다. 입자는 시드와 시간의 순수 함수다.
 * 웹 시안(`H`)·iOS와 같은 식이라 두 앱이 같은 자리에 같은 빛을 그린다.
 */
internal object FireflyMath {
    fun h(n0: Int): Double {
        var n = n0 xor 0x9e3779b9.toInt()
        n *= 0x85ebca6b.toInt()
        n = n xor (n ushr 13)
        n *= 0xc2b2ae35.toInt()
        n = n xor (n ushr 16)
        return (n.toLong() and 0xffffffffL).toDouble() / 4294967296.0
    }

    fun rnd(seed: Int, i: Int, k: Int) = h(seed * 7919 + i * 131 + k * 17)
    fun clamp(x: Double) = x.coerceIn(0.0, 1.0)
    fun easeOut(x: Double) = 1 - (1 - x).pow(3)
    fun easeInOut(x: Double) = if (x < .5) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2

    /**
     * 병 안 반딧불이 [k]의 자리다. 저불일치 수열로 몸통 전체에 고르게 두고 제자리 근처만 맴돈다(아래부터 쌓지 않는다).
     * [amount]가 0이면 움직이지 않는다(모션 줄이기). [unit]은 1dp의 픽셀 수다.
     */
    fun roam(jar: Rect, k: Int, seconds: Double, amount: Double, unit: Float): Offset {
        val u = (.13 + k * .7548776662) % 1
        val v = (.37 + k * .5698402910) % 1
        val top = jarBodyTop(jar, unit) + 4 * unit
        val bottom = jar.bottom - 18 * unit
        return Offset(
            (jar.left + 18 * unit + (jar.width - 36 * unit) * u + 7 * unit * amount * sin(seconds * (.3 + .2 * rnd(5, k, 1)) + k * 2.1)).toFloat(),
            (top + (bottom - top) * v + 6 * unit * amount * sin(seconds * (.22 + .14 * rnd(5, k, 2)) + k * 1.3)).toFloat(),
        )
    }
}

/**
 * 병의 크기다. 높이는 `min(190, 공간 × 0.92)`, 너비는 `min(150, 폭 × 0.45, 높이)`다.
 * 공간이 모자라 낮아진 병은 너비도 줄어 납작해지지 않는다. [unit]은 1dp의 픽셀 수다.
 */
internal fun jarSize(width: Float, space: Float, unit: Float): Size {
    val height = minOf(190 * unit, space * .92f).coerceAtLeast(0f)
    return Size(minOf(150 * unit, width * .45f, height), height)
}

/** 몸통이 시작하는 높이다. 그 위는 뚜껑이고, 뚜껑과 몸통 사이를 2.5dp 띄운다. */
private fun jarRim(jar: Rect, unit: Float) = jar.top + jar.height * LID_HEIGHT + 2.5f * unit

/** 목이 끝나고 어깨가 시작하는 높이다. */
internal fun jarNeckBottom(jar: Rect, unit: Float) = jarRim(jar, unit) + jar.height * .03f

/** 어깨가 끝나고 옆면이 곧아지는 높이다. 반딧불이는 이 아래에 자리를 잡는다. */
internal fun jarBodyTop(jar: Rect, unit: Float) = jarNeckBottom(jar, unit) + jar.height * .15f

/** 둥근 바닥 모서리의 반지름이다. */
internal fun jarCorner(jar: Rect) = min(jar.width * .20f, jar.height * .17f)

/** 뚜껑 높이가 병 높이에서 차지하는 비율이다. */
private const val LID_HEIGHT = .095f

/** 짧은 목과 둥근 어깨, 둥근 바닥을 가진 병 몸통의 닫힌 윤곽이다. 뚜껑은 따로 그린다. */
internal fun jarPath(jar: Rect, unit: Float) = Path().apply {
    val rim = jarRim(jar, unit)
    val neck = jarNeckBottom(jar, unit)
    val shoulder = jar.height * .15f
    val body = jarBodyTop(jar, unit)
    val r = jarCorner(jar)
    val neckLeft = jar.center.x - jar.width * .61f / 2
    val neckRight = jar.center.x + jar.width * .61f / 2
    val dx = neckLeft - jar.left
    moveTo(neckLeft, rim)
    lineTo(neckLeft, neck)
    cubicTo(neckLeft - dx * .62f, neck + shoulder * .06f, jar.left, neck + shoulder * .42f, jar.left, body)
    lineTo(jar.left, jar.bottom - r)
    quadraticTo(jar.left, jar.bottom, jar.left + r, jar.bottom)
    lineTo(jar.right - r, jar.bottom)
    quadraticTo(jar.right, jar.bottom, jar.right, jar.bottom - r)
    lineTo(jar.right, body)
    cubicTo(jar.right, neck + shoulder * .42f, neckRight + dx * .62f, neck + shoulder * .06f, neckRight, neck)
    lineTo(neckRight, rim)
    close()
}

/** 가운데가 밝고 가장자리로 갈수록 빠르게 옅어지는 반딧불이 빛이다. */
private fun softLight(center: Offset, radius: Float, alpha: Float) = Brush.radialGradient(
    0f to FireflyColors.firefly.copy(alpha = alpha),
    .45f to FireflyColors.firefly.copy(alpha = alpha / 3),
    1f to FireflyColors.firefly.copy(alpha = 0f),
    center = center,
    radius = radius,
)

/** 반딧불이를 뺀 병이다. 바닥 빛, 유리, 안쪽 빛, 유리 두께, 윤곽선, 반사광, 뚜껑을 아래에서 위로 겹쳐 그린다. */
private fun DrawScope.drawJar(jar: Rect) {
    val unit = density
    val body = jarPath(jar, unit)
    val cx = jar.center.x

    // 바닥 빛은 원을 세로로 눌러 그린 타원이다.
    val floor = Offset(cx, jar.bottom + 3 * unit)
    val floorRadius = jar.width * .6f
    scale(1f, 10 * unit / floorRadius, pivot = floor) {
        val colors = listOf(FireflyColors.firefly.copy(alpha = .15f), FireflyColors.firefly.copy(alpha = 0f))
        drawCircle(Brush.radialGradient(colors, floor, floorRadius), floorRadius, floor)
    }

    val glass = listOf(FireflyColors.ink.copy(alpha = .02f), FireflyColors.ink.copy(alpha = .07f))
    drawPath(body, Brush.verticalGradient(glass, startY = jar.top, endY = jar.bottom))
    clipPath(body) {
        val light = Offset(cx, jar.top + jar.height * .78f)
        drawCircle(softLight(light, jar.width * .6f, .13f), jar.width * .6f, light)
        // 바깥 절반은 잘려 안쪽 4.5dp만 유리 두께로 보인다.
        drawPath(body, FireflyColors.ink.copy(alpha = .09f), style = Stroke(9 * unit))
    }
    drawPath(body, FireflyColors.jarLine.copy(alpha = .62f), style = Stroke(2 * unit, join = StrokeJoin.Round))

    val shine = jar.left + 10.5f * unit
    fun reflection(from: Float, to: Float, alpha: Float) =
        drawLine(FireflyColors.ink.copy(alpha = alpha), Offset(shine, from), Offset(shine, to), 3 * unit, StrokeCap.Round)
    reflection(jarBodyTop(jar, unit) + 8 * unit, jar.top + jar.height * .68f, .26f)
    reflection(jar.top + jar.height * .74f, jar.top + jar.height * .78f, .18f)

    val lid = Size(jar.width * .70f, jar.height * LID_HEIGHT)
    val lidLeft = cx - lid.width / 2
    val metal = listOf(FireflyColors.jarLine.copy(alpha = .66f), FireflyColors.jarLine.copy(alpha = .38f))
    drawRoundRect(Brush.verticalGradient(metal, startY = jar.top, endY = jar.top + lid.height), Offset(lidLeft, jar.top), lid, CornerRadius(4.5f * unit))
    val groove = jar.top + lid.height * .5f
    drawLine(
        FireflyColors.night.copy(alpha = .3f),
        Offset(lidLeft + 6 * unit, groove),
        Offset(lidLeft + lid.width - 6 * unit, groove),
        1.2f * unit,
        StrokeCap.Round,
    )
}

internal fun DrawScope.fireflyGlow(at: Offset, radius: Float, alpha: Double) {
    if (radius < .5f || alpha <= .001) return
    val a = alpha.toFloat().coerceIn(0f, 1f)
    drawCircle(Brush.radialGradient(listOf(FireflyColors.firefly.copy(alpha = a), Color.Transparent), at, radius), radius, at, blendMode = BlendMode.Plus)
}

internal fun DrawScope.fireflyDot(at: Offset, radius: Float, color: Color, alpha: Double) =
    drawCircle(color, radius, at, alpha = alpha.toFloat().coerceIn(0f, 1f), blendMode = BlendMode.Plus)

/** 반딧불이 한 마리다. 빛 번짐, 가운데 원, 심을 겹친다. [flicker]는 빛 번짐의 세기다. */
internal fun DrawScope.firefly(at: Offset, alpha: Double, flicker: Double) {
    val unit = density
    val radius = FireflyMotion.glowRadius.toPx() * alpha.toFloat()
    val glow = (.5 * flicker * alpha).toFloat().coerceIn(0f, 1f)
    if (radius >= .5f && glow > .001f) drawCircle(softLight(at, radius, glow), radius, at, blendMode = BlendMode.Plus)
    fireflyDot(at, (4.2 * alpha).toFloat() * unit, FireflyColors.firefly, .55 * alpha)
    fireflyDot(at, (2.4 * alpha).toFloat() * unit, FireflyColors.fireflyCore, alpha)
}

/**
 * 병 안 움직임의 시계다. [run] 한 번에 5초만 흐르고 그 자리에 멈춘다. 다시 [run]하면 멈춘 자리에서 이어져 반딧불이가 튀지 않는다.
 * 실행 화면과 완료 연출의 병이 시계 하나를 함께 써서, 병이 바뀌어도 반딧불이가 보이던 자리에 있다.
 */
internal class JarMotion {
    var seconds by mutableDoubleStateOf(0.0)
        private set

    /** [nextFrame]은 다음 프레임의 시각(나노초)을 준다. 화면 테스트는 무한 애니메이션 프레임을 멈춰 이 움직임을 기다리지 않는다. */
    suspend fun run(nextFrame: suspend ((Long) -> Unit) -> Unit = { withInfiniteAnimationFrameNanos(it) }) {
        val from = seconds
        var start = -1L
        while (seconds < from + MOTION_LIMIT_SECONDS) nextFrame { frame ->
            if (start < 0) start = frame
            seconds = from + min(MOTION_LIMIT_SECONDS, (frame - start) / 1e9)
        }
    }
}

/**
 * 선택한 목표의 완료 기록을 반딧불이로 담는 병이다. 장식이라 터치를 받지 않고 스크린리더가 건너뛴다.
 * 보이는 수는 [FireflyMotion.JAR_CAP]까지이고, 병의 밝기는 완료 수와 관계없이 같다(가득 참 없음).
 * 반딧불이는 병이 새로 나타나거나 완료 수가 바뀐 뒤 5초 동안만 움직이고 그 자리에 멈춘다. [reduceMotion]이면 처음부터 움직이지 않는 점이다.
 */
@Composable
internal fun FireflyJar(completed: Int, reduceMotion: Boolean, motion: JarMotion, modifier: Modifier = Modifier, rise: Boolean = true, sparkle: Boolean = false) {
    val visible = completed.coerceIn(0, FireflyMotion.JAR_CAP)
    if (!reduceMotion && visible > 0) {
        // 상한을 넘긴 완료도 움직임을 다시 시작하도록 보이는 수가 아니라 완료 수로 본다.
        LaunchedEffect(completed) { motion.run() }
    }
    // 새 목표의 빈 병은 어둠에서 떠오른다. 입자·햅틱은 없다. 모션 줄이기면 바로 보인다.
    // 완료 연출 화면의 병은 이미 보이던 병이라 다시 떠오르지 않는다.
    val appear = remember { Animatable(if (rise && !reduceMotion && completed == 0) 0f else 1f) }
    LaunchedEffect(Unit) { if (appear.value < 1f) appear.animateTo(1f, tween(FireflyMotion.EMPTY_JAR_FADE_MILLIS)) }
    // 상한 뒤 완료의 한 번 반짝임이다. 모션 줄이기에서는 반짝이지 않는다.
    val flash = remember { Animatable(0f) }
    LaunchedEffect(sparkle) {
        if (sparkle && !reduceMotion) {
            flash.animateTo(1f, tween(FireflyMotion.SPARKLE_MILLIS / 3))
            flash.animateTo(0f, tween(FireflyMotion.SPARKLE_MILLIS * 2 / 3))
        }
    }
    Canvas(
        modifier.graphicsLayer {
            alpha = appear.value
            translationY = (1 - appear.value) * 12.dp.toPx()
            // 떠오르는 동안에도 병 상자 밖으로 나가는 윤곽선과 바닥 빛이 잘리지 않게 한다.
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }.clearAndSetSemantics {},
    ) {
        // 숨긴 병(크기 0)은 그리지 않는다.
        if (size.minDimension <= 0f) return@Canvas
        val seconds = if (reduceMotion) 0.0 else motion.seconds
        val unit = density
        val jar = Rect(0f, 0f, size.width, size.height)
        drawJar(jar)
        val amount = if (reduceMotion) 0.0 else FireflyMotion.ROAM_AMOUNT
        for (k in 0 until visible) {
            // 깜빡임은 0.1Hz대라 초당 3회보다 훨씬 느리다.
            val flicker = if (reduceMotion) .7 else .7 + .3 * sin(seconds * (.6 + .4 * FireflyMath.rnd(5, k, 3)) * FireflyMotion.FLICKER_SPEED + k)
            firefly(FireflyMath.roam(jar, k, seconds, amount, unit), 1.0, flicker + .6 * flash.value)
        }
    }
}
