package mihon.feature.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import id.glcworks.glui.compose.GluiHapticKind
import id.glcworks.glui.compose.GluiHapticsPolicy
import id.glcworks.glui.compose.rememberGluiHaptics

enum class MihonHapticKind {
    CHIP_TOGGLE,
    ACTION_CONFIRM,
    SUCCESS,
    DESTRUCTIVE,
    SNAP,
}

private fun MihonHapticKind.toGlui(): GluiHapticKind = when (this) {
    MihonHapticKind.CHIP_TOGGLE -> GluiHapticKind.CHIP_TOGGLE
    MihonHapticKind.ACTION_CONFIRM -> GluiHapticKind.ACTION_CONFIRM
    MihonHapticKind.SUCCESS -> GluiHapticKind.SUCCESS
    MihonHapticKind.DESTRUCTIVE -> GluiHapticKind.DESTRUCTIVE
    MihonHapticKind.SNAP -> GluiHapticKind.SNAP
}

object MihonHapticsPolicy {
    fun feedbackConstant(kind: MihonHapticKind, sdkInt: Int): Int {
        return GluiHapticsPolicy.feedbackConstant(kind.toGlui(), sdkInt)
    }
}

@Composable
fun rememberMihonHaptics(): (MihonHapticKind) -> Unit {
    val gluiHaptics = rememberGluiHaptics()
    return remember(gluiHaptics) {
        { kind -> gluiHaptics(kind.toGlui()) }
    }
}
