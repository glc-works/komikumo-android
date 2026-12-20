package mihon.feature.portable

import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.security.MessageDigest
import mihon.i18n.fork.R as ForkR

/**
 * Sandboxed `HttpSource` backed by a verified portable non-APK [PluginBundle] (`.msync-src.json`).
 * Supports Popular & Latest listings, search filters, per-source custom mirror URLs & locked-chapter
 * filtering via [ConfigurableSource], and generic grid/vertical-strip tile descrambling.
 */
class PortableHttpSource(
    val bundle: PluginBundle,
    private val customClient: OkHttpClient? = null,
    private val allowNsfwProvider: () -> Boolean = { true },
    private val prefsProvider: (() -> SharedPreferences?)? = null,
) : HttpSource(), ConfigurableSource {

    override val name: String = bundle.manifest.name
    override val lang: String = bundle.manifest.lang

    override val supportsLatest: Boolean = when (val b = bundle) {
        is PluginBundle.DeclarativeHtml -> !b.latestUrlTemplate.isNullOrBlank()
        is PluginBundle.DeclarativeJson -> !b.latestUrlTemplate.isNullOrBlank()
        is PluginBundle.WasmSandbox -> b.supportsLatest
        is PluginBundle.JsSandbox -> b.supportsLatest
        is PluginBundle.AidokuAix -> true
        is PluginBundle.OpdsCatalog -> true
        is PluginBundle.RssWebcomic -> true
        is PluginBundle.WebDavArchive -> false
    }

    private val defaultBaseUrl: String = when (val b = bundle) {
        is PluginBundle.DeclarativeHtml -> b.baseUrl.trimEnd('/')
        is PluginBundle.DeclarativeJson -> {
            val explicit = b.baseUrl?.trimEnd('/')
            if (!explicit.isNullOrBlank()) {
                explicit
            } else {
                PortablePluginParser.inferOrigin(b.searchUrlTemplate)
                    ?: "https://${b.manifest.allowedHosts.first().trim()}"
            }
        }
        is PluginBundle.WasmSandbox -> "https://${b.manifest.allowedHosts.first().trim()}"
        is PluginBundle.JsSandbox -> b.baseUrl.trimEnd('/')
        is PluginBundle.AidokuAix -> b.baseUrl.trimEnd('/').ifBlank {
            "https://${b.manifest.allowedHosts.first().trim()}"
        }
        is PluginBundle.OpdsCatalog -> PortablePluginParser.inferOrigin(b.feedUrl)
            ?: "https://${b.manifest.allowedHosts.first().trim()}"
        is PluginBundle.RssWebcomic -> b.siteUrl?.trimEnd('/')
            ?: PortablePluginParser.inferOrigin(b.feedUrl)
            ?: "https://${b.manifest.allowedHosts.first().trim()}"
        is PluginBundle.WebDavArchive -> b.baseUrl.trimEnd('/')
    }

    private fun readPrefs(): SharedPreferences? {
        return prefsProvider?.invoke() ?: runCatching { getSourcePreferences() }.getOrNull()
    }

    private fun effectiveBundle(): PluginBundle {
        val mirror = readPrefs()?.getString(PREF_MIRROR_BASE_URL, "")?.trim().orEmpty()
        if (mirror.isEmpty()) return bundle
        return runCatching { PortablePluginParser.applyMirrorBaseUrl(bundle, mirror) }.getOrDefault(bundle)
    }

    private fun hideLockedChapters(): Boolean {
        return readPrefs()?.getBoolean(PREF_HIDE_LOCKED_CHAPTERS, false) == true
    }

    override val baseUrl: String
        get() {
            val mirror = readPrefs()?.getString(PREF_MIRROR_BASE_URL, "")?.trim()?.trimEnd('/').orEmpty()
            return if (mirror.startsWith("https://")) mirror else defaultBaseUrl
        }

    override val id: Long = generatePortableId(bundle.manifest.pluginId, bundle.manifest.lang)

    private val wrappedClient: OkHttpClient by lazy {
        val base = customClient ?: super.client
        base.newBuilder()
            .addInterceptor(PortableTileDescrambler.TileDescrambleInterceptor())
            .build()
    }

    override val client: OkHttpClient
        get() = wrappedClient

    private val rateWindowLock = Any()
    private val requestTimestampsMs = ArrayDeque<Long>()

    private fun enforcePolicyAndRateLimit() {
        if (bundle.manifest.isNsfw && !allowNsfwProvider()) {
            throw PortablePluginException.NsfwBlocked(bundle.manifest.pluginId)
        }
        val maxRpm = bundle.manifest.maxRequestsPerMinute.coerceAtLeast(1)
        val now = System.currentTimeMillis()
        synchronized(rateWindowLock) {
            while (requestTimestampsMs.isNotEmpty() && now - requestTimestampsMs.first() >= 60_000L) {
                requestTimestampsMs.removeFirst()
            }
            if (requestTimestampsMs.size >= maxRpm) {
                throw PortablePluginException.RateLimited(bundle.manifest.pluginId)
            }
            requestTimestampsMs.addLast(now)
        }
    }

    override fun headersBuilder(): Headers.Builder {
        val builder = super.headersBuilder()
        val active = effectiveBundle()
        builder.set("Referer", "${baseUrl.trimEnd('/')}/")
        when (active) {
            is PluginBundle.DeclarativeHtml -> {
                for ((k, v) in active.headers) {
                    builder.set(k, v)
                }
            }
            is PluginBundle.DeclarativeJson -> {
                for ((k, v) in active.headers) {
                    builder.set(k, v)
                }
            }
            is PluginBundle.JsSandbox -> {
                for ((k, v) in active.headers) {
                    builder.set(k, v)
                }
            }
            else -> Unit
        }
        return builder
    }

    private fun toOkHttpRequest(spec: PortableHttpRequestSpec): Request =
        buildOkHttpRequest(spec, headersBuilder())

    internal fun buildOkHttpRequest(
        spec: PortableHttpRequestSpec,
        baseHeaders: Headers.Builder = Headers.Builder(),
    ): Request {
        enforcePolicyAndRateLimit()
        val active = effectiveBundle()
        PortablePluginSecurity.validateSandboxedUrl(spec.url, active.manifest.allowedHosts)
        val mergedHeaders = baseHeaders.apply {
            for ((k, v) in spec.headers) {
                set(k, v)
            }
        }.build()
        return if (spec.method.equals("POST", ignoreCase = true)) {
            val contentType = spec.headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value ?: "application/json; charset=utf-8"
            POST(spec.url, mergedHeaders, (spec.body ?: "").toRequestBody(contentType.toMediaType()))
        } else {
            GET(spec.url, mergedHeaders)
        }
    }

    private data class CheckedResponse(
        val url: String,
        val status: Int,
        val body: String,
    )

    private fun readCheckedBody(response: Response): CheckedResponse {
        val url = response.request.url.toString()
        val status = response.code
        val body = response.use { it.body.string() }
        PortablePluginSecurity.detectChallengeResponse(url, status, body)
        return CheckedResponse(url = url, status = status, body = body)
    }

    override fun getFilterList(): FilterList {
        val filters = buildList<Filter<*>> {
            when (val b = bundle) {
                is PluginBundle.DeclarativeHtml -> {
                    val hasSort = b.searchUrlTemplate.contains("{sort}") ||
                        !b.latestUrlTemplate.isNullOrBlank() ||
                        !b.popularUrlTemplate.isNullOrBlank()
                    if (hasSort) add(PortableSortFilter())
                    if (b.searchUrlTemplate.contains("{status}")) add(PortableStatusFilter())
                    if (b.searchUrlTemplate.contains("{genre}")) add(PortableGenreFilter())
                }
                is PluginBundle.DeclarativeJson -> {
                    val hasSort = b.searchUrlTemplate.contains("{sort}") ||
                        !b.latestUrlTemplate.isNullOrBlank() ||
                        !b.popularUrlTemplate.isNullOrBlank()
                    if (hasSort) add(PortableSortFilter())
                    if (b.searchUrlTemplate.contains("{status}")) add(PortableStatusFilter())
                    if (b.searchUrlTemplate.contains("{genre}")) add(PortableGenreFilter())
                }
                is PluginBundle.WasmSandbox,
                is PluginBundle.JsSandbox,
                -> {
                    add(PortableSortFilter())
                    add(PortableStatusFilter())
                    add(PortableGenreFilter())
                }
                is PluginBundle.AidokuAix,
                is PluginBundle.OpdsCatalog,
                is PluginBundle.RssWebcomic,
                is PluginBundle.WebDavArchive,
                -> Unit
            }
        }
        return FilterList(filters)
    }

    private fun extractSearchFilters(filters: FilterList): PortableSearchFilters {
        var sort: String? = null
        var status: String? = null
        var genre: String? = null
        for (f in filters) {
            when (f) {
                is PortableSortFilter -> sort = f.selectedKey()
                is PortableStatusFilter -> status = f.selectedKey()
                is PortableGenreFilter -> genre = f.state.trim().takeIf { it.isNotEmpty() }
                else -> Unit
            }
        }
        return PortableSearchFilters(
            sort = sort,
            status = status,
            genre = genre,
            hideLocked = hideLockedChapters(),
        )
    }

    @Deprecated("Overrides HttpSource template method")
    override fun popularMangaRequest(page: Int): Request {
        val active = effectiveBundle()
        return toOkHttpRequest(
            PortablePluginParser.buildSearchRequest(
                bundle = active,
                query = "",
                page = page,
                allowNsfw = allowNsfwProvider(),
                filters = PortableSearchFilters(sort = "popular", hideLocked = hideLockedChapters()),
            ),
        )
    }

    @Deprecated("Overrides HttpSource template method")
    override fun popularMangaParse(response: Response): MangasPage {
        val checked = readCheckedBody(response)
        return parseSearchPage(checked)
    }

    @Deprecated("Overrides HttpSource template method")
    override fun latestUpdatesRequest(page: Int): Request {
        val active = effectiveBundle()
        return toOkHttpRequest(
            PortablePluginParser.buildLatestRequest(
                bundle = active,
                page = page,
                allowNsfw = allowNsfwProvider(),
            ),
        )
    }

    @Deprecated("Overrides HttpSource template method")
    override fun latestUpdatesParse(response: Response): MangasPage {
        val checked = readCheckedBody(response)
        return parseSearchPage(checked)
    }

    @Deprecated("Overrides HttpSource template method")
    override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request {
        val active = effectiveBundle()
        return toOkHttpRequest(
            PortablePluginParser.buildSearchRequest(
                bundle = active,
                query = query,
                page = page,
                allowNsfw = allowNsfwProvider(),
                filters = extractSearchFilters(filters),
            ),
        )
    }

    @Deprecated("Overrides HttpSource template method")
    override fun searchMangaParse(response: Response): MangasPage {
        val checked = readCheckedBody(response)
        return parseSearchPage(checked)
    }

    @Deprecated("Overrides HttpSource template method")
    override fun mangaDetailsRequest(manga: SManga): Request {
        val active = effectiveBundle()
        return toOkHttpRequest(
            PortablePluginParser.buildChaptersRequest(
                bundle = active,
                mangaIdOrUrl = manga.url,
                allowNsfw = allowNsfwProvider(),
                originalBaseUrl = defaultBaseUrl,
            ),
        )
    }

    @Deprecated("Overrides HttpSource template method")
    override fun mangaDetailsParse(response: Response): SManga {
        readCheckedBody(response)
        return SManga.create().apply {
            initialized = true
        }
    }

    @Deprecated("Overrides HttpSource template method")
    override fun chapterListRequest(manga: SManga): Request {
        val active = effectiveBundle()
        return toOkHttpRequest(
            PortablePluginParser.buildChaptersRequest(
                bundle = active,
                mangaIdOrUrl = manga.url,
                allowNsfw = allowNsfwProvider(),
                originalBaseUrl = defaultBaseUrl,
            ),
        )
    }

    @Deprecated("Overrides HttpSource template method")
    override fun chapterListParse(response: Response): List<SChapter> {
        val checked = readCheckedBody(response)
        val active = effectiveBundle()
        val parsed = PortablePluginParser.parseChaptersResponse(
            bundle = active,
            body = checked.body,
            requestUrl = checked.url,
            status = checked.status,
        )
        val hideLocked = hideLockedChapters()
        return parsed
            .filterNot { hideLocked && PortablePluginParser.isLockedChapter(it.name, it.scanlator) }
            .map { item ->
                SChapter.create().apply {
                    url = item.id
                    name = item.name
                    chapter_number = item.chapterNumber?.toFloat() ?: -1f
                    scanlator = item.scanlator
                }
            }
    }

    @Deprecated("Overrides HttpSource template method")
    override fun pageListRequest(chapter: SChapter): Request {
        val active = effectiveBundle()
        return toOkHttpRequest(
            PortablePluginParser.buildPagesRequest(
                bundle = active,
                chapterIdOrUrl = chapter.url,
                allowNsfw = allowNsfwProvider(),
                originalBaseUrl = defaultBaseUrl,
            ),
        )
    }

    @Deprecated("Overrides HttpSource template method")
    override fun pageListParse(response: Response): List<Page> {
        val checked = readCheckedBody(response)
        val active = effectiveBundle()
        val parsed = PortablePluginParser.parsePagesResponse(
            bundle = active,
            chapterId = checked.url,
            body = checked.body,
            requestUrl = checked.url,
            status = checked.status,
        )
        return parsed.pageUrls.mapIndexed { idx, imgUrl ->
            Page(index = idx, url = "", imageUrl = imgUrl)
        }
    }

    @Deprecated("Overrides HttpSource template method")
    override fun imageRequest(page: Page): Request {
        val imgUrl = requireNotNull(page.imageUrl) { "Missing imageUrl on portable page" }
        val active = effectiveBundle()
        val cleanForValidation = PortableTileDescrambler.stripTileFragment(imgUrl)
        PortablePluginSecurity.validateSandboxedUrl(cleanForValidation, active.manifest.allowedHosts)
        return GET(imgUrl, headersBuilder().build())
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val context = screen.context
        if (bundle !is PluginBundle.WasmSandbox) {
            EditTextPreference(context).apply {
                key = PREF_MIRROR_BASE_URL
                title = context.getString(ForkR.string.portable_pref_mirror_url_title)
                summary = context.getString(ForkR.string.portable_pref_mirror_url_summary, defaultBaseUrl)
                dialogTitle = title
                setDefaultValue("")
                setOnPreferenceChangeListener { _, newValue ->
                    val raw = (newValue as? String)?.trim().orEmpty()
                    if (raw.isEmpty()) {
                        true
                    } else {
                        runCatching { PortablePluginSecurity.extractHttpsHost(raw) }.isSuccess
                    }
                }
            }.let(screen::addPreference)
        }

        SwitchPreferenceCompat(context).apply {
            key = PREF_HIDE_LOCKED_CHAPTERS
            title = context.getString(ForkR.string.portable_pref_hide_locked_title)
            summary = context.getString(ForkR.string.portable_pref_hide_locked_summary)
            setDefaultValue(false)
        }.let(screen::addPreference)
    }

    private fun parseSearchPage(checked: CheckedResponse): MangasPage {
        val active = effectiveBundle()
        val parsed = PortablePluginParser.parseSearchResponse(
            bundle = active,
            body = checked.body,
            requestUrl = checked.url,
            status = checked.status,
        )
        val mangas = parsed.items.map { item ->
            SManga.create().apply {
                url = item.id
                title = item.title
                author = item.author
                thumbnail_url = item.thumbnailUrl
                genre = item.canonicalTags.takeIf { it.isNotEmpty() }?.joinToString(", ")
                initialized = true
            }
        }
        return MangasPage(mangas = mangas, hasNextPage = parsed.hasNextPage)
    }

    class PortableSortFilter : Filter.Select<String>(
        name = "Sort",
        values = arrayOf("Default", "Popular", "Latest", "A–Z"),
    ) {
        fun selectedKey(): String? = when (state) {
            1 -> "popular"
            2 -> "latest"
            3 -> "title"
            else -> null
        }
    }

    class PortableStatusFilter : Filter.Select<String>(
        name = "Status",
        values = arrayOf("All", "Ongoing", "Completed"),
    ) {
        fun selectedKey(): String? = when (state) {
            1 -> "ongoing"
            2 -> "completed"
            else -> null
        }
    }

    class PortableGenreFilter : Filter.Text(name = "Genre / Tag")

    companion object {
        const val PREF_MIRROR_BASE_URL = "msync_mirror_base_url"
        const val PREF_HIDE_LOCKED_CHAPTERS = "msync_hide_locked_chapters"

        fun generateSourceId(pluginId: String, lang: String, kind: SourcePluginKind): Long {
            return if (kind == SourcePluginKind.AIDOKU_AIX) {
                generatePortableId("aidoku:$pluginId", lang)
            } else {
                generatePortableId(pluginId, lang)
            }
        }

        fun generatePortableId(pluginId: String, lang: String): Long {
            val key = "portable:${pluginId.lowercase()}/${lang.lowercase()}/$PORTABLE_PLUGIN_ABI_VERSION"
            val bytes = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            return (0..7).map { (bytes[it].toLong() and 0xff) shl (8 * (7 - it)) }
                .reduce(Long::or) and Long.MAX_VALUE
        }
    }
}
