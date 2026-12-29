package id.glcworks.glui.compose

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Semantic variants aligned 1:1 with `@glc-works/glui` Web `Button` plus Material 3 `Tonal`. */
enum class GluiButtonVariant {
    Primary,
    Secondary,
    Tonal,
    Ghost,
    Danger,
    Link,
}

/** Control sizes aligned with `@glc-works/glui` Web `Button` (`sm` / `md` / `lg` / `icon`). */
enum class GluiButtonSize {
    Sm,
    Md,
    Lg,
    Icon,
}

@Immutable
data class GluiButtonColors(
    val containerColor: Color,
    val contentColor: Color,
    val disabledContainerColor: Color,
    val disabledContentColor: Color,
    val borderColor: Color? = null,
)

object GluiButtonDefaults {
    private const val DISABLED_CONTAINER_ALPHA = 0.12f
    private const val DISABLED_CONTENT_ALPHA = 0.38f

    @Composable
    fun colors(variant: GluiButtonVariant): GluiButtonColors {
        val scheme = MaterialTheme.colorScheme
        val disabledContainer = scheme.onSurface.copy(alpha = DISABLED_CONTAINER_ALPHA)
        val disabledContent = scheme.onSurface.copy(alpha = DISABLED_CONTENT_ALPHA)
        return when (variant) {
            GluiButtonVariant.Primary -> GluiButtonColors(
                containerColor = scheme.primary,
                contentColor = scheme.onPrimary,
                disabledContainerColor = disabledContainer,
                disabledContentColor = disabledContent,
            )
            GluiButtonVariant.Secondary -> GluiButtonColors(
                containerColor = scheme.surface,
                contentColor = scheme.onSurface,
                disabledContainerColor = Color.Transparent,
                disabledContentColor = disabledContent,
                borderColor = scheme.outlineVariant,
            )
            GluiButtonVariant.Tonal -> GluiButtonColors(
                containerColor = scheme.secondaryContainer,
                contentColor = scheme.onSecondaryContainer,
                disabledContainerColor = disabledContainer,
                disabledContentColor = disabledContent,
            )
            GluiButtonVariant.Ghost -> GluiButtonColors(
                containerColor = Color.Transparent,
                contentColor = scheme.onSurfaceVariant,
                disabledContainerColor = Color.Transparent,
                disabledContentColor = disabledContent,
            )
            GluiButtonVariant.Danger -> GluiButtonColors(
                containerColor = scheme.error,
                contentColor = scheme.onError,
                disabledContainerColor = disabledContainer,
                disabledContentColor = disabledContent,
            )
            GluiButtonVariant.Link -> GluiButtonColors(
                containerColor = Color.Transparent,
                contentColor = scheme.primary,
                disabledContainerColor = Color.Transparent,
                disabledContentColor = disabledContent,
            )
        }
    }

    fun minHeight(size: GluiButtonSize): Dp = when (size) {
        GluiButtonSize.Sm -> GluiTokens.Spacing.ControlHeightSm
        GluiButtonSize.Md -> GluiTokens.Spacing.ControlHeightMd
        GluiButtonSize.Lg -> GluiTokens.Spacing.ControlHeightLg
        GluiButtonSize.Icon -> GluiTokens.Spacing.ControlHeightMd
    }

    fun contentPadding(size: GluiButtonSize, variant: GluiButtonVariant): PaddingValues {
        if (variant == GluiButtonVariant.Link) return PaddingValues(horizontal = 4.dp, vertical = 4.dp)
        return when (size) {
            GluiButtonSize.Sm -> PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            GluiButtonSize.Md -> PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            GluiButtonSize.Lg -> PaddingValues(horizontal = 20.dp, vertical = 12.dp)
            GluiButtonSize.Icon -> PaddingValues(0.dp)
        }
    }

    fun defaultHapticKind(variant: GluiButtonVariant): GluiHapticKind = when (variant) {
        GluiButtonVariant.Danger -> GluiHapticKind.DESTRUCTIVE
        else -> GluiHapticKind.ACTION_CONFIRM
    }
}

/**
 * Tactile, double-submit-safe Compose Button combining `@glc-works/glui` Web semantics
 * (`variant`, `size`, `loading`, `.glui-tactile` press scale) with mobile-first `onLongClick`,
 * interaction-driven elevation animation, reduced-motion compliance, and semantic haptics.
 */
@Composable
fun GluiButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: GluiButtonVariant = GluiButtonVariant.Secondary,
    size: GluiButtonSize = GluiButtonSize.Md,
    enabled: Boolean = true,
    loading: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    hapticKind: GluiHapticKind? = GluiButtonDefaults.defaultHapticKind(variant),
    shape: Shape = GluiTokens.Radii.MdShape,
    colors: GluiButtonColors = GluiButtonDefaults.colors(variant),
    contentPadding: PaddingValues = GluiButtonDefaults.contentPadding(size, variant),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit,
) {
    val isInteractive = enabled && !loading
    val reducedMotion = rememberGluiReducedMotion()
    val haptics = rememberGluiHaptics()

    val interactions = remember { mutableStateListOf<Interaction>() }
    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is HoverInteraction.Enter -> interactions.add(interaction)
                is HoverInteraction.Exit -> interactions.remove(interaction.enter)
                is FocusInteraction.Focus -> interactions.add(interaction)
                is FocusInteraction.Unfocus -> interactions.remove(interaction.focus)
                is PressInteraction.Press -> interactions.add(interaction)
                is PressInteraction.Release -> interactions.remove(interaction.press)
                is PressInteraction.Cancel -> interactions.remove(interaction.press)
                is DragInteraction.Start -> interactions.add(interaction)
                is DragInteraction.Stop -> interactions.remove(interaction.start)
                is DragInteraction.Cancel -> interactions.remove(interaction.start)
            }
        }
    }

    val usesElevation = variant == GluiButtonVariant.Primary ||
        variant == GluiButtonVariant.Danger ||
        variant == GluiButtonVariant.Tonal
    val lastInteraction = interactions.lastOrNull()
    val targetElevation = when {
        !usesElevation || !isInteractive -> 0.dp
        lastInteraction is PressInteraction.Press -> 0.dp
        lastInteraction is HoverInteraction.Enter -> 2.dp
        lastInteraction is FocusInteraction.Focus -> 1.dp
        else -> 1.dp
    }
    val elevationAnim = remember { Animatable(targetElevation, Dp.VectorConverter) }
    LaunchedEffect(targetElevation, reducedMotion) {
        if (elevationAnim.targetValue != targetElevation) {
            val spec = GluiMotion.elevationSpec(
                to = lastInteraction,
                reducedMotion = reducedMotion,
            )
            if (spec != null) {
                elevationAnim.animateTo(targetElevation, spec)
            } else {
                elevationAnim.snapTo(targetElevation)
            }
        }
    }

    val containerColor = if (isInteractive || loading) colors.containerColor else colors.disabledContainerColor
    val contentColor = if (isInteractive || loading) colors.contentColor else colors.disabledContentColor
    val border = colors.borderColor?.let { borderColor ->
        BorderStroke(
            width = 1.dp,
            color = if (isInteractive || loading) borderColor else borderColor.copy(alpha = 0.4f),
        )
    }
    val minHeight = GluiButtonDefaults.minHeight(size)
    val minWidth = if (size == GluiButtonSize.Icon) minHeight else 64.dp

    Surface(
        modifier = modifier
            .gluiTactilePress(
                interactionSource = interactionSource,
                enabled = isInteractive,
                reducedMotion = reducedMotion,
            )
            .clip(shape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(),
                enabled = isInteractive,
                role = Role.Button,
                onClick = {
                    if (hapticKind != null) haptics(hapticKind)
                    onClick()
                },
                onLongClick = onLongClick?.let { longAction ->
                    {
                        haptics(GluiHapticKind.SNAP)
                        longAction()
                    }
                },
            )
            .semantics {
                if (!isInteractive) disabled()
            },
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        shadowElevation = elevationAnim.value,
        border = border,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            val textStyle = when (size) {
                GluiButtonSize.Sm -> MaterialTheme.typography.labelMedium
                GluiButtonSize.Lg -> MaterialTheme.typography.titleSmall
                else -> MaterialTheme.typography.labelLarge
            }
            ProvideTextStyle(value = textStyle) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minWidth = minWidth, minHeight = minHeight)
                        .padding(contentPadding),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = contentColor,
                        )
                        if (size != GluiButtonSize.Icon) {
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                    }
                    if (!(loading && size == GluiButtonSize.Icon)) {
                        content()
                    }
                }
            }
        }
    }
}

/**
 * Stacked icon + label action button suited for mobile detail bars and quick-action strips.
 */
@Composable
fun GluiActionButton(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
) {
    GluiButton(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        variant = GluiButtonVariant.Ghost,
        size = GluiButtonSize.Sm,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(GluiTokens.Spacing.X1),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = title,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Touch-friendly 48dp toggle button with tactile press feedback and `CHIP_TOGGLE` haptics.
 */
@Composable
fun GluiIconToggleButton(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    imageVector: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val haptics = rememberGluiHaptics()
    FilledIconToggleButton(
        checked = checked,
        onCheckedChange = { next ->
            haptics(GluiHapticKind.CHIP_TOGGLE)
            onCheckedChange(next)
        },
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .height(GluiTokens.Spacing.TouchTarget)
            .gluiTactilePress(
                interactionSource = interactionSource,
                enabled = enabled,
            ),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(GluiTokens.Spacing.X2),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = GluiTokens.Spacing.X2),
        ) {
            Icon(
                imageVector = imageVector,
                contentDescription = null,
            )
            Text(
                text = title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
