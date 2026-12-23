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
import tachiyomi.domain.manga.repository.MangaRepository

class CatalogConsentTest {

    @Test
    fun `new install stays off until the question is answered`() {
        val preferences = SyncPreferences(InMemoryPreferenceStore())
        preferences.keepCommunityCatalogForExistingInstall(onboardingFinished = false)
        preferences.communityCatalogEnabled.isSet() shouldBe false
        preferences.communityCatalogEnabled.get() shouldBe false
    }

    @Test
    fun `existing install stays on without being asked`() {
        val preferences = SyncPreferences(InMemoryPreferenceStore())
        preferences.keepCommunityCatalogForExistingInstall(onboardingFinished = true)
        preferences.communityCatalogEnabled.get() shouldBe true
    }

    @Test
    fun `a no is never turned back on`() {
        val preferences = SyncPreferences(InMemoryPreferenceStore())
        preferences.communityCatalogEnabled.set(false)
        preferences.keepCommunityCatalogForExistingInstall(onboardingFinished = true)
        preferences.communityCatalogEnabled.get() shouldBe false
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

    private fun profile() = ProfileConfig(profileId = "reader", displayName = "Reader")
}
