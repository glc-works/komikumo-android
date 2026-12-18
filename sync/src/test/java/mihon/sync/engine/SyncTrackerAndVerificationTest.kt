package mihon.sync.engine

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.sync.db.SyncStateDatabase
import mihon.sync.model.CanonicalMetadataMapper
import mihon.sync.model.SyncChapterMetadata
import mihon.sync.model.SyncMangaMetadata
import mihon.sync.model.SyncMangaRef
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.model.SyncTrackData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track

class SyncTrackerAndVerificationTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private fun inMemorySyncDb() = SyncStateDatabase(
        driver = BundledSQLiteDriver(),
        path = ":memory:",
        json = json,
    )

    @Test
    fun `track upsert syncs binding monotonically and delete tombstone blocks stale re-upsert`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)
        val trackRepo = mockk<TrackRepositoryImpl>(relaxed = true)

        val mangaRef = SyncMangaRef(10L, "/manga/solo")
        val existingManga = Manga.create().copy(id = 42L, source = 10L, url = "/manga/solo", title = "Solo Leveling")
        coEvery { mangaRepo.getMangaByUrlAndSourceId("/manga/solo", 10L) } returns existingManga

        val existingTrack = Track(
            id = 5L,
            mangaId = 42L,
            trackerId = 2L,
            remoteId = 105398L,
            libraryId = null,
            title = "Solo Leveling",
            lastChapterRead = 120.0,
            totalChapters = 200L,
            status = 1L,
            score = 9.0,
            remoteUrl = "https://anilist.co/manga/105398",
            startDate = null,
            finishDate = null,
            private = false,
        )
        coEvery { trackRepo.getTracksByMangaId(42L) } returns listOf(existingTrack)

        val applier = SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, trackRepo)
        val upsertSlot = slot<Track>()
        coEvery { trackRepo.upsert(capture(upsertSlot)) } returns Unit

        // Remote has newer timestamp but lower chapter (115 < 120): monotonic merge keeps 120
        val upsertOp = SyncOperation(
            opId = "tr-1",
            deviceId = "dev-b",
            seq = 1,
            timestamp = 3000L,
            type = SyncOpType.TRACK_UPSERT,
            manga = mangaRef,
            mangaMeta = SyncMangaMetadata(title = "Solo Leveling"),
            track = SyncTrackData(
                trackerId = 2L,
                remoteId = 105398L,
                title = "Solo Leveling",
                lastChapterRead = 115.0,
                totalChapters = 200L,
                status = 1L,
                score = 9.5,
                remoteUrl = "https://anilist.co/manga/105398",
            ),
            trackerId = 2L,
        )
        applier.applyOperations(listOf(upsertOp))
        assertEquals(120.0, upsertSlot.captured.lastChapterRead)
        assertEquals(9.5, upsertSlot.captured.score)

        // Delete at t=5000 blocks a stale upsert at t=4000
        val deleteOp = SyncOperation(
            opId = "tr-del-1",
            deviceId = "dev-b",
            seq = 2,
            timestamp = 5000L,
            type = SyncOpType.TRACK_DELETE,
            manga = mangaRef,
            trackerId = 2L,
        )
        val staleUpsertOp = upsertOp.copy(opId = "tr-stale", seq = 3, timestamp = 4000L)
        applier.applyOperations(listOf(deleteOp, staleUpsertOp))

        coVerify(exactly = 1) { trackRepo.delete(42L, 2L) }
        coVerify(exactly = 1) { trackRepo.upsert(any()) }
    }

    @Test
    fun `applyOperationsWithResult reports progressedMangaIds and records verified cloud sync state`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)
        val trackRepo = mockk<TrackRepositoryImpl>(relaxed = true)

        val mangaRef = SyncMangaRef(7L, "/m/1")
        val manga = Manga.create().copy(id = 99L, source = 7L, url = "/m/1", title = "Frieren")
        val unreadChapter = Chapter.create().copy(
            id = 501L,
            mangaId = 99L,
            url = "/c/10",
            number = "10",
            read = false,
        )
        coEvery { mangaRepo.getMangaByUrlAndSourceId("/m/1", 7L) } returns manga
        coEvery { chapterRepo.getChapterByUrlAndMangaId("/c/10", 99L) } returns unreadChapter

        val applier = SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, trackRepo)
        val op = SyncOperation(
            opId = "ch-read-1",
            deviceId = "dev-peer",
            seq = 1,
            timestamp = 9000L,
            type = SyncOpType.CHAPTER_PROGRESS,
            manga = mangaRef,
            mangaMeta = SyncMangaMetadata(title = "Frieren"),
            chapter = SyncChapterMetadata(url = "/c/10", name = "Ch 10", chapterNumber = 10.0),
            read = true,
        )
        val res = applier.applyOperationsWithResult(listOf(op))
        assertEquals(1, res.appliedOps)
        assertEquals(setOf(99L), res.progressedMangaIds)

        val states = syncDb.getMangaCloudSyncStates(listOf(mangaRef.key(), "7|/m/never"))
        val synced = states[mangaRef.key()]!!
        assertEquals(0, synced.pendingOpCount)
        assertTrue(synced.hasEverSynced)
        assertNotNull(synced.lastSyncedAtMs)

        val unsynced = states["7|/m/never"]!!
        assertEquals(0, unsynced.pendingOpCount)
        assertFalse(unsynced.hasEverSynced)
    }

    @Test
    fun `getMangaCloudSyncStates does not treat unpushed local entity clocks as synced`() = runTest {
        val syncDb = inMemorySyncDb()
        val key = "12|/manga/pending"
        syncDb.recordEntityClock("chapter:$key|/ch/1", 1000L)
        val op = SyncOperation(
            opId = "local-1",
            deviceId = "dev-a",
            timestamp = 1000L,
            type = SyncOpType.CHAPTER_PROGRESS,
            manga = SyncMangaRef(12L, "/manga/pending"),
        )
        syncDb.enqueueOutbox("chapter:$key|/ch/1", op)

        val beforePush = syncDb.getMangaCloudSyncStates(listOf(key))[key]!!
        assertEquals(1, beforePush.pendingOpCount)
        assertFalse(beforePush.hasEverSynced)

        syncDb.markOutboxPushed(1L, 2000L)
        val afterPush = syncDb.getMangaCloudSyncStates(listOf(key))[key]!!
        assertEquals(0, afterPush.pendingOpCount)
        assertTrue(afterPush.hasEverSynced)
        assertEquals(2000L, afterPush.lastSyncedAtMs)
    }

    @Test
    fun `canonical work fingerprint strips noisy tags while preserving unicode titles and external ids`() {
        val manga = Manga.create().copy(
            source = 1L,
            url = "/title/a1c7c817-4e59-43b7-9365-09675a149a6f/one-piece",
            title = "Solo Leveling [Official] (Full Color)!",
            author = "Chugong / DUBU",
            genre = listOf("Aksi", "Fantasi", "Webtoon"),
        )
        val track = Track(
            id = 1L,
            mangaId = 1L,
            trackerId = CanonicalMetadataMapper.TRACKER_ANILIST,
            remoteId = 105398L,
            libraryId = null,
            title = "Solo Leveling",
            lastChapterRead = 10.0,
            totalChapters = 200L,
            status = 1L,
            score = 0.0,
            remoteUrl = "",
            startDate = null,
            finishDate = null,
            private = false,
        )
        val fp = CanonicalMetadataMapper.buildFingerprint(manga, listOf(track))
        assertNotNull(fp)
        assertEquals("solo leveling", fp!!.normalizedTitle)
        assertEquals("chugong dubu", fp.normalizedAuthor)
        assertEquals(105398L, fp.externalIds?.anilist)
        assertEquals("a1c7c817-4e59-43b7-9365-09675a149a6f", fp.externalIds?.mangadex)
        assertEquals(listOf("action", "fantasy", "webtoon"), fp.canonicalTags)

        val jp = Manga.create().copy(title = "葬送のフリーレン [Official]")
        assertEquals("葬送のフリーレン", CanonicalMetadataMapper.normalizeTitleForFingerprint(jp.title))
    }
}
