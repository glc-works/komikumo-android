package mihon.feature.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import mihon.sync.config.SyncCredentialStore
import mihon.sync.engine.PrivateProfileDirectory
import mihon.sync.engine.PrivateProfileInfo
import mihon.sync.engine.SyncEngine
import mihon.sync.engine.SyncProfileScopeHolder
import mihon.sync.remote.SyncStorageFactory
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class ProfilesViewModel(
    val profileManager: ProfileManager,
    val profileTransferManager: ProfileTransferManager,
    private val credentialStore: SyncCredentialStore,
    private val syncProfileScopeHolder: SyncProfileScopeHolder,
    private val getCategories: GetCategories,
    private val createCategoryWithName: CreateCategoryWithName,
    private val syncStorageFactory: SyncStorageFactory,
    private val syncEngine: SyncEngine,
) : ViewModel() {

    val profileState: StateFlow<ProfileState> = profileManager.state
    val scopeRevision: StateFlow<Long> = syncProfileScopeHolder.revision

    val userCategories: StateFlow<List<Category>> = combine(
        getCategories.subscribe(),
        profileManager.state,
    ) { list, _ ->
        val hiddenLockedCategories = profileManager.lockedProtectedCategoryIds()
        list.filter { !it.isSystemCategory && it.id !in hiddenLockedCategories }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun hasE2ePassphrase(profileId: String): Boolean {
        if (profileId == DEFAULT_PROFILE_ID) return false
        return credentialStore.hasSecret(SyncCredentialStore.profileE2eKey(profileId))
    }

    fun deleteProfile(profileId: String): Result<Unit> {
        return profileManager.deleteProfile(profileId).onSuccess {
            credentialStore.remove(SyncCredentialStore.profileE2eKey(profileId))
            credentialStore.setProfileE2eDisabledAt(profileId, null)
            syncProfileScopeHolder.notifyChanged()
        }
    }

    fun isSyncConnected(): Boolean = syncStorageFactory.currentStorage() != null

    /** Private profiles uploaded by other devices that [passphrase] opens and this device doesn't have yet. */
    suspend fun findPrivateProfiles(passphrase: String): Result<List<PrivateProfileInfo>> = try {
        val storage = checkNotNull(syncStorageFactory.currentStorage()) { "Sync is not connected" }
        val found = PrivateProfileDirectory(storage).find(passphrase.trim())
        val registry = profileManager.state.value.registry
        Result.success(found.filter { registry.findById(it.profileId) == null })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** Adds a profile returned by [findPrivateProfiles] and opens it, which starts its first download. */
    suspend fun addFoundProfile(info: PrivateProfileInfo, passphrase: String, pin: String): Result<ProfileConfig> {
        val leftoverCategoryIds = syncEngine.prepareProfileReturn(info.profileId) -
            profileManager.state.value.claimedCustomCategoryIds
        return saveProfile(
            editingProfileId = null,
            displayName = info.displayName,
            customProfileId = info.profileId,
            authPolicy = ProfileAuthPolicy.BIOMETRIC_OR_PIN,
            pin = pin,
            e2ePassphrase = passphrase,
            clearE2ePassphrase = false,
            isHidden = info.isHidden,
            isNsfwVault = info.isNsfwVault,
            forceSecureScreen = true,
            autoLockOnBackground = true,
            selectedCategoryIds = leftoverCategoryIds,
            autoCreateCategory = false,
        ).onSuccess {
            withContext(Dispatchers.Default) { profileManager.unlockByPin(pin) }
        }
    }

    suspend fun saveProfile(
        editingProfileId: String?,
        displayName: String,
        customProfileId: String?,
        authPolicy: ProfileAuthPolicy,
        pin: String?,
        e2ePassphrase: String?,
        clearE2ePassphrase: Boolean,
        isHidden: Boolean,
        isNsfwVault: Boolean,
        forceSecureScreen: Boolean,
        autoLockOnBackground: Boolean,
        selectedCategoryIds: Set<Long>,
        autoCreateCategory: Boolean,
    ): Result<ProfileConfig> = withContext(Dispatchers.Default) {
        val finalCategoryIds = selectedCategoryIds.toMutableSet()
        val cleanPassphrase = if (clearE2ePassphrase) "" else e2ePassphrase?.trim().orEmpty()
        val cleanCustomId = customProfileId?.trim()?.takeIf { it.isNotEmpty() }
        var pendingNewProfileId: String? = null
        var wroteNewProfileSecret = false

        if (editingProfileId == null) {
            val validation = profileManager.validateNewProfile(
                displayName = displayName,
                authPolicy = authPolicy,
                pin = pin,
                isHidden = isHidden,
                customProfileId = cleanCustomId,
            )
            if (validation.isFailure) {
                return@withContext Result.failure(validation.exceptionOrNull()!!)
            }
            val newId = cleanCustomId ?: profileManager.generateProfileId()
            pendingNewProfileId = newId
            if (cleanPassphrase.isNotEmpty()) {
                val secretWrite = runCatching {
                    credentialStore.putSecret(SyncCredentialStore.profileE2eKey(newId), cleanPassphrase)
                }
                if (secretWrite.isFailure) {
                    return@withContext Result.failure(secretWrite.exceptionOrNull()!!)
                }
                wroteNewProfileSecret = true
            }
        }
        if (editingProfileId == null && autoCreateCategory) {
            val cleanName = displayName.trim()
            if (cleanName.isNotEmpty()) {
                val beforeIds = getCategories.await().mapTo(HashSet()) { it.id }
                when (val createResult = createCategoryWithName.await(cleanName)) {
                    CreateCategoryWithName.Result.Success -> {
                        val after = getCategories.await()
                        val created = after.firstOrNull { it.id !in beforeIds && !it.isSystemCategory }
                            ?: after.firstOrNull {
                                it.name.equals(cleanName, ignoreCase = true) && !it.isSystemCategory
                            }
                        if (created != null) {
                            finalCategoryIds += created.id
                        }
                    }
                    is CreateCategoryWithName.Result.InternalError -> {
                        if (wroteNewProfileSecret && pendingNewProfileId != null) {
                            credentialStore.remove(SyncCredentialStore.profileE2eKey(pendingNewProfileId))
                        }
                        return@withContext Result.failure(createResult.error)
                    }
                }
            }
        }

        val savedResult = if (editingProfileId == null) {
            profileManager.createProfile(
                displayName = displayName,
                authPolicy = authPolicy,
                pin = pin,
                isHidden = isHidden,
                isNsfwVault = isNsfwVault,
                forceSecureScreen = forceSecureScreen,
                autoLockOnBackground = autoLockOnBackground,
                categoryIds = finalCategoryIds,
                profileId = requireNotNull(pendingNewProfileId),
            )
        } else {
            profileManager.updateProfile(
                profileId = editingProfileId,
                displayName = displayName,
                authPolicy = authPolicy,
                newPin = pin,
                isHidden = isHidden,
                isNsfwVault = isNsfwVault,
                forceSecureScreen = forceSecureScreen,
                autoLockOnBackground = autoLockOnBackground,
                categoryIds = finalCategoryIds,
            )
        }

        if (savedResult.isFailure) {
            if (wroteNewProfileSecret && pendingNewProfileId != null) {
                credentialStore.remove(SyncCredentialStore.profileE2eKey(pendingNewProfileId))
            }
            return@withContext savedResult
        }

        val saved = savedResult.getOrThrow()
        if (editingProfileId != null && !saved.isDefault) {
            if (clearE2ePassphrase) {
                credentialStore.remove(SyncCredentialStore.profileE2eKey(saved.profileId))
                credentialStore.setProfileE2eDisabledAt(saved.profileId, System.currentTimeMillis())
                syncProfileScopeHolder.notifyChanged()
            } else if (cleanPassphrase.isNotEmpty()) {
                val secretWrite = runCatching {
                    credentialStore.putSecret(SyncCredentialStore.profileE2eKey(saved.profileId), cleanPassphrase)
                }
                if (secretWrite.isFailure) {
                    return@withContext Result.failure(secretWrite.exceptionOrNull()!!)
                }
                credentialStore.setProfileE2eDisabledAt(saved.profileId, null)
                syncProfileScopeHolder.notifyChanged()
            }
        } else if (wroteNewProfileSecret) {
            credentialStore.setProfileE2eDisabledAt(saved.profileId, null)
            syncProfileScopeHolder.notifyChanged()
        }
        Result.success(saved)
    }
}
