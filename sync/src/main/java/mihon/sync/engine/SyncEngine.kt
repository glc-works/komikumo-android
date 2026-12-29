package mihon.sync.engine

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.sync.config.SyncPreferences
import mihon.sync.crypto.E2ePassphraseRequiredException
import mihon.sync.crypto.SyncE2eCipher
import mihon.sync.db.FailedPeerFile
import mihon.sync.db.SyncStateDatabase
import mihon.sync.engine.SyncEventRecorder.Companion.toMeta
import mihon.sync.engine.SyncEventRecorder.Companion.toRef
import mihon.sync.engine.SyncEventRecorder.Companion.toSyncData
import mihon.sync.model.DeviceHead
import mihon.sync.model.OpFileEntry
import mihon.sync.model.SyncInstalledExtension
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.model.TombstoneKind
import mihon.sync.remote.SyncRemoteException
import mihon.sync.remote.SyncRemoteStorage
import mihon.sync.remote.SyncStorageFactory
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.model.NewCategory
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.util.UUID

data class SyncCycleResult(
    val pushedOps: Int,
    val pulledOps: Int,
    val compacted: Boolean,
    val progressedMangaIds: Set<Long> = emptySet(),
)

/** Everything readable was synced, but some peer files couldn't be read and will be retried on the next sync. */
class SyncIncompleteException(
    message: String,
    val progressedMangaIds: Set<Long>,
) : Exception(message)

/**
 * Zero-server per-device delta log sync engine.
 *
 * Remote layout under `<prefix>/`:
 * ```
 * devices/<device_id>/head.json
 * devices/<device_id>/ops/<startSeq>-<endSeq>.jsonl.gz
 * devices/<device_id>/snapshot-<snapshotSeq>.jsonl.gz
 * ```
 * Custom private profiles sync under `profiles/<profile_id>/devices/<device_id>/` and optionally encrypt
 * payloads with [SyncE2eCipher] (`.jsonl.gz.mse2`).
 */
@Inject
@SingleIn(AppScope::class)
class SyncEngine(
    private val syncDb: SyncStateDatabase,
    private val preferences: SyncPreferences,
    private val storageFactory: SyncStorageFactory,
    private val eventRecorder: SyncEventRecorder,
    private val applier: SyncApplier,
    private val json: Json,
    private val mangaRepository: MangaRepositoryImpl,
    private val chapterRepository: ChapterRepositoryImpl,
    private val historyRepository: HistoryRepositoryImpl,
    private val categoryRepository: CategoryRepositoryImpl,
    private val extensionStoreRepository: ExtensionStoreRepositoryImpl,
    private val trackRepository: TrackRepositoryImpl,
    private val installedExtensionsProvider: InstalledExtensionsProvider,
    private val profileScopeHolder: SyncProfileScopeHolder = SyncProfileScopeHolder(),
    private val portableRepoSyncBridgeHolder: PortableRepoSyncBridgeHolder = PortableRepoSyncBridgeHolder(),
) {
    private val syncMutex = Mutex()

    /** What this process already published per profile, so it is sent once per app start and after each change. */
    private val publishedProfiles = mutableMapOf<String, Any>()

    private data class PullResult(
        val appliedOps: Int,
        val cryptoErrors: List<String>,
        val failedFileCounts: Map<String, Int>,
        val progressedMangaIds: Set<Long> = emptySet(),
    )

    suspend fun syncNow(
        storageOverride: SyncRemoteStorage? = null,
        scopeOverride: SyncProfileScope? = null,
        onProgress: (String) -> Unit = {},
    ): SyncCycleResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                val storage = storageOverride ?: storageFactory.currentStorage()
                    ?: error("Sync storage is not configured")

                val scope = scopeOverride ?: profileScopeHolder.currentScope()
                if (!scope.isDefault) {
                    eventRecorder.flushPending(notify = false)
                    val pullResult = pullPeers(storage, scope, onProgress)
                    val pushScope = if (scopeOverride != null) {
                        scope
                    } else {
                        val refreshedScope = profileScopeHolder.currentScope()
                        if (refreshedScope.profileId == scope.profileId) refreshedScope else scope
                    }
                    val pushed = pushCustomProfileSnapshot(storage, pushScope, onProgress)
                    publishProfileInfo(storage, pushScope)
                    pullResult.throwIfIncomplete()
                    preferences.lastSyncAtMs.set(System.currentTimeMillis())
                    return@withLock SyncCycleResult(
                        pushedOps = pushed,
                        pulledOps = pullResult.appliedOps,
                        compacted = pushed > 0,
                        progressedMangaIds = pullResult.progressedMangaIds,
                    )
                }

                eventRecorder.flushPending(notify = false)

                // First-time connect: pull peers first, then seed existing local library/history/repos once.
                val needsBootstrap = syncDb.getMeta(SyncStateDatabase.META_BOOTSTRAPPED) != "1"
                val pullResult = pullPeers(storage, scope, onProgress)
                if (needsBootstrap) {
                    val seedScope = if (scopeOverride != null) {
                        scope
                    } else {
                        scope.copy(
                            claimedCustomCategoryIds = profileScopeHolder.currentScope().claimedCustomCategoryIds,
                        )
                    }
                    seedLocalSnapshotToOutbox(seedScope, onProgress)
                    syncDb.setMeta(SyncStateDatabase.META_BOOTSTRAPPED, "1")
                }

                val pushScope = if (scopeOverride != null) {
                    scope
                } else {
                    scope.copy(
                        claimedCustomCategoryIds = profileScopeHolder.currentScope().claimedCustomCategoryIds,
                    )
                }
                val installedExtensions = loadInstalledExtensions()
                val (pushedOps, compacted) = pushLocalOutbox(storage, pushScope, installedExtensions, onProgress)
                publishInstalledExtensionsIfChanged(storage, pushScope, installedExtensions)
                pullResult.throwIfIncomplete()
                preferences.lastSyncAtMs.set(System.currentTimeMillis())

                SyncCycleResult(
                    pushedOps = pushedOps,
                    pulledOps = pullResult.appliedOps,
                    compacted = compacted,
                    progressedMangaIds = pullResult.progressedMangaIds,
                )
            }
        }

    private suspend fun publishProfileInfo(storage: SyncRemoteStorage, scope: SyncProfileScope) {
        val passphrase = scope.e2ePassphrase?.takeIf { it.isNotEmpty() }
        if (passphrase == null && scope.e2eDisabledAtMs == null) return
        val info = PrivateProfileInfo(scope.profileId, scope.displayName, scope.isNsfwVault, scope.isHidden)
        val state = Triple(storage, passphrase, info)
        if (publishedProfiles[scope.profileId] == state) return
        try {
            val directory = PrivateProfileDirectory(storage)
            if (passphrase != null) directory.publish(info, passphrase) else directory.remove(scope.profileId)
            publishedProfiles[scope.profileId] = state
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The library itself did sync. The next sync tries this again.
            logcat(LogPriority.WARN, e) { "Failed to update private profile info" }
        }
    }

    private fun PullResult.throwIfIncomplete() {
        if (cryptoErrors.isNotEmpty()) {
            throw E2ePassphraseRequiredException(cryptoErrors.joinToString("; "))
        }
        if (failedFileCounts.isNotEmpty()) {
            val count = failedFileCounts.values.sum()
            val files = if (count == 1) "1 sync file" else "$count sync files"
            throw SyncIncompleteException(
                "Couldn't read $files from ${failedFileCounts.keys.joinToString()}. " +
                    "Some changes are missing. Will retry on the next sync.",
                progressedMangaIds,
            )
        }
    }

    suspend fun reseedLocalState(onProgress: (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val scope = profileScopeHolder.currentScope()
            if (scope.isDefault) {
                seedLocalSnapshotToOutbox(scope, onProgress)
                syncDb.setMeta(SyncStateDatabase.META_BOOTSTRAPPED, "1")
            } else {
                syncDb.setMeta("profile:${scope.profileId}:snapshot_hash", "")
            }
        }
    }

    private suspend fun pushCustomProfileSnapshot(
        storage: SyncRemoteStorage,
        scope: SyncProfileScope,
        onProgress: (String) -> Unit,
    ): Int {
        val passphrase = scope.e2ePassphrase?.takeIf { it.isNotEmpty() }
        if (scope.e2eConfigured && passphrase == null) {
            throw E2ePassphraseRequiredException(
                "E2E encryption is enabled for ${scope.displayName}, but the saved passphrase could not be read from KeyStore. Re-enter it in Profiles before syncing.",
            )
        }

        onProgress("Preparing ${scope.displayName} snapshot…")
        val deviceId = preferences.deviceId()
        val deviceDir = "${scope.devicesPrefix}/$deviceId"

        val positivePairs = collectScopedSnapshotOps(scope)
        val positiveOps = positivePairs.map { it.second }

        val knownMangaKeyMeta = "profile:${scope.profileId}:known_manga_keys"
        val knownCatMeta = "profile:${scope.profileId}:known_category_names"
        val knownMangaKeys = loadMetaStringSet(knownMangaKeyMeta)
        val knownCategoryNames = loadMetaStringSet(knownCatMeta)

        val currentMangaKeys = positiveOps.mapNotNullTo(HashSet()) { it.manga?.key() }
        val currentCategoryNames = positiveOps
            .filter { it.type == SyncOpType.CATEGORY_UPSERT }
            .mapNotNullTo(HashSet()) { it.categoryName }
        val currentActiveChapters = positiveOps
            .filter { it.type == SyncOpType.CHAPTER_PROGRESS && it.manga != null && it.chapter != null }
            .mapTo(HashSet()) { it.manga!!.key() to it.chapter!!.url }
        val currentHistoryTimestamps = HashMap<Pair<String, String>, Long>().apply {
            for (op in positiveOps) {
                if (op.type == SyncOpType.HISTORY_UPSERT && op.manga != null && op.chapter != null) {
                    val key = op.manga.key() to op.chapter.url
                    val ts = op.readAtMs ?: op.timestamp
                    put(key, maxOf(get(key) ?: Long.MIN_VALUE, ts))
                }
            }
        }

        val allOutbox = syncDb.getAllOutbox()
        val trackedCategoryNames = HashSet<String>(currentCategoryNames).apply { addAll(knownCategoryNames) }
        val trackedMangaKeys = HashSet<String>(currentMangaKeys).apply { addAll(knownMangaKeys) }
        for (op in allOutbox) {
            if (op.type == SyncOpType.MANGA_CATEGORIES &&
                op.manga != null &&
                op.categoryNames.orEmpty().any { it in trackedCategoryNames }
            ) {
                trackedMangaKeys += op.manga.key()
            }
        }

        val removalAndResetOps = allOutbox.filter { op ->
            when (op.type) {
                SyncOpType.MANGA_FAVORITE -> {
                    op.favorite == false &&
                        op.manga != null &&
                        op.manga.key() in trackedMangaKeys &&
                        op.manga.key() !in currentMangaKeys
                }
                SyncOpType.CHAPTER_PROGRESS -> {
                    val mangaKey = op.manga?.key()
                    val chUrl = op.chapter?.url
                    mangaKey != null &&
                        chUrl != null &&
                        mangaKey in trackedMangaKeys &&
                        op.read != true &&
                        op.bookmark != true &&
                        (op.lastPageRead ?: 0) <= 0 &&
                        (mangaKey to chUrl) !in currentActiveChapters
                }
                SyncOpType.HISTORY_DELETE -> {
                    val mangaKey = op.manga?.key()
                    if (mangaKey == null || mangaKey !in trackedMangaKeys) {
                        false
                    } else {
                        val chUrl = op.chapter?.url
                        if (chUrl != null) {
                            val latestRead = currentHistoryTimestamps[mangaKey to chUrl]
                            latestRead == null || op.timestamp >= latestRead
                        } else {
                            val latestForManga = currentHistoryTimestamps
                                .filterKeys { it.first == mangaKey }
                                .values
                                .maxOrNull()
                            latestForManga == null || op.timestamp >= latestForManga
                        }
                    }
                }
                SyncOpType.CATEGORY_DELETE -> {
                    op.categoryName != null &&
                        op.categoryName in trackedCategoryNames &&
                        op.categoryName !in currentCategoryNames
                }
                SyncOpType.MANGA_MIGRATED -> {
                    val oldKey = op.manga?.key()
                    (oldKey in trackedMangaKeys || op.targetManga?.key() in trackedMangaKeys) &&
                        oldKey !in currentMangaKeys
                }
                SyncOpType.TRACK_DELETE -> {
                    val mangaKey = op.manga?.key()
                    val trackerId = op.trackerId ?: op.track?.trackerId
                    mangaKey != null &&
                        mangaKey in trackedMangaKeys &&
                        positiveOps.none { pos ->
                            pos.type == SyncOpType.TRACK_UPSERT &&
                                pos.manga?.key() == mangaKey &&
                                (trackerId == null || (pos.track?.trackerId ?: pos.trackerId) == trackerId)
                        }
                }
                else -> false
            }
        }

        val seqMetaKey = "profile:${scope.profileId}:head_seq"
        val snapMetaKey = "profile:${scope.profileId}:snapshot_file"
        val hashMetaKey = "profile:${scope.profileId}:snapshot_hash"
        val prevSeq = syncDb.getMeta(seqMetaKey)?.toLongOrNull() ?: 0L
        val nextSeq = prevSeq + 1L

        val sharedNames = loadCategoryAliases(scope.profileId).entries.associate { (shared, local) -> local to shared }
        val combinedOps = (positiveOps + removalAndResetOps).mapIndexed { idx, op ->
            op.renameCategories(sharedNames).copy(seq = idx + 1L)
        }
        val compactedOps = DeltaCodec.compactOperations(combinedOps)
        val contentHash = computeProfileSnapshotHash(compactedOps, passphrase != null)
        if (prevSeq > 0L && syncDb.getMeta(hashMetaKey) == contentHash) {
            return 0
        }
        val gzipBytes = DeltaCodec.encodeGzipJsonl(compactedOps, json)

        val wireBytes: ByteArray
        val snapshotName: String
        val contentType: String
        if (passphrase != null) {
            wireBytes = SyncE2eCipher.encrypt(passphrase, gzipBytes)
            snapshotName = "snapshot-${nextSeq.toString().padStart(8, '0')}.jsonl.gz.mse2"
            contentType = CONTENT_TYPE_OCTET_STREAM
        } else {
            wireBytes = gzipBytes
            snapshotName = "snapshot-${nextSeq.toString().padStart(8, '0')}.jsonl.gz"
            contentType = CONTENT_TYPE_GZIP
        }

        onProgress("Uploading ${compactedOps.size} changes (${scope.displayName})…")
        storage.putBytes("$deviceDir/$snapshotName", wireBytes, contentType)

        val oldSnapshot = syncDb.getMeta(snapMetaKey)
        writeHead(storage, deviceDir, nextSeq, nextSeq, snapshotName, emptyList())
        syncDb.setMeta(seqMetaKey, nextSeq.toString())
        syncDb.setMeta(snapMetaKey, snapshotName)
        syncDb.setMeta(hashMetaKey, contentHash)
        saveMetaStringSet(knownMangaKeyMeta, trackedMangaKeys)
        saveMetaStringSet(knownCatMeta, trackedCategoryNames)
        recordPrivateMangaKeys(trackedMangaKeys)
        if (currentMangaKeys.isNotEmpty()) {
            val pushedAt = System.currentTimeMillis()
            syncDb.recordEntityClocksBatch(currentMangaKeys.map { key -> "manga_synced:$key" to pushedAt })
        }

        if (oldSnapshot != null && oldSnapshot != snapshotName) {
            runCatching { storage.delete("$deviceDir/$oldSnapshot") }
        }
        return compactedOps.size
    }

    private fun computeProfileSnapshotHash(ops: List<SyncOperation>, encrypted: Boolean): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(if (encrypted) 1 else 0)
        for (op in ops) {
            val canonical = op.copy(opId = "", seq = 0L, timestamp = 0L)
            digest.update(json.encodeToString(SyncOperation.serializer(), canonical).toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun excludedMangaKeysAndCategories(
        scope: SyncProfileScope,
        candidateOutboxOps: List<SyncOperation>,
    ): Pair<Set<String>, Set<String>> {
        if (!scope.isDefault) {
            return emptySet<String>() to emptySet()
        }
        val claimedIds = scope.claimedCustomCategoryIds
        val knownPrivateKeys = loadMetaStringSet(META_PRIVATE_MANGA_KEYS)
        if (claimedIds.isEmpty() && knownPrivateKeys.isEmpty()) {
            return emptySet<String>() to emptySet()
        }

        val excludedCategoryNames = if (claimedIds.isEmpty()) {
            emptySet()
        } else {
            categoryRepository.getAll()
                .filter { it.id in claimedIds }
                .mapTo(HashSet()) { it.name }
        }

        val favorites = mangaRepository.getFavorites()
        val catsByFavorite = buildMap {
            for (chunk in favorites.map { it.id }.chunked(SQLITE_IN_CHUNK_SIZE)) {
                putAll(categoryRepository.getCategoriesByMangaIds(chunk))
            }
        }
        val publicFavoriteKeys = HashSet<String>()
        val excludedMangaKeys = HashSet<String>()
        for (manga in favorites) {
            val key = manga.toRef().key()
            val catIds = catsByFavorite[manga.id].orEmpty().map { it.id }
            if (!scope.isMangaInScope(catIds)) {
                excludedMangaKeys += key
            } else {
                publicFavoriteKeys += key
            }
        }

        // Check non-favorite manga referenced in outbox ops (e.g., unfavorited private manga whose
        // manga_category rows remain or whose earlier MANGA_CATEGORIES op targeted a private category).
        val nonFavRefs = LinkedHashMap<String, mihon.sync.model.SyncMangaRef>()
        for (op in candidateOutboxOps) {
            op.manga?.let { ref ->
                val key = ref.key()
                if (key !in excludedMangaKeys && key !in publicFavoriteKeys) {
                    nonFavRefs[key] = ref
                }
            }
            op.targetManga?.let { ref ->
                val key = ref.key()
                if (key !in excludedMangaKeys && key !in publicFavoriteKeys) {
                    nonFavRefs[key] = ref
                }
            }
        }
        if (claimedIds.isNotEmpty() && nonFavRefs.isNotEmpty()) {
            val resolvedIds = LinkedHashMap<Long, String>()
            for ((key, ref) in nonFavRefs) {
                val manga = mangaRepository.getMangaByUrlAndSourceId(ref.url, ref.source) ?: continue
                resolvedIds[manga.id] = key
            }
            if (resolvedIds.isNotEmpty()) {
                val catsByNonFav = buildMap {
                    for (chunk in resolvedIds.keys.toList().chunked(SQLITE_IN_CHUNK_SIZE)) {
                        putAll(categoryRepository.getCategoriesByMangaIds(chunk))
                    }
                }
                for ((mangaId, key) in resolvedIds) {
                    val catIds = catsByNonFav[mangaId].orEmpty().map { it.id }
                    if (catIds.any { it in claimedIds }) {
                        excludedMangaKeys += key
                    }
                }
            }
        }

        // Catch private manga even if unfavoriting cleared manga_category rows.
        if (excludedCategoryNames.isNotEmpty()) {
            val allOutbox = syncDb.getAllOutbox()
            for (op in allOutbox) {
                if (op.type == SyncOpType.MANGA_CATEGORIES &&
                    op.manga != null &&
                    op.categoryNames.orEmpty().any { it in excludedCategoryNames }
                ) {
                    val key = op.manga.key()
                    if (key !in publicFavoriteKeys) {
                        excludedMangaKeys += key
                    }
                }
            }
        }
        for (key in knownPrivateKeys) {
            if (key !in publicFavoriteKeys) {
                excludedMangaKeys += key
            }
        }

        return excludedMangaKeys to excludedCategoryNames
    }

    private fun filterDefaultOutboxOps(
        ops: List<SyncOperation>,
        excludedMangaKeys: Set<String>,
        excludedCategoryNames: Set<String>,
    ): List<SyncOperation> {
        if (excludedMangaKeys.isEmpty() && excludedCategoryNames.isEmpty()) return ops
        return ops.mapNotNull { op ->
            if (op.manga != null && op.manga.key() in excludedMangaKeys) return@mapNotNull null
            if (op.targetManga != null && op.targetManga.key() in excludedMangaKeys) return@mapNotNull null
            if (op.categoryName != null && op.categoryName in excludedCategoryNames) return@mapNotNull null
            if (op.categoryNames != null) {
                val filteredNames = op.categoryNames.filterNot { it in excludedCategoryNames }
                op.copy(categoryNames = filteredNames)
            } else {
                op
            }
        }
    }

    private suspend fun pushLocalOutbox(
        storage: SyncRemoteStorage,
        scope: SyncProfileScope,
        installedExtensions: List<SyncInstalledExtension>?,
        onProgress: (String) -> Unit,
    ): Pair<Int, Boolean> {
        val pendingCount = syncDb.getPendingOutboxCount()
        if (pendingCount == 0) return 0 to false

        val deviceId = preferences.deviceId()
        val deviceDir = "${scope.devicesPrefix}/$deviceId"
        val opsDir = "$deviceDir/ops"

        val existingEntries = syncDb.getLocalOpFiles().toMutableList()
        val uncompactedOpsAfterPush = existingEntries.sumOf { it.count } + pendingCount

        // Large backlog (initial bootstrap, backup restore, or compaction threshold hit): publish one
        // compacted snapshot directly instead of uploading dozens of op batches and compacting repeatedly.
        if (pendingCount >= COMPACTION_OPS_THRESHOLD ||
            existingEntries.size + 1 >= COMPACTION_FILE_THRESHOLD ||
            uncompactedOpsAfterPush >= COMPACTION_OPS_THRESHOLD
        ) {
            onProgress("Uploading $pendingCount changes…")
            val allOps = syncDb.getAllOutbox()
            if (allOps.isEmpty()) return 0 to false
            val (excludedMangaKeys, excludedCategoryNames) = excludedMangaKeysAndCategories(scope, allOps)
            val endSeq = allOps.last().seq
            val safeOps = filterDefaultOutboxOps(allOps, excludedMangaKeys, excludedCategoryNames)
            val compactedOps = DeltaCodec.compactOperations(safeOps)
            val newSnapshotName = "snapshot-${endSeq.toString().padStart(8, '0')}.jsonl.gz"
            val newSnapshotBytes = DeltaCodec.encodeGzipJsonl(compactedOps, json)
            storage.putBytes("$deviceDir/$newSnapshotName", newSnapshotBytes, CONTENT_TYPE_GZIP)

            val oldSnapshot = syncDb.getMeta(SyncStateDatabase.META_SNAPSHOT_FILE)
            val obsoleteOpFiles = existingEntries.map { it.file }
            existingEntries.clear()

            writeHead(storage, deviceDir, endSeq, endSeq, newSnapshotName, existingEntries, installedExtensions)
            syncDb.setMeta(SyncStateDatabase.META_SNAPSHOT_SEQ, endSeq.toString())
            syncDb.setMeta(SyncStateDatabase.META_SNAPSHOT_FILE, newSnapshotName)
            syncDb.setLocalOpFiles(existingEntries)
            syncDb.setMeta(SyncStateDatabase.META_HEAD_SEQ, endSeq.toString())
            syncDb.markOutboxPushed(endSeq, System.currentTimeMillis())

            val keepSeqs = if (excludedMangaKeys.isEmpty() && excludedCategoryNames.isEmpty()) {
                compactedOps.mapTo(HashSet()) { it.seq }
            } else {
                DeltaCodec.compactOperations(allOps).mapTo(HashSet()) { it.seq }
            }
            runCatching { syncDb.pruneSupersededPushedOutbox(endSeq, keepSeqs) }

            // Clean up old op batches and previous snapshot after head.json points to the new snapshot.
            val toDelete = buildList {
                obsoleteOpFiles.forEach { rel ->
                    val clean = rel.trimStart('/')
                    if (clean.isNotEmpty() && clean != newSnapshotName && clean != "head.json") {
                        add("$deviceDir/$clean")
                    }
                }
                if (oldSnapshot != null && oldSnapshot != newSnapshotName && oldSnapshot != "head.json") {
                    add("$deviceDir/$oldSnapshot")
                }
            }
            if (toDelete.isNotEmpty()) {
                try {
                    storage.deleteBatch(toDelete)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Best-effort remote cleanup; head.json already points to newSnapshotName.
                }
            }
            return pendingCount to true
        }

        // Fast incremental path: small delta (< COMPACTION_OPS_THRESHOLD) uploaded as a single tiny gzip file.
        onProgress("Uploading $pendingCount changes…")
        val pending = syncDb.getPendingOutbox(limit = OUTBOX_BATCH_SIZE)
        if (pending.isEmpty()) return 0 to false

        val pendingOps = pending.map { it.operation }
        val (excludedMangaKeys, excludedCategoryNames) = excludedMangaKeysAndCategories(scope, pendingOps)
        val operations = filterDefaultOutboxOps(
            pendingOps,
            excludedMangaKeys,
            excludedCategoryNames,
        )
        val startSeq = pending.first().seq
        val endSeq = pending.last().seq
        if (operations.isEmpty()) {
            syncDb.markOutboxPushed(endSeq, System.currentTimeMillis())
            return 0 to false
        }
        val fileName = "${startSeq.toString().padStart(8, '0')}-${endSeq.toString().padStart(8, '0')}.jsonl.gz"
        val opFilePath = "$opsDir/$fileName"
        val encoded = DeltaCodec.encodeGzipJsonl(operations, json)
        storage.putBytes(opFilePath, encoded, CONTENT_TYPE_GZIP)

        existingEntries += OpFileEntry(
            file = "ops/$fileName",
            startSeq = startSeq,
            endSeq = endSeq,
            count = operations.size,
        )

        val snapshotSeq = syncDb.getMeta(SyncStateDatabase.META_SNAPSHOT_SEQ)?.toLongOrNull() ?: 0L
        val snapshotFile = syncDb.getMeta(SyncStateDatabase.META_SNAPSHOT_FILE)

        writeHead(storage, deviceDir, endSeq, snapshotSeq, snapshotFile, existingEntries, installedExtensions)
        syncDb.setLocalOpFiles(existingEntries)
        syncDb.setMeta(SyncStateDatabase.META_HEAD_SEQ, endSeq.toString())
        syncDb.markOutboxPushed(endSeq, System.currentTimeMillis())

        return operations.size to false
    }

    /** Sorted so an unchanged set never looks changed. A failure here must not stop the library from syncing. */
    private suspend fun loadInstalledExtensions(): List<SyncInstalledExtension>? {
        return try {
            installedExtensionsProvider.installedExtensions()?.sortedBy { it.pkgName }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not read installed extensions, keeping the published list" }
            syncDb.getMeta(SyncStateDatabase.META_PUBLISHED_EXTENSIONS)?.let { published ->
                runCatching { json.decodeFromString<List<SyncInstalledExtension>>(published) }.getOrNull()
            }
        }
    }

    suspend fun hasUnpublishedExtensions(): Boolean {
        if (!profileScopeHolder.currentScope().isDefault) return false
        if (syncDb.getMeta(SyncStateDatabase.META_HEAD_SEQ) == null) return false
        return isUnpublished(loadInstalledExtensions() ?: return false)
    }

    private suspend fun isUnpublished(installedExtensions: List<SyncInstalledExtension>): Boolean {
        val published = syncDb.getMeta(SyncStateDatabase.META_PUBLISHED_EXTENSIONS)
        return published != json.encodeToString(installedExtensions)
    }

    /** Installing an extension queues no operation, so the push alone would leave the published list stale. */
    private suspend fun publishInstalledExtensionsIfChanged(
        storage: SyncRemoteStorage,
        scope: SyncProfileScope,
        installedExtensions: List<SyncInstalledExtension>?,
    ) {
        if (installedExtensions == null || !isUnpublished(installedExtensions)) return
        val headSeq = syncDb.getMeta(SyncStateDatabase.META_HEAD_SEQ)?.toLongOrNull() ?: return

        writeHead(
            storage = storage,
            deviceDir = "${scope.devicesPrefix}/${preferences.deviceId()}",
            headSeq = headSeq,
            snapshotSeq = syncDb.getMeta(SyncStateDatabase.META_SNAPSHOT_SEQ)?.toLongOrNull() ?: 0L,
            snapshotFile = syncDb.getMeta(SyncStateDatabase.META_SNAPSHOT_FILE),
            opFiles = syncDb.getLocalOpFiles(),
            installedExtensions = installedExtensions,
        )
    }

    private suspend fun writeHead(
        storage: SyncRemoteStorage,
        deviceDir: String,
        headSeq: Long,
        snapshotSeq: Long,
        snapshotFile: String?,
        opFiles: List<OpFileEntry>,
        installedExtensions: List<SyncInstalledExtension>? = null,
    ) {
        val head = DeviceHead(
            schemaVersion = DeviceHead.SCHEMA_VERSION,
            deviceId = preferences.deviceId(),
            deviceName = preferences.deviceName.get().ifBlank { "Android Device" },
            headSeq = headSeq,
            snapshotSeq = snapshotSeq,
            snapshotFile = snapshotFile,
            opFiles = opFiles,
            updatedAt = System.currentTimeMillis(),
            installedExtensions = installedExtensions,
        )
        val bytes = json.encodeToString(DeviceHead.serializer(), head).toByteArray(Charsets.UTF_8)
        storage.putBytes("$deviceDir/head.json", bytes, CONTENT_TYPE_JSON)
        if (installedExtensions != null) {
            syncDb.setMeta(
                SyncStateDatabase.META_PUBLISHED_EXTENSIONS,
                json.encodeToString(installedExtensions),
            )
        }
    }

    private fun decodeWirePayload(rawBytes: ByteArray, fileName: String, scope: SyncProfileScope): List<SyncOperation> {
        val isEncrypted = fileName.endsWith(".mse2") || SyncE2eCipher.isMse2Envelope(rawBytes)
        val gzipBytes = if (isEncrypted) {
            val passphrase = scope.e2ePassphrase?.takeIf { it.isNotEmpty() }
                ?: throw E2ePassphraseRequiredException(
                    "Encrypted sync snapshot ($fileName) requires an E2E passphrase on this profile",
                )
            SyncE2eCipher.decrypt(passphrase, rawBytes)
        } else {
            rawBytes
        }
        return DeltaCodec.decodeGzipJsonl(gzipBytes, json)
    }

    private suspend fun pullPeers(
        storage: SyncRemoteStorage,
        scope: SyncProfileScope,
        onProgress: (String) -> Unit,
    ): PullResult {
        onProgress("Checking remote devices…")
        val ownDeviceId = preferences.deviceId()
        val devicesRoot = scope.devicesPrefix
        val peerDirs = storage.listDirectories(devicesRoot).filter { it != ownDeviceId }
        var totalApplied = 0
        val cryptoErrors = mutableListOf<String>()
        val failedFileCounts = linkedMapOf<String, Int>()
        val progressedMangaIds = linkedSetOf<Long>()
        val ownCategoryIds = scope.categoryIds.toMutableSet()

        val peerHeads = coroutineScope {
            peerDirs.map { peerId ->
                async {
                    val headBytes = storage.getPeerFile("$devicesRoot/$peerId/head.json") ?: return@async null
                    val head = runCatching {
                        json.decodeFromString(DeviceHead.serializer(), headBytes.toString(Charsets.UTF_8))
                    }.onFailure { e ->
                        logcat(LogPriority.WARN, e) { "Skipping unreadable head.json for peer $peerId" }
                    }.getOrNull() ?: return@async null
                    peerId to head
                }
            }.awaitAll().filterNotNull()
        }

        if (scope.isDefault) {
            val previous = syncDb.getPeerInstalledExtensions()
            val current = previous.filterKeys { it in peerDirs }.toMutableMap()
            for ((peerId, head) in peerHeads) {
                if (head.installedExtensions != null) {
                    current[peerId] = head.installedExtensions
                } else {
                    current -= peerId
                }
            }
            if (current != previous) syncDb.setPeerInstalledExtensions(current)
        }

        for ((peerId, head) in peerHeads) {
            val cursorKey = if (scope.isDefault) peerId else "${scope.profileId}:$peerId"
            syncDb.setPeerName(cursorKey, head.deviceName)

            val cursor = syncDb.getPeerCursor(cursorKey)
            val lastSeenSeq = cursor?.lastSeq ?: 0L
            val previousFailures = syncDb.getFailedPeerFiles(cursorKey).associateBy { it.file }
            if (head.headSeq <= lastSeenSeq && previousFailures.isEmpty()) continue

            onProgress("Downloading from ${head.deviceName}…")
            val toApply = mutableListOf<SyncOperation>()
            var effectiveStartSeq = lastSeenSeq
            var hadCryptoFailure = false
            var peerCryptoError: String? = null
            val failedFiles = mutableListOf<String>()

            // If the peer compacted beyond what we've seen, hydrate from its snapshot first.
            val isStalePreDisableEncryptedPeer =
                !scope.e2eConfigured && scope.e2eDisabledAtMs != null && head.updatedAt <= scope.e2eDisabledAtMs
            if (head.snapshotFile != null &&
                (head.snapshotSeq > lastSeenSeq || head.snapshotFile in previousFailures)
            ) {
                val snapBytes = storage.getPeerFile("$devicesRoot/$peerId/${head.snapshotFile}")
                if (snapBytes == null) {
                    failedFiles += head.snapshotFile
                } else {
                    val decoded = runCatching { decodeWirePayload(snapBytes, head.snapshotFile, scope) }
                        .onFailure { e ->
                            if (e is E2ePassphraseRequiredException && isStalePreDisableEncryptedPeer) {
                                logcat(LogPriority.INFO) {
                                    "Skipping pre-disable encrypted snapshot ${head.snapshotFile} for peer $peerId"
                                }
                            } else if (e is GeneralSecurityException) {
                                hadCryptoFailure = true
                                peerCryptoError =
                                    "${head.deviceName}: E2E passphrase missing or incorrect for ${scope.displayName}"
                                logcat(LogPriority.WARN, e) {
                                    "Skipping unreadable snapshot ${head.snapshotFile} for peer $peerId"
                                }
                            } else {
                                failedFiles += head.snapshotFile
                                logcat(LogPriority.WARN, e) {
                                    "Skipping unreadable snapshot ${head.snapshotFile} for peer $peerId"
                                }
                            }
                        }
                        .getOrNull()
                    if (decoded != null) {
                        toApply += decoded
                        effectiveStartSeq = maxOf(lastSeenSeq, head.snapshotSeq)
                    }
                }
            }

            for (entry in head.opFiles.sortedBy { it.startSeq }) {
                val isRetry = entry.file in previousFailures
                if (entry.endSeq <= effectiveStartSeq && !isRetry) continue
                val opBytes = storage.getPeerFile("$devicesRoot/$peerId/${entry.file}")
                if (opBytes == null) {
                    failedFiles += entry.file
                    continue
                }
                val decoded = runCatching { decodeWirePayload(opBytes, entry.file, scope) }
                    .onFailure { e ->
                        if (e is E2ePassphraseRequiredException && isStalePreDisableEncryptedPeer) {
                            logcat(LogPriority.INFO) {
                                "Skipping pre-disable encrypted op file ${entry.file} for peer $peerId"
                            }
                        } else if (e is GeneralSecurityException) {
                            hadCryptoFailure = true
                            peerCryptoError =
                                "${head.deviceName}: E2E passphrase missing or incorrect for ${scope.displayName}"
                            logcat(LogPriority.WARN, e) { "Skipping unreadable op file ${entry.file} for peer $peerId" }
                        } else {
                            failedFiles += entry.file
                            logcat(LogPriority.WARN, e) { "Skipping unreadable op file ${entry.file} for peer $peerId" }
                        }
                    }
                    .getOrNull() ?: continue
                toApply += decoded.filter { isRetry || it.seq > effectiveStartSeq }
            }

            var hadApplyFailure = false
            if (toApply.isNotEmpty()) {
                val protectedCategoryIds = if (scope.isDefault) {
                    scope.protectedOtherProfileCategoryIds
                } else {
                    val renamed = separateCategoriesFromOtherProfiles(scope, toApply, ownCategoryIds)
                    toApply.clear()
                    toApply += renamed
                    foreignCategories(ownCategoryIds).mapTo(HashSet()) { it.id }
                }
                val applyResult = applier.applyOperationsWithResult(
                    operations = toApply,
                    protectedCategoryIds = protectedCategoryIds,
                    profileId = scope.profileId,
                ) { done, total ->
                    onProgress("Applying $done / $total changes…")
                }
                totalApplied += applyResult.appliedOps
                progressedMangaIds += applyResult.progressedMangaIds
                if (applyResult.failedOps > 0) {
                    hadApplyFailure = true
                    failedFileCounts.merge(head.deviceName, applyResult.failedOps, Int::plus)
                }
                if (!scope.isDefault) {
                    val foreignNames = categoryRepository.getAll()
                        .filter { it.id in protectedCategoryIds }
                        .mapTo(HashSet()) { it.name }
                    val pulledCategoryNames = buildSet {
                        for (op in toApply) {
                            op.categoryName?.takeIf { it.isNotBlank() }?.let(::add)
                            op.categoryNames?.forEach { name ->
                                if (name.isNotBlank()) add(name)
                            }
                        }
                    } - foreignNames
                    val pulledMangaKeys = buildSet {
                        for (op in toApply) {
                            op.manga?.key()?.let(::add)
                            op.targetManga?.key()?.let(::add)
                        }
                    }
                    if (pulledMangaKeys.isNotEmpty()) {
                        val knownMeta = "profile:${scope.profileId}:known_manga_keys"
                        saveMetaStringSet(knownMeta, loadMetaStringSet(knownMeta) + pulledMangaKeys)
                        recordPrivateMangaKeys(pulledMangaKeys)
                    }
                    if (pulledCategoryNames.isNotEmpty()) {
                        val knownCatMeta = "profile:${scope.profileId}:known_category_names"
                        saveMetaStringSet(knownCatMeta, loadMetaStringSet(knownCatMeta) + pulledCategoryNames)
                        val matchedIds = categoryRepository.getAll()
                            .filter { !it.isSystemCategory && it.name in pulledCategoryNames }
                            .mapTo(HashSet()) { it.id }
                        if (matchedIds.isNotEmpty()) {
                            profileScopeHolder.notifyCategoriesPulled(scope.profileId, matchedIds)
                            ownCategoryIds += matchedIds
                        }
                    }
                    fileUncategorizedManga(scope, toApply, ownCategoryIds)
                }
            }
            if (hadCryptoFailure) {
                peerCryptoError?.let { cryptoErrors += it }
            } else {
                val now = System.currentTimeMillis()
                val retryLater = failedFiles.map { file ->
                    val previous = previousFailures[file]
                    FailedPeerFile(file, (previous?.attempts ?: 0) + 1, previous?.firstFailedAtMs ?: now)
                }.filter { it.attempts < FAILED_FILE_MIN_ATTEMPTS || now - it.firstFailedAtMs < FAILED_FILE_GRACE_MS }
                if (retryLater.isNotEmpty()) {
                    failedFileCounts.merge(head.deviceName, retryLater.size, Int::plus)
                }
                // Saved before the cursor moves past these files, so an interruption can't lose them.
                if (retryLater.isNotEmpty() || previousFailures.isNotEmpty()) {
                    syncDb.setFailedPeerFiles(cursorKey, retryLater)
                }
                // Never advance the peer cursor when any op failed to apply locally so it retries next sync.
                if (!hadApplyFailure) {
                    syncDb.setPeerCursor(
                        deviceId = cursorKey,
                        lastSeq = head.headSeq,
                        lastHeadUpdatedAt = head.updatedAt,
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            }
        }
        if (!scope.isDefault) {
            saveMetaStringSet(ownCategoryIdsKey(scope.profileId), ownCategoryIds.mapTo(HashSet()) { it.toString() })
        }
        return PullResult(
            appliedOps = totalApplied,
            cryptoErrors = cryptoErrors,
            failedFileCounts = failedFileCounts,
            progressedMangaIds = progressedMangaIds,
        )
    }

    /**
     * Returns null when this one file can't be downloaded. Rejected credentials and network failures affect every file,
     * so they still fail the sync.
     */
    private suspend fun SyncRemoteStorage.getPeerFile(path: String): ByteArray? = try {
        getBytes(path)
    } catch (e: SyncRemoteException) {
        if (e.httpStatus == null || e.httpStatus == 401 || e.httpStatus == 403) throw e
        logcat(LogPriority.WARN, e) { "Failed to download $path" }
        null
    }

    private suspend fun collectScopedSnapshotOps(scope: SyncProfileScope): List<Pair<String, SyncOperation>> {
        val now = System.currentTimeMillis()
        val deviceId = preferences.deviceId()
        val out = ArrayList<Pair<String, SyncOperation>>()

        // 1. Categories strictly in profile scope
        val categories = categoryRepository.getAll()
            .filter { !it.isSystemCategory && scope.isCategoryInScope(it.id) }
        for (cat in categories) {
            out += "cat:${cat.name}" to SyncOperation(
                opId = UUID.randomUUID().toString(),
                deviceId = deviceId,
                timestamp = now,
                type = SyncOpType.CATEGORY_UPSERT,
                categoryName = cat.name,
                categoryOrder = cat.order,
                categoryFlags = cat.flags,
            )
        }
        if (scope.isDefault && categories.isNotEmpty()) {
            out += "cat_reorder" to SyncOperation(
                opId = UUID.randomUUID().toString(),
                deviceId = deviceId,
                timestamp = now,
                type = SyncOpType.CATEGORY_REORDER,
                categoryNames = categories.sortedBy { it.order }.map { it.name },
            )
        }

        // 2. Extension stores (synced on Default profile only)
        if (scope.isDefault) {
            for (store in extensionStoreRepository.getAll()) {
                out += "ext:${store.indexUrl}" to SyncOperation(
                    opId = UUID.randomUUID().toString(),
                    deviceId = deviceId,
                    timestamp = now,
                    type = SyncOpType.EXTENSION_STORE_UPSERT,
                    extensionStoreUrl = store.indexUrl,
                    extensionStoreName = store.name,
                )
            }
        }
        if (preferences.syncPortableRepos.get()) {
            val bridge = portableRepoSyncBridgeHolder.get()
            if (bridge != null) {
                for (repo in bridge.listReposForProfile(scope.profileId)) {
                    out += "portable_repo:${repo.indexUrl}" to SyncOperation(
                        opId = UUID.randomUUID().toString(),
                        deviceId = deviceId,
                        timestamp = now,
                        type = SyncOpType.PORTABLE_REPO_UPSERT,
                        portableRepoUrl = repo.indexUrl,
                        portableRepoName = repo.name,
                        portableRepoSigningKey = repo.signingKeyHex,
                        portableInstalledPlugins = repo.installedPlugins.takeIf { it.isNotEmpty() },
                    )
                }
            }
        }

        // 3. Favorites & their categories filtered strictly to active profile scope
        val favorites = mangaRepository.getFavorites()
        val catsByManga = buildMap {
            for (chunk in favorites.map { it.id }.chunked(SQLITE_IN_CHUNK_SIZE)) {
                putAll(categoryRepository.getCategoriesByMangaIds(chunk))
            }
        }
        val inScopeFavorites = favorites.filter { manga ->
            val catIds = catsByManga[manga.id].orEmpty().map { it.id }
            scope.isMangaInScope(catIds)
        }
        val queriedTrackMangaIds = inScopeFavorites.mapTo(HashSet()) { it.id }
        val tracksByManga = buildMap {
            for (chunk in inScopeFavorites.map { it.id }.chunked(SQLITE_IN_CHUNK_SIZE)) {
                val batch = try {
                    trackRepository.getTracksByMangaIds(chunk)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyMap()
                }
                putAll(batch)
            }
        }
        val trackedMangas = linkedMapOf<Long, tachiyomi.domain.manga.model.Manga>()
        for (manga in inScopeFavorites) {
            val mangaCats = catsByManga[manga.id].orEmpty()
            trackedMangas[manga.id] = manga
            val ref = manga.toRef()
            val meta = manga.toMeta(tracksByManga[manga.id].orEmpty())
            out += "fav:${ref.key()}" to SyncOperation(
                opId = UUID.randomUUID().toString(),
                deviceId = deviceId,
                timestamp = manga.favoriteAt?.toEpochMilliseconds() ?: now,
                type = SyncOpType.MANGA_FAVORITE,
                manga = ref,
                mangaMeta = meta,
                favorite = true,
                favoriteAtMs = manga.favoriteAt?.toEpochMilliseconds() ?: now,
            )
            val names = mangaCats.filter { !it.isSystemCategory && scope.isCategoryInScope(it.id) }.map { it.name }
            if (names.isNotEmpty()) {
                out += "mcats:${ref.key()}" to SyncOperation(
                    opId = UUID.randomUUID().toString(),
                    deviceId = deviceId,
                    timestamp = now,
                    type = SyncOpType.MANGA_CATEGORIES,
                    manga = ref,
                    mangaMeta = meta,
                    categoryNames = names,
                )
            }
        }

        // Non-library read manga belong to the default profile only
        if (scope.isDefault) {
            for (manga in mangaRepository.getReadMangaNotInLibrary()) {
                trackedMangas.putIfAbsent(manga.id, manga)
            }
        }

        // 4. Chapter progress & reading history (chunked to avoid SQLITE_MAX_VARIABLE_NUMBER crashes)
        val mangaIds = trackedMangas.keys.toList()
        for (chunk in mangaIds.chunked(SQLITE_IN_CHUNK_SIZE)) {
            val chaptersByManga = chapterRepository.getChaptersByMangaIds(chunk)
            val historiesByManga = historyRepository.getHistoryByMangaIds(chunk)
            val missingTrackIds = chunk.filter { it !in queriedTrackMangaIds }
            val chunkTracks = if (missingTrackIds.isEmpty()) {
                emptyMap()
            } else {
                try {
                    trackRepository.getTracksByMangaIds(missingTrackIds)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyMap()
                }
            }

            for (mangaId in chunk) {
                val manga = trackedMangas[mangaId] ?: continue
                val ref = manga.toRef()
                val mangaTracks = tracksByManga[mangaId] ?: chunkTracks[mangaId].orEmpty()
                val meta = manga.toMeta(mangaTracks)
                val chapters = chaptersByManga[mangaId].orEmpty()
                val chaptersById = chapters.associateBy { it.id }

                for (track in mangaTracks) {
                    out += "track:${ref.key()}|${track.trackerId}" to SyncOperation(
                        opId = UUID.randomUUID().toString(),
                        deviceId = deviceId,
                        timestamp = now,
                        type = SyncOpType.TRACK_UPSERT,
                        manga = ref,
                        mangaMeta = meta,
                        track = track.toSyncData(),
                        trackerId = track.trackerId,
                    )
                }

                for (ch in chapters) {
                    if (!ch.read && !ch.bookmark && ch.lastPageRead <= 0) continue
                    out += "chapter:${ref.key()}|${ch.url}" to SyncOperation(
                        opId = UUID.randomUUID().toString(),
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

                for (history in historiesByManga[mangaId].orEmpty()) {
                    val readAtMs = history.readAt?.toEpochMilliseconds() ?: continue
                    val ch = chaptersById[history.chapterId] ?: continue
                    out += "history:${ref.key()}|${ch.url}" to SyncOperation(
                        opId = UUID.randomUUID().toString(),
                        deviceId = deviceId,
                        timestamp = readAtMs,
                        type = SyncOpType.HISTORY_UPSERT,
                        manga = ref,
                        mangaMeta = meta,
                        chapter = ch.toMeta(),
                        readAtMs = readAtMs,
                        readDurationMs = history.readDuration,
                    )
                }
            }
        }
        return out
    }

    /**
     * Captures existing local state on initial connection so a user connecting Device A for the first time
     * immediately publishes their categories, extension stores, library, chapter progress, and reading history.
     */
    private suspend fun seedLocalSnapshotToOutbox(scope: SyncProfileScope, onProgress: (String) -> Unit) {
        onProgress("Scanning local library…")
        val ops = collectScopedSnapshotOps(scope)
        var totalQueued = 0
        for (batch in ops.chunked(SEED_TX_BATCH_SIZE)) {
            syncDb.enqueueOutboxBatch(batch)
            totalQueued += batch.size
            onProgress("Prepared $totalQueued local changes…")
        }
    }

    private suspend fun loadMetaStringSet(metaKey: String): Set<String> {
        val raw = syncDb.getMeta(metaKey) ?: return emptySet()
        return runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), raw).toSet()
        }.getOrDefault(emptySet())
    }

    private suspend fun saveMetaStringSet(metaKey: String, values: Set<String>) {
        val encoded = json.encodeToString(ListSerializer(String.serializer()), values.sorted())
        syncDb.setMeta(metaKey, encoded)
    }

    /**
     * Profiles own titles through their categories, but other apps can sync a private title without one. Left
     * uncategorized it would show up in Main and be uploaded unencrypted, so it goes into one of the profile's.
     */
    private suspend fun fileUncategorizedManga(
        scope: SyncProfileScope,
        pulledOps: List<SyncOperation>,
        ownCategoryIds: MutableSet<Long>,
    ) {
        val favoriteIds = pulledOps.flatMap { listOfNotNull(it.manga, it.targetManga) }
            .distinctBy { it.key() }
            .mapNotNull { ref -> mangaRepository.getMangaByUrlAndSourceId(ref.url, ref.source) }
            .filter { it.favorite }
            .map { it.id }
        val uncategorizedIds = favoriteIds.chunked(SQLITE_IN_CHUNK_SIZE).flatMap { chunk ->
            val categories = categoryRepository.getCategoriesByMangaIds(chunk)
            chunk.filter { id -> categories[id].orEmpty().all { it.isSystemCategory } }
        }
        if (uncategorizedIds.isEmpty()) return

        val categoryId = ownCategoryIds.minOrNull() ?: createProfileCategory(scope).also { ownCategoryIds += it }
        uncategorizedIds.forEach { mangaRepository.setMangaCategories(it, listOf(categoryId)) }
    }

    private suspend fun createProfileCategory(scope: SyncProfileScope): Long {
        val takenNames = categoryRepository.getAll().mapTo(HashSet()) { it.name }
        return createProfileCategories(scope, listOf(freeCategoryName(scope.displayName, takenNames))).first()
    }

    /** Claims the new categories right away, so an interrupted sync never leaves them in Main. */
    private suspend fun createProfileCategories(scope: SyncProfileScope, names: List<String>): Set<Long> =
        withContext(NonCancellable) {
            categoryRepository.insertAll(names.map { NewCategory(name = it, flags = 0L) })
            val ids = categoryRepository.getAll().filter { it.name in names }.mapTo(LinkedHashSet()) { it.id }
            profileScopeHolder.notifyCategoriesPulled(scope.profileId, ids)
            ids
        }

    private fun freeCategoryName(name: String, takenNames: Set<String>): String =
        generateSequence(1) { it + 1 }
            .map { if (it == 1) name else "$name $it" }
            .first { it !in takenNames }

    private suspend fun foreignCategories(ownCategoryIds: Set<Long>): List<Category> =
        categoryRepository.getAll().filter { !it.isSystemCategory && it.id !in ownCategoryIds }

    /**
     * Sync names categories, not IDs, so a private "Reading" would take over Main's "Reading" and its titles.
     * A pulled category whose name another profile uses here gets its own local name instead. The pair is
     * remembered, and uploads keep the shared name.
     */
    private suspend fun separateCategoriesFromOtherProfiles(
        scope: SyncProfileScope,
        pulledOps: List<SyncOperation>,
        ownCategoryIds: MutableSet<Long>,
    ): List<SyncOperation> {
        val foreignNames = foreignCategories(ownCategoryIds).mapTo(HashSet()) { it.name }
        val aliases = loadCategoryAliases(scope.profileId).toMutableMap()
        val ownNames = categoryRepository.getAll().filter { it.id in ownCategoryIds }.map { it.name }
        val appliedOpIds = syncDb.getAppliedOpIds(pulledOps.map { it.opId })
        val newOps = pulledOps.filter { it.opId !in appliedOpIds }
        val latestUseTsBySharedName = mutableMapOf<String, Long>()
        for (op in newOps) {
            val names = when (op.type) {
                SyncOpType.CATEGORY_UPSERT -> listOfNotNull(op.categoryName)
                SyncOpType.MANGA_CATEGORIES, SyncOpType.MANGA_MIGRATED -> op.categoryNames.orEmpty()
                else -> emptyList()
            }
            for (n in names) {
                if (n.isNotBlank()) {
                    latestUseTsBySharedName[n] = maxOf(latestUseTsBySharedName[n] ?: Long.MIN_VALUE, op.timestamp)
                }
            }
        }
        val usedNames = latestUseTsBySharedName.keys.toList()
        // Deletes and renames count too, or they could hit another category's local name.
        val pulledNames = newOps
            .flatMap { listOfNotNull(it.categoryName, it.previousCategoryName) + it.categoryNames.orEmpty() }
            .filter { it.isNotBlank() }
            .distinct()
        val takenNames = (foreignNames + ownNames + aliases.values + pulledNames).toHashSet()
        for (name in pulledNames) {
            val isAliasOfAnother = name !in aliases && name in aliases.values
            if (!isAliasOfAnother && (aliases[name] ?: name) !in foreignNames) continue
            aliases[name] = freeCategoryName(name, takenNames).also { takenNames += it }
        }
        saveCategoryAliases(scope.profileId, aliases)

        val renamedOps = pulledOps.map { it.renameCategories(aliases) }
        val renameTargets = renamedOps.filter { it.previousCategoryName != null }.mapTo(HashSet()) { it.categoryName }
        val deletedInBatch = renamedOps.filter { it.type == SyncOpType.CATEGORY_DELETE }
            .mapNotNull { op -> op.categoryName?.let { it to op.timestamp } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, tsList) -> tsList.max() }
        val missingNames = usedNames.mapNotNull { sharedName ->
            val localName = aliases[sharedName] ?: sharedName
            val useTs = latestUseTsBySharedName[sharedName] ?: 0L
            val deletedAt = maxOf(
                syncDb.getTombstone(localName, TombstoneKind.CATEGORY_DELETED) ?: Long.MIN_VALUE,
                deletedInBatch[localName] ?: Long.MIN_VALUE,
            )
            if (localName !in ownNames && localName !in renameTargets && useTs > deletedAt) {
                localName
            } else {
                null
            }
        }
        if (missingNames.isNotEmpty()) ownCategoryIds += createProfileCategories(scope, missingNames)
        return renamedOps
    }

    private fun SyncOperation.renameCategories(names: Map<String, String>): SyncOperation =
        if (names.isEmpty()) {
            this
        } else {
            copy(
                categoryName = categoryName?.let { names[it] ?: it },
                previousCategoryName = previousCategoryName?.let { names[it] ?: it },
                categoryNames = categoryNames?.map { names[it] ?: it },
            )
        }

    /** Shared category name to the name it has on this device. */
    private suspend fun loadCategoryAliases(profileId: String): Map<String, String> =
        syncDb.getMeta(categoryAliasesKey(profileId))
            ?.let { json.decodeFromString(CATEGORY_ALIASES_SERIALIZER, it) }
            .orEmpty()

    private suspend fun saveCategoryAliases(profileId: String, aliases: Map<String, String>) {
        if (aliases.isEmpty()) return
        syncDb.setMeta(categoryAliasesKey(profileId), json.encodeToString(CATEGORY_ALIASES_SERIALIZER, aliases))
    }

    private fun ownCategoryIdsKey(profileId: String) = "profile:$profileId:category_ids"

    private fun categoryAliasesKey(profileId: String) = "profile:$profileId:category_aliases"

    /**
     * Call before a profile is added again. Its next sync then reads every device from the start.
     *
     * @return the categories it left behind when it was deleted from this device.
     */
    suspend fun prepareProfileReturn(profileId: String): Set<Long> = syncMutex.withLock {
        syncDb.clearProfilePeerCursors(profileId)
        val knownNames = loadMetaStringSet("profile:$profileId:known_category_names")
        val ownIds = loadMetaStringSet(ownCategoryIdsKey(profileId))
        categoryRepository.getAll()
            .filter { !it.isSystemCategory && it.id.toString() in ownIds && it.name in knownNames }
            // SQLite can give a deleted category's ID to a new one.
            .filter { syncDb.getTombstone(it.name, TombstoneKind.CATEGORY_DELETED) == null }
            .mapTo(HashSet()) { it.id }
    }

    private suspend fun recordPrivateMangaKeys(keys: Set<String>) {
        if (keys.isEmpty()) return
        val existing = loadMetaStringSet(META_PRIVATE_MANGA_KEYS)
        if (!existing.containsAll(keys)) {
            saveMetaStringSet(META_PRIVATE_MANGA_KEYS, existing + keys)
        }
    }

    companion object {
        private val CATEGORY_ALIASES_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
        const val COMPACTION_FILE_THRESHOLD = 40
        const val COMPACTION_OPS_THRESHOLD = 1_000
        const val SQLITE_IN_CHUNK_SIZE = 500
        const val OUTBOX_BATCH_SIZE = 500

        // A file that stays unreadable for at least this long and this many syncs is skipped, so one bad file can't
        // fail sync forever. The peer's next snapshot still carries the skipped changes.
        const val FAILED_FILE_GRACE_MS = 24L * 60L * 60L * 1_000L
        const val FAILED_FILE_MIN_ATTEMPTS = 5
        private const val SEED_TX_BATCH_SIZE = 1_000
        private const val META_PRIVATE_MANGA_KEYS = "profiles:known_private_manga_keys"
        private const val CONTENT_TYPE_JSON = "application/json; charset=utf-8"
        private const val CONTENT_TYPE_GZIP = "application/gzip"
        private const val CONTENT_TYPE_OCTET_STREAM = "application/octet-stream"
    }
}
