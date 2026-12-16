package dev.smallnext.app.progress

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 반딧불이 병(늘 밤)의 디자인 토큰이다. 값은 `docs/DESIGN.md` frontmatter와 같다. 화면은 이 이름만 쓴다.
 * 값을 바꾸면 DESIGN의 값과 대비 계산도 같이 고친다.
 */
object FireflyColors {
    val night = Color(0xFF0B130F)
    val nightGlow = Color(0xFF14241A)
    val nightDeep = Color(0xFF060A08)
    val ink = Color(0xFFEEF1E2)
    val inkSecondary = Color(0xFFA9B3A0)
    val firefly = Color(0xFFD9F26B)
    val fireflyCore = Color(0xFFFAFFD2)
    val onFirefly = Color(0xFF0B130F)
    val line = Color(0xFF5D6B5C)
    val jarLine = Color(0x80DCF0C8)
    val chip = Color(0xFF1E2A22)
    val sheet = Color(0xFF131D17)
    val danger = Color(0xFFFFAA9C)
}

object FireflyShapes {
    val chip = RoundedCornerShape(8.dp)
    val button = RoundedCornerShape(14.dp)
    val sheet = RoundedCornerShape(22.dp)
}

object FireflySpacing {
    val compact = 8.dp
    val commandGap = 12.dp
    val contentGap = 16.dp
    val sectionGap = 24.dp
    val errorInset = 32.dp
    val progressSize = 24.dp
    val screenX = 24.dp
    val touchMin = 48.dp
    /** 하단 고정 막대 버튼 높이다. */
    val barButton = 52.dp
}

/** 반딧불이 모션 값이다(#530의 '기본'). 시간은 밀리초, 비율은 0~1이다. */
object FireflyMotion {
    const val SCREEN_FADE_MILLIS = 180
    const val COMPLETE_MILLIS = 1300
    const val COMPLETE_ARRIVE = 0.82f
    const val COMPLETE_TEXT_DELAY_MILLIS = 380
    const val TEXT_FADE_MILLIS = 180
    const val SMALLER_MILLIS = 700
    const val EMPTY_JAR_FADE_MILLIS = 600
    const val WAIT_SPEED = 1.0
    const val ROAM_AMOUNT = 1.0
    const val FLICKER_SPEED = 1.0
    val glowRadius = 22.dp
    val sampleStep = 3.dp
    const val MAX_PARTICLES = 420
    const val JAR_CAP = 24
}

/** 기존 카드 전환과 분할에 쓰는 값이다. iOS `Motion`·`SplitGhostView`와 같은 값이다. */
object Motion {
    const val NEXT_CARD_MILLIS = FireflyMotion.SCREEN_FADE_MILLIS
    /** 분할 직전 카드의 위·아래 조각이 갈라지며 사라지는 시간과 곡선, 조각마다 끝 위치다. */
    const val SPLIT_MILLIS = 340
    val SPLIT_EASING = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
    val SPLIT_TOP = DpOffset((-6).dp, (-9).dp)
    val SPLIT_BOTTOM = DpOffset(12.dp, 24.dp)
}

/** 글꼴 역할이다. 글꼴 파일은 번들하지 않고 시스템 고딕만 쓴다(명조 없음). */
object FireflyType {
    private val bold = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold)
    val action = bold.copy(fontSize = 28.sp, lineHeight = 38.sp)
    val actionQuiet = bold.copy(fontSize = 24.sp, lineHeight = 33.sp)
    val completion = bold.copy(fontSize = 26.sp, lineHeight = 36.sp)
    val screenTitle = bold.copy(fontSize = 23.sp, lineHeight = 31.sp)
    val sheetTitle = bold.copy(fontSize = 21.sp, lineHeight = 28.sp)
}

private val fireflyColorScheme = darkColorScheme(
    primary = FireflyColors.firefly,
    onPrimary = FireflyColors.onFirefly,
    secondary = FireflyColors.firefly,
    onSecondary = FireflyColors.onFirefly,
    background = FireflyColors.night,
    onBackground = FireflyColors.ink,
    surface = FireflyColors.night,
    onSurface = FireflyColors.ink,
    onSurfaceVariant = FireflyColors.inkSecondary,
    surfaceContainerLowest = FireflyColors.sheet,
    surfaceContainerLow = FireflyColors.sheet,
    surfaceContainer = FireflyColors.sheet,
    surfaceContainerHigh = FireflyColors.sheet,
    // 결과 입력란과 윤곽 버튼이 놓이는 카드에서도 선 대비를 3:1 이상으로 유지한다.
    surfaceContainerHighest = FireflyColors.sheet,
    outline = FireflyColors.line,
    outlineVariant = FireflyColors.line,
    error = FireflyColors.danger,
    onError = FireflyColors.onFirefly,
)

private val fireflyTypography = Typography().let { base ->
    val sans = FontFamily.SansSerif
    Typography(
        titleLarge = FireflyType.screenTitle,
        titleMedium = base.titleMedium.copy(fontFamily = sans, fontWeight = FontWeight.Bold),
        bodyLarge = base.bodyLarge.copy(fontFamily = sans, fontSize = 17.sp, lineHeight = 25.sp),
        bodyMedium = base.bodyMedium.copy(fontFamily = sans, fontSize = 15.sp, lineHeight = 22.sp),
        bodySmall = base.bodySmall.copy(fontFamily = sans, fontSize = 13.sp, lineHeight = 19.sp),
        labelLarge = base.labelLarge.copy(fontFamily = sans, fontSize = 15.sp),
        headlineLarge = FireflyType.action,
    )
}

private val fireflyMaterialShapes = Shapes(small = FireflyShapes.chip, extraLarge = FireflyShapes.sheet)

/** 밤 바탕이다. 입력란이 없는 화면에만 깐다. 가운데 위(약 38%)의 night-glow에서 가장자리 night-deep으로 퍼진다. */
val nightGradient = object : ShaderBrush() {
    override fun createShader(size: Size): Shader = RadialGradientShader(
        center = Offset(size.width / 2, size.height * 0.38f),
        radius = maxOf(size.height * 0.8f, 1f),
        colors = listOf(FireflyColors.nightGlow, FireflyColors.nightDeep),
    )
}

/**
 * 기기의 밝은·어두운 모드와 관계없이 밤 장면 한 벌을 쓴다(The Always Night Rule).
 * 바탕은 단색 night이다. 선 색은 그러데이션의 가장 밝은 곳에서 3:1보다 낮아 입력란이 있는 화면에는 그러데이션을 깔지 않는다.
 */
@Composable
internal fun SmallnextTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = fireflyColorScheme, typography = fireflyTypography, shapes = fireflyMaterialShapes) {
        Box(Modifier.fillMaxSize().background(FireflyColors.night)) { content() }
    }
}
