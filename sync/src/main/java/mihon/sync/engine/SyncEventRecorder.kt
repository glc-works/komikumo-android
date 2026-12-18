package mihon.sync.engine

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.core.metro.AppCoroutineScope
import mihon.sync.config.SyncPreferences
import mihon.sync.db.SyncStateDatabase
import mihon.sync.model.CanonicalMetadataMapper
import mihon.sync.model.MigratedChapterState
import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncChapterMetadata
import mihon.sync.model.SyncMangaMetadata
import mihon.sync.model.SyncMangaRef
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.model.TombstoneKind
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import java.util.UUID

/**
 * Records local mutations into `sync_state.db`'s outbox table. Mid-chapter `lastPageRead` updates are
 * debounced per chapter so rapid page turns coalesce into a single lightweight delta.
 */
@Inject
@SingleIn(AppScope::class)
class SyncEventRecorder(
    private val syncDb: SyncStateDatabase,
    private val preferences: SyncPreferences,
    @AppCoroutineScope private val scope: CoroutineScope,
    private val trackRepository: TrackRepositoryImpl,
) {
    private val debounceMutex = Mutex()
    private val pendingChapterOps = linkedMapOf<String, Pair<SyncOperation, Job>>()

    private val _outboxChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    val outboxChanged: SharedFlow<Unit> = _outboxChanged.asSharedFlow()

    private fun isEnabled(): Boolean = preferences.backendType.get() != SyncBackendType.NONE

    private fun nowMs(): Long = System.currentTimeMillis()

    private fun nextOpId(): String = UUID.randomUUID().toString()

    private suspend fun toMetaWithTracks(manga: Manga): SyncMangaMetadata {
        val tracks = if (manga.id > 0L) {
            try {
                trackRepository.getTracksByMangaId(manga.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
        } else {
            emptyList()
        }
        return CanonicalMetadataMapper.toMetadata(manga, tracks)
    }

    suspend fun recordHistoryUpsert(
        manga: Manga,
        chapter: Chapter,
        readAtMs: Long,
        readDurationMs: Long,
    ) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        flushChapterDebounce(chapterKey(manga.source, manga.url, chapter.url))
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = nowMs(),
            type = SyncOpType.HISTORY_UPSERT,
            manga = manga.toRef(),
            mangaMeta = toMetaWithTracks(manga),
            chapter = chapter.toMeta(),
            readAtMs = readAtMs,
            readDurationMs = readDurationMs,
        )
        syncDb.enqueueOutbox(entityKey = "history:${manga.source}|${manga.url}|${chapter.url}", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordHistoryDelete(manga: Manga, chapter: Chapter?) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val now = nowMs()
        val ref = manga.toRef()
        val entityKey = if (chapter != null) {
            syncDb.recordTombstone("${ref.key()}|${chapter.url}", TombstoneKind.HISTORY_CHAPTER, now)
            "history_del:${ref.key()}|${chapter.url}"
        } else {
            syncDb.recordTombstone(ref.key(), TombstoneKind.HISTORY_MANGA, now)
            "history_del:${ref.key()}"
        }
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.HISTORY_DELETE,
            manga = ref,
            chapter = chapter?.toMeta(),
        )
        syncDb.enqueueOutbox(entityKey = entityKey, operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordHistoryClearAll() {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val now = nowMs()
        syncDb.recordTombstone("*", TombstoneKind.HISTORY_ALL, now)
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.HISTORY_CLEAR_ALL,
        )
        syncDb.enqueueOutbox(entityKey = "history_clear_all", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordChapterProgress(
        manga: Manga,
        chapter: Chapter,
        debounce: Boolean,
    ) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val key = chapterKey(manga.source, manga.url, chapter.url)
        val capturedAt = nowMs()
        val meta = toMetaWithTracks(manga)
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = capturedAt,
            type = SyncOpType.CHAPTER_PROGRESS,
            manga = manga.toRef(),
            mangaMeta = meta,
            chapter = chapter.toMeta(),
            read = chapter.read,
            bookmark = chapter.bookmark,
            lastPageRead = chapter.lastPageRead,
        )
        if (!debounce || chapter.read) {
            val superseded = debounceMutex.withLock {
                val existing = pendingChapterOps[key]
                if (existing != null && existing.first.timestamp > op.timestamp) {
                    true
                } else {
                    pendingChapterOps.remove(key)?.second?.cancel()
                    false
                }
            }
            if (superseded) return
            syncDb.recordEntityClock(key, op.timestamp)
            syncDb.enqueueOutbox(entityKey = key, operation = op)
            _outboxChanged.tryEmit(Unit)
            return
        }

        debounceMutex.withLock {
            val existing = pendingChapterOps[key]
            if (existing != null && existing.first.timestamp > op.timestamp) {
                return@withLock
            }
            pendingChapterOps.remove(key)?.second?.cancel()
            val job = scope.launch {
                delay(CHAPTER_PROGRESS_DEBOUNCE_MS)
                val toFlush = debounceMutex.withLock {
                    pendingChapterOps.remove(key)?.first
                } ?: return@launch
                syncDb.recordEntityClock(key, toFlush.timestamp)
                syncDb.enqueueOutbox(entityKey = key, operation = toFlush)
                _outboxChanged.tryEmit(Unit)
            }
            pendingChapterOps[key] = op to job
        }
    }

    suspend fun recordMangaFavorite(manga: Manga, favorite: Boolean, favoriteAtMs: Long?) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val now = nowMs()
        val ref = manga.toRef()
        if (!favorite) {
            syncDb.recordTombstone(ref.key(), TombstoneKind.MANGA_UNFAVORITE, now)
        }
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.MANGA_FAVORITE,
            manga = ref,
            mangaMeta = toMetaWithTracks(manga),
            favorite = favorite,
            favoriteAtMs = favoriteAtMs,
        )
        syncDb.enqueueOutbox(entityKey = "fav:${ref.key()}", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordMangaCategories(manga: Manga, categoryNames: List<String>) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val ref = manga.toRef()
        val key = "mcats:${ref.key()}"
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = nowMs(),
            type = SyncOpType.MANGA_CATEGORIES,
            manga = ref,
            mangaMeta = toMetaWithTracks(manga),
            categoryNames = categoryNames,
        )
        syncDb.recordEntityClock(key, op.timestamp)
        syncDb.enqueueOutbox(entityKey = key, operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordCategoryUpsert(
        name: String,
        previousName: String? = null,
        order: Long? = null,
        flags: Long? = null,
    ) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = nowMs(),
            type = SyncOpType.CATEGORY_UPSERT,
            categoryName = name,
            previousCategoryName = previousName,
            categoryOrder = order,
            categoryFlags = flags,
        )
        syncDb.enqueueOutbox(entityKey = "cat:$name", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordCategoryDelete(name: String) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val now = nowMs()
        syncDb.recordTombstone(name, TombstoneKind.CATEGORY_DELETED, now)
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.CATEGORY_DELETE,
            categoryName = name,
        )
        syncDb.enqueueOutbox(entityKey = "cat_del:$name", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordCategoryReorder(orderedNames: List<String>) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = nowMs(),
            type = SyncOpType.CATEGORY_REORDER,
            categoryNames = orderedNames,
        )
        syncDb.recordEntityClock("cat_reorder", op.timestamp)
        syncDb.enqueueOutbox(entityKey = "cat_reorder", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordExtensionStoreUpsert(indexUrl: String, name: String) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = nowMs(),
            type = SyncOpType.EXTENSION_STORE_UPSERT,
            extensionStoreUrl = indexUrl,
            extensionStoreName = name,
        )
        syncDb.enqueueOutbox(entityKey = "ext:$indexUrl", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordExtensionStoreDelete(indexUrl: String) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val now = nowMs()
        syncDb.recordTombstone(indexUrl, TombstoneKind.EXTENSION_STORE_DELETED, now)
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.EXTENSION_STORE_DELETE,
            extensionStoreUrl = indexUrl,
        )
        syncDb.enqueueOutbox(entityKey = "ext_del:$indexUrl", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    /**
     * Emits an atomic `MANGA_MIGRATED` event so peer devices migrate chapters, reading history, and
     * categories in one shot while tombstoning the old source entry against zombie resurrection.
     */
    suspend fun recordMangaMigrated(
        oldManga: Manga,
        newManga: Manga,
        replaceOld: Boolean,
        categoryNames: List<String>,
        migratedChapters: List<MigratedChapterState>,
        favoriteAtMs: Long?,
    ) {
        if (!isEnabled()) return
        flushPending()
        val now = nowMs()
        val oldRef = oldManga.toRef()
        if (replaceOld) {
            syncDb.recordTombstone(oldRef.key(), TombstoneKind.MANGA_MIGRATED_FROM, now)
            syncDb.recordTombstone(oldRef.key(), TombstoneKind.MANGA_UNFAVORITE, now)
        }
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.MANGA_MIGRATED,
            manga = oldRef,
            targetManga = newManga.toRef(),
            targetMangaMeta = toMetaWithTracks(newManga),
            replaceOld = replaceOld,
            favoriteAtMs = favoriteAtMs,
            categoryNames = categoryNames,
            migratedChapters = migratedChapters,
        )
        syncDb.enqueueOutbox(
            entityKey = "migrated:${oldRef.key()}->${newManga.toRef().key()}",
            operation = op,
            coalesce = false,
        )
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordTrackUpsert(manga: Manga, track: Track) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val now = nowMs()
        val ref = manga.toRef()
        val entityKey = "track:${ref.key()}|${track.trackerId}"
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.TRACK_UPSERT,
            manga = ref,
            mangaMeta = toMetaWithTracks(manga),
            track = track.toSyncData(),
            trackerId = track.trackerId,
        )
        syncDb.recordEntityClock(entityKey, now)
        syncDb.enqueueOutbox(entityKey = entityKey, operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordTrackDelete(manga: Manga, trackerId: Long) {
        if (!isEnabled() || SyncApplyContext.isSuppressed()) return
        val now = nowMs()
        val ref = manga.toRef()
        val tombstoneKey = "${ref.key()}|$trackerId"
        syncDb.recordTombstone(tombstoneKey, TombstoneKind.TRACK_DELETED, now)
        val op = SyncOperation(
            opId = nextOpId(),
            deviceId = preferences.deviceId(),
            timestamp = now,
            type = SyncOpType.TRACK_DELETE,
            manga = ref,
            trackerId = trackerId,
        )
        syncDb.enqueueOutbox(entityKey = "track_del:$tombstoneKey", operation = op)
        _outboxChanged.tryEmit(Unit)
    }

    suspend fun recordMangaResync(
        manga: Manga,
        categoryNames: List<String>,
        chapters: List<Chapter>,
        tracks: List<Track>,
    ) {
        if (!isEnabled()) return
        flushPending()
        val now = nowMs()
        val deviceId = preferences.deviceId()
        val ref = manga.toRef()
        val meta = manga.toMeta(tracks)
        val batch = mutableListOf<Pair<String, SyncOperation>>()
        batch += "fav:${ref.key()}" to SyncOperation(
            opId = nextOpId(),
            deviceId = deviceId,
            timestamp = manga.favoriteAt?.toEpochMilliseconds() ?: now,
            type = SyncOpType.MANGA_FAVORITE,
            manga = ref,
            mangaMeta = meta,
            favorite = manga.favorite,
            favoriteAtMs = manga.favoriteAt?.toEpochMilliseconds(),
        )
        if (manga.favorite) {
            batch += "mcats:${ref.key()}" to SyncOperation(
                opId = nextOpId(),
                deviceId = deviceId,
                timestamp = now,
                type = SyncOpType.MANGA_CATEGORIES,
                manga = ref,
                mangaMeta = meta,
                categoryNames = categoryNames,
            )
        }
        for (ch in chapters) {
            if (!ch.read && !ch.bookmark && ch.lastPageRead <= 0) continue
            batch += "chapter:${ref.key()}|${ch.url}" to SyncOperation(
                opId = nextOpId(),
                deviceId = deviceId,
                timestamp = now,
                type = SyncOpType.CHAPTER_PROGRESS,
                manga = ref,
                mangaMeta = meta,
                chapter = ch.toMeta(),
                read = ch.read,
                bookmark = ch.bookmark,
                lastPageRead = ch.lastPageRead,
            )
        }
        for (track in tracks) {
            batch += "track:${ref.key()}|${track.trackerId}" to SyncOperation(
                opId = nextOpId(),
                deviceId = deviceId,
                timestamp = now,
                type = SyncOpType.TRACK_UPSERT,
                manga = ref,
                mangaMeta = meta,
                track = track.toSyncData(),
                trackerId = track.trackerId,
            )
        }
        syncDb.enqueueOutboxBatch(batch)
        _outboxChanged.tryEmit(Unit)
    }

    fun recordPortableRepoUpsert(
        indexUrl: String,
        name: String,
        signingKeyHex: String?,
        installedPlugins: List<mihon.sync.model.SyncPortableInstalledPlugin>? = null,
    ) {
        if (!isEnabled() || !preferences.syncPortableRepos.get()) return
        val cleanUrl = indexUrl.trim()
        if (cleanUrl.isEmpty()) return
        scope.launch {
            if (SyncApplyContext.isSuppressed()) return@launch
            val now = nowMs()
            val op = SyncOperation(
                opId = nextOpId(),
                deviceId = preferences.deviceId(),
                timestamp = now,
                type = SyncOpType.PORTABLE_REPO_UPSERT,
                portableRepoUrl = cleanUrl,
                portableRepoName = name,
                portableRepoSigningKey = signingKeyHex,
                portableInstalledPlugins = installedPlugins?.takeIf { it.isNotEmpty() },
            )
            val key = "portable_repo:$cleanUrl"
            syncDb.recordEntityClock(key, now)
            syncDb.enqueueOutbox(entityKey = key, operation = op)
            _outboxChanged.tryEmit(Unit)
        }
    }

    fun recordPortableRepoDelete(indexUrl: String) {
        if (!isEnabled() || !preferences.syncPortableRepos.get()) return
        val cleanUrl = indexUrl.trim()
        if (cleanUrl.isEmpty()) return
        scope.launch {
            if (SyncApplyContext.isSuppressed()) return@launch
            val now = nowMs()
            syncDb.recordTombstone(cleanUrl, TombstoneKind.PORTABLE_REPO_DELETED, now)
            val op = SyncOperation(
                opId = nextOpId(),
                deviceId = preferences.deviceId(),
                timestamp = now,
                type = SyncOpType.PORTABLE_REPO_DELETE,
                portableRepoUrl = cleanUrl,
            )
            val key = "portable_repo_del:$cleanUrl"
            syncDb.recordEntityClock(key, now)
            syncDb.enqueueOutbox(entityKey = key, operation = op)
            _outboxChanged.tryEmit(Unit)
        }
    }

    suspend fun flushPending(notify: Boolean = true) {
        val drained = debounceMutex.withLock {
            val copy = pendingChapterOps.entries.map { it.key to it.value }
            pendingChapterOps.clear()
            copy
        }
        for ((key, pair) in drained) {
            pair.second.cancel()
            syncDb.recordEntityClock(key, pair.first.timestamp)
            syncDb.enqueueOutbox(entityKey = key, operation = pair.first)
        }
        if (notify && drained.isNotEmpty()) {
            _outboxChanged.tryEmit(Unit)
        }
    }

    private suspend fun flushChapterDebounce(key: String) {
        val entry = debounceMutex.withLock {
            pendingChapterOps.remove(key)
        } ?: return
        entry.second.cancel()
        syncDb.recordEntityClock(key, entry.first.timestamp)
        syncDb.enqueueOutbox(entityKey = key, operation = entry.first)
    }

    private fun chapterKey(source: Long, mangaUrl: String, chapterUrl: String): String =
        "chapter:$source|$mangaUrl|$chapterUrl"

    companion object {
        const val CHAPTER_PROGRESS_DEBOUNCE_MS = 2_500L

        fun Manga.toRef() = SyncMangaRef(source = source, url = url)

        fun Manga.toMeta(tracks: List<Track> = emptyList()) =
            CanonicalMetadataMapper.toMetadata(this, tracks)

        fun Chapter.toMeta() = SyncChapterMetadata(
            url = url,
            name = name,
            chapterNumber = chapterNumber,
            scanlator = scanlator,
            sourceOrder = sourceOrder,
        )

        fun Track.toSyncData() = mihon.sync.model.SyncTrackData(
            trackerId = trackerId,
            remoteId = remoteId,
            libraryId = libraryId,
            title = title,
            lastChapterRead = lastChapterRead,
            totalChapters = totalChapters,
            status = status,
            score = score,
            remoteUrl = remoteUrl,
            startDateMs = startDate?.toEpochMilliseconds(),
            finishDateMs = finishDate?.toEpochMilliseconds(),
            private = private,
        )
    }
}
