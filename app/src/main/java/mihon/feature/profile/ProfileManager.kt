package mihon.feature.profile

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages unlimited local profiles, stealth PIN routing, and automatic background locking.
 * Always cold-starts on the safe [DEFAULT_PROFILE_ID] profile so a process restart never leaks a private vault.
 */
@Inject
@SingleIn(AppScope::class)
class ProfileManager(
    preferenceStore: PreferenceStore,
    private val json: Json,
) {
    private val registryPref = preferenceStore.getString(PREF_REGISTRY_KEY, "")
    private val backgroundEpoch = AtomicLong(0L)

    private val _state = MutableStateFlow(
        ProfileState(
            registry = loadRegistry(),
            activeProfileId = DEFAULT_PROFILE_ID,
        ),
    )
    val state: StateFlow<ProfileState> = _state.asStateFlow()

    val activeProfile: ProfileConfig
        get() = _state.value.activeProfile

    @Synchronized
    fun validateCustomProfileId(rawId: String): Result<String> = runCatching {
        val trimmed = rawId.trim()
        require(trimmed.length in 3..64) {
            "Sync Namespace ID must be 3-64 characters"
        }
        require(!trimmed.equals(DEFAULT_PROFILE_ID, ignoreCase = true)) {
            "Sync Namespace ID cannot be '$DEFAULT_PROFILE_ID'"
        }
        require(trimmed.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }) {
            "Sync Namespace ID may only contain ASCII letters, digits, '_' or '-'"
        }
        require(_state.value.registry.findById(trimmed) == null) {
            "Sync Namespace ID is already in use"
        }
        trimmed
    }

    @Synchronized
    fun validateNewProfile(
        displayName: String,
        authPolicy: ProfileAuthPolicy,
        pin: String?,
        isHidden: Boolean,
        customProfileId: String? = null,
    ): Result<Unit> = runCatching {
        val cleanName = displayName.trim()
        require(cleanName.isNotEmpty()) { "Profile name cannot be blank" }

        val customId = customProfileId?.trim().orEmpty()
        if (customId.isNotEmpty()) {
            validateCustomProfileId(customId).getOrThrow()
        }

        val effectivePolicy = resolveEffectivePolicy(authPolicy, isHidden)
        val needsPin = effectivePolicy == ProfileAuthPolicy.APP_PIN ||
            effectivePolicy == ProfileAuthPolicy.BIOMETRIC_OR_PIN ||
            isHidden
        if (needsPin) {
            val rawPin = requireNotNull(pin?.trim()) { "PIN is required for PIN-protected or stealth profiles" }
            require(PinHasher.isValidPin(rawPin)) {
                "PIN must be $MIN_PROFILE_PIN_LENGTH-$MAX_PROFILE_PIN_LENGTH digits"
            }
            require(findMatchingPinProfile(_state.value.registry.profiles, rawPin, excludeProfileId = null) == null) {
                "PIN is already used by another profile"
            }
        }
    }

    fun generateProfileId(): String = "prof_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    @Synchronized
    fun createProfile(
        displayName: String,
        authPolicy: ProfileAuthPolicy,
        pin: String? = null,
        isHidden: Boolean = false,
        isNsfwVault: Boolean = false,
        forceSecureScreen: Boolean = isNsfwVault || isHidden || authPolicy != ProfileAuthPolicy.NONE,
        autoLockOnBackground: Boolean = authPolicy != ProfileAuthPolicy.NONE,
        categoryIds: Set<Long> = emptySet(),
        profileId: String? = null,
    ): Result<ProfileConfig> = runCatching {
        validateNewProfile(displayName, authPolicy, pin, isHidden, customProfileId = profileId).getOrThrow()
        val cleanName = displayName.trim()
        val effectivePolicy = resolveEffectivePolicy(authPolicy, isHidden)
        val needsPin = effectivePolicy == ProfileAuthPolicy.APP_PIN ||
            effectivePolicy == ProfileAuthPolicy.BIOMETRIC_OR_PIN ||
            isHidden
        val hashedPin = if (needsPin) PinHasher.hash(requireNotNull(pin).trim()) else null

        val id = profileId?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { validateCustomProfileId(it).getOrThrow() }
            ?: generateProfileId()
        val sanitizedCategoryIds = categoryIds.filter { it != 0L }.toSet()
        val lockedCategories = lockedProtectedCategoryIds(excludeProfileId = null)
        require(sanitizedCategoryIds.none { it in lockedCategories }) {
            "Cannot assign categories owned by a locked profile"
        }

        val created = ProfileConfig(
            profileId = id,
            displayName = cleanName,
            authPolicy = effectivePolicy,
            isHidden = isHidden,
            isNsfwVault = isNsfwVault,
            forceSecureScreen = forceSecureScreen,
            autoLockOnBackground = if (effectivePolicy == ProfileAuthPolicy.NONE) false else autoLockOnBackground,
            categoryIds = sanitizedCategoryIds,
            pinHash = hashedPin,
        )

        val updatedProfiles = _state.value.registry.profiles.map { existing ->
            if (existing.isDefault || sanitizedCategoryIds.isEmpty()) {
                existing
            } else {
                existing.copy(categoryIds = existing.categoryIds - sanitizedCategoryIds)
            }
        } + created

        persistRegistry(ProfileRegistry(updatedProfiles))
        created
    }

    @Synchronized
    fun updateProfile(
        profileId: String,
        displayName: String,
        authPolicy: ProfileAuthPolicy,
        newPin: String? = null,
        isHidden: Boolean,
        isNsfwVault: Boolean,
        forceSecureScreen: Boolean,
        autoLockOnBackground: Boolean,
        categoryIds: Set<Long>,
    ): Result<ProfileConfig> = runCatching {
        val current = _state.value.registry.findById(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")
        val cleanName = displayName.trim()
        require(cleanName.isNotEmpty()) { "Profile name cannot be blank" }

        if (current.isDefault) {
            val updated = current.copy(
                displayName = cleanName,
                forceSecureScreen = forceSecureScreen,
            )
            val updatedProfiles = _state.value.registry.profiles.map {
                if (it.profileId == profileId) updated else it
            }
            persistRegistry(ProfileRegistry(updatedProfiles))
            return@runCatching updated
        }

        require(!current.requiresAuth || _state.value.activeProfileId == profileId) {
            "Unlock this profile before editing it"
        }

        val effectivePolicy = resolveEffectivePolicy(authPolicy, isHidden)
        val needsPin = effectivePolicy == ProfileAuthPolicy.APP_PIN ||
            effectivePolicy == ProfileAuthPolicy.BIOMETRIC_OR_PIN ||
            isHidden
        val trimmedNewPin = newPin?.trim().orEmpty()
        val finalPinHash = when {
            !needsPin -> null
            trimmedNewPin.isNotEmpty() -> {
                require(PinHasher.isValidPin(trimmedNewPin)) {
                    "PIN must be $MIN_PROFILE_PIN_LENGTH-$MAX_PROFILE_PIN_LENGTH digits"
                }
                val dup = findMatchingPinProfile(
                    _state.value.registry.profiles,
                    trimmedNewPin,
                    excludeProfileId = profileId,
                )
                require(dup == null) { "PIN is already used by another profile" }
                PinHasher.hash(trimmedNewPin)
            }
            !current.pinHash.isNullOrBlank() -> current.pinHash
            else -> throw IllegalArgumentException("PIN is required for PIN-protected or stealth profiles")
        }

        val sanitizedCategoryIds = categoryIds.filter { it != 0L }.toSet()
        val lockedCategories = lockedProtectedCategoryIds(excludeProfileId = profileId)
        require(sanitizedCategoryIds.none { it in lockedCategories }) {
            "Cannot assign categories owned by a locked profile"
        }

        val updated = current.copy(
            displayName = cleanName,
            authPolicy = effectivePolicy,
            isHidden = isHidden,
            isNsfwVault = isNsfwVault,
            forceSecureScreen = forceSecureScreen,
            autoLockOnBackground = if (effectivePolicy == ProfileAuthPolicy.NONE) false else autoLockOnBackground,
            categoryIds = sanitizedCategoryIds,
            pinHash = finalPinHash,
        )

        val updatedProfiles = _state.value.registry.profiles.map { existing ->
            when {
                existing.profileId == profileId -> updated
                existing.isDefault || sanitizedCategoryIds.isEmpty() -> existing
                else -> existing.copy(categoryIds = existing.categoryIds - sanitizedCategoryIds)
            }
        }
        persistRegistry(ProfileRegistry(updatedProfiles))
        updated
    }

    @Synchronized
    fun deleteProfile(profileId: String): Result<Unit> = runCatching {
        require(profileId != DEFAULT_PROFILE_ID) { "Default profile cannot be deleted" }
        val existing = _state.value.registry.findById(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")
        require(!existing.requiresAuth || _state.value.activeProfileId == profileId) {
            "Unlock this profile before deleting it"
        }
        val remaining = _state.value.registry.profiles.filterNot { it.profileId == existing.profileId }
        val nextActive = if (_state.value.activeProfileId == profileId) {
            DEFAULT_PROFILE_ID
        } else {
            _state.value.activeProfileId
        }
        persistRegistry(ProfileRegistry(remaining), activeProfileId = nextActive)
    }

    /**
     * Attaches newly pulled remote category IDs to [profileId] during a custom profile sync without
     * stealing categories already owned by other custom profiles.
     */
    @Synchronized
    fun attachCategoriesToProfile(profileId: String, categoryIds: Set<Long>) {
        if (profileId == DEFAULT_PROFILE_ID || categoryIds.isEmpty()) return
        val profiles = _state.value.registry.profiles
        val target = profiles.find { it.profileId == profileId } ?: return
        val claimedByOthers = buildSet {
            for (other in profiles) {
                if (!other.isDefault && other.profileId != profileId) {
                    addAll(other.categoryIds)
                }
            }
        }
        val toAdd = categoryIds.filter { it > 0L && it !in claimedByOthers }
        if (toAdd.isEmpty() || target.categoryIds.containsAll(toAdd)) return
        val updated = profiles.map { existing ->
            if (existing.profileId == profileId) {
                existing.copy(categoryIds = existing.categoryIds + toAdd)
            } else {
                existing
            }
        }
        persistRegistry(ProfileRegistry(updated))
    }

    /** Removes a deleted category ID from any custom profile that previously claimed it. */
    @Synchronized
    fun detachCategory(categoryId: Long) {
        if (categoryId <= 0L) return
        val profiles = _state.value.registry.profiles
        if (profiles.none { !it.isDefault && categoryId in it.categoryIds }) return
        val updated = profiles.map { existing ->
            if (!existing.isDefault && categoryId in existing.categoryIds) {
                existing.copy(categoryIds = existing.categoryIds - categoryId)
            } else {
                existing
            }
        }
        persistRegistry(ProfileRegistry(updated))
    }

    /** Switches directly to a profile whose [ProfileConfig.authPolicy] is [ProfileAuthPolicy.NONE]. */
    @Synchronized
    fun switchToOpenProfile(profileId: String): Result<ProfileConfig> = runCatching {
        val target = _state.value.registry.findById(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")
        require(!target.requiresAuth) { "Profile requires authentication" }
        _state.value = _state.value.copy(activeProfileId = target.profileId)
        target
    }

    /** Called strictly after OS biometric/device authentication succeeds for [profileId]. */
    @Synchronized
    fun activateAfterBiometric(profileId: String): Result<ProfileConfig> = runCatching {
        val target = _state.value.registry.findById(profileId)
            ?: throw IllegalArgumentException("Profile not found: $profileId")
        require(target.supportsBiometric) { "Profile does not allow biometric unlock" }
        _state.value = _state.value.copy(activeProfileId = target.profileId)
        target
    }

    /**
     * Resolves a visible or stealth profile matching [pin] without switching the active session.
     * Used when choosing a hidden/locked destination profile for moving manga and reading history.
     */
    fun verifyProfileByPin(pin: String): ProfileConfig? {
        val candidate = pin.trim()
        if (candidate.isEmpty()) return null
        val snapshot = _state.value.registry.profiles
        val matched = findMatchingPinProfile(snapshot, candidate, excludeProfileId = null) ?: return null
        return _state.value.registry.findById(matched.profileId)
    }

    /**
     * Unlocks any visible or stealth hidden profile matching [pin].
     * Evaluates every PIN-enabled profile without short-circuiting so timing does not leak stealth profiles,
     * and aborts activation if the app went to background while PBKDF2 verification was running.
     */
    fun unlockByPin(pin: String): ProfileConfig? {
        val candidate = pin.trim()
        if (candidate.isEmpty()) return null
        val startEpoch = backgroundEpoch.get()
        val snapshot = _state.value.registry.profiles
        val matched = findMatchingPinProfile(snapshot, candidate, excludeProfileId = null) ?: return null
        synchronized(this) {
            if (backgroundEpoch.get() != startEpoch) return null
            val current = _state.value.registry.findById(matched.profileId) ?: return null
            if (current.pinHash != matched.pinHash) return null
            _state.value = _state.value.copy(activeProfileId = current.profileId)
            return current
        }
    }

    @Synchronized
    fun lockToDefault(): Boolean {
        if (_state.value.activeProfileId == DEFAULT_PROFILE_ID) return false
        _state.value = _state.value.copy(activeProfileId = DEFAULT_PROFILE_ID)
        return true
    }

    @Synchronized
    fun onAppBackground(): Boolean {
        backgroundEpoch.incrementAndGet()
        val active = _state.value.activeProfile
        if (!active.isDefault && active.autoLockOnBackground && active.requiresAuth) {
            _state.value = _state.value.copy(activeProfileId = DEFAULT_PROFILE_ID)
            return true
        }
        return false
    }

    /** Category IDs owned by protected (PIN/biometric/stealth) profiles that are NOT currently active. */
    fun lockedProtectedCategoryIds(excludeProfileId: String? = null): Set<Long> {
        val currentState = _state.value
        return buildSet {
            for (profile in currentState.registry.profiles) {
                if (profile.isDefault || profile.profileId == excludeProfileId) continue
                if (profile.requiresAuth && profile.profileId != currentState.activeProfileId) {
                    addAll(profile.categoryIds)
                }
            }
        }
    }

    private fun resolveEffectivePolicy(authPolicy: ProfileAuthPolicy, isHidden: Boolean): ProfileAuthPolicy {
        return if (
            isHidden &&
            authPolicy != ProfileAuthPolicy.APP_PIN &&
            authPolicy != ProfileAuthPolicy.BIOMETRIC_OR_PIN
        ) {
            ProfileAuthPolicy.APP_PIN
        } else {
            authPolicy
        }
    }

    private fun findMatchingPinProfile(
        profiles: List<ProfileConfig>,
        pin: String,
        excludeProfileId: String?,
    ): ProfileConfig? {
        var matched: ProfileConfig? = null
        for (profile in profiles) {
            if (profile.profileId == excludeProfileId) continue
            if (!profile.supportsPin) continue
            if (PinHasher.verify(pin, profile.pinHash)) {
                matched = profile
            }
        }
        return matched
    }

    private fun persistRegistry(
        registry: ProfileRegistry,
        activeProfileId: String = _state.value.activeProfileId,
    ) {
        val normalized = ensureDefaultProfile(registry)
        val safeActive = if (normalized.findById(activeProfileId) != null) activeProfileId else DEFAULT_PROFILE_ID
        registryPref.set(json.encodeToString(ProfileRegistry.serializer(), normalized))
        _state.value = ProfileState(registry = normalized, activeProfileId = safeActive)
    }

    private fun loadRegistry(): ProfileRegistry {
        val raw = registryPref.get()
        if (raw.isBlank()) return ProfileRegistry()
        val decoded = runCatching {
            json.decodeFromString(ProfileRegistry.serializer(), raw)
        }.getOrElse { ProfileRegistry() }
        return ensureDefaultProfile(decoded)
    }

    private fun ensureDefaultProfile(registry: ProfileRegistry): ProfileRegistry {
        val hasDefault = registry.profiles.any { it.isDefault }
        return if (hasDefault) {
            registry
        } else {
            registry.copy(profiles = listOf(ProfileConfig.defaultProfile()) + registry.profiles)
        }
    }

    companion object {
        private const val PREF_REGISTRY_KEY = "msync_profile_registry_v1"
    }
}
