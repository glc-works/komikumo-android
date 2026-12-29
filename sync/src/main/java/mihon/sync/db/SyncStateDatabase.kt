package mihon.sync.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mihon.sync.model.OpFileEntry
import mihon.sync.model.SyncInstalledExtension
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import mihon.sync.model.TombstoneKind

data class OutboxRow(
    val seq: Long,
    val opId: String,
    val entityKey: String,
    val opType: SyncOpType,
    val operation: SyncOperation,
    val createdAt: Long,
)

data class PeerCursor(
    val deviceId: String,
    val lastSeq: Long,
    val lastHeadUpdatedAt: Long,
    val updatedAt: Long,
)

/** A peer's sync file that couldn't be read and is retried on later syncs. */
@Serializable
data class FailedPeerFile(
    val file: String,
    val attempts: Int,
    val firstFailedAtMs: Long,
)

/**
 * Isolated local SQLite database (`sync_state.db`) for outbox queuing, peer cursors, anti-zombie tombstones,
 * and idempotent operation replay. Kept separate from Mihon's `tachiyomi.db` so upstream `.sqm` migrations
 * stay completely untouched.
 */
class SyncStateDatabase(
    private val driver: SQLiteDriver,
    private val path: String,
    private val json: Json,
) {
    private val mutex = Mutex()
    private var connection: SQLiteConnection? = null

    private suspend inline fun <T> withDbLock(crossinline block: () -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock { block() }
        }

    private fun openLocked(): SQLiteConnection {
        connection?.let { return it }
        return driver.open(path).also { conn ->
            if (path != ":memory:") {
                runCatching { conn.execSQL("PRAGMA journal_mode = WAL") }
                runCatching { conn.execSQL("PRAGMA synchronous = NORMAL") }
            }
            runCatching { conn.execSQL("PRAGMA busy_timeout = 3000") }
            conn.execSQL(
                """
                CREATE TABLE IF NOT EXISTS sync_outbox (
                    seq INTEGER PRIMARY KEY AUTOINCREMENT,
                    op_id TEXT NOT NULL UNIQUE,
                    entity_key TEXT NOT NULL,
                    op_type TEXT NOT NULL,
                    payload TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    pushed_at INTEGER
                )
                """.trimIndent(),
            )
            conn.execSQL("CREATE INDEX IF NOT EXISTS idx_sync_outbox_pending ON sync_outbox(pushed_at, seq)")
            conn.execSQL(
                "CREATE INDEX IF NOT EXISTS idx_sync_outbox_entity ON sync_outbox(entity_key, op_type, pushed_at)",
            )
            conn.execSQL(
                """
                CREATE TABLE IF NOT EXISTS sync_peer_cursors (
                    device_id TEXT PRIMARY KEY,
                    last_seq INTEGER NOT NULL,
                    last_head_updated_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            conn.execSQL(
                """
                CREATE TABLE IF NOT EXISTS sync_tombstones (
                    entity_key TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    deleted_at INTEGER NOT NULL,
                    PRIMARY KEY (entity_key, kind)
                )
                """.trimIndent(),
            )
            conn.execSQL(
                """
                CREATE TABLE IF NOT EXISTS sync_applied_ops (
                    op_id TEXT PRIMARY KEY,
                    applied_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            conn.execSQL(
                """
                CREATE TABLE IF NOT EXISTS sync_meta (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                )
                """.trimIndent(),
            )
            conn.execSQL(
                """
                CREATE TABLE IF NOT EXISTS sync_entity_clocks (
                    entity_key TEXT PRIMARY KEY,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            connection = conn
        }
    }

    /**
     * Enqueues a local sync operation. If an unpushed op with the same `(entityKey, opType)` already exists
     * and [coalesce] is true, replaces it in place so rapid edits stay tiny.
     */
    suspend fun enqueueOutbox(
        entityKey: String,
        operation: SyncOperation,
        coalesce: Boolean = true,
    ): Long = withDbLock {
        val conn = openLocked()
        val payload = json.encodeToString(SyncOperation.serializer(), operation)
        if (coalesce) {
            conn.prepare(
                "DELETE FROM sync_outbox WHERE entity_key = ? AND op_type = ? AND pushed_at IS NULL",
            ).use { stmt ->
                stmt.bindText(1, entityKey)
                stmt.bindText(2, operation.type.name)
                stmt.step()
            }
        }
        conn.prepare(
            "INSERT INTO sync_outbox (op_id, entity_key, op_type, payload, created_at, pushed_at) VALUES (?, ?, ?, ?, ?, NULL)",
        ).use { stmt ->
            stmt.bindText(1, operation.opId)
            stmt.bindText(2, entityKey)
            stmt.bindText(3, operation.type.name)
            stmt.bindText(4, payload)
            stmt.bindLong(5, operation.timestamp)
            stmt.step()
        }
        conn.prepare("SELECT last_insert_rowid()").use { stmt ->
            if (stmt.step()) stmt.getLong(0) else 0L
        }
    }

    /**
     * Enqueues a batch of operations inside a single SQLite transaction so initial library seeding
     * completes in milliseconds instead of thousands of individual commits.
     */
    suspend fun enqueueOutboxBatch(
        items: List<Pair<String, SyncOperation>>,
        coalesce: Boolean = true,
    ) = withDbLock {
        if (items.isEmpty()) return@withDbLock
        val conn = openLocked()
        conn.execSQL("BEGIN IMMEDIATE")
        try {
            val deleteStmt = if (coalesce) {
                conn.prepare("DELETE FROM sync_outbox WHERE entity_key = ? AND op_type = ? AND pushed_at IS NULL")
            } else {
                null
            }
            val insertStmt = conn.prepare(
                "INSERT INTO sync_outbox (op_id, entity_key, op_type, payload, created_at, pushed_at) VALUES (?, ?, ?, ?, ?, NULL)",
            )
            try {
                for ((entityKey, operation) in items) {
                    val payload = json.encodeToString(SyncOperation.serializer(), operation)
                    if (deleteStmt != null) {
                        deleteStmt.reset()
                        deleteStmt.clearBindings()
                        deleteStmt.bindText(1, entityKey)
                        deleteStmt.bindText(2, operation.type.name)
                        deleteStmt.step()
                    }
                    insertStmt.reset()
                    insertStmt.clearBindings()
                    insertStmt.bindText(1, operation.opId)
                    insertStmt.bindText(2, entityKey)
                    insertStmt.bindText(3, operation.type.name)
                    insertStmt.bindText(4, payload)
                    insertStmt.bindLong(5, operation.timestamp)
                    insertStmt.step()
                }
            } finally {
                deleteStmt?.close()
                insertStmt.close()
            }
            conn.execSQL("COMMIT")
        } catch (e: Throwable) {
            runCatching { conn.execSQL("ROLLBACK") }
            throw e
        }
    }

    suspend fun getPendingOutbox(limit: Int = 500): List<OutboxRow> = withDbLock {
        val conn = openLocked()
        val rows = mutableListOf<OutboxRow>()
        conn.prepare(
            "SELECT seq, op_id, entity_key, op_type, payload, created_at FROM sync_outbox WHERE pushed_at IS NULL ORDER BY seq ASC LIMIT ?",
        ).use { stmt ->
            stmt.bindLong(1, limit.toLong())
            while (stmt.step()) {
                val seq = stmt.getLong(0)
                val opId = stmt.getText(1)
                val entityKey = stmt.getText(2)
                val opType = SyncOpType.valueOf(stmt.getText(3))
                val op = json.decodeFromString(SyncOperation.serializer(), stmt.getText(4)).copy(seq = seq)
                val createdAt = stmt.getLong(5)
                rows += OutboxRow(seq, opId, entityKey, opType, op, createdAt)
            }
        }
        rows
    }

    suspend fun getAllOutbox(limit: Int = 200_000): List<SyncOperation> = withDbLock {
        val conn = openLocked()
        val ops = mutableListOf<SyncOperation>()
        conn.prepare(
            "SELECT seq, payload FROM sync_outbox ORDER BY seq ASC LIMIT ?",
        ).use { stmt ->
            stmt.bindLong(1, limit.toLong())
            while (stmt.step()) {
                val seq = stmt.getLong(0)
                ops += json.decodeFromString(SyncOperation.serializer(), stmt.getText(1)).copy(seq = seq)
            }
        }
        ops
    }

    suspend fun getPendingOutboxCount(): Int = withDbLock {
        val conn = openLocked()
        conn.prepare("SELECT COUNT(*) FROM sync_outbox WHERE pushed_at IS NULL").use { stmt ->
            if (stmt.step()) stmt.getLong(0).toInt() else 0
        }
    }

    suspend fun markOutboxPushed(maxSeq: Long, pushedAtMs: Long) = withDbLock {
        val conn = openLocked()
        conn.prepare("UPDATE sync_outbox SET pushed_at = ? WHERE seq <= ? AND pushed_at IS NULL").use { stmt ->
            stmt.bindLong(1, pushedAtMs)
            stmt.bindLong(2, maxSeq)
            stmt.step()
        }
    }

    suspend fun prunePushedOutboxUpTo(maxSeq: Long) = withDbLock {
        val conn = openLocked()
        conn.prepare("DELETE FROM sync_outbox WHERE seq <= ? AND pushed_at IS NOT NULL").use { stmt ->
            stmt.bindLong(1, maxSeq)
            stmt.step()
        }
    }

    /**
     * Deletes historical pushed outbox rows up to [maxSeq] whose [seq] was superseded during compaction,
     * keeping the minimal [keepSeqs] needed for future snapshot compaction and custom-profile removal tracking.
     */
    suspend fun pruneSupersededPushedOutbox(maxSeq: Long, keepSeqs: Set<Long>): Int = withDbLock {
        val conn = openLocked()
        val staleSeqs = mutableListOf<Long>()
        conn.prepare("SELECT seq FROM sync_outbox WHERE seq <= ? AND pushed_at IS NOT NULL").use { stmt ->
            stmt.bindLong(1, maxSeq)
            while (stmt.step()) {
                val seq = stmt.getLong(0)
                if (seq !in keepSeqs) {
                    staleSeqs += seq
                }
            }
        }
        if (staleSeqs.isEmpty()) return@withDbLock 0
        conn.execSQL("BEGIN IMMEDIATE")
        try {
            conn.prepare("DELETE FROM sync_outbox WHERE seq = ?").use { del ->
                for (seq in staleSeqs) {
                    del.reset()
                    del.bindLong(1, seq)
                    del.step()
                }
            }
            conn.execSQL("COMMIT")
        } catch (e: Exception) {
            runCatching { conn.execSQL("ROLLBACK") }
            throw e
        }
        staleSeqs.size
    }

    suspend fun getPeerCursor(deviceId: String): PeerCursor? = withDbLock {
        val conn = openLocked()
        conn.prepare(
            "SELECT device_id, last_seq, last_head_updated_at, updated_at FROM sync_peer_cursors WHERE device_id = ?",
        ).use { stmt ->
            stmt.bindText(1, deviceId)
            if (stmt.step()) {
                PeerCursor(
                    deviceId = stmt.getText(0),
                    lastSeq = stmt.getLong(1),
                    lastHeadUpdatedAt = stmt.getLong(2),
                    updatedAt = stmt.getLong(3),
                )
            } else {
                null
            }
        }
    }

    suspend fun setPeerCursor(deviceId: String, lastSeq: Long, lastHeadUpdatedAt: Long, updatedAt: Long) =
        withDbLock {
            val conn = openLocked()
            conn.prepare(
                """
                INSERT INTO sync_peer_cursors (device_id, last_seq, last_head_updated_at, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(device_id) DO UPDATE SET
                    last_seq = excluded.last_seq,
                    last_head_updated_at = excluded.last_head_updated_at,
                    updated_at = excluded.updated_at
                """.trimIndent(),
            ).use { stmt ->
                stmt.bindText(1, deviceId)
                stmt.bindLong(2, lastSeq)
                stmt.bindLong(3, lastHeadUpdatedAt)
                stmt.bindLong(4, updatedAt)
                stmt.step()
            }
        }

    /** Makes the next sync of [profileId] read every device again, e.g. after the profile was deleted and re-added. */
    suspend fun clearProfilePeerCursors(profileId: String) = withDbLock {
        val prefix = "$profileId:"
        openLocked().prepare("DELETE FROM sync_peer_cursors WHERE substr(device_id, 1, ?) = ?").use { stmt ->
            stmt.bindLong(1, prefix.length.toLong())
            stmt.bindText(2, prefix)
            stmt.step()
        }
    }

    suspend fun recordTombstone(entityKey: String, kind: TombstoneKind, deletedAt: Long) = withDbLock {
        val conn = openLocked()
        conn.prepare(
            """
            INSERT INTO sync_tombstones (entity_key, kind, deleted_at)
            VALUES (?, ?, ?)
            ON CONFLICT(entity_key, kind) DO UPDATE SET
                deleted_at = MAX(sync_tombstones.deleted_at, excluded.deleted_at)
            """.trimIndent(),
        ).use { stmt ->
            stmt.bindText(1, entityKey)
            stmt.bindText(2, kind.wireName)
            stmt.bindLong(3, deletedAt)
            stmt.step()
        }
    }

    suspend fun getTombstone(entityKey: String, kind: TombstoneKind): Long? = withDbLock {
        val conn = openLocked()
        conn.prepare(
            "SELECT deleted_at FROM sync_tombstones WHERE entity_key = ? AND kind = ?",
        ).use { stmt ->
            stmt.bindText(1, entityKey)
            stmt.bindText(2, kind.wireName)
            if (stmt.step()) stmt.getLong(0) else null
        }
    }

    suspend fun getAllTombstones(): Map<Pair<String, String>, Long> = withDbLock {
        val conn = openLocked()
        val result = hashMapOf<Pair<String, String>, Long>()
        conn.prepare("SELECT entity_key, kind, deleted_at FROM sync_tombstones").use { stmt ->
            while (stmt.step()) {
                result[stmt.getText(0) to stmt.getText(1)] = stmt.getLong(2)
            }
        }
        result
    }

    suspend fun recordTombstonesBatch(entries: List<Triple<String, TombstoneKind, Long>>) = withDbLock {
        if (entries.isEmpty()) return@withDbLock
        val conn = openLocked()
        conn.execSQL("BEGIN IMMEDIATE")
        try {
            val stmt = conn.prepare(
                """
                INSERT INTO sync_tombstones (entity_key, kind, deleted_at)
                VALUES (?, ?, ?)
                ON CONFLICT(entity_key, kind) DO UPDATE SET
                    deleted_at = MAX(sync_tombstones.deleted_at, excluded.deleted_at)
                """.trimIndent(),
            )
            try {
                for ((entityKey, kind, deletedAt) in entries) {
                    stmt.reset()
                    stmt.clearBindings()
                    stmt.bindText(1, entityKey)
                    stmt.bindText(2, kind.wireName)
                    stmt.bindLong(3, deletedAt)
                    stmt.step()
                }
            } finally {
                stmt.close()
            }
            conn.execSQL("COMMIT")
        } catch (e: Throwable) {
            runCatching { conn.execSQL("ROLLBACK") }
            throw e
        }
    }

    suspend fun getAllEntityClocks(): Map<String, Long> = withDbLock {
        val conn = openLocked()
        val result = hashMapOf<String, Long>()
        conn.prepare("SELECT entity_key, updated_at FROM sync_entity_clocks").use { stmt ->
            while (stmt.step()) {
                result[stmt.getText(0)] = stmt.getLong(1)
            }
        }
        result
    }

    suspend fun isOpApplied(opId: String): Boolean = withDbLock {
        val conn = openLocked()
        conn.prepare("SELECT 1 FROM sync_applied_ops WHERE op_id = ?").use { stmt ->
            stmt.bindText(1, opId)
            stmt.step()
        }
    }

    suspend fun markOpApplied(opId: String, appliedAt: Long) = withDbLock {
        val conn = openLocked()
        conn.prepare(
            "INSERT OR IGNORE INTO sync_applied_ops (op_id, applied_at) VALUES (?, ?)",
        ).use { stmt ->
            stmt.bindText(1, opId)
            stmt.bindLong(2, appliedAt)
            stmt.step()
        }
    }

    suspend fun getAppliedOpIds(opIds: Collection<String>): Set<String> = withDbLock {
        if (opIds.isEmpty()) return@withDbLock emptySet()
        val conn = openLocked()
        val applied = hashSetOf<String>()
        for (chunk in opIds.distinct().chunked(500)) {
            val placeholders = List(chunk.size) { "?" }.joinToString(",")
            conn.prepare("SELECT op_id FROM sync_applied_ops WHERE op_id IN ($placeholders)").use { stmt ->
                chunk.forEachIndexed { index, id -> stmt.bindText(index + 1, id) }
                while (stmt.step()) {
                    applied += stmt.getText(0)
                }
            }
        }
        applied
    }

    suspend fun markOpsApplied(opIds: Collection<String>, appliedAt: Long) = withDbLock {
        if (opIds.isEmpty()) return@withDbLock
        val conn = openLocked()
        conn.execSQL("BEGIN IMMEDIATE")
        try {
            val stmt = conn.prepare("INSERT OR IGNORE INTO sync_applied_ops (op_id, applied_at) VALUES (?, ?)")
            try {
                for (opId in opIds) {
                    stmt.reset()
                    stmt.clearBindings()
                    stmt.bindText(1, opId)
                    stmt.bindLong(2, appliedAt)
                    stmt.step()
                }
            } finally {
                stmt.close()
            }
            conn.execSQL("COMMIT")
        } catch (e: Throwable) {
            runCatching { conn.execSQL("ROLLBACK") }
            throw e
        }
    }

    suspend fun getMeta(key: String): String? = withDbLock {
        val conn = openLocked()
        conn.prepare("SELECT value FROM sync_meta WHERE key = ?").use { stmt ->
            stmt.bindText(1, key)
            if (stmt.step()) stmt.getText(0) else null
        }
    }

    suspend fun setMeta(key: String, value: String) = withDbLock {
        val conn = openLocked()
        conn.prepare(
            "INSERT INTO sync_meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        ).use { stmt ->
            stmt.bindText(1, key)
            stmt.bindText(2, value)
            stmt.step()
        }
    }

    suspend fun getLocalOpFiles(): List<OpFileEntry> {
        val raw = getMeta(META_OP_FILES) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<OpFileEntry>>(raw)
        }.getOrDefault(emptyList())
    }

    suspend fun setLocalOpFiles(entries: List<OpFileEntry>) {
        setMeta(META_OP_FILES, json.encodeToString(entries))
    }

    suspend fun getAllPeerCursors(): List<PeerCursor> = withDbLock {
        val conn = openLocked()
        val cursors = mutableListOf<PeerCursor>()
        conn.prepare(
            "SELECT device_id, last_seq, last_head_updated_at, updated_at FROM sync_peer_cursors ORDER BY updated_at DESC",
        ).use { stmt ->
            while (stmt.step()) {
                cursors += PeerCursor(
                    deviceId = stmt.getText(0),
                    lastSeq = stmt.getLong(1),
                    lastHeadUpdatedAt = stmt.getLong(2),
                    updatedAt = stmt.getLong(3),
                )
            }
        }
        cursors
    }

    suspend fun getPeerNames(): Map<String, String> {
        val raw = getMeta(META_PEER_NAMES) ?: return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, String>>(raw)
        }.getOrDefault(emptyMap())
    }

    suspend fun setPeerName(deviceId: String, deviceName: String) {
        val cleanName = deviceName.trim()
        if (cleanName.isEmpty()) return
        val updated = getPeerNames().toMutableMap()
        if (updated[deviceId] == cleanName) return
        updated[deviceId] = cleanName
        setMeta(META_PEER_NAMES, json.encodeToString(updated))
    }

    /** The extensions each synced device last reported, by device id. */
    suspend fun getPeerInstalledExtensions(): Map<String, List<SyncInstalledExtension>> {
        val raw = getMeta(META_PEER_EXTENSIONS) ?: return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, List<SyncInstalledExtension>>>(raw)
        }.getOrDefault(emptyMap())
    }

    suspend fun setPeerInstalledExtensions(extensions: Map<String, List<SyncInstalledExtension>>) {
        setMeta(META_PEER_EXTENSIONS, json.encodeToString(extensions))
    }

    suspend fun getFailedPeerFiles(deviceId: String): List<FailedPeerFile> {
        val raw = getMeta(META_FAILED_FILES_PREFIX + deviceId) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<FailedPeerFile>>(raw)
        }.getOrDefault(emptyList())
    }

    suspend fun setFailedPeerFiles(deviceId: String, files: List<FailedPeerFile>) {
        setMeta(META_FAILED_FILES_PREFIX + deviceId, json.encodeToString(files))
    }

    suspend fun getEntityClock(entityKey: String): Long? = withDbLock {
        val conn = openLocked()
        conn.prepare("SELECT updated_at FROM sync_entity_clocks WHERE entity_key = ?").use { stmt ->
            stmt.bindText(1, entityKey)
            if (stmt.step()) stmt.getLong(0) else null
        }
    }

    suspend fun recordEntityClock(entityKey: String, updatedAt: Long) = withDbLock {
        val conn = openLocked()
        conn.prepare(
            """
            INSERT INTO sync_entity_clocks (entity_key, updated_at)
            VALUES (?, ?)
            ON CONFLICT(entity_key) DO UPDATE SET
                updated_at = MAX(sync_entity_clocks.updated_at, excluded.updated_at)
            """.trimIndent(),
        ).use { stmt ->
            stmt.bindText(1, entityKey)
            stmt.bindLong(2, updatedAt)
            stmt.step()
        }
    }

    suspend fun recordEntityClocksBatch(entries: List<Pair<String, Long>>) = withDbLock {
        if (entries.isEmpty()) return@withDbLock
        val conn = openLocked()
        conn.execSQL("BEGIN IMMEDIATE")
        try {
            val stmt = conn.prepare(
                """
                INSERT INTO sync_entity_clocks (entity_key, updated_at)
                VALUES (?, ?)
                ON CONFLICT(entity_key) DO UPDATE SET
                    updated_at = MAX(sync_entity_clocks.updated_at, excluded.updated_at)
                """.trimIndent(),
            )
            try {
                for ((key, ts) in entries) {
                    stmt.reset()
                    stmt.bindText(1, key)
                    stmt.bindLong(2, ts)
                    stmt.step()
                }
            } finally {
                stmt.close()
            }
            conn.execSQL("COMMIT")
        } catch (e: Throwable) {
            runCatching { conn.execSQL("ROLLBACK") }
            throw e
        }
    }

    /**
     * Computes per-manga cloud sync status directly from local `sync_outbox` and `sync_entity_clocks`
     * without requiring any remote network requests.
     */
    suspend fun getMangaCloudSyncStates(
        mangaKeys: Collection<String>,
    ): Map<String, MangaCloudSyncSnapshot> = withDbLock {
        if (mangaKeys.isEmpty()) return@withDbLock emptyMap()
        val wanted = mangaKeys.toHashSet()
        val pendingCounts = HashMap<String, Int>()
        val lastSynced = HashMap<String, Long>()
        val conn = openLocked()

        conn.prepare("SELECT entity_key, pushed_at FROM sync_outbox").use { stmt ->
            while (stmt.step()) {
                val entityKey = stmt.getText(0)
                val mangaKey = extractMangaKeyFromEntityKey(entityKey) ?: continue
                if (mangaKey !in wanted) continue
                if (stmt.isNull(1)) {
                    pendingCounts[mangaKey] = (pendingCounts[mangaKey] ?: 0) + 1
                } else {
                    val pushedAt = stmt.getLong(1)
                    val prev = lastSynced[mangaKey]
                    if (prev == null || pushedAt > prev) {
                        lastSynced[mangaKey] = pushedAt
                    }
                }
            }
        }

        conn.prepare("SELECT entity_key, updated_at FROM sync_entity_clocks WHERE entity_key LIKE 'manga_synced:%'")
            .use { stmt ->
                while (stmt.step()) {
                    val entityKey = stmt.getText(0)
                    val mangaKey = entityKey.removePrefix("manga_synced:")
                    if (mangaKey !in wanted) continue
                    val ts = stmt.getLong(1)
                    val prev = lastSynced[mangaKey]
                    if (prev == null || ts > prev) {
                        lastSynced[mangaKey] = ts
                    }
                }
            }

        wanted.associateWith { key ->
            val pending = pendingCounts[key] ?: 0
            val syncedAt = lastSynced[key]
            MangaCloudSyncSnapshot(
                pendingOpCount = pending,
                lastSyncedAtMs = syncedAt,
                hasEverSynced = syncedAt != null,
            )
        }
    }

    suspend fun clearAllState() = withDbLock {
        val conn = openLocked()
        conn.execSQL("DELETE FROM sync_outbox")
        conn.execSQL("DELETE FROM sync_peer_cursors")
        conn.execSQL("DELETE FROM sync_tombstones")
        conn.execSQL("DELETE FROM sync_applied_ops")
        conn.execSQL("DELETE FROM sync_meta")
        conn.execSQL("DELETE FROM sync_entity_clocks")
    }

    suspend fun close() = withDbLock {
        connection?.close()
        connection = null
    }

    companion object {
        const val DB_NAME = "sync_state.db"
        const val META_HEAD_SEQ = "local_head_seq"
        const val META_SNAPSHOT_SEQ = "local_snapshot_seq"
        const val META_SNAPSHOT_FILE = "local_snapshot_file"
        const val META_OP_FILES = "local_op_files"
        const val META_BOOTSTRAPPED = "local_bootstrapped"
        const val META_PEER_NAMES = "peer_device_names"
        const val META_PEER_EXTENSIONS = "peer_installed_extensions"
        const val META_PUBLISHED_EXTENSIONS = "published_installed_extensions"
        private const val META_FAILED_FILES_PREFIX = "peer_failed_files:"

        internal fun extractMangaKeyFromEntityKey(entityKey: String): String? {
            val rest = when {
                entityKey.startsWith("fav:") -> return entityKey.removePrefix("fav:")
                entityKey.startsWith("mcats:") -> return entityKey.removePrefix("mcats:")
                entityKey.startsWith("manga_synced:") -> return entityKey.removePrefix("manga_synced:")
                entityKey.startsWith("chapter:") -> entityKey.removePrefix("chapter:")
                entityKey.startsWith("history:") -> entityKey.removePrefix("history:")
                entityKey.startsWith("history_del:") -> entityKey.removePrefix("history_del:")
                entityKey.startsWith("track:") -> entityKey.removePrefix("track:")
                entityKey.startsWith("track_del:") -> entityKey.removePrefix("track_del:")
                else -> return null
            }
            val firstPipe = rest.indexOf('|')
            if (firstPipe <= 0) return null
            val secondPipe = rest.indexOf('|', firstPipe + 1)
            return if (secondPipe > firstPipe) rest.substring(0, secondPipe) else rest
        }
    }
}

data class MangaCloudSyncSnapshot(
    val pendingOpCount: Int,
    val lastSyncedAtMs: Long?,
    val hasEverSynced: Boolean,
)
