package mihon.feature.migration.background

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlinx.coroutines.yield
import mihon.feature.migration.background.MigrationSourceGate.Answer
import mihon.feature.migration.background.MigrationSourceGate.OfflineException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationSourceGateTest {

    private var requests = 0
    private var isOnline = true

    @Test
    fun `rests after a 429 and then asks again`() = runTest {
        val answer = gate().query(SOURCE) {
            requests++
            if (requests < 3) throw HttpException(429)
            "found"
        }

        assertEquals(Answer.Success("found"), answer)
        assertEquals(3, requests)
        assertEquals(6.minutes.inWholeMilliseconds, currentTime)
    }

    @Test
    fun `leaves a source alone that answers 429 after each rest`() = runTest {
        val gate = gate()

        assertEquals(Answer.Failed, gate.fail(SOURCE, HttpException(429)))
        assertEquals(3, requests)
        assertEquals(Answer.Failed, gate.fail(SOURCE, HttpException(429)))
        assertEquals(3, requests)
    }

    @Test
    fun `doesn't wait for a rest to end when the request can be skipped`() = runTest {
        val gate = gate()
        val request: suspend () -> String = {
            requests++
            throw HttpException(429)
        }

        repeat(2) { assertEquals(Answer.Failed, gate.query(SOURCE, canWait = false, request)) }

        assertEquals(1, requests)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `requests made at the same time count as one 429`() = runTest {
        val gate = gate()

        val answers = List(3) {
            async {
                var attempts = 0
                gate.query(SOURCE) {
                    yield()
                    if (++attempts == 1) throw HttpException(429)
                    "found"
                }
            }
        }.awaitAll()

        assertEquals(List(3) { Answer.Success("found") }, answers)
        assertEquals(1.minutes.inWholeMilliseconds, currentTime)
    }

    @Test
    fun `leaves a blocking source alone but not the others`() = runTest {
        val gate = gate()

        repeat(5) { gate.fail(SOURCE, HttpException(403)) }

        assertEquals(3, requests)
        assertEquals(Answer.Success("found"), gate.query(OTHER_SOURCE) { "found" })
    }

    @Test
    fun `leaves a source alone that keeps timing out`() = runTest {
        val gate = gate()

        repeat(10) { gate.fail(SOURCE, SocketTimeoutException()) }

        assertEquals(6, requests)
    }

    @Test
    fun `an answer in between clears earlier failures`() = runTest {
        val gate = gate()

        repeat(4) {
            repeat(2) { gate.fail(SOURCE, HttpException(403)) }
            gate.query(SOURCE) { "found" }
        }

        assertEquals(8, requests)
    }

    @Test
    fun `a request the source cancelled itself is a failed one`() = runTest {
        assertEquals(Answer.Failed, gate().fail(SOURCE, CancellationException("closed")))
        assertEquals(1, requests)
    }

    @Test
    fun `an extension that doesn't fit the app counts as a failed request`() = runTest {
        assertEquals(Answer.Failed, gate().fail(SOURCE, NoSuchMethodError("getSearchManga")))
    }

    @Test
    fun `doesn't blame the source while the network is gone`() = runTest {
        val gate = gate()
        isOnline = false
        repeat(10) {
            assertThrows<OfflineException> { gate.fail(SOURCE, UnknownHostException()) }
        }

        isOnline = true

        assertEquals(Answer.Success("found"), gate.query(SOURCE) { "found" })
    }

    private fun TestScope.gate() = MigrationSourceGate(isOnline = { isOnline }, timeSource = testTimeSource)

    private suspend fun MigrationSourceGate.fail(sourceId: Long, error: Throwable): Answer<String> {
        return query(sourceId) {
            requests++
            throw error
        }
    }

    companion object {
        private const val SOURCE = 1L
        private const val OTHER_SOURCE = 2L
    }
}
