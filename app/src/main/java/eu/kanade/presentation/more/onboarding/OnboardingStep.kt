package eu.kanade.presentation.more.onboarding

import android.content.Context
import androidx.compose.runtime.Composable

internal interface OnboardingStep {

    val isComplete: Boolean

    fun onBeforeNext(context: Context) {}

    @Composable
    fun Content()
}
