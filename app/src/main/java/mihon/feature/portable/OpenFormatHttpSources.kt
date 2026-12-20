package mihon.feature.portable

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.loader.PdfPageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

internal object OpenFormatArchiveStore {
    const val INTERNAL_PATH = "/__msync_archive_entry__"
    const val INTERNAL_PDF_PATH = "/__msync_pdf_page__"
    private const val MAX_ARCHIVE_BYTES = 150 * 1024 * 1024
    private const val MAX_MEM_ARCHIVES = 4

    private val memoryCache = ConcurrentHashMap<String, ByteArray>()
    private val pdfRenderLock = Any()

    fun archiveDiskFile(cacheDir: File?, key: String, ext: String = "cbz"): File? {
        if (cacheDir == null) return null
        val dir = File(cacheDir, "open_format_archives").apply { mkdirs() }
        return File(dir, "$key.$ext")
    }

    /**
     * Ensures the archive is cached (streaming directly to disk when [cacheDir] is non-null to avoid
     * 150 MiB RAM buffers) and returns its sorted image entry names.
     */
    fun ensureZipArchiveEntries(
        cacheDir: File?,
        key: String,
        client: OkHttpClient,
        request: Request,
    ): List<String> {
        val diskFile = archiveDiskFile(cacheDir, key, "cbz")
        if (diskFile != null) {
            if (!diskFile.isFile) {
                downloadToDiskWithCap(client, request, diskFile)
                pruneDiskCache(diskFile.parentFile!!)
            }
            return OpenFormatParsers.listZipFileImageEntries(diskFile)
        }
        val bytes = memoryCache[key] ?: downloadBytesWithCap(client, request).also { putMemory(key, it) }
        return OpenFormatParsers.listArchiveImageEntries(bytes)
    }

    /**
     * Ensures a remote PDF is cached on disk and returns its page count via Android [PdfRenderer].
     */
    fun ensurePdfPageCount(
        cacheDir: File?,
        key: String,
        client: OkHttpClient,
        request: Request,
    ): Int {
        val effectiveDir = cacheDir ?: File(System.getProperty("java.io.tmpdir", "/tmp"))
        val diskFile = archiveDiskFile(effectiveDir, key, "pdf")!!
        if (!diskFile.isFile) {
            downloadToDiskWithCap(client, request, diskFile)
            pruneDiskCache(diskFile.parentFile!!)
        }
        return synchronized(pdfRenderLock) {
            ParcelFileDescriptor.open(diskFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer -> renderer.pageCount }
            }
        }
    }

    fun readZipEntryBytes(cacheDir: File?, key: String, entryName: String): ByteArray? {
        val diskFile = archiveDiskFile(cacheDir, key, "cbz")
        if (diskFile != null && diskFile.isFile) {
            return OpenFormatParsers.extractZipFileEntry(diskFile, entryName)
        }
        val mem = memoryCache[key] ?: return null
        return OpenFormatParsers.extractZipEntry(mem, entryName)
    }

    fun renderPdfPageJpeg(cacheDir: File?, key: String, pageIndex: Int): ByteArray? {
        val effectiveDir = cacheDir ?: File(System.getProperty("java.io.tmpdir", "/tmp"))
        val diskFile = archiveDiskFile(effectiveDir, key, "pdf") ?: return null
        if (!diskFile.isFile) return null
        return synchronized(pdfRenderLock) {
            ParcelFileDescriptor.open(diskFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (pageIndex !in 0 until renderer.pageCount) return@synchronized null
                    renderer.openPage(pageIndex).use { page ->
                        val (w, h) = PdfPageLoader.computePdfRenderSize(page.width, page.height)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bmp).drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val out = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
                            out.toByteArray()
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        }
    }

    fun buildSyntheticPageUrl(
        scheme: String,
        host: String,
        archiveKey: String,
        entryName: String,
    ): String {
        val encEntry = URLEncoder.encode(entryName, Charsets.UTF_8.name())
        return "$scheme://$host$INTERNAL_PATH?key=$archiveKey&entry=$encEntry"
    }

    fun buildSyntheticPdfPageUrl(
        scheme: String,
        host: String,
        archiveKey: String,
        pageIndex: Int,
    ): String = "$scheme://$host$INTERNAL_PDF_PATH?key=$archiveKey&page=$pageIndex"

    private fun putMemory(key: String, bytes: ByteArray) {
        if (memoryCache.size >= MAX_MEM_ARCHIVES) {
            memoryCache.keys.firstOrNull()?.let { memoryCache.remove(it) }
        }
        memoryCache[key] = bytes
    }

    private fun downloadToDiskWithCap(client: OkHttpClient, request: Request, target: File) {
        val tmp = File(target.parentFile, "${target.name}.part")
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} while downloading archive")
                }
                val declared = resp.body.contentLength()
                if (declared > MAX_ARCHIVE_BYTES) {
                    throw IllegalStateException("Remote archive exceeds 150 MiB limit")
                }
                val buf = ByteArray(16 * 1024)
                FileOutputStream(tmp).use { fos ->
                    resp.body.byteStream().use { input ->
                        var total = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_ARCHIVE_BYTES) {
                                throw IllegalStateException("Remote archive exceeds 150 MiB limit")
                            }
                            fos.write(buf, 0, read)
                        }
                    }
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    private fun downloadBytesWithCap(client: OkHttpClient, request: Request): ByteArray {
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} while downloading archive")
            }
            val declared = resp.body.contentLength()
            if (declared > MAX_ARCHIVE_BYTES) {
                throw IllegalStateException("Remote archive exceeds 150 MiB limit")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            resp.body.byteStream().use { input ->
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_ARCHIVE_BYTES) {
                        throw IllegalStateException("Remote archive exceeds 150 MiB limit")
                    }
                    out.write(buf, 0, read)
                }
            }
            return out.toByteArray()
        }
    }

    private fun pruneDiskCache(dir: File) {
        val files = dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".cbz") || f.name.endsWith(".pdf"))
        } ?: return
        if (files.size <= 8) return
        files.sortedBy { it.lastModified() }
            .take(files.size - 8)
            .forEach { runCatching { it.delete() } }
    }
}

internal class OpenFormatArchiveInterceptor(
    private val cacheDir: File?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath
        if (path != OpenFormatArchiveStore.INTERNAL_PATH && path != OpenFormatArchiveStore.INTERNAL_PDF_PATH) {
            return chain.proceed(request)
        }
        val key = request.url.queryParameter("key").orEmpty()
        if (path == OpenFormatArchiveStore.INTERNAL_PDF_PATH) {
            val pageIdx = request.url.queryParameter("page")?.toIntOrNull() ?: -1
            val jpegBytes = OpenFormatArchiveStore.renderPdfPageJpeg(cacheDir, key, pageIdx)
                ?: return notFoundResponse(request, "PDF page not cached")
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(jpegBytes.toResponseBody("image/jpeg".toMediaType()))
                .build()
        }
        val entryName = request.url.queryParameter("entry").orEmpty()
        val entryBytes = OpenFormatArchiveStore.readZipEntryBytes(cacheDir, key, entryName)
            ?: return notFoundResponse(request, "Archive entry not found")
        val mime = OpenFormatParsers.mimeTypeForImageName(entryName)
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(entryBytes.toResponseBody(mime.toMediaType()))
            .build()
    }

    private fun notFoundResponse(request: Request, msg: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(404)
            .message(msg)
            .body(msg.toResponseBody("text/plain".toMediaType()))
            .build()
    }
}

private const val PREF_OPEN_USERNAME = "msync_open_auth_username"
private const val PREF_OPEN_PASSWORD = "msync_open_auth_password"
private const val PREF_OPEN_AUTH_HEADER = "msync_open_auth_header"

private fun resolveAuthHeader(
    bundleAuthHeader: String?,
    prefs: SharedPreferences?,
): String? {
    val custom = prefs?.getString(PREF_OPEN_AUTH_HEADER, "")?.trim().orEmpty()
    if (custom.isNotEmpty()) return custom
    val user = prefs?.getString(PREF_OPEN_USERNAME, "")?.trim().orEmpty()
    val pass = prefs?.getString(PREF_OPEN_PASSWORD, "").orEmpty()
    if (user.isNotEmpty()) {
        val token = Base64.getEncoder().encodeToString("$user:$pass".toByteArray(Charsets.UTF_8))
        return "Basic $token"
    }
    return bundleAuthHeader?.trim()?.takeIf { it.isNotEmpty() }
}

private fun addAuthPreferences(screen: PreferenceScreen) {
    val ctx = screen.context
    EditTextPreference(ctx).apply {
        key = PREF_OPEN_USERNAME
        title = ctx.getString(mihon.i18n.fork.R.string.open_format_auth_username_title)
        summary = ctx.getString(mihon.i18n.fork.R.string.open_format_auth_username_summary)
        dialogTitle = title
        setDefaultValue("")
    }.let(screen::addPreference)

    EditTextPreference(ctx).apply {
        key = PREF_OPEN_PASSWORD
        title = ctx.getString(mihon.i18n.fork.R.string.open_format_auth_password_title)
        summary = ctx.getString(mihon.i18n.fork.R.string.open_format_auth_password_summary)
        dialogTitle = title
        setDefaultValue("")
        setOnBindEditTextListener { editText ->
            editText.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
    }.let(screen::addPreference)

    EditTextPreference(ctx).apply {
        key = PREF_OPEN_AUTH_HEADER
        title = ctx.getString(mihon.i18n.fork.R.string.open_format_auth_header_title)
        summary = ctx.getString(mihon.i18n.fork.R.string.open_format_auth_header_summary)
        dialogTitle = title
        setDefaultValue("")
        setOnBindEditTextListener { editText ->
            editText.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
    }.let(screen::addPreference)
}

/**
 * Open-standard OPDS 1.2 (Atom XML) & OPDS 2.0 (Readium JSON) catalog source with OPDS-PSE
 * page streaming and `.cbz`/`.zip` acquisition fallback.
 */
class OpdsHttpSource(
    val bundle: PluginBundle.OpdsCatalog,
    private val customClient: OkHttpClient? = null,
    private val cacheDir: File? = null,
    private val allowNsfwProvider: () -> Boolean = { true },
    private val prefsProvider: (() -> SharedPreferences?)? = null,
) : HttpSource(), ConfigurableSource {

    override val name: String = bundle.manifest.name.ifBlank { bundle.title.ifBlank { "OPDS Catalog" } }
    override val lang: String = bundle.manifest.lang
    override val supportsLatest: Boolean = true
    override val baseUrl: String = PortablePluginParser.inferOrigin(bundle.feedUrl)
        ?: "https://${bundle.manifest.allowedHosts.first().trim()}"
    override val id: Long = PortableHttpSource.generateSourceId(
        pluginId = bundle.manifest.pluginId,
        lang = lang,
        kind = SourcePluginKind.OPDS_CATALOG,
    )

    private val wrappedClient: OkHttpClient by lazy {
        val base = customClient ?: super.client
        base.newBuilder().apply {
            interceptors().add(0, OpenFormatArchiveInterceptor(cacheDir))
        }.build()
    }

    override val client: OkHttpClient
        get() = wrappedClient

    @Volatile
    private var discoveredSearchTemplate: String? = bundle.searchTemplate
    private val pageNextUrls = ConcurrentHashMap<Int, String>()
    private val entryCache = ConcurrentHashMap<String, OpdsEntry>()

    private fun readPrefs(): SharedPreferences? =
        prefsProvider?.invoke() ?: runCatching { getSourcePreferences() }.getOrNull()

    private fun ensureAllowed() {
        if (bundle.manifest.isNsfw && !allowNsfwProvider()) {
            throw PortablePluginException.NsfwBlocked(bundle.manifest.pluginId)
        }
    }

    override fun headersBuilder(): Headers.Builder {
        val builder = runCatching { super.headersBuilder() }.getOrElse { Headers.Builder() }
        builder.set(
            "Accept",
            "application/opds+json, application/atom+xml;profile=opds-catalog, application/atom+xml, application/xml, application/json, */*",
        )
        resolveAuthHeader(bundle.authHeader, readPrefs())?.let { auth ->
            builder.set("Authorization", auth)
        }
        return builder
    }

    private fun fetchFeed(url: String): OpdsFeedResult {
        PortablePluginSecurity.validateSelfHostedUrl(url, bundle.manifest.allowedHosts)
        val req = GET(url, headersBuilder().build())
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} while fetching OPDS feed")
            }
            resp.body.string()
        }
        val parsed = OpenFormatParsers.parseOpdsFeed(body, url)
        if (!parsed.searchTemplate.isNullOrBlank()) {
            discoveredSearchTemplate = parsed.searchTemplate
        }
        return parsed
    }

    private fun fetchFeedWithAutoDescent(startUrl: String, maxDepth: Int = 2): OpdsFeedResult {
        var current = fetchFeed(startUrl)
        var visited = setOf(startUrl)
        repeat(maxDepth) {
            val next = OpenFormatParsers.pickOpdsAutoDescendLink(current) ?: return current
            if (next in visited) return current
            visited = visited + next
            current = fetchFeed(next)
        }
        return current
    }

    override suspend fun getPopularManga(page: Int): MangasPage = withContext(Dispatchers.IO) {
        ensureAllowed()
        val feed = if (page <= 1) {
            fetchFeedWithAutoDescent(bundle.feedUrl)
        } else {
            val nextUrl = pageNextUrls[page] ?: return@withContext MangasPage(emptyList(), false)
            fetchFeed(nextUrl)
        }
        if (!feed.nextHref.isNullOrBlank()) {
            pageNextUrls[page + 1] = feed.nextHref
        }
        toMangasPage(feed)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = getPopularManga(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        withContext(Dispatchers.IO) {
            ensureAllowed()
            val trimmed = query.trim()
            val tpl = discoveredSearchTemplate
            if (trimmed.isNotEmpty() && !tpl.isNullOrBlank()) {
                val searchUrl = tpl.replace("{searchTerms}", PortablePluginParser.urlEncode(trimmed), ignoreCase = true)
                val feed = fetchFeed(searchUrl)
                return@withContext toMangasPage(feed)
            }
            val feed = fetchFeedWithAutoDescent(bundle.feedUrl)
            val filtered = if (trimmed.isEmpty()) {
                feed
            } else {
                feed.copy(
                    entries = feed.entries.filter {
                        it.title.contains(trimmed, ignoreCase = true) ||
                            it.author?.contains(trimmed, ignoreCase = true) == true
                    },
                    nextHref = null,
                )
            }
            toMangasPage(filtered)
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = withContext(Dispatchers.IO) {
        ensureAllowed()
        val cached = entryCache[manga.url]
        val updatedManga = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = cached?.title ?: manga.title
                author = cached?.author ?: manga.author
                description = cached?.summary ?: manga.description
                thumbnail_url = cached?.thumbnailUrl ?: manga.thumbnail_url
                initialized = true
            }
        } else {
            manga
        }

        val updatedChapters = if (fetchChapters) {
            when {
                manga.url.startsWith(SUBSECTION_PREFIX) -> {
                    val subUrl = manga.url.removePrefix(SUBSECTION_PREFIX)
                    val subFeed = fetchFeedWithAutoDescent(subUrl, maxDepth = 1)
                    subFeed.entries.mapIndexedNotNull { idx, entry ->
                        val target =
                            encodeChapterTarget(entry).takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
                        SChapter.create().apply {
                            url = target
                            name = entry.title
                            chapter_number = PortablePluginParser.extractChapterNumber(entry.title)?.toFloat()
                                ?: (subFeed.entries.size - idx).toFloat()
                        }
                    }
                }
                else -> {
                    listOf(
                        SChapter.create().apply {
                            url = manga.url
                            name = cached?.title ?: manga.title.ifBlank { "Volume 1" }
                            chapter_number = 1f
                        },
                    )
                }
            }
        } else {
            chapters
        }
        SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        ensureAllowed()
        val target = chapter.url
        return@withContext when {
            target.startsWith(PSE_PREFIX) -> {
                val payload = target.removePrefix(PSE_PREFIX)
                val sep = payload.indexOf("::")
                val count = payload.substring(0, sep).toIntOrNull()?.coerceAtLeast(0) ?: 0
                val tpl = payload.substring(sep + 2)
                (0 until count).map { idx ->
                    val pageUrl = tpl.replace("{pageNumber}", idx.toString(), ignoreCase = true)
                    PortablePluginSecurity.validateSelfHostedUrl(pageUrl, bundle.manifest.allowedHosts)
                    Page(index = idx, url = "", imageUrl = pageUrl)
                }
            }
            target.startsWith(MANIFEST_PREFIX) -> {
                val manifestUrl = target.removePrefix(MANIFEST_PREFIX)
                val feed = fetchFeed(manifestUrl)
                feed.readingOrderImageUrls.mapIndexed { idx, imgUrl ->
                    PortablePluginSecurity.validateSelfHostedUrl(imgUrl, bundle.manifest.allowedHosts)
                    Page(index = idx, url = "", imageUrl = imgUrl)
                }
            }
            target.startsWith(PDF_PREFIX) -> {
                val pdfUrl = target.removePrefix(PDF_PREFIX)
                val host = PortablePluginSecurity.validateSelfHostedUrl(pdfUrl, bundle.manifest.allowedHosts)
                val scheme = if (pdfUrl.startsWith("http://")) "http" else "https"
                val key = PortablePluginSecurity.sha256Hex(pdfUrl.toByteArray(Charsets.UTF_8)).take(24)
                val count = OpenFormatArchiveStore.ensurePdfPageCount(
                    cacheDir = cacheDir,
                    key = key,
                    client = client,
                    request = GET(pdfUrl, headersBuilder().build()),
                )
                (0 until count).map { idx ->
                    Page(
                        index = idx,
                        url = "",
                        imageUrl = OpenFormatArchiveStore.buildSyntheticPdfPageUrl(scheme, host, key, idx),
                    )
                }
            }
            target.startsWith(ARCHIVE_PREFIX) -> {
                val archiveUrl = target.removePrefix(ARCHIVE_PREFIX)
                val host = PortablePluginSecurity.validateSelfHostedUrl(archiveUrl, bundle.manifest.allowedHosts)
                val scheme = if (archiveUrl.startsWith("http://")) "http" else "https"
                val key = PortablePluginSecurity.sha256Hex(archiveUrl.toByteArray(Charsets.UTF_8)).take(24)
                val entries = OpenFormatArchiveStore.ensureZipArchiveEntries(
                    cacheDir = cacheDir,
                    key = key,
                    client = client,
                    request = GET(archiveUrl, headersBuilder().build()),
                )
                entries.mapIndexed { idx, entryName ->
                    Page(
                        index = idx,
                        url = "",
                        imageUrl = OpenFormatArchiveStore.buildSyntheticPageUrl(scheme, host, key, entryName),
                    )
                }
            }
            else -> emptyList()
        }
    }

    @Deprecated("Overrides HttpSource template method")
    override fun imageRequest(page: Page): Request {
        val imgUrl = requireNotNull(page.imageUrl) { "Missing imageUrl on OPDS page" }
        PortablePluginSecurity.validateSelfHostedUrl(imgUrl, bundle.manifest.allowedHosts)
        return GET(imgUrl, headersBuilder().build())
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        addAuthPreferences(screen)
    }

    private fun toMangasPage(feed: OpdsFeedResult): MangasPage {
        val mangas = feed.entries.mapNotNull { entry ->
            val targetUrl = when {
                !entry.subsectionHref.isNullOrBlank() -> "$SUBSECTION_PREFIX${entry.subsectionHref}"
                else -> encodeChapterTarget(entry).takeIf { it.isNotBlank() }
            } ?: return@mapNotNull null
            entryCache[targetUrl] = entry
            val safeThumb = entry.thumbnailUrl?.takeIf { u ->
                runCatching { PortablePluginSecurity.validateSelfHostedUrl(u, bundle.manifest.allowedHosts) }.isSuccess
            }
            SManga.create().apply {
                url = targetUrl
                title = entry.title
                author = entry.author
                description = entry.summary
                thumbnail_url = safeThumb
                initialized = true
            }
        }
        return MangasPage(mangas = mangas, hasNextPage = !feed.nextHref.isNullOrBlank())
    }

    private fun encodeChapterTarget(entry: OpdsEntry): String {
        val isPdfAcq = entry.acquisitionType?.contains("pdf", ignoreCase = true) == true ||
            entry.acquisitionHref?.endsWith(".pdf", ignoreCase = true) == true
        return when {
            !entry.pseHref.isNullOrBlank() && entry.pseCount > 0 ->
                "$PSE_PREFIX${entry.pseCount}::${entry.pseHref}"
            !entry.manifestHref.isNullOrBlank() ->
                "$MANIFEST_PREFIX${entry.manifestHref}"
            !entry.acquisitionHref.isNullOrBlank() && isPdfAcq ->
                "$PDF_PREFIX${entry.acquisitionHref}"
            !entry.acquisitionHref.isNullOrBlank() ->
                "$ARCHIVE_PREFIX${entry.acquisitionHref}"
            else -> ""
        }
    }

    companion object {
        private const val SUBSECTION_PREFIX = "opds-sub::"
        private const val PSE_PREFIX = "opds-pse::"
        private const val MANIFEST_PREFIX = "opds-manifest::"
        private const val ARCHIVE_PREFIX = "opds-archive::"
        private const val PDF_PREFIX = "opds-pdf::"
    }
}

/**
 * Open-standard RSS 2.0 & Atom 1.0 webcomic feed source.
 * Extracts comic strip images directly from `<enclosure>`, `<media:content>`, and inline HTML `<img>`
 * elements, falling back to fetching the episode page when inline images are absent.
 */
class RssWebcomicHttpSource(
    val bundle: PluginBundle.RssWebcomic,
    private val customClient: OkHttpClient? = null,
    private val allowNsfwProvider: () -> Boolean = { true },
) : HttpSource() {

    override val name: String = bundle.manifest.name.ifBlank { bundle.title.ifBlank { "Webcomic Feed" } }
    override val lang: String = bundle.manifest.lang
    override val supportsLatest: Boolean = true
    override val baseUrl: String = bundle.siteUrl?.trimEnd('/')
        ?: PortablePluginParser.inferOrigin(bundle.feedUrl)
        ?: "https://${bundle.manifest.allowedHosts.first().trim()}"
    override val id: Long = PortableHttpSource.generateSourceId(
        pluginId = bundle.manifest.pluginId,
        lang = lang,
        kind = SourcePluginKind.RSS_WEBCOMIC,
    )

    override val client: OkHttpClient
        get() = customClient ?: super.client

    private fun ensureAllowed() {
        if (bundle.manifest.isNsfw && !allowNsfwProvider()) {
            throw PortablePluginException.NsfwBlocked(bundle.manifest.pluginId)
        }
    }

    override fun headersBuilder(): Headers.Builder {
        return runCatching { super.headersBuilder() }.getOrElse { Headers.Builder() }
    }

    @Volatile
    private var cachedFeed: RssFeedResult? = null

    @Volatile
    private var cachedFeedAtMs: Long = 0L

    private fun fetchFeed(forceRefresh: Boolean = false): RssFeedResult {
        val now = System.currentTimeMillis()
        val existing = cachedFeed
        if (!forceRefresh && existing != null && now - cachedFeedAtMs < FEED_CACHE_TTL_MS) {
            return existing
        }
        PortablePluginSecurity.validateSandboxedUrl(bundle.feedUrl, bundle.manifest.allowedHosts)
        val req = GET(
            bundle.feedUrl,
            headersBuilder()
                .set("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, */*")
                .build(),
        )
        val xml = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} while fetching RSS/Atom feed")
            }
            resp.body.string()
        }
        return OpenFormatParsers.parseRssOrAtomFeed(xml, bundle.feedUrl).also {
            cachedFeed = it
            cachedFeedAtMs = System.currentTimeMillis()
        }
    }

    override suspend fun getPopularManga(page: Int): MangasPage = withContext(Dispatchers.IO) {
        ensureAllowed()
        if (page > 1) return@withContext MangasPage(emptyList(), false)
        val feed = fetchFeed()
        val series = SManga.create().apply {
            url = SERIES_URL
            title = feed.title.ifBlank { name }
            thumbnail_url = feed.iconUrl?.takeIf { u ->
                runCatching { PortablePluginSecurity.extractHttpsHost(u) }.isSuccess
            }
            initialized = true
        }
        MangasPage(listOf(series), hasNextPage = false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = getPopularManga(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        withContext(Dispatchers.IO) {
            ensureAllowed()
            if (page > 1) return@withContext MangasPage(emptyList(), false)
            val feed = fetchFeed()
            val q = query.trim()
            if (q.isNotEmpty() &&
                !feed.title.contains(q, ignoreCase = true) &&
                feed.episodes.none { it.title.contains(q, ignoreCase = true) }
            ) {
                return@withContext MangasPage(emptyList(), false)
            }
            getPopularManga(1)
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = withContext(Dispatchers.IO) {
        ensureAllowed()
        val feed = fetchFeed(forceRefresh = false)
        val updatedManga = if (fetchDetails) {
            SManga.create().apply {
                url = SERIES_URL
                title = feed.title.ifBlank { manga.title }
                thumbnail_url = feed.iconUrl ?: manga.thumbnail_url
                initialized = true
            }
        } else {
            manga
        }
        val updatedChapters = if (fetchChapters) {
            feed.episodes.mapIndexed { idx, ep ->
                SChapter.create().apply {
                    url = "$EPISODE_PREFIX${URLEncoder.encode(ep.id, Charsets.UTF_8.name())}"
                    name = ep.title
                    chapter_number = PortablePluginParser.extractChapterNumber(ep.title)?.toFloat()
                        ?: (feed.episodes.size - idx).toFloat()
                    scanlator = ep.author
                }
            }
        } else {
            chapters
        }
        SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        ensureAllowed()
        val targetId = URLDecoder.decode(chapter.url.removePrefix(EPISODE_PREFIX), Charsets.UTF_8.name())
        val feed = fetchFeed()
        val episode = feed.episodes.firstOrNull { it.id == targetId } ?: return@withContext emptyList()

        val imageUrls = if (episode.imageUrls.isNotEmpty()) {
            episode.imageUrls
        } else if (!episode.link.isNullOrBlank()) {
            // Fallback: fetch episode HTML page (same host allowlist) and extract cleaned comic <img> URLs
            PortablePluginSecurity.validateSandboxedUrl(episode.link, bundle.manifest.allowedHosts)
            val html = client.newCall(GET(episode.link, headers)).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body.string()
            }
            OpenFormatParsers.extractCleanComicImagesFromHtml(html, episode.link)
        } else {
            emptyList()
        }

        imageUrls
            .filter { runCatching { PortablePluginSecurity.extractHttpsHost(it) }.isSuccess }
            .mapIndexed { idx, imgUrl ->
                Page(index = idx, url = "", imageUrl = imgUrl)
            }
    }

    @Deprecated("Overrides HttpSource template method")
    override fun imageRequest(page: Page): Request {
        val imgUrl = requireNotNull(page.imageUrl) { "Missing imageUrl on RSS webcomic page" }
        PortablePluginSecurity.extractHttpsHost(imgUrl)
        return GET(imgUrl, headers)
    }

    companion object {
        private const val SERIES_URL = "rss-series::root"
        private const val EPISODE_PREFIX = "rss-ep::"
        private const val FEED_CACHE_TTL_MS = 60_000L
    }
}

/**
 * Remote WebDAV archive source browsing folders as manga series and streaming `.cbz`/`.zip`/`.pdf`
 * archives or loose image directories directly from Nextcloud, OwnCloud, GLC Drive, or any WebDAV server.
 */
class WebDavArchiveHttpSource(
    val bundle: PluginBundle.WebDavArchive,
    private val customClient: OkHttpClient? = null,
    private val cacheDir: File? = null,
    private val allowNsfwProvider: () -> Boolean = { true },
    private val prefsProvider: (() -> SharedPreferences?)? = null,
) : HttpSource(), ConfigurableSource {

    override val name: String = bundle.manifest.name.ifBlank { bundle.title.ifBlank { "WebDAV Archives" } }
    override val lang: String = bundle.manifest.lang
    override val supportsLatest: Boolean = false
    override val baseUrl: String = bundle.baseUrl.trimEnd('/')
    override val id: Long = PortableHttpSource.generateSourceId(
        pluginId = bundle.manifest.pluginId,
        lang = lang,
        kind = SourcePluginKind.WEBDAV_ARCHIVE,
    )

    private val wrappedClient: OkHttpClient by lazy {
        val base = customClient ?: super.client
        base.newBuilder().apply {
            interceptors().add(0, OpenFormatArchiveInterceptor(cacheDir))
        }.build()
    }

    override val client: OkHttpClient
        get() = wrappedClient

    private fun readPrefs(): SharedPreferences? =
        prefsProvider?.invoke() ?: runCatching { getSourcePreferences() }.getOrNull()

    private fun ensureAllowed() {
        if (bundle.manifest.isNsfw && !allowNsfwProvider()) {
            throw PortablePluginException.NsfwBlocked(bundle.manifest.pluginId)
        }
    }

    override fun headersBuilder(): Headers.Builder {
        val builder = runCatching { super.headersBuilder() }.getOrElse { Headers.Builder() }
        resolveAuthHeader(bundle.authHeader, readPrefs())?.let { auth ->
            builder.set("Authorization", auth)
        }
        return builder
    }

    private fun propfind(dirUrl: String): List<WebDavEntry> {
        val cleanUrl = if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/"
        PortablePluginSecurity.validateSelfHostedUrl(cleanUrl, bundle.manifest.allowedHosts)
        val propfindXml = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<d:propfind xmlns:d="DAV:"><d:prop>""" +
            """<d:resourcetype/><d:displayname/><d:getcontentlength/><d:getcontenttype/><d:getlastmodified/>""" +
            """</d:prop></d:propfind>"""
        val req = Request.Builder()
            .url(cleanUrl)
            .headers(
                headersBuilder()
                    .set("Depth", "1")
                    .set("Content-Type", "application/xml; charset=utf-8")
                    .build(),
            )
            .method("PROPFIND", propfindXml.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        val xml = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 207) {
                throw IllegalStateException("WebDAV PROPFIND failed with HTTP ${resp.code}")
            }
            resp.body.string()
        }
        return OpenFormatParsers.parseWebDavPropfind(xml, cleanUrl)
    }

    override suspend fun getPopularManga(page: Int): MangasPage = withContext(Dispatchers.IO) {
        ensureAllowed()
        if (page > 1) return@withContext MangasPage(emptyList(), false)
        val entries = propfind(bundle.baseUrl)
        MangasPage(entriesToMangas(entries), hasNextPage = false)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = getPopularManga(page)

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        withContext(Dispatchers.IO) {
            ensureAllowed()
            if (page > 1) return@withContext MangasPage(emptyList(), false)
            val entries = propfind(bundle.baseUrl)
            val q = query.trim()
            val mangas = entriesToMangas(entries).filter {
                q.isEmpty() || it.title.contains(q, ignoreCase = true)
            }
            MangasPage(mangas, hasNextPage = false)
        }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = withContext(Dispatchers.IO) {
        ensureAllowed()
        val updatedManga = if (fetchDetails) {
            SManga.create().apply {
                url = manga.url
                title = manga.title
                initialized = true
            }
        } else {
            manga
        }
        val updatedChapters = if (fetchChapters) {
            when {
                manga.url.startsWith(DIR_PREFIX) -> {
                    val dirUrl = manga.url.removePrefix(DIR_PREFIX)
                    val children = propfind(dirUrl)
                    val fileChapters = children.filter { it.isComicArchive || it.isPdf }.mapIndexed { idx, file ->
                        val cleanName = file.name.substringBeforeLast('.')
                        val prefix = if (file.isPdf) PDF_PREFIX else ARCHIVE_PREFIX
                        SChapter.create().apply {
                            url = "$prefix${file.href}"
                            name = cleanName
                            chapter_number = PortablePluginParser.extractChapterNumber(cleanName)?.toFloat()
                                ?: (idx + 1).toFloat()
                        }
                    }
                    val hasLooseImages = children.any { it.isImage }
                    val looseChapter = if (hasLooseImages) {
                        listOf(
                            SChapter.create().apply {
                                url = "$IMAGES_DIR_PREFIX$dirUrl"
                                name = manga.title.ifBlank { "Images" }
                                chapter_number = (fileChapters.size + 1).toFloat()
                            },
                        )
                    } else {
                        emptyList()
                    }
                    (fileChapters + looseChapter).reversed()
                }
                manga.url.startsWith(ARCHIVE_PREFIX) || manga.url.startsWith(PDF_PREFIX) -> {
                    listOf(
                        SChapter.create().apply {
                            url = manga.url
                            name = manga.title
                            chapter_number = 1f
                        },
                    )
                }
                else -> emptyList()
            }
        } else {
            chapters
        }
        SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = withContext(Dispatchers.IO) {
        ensureAllowed()
        return@withContext when {
            chapter.url.startsWith(ARCHIVE_PREFIX) -> {
                val archiveUrl = chapter.url.removePrefix(ARCHIVE_PREFIX)
                val host = PortablePluginSecurity.validateSelfHostedUrl(archiveUrl, bundle.manifest.allowedHosts)
                val scheme = if (archiveUrl.startsWith("http://")) "http" else "https"
                val key = PortablePluginSecurity.sha256Hex(archiveUrl.toByteArray(Charsets.UTF_8)).take(24)
                val entries = OpenFormatArchiveStore.ensureZipArchiveEntries(
                    cacheDir = cacheDir,
                    key = key,
                    client = client,
                    request = GET(archiveUrl, headersBuilder().build()),
                )
                entries.mapIndexed { idx, entryName ->
                    Page(
                        index = idx,
                        url = "",
                        imageUrl = OpenFormatArchiveStore.buildSyntheticPageUrl(scheme, host, key, entryName),
                    )
                }
            }
            chapter.url.startsWith(PDF_PREFIX) -> {
                val pdfUrl = chapter.url.removePrefix(PDF_PREFIX)
                val host = PortablePluginSecurity.validateSelfHostedUrl(pdfUrl, bundle.manifest.allowedHosts)
                val scheme = if (pdfUrl.startsWith("http://")) "http" else "https"
                val key = PortablePluginSecurity.sha256Hex(pdfUrl.toByteArray(Charsets.UTF_8)).take(24)
                val count = OpenFormatArchiveStore.ensurePdfPageCount(
                    cacheDir = cacheDir,
                    key = key,
                    client = client,
                    request = GET(pdfUrl, headersBuilder().build()),
                )
                (0 until count).map { idx ->
                    Page(
                        index = idx,
                        url = "",
                        imageUrl = OpenFormatArchiveStore.buildSyntheticPdfPageUrl(scheme, host, key, idx),
                    )
                }
            }
            chapter.url.startsWith(IMAGES_DIR_PREFIX) -> {
                val dirUrl = chapter.url.removePrefix(IMAGES_DIR_PREFIX)
                propfind(dirUrl)
                    .filter { it.isImage }
                    .mapIndexed { idx, img ->
                        PortablePluginSecurity.validateSelfHostedUrl(img.href, bundle.manifest.allowedHosts)
                        Page(index = idx, url = "", imageUrl = img.href)
                    }
            }
            else -> emptyList()
        }
    }

    @Deprecated("Overrides HttpSource template method")
    override fun imageRequest(page: Page): Request {
        val imgUrl = requireNotNull(page.imageUrl) { "Missing imageUrl on WebDAV page" }
        PortablePluginSecurity.validateSelfHostedUrl(imgUrl, bundle.manifest.allowedHosts)
        return GET(imgUrl, headersBuilder().build())
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        addAuthPreferences(screen)
    }

    private fun entriesToMangas(entries: List<WebDavEntry>): List<SManga> {
        val folders = entries.filter { it.isCollection }.map { entry ->
            SManga.create().apply {
                url = "$DIR_PREFIX${entry.href}"
                title = entry.name
                initialized = true
            }
        }
        val rootFiles = entries.filter { it.isComicArchive || it.isPdf }.map { entry ->
            val prefix = if (entry.isPdf) PDF_PREFIX else ARCHIVE_PREFIX
            SManga.create().apply {
                url = "$prefix${entry.href}"
                title = entry.name.substringBeforeLast('.')
                initialized = true
            }
        }
        return folders + rootFiles
    }

    companion object {
        private const val DIR_PREFIX = "webdav-dir::"
        private const val ARCHIVE_PREFIX = "webdav-archive::"
        private const val PDF_PREFIX = "webdav-pdf::"
        private const val IMAGES_DIR_PREFIX = "webdav-imgdir::"
    }
}
