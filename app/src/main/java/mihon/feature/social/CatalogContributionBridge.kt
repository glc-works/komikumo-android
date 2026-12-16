package mihon.feature.social

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileState
import mihon.sync.config.SyncPreferences
import mihon.sync.engine.SyncCoordinator
import mihon.sync.model.CanonicalMetadataMapper
import mihon.sync.model.WireExternalIds
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToLong

object CatalogContributionMapper {

    private val PRIVATE_INDEX_TAGS = setOf(
        "nsfw",
        "hentai",
        "adult",
        "erotica",
        "18+",
        "r18",
        "smut",
        "pornographic",
        "doujinshi-18",
    )

    private val CHAPTER_PREFIX_REGEX = Regex("""^(?:ch(?:apter)?\.?\s*[\d.]+\s*[-:—–]?\s*)""", RegexOption.IGNORE_CASE)

    fun isPublicIndexableManga(
        manga: Manga,
        activeProfile: ProfileConfig,
    ): Boolean {
        if (activeProfile.isNsfwVault || activeProfile.isHidden) return false
        val title = manga.title.trim()
        if (title.isEmpty() || title.equals("untitled", ignoreCase = true)) return false
        val genres = manga.genre.orEmpty()
        for (raw in genres) {
            val slug = raw.trim().lowercase()
            if (slug in PRIVATE_INDEX_TAGS) return false
        }
        return true
    }

    fun isPublicIndexable(
        manga: Manga,
        profileState: ProfileState,
        mangaCategoryIds: Collection<Long>,
    ): Boolean {
        if (!isPublicIndexableManga(manga, profileState.activeProfile)) return false
        return profileState.isMangaVisible(mangaCategoryIds)
    }

    fun mapMangaStatus(status: Long): String? = when (status.toInt()) {
        SManga.ONGOING -> "ongoing"
        SManga.COMPLETED -> "completed"
        SManga.PUBLISHING_FINISHED -> "completed"
        SManga.ON_HIATUS -> "hiatus"
        SManga.CANCELLED -> "cancelled"
        else -> null
    }

    fun safeHttpsCoverUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 500) return null
        return trimmed.takeIf { it.startsWith("https://") }
    }

    fun toChapterInputs(chapters: List<Chapter>): List<CloudChapterMetadataInput> {
        if (chapters.isEmpty()) return emptyList()
        val byKey = LinkedHashMap<Long, CloudChapterMetadataInput>()
        for (ch in chapters) {
            val num = ch.chapterNumber
            if (!num.isFinite() || num < 0.0 || num > 100_000.0) continue
            val key = (num * 1000.0).roundToLong()
            val cleanedTitle = CHAPTER_PREFIX_REGEX.replace(ch.name.trim(), "")
                .trim()
                .take(240)
            val publishedAtMs = ch.dateUpload?.toEpochMilliseconds()?.takeIf { it > 0L }
            val roundedNum = key / 1000.0

            val existing = byKey[key]
            if (existing == null || cleanedTitle.length > (existing.chapterTitle?.length ?: 0)) {
                byKey[key] = CloudChapterMetadataInput(
                    chapterNumber = roundedNum,
                    chapterTitle = cleanedTitle.ifEmpty { existing?.chapterTitle },
                    publishedAtMs = publishedAtMs ?: existing?.publishedAtMs,
                )
            }
            if (byKey.size >= 1000) break
        }
        return byKey.values.toList()
    }

    fun buildBatchItem(
        manga: Manga,
        tracks: List<Track>,
        chapters: List<Chapter>,
    ): CloudBatchContributeItem? {
        val fingerprint = CanonicalMetadataMapper.buildFingerprint(manga, tracks) ?: return null
        return CloudBatchContributeItem(
            title = manga.title.trim(),
            author = manga.author?.trim()?.ifEmpty { null },
            fingerprint = fingerprint,
            synopsis = manga.description?.trim()?.take(2000)?.ifEmpty { null },
            status = mapMangaStatus(manga.status),
            coverUrl = safeHttpsCoverUrl(manga.thumbnailUrl),
            chapters = toChapterInputs(chapters),
        )
    }

    fun computeDigest(item: CloudBatchContributeItem): String {
        val maxCh = item.chapters.maxOfOrNull { it.chapterNumber } ?: 0.0
        return listOf(
            item.fingerprint.normalizedTitle,
            item.fingerprint.normalizedAuthor.orEmpty(),
            if (item.coverUrl != null) "1" else "0",
            if (item.synopsis != null) "1" else "0",
            item.chapters.size.toString(),
            maxCh.toString(),
        ).joinToString("|")
    }

    fun toAnchorTokens(anchor: CloudNormalizedAnchor): Set<String> = buildSet {
        if (anchor.workId.isNotBlank()) {
            add("cloud:${anchor.workId}")
        }
        val ext = anchor.externalIds ?: return@buildSet
        ext.mal?.takeIf { it > 0L }?.let { add("${CanonicalMetadataMapper.TRACKER_MYANIMELIST}:$it") }
        ext.anilist?.takeIf { it > 0L }?.let { add("${CanonicalMetadataMapper.TRACKER_ANILIST}:$it") }
        ext.kitsu?.takeIf { it > 0L }?.let { add("${CanonicalMetadataMapper.TRACKER_KITSU}:$it") }
        ext.mangaupdates?.trim()?.takeIf { it.isNotEmpty() }?.let {
            add("${CanonicalMetadataMapper.TRACKER_MANGA_UPDATES}:$it")
        }
    }
}

@Serializable
data class CloudNormalizedAnchor(
    val workId: String,
    val canonicalTitle: String,
    val externalIds: WireExternalIds? = null,
    val canonicalTags: List<String> = emptyList(),
)

/**
 * 2-way Smart Library Normalization bridge that submits opt-in, non-NSFW, profile-visible
 * library metadata + chapter indices to `msync-api.glcode.id` and caches the returned
 * canonical anchors (`workId` + AniList/MAL/Kitsu external IDs) locally to improve
 * cross-source duplicate detection.
 *
 * Fail-closed: never runs when [SyncPreferences.communityCatalogEnabled] is false, never runs
 * inside hidden or NSFW vault profiles, never transmits source URLs or page images, and caches
 * per-work digests locally so unchanged works are never re-submitted.
 */
@Inject
@SingleIn(AppScope::class)
class CatalogContributionBridge(
    private val syncCoordinator: SyncCoordinator,
    private val syncPreferences: SyncPreferences,
    private val profileManager: ProfileManager,
    private val mangaRepository: MangaRepository,
    private val categoryRepository: CategoryRepository,
    private val chapterRepository: ChapterRepository,
    private val trackRepository: TrackRepository,
    private val msyncCloudClient: MsyncCloudClient,
    private val preferenceStore: PreferenceStore,
    @AppCoroutineScope private val scope: CoroutineScope,
) {
    private val started = AtomicBoolean(false)
    private val inFlight = AtomicBoolean(false)
    private val digestPref = preferenceStore.getString(PREF_CONTRIB_DIGESTS_KEY, "{}")
    private val anchorsPref = preferenceStore.getString(PREF_CLOUD_ANCHORS_KEY, "{}")
    private val digestSerializer = MapSerializer(String.serializer(), String.serializer())
    private val anchorsSerializer = MapSerializer(String.serializer(), CloudNormalizedAnchor.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var anchorsCache: Map<String, CloudNormalizedAnchor>? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return

        scope.launch {
            delay(STARTUP_DELAY_MS)
            if (syncPreferences.communityCatalogEnabled.get()) {
                safeRunContribution()
            }
        }

        scope.launch {
            syncCoordinator.status
                .map { it.lastSyncAtMs }
                .distinctUntilChanged()
                .drop(1)
                .collect { lastSyncAtMs ->
                    if (lastSyncAtMs > 0L && syncPreferences.communityCatalogEnabled.get()) {
                        safeRunContribution()
                    }
                }
        }

        scope.launch {
            syncPreferences.communityCatalogEnabled.changes()
                .distinctUntilChanged()
                .collect { enabled ->
                    if (enabled) {
                        safeRunContribution()
                    }
                }
        }
    }

    /**
     * Returns cached canonical anchor tokens (`cloud:<workId>`, `<trackerId>:<remoteId>`)
     * for [manga] when Smart Normalization is enabled on a public profile.
     * Always returns empty set for hidden/vault profiles or NSFW entries.
     */
    fun anchorsForManga(manga: Manga): Set<String> {
        if (!syncPreferences.communityCatalogEnabled.get()) return emptySet()
        val activeProfile = profileManager.state.value.activeProfile
        if (!CatalogContributionMapper.isPublicIndexableManga(manga, activeProfile)) return emptySet()
        val normTitle = CanonicalMetadataMapper.normalizeTitleForFingerprint(manga.title)
        if (normTitle.isEmpty()) return emptySet()
        val anchor = loadAnchors()[normTitle] ?: return emptySet()
        return CatalogContributionMapper.toAnchorTokens(anchor)
    }

    private suspend fun safeRunContribution() {
        if (!syncCoordinator.canRunAutoNetworkWork()) return
        val now = System.currentTimeMillis()
        if (now - lastRunAtMs < MIN_CONTRIBUTION_INTERVAL_MS) return
        try {
            contributeLibraryNow(force = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Background community catalog contribution failed" }
        }
    }

    @Volatile
    private var lastRunAtMs: Long = 0L

    suspend fun contributeLibraryNow(force: Boolean = false): Int = withContext(Dispatchers.IO) {
        if (!syncPreferences.communityCatalogEnabled.get()) return@withContext 0
        if (!force && !syncCoordinator.canRunAutoNetworkWork()) return@withContext 0
        val profileState = profileManager.state.value
        val activeProfile = profileState.activeProfile
        if (activeProfile.isNsfwVault || activeProfile.isHidden) return@withContext 0
        if (!inFlight.compareAndSet(false, true)) return@withContext 0

        try {
            lastRunAtMs = System.currentTimeMillis()
            val favorites = mangaRepository.getFavorites()
            if (favorites.isEmpty()) return@withContext 0

            val sentDigests = if (force) mutableMapOf() else loadDigests().toMutableMap()
            val storedAnchors = loadAnchors().toMutableMap()
            val candidates = mutableListOf<Pair<String, Pair<String, CloudBatchContributeItem>>>()
            val seenKeys = HashSet<String>()

            for (manga in favorites) {
                val catIds = categoryRepository.getCategoriesByMangaId(manga.id)
                    .filterNot { it.isSystemCategory }
                    .map { it.id }
                if (!CatalogContributionMapper.isPublicIndexable(manga, profileState, catIds)) {
                    continue
                }
                val tracks = trackRepository.getTracksByMangaId(manga.id)
                val chapters = chapterRepository.getChapterByMangaId(manga.id)
                val fullItem = CatalogContributionMapper.buildBatchItem(manga, tracks, chapters) ?: continue
                val key = fullItem.fingerprint.normalizedTitle
                if (key.isEmpty() || !seenKeys.add(key)) continue
                val digest = CatalogContributionMapper.computeDigest(fullItem)
                val prevDigest = sentDigests[key]
                if (prevDigest == digest) continue

                // Send only newly added chapters when this work was already contributed before
                val prevMaxCh = prevDigest?.substringAfterLast('|')?.toDoubleOrNull()
                val deltaItem = if (!force && prevMaxCh != null && prevMaxCh > 0.0) {
                    val newChapters = fullItem.chapters.filter { it.chapterNumber > prevMaxCh }
                    fullItem.copy(chapters = newChapters)
                } else {
                    fullItem
                }
                candidates += key to (digest to deltaItem)
            }

            if (candidates.isEmpty()) return@withContext 0

            var totalProcessed = 0
            for (chunk in candidates.chunked(BATCH_CHUNK_SIZE)) {
                val currentProfile = profileManager.state.value.activeProfile
                if (currentProfile.profileId != activeProfile.profileId ||
                    currentProfile.isNsfwVault ||
                    currentProfile.isHidden ||
                    !syncPreferences.communityCatalogEnabled.get()
                ) {
                    break
                }
                val resp = msyncCloudClient.contributeWorksBatch(chunk.map { it.second.second })
                    ?: break
                totalProcessed += resp.processed
                for ((key, pair) in chunk) {
                    sentDigests[key] = pair.first
                }
                var anchorsChanged = false
                for (summary in resp.works) {
                    val anchor = CloudNormalizedAnchor(
                        workId = summary.workId,
                        canonicalTitle = summary.canonicalTitle,
                        externalIds = summary.externalIds,
                        canonicalTags = summary.tags,
                    )
                    val canonicalKey = CanonicalMetadataMapper.normalizeTitleForFingerprint(summary.canonicalTitle)
                    if (canonicalKey.isNotEmpty() && storedAnchors[canonicalKey] != anchor) {
                        storedAnchors[canonicalKey] = anchor
                        anchorsChanged = true
                    }
                }
                // Also bind original submitted keys when order matches 1:1 so alt-language titles resolve directly
                if (resp.works.size == chunk.size) {
                    for (idx in chunk.indices) {
                        val submittedKey = chunk[idx].first
                        val summary = resp.works[idx]
                        val anchor = CloudNormalizedAnchor(
                            workId = summary.workId,
                            canonicalTitle = summary.canonicalTitle,
                            externalIds = summary.externalIds,
                            canonicalTags = summary.tags,
                        )
                        if (storedAnchors[submittedKey] != anchor) {
                            storedAnchors[submittedKey] = anchor
                            anchorsChanged = true
                        }
                    }
                }
                saveDigests(sentDigests)
                if (anchorsChanged) {
                    saveAnchors(storedAnchors)
                }
            }
            totalProcessed
        } finally {
            inFlight.set(false)
        }
    }

    private fun loadDigests(): Map<String, String> = runCatching {
        val raw = digestPref.get()
        if (raw.isBlank()) emptyMap() else json.decodeFromString(digestSerializer, raw)
    }.getOrDefault(emptyMap())

    private fun saveDigests(map: Map<String, String>) {
        val capped = if (map.size > MAX_STORED_DIGESTS) {
            map.entries.toList().takeLast(MAX_STORED_DIGESTS).associate { it.key to it.value }
        } else {
            map
        }
        runCatching {
            digestPref.set(json.encodeToString(digestSerializer, capped))
        }
    }

    private fun loadAnchors(): Map<String, CloudNormalizedAnchor> {
        anchorsCache?.let { return it }
        val loaded = runCatching {
            val raw = anchorsPref.get()
            if (raw.isBlank()) emptyMap() else json.decodeFromString(anchorsSerializer, raw)
        }.getOrDefault(emptyMap())
        anchorsCache = loaded
        return loaded
    }

    private fun saveAnchors(map: Map<String, CloudNormalizedAnchor>) {
        val capped = if (map.size > MAX_STORED_DIGESTS) {
            map.entries.toList().takeLast(MAX_STORED_DIGESTS).associate { it.key to it.value }
        } else {
            map
        }
        anchorsCache = capped
        runCatching {
            anchorsPref.set(json.encodeToString(anchorsSerializer, capped))
        }
    }

    companion object {
        private const val PREF_CONTRIB_DIGESTS_KEY = "sync_catalog_contrib_digests_v1"
        private const val PREF_CLOUD_ANCHORS_KEY = "sync_cloud_work_anchors_v1"
        private const val BATCH_CHUNK_SIZE = 25
        private const val MAX_STORED_DIGESTS = 4000
        private const val STARTUP_DELAY_MS = 15_000L
        private const val MIN_CONTRIBUTION_INTERVAL_MS = 30 * 60 * 1000L
    }
}
