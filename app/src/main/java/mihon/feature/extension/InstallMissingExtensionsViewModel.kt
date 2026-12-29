package mihon.feature.extension

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository
import mihon.feature.library.MissingSourceGroup
import mihon.feature.library.analyzeMissingLibrarySources
import mihon.feature.profile.ProfileManager
import mihon.sync.config.SyncPreferences
import mihon.sync.db.SyncStateDatabase
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Duration.Companion.seconds

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class InstallMissingExtensionsViewModel(
    private val context: Context,
    private val basePreferences: BasePreferences,
    private val sourcePreferences: SourcePreferences,
    private val syncPreferences: SyncPreferences,
    private val syncDb: SyncStateDatabase,
    private val extensionManager: ExtensionManager,
    private val extensionStoreRepository: ExtensionStoreRepository,
    private val updateExtensionStores: UpdateExtensionStores,
    private val sourceManager: SourceManager,
    private val getLibraryManga: GetLibraryManga,
    private val profileManager: ProfileManager,
) : ViewModel() {

    val state: StateFlow<State>
        field = MutableStateFlow<State>(State.Closed)

    private val missingToInstallPkgs: StateFlow<List<String>> = planFor(extensionManager.availableExtensionsFlow)
        .map { plan -> plan.toInstall.map { it.pkgName }.sorted() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), emptyList())

    val missingCount: StateFlow<Int> = missingToInstallPkgs
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), 0)

    val missingFingerprint: StateFlow<String> = missingToInstallPkgs
        .map { it.joinToString(",") }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), "")

    private var job: Job? = null

    private val installedPkgs = MutableStateFlow(emptySet<String>())

    private val skipRequests = MutableSharedFlow<String>(extraBufferCapacity = 1)

    init {
        viewModelScope.launch {
            profileManager.state.map { it.activeProfileId }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    // The report names what the previous profile's library uses
                    job?.cancel()
                    state.value = State.Closed
                }
        }
        viewModelScope.launch {
            combine(
                extensionManager.loadedExtensionsFlow,
                extensionManager.notLoadedExtensionsFlow,
            ) { loaded, notLoaded -> (loaded + notLoaded).map { it.pkgName }.toSet() }
                .collect { pkgs ->
                    installedPkgs.value = pkgs
                    state.update { current ->
                        when (current) {
                            is State.Installing -> State.Installing(current.report.settled())
                            is State.Done -> State.Done(current.report.settled())
                            else -> current
                        }
                    }
                }
        }
    }

    fun start() {
        if (job?.isActive == true) return
        val needsPermission = basePreferences.extensionInstaller.get().requiresSystemPermission &&
            !context.packageManager.canRequestPackageInstalls()
        if (needsPermission) {
            state.value = State.NeedsPermission
            return
        }

        state.value = State.Checking
        job = viewModelScope.launch {
            try {
                installMissing()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Could not install missing extensions" }
                state.value = State.Failed
            }
        }
    }

    /** Stops the queue and keeps showing what it got through, or closes if nothing was started yet. */
    fun stop() {
        job?.cancel()
        state.update { current ->
            if (current is State.Installing) {
                val items = current.report.items.map { item ->
                    if (item.step.isCompleted()) item else item.copy(step = InstallStep.Idle)
                }
                State.Done(current.report.copy(items = items).settled())
            } else {
                State.Closed
            }
        }
    }

    /** Moves on from the running install. Android sometimes never answers, such as when its prompt was blocked. */
    fun skipCurrent() {
        val report = (state.value as? State.Installing)?.report ?: return
        report.items.firstOrNull { !it.step.isCompleted() }?.let { skipRequests.tryEmit(it.pkgName) }
    }

    fun close() {
        if (job?.isActive == true) return
        state.value = State.Closed
    }

    private suspend fun installMissing() {
        val (stores, listings) = withContext(Dispatchers.IO) {
            // Stores that arrive through sync have no signing key until they're refreshed
            updateExtensionStores()
            extensionStoreRepository.getAll() to extensionStoreRepository.fetchExtensions()
        }
        awaitExtensionsTrustedBy(stores)

        val plan = planFor(flowOf(listings)).first()
        val listedStores = listings.mapTo(HashSet()) { it.store.indexUrl }
        val report = Report(
            items = plan.toInstall.map { Item(it.pkgName, it.name, InstallStep.Pending) },
            inactive = plan.inactive,
            outdated = plan.outdated,
            unavailable = plan.unavailable,
            hiddenCount = plan.hiddenCount,
            unreadableStores = stores.filterNot { it.indexUrl in listedStores }.map { it.name },
        )

        state.value = State.Installing(report)
        installSequentially(
            extensions = plan.toInstall,
            install = ::installOrSkip,
            cancelInstall = extensionManager::cancelInstallUpdateExtension,
            onStep = ::setStep,
        )
        state.update { current -> if (current is State.Installing) State.Done(current.report) else current }
    }

    private fun installOrSkip(extension: Extension.Available): Flow<InstallStep> = flow {
        if (basePreferences.extensionInstaller.get() != BasePreferences.ExtensionInstaller.PRIVATE) {
            // Android blocks the prompts and services that an app starts while it isn't on screen
            ProcessLifecycleOwner.get().lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
        }
        val skipped = skipRequests
            .filter { it == extension.pkgName }
            .map {
                extensionManager.cancelInstallUpdateExtension(extension)
                InstallStep.Idle
            }
        emitAll(merge(extensionManager.installExtension(extension), skipped))
    }

    /**
     * What is on the device decides: some installers report a finished install as canceled, and a prompt can still be
     * approved after a skip or a stop.
     */
    private fun Report.settled() = copy(
        items = items.map { item ->
            val gaveUp = item.step == InstallStep.Idle || item.step == InstallStep.Error
            if (gaveUp && item.pkgName in installedPkgs.value) item.copy(step = InstallStep.Installed) else item
        },
    )

    /**
     * On the same phone the other variant's extensions are already here, untrusted until their store's key is known.
     * That reload runs on its own, so without waiting for it they'd be reported as inactive.
     */
    private suspend fun awaitExtensionsTrustedBy(stores: List<ExtensionStore>) {
        val keys = stores.mapTo(HashSet()) { it.signingKey }
        withTimeoutOrNull(5.seconds) {
            extensionManager.notLoadedExtensionsFlow.first { extensions ->
                extensions.none { extension ->
                    extension.reason is Extension.NotLoaded.Reason.Untrusted && extension.signatures.any { it in keys }
                }
            }
        }
    }

    private fun setStep(extension: Extension.Available, step: InstallStep) {
        state.update { current ->
            if (current !is State.Installing) return@update current
            val items = current.report.items.map { item ->
                if (item.pkgName == extension.pkgName) item.copy(step = step) else item
            }
            State.Installing(current.report.copy(items = items).settled())
        }
    }

    private fun planFor(listings: Flow<List<Extension.Available>>): Flow<MissingExtensionsPlan> {
        val device = combine(
            getLibraryManga.subscribe(),
            profileManager.state,
            sourceManager.sources,
            extensionManager.loadedExtensionsFlow,
            extensionManager.notLoadedExtensionsFlow,
        ) { library, profiles, sources, loaded, notLoaded ->
            // A just loaded extension can be a moment ahead of its sources being registered
            val sourceIds = sources.mapTo(HashSet()) { it.id }
            loaded.forEach { extension -> extension.sources.mapTo(sourceIds) { it.id } }
            val stubNames = sourceManager.getStubSources().associate { it.id to it.name }
            val missing = analyzeMissingLibrarySources(
                libraryManga = library.filter { profiles.isMangaVisible(it.categories) }.map { it.manga },
                isSourceInstalled = { it in sourceIds },
                resolveSourceName = { stubNames[it].orEmpty() },
            )
            Device(missingSources = missing.groups, installed = loaded + notLoaded)
        }
        val peerExtensions = syncPreferences.lastSyncAtMs.changes()
            .map { syncDb.getPeerInstalledExtensions().values.flatten() }

        return combine(
            device,
            peerExtensions,
            listings,
            sourcePreferences.enabledContentWarnings.changes(),
        ) { current, peers, available, contentWarnings ->
            planMissingExtensions(
                missingSources = current.missingSources,
                peerExtensions = peers,
                installed = current.installed,
                listings = available,
                enabledContentWarnings = contentWarnings,
            )
        }
            .flowOn(Dispatchers.Default)
    }

    private data class Device(
        val missingSources: List<MissingSourceGroup>,
        val installed: List<Extension.Installed>,
    )

    /** [step] is [InstallStep.Idle] once the install was declined or stopped. */
    data class Item(
        val pkgName: String,
        val name: String,
        val step: InstallStep,
    )

    data class Report(
        val items: List<Item>,
        val inactive: List<String>,
        val outdated: List<String>,
        val unavailable: List<String>,
        val hiddenCount: Int,
        val unreadableStores: List<String>,
    ) {
        val isEmpty: Boolean
            get() = items.isEmpty() && inactive.isEmpty() && outdated.isEmpty() && unavailable.isEmpty() &&
                hiddenCount == 0 && unreadableStores.isEmpty()
    }

    sealed interface State {
        data object Closed : State
        data object NeedsPermission : State
        data object Checking : State
        data class Installing(val report: Report) : State
        data class Done(val report: Report) : State
        data object Failed : State
    }
}
