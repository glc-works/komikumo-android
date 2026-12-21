// Adapted from https://github.com/glc-works/komikumo
// Copyright GLC Works, Apache-2.0

package mihon.feature.portable

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Bridge into the embedded Rust `msync-core` native engine (`libmsync_uniffi.so`) via UniFFI.
 *
 * Executes Tier-3 `wasmi` sandboxed WASM plugins and community Aidoku `.aix` WebAssembly sources
 * directly inside MSync without APK extension installation.
 */
object RustCoreBridge {

    const val CORE_VERSION = "0.5.1"

    val isAvailable: Boolean by lazy {
        runCatching {
            val res = uniffi.msync_uniffi.canonicalizeTag("Fantasy")
            res.contains("\"ok\":true")
        }.getOrDefault(false)
    }

    fun coreInfo(): JsonObject? = runCatching {
        unwrapEnvelope(uniffi.msync_uniffi.coreInfo()).jsonObject
    }.getOrNull()

    @Serializable
    data class AidokuRepoEntryDto(
        val id: String,
        val name: String,
        val version: Int,
        val iconUrl: String = "",
        val downloadUrl: String,
        val languages: List<String> = listOf("multi"),
        val contentRating: Int = 0,
        val isNsfw: Boolean = false,
        val baseUrl: String? = null,
    )

    @Serializable
    data class AidokuRepoSummaryDto(
        val name: String,
        val indexUrl: String,
        val sources: List<AidokuRepoEntryDto> = emptyList(),
    )

    @Serializable
    data class AidokuAixInfoDto(
        val id: String,
        val name: String,
        val version: Int,
        val languages: List<String> = listOf("multi"),
        val baseUrl: String? = null,
        val contentRating: Int = 0,
        val isNsfw: Boolean = false,
        val wasmBytesLen: Int = 0,
        val hasListingProvider: Boolean = false,
        val hasImageRequestProvider: Boolean = false,
        val hasHome: Boolean = false,
        val iconPngBase64: String? = null,
    )

    @Serializable
    data class AidokuMangaDetailsDto(
        val key: String,
        val title: String,
        val cover: String? = null,
        val author: String? = null,
        val artist: String? = null,
        val description: String? = null,
        val url: String? = null,
        val status: Int = 0,
        val canonicalTags: List<String> = emptyList(),
    )

    @Serializable
    data class AidokuMangaUpdateDto(
        val manga: AidokuMangaDetailsDto,
        val chapters: List<PortableChapterItem> = emptyList(),
    )

    @Serializable
    data class AidokuPageResultDto(
        val pages: PortablePageList,
        val pageHeaders: Map<String, Map<String, String>> = emptyMap(),
    )

    @Serializable
    private data class AidokuSearchInput(
        val query: String? = null,
        val page: Int = 1,
        val listingId: String? = null,
        val allowNsfw: Boolean = false,
    )

    @Serializable
    private data class AidokuMangaUpdateInput(
        val mangaKey: String,
        val needsDetails: Boolean = true,
        val needsChapters: Boolean = true,
        val allowNsfw: Boolean = false,
    )

    @Serializable
    private data class AidokuPageListInput(
        val mangaKey: String,
        val chapterKey: String,
        val allowNsfw: Boolean = false,
    )

    @Serializable
    private data class RustVerifyBundleRequest(
        val bundleJson: String,
        val expectedSha256Hex: String? = null,
    )

    @Serializable
    private data class RustBuildRequestInput(
        val bundle: PluginBundle,
        val allowNsfw: Boolean = false,
        val action: JsonObject,
    )

    @Serializable
    private data class RustParseResponseInput(
        val bundle: PluginBundle,
        val action: JsonObject,
        val requestUrl: String,
        val status: Int,
        val body: String,
    )

    @Serializable
    private data class RustHttpSpecDto(
        val method: String = "GET",
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val body: String? = null,
    )

    private fun requireNative() {
        if (!isAvailable) {
            throw PortablePluginException.InvalidManifest(
                "WASM plugin requires embedded Rust msync-core native library (libmsync_uniffi.so)",
            )
        }
    }

    private fun unwrapEnvelope(rawJson: String): JsonElement {
        val root = PortablePluginSecurity.json.parseToJsonElement(rawJson).jsonObject
        val ok = root["ok"]?.jsonPrimitive?.booleanOrNull == true
        if (!ok) {
            val err = root["error"]?.jsonPrimitive?.contentOrNull ?: "Rust msync-core operation failed"
            val errorCode = root["errorCode"]?.jsonPrimitive?.contentOrNull
            throw mapRustError(err, errorCode)
        }
        return root["data"] ?: throw PortablePluginException.InvalidManifest("Missing data field from Rust core")
    }

    private fun mapRustError(message: String, errorCode: String? = null): Exception {
        when (errorCode) {
            "NSFW_BLOCKED" -> return PortablePluginException.NsfwBlocked(message)
            "CHALLENGE_REQUIRED" -> return PortablePluginException.ChallengeRequired(message)
            "PRIVATE_IP_BLOCKED" -> return PortablePluginException.PrivateIpBlocked(message)
            "HOST_NOT_ALLOWED" -> return PortablePluginException.HostNotAllowed(message)
            "INSECURE_SCHEME" -> return PortablePluginException.InsecureScheme(message)
            "SIGNATURE_INVALID" -> return PortablePluginException.SignatureInvalid(message)
        }
        val lower = message.lowercase()
        return when {
            lower.contains("nsfw source") && lower.contains("blocked") -> PortablePluginException.NsfwBlocked(message)
            lower.contains("webview verification required") -> PortablePluginException.ChallengeRequired(message)
            lower.contains("private/loopback") -> PortablePluginException.PrivateIpBlocked(message)
            lower.contains("not in plugin allowed_hosts") -> PortablePluginException.HostNotAllowed(message)
            lower.contains("scheme must be https") -> PortablePluginException.InsecureScheme(message)
            lower.contains("signature") || lower.contains("sha-256") ->
                PortablePluginException.SignatureInvalid(message)
            else -> PortablePluginException.InvalidManifest(message)
        }
    }

    fun validateWasmBundle(bundleJson: String, expectedSha256Hex: String? = null) {
        requireNative()
        val reqJson = PortablePluginSecurity.json.encodeToString(
            RustVerifyBundleRequest.serializer(),
            RustVerifyBundleRequest(bundleJson = bundleJson, expectedSha256Hex = expectedSha256Hex),
        )
        unwrapEnvelope(uniffi.msync_uniffi.verifySourcePluginBundle(reqJson))
    }

    fun buildRequest(bundle: PluginBundle, allowNsfw: Boolean, action: JsonObject): PortableHttpRequestSpec {
        requireNative()
        val reqJson = PortablePluginSecurity.json.encodeToString(
            RustBuildRequestInput.serializer(),
            RustBuildRequestInput(bundle = bundle, allowNsfw = allowNsfw, action = action),
        )
        val data = unwrapEnvelope(uniffi.msync_uniffi.buildSourcePluginRequest(reqJson))
        val dto = PortablePluginSecurity.json.decodeFromString(RustHttpSpecDto.serializer(), data.toString())
        return PortableHttpRequestSpec(
            method = dto.method,
            url = dto.url,
            headers = dto.headers,
            body = dto.body,
        )
    }

    fun parseSearchResponse(
        bundle: PluginBundle,
        action: JsonObject,
        requestUrl: String,
        status: Int,
        body: String,
    ): PortableSearchPage {
        val data = invokeParse(bundle, action, requestUrl, status, body).jsonObject
        val pageElem = data["page"] ?: error("Rust core missing 'page' field")
        return PortablePluginSecurity.json.decodeFromString(PortableSearchPage.serializer(), pageElem.toString())
    }

    fun parseChaptersResponse(
        bundle: PluginBundle,
        action: JsonObject,
        requestUrl: String,
        status: Int,
        body: String,
    ): List<PortableChapterItem> {
        val data = invokeParse(bundle, action, requestUrl, status, body).jsonObject
        val chElem = data["chapters"] ?: error("Rust core missing 'chapters' field")
        return PortablePluginSecurity.json.decodeFromString(
            ListSerializer(PortableChapterItem.serializer()),
            chElem.toString(),
        )
    }

    fun parsePagesResponse(
        bundle: PluginBundle,
        action: JsonObject,
        requestUrl: String,
        status: Int,
        body: String,
    ): PortablePageList {
        val data = invokeParse(bundle, action, requestUrl, status, body).jsonObject
        val pagesElem = data["pages"] ?: error("Rust core missing 'pages' field")
        return PortablePluginSecurity.json.decodeFromString(PortablePageList.serializer(), pagesElem.toString())
    }

    fun parseAidokuRepoIndex(
        indexJson: String,
        indexUrl: String,
        allowNsfw: Boolean,
    ): AidokuRepoSummaryDto {
        requireNative()
        val data = unwrapEnvelope(
            uniffi.msync_uniffi.parseAidokuRepoIndex(indexJson, indexUrl, allowNsfw),
        )
        return PortablePluginSecurity.json.decodeFromString(AidokuRepoSummaryDto.serializer(), data.toString())
    }

    fun inspectAidokuAix(aixBase64: String): AidokuAixInfoDto {
        requireNative()
        val data = unwrapEnvelope(uniffi.msync_uniffi.inspectAidokuAixBase64(aixBase64))
        return PortablePluginSecurity.json.decodeFromString(AidokuAixInfoDto.serializer(), data.toString())
    }

    fun aidokuSearch(
        aixBase64: String,
        query: String?,
        page: Int,
        listingId: String? = null,
        allowNsfw: Boolean = false,
        http: uniffi.msync_uniffi.AidokuHttpBridge,
    ): PortableSearchPage {
        requireNative()
        val reqJson = PortablePluginSecurity.json.encodeToString(
            AidokuSearchInput.serializer(),
            AidokuSearchInput(
                query = query,
                page = page.coerceAtLeast(1),
                listingId = listingId,
                allowNsfw = allowNsfw,
            ),
        )
        val data = unwrapEnvelope(uniffi.msync_uniffi.aidokuSearch(aixBase64, reqJson, http))
        return PortablePluginSecurity.json.decodeFromString(PortableSearchPage.serializer(), data.toString())
    }

    fun aidokuMangaUpdate(
        aixBase64: String,
        mangaKey: String,
        needsDetails: Boolean,
        needsChapters: Boolean,
        allowNsfw: Boolean,
        http: uniffi.msync_uniffi.AidokuHttpBridge,
    ): AidokuMangaUpdateDto {
        requireNative()
        val reqJson = PortablePluginSecurity.json.encodeToString(
            AidokuMangaUpdateInput.serializer(),
            AidokuMangaUpdateInput(
                mangaKey = mangaKey,
                needsDetails = needsDetails,
                needsChapters = needsChapters,
                allowNsfw = allowNsfw,
            ),
        )
        val data = unwrapEnvelope(uniffi.msync_uniffi.aidokuMangaUpdate(aixBase64, reqJson, http))
        return PortablePluginSecurity.json.decodeFromString(AidokuMangaUpdateDto.serializer(), data.toString())
    }

    fun aidokuPageList(
        aixBase64: String,
        mangaKey: String,
        chapterKey: String,
        allowNsfw: Boolean,
        http: uniffi.msync_uniffi.AidokuHttpBridge,
    ): AidokuPageResultDto {
        requireNative()
        val reqJson = PortablePluginSecurity.json.encodeToString(
            AidokuPageListInput.serializer(),
            AidokuPageListInput(mangaKey = mangaKey, chapterKey = chapterKey, allowNsfw = allowNsfw),
        )
        val data = unwrapEnvelope(uniffi.msync_uniffi.aidokuPageList(aixBase64, reqJson, http))
        return PortablePluginSecurity.json.decodeFromString(AidokuPageResultDto.serializer(), data.toString())
    }

    private fun invokeParse(
        bundle: PluginBundle,
        action: JsonObject,
        requestUrl: String,
        status: Int,
        body: String,
    ): JsonElement {
        requireNative()
        val reqJson = PortablePluginSecurity.json.encodeToString(
            RustParseResponseInput.serializer(),
            RustParseResponseInput(
                bundle = bundle,
                action = action,
                requestUrl = requestUrl,
                status = status,
                body = body,
            ),
        )
        return unwrapEnvelope(uniffi.msync_uniffi.parseSourcePluginResponse(reqJson))
    }
}
