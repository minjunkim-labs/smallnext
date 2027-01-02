package dev.smallnext.app.progress

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin


/** 불티 층의 testTag다. 층은 터치를 받지 않고 접근성 트리에서 빠진다. */
internal const val EMBERS = "embers"

/** 불티가 출발하는 행동 글 자리와 도착하는 병 자리(화면 뿌리 기준 좌표), 실행 화면과 완료 연출의 병이 함께 쓰는 움직임 시계다. */
internal class EffectAnchors {
    var text by mutableStateOf<Rect?>(null)
    var jar by mutableStateOf<Rect?>(null)
    /** 행동마다 잰 행동 글과 그 아래 내용의 높이(px)다. 화면이 바뀌는 동안 사라지는 행동도 다시 재므로 행동 ID로 나눈다. */
    val contentHeights = mutableMapOf<Long, Int>()
    /** 행동마다 행동 글 위의 빈 병 안내가 차지한 높이(px)다. 안내가 없으면 0이다. */
    val hintHeights = mutableMapOf<Long, Int>()
    /** 행동을 기다리는 화면이 병을 이미 보인 목표다. 그 목표의 실행 화면에서는 병이 다시 떠오르지 않는다. */
    var waitedGoal: Long? = null
    val jarMotion = JarMotion()
}

/**
 * 완료 연출 하나다. [completedBefore]는 누르기 전의 완료 수로, 병에 닿기 전까지 병은 이 수를 보인다.
 * [reduced]는 연출을 시작할 때 읽은 모션 줄이기다.
 */
/**
 * [jar]는 완료를 누른 순간 병이 보였는지다. 숨어 있었으면(큰 글꼴) 연출 중에도 병을 그리지 않는다.
 * [contentHeight]는 완료하기 전 행동 글과 그 아래 내용의 높이(px)이고, [hintHeight]는 그 위 빈 병 안내의 높이(px)다.
 * 연출 동안 두 높이를 남겨 병이 움직이지 않고 완료 문구가 행동 글 자리에 온다.
 */
internal data class Completion(
    val actionId: Long,
    val text: Rect?,
    val completedBefore: Int,
    val reduced: Boolean,
    val jar: Boolean = true,
    val contentHeight: Int = 0,
    val hintHeight: Int = 0,
)

/** 더 작게 연출 하나다. 옛 행동 글 자리에서 불티가 흩어진다. */
internal data class Scatter(val actionId: Long, val text: Rect?)

/**
 * 불티의 자리다. 모두 시드·번호·시간의 순수 함수라 iOS·웹과 같은 식으로 같은 빛을 그린다.
 * 진행은 0..1이고 [unit]은 1dp의 픽셀 수다.
 */
internal object Embers {
    /** 완료 불티의 밝기에 곱하는 투명도다. 병으로 가는 0번 한 마리에는 쓰지 않는다. */
    const val COMPLETION_OPACITY = .8

    /** 글자 상자에서 뽑는 불티 수다. 표본 간격 `sample-step`의 격자 칸 수를 6으로 나누고 `max-particles`로 자른다. */
    fun count(text: Rect, unit: Float): Int {
        val step = FireflyMotion.sampleStep.value * unit
        return ((text.width / step) * (text.height / step) / 6).toInt().coerceIn(24, FireflyMotion.MAX_PARTICLES)
    }

    /** 글자 상자 안 출발점이다. */
    fun origin(text: Rect, i: Int) = Offset(
        text.left + text.width * FireflyMath.rnd(11, i, 1).toFloat(),
        text.top + text.height * FireflyMath.rnd(11, i, 2).toFloat(),
    )

    /** 흩어지는 자리다. 각 불티는 제 방향으로 [reach]만큼 퍼지며 살짝 떠오른다. */
    fun scatter(text: Rect, i: Int, t: Double, unit: Float, reach: Float = 46f): Offset {
        val o = origin(text, i)
        val angle = 2 * PI * FireflyMath.rnd(11, i, 3)
        val r = reach * unit * (.35 + .65 * FireflyMath.rnd(11, i, 4)) * FireflyMath.easeOut(t)
        return Offset((o.x + r * cos(angle)).toFloat(), (o.y + r * sin(angle) - 14 * unit * t).toFloat())
    }

    /**
     * 완료 불티 [i]의 자리와 밝기다. 0..0.35 흩어짐, 0.35..0.6 글 가운데 한 점으로 모임, 그 뒤 한 마리가 [jar] 입구로 들어간다.
     * 한 마리가 된 뒤에는 0번 불티만 보인다.
     */
    fun completion(text: Rect, jar: Offset, i: Int, t: Double, unit: Float): Pair<Offset, Double> {
        val gather = Offset(text.center.x, text.center.y)
        return when {
            t < .35 -> scatter(text, i, t / .35, unit) to 1.0
            t < .6 -> {
                val k = FireflyMath.easeInOut((t - .35) / .25)
                val from = scatter(text, i, 1.0, unit)
                lerp(from, gather, k) to (if (i == 0) 1.0 else 1 - k * .9)
            }
            i != 0 -> Offset.Zero to 0.0
            else -> {
                val k = FireflyMath.easeInOut(FireflyMath.clamp((t - .6) / (FireflyMotion.COMPLETE_ARRIVE - .6)))
                // 곧게 가지 않고 살짝 휘어 날아간다.
                val bend = (sin(k * PI) * 26 * unit).toFloat()
                val p = lerp(gather, jar, k)
                Offset(p.x + bend, p.y) to (if (t > FireflyMotion.COMPLETE_ARRIVE) 0.0 else 1.0)
            }
        }
    }

    private fun lerp(a: Offset, b: Offset, k: Double) = Offset((a.x + (b.x - a.x) * k).toFloat(), (a.y + (b.y - a.y) * k).toFloat())
}

/** 이 요소의 화면 뿌리 기준 상자를 [set]으로 알린다. */
/** 화면 뿌리 기준 자리를 알린다. 숨긴 요소(크기 0)는 null로 알린다. */
internal fun Modifier.reportBounds(set: (Rect?) -> Unit) = onGloballyPositioned { set(it.boundsInRoot().takeIf { r -> r.width > 0 && r.height > 0 }) }

/**
 * 불티 층이다. 화면 전체를 덮지만 터치를 받지 않고 접근성 트리에서 빠진다. [key]가 바뀌면 시간을 0부터 다시 센다.
 * [draw]는 시작 뒤 지난 초와 이 층의 뿌리 기준 원점을 받는다. 층을 언제 걷을지는 부르는 쪽이 정한다.
 */
@Composable
internal fun EmberLayer(key: Any, draw: DrawScope.(seconds: Double, origin: Offset) -> Unit) {
    var start by remember(key) { mutableLongStateOf(-1L) }
    var now by remember(key) { mutableLongStateOf(0L) }
    var layer by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(key) {
        while (true) withFrameNanos { frame ->
            if (start < 0) start = frame
            now = frame
        }
    }
    Canvas(Modifier.fillMaxSize().testTag(EMBERS).clearAndSetSemantics {}.onGloballyPositioned { layer = it }) {
        if (start < 0) return@Canvas
        draw((now - start) / 1e9, layer?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero)
    }
}

/** 완료 불티를 그린다. 병 입구는 병 상자 위쪽 가운데다. */
internal fun DrawScope.drawCompletion(completion: Completion, jarNow: Rect?, seconds: Double, origin: Offset) {
    val text = completion.text?.translate(-origin) ?: return
    // 병이 숨으면 완료 연출은 불티 없이 시작한다. 연출 중에 병이 사라지면 글 가운데에서 사라진다.
    val jar = jarNow?.translate(-origin)
    val mouth = jar?.let { Offset(it.center.x, it.top + it.height * .3f) } ?: text.center
    val t = seconds * 1000 / FireflyMotion.COMPLETE_MILLIS
    val n = Embers.count(text, density)
    for (i in 0 until n) {
        val (at, alpha) = Embers.completion(text, mouth, i, t, density)
        if (alpha <= 0) continue
        if (i == 0) firefly(at, alpha, 1.0) else fireflyDot(at, 1.4f * density, FireflyColors.firefly, alpha * Embers.COMPLETION_OPACITY)
    }
}

/** 더 작게 불티를 그린다. 글이 흩어지며 사라진다. */
internal fun DrawScope.drawScatter(scatter: Scatter, seconds: Double, origin: Offset) {
    val text = scatter.text?.translate(-origin) ?: return
    val t = FireflyMath.clamp(seconds * 1000 / FireflyMotion.SMALLER_MILLIS)
    val n = Embers.count(text, density)
    for (i in 0 until n) fireflyDot(Embers.scatter(text, i, t, density), 1.3f * density, FireflyColors.firefly, (1 - t) * .8)
}

/**
 * AI 응답을 기다리는 동안 헤매는 반딧불이 한 마리다. 장식이라 접근성 트리에서 빠진다.
 * 이 화면의 진행 표시라 기다리는 동안 계속 움직인다. 모션 줄이기에서는 처음부터 멈춘 점이고, 시스템 진행 표시가 대신한다.
 */
@Composable
internal fun WaitingFirefly(reduceMotion: Boolean, modifier: Modifier = Modifier) {
    var seconds by remember { mutableStateOf(0.0) }
    if (!reduceMotion) {
        LaunchedEffect(Unit) {
            var start = -1L
            // 화면 테스트는 무한 애니메이션 프레임을 멈춰 이 움직임을 기다리지 않는다.
            while (true) withInfiniteAnimationFrameNanos { frame ->
                if (start < 0) start = frame
                seconds = waitingSeconds(start, frame)
            }
        }
    }
    Canvas(modifier.clearAndSetSemantics {}) {
        val s = seconds * FireflyMotion.WAIT_SPEED
        val at = Offset(
            (size.width / 2 + size.width * .32 * sin(s * .9) * cos(s * .37)).toFloat(),
            (size.height / 2 + size.height * .28 * sin(s * 1.3 + 1)).toFloat(),
        )
        // 깜빡임은 약 0.2Hz라 초당 3회보다 훨씬 느리다.
        firefly(at, 1.0, if (reduceMotion) .7 else .7 + .3 * sin(s * 1.2))
    }
}

/** 기다리는 반딧불이의 움직임에 쓰는 시간(초)이다. 이 화면의 진행 표시라 기다리는 동안 끝없이 흐른다. */
internal fun waitingSeconds(startNanos: Long, frameNanos: Long) = (frameNanos - startNanos) / 1e9

/** 모션 줄이기에서 `하나 끝났어요.`를 보이는 시간이다(DESIGN '약 1초 뒤 다음 행동'). */
internal const val REDUCED_COMPLETION_MILLIS = 1000L

/** 병 안 움직임이 멈추는 때다(WCAG 2.2.2의 5초). */
internal const val MOTION_LIMIT_SECONDS = 5.0

/**
 * 햅틱이다. 완료는 CONFIRM, 더 작게와 다음 행동 도착은 가벼운 CLOCK_TICK이다(DESIGN 햅틱 표).
 * 진동 권한 없이 View 햅틱만 쓴다. 기기의 터치 진동 설정을 따른다.
 */
internal object Haptics {
    fun complete(view: View) {
        view.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
    }

    fun light(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }
}

