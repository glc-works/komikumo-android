package eu.kanade.presentation.more.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.RocketLaunch
import soup.compose.material.motion.animation.materialSharedAxisX
import soup.compose.material.motion.animation.rememberSlideDistance
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.InfoScreen
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
    onRestoreBackup: () -> Unit,
) {
    val context = LocalContext.current
    val slideDistance = rememberSlideDistance()

    // FORK -->
    // Casual-first 2-step onboarding: storage is auto-provisioned silently in the background,
    // while custom SAF folder, WebDAV/S3, and optional permissions stay folded under Advanced setup.
    var currentStep by rememberSaveable { mutableIntStateOf(0) }
    val steps = remember {
        listOf(
            ThemeStep(),
            GuidesStep(onRestoreBackup = onRestoreBackup),
        )
    }
    val stepTitleResIds = remember {
        listOf(
            ForkR.string.onboarding_step_theme,
            ForkR.string.onboarding_step_get_started,
        )
    }
    val isLastStep = currentStep == steps.lastIndex

    val ensureAutomaticStorage: () -> Unit = {
        OnboardingStorageHelper.provisionDefaultAppStorage(
            context = context,
            storagePref = context.appGraph.storagePreferences.baseStorageDirectory,
            force = false,
        )
    }
    // <-- FORK

    BackHandler(enabled = currentStep != 0) {
        currentStep--
    }

    InfoScreen(
        icon = MaterialSymbols.Rounded.RocketLaunch,
        headingText = stringResource(MR.strings.onboarding_heading),
        subtitleText = stringResource(MR.strings.onboarding_description),
        acceptText = stringResource(
            if (isLastStep) {
                MR.strings.onboarding_action_finish
            } else {
                MR.strings.onboarding_action_next
            },
        ),
        canAccept = steps[currentStep].isComplete,
        onAcceptClick = {
            steps[currentStep].onBeforeNext(context)
            ensureAutomaticStorage()
            if (isLastStep) {
                onComplete()
            } else {
                currentStep++
            }
        },
        rejectText = if (currentStep == 0) {
            androidStringResource(ForkR.string.onboarding_action_quick_start)
        } else {
            androidStringResource(ForkR.string.onboarding_action_back)
        },
        onRejectClick = if (currentStep == 0) {
            {
                ensureAutomaticStorage()
                onComplete()
            }
        } else {
            { currentStep-- }
        },
    ) {
        // FORK -->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = MaterialTheme.padding.small),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = androidStringResource(
                    ForkR.string.onboarding_step_progress,
                    currentStep + 1,
                    steps.size,
                    androidStringResource(stepTitleResIds[currentStep]),
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            LinearProgressIndicator(
                progress = { (currentStep + 1).toFloat() / steps.size.toFloat() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // <-- FORK

        Box(
            modifier = Modifier
                .padding(vertical = MaterialTheme.padding.small)
                .clip(MaterialTheme.shapes.small)
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AnimatedContent(
                targetState = currentStep,
                transitionSpec = {
                    materialSharedAxisX(
                        forward = targetState > initialState,
                        slideDistance = slideDistance,
                    )
                },
                label = "stepContent",
            ) {
                steps[it].Content()
            }
        }
    }
}
