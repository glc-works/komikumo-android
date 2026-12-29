package mihon.feature.migration.background

import android.content.Context
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.background.MigrationEntry.State
import mihon.feature.migration.background.MigrationSourceGate.OfflineException
import mihon.feature.profile.ProfileState
import mihon.feature.social.CloudSourceAvailabilityRecord
import mihon.feature.social.CloudWorkDetailsResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.chapter.interactor.GetChapterSummaryByMangaId
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import java.io.File
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class MigrationRunnerTest {

    @TempDir
    lateinit var directory: File

    private val library = ConcurrentHashMap<Long, Manga>()
    private val chapterCounts = ConcurrentHashMap<Long, Long>()
    private val chapterFetches = Collections.synchronizedList(mutableListOf<Long>())
    private val migrations = Collections.synchronizedList(mutableListOf<Pair<Long, Long>>())
    private val sourcesById = ConcurrentHashMap<Long, Source>()
    private val finished = Collections.synchronizedList(mutableListOf<Pair<Long, Long>>())
    private val deletedDownloads = Collections.synchronizedList(mutableListOf<Long>())
    private var onMigrate: suspend () -> Boolean = { true }
    private var onDeleteDownloads: suspend () -> Unit = {}
    private var remoteFailure: Throwable? = null
    private var availability: List<CloudSourceAvailabilityRecord>? = null

    private val readers = OpenReaderTracker()
    private val migrateManga = mockk<MigrateMangaUseCase> {
        coEvery { this@mockk.invoke(any(), any(), any(), any(), any()) } coAnswers {
            onMigrate().also { if (it) migrations += firstArg<Manga>().id to secondArg<Manga>().id }
        }
        coEvery { finish(any(), any(), any()) } answers {
            finished += firstArg<Manga>().id to secondArg<Manga>().id
        }
        coEvery { deleteDownloads(any()) } coAnswers {
            onDeleteDownloads()
            deletedDownloads += firstArg<Manga>().id
        }
    }

    @Test
    fun `leaves a match for the user to confirm`() = test {
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE)))

        runner(queue).run()

        assertEquals(State.MATCHED, queue.current()[1L]?.state)
        assertEquals(TARGET, queue.current()[1L]?.target?.mangaId)
        assertTrue(migrations.isEmpty())
    }

    @Test
    fun `migrates a confirmed match without fetching its chapters again`() = test {
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE)))
        runner(queue).run()
        queue.confirm(listOf(1L), replace = true, flags = setOf(MigrationFlag.CHAPTER))

        runner(queue).run()

        assertEquals(listOf(1L to TARGET), migrations)
        assertEquals(listOf(TARGET), chapterFetches)
        assertNull(queue.current()[1L])
        assertEquals(1, queue.current().movedCount)
        coVerify(exactly = 1) {
            migrateManga(any(), any(), replace = true, flags = setOf(MigrationFlag.CHAPTER), fetchChapters = false)
        }
    }

    @Test
    fun `fetches the chapters again when the match is old`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now() - 2.hours)

        runner(queue).run()

        assertEquals(listOf(TARGET), chapterFetches)
        assertEquals(listOf(1L to TARGET), migrations)
    }

    @Test
    fun `finishes an interrupted migration after the app was closed`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now() - 2.hours)
        queue.startMigration(queue.current()[1L]!!)
        // Already switched when the app was closed
        library[1L] = manga(1L, source = OLD_SOURCE, favoriteAt = null)
        library[TARGET] = manga(TARGET, source = SOURCE, url = TARGET_URL)

        val restored = queue()
        runner(restored).run()

        // Copying again could overwrite what was read in the meantime
        assertEquals(listOf(1L to TARGET), finished)
        assertTrue(migrations.isEmpty())
        assertTrue(chapterFetches.isEmpty())
        assertNull(restored.current()[1L])
        assertEquals(1, restored.current().movedCount)
    }

    @Test
    fun `starts over a migration that was interrupted before the switch`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now())
        queue.startMigration(queue.current()[1L]!!)

        val restored = queue()
        runner(restored).run()

        assertEquals(listOf(1L to TARGET), migrations)
        assertTrue(finished.isEmpty())
        assertNull(restored.current()[1L])
    }

    @Test
    fun `drops a title the user took out of the library before the switch`() = test {
        val queue = queue()
        val flags = setOf(MigrationFlag.REMOVE_DOWNLOAD)
        queue.confirmedMatch(fetchedAt = Clock.System.now(), flags = flags)
        queue.startMigration(queue.current()[1L]!!)
        library[1L] = manga(1L, source = OLD_SOURCE, favoriteAt = null)

        val restored = queue()
        runner(restored).run()

        assertTrue(finished.isEmpty())
        assertTrue(deletedDownloads.isEmpty())
        assertNull(restored.current()[1L])
        assertEquals(0, restored.current().movedCount)
    }

    @Test
    fun `only deletes the downloads when the app was closed while doing that`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now(), flags = setOf(MigrationFlag.REMOVE_DOWNLOAD))
        queue.startMigration(queue.current()[1L]!!)
        queue.markMoved(1L)

        val restored = queue()
        runner(restored).run()

        assertTrue(finished.isEmpty())
        assertTrue(migrations.isEmpty())
        assertEquals(listOf(1L), deletedDownloads)
        assertEquals(1, restored.current().movedCount)
    }

    @Test
    fun `is done with a title only once its downloads are deleted`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now(), flags = setOf(MigrationFlag.REMOVE_DOWNLOAD))
        val deleting = CompletableDeferred<Unit>()
        val delete = CompletableDeferred<Unit>()
        onDeleteDownloads = {
            deleting.complete(Unit)
            delete.await()
        }

        val run = launch { runner(queue).run() }
        deleting.await()

        assertEquals(State.MIGRATING, queue().current()[1L]?.state)
        // The reader doesn't wait for it
        readers.onOpened(reader = "reader", mangaId = 1L)
        delete.complete(Unit)
        run.join()
        assertEquals(listOf(1L), deletedDownloads)
        assertNull(queue.current()[1L])
    }

    @Test
    fun `cancelling finishes the title that is halfway and starts no other`() = test {
        val queue = queue()
        library[2L] = manga(2L, source = OLD_SOURCE)
        queue.confirmedMatch(fetchedAt = Clock.System.now())
        queue.add(listOf(2L), "main", MigrationSearch(listOf(SOURCE)))
        queue.finishSearch(queue.current()[2L]!!, target(Clock.System.now()), incomplete = false, hide = false)
        queue.confirm(listOf(2L), replace = true, flags = emptySet())
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        onMigrate = {
            started.complete(Unit)
            finish.await()
            true
        }

        val run = launch { runner(queue).run() }
        started.await()
        run.cancel()
        queue.cancel()
        finish.complete(Unit)
        run.join()

        assertEquals(listOf(1L to TARGET), migrations)
        assertNull(queue.current()[1L])
        assertEquals(State.MATCHED, queue.current()[2L]?.state)
    }

    @Test
    fun `a failed migration is reported and not tried again by itself`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now())
        onMigrate = { false }

        runner(queue).run()

        assertEquals(State.MATCHED, queue.current()[1L]?.state)
        assertTrue(queue.current()[1L]!!.failed)
        assertEquals(1, queue.current().failedCount)
        assertFalse(runner(queue).hasWork())
    }

    @Test
    fun `waits for a title to be closed in the reader`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now())
        readers.onOpened(reader = "reader", mangaId = 1L)

        runner(queue).run()

        assertTrue(migrations.isEmpty())
        assertEquals(State.QUEUED, queue.current()[1L]?.state)

        readers.onClosed("reader")
        assertTrue(runner(queue).hasWork())
        runner(queue).run()

        assertEquals(listOf(1L to TARGET), migrations)
    }

    @Test
    fun `doesn't migrate to another title that took over the id`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now())
        library[TARGET] = manga(TARGET, source = SOURCE, url = "/something-else")

        runner(queue).run()

        assertTrue(migrations.isEmpty())
        assertEquals(State.NOT_FOUND, queue.current()[1L]?.state)
        assertTrue(queue.current()[1L]!!.failed)
    }

    @Test
    fun `drops a title that left the library`() = test {
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now())
        library[1L] = manga(1L, source = OLD_SOURCE, favoriteAt = null)

        runner(queue).run()

        assertTrue(migrations.isEmpty())
        assertNull(queue.current()[1L])
    }

    @Test
    fun `keeps a title in the list when a source failed`() = test {
        sourcesById[SOURCE] = source(SOURCE) { throw HttpException(500) }
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE), hideUnmatched = true))

        runner(queue).run()

        assertEquals(State.NOT_FOUND, queue.current()[1L]?.state)
        assertTrue(queue.current()[1L]!!.incomplete)
    }

    @Test
    fun `goes on without an extension that doesn't fit the app`() = test {
        sourcesById[SOURCE] = source(SOURCE) { throw NoSuchMethodError("getSearchManga") }
        otherSourceWithMatch(chapterCount = 10)
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        assertEquals(OTHER_TARGET, queue.current()[1L]?.target?.mangaId)
        assertTrue(queue.current()[1L]!!.incomplete)
    }

    @Test
    fun `leaves everything in the queue when the network is gone`() = test {
        sourcesById[SOURCE] = source(SOURCE) { throw UnknownHostException() }
        remoteFailure = UnknownHostException()
        library[2L] = manga(2L, source = OLD_SOURCE)
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now() - 2.hours)
        queue.add(listOf(2L), "main", MigrationSearch(listOf(SOURCE), hideUnmatched = true))

        assertThrows<OfflineException> { runner(queue).run(MigrationSourceGate(isOnline = { false })) }

        assertEquals(State.QUEUED, queue.current()[1L]?.state)
        assertEquals(State.SEARCHING, queue.current()[2L]?.state)
        assertEquals(0, queue.current().failedCount)
    }

    @Test
    fun `leaves a source alone that blocks only the chapters`() = test {
        chapterCounts[TARGET] = 0
        remoteFailure = HttpException(403)
        val ids = (1L..9L).toList()
        ids.forEach { library[it] = manga(it, source = OLD_SOURCE) }
        val queue = queue()
        queue.add(ids, "main", MigrationSearch(listOf(SOURCE)))

        runner(queue).run()

        // Three in a row, next to at most two that were already on their way
        assertTrue(chapterFetches.size in 3..5)
        assertEquals(ids.size, queue.current().incompleteCount)
    }

    @Test
    fun `drops a title no source has if the user wants that`() = test {
        sourcesById[SOURCE] = source(SOURCE) { emptyList() }
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE), hideUnmatched = true))

        runner(queue).run()

        assertNull(queue.current()[1L])
    }

    @Test
    fun `stops at the first source with a match`() = test {
        sourcesById[OTHER_SOURCE] = source(OTHER_SOURCE) { error("Not needed") }
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        val entry = queue.current()[1L]
        assertEquals(TARGET, entry?.target?.mangaId)
        assertEquals(false, entry?.incomplete)
    }

    @Test
    fun `asks a source the catalog knows to have the title first`() = test {
        sourcesById[SOURCE] = source(SOURCE) { error("Not needed") }
        otherSourceWithMatch(chapterCount = 10)
        availability = listOf(CloudSourceAvailabilityRecord("mihon:$OTHER_SOURCE", latestChapter = 10.0))
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        assertEquals(OTHER_TARGET, queue.current()[1L]?.target?.mangaId)
        assertEquals(false, queue.current()[1L]?.incomplete)
    }

    @Test
    fun `goes on to the other sources when the catalog was wrong`() = test {
        sourcesById[OTHER_SOURCE] = source(OTHER_SOURCE) { emptyList() }
        availability = listOf(CloudSourceAvailabilityRecord("mihon:$OTHER_SOURCE", latestChapter = 10.0))
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        assertEquals(TARGET, queue.current()[1L]?.target?.mangaId)
    }

    @Test
    fun `asks no other source once a match is as far as the catalog knows`() = test {
        sourcesById[SOURCE] = source(SOURCE) { error("Not needed") }
        otherSourceWithMatch(chapterCount = 10)
        availability = listOf(CloudSourceAvailabilityRecord("mihon:$OTHER_SOURCE", latestChapter = 10.0))
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE), prioritizeByChapters = true))

        runner(queue).run()

        assertEquals(OTHER_TARGET, queue.current()[1L]?.target?.mangaId)
        assertEquals(false, queue.current()[1L]?.incomplete)
    }

    @Test
    fun `keeps the user's order when the catalog's source is behind the title`() = test {
        chapterCounts[1L] = 12
        sourcesById[OTHER_SOURCE] = source(OTHER_SOURCE) { error("Not needed") }
        availability = listOf(CloudSourceAvailabilityRecord("mihon:$OTHER_SOURCE", latestChapter = 10.0))
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        assertEquals(TARGET, queue.current()[1L]?.target?.mangaId)
    }

    @Test
    fun `looks for newer chapters elsewhere when the catalog's source has none`() = test {
        chapterCounts[1L] = 10
        chapterCounts[TARGET] = 12
        otherSourceWithMatch(chapterCount = 10)
        availability = listOf(CloudSourceAvailabilityRecord("mihon:$OTHER_SOURCE", latestChapter = 10.0))
        val search = MigrationSearch(
            sourceIds = listOf(OTHER_SOURCE, SOURCE),
            prioritizeByChapters = true,
            hideWithoutUpdates = true,
        )
        val queue = queue()
        queue.add(listOf(1L), "main", search)

        runner(queue).run()

        assertEquals(TARGET, queue.current()[1L]?.target?.mangaId)
    }

    @Test
    fun `compares all sources when the match is behind the title itself`() = test {
        chapterCounts[1L] = 12
        chapterCounts[TARGET] = 12
        otherSourceWithMatch(chapterCount = 10)
        availability = listOf(CloudSourceAvailabilityRecord("mihon:$OTHER_SOURCE", latestChapter = 10.0))
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE), prioritizeByChapters = true))

        runner(queue).run()

        assertEquals(TARGET, queue.current()[1L]?.target?.mangaId)
    }

    @Test
    fun `asks a source for at most three titles at the same time`() = test {
        var running = 0
        var most = 0
        val lock = Any()
        sourcesById[SOURCE] = source(SOURCE) {
            synchronized(lock) { most = maxOf(most, ++running) }
            delay(50)
            synchronized(lock) { running-- }
            emptyList()
        }
        val ids = (1L..9L).toList()
        ids.forEach { library[it] = manga(it, source = OLD_SOURCE) }
        val queue = queue()
        queue.add(ids, "main", MigrationSearch(listOf(SOURCE)))

        runner(queue).run()

        assertEquals(3, most)
        assertEquals(ids.size, queue.current().entries.count { it.state == State.NOT_FOUND })
    }

    @Test
    fun `goes on with other titles while a source is busy`() = test {
        val running = ConcurrentHashMap<Long, Int>()
        var mostPerSource = 0
        var mostAtOnce = 0
        val lock = Any()
        listOf(SOURCE, OTHER_SOURCE).forEach { id ->
            sourcesById[id] = source(id) {
                synchronized(lock) {
                    running.merge(id, 1, Int::plus)
                    mostPerSource = maxOf(mostPerSource, running.values.max())
                    mostAtOnce = maxOf(mostAtOnce, running.values.sum())
                }
                delay(50)
                synchronized(lock) { running.merge(id, -1, Int::plus) }
                emptyList()
            }
        }
        val ids = (1L..12L).toList()
        ids.forEach { library[it] = manga(it, source = OLD_SOURCE) }
        val queue = queue()
        queue.add(ids, "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        assertEquals(3, mostPerSource)
        assertTrue(mostAtOnce > 3)
    }

    @Test
    fun `asks the same site under another engine first`() = test {
        sourcesById[OLD_SOURCE] = StubSource(id = OLD_SOURCE, language = "en", name = "Asura Scans")
        sourcesById[SOURCE] = source(SOURCE) { error("Not needed") }
        otherSourceWithMatch(chapterCount = 10, name = "AsuraScans")
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        assertEquals(OTHER_TARGET, queue.current()[1L]?.target?.mangaId)
        assertEquals(false, queue.current()[1L]?.incomplete)
    }

    @Test
    fun `keeps the user's order when the same site is behind the title`() = test {
        chapterCounts[1L] = 12
        sourcesById[OLD_SOURCE] = StubSource(id = OLD_SOURCE, language = "en", name = "Asura Scans")
        sourcesById[OTHER_SOURCE] = source(OTHER_SOURCE, name = "Asura Scans") { error("Not needed") }
        availability = listOf(CloudSourceAvailabilityRecord("mihon:$OTHER_SOURCE", latestChapter = 10.0))
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE, OTHER_SOURCE)))

        runner(queue).run()

        assertEquals(TARGET, queue.current()[1L]?.target?.mangaId)
    }

    @Test
    fun `stops searching a title once the user skips it`() = test {
        val started = CompletableDeferred<Unit>()
        sourcesById[SOURCE] = source(SOURCE) {
            started.complete(Unit)
            CompletableDeferred<List<SManga>>().await()
        }
        val queue = queue()
        queue.add(listOf(1L), "main", MigrationSearch(listOf(SOURCE)))

        val run = async { runner(queue).run() }
        started.await()
        queue.remove(listOf(1L))
        run.await()

        assertTrue(queue.current().entries.isEmpty())
    }

    @Test
    fun `migrates a title that is confirmed while others are searched`() = test {
        val finishSearch = CompletableDeferred<List<SManga>>()
        sourcesById[SOURCE] = source(SOURCE) { finishSearch.await() }
        library[2L] = manga(2L, source = OLD_SOURCE)
        val queue = queue()
        queue.confirmedMatch(fetchedAt = Clock.System.now())
        queue.add(listOf(2L), "main", MigrationSearch(listOf(SOURCE)))

        val run = launch { runner(queue).run() }
        queue.session.first { it[1L] == null }

        assertNotNull(queue.current()[2L])
        assertEquals(listOf(1L to TARGET), migrations)
        finishSearch.complete(emptyList())
        run.join()
    }

    /** In real time, as the test dispatcher would skip the timeouts while a search runs on the IO dispatcher. */
    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) {
        library[1L] = manga(1L, source = OLD_SOURCE)
        library[TARGET] = manga(TARGET, source = SOURCE, favoriteAt = null, url = TARGET_URL)
        chapterCounts[TARGET] = 10
        sourcesById[SOURCE] = source(SOURCE) { listOf(result()) }
        withTimeout(30.seconds) { block() }
    }

    private fun otherSourceWithMatch(chapterCount: Long, name: String = "Source $OTHER_SOURCE") {
        library[OTHER_TARGET] = manga(OTHER_TARGET, source = OTHER_SOURCE, favoriteAt = null, url = TARGET_URL)
        chapterCounts[OTHER_TARGET] = chapterCount
        sourcesById[OTHER_SOURCE] = source(OTHER_SOURCE, name) { listOf(result()) }
    }

    private suspend fun MigrationQueue.confirmedMatch(
        fetchedAt: Instant,
        flags: Set<MigrationFlag> = setOf(MigrationFlag.CHAPTER),
    ) {
        add(listOf(1L), "main", MigrationSearch(listOf(SOURCE)))
        finishSearch(current()[1L]!!, target(fetchedAt), incomplete = false, hide = false)
        confirm(listOf(1L), replace = true, flags = flags)
    }

    private fun target(fetchedAt: Instant) =
        MigrationTarget(TARGET, SOURCE, TARGET_URL, chaptersFetchedAt = fetchedAt.toEpochMilliseconds())

    private fun queue(): MigrationQueue {
        val context = mockk<Context> { every { noBackupFilesDir } returns directory }
        return MigrationQueue(MigrationSessionStore(context, Json))
    }

    private fun runner(queue: MigrationQueue): MigrationRunner {
        val sourceManager = mockk<SourceManager> {
            coEvery { this@mockk.get(any()) } answers { sourcesById[firstArg()] }
            coEvery { getOrStub(any()) } answers {
                sourcesById[firstArg()] ?: StubSource(id = firstArg(), language = "", name = "")
            }
        }
        val getManga = mockk<GetManga> {
            coEvery { await(any()) } answers { library[firstArg()] }
        }
        val networkToLocalManga = mockk<NetworkToLocalManga> {
            coEvery { this@mockk.invoke(any<Manga>()) } answers {
                val found = firstArg<Manga>()
                library.values.single { it.source == found.source && it.url == found.url }
            }
        }
        val getChapterSummaryByMangaId = mockk<GetChapterSummaryByMangaId> {
            coEvery { await(any()) } answers {
                val count = chapterCounts[firstArg()] ?: 0
                ChapterSummary(count, count.toDouble().takeIf { count > 0 })
            }
        }
        val updateMangaFromRemote = mockk<UpdateMangaFromRemote> {
            coEvery { this@mockk.invoke(any<Manga>(), any(), any(), any(), any()) } answers {
                if (thirdArg()) chapterFetches += firstArg<Manga>().id
                remoteFailure?.let { Result.failure(it) } ?: Result.success(mockk())
            }
        }
        return MigrationRunner(
            queue = queue,
            openReaders = readers,
            sourceManager = sourceManager,
            getManga = getManga,
            networkToLocalManga = networkToLocalManga,
            getChapterSummaryByMangaId = getChapterSummaryByMangaId,
            updateMangaFromRemote = updateMangaFromRemote,
            migrateManga = migrateManga,
            catalog = MigrationCatalog(
                scope = CoroutineScope(Dispatchers.Default),
                bridge = mockk { every { cachedWorkIdForManga(any()) } returns "work" },
                client = mockk {
                    every { isEnabled() } returns true
                    coEvery { fetchWorkDetails("work") } answers {
                        availability?.let { CloudWorkDetailsResponse(workId = "work", sourceAvailability = it) }
                    }
                },
                getCategories = mockk { coEvery { await(any()) } returns emptyList() },
                profileManager = mockk { every { state } returns MutableStateFlow(ProfileState()) },
            ),
        )
    }

    @Suppress("DEPRECATION")
    private fun source(
        id: Long,
        name: String = "Source $id",
        search: suspend () -> List<SManga>,
    ) = mockk<Source> {
        every { this@mockk.id } returns id
        every { this@mockk.name } returns name
        every { lang } returns "en"
        every { getFilterList() } returns FilterList()
        coEvery { getSearchManga(any(), any(), any()) } coAnswers { MangasPage(search(), hasNextPage = false) }
    }

    private fun result() = SManga.create().apply {
        title = "Title"
        url = TARGET_URL
    }

    private fun manga(
        id: Long,
        source: Long,
        favoriteAt: Instant? = Instant.fromEpochMilliseconds(1_000),
        url: String = "/$id",
    ) = Manga.create().copy(
        id = id,
        source = source,
        url = url,
        title = "Title",
        favoriteAt = favoriteAt,
        thumbnailUrl = "https://example.org/cover.png",
    )

    companion object {
        private const val OLD_SOURCE = 5L
        private const val SOURCE = 10L
        private const val OTHER_SOURCE = 20L
        private const val TARGET = 100L
        private const val OTHER_TARGET = 200L
        private const val TARGET_URL = "/target"
    }
}
