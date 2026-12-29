package mihon.feature.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.NoChaptersException
import java.net.SocketTimeoutException

class LibraryUpdateDiagnosticsTest {

    @Test
    fun `classifies HTTP 429, timeouts, challenge errors, and no chapters accurately`() {
        assertEquals(
            UpdateFailureCategory.HTTP_429,
            UpdateErrorClassifier.classify(IllegalStateException("HTTP error 429 Too Many Requests")),
        )
        assertEquals(
            UpdateFailureCategory.TIMEOUT,
            UpdateErrorClassifier.classify(SocketTimeoutException("Read timed out")),
        )
        assertEquals(
            UpdateFailureCategory.CHALLENGE_REQUIRED,
            UpdateErrorClassifier.classify(IllegalStateException("Cloudflare challenge required (403)")),
        )
        assertEquals(
            UpdateFailureCategory.NO_CHAPTERS,
            UpdateErrorClassifier.classify(NoChaptersException()),
        )
    }

    @Test
    fun `circuit breaker trips only for failing source and does not block healthy sources`() {
        val breaker = SourceCircuitBreaker(consecutiveFailureThreshold = 3)
        val badSource = 100L
        val goodSource = 200L

        assertFalse(breaker.recordFailure(badSource, UpdateFailureCategory.HTTP_429))
        assertFalse(breaker.recordFailure(badSource, UpdateFailureCategory.HTTP_429))
        assertTrue(breaker.recordFailure(badSource, UpdateFailureCategory.HTTP_429))
        assertTrue(breaker.isOpen(badSource))

        // Healthy source stays open for work and resets streak on success
        assertFalse(breaker.isOpen(goodSource))
        breaker.recordFailure(goodSource, UpdateFailureCategory.TIMEOUT)
        breaker.recordSuccess(goodSource)
        assertFalse(breaker.recordFailure(goodSource, UpdateFailureCategory.TIMEOUT))
        assertFalse(breaker.isOpen(goodSource))
    }

    @Test
    fun `recorder builds per-source breakdown and retryable manga IDs`() {
        val recorder = LibraryUpdateRunRecorder(startedAtMs = 1000L)
        recorder.recordSuccess(1L, "Source A", hasNewChapters = true)
        recorder.recordSuccess(1L, "Source A", hasNewChapters = false)
        recorder.recordFailure(2L, "Source B", mangaId = 55L, category = UpdateFailureCategory.HTTP_429)
        recorder.recordFailure(
            2L,
            "Source B",
            mangaId = 56L,
            category = UpdateFailureCategory.CIRCUIT_OPEN,
            circuitTripped = true,
        )

        val summary = recorder.buildSummary(finishedAtMs = 2000L)
        assertEquals(4, summary.totalAttempted)
        assertEquals(1, summary.totalUpdated)
        assertEquals(1, summary.totalUnchanged)
        assertEquals(2, summary.totalFailed)
        assertEquals(listOf(55L, 56L), summary.failedMangaIds)
        assertTrue(summary.formatConciseSummary().contains("HTTP 429: 1"))

        val store = LibraryUpdateDiagnosticsStore()
        store.publish(summary)
        assertEquals(listOf(55L, 56L), store.retryableMangaIds())
    }

    @Test
    fun `domain verification queue collapses multiple titles on same domain and rejects non-http schemes`() {
        val queue = DomainVerificationQueue()
        assertNull(queue.enqueue(1L, "Bad", "javascript:alert(1)", 10L, "XSS"))
        assertNull(queue.enqueue(1L, "File", "file:///etc/passwd", 11L, "File"))

        queue.enqueue(1L, "Example", "https://www.example.org/manga/a", 101L, "Series A", nowMs = 1000L)
        queue.enqueue(1L, "Example", "https://example.org/manga/b", 102L, "Series B", nowMs = 2000L)
        queue.enqueue(2L, "Other", "https://other.net/title/1", 201L, "Series C", nowMs = 3000L)

        assertEquals(2, queue.pendingDomains.value.size)
        val exampleEntry = queue.pendingDomains.value.first { it.domain == "example.org" }
        assertEquals(listOf(101L, 102L), exampleEntry.affectedMangaIds)
        assertEquals(listOf("Series A", "Series B"), exampleEntry.affectedTitles)

        val toRetry = queue.markVerifiedAndConsumeMangaIds("EXAMPLE.ORG")
        assertEquals(listOf(101L, 102L), toRetry)
        assertEquals(1, queue.pendingDomains.value.size)
    }

    @Test
    fun `transient and circuit-open update failures do not accumulate dead-source migration streaks`() {
        val store = LibraryUpdateDiagnosticsStore()
        repeat(3) { attempt ->
            val recorder = LibraryUpdateRunRecorder(startedAtMs = 1000L * (attempt + 1))
            recorder.recordFailure(1L, "Transient", mangaId = 10L, category = UpdateFailureCategory.HTTP_429)
            recorder.recordFailure(1L, "Transient", mangaId = 11L, category = UpdateFailureCategory.TIMEOUT)
            recorder.recordFailure(1L, "Transient", mangaId = 12L, category = UpdateFailureCategory.CHALLENGE_REQUIRED)
            recorder.recordFailure(1L, "Transient", mangaId = 13L, category = UpdateFailureCategory.CIRCUIT_OPEN)
            recorder.recordFailure(2L, "Dead", mangaId = 20L, category = UpdateFailureCategory.SOURCE_NOT_INSTALLED)
            recorder.recordFailure(2L, "Dead", mangaId = 21L, category = UpdateFailureCategory.NO_CHAPTERS)
            store.publish(recorder.buildSummary(finishedAtMs = 1500L * (attempt + 1)))
        }

        // Transient titles are still retryable, but must NOT trigger dead-source migration banners.
        assertTrue(store.retryableMangaIds().containsAll(listOf(10L, 11L, 12L, 13L, 20L, 21L)))
        assertEquals(0, store.failureStreakFor(10L))
        assertEquals(0, store.failureStreakFor(11L))
        assertEquals(0, store.failureStreakFor(12L))
        assertEquals(0, store.failureStreakFor(13L))
        assertEquals(3, store.failureStreakFor(20L))
        assertEquals(3, store.failureStreakFor(21L))
        assertEquals(setOf(20L, 21L), store.deadMangaIds.value.toSet())
    }
}
