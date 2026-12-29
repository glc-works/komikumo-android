package mihon.domain.migration.usecases

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.sync.engine.SyncEventRecorder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import kotlin.time.Instant

class MigrateMangaUseCaseTest {

    private val current = Manga.create().copy(
        id = 1L,
        source = 5L,
        url = "/current",
        favoriteAt = Instant.fromEpochMilliseconds(1_000),
    )
    private val target = Manga.create().copy(id = 100L, source = 10L, url = "/target")

    private val steps = mutableListOf<String>()
    private val history = mutableMapOf<Long, History>()

    private val updateManga = mockk<UpdateManga> {
        coEvery { awaitAll(any()) } answers {
            steps += "switch"
            true
        }
    }
    private val updateMangaFromRemote = mockk<UpdateMangaFromRemote>()
    private val chapterRepository = mockk<ChapterRepository> {
        coEvery { getChapterByMangaId(current.id) } returns listOf(chapter(id = 11L, mangaId = 1L, read = true))
        coEvery { getChapterByMangaId(target.id) } returns listOf(chapter(id = 21L, mangaId = 100L, read = false))
        coEvery { updateAll(any()) } answers { steps += "chapters" }
    }
    private val mangaRepository = mockk<MangaRepository> {
        coEvery { setMangaCategories(any(), any()) } answers { steps += "categories" }
    }
    private val historyRepository = mockk<HistoryRepository> {
        coEvery { getHistoryByMangaId(current.id) } returns
            listOf(History(id = 1L, chapterId = 11L, readAt = Instant.fromEpochMilliseconds(500), readDuration = 60))
        coEvery { getHistoryByMangaId(target.id) } answers { history.values.toList() }
        coEvery { upsertHistory(any()) } answers {
            steps += "history"
            val update = firstArg<HistoryUpdate>()
            val duration = (history[update.chapterId]?.readDuration ?: 0) + update.sessionReadDuration
            history[update.chapterId] = History(2L, update.chapterId, update.readAt, duration)
        }
        coEvery { resetHistoryByMangaId(current.id) } answers { steps += "reset history" }
    }
    private val syncEventRecorder = mockk<SyncEventRecorder>(relaxed = true)
    private val downloadManager = mockk<DownloadManager> {
        coEvery { deleteManga(any(), any()) } answers { steps += "delete downloads" }
    }

    @Test
    fun `switches the library entry only after everything was copied`() = runTest {
        assertTrue(migrate())
        advanceUntilIdle()

        assertEquals(
            listOf("chapters", "history", "categories", "switch", "reset history", "delete downloads"),
            steps,
        )
        coVerify {
            updateManga.awaitAll(
                match { (old, new) ->
                    old.id == current.id && old.favoriteAt == null &&
                        new.id == target.id && new.favoriteAt == current.favoriteAt
                },
            )
        }
    }

    @Test
    fun `leaves the library as it was when copying fails`() = runTest {
        coEvery { mangaRepository.setMangaCategories(any(), any()) } throws IllegalStateException("Database is locked")

        assertFalse(migrate())
        advanceUntilIdle()

        assertEquals(listOf("chapters", "history"), steps)
    }

    @Test
    fun `deletes nothing when the library entry can't be switched`() = runTest {
        coEvery { updateManga.awaitAll(any()) } returns false

        assertFalse(migrate())
        advanceUntilIdle()

        assertEquals(listOf("chapters", "history", "categories"), steps)
    }

    @Test
    fun `running it again doesn't count the read time twice`() = runTest {
        coEvery { updateManga.awaitAll(any()) } returnsMany listOf(false, true)

        migrate()
        assertTrue(migrate())

        assertEquals(60L, history.getValue(21L).readDuration)
    }

    @Test
    fun `has moved the title even if something after the switch fails`() = runTest {
        coEvery { syncEventRecorder.recordMangaMigrated(any(), any(), any(), any(), any(), any()) } throws Exception()

        assertTrue(migrate())
        advanceUntilIdle()

        assertEquals(
            listOf("chapters", "history", "categories", "switch", "reset history", "delete downloads"),
            steps,
        )
    }

    @Test
    fun `finishing an interrupted migration copies nothing again`() = runTest {
        val switched = target.copy(favoriteAt = current.favoriteAt)

        useCase().finish(current.copy(favoriteAt = null), switched, FLAGS)

        assertEquals(listOf("reset history"), steps)
        coVerify(exactly = 1) {
            syncEventRecorder.recordMangaMigrated(
                oldManga = any(),
                newManga = switched,
                replaceOld = true,
                categoryNames = any(),
                migratedChapters = match { it.single().read },
                favoriteAtMs = 1_000,
            )
        }
    }

    @Test
    fun `copying keeps the original with its history and downloads`() = runTest {
        assertTrue(migrate(replace = false, flags = FLAGS - MigrationFlag.REMOVE_DOWNLOAD))
        advanceUntilIdle()

        assertEquals(listOf("chapters", "history", "categories", "switch"), steps)
        coVerify { updateManga.awaitAll(match { it.single().id == target.id }) }
    }

    @Test
    fun `doesn't fetch chapters the caller already has`() = runTest {
        migrate()

        coVerify(exactly = 0) { updateMangaFromRemote.invoke(any<Manga>(), any(), any(), any(), any()) }
    }

    private suspend fun TestScope.migrate(
        replace: Boolean = true,
        flags: Set<MigrationFlag> = FLAGS,
    ): Boolean = useCase().invoke(current, target, replace, flags, fetchChapters = false)

    private fun TestScope.useCase(): MigrateMangaUseCase {
        val source = mockk<Source>()
        return MigrateMangaUseCase(
            scope = this,
            sourcePreferences = mockk(),
            trackerManager = mockk<TrackerManager> { every { trackers } returns emptyList() },
            sourceManager = mockk<SourceManager> { coEvery { this@mockk.get(any()) } returns source },
            downloadManager = downloadManager,
            updateManga = updateManga,
            getCategories = mockk<GetCategories> { coEvery { await(any()) } returns emptyList() },
            getTracks = mockk<GetTracks> { coEvery { await(any()) } returns emptyList() },
            upsertTrack = mockk(),
            coverCache = mockk(),
            updateMangaFromRemote = updateMangaFromRemote,
            chapterRepository = chapterRepository,
            mangaRepository = mangaRepository,
            historyRepository = historyRepository,
            syncEventRecorder = syncEventRecorder,
        )
    }

    private fun chapter(id: Long, mangaId: Long, read: Boolean) = Chapter.create().copy(
        id = id,
        mangaId = mangaId,
        url = "/chapter/$id",
        name = "Chapter 1",
        number = "1",
        read = read,
    )

    companion object {
        private val FLAGS = setOf(MigrationFlag.CHAPTER, MigrationFlag.CATEGORY, MigrationFlag.REMOVE_DOWNLOAD)
    }
}
