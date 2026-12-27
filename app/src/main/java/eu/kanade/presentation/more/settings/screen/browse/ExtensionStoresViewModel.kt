package eu.kanade.presentation.more.settings.screen.browse

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import mihon.domain.extension.interactor.AddExtensionStore
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.interactor.RemoveExtensionStore
import mihon.domain.extension.interactor.UpdateExtensionStores
import mihon.domain.extension.model.ExtensionStore
import mihon.feature.portable.PortableExtensionAdapter.toExtensionStore
import mihon.feature.portable.PortablePluginManager
import mihon.feature.portable.PortableRepoFormat
import kotlin.time.Duration.Companion.seconds

sealed interface ExtensionStoreUiEvent {
    data class OpenSourceReady(val name: String) : ExtensionStoreUiEvent
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class ExtensionStoresViewModel(
    private val getExtensionStores: GetExtensionStores,
    private val addExtensionStore: AddExtensionStore,
    private val removeExtensionStore: RemoveExtensionStore,
    private val updateExtensionStores: UpdateExtensionStores,
    private val extensionManager: ExtensionManager,
    private val portablePluginManager: PortablePluginManager,
) : ViewModel() {

    private val dialog = MutableStateFlow<ExtensionStoreDialog?>(null)
    private val _events = MutableSharedFlow<ExtensionStoreUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<ExtensionStoreUiEvent> = _events.asSharedFlow()

    val state: StateFlow<ExtensionStoreScreenState> = combine(
        getExtensionStores.subscribe(),
        portablePluginManager.state,
        dialog,
    ) { stores, portableState, dialog ->
        val portableStores = portableState.repos.map { it.toExtensionStore() }
        val merged = buildList {
            if (BuildConfig.ALLOW_APK_EXTENSIONS) {
                addAll(stores)
            }
            addAll(portableStores)
        }
        ExtensionStoreScreenState.Success(stores = merged, dialog = dialog)
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5.seconds), ExtensionStoreScreenState.Loading)

    /**
     * Creates and adds a new repo, automatically detecting whether the URL is an APK extension
     * store, portable non-APK / WASM / Sandboxed JS repository, OPDS catalog, RSS/Atom feed,
     * or WebDAV archive directory.
     *
     * @param baseUrl The index or feed URL to add.
     */
    fun createRepo(baseUrl: String) {
        viewModelScope.launch {
            dialog.update {
                when (it) {
                    is ExtensionStoreDialog.Create -> it.copy(processing = true, errorMessage = null)
                    is ExtensionStoreDialog.Confirm -> it.copy(processing = true, errorMessage = null)
                    else -> it
                }
            }
            var handled = false
            try {
                val apkResult = if (BuildConfig.ALLOW_APK_EXTENSIONS && !looksLikeDirectOpenFormatUrl(baseUrl)) {
                    addExtensionStore(baseUrl)
                } else {
                    null
                }
                if (apkResult != null && apkResult.isSuccess) {
                    extensionManager.findAvailableExtensions()
                    dismissDialog()
                    handled = true
                    return@launch
                }

                val portableResult = portablePluginManager.addAndVerifyRepo(baseUrl)
                if (portableResult.isSuccess) {
                    val saved = portableResult.getOrNull()
                    if (saved != null && (
                            saved.format == PortableRepoFormat.OPDS_FEED ||
                                saved.format == PortableRepoFormat.RSS_FEED ||
                                saved.format == PortableRepoFormat.WEBDAV_REMOTE
                            )
                    ) {
                        _events.tryEmit(ExtensionStoreUiEvent.OpenSourceReady(saved.name))
                    }
                    dismissDialog()
                    handled = true
                    return@launch
                }

                val errorMsg = chooseCreateRepoError(
                    baseUrl = baseUrl,
                    apkError = apkResult?.exceptionOrNull()?.message,
                    portableError = portableResult.exceptionOrNull()?.message,
                )
                dialog.update {
                    when (it) {
                        is ExtensionStoreDialog.Create -> it.copy(
                            processing = false,
                            errorMessage = errorMsg,
                        )
                        is ExtensionStoreDialog.Confirm -> it.copy(
                            processing = false,
                            errorMessage = errorMsg,
                        )
                        else -> it
                    }
                }
                handled = true
            } finally {
                if (!handled) {
                    dialog.update {
                        when (it) {
                            is ExtensionStoreDialog.Create -> it.copy(processing = false)
                            is ExtensionStoreDialog.Confirm -> it.copy(processing = false)
                            else -> it
                        }
                    }
                }
            }
        }
    }

    /**
     * Refreshes information for each repository.
     */
    fun refreshRepos() {
        viewModelScope.launch(Dispatchers.IO) {
            if (BuildConfig.ALLOW_APK_EXTENSIONS) {
                updateExtensionStores()
            }
            portablePluginManager.refreshAllRepos()
        }
    }

    /**
     * Deletes the given repo from the database or portable store.
     */
    fun deleteRepo(baseUrl: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val isPortable = portablePluginManager.state.value.repos.any { it.indexUrl == baseUrl }
            if (isPortable) {
                portablePluginManager.removeRepo(baseUrl)
            } else {
                removeExtensionStore(baseUrl)
                extensionManager.findAvailableExtensions()
            }
        }
    }

    fun addFromDeeplink(storeIndexUrl: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val apkExists = getExtensionStores.get().any { it.indexUrl == storeIndexUrl }
            val portableExists = portablePluginManager.state.value.repos.any { it.indexUrl == storeIndexUrl }
            dialog.update {
                ExtensionStoreDialog.Confirm(
                    url = storeIndexUrl,
                    alreadyExists = apkExists || portableExists,
                )
            }
        }
    }

    fun showDialog(dialog: ExtensionStoreDialog) {
        this.dialog.update { dialog }
    }

    fun dismissDialog() {
        dialog.update { null }
    }

    companion object {
        internal fun looksLikeDirectOpenFormatUrl(rawUrl: String): Boolean {
            val lower = rawUrl.trim().lowercase()
            return lower.startsWith("webdavs://") ||
                lower.startsWith("webdav://") ||
                lower.startsWith("davs://") ||
                lower.startsWith("dav://") ||
                lower.startsWith("http://") ||
                lower.endsWith(".xml") ||
                lower.endsWith(".atom") ||
                lower.endsWith(".rss") ||
                lower.endsWith(".opds") ||
                lower.contains("/opds") ||
                lower.contains("/feed") ||
                lower.contains("/rss") ||
                lower.contains("/dav")
        }

        internal fun chooseCreateRepoError(
            baseUrl: String,
            apkError: String?,
            portableError: String?,
        ): String {
            val cleanPortable = portableError?.trim().orEmpty()
            val cleanApk = apkError?.trim().orEmpty()
            if (looksLikeDirectOpenFormatUrl(baseUrl) && cleanPortable.isNotEmpty()) {
                return cleanPortable
            }
            if (cleanPortable.isNotEmpty() && !baseUrl.trim().endsWith("index.min.json", ignoreCase = true)) {
                return cleanPortable
            }
            return cleanApk.ifEmpty { cleanPortable.ifEmpty { "unknown error" } }
        }
    }
}

sealed class ExtensionStoreDialog {
    data class Create(val processing: Boolean = false, val errorMessage: String? = null) : ExtensionStoreDialog()
    data class Delete(val store: ExtensionStore) : ExtensionStoreDialog()
    data class Confirm(
        val url: String,
        val alreadyExists: Boolean = false,
        val processing: Boolean = false,
        val errorMessage: String? = null,
    ) : ExtensionStoreDialog()
}

sealed class ExtensionStoreScreenState {

    @Immutable
    data object Loading : ExtensionStoreScreenState()

    @Immutable
    data class Success(
        val stores: List<ExtensionStore>,
        val dialog: ExtensionStoreDialog? = null,
    ) : ExtensionStoreScreenState() {

        val isEmpty: Boolean
            get() = stores.isEmpty()
    }
}
