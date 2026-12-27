package mihon.sync.engine

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import mihon.sync.model.SyncChapterMetadata
import mihon.sync.model.SyncMangaMetadata
import mihon.sync.model.SyncMangaRef
import mihon.sync.model.SyncOpType
import mihon.sync.model.SyncOperation
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class DeltaCodecTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    @Test
    fun `gzip jsonl round-trip keeps delta payloads tiny under 2 KB`() {
        val ops = listOf(
            SyncOperation(
                opId = "op-1",
                deviceId = "dev-a",
                seq = 1,
                timestamp = 1_700_000_000_000L,
                type = SyncOpType.CHAPTER_PROGRESS,
                manga = SyncMangaRef(12345L, "/manga/one-piece"),
                mangaMeta = SyncMangaMetadata(title = "One Piece", thumbnailUrl = "https://cdn.example/op.jpg"),
                chapter = SyncChapterMetadata(url = "/ch/1100", name = "Chapter 1100", chapterNumber = 1100.0),
                read = false,
                bookmark = false,
                lastPageRead = 12,
            ),
            SyncOperation(
                opId = "op-2",
                deviceId = "dev-a",
                seq = 2,
                timestamp = 1_700_000_005_000L,
                type = SyncOpType.HISTORY_UPSERT,
                manga = SyncMangaRef(12345L, "/manga/one-piece"),
                mangaMeta = SyncMangaMetadata(title = "One Piece"),
                chapter = SyncChapterMetadata(url = "/ch/1100", name = "Chapter 1100", chapterNumber = 1100.0),
                readAtMs = 1_700_000_005_000L,
                readDurationMs = 95_000L,
            ),
        )

        val encoded = DeltaCodec.encodeGzipJsonl(ops, json)
        encoded.size shouldBeLessThan 2048
        DeltaCodec.decodeGzipJsonl(encoded, json) shouldBe ops
    }

    @Test
    fun `operation types from newer app versions are skipped without losing the rest of the file`() {
        val known = SyncOperation(
            opId = "op-1",
            deviceId = "dev-a",
            seq = 1,
            timestamp = 1L,
            type = SyncOpType.CATEGORY_UPSERT,
            categoryName = "Reading",
        )
        val knownLine = json.encodeToString(SyncOperation.serializer(), known)
        val unknownLine = knownLine.replace("CATEGORY_UPSERT", "FROM_THE_FUTURE")

        DeltaCodec.decodeGzipJsonl(gzip("$unknownLine\n$knownLine\n"), json) shouldBe listOf(known)
        DeltaCodec.decodeGzipJsonl(gzip("[$unknownLine,$knownLine]"), json) shouldBe listOf(known)
    }

    private fun gzip(text: String): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { it.write(text.toByteArray()) }
    }.toByteArray()

    @Test
    fun `compaction collapses repeated chapter progress and removes superseded old favorite after migration`() {
        val oldRef = SyncMangaRef(1L, "/old/manga")
        val newRef = SyncMangaRef(2L, "/new/manga")
        val ch = SyncChapterMetadata(url = "/ch/1", name = "Ch. 1", chapterNumber = 1.0)

        val ops = listOf(
            SyncOperation("1", "dev-a", 1, 1000L, SyncOpType.MANGA_FAVORITE, manga = oldRef, favorite = true),
            SyncOperation(
                "2",
                "dev-a",
                2,
                1100L,
                SyncOpType.CHAPTER_PROGRESS,
                manga = oldRef,
                chapter = ch,
                lastPageRead = 3,
            ),
            SyncOperation(
                "3",
                "dev-a",
                3,
                1200L,
                SyncOpType.CHAPTER_PROGRESS,
                manga = oldRef,
                chapter = ch,
                lastPageRead = 9,
                read = true,
            ),
            SyncOperation(
                "4",
                "dev-a",
                4,
                2000L,
                SyncOpType.MANGA_MIGRATED,
                manga = oldRef,
                targetManga = newRef,
                replaceOld = true,
            ),
        )

        val compacted = DeltaCodec.compactOperations(ops)
        compacted shouldHaveSize 2
        compacted[0].opId shouldBe "3"
        compacted[0].lastPageRead shouldBe 9
        compacted[1].opId shouldBe "4"
        compacted[1].type shouldBe SyncOpType.MANGA_MIGRATED
    }

    @Test
    fun `decodeGzipJsonl transparently decodes legacy gzipped JSON array payloads from older msync clients`() {
        val legacyJsonArray = """
            [
              {"opId":"web-1","deviceId":"web-abc","seq":1,"timestamp":1700000000000,"type":"MANGA_FAVORITE","manga":{"source":1,"url":"/manga/solo"},"favorite":true},
              {"opId":"web-2","deviceId":"web-abc","seq":2,"timestamp":1700000001000,"type":"CHAPTER_PROGRESS","manga":{"source":1,"url":"/manga/solo"},"chapter":{"url":"/ch/1","name":"Ch 1","chapterNumber":1.0},"read":true,"lastPageRead":15}
            ]
        """.trimIndent()
        val gz = java.io.ByteArrayOutputStream().use { baos ->
            java.util.zip.GZIPOutputStream(baos).use { it.write(legacyJsonArray.toByteArray(Charsets.UTF_8)) }
            baos.toByteArray()
        }

        val decoded = DeltaCodec.decodeGzipJsonl(gz, json)
        decoded shouldHaveSize 2
        decoded[0].opId shouldBe "web-1"
        decoded[0].type shouldBe SyncOpType.MANGA_FAVORITE
        decoded[0].favorite shouldBe true
        decoded[1].opId shouldBe "web-2"
        decoded[1].type shouldBe SyncOpType.CHAPTER_PROGRESS
        decoded[1].read shouldBe true
        decoded[1].lastPageRead shouldBe 15
    }

    @Test
    fun `compaction drops superseded CATEGORY_DELETED when the same category is re-created later`() {
        val ops = listOf(
            SyncOperation(
                opId = "1",
                deviceId = "dev-a",
                seq = 1,
                timestamp = 1000L,
                type = SyncOpType.CATEGORY_DELETE,
                categoryName = "Action",
            ),
            SyncOperation(
                opId = "2",
                deviceId = "dev-a",
                seq = 2,
                timestamp = 2000L,
                type = SyncOpType.CATEGORY_UPSERT,
                categoryName = "Action",
            ),
        )

        val compacted = DeltaCodec.compactOperations(ops)
        compacted shouldHaveSize 1
        compacted.first().type shouldBe SyncOpType.CATEGORY_UPSERT
        compacted.first().categoryName shouldBe "Action"
    }
}
