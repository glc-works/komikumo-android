package eu.kanade.tachiyomi.ui.more

import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.core.preference.asState
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.more.MoreScreen
import eu.kanade.presentation.more.settings.screen.SettingsDataScreen
import eu.kanade.presentation.more.settings.screen.openSettings
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.home.TopLevelRoute
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.core.navigation.AboutRoute
import mihon.core.navigation.CategoryRoute
import mihon.core.navigation.DownloadQueueRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.StatsRoute
import mihon.core.navigation.SupportUsRoute
import mihon.feature.profile.ProfileAuthPolicy
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfilePinDialog
import mihon.feature.profile.ProfilesScreen
import mihon.feature.sync.GlcSyncAuthLauncher
import mihon.feature.sync.SettingsSyncScreen
import mihon.presentation.core.util.isTabletUi
import mihon.i18n.fork.R as ForkR

@Composable
fun MoreTab() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val isTabletUi = isTabletUi()
    val viewModel = metroViewModel<MoreViewModel>()
    val downloadQueueState by viewModel.downloadQueueState.collectAsState()
    val profileState by viewModel.profileState.collectAsState()
    val syncCoordinator = remember(context) { context.appGraph.syncCoordinator }
    val syncStatus by syncCoordinator.status.collectAsState()
    val activeProfile = profileState.activeProfile
    var showPinDialog by remember { mutableStateOf(false) }

    fun activateProfile(target: ProfileConfig) {
        if (target.profileId == activeProfile.profileId) return
        when (target.authPolicy) {
            ProfileAuthPolicy.NONE -> {
                viewModel.profileManager.switchToOpenProfile(target.profileId)
                Toast.makeText(
                    context,
                    context.getString(ForkR.string.profile_switched_toast, target.displayName),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            ProfileAuthPolicy.APP_PIN -> {
                showPinDialog = true
            }
            ProfileAuthPolicy.BIOMETRIC_OR_DEVICE,
            ProfileAuthPolicy.BIOMETRIC_OR_PIN,
            -> {
                val activity = context.findFragmentActivity()
                if (activity != null && activity.isAuthenticationSupported()) {
                    scope.launch {
                        val ok = activity.authenticate(
                            title = context.getString(
                                ForkR.string.profile_biometric_prompt_title,
                                target.displayName,
                            ),
                            subtitle = null,
                        )
                        if (ok) {
                            viewModel.profileManager.activateAfterBiometric(target.profileId)
                            Toast.makeText(
                                context,
                                context.getString(ForkR.string.profile_switched_toast, target.displayName),
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else if (target.supportsPin) {
                            showPinDialog = true
                        }
                    }
                } else if (target.supportsPin) {
                    showPinDialog = true
                } else {
                    Toast.makeText(
                        context,
                        context.getString(ForkR.string.profile_biometric_unavailable),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    MoreScreen(
        downloadQueueStateProvider = { downloadQueueState },
        downloadedOnly = viewModel.downloadedOnly,
        onDownloadedOnlyChange = { viewModel.downloadedOnly = it },
        incognitoMode = viewModel.incognitoMode,
        onIncognitoModeChange = { viewModel.incognitoMode = it },
        onClickDownloadQueue = { navigator.push(DownloadQueueRoute) },
        onClickCategories = { navigator.push(CategoryRoute) },
        onClickStats = { navigator.push(StatsRoute) },
        onClickDataAndStorage = {
            navigator.openSettings(SettingsDataScreen, isTabletUi)
        },
        onClickSettings = { navigator.openSettings(twoPane = isTabletUi) },
        onClickSupport = { navigator.push(SupportUsRoute) },
        onClickAbout = { navigator.openSettings(AboutRoute, isTabletUi) },
        activeProfileId = activeProfile.profileId,
        activeProfileName = activeProfile.displayName,
        isStealthProfileActive = activeProfile.isHidden,
        showQuickLockVault = !activeProfile.isDefault && activeProfile.requiresAuth,
        visibleProfiles = profileState.visibleProfiles,
        onSelectProfile = ::activateProfile,
        onClickPinUnlock = { showPinDialog = true },
        onClickProfiles = { navigator.push(ProfilesScreen) },
        onClickLockVault = {
            viewModel.lockVault()
            Toast.makeText(context, context.getString(ForkR.string.profile_locked_toast), Toast.LENGTH_SHORT).show()
        },
        syncStatus = syncStatus,
        onClickSignInGlc = {
            GlcSyncAuthLauncher.startSignIn(context, syncCoordinator)
        },
        onClickSignUpGlc = {
            GlcSyncAuthLauncher.startSignUp(context, syncCoordinator)
        },
        onClickSyncNow = {
            scope.launch {
                val res = syncCoordinator.syncNow()
                res.onFailure { e ->
                    val reason = e.message?.takeIf { it.isNotBlank() } ?: "Sync failed"
                    Toast.makeText(
                        context,
                        context.getString(ForkR.string.sync_error_prefix, reason),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        },
        onClickCloudSync = { navigator.push(SettingsSyncScreen) },
    )

    if (showPinDialog) {
        ProfilePinDialog(
            onDismiss = { showPinDialog = false },
            onVerifyPin = { pin -> viewModel.profileManager.unlockByPin(pin) },
            onUnlocked = { unlocked ->
                showPinDialog = false
                Toast.makeText(
                    context,
                    context.getString(ForkR.string.profile_switched_toast, unlocked.displayName),
                    Toast.LENGTH_SHORT,
                ).show()
            },
        )
    }

    ResultEffect<Unit>(resultKey = TopLevelRoute.More.reselectEventKey) {
        navigator.openSettings(twoPane = isTabletUi)
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class)
class MoreViewModel(
    private val downloadManager: DownloadManager,
    val profileManager: ProfileManager,
    preferences: BasePreferences,
) : ViewModel() {

    val profileState = profileManager.state

    fun lockVault() {
        profileManager.lockToDefault()
    }

    var downloadedOnly by preferences.downloadedOnly.asState(viewModelScope)
    var incognitoMode by preferences.incognitoMode.asState(viewModelScope)

    private var _downloadQueueState: MutableStateFlow<DownloadQueueState> = MutableStateFlow(DownloadQueueState.Stopped)
    val downloadQueueState: StateFlow<DownloadQueueState> = _downloadQueueState.asStateFlow()

    init {
        // Handle running/paused status change and queue progress updating
        viewModelScope.launch {
            combine(
                downloadManager.isDownloaderRunning,
                downloadManager.queueState,
            ) { isRunning, downloadQueue -> Pair(isRunning, downloadQueue.size) }
                .collectLatest { (isDownloading, downloadQueueSize) ->
                    val pendingDownloadExists = downloadQueueSize != 0
                    _downloadQueueState.value = when {
                        !pendingDownloadExists -> DownloadQueueState.Stopped
                        !isDownloading -> DownloadQueueState.Paused(downloadQueueSize)
                        else -> DownloadQueueState.Downloading(downloadQueueSize)
                    }
                }
        }
    }
}

sealed interface DownloadQueueState {
    data object Stopped : DownloadQueueState
    data class Paused(val pending: Int) : DownloadQueueState
    data class Downloading(val pending: Int) : DownloadQueueState
}
