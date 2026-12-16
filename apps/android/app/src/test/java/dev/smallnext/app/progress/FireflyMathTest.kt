package dev.smallnext.app.progress

import androidx.compose.ui.geometry.Rect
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
}
