package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Colors for Default (Komikumo) theme
 * Built on Komikumo Brand Kit v2.2 tokens with WCAG AA/AAA verified contrast:
 * - Ink #202124 on Gold #FFC83D (10.41:1)
 * - Cream #FFF8E8 on Ink #202124 (15.21:1)
 * - Deep Amber #8A5200 on warm cream-white #FFFDF8 (6.28:1; avoids low-contrast gold text on cream)
 * - Komikumo Navy #24283C secondary accent
 */
internal object TachiyomiColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFFFFC83D),
        onPrimary = Color(0xFF202124),
        primaryContainer = Color(0xFF4A3600),
        onPrimaryContainer = Color(0xFFFFE08A),
        inversePrimary = Color(0xFF8A5200),
        secondary = Color(0xFFFFC83D), // Unread badge
        onSecondary = Color(0xFF202124), // Unread badge text
        secondaryContainer = Color(0xFF24283C), // Navigation bar selector pill & progress indicator (remaining)
        onSecondaryContainer = Color(0xFFFFC83D), // Navigation bar selector icon
        tertiary = Color(0xFF7ADC77), // Downloaded badge
        onTertiary = Color(0xFF003909), // Downloaded badge text
        tertiaryContainer = Color(0xFF005312),
        onTertiaryContainer = Color(0xFF95F990),
        background = Color(0xFF202124),
        onBackground = Color(0xFFFFF8E8),
        surface = Color(0xFF202124),
        onSurface = Color(0xFFFFF8E8),
        surfaceVariant = Color(0xFF2A2C31), // Navigation bar background (ThemePrefWidget)
        onSurfaceVariant = Color(0xFFD2CEC4),
        surfaceTint = Color(0xFFFFC83D),
        inverseSurface = Color(0xFFFFF8E8),
        inverseOnSurface = Color(0xFF202124),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        outline = Color(0xFF9A958A),
        outlineVariant = Color(0xFF484640),
        surfaceContainerLowest = Color(0xFF18191C),
        surfaceContainerLow = Color(0xFF24262A),
        surfaceContainer = Color(0xFF2A2C31), // Navigation bar background
        surfaceContainerHigh = Color(0xFF31343A),
        surfaceContainerHighest = Color(0xFF393C43),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFF8A5200),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFC83D),
        onPrimaryContainer = Color(0xFF202124),
        inversePrimary = Color(0xFFFFC83D),
        secondary = Color(0xFF24283C), // Unread badge
        onSecondary = Color(0xFFFFF8E8), // Unread badge text
        secondaryContainer = Color(0xFFFFE08A), // Navigation bar selector pill & progress indicator (remaining)
        onSecondaryContainer = Color(0xFF202124), // Navigation bar selector icon
        tertiary = Color(0xFF006E1B), // Downloaded badge
        onTertiary = Color(0xFFFFFFFF), // Downloaded badge text
        tertiaryContainer = Color(0xFF95F990),
        onTertiaryContainer = Color(0xFF002203),
        background = Color(0xFFFFFDF8),
        onBackground = Color(0xFF202124),
        surface = Color(0xFFFFFDF8),
        onSurface = Color(0xFF202124),
        surfaceVariant = Color(0xFFF5EFE0), // Navigation bar background (ThemePrefWidget)
        onSurfaceVariant = Color(0xFF4E4A40),
        surfaceTint = Color(0xFF8A5200),
        inverseSurface = Color(0xFF24283C),
        inverseOnSurface = Color(0xFFFFF8E8),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        outline = Color(0xFF7E786B),
        outlineVariant = Color(0xFFD5CEBE),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFF8E8),
        surfaceContainer = Color(0xFFF5EFE0), // Navigation bar background
        surfaceContainerHigh = Color(0xFFEFE7D4),
        surfaceContainerHighest = Color(0xFFE8DFCA),
    )
}
