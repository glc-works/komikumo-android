package mihon.feature.library

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.source.model.SourceNotInstalledException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class UpdateFailureCategory {
    HTTP_429,
    TIMEOUT,
    CHALLENGE_REQUIRED,
    SOURCE_NOT_INSTALLED,
    NO_CHAPTERS,
    CIRCUIT_OPEN,
    OTHER,
}

@Serializable
data class SourceUpdateDiagnostics(
    val sourceId: Long,
    val sourceName: String,
    val updatedCount: Int = 0,
    val unchangedCount: Int = 0,
    val failedByCategory: Map<UpdateFailureCategory, Int> = emptyMap(),
    val circuitTripped: Boolean = false,
    val failedMangaIds: List<Long> = emptyList(),
) {
    val totalFailures: Int
        get() = failedByCategory.values.sum()
}

@Serializable
data class LibraryUpdateRunSummary(
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val totalAttempted: Int,
    val totalUpdated: Int,
    val totalUnchanged: Int,
    val totalFailed: Int,
    val sources: List<SourceUpdateDiagnostics>,
    val failedMangaIds: List<Long>,
    val succeededMangaIds: List<Long> = emptyList(),
    val streakFailedMangaIds: List<Long> = failedMangaIds,
) {
    fun formatConciseSummary(): String {
        val parts = mutableListOf<String>()
        if (totalUpdated > 0) parts += "$totalUpdated updated"
        if (totalUnchanged > 0) parts += "$totalUnchanged unchanged"
        if (totalFailed > 0) {
            val catCounts = linkedMapOf<UpdateFailureCategory, Int>()
            sources.forEach { src ->
                src.failedByCategory.forEach { (cat, count) ->
                    catCounts[cat] = (catCounts[cat] ?: 0) + count
                }
            }
            val breakdown = catCounts.entries
                .sortedByDescending { it.value }
                .joinToString(", ") { (cat, count) -> "${cat.label()}: $count" }
            parts += "$totalFailed failed ($breakdown)"
        }
        return parts.joinToString(" · ").ifEmpty { "No titles processed" }
    }

    private fun UpdateFailureCategory.label(): String = when (this) {
        UpdateFailureCategory.HTTP_429 -> "HTTP 429"
        UpdateFailureCategory.TIMEOUT -> "Timeout"
        UpdateFailureCategory.CHALLENGE_REQUIRED -> "WebView check"
        UpdateFailureCategory.SOURCE_NOT_INSTALLED -> "Missing source"
        UpdateFailureCategory.NO_CHAPTERS -> "No chapters"
        UpdateFailureCategory.CIRCUIT_OPEN -> "Source paused"
        UpdateFailureCategory.OTHER -> "Error"
    }
}

object UpdateErrorClassifier {

    private val CHALLENGE_KEYWORDS = listOf(
        "cloudflare",
        "captcha",
        "turnstile",
        "ddos-guard",
        "challenge",
        "just a moment",
        "attention required",
        "human verification",
        "403",
        "http error 403",
        "login required",
        "unauthorized",
        "401",
    )

    private val RATE_LIMIT_KEYWORDS = listOf(
        "429",
        "too many requests",
        "rate limit",
        "ratelimit",
    )

    fun classify(error: Throwable): UpdateFailureCategory {
        if (error is SourceNotInstalledException) return UpdateFailureCategory.SOURCE_NOT_INSTALLED
        if (error is NoChaptersException) return UpdateFailureCategory.NO_CHAPTERS
        if (error is SocketTimeoutException ||
            error is InterruptedIOException ||
            error is ConnectException ||
            error is UnknownHostException
        ) {
            return UpdateFailureCategory.TIMEOUT
        }

        val haystack = buildString {
            var cur: Throwable? = error
            var depth = 0
            while (cur != null && depth < 4) {
                append(cur.javaClass.simpleName)
                append(' ')
                append(cur.message.orEmpty())
                append(' ')
                cur = cur.cause
                depth++
            }
        }.lowercase()

        return when {
            RATE_LIMIT_KEYWORDS.any { it in haystack } -> UpdateFailureCategory.HTTP_429
            CHALLENGE_KEYWORDS.any { it in haystack } -> UpdateFailureCategory.CHALLENGE_REQUIRED
            "timeout" in haystack || "timed out" in haystack -> UpdateFailureCategory.TIMEOUT
            else -> UpdateFailureCategory.OTHER
        }
    }

    fun isCircuitBreakerTrigger(category: UpdateFailureCategory): Boolean = when (category) {
        UpdateFailureCategory.HTTP_429,
        UpdateFailureCategory.TIMEOUT,
        UpdateFailureCategory.CHALLENGE_REQUIRED,
        UpdateFailureCategory.SOURCE_NOT_INSTALLED,
        -> true
        UpdateFailureCategory.NO_CHAPTERS,
        UpdateFailureCategory.CIRCUIT_OPEN,
        UpdateFailureCategory.OTHER,
        -> false
    }

    /**
     * Only persistent source/content errors should increment the cross-run dead-source streak.
     * Transient network/rate-limit/Cloudflare errors and collateral circuit-breaker skips must not
     * permanently flag healthy or completed manga for migration.
     */
    fun isDeadSourceStreakFailure(category: UpdateFailureCategory): Boolean = when (category) {
        UpdateFailureCategory.SOURCE_NOT_INSTALLED,
        UpdateFailureCategory.NO_CHAPTERS,
        UpdateFailureCategory.OTHER,
        -> true
        UpdateFailureCategory.HTTP_429,
        UpdateFailureCategory.TIMEOUT,
        UpdateFailureCategory.CHALLENGE_REQUIRED,
        UpdateFailureCategory.CIRCUIT_OPEN,
        -> false
    }
}

/**
 * Per-source consecutive-failure circuit breaker used within a library update batch so a dead,
 * rate-limiting (HTTP 429), or challenge-blocked source stops wasting update slots without blocking
 * healthy sources.
 */
class SourceCircuitBreaker(
    private val consecutiveFailureThreshold: Int = DEFAULT_THRESHOLD,
) {
    private val consecutiveFailures = ConcurrentHashMap<Long, Int>()
    private val openSources = ConcurrentHashMap.newKeySet<Long>()

    fun isOpen(sourceId: Long): Boolean = sourceId in openSources

    fun recordSuccess(sourceId: Long) {
        consecutiveFailures.remove(sourceId)
    }

    /**
     * Records a failure for [sourceId]. Returns `true` if this failure tripped the circuit open.
     */
    fun recordFailure(sourceId: Long, category: UpdateFailureCategory): Boolean {
        if (!UpdateErrorClassifier.isCircuitBreakerTrigger(category)) {
            return false
        }
        val count = consecutiveFailures.merge(sourceId, 1, Int::plus) ?: 1
        if (count >= consecutiveFailureThreshold) {
            openSources.add(sourceId)
            return true
        }
        return false
    }

    fun openSourceIds(): Set<Long> = openSources.toSet()

    companion object {
        const val DEFAULT_THRESHOLD = 3
    }
}

/**
 * Thread-safe collector for a single library update run.
 */
class LibraryUpdateRunRecorder(
    private val startedAtMs: Long = System.currentTimeMillis(),
) {
    private data class MutableSourceStats(
        val sourceId: Long,
        var sourceName: String,
        var updatedCount: Int = 0,
        var unchangedCount: Int = 0,
        val failedByCategory: MutableMap<UpdateFailureCategory, Int> = linkedMapOf(),
        var circuitTripped: Boolean = false,
        val failedMangaIds: LinkedHashSet<Long> = linkedSetOf(),
    )

    private val lock = Any()
    private val bySource = linkedMapOf<Long, MutableSourceStats>()
    private val succeededMangaIds = linkedSetOf<Long>()
    private val streakFailedMangaIds = linkedSetOf<Long>()

    fun recordSuccess(
        sourceId: Long,
        sourceName: String,
        hasNewChapters: Boolean,
        mangaId: Long? = null,
    ) {
        synchronized(lock) {
            val stats = bySource.getOrPut(sourceId) { MutableSourceStats(sourceId, sourceName) }
            if (hasNewChapters) stats.updatedCount++ else stats.unchangedCount++
            if (mangaId != null) succeededMangaIds += mangaId
        }
    }

    fun recordFailure(
        sourceId: Long,
        sourceName: String,
        mangaId: Long,
        category: UpdateFailureCategory,
        circuitTripped: Boolean = false,
    ) {
        synchronized(lock) {
            val stats = bySource.getOrPut(sourceId) { MutableSourceStats(sourceId, sourceName) }
            stats.failedByCategory[category] = (stats.failedByCategory[category] ?: 0) + 1
            if (circuitTripped) stats.circuitTripped = true
            stats.failedMangaIds += mangaId
            if (UpdateErrorClassifier.isDeadSourceStreakFailure(category)) {
                streakFailedMangaIds += mangaId
            }
        }
    }

    fun buildSummary(finishedAtMs: Long = System.currentTimeMillis()): LibraryUpdateRunSummary {
        synchronized(lock) {
            val sourceSummaries = bySource.values.map {
                SourceUpdateDiagnostics(
                    sourceId = it.sourceId,
                    sourceName = it.sourceName,
                    updatedCount = it.updatedCount,
                    unchangedCount = it.unchangedCount,
                    failedByCategory = it.failedByCategory.toMap(),
                    circuitTripped = it.circuitTripped,
                    failedMangaIds = it.failedMangaIds.toList(),
                )
            }.sortedWith(compareByDescending<SourceUpdateDiagnostics> { it.totalFailures }.thenBy { it.sourceName })

            val allFailedIds = sourceSummaries.flatMap { it.failedMangaIds }.distinct()
            val updated = sourceSummaries.sumOf { it.updatedCount }
            val unchanged = sourceSummaries.sumOf { it.unchangedCount }
            val failed = sourceSummaries.sumOf { it.totalFailures }

            return LibraryUpdateRunSummary(
                startedAtMs = startedAtMs,
                finishedAtMs = finishedAtMs,
                totalAttempted = updated + unchanged + failed,
                totalUpdated = updated,
                totalUnchanged = unchanged,
                totalFailed = failed,
                sources = sourceSummaries,
                failedMangaIds = allFailedIds,
                succeededMangaIds = succeededMangaIds.toList(),
                streakFailedMangaIds = streakFailedMangaIds.toList(),
            )
        }
    }
}

fun computeNextWorkFailureStreaks(
    previousStreaks: Map<Long, Int>,
    succeededMangaIds: Collection<Long>,
    failedMangaIds: Collection<Long>,
): Map<Long, Int> {
    val next = previousStreaks.toMutableMap()
    succeededMangaIds.forEach { next.remove(it) }
    failedMangaIds.forEach { mangaId ->
        next[mangaId] = (next[mangaId] ?: 0) + 1
    }
    return next
}

@Inject
@SingleIn(AppScope::class)
class LibraryUpdateDiagnosticsStore(
    private val preferenceStore: PreferenceStore,
) {
    // Parameterless constructor kept for pure JVM unit tests without a PreferenceStore.
    constructor() : this(tachiyomi.core.common.preference.InMemoryPreferenceStore())

    private val streakLock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private val streakSerializer = MapSerializer(Long.serializer(), Int.serializer())
    private val streaksPref = preferenceStore.getString(PREF_WORK_FAILURE_STREAKS, "")

    private val _lastSummary = MutableStateFlow<LibraryUpdateRunSummary?>(null)
    val lastSummary: StateFlow<LibraryUpdateRunSummary?> = _lastSummary.asStateFlow()

    private val workFailureStreaks = LinkedHashMap<Long, Int>().apply {
        putAll(loadPersistedStreaks())
    }

    private val _deadMangaIds = MutableStateFlow(computeDeadMangaIds(workFailureStreaks))
    val deadMangaIds: StateFlow<List<Long>> = _deadMangaIds.asStateFlow()

    private val pendingRetryBatches = ConcurrentHashMap<String, List<Long>>()

    fun publish(summary: LibraryUpdateRunSummary) {
        _lastSummary.value = summary
        if (summary.succeededMangaIds.isNotEmpty() || summary.streakFailedMangaIds.isNotEmpty()) {
            synchronized(streakLock) {
                val updated = computeNextWorkFailureStreaks(
                    previousStreaks = workFailureStreaks,
                    succeededMangaIds = summary.succeededMangaIds,
                    failedMangaIds = summary.streakFailedMangaIds,
                )
                workFailureStreaks.clear()
                workFailureStreaks.putAll(updated)
                persistStreaksLocked()
                _deadMangaIds.value = computeDeadMangaIds(workFailureStreaks)
            }
        }
    }

    fun failureStreakFor(mangaId: Long): Int = synchronized(streakLock) {
        workFailureStreaks[mangaId] ?: 0
    }

    fun dismissDeadSourceAlerts() {
        synchronized(streakLock) {
            workFailureStreaks.entries.removeAll { it.value >= DEAD_SOURCE_STREAK_THRESHOLD }
            persistStreaksLocked()
            _deadMangaIds.value = emptyList()
        }
    }

    fun retryableMangaIds(): List<Long> = _lastSummary.value?.failedMangaIds.orEmpty()

    /**
     * Stages an arbitrarily large retry manga ID set outside WorkManager's 10 KiB `Data` limit
     * and returns a short batch token for `LibraryUpdateWorker`.
     */
    fun stageRetryBatch(mangaIds: List<Long>): String {
        val batchId = java.util.UUID.randomUUID().toString()
        pendingRetryBatches[batchId] = mangaIds.distinct()
        return batchId
    }

    fun consumeRetryBatch(batchId: String): Set<Long> {
        return pendingRetryBatches.remove(batchId)?.toSet().orEmpty()
    }

    fun clear() {
        _lastSummary.value = null
        pendingRetryBatches.clear()
    }

    private fun loadPersistedStreaks(): Map<Long, Int> {
        val raw = streaksPref?.get().orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString(streakSerializer, raw)
                .filterValues { it > 0 }
        }.getOrDefault(emptyMap())
    }

    private fun persistStreaksLocked() {
        val pref = streaksPref ?: return
        val encoded = if (workFailureStreaks.isEmpty()) {
            ""
        } else {
            runCatching { json.encodeToString(streakSerializer, workFailureStreaks) }.getOrDefault("")
        }
        pref.set(encoded)
    }

    private fun computeDeadMangaIds(streaks: Map<Long, Int>): List<Long> {
        return streaks.entries
            .filter { it.value >= DEAD_SOURCE_STREAK_THRESHOLD }
            .sortedByDescending { it.value }
            .map { it.key }
    }

    companion object {
        const val DEAD_SOURCE_STREAK_THRESHOLD = 3
        private const val PREF_WORK_FAILURE_STREAKS = "work_update_failure_streaks_json"
    }
}
