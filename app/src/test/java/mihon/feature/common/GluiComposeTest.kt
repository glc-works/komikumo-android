package mihon.feature.common

import android.app.Application
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import id.glcworks.glui.compose.GluiActionButton
import id.glcworks.glui.compose.GluiActivityPill
import id.glcworks.glui.compose.GluiButton
import id.glcworks.glui.compose.GluiButtonSize
import id.glcworks.glui.compose.GluiButtonVariant
import id.glcworks.glui.compose.GluiHapticKind
import id.glcworks.glui.compose.GluiHapticsPolicy
import id.glcworks.glui.compose.GluiIconToggleButton
import id.glcworks.glui.compose.GluiMotion
import id.glcworks.glui.compose.GluiReducedMotionPolicy
import id.glcworks.glui.compose.GluiShimmerBox
import id.glcworks.glui.compose.GluiTokens
import id.glcworks.glui.compose.rememberAnimatedGluiColorScheme
import id.glcworks.glui.compose.rememberGluiShimmerBrush
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Explore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GluiComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun gluiTokensMotionAndHapticsPoliciesFollowCrossPlatformContracts() {
        assertEquals(110, GluiTokens.Motion.FAST_MS)
        assertEquals(160, GluiTokens.Motion.NORMAL_MS)
        assertEquals(240, GluiTokens.Motion.SLOW_MS)
        assertEquals(0.98f, GluiTokens.Motion.TACTILE_PRESSED_SCALE, 0.0001f)

        assertTrue(GluiReducedMotionPolicy.isReducedMotion(0f))
        assertFalse(GluiReducedMotionPolicy.isReducedMotion(1f))

        val press = PressInteraction.Press(Offset.Zero)
        assertNotNull(GluiMotion.elevationSpec(to = press, reducedMotion = false))
        assertNotNull(GluiMotion.elevationSpec(from = press, reducedMotion = false))
        assertNull(GluiMotion.elevationSpec(to = press, reducedMotion = true))

        assertEquals(
            HapticFeedbackConstants.CONFIRM,
            GluiHapticsPolicy.feedbackConstant(GluiHapticKind.SUCCESS, Build.VERSION_CODES.R),
        )
        assertEquals(
            HapticFeedbackConstants.CONTEXT_CLICK,
            GluiHapticsPolicy.feedbackConstant(GluiHapticKind.SUCCESS, Build.VERSION_CODES.Q),
        )
        assertEquals(
            HapticFeedbackConstants.REJECT,
            GluiHapticsPolicy.feedbackConstant(GluiHapticKind.DESTRUCTIVE, Build.VERSION_CODES.R),
        )
        assertEquals(
            HapticFeedbackConstants.LONG_PRESS,
            GluiHapticsPolicy.feedbackConstant(GluiHapticKind.DESTRUCTIVE, Build.VERSION_CODES.Q),
        )
    }

    @Test
    fun gluiButtonSupportsClickLongClickAndDoubleSubmitLoadingGuard() {
        var primaryClicks = 0
        var longClicks = 0
        var loadingClicks = 0

        composeRule.setContent {
            MaterialTheme {
                Column {
                    GluiButton(
                        onClick = { primaryClicks++ },
                        onLongClick = { longClicks++ },
                        variant = GluiButtonVariant.Primary,
                        size = GluiButtonSize.Md,
                    ) {
                        Text("Save changes")
                    }
                    GluiButton(
                        onClick = { loadingClicks++ },
                        variant = GluiButtonVariant.Danger,
                        size = GluiButtonSize.Sm,
                        loading = true,
                    ) {
                        Text("Deleting")
                    }
                    GluiButton(
                        onClick = {},
                        variant = GluiButtonVariant.Secondary,
                        size = GluiButtonSize.Lg,
                    ) {
                        Text("Cancel")
                    }
                }
            }
        }

        composeRule.onNodeWithText("Save changes").performClick()
        composeRule.onNodeWithText("Save changes").performTouchInput { longClick() }
        composeRule.onNodeWithText("Deleting").performClick()

        assertEquals(1, primaryClicks)
        assertEquals(1, longClicks)
        assertEquals(0, loadingClicks)
    }

    @Test
    fun gluiActionToggleShimmerActivityPillAndAnimatedSchemeComposeCleanly() {
        var actionClicks = 0
        var toggledState = false
        var reducedBrushIsSolid = false

        composeRule.setContent {
            val scheme = rememberAnimatedGluiColorScheme(
                target = darkColorScheme(primary = GluiTokens.KomikumoFlavor.Gold),
                reducedMotion = true,
            )
            val animatedLight = rememberAnimatedGluiColorScheme(
                target = lightColorScheme(primary = GluiTokens.KomikumoFlavor.Ink),
                reducedMotion = false,
            )
            MaterialTheme(colorScheme = scheme) {
                val brush = rememberGluiShimmerBrush(reducedMotion = true)
                reducedBrushIsSolid = brush is SolidColor
                Column {
                    GluiActionButton(
                        title = "Explore",
                        icon = MaterialSymbols.Rounded.Explore,
                        onClick = { actionClicks++ },
                    )
                    GluiIconToggleButton(
                        checked = toggledState,
                        onCheckedChange = { toggledState = it },
                        imageVector = MaterialSymbols.Rounded.Explore,
                        title = "Auto-sync",
                    )
                    GluiShimmerBox(
                        modifier = Modifier.size(64.dp),
                        brush = brush,
                    )
                    GluiActivityPill(
                        visible = true,
                        message = "Syncing library (${animatedLight.primary.alpha})",
                        revealDelayMs = 0L,
                    )
                }
            }
        }

        composeRule.onNodeWithText("Explore").performClick()
        composeRule.onNodeWithText("Auto-sync").performClick()
        composeRule.onNodeWithText("Syncing library (1.0)").assertIsDisplayed()

        assertEquals(1, actionClicks)
        assertTrue(toggledState)
        assertTrue(reducedBrushIsSolid)
    }
}
