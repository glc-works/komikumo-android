package mihon.feature.migration.background

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.domain.migration.models.MigrationFlag
import mihon.feature.migration.background.MigrationEntry.State
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class MigrationQueueTest {

    @TempDir
    lateinit var directory: File

    private val search = MigrationSearch(sourceIds = listOf(10L, 20L))
    private val target = MigrationTarget(mangaId = 100L, source = 10L, url = "/target")

    @Test
    fun `carries on from disk after the app was closed`() = runTest {
        val queue = queue()
        queue.add(listOf(1L, 2L), "main", search)
        queue.match(1L)
        queue.confirm(listOf(1L), replace = false, flags = setOf(MigrationFlag.CHAPTER, MigrationFlag.NOTES))
        queue.startMigration(queue.current()[1L]!!)

        val restored = queue().current()

        assertEquals(queue.current(), restored)
        assertEquals(State.MIGRATING, restored[1L]?.state)
        assertEquals(false, restored[1L]?.replace)
        assertEquals(
            setOf(MigrationFlag.CHAPTER, MigrationFlag.NOTES),
            MigrationFlag.fromBit(restored[1L]!!.flags),
        )
        assertEquals(State.SEARCHING, restored[2L]?.state)
        assertEquals(1L, restored.nextToMigrate(emptySet())?.mangaId)
    }

    @Test
    fun `starts empty when the saved session can't be read`() = runTest {
        File(directory, "migration_session.json").writeText("{\"entries\":")

        assertEquals(MigrationSession(), queue().current())
    }

    @Test
    fun `holds a title once and leaves a confirmed one alone`() = runTest {
        val queue = queue()
        queue.add(listOf(1L, 1L, 2L), "main", search)
        queue.match(1L)
        queue.match(2L)
        queue.confirm(listOf(1L), replace = true, flags = emptySet())

        queue.add(listOf(1L, 2L), "main", search.copy(deepSearch = true))

        val session = queue.current()
        assertEquals(listOf(1L, 2L), session.entries.map { it.mangaId })
        assertEquals(State.QUEUED, session[1L]?.state)
        assertEquals(State.SEARCHING, session[2L]?.state)
        assertTrue(session.searches.getValue(session[2L]!!.searchId).deepSearch)
        assertFalse(session.searches.getValue(session[1L]!!.searchId).deepSearch)
    }

    @Test
    fun `ignores synthetic ids`() = runTest {
        val queue = queue()
        queue.add(listOf(-5L, 0L, 1L), "main", search)
        queue.pick(1L, targetId = -7L)

        assertEquals(listOf(1L), queue.current().entries.map { it.mangaId })
        assertNull(queue.current()[1L]?.pickedMangaId)
    }

    @Test
    fun `confirms only titles with a match`() = runTest {
        val queue = queue()
        queue.add(listOf(1L, 2L, 3L), "main", search)
        queue.match(1L)
        queue.finishSearch(queue.current()[2L]!!, target = null, incomplete = false, hide = false)

        queue.confirm(listOf(1L, 2L, 3L), replace = true, flags = emptySet())

        assertEquals(
            listOf(State.QUEUED, State.NOT_FOUND, State.SEARCHING),
            queue.current().entries.map { it.state },
        )
    }

    @Test
    fun `cancelling keeps the matches but none of them confirmed`() = runTest {
        val queue = queue()
        queue.add(listOf(1L, 2L, 3L, 4L), "main", search)
        listOf(1L, 2L, 3L).forEach { queue.match(it) }
        queue.confirm(listOf(1L, 2L), replace = true, flags = emptySet())
        queue.startMigration(queue.current()[1L]!!)

        queue.cancel()

        val session = queue.current()
        // The one halfway through is finished, not dropped
        assertEquals(State.MIGRATING, session[1L]?.state)
        assertEquals(State.MATCHED, session[2L]?.state)
        assertEquals(State.MATCHED, session[3L]?.state)
        assertNull(session[4L])
    }

    @Test
    fun `discarding the list keeps only the title that is halfway`() = runTest {
        val queue = queue()
        queue.add(listOf(1L, 2L, 3L), "main", search)
        queue.match(1L)
        queue.match(2L)
        queue.confirm(listOf(1L, 2L), replace = true, flags = emptySet())
        queue.startMigration(queue.current()[1L]!!)

        queue.discard(listOf(1L, 2L, 3L))

        assertEquals(listOf(1L), queue.current().entries.map { it.mangaId })
    }

    @Test
    fun `doesn't apply a search result once the user picked another match`() = runTest {
        val queue = queue()
        queue.add(listOf(1L), "main", search)
        val searched = queue.current()[1L]!!
        queue.pick(1L, targetId = 200L)

        queue.finishSearch(searched, target, incomplete = false, hide = true)

        assertEquals(State.SEARCHING, queue.current()[1L]?.state)
        assertEquals(200L, queue.current()[1L]?.pickedMangaId)
    }

    @Test
    fun `doesn't start a migration that was taken back`() = runTest {
        val queue = queue()
        queue.add(listOf(1L), "main", search)
        queue.match(1L)
        queue.confirm(listOf(1L), replace = true, flags = emptySet())
        val confirmed = queue.current()[1L]!!

        queue.unconfirm(1L)

        assertFalse(queue.startMigration(confirmed))
        queue.finishMigration(1L, MigrationOutcome.FAILED)
        assertEquals(State.MATCHED, queue.current()[1L]?.state)
        assertFalse(queue.current()[1L]!!.failed)
        assertEquals(0, queue.current().failedCount)
    }

    @Test
    fun `keeps a failed title with its match`() = runTest {
        val queue = queue()
        queue.add(listOf(1L), "main", search)
        queue.match(1L)
        queue.confirm(listOf(1L), replace = true, flags = emptySet())
        queue.startMigration(queue.current()[1L]!!)

        queue.finishMigration(1L, MigrationOutcome.FAILED)

        val entry = queue.current()[1L]!!
        assertEquals(State.MATCHED, entry.state)
        assertEquals(target, entry.target)
        assertTrue(entry.failed)
        assertEquals(1, queue.current().failedCount)
        assertFalse(queue.current().hasWork(emptySet()))
    }

    @Test
    fun `searches again only for titles a source gave no answer for`() = runTest {
        val queue = queue()
        queue.add(listOf(1L, 2L), "main", MigrationSearch(listOf(10L)))
        queue.finishSearch(queue.current()[1L]!!, target = null, incomplete = true, hide = false)
        queue.finishSearch(queue.current()[2L]!!, target = null, incomplete = false, hide = false)

        queue.retry(listOf(1L, 2L))

        assertEquals(State.SEARCHING, queue.current()[1L]?.state)
        assertEquals(State.NOT_FOUND, queue.current()[2L]?.state)
    }

    @Test
    fun `a title open in the reader has to wait`() = runTest {
        val queue = queue()
        queue.add(listOf(1L), "main", search)
        queue.match(1L)
        queue.confirm(listOf(1L), replace = true, flags = emptySet())

        val session = queue.current()

        assertFalse(session.hasWork(openMangaIds = setOf(1L)))
        assertFalse(session.hasWork(openMangaIds = setOf(target.mangaId)))
        assertTrue(session.hasWork(openMangaIds = setOf(5L)))
    }

    private suspend fun MigrationQueue.match(mangaId: Long) {
        finishSearch(current()[mangaId]!!, target, incomplete = false, hide = false)
    }

    private fun queue(): MigrationQueue {
        val context = mockk<Context> { every { noBackupFilesDir } returns directory }
        return MigrationQueue(MigrationSessionStore(context, Json))
    }
}
