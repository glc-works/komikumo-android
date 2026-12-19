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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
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
import kotlin.time.Duration.Companion.seconds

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
     * store or a portable non-APK / WASM plugin repository.
     *
     * @param baseUrl The index URL of the repo to add.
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
            val apkResult = if (BuildConfig.ALLOW_APK_EXTENSIONS) {
                addExtensionStore(baseUrl)
            } else {
                null
            }
            if (apkResult != null && apkResult.isSuccess) {
                extensionManager.findAvailableExtensions()
                dismissDialog()
                return@launch
            }

            val portableResult = portablePluginManager.addAndVerifyRepo(baseUrl)
            if (portableResult.isSuccess) {
                dismissDialog()
                return@launch
            }

            val errorMsg = if (BuildConfig.ALLOW_APK_EXTENSIONS) {
                apkResult?.exceptionOrNull()?.message
                    ?: portableResult.exceptionOrNull()?.message
                    ?: "unknown error"
            } else {
                portableResult.exceptionOrNull()?.message ?: "unknown error"
            }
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
