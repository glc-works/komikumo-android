package id.glcworks.glui.compose

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Diagonal shimmer brush that automatically collapses to a static [SolidColor] when
 * system reduced motion is enabled.
 */
@Composable
fun rememberGluiShimmerBrush(
    reducedMotion: Boolean = rememberGluiReducedMotion(),
): Brush {
    val baseColor = MaterialTheme.colorScheme.surfaceContainerHighest
    if (reducedMotion) {
        return SolidColor(baseColor)
    }
    val highlightColor = MaterialTheme.colorScheme.surfaceContainerLow
    val transition = rememberInfiniteTransition(label = "glui_shimmer")
    val translate by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = GluiTokens.Motion.SHIMMER_DURATION_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "glui_shimmer_translate",
    )
    return Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(x = translate, y = translate * 0.4f),
        end = Offset(x = translate + 320f, y = (translate + 320f) * 0.4f),
    )
}

@Composable
fun GluiShimmerBox(
    modifier: Modifier = Modifier,
    shape: Shape = GluiTokens.Radii.MdShape,
    brush: Brush = rememberGluiShimmerBrush(),
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(brush),
    )
}

/**
 * Anti-flicker floating status pill for background operations.
 * Delays appearance by [revealDelayMs] so fast operations complete without flashing UI,
 * and falls back to opacity-only transitions under reduced motion.
 */
@Composable
fun GluiActivityPill(
    visible: Boolean,
    message: String?,
    modifier: Modifier = Modifier,
    revealDelayMs: Long = GluiTokens.Motion.ACTIVITY_PILL_REVEAL_DELAY_MS,
) {
    var delayedVisible by remember { mutableStateOf(false) }
    LaunchedEffect(visible, revealDelayMs) {
        if (visible) {
            if (revealDelayMs > 0L) {
                delay(revealDelayMs)
            }
            delayedVisible = true
        } else {
            delayedVisible = false
        }
    }

    val reducedMotion = rememberGluiReducedMotion()
    val show = delayedVisible && !message.isNullOrBlank()
    val enter = if (reducedMotion) {
        fadeIn(GluiMotion.normalTween(reducedMotion = true))
    } else {
        slideInVertically(
            animationSpec = GluiMotion.normalTween(),
            initialOffsetY = { it },
        ) + fadeIn(GluiMotion.normalTween())
    }
    val exit = if (reducedMotion) {
        fadeOut(GluiMotion.normalTween(reducedMotion = true))
    } else {
        slideOutVertically(
            animationSpec = GluiMotion.normalTween(),
            targetOffsetY = { it },
        ) + fadeOut(GluiMotion.normalTween())
    }

    AnimatedVisibility(
        visible = show,
        enter = enter,
        exit = exit,
        modifier = modifier,
    ) {
        if (!message.isNullOrBlank()) {
            Surface(
                shape = GluiTokens.Radii.PillShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                tonalElevation = 4.dp,
                shadowElevation = 3.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Adaptive overlay surface: renders a [ModalBottomSheet] on compact screens (phones)
 * and a centered animated [Dialog] on expanded screens (tablets & unfolded foldables).
 */
@Composable
fun GluiAdaptiveSheet(
    isExpandedScreen: Boolean,
    enableImplicitDismiss: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val reducedMotion = rememberGluiReducedMotion()
    val sheetSpec = GluiMotion.normalTween<Float>(reducedMotion = reducedMotion)

    if (isExpandedScreen) {
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val alpha = remember { Animatable(0f) }
            val dismissWithAnimation: () -> Unit = {
                if (alpha.targetValue > 0f) {
                    scope.launch {
                        alpha.animateTo(0f, sheetSpec)
                        onDismissRequest()
                    }
                }
            }
            Box(
                modifier = Modifier
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        enabled = enableImplicitDismiss,
                        onClick = dismissWithAnimation,
                    )
                    .fillMaxSize()
                    .alpha(alpha.value),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    modifier = Modifier
                        .widthIn(max = 460.dp)
                        .clickable(
                            interactionSource = null,
                            indication = null,
                            onClick = {},
                        )
                        .safeDrawingPadding()
                        .padding(vertical = 16.dp)
                        .then(modifier),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    content = {
                        BackHandler(
                            enabled = enableImplicitDismiss &&
                                remember { derivedStateOf { alpha.targetValue > 0f } }.value,
                            onBack = dismissWithAnimation,
                        )
                        content()
                    },
                )

                LaunchedEffect(Unit) {
                    alpha.animateTo(1f, sheetSpec)
                }
            }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            sheetMaxWidth = 460.dp,
            sheetGesturesEnabled = enableImplicitDismiss,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            dragHandle = null,
            properties = ModalBottomSheetProperties(
                shouldDismissOnBackPress = enableImplicitDismiss,
                shouldDismissOnClickOutside = enableImplicitDismiss,
            ),
        ) {
            Box(modifier = modifier) {
                content()
            }
        }
    }
}
