package mihon.feature.social

import io.kotest.matchers.shouldBe
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import mihon.feature.profile.ProfileAuthPolicy
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileRegistry
import mihon.feature.profile.ProfileState
import mihon.sync.config.SyncPreferences
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.repository.MangaRepository

class CatalogConsentTest {

    @Test
    fun `without an answer the feature is off and the question is due`() {
        val preferences = SyncPreferences(InMemoryPreferenceStore())
        preferences.communityCatalogEnabled.get() shouldBe false
        preferences.needsCommunityCatalogAnswer() shouldBe true
    }

    @Test
    fun `an on from before the question is asked again and sends nothing`() {
        val preferences = SyncPreferences(storeWithLegacyChoice(true))
        preferences.communityCatalogEnabled.get() shouldBe false
        preferences.needsCommunityCatalogAnswer() shouldBe true
    }

    @Test
    fun `an off from before the question stays off without being asked`() {
        val preferences = SyncPreferences(storeWithLegacyChoice(false))
        preferences.communityCatalogEnabled.get() shouldBe false
        preferences.needsCommunityCatalogAnswer() shouldBe false
    }

    @Test
    fun `either answer is kept and not asked again`() {
        for (answer in listOf(true, false)) {
            val preferences = SyncPreferences(storeWithLegacyChoice(true))
            preferences.communityCatalogEnabled.set(answer)
            preferences.communityCatalogEnabled.get() shouldBe answer
            preferences.needsCommunityCatalogAnswer() shouldBe false
        }
    }

    @Test
    fun `only open profiles may contribute`() {
        val open = profile()
        open.allowsCommunityCatalog shouldBe true
        open.copy(isHidden = true).allowsCommunityCatalog shouldBe false
        open.copy(isNsfwVault = true).allowsCommunityCatalog shouldBe false
        ProfileAuthPolicy.entries.filter { it != ProfileAuthPolicy.NONE }.forEach {
            open.copy(authPolicy = it).allowsCommunityCatalog shouldBe false
        }
    }

    @Test
    fun `without a yes or in a locked profile the library is never read or sent`() = runTest {
        val cases = listOf(
            false to profile(),
            true to profile().copy(authPolicy = ProfileAuthPolicy.APP_PIN),
            true to profile().copy(isHidden = true),
        )
        for ((enabled, active) in cases) {
            val preferences = SyncPreferences(InMemoryPreferenceStore())
            preferences.communityCatalogEnabled.set(enabled)
            val client = mockk<MsyncCloudClient>(relaxed = true)
            val mangaRepository = mockk<MangaRepository>(relaxed = true)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { state } returns MutableStateFlow(
                    ProfileState(
                        registry = ProfileRegistry(profiles = listOf(ProfileConfig.defaultProfile(), active)),
                        activeProfileId = active.profileId,
                    ),
                )
            }
            val bridge = CatalogContributionBridge(
                syncCoordinator = mockk(relaxed = true),
                syncPreferences = preferences,
                profileManager = profileManager,
                mangaRepository = mangaRepository,
                categoryRepository = mockk(relaxed = true),
                chapterRepository = mockk(relaxed = true),
                trackRepository = mockk(relaxed = true),
                msyncCloudClient = client,
                sharedListManager = mockk(relaxed = true),
                preferenceStore = InMemoryPreferenceStore(),
                scope = backgroundScope,
            )

            bridge.contributeLibraryNow(force = true) shouldBe 0

            coVerify(exactly = 0) { mangaRepository.getFavorites() }
            coVerify(exactly = 0) { client.checkCatalog(any()) }
            coVerify(exactly = 0) { client.contributeWorksBatch(any()) }
        }
    }

    @Test
    fun `shared lists say the feature is off instead of failing`() = runTest {
        val client = mockk<MsyncCloudClient>(relaxed = true) {
            every { isEnabled() } returns false
            every { hasAuthToken() } returns true
        }
        val manager = sharedListManager(client, profile())

        manager.shareCategory(category(), visibility = "unlisted") shouldBe ShareCategoryResult.FeatureOff
        manager.importSharedList("my-list") shouldBe ImportListResult.FeatureOff

        coVerify(exactly = 0) { client.syncCategoryLists(any()) }
        coVerify(exactly = 0) { client.fetchUserList(any()) }
    }

    @Test
    fun `sharing from a locked profile needs an explicit confirmation`() = runTest {
        val client = mockk<MsyncCloudClient>(relaxed = true) {
            every { isEnabled() } returns true
            every { hasAuthToken() } returns true
        }
        val manager = sharedListManager(client, profile().copy(authPolicy = ProfileAuthPolicy.APP_PIN))

        val result = manager.shareCategory(category(), visibility = "unlisted")

        (result is ShareCategoryResult.Failure) shouldBe true
        coVerify(exactly = 0) { client.syncCategoryLists(any()) }
    }

    private fun sharedListManager(client: MsyncCloudClient, active: ProfileConfig) = SharedListManager(
        msyncCloudClient = client,
        mangaRepository = mockk(relaxed = true),
        categoryRepository = mockk(relaxed = true),
        trackRepository = mockk(relaxed = true),
        createCategoryWithName = mockk(relaxed = true),
        setMangaCategories = mockk(relaxed = true),
        profileManager = mockk(relaxed = true) {
            every { state } returns MutableStateFlow(
                ProfileState(
                    registry = ProfileRegistry(profiles = listOf(ProfileConfig.defaultProfile(), active)),
                    activeProfileId = active.profileId,
                ),
            )
        },
        syncProfileScopeHolder = mockk(relaxed = true),
        preferenceStore = InMemoryPreferenceStore(),
    )

    private fun category() = Category(id = 1L, name = "Reading", order = 0L, flags = 0L)

    private fun storeWithLegacyChoice(enabled: Boolean) = InMemoryPreferenceStore(
        sequenceOf(InMemoryPreferenceStore.InMemoryPreference("sync_community_catalog_enabled", enabled, true)),
    )

    private fun profile() = ProfileConfig(profileId = "reader", displayName = "Reader")
}
