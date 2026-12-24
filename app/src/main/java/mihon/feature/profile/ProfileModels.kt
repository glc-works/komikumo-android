package mihon.feature.profile

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

const val DEFAULT_PROFILE_ID = "default"
const val MIN_PROFILE_PIN_LENGTH = 4
const val MAX_PROFILE_PIN_LENGTH = 12

@Serializable
enum class ProfileAuthPolicy {
    NONE,
    BIOMETRIC_OR_DEVICE,
    APP_PIN,
    BIOMETRIC_OR_PIN,
}

@Immutable
@Serializable
data class ProfileConfig(
    val profileId: String,
    val displayName: String,
    val authPolicy: ProfileAuthPolicy = ProfileAuthPolicy.NONE,
    val isHidden: Boolean = false,
    val isNsfwVault: Boolean = false,
    val forceSecureScreen: Boolean = false,
    val autoLockOnBackground: Boolean = true,
    val categoryIds: Set<Long> = emptySet(),
    /** Salted PBKDF2-HMAC-SHA256 hash. Raw PINs are never persisted. */
    val pinHash: String? = null,
) {
    val isDefault: Boolean
        get() = profileId == DEFAULT_PROFILE_ID

    val requiresAuth: Boolean
        get() = authPolicy != ProfileAuthPolicy.NONE

    /** Titles in vault, hidden and locked profiles never go to the community catalog. */
    val allowsCommunityCatalog: Boolean
        get() = !isNsfwVault && !isHidden && !requiresAuth

    val supportsPin: Boolean
        get() = !pinHash.isNullOrBlank() &&
            (authPolicy == ProfileAuthPolicy.APP_PIN || authPolicy == ProfileAuthPolicy.BIOMETRIC_OR_PIN)

    val supportsBiometric: Boolean
        get() = authPolicy == ProfileAuthPolicy.BIOMETRIC_OR_DEVICE ||
            authPolicy == ProfileAuthPolicy.BIOMETRIC_OR_PIN

    /**
     * Sync v1 remote prefix compatible with `msync-core`
     * (`devices` for default, `profiles/<id>/devices` for custom).
     */
    val syncDevicesPrefix: String
        get() = if (isDefault) "devices" else "profiles/$profileId/devices"

    companion object {
        fun defaultProfile(displayName: String = "Main"): ProfileConfig = ProfileConfig(
            profileId = DEFAULT_PROFILE_ID,
            displayName = displayName,
            authPolicy = ProfileAuthPolicy.NONE,
            isHidden = false,
            isNsfwVault = false,
            forceSecureScreen = false,
            autoLockOnBackground = false,
            categoryIds = emptySet(),
            pinHash = null,
        )
    }
}

@Immutable
@Serializable
data class ProfileRegistry(
    val profiles: List<ProfileConfig> = listOf(ProfileConfig.defaultProfile()),
) {
    fun findById(profileId: String): ProfileConfig? = profiles.firstOrNull { it.profileId == profileId }

    fun visibleProfiles(): List<ProfileConfig> = profiles.filterNot { it.isHidden }

    /** All category IDs claimed by any non-default profile. */
    fun claimedCustomCategoryIds(): Set<Long> = buildSet {
        for (profile in profiles) {
            if (!profile.isDefault) {
                addAll(profile.categoryIds)
            }
        }
    }
}

@Immutable
data class ProfileState(
    val registry: ProfileRegistry = ProfileRegistry(),
    val activeProfileId: String = DEFAULT_PROFILE_ID,
) {
    val activeProfile: ProfileConfig
        get() = registry.findById(activeProfileId)
            ?: registry.findById(DEFAULT_PROFILE_ID)
            ?: ProfileConfig.defaultProfile()

    val visibleProfiles: List<ProfileConfig>
        get() = registry.visibleProfiles()

    val claimedCustomCategoryIds: Set<Long>
        get() = registry.claimedCustomCategoryIds()

    val hasMultipleProfiles: Boolean
        get() = registry.profiles.size > 1

    /**
     * Profiles that can be offered as an explicit target when creating a category:
     * all non-hidden profiles plus the currently active profile if it is an unlocked stealth profile.
     * Inactive hidden/stealth profiles are never included.
     */
    fun selectableTargetProfiles(): List<ProfileConfig> = buildList {
        addAll(visibleProfiles)
        val active = activeProfile
        if (active.isHidden && none { it.profileId == active.profileId }) {
            add(active)
        }
    }

    /**
     * Strict fail-closed category visibility check:
     * - Default profile sees all categories NOT claimed by any custom profile.
     * - Custom profile sees ONLY its own assigned categories.
     */
    fun isCategoryVisible(categoryId: Long): Boolean {
        val active = activeProfile
        return if (active.isDefault) {
            categoryId !in claimedCustomCategoryIds
        } else {
            categoryId in active.categoryIds
        }
    }

    /**
     * Strict fail-closed manga visibility check across Library, History, and Updates:
     * - Default profile hides any manga that belongs to ANY claimed custom profile category.
     * - Custom profile shows ONLY manga belonging to at least one of its own assigned categories.
     */
    fun isMangaVisible(mangaCategoryIds: Collection<Long>): Boolean {
        val active = activeProfile
        return if (active.isDefault) {
            val claimed = claimedCustomCategoryIds
            claimed.isEmpty() || mangaCategoryIds.none { it in claimed }
        } else {
            active.categoryIds.isNotEmpty() && mangaCategoryIds.any { it in active.categoryIds }
        }
    }
}
