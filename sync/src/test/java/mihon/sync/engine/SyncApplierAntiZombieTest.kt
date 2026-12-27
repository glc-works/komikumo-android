package mihon.sync.engine

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.sync.db.SyncStateDatabase
import mihon.sync.model.MigratedChapterState
import mihon.sync.model.SyncChapterMetadata
import mihon.sync.model.SyncMangaMetadata
import mihon.sync.model.SyncMangaRef
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.model.TombstoneKind
import org.junit.jupiter.api.Test
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

class SyncApplierAntiZombieTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private fun inMemorySyncDb() = SyncStateDatabase(
        driver = BundledSQLiteDriver(),
        path = ":memory:",
        json = json,
    )

    @Test
    fun `history delete tombstone prevents older remote history upsert from resurrecting as zombie`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)

        val applier =
            SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, mockk(relaxed = true))
        val mangaRef = SyncMangaRef(10L, "/manga/frieren")
        val chMeta = SyncChapterMetadata(url = "/ch/1", name = "Chapter 1", chapterNumber = 1.0)

        // Device A deleted history at t=2000
        val deleteOp = SyncOperation(
            opId = "del-1",
            deviceId = "dev-a",
            seq = 1,
            timestamp = 2000L,
            type = SyncOpType.HISTORY_DELETE,
            manga = mangaRef,
            chapter = chMeta,
        )
        // Stale history upsert from Device B at t=1500 arrives later
        val staleUpsertOp = SyncOperation(
            opId = "hist-1",
            deviceId = "dev-b",
            seq = 1,
            timestamp = 1500L,
            type = SyncOpType.HISTORY_UPSERT,
            manga = mangaRef,
            mangaMeta = SyncMangaMetadata(title = "Frieren"),
            chapter = chMeta,
            readAtMs = 1500L,
            readDurationMs = 50_000L,
        )

        applier.applyOperations(listOf(deleteOp, staleUpsertOp)) shouldBe 2
        syncDb.getTombstone("${mangaRef.key()}|${chMeta.url}", TombstoneKind.HISTORY_CHAPTER) shouldBe 2000L
        coVerify(exactly = 0) { historyRepo.upsertHistory(any()) }
        syncDb.close()
    }

    @Test
    fun `atomic MANGA_MIGRATED transfers progress and tombstones old source against stale re-favorite`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)

        val oldRef = SyncMangaRef(1L, "/old/solo")
        val newRef = SyncMangaRef(2L, "/new/solo")
        val oldManga = Manga.create().copy(
            id = 100L,
            source = 1L,
            url = "/old/solo",
            title = "Solo",
            favoriteAt = Instant.fromEpochMilliseconds(500L),
        )
        val newManga = Manga.create().copy(id = 200L, source = 2L, url = "/new/solo", title = "Solo")
        val targetChapter = Chapter.create().copy(
            id = 300L,
            mangaId = 200L,
            url = "/new/ch-5",
            name = "Chapter 5",
            number = "5",
        )

        coEvery { mangaRepo.getMangaByUrlAndSourceId("/old/solo", 1L) } returns oldManga
        coEvery { mangaRepo.getMangaByUrlAndSourceId("/new/solo", 2L) } returns newManga
        coEvery { chapterRepo.getChapterByUrlAndMangaId("/new/ch-5", 200L) } returns targetChapter

        val applier =
            SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, mockk(relaxed = true))

        val migrateOp = SyncOperation(
            opId = "mig-1",
            deviceId = "dev-a",
            seq = 5,
            timestamp = 5000L,
            type = SyncOpType.MANGA_MIGRATED,
            manga = oldRef,
            targetManga = newRef,
            targetMangaMeta = SyncMangaMetadata(title = "Solo"),
            replaceOld = true,
            favoriteAtMs = 500L,
            migratedChapters = listOf(
                MigratedChapterState(
                    chapter = SyncChapterMetadata(url = "/new/ch-5", name = "Chapter 5", chapterNumber = 5.0),
                    read = false,
                    bookmark = true,
                    lastPageRead = 17,
                    dateFetchMs = 4000L,
                    readAtMs = 4500L,
                    readDurationMs = 120_000L,
                ),
            ),
        )

        // Late-arriving stale favorite op for old source (timestamp < 5000L)
        val staleOldFav = SyncOperation(
            opId = "fav-old-stale",
            deviceId = "dev-b",
            seq = 2,
            timestamp = 3000L,
            type = SyncOpType.MANGA_FAVORITE,
            manga = oldRef,
            mangaMeta = SyncMangaMetadata(title = "Solo"),
            favorite = true,
            favoriteAtMs = 3000L,
        )

        applier.applyOperations(listOf(migrateOp, staleOldFav)) shouldBe 2
        syncDb.getTombstone(oldRef.key(), TombstoneKind.MANGA_MIGRATED_FROM) shouldBe 5000L

        // Target chapter received bookmark + lastPageRead + history; old manga was un-favorited & history reset
        coVerify(exactly = 1) {
            chapterRepo.update(match { it.id == 300L && it.lastPageRead == 17 && it.bookmark == true })
        }
        coVerify(exactly = 1) {
            historyRepo.upsertHistory(
                match {
                    it.chapterId == 300L &&
                        it.readAt == Instant.fromEpochMilliseconds(4500L)
                },
            )
        }
        coVerify(exactly = 1) { historyRepo.resetHistoryByMangaId(100L) }
        // Stale re-favorite for old source (id=100L) was suppressed; only un-favorite (favoriteAt = null) happened!
        coVerify(exactly = 1) { mangaRepo.update(match { it.id == 100L && it.favoriteAt == null }) }
        coVerify(exactly = 0) { mangaRepo.update(match { it.id == 100L && it.favoriteAt != null }) }

        syncDb.close()
    }

    @Test
    fun `stale offline chapter progress does not clobber newer chapter progress via LWW entity clock`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)

        val mangaRef = SyncMangaRef(5L, "/manga/dandadan")
        val manga = Manga.create().copy(id = 50L, source = 5L, url = "/manga/dandadan", title = "Dandadan")
        val chMeta = SyncChapterMetadata(url = "/ch/12", name = "Chapter 12", chapterNumber = 12.0)
        val chapter = Chapter.create().copy(
            id = 500L,
            mangaId = 50L,
            url = "/ch/12",
            name = "Chapter 12",
            number = "12",
        )

        coEvery { mangaRepo.getMangaByUrlAndSourceId("/manga/dandadan", 5L) } returns manga
        coEvery { chapterRepo.getChapterByUrlAndMangaId("/ch/12", 50L) } returns chapter

        val applier =
            SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, mockk(relaxed = true))

        val newerOp = SyncOperation(
            opId = "ch-new",
            deviceId = "dev-b",
            seq = 2,
            timestamp = 2000L,
            type = SyncOpType.CHAPTER_PROGRESS,
            manga = mangaRef,
            mangaMeta = SyncMangaMetadata(title = "Dandadan"),
            chapter = chMeta,
            read = false,
            bookmark = false,
            lastPageRead = 25,
        )
        val staleOfflineOp = SyncOperation(
            opId = "ch-old",
            deviceId = "dev-a",
            seq = 1,
            timestamp = 1000L,
            type = SyncOpType.CHAPTER_PROGRESS,
            manga = mangaRef,
            mangaMeta = SyncMangaMetadata(title = "Dandadan"),
            chapter = chMeta,
            read = false,
            bookmark = false,
            lastPageRead = 7,
        )

        applier.applyOperations(listOf(newerOp, staleOfflineOp)) shouldBe 2
        coVerify(exactly = 1) { chapterRepo.update(match { it.id == 500L && it.lastPageRead == 25 }) }
        coVerify(exactly = 0) { chapterRepo.update(match { it.id == 500L && it.lastPageRead == 7 }) }
        syncDb.close()
    }

    @Test
    fun `history upsert sends only read_duration delta when updating an existing row`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)

        val mangaRef = SyncMangaRef(7L, "/manga/frieren")
        val manga = Manga.create().copy(id = 70L, source = 7L, url = "/manga/frieren", title = "Frieren")
        val chMeta = SyncChapterMetadata(url = "/ch/30", name = "Chapter 30", chapterNumber = 30.0)
        val chapter = Chapter.create().copy(
            id = 700L,
            mangaId = 70L,
            url = "/ch/30",
            name = "Chapter 30",
            number = "30",
        )

        coEvery { mangaRepo.getMangaByUrlAndSourceId("/manga/frieren", 7L) } returns manga
        coEvery { chapterRepo.getChapterByUrlAndMangaId("/ch/30", 70L) } returns chapter
        coEvery { historyRepo.getHistoryByMangaId(70L) } returns listOf(
            tachiyomi.domain.history.model.History(
                id = 1L,
                chapterId = 700L,
                readAt = Instant.fromEpochMilliseconds(1000L),
                readDuration = 60_000L,
            ),
        )

        val applier =
            SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, mockk(relaxed = true))

        val op1 = SyncOperation(
            opId = "hist-1",
            deviceId = "dev-b",
            seq = 1,
            timestamp = 2000L,
            type = SyncOpType.HISTORY_UPSERT,
            manga = mangaRef,
            mangaMeta = SyncMangaMetadata(title = "Frieren"),
            chapter = chMeta,
            readAtMs = 2000L,
            readDurationMs = 90_000L,
        )
        val op2 = SyncOperation(
            opId = "hist-2",
            deviceId = "dev-c",
            seq = 2,
            timestamp = 3000L,
            type = SyncOpType.HISTORY_UPSERT,
            manga = mangaRef,
            mangaMeta = SyncMangaMetadata(title = "Frieren"),
            chapter = chMeta,
            readAtMs = 3000L,
            readDurationMs = 50_000L,
        )

        applier.applyOperations(listOf(op1, op2)) shouldBe 2
        coVerify(exactly = 1) {
            historyRepo.upsertHistory(
                match {
                    it.chapterId == 700L &&
                        it.readAt == Instant.fromEpochMilliseconds(2000L) &&
                        it.sessionReadDuration == 30_000L
                },
            )
        }
        coVerify(exactly = 1) {
            historyRepo.upsertHistory(
                match {
                    it.chapterId == 700L &&
                        it.readAt == Instant.fromEpochMilliseconds(3000L) &&
                        it.sessionReadDuration == 0L
                },
            )
        }
        syncDb.close()
    }

    @Test
    fun `applyCategoryReorder keeps protected vault categories fixed in place`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)

        coEvery { categoryRepo.getAll() } returns listOf(
            tachiyomi.domain.category.model.Category(id = 1L, name = "Action", order = 0L, flags = 0L),
            tachiyomi.domain.category.model.Category(id = 2L, name = "Vault", order = 1L, flags = 0L),
            tachiyomi.domain.category.model.Category(id = 3L, name = "Comedy", order = 2L, flags = 0L),
        )

        val applier =
            SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, mockk(relaxed = true))
        val reorderOp = SyncOperation(
            opId = "reorder-1",
            deviceId = "dev-a",
            seq = 1,
            timestamp = 5000L,
            type = SyncOpType.CATEGORY_REORDER,
            categoryNames = listOf("Vault", "Comedy", "Action"),
        )

        val result = applier.applyOperationsWithResult(
            operations = listOf(reorderOp),
            protectedCategoryIds = setOf(2L),
        )

        result.appliedOps shouldBe 1
        result.failedOps shouldBe 0
        // Vault (id=2) stays pinned at index 1 while Comedy (3) and Action (1) swap around it.
        coVerify(exactly = 1) { categoryRepo.updateAllOrders(listOf(3L, 2L, 1L)) }
        syncDb.close()
    }

    @Test
    fun `applyOperationsWithResult tracks failedOps without marking failed op applied`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)

        coEvery { categoryRepo.getAll() } returns emptyList()
        coEvery { categoryRepo.insert(match { it.name == "Broken" }) } throws IllegalStateException("disk busy")

        val applier =
            SyncApplier(syncDb, mangaRepo, chapterRepo, historyRepo, categoryRepo, extRepo, mockk(relaxed = true))
        val ops = listOf(
            SyncOperation("ok-1", "dev-a", 1, 1000L, SyncOpType.CATEGORY_UPSERT, categoryName = "Healthy"),
            SyncOperation("bad-2", "dev-a", 2, 1001L, SyncOpType.CATEGORY_UPSERT, categoryName = "Broken"),
        )

        val result = applier.applyOperationsWithResult(ops)
        result.appliedOps shouldBe 1
        result.failedOps shouldBe 1
        syncDb.getAppliedOpIds(listOf("ok-1", "bad-2")) shouldBe setOf("ok-1")
        syncDb.close()
    }

    @Test
    fun `batched DatabaseTransactionRunner rolls back on error and falls back to per-op apply`() = runTest {
        val syncDb = inMemorySyncDb()
        val mangaRepo = mockk<MangaRepositoryImpl>(relaxed = true)
        val chapterRepo = mockk<ChapterRepositoryImpl>(relaxed = true)
        val historyRepo = mockk<HistoryRepositoryImpl>(relaxed = true)
        val categoryRepo = mockk<CategoryRepositoryImpl>(relaxed = true)
        val extRepo = mockk<ExtensionStoreRepositoryImpl>(relaxed = true)
        var txCalls = 0
        val txRunner = object : tachiyomi.data.DatabaseTransactionRunner {
            override suspend fun <T> runInTransaction(block: suspend () -> T): T {
                txCalls++
                return block()
            }
        }
        coEvery { categoryRepo.getAll() } returns emptyList()
        coEvery { categoryRepo.insert(match { it.name == "BadCat" }) } throws IllegalStateException("constraint")

        val applier = SyncApplier(
            syncDb = syncDb,
            mangaRepository = mangaRepo,
            chapterRepository = chapterRepo,
            historyRepository = historyRepo,
            categoryRepository = categoryRepo,
            extensionStoreRepository = extRepo,
            trackRepository = mockk(relaxed = true),
            portableRepoSyncBridgeHolder = PortableRepoSyncBridgeHolder(),
            transactionRunner = txRunner,
        )
        val ops = listOf(
            SyncOperation("b-1", "dev-a", 1, 1000L, SyncOpType.CATEGORY_UPSERT, categoryName = "GoodCat1"),
            SyncOperation("b-2", "dev-a", 2, 1001L, SyncOpType.CATEGORY_UPSERT, categoryName = "BadCat"),
            SyncOperation("b-3", "dev-a", 3, 1002L, SyncOpType.CATEGORY_UPSERT, categoryName = "GoodCat2"),
        )

        val result = applier.applyOperationsWithResult(ops)
        txCalls shouldBe 1
        result.appliedOps shouldBe 2
        result.failedOps shouldBe 1
        syncDb.getAppliedOpIds(listOf("b-1", "b-2", "b-3")) shouldBe setOf("b-1", "b-3")
        syncDb.close()
    }
}
