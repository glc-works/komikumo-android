package id.glcworks.glui.compose

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Semantic haptic feedback categories shared across glUI Compose interactive controls.
 */
enum class GluiHapticKind {
    CHIP_TOGGLE,
    ACTION_CONFIRM,
    SUCCESS,
    DESTRUCTIVE,
    SNAP,
}

object GluiHapticsPolicy {
    fun feedbackConstant(kind: GluiHapticKind, sdkInt: Int): Int {
        return when (kind) {
            GluiHapticKind.CHIP_TOGGLE,
            GluiHapticKind.SNAP,
            -> HapticFeedbackConstants.CLOCK_TICK
            GluiHapticKind.ACTION_CONFIRM -> HapticFeedbackConstants.CONTEXT_CLICK
            GluiHapticKind.SUCCESS -> {
                if (sdkInt >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.CONTEXT_CLICK
                }
            }
            GluiHapticKind.DESTRUCTIVE -> {
                if (sdkInt >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.REJECT
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
            }
        }
    }
}

@Composable
fun rememberGluiHaptics(): (GluiHapticKind) -> Unit {
    val view = LocalView.current
    return remember(view) {
        { kind ->
            val constant = GluiHapticsPolicy.feedbackConstant(kind, Build.VERSION.SDK_INT)
            view.performHapticFeedback(constant)
        }
    }
}
