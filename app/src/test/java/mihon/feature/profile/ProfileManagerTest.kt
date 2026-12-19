package mihon.feature.profile

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class ProfileManagerTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `PinHasher hashes with unique random salts and rejects wrong or tampered values`() {
        val h1 = PinHasher.hash("2580")
        val h2 = PinHasher.hash("2580")
        h1 shouldNotBe h2
        PinHasher.verify("2580", h1).shouldBeTrue()
        PinHasher.verify("2580", h2).shouldBeTrue()
        PinHasher.verify("0000", h1).shouldBeFalse()
        PinHasher.verify("2580", "${h1}tamper").shouldBeFalse()
        PinHasher.isValidPin("123").shouldBeFalse()
        PinHasher.isValidPin("12ab").shouldBeFalse()
        PinHasher.isValidPin("123456").shouldBeTrue()
    }

    @Test
    fun `supports unlimited profiles, stealth PIN routing, duplicate PIN rejection, and cold-start safety`() {
        val store = StatefulStringPreferenceStore()
        val manager = ProfileManager(store, json)

        // Default profile exists initially
        manager.activeProfile.isDefault.shouldBeTrue()
        manager.state.value.visibleProfiles.size shouldBe 1

        // Add 3 custom profiles (total 4 profiles): Open Manhwa, Biometric Work, Stealth NSFW Vault
        val manhwa = manager.createProfile(
            displayName = "Manhwa",
            authPolicy = ProfileAuthPolicy.NONE,
            categoryIds = setOf(10L),
        ).getOrThrow()

        val work = manager.createProfile(
            displayName = "Private Comics",
            authPolicy = ProfileAuthPolicy.BIOMETRIC_OR_PIN,
            pin = "1111",
            categoryIds = setOf(20L),
        ).getOrThrow()

        val stealth = manager.createProfile(
            displayName = "Secret NSFW",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "9876",
            isHidden = true,
            isNsfwVault = true,
            forceSecureScreen = true,
            autoLockOnBackground = true,
            categoryIds = setOf(30L, 31L),
        ).getOrThrow()

        // Duplicate PIN across profiles must be rejected
        manager.createProfile(
            displayName = "Duplicate",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "9876",
        ).isFailure.shouldBeTrue()

        // Stealth profile must never appear in visibleProfiles
        manager.state.value.visibleProfiles.map { it.profileId } shouldContainExactly listOf(
            DEFAULT_PROFILE_ID,
            manhwa.profileId,
            work.profileId,
        )

        // Wrong PIN returns null and keeps active profile on safe default
        manager.unlockByPin("0000").shouldBeNull()
        manager.activeProfile.profileId shouldBe DEFAULT_PROFILE_ID

        // Stealth PIN routes straight into hidden vault with isolated sync prefix and FLAG_SECURE
        val unlocked = manager.unlockByPin("9876")
        unlocked.shouldNotBeNull()
        unlocked.profileId shouldBe stealth.profileId
        manager.activeProfile.forceSecureScreen.shouldBeTrue()
        manager.activeProfile.syncDevicesPrefix shouldBe "profiles/${stealth.profileId}/devices"

        // Backgrounding immediately snaps back to safe default profile
        manager.onAppBackground().shouldBeTrue()
        manager.activeProfile.profileId shouldBe DEFAULT_PROFILE_ID

        // Locked protected profiles cannot be edited, deleted, or have categories stolen while inactive
        manager.updateProfile(
            profileId = stealth.profileId,
            displayName = "Tampered",
            authPolicy = ProfileAuthPolicy.NONE,
            newPin = null,
            isHidden = false,
            isNsfwVault = false,
            forceSecureScreen = false,
            autoLockOnBackground = false,
            categoryIds = emptySet(),
        ).isFailure.shouldBeTrue()
        manager.deleteProfile(stealth.profileId).isFailure.shouldBeTrue()
        manager.lockedProtectedCategoryIds() shouldBe setOf(20L, 30L, 31L)
        manager.createProfile(
            displayName = "StealAttempt",
            authPolicy = ProfileAuthPolicy.NONE,
            categoryIds = setOf(30L),
        ).isFailure.shouldBeTrue()

        // Persisted registry stores only salted PBKDF2 hashes (never raw PINs) and cold-starts on default
        val rawPersisted = store.rawString("msync_profile_registry_v1").orEmpty()
        val decodedRegistry = json.decodeFromString(ProfileRegistry.serializer(), rawPersisted)
        val persistedStealth = decodedRegistry.findById(stealth.profileId).shouldNotBeNull()
        persistedStealth.pinHash.shouldNotBeNull()
        persistedStealth.pinHash.startsWith("\$pbkdf2-sha256\$").shouldBeTrue()
        persistedStealth.pinHash shouldNotBe "9876"

        val reloaded = ProfileManager(store, json)
        reloaded.activeProfile.profileId shouldBe DEFAULT_PROFILE_ID
        reloaded.state.value.registry.profiles.size shouldBe 4
        reloaded.unlockByPin("9876")?.profileId shouldBe stealth.profileId
    }

    @Test
    fun `enforces strict fail-closed category and manga isolation across Default and Custom profiles`() {
        val store = StatefulStringPreferenceStore()
        val manager = ProfileManager(store, json)

        val nsfw = manager.createProfile(
            displayName = "NSFW",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "2580",
            isNsfwVault = true,
            categoryIds = setOf(50L),
        ).getOrThrow()

        // In Default profile: unassigned categories visible, claimed category 50 hidden
        val defaultState = manager.state.value
        defaultState.isCategoryVisible(0L).shouldBeTrue()
        defaultState.isCategoryVisible(1L).shouldBeTrue()
        defaultState.isCategoryVisible(50L).shouldBeFalse()

        // Fail-closed: a manga in BOTH category 1 and NSFW category 50 is hidden in Default
        defaultState.isMangaVisible(listOf(0L)).shouldBeTrue()
        defaultState.isMangaVisible(listOf(1L)).shouldBeTrue()
        defaultState.isMangaVisible(listOf(50L)).shouldBeFalse()
        defaultState.isMangaVisible(listOf(1L, 50L)).shouldBeFalse()

        // Unlock NSFW profile: ONLY category 50 and manga in category 50 are visible
        manager.unlockByPin("2580")?.profileId shouldBe nsfw.profileId
        val nsfwState = manager.state.value
        nsfwState.isCategoryVisible(0L).shouldBeFalse()
        nsfwState.isCategoryVisible(1L).shouldBeFalse()
        nsfwState.isCategoryVisible(50L).shouldBeTrue()
        nsfwState.isMangaVisible(listOf(0L)).shouldBeFalse()
        nsfwState.isMangaVisible(listOf(1L)).shouldBeFalse()
        nsfwState.isMangaVisible(listOf(50L)).shouldBeTrue()
        nsfwState.isMangaVisible(listOf(1L, 50L)).shouldBeTrue()

        // Deleting NSFW profile while unlocked safely returns active profile to default and restores category 50
        manager.deleteProfile(nsfw.profileId).isSuccess.shouldBeTrue()
        manager.activeProfile.profileId shouldBe DEFAULT_PROFILE_ID
        manager.state.value.isCategoryVisible(50L).shouldBeTrue()
        manager.state.value.isMangaVisible(listOf(50L)).shouldBeTrue()
    }

    @Test
    fun `attachCategoriesToProfile binds newly pulled categories without stealing from other profiles`() {
        val manager = ProfileManager(StatefulStringPreferenceStore(), json)
        val vaultA = manager.createProfile(
            displayName = "Vault A",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "1111",
            categoryIds = setOf(10L),
        ).getOrThrow()
        val vaultB = manager.createProfile(
            displayName = "Vault B",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "2222",
            categoryIds = setOf(20L),
        ).getOrThrow()

        // Attaching category 10L (owned by Vault A) + 30L (unclaimed) to Vault B only adds 30L
        manager.attachCategoriesToProfile(vaultB.profileId, setOf(10L, 30L))
        val refreshedA = manager.state.value.registry.findById(vaultA.profileId)!!
        val refreshedB = manager.state.value.registry.findById(vaultB.profileId)!!
        refreshedA.categoryIds shouldBe setOf(10L)
        refreshedB.categoryIds shouldBe setOf(20L, 30L)
    }

    @Test
    fun `createProfile supports cross-device custom Sync Namespace ID and rejects invalid or duplicate IDs`() {
        val manager = ProfileManager(StatefulStringPreferenceStore(), json)
        val paired = manager.createProfile(
            displayName = "Paired Vault",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "4242",
            profileId = "prof_web_pair_99",
        ).getOrThrow()
        paired.profileId shouldBe "prof_web_pair_99"
        paired.syncDevicesPrefix shouldBe "profiles/prof_web_pair_99/devices"

        // Reject duplicate, reserved default, too short, and path-traversal IDs
        manager.createProfile(
            displayName = "Dup",
            authPolicy = ProfileAuthPolicy.NONE,
            profileId = "prof_web_pair_99",
        ).isFailure.shouldBeTrue()
        manager.createProfile(
            displayName = "Default Spoof",
            authPolicy = ProfileAuthPolicy.NONE,
            profileId = "default",
        ).isFailure.shouldBeTrue()
        manager.createProfile(
            displayName = "Traversal",
            authPolicy = ProfileAuthPolicy.NONE,
            profileId = "../devices",
        ).isFailure.shouldBeTrue()
        manager.createProfile(
            displayName = "Too Short",
            authPolicy = ProfileAuthPolicy.NONE,
            profileId = "ab",
        ).isFailure.shouldBeTrue()
    }

    @Test
    fun `selectableTargetProfiles hides inactive stealth profiles and detachCategory cleans deleted IDs`() {
        val store = StatefulStringPreferenceStore()
        val manager = ProfileManager(store, json)

        val second = manager.createProfile(
            displayName = "Profile 2",
            authPolicy = ProfileAuthPolicy.NONE,
            categoryIds = setOf(10L),
        ).getOrThrow()
        val stealth = manager.createProfile(
            displayName = "Vault",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "7777",
            isHidden = true,
            categoryIds = setOf(20L),
        ).getOrThrow()

        // While on Main profile, selectable targets include Main and Profile 2, never inactive stealth Vault.
        manager.state.value.selectableTargetProfiles().map { it.profileId } shouldContainExactly listOf(
            DEFAULT_PROFILE_ID,
            second.profileId,
        )

        // Attaching a new category explicitly to Default leaves Profile 2 untouched; attaching to Profile 2 isolates it from Main.
        manager.state.value.isCategoryVisible(30L).shouldBeTrue()
        manager.attachCategoriesToProfile(second.profileId, setOf(30L))
        manager.state.value.isCategoryVisible(30L).shouldBeFalse()
        manager.switchToOpenProfile(second.profileId).isSuccess.shouldBeTrue()
        manager.state.value.isCategoryVisible(30L).shouldBeTrue()

        // Deleting category 30 detaches it from Profile 2 cleanly.
        manager.detachCategory(30L)
        manager.state.value.isCategoryVisible(30L).shouldBeFalse()
        manager.state.value.registry.findById(second.profileId)?.categoryIds shouldBe setOf(10L)

        // When stealth Vault is explicitly unlocked, it becomes selectable as target alongside visible profiles.
        manager.unlockByPin("7777").shouldNotBeNull()
        manager.state.value.selectableTargetProfiles().map { it.profileId } shouldContainExactly listOf(
            DEFAULT_PROFILE_ID,
            second.profileId,
            stealth.profileId,
        )
    }
}

private class StatefulStringPreferenceStore : PreferenceStore {
    private val map = mutableMapOf<String, String>()

    fun rawString(key: String): String? = map[key]

    override fun getString(key: String, defaultValue: String): Preference<String> =
        object : Preference<String> {
            private val flow = MutableStateFlow(map[key] ?: defaultValue)
            override fun key(): String = key
            override fun get(): String = map[key] ?: defaultValue
            override fun set(value: String) {
                map[key] = value
                flow.value = value
            }
            override fun isSet(): Boolean = key in map
            override fun delete() {
                map.remove(key)
                flow.value = defaultValue
            }
            override fun defaultValue(): String = defaultValue
            override fun changes(): Flow<String> = flow
            override fun stateIn(scope: CoroutineScope): StateFlow<String> = flow
        }

    override fun getLong(key: String, defaultValue: Long): Preference<Long> = error("Unused in test")
    override fun getInt(key: String, defaultValue: Int): Preference<Int> = error("Unused in test")
    override fun getFloat(key: String, defaultValue: Float): Preference<Float> = error("Unused in test")
    override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> = error("Unused in test")
    override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> = error("Unused in test")
    override fun <T> getObjectFromString(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T,
    ): Preference<T> = error("Unused in test")
    override fun <T> getObjectFromInt(
        key: String,
        defaultValue: T,
        serializer: (T) -> Int,
        deserializer: (Int) -> T,
    ): Preference<T> = error("Unused in test")
    override fun <T> getObjectSetFromStringSet(
        key: String,
        defaultValue: Set<T>,
        serializer: (T) -> String,
        deserializer: (String) -> T?,
    ): Preference<Set<T>> = error("Unused in test")
    override fun getAll(): Map<String, *> = map.toMap()
}
