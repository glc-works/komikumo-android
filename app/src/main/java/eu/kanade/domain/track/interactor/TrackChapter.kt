package eu.kanade.domain.track.interactor

import android.content.Context
import dev.zacsweers.metro.Inject
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.domain.track.service.DelayedTrackingUpdateWorker
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import logcat.LogPriority
import mihon.feature.profile.ProfileManager
import mihon.feature.tracking.PendingTrackerUpdate
import mihon.feature.tracking.TrackerSyncOutbox
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack

@Inject
class TrackChapter(
    private val getTracks: GetTracks,
    private val trackerManager: TrackerManager,
    private val upsertTrack: UpsertTrack,
    private val delayedTrackingStore: DelayedTrackingStore,
    private val trackerSyncOutbox: TrackerSyncOutbox,
    private val profileManager: ProfileManager,
) {

    suspend fun await(
        context: Context,
        mangaId: Long,
        chapterNumber: Double,
        setupJobOnFailure: Boolean = true,
        expectedProfileId: String? = null,
    ) {
        coroutineScope {
            val activeProfileId = profileManager.activeProfile.profileId
            if (expectedProfileId != null && activeProfileId != expectedProfileId) {
                return@coroutineScope
            }
            val targetProfileId = expectedProfileId ?: activeProfileId
            val tracks = getTracks.await(mangaId)
            if (tracks.isEmpty()) return@coroutineScope

            tracks.mapNotNull { track ->
                val service = trackerManager.get(track.trackerId)
                if (service == null || !service.isLoggedIn || chapterNumber <= track.lastChapterRead) {
                    trackerSyncOutbox.removeIfCovered(
                        profileId = targetProfileId,
                        mangaId = mangaId,
                        trackerId = track.trackerId,
                        coveredChapterNumber = chapterNumber,
                    )
                    return@mapNotNull null
                }

                async {
                    runCatching {
                        if (profileManager.activeProfile.profileId != targetProfileId) {
                            return@runCatching
                        }
                        try {
                            val updatedTrack = service.refresh(track.toDbTrack())
                                .toDomainTrack(idRequired = true)!!
                                .copy(lastChapterRead = chapterNumber)
                                .toDbTrack()
                            if (profileManager.activeProfile.profileId != targetProfileId) {
                                return@runCatching
                            }
                            // Trackers apply changes such as the status to this track; some return a search result
                            service.update(updatedTrack, true)
                            upsertTrack.await(updatedTrack.toDomainTrack(idRequired = true)!!)
                            delayedTrackingStore.remove(track.id)
                            trackerSyncOutbox.removeIfCovered(
                                profileId = targetProfileId,
                                mangaId = mangaId,
                                trackerId = track.trackerId,
                                coveredChapterNumber = chapterNumber,
                            )
                        } catch (e: Exception) {
                            trackerSyncOutbox.enqueue(
                                PendingTrackerUpdate(
                                    profileId = targetProfileId,
                                    mangaId = mangaId,
                                    trackerId = track.trackerId,
                                    trackId = track.id,
                                    lastChapterRead = chapterNumber,
                                    status = track.status,
                                    score = track.score,
                                    updatedAtMs = System.currentTimeMillis(),
                                ),
                            )
                            if (setupJobOnFailure) {
                                DelayedTrackingUpdateWorker.setupTask(context)
                            }
                            throw e
                        }
                    }
                }
            }
                .awaitAll()
                .mapNotNull { it.exceptionOrNull() }
                .forEach { logcat(LogPriority.WARN, it) }
        }
    }
}
