package mihon.feature.profile

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.model.UpdatesWithRelations
import kotlin.time.Instant

class ProfileWidgetUpdateFilterTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun update(mangaId: Long, title: String) = UpdatesWithRelations(
        mangaId = mangaId,
        mangaTitle = title,
        chapterId = mangaId * 10,
        chapterName = "Ch 1",
        scanlator = null,
        chapterUrl = "/ch/$mangaId",
        read = false,
        bookmark = false,
        lastPageRead = 0,
        sourceId = 1L,
        dateFetch = Instant.fromEpochMilliseconds(1_000L),
        coverData = MangaCover(
            mangaId = mangaId,
            sourceId = 1L,
            isMangaFavorite = true,
            url = "https://example.com/$mangaId.jpg",
            lastModified = null,
        ),
    )

    @Test
    fun `filters out hidden and NSFW vault manga even when vault profile is currently unlocked`() = runTest {
        val profileManager = ProfileManager(InMemoryPreferenceStore(), json)
        val vault = profileManager.createProfile(
            displayName = "Secret Vault",
            authPolicy = ProfileAuthPolicy.APP_PIN,
            pin = "4321",
            isHidden = true,
            isNsfwVault = true,
            categoryIds = setOf(20L),
        ).getOrThrow()
        profileManager.unlockByPin("4321")

        val categoryRepository = mockk<CategoryRepository>()
        coEvery { categoryRepository.getCategoriesByMangaIds(listOf(1L, 2L, 3L)) } returns mapOf(
            1L to listOf(Category(id = 10L, name = "Public", order = 0L, flags = 0L)),
            2L to listOf(Category(id = 20L, name = "Vault", order = 1L, flags = 0L)),
            3L to listOf(
                Category(id = 10L, name = "Public", order = 0L, flags = 0L),
                Category(id = 20L, name = "Vault", order = 1L, flags = 0L),
            ),
        )

        val filter = ProfileWidgetUpdateFilter(profileManager, categoryRepository)
        val filtered = filter.filterVisible(
            listOf(
                update(1L, "Public Manga"),
                update(2L, "Vault Manga"),
                update(3L, "Dual-Tagged Vault Manga"),
            ),
        )

        profileManager.activeProfile.profileId shouldBe vault.profileId
        filtered.map { it.mangaId } shouldContainExactly listOf(1L)
    }
}
