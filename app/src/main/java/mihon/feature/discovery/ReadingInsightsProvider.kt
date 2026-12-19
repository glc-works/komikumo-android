package mihon.feature.discovery

import androidx.compose.ui.util.fastDistinctBy
import androidx.compose.ui.util.fastFilter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mihon.domain.extension.model.ContentWarning
import mihon.feature.library.NsfwClassifier
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileState
import tachiyomi.domain.history.interactor.GetTotalReadDuration
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.track.model.Track

data class ProfileReadingSnapshot(
    val profileState: ProfileState,
    val rawVisibleLibraryManga: List<LibraryManga>,
    val distinctVisibleLibraryManga: List<LibraryManga>,
    val mangaTrackMap: Map<Long, List<Track>>,
    val profileReadDurationMs: Long,
    val insights: ReadingInsights,
    val libraryNormalizedTitles: Set<String>,
)

/**
 * Shared profile-scoped snapshot builder used by both Advanced Statistics and the For You Feed
 * so genre weights, streaks, tracker scores, and Private Vault / NSFW guards always stay aligned.
 */
@Inject
@SingleIn(AppScope::class)
class ReadingInsightsProvider(
    private val getLibraryManga: GetLibraryManga,
    private val getTotalReadDuration: GetTotalReadDuration,
    private val historyRepository: HistoryRepository,
    private val getTracksPerManga: GetTracksPerManga,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val extensionManager: ExtensionManager,
    private val profileManager: ProfileManager,
) {

    suspend fun loadSnapshot(profileState: ProfileState = profileManager.state.value): ProfileReadingSnapshot =
        withContext(Dispatchers.IO) {
            val allLibrary = getLibraryManga.await()
            val rawVisible = allLibrary.filter { profileState.isMangaVisible(it.categories) }
            val distinctVisible = rawVisible.fastDistinctBy { it.id }

            val loggedInTrackers = trackerManager.loggedInTrackers()
            val loggedInIds = loggedInTrackers.map { it.id }.toHashSet()
            val tracksPerManga = if (loggedInIds.isEmpty()) emptyMap() else getTracksPerManga.await()
            val mangaTrackMap = distinctVisible.associate { item ->
                val tracks = tracksPerManga[item.id].orEmpty().fastFilter { it.trackerId in loggedInIds }
                item.id to tracks
            }

            // Chunk history lookup to stay safely under SQLite's 999 bind-parameter limit.
            val historyEvents = ArrayList<TasteHistoryEvent>()
            val mangaIds = distinctVisible.map { it.id }
            for (chunk in mangaIds.chunked(HISTORY_QUERY_CHUNK_SIZE)) {
                val map = historyRepository.getHistoryByMangaIds(chunk)
                for ((mangaId, list) in map) {
                    for (h in list) {
                        val readAtMs = h.readAt?.toEpochMilliseconds() ?: 0L
                        if (readAtMs > 0L || h.readDuration > 0L) {
                            historyEvents.add(
                                TasteHistoryEvent(
                                    mangaId = mangaId,
                                    readAtEpochMs = readAtMs,
                                    readDurationMs = h.readDuration.coerceAtLeast(0L),
                                ),
                            )
                        }
                    }
                }
            }

            // Use profile-scoped duration when multiple profiles exist, or global read duration on single default profile.
            val profileReadDurationMs = if (profileState.hasMultipleProfiles) {
                historyEvents.sumOf { it.readDurationMs }
            } else {
                val scoped = historyEvents.sumOf { it.readDurationMs }
                if (scoped > 0L) scoped else getTotalReadDuration.await()
            }

            val nsfwSourceIds = withTimeoutOrNull(EXTENSION_LOAD_TIMEOUT_MS) {
                extensionManager.loadedExtensionsFlow.first()
            }.orEmpty()
                .filter { it.contentWarning == ContentWarning.NSFW }
                .flatMap { it.sources }
                .map { it.id }
                .toHashSet()

            val sourceNames = HashMap<Long, String>()
            for (item in distinctVisible) {
                val sourceId = item.manga.source
                if (sourceId !in sourceNames) {
                    sourceNames[sourceId] = sourceManager.getOrStub(sourceId).name
                }
            }

            val tasteInputs = distinctVisible.map { item ->
                val scoredTracks = mangaTrackMap[item.id].orEmpty().filter { it.score > 0.0 }
                val avg10 = if (scoredTracks.isEmpty()) {
                    null
                } else {
                    scoredTracks.mapNotNull { track ->
                        trackerManager.get(track.trackerId)?.get10PointScore(track)
                    }.takeIf { it.isNotEmpty() }?.average()
                }
                val isNsfw = NsfwClassifier.isNsfw(
                    sourceIsNsfw = item.manga.source in nsfwSourceIds,
                    genres = item.manga.genre,
                )
                TasteMangaInput(
                    mangaId = item.id,
                    title = item.manga.title,
                    sourceId = item.manga.source,
                    sourceName = sourceNames[item.manga.source].orEmpty(),
                    status = item.manga.status.code.toLong(),
                    rawGenres = item.manga.genre.orEmpty(),
                    readCount = item.readCount,
                    totalChapters = item.totalChapters,
                    unreadCount = item.unreadCount,
                    hasStarted = item.hasStarted,
                    score10 = avg10,
                    isNsfw = isNsfw,
                    author = item.manga.author,
                )
            }

            val insights = withContext(Dispatchers.Default) {
                ReadingTasteEngine.analyze(
                    entries = tasteInputs,
                    historyEvents = historyEvents,
                    allowNsfwSeeds = false,
                )
            }

            val normalizedLibraryTitles = distinctVisible
                .map { ReadingTasteEngine.normalizeTitleForDedup(it.manga.title) }
                .filter { it.isNotEmpty() }
                .toHashSet()

            ProfileReadingSnapshot(
                profileState = profileState,
                rawVisibleLibraryManga = rawVisible,
                distinctVisibleLibraryManga = distinctVisible,
                mangaTrackMap = mangaTrackMap,
                profileReadDurationMs = profileReadDurationMs,
                insights = insights,
                libraryNormalizedTitles = normalizedLibraryTitles,
            )
        }

    companion object {
        private const val HISTORY_QUERY_CHUNK_SIZE = 400
        private const val EXTENSION_LOAD_TIMEOUT_MS = 1_500L
    }
}
