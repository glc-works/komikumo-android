package mihon.feature.portable

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

const val PORTABLE_PLUGIN_ABI_VERSION = 1
const val PORTABLE_REPO_SCHEMA_VERSION = 1

@Immutable
@Serializable
data class SourcePluginManifest(
    val pluginId: String,
    val name: String,
    val lang: String,
    val version: String,
    val abiVersion: Int = PORTABLE_PLUGIN_ABI_VERSION,
    val isNsfw: Boolean = false,
    val allowedHosts: List<String>,
    val maxRequestsPerMinute: Int = 30,
    val iconUrl: String? = null,
)

@Immutable
@Serializable
enum class SourcePluginKind {
    @SerialName("declarative_json")
    DECLARATIVE_JSON,

    @SerialName("declarative_html")
    DECLARATIVE_HTML,

    @SerialName("wasm_sandbox")
    WASM_SANDBOX,

    @SerialName("aidoku_aix")
    AIDOKU_AIX,

    @SerialName("js_sandbox")
    JS_SANDBOX,

    @SerialName("opds_catalog")
    OPDS_CATALOG,

    @SerialName("rss_webcomic")
    RSS_WEBCOMIC,

    @SerialName("webdav_archive")
    WEBDAV_ARCHIVE,
}

@Immutable
@Serializable
enum class PortableRepoFormat {
    @SerialName("msync_signed")
    MSYNC_SIGNED,

    @SerialName("aidoku_index")
    AIDOKU_INDEX,

    @SerialName("opds_feed")
    OPDS_FEED,

    @SerialName("rss_feed")
    RSS_FEED,

    @SerialName("webdav_remote")
    WEBDAV_REMOTE,
}

@Immutable
@Serializable
data class PluginRepoEntry(
    val manifest: SourcePluginManifest,
    val kind: SourcePluginKind,
    val pluginUrl: String,
    val sha256Hex: String,
    val iconUrl: String = "",
    val aidokuVersion: Int = 0,
)

@Immutable
@Serializable
data class PluginRepoIndex(
    val schemaVersion: Int = PORTABLE_REPO_SCHEMA_VERSION,
    val repoId: String,
    val name: String,
    val website: String? = null,
    val signingKeyHex: String,
    val updatedAtMs: Long,
    val plugins: List<PluginRepoEntry> = emptyList(),
)

@Immutable
@Serializable
data class SignedPluginRepoIndex(
    val payloadJson: String,
    val signatureHex: String,
)

@Immutable
@Serializable
data class VerifiedPluginRepo(
    val repoId: String,
    val name: String,
    val website: String? = null,
    val signingKeyHex: String,
    val updatedAtMs: Long,
    val plugins: List<PluginRepoEntry>,
)

@Immutable
@Serializable
data class HtmlSearchSelectors(
    val item: String,
    val title: String,
    val url: String,
    val author: String? = null,
    val cover: String? = null,
    val coverAttr: String? = null,
    val tags: String? = null,
    val nextPage: String? = null,
)

@Immutable
@Serializable
data class HtmlChapterSelectors(
    val item: String,
    val name: String,
    val url: String,
    val scanlator: String? = null,
)

@Immutable
@Serializable
data class HtmlPageSelectors(
    val image: String,
    val imageAttr: String? = null,
    val scriptJsonExtractor: String? = null,
)

@Immutable
@Serializable
@JsonClassDiscriminator("kind")
sealed interface PluginBundle {
    val manifest: SourcePluginManifest

    @Immutable
    @Serializable
    @SerialName("declarative_json")
    data class DeclarativeJson(
        override val manifest: SourcePluginManifest,
        val searchUrlTemplate: String,
        val popularUrlTemplate: String? = null,
        val latestUrlTemplate: String? = null,
        val chaptersUrlTemplate: String,
        val pagesUrlTemplate: String,
        val baseUrl: String? = null,
        val responseFormat: String? = null,
        val headers: Map<String, String> = emptyMap(),
    ) : PluginBundle

    @Immutable
    @Serializable
    @SerialName("declarative_html")
    data class DeclarativeHtml(
        override val manifest: SourcePluginManifest,
        val baseUrl: String,
        val searchUrlTemplate: String,
        val popularUrlTemplate: String? = null,
        val latestUrlTemplate: String? = null,
        val chaptersUrlTemplate: String? = null,
        val chaptersMethod: String? = null,
        val chaptersSuffix: String? = null,
        val pagesUrlTemplate: String? = null,
        val search: HtmlSearchSelectors,
        val chapters: HtmlChapterSelectors,
        val pages: HtmlPageSelectors,
        val headers: Map<String, String> = emptyMap(),
    ) : PluginBundle

    @Immutable
    @Serializable
    @SerialName("wasm_sandbox")
    data class WasmSandbox(
        override val manifest: SourcePluginManifest,
        val wasmBase64: String,
        val maxFuel: Long = 5_000_000L,
        val maxMemoryPages: Int = 64,
        val supportsLatest: Boolean = false,
    ) : PluginBundle

    @Immutable
    @Serializable
    @SerialName("aidoku_aix")
    data class AidokuAix(
        override val manifest: SourcePluginManifest,
        val baseUrl: String,
        val aixFilePath: String,
        val sourceVersion: Int = 1,
        val iconUrl: String = "",
    ) : PluginBundle

    @Immutable
    @Serializable
    @SerialName("js_sandbox")
    data class JsSandbox(
        override val manifest: SourcePluginManifest,
        val baseUrl: String,
        val script: String,
        val supportsLatest: Boolean = false,
        val headers: Map<String, String> = emptyMap(),
    ) : PluginBundle

    @Immutable
    @Serializable
    @SerialName("opds_catalog")
    data class OpdsCatalog(
        override val manifest: SourcePluginManifest,
        val feedUrl: String,
        val title: String = "",
        val searchTemplate: String? = null,
        val authHeader: String? = null,
    ) : PluginBundle

    @Immutable
    @Serializable
    @SerialName("rss_webcomic")
    data class RssWebcomic(
        override val manifest: SourcePluginManifest,
        val feedUrl: String,
        val title: String = "",
        val siteUrl: String? = null,
    ) : PluginBundle

    @Immutable
    @Serializable
    @SerialName("webdav_archive")
    data class WebDavArchive(
        override val manifest: SourcePluginManifest,
        val baseUrl: String,
        val title: String = "",
        val authHeader: String? = null,
    ) : PluginBundle
}

@Immutable
@Serializable
data class PortableSearchItem(
    val id: String,
    val url: String,
    val title: String,
    val author: String? = null,
    val thumbnailUrl: String? = null,
    val canonicalTags: List<String> = emptyList(),
)

@Immutable
@Serializable
data class PortableSearchPage(
    val hasNextPage: Boolean = false,
    val items: List<PortableSearchItem> = emptyList(),
)

@Immutable
@Serializable
data class PortableChapterItem(
    val id: String,
    val url: String,
    val name: String,
    val chapterNumber: Double? = null,
    val scanlator: String? = null,
)

@Immutable
@Serializable
data class PortablePageList(
    val chapterId: String,
    val pageUrls: List<String> = emptyList(),
)

@Immutable
data class VerifiedPluginBundle(
    val manifest: SourcePluginManifest,
    val kind: SourcePluginKind,
    val sha256Hex: String,
    val bundle: PluginBundle,
)

@Immutable
data class PortableHttpRequestSpec(
    val method: String = "GET",
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

@Immutable
@Serializable
data class SavedPortableRepo(
    val indexUrl: String,
    val repoId: String,
    val name: String,
    val website: String? = null,
    val signingKeyHex: String,
    val updatedAtMs: Long,
    val plugins: List<PluginRepoEntry> = emptyList(),
    val format: PortableRepoFormat = PortableRepoFormat.MSYNC_SIGNED,
)

@Immutable
@Serializable
data class InstalledPortablePlugin(
    val manifest: SourcePluginManifest,
    val kind: SourcePluginKind,
    val sha256Hex: String,
    val bundle: PluginBundle,
    val installedAtMs: Long,
    val repoIndexUrl: String? = null,
    val pluginUrl: String? = null,
    val iconUrl: String = "",
    val localIconPath: String = "",
)

@Immutable
@Serializable
data class PortableProfileStore(
    val repos: List<SavedPortableRepo> = emptyList(),
    val installedPlugins: List<InstalledPortablePlugin> = emptyList(),
    val installedPluginTombstones: Map<String, Long> = emptyMap(),
)

internal fun sanitizePublicHttpsIconUrl(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return trimmed.takeIf { runCatching { PortablePluginSecurity.extractHttpsHost(it) }.isSuccess }
}

internal fun fallbackFaviconUrl(allowedHosts: List<String>, baseUrl: String? = null): String {
    val baseHost = baseUrl?.trim()?.takeIf { it.startsWith("https://") }?.let {
        runCatching { PortablePluginSecurity.extractHttpsHost(it) }.getOrNull()
    }
    if (!baseHost.isNullOrBlank()) {
        return "https://$baseHost/favicon.ico"
    }
    for (rawHost in allowedHosts) {
        val candidate = rawHost.trim().trimStart('*').trimStart('.').lowercase()
        if (candidate.isBlank() || candidate.contains('*') || candidate.contains('/')) continue
        val url = "https://$candidate/favicon.ico"
        if (runCatching { PortablePluginSecurity.extractHttpsHost(url) }.isSuccess) {
            return url
        }
    }
    return ""
}

internal fun InstalledPortablePlugin.resolvedIconModel(): Any? {
    val localFile = localIconPath.trim().takeIf { it.isNotEmpty() }?.let { java.io.File(it) }
    if (localFile != null && localFile.exists() && localFile.isFile && localFile.length() > 0L) {
        return localFile
    }
    sanitizePublicHttpsIconUrl(iconUrl)?.let { return it }
    sanitizePublicHttpsIconUrl(manifest.iconUrl)?.let { return it }
    (bundle as? PluginBundle.AidokuAix)?.iconUrl?.let(::sanitizePublicHttpsIconUrl)?.let { return it }

    val primaryUrl = when (val b = bundle) {
        is PluginBundle.AidokuAix -> b.baseUrl
        is PluginBundle.DeclarativeHtml -> b.baseUrl
        is PluginBundle.DeclarativeJson -> b.baseUrl
        is PluginBundle.JsSandbox -> b.baseUrl
        is PluginBundle.OpdsCatalog -> b.feedUrl
        is PluginBundle.RssWebcomic -> b.siteUrl ?: b.feedUrl
        is PluginBundle.WebDavArchive -> b.baseUrl
        is PluginBundle.WasmSandbox -> null
    }
    return fallbackFaviconUrl(manifest.allowedHosts, primaryUrl).takeIf { it.isNotBlank() }
}
