package id.glcworks.glui.compose

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp

object GluiReducedMotionPolicy {
    fun isReducedMotion(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0f
}

/**
 * Reads Android's system `ANIMATOR_DURATION_SCALE` so Compose animations mirror glUI Web's
 * `@media (prefers-reduced-motion: reduce)` policy.
 */
@Composable
fun rememberGluiReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        GluiReducedMotionPolicy.isReducedMotion(scale)
    }
}

object GluiMotion {
    fun <T> fastTween(reducedMotion: Boolean = false): FiniteAnimationSpec<T> = tween(
        durationMillis = if (reducedMotion) 0 else GluiTokens.Motion.FAST_MS,
        easing = GluiTokens.Motion.EaseOut,
    )

    fun <T> normalTween(reducedMotion: Boolean = false): FiniteAnimationSpec<T> = tween(
        durationMillis = if (reducedMotion) GluiTokens.Motion.REDUCED_MS else GluiTokens.Motion.NORMAL_MS,
        easing = GluiTokens.Motion.EaseOut,
    )

    fun elevationSpec(
        from: Interaction? = null,
        to: Interaction? = null,
        reducedMotion: Boolean = false,
    ): AnimationSpec<Dp>? {
        if (reducedMotion) return null
        return when {
            to is PressInteraction.Press ||
                to is DragInteraction.Start ||
                to is HoverInteraction.Enter ||
                to is FocusInteraction.Focus -> tween(
                durationMillis = 120,
                easing = FastOutSlowInEasing,
            )
            from is PressInteraction.Press ||
                from is DragInteraction.Start ||
                from is FocusInteraction.Focus -> tween(
                durationMillis = 150,
                easing = GluiTokens.Motion.ElevationReleaseEasing,
            )
            from is HoverInteraction.Enter -> tween(
                durationMillis = 120,
                easing = GluiTokens.Motion.ElevationReleaseEasing,
            )
            else -> null
        }
    }
}

/**
 * Compose equivalent of glUI Web's `.glui-tactile` press scale (`0.98f` over `110ms EaseOut`).
 * Disabled automatically when [enabled] is false or [reducedMotion] is active.
 */
fun Modifier.gluiTactilePress(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    reducedMotion: Boolean? = null,
    pressedScale: Float = GluiTokens.Motion.TACTILE_PRESSED_SCALE,
): Modifier = composed {
    val isReduced = reducedMotion ?: rememberGluiReducedMotion()
    val pressed by interactionSource.collectIsPressedAsState()
    val targetScale = if (enabled && pressed && !isReduced) pressedScale else 1f
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = GluiMotion.fastTween(reducedMotion = isReduced),
        label = "glui_tactile_scale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Smoothly animates key surface and accent tokens when switching themes, flavors, or dynamic
 * accents, returning [target] immediately when [reducedMotion] is enabled.
 */
@Composable
fun rememberAnimatedGluiColorScheme(
    target: ColorScheme,
    reducedMotion: Boolean = rememberGluiReducedMotion(),
    durationMillis: Int = GluiTokens.Motion.THEME_TRANSITION_MS,
): ColorScheme {
    if (reducedMotion) return target

    val spec = tween<Color>(durationMillis = durationMillis, easing = GluiTokens.Motion.EaseOut)
    val primary by animateColorAsState(target.primary, spec, label = "gluiPrimary")
    val onPrimary by animateColorAsState(target.onPrimary, spec, label = "gluiOnPrimary")
    val primaryContainer by animateColorAsState(target.primaryContainer, spec, label = "gluiPrimaryContainer")
    val onPrimaryContainer by animateColorAsState(target.onPrimaryContainer, spec, label = "gluiOnPrimaryContainer")
    val secondary by animateColorAsState(target.secondary, spec, label = "gluiSecondary")
    val onSecondary by animateColorAsState(target.onSecondary, spec, label = "gluiOnSecondary")
    val secondaryContainer by animateColorAsState(target.secondaryContainer, spec, label = "gluiSecondaryContainer")
    val onSecondaryContainer by animateColorAsState(
        target.onSecondaryContainer,
        spec,
        label = "gluiOnSecondaryContainer",
    )
    val tertiary by animateColorAsState(target.tertiary, spec, label = "gluiTertiary")
    val onTertiary by animateColorAsState(target.onTertiary, spec, label = "gluiOnTertiary")
    val tertiaryContainer by animateColorAsState(target.tertiaryContainer, spec, label = "gluiTertiaryContainer")
    val onTertiaryContainer by animateColorAsState(target.onTertiaryContainer, spec, label = "gluiOnTertiaryContainer")
    val background by animateColorAsState(target.background, spec, label = "gluiBackground")
    val surface by animateColorAsState(target.surface, spec, label = "gluiSurface")
    val surfaceVariant by animateColorAsState(target.surfaceVariant, spec, label = "gluiSurfaceVariant")
    val surfaceContainerLowest by animateColorAsState(
        target.surfaceContainerLowest,
        spec,
        label = "gluiSurfaceContainerLowest",
    )
    val surfaceContainerLow by animateColorAsState(
        target.surfaceContainerLow,
        spec,
        label = "gluiSurfaceContainerLow",
    )
    val surfaceContainer by animateColorAsState(target.surfaceContainer, spec, label = "gluiSurfaceContainer")
    val surfaceContainerHigh by animateColorAsState(
        target.surfaceContainerHigh,
        spec,
        label = "gluiSurfaceContainerHigh",
    )
    val surfaceContainerHighest by animateColorAsState(
        target.surfaceContainerHighest,
        spec,
        label = "gluiSurfaceContainerHighest",
    )
    val outline by animateColorAsState(target.outline, spec, label = "gluiOutline")
    val outlineVariant by animateColorAsState(target.outlineVariant, spec, label = "gluiOutlineVariant")

    return target.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
        background = background,
        surface = surface,
        surfaceVariant = surfaceVariant,
        surfaceTint = primary,
        surfaceContainerLowest = surfaceContainerLowest,
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        outline = outline,
        outlineVariant = outlineVariant,
    )
}
