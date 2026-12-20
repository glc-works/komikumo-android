package mihon.feature.portable

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

data class PortableSearchFilters(
    val sort: String? = null,
    val status: String? = null,
    val genre: String? = null,
    val hideLocked: Boolean = false,
)

object PortablePluginParser {

    private val CHAPTER_NUMBER_RE = Regex(
        """(?i)(?:ch(?:apter|\.)?|bab|ep(?:isode|\.)?|#)\s*(\d+(?:\.\d+)?)""",
    )
    private val FALLBACK_NUMBER_RE = Regex("""(\d+(?:\.\d+)?)""")
    private val LOCKED_CHAPTER_RE = Regex(
        """(?i)(🔒|\[(?:locked|premium|paid|vip)]|\b(?:coin\s*only|early\s*access|pass\s*only|paid\s*chapter)\b)""",
    )

    fun isLockedChapter(name: String, scanlator: String?): Boolean {
        return LOCKED_CHAPTER_RE.containsMatchIn(name) ||
            (!scanlator.isNullOrBlank() && LOCKED_CHAPTER_RE.containsMatchIn(scanlator))
    }

    internal fun inferOrigin(template: String?): String? {
        if (template.isNullOrBlank()) return null
        val expanded = template
            .replace("{query}", "q")
            .replace("{page}", "1")
            .replace("{sort}", "popular")
            .replace("{status}", "ongoing")
            .replace("{genre}", "action")
            .replace("{mangaId}", "m")
            .replace("{chapterId}", "c")
            .replace("{mangaUrl}", "https://example.invalid/m")
        return runCatching {
            val uri = URI(expanded)
            val scheme = uri.scheme?.lowercase()
            val authority = uri.authority
            if ((scheme == "https" || scheme == "http") && !authority.isNullOrBlank()) {
                "$scheme://$authority"
            } else {
                null
            }
        }.getOrNull()
    }

    internal fun rewriteUrlOrigin(raw: String?, oldBase: String?, newBase: String): String? {
        if (raw.isNullOrBlank()) return raw
        val oldClean = oldBase?.trim()?.trimEnd('/').orEmpty()
        if (oldClean.isEmpty()) return raw
        val newClean = newBase.trim().trimEnd('/')
        if (!raw.startsWith(oldClean, ignoreCase = true)) return raw
        val boundaryOk = raw.length == oldClean.length ||
            raw[oldClean.length] == '/' ||
            raw[oldClean.length] == '?' ||
            raw[oldClean.length] == '#'
        return if (boundaryOk) newClean + raw.substring(oldClean.length) else raw
    }

    /**
     * Rewrites a [PluginBundle] to target a user-configured HTTPS mirror [mirrorBaseUrl],
     * validating SSRF/HTTPS and adding the mirror host to `manifest.allowedHosts`.
     */
    fun applyMirrorBaseUrl(bundle: PluginBundle, mirrorBaseUrl: String?): PluginBundle {
        val cleanMirror = mirrorBaseUrl?.trim()?.trimEnd('/').orEmpty()
        if (cleanMirror.isEmpty()) return bundle
        val mirrorHost = PortablePluginSecurity.extractHttpsHost(cleanMirror)
        val mergedHosts = (bundle.manifest.allowedHosts + mirrorHost).distinct()
        val updatedManifest = bundle.manifest.copy(allowedHosts = mergedHosts)

        fun rewrite(raw: String?, oldBase: String?): String? =
            rewriteUrlOrigin(raw, oldBase, cleanMirror)

        return when (bundle) {
            is PluginBundle.DeclarativeHtml -> bundle.copy(
                manifest = updatedManifest,
                baseUrl = cleanMirror,
                searchUrlTemplate = rewrite(bundle.searchUrlTemplate, bundle.baseUrl) ?: bundle.searchUrlTemplate,
                popularUrlTemplate = rewrite(bundle.popularUrlTemplate, bundle.baseUrl),
                latestUrlTemplate = rewrite(bundle.latestUrlTemplate, bundle.baseUrl),
                chaptersUrlTemplate = rewrite(bundle.chaptersUrlTemplate, bundle.baseUrl),
                pagesUrlTemplate = rewrite(bundle.pagesUrlTemplate, bundle.baseUrl),
                headers = bundle.headers.mapValues { (k, v) ->
                    if (k.equals("Referer", ignoreCase = true) || k.equals("Origin", ignoreCase = true)) {
                        rewrite(v, bundle.baseUrl) ?: v
                    } else {
                        v
                    }
                },
            )
            is PluginBundle.DeclarativeJson -> {
                val oldBase = bundle.baseUrl?.trim()?.takeIf { it.isNotEmpty() }
                    ?: inferOrigin(bundle.searchUrlTemplate)
                bundle.copy(
                    manifest = updatedManifest,
                    baseUrl = cleanMirror,
                    searchUrlTemplate = rewrite(bundle.searchUrlTemplate, oldBase) ?: bundle.searchUrlTemplate,
                    popularUrlTemplate = rewrite(bundle.popularUrlTemplate, oldBase),
                    latestUrlTemplate = rewrite(bundle.latestUrlTemplate, oldBase),
                    chaptersUrlTemplate = rewrite(bundle.chaptersUrlTemplate, oldBase) ?: bundle.chaptersUrlTemplate,
                    pagesUrlTemplate = rewrite(bundle.pagesUrlTemplate, oldBase) ?: bundle.pagesUrlTemplate,
                    headers = bundle.headers.mapValues { (k, v) ->
                        if (k.equals("Referer", ignoreCase = true) || k.equals("Origin", ignoreCase = true)) {
                            rewrite(v, oldBase) ?: v
                        } else {
                            v
                        }
                    },
                )
            }
            is PluginBundle.WasmSandbox -> bundle.copy(manifest = updatedManifest)
            is PluginBundle.AidokuAix -> bundle.copy(manifest = updatedManifest, baseUrl = cleanMirror)
            is PluginBundle.JsSandbox -> bundle.copy(manifest = updatedManifest, baseUrl = cleanMirror)
            is PluginBundle.OpdsCatalog -> bundle.copy(
                manifest = updatedManifest,
                feedUrl = rewrite(bundle.feedUrl, inferOrigin(bundle.feedUrl)) ?: bundle.feedUrl,
            )
            is PluginBundle.RssWebcomic -> bundle.copy(
                manifest = updatedManifest,
                feedUrl = rewrite(bundle.feedUrl, inferOrigin(bundle.feedUrl)) ?: bundle.feedUrl,
            )
            is PluginBundle.WebDavArchive -> bundle.copy(manifest = updatedManifest, baseUrl = cleanMirror)
        }
    }

    fun urlEncode(input: String): String {
        return URLEncoder.encode(input, Charsets.UTF_8.name()).replace("+", "%20")
    }

    fun resolveRelativeUrl(baseUrl: String, candidate: String): String {
        val trimmed = candidate.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) return trimmed
        if (trimmed.startsWith("//")) return "https:$trimmed"
        val escaped = trimmed.replace("{", "%7B").replace("}", "%7D")
        return runCatching {
            val resolved = URI(baseUrl).resolve(escaped).toString()
            if (trimmed.contains('{') || trimmed.contains('}')) {
                resolved.replace("%7B", "{").replace("%7D", "}")
            } else {
                resolved
            }
        }.getOrDefault(trimmed)
    }

    private fun isHeanCms(bundle: PluginBundle.DeclarativeJson): Boolean {
        val fmt = bundle.responseFormat?.trim().orEmpty()
        return fmt.equals("heancms", ignoreCase = true) || fmt.equals("iken", ignoreCase = true)
    }

    private fun jsonHeaders(bundle: PluginBundle.DeclarativeJson): Map<String, String> = buildMap {
        put("Accept", "application/json")
        bundle.baseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }?.let {
            put("Referer", "$it/")
        }
        putAll(bundle.headers)
    }

    private fun htmlHeaders(bundle: PluginBundle.DeclarativeHtml): Map<String, String> = buildMap {
        put("Accept", "text/html,application/xhtml+xml")
        put("Referer", "${bundle.baseUrl.trimEnd('/')}/")
        putAll(bundle.headers)
    }

    private fun appendUrlSuffix(base: String, suffix: String): String {
        val cleanSuffix = suffix.trim().trimStart('/')
        if (cleanSuffix.isEmpty()) return base
        val cleanBase = base.substringBefore('?').substringBefore('#').trimEnd('/')
        return "$cleanBase/$cleanSuffix"
    }

    internal fun applyFilterPlaceholders(
        template: String,
        query: String,
        page: Int,
        filters: PortableSearchFilters,
    ): String {
        return template
            .replace("{query}", urlEncode(query))
            .replace("{page}", page.toString())
            .replace("{sort}", urlEncode(filters.sort.orEmpty()))
            .replace("{status}", urlEncode(filters.status.orEmpty()))
            .replace("{genre}", urlEncode(filters.genre.orEmpty()))
    }

    fun buildLatestRequest(
        bundle: PluginBundle,
        page: Int,
        allowNsfw: Boolean = true,
    ): PortableHttpRequestSpec {
        val safePage = page.coerceAtLeast(1)
        return when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                val tpl = bundle.latestUrlTemplate
                    ?: bundle.popularUrlTemplate
                    ?: bundle.searchUrlTemplate
                val url = applyFilterPlaceholders(tpl, "", safePage, PortableSearchFilters(sort = "latest"))
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                PortableHttpRequestSpec(url = url, headers = jsonHeaders(bundle))
            }
            is PluginBundle.DeclarativeHtml -> {
                val tpl = bundle.latestUrlTemplate
                    ?: bundle.popularUrlTemplate
                    ?: bundle.searchUrlTemplate
                val url = applyFilterPlaceholders(tpl, "", safePage, PortableSearchFilters(sort = "latest"))
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                PortableHttpRequestSpec(url = url, headers = htmlHeaders(bundle))
            }
            is PluginBundle.WasmSandbox -> {
                val action = buildJsonObject {
                    put("action", "search")
                    put("query", "")
                    put("page", safePage)
                    put("sort", "latest")
                }
                RustCoreBridge.buildRequest(bundle, allowNsfw, action)
            }
            is PluginBundle.JsSandbox -> {
                val action = buildJsonObject {
                    put("action", "search")
                    put("query", "")
                    put("page", safePage)
                    put("sort", "latest")
                }
                JsSandboxPluginRunner.buildRequest(bundle, action, allowNsfw)
            }
            is PluginBundle.AidokuAix,
            is PluginBundle.OpdsCatalog,
            is PluginBundle.RssWebcomic,
            is PluginBundle.WebDavArchive,
            -> throw PortablePluginException.InvalidManifest(
                "This source format executes via its dedicated source handler",
            )
        }
    }

    fun buildSearchRequest(
        bundle: PluginBundle,
        query: String,
        page: Int,
        allowNsfw: Boolean = true,
        filters: PortableSearchFilters = PortableSearchFilters(),
    ): PortableHttpRequestSpec {
        val safePage = page.coerceAtLeast(1)
        val hasExtraFilters = !filters.status.isNullOrBlank() || !filters.genre.isNullOrBlank()
        val isPopularOnly = !hasExtraFilters && (filters.sort.isNullOrBlank() || filters.sort == "popular")
        val isLatestOnly = !hasExtraFilters && filters.sort == "latest"
        return when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                val tpl = when {
                    query.isBlank() && isLatestOnly && !bundle.latestUrlTemplate.isNullOrBlank() ->
                        bundle.latestUrlTemplate
                    query.isBlank() && isPopularOnly && !bundle.popularUrlTemplate.isNullOrBlank() ->
                        bundle.popularUrlTemplate
                    else -> bundle.searchUrlTemplate
                }
                val url = applyFilterPlaceholders(tpl, query, safePage, filters)
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                PortableHttpRequestSpec(
                    url = url,
                    headers = jsonHeaders(bundle),
                )
            }
            is PluginBundle.DeclarativeHtml -> {
                val tpl = when {
                    query.isBlank() && isLatestOnly && !bundle.latestUrlTemplate.isNullOrBlank() ->
                        bundle.latestUrlTemplate
                    query.isBlank() && isPopularOnly && !bundle.popularUrlTemplate.isNullOrBlank() ->
                        bundle.popularUrlTemplate
                    else -> bundle.searchUrlTemplate
                }
                val url = applyFilterPlaceholders(tpl, query, safePage, filters)
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                PortableHttpRequestSpec(
                    url = url,
                    headers = htmlHeaders(bundle),
                )
            }
            is PluginBundle.WasmSandbox -> {
                val action = buildJsonObject {
                    put("action", "search")
                    put("query", query)
                    put("page", safePage)
                    filters.sort?.takeIf { it.isNotBlank() }?.let { put("sort", it) }
                    filters.status?.takeIf { it.isNotBlank() }?.let { put("status", it) }
                    filters.genre?.takeIf { it.isNotBlank() }?.let { put("genre", it) }
                    if (filters.hideLocked) put("hideLocked", true)
                }
                RustCoreBridge.buildRequest(bundle, allowNsfw, action)
            }
            is PluginBundle.JsSandbox -> {
                val action = buildJsonObject {
                    put("action", "search")
                    put("query", query)
                    put("page", safePage)
                    filters.sort?.takeIf { it.isNotBlank() }?.let { put("sort", it) }
                    filters.status?.takeIf { it.isNotBlank() }?.let { put("status", it) }
                    filters.genre?.takeIf { it.isNotBlank() }?.let { put("genre", it) }
                    if (filters.hideLocked) put("hideLocked", true)
                }
                JsSandboxPluginRunner.buildRequest(bundle, action, allowNsfw)
            }
            is PluginBundle.AidokuAix,
            is PluginBundle.OpdsCatalog,
            is PluginBundle.RssWebcomic,
            is PluginBundle.WebDavArchive,
            -> throw PortablePluginException.InvalidManifest(
                "This source format executes via its dedicated source handler",
            )
        }
    }

    fun buildChaptersRequest(
        bundle: PluginBundle,
        mangaIdOrUrl: String,
        allowNsfw: Boolean = true,
        originalBaseUrl: String? = null,
    ): PortableHttpRequestSpec {
        return when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                val url = bundle.chaptersUrlTemplate.replace("{mangaId}", urlEncode(mangaIdOrUrl))
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                PortableHttpRequestSpec(
                    url = url,
                    headers = jsonHeaders(bundle),
                )
            }
            is PluginBundle.DeclarativeHtml -> {
                val baseMangaUrl = when {
                    mangaIdOrUrl.startsWith("https://") ->
                        rewriteUrlOrigin(mangaIdOrUrl, originalBaseUrl, bundle.baseUrl) ?: mangaIdOrUrl
                    !bundle.chaptersUrlTemplate.isNullOrBlank() &&
                        !bundle.chaptersUrlTemplate.contains("{mangaUrl}") ->
                        bundle.chaptersUrlTemplate.replace("{mangaId}", urlEncode(mangaIdOrUrl))
                    else -> resolveRelativeUrl(bundle.baseUrl, mangaIdOrUrl)
                }
                val url = when {
                    !bundle.chaptersUrlTemplate.isNullOrBlank() &&
                        bundle.chaptersUrlTemplate.contains("{mangaUrl}") ->
                        bundle.chaptersUrlTemplate.replace("{mangaUrl}", baseMangaUrl.trimEnd('/'))
                    !bundle.chaptersSuffix.isNullOrBlank() ->
                        appendUrlSuffix(baseMangaUrl, bundle.chaptersSuffix)
                    else -> baseMangaUrl
                }
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                val method = if (bundle.chaptersMethod.equals("POST", ignoreCase = true)) "POST" else "GET"
                val headers = buildMap {
                    putAll(htmlHeaders(bundle))
                    if (method == "POST") {
                        put("X-Requested-With", "XMLHttpRequest")
                        put("Referer", baseMangaUrl)
                    }
                }
                PortableHttpRequestSpec(
                    method = method,
                    url = url,
                    headers = headers,
                )
            }
            is PluginBundle.WasmSandbox -> {
                val action = buildJsonObject {
                    put("action", "chapters")
                    put("mangaId", mangaIdOrUrl)
                }
                RustCoreBridge.buildRequest(bundle, allowNsfw, action)
            }
            is PluginBundle.JsSandbox -> {
                val action = buildJsonObject {
                    put("action", "chapters")
                    put("mangaId", mangaIdOrUrl)
                }
                JsSandboxPluginRunner.buildRequest(bundle, action, allowNsfw)
            }
            is PluginBundle.AidokuAix,
            is PluginBundle.OpdsCatalog,
            is PluginBundle.RssWebcomic,
            is PluginBundle.WebDavArchive,
            -> throw PortablePluginException.InvalidManifest(
                "This source format executes via its dedicated source handler",
            )
        }
    }

    fun buildPagesRequest(
        bundle: PluginBundle,
        chapterIdOrUrl: String,
        allowNsfw: Boolean = true,
        originalBaseUrl: String? = null,
    ): PortableHttpRequestSpec {
        return when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                val encodedId = if (chapterIdOrUrl.contains("/") && isHeanCms(bundle)) {
                    chapterIdOrUrl.split("/").joinToString("/") { urlEncode(it) }
                } else {
                    urlEncode(chapterIdOrUrl)
                }
                val url = bundle.pagesUrlTemplate.replace("{chapterId}", encodedId)
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                PortableHttpRequestSpec(
                    url = url,
                    headers = jsonHeaders(bundle),
                )
            }
            is PluginBundle.DeclarativeHtml -> {
                val url = if (chapterIdOrUrl.startsWith("https://")) {
                    rewriteUrlOrigin(chapterIdOrUrl, originalBaseUrl, bundle.baseUrl) ?: chapterIdOrUrl
                } else if (!bundle.pagesUrlTemplate.isNullOrBlank()) {
                    bundle.pagesUrlTemplate.replace("{chapterId}", urlEncode(chapterIdOrUrl))
                } else {
                    resolveRelativeUrl(bundle.baseUrl, chapterIdOrUrl)
                }
                PortablePluginSecurity.validateSandboxedUrl(url, bundle.manifest.allowedHosts)
                PortableHttpRequestSpec(
                    url = url,
                    headers = htmlHeaders(bundle),
                )
            }
            is PluginBundle.WasmSandbox -> {
                val action = buildJsonObject {
                    put("action", "pages")
                    put("chapterId", chapterIdOrUrl)
                }
                RustCoreBridge.buildRequest(bundle, allowNsfw, action)
            }
            is PluginBundle.JsSandbox -> {
                val action = buildJsonObject {
                    put("action", "pages")
                    put("chapterId", chapterIdOrUrl)
                }
                JsSandboxPluginRunner.buildRequest(bundle, action, allowNsfw)
            }
            is PluginBundle.AidokuAix,
            is PluginBundle.OpdsCatalog,
            is PluginBundle.RssWebcomic,
            is PluginBundle.WebDavArchive,
            -> throw PortablePluginException.InvalidManifest(
                "This source format executes via its dedicated source handler",
            )
        }
    }

    fun parseSearchResponse(
        bundle: PluginBundle,
        body: String,
        requestUrl: String = "",
        query: String = "",
        page: Int = 1,
        status: Int = 200,
    ): PortableSearchPage {
        return when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                if (isHeanCms(bundle)) {
                    parseHeanCmsSearch(bundle, body)
                } else {
                    val parsed = PortablePluginSecurity.json.decodeFromString<PortableSearchPage>(body)
                    parsed.copy(
                        items = parsed.items.map { item ->
                            val safeThumb = item.thumbnailUrl?.takeIf { u ->
                                runCatching {
                                    PortablePluginSecurity.validateSandboxedUrl(u, bundle.manifest.allowedHosts)
                                }.isSuccess
                            }
                            item.copy(thumbnailUrl = safeThumb)
                        },
                    )
                }
            }
            is PluginBundle.DeclarativeHtml -> parseSearchHtml(bundle, body)
            is PluginBundle.WasmSandbox -> {
                val action = buildJsonObject {
                    put("action", "search")
                    put("query", query)
                    put("page", page.coerceAtLeast(1))
                }
                RustCoreBridge.parseSearchResponse(bundle, action, requestUrl, status, body)
            }
            is PluginBundle.JsSandbox -> JsSandboxPluginRunner.parseSearchResponse(
                bundle = bundle,
                body = body,
                requestUrl = requestUrl,
                query = query,
                page = page,
                status = status,
            )
            is PluginBundle.AidokuAix,
            is PluginBundle.OpdsCatalog,
            is PluginBundle.RssWebcomic,
            is PluginBundle.WebDavArchive,
            -> throw PortablePluginException.InvalidManifest(
                "This source format executes via its dedicated source handler",
            )
        }
    }

    fun parseChaptersResponse(
        bundle: PluginBundle,
        body: String,
        requestUrl: String = "",
        mangaId: String = "",
        status: Int = 200,
    ): List<PortableChapterItem> {
        return when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                if (isHeanCms(bundle)) {
                    parseHeanCmsChapters(body)
                } else {
                    PortablePluginSecurity.json.decodeFromString<List<PortableChapterItem>>(body)
                }
            }
            is PluginBundle.DeclarativeHtml -> parseChaptersHtml(bundle, body)
            is PluginBundle.WasmSandbox -> {
                val action = buildJsonObject {
                    put("action", "chapters")
                    put("mangaId", mangaId)
                }
                RustCoreBridge.parseChaptersResponse(bundle, action, requestUrl, status, body)
            }
            is PluginBundle.JsSandbox -> JsSandboxPluginRunner.parseChaptersResponse(
                bundle = bundle,
                body = body,
                requestUrl = requestUrl,
                mangaId = mangaId,
                status = status,
            )
            is PluginBundle.AidokuAix,
            is PluginBundle.OpdsCatalog,
            is PluginBundle.RssWebcomic,
            is PluginBundle.WebDavArchive,
            -> throw PortablePluginException.InvalidManifest(
                "This source format executes via its dedicated source handler",
            )
        }
    }

    fun parsePagesResponse(
        bundle: PluginBundle,
        chapterId: String,
        body: String,
        requestUrl: String = "",
        status: Int = 200,
    ): PortablePageList {
        return when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                if (isHeanCms(bundle)) {
                    parseHeanCmsPages(bundle, chapterId, body)
                } else {
                    val parsed = PortablePluginSecurity.json.decodeFromString<PortablePageList>(body)
                    parsed.pageUrls.forEach { u ->
                        PortablePluginSecurity.validateSandboxedUrl(u, bundle.manifest.allowedHosts)
                    }
                    parsed
                }
            }
            is PluginBundle.DeclarativeHtml -> parsePagesHtml(bundle, chapterId, body, requestUrl)
            is PluginBundle.WasmSandbox -> {
                val action = buildJsonObject {
                    put("action", "pages")
                    put("chapterId", chapterId)
                }
                RustCoreBridge.parsePagesResponse(bundle, action, requestUrl, status, body)
            }
            is PluginBundle.JsSandbox -> JsSandboxPluginRunner.parsePagesResponse(
                bundle = bundle,
                chapterId = chapterId,
                body = body,
                requestUrl = requestUrl,
                status = status,
            )
            is PluginBundle.AidokuAix,
            is PluginBundle.OpdsCatalog,
            is PluginBundle.RssWebcomic,
            is PluginBundle.WebDavArchive,
            -> throw PortablePluginException.InvalidManifest(
                "This source format executes via its dedicated source handler",
            )
        }
    }

    private fun parseSearchHtml(
        cfg: PluginBundle.DeclarativeHtml,
        html: String,
    ): PortableSearchPage {
        val doc = Jsoup.parse(html, cfg.baseUrl)
        val hasNextPage = !cfg.search.nextPage.isNullOrBlank() &&
            doc.selectFirst(cfg.search.nextPage) != null

        val items = buildList {
            for (card in doc.select(cfg.search.item)) {
                val title = card.selectFirst(cfg.search.title)?.text()?.trim().orEmpty()
                val rawHref = card.selectFirst(cfg.search.url)?.attr("href")?.trim().orEmpty()
                if (title.isEmpty() || rawHref.isEmpty()) continue

                val resolvedUrl = resolveRelativeUrl(cfg.baseUrl, rawHref)
                if (runCatching {
                        PortablePluginSecurity.validateSandboxedUrl(resolvedUrl, cfg.manifest.allowedHosts)
                    }.isFailure
                ) {
                    continue
                }

                val author = cfg.search.author?.takeIf { it.isNotBlank() }
                    ?.let { card.selectFirst(it)?.text()?.trim()?.takeIf(String::isNotEmpty) }

                val rawCover = cfg.search.cover?.takeIf { it.isNotBlank() }
                    ?.let { card.selectFirst(it) }
                    ?.let { extractImageAttr(it, cfg.search.coverAttr) }
                val coverUrl = rawCover?.let { resolveRelativeUrl(cfg.baseUrl, it) }?.takeIf { u ->
                    runCatching {
                        PortablePluginSecurity.validateSandboxedUrl(u, cfg.manifest.allowedHosts)
                    }.isSuccess
                }

                val tags = cfg.search.tags?.takeIf { it.isNotBlank() }
                    ?.let { sel -> card.select(sel).mapNotNull { it.text().trim().takeIf(String::isNotEmpty) } }
                    .orEmpty()

                add(
                    PortableSearchItem(
                        id = resolvedUrl,
                        url = resolvedUrl,
                        title = title,
                        author = author,
                        thumbnailUrl = coverUrl,
                        canonicalTags = tags,
                    ),
                )
            }
        }
        return PortableSearchPage(hasNextPage = hasNextPage, items = items)
    }

    private fun parseChaptersHtml(
        cfg: PluginBundle.DeclarativeHtml,
        html: String,
    ): List<PortableChapterItem> {
        val doc = Jsoup.parse(html, cfg.baseUrl)
        return buildList {
            for (row in doc.select(cfg.chapters.item)) {
                val name = row.selectFirst(cfg.chapters.name)?.text()?.trim().orEmpty()
                val rawHref = row.selectFirst(cfg.chapters.url)?.attr("href")?.trim().orEmpty()
                if (name.isEmpty() || rawHref.isEmpty()) continue

                val resolvedUrl = resolveRelativeUrl(cfg.baseUrl, rawHref)
                if (runCatching {
                        PortablePluginSecurity.validateSandboxedUrl(resolvedUrl, cfg.manifest.allowedHosts)
                    }.isFailure
                ) {
                    continue
                }

                val scanlator = cfg.chapters.scanlator?.takeIf { it.isNotBlank() }
                    ?.let { row.selectFirst(it)?.text()?.trim()?.takeIf(String::isNotEmpty) }

                add(
                    PortableChapterItem(
                        id = resolvedUrl,
                        url = resolvedUrl,
                        name = name,
                        chapterNumber = extractChapterNumber(name),
                        scanlator = scanlator,
                    ),
                )
            }
        }
    }

    private fun parsePagesHtml(
        cfg: PluginBundle.DeclarativeHtml,
        chapterId: String,
        html: String,
        requestUrl: String = "",
    ): PortablePageList {
        val resolveBase = requestUrl.trim().takeIf { it.startsWith("https://") } ?: cfg.baseUrl
        val urls = mutableListOf<String>()
        if (cfg.pages.scriptJsonExtractor.equals("ts_reader", ignoreCase = true)) {
            for (sourceImages in extractTsReaderSources(html)) {
                val validated = mutableListOf<String>()
                for (raw in sourceImages) {
                    val resolved = resolveRelativeUrl(resolveBase, raw)
                    if (runCatching {
                            PortablePluginSecurity.validateSandboxedUrl(resolved, cfg.manifest.allowedHosts)
                        }.isSuccess && resolved !in validated
                    ) {
                        validated.add(resolved)
                    }
                }
                if (validated.isNotEmpty()) {
                    urls.addAll(validated)
                    break
                }
            }
        }
        if (urls.isEmpty()) {
            val doc = Jsoup.parse(html, resolveBase)
            for (img in doc.select(cfg.pages.image)) {
                val raw = extractImageAttr(img, cfg.pages.imageAttr) ?: continue
                val resolved = resolveRelativeUrl(resolveBase, raw)
                PortablePluginSecurity.validateSandboxedUrl(resolved, cfg.manifest.allowedHosts)
                if (resolved !in urls) {
                    urls.add(resolved)
                }
            }
        }
        return PortablePageList(chapterId = chapterId, pageUrls = urls)
    }

    internal fun extractTsReaderSources(html: String): List<List<String>> {
        val marker = "ts_reader.run"
        val startIdx = html.indexOf(marker)
        if (startIdx < 0) return emptyList()
        val braceIdx = html.indexOf('{', startIdx + marker.length)
        if (braceIdx < 0) return emptyList()
        val objStr = extractBalancedJsonObject(html, braceIdx) ?: return emptyList()
        val root = runCatching {
            PortablePluginSecurity.json.parseToJsonElement(objStr).jsonObject
        }.getOrNull() ?: return emptyList()
        val sources = root["sources"] as? JsonArray ?: return emptyList()
        return buildList {
            for (src in sources) {
                val images = (src as? JsonObject)?.get("images") as? JsonArray ?: continue
                val urls = images.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                    .filter { it.isNotEmpty() }
                if (urls.isNotEmpty()) add(urls)
            }
        }
    }

    internal fun extractTsReaderImages(html: String): List<String> =
        extractTsReaderSources(html).firstOrNull().orEmpty()

    private fun extractBalancedJsonObject(input: String, startIndex: Int): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in startIndex until input.length) {
            val ch = input[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    if (depth == 0) return null
                    depth--
                    if (depth == 0) return input.substring(startIndex, i + 1)
                }
            }
        }
        return null
    }

    private fun resolveSafeJsonUrl(bundle: PluginBundle.DeclarativeJson, raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val candidate = when {
            trimmed.startsWith("https://") -> trimmed
            !bundle.baseUrl.isNullOrBlank() -> resolveRelativeUrl(bundle.baseUrl, trimmed)
            else -> return null
        }
        return candidate.takeIf { u ->
            runCatching {
                PortablePluginSecurity.validateSandboxedUrl(u, bundle.manifest.allowedHosts)
            }.isSuccess
        }
    }

    private fun JsonElement?.stringOrNull(): String? =
        (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseHeanCmsSearch(
        bundle: PluginBundle.DeclarativeJson,
        body: String,
    ): PortableSearchPage {
        val root = PortablePluginSecurity.json.parseToJsonElement(body).jsonObject
        val arr = (root["data"] as? JsonArray) ?: (root["posts"] as? JsonArray) ?: JsonArray(emptyList())
        val meta = root["meta"] as? JsonObject
        val hasNextPage = if (meta != null) {
            val cur = (meta["current_page"] as? JsonPrimitive)?.intOrNull ?: 1
            val last = (meta["last_page"] as? JsonPrimitive)?.intOrNull ?: 1
            cur < last
        } else {
            false
        }
        val base = bundle.baseUrl?.trim()?.trimEnd('/').orEmpty()
        val items = buildList {
            for (elem in arr) {
                val obj = elem as? JsonObject ?: continue
                val slug = obj["series_slug"].stringOrNull() ?: obj["slug"].stringOrNull() ?: continue
                val title = obj["title"].stringOrNull() ?: obj["postTitle"].stringOrNull() ?: continue
                val thumb = resolveSafeJsonUrl(
                    bundle,
                    obj["thumbnail"].stringOrNull() ?: obj["featuredImage"].stringOrNull(),
                )
                val author = obj["author"].stringOrNull()
                val rawTags = ((obj["tags"] as? JsonArray) ?: (obj["genres"] as? JsonArray))?.mapNotNull { tagEl ->
                    when (tagEl) {
                        is JsonPrimitive -> tagEl.contentOrNull?.trim()
                        is JsonObject -> tagEl["name"].stringOrNull()
                        else -> null
                    }?.takeIf { it.isNotEmpty() }
                }.orEmpty()
                val itemUrl = if (base.isNotEmpty()) "$base/series/$slug" else slug
                add(
                    PortableSearchItem(
                        id = slug,
                        url = itemUrl,
                        title = title,
                        author = author,
                        thumbnailUrl = thumb,
                        canonicalTags = rawTags,
                    ),
                )
            }
        }
        return PortableSearchPage(hasNextPage = hasNextPage, items = items)
    }

    private fun parseHeanCmsChapters(body: String): List<PortableChapterItem> {
        val root = PortablePluginSecurity.json.parseToJsonElement(body).jsonObject
        val seriesSlug = root["series_slug"].stringOrNull() ?: root["slug"].stringOrNull().orEmpty()
        val rawChapters = buildList<JsonElement> {
            val seasons = root["seasons"] as? JsonArray
            if (seasons != null) {
                for (season in seasons) {
                    val chs = (season as? JsonObject)?.get("chapters") as? JsonArray ?: continue
                    addAll(chs)
                }
            } else {
                val direct = (root["chapters"] as? JsonArray) ?: (root["data"] as? JsonArray)
                if (direct != null) addAll(direct)
            }
        }
        return buildList {
            for (elem in rawChapters) {
                val obj = elem as? JsonObject ?: continue
                val slug = obj["chapter_slug"].stringOrNull() ?: obj["slug"].stringOrNull() ?: continue
                val name = obj["chapter_name"].stringOrNull()
                    ?: obj["name"].stringOrNull()
                    ?: obj["title"].stringOrNull()
                    ?: continue
                val extra = obj["chapter_title"].stringOrNull()
                val fullName = if (extra != null && !name.contains(extra)) "$name - $extra" else name
                val id = if (seriesSlug.isNotEmpty() && !slug.contains("/")) "$seriesSlug/$slug" else slug
                add(
                    PortableChapterItem(
                        id = id,
                        url = id,
                        name = fullName,
                        chapterNumber = extractChapterNumber(fullName),
                        scanlator = null,
                    ),
                )
            }
        }
    }

    private fun parseHeanCmsPages(
        bundle: PluginBundle.DeclarativeJson,
        chapterId: String,
        body: String,
    ): PortablePageList {
        val root = PortablePluginSecurity.json.parseToJsonElement(body).jsonObject
        val chapterObj = root["chapter"] as? JsonObject
        val imagesArr = ((chapterObj?.get("chapter_data") as? JsonObject)?.get("images") as? JsonArray)
            ?: ((root["chapter_data"] as? JsonObject)?.get("images") as? JsonArray)
            ?: (root["data"] as? JsonArray)
            ?: (root["images"] as? JsonArray)
            ?: JsonArray(emptyList())
        val urls = buildList {
            for (img in imagesArr) {
                val raw = when (img) {
                    is JsonPrimitive -> img.contentOrNull
                    is JsonObject -> img["url"].stringOrNull()
                    else -> null
                }
                val resolved = resolveSafeJsonUrl(bundle, raw) ?: continue
                if (resolved !in this) add(resolved)
            }
        }
        val resolvedId = chapterObj?.get("chapter_slug").stringOrNull() ?: chapterId
        return PortablePageList(chapterId = resolvedId, pageUrls = urls)
    }

    private fun extractImageAttr(el: Element, preferredAttr: String?): String? {
        val candidates = buildList {
            if (!preferredAttr.isNullOrBlank()) add(preferredAttr)
            add("data-src")
            add("data-lazy-src")
            add("data-original")
            add("src")
        }
        for (attr in candidates) {
            val value = el.attr(attr).trim()
            if (value.isNotEmpty() && !value.startsWith("data:")) {
                return value
            }
        }
        return null
    }

    internal fun extractChapterNumber(name: String): Double? {
        val m = CHAPTER_NUMBER_RE.find(name) ?: FALLBACK_NUMBER_RE.find(name) ?: return null
        return m.groupValues.getOrNull(1)?.toDoubleOrNull()
    }
}
