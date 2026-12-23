package mihon.feature.migration.background

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpenReaderTrackerTest {

    private val tracker = OpenReaderTracker()

    @Test
    fun `doesn't run while one of the titles is open`() = runTest {
        var runs = 0
        tracker.onOpened(reader = "reader", mangaId = 1L)

        assertFalse(tracker.runIfClosed(setOf(1L, 100L)) { runs++ })
        assertTrue(tracker.runIfClosed(setOf(2L)) { runs++ })
        tracker.onClosed("reader")
        assertTrue(tracker.runIfClosed(setOf(1L, 100L)) { runs++ })

        assertEquals(2, runs)
    }

    @Test
    fun `a reader waits for a migration that is under way`() = runTest {
        val migrated = CompletableDeferred<Unit>()
        launch { tracker.runIfClosed(setOf(1L)) { migrated.await() } }
        runCurrent()
        val opening = launch { tracker.onOpened(reader = "reader", mangaId = 1L) }
        runCurrent()

        assertFalse(opening.isCompleted)
        migrated.complete(Unit)
        opening.join()

        assertEquals(setOf(1L), tracker.currentOpenMangaIds)
    }

    @Test
    fun `a reader that was closed while waiting isn't registered`() = runTest {
        val migrated = CompletableDeferred<Unit>()
        launch { tracker.runIfClosed(setOf(1L)) { migrated.await() } }
        runCurrent()
        val opening = launch { tracker.onOpened(reader = "reader", mangaId = 1L) }
        runCurrent()

        opening.cancel()
        migrated.complete(Unit)
        opening.join()

        assertEquals(emptySet<Long>(), tracker.currentOpenMangaIds)
    }
}
