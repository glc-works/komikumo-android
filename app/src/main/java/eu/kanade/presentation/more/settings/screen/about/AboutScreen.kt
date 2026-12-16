package eu.kanade.presentation.more.settings.screen.about

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.LogoHeader
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.rememberIs24HourSystem
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.updater.RELEASE_URL
import eu.kanade.tachiyomi.util.lang.toDateTimestampString
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.isFossBuildType
import eu.kanade.tachiyomi.util.system.isNightlyBuildType
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.updaterEnabled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.navigation.LocalBackButtonVisibility
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.NewUpdateRoute
import mihon.core.navigation.OpenSourceLicensesRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.simpleicons.Discord
import mihon.icons.simpleicons.Facebook
import mihon.icons.simpleicons.Github
import mihon.icons.simpleicons.Reddit
import mihon.icons.simpleicons.SimpleIcons
import mihon.icons.simpleicons.X
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.LinkIcon
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import java.net.SocketTimeoutException
import java.util.Locale
import kotlin.time.Instant
import androidx.compose.ui.res.stringResource as androidStringResource
import mihon.i18n.fork.R as ForkR

@Composable
fun AboutScreen() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val backVisibility = LocalBackButtonVisibility.current
    val navigator = LocalNavigator.current
    var isCheckingUpdates by remember { mutableStateOf(false) }
    var updateCheckError by remember { mutableStateOf<String?>(null) }
    val crashLogUtil = remember { context.appGraph.crashLogUtil }
    val is24HourSystem = rememberIs24HourSystem()

    val startUpdateCheck: () -> Unit = {
        if (!isCheckingUpdates) {
            updateCheckError = null
            scope.launch {
                isCheckingUpdates = true
                checkVersion(
                    context = context,
                    onAvailableUpdate = { result ->
                        val updateRoute = NewUpdateRoute(
                            versionName = result.release.version,
                            changelogInfo = result.release.info,
                            releaseLink = result.release.releaseLink,
                            downloadLink = result.release.downloadLink,
                        )
                        navigator.push(updateRoute)
                    },
                    onError = { message ->
                        updateCheckError = message
                    },
                    onFinish = {
                        isCheckingUpdates = false
                    },
                )
            }
        }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.pref_category_about),
                navigateUp = {
                    navigator.pop()
                    Unit
                }.takeIf { backVisibility },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        ScrollbarLazyColumn(
            contentPadding = contentPadding,
        ) {
            item {
                LogoHeader(
                    iconPadding = PaddingValues(vertical = 56.dp),
                )
            }

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.version),
                    // Keyed on the system 12/24h setting, which can change while the app is backgrounded.
                    // Date/time prefs only change in Appearance, which recreates this screen on return.
                    subtitle = remember(is24HourSystem) {
                        getVersionName(buildTime = getFormattedBuildTime(context))
                    },
                    onPreferenceClick = {
                        val deviceInfo = crashLogUtil.getDebugInfo()
                        context.copyToClipboard("Debug information", deviceInfo)
                    },
                )
            }

            if (updaterEnabled) {
                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.check_for_updates),
                        widget = {
                            AnimatedVisibility(visible = isCheckingUpdates) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 3.dp,
                                )
                            }
                        },
                        onPreferenceClick = startUpdateCheck,
                    )
                }
            }

            if (!BuildConfig.DEBUG) {
                item {
                    TextPreferenceWidget(
                        title = stringResource(MR.strings.whats_new),
                        onPreferenceClick = { uriHandler.openUri(RELEASE_URL) },
                    )
                }
            }

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.licenses),
                    onPreferenceClick = { navigator.push(OpenSourceLicensesRoute) },
                )
            }

            // FORK -->
            item {
                TextPreferenceWidget(
                    title = androidStringResource(ForkR.string.support_msync_donate_title),
                    subtitle = androidStringResource(ForkR.string.support_msync_donate_subtitle),
                    onPreferenceClick = { uriHandler.openUri(Constants.URL_SUPPORT_MSYNC) },
                )
            }

            item {
                TextPreferenceWidget(
                    title = stringResource(MR.strings.privacy_policy),
                    onPreferenceClick = { uriHandler.openUri(Constants.URL_PRIVACY) },
                )
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    LinkIcon(
                        label = stringResource(MR.strings.website),
                        icon = MaterialSymbols.Rounded.Public,
                        url = Constants.URL_WEBSITE,
                    )
                    LinkIcon(
                        label = "GitHub",
                        icon = SimpleIcons.Github,
                        url = Constants.URL_GITHUB_MSYNC,
                    )
                }
            }
            // <-- FORK
        }
    }

    updateCheckError?.let { errorMessage ->
        AlertDialog(
            onDismissRequest = { updateCheckError = null },
            title = { Text(text = androidStringResource(ForkR.string.update_check_failed_title)) },
            text = { Text(text = errorMessage) },
            confirmButton = {
                TextButton(
                    onClick = {
                        updateCheckError = null
                        uriHandler.openUri("$RELEASE_URL/latest")
                    },
                ) {
                    Text(text = androidStringResource(ForkR.string.update_check_open_releases))
                }
            },
            dismissButton = {
                TextButton(onClick = startUpdateCheck) {
                    Text(text = androidStringResource(ForkR.string.update_check_retry))
                }
            },
        )
    }
}

/**
 * Checks version and shows a user prompt if an update is available.
 */
private suspend fun checkVersion(
    context: Context,
    onAvailableUpdate: (GetApplicationRelease.Result.NewUpdate) -> Unit,
    onError: (String) -> Unit,
    onFinish: () -> Unit,
) {
    val updateChecker = context.appGraph.updateChecker
    withContext(Dispatchers.Main) {
        try {
            when (val result = updateChecker.checkForUpdate(forceCheck = true)) {
                is GetApplicationRelease.Result.NewUpdate -> {
                    onAvailableUpdate(result)
                }
                is GetApplicationRelease.Result.NoNewUpdate -> {
                    context.toast(MR.strings.update_check_no_new_updates)
                }
                is GetApplicationRelease.Result.OsTooOld -> {
                    context.toast(MR.strings.update_check_eol)
                }
            }
        } catch (e: TimeoutCancellationException) {
            logcat(LogPriority.ERROR, e)
            onError(context.getString(ForkR.string.update_check_timeout_error))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            val message = when (e) {
                is SocketTimeoutException -> context.getString(ForkR.string.update_check_timeout_error)
                else -> e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "Unknown error"
            }
            onError(message)
        } finally {
            onFinish()
        }
    }
}

fun getVersionName(buildTime: String?): String {
    return when {
        BuildConfig.DEBUG -> {
            "Debug ${BuildConfig.COMMIT_SHA}".let {
                if (buildTime != null) {
                    "$it ($buildTime)"
                } else {
                    it
                }
            }
        }
        isNightlyBuildType -> {
            "Nightly r${BuildConfig.COMMIT_COUNT}".let {
                if (buildTime != null) {
                    "$it (${BuildConfig.COMMIT_SHA}, $buildTime)"
                } else {
                    "$it (${BuildConfig.COMMIT_SHA})"
                }
            }
        }
        else -> {
            val channel = if (isFossBuildType) "FOSS" else "Stable"
            "$channel v${BuildConfig.VERSION_NAME}".let {
                if (buildTime != null) {
                    "$it ($buildTime)"
                } else {
                    it
                }
            }
        }
    }
}

internal fun getFormattedBuildTime(context: Context): String {
    return try {
        val uiPreferences = context.appGraph.uiPreferences
        Instant.parse(BuildConfig.BUILD_TIME)
            .toLocalDateTime(TimeZone.currentSystemDefault())
            .toDateTimestampString(
                UiPreferences.dateTimeFormat(
                    uiPreferences.dateFormat.get(),
                    uiPreferences.timeFormat.get(),
                    Locale.getDefault(),
                    DateFormat.is24HourFormat(context),
                ),
            )
    } catch (_: Exception) {
        BuildConfig.BUILD_TIME
    }
}
