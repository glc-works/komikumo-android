package mihon.feature.migration.background

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileRegistry
import mihon.feature.profile.ProfileState
import mihon.feature.social.CatalogContributionBridge
import mihon.feature.social.CloudSourceAvailabilityRecord
import mihon.feature.social.CloudWorkDetailsResponse
import mihon.feature.social.MsyncCloudClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.model.Manga

class MigrationCatalogTest {

    private val manga = Manga.create().copy(id = 1L, title = "Title")
    private val records = listOf(CloudSourceAvailabilityRecord("mihon:10", latestChapter = 10.0))
    private var profiles = ProfileState()

    private val bridge = mockk<CatalogContributionBridge> {
        every { cachedWorkIdForManga(manga) } returns "work"
    }
    private val client = mockk<MsyncCloudClient> {
        every { isEnabled() } returns true
        coEvery { fetchWorkDetails("work") } returns CloudWorkDetailsResponse("work", sourceAvailability = records)
    }

    @Test
    fun `returns where the catalog has seen a title`() = runTest {
        assertEquals(records, catalog().Run().availability(manga))
    }

    @Test
    fun `asks nothing while the catalog is turned off`() = runTest {
        every { client.isEnabled() } returns false

        assertTrue(catalog().Run().availability(manga).isEmpty())
        verifyRequests(0)
    }

    @Test
    fun `asks nothing about a title the catalog hasn't matched`() = runTest {
        every { bridge.cachedWorkIdForManga(manga) } returns null

        assertTrue(catalog().Run().availability(manga).isEmpty())
        verifyRequests(0)
    }

    @Test
    fun `asks nothing about a title of another profile`() = runTest {
        profiles = ProfileState(
            registry = ProfileRegistry(
                listOf(
                    ProfileConfig.defaultProfile(),
                    ProfileConfig(profileId = "private", displayName = "Private", categoryIds = setOf(7L)),
                ),
            ),
        )

        assertTrue(catalog(categoryId = 7L).Run().availability(manga).isEmpty())
        verifyRequests(0)
    }

    @Test
    fun `doesn't wait long and gives up for this run after three failures in a row`() = runTest {
        coEvery { client.fetchWorkDetails("work") } coAnswers { awaitCancellation() }
        val run = catalog().Run()

        repeat(5) { assertTrue(run.availability(manga).isEmpty()) }

        assertEquals(7_500, currentTime)
        verifyRequests(3)
    }

    private fun verifyRequests(count: Int) = coVerify(exactly = count) { client.fetchWorkDetails(any()) }

    private fun TestScope.catalog(categoryId: Long = 1L) = MigrationCatalog(
        scope = backgroundScope,
        bridge = bridge,
        client = client,
        getCategories = mockk<GetCategories> {
            coEvery { await(manga.id) } returns listOf(Category(categoryId, "Category", 0L, 0L))
        },
        profileManager = mockk<ProfileManager> { every { state } returns MutableStateFlow(profiles) },
    )
}
