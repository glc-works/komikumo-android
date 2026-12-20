package eu.kanade.presentation.more.onboarding

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.screen.SettingsDataScreen
import eu.kanade.tachiyomi.util.system.launchOrToast
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.CheckCircle
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Button
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

internal class StorageStep : OnboardingStep {

    // FORK -->
    // Choosing a custom SAF folder is optional: tapping Next automatically provisions the
    // zero-permission app storage folder when no custom folder has been picked yet.
    override val isComplete: Boolean = true

    override fun onBeforeNext(context: Context) {
        val storagePref = context.appGraph.storagePreferences.baseStorageDirectory
        OnboardingStorageHelper.provisionDefaultAppStorage(
            context = context,
            storagePref = storagePref,
            force = false,
        )
    }
    // <-- FORK

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val handler = LocalUriHandler.current

        val storagePref = remember { context.appGraph.storagePreferences.baseStorageDirectory }
        val storageDir by storagePref.collectAsState()
        val isCustomOrAutoSet = storageDir != storagePref.defaultValue()
        val isAutoFolder = remember(storageDir) {
            OnboardingStorageHelper.isUsingDefaultAppStorage(context, storageDir)
        }
        val locationLabel = SettingsDataScreen.storageLocationText(storagePref)
        val pickStorageLocation = SettingsDataScreen.storageLocationPicker(storagePref)

        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            // FORK -->
            Text(
                text = androidStringResource(ForkR.string.onboarding_storage_optional_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )

            Text(
                text = androidStringResource(ForkR.string.onboarding_storage_optional_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (isCustomOrAutoSet) {
                Surface(
                    shape = mihon.feature.common.MsyncDesignTokens.SubCardShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.RoundedFilled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (isAutoFolder) {
                                androidStringResource(ForkR.string.onboarding_storage_auto_ready)
                            } else {
                                androidStringResource(
                                    ForkR.string.onboarding_storage_custom_ready,
                                    locationLabel,
                                )
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }

            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    OnboardingStorageHelper.provisionDefaultAppStorage(
                        context = context,
                        storagePref = storagePref,
                        force = true,
                    )
                },
            ) {
                Text(androidStringResource(ForkR.string.onboarding_storage_auto_action))
            }

            FilledTonalButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { pickStorageLocation.launchOrToast(context, null) },
            ) {
                Text(androidStringResource(ForkR.string.onboarding_storage_custom_action))
            }

            Text(
                text = androidStringResource(ForkR.string.onboarding_storage_auto_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            TextButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { handler.openUri(SettingsDataScreen.HELP_URL) },
            ) {
                Text(stringResource(MR.strings.onboarding_storage_help_action))
            }
            // <-- FORK
        }
    }
}
