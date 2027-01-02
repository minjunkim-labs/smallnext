package dev.smallnext.app.progress

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 입자 난수가 웹 시안·iOS와 같은 값을 내는지 본다. 기대값은 웹 시안의 `H`를 node로 구한 값이다. */
class FireflyMathTest {
    @Test
    fun hashMatchesTheWebPrototype() {
        assertEquals(0.11478774505667388, FireflyMath.h(0), 1e-12)
        assertEquals(0.24678996880538762, FireflyMath.h(1), 1e-12)
        assertEquals(0.11008880822919309, FireflyMath.h(12345), 1e-12)
        assertEquals(0.1631054375320673, FireflyMath.rnd(2, 3, 1), 1e-12)
    }

    // 공간이 모자라면 너비도 높이만큼만 둔다. 공간이 넉넉하면 시안 크기 그대로다. 기대값은 iOS `FireflyMathTests`와 같다.
    @Test
    fun jarNarrowsWithItsHeight() {
        fun check(width: Float, height: Float, size: Size) {
            assertEquals(width, size.width, .01f)
            assertEquals(height, size.height, .01f)
        }
        check(150f, 190f, jarSize(width = 360f, space = 400f, unit = 1f))
        check(90f, 190f, jarSize(width = 200f, space = 400f, unit = 1f))
        check(92f, 92f, jarSize(width = 360f, space = 100f, unit = 1f))
        check(0f, 0f, jarSize(width = 360f, space = -20f, unit = 1f))
        check(184f, 184f, jarSize(width = 720f, space = 200f, unit = 2f))
    }

    // 가장 낮은 병(72)에서도 뚜껑, 목, 어깨, 둥근 바닥이 위에서 아래로 이어지고 윤곽이 뒤집히지 않는다.
    // 반딧불이는 몸통 안에 있다. 흔들림(6)이 몸통 위 여백(4)보다 커서 어깨 끝으로 2까지 올라간다.
    @Test
    fun shortJarKeepsItsOutlineInOrderAndTheFirefliesInsideTheBody() {
        for ((width, height) in listOf(150f to 190f, 150f to 120f, 150f to 72f, 90f to 190f, 72f to 72f, 92f to 92f)) {
            val jar = Rect(0f, 0f, width, height)
            val neck = jarNeckBottom(jar, 1f)
            val shoulder = jarBodyTop(jar, 1f)
            val corner = jarCorner(jar)
            assertTrue("$width×$height", jar.top + height * .095f < neck && neck < shoulder)
            assertTrue("$width×$height", shoulder < jar.bottom - corner && corner * 2 < width)
            for (k in 0 until FireflyMotion.JAR_CAP) for (seconds in listOf(0.0, 1.2, 6.9, 12.0, 30.0)) {
                val at = FireflyMath.roam(jar, k, seconds, amount = 1.0, unit = 1f)
                assertTrue("$width×$height $k: $at", at.y >= shoulder - 2.01f && at.x in jar.left + 10.99f..jar.right - 10.99f && at.y <= jar.bottom - 11.99f)
            }
        }
    }

    @Test
    fun stillFirefliesStayInsideTheJarBody() {
        val jar = Rect(0f, 0f, 150f, 190f)
        for (k in 0 until FireflyMotion.JAR_CAP) {
            val at = FireflyMath.roam(jar, k, seconds = 0.0, amount = 0.0, unit = 1f)
            assertTrue("$k: $at", at.x in jar.left..jar.right && at.y in jarBodyTop(jar, 1f) + 4f..jar.bottom - 18f)
        }
    }

    // 완료 문구는 불티가 옅어진 뒤 나온다. 병으로 가는 0번은 뺀다. 기대값은 iOS `FireflyMathTests`와 같다.
    @Test
    fun completionEmbersAreFaintWhenTheDoneTextAppears() {
        val text = Rect(20f, 300f, 320f, 360f)
        for (i in 1 until Embers.count(text, 1f)) {
            val drawn = { t: Double -> Embers.completion(text, Offset(200f, 120f), i, t, 1f).second * Embers.COMPLETION_OPACITY }
            assertTrue("$i", drawn(FireflyMotion.COMPLETE_TEXT.toDouble()) < .3)
            assertTrue("$i", drawn(.45) > .3)
        }
    }

    // 기다리는 반딧불이는 5초가 지나도 멈추지 않는다. 실제 AI는 그보다 오래 걸려, 멈추면 화면이 멎은 것처럼 보였다.
    @Test
    fun waitingFireflyKeepsMovingPastFiveSeconds() {
        assertEquals(30.0, waitingSeconds(1_000_000_000L, 31_000_000_000L), 1e-9)
    }

    // 병 안 움직임은 5초 뒤 프레임을 더 요청하지 않고 멈춘다. 다시 시작하면 멈춘 자리에서 이어진다(WCAG 2.2.2).
    @Test
    fun jarMotionStopsAfterFiveSecondsAndResumesWhereItFroze() = runBlocking {
        val motion = JarMotion()
        var now = 7_200_000_000_000L
        val shown = mutableListOf<Double>()
        val nextFrame: suspend ((Long) -> Unit) -> Unit = { onFrame ->
            now += 16_000_000L
            onFrame(now)
            shown += motion.seconds
        }
        motion.run(nextFrame)
        assertEquals(5.0, motion.seconds, 1e-9)
        assertEquals(5.0, (shown.size - 1) * .016, .016)

        now += 60_000_000_000L
        motion.run(nextFrame)
        assertEquals(10.0, motion.seconds, 1e-9)
        assertTrue(shown.zipWithNext().all { (before, after) -> after - before in 0.0..0.0161 })
    }
}
