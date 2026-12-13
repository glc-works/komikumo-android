package mihon.sync.engine

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import logcat.LogPriority
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.sync.db.SyncStateDatabase
import mihon.sync.model.SyncChapterMetadata
import mihon.sync.model.SyncMangaMetadata
import mihon.sync.model.SyncMangaRef
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.model.TombstoneKind
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.model.NewCategory
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

data class SyncApplyResult(
    val appliedOps: Int,
    val progressedMangaIds: Set<Long>,
)

/**
 * Deterministic CRDT/LWW applier that merges incoming remote [SyncOperation]s into Mihon's local
 * repositories using lightweight metadata stubs (so history/progress renders immediately on new devices)
 * and anti-zombie tombstones (preventing deleted history, un-favorited entries, or migrated sources from
 * resurrecting on replay).
 */
@Inject
@SingleIn(AppScope::class)
class SyncApplier(
    private val syncDb: SyncStateDatabase,
    private val mangaRepository: MangaRepositoryImpl,
    private val chapterRepository: ChapterRepositoryImpl,
    private val historyRepository: HistoryRepositoryImpl,
    private val categoryRepository: CategoryRepositoryImpl,
    private val extensionStoreRepository: ExtensionStoreRepositoryImpl,
    private val trackRepository: TrackRepositoryImpl,
    private val portableRepoSyncBridgeHolder: PortableRepoSyncBridgeHolder = PortableRepoSyncBridgeHolder(),
) {
    private class ApplyCache {
        val mangaByKey = hashMapOf<String, Manga>()
        val chapterByMangaAndUrl = hashMapOf<Pair<Long, String>, Chapter>()
        val historyByMangaId = hashMapOf<Long, MutableMap<Long, tachiyomi.domain.history.model.History>>()
        val progressedMangaIds = linkedSetOf<Long>()
        val syncedMangaKeys = hashMapOf<String, Long>()
    }

    suspend fun applyOperations(
        operations: List<SyncOperation>,
        protectedCategoryIds: Set<Long> = emptySet(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = applyOperationsWithResult(
        operations = operations,
        protectedCategoryIds = protectedCategoryIds,
        onProgress = onProgress,
    ).appliedOps

    suspend fun applyOperationsWithResult(
        operations: List<SyncOperation>,
        protectedCategoryIds: Set<Long> = emptySet(),
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): SyncApplyResult {
        if (operations.isEmpty()) return SyncApplyResult(0, emptySet())
        val alreadyApplied = syncDb.getAppliedOpIds(operations.map { it.opId }).toMutableSet()
        val pendingOps = operations.filter { it.opId !in alreadyApplied }
        if (pendingOps.isEmpty()) return SyncApplyResult(0, emptySet())

        var applied = 0
        val newlyAppliedIds = mutableListOf<String>()
        val cache = ApplyCache()
        val applyNow = System.currentTimeMillis()

        SyncApplyContext.suppress {
            val total = pendingOps.size
            pendingOps.forEachIndexed { index, op ->
                if (!alreadyApplied.add(op.opId)) return@forEachIndexed
                try {
                    applySingle(op, cache, protectedCategoryIds)
                    op.manga?.key()?.let { key ->
                        cache.syncedMangaKeys[key] = maxOf(cache.syncedMangaKeys[key] ?: 0L, applyNow)
                    }
                    op.targetManga?.key()?.let { key ->
                        cache.syncedMangaKeys[key] = maxOf(cache.syncedMangaKeys[key] ?: 0L, applyNow)
                    }
                    newlyAppliedIds += op.opId
                    applied++
                    if (newlyAppliedIds.size >= APPLIED_FLUSH_BATCH_SIZE) {
                        syncDb.markOpsApplied(newlyAppliedIds, System.currentTimeMillis())
                        newlyAppliedIds.clear()
                    }
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Failed to apply sync op ${op.opId} (${op.type})" }
                }
                val done = index + 1
                if (done % PROGRESS_STEP == 0 || done == total) {
                    onProgress(done, total)
                }
            }
            if (newlyAppliedIds.isNotEmpty()) {
                syncDb.markOpsApplied(newlyAppliedIds, System.currentTimeMillis())
                newlyAppliedIds.clear()
            }
            if (cache.syncedMangaKeys.isNotEmpty()) {
                syncDb.recordEntityClocksBatch(
                    cache.syncedMangaKeys.map { (key, ts) -> "manga_synced:$key" to ts },
                )
            }
        }
        return SyncApplyResult(
            appliedOps = applied,
            progressedMangaIds = cache.progressedMangaIds.toSet(),
        )
    }

    private suspend fun applySingle(
        op: SyncOperation,
        cache: ApplyCache,
        protectedCategoryIds: Set<Long>,
    ) {
        when (op.type) {
            SyncOpType.HISTORY_UPSERT -> applyHistoryUpsert(op, cache)
            SyncOpType.HISTORY_DELETE -> applyHistoryDelete(op, cache)
            SyncOpType.HISTORY_CLEAR_ALL -> applyHistoryClearAll(op, cache)
            SyncOpType.CHAPTER_PROGRESS -> applyChapterProgress(op, cache)
            SyncOpType.MANGA_FAVORITE -> applyMangaFavorite(op, cache)
            SyncOpType.MANGA_CATEGORIES -> applyMangaCategories(op, cache)
            SyncOpType.CATEGORY_UPSERT -> applyCategoryUpsert(op, protectedCategoryIds)
            SyncOpType.CATEGORY_DELETE -> applyCategoryDelete(op, protectedCategoryIds)
            SyncOpType.CATEGORY_REORDER -> applyCategoryReorder(op)
            SyncOpType.EXTENSION_STORE_UPSERT -> applyExtensionStoreUpsert(op)
            SyncOpType.EXTENSION_STORE_DELETE -> applyExtensionStoreDelete(op)
            SyncOpType.MANGA_MIGRATED -> applyMangaMigrated(op, cache)
            SyncOpType.WORK_MERGE -> applyWorkMergeOrSplit(op, "work_merge")
            SyncOpType.WORK_SPLIT -> applyWorkMergeOrSplit(op, "work_split")
            SyncOpType.TRACK_UPSERT -> applyTrackUpsert(op, cache)
            SyncOpType.TRACK_DELETE -> applyTrackDelete(op, cache)
            SyncOpType.PORTABLE_REPO_UPSERT -> applyPortableRepoUpsert(op)
            SyncOpType.PORTABLE_REPO_DELETE -> applyPortableRepoDelete(op)
        }
    }

    private suspend fun applyWorkMergeOrSplit(op: SyncOperation, prefix: String) {
        val mangaKey = op.manga?.key() ?: op.sourceWorkId ?: return
        val clockKey = "$prefix:$mangaKey"
        val lastTs = syncDb.getEntityClock(clockKey)
        if (lastTs == null || op.timestamp >= lastTs) {
            syncDb.recordEntityClock(clockKey, op.timestamp)
        }
    }

    private suspend fun applyHistoryUpsert(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val chapterMeta = op.chapter ?: return
        val readAtMs = op.readAtMs ?: op.timestamp

        // Anti-zombie tombstone checks: clear-all, manga-level delete, chapter-level delete, or migration
        val globalClear = syncDb.getTombstone("*", TombstoneKind.HISTORY_ALL)
        if (globalClear != null && readAtMs <= globalClear) return
        val mangaDel = syncDb.getTombstone(mangaRef.key(), TombstoneKind.HISTORY_MANGA)
        if (mangaDel != null && readAtMs <= mangaDel) return
        val chapterDel = syncDb.getTombstone("${mangaRef.key()}|${chapterMeta.url}", TombstoneKind.HISTORY_CHAPTER)
        if (chapterDel != null && readAtMs <= chapterDel) return
        val migratedFrom = syncDb.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (migratedFrom != null && op.timestamp <= migratedFrom) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val chapter = ensureChapter(manga.id, chapterMeta, cache)
        val mangaHistoryMap = cache.historyByMangaId.getOrPut(manga.id) {
            historyRepository.getHistoryByMangaId(manga.id).associateBy { it.chapterId }.toMutableMap()
        }
        val existing = mangaHistoryMap[chapter.id]
        val existingReadAtMs = existing?.readAt?.toEpochMilliseconds() ?: Long.MIN_VALUE
        if (readAtMs < existingReadAtMs) return

        val duration = maxOf(existing?.readDuration ?: 0L, op.readDurationMs ?: 0L)
        val newReadAt = Instant.fromEpochMilliseconds(readAtMs)
        historyRepository.upsertHistory(
            HistoryUpdate(
                chapterId = chapter.id,
                readAt = newReadAt,
                sessionReadDuration = duration,
            ),
        )
        mangaHistoryMap[chapter.id] = existing?.copy(
            readAt = newReadAt,
            readDuration = duration,
        ) ?: tachiyomi.domain.history.model.History(
            id = 0L,
            chapterId = chapter.id,
            readAt = newReadAt,
            readDuration = duration,
        )
    }

    private suspend fun applyHistoryDelete(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val manga = cache.mangaByKey[mangaRef.key()]
            ?: mangaRepository.getMangaByUrlAndSourceId(mangaRef.url, mangaRef.source)?.also {
                cache.mangaByKey[mangaRef.key()] = it
            }
        val chapterMeta = op.chapter
        if (chapterMeta != null) {
            syncDb.recordTombstone("${mangaRef.key()}|${chapterMeta.url}", TombstoneKind.HISTORY_CHAPTER, op.timestamp)
            if (manga != null) {
                val chapter = cache.chapterByMangaAndUrl[manga.id to chapterMeta.url]
                    ?: chapterRepository.getChapterByUrlAndMangaId(chapterMeta.url, manga.id)?.also {
                        cache.chapterByMangaAndUrl[manga.id to chapterMeta.url] = it
                    }
                    ?: return
                val history = historyRepository.getHistoryByMangaId(manga.id).firstOrNull { it.chapterId == chapter.id }
                if (history != null && (history.readAt?.toEpochMilliseconds() ?: 0L) <= op.timestamp) {
                    historyRepository.resetHistory(history.id)
                    cache.historyByMangaId.remove(manga.id)
                }
            }
        } else {
            syncDb.recordTombstone(mangaRef.key(), TombstoneKind.HISTORY_MANGA, op.timestamp)
            if (manga != null) {
                val histories = historyRepository.getHistoryByMangaId(manga.id)
                val latestLocal = histories.mapNotNull { it.readAt?.toEpochMilliseconds() }.maxOrNull() ?: 0L
                if (latestLocal <= op.timestamp) {
                    historyRepository.resetHistoryByMangaId(manga.id)
                    cache.historyByMangaId.remove(manga.id)
                }
            }
        }
    }

    private suspend fun applyHistoryClearAll(op: SyncOperation, cache: ApplyCache) {
        val prev = syncDb.getTombstone("*", TombstoneKind.HISTORY_ALL)
        syncDb.recordTombstone("*", TombstoneKind.HISTORY_ALL, op.timestamp)
        if (prev == null || op.timestamp >= prev) {
            historyRepository.deleteAllHistory()
            cache.historyByMangaId.clear()
        }
    }

    private suspend fun applyChapterProgress(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val chapterMeta = op.chapter ?: return
        val migratedFrom = syncDb.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (migratedFrom != null && op.timestamp <= migratedFrom) return

        val clockKey = "chapter:${mangaRef.key()}|${chapterMeta.url}"
        val lastTs = syncDb.getEntityClock(clockKey)
        if (lastTs != null && op.timestamp < lastTs) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val chapter = ensureChapter(manga.id, chapterMeta, cache)
        val update = ChapterUpdate(chapter.id) {
            op.read?.let { read = it }
            op.bookmark?.let { bookmark = it }
            op.lastPageRead?.let { lastPageRead = it }
        }
        chapterRepository.update(update)
        if (op.read == true && !chapter.read) {
            cache.progressedMangaIds += manga.id
            cache.chapterByMangaAndUrl[manga.id to chapterMeta.url] = chapter.copy(read = true)
        }
        syncDb.recordEntityClock(clockKey, op.timestamp)
    }

    private suspend fun applyMangaFavorite(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val favorite = op.favorite ?: return
        val migratedFrom = syncDb.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (favorite && migratedFrom != null && op.timestamp <= migratedFrom) return

        if (!favorite) {
            syncDb.recordTombstone(mangaRef.key(), TombstoneKind.MANGA_UNFAVORITE, op.timestamp)
            val existing = cache.mangaByKey[mangaRef.key()]
                ?: mangaRepository.getMangaByUrlAndSourceId(mangaRef.url, mangaRef.source)?.also {
                    cache.mangaByKey[mangaRef.key()] = it
                }
                ?: return
            val existingFavAt = existing.favoriteAt?.toEpochMilliseconds() ?: 0L
            if (existing.favorite && existingFavAt <= op.timestamp) {
                mangaRepository.update(MangaUpdate(existing.id) { favoriteAt = null })
                cache.mangaByKey[mangaRef.key()] = existing.copy(favoriteAt = null)
            }
            return
        }

        val unfavoriteAt = syncDb.getTombstone(mangaRef.key(), TombstoneKind.MANGA_UNFAVORITE)
        if (unfavoriteAt != null && op.timestamp <= unfavoriteAt) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val favInstant = Instant.fromEpochMilliseconds(op.favoriteAtMs ?: op.timestamp)
        if (!manga.favorite) {
            mangaRepository.update(MangaUpdate(manga.id) { favoriteAt = favInstant })
            cache.mangaByKey[mangaRef.key()] = manga.copy(favoriteAt = favInstant)
        }
    }

    private suspend fun applyMangaCategories(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val names = op.categoryNames ?: return
        val migratedFrom = syncDb.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (migratedFrom != null && op.timestamp <= migratedFrom) return

        val clockKey = "mcats:${mangaRef.key()}"
        val lastTs = syncDb.getEntityClock(clockKey)
        if (lastTs != null && op.timestamp < lastTs) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val categoryIds = resolveOrCreateCategoryIds(names)
        mangaRepository.setMangaCategories(manga.id, categoryIds)
        syncDb.recordEntityClock(clockKey, op.timestamp)
    }

    private suspend fun applyCategoryUpsert(op: SyncOperation, protectedCategoryIds: Set<Long>) {
        val name = op.categoryName?.takeIf { it.isNotBlank() } ?: return
        val deletedAt = syncDb.getTombstone(name, TombstoneKind.CATEGORY_DELETED)
        if (deletedAt != null && op.timestamp <= deletedAt) return

        val all = categoryRepository.getAll()
        val prevName = op.previousCategoryName
        val existingByPrev = prevName?.let { p -> all.firstOrNull { it.name == p } }
        val existingByName = all.firstOrNull { it.name == name }

        when {
            existingByPrev != null && existingByName == null -> {
                if (existingByPrev.id in protectedCategoryIds) return
                categoryRepository.updateName(existingByPrev.id, name)
                op.categoryFlags?.let { categoryRepository.updateFlags(existingByPrev.id, it) }
            }
            existingByName != null -> {
                if (existingByName.id in protectedCategoryIds) return
                op.categoryFlags?.let { categoryRepository.updateFlags(existingByName.id, it) }
            }
            else -> {
                categoryRepository.insert(NewCategory(name = name, flags = op.categoryFlags ?: 0L))
            }
        }
    }

    private suspend fun applyCategoryDelete(op: SyncOperation, protectedCategoryIds: Set<Long>) {
        val name = op.categoryName?.takeIf { it.isNotBlank() } ?: return
        val existing = categoryRepository.getAll().firstOrNull { it.name == name }
        if (existing != null && existing.id in protectedCategoryIds) return
        syncDb.recordTombstone(name, TombstoneKind.CATEGORY_DELETED, op.timestamp)
        if (existing != null && !existing.isSystemCategory) {
            categoryRepository.delete(existing.id)
        }
    }

    private suspend fun applyCategoryReorder(op: SyncOperation) {
        val orderedNames = op.categoryNames ?: return
        val lastTs = syncDb.getEntityClock("cat_reorder")
        if (lastTs != null && op.timestamp < lastTs) return

        val all = categoryRepository.getAll().filterNot { it.isSystemCategory }
        val byName = all.associateBy { it.name }
        val orderedIds = buildList {
            orderedNames.forEach { name -> byName[name]?.let { add(it.id) } }
            all.filter { it.id !in this }.forEach { add(it.id) }
        }
        if (orderedIds.isNotEmpty()) {
            categoryRepository.updateAllOrders(orderedIds)
            syncDb.recordEntityClock("cat_reorder", op.timestamp)
        }
    }

    private suspend fun applyExtensionStoreUpsert(op: SyncOperation) {
        val url = op.extensionStoreUrl?.takeIf { it.isNotBlank() } ?: return
        val deletedAt = syncDb.getTombstone(url, TombstoneKind.EXTENSION_STORE_DELETED)
        if (deletedAt != null && op.timestamp <= deletedAt) return

        val existing = extensionStoreRepository.getAll().any { it.indexUrl == url }
        if (!existing) {
            val inserted = extensionStoreRepository.insert(url)
            if (inserted.isFailure) {
                // Offline fallback so the store URL is still preserved locally until next refresh.
                extensionStoreRepository.insertFromPreference(url, op.extensionStoreName ?: url)
            }
        }
    }

    private suspend fun applyExtensionStoreDelete(op: SyncOperation) {
        val url = op.extensionStoreUrl?.takeIf { it.isNotBlank() } ?: return
        syncDb.recordTombstone(url, TombstoneKind.EXTENSION_STORE_DELETED, op.timestamp)
        extensionStoreRepository.remove(url)
    }

    private suspend fun applyPortableRepoUpsert(op: SyncOperation) {
        val url = op.portableRepoUrl?.takeIf { it.isNotBlank() } ?: return
        val deletedAt = syncDb.getTombstone(url, TombstoneKind.PORTABLE_REPO_DELETED)
        if (deletedAt != null && op.timestamp <= deletedAt) return
        portableRepoSyncBridgeHolder.get()?.onRemoteRepoUpserted(
            SyncedPortableRepo(
                indexUrl = url,
                name = op.portableRepoName ?: url,
                signingKeyHex = op.portableRepoSigningKey,
                installedPlugins = op.portableInstalledPlugins.orEmpty(),
            ),
        )
    }

    private suspend fun applyPortableRepoDelete(op: SyncOperation) {
        val url = op.portableRepoUrl?.takeIf { it.isNotBlank() } ?: return
        syncDb.recordTombstone(url, TombstoneKind.PORTABLE_REPO_DELETED, op.timestamp)
        portableRepoSyncBridgeHolder.get()?.onRemoteRepoDeleted(url)
    }

    /**
     * Atomically applies a remote source migration:
     * - Creates/updates the target manga and marks it favorite
     * - Applies categories, chapter read/bookmark/lastPageRead states, and reading history
     * - If `replaceOld == true`, un-favorites and resets history on the old source entry and records a
     *   `MANGA_MIGRATED_FROM` tombstone so stale ops from other devices never resurrect it as a zombie!
     */
    private suspend fun applyMangaMigrated(op: SyncOperation, cache: ApplyCache) {
        val oldRef = op.manga ?: return
        val targetRef = op.targetManga ?: return
        val replaceOld = op.replaceOld ?: true

        val targetManga = ensureManga(targetRef, op.targetMangaMeta, cache)
        val targetUnfavAt = syncDb.getTombstone(targetRef.key(), TombstoneKind.MANGA_UNFAVORITE)
        if (targetUnfavAt == null || op.timestamp > targetUnfavAt) {
            val favInstant = Instant.fromEpochMilliseconds(op.favoriteAtMs ?: op.timestamp)
            mangaRepository.update(MangaUpdate(targetManga.id) { favoriteAt = favInstant })
            cache.mangaByKey[targetRef.key()] = targetManga.copy(favoriteAt = favInstant)
        }

        op.categoryNames?.takeIf { it.isNotEmpty() }?.let { names ->
            val ids = resolveOrCreateCategoryIds(names)
            mangaRepository.setMangaCategories(targetManga.id, ids)
        }

        op.migratedChapters.orEmpty().forEach { state ->
            val chapter = ensureChapter(targetManga.id, state.chapter, cache)
            chapterRepository.update(
                ChapterUpdate(chapter.id) {
                    read = state.read
                    bookmark = state.bookmark
                    lastPageRead = state.lastPageRead
                    if (state.dateFetchMs > 0L) {
                        dateFetch = Instant.fromEpochMilliseconds(state.dateFetchMs)
                    }
                },
            )
            syncDb.recordEntityClock("chapter:${targetRef.key()}|${state.chapter.url}", op.timestamp)
            if (state.read) {
                cache.progressedMangaIds += targetManga.id
            }
            state.readAtMs?.let { readAtMs ->
                historyRepository.upsertHistory(
                    HistoryUpdate(
                        chapterId = chapter.id,
                        readAt = Instant.fromEpochMilliseconds(readAtMs),
                        sessionReadDuration = state.readDurationMs,
                    ),
                )
                cache.historyByMangaId.remove(targetManga.id)
            }
        }

        if (replaceOld) {
            syncDb.recordTombstone(oldRef.key(), TombstoneKind.MANGA_MIGRATED_FROM, op.timestamp)
            syncDb.recordTombstone(oldRef.key(), TombstoneKind.MANGA_UNFAVORITE, op.timestamp)
            val oldManga = cache.mangaByKey[oldRef.key()]
                ?: mangaRepository.getMangaByUrlAndSourceId(oldRef.url, oldRef.source)
            if (oldManga != null) {
                if (oldManga.favorite) {
                    mangaRepository.update(MangaUpdate(oldManga.id) { favoriteAt = null })
                    cache.mangaByKey[oldRef.key()] = oldManga.copy(favoriteAt = null)
                }
                historyRepository.resetHistoryByMangaId(oldManga.id)
                cache.historyByMangaId.remove(oldManga.id)
            }
        }
    }

    private suspend fun applyTrackUpsert(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val trackData = op.track ?: return
        val tombstoneKey = "${mangaRef.key()}|${trackData.trackerId}"
        val deletedAt = syncDb.getTombstone(tombstoneKey, TombstoneKind.TRACK_DELETED)
        if (deletedAt != null && op.timestamp <= deletedAt) return

        val clockKey = "track:$tombstoneKey"
        val lastTs = syncDb.getEntityClock(clockKey)
        if (lastTs != null && op.timestamp < lastTs) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val existing = runCatching {
            trackRepository.getTracksByMangaId(manga.id)
        }.getOrDefault(emptyList()).firstOrNull { it.trackerId == trackData.trackerId }

        val mergedChapter = if (existing != null && existing.remoteId == trackData.remoteId) {
            maxOf(existing.lastChapterRead, trackData.lastChapterRead)
        } else {
            trackData.lastChapterRead
        }
        val merged = Track(
            id = existing?.id ?: -1L,
            mangaId = manga.id,
            trackerId = trackData.trackerId,
            remoteId = trackData.remoteId,
            libraryId = trackData.libraryId ?: existing?.libraryId,
            title = trackData.title.ifBlank { existing?.title ?: manga.title },
            lastChapterRead = mergedChapter,
            totalChapters = maxOf(existing?.totalChapters ?: 0L, trackData.totalChapters),
            status = trackData.status,
            score = trackData.score,
            remoteUrl = trackData.remoteUrl.ifBlank { existing?.remoteUrl.orEmpty() },
            startDate = trackData.startDateMs?.let { Instant.fromEpochMilliseconds(it) } ?: existing?.startDate,
            finishDate = trackData.finishDateMs?.let { Instant.fromEpochMilliseconds(it) } ?: existing?.finishDate,
            private = trackData.private,
        )
        trackRepository.upsert(merged)
        syncDb.recordEntityClock(clockKey, op.timestamp)
    }

    private suspend fun applyTrackDelete(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val trackerId = op.trackerId ?: op.track?.trackerId ?: return
        val tombstoneKey = "${mangaRef.key()}|$trackerId"
        syncDb.recordTombstone(tombstoneKey, TombstoneKind.TRACK_DELETED, op.timestamp)
        val manga = cache.mangaByKey[mangaRef.key()]
            ?: mangaRepository.getMangaByUrlAndSourceId(mangaRef.url, mangaRef.source)?.also {
                cache.mangaByKey[mangaRef.key()] = it
            }
            ?: return
        trackRepository.delete(manga.id, trackerId)
    }

    private suspend fun ensureManga(ref: SyncMangaRef, meta: SyncMangaMetadata?, cache: ApplyCache): Manga {
        cache.mangaByKey[ref.key()]?.let { return it }
        mangaRepository.getMangaByUrlAndSourceId(ref.url, ref.source)?.let {
            cache.mangaByKey[ref.key()] = it
            return it
        }
        val stub = Manga.create().copy(
            source = ref.source,
            url = ref.url,
            title = meta?.title?.ifBlank { ref.url } ?: ref.url,
            thumbnailUrl = meta?.thumbnailUrl,
            author = meta?.author,
            artist = meta?.artist,
            status = meta?.status ?: 0L,
            initialized = false,
        )
        val created = mangaRepository.insertNetworkManga(listOf(stub)).firstOrNull()
            ?: mangaRepository.getMangaByUrlAndSourceId(ref.url, ref.source)
            ?: error("Failed to insert manga stub for ${ref.key()}")
        cache.mangaByKey[ref.key()] = created
        return created
    }

    private suspend fun ensureChapter(mangaId: Long, meta: SyncChapterMetadata, cache: ApplyCache): Chapter {
        val key = mangaId to meta.url
        cache.chapterByMangaAndUrl[key]?.let { return it }
        chapterRepository.getChapterByUrlAndMangaId(meta.url, mangaId)?.let {
            cache.chapterByMangaAndUrl[key] = it
            return it
        }
        val stub = Chapter.create().copy(
            mangaId = mangaId,
            url = meta.url,
            name = meta.name.ifBlank { meta.url },
            chapterNumber = meta.chapterNumber,
            scanlator = meta.scanlator,
            sourceOrder = meta.sourceOrder,
        )
        chapterRepository.updateFromRemote(
            removedIds = emptyList(),
            added = listOf(stub),
            updated = emptyList(),
        )
        val created = chapterRepository.getChapterByUrlAndMangaId(meta.url, mangaId)
            ?: error("Failed to insert chapter stub ${meta.url} for manga $mangaId")
        cache.chapterByMangaAndUrl[key] = created
        return created
    }

    private suspend fun resolveOrCreateCategoryIds(names: List<String>): List<Long> {
        if (names.isEmpty()) return emptyList()
        var existing = categoryRepository.getAll().associateBy { it.name }
        val missing = names.distinct().filter { it.isNotBlank() && it !in existing }
        if (missing.isNotEmpty()) {
            categoryRepository.insertAll(missing.map { NewCategory(name = it, flags = 0L) })
            existing = categoryRepository.getAll().associateBy { it.name }
        }
        return names.mapNotNull { existing[it]?.id }.distinct()
    }

    companion object {
        private const val APPLIED_FLUSH_BATCH_SIZE = 200
        private const val PROGRESS_STEP = 25
    }
}
