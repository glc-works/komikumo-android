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
import tachiyomi.data.DatabaseTransactionRunner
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
    val failedOps: Int = 0,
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
    private val transactionRunner: DatabaseTransactionRunner = DatabaseTransactionRunner.Passthrough,
) {
    private class ApplyCache(
        tombstones: Map<Pair<String, String>, Long>,
        entityClocks: Map<String, Long>,
    ) {
        val mangaByKey = hashMapOf<String, Manga>()
        val chapterByMangaAndUrl = hashMapOf<Pair<Long, String>, Chapter>()
        val preloadedChapterMangaIds = hashSetOf<Long>()
        val historyByMangaId = hashMapOf<Long, MutableMap<Long, tachiyomi.domain.history.model.History>>()
        val progressedMangaIds = linkedSetOf<Long>()
        val syncedMangaKeys = hashMapOf<String, Long>()
        val tombstones = HashMap(tombstones)
        val pendingTombstones = hashMapOf<Pair<String, TombstoneKind>, Long>()
        val entityClocks = HashMap(entityClocks)
        val pendingEntityClocks = hashMapOf<String, Long>()

        fun getTombstone(entityKey: String, kind: TombstoneKind): Long? =
            tombstones[entityKey to kind.wireName]

        fun recordTombstone(entityKey: String, kind: TombstoneKind, deletedAt: Long) {
            val mapKey = entityKey to kind.wireName
            val merged = maxOf(tombstones[mapKey] ?: Long.MIN_VALUE, deletedAt)
            tombstones[mapKey] = merged
            pendingTombstones[entityKey to kind] = merged
        }

        fun getEntityClock(entityKey: String): Long? = entityClocks[entityKey]

        fun recordEntityClock(entityKey: String, updatedAt: Long) {
            val merged = maxOf(entityClocks[entityKey] ?: Long.MIN_VALUE, updatedAt)
            entityClocks[entityKey] = merged
            pendingEntityClocks[entityKey] = merged
        }
    }

    suspend fun applyOperations(
        operations: List<SyncOperation>,
        protectedCategoryIds: Set<Long> = emptySet(),
        profileId: String = "default",
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = applyOperationsWithResult(
        operations = operations,
        protectedCategoryIds = protectedCategoryIds,
        profileId = profileId,
        onProgress = onProgress,
    ).appliedOps

    suspend fun applyOperationsWithResult(
        operations: List<SyncOperation>,
        protectedCategoryIds: Set<Long> = emptySet(),
        profileId: String = "default",
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): SyncApplyResult {
        if (operations.isEmpty()) return SyncApplyResult(0, emptySet(), 0)
        val alreadyApplied = syncDb.getAppliedOpIds(operations.map { it.opId }).toMutableSet()
        val pendingOps = operations.filter { it.opId !in alreadyApplied }.distinctBy { it.opId }
        if (pendingOps.isEmpty()) return SyncApplyResult(0, emptySet(), 0)

        var applied = 0
        var failed = 0
        val allProgressedMangaIds = linkedSetOf<Long>()
        var cache = ApplyCache(
            tombstones = syncDb.getAllTombstones(),
            entityClocks = syncDb.getAllEntityClocks(),
        )
        val applyNow = System.currentTimeMillis()

        SyncApplyContext.suppress {
            val total = pendingOps.size
            var processed = 0
            val useTransactions = transactionRunner !== DatabaseTransactionRunner.Passthrough

            for (batch in pendingOps.chunked(TRANSACTION_BATCH_SIZE)) {
                val batchAppliedIds = mutableListOf<String>()
                var usedBatchTx = false
                if (useTransactions && batch.size > 1) {
                    try {
                        transactionRunner.runInTransaction {
                            for (op in batch) {
                                applySingle(op, cache, protectedCategoryIds, profileId)
                                recordOpSyncedKeys(op, cache, applyNow)
                                batchAppliedIds += op.opId
                            }
                        }
                        usedBatchTx = true
                        applied += batchAppliedIds.size
                        processed += batch.size
                        allProgressedMangaIds += cache.progressedMangaIds
                        cache.progressedMangaIds.clear()
                        flushSyncDbState(cache, batchAppliedIds)
                        onProgress(processed, total)
                    } catch (e: Throwable) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        logcat(LogPriority.WARN, e) {
                            "Batched sync apply rolled back; retrying ${batch.size} ops individually"
                        }
                        // Rebuild cache from committed syncDb state so rolled-back mutations never leak.
                        cache = ApplyCache(
                            tombstones = syncDb.getAllTombstones(),
                            entityClocks = syncDb.getAllEntityClocks(),
                        )
                        batchAppliedIds.clear()
                    }
                }
                if (!usedBatchTx) {
                    for (op in batch) {
                        try {
                            applySingle(op, cache, protectedCategoryIds, profileId)
                            recordOpSyncedKeys(op, cache, applyNow)
                            batchAppliedIds += op.opId
                            applied++
                            if (batchAppliedIds.size >= APPLIED_FLUSH_BATCH_SIZE) {
                                flushSyncDbState(cache, batchAppliedIds)
                            }
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            failed++
                            logcat(LogPriority.ERROR, e) { "Failed to apply sync op ${op.opId} (${op.type})" }
                        }
                        processed++
                        if (processed % PROGRESS_STEP == 0 || processed == total) {
                            onProgress(processed, total)
                        }
                    }
                    allProgressedMangaIds += cache.progressedMangaIds
                    cache.progressedMangaIds.clear()
                    flushSyncDbState(cache, batchAppliedIds)
                }
            }
        }
        return SyncApplyResult(
            appliedOps = applied,
            progressedMangaIds = allProgressedMangaIds.toSet(),
            failedOps = failed,
        )
    }

    private fun recordOpSyncedKeys(op: SyncOperation, cache: ApplyCache, applyNow: Long) {
        op.manga?.key()?.let { key ->
            cache.syncedMangaKeys[key] = maxOf(cache.syncedMangaKeys[key] ?: 0L, applyNow)
        }
        op.targetManga?.key()?.let { key ->
            cache.syncedMangaKeys[key] = maxOf(cache.syncedMangaKeys[key] ?: 0L, applyNow)
        }
    }

    private suspend fun flushSyncDbState(cache: ApplyCache, newlyAppliedIds: MutableList<String>) {
        if (newlyAppliedIds.isNotEmpty()) {
            syncDb.markOpsApplied(newlyAppliedIds, System.currentTimeMillis())
            newlyAppliedIds.clear()
        }
        if (cache.pendingTombstones.isNotEmpty()) {
            syncDb.recordTombstonesBatch(
                cache.pendingTombstones.map { (k, ts) -> Triple(k.first, k.second, ts) },
            )
            cache.pendingTombstones.clear()
        }
        if (cache.pendingEntityClocks.isNotEmpty() || cache.syncedMangaKeys.isNotEmpty()) {
            val clockBatch = buildList {
                for ((key, ts) in cache.pendingEntityClocks) {
                    add(key to ts)
                }
                for ((key, ts) in cache.syncedMangaKeys) {
                    add("manga_synced:$key" to ts)
                }
            }
            if (clockBatch.isNotEmpty()) {
                syncDb.recordEntityClocksBatch(clockBatch)
            }
            cache.pendingEntityClocks.clear()
            cache.syncedMangaKeys.clear()
        }
    }

    private suspend fun applySingle(
        op: SyncOperation,
        cache: ApplyCache,
        protectedCategoryIds: Set<Long>,
        profileId: String,
    ) {
        when (op.type) {
            SyncOpType.HISTORY_UPSERT -> applyHistoryUpsert(op, cache)
            SyncOpType.HISTORY_DELETE -> applyHistoryDelete(op, cache)
            SyncOpType.HISTORY_CLEAR_ALL -> applyHistoryClearAll(op, cache)
            SyncOpType.CHAPTER_PROGRESS -> applyChapterProgress(op, cache)
            SyncOpType.MANGA_FAVORITE -> applyMangaFavorite(op, cache)
            SyncOpType.MANGA_CATEGORIES -> applyMangaCategories(op, cache, protectedCategoryIds)
            SyncOpType.CATEGORY_UPSERT -> applyCategoryUpsert(op, cache, protectedCategoryIds)
            SyncOpType.CATEGORY_DELETE -> applyCategoryDelete(op, cache, protectedCategoryIds)
            SyncOpType.CATEGORY_REORDER -> applyCategoryReorder(op, cache, protectedCategoryIds)
            SyncOpType.EXTENSION_STORE_UPSERT -> applyExtensionStoreUpsert(op, cache)
            SyncOpType.EXTENSION_STORE_DELETE -> applyExtensionStoreDelete(op, cache)
            SyncOpType.MANGA_MIGRATED -> applyMangaMigrated(op, cache, protectedCategoryIds)
            SyncOpType.WORK_MERGE -> applyWorkMergeOrSplit(op, cache, "work_merge")
            SyncOpType.WORK_SPLIT -> applyWorkMergeOrSplit(op, cache, "work_split")
            SyncOpType.TRACK_UPSERT -> applyTrackUpsert(op, cache)
            SyncOpType.TRACK_DELETE -> applyTrackDelete(op, cache)
            SyncOpType.PORTABLE_REPO_UPSERT -> applyPortableRepoUpsert(op, cache, profileId)
            SyncOpType.PORTABLE_REPO_DELETE -> applyPortableRepoDelete(op, cache, profileId)
        }
    }

    private fun applyWorkMergeOrSplit(op: SyncOperation, cache: ApplyCache, prefix: String) {
        val mangaKey = op.manga?.key() ?: op.sourceWorkId ?: return
        val clockKey = "$prefix:$mangaKey"
        val lastTs = cache.getEntityClock(clockKey)
        if (lastTs == null || op.timestamp >= lastTs) {
            cache.recordEntityClock(clockKey, op.timestamp)
        }
    }

    private suspend fun applyHistoryUpsert(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val chapterMeta = op.chapter ?: return
        val readAtMs = op.readAtMs ?: op.timestamp

        // Anti-zombie tombstone checks: clear-all, manga-level delete, chapter-level delete, or migration
        val globalClear = cache.getTombstone("*", TombstoneKind.HISTORY_ALL)
        if (globalClear != null && readAtMs <= globalClear) return
        val mangaDel = cache.getTombstone(mangaRef.key(), TombstoneKind.HISTORY_MANGA)
        if (mangaDel != null && readAtMs <= mangaDel) return
        val chapterDel = cache.getTombstone("${mangaRef.key()}|${chapterMeta.url}", TombstoneKind.HISTORY_CHAPTER)
        if (chapterDel != null && readAtMs <= chapterDel) return
        val migratedFrom = cache.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (migratedFrom != null && op.timestamp <= migratedFrom) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val chapter = ensureChapter(manga.id, chapterMeta, cache)
        val mangaHistoryMap = cache.historyByMangaId.getOrPut(manga.id) {
            historyRepository.getHistoryByMangaId(manga.id).associateBy { it.chapterId }.toMutableMap()
        }
        val existing = mangaHistoryMap[chapter.id]
        val existingReadAtMs = existing?.readAt?.toEpochMilliseconds() ?: Long.MIN_VALUE
        if (readAtMs < existingReadAtMs) return

        val existingDuration = existing?.readDuration ?: 0L
        val duration = maxOf(existingDuration, op.readDurationMs ?: 0L)
        if (existing != null && readAtMs == existingReadAtMs && duration == existingDuration) {
            return
        }
        // history.upsert adds sessionReadDuration to the stored read_duration on conflict.
        val durationDelta = (duration - existingDuration).coerceAtLeast(0L)
        val newReadAt = Instant.fromEpochMilliseconds(readAtMs)
        historyRepository.upsertHistory(
            HistoryUpdate(
                chapterId = chapter.id,
                readAt = newReadAt,
                sessionReadDuration = durationDelta,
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
            cache.recordTombstone("${mangaRef.key()}|${chapterMeta.url}", TombstoneKind.HISTORY_CHAPTER, op.timestamp)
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
            cache.recordTombstone(mangaRef.key(), TombstoneKind.HISTORY_MANGA, op.timestamp)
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
        val prev = cache.getTombstone("*", TombstoneKind.HISTORY_ALL)
        cache.recordTombstone("*", TombstoneKind.HISTORY_ALL, op.timestamp)
        if (prev == null || op.timestamp >= prev) {
            historyRepository.deleteAllHistory()
            cache.historyByMangaId.clear()
        }
    }

    private suspend fun applyChapterProgress(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val chapterMeta = op.chapter ?: return
        val migratedFrom = cache.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (migratedFrom != null && op.timestamp <= migratedFrom) return

        val clockKey = "chapter:${mangaRef.key()}|${chapterMeta.url}"
        val lastTs = cache.getEntityClock(clockKey)
        if (lastTs != null && op.timestamp < lastTs) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val chapter = ensureChapter(manga.id, chapterMeta, cache)
        val nextRead = op.read ?: chapter.read
        val nextBookmark = op.bookmark ?: chapter.bookmark
        val nextLastPage = op.lastPageRead ?: chapter.lastPageRead
        val unchanged =
            nextRead == chapter.read &&
                nextBookmark == chapter.bookmark &&
                nextLastPage == chapter.lastPageRead

        if (!unchanged) {
            val update = ChapterUpdate(chapter.id) {
                op.read?.let { read = it }
                op.bookmark?.let { bookmark = it }
                op.lastPageRead?.let { lastPageRead = it }
            }
            chapterRepository.update(update)
            if (op.read == true && !chapter.read) {
                cache.progressedMangaIds += manga.id
            }
            cache.chapterByMangaAndUrl[manga.id to chapterMeta.url] = chapter.copy(
                read = nextRead,
                bookmark = nextBookmark,
                lastPageRead = nextLastPage,
            )
        }
        cache.recordEntityClock(clockKey, op.timestamp)
    }

    private suspend fun applyMangaFavorite(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val favorite = op.favorite ?: return
        val migratedFrom = cache.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (favorite && migratedFrom != null && op.timestamp <= migratedFrom) return

        if (!favorite) {
            cache.recordTombstone(mangaRef.key(), TombstoneKind.MANGA_UNFAVORITE, op.timestamp)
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

        val unfavoriteAt = cache.getTombstone(mangaRef.key(), TombstoneKind.MANGA_UNFAVORITE)
        if (unfavoriteAt != null && op.timestamp <= unfavoriteAt) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val favInstant = Instant.fromEpochMilliseconds(op.favoriteAtMs ?: op.timestamp)
        if (!manga.favorite) {
            mangaRepository.update(MangaUpdate(manga.id) { favoriteAt = favInstant })
            cache.mangaByKey[mangaRef.key()] = manga.copy(favoriteAt = favInstant)
        }
    }

    private suspend fun applyMangaCategories(
        op: SyncOperation,
        cache: ApplyCache,
        protectedCategoryIds: Set<Long>,
    ) {
        val mangaRef = op.manga ?: return
        val names = op.categoryNames ?: return
        val migratedFrom = cache.getTombstone(mangaRef.key(), TombstoneKind.MANGA_MIGRATED_FROM)
        if (migratedFrom != null && op.timestamp <= migratedFrom) return

        val clockKey = "mcats:${mangaRef.key()}"
        val lastTs = cache.getEntityClock(clockKey)
        if (lastTs != null && op.timestamp < lastTs) return

        val manga = ensureManga(mangaRef, op.mangaMeta, cache)
        val categoryIds = resolveOrCreateCategoryIds(names, protectedCategoryIds)
        mangaRepository.setMangaCategories(manga.id, categoryIds)
        cache.recordEntityClock(clockKey, op.timestamp)
    }

    private suspend fun applyCategoryUpsert(
        op: SyncOperation,
        cache: ApplyCache,
        protectedCategoryIds: Set<Long>,
    ) {
        val name = op.categoryName?.takeIf { it.isNotBlank() } ?: return
        val deletedAt = cache.getTombstone(name, TombstoneKind.CATEGORY_DELETED)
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

    private suspend fun applyCategoryDelete(
        op: SyncOperation,
        cache: ApplyCache,
        protectedCategoryIds: Set<Long>,
    ) {
        val name = op.categoryName?.takeIf { it.isNotBlank() } ?: return
        val existing = categoryRepository.getAll().firstOrNull { it.name == name }
        if (existing != null && existing.id in protectedCategoryIds) return
        cache.recordTombstone(name, TombstoneKind.CATEGORY_DELETED, op.timestamp)
        if (existing != null && !existing.isSystemCategory) {
            categoryRepository.delete(existing.id)
        }
    }

    private suspend fun applyCategoryReorder(
        op: SyncOperation,
        cache: ApplyCache,
        protectedCategoryIds: Set<Long>,
    ) {
        val orderedNames = op.categoryNames ?: return
        val lastTs = cache.getEntityClock("cat_reorder")
        if (lastTs != null && op.timestamp < lastTs) return

        val all = categoryRepository.getAll().filterNot { it.isSystemCategory }
        val unprotected = all.filterNot { it.id in protectedCategoryIds }
        val byName = unprotected.associateBy { it.name }
        val reorderedUnprotected = buildList {
            orderedNames.forEach { name -> byName[name]?.let { add(it.id) } }
            unprotected.filter { it.id !in this }.forEach { add(it.id) }
        }
        val unprotectedIter = reorderedUnprotected.iterator()
        val orderedIds = all.map { cat ->
            if (cat.id in protectedCategoryIds) cat.id else unprotectedIter.next()
        }
        if (orderedIds.isNotEmpty()) {
            categoryRepository.updateAllOrders(orderedIds)
            cache.recordEntityClock("cat_reorder", op.timestamp)
        }
    }

    private suspend fun applyExtensionStoreUpsert(op: SyncOperation, cache: ApplyCache) {
        val url = op.extensionStoreUrl?.takeIf { it.isNotBlank() } ?: return
        val deletedAt = cache.getTombstone(url, TombstoneKind.EXTENSION_STORE_DELETED)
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

    private suspend fun applyExtensionStoreDelete(op: SyncOperation, cache: ApplyCache) {
        val url = op.extensionStoreUrl?.takeIf { it.isNotBlank() } ?: return
        cache.recordTombstone(url, TombstoneKind.EXTENSION_STORE_DELETED, op.timestamp)
        extensionStoreRepository.remove(url)
    }

    private suspend fun applyPortableRepoUpsert(op: SyncOperation, cache: ApplyCache, profileId: String) {
        val url = op.portableRepoUrl?.takeIf { it.isNotBlank() } ?: return
        val deletedAt = cache.getTombstone(url, TombstoneKind.PORTABLE_REPO_DELETED)
        if (deletedAt != null && op.timestamp <= deletedAt) return
        portableRepoSyncBridgeHolder.get()?.onRemoteRepoUpserted(
            profileId = profileId,
            repo = SyncedPortableRepo(
                indexUrl = url,
                name = op.portableRepoName ?: url,
                signingKeyHex = op.portableRepoSigningKey,
                installedPlugins = op.portableInstalledPlugins.orEmpty(),
            ),
        )
    }

    private suspend fun applyPortableRepoDelete(op: SyncOperation, cache: ApplyCache, profileId: String) {
        val url = op.portableRepoUrl?.takeIf { it.isNotBlank() } ?: return
        cache.recordTombstone(url, TombstoneKind.PORTABLE_REPO_DELETED, op.timestamp)
        portableRepoSyncBridgeHolder.get()?.onRemoteRepoDeleted(profileId = profileId, indexUrl = url)
    }

    /**
     * Atomically applies a remote source migration:
     * - Creates/updates the target manga and marks it favorite
     * - Applies categories, chapter read/bookmark/lastPageRead states, and reading history
     * - If `replaceOld == true`, un-favorites and resets history on the old source entry and records a
     *   `MANGA_MIGRATED_FROM` tombstone so stale ops from other devices never resurrect it as a zombie!
     */
    private suspend fun applyMangaMigrated(
        op: SyncOperation,
        cache: ApplyCache,
        protectedCategoryIds: Set<Long>,
    ) {
        val oldRef = op.manga ?: return
        val targetRef = op.targetManga ?: return
        val replaceOld = op.replaceOld ?: true

        val targetManga = ensureManga(targetRef, op.targetMangaMeta, cache)
        val targetUnfavAt = cache.getTombstone(targetRef.key(), TombstoneKind.MANGA_UNFAVORITE)
        if (targetUnfavAt == null || op.timestamp > targetUnfavAt) {
            val favInstant = Instant.fromEpochMilliseconds(op.favoriteAtMs ?: op.timestamp)
            mangaRepository.update(MangaUpdate(targetManga.id) { favoriteAt = favInstant })
            cache.mangaByKey[targetRef.key()] = targetManga.copy(favoriteAt = favInstant)
        }

        op.categoryNames?.takeIf { it.isNotEmpty() }?.let { names ->
            val ids = resolveOrCreateCategoryIds(names, protectedCategoryIds)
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
            cache.recordEntityClock("chapter:${targetRef.key()}|${state.chapter.url}", op.timestamp)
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
            cache.recordTombstone(oldRef.key(), TombstoneKind.MANGA_MIGRATED_FROM, op.timestamp)
            cache.recordTombstone(oldRef.key(), TombstoneKind.MANGA_UNFAVORITE, op.timestamp)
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
        val deletedAt = cache.getTombstone(tombstoneKey, TombstoneKind.TRACK_DELETED)
        if (deletedAt != null && op.timestamp <= deletedAt) return

        val clockKey = "track:$tombstoneKey"
        val lastTs = cache.getEntityClock(clockKey)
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
        cache.recordEntityClock(clockKey, op.timestamp)
    }

    private suspend fun applyTrackDelete(op: SyncOperation, cache: ApplyCache) {
        val mangaRef = op.manga ?: return
        val trackerId = op.trackerId ?: op.track?.trackerId ?: return
        val tombstoneKey = "${mangaRef.key()}|$trackerId"
        cache.recordTombstone(tombstoneKey, TombstoneKind.TRACK_DELETED, op.timestamp)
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
            status = tachiyomi.domain.manga.model.MangaStatus.fromCode((meta?.status ?: 0L).toInt()),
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
        if (cache.preloadedChapterMangaIds.add(mangaId)) {
            val bulk = runCatching { chapterRepository.getChapterByMangaId(mangaId) }.getOrDefault(emptyList())
            for (ch in bulk) {
                cache.chapterByMangaAndUrl[mangaId to ch.url] = ch
            }
            cache.chapterByMangaAndUrl[key]?.let { return it }
        }
        chapterRepository.getChapterByUrlAndMangaId(meta.url, mangaId)?.let {
            cache.chapterByMangaAndUrl[key] = it
            return it
        }
        val chapterNumberStr = meta.chapterNumber
            .takeIf { it >= 0.0 }
            ?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
            ?: Chapter.NAN
        val scanlatorList = meta.scanlator
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val stub = Chapter.create().copy(
            mangaId = mangaId,
            url = meta.url,
            name = meta.name.ifBlank { meta.url },
            number = chapterNumberStr,
            scanlators = scanlatorList,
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

    private suspend fun resolveOrCreateCategoryIds(
        names: List<String>,
        protectedCategoryIds: Set<Long> = emptySet(),
    ): List<Long> {
        if (names.isEmpty()) return emptyList()
        val allExisting = categoryRepository.getAll()
        val protectedNames = allExisting
            .filter { it.id in protectedCategoryIds }
            .mapTo(HashSet()) { it.name }
        var existing = allExisting
            .filterNot { it.id in protectedCategoryIds }
            .associateBy { it.name }
        val allowedNames = names.filter { it.isNotBlank() && it !in protectedNames }
        val missing = allowedNames.distinct().filter { it !in existing }
        if (missing.isNotEmpty()) {
            categoryRepository.insertAll(missing.map { NewCategory(name = it, flags = 0L) })
            existing = categoryRepository.getAll()
                .filterNot { it.id in protectedCategoryIds }
                .associateBy { it.name }
        }
        return allowedNames.mapNotNull { existing[it]?.id }.distinct()
    }

    companion object {
        private const val TRANSACTION_BATCH_SIZE = 250
        private const val APPLIED_FLUSH_BATCH_SIZE = 200
        private const val PROGRESS_STEP = 50
    }
}
