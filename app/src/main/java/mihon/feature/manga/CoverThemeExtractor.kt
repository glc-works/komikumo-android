package mihon.feature.manga

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.ktx.DynamicScheme
import com.materialkolor.toColorScheme
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight cover accent extractor and Material 3 Expressive dynamic palette synthesizer.
 */
object CoverThemeExtractor {

    private const val THEME_ANIMATION_DURATION_MS = 280

    /**
     * Extracts a vivid, non-neutral accent ARGB color from downscaled cover pixels.
     * Returns null if pixels are empty or overwhelmingly grayscale.
     */
    fun extractAccentArgb(pixels: IntArray): Int? {
        if (pixels.isEmpty()) return null

        // 12 hue buckets (30 deg each), weighted by saturation & mid-lightness
        val bucketWeight = FloatArray(12)
        val bucketR = FloatArray(12)
        val bucketG = FloatArray(12)
        val bucketB = FloatArray(12)

        for (argb in pixels) {
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 180) continue
            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f

            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC
            val lightness = (maxC + minC) * 0.5f
            val saturation = if (delta == 0f) 0f else delta / (1f - kotlin.math.abs(2f * lightness - 1f))

            if (saturation < 0.22f || lightness < 0.14f || lightness > 0.88f) continue

            val hueDeg = when {
                delta == 0f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }.let { if (it < 0f) it + 360f else it }

            val bucket = ((hueDeg / 30f).toInt()).coerceIn(0, 11)
            val weight = saturation * (1f - kotlin.math.abs(lightness - 0.52f))
            bucketWeight[bucket] += weight
            bucketR[bucket] += r * weight
            bucketG[bucket] += g * weight
            bucketB[bucket] += b * weight
        }

        var bestIdx = -1
        var bestWeight = 0f
        for (i in 0 until 12) {
            if (bucketWeight[i] > bestWeight) {
                bestWeight = bucketWeight[i]
                bestIdx = i
            }
        }
        if (bestIdx == -1 || bestWeight <= 0.5f) return null

        val r = (bucketR[bestIdx] / bestWeight * 255f).toInt().coerceIn(0, 255)
        val g = (bucketG[bestIdx] / bestWeight * 255f).toInt().coerceIn(0, 255)
        val b = (bucketB[bestIdx] / bestWeight * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Derives a full, contrast-safe Material 3 Expressive [ColorScheme] seeded from [accentArgb]
     * using MaterialKolor's SPEC_2025 [DynamicScheme], honoring dark/AMOLED polarity while
     * keeping semantic error roles consistent with [base].
     */
    fun applyAccentToScheme(
        base: ColorScheme,
        accentArgb: Int,
        isAmoled: Boolean = false,
    ): ColorScheme {
        val isDark = base.surface.luminance() < 0.5f
        val generated = DynamicScheme(
            seedColor = Color(accentArgb),
            isDark = isDark,
            specVersion = ColorSpec.SpecVersion.SPEC_2025,
            style = PaletteStyle.Expressive,
        ).toColorScheme(isAmoled = isDark && isAmoled)

        return generated.copy(
            error = base.error,
            onError = base.onError,
            errorContainer = base.errorContainer,
            onErrorContainer = base.onErrorContainer,
        )
    }

    /**
     * Smoothly animates key surface and accent tokens when transitioning into a cover-seeded
     * [ColorScheme], or returns [target] immediately when [reducedMotion] is enabled.
     */
    @Composable
    fun rememberAnimatedColorScheme(
        target: ColorScheme,
        reducedMotion: Boolean,
    ): ColorScheme {
        if (reducedMotion) return target

        val spec = tween<Color>(durationMillis = THEME_ANIMATION_DURATION_MS)
        val primary by animateColorAsState(target.primary, spec, label = "coverPrimary")
        val onPrimary by animateColorAsState(target.onPrimary, spec, label = "coverOnPrimary")
        val primaryContainer by animateColorAsState(target.primaryContainer, spec, label = "coverPrimaryContainer")
        val onPrimaryContainer by animateColorAsState(
            target.onPrimaryContainer,
            spec,
            label = "coverOnPrimaryContainer",
        )
        val secondary by animateColorAsState(target.secondary, spec, label = "coverSecondary")
        val onSecondary by animateColorAsState(target.onSecondary, spec, label = "coverOnSecondary")
        val secondaryContainer by animateColorAsState(
            target.secondaryContainer,
            spec,
            label = "coverSecondaryContainer",
        )
        val onSecondaryContainer by animateColorAsState(
            target.onSecondaryContainer,
            spec,
            label = "coverOnSecondaryContainer",
        )
        val tertiary by animateColorAsState(target.tertiary, spec, label = "coverTertiary")
        val onTertiary by animateColorAsState(target.onTertiary, spec, label = "coverOnTertiary")
        val tertiaryContainer by animateColorAsState(target.tertiaryContainer, spec, label = "coverTertiaryContainer")
        val onTertiaryContainer by animateColorAsState(
            target.onTertiaryContainer,
            spec,
            label = "coverOnTertiaryContainer",
        )
        val background by animateColorAsState(target.background, spec, label = "coverBackground")
        val surface by animateColorAsState(target.surface, spec, label = "coverSurface")
        val surfaceVariant by animateColorAsState(target.surfaceVariant, spec, label = "coverSurfaceVariant")
        val surfaceContainerLowest by animateColorAsState(
            target.surfaceContainerLowest,
            spec,
            label = "coverSurfaceContainerLowest",
        )
        val surfaceContainerLow by animateColorAsState(
            target.surfaceContainerLow,
            spec,
            label = "coverSurfaceContainerLow",
        )
        val surfaceContainer by animateColorAsState(target.surfaceContainer, spec, label = "coverSurfaceContainer")
        val surfaceContainerHigh by animateColorAsState(
            target.surfaceContainerHigh,
            spec,
            label = "coverSurfaceContainerHigh",
        )
        val surfaceContainerHighest by animateColorAsState(
            target.surfaceContainerHighest,
            spec,
            label = "coverSurfaceContainerHighest",
        )
        val outline by animateColorAsState(target.outline, spec, label = "coverOutline")
        val outlineVariant by animateColorAsState(target.outlineVariant, spec, label = "coverOutlineVariant")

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
}
