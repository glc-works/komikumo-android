package mihon.feature.transfer

import android.net.Uri
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import mihon.domain.extension.repository.ExtensionStoreRepository
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileRegistry
import mihon.feature.profile.ProfileState
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.interactor.GetSourcesWithNonLibraryManga
import java.io.IOException

class ChannelImportCleanerTest {

    private val mainCategory = Category(id = 1L, name = "Reading", order = 0L, flags = 0L)
    private val privateCategory = Category(id = 2L, name = "Private", order = 1L, flags = 0L)

    private var updateSucceeds = true
    private val removedFromLibrary = mutableListOf<Long>()
    private val deletedCategories = mutableListOf<Long>()

    private val mangaRepository = mockk<MangaRepository>(relaxed = true) {
        coEvery { getFavorites() } returns listOf(10L, 11L, 20L).map { Manga.create().copy(id = it) }
        coEvery { getReadMangaNotInLibrary() } returns emptyList()
        coEvery { updateAll(any()) } answers {
            if (updateSucceeds) removedFromLibrary += firstArg<List<MangaUpdate>>().map { it.id }
            updateSucceeds
        }
    }
    private val categoryRepository = mockk<CategoryRepository> {
        coEvery { getAll() } returns listOf(mainCategory, privateCategory)
        coEvery { getCategoriesByMangaIds(any()) } returns
            mapOf(10L to listOf(mainCategory), 20L to listOf(privateCategory))
        coEvery { delete(any()) } answers { deletedCategories += firstArg<Long>() }
    }
    private val extensionStoreRepository = mockk<ExtensionStoreRepository>(relaxed = true)
    private val getSourcesWithNonLibraryManga = mockk<GetSourcesWithNonLibraryManga> {
        every { subscribe() } returns flowOf(emptyList())
    }
    private val coverCache = mockk<CoverCache>(relaxed = true)
    private val backupDecoder = mockk<BackupDecoder> {
        every { decodeMetadata(any()) } returns mockk()
    }
    private val profileManager = mockk<ProfileManager> {
        val vault = ProfileConfig(profileId = "vault", displayName = "Vault", categoryIds = setOf(privateCategory.id))
        every { state } returns MutableStateFlow(
            ProfileState(
                registry = ProfileRegistry(listOf(ProfileConfig.defaultProfile(), vault)),
                activeProfileId = vault.profileId,
            ),
        )
    }

    private val cleaner = ChannelImportCleaner(
        mangaRepository = mangaRepository,
        categoryRepository = categoryRepository,
        extensionStoreRepository = extensionStoreRepository,
        getSourcesWithNonLibraryManga = getSourcesWithNonLibraryManga,
        coverCache = coverCache,
        downloadManager = mockk<DownloadManager>(relaxed = true),
        backupDecoder = backupDecoder,
        profileManager = profileManager,
    )

    @Test
    fun `empties only the main profile`() = runTest {
        cleaner.clean(mockk<Uri>())

        removedFromLibrary shouldBe listOf(10L, 11L)
        deletedCategories shouldBe listOf(mainCategory.id)
        verify(exactly = 0) { coverCache.deleteCustomCover(20L) }
        coVerify { mangaRepository.deleteNonLibraryManga(any(), keepReadManga = false) }
    }

    @Test
    fun `deletes nothing when the backup can't be read`() = runTest {
        every { backupDecoder.decodeMetadata(any()) } throws IOException("truncated")

        shouldThrow<IOException> { cleaner.clean(mockk<Uri>()) }

        removedFromLibrary shouldBe emptyList()
        assertNothingDeleted()
    }

    @Test
    fun `deletes nothing when the library can't be emptied`() = runTest {
        updateSucceeds = false

        shouldThrow<IllegalStateException> { cleaner.clean(mockk<Uri>()) }

        assertNothingDeleted()
    }

    private fun assertNothingDeleted() {
        deletedCategories shouldBe emptyList()
        verify(exactly = 0) { coverCache.deleteCustomCover(any<Long>()) }
        coVerify(exactly = 0) {
            mangaRepository.deleteNonLibraryManga(any(), any())
            extensionStoreRepository.remove(any())
        }
    }
}
