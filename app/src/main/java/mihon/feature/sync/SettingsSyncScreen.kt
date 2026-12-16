package mihon.feature.sync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.RestoreBackupRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowRight
import mihon.icons.materialsymbols.rounded.CloudOff
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Edit
import mihon.icons.materialsymbols.rounded.KeyboardArrowDown
import mihon.icons.materialsymbols.rounded.KeyboardArrowUp
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.Security
import mihon.icons.materialsymbols.rounded.Settings
import mihon.icons.materialsymbols.rounded.Storage
import mihon.icons.materialsymbols.rounded.Sync
import mihon.icons.materialsymbols.roundedfilled.CheckCircle
import mihon.icons.materialsymbols.roundedfilled.Warning
import mihon.sync.config.SyncPreferences
import mihon.sync.model.SyncBackendType
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.util.collectAsState
import java.text.DateFormat
import java.util.Date
import mihon.i18n.fork.R as ForkR

@Serializable
data object SettingsSyncScreen : NavKey {

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.current
        val scope = rememberCoroutineScope()
        val coordinator = remember { context.appGraph.syncCoordinator }
        val preferences = remember { context.appGraph.syncPreferences }

        val status by coordinator.status.collectAsState()
        val autoSync by preferences.autoSyncEnabled.collectAsState()
        val autoSyncTrackers by preferences.autoSyncTrackersAfterCloudSync.collectAsState()
        val deviceName by preferences.deviceName.collectAsState()
        val remotePrefix by preferences.remotePrefix.collectAsState()
        val huaweiTipDismissed by preferences.huaweiBgTipDismissed.collectAsState()

        var showWebDavDialog by remember { mutableStateOf(false) }
        var showS3Dialog by remember { mutableStateOf(false) }
        var showDeviceNameDialog by remember { mutableStateOf(false) }
        var showReseedDialog by remember { mutableStateOf(false) }
        var automationExpanded by remember { mutableStateOf(false) }
        var advancedExpanded by remember { mutableStateOf(false) }

        val chooseMihonBackup = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            navigator.push(RestoreBackupRoute(uri.toString()))
        }

        fun startGlcSignIn() {
            GlcSyncAuthLauncher.startSignIn(context, coordinator)
        }

        val topBarState = rememberTopAppBarState()

        Scaffold(
            topBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(topBarState),
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(ForkR.string.pref_category_sync),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "hero_status") {
                    val hasError = status.requiresReauth || status.lastError != null
                    val iconContainerColor = when {
                        hasError -> MaterialTheme.colorScheme.errorContainer
                        status.isConnected -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                    val iconTint = when {
                        hasError -> MaterialTheme.colorScheme.onErrorContainer
                        status.isConnected -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    val badgeLabel = when {
                        status.isSyncing -> stringResource(ForkR.string.sync_badge_syncing)
                        status.requiresReauth && status.isConnected -> stringResource(ForkR.string.sync_badge_reauth)
                        status.isConnected -> stringResource(ForkR.string.sync_badge_connected)
                        else -> stringResource(ForkR.string.sync_badge_offline)
                    }
                    val badgeBg = when {
                        hasError -> MaterialTheme.colorScheme.errorContainer
                        status.isConnected -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                    val badgeFg = when {
                        hasError -> MaterialTheme.colorScheme.onErrorContainer
                        status.isConnected -> MaterialTheme.colorScheme.onSecondaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }

                    mihon.feature.common.MsyncHeroCard(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(iconContainerColor),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (status.isSyncing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            strokeWidth = 2.5.dp,
                                            color = iconTint,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = when {
                                                hasError -> MaterialSymbols.RoundedFilled.Warning
                                                status.isConnected -> MaterialSymbols.Rounded.Sync
                                                else -> MaterialSymbols.Rounded.CloudOff
                                            },
                                            contentDescription = null,
                                            tint = iconTint,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    val connectionTitle = when {
                                        status.isSyncing -> stringResource(ForkR.string.sync_status_syncing)
                                        status.backend == SyncBackendType.GLC_DRIVE ->
                                            stringResource(ForkR.string.sync_status_connected_glc, status.accountLabel)
                                        status.backend == SyncBackendType.CUSTOM_WEBDAV ->
                                            stringResource(
                                                ForkR.string.sync_status_connected_webdav,
                                                status.accountLabel,
                                            )
                                        status.backend == SyncBackendType.CUSTOM_S3 ->
                                            stringResource(ForkR.string.sync_status_connected_s3, status.accountLabel)
                                        else -> stringResource(ForkR.string.sync_status_not_configured)
                                    }
                                    Text(
                                        text = connectionTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val lastSyncText = if (status.lastSyncAtMs > 0L) {
                                        val formatted = DateFormat
                                            .getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                            .format(Date(status.lastSyncAtMs))
                                        stringResource(ForkR.string.sync_last_synced, formatted)
                                    } else {
                                        stringResource(ForkR.string.sync_never_synced)
                                    }
                                    Text(
                                        text = lastSyncText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                SyncStatusPill(text = badgeLabel, containerColor = badgeBg, contentColor = badgeFg)
                            }

                            if (status.isSyncing && !status.progressMessage.isNullOrBlank()) {
                                Text(
                                    text = status.progressMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }

                            if (status.isConnected) {
                                val profileState by context.appGraph.profileManager.state.collectAsState()
                                val scopeRevision by context.appGraph.syncProfileScopeHolder.revision.collectAsState()
                                val activeScope = remember(
                                    profileState.activeProfile,
                                    scopeRevision,
                                    status.isSyncing,
                                    status.lastSyncAtMs,
                                ) {
                                    context.appGraph.syncProfileScopeHolder.currentScope()
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    SyncStatusPill(
                                        text = "${activeScope.displayName} · ${activeScope.devicesPrefix}/",
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (activeScope.isE2eEnabled) {
                                        SyncStatusPill(
                                            text = stringResource(ForkR.string.profile_e2e_badge),
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                    if (status.pendingOutboxCount > 0) {
                                        SyncStatusPill(
                                            text = stringResource(
                                                ForkR.string.sync_pending_ops,
                                                status.pendingOutboxCount,
                                            ),
                                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                        )
                                    }
                                }
                            }

                            if (!status.isSyncing && status.lastError == null &&
                                !status.lastResultSummary.isNullOrBlank()
                            ) {
                                Text(
                                    text = status.lastResultSummary.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }

                            if (status.requiresReauth && status.isConnected) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_reauth_banner),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                        Button(
                                            enabled = !status.isSyncing,
                                            onClick = {
                                                when (status.backend) {
                                                    SyncBackendType.GLC_DRIVE -> startGlcSignIn()
                                                    SyncBackendType.CUSTOM_WEBDAV -> showWebDavDialog = true
                                                    SyncBackendType.CUSTOM_S3 -> showS3Dialog = true
                                                    SyncBackendType.NONE -> Unit
                                                }
                                            },
                                        ) {
                                            Text(
                                                stringResource(
                                                    if (status.backend == SyncBackendType.GLC_DRIVE) {
                                                        ForkR.string.sync_action_sign_in_again
                                                    } else {
                                                        ForkR.string.sync_action_update_credentials
                                                    },
                                                ),
                                            )
                                        }
                                    }
                                }
                            } else {
                                status.lastError?.let { err ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_error_prefix, err),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(12.dp),
                                        )
                                    }
                                }
                            }

                            if (status.isConnected) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        modifier = Modifier.weight(1f),
                                        enabled = !status.isSyncing,
                                        onClick = {
                                            scope.launch {
                                                val res = coordinator.syncNow()
                                                res.onSuccess { cycle ->
                                                    val msg = if (cycle.pushedOps == 0 && cycle.pulledOps == 0) {
                                                        "Sync complete · already up to date"
                                                    } else {
                                                        "Synced: ↑${cycle.pushedOps}, ↓${cycle.pulledOps}"
                                                    }
                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                }.onFailure { e ->
                                                    val reason = e.message?.takeIf { it.isNotBlank() }
                                                        ?: e::class.simpleName
                                                        ?: "Sync failed"
                                                    Toast.makeText(
                                                        context,
                                                        context.getString(ForkR.string.sync_error_prefix, reason),
                                                        Toast.LENGTH_LONG,
                                                    ).show()
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.Rounded.Sync,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(ForkR.string.sync_action_now))
                                    }
                                    OutlinedButton(
                                        enabled = !status.isSyncing,
                                        onClick = {
                                            scope.launch {
                                                coordinator.disconnect()
                                                Toast.makeText(
                                                    context,
                                                    ForkR.string.sync_disconnected_toast,
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        },
                                    ) {
                                        Text(stringResource(ForkR.string.sync_action_disconnect))
                                    }
                                }
                            }
                        }
                    }
                }

                if (!status.isConnected) {
                    item(key = "providers_card") {
                        val forkAssessment = remember(context) { GlcForkBuildGuard.assess(context) }
                        SyncSectionCard(title = stringResource(ForkR.string.sync_provider_section)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (forkAssessment.needsOwnOidcRegistration) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = stringResource(ForkR.string.sync_fork_guard_title),
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                            Text(
                                                text = stringResource(ForkR.string.sync_fork_guard_body),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                            OutlinedButton(
                                                onClick = {
                                                    GlcSyncAuthLauncher.openAuthUrl(
                                                        context,
                                                        GlcForkBuildGuard.DEVELOPER_PORTAL_URL,
                                                    )
                                                },
                                            ) {
                                                Text(stringResource(ForkR.string.sync_fork_guard_action))
                                            }
                                        }
                                    }
                                }
                                Button(
                                    onClick = ::startGlcSignIn,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Person,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(ForkR.string.sync_glc_login))
                                }
                                FilledTonalButton(
                                    onClick = { GlcSyncAuthLauncher.startSignUp(context, coordinator) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(ForkR.string.glc_free_signup_cta))
                                }
                                Text(
                                    text = stringResource(ForkR.string.glc_ecosystem_benefit_caption),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            SyncActionRow(
                                icon = MaterialSymbols.Rounded.Storage,
                                title = stringResource(ForkR.string.sync_custom_webdav),
                                subtitle = stringResource(ForkR.string.sync_custom_webdav_summary),
                                onClick = { showWebDavDialog = true },
                            )
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                            SyncActionRow(
                                icon = MaterialSymbols.Rounded.Storage,
                                title = stringResource(ForkR.string.sync_custom_s3),
                                subtitle = stringResource(ForkR.string.sync_custom_s3_summary),
                                onClick = { showS3Dialog = true },
                            )
                        }
                    }
                }

                item(key = "sync_settings_card") {
                    val wifiOnly by preferences.syncWifiOnly.collectAsState()
                    val autoPullAhead by preferences.autoPullAheadTrackers.collectAsState()
                    val syncPortableRepos by preferences.syncPortableRepos.collectAsState()
                    val communityCatalog by preferences.communityCatalogEnabled.collectAsState()
                    val enabledAutomationCount = listOf(
                        autoSyncTrackers,
                        autoPullAhead,
                        syncPortableRepos,
                        communityCatalog,
                    ).count { it }

                    SyncSectionCard(title = stringResource(ForkR.string.sync_section_settings)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val next = !autoSync
                                    preferences.autoSyncEnabled.set(next)
                                    coordinator.updatePeriodicSchedule()
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Sync,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(ForkR.string.sync_auto_enabled),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    text = stringResource(ForkR.string.sync_auto_enabled_summary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = autoSync,
                                onCheckedChange = { enabled ->
                                    preferences.autoSyncEnabled.set(enabled)
                                    coordinator.updatePeriodicSchedule()
                                },
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val next = !wifiOnly
                                    preferences.syncWifiOnly.set(next)
                                    coordinator.updatePeriodicSchedule()
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Download,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(ForkR.string.sync_wifi_only),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    text = stringResource(ForkR.string.sync_wifi_only_summary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = wifiOnly,
                                onCheckedChange = { enabled ->
                                    preferences.syncWifiOnly.set(enabled)
                                    coordinator.updatePeriodicSchedule()
                                },
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        SyncActionRow(
                            icon = MaterialSymbols.RoundedFilled.CheckCircle,
                            title = stringResource(ForkR.string.sync_verification_title),
                            subtitle = stringResource(ForkR.string.sync_verification_summary),
                            onClick = { navigator.push(SyncVerificationScreen) },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        val allowCustomPrefix = status.backend == SyncBackendType.CUSTOM_WEBDAV ||
                            status.backend == SyncBackendType.CUSTOM_S3
                        SyncActionRow(
                            icon = MaterialSymbols.Rounded.Edit,
                            title = stringResource(ForkR.string.sync_device_name),
                            subtitle = if (allowCustomPrefix) "$deviceName · /$remotePrefix" else deviceName,
                            onClick = { showDeviceNameDialog = true },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { automationExpanded = !automationExpanded }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Settings,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(ForkR.string.sync_automation_section_title),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    text = stringResource(
                                        ForkR.string.sync_automation_section_summary,
                                        enabledAutomationCount,
                                        4,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = if (automationExpanded) {
                                    MaterialSymbols.Rounded.KeyboardArrowUp
                                } else {
                                    MaterialSymbols.Rounded.KeyboardArrowDown
                                },
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AnimatedVisibility(visible = automationExpanded) {
                            Column {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            preferences.autoSyncTrackersAfterCloudSync.set(!autoSyncTrackers)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.RoundedFilled.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_auto_trackers_title),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Text(
                                            text = stringResource(ForkR.string.sync_auto_trackers_summary),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = autoSyncTrackers,
                                        onCheckedChange = { enabled ->
                                            preferences.autoSyncTrackersAfterCloudSync.set(enabled)
                                        },
                                    )
                                }
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            preferences.autoPullAheadTrackers.set(!autoPullAhead)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Sync,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_auto_pull_trackers),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Text(
                                            text = stringResource(ForkR.string.sync_auto_pull_trackers_summary),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = autoPullAhead,
                                        onCheckedChange = { enabled ->
                                            preferences.autoPullAheadTrackers.set(enabled)
                                        },
                                    )
                                }
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            preferences.syncPortableRepos.set(!syncPortableRepos)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Sync,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_portable_repos_title),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Text(
                                            text = stringResource(ForkR.string.sync_portable_repos_summary),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = syncPortableRepos,
                                        onCheckedChange = { enabled ->
                                            preferences.syncPortableRepos.set(enabled)
                                        },
                                    )
                                }
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            preferences.communityCatalogEnabled.set(!communityCatalog)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.RoundedFilled.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_community_catalog_title),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Text(
                                            text = stringResource(ForkR.string.sync_community_catalog_summary),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = communityCatalog,
                                        onCheckedChange = { enabled ->
                                            preferences.communityCatalogEnabled.set(enabled)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                if (status.isConnected) {
                    item(key = "devices_card") {
                        SyncSectionCard(title = stringResource(ForkR.string.sync_devices_section)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.RoundedFilled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = deviceName.ifBlank { "Android Device" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = stringResource(ForkR.string.sync_device_this),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (status.peers.isEmpty()) {
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                Text(
                                    text = stringResource(ForkR.string.sync_devices_no_peers),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            } else {
                                status.peers.forEach { peer ->
                                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                    val seenText = if (peer.lastSeenAtMs > 0L) {
                                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                            .format(Date(peer.lastSeenAtMs))
                                    } else {
                                        stringResource(ForkR.string.sync_never_synced)
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.Rounded.Sync,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = peer.deviceName,
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                text = stringResource(
                                                    ForkR.string.sync_device_peer_meta,
                                                    peer.lastSeq,
                                                    seenText,
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "backup_card") {
                    SyncSectionCard(title = stringResource(ForkR.string.sync_section_backup)) {
                        SyncActionRow(
                            icon = MaterialSymbols.Rounded.Download,
                            title = stringResource(ForkR.string.sync_migrate_mihon_title),
                            subtitle = stringResource(ForkR.string.sync_migrate_mihon_summary),
                            onClick = { chooseMihonBackup.launch(arrayOf("*/*")) },
                        )
                    }
                }

                if (DeviceVendorUtil.isHuaweiOrHonor() && !huaweiTipDismissed) {
                    item(key = "huawei_bg_tip") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = MaterialSymbols.Rounded.Security,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = stringResource(ForkR.string.sync_huawei_bg_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                                Text(
                                    text = stringResource(ForkR.string.sync_huawei_bg_summary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FilledTonalButton(
                                        onClick = {
                                            runCatching {
                                                val intent = Intent(
                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.fromParts("package", context.packageName, null),
                                                ).apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                                context.startActivity(intent)
                                            }
                                        },
                                    ) {
                                        Text(stringResource(ForkR.string.sync_huawei_bg_action))
                                    }
                                    TextButton(
                                        onClick = { preferences.huaweiBgTipDismissed.set(true) },
                                    ) {
                                        Text(
                                            text = stringResource(ForkR.string.sync_huawei_bg_dismiss),
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "advanced_card") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { advancedExpanded = !advancedExpanded }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Settings,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(ForkR.string.sync_section_advanced),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        text = stringResource(ForkR.string.sync_section_advanced_summary),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(
                                    imageVector = if (advancedExpanded) {
                                        MaterialSymbols.Rounded.KeyboardArrowUp
                                    } else {
                                        MaterialSymbols.Rounded.KeyboardArrowDown
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            AnimatedVisibility(visible = advancedExpanded) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    if (status.isConnected) {
                                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                        Text(
                                            text = stringResource(ForkR.string.sync_change_provider),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(
                                                start = 16.dp,
                                                end = 16.dp,
                                                top = 12.dp,
                                                bottom = 4.dp,
                                            ),
                                        )
                                        SyncActionRow(
                                            icon = MaterialSymbols.Rounded.Person,
                                            title = stringResource(ForkR.string.sync_glc_login),
                                            subtitle = stringResource(ForkR.string.sync_glc_login_summary),
                                            onClick = ::startGlcSignIn,
                                        )
                                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                        SyncActionRow(
                                            icon = MaterialSymbols.Rounded.Storage,
                                            title = stringResource(ForkR.string.sync_custom_webdav),
                                            subtitle = stringResource(ForkR.string.sync_custom_webdav_summary),
                                            onClick = { showWebDavDialog = true },
                                        )
                                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                        SyncActionRow(
                                            icon = MaterialSymbols.Rounded.Storage,
                                            title = stringResource(ForkR.string.sync_custom_s3),
                                            subtitle = stringResource(ForkR.string.sync_custom_s3_summary),
                                            onClick = { showS3Dialog = true },
                                        )
                                    }
                                    if (status.isConnected) {
                                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                        SyncActionRow(
                                            icon = MaterialSymbols.Rounded.Refresh,
                                            title = stringResource(ForkR.string.sync_reseed_title),
                                            subtitle = stringResource(ForkR.string.sync_reseed_summary),
                                            enabled = !status.isSyncing,
                                            onClick = { showReseedDialog = true },
                                        )
                                    }
                                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                                    SyncActionRow(
                                        icon = MaterialSymbols.Rounded.ContentCopy,
                                        title = stringResource(ForkR.string.sync_copy_diagnostics_title),
                                        subtitle = stringResource(ForkR.string.sync_copy_diagnostics_summary),
                                        onClick = {
                                            scope.launch {
                                                val report = coordinator.buildDiagnosticsReport(
                                                    BuildConfig.VERSION_NAME,
                                                )
                                                val clipboard = context.getSystemService(
                                                    Context.CLIPBOARD_SERVICE,
                                                ) as? ClipboardManager
                                                clipboard?.setPrimaryClip(
                                                    ClipData.newPlainText("Mihon Sync Diagnostics", report),
                                                )
                                                Toast.makeText(
                                                    context,
                                                    ForkR.string.sync_diagnostics_copied_toast,
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showReseedDialog) {
            AlertDialog(
                onDismissRequest = { showReseedDialog = false },
                title = { Text(stringResource(ForkR.string.sync_reseed_confirm_title)) },
                text = { Text(stringResource(ForkR.string.sync_reseed_confirm_body)) },
                confirmButton = {
                    Button(
                        onClick = {
                            showReseedDialog = false
                            scope.launch {
                                val res = coordinator.forceReseedAndSync()
                                res.onSuccess { cycle ->
                                    val msg = "Reseed complete: ↑${cycle.pushedOps}, ↓${cycle.pulledOps}"
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }.onFailure { e ->
                                    val reason = e.message?.takeIf { it.isNotBlank() }
                                        ?: e::class.simpleName
                                        ?: "Sync failed"
                                    Toast.makeText(
                                        context,
                                        context.getString(ForkR.string.sync_error_prefix, reason),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        },
                    ) {
                        Text(stringResource(ForkR.string.sync_reseed_confirm_action))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showReseedDialog = false }) {
                        Text(stringResource(ForkR.string.sync_cancel))
                    }
                },
            )
        }

        if (showWebDavDialog) {
            WebDavConfigDialog(
                initialUrl = preferences.webdavUrl.get(),
                initialUsername = preferences.webdavUsername.get(),
                initialPrefix = preferences.remotePrefix.get(),
                onDismiss = { showWebDavDialog = false },
                onConnect = { url, username, password, prefix ->
                    scope.launch {
                        val res = coordinator.configureCustomWebDav(url, username, password, prefix)
                        if (res.isSuccess) {
                            Toast.makeText(context, ForkR.string.sync_connected_toast, Toast.LENGTH_SHORT).show()
                            showWebDavDialog = false
                        } else {
                            Toast.makeText(
                                context,
                                context.getString(
                                    ForkR.string.sync_error_prefix,
                                    res.exceptionOrNull()?.message.orEmpty(),
                                ),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                },
            )
        }

        if (showS3Dialog) {
            S3ConfigDialog(
                preferences = preferences,
                onDismiss = { showS3Dialog = false },
                onConnect = { endpoint, bucket, region, accessKey, secretKey, prefix, pathStyle ->
                    scope.launch {
                        val res = coordinator.configureCustomS3(
                            endpoint = endpoint,
                            bucket = bucket,
                            region = region,
                            accessKeyId = accessKey,
                            secretAccessKey = secretKey,
                            prefix = prefix,
                            pathStyle = pathStyle,
                        )
                        if (res.isSuccess) {
                            Toast.makeText(context, ForkR.string.sync_connected_toast, Toast.LENGTH_SHORT).show()
                            showS3Dialog = false
                        } else {
                            Toast.makeText(
                                context,
                                context.getString(
                                    ForkR.string.sync_error_prefix,
                                    res.exceptionOrNull()?.message.orEmpty(),
                                ),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                },
            )
        }

        if (showDeviceNameDialog) {
            val allowPrefixEdit = status.backend == SyncBackendType.CUSTOM_WEBDAV ||
                status.backend == SyncBackendType.CUSTOM_S3
            DeviceMetaDialog(
                initialName = deviceName,
                initialPrefix = remotePrefix,
                allowPrefixEdit = allowPrefixEdit,
                onDismiss = { showDeviceNameDialog = false },
                onSave = { name, prefix ->
                    if (name.isNotBlank()) preferences.deviceName.set(name.trim())
                    if (allowPrefixEdit) {
                        preferences.remotePrefix.set(prefix.trim().ifEmpty { SyncPreferences.DEFAULT_PREFIX })
                    }
                    showDeviceNameDialog = false
                },
            )
        }
    }
}

@Composable
private fun WebDavConfigDialog(
    initialUrl: String,
    initialUsername: String,
    initialPrefix: String,
    onDismiss: () -> Unit,
    onConnect: (url: String, username: String, password: String, prefix: String) -> Unit,
) {
    var url by remember { mutableStateOf(initialUrl) }
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf(initialPrefix) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(ForkR.string.sync_custom_webdav)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(ForkR.string.sync_field_url)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(ForkR.string.sync_field_username)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(ForkR.string.sync_field_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text(stringResource(ForkR.string.sync_remote_prefix)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConnect(url, username, password, prefix) }) {
                Text(stringResource(ForkR.string.sync_save_and_connect))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(ForkR.string.sync_cancel)) }
        },
    )
}

@Composable
private fun S3ConfigDialog(
    preferences: SyncPreferences,
    onDismiss: () -> Unit,
    onConnect: (
        endpoint: String,
        bucket: String,
        region: String,
        accessKey: String,
        secretKey: String,
        prefix: String,
        pathStyle: Boolean,
    ) -> Unit,
) {
    var endpoint by remember { mutableStateOf(preferences.s3Endpoint.get()) }
    var bucket by remember { mutableStateOf(preferences.s3Bucket.get()) }
    var region by remember { mutableStateOf(preferences.s3Region.get()) }
    var accessKey by remember { mutableStateOf(preferences.s3AccessKeyId.get()) }
    var secretKey by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf(preferences.remotePrefix.get()) }
    var pathStyle by remember { mutableStateOf(preferences.s3PathStyle.get()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(ForkR.string.sync_custom_s3)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text(stringResource(ForkR.string.sync_field_endpoint)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = bucket,
                    onValueChange = { bucket = it },
                    label = { Text(stringResource(ForkR.string.sync_field_bucket)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = region,
                    onValueChange = { region = it },
                    label = { Text(stringResource(ForkR.string.sync_field_region)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = accessKey,
                    onValueChange = { accessKey = it },
                    label = { Text(stringResource(ForkR.string.sync_field_access_key)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = secretKey,
                    onValueChange = { secretKey = it },
                    label = { Text(stringResource(ForkR.string.sync_field_secret_key)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = prefix,
                    onValueChange = { prefix = it },
                    label = { Text(stringResource(ForkR.string.sync_remote_prefix)) },
                    singleLine = true,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { pathStyle = !pathStyle },
                ) {
                    Checkbox(checked = pathStyle, onCheckedChange = { pathStyle = it })
                    Text(stringResource(ForkR.string.sync_field_path_style))
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConnect(endpoint, bucket, region, accessKey, secretKey, prefix, pathStyle) }) {
                Text(stringResource(ForkR.string.sync_save_and_connect))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(ForkR.string.sync_cancel)) }
        },
    )
}

@Composable
private fun DeviceMetaDialog(
    initialName: String,
    initialPrefix: String,
    allowPrefixEdit: Boolean,
    onDismiss: () -> Unit,
    onSave: (name: String, prefix: String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var prefix by remember { mutableStateOf(initialPrefix) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(ForkR.string.sync_device_name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(ForkR.string.sync_device_name)) },
                    singleLine = true,
                )
                if (allowPrefixEdit) {
                    OutlinedTextField(
                        value = prefix,
                        onValueChange = { prefix = it },
                        label = { Text(stringResource(ForkR.string.sync_remote_prefix)) },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(name, prefix) }) {
                Text(stringResource(ForkR.string.sync_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(ForkR.string.sync_cancel)) }
        },
    )
}

@Composable
private fun SyncSectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content,
            )
        }
    }
}

@Composable
private fun SyncActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val contentAlpha = if (enabled) 1f else 0.38f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            modifier = Modifier.size(22.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = MaterialSymbols.AutoMirroredRounded.ArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SyncStatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
