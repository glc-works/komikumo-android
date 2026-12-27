package mihon.sync.engine

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Encodes/decodes gzipped JSONL delta batches (under `ops/` and `snapshot-*.jsonl.gz`) and compacts
 * accumulated per-device operations into a minimal canonical snapshot.
 */
object DeltaCodec {

    fun encodeGzipJsonl(operations: List<SyncOperation>, json: Json): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).bufferedWriter(Charsets.UTF_8).use { writer ->
            for (op in operations) {
                writer.write(json.encodeToString(SyncOperation.serializer(), op))
                writer.newLine()
            }
        }
        return out.toByteArray()
    }

    private const val MAX_DECOMPRESSED_BYTES = 64L * 1024L * 1024L

    private class BoundedInputStream(
        private val delegate: java.io.InputStream,
        private val maxBytes: Long,
    ) : java.io.InputStream() {
        private var bytesRead = 0L

        override fun read(): Int {
            val b = delegate.read()
            if (b != -1) {
                bytesRead++
                if (bytesRead > maxBytes) {
                    throw IllegalArgumentException("Decompressed sync payload exceeds safety limit ($maxBytes bytes)")
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = delegate.read(b, off, len)
            if (count > 0) {
                bytesRead += count
                if (bytesRead > maxBytes) {
                    throw IllegalArgumentException("Decompressed sync payload exceeds safety limit ($maxBytes bytes)")
                }
            }
            return count
        }

        override fun close() {
            delegate.close()
        }
    }

    fun decodeGzipJsonl(bytes: ByteArray, json: Json): List<SyncOperation> {
        if (bytes.isEmpty()) return emptyList()
        BoundedInputStream(GZIPInputStream(ByteArrayInputStream(bytes)), MAX_DECOMPRESSED_BYTES)
            .bufferedReader(Charsets.UTF_8)
            .use { reader ->
                var firstLine: String? = null
                while (true) {
                    val raw = reader.readLine() ?: return emptyList()
                    val trimmed = raw.trim()
                    if (trimmed.isNotEmpty()) {
                        firstLine = trimmed
                        break
                    }
                }
                val start = firstLine ?: return emptyList()
                if (start.startsWith("[")) {
                    val all = StringBuilder(start)
                    while (true) {
                        val next = reader.readLine() ?: break
                        all.append('\n').append(next)
                    }
                    return json.parseToJsonElement(all.toString()).jsonArray
                        .mapNotNull { decodeKnownOperation(it.toString(), json) }
                }
                val result = mutableListOf<SyncOperation>()
                decodeKnownOperation(start, json)?.let { result += it }
                while (true) {
                    val raw = reader.readLine() ?: break
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) continue
                    decodeKnownOperation(trimmed, json)?.let { result += it }
                }
                return result
            }
    }

    /** Returns null for an operation type added by a newer app version, so it can't make the whole file unreadable. */
    private fun decodeKnownOperation(text: String, json: Json): SyncOperation? = try {
        json.decodeFromString(SyncOperation.serializer(), text)
    } catch (e: SerializationException) {
        val type = (json.parseToJsonElement(text) as? JsonObject)?.get("type") as? JsonPrimitive
        if (type == null || !type.isString || SyncOpType.entries.any { it.name == type.content }) throw e
        null
    }

    /**
     * Compacts a device's historical operation log by keeping only the latest authoritative op per entity key
     * (preserving tombstones, deletions, and migration events so late-joining devices still converge cleanly).
     */
    fun compactOperations(operations: List<SyncOperation>): List<SyncOperation> {
        val ordered = operations.sortedWith(compareBy<SyncOperation> { it.seq }.thenBy { it.timestamp })
        val latestByKey = linkedMapOf<String, SyncOperation>()
        var lastClearAllAt = Long.MIN_VALUE

        for (op in ordered) {
            when (op.type) {
                SyncOpType.HISTORY_CLEAR_ALL -> {
                    lastClearAllAt = maxOf(lastClearAllAt, op.timestamp)
                    latestByKey.entries.removeAll { (_, existing) ->
                        (existing.type == SyncOpType.HISTORY_UPSERT || existing.type == SyncOpType.HISTORY_DELETE) &&
                            existing.timestamp <= lastClearAllAt
                    }
                    latestByKey["history_all"] = op
                }
                SyncOpType.HISTORY_UPSERT -> {
                    if (op.timestamp <= lastClearAllAt) continue
                    val key = "history:${op.manga?.key()}|${op.chapter?.url}"
                    val prev = latestByKey[key]
                    if (prev == null || op.timestamp >= prev.timestamp) {
                        latestByKey[key] = op
                    }
                }
                SyncOpType.HISTORY_DELETE -> {
                    val key = if (op.chapter != null) {
                        "history:${op.manga?.key()}|${op.chapter.url}"
                    } else {
                        val mangaPrefix = "history:${op.manga?.key()}|"
                        latestByKey.entries.removeAll { (k, existing) ->
                            k.startsWith(mangaPrefix) && existing.timestamp <= op.timestamp
                        }
                        "history_manga_del:${op.manga?.key()}"
                    }
                    latestByKey[key] = op
                }
                SyncOpType.CHAPTER_PROGRESS -> {
                    val key = "chapter:${op.manga?.key()}|${op.chapter?.url}"
                    latestByKey[key] = op
                }
                SyncOpType.MANGA_FAVORITE -> {
                    latestByKey["fav:${op.manga?.key()}"] = op
                }
                SyncOpType.MANGA_CATEGORIES -> {
                    latestByKey["mcats:${op.manga?.key()}"] = op
                }
                SyncOpType.CATEGORY_UPSERT -> {
                    val prevName = op.previousCategoryName
                    if (prevName != null && prevName != op.categoryName) {
                        latestByKey.remove("cat:$prevName")
                    }
                    latestByKey.remove("cat_del:${op.categoryName}")
                    latestByKey["cat:${op.categoryName}"] = op
                }
                SyncOpType.CATEGORY_DELETE -> {
                    latestByKey.remove("cat:${op.categoryName}")
                    latestByKey["cat_del:${op.categoryName}"] = op
                }
                SyncOpType.CATEGORY_REORDER -> {
                    latestByKey["cat_order"] = op
                }
                SyncOpType.EXTENSION_STORE_UPSERT -> {
                    latestByKey.remove("ext_del:${op.extensionStoreUrl}")
                    latestByKey["ext:${op.extensionStoreUrl}"] = op
                }
                SyncOpType.EXTENSION_STORE_DELETE -> {
                    latestByKey.remove("ext:${op.extensionStoreUrl}")
                    latestByKey["ext_del:${op.extensionStoreUrl}"] = op
                }
                SyncOpType.MANGA_MIGRATED -> {
                    val oldKey = op.manga?.key()
                    if (op.replaceOld == true && oldKey != null) {
                        latestByKey.remove("fav:$oldKey")
                    }
                    latestByKey["migrated:$oldKey->${op.targetManga?.key()}"] = op
                }
                SyncOpType.WORK_MERGE -> {
                    val key = "work_link:${op.manga?.key() ?: op.sourceWorkId}"
                    latestByKey[key] = op
                }
                SyncOpType.WORK_SPLIT -> {
                    val key = "work_link:${op.manga?.key() ?: op.sourceWorkId}"
                    latestByKey[key] = op
                }
                SyncOpType.TRACK_UPSERT -> {
                    val trackerId = op.track?.trackerId ?: op.trackerId ?: continue
                    val key = "track:${op.manga?.key()}|$trackerId"
                    latestByKey.remove("track_del:${op.manga?.key()}|$trackerId")
                    latestByKey[key] = op
                }
                SyncOpType.TRACK_DELETE -> {
                    val trackerId = op.trackerId ?: op.track?.trackerId ?: continue
                    latestByKey.remove("track:${op.manga?.key()}|$trackerId")
                    latestByKey["track_del:${op.manga?.key()}|$trackerId"] = op
                }
                SyncOpType.PORTABLE_REPO_UPSERT -> {
                    val url = op.portableRepoUrl?.takeIf { it.isNotBlank() } ?: continue
                    latestByKey.remove("portable_repo_del:$url")
                    latestByKey["portable_repo:$url"] = op
                }
                SyncOpType.PORTABLE_REPO_DELETE -> {
                    val url = op.portableRepoUrl?.takeIf { it.isNotBlank() } ?: continue
                    latestByKey.remove("portable_repo:$url")
                    latestByKey["portable_repo_del:$url"] = op
                }
            }
        }
        return latestByKey.values.sortedWith(compareBy<SyncOperation> { it.seq }.thenBy { it.timestamp })
    }
}
