package mihon.sync

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mihon.sync.crypto.SyncE2eCipher
import mihon.sync.engine.DeltaCodec
import mihon.sync.model.CanonicalMetadataMapper
import mihon.sync.model.SyncOperation
import mihon.sync.remote.S3SigV4Signer
import mihon.sync.remote.S3Storage
import mihon.sync.remote.WebDavStorage
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * Runs the fixtures shared with komikumo-core and the web client. The files are an unchanged copy, see
 * `src/test/resources/vectors/README.md` before editing one.
 */
class SharedVectorsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `title normalization`() = check("title-normalization") { input ->
        JsonPrimitive(CanonicalMetadataMapper.normalizeTitleForFingerprint(input.text()))
    }

    @Test
    fun `S3 signature`() = check("s3-sigv4") { input ->
        val payload = Base64.getDecoder().decode(input["payloadBase64"].text())
        val method = input["method"].text()
        val contentType = input["contentType"]?.text()?.toMediaType()
        val signed = S3SigV4Signer.sign(
            request = Request.Builder()
                .url(input["url"].text())
                .method(method, if (method == "PUT") payload.toRequestBody(contentType) else null)
                .build(),
            payloadBytes = payload,
            accessKeyId = input["accessKey"].text(),
            secretAccessKey = input["secretKey"].text(),
            region = input["region"].text(),
            now = LocalDateTime.parse(input["amzDate"].text(), AMZ_DATE).toInstant(ZoneOffset.UTC),
        )
        JsonPrimitive(signed.header("Authorization"))
    }

    @Test
    fun `MSE2 envelope`() = check("mse2-envelope") { input ->
        val envelope = Base64.getDecoder().decode(input["envelopeBase64"].text())
        val plaintext = runCatching { SyncE2eCipher.decrypt(input["passphrase"].text(), envelope) }
        JsonPrimitive(plaintext.getOrNull()?.toString(Charsets.UTF_8))
    }

    @Test
    fun compaction() = check("compaction") { input ->
        val operations = input.jsonArray.map { json.decodeFromJsonElement(SyncOperation.serializer(), it) }
        JsonArray(DeltaCodec.compactOperations(operations).map { JsonPrimitive(it.opId) })
    }

    @Test
    fun `operations written by core`() = cases("sync-op-wire").forEach { case ->
        withClue(case["id"].text()) {
            val original = runCatching { decode(case["input"].text()) }
            val fromCore = runCatching { decode(case["coreOutput"].text()) }
            val readAs = when {
                original.isFailure || fromCore.isFailure -> "fails"
                original == fromCore -> "same"
                else -> "different"
            }
            readAs shouldBe case["kotlinReadsCoreOutputAs"].text()
        }
    }

    @Test
    fun `manga key`() = check("manga-key") { input ->
        JsonPrimitive(decode(input.text()).manga?.key())
    }

    @Test
    fun `WebDAV listing`() = check("webdav-listing") { input ->
        strings(WebDavStorage.parseDirectChildDirectories(input["xml"].text(), input["basePath"].text()))
    }

    @Test
    fun `S3 listing`() = check("s3-listing") { input ->
        strings(S3Storage.parseCommonPrefixes(input["xml"].text(), input["prefix"].text()))
    }

    private fun decode(line: String) = json.decodeFromString(SyncOperation.serializer(), line)

    private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

    private fun check(domain: String, run: (JsonElement) -> JsonElement) = cases(domain).forEach { case ->
        withClue("$domain/${case["id"].text()}") {
            run(case.getValue("input")) shouldBe expected(case)
        }
    }

    private fun expected(case: JsonObject): JsonElement {
        val values = case["expectedBy"]?.jsonObject ?: return case.getValue("expected")
        withClue("the values no longer differ, use expected") { values.values.toSet().size shouldNotBe 1 }
        return values.getValue("kotlin")
    }

    private fun cases(domain: String): List<JsonObject> {
        val text = checkNotNull(javaClass.getResource("/vectors/$domain.json")).readText()
        return json.parseToJsonElement(text).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    }

    private operator fun JsonElement.get(key: String): JsonElement? = jsonObject[key]

    private fun JsonElement?.text(): String = checkNotNull(this?.jsonPrimitive?.contentOrNull)

    private companion object {
        val AMZ_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
    }
}
