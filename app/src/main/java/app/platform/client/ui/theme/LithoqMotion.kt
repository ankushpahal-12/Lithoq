package app.platform.client.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.Modifier

/**
 * Shared Google Material 3 motion curves & navigation transitions for Lithoq.
 * Uses Emphasized easing & Shared-Axis directional flow without modifying any colors.
 */
object LithoqMotion {
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val StandardEasing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    const val DURATION_ENTER_MS = 340
    const val DURATION_EXIT_MS = 240
    const val DURATION_TAB_MS = 240

    /**
     * Google Material 3 Shared-Axis X navigation transition between screens or multi-step wizard stages.
     */
    fun sharedAxisX(
        isForward: Boolean,
        durationMs: Int = DURATION_ENTER_MS,
        slideDivisor: Int = 4
    ): ContentTransform {
        val enterDelay = 45
        val enterFadeMs = (durationMs * 0.70f).toInt().coerceAtLeast(140)
        val exitFadeMs = (durationMs * 0.42f).toInt().coerceAtLeast(90)
        val exitSlideMs = (durationMs * 0.78f).toInt().coerceAtLeast(160)

        val enter: EnterTransition = if (isForward) {
            slideInHorizontally(
                animationSpec = tween(durationMs, easing = EmphasizedDecelerate),
                initialOffsetX = { fullWidth -> fullWidth / slideDivisor }
            ) + fadeIn(
                animationSpec = tween(enterFadeMs, delayMillis = enterDelay, easing = StandardEasing)
            ) + scaleIn(
                animationSpec = tween(durationMs, easing = EmphasizedDecelerate),
                initialScale = 0.985f
            )
        } else {
            slideInHorizontally(
                animationSpec = tween(durationMs, easing = EmphasizedDecelerate),
                initialOffsetX = { fullWidth -> -fullWidth / (slideDivisor * 2) }
            ) + fadeIn(
                animationSpec = tween(enterFadeMs, delayMillis = enterDelay, easing = StandardEasing)
            ) + scaleIn(
                animationSpec = tween(durationMs, easing = EmphasizedDecelerate),
                initialScale = 0.99f
            )
        }

        val exit: ExitTransition = if (isForward) {
            slideOutHorizontally(
                animationSpec = tween(exitSlideMs, easing = EmphasizedAccelerate),
                targetOffsetX = { fullWidth -> -fullWidth / (slideDivisor * 2) }
            ) + fadeOut(
                animationSpec = tween(exitFadeMs, easing = StandardEasing)
            )
        } else {
            slideOutHorizontally(
                animationSpec = tween(exitSlideMs, easing = EmphasizedAccelerate),
                targetOffsetX = { fullWidth -> fullWidth / slideDivisor }
            ) + fadeOut(
                animationSpec = tween(exitFadeMs, easing = StandardEasing)
            ) + scaleOut(
                animationSpec = tween(exitSlideMs, easing = EmphasizedAccelerate),
                targetScale = 0.985f
            )
        }

        return ContentTransform(enter, exit, sizeTransform = SizeTransform(clip = false))
    }

    /**
     * Smooth Material Fade-Through + gentle directional drift for peer navigation tabs (Chats / Calls / Contacts / Profile).
     */
    fun tabTransition(
        isForward: Boolean,
        durationMs: Int = DURATION_TAB_MS
    ): ContentTransform {
        val enter: EnterTransition =
            slideInHorizontally(
                animationSpec = tween(durationMs + 40, easing = EmphasizedDecelerate),
                initialOffsetX = { fullWidth -> if (isForward) fullWidth / 16 else -fullWidth / 16 }
            ) + fadeIn(
                animationSpec = tween(durationMs, delayMillis = 35, easing = StandardEasing)
            ) + scaleIn(
                animationSpec = tween(durationMs + 40, easing = EmphasizedDecelerate),
                initialScale = 0.982f
            )

        val exit: ExitTransition =
            slideOutHorizontally(
                animationSpec = tween(durationMs - 50, easing = EmphasizedAccelerate),
                targetOffsetX = { fullWidth -> if (isForward) -fullWidth / 20 else fullWidth / 20 }
            ) + fadeOut(
                animationSpec = tween((durationMs * 0.45f).toInt(), easing = StandardEasing)
            )

        return ContentTransform(enter, exit, sizeTransform = SizeTransform(clip = false))
    }

    /**
     * Full-screen overlay slide-in from right edge using Emphasized Decelerate curve.
     */
    fun overlayPushEnter(durationMs: Int = DURATION_ENTER_MS): EnterTransition =
        slideInHorizontally(
            animationSpec = tween(durationMs, easing = EmphasizedDecelerate),
            initialOffsetX = { fullWidth -> fullWidth }
        ) + fadeIn(
            animationSpec = tween((durationMs * 0.65f).toInt(), easing = StandardEasing)
        )

    fun overlayPopExit(durationMs: Int = 280): ExitTransition =
        slideOutHorizontally(
            animationSpec = tween(durationMs, easing = EmphasizedAccelerate),
            targetOffsetX = { fullWidth -> fullWidth }
        ) + fadeOut(
            animationSpec = tween((durationMs * 0.7f).toInt(), easing = StandardEasing)
        )

    fun bottomSheetEnter(durationMs: Int = 300): EnterTransition =
        slideInVertically(
            animationSpec = tween(durationMs, easing = EmphasizedDecelerate),
            initialOffsetY = { it }
        ) + fadeIn(animationSpec = tween((durationMs * 0.7f).toInt(), easing = StandardEasing))

    fun bottomSheetExit(durationMs: Int = 220): ExitTransition =
        slideOutVertically(
            animationSpec = tween(durationMs, easing = EmphasizedAccelerate),
            targetOffsetY = { it }
        ) + fadeOut(animationSpec = tween((durationMs * 0.8f).toInt(), easing = StandardEasing))

    fun Modifier.smoothContentResize(): Modifier =
        this.animateContentSize(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        )
}
