package mihon.feature.common

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Single source of truth for MSync Material 3 design tokens.
 *
 * Enforces a clean 4-step corner-radius scale (8 / 12 / 16 / 20 dp + Pill) and a flat tonal
 * surface language ([MaterialTheme.colorScheme.surfaceContainerLow] with 1dp tonal elevation)
 * so cards, hero panels, and thumbnails stay visually unified in both light and dark themes.
 */
object MsyncDesignTokens {
    // 4-step corner radius scale (dp)
    val RadiusThumb: Dp = 8.dp
    val RadiusSubCard: Dp = 12.dp
    val RadiusCard: Dp = 16.dp
    val RadiusHeroCard: Dp = 20.dp

    val ThumbShape: Shape = RoundedCornerShape(RadiusThumb)
    val SubCardShape: Shape = RoundedCornerShape(RadiusSubCard)
    val CardShape: Shape = RoundedCornerShape(RadiusCard)
    val HeroCardShape: Shape = RoundedCornerShape(RadiusHeroCard)
    val PillShape: Shape = CircleShape

    // Spacing & elevation rhythm
    val ScreenHorizontalPadding: Dp = 16.dp
    val CardContentPadding: Dp = 14.dp
    val CardSpacing: Dp = 12.dp
    val CardTonalElevation: Dp = 1.dp

    // Pure numeric contract for automated token verification
    val radiusScaleDp: List<Int> = listOf(8, 12, 16, 20)
}

@Composable
fun MsyncCard(
    modifier: Modifier = Modifier,
    shape: Shape = MsyncDesignTokens.CardShape,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    tonalElevation: Dp = MsyncDesignTokens.CardTonalElevation,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        tonalElevation = tonalElevation,
        content = content,
    )
}

@Composable
fun MsyncHeroCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    tonalElevation: Dp = MsyncDesignTokens.CardTonalElevation,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = MsyncDesignTokens.HeroCardShape,
        color = containerColor,
        tonalElevation = tonalElevation,
        content = content,
    )
}
