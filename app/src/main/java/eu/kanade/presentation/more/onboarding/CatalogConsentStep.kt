package eu.kanade.presentation.more.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import tachiyomi.core.common.Constants
import tachiyomi.presentation.core.components.material.padding
import mihon.i18n.fork.R as ForkR

/** Asks whether library titles may be sent for Smart Library Normalization. The screen's two buttons are the answer. */
internal class CatalogConsentStep : OnboardingStep {

    override val isComplete: Boolean = true

    @Composable
    override fun Content() {
        val uriHandler = LocalUriHandler.current

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Text(
                text = stringResource(ForkR.string.onboarding_normalize_title),
                style = MaterialTheme.typography.titleMedium,
            )
            listOf(
                ForkR.string.onboarding_normalize_why,
                ForkR.string.onboarding_normalize_what,
                ForkR.string.onboarding_normalize_stored,
                ForkR.string.onboarding_normalize_freedom,
            ).forEach { paragraph ->
                Text(
                    text = stringResource(paragraph),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { uriHandler.openUri(Constants.URL_PRIVACY) }) {
                Text(text = stringResource(ForkR.string.onboarding_normalize_privacy))
            }
        }
    }
}
