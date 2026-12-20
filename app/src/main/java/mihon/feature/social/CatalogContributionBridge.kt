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

    fun toTrackerListings(tracks: List<Track>): List<CloudTrackerListing> {
        if (tracks.isEmpty()) return emptyList()
        val byTracker = LinkedHashMap<String, CloudTrackerListing>()
        for (track in tracks) {
            if (track.private || track.remoteId <= 0L) continue
            val trackerName = when (track.trackerId) {
                CanonicalMetadataMapper.TRACKER_MYANIMELIST -> "mal"
                CanonicalMetadataMapper.TRACKER_ANILIST -> "anilist"
                CanonicalMetadataMapper.TRACKER_KITSU -> "kitsu"
                CanonicalMetadataMapper.TRACKER_MANGA_UPDATES -> "mangaupdates"
                else -> null
            } ?: continue
            if (trackerName in byTracker) continue
            val url = track.remoteUrl.trim().takeIf { it.startsWith("https://") && it.length <= 500 }
            byTracker[trackerName] = CloudTrackerListing(
                tracker = trackerName,
                remoteId = track.remoteId.toString(),
                listedTitle = track.title.trim().take(240),
                url = url,
            )
        }
        return byTracker.values.toList()
    }

    fun toSourceSignals(
        manga: Manga,
        chapters: List<CloudChapterMetadataInput>,
    ): List<CloudSourceAvailabilitySignal> {
        if (manga.source <= 0L) return emptyList()
        val maxCh = chapters.maxOfOrNull { it.chapterNumber }
        return listOf(
            CloudSourceAvailabilitySignal(
                sourceKey = "mihon:${manga.source}",
                lang = null,
                latestChapter = maxCh,
            ),
        )
    }

    fun buildBatchItem(
        manga: Manga,
        tracks: List<Track>,
        chapters: List<Chapter>,
    ): CloudBatchContributeItem? {
        val fingerprint = CanonicalMetadataMapper.buildFingerprint(manga, tracks) ?: return null
        val chapterInputs = toChapterInputs(chapters)
        return CloudBatchContributeItem(
            title = manga.title.trim(),
            author = manga.author?.trim()?.ifEmpty { null },
            fingerprint = fingerprint,
            synopsis = manga.description?.trim()?.take(2000)?.ifEmpty { null },
            status = mapMangaStatus(manga.status.code.toLong()),
            coverUrl = safeHttpsCoverUrl(manga.thumbnailUrl),
            chapters = chapterInputs,
            trackerListings = toTrackerListings(tracks),
            sourceSignals = toSourceSignals(manga, chapterInputs),
        )
    }

    fun computeDigest(item: CloudBatchContributeItem): String {
        val maxCh = item.chapters.maxOfOrNull { it.chapterNumber } ?: 0.0
        val trackerSig = item.trackerListings.joinToString(",") { "${it.tracker}:${it.remoteId}" }
        val sourceSig = item.sourceSignals.joinToString(",") { it.sourceKey }
        return listOf(
            item.fingerprint.normalizedTitle,
            item.fingerprint.normalizedAuthor.orEmpty(),
            if (item.coverUrl != null) "1" else "0",
            if (item.synopsis != null) "1" else "0",
            item.chapters.size.toString(),
            trackerSig,
            sourceSig,
            maxCh.toString(),
        ).joinToString("|")
    }

    fun trimItemForCheckResult(
        fullItem: CloudBatchContributeItem,
        check: CloudCatalogCheckResult,
        isFirstContribution: Boolean,
    ): CloudBatchContributeItem? {
        if (!check.exists) return fullItem
        val localMax = fullItem.chapters.maxOfOrNull { it.chapterNumber }
        val serverLatest = check.serverLatestChapter
        val deltaChapters = when {
            check.serverChapterCount == 0 -> fullItem.chapters
            serverLatest != null -> fullItem.chapters.filter { it.chapterNumber > serverLatest + 0.001 }
            else -> fullItem.chapters
        }
        val needsChapters = check.needsChapters ||
            (localMax != null && (serverLatest == null || localMax > serverLatest + 0.001))
        val hasMetadata = fullItem.synopsis != null || fullItem.coverUrl != null || fullItem.author != null
        val sendMetadata = check.needsMetadata && hasMetadata
        val sendChapters = needsChapters && deltaChapters.isNotEmpty()
        val sendSignalsOnly = isFirstContribution &&
            (fullItem.trackerListings.isNotEmpty() || fullItem.sourceSignals.isNotEmpty())

        if (!sendMetadata && !sendChapters && !sendSignalsOnly) {
            return null
        }
        return fullItem.copy(
            synopsis = if (sendMetadata) fullItem.synopsis else null,
            coverUrl = if (sendMetadata) fullItem.coverUrl else null,
            chapters = if (sendChapters) deltaChapters else emptyList(),
        )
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
 * 2-way Smart Library Normalization bridge that performs a lightweight check-first manifest
 * against `msync-api.glcode.id` (`POST /v1/works/catalog-check`), caches canonical anchors
 * (`workId`, `externalIds`, and multilingual aliases) immediately, and uploads only missing
 * works, missing metadata, delta chapters, or first-time tracker/source signals.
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
    private val sharedListManager: SharedListManager,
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

    /**
     * Returns the cached canonical `workId` for [manga] when Smart Normalization is active on a
     * public profile. Fail-closed for hidden/vault profiles and NSFW entries.
     */
    fun cachedWorkIdForManga(manga: Manga): String? {
        if (!syncPreferences.communityCatalogEnabled.get()) return null
        val activeProfile = profileManager.state.value.activeProfile
        if (!CatalogContributionMapper.isPublicIndexableManga(manga, activeProfile)) return null
        val normTitle = CanonicalMetadataMapper.normalizeTitleForFingerprint(manga.title)
        if (normTitle.isEmpty()) return null
        return loadAnchors()[normTitle]?.workId?.takeIf { it.isNotBlank() }
    }

    private suspend fun safeRunContribution() {
        if (!syncCoordinator.canRunAutoNetworkWork()) return
        val now = System.currentTimeMillis()
        if (now - lastRunAtMs < MIN_CONTRIBUTION_INTERVAL_MS) return
        try {
            contributeLibraryNow(force = false)
            sharedListManager.syncStandardCategoriesBestEffort()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Background community catalog contribution failed" }
        }
    }

    @Volatile
    private var lastRunAtMs: Long = 0L

    private data class CandidateWork(
        val key: String,
        val digest: String,
        val prevDigest: String?,
        val fullItem: CloudBatchContributeItem,
    )

    private fun storeAnchorWithAliases(
        storedAnchors: MutableMap<String, CloudNormalizedAnchor>,
        summary: CloudWorkSummary,
        submittedKey: String? = null,
        aliases: List<String> = emptyList(),
    ): Boolean {
        val anchor = CloudNormalizedAnchor(
            workId = summary.workId,
            canonicalTitle = summary.canonicalTitle,
            externalIds = summary.externalIds,
            canonicalTags = summary.tags,
        )
        var changed = false
        val canonicalKey = CanonicalMetadataMapper.normalizeTitleForFingerprint(summary.canonicalTitle)
        if (canonicalKey.isNotEmpty() && storedAnchors[canonicalKey] != anchor) {
            storedAnchors[canonicalKey] = anchor
            changed = true
        }
        if (!submittedKey.isNullOrEmpty() && storedAnchors[submittedKey] != anchor) {
            storedAnchors[submittedKey] = anchor
            changed = true
        }
        for (alias in aliases) {
            val aliasKey = CanonicalMetadataMapper.normalizeTitleForFingerprint(alias)
            if (aliasKey.isNotEmpty() && storedAnchors[aliasKey] != anchor) {
                storedAnchors[aliasKey] = anchor
                changed = true
            }
        }
        return changed
    }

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
            val candidates = mutableListOf<CandidateWork>()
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
                candidates += CandidateWork(
                    key = key,
                    digest = digest,
                    prevDigest = prevDigest,
                    fullItem = fullItem,
                )
            }

            if (candidates.isEmpty()) return@withContext 0

            // Phase 1: lightweight catalog-check to reuse existing works/aliases and upload only gaps
            val checkByKey = HashMap<String, CloudCatalogCheckResult>(candidates.size)
            var checkSupported = true
            for (checkChunk in candidates.chunked(CHECK_CHUNK_SIZE)) {
                val currentProfile = profileManager.state.value.activeProfile
                if (currentProfile.profileId != activeProfile.profileId ||
                    currentProfile.isNsfwVault ||
                    currentProfile.isHidden ||
                    !syncPreferences.communityCatalogEnabled.get()
                ) {
                    return@withContext 0
                }
                val manifest = checkChunk.map { cand ->
                    CloudCatalogCheckItem(
                        key = cand.key,
                        normalizedTitle = cand.fullItem.fingerprint.normalizedTitle,
                        normalizedAuthor = cand.fullItem.fingerprint.normalizedAuthor,
                        externalIds = cand.fullItem.fingerprint.externalIds,
                        localMaxChapter = cand.fullItem.chapters.maxOfOrNull { it.chapterNumber },
                        localChapterCount = cand.fullItem.chapters.size,
                    )
                }
                val checkResp = msyncCloudClient.checkCatalog(manifest)
                if (checkResp == null) {
                    checkSupported = false
                    break
                }
                for (res in checkResp.results) {
                    checkByKey[res.key] = res
                }
            }

            val toUpload = mutableListOf<Triple<String, String, CloudBatchContributeItem>>()
            var digestsChanged = false
            var anchorsChanged = false

            for (cand in candidates) {
                val check = if (checkSupported) checkByKey[cand.key] else null
                if (check != null) {
                    check.work?.let { summary ->
                        if (storeAnchorWithAliases(storedAnchors, summary, cand.key, check.aliases)) {
                            anchorsChanged = true
                        }
                    }
                    val trimmed = CatalogContributionMapper.trimItemForCheckResult(
                        fullItem = cand.fullItem,
                        check = check,
                        isFirstContribution = cand.prevDigest == null,
                    )
                    if (trimmed == null) {
                        sentDigests[cand.key] = cand.digest
                        digestsChanged = true
                    } else {
                        toUpload += Triple(cand.key, cand.digest, trimmed)
                    }
                } else {
                    val prevMaxCh = cand.prevDigest?.substringAfterLast('|')?.toDoubleOrNull()
                    val deltaItem = if (!force && prevMaxCh != null && prevMaxCh > 0.0) {
                        cand.fullItem.copy(
                            chapters = cand.fullItem.chapters.filter { it.chapterNumber > prevMaxCh },
                        )
                    } else {
                        cand.fullItem
                    }
                    toUpload += Triple(cand.key, cand.digest, deltaItem)
                }
            }

            if (digestsChanged) {
                saveDigests(sentDigests)
            }
            if (anchorsChanged) {
                saveAnchors(storedAnchors)
            }

            if (toUpload.isEmpty()) return@withContext 0

            // Phase 2: upload only missing works, missing metadata, delta chapters, or first-time signals
            var totalProcessed = 0
            for (chunk in toUpload.chunked(BATCH_CHUNK_SIZE)) {
                val currentProfile = profileManager.state.value.activeProfile
                if (currentProfile.profileId != activeProfile.profileId ||
                    currentProfile.isNsfwVault ||
                    currentProfile.isHidden ||
                    !syncPreferences.communityCatalogEnabled.get()
                ) {
                    break
                }
                val resp = msyncCloudClient.contributeWorksBatch(chunk.map { it.third })
                    ?: break
                totalProcessed += resp.processed
                for ((key, digest, _) in chunk) {
                    sentDigests[key] = digest
                }
                var chunkAnchorsChanged = false
                for (summary in resp.works) {
                    if (storeAnchorWithAliases(storedAnchors, summary)) {
                        chunkAnchorsChanged = true
                    }
                }
                if (resp.works.size == chunk.size) {
                    for (idx in chunk.indices) {
                        if (storeAnchorWithAliases(storedAnchors, resp.works[idx], submittedKey = chunk[idx].first)) {
                            chunkAnchorsChanged = true
                        }
                    }
                }
                saveDigests(sentDigests)
                if (chunkAnchorsChanged) {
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
        private const val CHECK_CHUNK_SIZE = 100
        private const val BATCH_CHUNK_SIZE = 25
        private const val MAX_STORED_DIGESTS = 4000
        private const val STARTUP_DELAY_MS = 15_000L
        private const val MIN_CONTRIBUTION_INTERVAL_MS = 30 * 60 * 1000L
    }
}
