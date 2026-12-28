package mihon.feature.migration.background

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import mihon.feature.library.UpdateErrorClassifier
import mihon.feature.library.UpdateFailureCategory
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Keeps one run of the migration from asking a site too much. A site is only asked a few things at the same time. A
 * source that answers 429 rests, longer each time, and one that keeps refusing or doesn't answer is left alone until
 * the next run.
 *
 * @param isOnline a failure while this is false says nothing about the source, and ends the run with an
 * [OfflineException].
 */
class MigrationSourceGate(
    private val isOnline: () -> Boolean = { true },
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val sources = ConcurrentHashMap<Long, SourceState>()
    private val sites = ConcurrentHashMap<Any, Semaphore>()

    /**
     * Runs [request] once the source isn't resting, and again after a rest if it was rate limited.
     *
     * @param site what several sources have in common when they ask the same server.
     * @param canWait false to give up instead of waiting for a rest to end.
     */
    suspend fun <T : Any> query(
        sourceId: Long,
        site: Any = sourceId,
        canWait: Boolean = true,
        request: suspend () -> T,
    ): Answer<T> {
        val source = sources.getOrPut(sourceId) { SourceState() }
        val slots = sites.getOrPut(site) { Semaphore(REQUESTS_PER_SITE) }
        var attempts = 0
        while (attempts < MAX_ATTEMPTS) {
            if (!canWait && source.remainingRest().isPositive()) return Answer.Failed
            source.awaitRest()
            if (source.isSkipped) return Answer.Failed
            val answer: Answer<T>? = slots.withPermit {
                when {
                    source.isSkipped -> Answer.Failed
                    // Another request may have sent the source to rest while this one waited for its turn
                    source.remainingRest().isPositive() -> null
                    else -> {
                        attempts++
                        source.ask(sourceId, canWait, request)
                    }
                }
            }
            if (answer != null) return answer
        }
        return Answer.Failed
    }

    /**
     * @return null if the source has to rest first and [request] can wait for that.
     */
    private suspend fun <T : Any> SourceState.ask(
        sourceId: Long,
        canWait: Boolean,
        request: suspend () -> T,
    ): Answer<T>? {
        val startedAt = timeSource.markNow()
        return try {
            val result = request()
            onSuccess(startedAt)
            Answer.Success(result)
        } catch (e: Throwable) {
            // Still active, so a cancellation came from the source itself. An extension that doesn't fit this app
            // version throws an Error.
            currentCoroutineContext().ensureActive()
            if (!isOnline()) throw OfflineException(e)
            logcat(LogPriority.WARN, e) { "Migration request to source $sourceId failed" }
            val category = if (e is TimeoutCancellationException) {
                UpdateFailureCategory.TIMEOUT
            } else {
                UpdateErrorClassifier.classify(e)
            }
            onFailure(category, startedAt)
            if (category == UpdateFailureCategory.HTTP_429 && canWait) null else Answer.Failed
        }
    }

    private inner class SourceState {
        private var restStartedAt: TimeMark? = null
        private var restUntil: TimeMark? = null
        private var rests = 0
        private var blocks = 0
        private var timeouts = 0

        @get:Synchronized
        var isSkipped = false
            private set

        @Synchronized
        fun remainingRest(): Duration = restUntil?.elapsedNow()?.unaryMinus() ?: Duration.ZERO

        suspend fun awaitRest() {
            while (true) {
                val remaining = remainingRest()
                if (!remaining.isPositive()) return
                delay(remaining)
            }
        }

        @Synchronized
        fun onSuccess(startedAt: TimeMark) {
            blocks = 0
            timeouts = 0
            if (startedAfterRest(startedAt)) rests = 0
        }

        @Synchronized
        fun onFailure(category: UpdateFailureCategory, startedAt: TimeMark) {
            when (category) {
                // Requests that were already on their way when the rest began are answered 429 too
                UpdateFailureCategory.HTTP_429 -> if (startedAfterRest(startedAt)) {
                    val rest = RESTS.getOrNull(rests++)
                    if (rest != null) {
                        restStartedAt = timeSource.markNow()
                        restUntil = timeSource.markNow() + rest
                    } else {
                        isSkipped = true
                    }
                }
                UpdateFailureCategory.CHALLENGE_REQUIRED -> if (++blocks >= MAX_BLOCKS) isSkipped = true
                UpdateFailureCategory.TIMEOUT -> if (++timeouts >= MAX_TIMEOUTS) isSkipped = true
                else -> Unit
            }
        }

        private fun startedAfterRest(startedAt: TimeMark): Boolean {
            val restStartedAt = restStartedAt ?: return true
            return startedAt.elapsedNow() < restStartedAt.elapsedNow()
        }
    }

    sealed interface Answer<out T : Any> {
        data class Success<T : Any>(val value: T) : Answer<T>
        data object Failed : Answer<Nothing>
    }

    class OfflineException(cause: Throwable) : Exception(cause)

    companion object {
        private val RESTS = listOf(1.minutes, 5.minutes)
        private const val REQUESTS_PER_SITE = 3
        private const val MAX_ATTEMPTS = 3
        private const val MAX_BLOCKS = 3
        private const val MAX_TIMEOUTS = 6
    }
}
