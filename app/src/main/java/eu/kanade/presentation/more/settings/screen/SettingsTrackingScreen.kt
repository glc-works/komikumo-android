package eu.kanade.presentation.more.settings.screen

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.anilist.AnilistApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiApi
import eu.kanade.tachiyomi.data.track.hikka.HikkaApi
import eu.kanade.tachiyomi.data.track.shikimori.ShikimoriApi
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.feature.tracking.BulkAutoTrackDialog
import mihon.feature.tracking.TrackerLibraryImportDialog
import mihon.feature.tracking.TrackerListImportable
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.Help
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.roundedfilled.Visibility
import mihon.icons.materialsymbols.roundedfilled.VisibilityOff
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import mihon.i18n.fork.R as ForkR

@Serializable
data object SettingsTrackingScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_tracking

    @Composable
    override fun RowScope.AppBarAction() {
        val uriHandler = LocalUriHandler.current
        // FORK -->
        IconButton(onClick = { uriHandler.openUri("https://glc-works.github.io/mihon-sync/#faq") }) {
            // <-- FORK
            Icon(
                imageVector = MaterialSymbols.AutoMirroredRounded.Help,
                contentDescription = stringResource(MR.strings.tracking_guide),
            )
        }
    }

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val trackPreferences = remember { context.appGraph.trackPreferences }
        val trackerManager = remember { context.appGraph.trackerManager }
        val sourceManager = remember { context.appGraph.sourceManager }
        val autoSyncService = remember { context.appGraph.trackerAutoSyncService }
        val healthMap by autoSyncService.healthByTracker.collectAsState()
        val isGlobalSyncing by autoSyncService.isGlobalSyncing.collectAsState()

        LaunchedEffect(Unit) {
            autoSyncService.refreshHealthSnapshots()
        }

        var showBulkAutoTrack by remember { mutableStateOf(false) }
        if (showBulkAutoTrack) {
            BulkAutoTrackDialog(onDismissRequest = { showBulkAutoTrack = false })
        }

        var showImportFromTracker by remember { mutableStateOf(false) }
        if (showImportFromTracker) {
            TrackerLibraryImportDialog(onDismissRequest = { showImportFromTracker = false })
        }

        var dialog by remember { mutableStateOf<Any?>(null) }
        dialog?.run {
            when (this) {
                is LoginDialog -> {
                    TrackingLoginDialog(
                        tracker = tracker,
                        uNameStringRes = uNameStringRes,
                        onDismissRequest = { dialog = null },
                    )
                }
                is LogoutDialog -> {
                    TrackingLogoutDialog(
                        tracker = tracker,
                        onDismissRequest = { dialog = null },
                    )
                }
            }
        }

        val installedSources by produceState(initialValue = emptyList()) { value = sourceManager.getAll() }
        val enhancedTrackers = trackerManager.trackers
            .filter { it is EnhancedTracker }
            .partition { service ->
                val acceptedSources = (service as EnhancedTracker).getAcceptedSources()
                installedSources.any { it::class.qualifiedName in acceptedSources }
            }
        var enhancedTrackerInfo = stringResource(MR.strings.enhanced_tracking_info)
        if (enhancedTrackers.second.isNotEmpty()) {
            val missingSourcesInfo = stringResource(
                MR.strings.enhanced_services_not_installed,
                enhancedTrackers.second.joinToString { it.name },
            )
            enhancedTrackerInfo += "\n\n$missingSourcesInfo"
        }

        val loggedInHealth = healthMap.values.filter { it.isLoggedIn }
        val totalLinked = loggedInHealth.sumOf { it.linkedMangaCount }
        val totalPending = loggedInHealth.sumOf { it.pendingOutboxCount }
        val expiredNames = loggedInHealth.filter { it.authExpired }.map { it.trackerName }
        val syncAllSubtitle = when {
            isGlobalSyncing -> context.getString(ForkR.string.tracker_sync_in_progress)
            expiredNames.isNotEmpty() -> context.getString(
                ForkR.string.tracker_sync_auth_expired,
                expiredNames.joinToString(", "),
            )
            loggedInHealth.isEmpty() -> context.getString(ForkR.string.tracker_sync_none_logged_in)
            else -> context.getString(
                ForkR.string.tracker_sync_overview_summary,
                loggedInHealth.size,
                totalLinked,
                totalPending,
            )
        }
        val perTrackerSyncItems = loggedInHealth.map { snap ->
            val subtitle = when {
                snap.isSyncing -> context.getString(ForkR.string.tracker_sync_in_progress)
                snap.authExpired -> context.getString(ForkR.string.tracker_sync_single_expired)
                else -> context.getString(
                    ForkR.string.tracker_sync_single_summary,
                    snap.linkedMangaCount,
                    snap.pendingOutboxCount,
                )
            }
            Preference.PreferenceItem.TextPreference(
                title = context.getString(ForkR.string.tracker_sync_single_title, snap.trackerName),
                subtitle = subtitle,
                onClick = if (!snap.isSyncing && !isGlobalSyncing) {
                    {
                        scope.launch {
                            val res = autoSyncService.syncTrackerNow(snap.trackerId, alignCrossTrackers = true)
                            val msg = if (res.authExpired) {
                                context.getString(ForkR.string.tracker_sync_auth_expired, snap.trackerName)
                            } else {
                                context.getString(
                                    ForkR.string.tracker_sync_result_toast,
                                    res.pushed,
                                    res.pulledChapters,
                                    res.alignedSiblingTrackers,
                                )
                            }
                            context.toast(msg)
                        }
                    }
                } else {
                    null
                },
            )
        }

        return listOf(
            Preference.PreferenceItem.SwitchPreference(
                preference = trackPreferences.autoUpdateTrack,
                title = stringResource(MR.strings.pref_auto_update_manga_sync),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = trackPreferences.autoUpdateTrackOnMarkRead,
                entries = AutoTrackState.entries
                    .associateWith { stringResource(it.titleRes) },
                title = stringResource(MR.strings.pref_auto_update_manga_on_mark_read),
            ),
            // FORK -->
            Preference.PreferenceGroup(
                title = context.getString(ForkR.string.tracker_sync_group_title),
                preferenceItems = listOf(
                    Preference.PreferenceItem.TextPreference(
                        title = context.getString(ForkR.string.tracker_sync_all_title),
                        subtitle = syncAllSubtitle,
                        onClick = if (!isGlobalSyncing && loggedInHealth.isNotEmpty()) {
                            {
                                scope.launch {
                                    val res = autoSyncService.syncAllLoggedInTrackers(alignCrossTrackers = true)
                                    context.toast(
                                        context.getString(
                                            ForkR.string.tracker_sync_result_toast,
                                            res.pushed,
                                            res.pulledChapters,
                                            res.alignedSiblingTrackers,
                                        ),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = context.getString(ForkR.string.tracker_bulk_autotrack_title),
                        subtitle = context.getString(ForkR.string.tracker_bulk_autotrack_entry_summary),
                        onClick = if (loggedInHealth.isNotEmpty()) {
                            { showBulkAutoTrack = true }
                        } else {
                            null
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = context.getString(ForkR.string.tracker_import_title),
                        subtitle = context.getString(ForkR.string.tracker_import_entry_summary),
                        onClick = if (trackerManager.loggedInTrackers().any { it is TrackerListImportable }) {
                            { showImportFromTracker = true }
                        } else {
                            null
                        },
                    ),
                ) + perTrackerSyncItems,
            ),
            // <-- FORK
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.services),
                preferenceItems = listOf(
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.mangaBaka,
                        login = {
                            context.openInBrowser(trackerManager.mangaBaka.authUrl(), forceDefaultBrowser = true)
                        },
                        logout = { dialog = LogoutDialog(trackerManager.mangaBaka) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.myAnimeList,
                        login = {
                            context.openInBrowser(trackerManager.myAnimeList.authUrl(), forceDefaultBrowser = true)
                        },
                        logout = { dialog = LogoutDialog(trackerManager.myAnimeList) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.aniList,
                        login = { context.openInBrowser(AnilistApi.authUrl(), forceDefaultBrowser = true) },
                        logout = { dialog = LogoutDialog(trackerManager.aniList) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.kitsu,
                        login = { dialog = LoginDialog(trackerManager.kitsu, MR.strings.email) },
                        logout = { dialog = LogoutDialog(trackerManager.kitsu) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.mangaUpdates,
                        login = { dialog = LoginDialog(trackerManager.mangaUpdates, MR.strings.username) },
                        logout = { dialog = LogoutDialog(trackerManager.mangaUpdates) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.shikimori,
                        login = { context.openInBrowser(ShikimoriApi.authUrl(), forceDefaultBrowser = true) },
                        logout = { dialog = LogoutDialog(trackerManager.shikimori) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.bangumi,
                        login = { context.openInBrowser(BangumiApi.authUrl(), forceDefaultBrowser = true) },
                        logout = { dialog = LogoutDialog(trackerManager.bangumi) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.hikka,
                        login = { context.openInBrowser(HikkaApi.authUrl(), forceDefaultBrowser = true) },
                        logout = { dialog = LogoutDialog(trackerManager.hikka) },
                    ),
                    Preference.PreferenceItem.TrackerPreference(
                        tracker = trackerManager.comick,
                        login = { context.openInBrowser(trackerManager.comick.authUrl(), forceDefaultBrowser = true) },
                        logout = { dialog = LogoutDialog(trackerManager.comick) },
                    ),
                    Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.tracking_info)),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.enhanced_services),
                preferenceItems = (
                    enhancedTrackers.first
                        .map { service ->
                            Preference.PreferenceItem.TrackerPreference(
                                tracker = service,
                                login = { (service as EnhancedTracker).loginNoop() },
                                logout = service::logout,
                            )
                        } + listOf(Preference.PreferenceItem.InfoPreference(enhancedTrackerInfo))
                    ),
            ),
        )
    }

    @Composable
    private fun TrackingLoginDialog(
        tracker: Tracker,
        uNameStringRes: StringResource,
        onDismissRequest: () -> Unit,
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        val username = rememberTextFieldState(tracker.getUsername())
        val password = rememberTextFieldState(tracker.getPassword())
        var processing by remember { mutableStateOf(false) }
        var inputError by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(MR.strings.login_title, tracker.name),
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismissRequest) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Close,
                            contentDescription = stringResource(MR.strings.action_close),
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentType = ContentType.Username + ContentType.EmailAddress },
                        state = username,
                        label = { Text(text = stringResource(uNameStringRes)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        lineLimits = TextFieldLineLimits.SingleLine,
                        isError = inputError && !processing,
                    )

                    var hidePassword by remember { mutableStateOf(true) }
                    OutlinedSecureTextField(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentType = ContentType.Password },
                        state = password,
                        label = { Text(text = stringResource(MR.strings.password)) },
                        trailingIcon = {
                            IconButton(onClick = { hidePassword = !hidePassword }) {
                                Icon(
                                    imageVector = if (hidePassword) {
                                        MaterialSymbols.RoundedFilled.Visibility
                                    } else {
                                        MaterialSymbols.RoundedFilled.VisibilityOff
                                    },
                                    contentDescription = null,
                                )
                            }
                        },
                        textObfuscationMode = if (hidePassword) {
                            TextObfuscationMode.Hidden
                        } else {
                            TextObfuscationMode.Visible
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        isError = inputError && !processing,
                    )
                }
            },
            confirmButton = {
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !processing && username.text.isNotBlank() && password.text.isNotBlank(),
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            processing = true
                            val result = checkLogin(
                                context = context,
                                tracker = tracker,
                                username = username.text.toString(),
                                password = password.text.toString(),
                            )
                            inputError = !result
                            if (result) onDismissRequest()
                            processing = false
                        }
                    },
                ) {
                    val id = if (processing) MR.strings.logging_in else MR.strings.login
                    Text(text = stringResource(id))
                }
            },
        )
    }

    private suspend fun checkLogin(
        context: Context,
        tracker: Tracker,
        username: String,
        password: String,
    ): Boolean {
        return try {
            tracker.login(username, password)
            // FORK -->
            context.appGraph.trackerAutoSyncService.onTrackerLoggedIn(tracker)
            // <-- FORK
            withContext(Dispatchers.Main) { context.toast(MR.strings.login_success) }
            true
        } catch (e: Throwable) {
            tracker.logout()
            withContext(Dispatchers.Main) { context.toast(e.message.toString()) }
            false
        }
    }

    @Composable
    private fun TrackingLogoutDialog(
        tracker: Tracker,
        onDismissRequest: () -> Unit,
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = {
                Text(
                    text = stringResource(MR.strings.logout_title, tracker.name),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = onDismissRequest,
                    ) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            tracker.logout()
                            scope.launch {
                                context.appGraph.trackerAutoSyncService.refreshHealthSnapshots()
                            }
                            onDismissRequest()
                            context.toast(MR.strings.logout_success)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Text(text = stringResource(MR.strings.logout))
                    }
                }
            },
        )
    }
}

private data class LoginDialog(
    val tracker: Tracker,
    val uNameStringRes: StringResource,
)

private data class LogoutDialog(
    val tracker: Tracker,
)
