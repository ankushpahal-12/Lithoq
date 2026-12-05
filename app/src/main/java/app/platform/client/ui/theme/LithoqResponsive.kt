package app.platform.client.ui.theme

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.min

enum class LithoqWidthTier {
    NARROW,    // < 360dp (compact cover screens, 4.7" / high display zoom)
    STANDARD,  // 360dp..411dp (classic portrait smartphones)
    WIDE,      // 412dp..599dp (large phones)
    EXPANDED   // >= 600dp (unfolded foldables / tablets / wide landscape)
}

@Immutable
data class LithoqResponsiveMetrics(
    val screenWidthDp: Int = 390,
    val screenHeightDp: Int = 844,
    val widthTier: LithoqWidthTier = LithoqWidthTier.STANDARD,
    val isCompactHeight: Boolean = false,
    val fontScale: Float = 1.0f
) {
    val isNarrow: Boolean get() = widthTier == LithoqWidthTier.NARROW
    val isExpanded: Boolean get() = widthTier == LithoqWidthTier.EXPANDED

    val screenPaddingH: Dp
        get() = when (widthTier) {
            LithoqWidthTier.NARROW -> 14.dp
            LithoqWidthTier.STANDARD -> 16.dp
            LithoqWidthTier.WIDE -> 20.dp
            LithoqWidthTier.EXPANDED -> 24.dp
        }

    val formPaddingH: Dp
        get() = when (widthTier) {
            LithoqWidthTier.NARROW -> 16.dp
            LithoqWidthTier.STANDARD -> 20.dp
            LithoqWidthTier.WIDE -> 24.dp
            LithoqWidthTier.EXPANDED -> 28.dp
        }

    val modalPaddingH: Dp
        get() = when (widthTier) {
            LithoqWidthTier.NARROW -> 16.dp
            LithoqWidthTier.STANDARD -> 20.dp
            LithoqWidthTier.WIDE -> 24.dp
            LithoqWidthTier.EXPANDED -> 24.dp
        }

    val cardPadding: Dp
        get() = when (widthTier) {
            LithoqWidthTier.NARROW -> 14.dp
            LithoqWidthTier.STANDARD -> 16.dp
            LithoqWidthTier.WIDE -> 18.dp
            LithoqWidthTier.EXPANDED -> 20.dp
        }

    val sectionSpacing: Dp
        get() = when {
            isCompactHeight -> 12.dp
            isNarrow -> 14.dp
            else -> 16.dp
        }

    val verticalSpacerSm: Dp
        get() = if (isCompactHeight || isNarrow) 8.dp else 12.dp

    val verticalSpacerLg: Dp
        get() = when {
            isCompactHeight -> 16.dp
            isNarrow -> 20.dp
            else -> 28.dp
        }

    val buttonMinHeight: Dp
        get() = if (isCompactHeight) 46.dp else 50.dp

    val smallButtonMinHeight: Dp
        get() = if (isCompactHeight) 40.dp else 44.dp

    val maxFormWidth: Dp
        get() = if (isExpanded) 560.dp else screenWidthDp.dp

    val maxSheetWidth: Dp
        get() = if (isExpanded) 540.dp else screenWidthDp.dp

    val maxChatWidth: Dp
        get() = if (isExpanded) 760.dp else screenWidthDp.dp

    val bottomBarPaddingH: Dp
        get() = when (widthTier) {
            LithoqWidthTier.NARROW -> 12.dp
            LithoqWidthTier.STANDARD -> 16.dp
            LithoqWidthTier.WIDE -> 20.dp
            LithoqWidthTier.EXPANDED -> 24.dp
        }

    val bottomBarHeight: Dp
        get() = if (isNarrow || isCompactHeight) 58.dp else 64.dp

    val heroBadgeSize: Dp
        get() = when {
            isCompactHeight -> 68.dp
            isNarrow -> 74.dp
            else -> 90.dp
        }

    val profileAvatarSize: Dp
        get() = when {
            isCompactHeight -> 72.dp
            isNarrow -> 78.dp
            else -> 92.dp
        }

    val haloSize: Dp
        get() = (min(screenWidthDp, screenHeightDp) * 0.72f).coerceIn(210f, 340f).dp

    val qrCodeSize: Dp
        get() = (min(screenWidthDp, screenHeightDp) * 0.52f).coerceIn(156f, 220f).dp

    val qrScanFrameSize: Dp
        get() = (min(screenWidthDp, screenHeightDp) * 0.48f).coerceIn(148f, 200f).dp

    val chatBubbleMaxWidth: Dp
        get() = if (isExpanded) 440.dp else (screenWidthDp * 0.80f).coerceAtLeast(220f).dp

    val mediaBubbleWidth: Dp
        get() = if (isExpanded) 300.dp else (screenWidthDp * 0.66f).coerceIn(190f, 270f).dp

    fun displaySp(base: Float): TextUnit {
        val widthFactor = when {
            isNarrow -> 0.88f
            isCompactHeight -> 0.90f
            isExpanded -> 1.06f
            else -> 1.0f
        }
        return (base * widthFactor).sp
    }

    /** Prevents huge hero numerals/countdowns from overflowing narrow widths at extreme fontScale */
    fun clampedSp(base: Float, maxFontScale: Float = 1.25f): TextUnit {
        val effectiveFactor = if (fontScale > maxFontScale) maxFontScale / fontScale else 1.0f
        return displaySp(base * effectiveFactor)
    }
}

val LocalLithoqMetrics = compositionLocalOf { LithoqResponsiveMetrics() }

val LithoqMetrics: LithoqResponsiveMetrics
    @Composable get() = LocalLithoqMetrics.current

@Composable
fun rememberLithoqResponsiveMetrics(): LithoqResponsiveMetrics {
    val config = LocalConfiguration.current
    val widthDp = config.screenWidthDp.coerceAtLeast(240)
    val heightDp = config.screenHeightDp.coerceAtLeast(320)
    val fontScale = config.fontScale.coerceAtLeast(0.8f)

    return remember(widthDp, heightDp, fontScale) {
        val tier = when {
            widthDp < 360 -> LithoqWidthTier.NARROW
            widthDp < 412 -> LithoqWidthTier.STANDARD
            widthDp < 600 -> LithoqWidthTier.WIDE
            else -> LithoqWidthTier.EXPANDED
        }
        LithoqResponsiveMetrics(
            screenWidthDp = widthDp,
            screenHeightDp = heightDp,
            widthTier = tier,
            isCompactHeight = heightDp < 640,
            fontScale = fontScale
        )
    }
}

/**
 * Constrains content width cleanly on large phones, foldables, and tablets while staying full-width on standard phones.
 */
fun Modifier.responsiveMaxWidth(maxWidth: Dp): Modifier =
    this.fillMaxWidth().widthIn(max = maxWidth)

fun lithoqMaxWidth(maxWidth: Dp): Modifier =
    Modifier.fillMaxWidth().widthIn(max = maxWidth)

fun lithoqMinHeight(minHeight: Dp): Modifier =
    Modifier.heightIn(min = minHeight)

fun lithoqSheetInsets(): Modifier =
    Modifier.navigationBarsPadding().imePadding()

fun lithoqNavBarsPadding(): Modifier =
    Modifier.navigationBarsPadding()
