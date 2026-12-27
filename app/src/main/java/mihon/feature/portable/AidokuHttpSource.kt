package mihon.feature.portable

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Sandboxed `HttpSource` executing a community Aidoku `.aix` WebAssembly source through the
 * embedded Rust `msync-core` `wasmi` runtime and Mihon's [OkHttpClient] (inheriting Android TLS,
 * DoH, and WebView Cloudflare cookies).
 */
class AidokuHttpSource(
    val bundle: PluginBundle.AidokuAix,
    private val customClient: OkHttpClient? = null,
    private val allowNsfwProvider: () -> Boolean = { true },
) : HttpSource() {

    override val name: String = bundle.manifest.name
    override val lang: String = bundle.manifest.lang
    override val supportsLatest: Boolean = true
    override val baseUrl: String = bundle.baseUrl.ifBlank {
        bundle.manifest.allowedHosts.firstOrNull()?.let { "https://$it" } ?: "https://example.invalid"
    }
    override val id: Long = PortableHttpSource.generateSourceId(
        pluginId = bundle.manifest.pluginId,
        lang = lang,
        kind = SourcePluginKind.AIDOKU_AIX,
    )

    override val client: OkHttpClient
        get() = customClient ?: super.client

    private val pageImageHeaders = ConcurrentHashMap<String, Map<String, String>>()

    @Volatile
    private var cachedAixBase64: String? = null

    private fun loadAixBase64(): String {
        cachedAixBase64?.let { return it }
        val file = File(bundle.aixFilePath)
        if (!file.isFile) {
            throw PortablePluginException.InvalidManifest(
                "Installed WASM (.aix) package missing on disk (${bundle.manifest.pluginId})",
            )
        }
        val encoded = Base64.getEncoder().encodeToString(file.readBytes())
        cachedAixBase64 = encoded
        return encoded
    }

    private fun ensureAllowed() {
        if (bundle.manifest.isNsfw && !allowNsfwProvider()) {
            throw PortablePluginException.NsfwBlocked(bundle.manifest.pluginId)
        }
    }

    private suspend fun <T> callPlugin(block: (OkHttpAidokuBridge) -> T): T {
        val bridge = OkHttpAidokuBridge(client)
        return bridge.cancellable { block(bridge) }
    }

    override suspend fun getPopularManga(page: Int): MangasPage = withContext(Dispatchers.IO) {
        ensureAllowed()
        val result = callPlugin { bridge ->
            RustCoreBridge.aidokuSearch(
                aixBase64 = loadAixBase64(),
                query = null,
                page = page,
                allowNsfw = allowNsfwProvider(),
                http = bridge,
            )
        }
        result.toMangasPage()
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = withContext(Dispatchers.IO) {
        ensureAllowed()
        val result = runCatching {
            callPlugin { bridge ->
                RustCoreBridge.aidokuSearch(
                    aixBase64 = loadAixBase64(),
                    query = null,
                    page = page,
                    listingId = "Latest",
                    allowNsfw = allowNsfwProvider(),
                    http = bridge,
                )
            }
        }.getOrElse {
            if (it is CancellationException) throw it
            callPlugin { bridge ->
                RustCoreBridge.aidokuSearch(
                    aixBase64 = loadAixBase64(),
                    query = null,
                    page = page,
                    listingId = "latest",
                    allowNsfw = allowNsfwProvider(),
                    http = bridge,
                )
            }
        }
        result.toMangasPage()
    }

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        withContext(Dispatchers.IO) {
            ensureAllowed()
            val result = callPlugin { bridge ->
                RustCoreBridge.aidokuSearch(
                    aixBase64 = loadAixBase64(),
                    query = query.ifBlank { null },
                    page = page,
                    allowNsfw = allowNsfwProvider(),
                    http = bridge,
                )
            }
            result.toMangasPage()
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = withContext(Dispatchers.IO) {
        ensureAllowed()
        val update = callPlugin { bridge ->
            RustCoreBridge.aidokuMangaUpdate(
                aixBase64 = loadAixBase64(),
                mangaKey = manga.url,
                needsDetails = fetchDetails,
                needsChapters = fetchChapters,
                allowNsfw = allowNsfwProvider(),
                http = bridge,
            )
        }
        val updatedManga = if (fetchDetails) {
            SManga.create().apply {
                url = update.manga.key.ifBlank { manga.url }
                title = update.manga.title.ifBlank { manga.title }
                thumbnail_url = update.manga.cover ?: manga.thumbnail_url
                author = update.manga.author ?: manga.author
                artist = update.manga.artist ?: manga.artist
                description = update.manga.description ?: manga.description
                genre = update.manga.canonicalTags.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: manga.genre
                status = when (update.manga.status) {
                    1 -> SManga.ONGOING
                    2 -> SManga.COMPLETED
                    3 -> SManga.CANCELLED
                    4 -> SManga.ON_HIATUS
                    else -> SManga.UNKNOWN
                }
                initialized = true
            }
        } else {
            manga
        }
        val updatedChapters = if (fetchChapters) {
            update.chapters.map { ch ->
                SChapter.create().apply {
                    url = encodeChapterRef(manga.url, ch.id)
                    name = ch.name
                    chapter_number = ch.chapterNumber?.toFloat() ?: -1f
                    scanlator = ch.scanlator
                }
            }
        } else {
            chapters
        }
        SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        ensureAllowed()
        val (mangaKey, chapterKey) = decodeChapterRef(chapter.url)
        val result = callPlugin { bridge ->
            RustCoreBridge.aidokuPageList(
                aixBase64 = loadAixBase64(),
                mangaKey = mangaKey,
                chapterKey = chapterKey,
                allowNsfw = allowNsfwProvider(),
                http = bridge,
            )
        }
        if (pageImageHeaders.size > 512) {
            pageImageHeaders.clear()
        }
        for ((imgUrl, hdrs) in result.pageHeaders) {
            pageImageHeaders[imgUrl] = hdrs
        }
        result.pages.pageUrls.mapIndexed { idx, imgUrl ->
            Page(index = idx, url = "", imageUrl = imgUrl)
        }
    }

    @Deprecated("Overrides HttpSource template method")
    override fun imageRequest(page: Page): Request {
        val imgUrl = requireNotNull(page.imageUrl) { "Missing imageUrl on WASM plugin page" }
        PortablePluginSecurity.extractHttpsHost(imgUrl)
        val extra = pageImageHeaders[imgUrl]
        val mergedHeaders = if (extra.isNullOrEmpty()) {
            headers
        } else {
            headers.newBuilder().apply {
                for ((k, v) in extra) {
                    set(k, v)
                }
            }.build()
        }
        return GET(imgUrl, mergedHeaders)
    }

    private fun PortableSearchPage.toMangasPage(): MangasPage {
        val mangas = items.map { item ->
            SManga.create().apply {
                url = item.id
                title = item.title
                author = item.author
                thumbnail_url = item.thumbnailUrl
                genre = item.canonicalTags.takeIf { it.isNotEmpty() }?.joinToString(", ")
                initialized = false
            }
        }
        return MangasPage(mangas = mangas, hasNextPage = hasNextPage)
    }

    companion object {
        private const val CHAPTER_REF_PREFIX = "aidoku::"

        fun encodeChapterRef(mangaKey: String, chapterKey: String): String {
            val encManga = URLEncoder.encode(mangaKey, Charsets.UTF_8.name())
            val encChapter = URLEncoder.encode(chapterKey, Charsets.UTF_8.name())
            return "$CHAPTER_REF_PREFIX$encManga::$encChapter"
        }

        fun decodeChapterRef(raw: String): Pair<String, String> {
            if (!raw.startsWith(CHAPTER_REF_PREFIX)) {
                return "" to raw
            }
            val rest = raw.removePrefix(CHAPTER_REF_PREFIX)
            val idx = rest.indexOf("::")
            if (idx < 0) return "" to raw
            val mangaKey = URLDecoder.decode(rest.substring(0, idx), Charsets.UTF_8.name())
            val chapterKey = URLDecoder.decode(rest.substring(idx + 2), Charsets.UTF_8.name())
            return mangaKey to chapterKey
        }
    }
}
