package id.glcworks.glui.compose

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Typed Kotlin/Compose design tokens aligned with `@glc-works/glui-tokens` (`v0.21.0`).
 *
 * Self-contained with zero app-specific dependencies so this package can be published
 * directly as a standalone `glui-compose` artifact.
 */
object GluiTokens {
    object Light {
        val Canvas: Color = Color(0xFFFAFAFA)
        val Surface: Color = Color(0xFFFFFFFF)
        val SurfaceSubtle: Color = Color(0xFFF4F4F5)
        val Border: Color = Color(0xFFE4E4E7)
        val BorderStrong: Color = Color(0xFFD4D4D8)
        val Ink: Color = Color(0xFF09090B)
        val InkSecondary: Color = Color(0xFF3F3F46)
        val InkMuted: Color = Color(0xFF5C5C66)
        val Primary: Color = Color(0xFF111827)
        val PrimaryHover: Color = Color(0xFF1F2937)
        val PrimaryContrast: Color = Color(0xFFFFFFFF)
        val Brand: Color = Color(0xFF2563EB)
        val BrandSoft: Color = Color(0xFFEFF6FF)
        val Danger: Color = Color(0xFFB91C1C)
        val DangerSoft: Color = Color(0xFFFEF2F2)
        val DangerContrast: Color = Color(0xFFFFFFFF)
        val Warning: Color = Color(0xFFB45309)
        val WarningSoft: Color = Color(0xFFFFFBEB)
        val Success: Color = Color(0xFF15803D)
        val SuccessSoft: Color = Color(0xFFECFDF5)
    }

    object Dark {
        val Canvas: Color = Color(0xFF09090B)
        val Surface: Color = Color(0xFF111114)
        val SurfaceSubtle: Color = Color(0xFF18181B)
        val Border: Color = Color(0xFF27272A)
        val BorderStrong: Color = Color(0xFF3F3F46)
        val Ink: Color = Color(0xFFFAFAFA)
        val InkSecondary: Color = Color(0xFFD4D4D8)
        val InkMuted: Color = Color(0xFFA1A1AA)
        val Primary: Color = Color(0xFFFAFAFA)
        val PrimaryHover: Color = Color(0xFFE4E4E7)
        val PrimaryContrast: Color = Color(0xFF09090B)
        val Brand: Color = Color(0xFF60A5FA)
        val BrandSoft: Color = Color(0x293B82F6)
        val Danger: Color = Color(0xFFF87171)
        val DangerSoft: Color = Color(0x24EF4444)
        val DangerContrast: Color = Color(0xFF09090B)
        val Warning: Color = Color(0xFFFBBF24)
        val WarningSoft: Color = Color(0x24F59E0B)
        val Success: Color = Color(0xFF4ADE80)
        val SuccessSoft: Color = Color(0x2422C55E)
    }

    /** True-black OLED surface palette absorbed from Komikumo's AMOLED reader theme. */
    object Amoled {
        val Canvas: Color = Color(0xFF000000)
        val Surface: Color = Color(0xFF0A0B0E)
        val SurfaceSubtle: Color = Color(0xFF14161B)
        val Border: Color = Color(0xFF1F232E)
    }

    /** Komikumo Brand Kit v2.2 warm paper/ink flavor tokens. */
    object KomikumoFlavor {
        val Ink: Color = Color(0xFF202124)
        val Gold: Color = Color(0xFFFFC83D)
        val Amber: Color = Color(0xFFF59A23)
        val Cream: Color = Color(0xFFFFF8E8)
        val Navy: Color = Color(0xFF24283C)
    }

    object Radii {
        val Sm: Dp = 6.dp
        val Md: Dp = 8.dp
        val Lg: Dp = 12.dp
        val Xl: Dp = 16.dp
        val Hero: Dp = 20.dp

        val SmShape: Shape = RoundedCornerShape(Sm)
        val MdShape: Shape = RoundedCornerShape(Md)
        val LgShape: Shape = RoundedCornerShape(Lg)
        val XlShape: Shape = RoundedCornerShape(Xl)
        val HeroShape: Shape = RoundedCornerShape(Hero)
        val PillShape: Shape = CircleShape
    }

    object Spacing {
        val X1: Dp = 4.dp
        val X2: Dp = 8.dp
        val X3: Dp = 12.dp
        val X4: Dp = 16.dp
        val X5: Dp = 20.dp
        val X6: Dp = 24.dp
        val TouchTarget: Dp = 48.dp
        val ControlHeightSm: Dp = 32.dp
        val ControlHeightMd: Dp = 40.dp
        val ControlHeightLg: Dp = 48.dp
    }

    object Motion {
        const val FAST_MS: Int = 110
        const val NORMAL_MS: Int = 160
        const val SLOW_MS: Int = 240
        const val REDUCED_MS: Int = 100
        const val THEME_TRANSITION_MS: Int = 280
        const val SHIMMER_DURATION_MS: Int = 1150
        const val ACTIVITY_PILL_REVEAL_DELAY_MS: Long = 1_200L
        const val TACTILE_PRESSED_SCALE: Float = 0.98f

        /** Matches CSS `--glui-motion-ease-out: cubic-bezier(0.16, 1, 0.3, 1)`. */
        val EaseOut: Easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

        /** Matches CSS `--glui-motion-ease-spring: cubic-bezier(0.34, 1.56, 0.64, 1)`. */
        val EaseSpring: Easing = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)

        /** Smooth deceleration curve used when interaction elevation releases back to rest. */
        val ElevationReleaseEasing: Easing = CubicBezierEasing(0.40f, 0.00f, 0.60f, 1.00f)
    }
}
