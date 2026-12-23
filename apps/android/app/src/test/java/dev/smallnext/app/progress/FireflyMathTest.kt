package dev.smallnext.app.progress

import androidx.compose.ui.geometry.Rect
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

    @Test
    fun stillFirefliesStayInsideTheJarBody() {
        val jar = Rect(0f, 0f, 150f, 190f)
        for (k in 0 until FireflyMotion.JAR_CAP) {
            val at = FireflyMath.roam(jar, k, seconds = 0.0, amount = 0.0, unit = 1f)
            assertTrue("$k: $at", at.x in jar.left..jar.right && at.y in jar.top + jar.height * .36f..jar.bottom)
        }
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
