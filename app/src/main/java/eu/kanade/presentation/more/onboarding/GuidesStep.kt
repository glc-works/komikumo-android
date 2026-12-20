package eu.kanade.presentation.more.onboarding

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.util.system.toast
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.RestoreBackupRoute
import mihon.feature.sync.GlcSyncAuthLauncher
import mihon.feature.sync.MoreSyncCardFormatter
import mihon.feature.sync.SettingsSyncScreen
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.roundedfilled.CheckCircle
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

internal class GuidesStep(
    private val onRestoreBackup: () -> Unit,
) : OnboardingStep {

    override val isComplete: Boolean = true

    @Composable
    override fun Content() {
        val handler = LocalUriHandler.current
        // FORK -->
        val context = LocalContext.current
        val navigator = LocalNavigator.current
        val haptics = mihon.feature.common.rememberMihonHaptics()
        val coordinator = remember(context) { context.appGraph.syncCoordinator }
        val syncStatus by coordinator.status.collectAsState()

        val chooseMihonBackup = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) {
                context.toast(MR.strings.file_null_uri_error)
                return@rememberLauncherForActivityResult
            }
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (e: SecurityException) {
                logcat(LogPriority.ERROR, e)
            }
            context.appGraph.basePreferences.shownOnboardingFlow.set(true)
            navigator.pop()
            navigator.push(RestoreBackupRoute(uri.toString()))
        }
        // <-- FORK

        Column(
            modifier = Modifier.padding(mihon.feature.common.MsyncDesignTokens.ScreenHorizontalPadding),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            // FORK -->
            mihon.feature.common.MsyncCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(mihon.feature.common.MsyncDesignTokens.CardContentPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = androidStringResource(ForkR.string.onboarding_account_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = androidStringResource(ForkR.string.onboarding_account_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (syncStatus.isConnected) {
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
                                    text = androidStringResource(
                                        ForkR.string.onboarding_account_connected_badge,
                                        MoreSyncCardFormatter.accountDisplayTitle(syncStatus),
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    } else {
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                haptics(mihon.feature.common.MihonHapticKind.ACTION_CONFIRM)
                                GlcSyncAuthLauncher.startSignUp(context, coordinator)
                            },
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Person,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(androidStringResource(ForkR.string.glc_free_signup_cta))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    haptics(mihon.feature.common.MihonHapticKind.ACTION_CONFIRM)
                                    GlcSyncAuthLauncher.startSignIn(context, coordinator)
                                },
                            ) {
                                Text(androidStringResource(ForkR.string.onboarding_account_sign_in_short))
                            }
                            TextButton(
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    context.appGraph.basePreferences.shownOnboardingFlow.set(true)
                                    navigator.pop()
                                    navigator.push(SettingsSyncScreen)
                                },
                            ) {
                                Text(androidStringResource(ForkR.string.onboarding_account_other_sync))
                            }
                        }
                        Text(
                            text = androidStringResource(ForkR.string.glc_ecosystem_benefit_caption),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            mihon.feature.common.MsyncCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(mihon.feature.common.MsyncDesignTokens.CardContentPadding),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = androidStringResource(ForkR.string.onboarding_sources_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = androidStringResource(ForkR.string.onboarding_sources_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            haptics(mihon.feature.common.MihonHapticKind.ACTION_CONFIRM)
                            context.appGraph.basePreferences.shownOnboardingFlow.set(true)
                            navigator.pop()
                            navigator.push(mihon.core.navigation.ExtensionStoresRoute)
                        },
                    ) {
                        Text(androidStringResource(ForkR.string.onboarding_sources_action))
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 2.dp),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            Text(
                text = androidStringResource(ForkR.string.sync_migrate_mihon_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        runCatching { chooseMihonBackup.launch(arrayOf("*/*")) }
                            .onFailure { onRestoreBackup() }
                    },
                ) {
                    Text(androidStringResource(ForkR.string.sync_migrate_mihon_title))
                }
                TextButton(
                    onClick = { handler.openUri(GETTING_STARTED_URL) },
                ) {
                    Text(stringResource(MR.strings.getting_started_guide))
                }
            }
            // <-- FORK
        }
    }
}

// FORK -->
const val GETTING_STARTED_URL = "https://msync.glcode.id/docs#guide"
// <-- FORK

@PreviewLightDark
@Composable
private fun GuidesStepPreview() {
    TachiyomiPreviewTheme {
        GuidesStep(
            onRestoreBackup = {},
        ).Content()
    }
}
