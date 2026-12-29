package mihon.feature.tracking

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.DelayedTrackingUpdateWorker
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.feature.library.NsfwClassifier
import mihon.feature.profile.ProfileManager
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.repository.TrackRepository
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class TrackerHealthSnapshot(
    val trackerId: Long,
    val trackerName: String,
    val isLoggedIn: Boolean,
    val linkedMangaCount: Int = 0,
    val pendingOutboxCount: Int = 0,
    val lastSyncedAtMs: Long? = null,
    val authExpired: Boolean = false,
    val isSyncing: Boolean = false,
    val lastSummary: TrackerSyncSummary? = null,
)

data class TrackerSyncSummary(
    val pushed: Int = 0,
    val pulledChapters: Int = 0,
    val alignedSiblingTrackers: Int = 0,
    val failed: Int = 0,
    val authExpired: Boolean = false,
)

data class AutoTrackScoredHit(
    val trackSearch: TrackSearch,
    val confidence: Double,
)

data class AutoTrackCandidate(
    val manga: Manga,
    val bestMatch: TrackSearch,
    val confidence: Double,
    val preSelected: Boolean,
    val alternatives: List<AutoTrackScoredHit> = emptyList(),
)

/**
 * Pure JVM helpers for 2-way tracker reconciliation, cross-tracker alignment, auth-error
 * detection, and normalized title + trigram scoring for Bulk Auto-Track.
 */
object TrackerSyncLogic {

    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}\\s]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    /**
     * Computes the highest authoritative chapter across local read state and all connected
     * trackers so local progress and sibling trackers converge cleanly without regressing.
     */
    fun computeTargetChapter(localMaxRead: Double, remoteChapters: Collection<Double>): Double {
        var target = if (localMaxRead > 0.0) localMaxRead else 0.0
        for (ch in remoteChapters) {
            if (ch > target) target = ch
        }
        return target
    }

    fun normalizeTitle(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun trigramSimilarity(a: String, b: String): Double {
        val na = normalizeTitle(a)
        val nb = normalizeTitle(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val ta = trigrams(na)
        val tb = trigrams(nb)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val intersection = ta.count { it in tb }
        return (2.0 * intersection) / (ta.size + tb.size)
    }

    fun scoreAutoTrackCandidate(mangaTitle: String, candidateTitle: String): Double {
        val na = normalizeTitle(mangaTitle)
        val nb = normalizeTitle(candidateTitle)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        if (na == nb) return 1.0
        val trigram = trigramSimilarity(na, nb)
        val prefixBonus = if (na.length >= 4 && (nb.startsWith(na) || na.startsWith(nb))) 0.08 else 0.0
        return (trigram + prefixBonus).coerceAtMost(0.99)
    }

    fun isAuthFailure(error: Throwable): Boolean {
        val msg = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        return "401" in msg ||
            "unauthorized" in msg ||
            "invalid_token" in msg ||
            ("expired" in msg && "token" in msg)
    }

    private val BR_TAG_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
    private val EXCESS_NEWLINES_REGEX = Regex("""\n{3,}""")

    fun cleanSummary(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(BR_TAG_REGEX, "\n")
            .replace(HTML_TAG_REGEX, "")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace(EXCESS_NEWLINES_REGEX, "\n\n")
            .trim()
    }

    private fun trigrams(input: String): Set<String> {
        val padded = "  $input "
        if (padded.length < 3) return setOf(padded)
        val set = HashSet<String>(padded.length)
        for (i in 0..padded.length - 3) {
            set.add(padded.substring(i, i + 3))
        }
        return set
    }
}

/**
 * Coordinates post-login 2-way tracker reconciliation, cross-tracker alignment, per-tracker
 * health diagnostics, and guided Bulk Auto-Track for the active profile.
 *
 * Security & privacy invariants:
 * - Private Vault (`isNsfwVault`) and hidden-profile manga are strictly excluded from automatic
 *   tracker sync and Bulk Auto-Track so private/NSFW titles never leak to external trackers.
 */
@Inject
@SingleIn(AppScope::class)
class TrackerAutoSyncService(
    private val context: Context,
    private val trackerManager: TrackerManager,
    private val trackRepository: TrackRepository,
    private val mangaRepository: MangaRepository,
    private val getLibraryManga: GetLibraryManga,
    private val chapterRepository: ChapterRepository,
    private val profileManager: ProfileManager,
    private val trackerSyncOutbox: TrackerSyncOutbox,
    private val addTracks: AddTracks,
    @AppCoroutineScope private val scope: CoroutineScope,
) {

    private val _healthByTracker = MutableStateFlow<Map<Long, TrackerHealthSnapshot>>(emptyMap())
    val healthByTracker: StateFlow<Map<Long, TrackerHealthSnapshot>> = _healthByTracker.asStateFlow()

    private val _isGlobalSyncing = MutableStateFlow(false)
    val isGlobalSyncing: StateFlow<Boolean> = _isGlobalSyncing.asStateFlow()

    /**
     * Triggers an immediate background 2-way sync right after a user finishes logging into
     * [tracker] (OAuth callback or username/password dialog).
     */
    fun onTrackerLoggedIn(tracker: Tracker) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                syncTrackerNow(trackerId = tracker.id, alignCrossTrackers = true)
            }.onFailure { e ->
                logcat(LogPriority.WARN, e) { "Post-login auto-sync failed for ${tracker.name}" }
            }
        }
    }

    suspend fun refreshHealthSnapshots(): Map<Long, TrackerHealthSnapshot> = withContext(Dispatchers.IO) {
        val profileState = profileManager.state.value
        val activeProfileId = profileState.activeProfile.profileId
        val allTracks = trackRepository.getTracks()
        val pendingByTracker = trackerSyncOutbox.getPendingForProfile(activeProfileId)
            .groupingBy { it.trackerId }
            .eachCount()

        val visibleMangaIds = collectVisibleMangaIds()
        val linkedByTracker = allTracks
            .filter { it.mangaId in visibleMangaIds }
            .groupingBy { it.trackerId }
            .eachCount()

        val previous = _healthByTracker.value
        val next = trackerManager.trackers
            .filterNot { it is EnhancedTracker }
            .associate { tracker ->
                val prev = previous[tracker.id]
                tracker.id to TrackerHealthSnapshot(
                    trackerId = tracker.id,
                    trackerName = tracker.name,
                    isLoggedIn = tracker.isLoggedIn,
                    linkedMangaCount = linkedByTracker[tracker.id] ?: 0,
                    pendingOutboxCount = pendingByTracker[tracker.id] ?: 0,
                    lastSyncedAtMs = prev?.lastSyncedAtMs,
                    authExpired = if (tracker.isLoggedIn) prev?.authExpired == true else false,
                    isSyncing = prev?.isSyncing == true,
                    lastSummary = prev?.lastSummary,
                )
            }
        _healthByTracker.value = next
        next
    }

    suspend fun syncAllLoggedInTrackers(alignCrossTrackers: Boolean = true): TrackerSyncSummary =
        withContext(Dispatchers.IO) {
            if (_isGlobalSyncing.value) return@withContext TrackerSyncSummary()
            _isGlobalSyncing.value = true
            try {
                var pushed = 0
                var pulled = 0
                var aligned = 0
                var failed = 0
                var authExpired = false

                val loggedIn = trackerManager.loggedInTrackers().filterNot { it is EnhancedTracker }
                for (tracker in loggedIn) {
                    val res = syncTrackerNow(tracker.id, alignCrossTrackers = alignCrossTrackers)
                    pushed += res.pushed
                    pulled += res.pulledChapters
                    aligned += res.alignedSiblingTrackers
                    failed += res.failed
                    authExpired = authExpired || res.authExpired
                }
                refreshHealthSnapshots()
                TrackerSyncSummary(
                    pushed = pushed,
                    pulledChapters = pulled,
                    alignedSiblingTrackers = aligned,
                    failed = failed,
                    authExpired = authExpired,
                )
            } finally {
                _isGlobalSyncing.value = false
            }
        }

    /**
     * Performs 2-way reconciliation for all active-profile manga linked to [trackerId]:
     * 1. Refreshes remote tracker chapter progress (detecting HTTP 401 expiry).
     * 2. Computes target chapter = max(localMaxRead, all connected logged-in trackers).
     * 3. Pulls ahead remote chapters to local unread chapters & pushes ahead local progress
     *    to [trackerId] (and optionally aligns lagging sibling trackers when [alignCrossTrackers]).
     * 4. Flushes or schedules any remaining pending entries in [TrackerSyncOutbox].
     */
    suspend fun syncTrackerNow(
        trackerId: Long,
        alignCrossTrackers: Boolean = true,
    ): TrackerSyncSummary = withContext(Dispatchers.IO) {
        val tracker = trackerManager.get(trackerId) ?: return@withContext TrackerSyncSummary()
        if (!tracker.isLoggedIn) return@withContext TrackerSyncSummary()

        val profileState = profileManager.state.value
        val activeProfile = profileState.activeProfile
        if (activeProfile.isNsfwVault || activeProfile.isHidden) {
            return@withContext TrackerSyncSummary()
        }

        updateTrackerHealth(trackerId, tracker.name) {
            it.copy(isSyncing = true, authExpired = false)
        }

        var pushed = 0
        var pulledChapters = 0
        var alignedSiblings = 0
        var failed = 0
        var authExpired = false

        try {
            val visibleMangaIds = collectVisibleMangaIds()
            val allTracks = trackRepository.getTracks().filter { it.mangaId in visibleMangaIds }
            val tracksByManga = allTracks.groupBy { it.mangaId }
            val targetTracks = allTracks.filter { it.trackerId == trackerId }

            for (domainTrack in targetTracks) {
                val mangaId = domainTrack.mangaId
                // 1. Refresh remote state for the target tracker
                val refreshedTrack = try {
                    val refreshedDb = tracker.refresh(domainTrack.toDbTrack())
                    val refreshedDomain = refreshedDb.toDomainTrack(idRequired = false)?.copy(id = domainTrack.id)
                    if (refreshedDomain != null) {
                        trackRepository.upsert(refreshedDomain)
                        refreshedDomain
                    } else {
                        domainTrack
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (TrackerSyncLogic.isAuthFailure(e)) {
                        authExpired = true
                        failed++
                        break
                    }
                    failed++
                    domainTrack
                }

                // 2. Compute authoritative max chapter across local + all logged-in trackers
                val chapters = chapterRepository.getChapterByMangaId(mangaId)
                val localMaxRead = chapters
                    .asSequence()
                    .filter { it.read && it.chapterNumber >= 0.0 }
                    .maxOfOrNull { it.chapterNumber }
                    ?: 0.0

                val siblingTracks = tracksByManga[mangaId].orEmpty().map { t ->
                    if (t.id == refreshedTrack.id) refreshedTrack else t
                }
                val loggedInRemoteChapters = siblingTracks.mapNotNull { t ->
                    val svc = trackerManager.get(t.trackerId) ?: return@mapNotNull null
                    if (svc.isLoggedIn) t.lastChapterRead else null
                }
                val targetChapter = TrackerSyncLogic.computeTargetChapter(localMaxRead, loggedInRemoteChapters)

                // 3a. Pull ahead remote progress into local unread chapters
                if (targetChapter > localMaxRead) {
                    val toMarkRead = chapters.filter {
                        !it.read && it.chapterNumber >= 0.0 && it.chapterNumber <= targetChapter
                    }
                    if (toMarkRead.isNotEmpty()) {
                        chapterRepository.updateAll(
                            toMarkRead.map { ChapterUpdate(it.id) { read = true } },
                        )
                        pulledChapters += toMarkRead.size
                    }
                }

                // 3b. Push ahead targetChapter to primary tracker
                if (targetChapter > refreshedTrack.lastChapterRead) {
                    val ok = pushChapterToTracker(
                        tracker = tracker,
                        track = refreshedTrack,
                        targetChapter = targetChapter,
                        activeProfileId = activeProfile.profileId,
                    )
                    if (ok == PushOutcome.SUCCESS) {
                        pushed++
                    } else if (ok == PushOutcome.AUTH_EXPIRED) {
                        authExpired = true
                        failed++
                        break
                    } else {
                        failed++
                    }
                } else {
                    trackerSyncOutbox.removeIfCovered(
                        profileId = activeProfile.profileId,
                        mangaId = mangaId,
                        trackerId = trackerId,
                        coveredChapterNumber = refreshedTrack.lastChapterRead,
                    )
                }

                // 3c. Cross-tracker alignment: bring lagging sibling logged-in trackers up to targetChapter
                if (alignCrossTrackers && targetChapter > 0.0) {
                    for (sibling in siblingTracks) {
                        if (sibling.trackerId == trackerId) continue
                        val siblingTracker = trackerManager.get(sibling.trackerId) ?: continue
                        if (!siblingTracker.isLoggedIn || siblingTracker is EnhancedTracker) continue
                        if (targetChapter <= sibling.lastChapterRead) continue
                        val ok = pushChapterToTracker(
                            tracker = siblingTracker,
                            track = sibling,
                            targetChapter = targetChapter,
                            activeProfileId = activeProfile.profileId,
                        )
                        if (ok == PushOutcome.SUCCESS) {
                            alignedSiblings++
                        } else if (ok == PushOutcome.FAILED) {
                            failed++
                        }
                    }
                }

                delay(150L)
            }

            if (trackerSyncOutbox.pendingCountForProfile(activeProfile.profileId) > 0) {
                DelayedTrackingUpdateWorker.setupTask(context)
            }

            val summary = TrackerSyncSummary(
                pushed = pushed,
                pulledChapters = pulledChapters,
                alignedSiblingTrackers = alignedSiblings,
                failed = failed,
                authExpired = authExpired,
            )
            updateTrackerHealth(trackerId, tracker.name) {
                it.copy(
                    isSyncing = false,
                    authExpired = authExpired,
                    lastSyncedAtMs = System.currentTimeMillis(),
                    lastSummary = summary,
                )
            }
            refreshHealthSnapshots()
            summary
        } finally {
            updateTrackerHealth(trackerId, tracker.name) {
                if (it.isSyncing) it.copy(isSyncing = false) else it
            }
        }
    }

    /**
     * Returns the count of untracked SFW library manga in the active profile for [trackerId]
     * using a single SQL query (no N+1 lookups).
     */
    suspend fun countUntrackedCandidates(trackerId: Long): Int = withContext(Dispatchers.IO) {
        val active = profileManager.state.value.activeProfile
        if (active.isNsfwVault || active.isHidden) return@withContext 0
        collectUntrackedSfwManga(trackerId).size
    }

    /**
     * Scans untracked SFW library manga in the active profile using bounded concurrency and strict
     * per-title timeouts, streaming matches live via [onMatchFound] and stopping cleanly on
     * cancellation, auth expiry, or sustained rate-limiting.
     */
    suspend fun scanUntrackedLibrary(
        tracker: Tracker,
        maxItems: Int = 60,
        onProgress: (scanned: Int, total: Int) -> Unit = { _, _ -> },
        onMatchFound: (AutoTrackCandidate) -> Unit = {},
        onRateLimited: () -> Unit = {},
    ): List<AutoTrackCandidate> = withContext(Dispatchers.IO) {
        val active = profileManager.state.value.activeProfile
        if (!tracker.isLoggedIn || active.isNsfwVault || active.isHidden) {
            return@withContext emptyList()
        }

        val candidatesToScan = collectUntrackedSfwManga(tracker.id).take(maxItems)
        val total = candidatesToScan.size
        if (total == 0) return@withContext emptyList()

        val results = Collections.synchronizedList(mutableListOf<AutoTrackCandidate>())
        val semaphore = Semaphore(SCAN_CONCURRENCY)
        val scanned = AtomicInteger(0)
        val consecutiveFailures = AtomicInteger(0)
        val abortFlag = AtomicBoolean(false)
        val rateLimitedNotified = AtomicBoolean(false)

        coroutineScope {
            candidatesToScan.map { manga ->
                async {
                    if (abortFlag.get()) return@async
                    semaphore.withPermit {
                        if (abortFlag.get()) return@withPermit
                        val searchHits = try {
                            withTimeout(SCAN_ITEM_TIMEOUT_MS) {
                                tracker.search(manga.title)
                            }.also {
                                consecutiveFailures.set(0)
                            }
                        } catch (e: TimeoutCancellationException) {
                            if (consecutiveFailures.incrementAndGet() >= MAX_CONSECUTIVE_FAILURES) {
                                abortFlag.set(true)
                                if (rateLimitedNotified.compareAndSet(false, true)) {
                                    onRateLimited()
                                }
                            }
                            emptyList()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (TrackerSyncLogic.isAuthFailure(e)) {
                                updateTrackerHealth(tracker.id, tracker.name) { it.copy(authExpired = true) }
                                abortFlag.set(true)
                            } else if (consecutiveFailures.incrementAndGet() >= MAX_CONSECUTIVE_FAILURES) {
                                abortFlag.set(true)
                                if (rateLimitedNotified.compareAndSet(false, true)) {
                                    onRateLimited()
                                }
                            }
                            emptyList()
                        }

                        val rankedHits = searchHits
                            .map { hit ->
                                AutoTrackScoredHit(
                                    trackSearch = hit,
                                    confidence = TrackerSyncLogic.scoreAutoTrackCandidate(manga.title, hit.title),
                                )
                            }
                            .sortedByDescending { it.confidence }
                            .take(5)

                        val best = rankedHits.firstOrNull()
                        if (best != null && best.confidence >= MIN_REVIEW_CONFIDENCE) {
                            val candidate = AutoTrackCandidate(
                                manga = manga,
                                bestMatch = best.trackSearch,
                                confidence = best.confidence,
                                preSelected = best.confidence >= AUTO_SELECT_CONFIDENCE,
                                alternatives = rankedHits,
                            )
                            results.add(candidate)
                            onMatchFound(candidate)
                        }

                        onProgress(scanned.incrementAndGet(), total)
                        if (!abortFlag.get()) {
                            delay(SCAN_PACING_MS)
                        }
                    }
                }
            }.awaitAll()
        }

        results.sortedByDescending { it.confidence }
    }

    suspend fun applyBulkBindings(
        tracker: Tracker,
        selected: List<AutoTrackCandidate>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(Dispatchers.IO) {
        val active = profileManager.state.value.activeProfile
        if (!tracker.isLoggedIn || active.isNsfwVault || active.isHidden) return@withContext 0
        val total = selected.size
        if (total == 0) return@withContext 0

        val boundCount = AtomicInteger(0)
        val processedCount = AtomicInteger(0)
        val semaphore = Semaphore(BIND_CONCURRENCY)

        try {
            coroutineScope {
                selected.map { item ->
                    async {
                        semaphore.withPermit {
                            try {
                                withTimeout(BIND_ITEM_TIMEOUT_MS) {
                                    item.bestMatch.manga_id = item.manga.id
                                    addTracks.bind(tracker, item.bestMatch, item.manga.id)
                                    boundCount.incrementAndGet()
                                }
                            } catch (e: TimeoutCancellationException) {
                                logcat(LogPriority.WARN, e) { "Bulk auto-track bind timed out for ${item.manga.title}" }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logcat(LogPriority.WARN, e) { "Bulk auto-track bind failed for ${item.manga.title}" }
                            } finally {
                                onProgress(processedCount.incrementAndGet(), total)
                            }
                            delay(BIND_PACING_MS)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            if (boundCount.get() > 0) {
                scope.launch(Dispatchers.IO) {
                    refreshHealthSnapshots()
                }
            }
        }
        boundCount.get()
    }

    private suspend fun collectUntrackedSfwManga(trackerId: Long): List<Manga> {
        val profileState = profileManager.state.value
        val alreadyTrackedIds = trackRepository.getTracks()
            .asSequence()
            .filter { it.trackerId == trackerId }
            .map { it.mangaId }
            .toHashSet()

        return getLibraryManga.await()
            .asSequence()
            .filter { profileState.isMangaVisible(it.categories) }
            .distinctBy { it.id }
            .map { it.manga }
            .filter { it.id !in alreadyTrackedIds }
            .filterNot { NsfwClassifier.isNsfw(sourceIsNsfw = false, genres = it.genre) }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
            .toList()
    }

    private enum class PushOutcome { SUCCESS, FAILED, AUTH_EXPIRED }

    private suspend fun pushChapterToTracker(
        tracker: Tracker,
        track: tachiyomi.domain.track.model.Track,
        targetChapter: Double,
        activeProfileId: String,
    ): PushOutcome {
        return try {
            val dbTrack = track.toDbTrack().apply {
                last_chapter_read = targetChapter
            }
            val updated = tracker.update(dbTrack, didReadChapter = true)
            val updatedDomain = updated.toDomainTrack(idRequired = false)?.copy(id = track.id)
            if (updatedDomain != null) {
                trackRepository.upsert(updatedDomain)
            }
            trackerSyncOutbox.removeIfCovered(
                profileId = activeProfileId,
                mangaId = track.mangaId,
                trackerId = tracker.id,
                coveredChapterNumber = targetChapter,
            )
            PushOutcome.SUCCESS
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (TrackerSyncLogic.isAuthFailure(e)) {
                PushOutcome.AUTH_EXPIRED
            } else {
                trackerSyncOutbox.enqueue(
                    PendingTrackerUpdate(
                        profileId = activeProfileId,
                        mangaId = track.mangaId,
                        trackerId = tracker.id,
                        trackId = track.id,
                        lastChapterRead = targetChapter,
                        updatedAtMs = System.currentTimeMillis(),
                    ),
                )
                PushOutcome.FAILED
            }
        }
    }

    private suspend fun collectVisibleMangaIds(): Set<Long> {
        val profileState = profileManager.state.value
        return getLibraryManga.await()
            .asSequence()
            .filter { profileState.isMangaVisible(it.categories) }
            .map { it.id }
            .toHashSet()
    }

    private fun updateTrackerHealth(
        trackerId: Long,
        trackerName: String,
        transform: (TrackerHealthSnapshot) -> TrackerHealthSnapshot,
    ) {
        _healthByTracker.update { current ->
            val existing = current[trackerId] ?: TrackerHealthSnapshot(
                trackerId = trackerId,
                trackerName = trackerName,
                isLoggedIn = true,
            )
            current + (trackerId to transform(existing))
        }
    }

    companion object {
        const val AUTO_SELECT_CONFIDENCE = 0.88
        const val MIN_REVIEW_CONFIDENCE = 0.65
        private const val SCAN_CONCURRENCY = 3
        private const val BIND_CONCURRENCY = 2
        private const val SCAN_ITEM_TIMEOUT_MS = 8_000L
        private const val BIND_ITEM_TIMEOUT_MS = 10_000L
        private const val SCAN_PACING_MS = 120L
        private const val BIND_PACING_MS = 100L
        private const val MAX_CONSECUTIVE_FAILURES = 4
    }
}
