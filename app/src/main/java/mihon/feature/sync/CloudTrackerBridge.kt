package mihon.feature.sync

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.track.service.DelayedTrackingUpdateWorker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.feature.profile.ProfileManager
import mihon.feature.tracking.PendingTrackerUpdate
import mihon.feature.tracking.TrackerSyncOutbox
import mihon.sync.config.SyncPreferences
import mihon.sync.engine.SyncCoordinator
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.track.repository.TrackRepository

/**
 * Bridges pulled Cloud Sync chapter progress into external trackers via [TrackerSyncOutbox].
 *
 * Only delta manga whose read progress actually increased during a sync pull are evaluated,
 * and every candidate is checked against the active profile so locked vault data never leaks.
 */
@Inject
@SingleIn(AppScope::class)
class CloudTrackerBridge(
    private val context: Context,
    private val syncCoordinator: SyncCoordinator,
    private val syncPreferences: SyncPreferences,
    private val profileManager: ProfileManager,
    private val categoryRepository: CategoryRepository,
    private val chapterRepository: ChapterRepository,
    private val trackRepository: TrackRepository,
    private val trackerManager: TrackerManager,
    private val trackerSyncOutbox: TrackerSyncOutbox,
    @AppCoroutineScope private val scope: CoroutineScope,
) {
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            syncCoordinator.pulledProgressedMangaIds.collect { mangaIds ->
                if (mangaIds.isEmpty()) return@collect
                if (syncPreferences.autoSyncTrackersAfterCloudSync.get()) {
                    runCatching {
                        val queued = enqueueDeltaForProgressedManga(mangaIds)
                        if (queued > 0) {
                            DelayedTrackingUpdateWorker.setupTask(context)
                        }
                    }.onFailure { e ->
                        logcat(LogPriority.WARN, e) { "Cloud-to-tracker auto-bridge failed" }
                    }
                }
                if (syncPreferences.autoPullAheadTrackers.get()) {
                    runCatching {
                        autoPullAheadTrackersForManga(mangaIds)
                    }.onFailure { e ->
                        logcat(LogPriority.WARN, e) { "Tracker-to-local auto-pull failed" }
                    }
                }
            }
        }
    }

    suspend fun autoPullAheadTrackersForManga(mangaIds: Set<Long>): Int = withContext(Dispatchers.IO) {
        if (mangaIds.isEmpty()) return@withContext 0
        val profileState = profileManager.state.value
        var markedChapters = 0

        for (mangaId in mangaIds) {
            val catIds = categoryRepository.getCategoriesByMangaId(mangaId)
                .filterNot { it.isSystemCategory }
                .map { it.id }
            if (!profileState.isMangaVisible(catIds)) continue

            val tracks = trackRepository.getTracksByMangaId(mangaId)
            val maxAhead = tracks.mapNotNull { track ->
                val tracker = trackerManager.get(track.trackerId) ?: return@mapNotNull null
                if (!tracker.isLoggedIn || track.lastChapterRead <= 0.0) return@mapNotNull null
                track.lastChapterRead
            }.maxOrNull() ?: continue

            val chapters = chapterRepository.getChapterByMangaId(mangaId)
            val toMarkRead = chapters.filter {
                !it.read && it.chapterNumber >= 0.0 && it.chapterNumber <= maxAhead
            }
            if (toMarkRead.isEmpty()) continue
            chapterRepository.updateAll(
                toMarkRead.map {
                    tachiyomi.domain.chapter.model.ChapterUpdate(it.id) { read = true }
                },
            )
            markedChapters += toMarkRead.size
        }
        markedChapters
    }

    suspend fun enqueueDeltaForProgressedManga(mangaIds: Set<Long>): Int = withContext(Dispatchers.IO) {
        if (mangaIds.isEmpty()) return@withContext 0
        val profileState = profileManager.state.value
        val activeProfile = profileState.activeProfile
        if (activeProfile.isNsfwVault || activeProfile.isHidden) return@withContext 0
        val activeProfileId = activeProfile.profileId
        val now = System.currentTimeMillis()
        var queued = 0

        for (mangaId in mangaIds) {
            val catIds = categoryRepository.getCategoriesByMangaId(mangaId)
                .filterNot { it.isSystemCategory }
                .map { it.id }
            if (!profileState.isMangaVisible(catIds)) continue

            val tracks = trackRepository.getTracksByMangaId(mangaId)
            if (tracks.isEmpty()) continue

            val maxReadChapter = chapterRepository.getChapterByMangaId(mangaId)
                .asSequence()
                .filter { it.read && it.chapterNumber >= 0.0 }
                .maxOfOrNull { it.chapterNumber }
                ?: continue

            for (track in tracks) {
                val tracker = trackerManager.get(track.trackerId) ?: continue
                if (!tracker.isLoggedIn) continue
                if (maxReadChapter <= track.lastChapterRead) continue
                trackerSyncOutbox.enqueue(
                    PendingTrackerUpdate(
                        profileId = activeProfileId,
                        mangaId = mangaId,
                        trackerId = track.trackerId,
                        trackId = track.id,
                        lastChapterRead = maxReadChapter,
                        updatedAtMs = now,
                    ),
                )
                queued++
            }
        }
        queued
    }
}
