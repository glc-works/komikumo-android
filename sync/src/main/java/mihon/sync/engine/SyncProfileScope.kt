package mihon.sync.engine

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Active profile isolation & E2E sync scope supplied by `:app` to `:sync` without coupling `:sync` to UI models.
 *
 * - Default profile syncs under `devices/<deviceId>/` (backward-compatible) while excluding categories owned
 *   by custom private profiles so private vault titles never leak to unencrypted cloud storage.
 * - Custom profiles sync under `profiles/<profileId>/devices/<deviceId>/` and optionally encrypt snapshots
 *   with [mihon.sync.crypto.SyncE2eCipher] (`MSE2`).
 */
data class SyncProfileScope(
    val profileId: String = DEFAULT_PROFILE_ID,
    val displayName: String = "Main",
    val devicesPrefix: String = "devices",
    val categoryIds: Set<Long> = emptySet(),
    val claimedCustomCategoryIds: Set<Long> = emptySet(),
    val e2ePassphrase: String? = null,
    val e2eConfigured: Boolean = !e2ePassphrase.isNullOrEmpty(),
    val e2eDisabledAtMs: Long? = null,
    val isNsfwVault: Boolean = false,
    val isHidden: Boolean = false,
) {
    val isDefault: Boolean
        get() = profileId == DEFAULT_PROFILE_ID

    val isE2eEnabled: Boolean
        get() = !isDefault && (e2eConfigured || !e2ePassphrase.isNullOrEmpty())

    /** Categories owned by OTHER custom profiles that this sync scope must never mutate or delete. */
    val protectedOtherProfileCategoryIds: Set<Long>
        get() = if (isDefault) claimedCustomCategoryIds else claimedCustomCategoryIds - categoryIds

    fun isCategoryInScope(categoryId: Long): Boolean {
        return if (isDefault) {
            categoryId !in claimedCustomCategoryIds
        } else {
            categoryId in categoryIds
        }
    }

    fun isMangaInScope(mangaCategoryIds: Collection<Long>): Boolean {
        return if (isDefault) {
            claimedCustomCategoryIds.isEmpty() || mangaCategoryIds.none { it in claimedCustomCategoryIds }
        } else {
            categoryIds.isNotEmpty() && mangaCategoryIds.any { it in categoryIds }
        }
    }

    companion object {
        const val DEFAULT_PROFILE_ID = "default"
        val DEFAULT = SyncProfileScope()
    }
}

@Inject
@SingleIn(AppScope::class)
class SyncProfileScopeHolder {
    @Volatile
    private var provider: () -> SyncProfileScope = { SyncProfileScope.DEFAULT }

    @Volatile
    private var onCategoriesPulledCallback: ((profileId: String, categoryIds: Set<Long>) -> Unit)? = null

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun setProvider(scopeProvider: () -> SyncProfileScope) {
        provider = scopeProvider
    }

    fun setOnCategoriesPulled(callback: (profileId: String, categoryIds: Set<Long>) -> Unit) {
        onCategoriesPulledCallback = callback
    }

    fun notifyCategoriesPulled(profileId: String, categoryIds: Set<Long>) {
        if (profileId == SyncProfileScope.DEFAULT_PROFILE_ID || categoryIds.isEmpty()) return
        onCategoriesPulledCallback?.invoke(profileId, categoryIds)
        notifyChanged()
    }

    fun notifyChanged() {
        _revision.value += 1L
    }

    fun currentScope(): SyncProfileScope = provider()
}
