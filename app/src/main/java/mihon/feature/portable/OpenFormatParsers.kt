package mihon.feature.portable

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

data class OpdsEntry(
    val id: String,
    val title: String,
    val author: String? = null,
    val summary: String? = null,
    val thumbnailUrl: String? = null,
    val subsectionHref: String? = null,
    val pseHref: String? = null,
    val pseCount: Int = 0,
    val acquisitionHref: String? = null,
    val acquisitionType: String? = null,
    val manifestHref: String? = null,
)

data class OpdsFeedResult(
    val title: String,
    val searchTemplate: String? = null,
    val nextHref: String? = null,
    val entries: List<OpdsEntry> = emptyList(),
    val readingOrderImageUrls: List<String> = emptyList(),
)

data class RssEpisode(
    val id: String,
    val title: String,
    val link: String? = null,
    val author: String? = null,
    val publishedAt: String? = null,
    val imageUrls: List<String> = emptyList(),
)

data class RssFeedResult(
    val title: String,
    val siteUrl: String? = null,
    val iconUrl: String? = null,
    val episodes: List<RssEpisode> = emptyList(),
)

data class WebDavEntry(
    val href: String,
    val name: String,
    val isCollection: Boolean,
    val contentLength: Long = 0L,
    val contentType: String? = null,
    val lastModified: String? = null,
) {
    val isComicArchive: Boolean
        get() = !isCollection && (
            name.endsWith(".cbz", ignoreCase = true) ||
                name.endsWith(".zip", ignoreCase = true)
            )

    val isPdf: Boolean
        get() = !isCollection && name.endsWith(".pdf", ignoreCase = true)

    val isImage: Boolean
        get() = !isCollection && OpenFormatParsers.isImageFilename(name)
}

object OpenFormatParsers {

    private const val OPDS_PSE_REL = "http://vaemendis.net/opds-pse/ns"
    private const val OPDS_ACQ_PREFIX = "http://opds-spec.org/acquisition"
    private const val OPDS_IMAGE_REL = "http://opds-spec.org/image"
    private const val OPDS_THUMB_REL = "http://opds-spec.org/image/thumbnail"
    private const val MAX_ZIP_ENTRY_BYTES = 25 * 1024 * 1024

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
    private val NATURAL_PART_RE = Regex("""(\d+|\D+)""")

    fun isImageFilename(name: String): Boolean {
        val clean = name.substringAfterLast('/').trim()
        if (clean.isEmpty() || clean.startsWith(".")) return false
        val ext = clean.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTENSIONS
    }

    fun isOpdsJson(body: String): Boolean {
        val trimmed = body.trimStart()
        if (!trimmed.startsWith("{")) return false
        val root = runCatching {
            PortablePluginSecurity.json.parseToJsonElement(trimmed).jsonObject
        }.getOrNull() ?: return false
        if (root["metadata"] !is JsonObject) return false
        return root["publications"] is JsonArray ||
            root["navigation"] is JsonArray ||
            root["groups"] is JsonArray ||
            root["readingOrder"] is JsonArray
    }

    fun isOpdsXml(body: String): Boolean {
        val head = body.take(4096)
        if (!head.contains("<feed", ignoreCase = true)) return false
        return head.contains("opds-spec.org", ignoreCase = true) ||
            head.contains("opds-catalog", ignoreCase = true) ||
            head.contains("opds-pse", ignoreCase = true)
    }

    fun isRssOrAtomFeed(body: String): Boolean {
        val head = body.take(4096)
        if (head.contains("<rss", ignoreCase = true) || head.contains("<rdf:RDF", ignoreCase = true)) {
            return true
        }
        return head.contains("<feed", ignoreCase = true) && !isOpdsXml(body)
    }

    fun isWebDavMultistatus(body: String): Boolean {
        val head = body.take(4096).lowercase()
        return head.contains("<multistatus") ||
            head.contains(":multistatus")
    }

    fun parseOpdsFeed(body: String, baseUrl: String): OpdsFeedResult {
        return if (body.trimStart().startsWith("{")) {
            parseOpds20Feed(body, baseUrl)
        } else {
            parseOpds12Feed(body, baseUrl)
        }
    }

    fun parseOpds12Feed(xml: String, baseUrl: String): OpdsFeedResult {
        val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
        val feedEl = doc.children().firstOrNull { localName(it) == "feed" } ?: doc
        val feedTitle = directChildText(feedEl, "title").orEmpty().ifBlank { "OPDS Catalog" }

        var searchTemplate: String? = null
        var nextHref: String? = null
        for (link in directChildren(feedEl, "link")) {
            val rel = link.attr("rel").trim().lowercase()
            val href = link.attr("href").trim()
            if (href.isEmpty()) continue
            val resolved = PortablePluginParser.resolveRelativeUrl(baseUrl, href)
            when {
                rel == "next" && nextHref == null -> nextHref = resolved
                rel == "search" && searchTemplate == null -> {
                    if (resolved.contains("{searchTerms}", ignoreCase = true)) {
                        searchTemplate = resolved
                    }
                }
            }
        }

        val entries = buildList {
            for (entry in directChildren(feedEl, "entry")) {
                val title = directChildText(entry, "title").orEmpty().trim()
                if (title.isEmpty()) continue
                val id = directChildText(entry, "id").orEmpty().trim().ifBlank { title }
                val author = directChildren(entry, "author")
                    .firstOrNull()
                    ?.let { directChildText(it, "name") }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                val summary = (directChildText(entry, "summary") ?: directChildText(entry, "content"))
                    ?.let { Jsoup.parse(it).text().trim() }
                    ?.takeIf { it.isNotEmpty() }

                var thumb: String? = null
                var fullImage: String? = null
                var subsection: String? = null
                var pseHref: String? = null
                var pseCount = 0
                var acqHref: String? = null
                var acqType: String? = null

                for (link in directChildren(entry, "link")) {
                    val rel = link.attr("rel").trim()
                    val relLower = rel.lowercase()
                    val type = link.attr("type").trim().lowercase()
                    val href = link.attr("href").trim()
                    if (href.isEmpty()) continue
                    val resolved = PortablePluginParser.resolveRelativeUrl(baseUrl, href)

                    when {
                        relLower == OPDS_PSE_REL || relLower.contains("opds-pse") -> {
                            pseHref = resolved
                            val countAttr = link.attributes()
                                .firstOrNull {
                                    it.key.endsWith(":count", ignoreCase = true) ||
                                        it.key.equals("count", ignoreCase = true)
                                }
                                ?.value
                                ?.toIntOrNull()
                                ?: 0
                            pseCount = countAttr.coerceAtLeast(0)
                        }
                        relLower == OPDS_THUMB_REL -> thumb = resolved
                        relLower == OPDS_IMAGE_REL -> fullImage = resolved
                        relLower.startsWith(OPDS_ACQ_PREFIX) -> {
                            val isArchive = type.contains("cbz") || type.contains("zip") ||
                                resolved.endsWith(".cbz", ignoreCase = true) ||
                                resolved.endsWith(".zip", ignoreCase = true)
                            if (acqHref == null || isArchive) {
                                acqHref = resolved
                                acqType = type
                            }
                        }
                        type.contains("profile=opds-catalog") || relLower == "subsection" -> {
                            if (subsection == null) subsection = resolved
                        }
                    }
                }

                add(
                    OpdsEntry(
                        id = id,
                        title = title,
                        author = author,
                        summary = summary,
                        thumbnailUrl = thumb ?: fullImage,
                        subsectionHref = subsection,
                        pseHref = pseHref,
                        pseCount = pseCount,
                        acquisitionHref = acqHref,
                        acquisitionType = acqType,
                    ),
                )
            }
        }

        return OpdsFeedResult(
            title = feedTitle,
            searchTemplate = searchTemplate,
            nextHref = nextHref,
            entries = entries,
        )
    }

    fun parseOpds20Feed(jsonStr: String, baseUrl: String): OpdsFeedResult {
        val root = PortablePluginSecurity.json.parseToJsonElement(jsonStr).jsonObject
        val metadata = root["metadata"] as? JsonObject
        val feedTitle = extractLocalizedText(metadata?.get("title")).ifBlank { "OPDS Catalog" }

        var searchTemplate: String? = null
        var nextHref: String? = null
        val rootLinks = root["links"] as? JsonArray ?: JsonArray(emptyList())
        for (el in rootLinks) {
            val obj = el as? JsonObject ?: continue
            val href = obj["href"].asStringOrNull() ?: continue
            val rels = extractRels(obj["rel"])
            val resolved = PortablePluginParser.resolveRelativeUrl(baseUrl, href)
            if ("next" in rels && nextHref == null) {
                nextHref = resolved
            }
            if ("search" in rels && searchTemplate == null) {
                val normalized = resolved.replace("{?query}", "?query={searchTerms}")
                    .replace("{query}", "{searchTerms}")
                searchTemplate = normalized
            }
        }

        val readingOrderUrls = buildList {
            val readingOrder = root["readingOrder"] as? JsonArray ?: JsonArray(emptyList())
            for (el in readingOrder) {
                val obj = el as? JsonObject ?: continue
                val href = obj["href"].asStringOrNull() ?: continue
                val type = obj["type"].asStringOrNull().orEmpty().lowercase()
                if (type.startsWith("image/") || isImageFilename(href)) {
                    add(PortablePluginParser.resolveRelativeUrl(baseUrl, href))
                }
            }
        }

        val entries = mutableListOf<OpdsEntry>()

        fun parsePublication(pubObj: JsonObject) {
            val meta = pubObj["metadata"] as? JsonObject ?: return
            val title = extractLocalizedText(meta["title"]).trim()
            if (title.isEmpty()) return
            val id = meta["identifier"].asStringOrNull() ?: title
            val author = extractAuthor(meta["author"])
            val summary = extractLocalizedText(meta["description"]).takeIf { it.isNotEmpty() }

            val images = pubObj["images"] as? JsonArray ?: JsonArray(emptyList())
            val thumb = images.firstNotNullOfOrNull { (it as? JsonObject)?.get("href").asStringOrNull() }
                ?.let { PortablePluginParser.resolveRelativeUrl(baseUrl, it) }

            var pseHref: String? = null
            var pseCount = 0
            var acqHref: String? = null
            var acqType: String? = null
            var manifestHref: String? = null

            val links = pubObj["links"] as? JsonArray ?: JsonArray(emptyList())
            for (el in links) {
                val lObj = el as? JsonObject ?: continue
                val href = lObj["href"].asStringOrNull() ?: continue
                val type = lObj["type"].asStringOrNull().orEmpty().lowercase()
                val rels = extractRels(lObj["rel"])
                val resolved = PortablePluginParser.resolveRelativeUrl(baseUrl, href)

                when {
                    rels.any { it.contains("opds-pse") } -> {
                        pseHref = resolved
                        val props = lObj["properties"] as? JsonObject
                        pseCount = (props?.get("numberOfItems") ?: lObj["numberOfItems"])
                            .let { (it as? JsonPrimitive)?.intOrNull }
                            ?.coerceAtLeast(0)
                            ?: 0
                    }
                    type.contains("divina+json") || type.contains("webpub+json") -> {
                        manifestHref = resolved
                    }
                    rels.any { it.startsWith(OPDS_ACQ_PREFIX) || it == "acquisition" } -> {
                        val isArchive = type.contains("cbz") || type.contains("zip") ||
                            resolved.endsWith(".cbz", ignoreCase = true) ||
                            resolved.endsWith(".zip", ignoreCase = true)
                        if (acqHref == null || isArchive) {
                            acqHref = resolved
                            acqType = type
                        }
                    }
                }
            }

            entries.add(
                OpdsEntry(
                    id = id,
                    title = title,
                    author = author,
                    summary = summary,
                    thumbnailUrl = thumb,
                    pseHref = pseHref,
                    pseCount = pseCount,
                    acquisitionHref = acqHref,
                    acquisitionType = acqType,
                    manifestHref = manifestHref,
                ),
            )
        }

        (root["publications"] as? JsonArray)?.forEach { (it as? JsonObject)?.let(::parsePublication) }
        (root["groups"] as? JsonArray)?.forEach { groupEl ->
            val groupObj = groupEl as? JsonObject ?: return@forEach
            (groupObj["publications"] as? JsonArray)?.forEach { (it as? JsonObject)?.let(::parsePublication) }
            (groupObj["navigation"] as? JsonArray)?.forEach { navEl ->
                val navObj = navEl as? JsonObject ?: return@forEach
                val href = navObj["href"].asStringOrNull() ?: return@forEach
                val title = navObj["title"].asStringOrNull().orEmpty().trim()
                if (title.isNotEmpty()) {
                    val resolved = PortablePluginParser.resolveRelativeUrl(baseUrl, href)
                    entries.add(OpdsEntry(id = resolved, title = title, subsectionHref = resolved))
                }
            }
        }
        if (entries.isEmpty()) {
            (root["navigation"] as? JsonArray)?.forEach { navEl ->
                val navObj = navEl as? JsonObject ?: return@forEach
                val href = navObj["href"].asStringOrNull() ?: return@forEach
                val title = navObj["title"].asStringOrNull().orEmpty().trim()
                if (title.isNotEmpty()) {
                    val resolved = PortablePluginParser.resolveRelativeUrl(baseUrl, href)
                    entries.add(OpdsEntry(id = resolved, title = title, subsectionHref = resolved))
                }
            }
        }

        return OpdsFeedResult(
            title = feedTitle,
            searchTemplate = searchTemplate,
            nextHref = nextHref,
            entries = entries,
            readingOrderImageUrls = readingOrderUrls,
        )
    }

    fun parseRssOrAtomFeed(xml: String, feedUrl: String): RssFeedResult {
        val doc = Jsoup.parse(xml, feedUrl, Parser.xmlParser())
        val channelEl = doc.allElements.firstOrNull { localName(it) == "channel" }
        if (channelEl != null) {
            return parseRss20(channelEl, feedUrl)
        }
        val feedEl = doc.allElements.firstOrNull { localName(it) == "feed" } ?: doc
        return parseAtom10(feedEl, feedUrl)
    }

    private fun parseRss20(channel: Element, feedUrl: String): RssFeedResult {
        val title = directChildText(channel, "title").orEmpty().trim().ifBlank { "Webcomic Feed" }
        val siteUrl = directChildText(channel, "link")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { PortablePluginParser.resolveRelativeUrl(feedUrl, it) }
        val iconUrl = directChildren(channel, "image")
            .firstOrNull()
            ?.let { directChildText(it, "url") }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { PortablePluginParser.resolveRelativeUrl(siteUrl ?: feedUrl, it) }

        val episodes = buildList {
            for (item in directChildren(channel, "item")) {
                val epTitle = directChildText(item, "title").orEmpty().trim()
                val link = directChildText(item, "link")?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { PortablePluginParser.resolveRelativeUrl(siteUrl ?: feedUrl, it) }
                val guid = directChildText(item, "guid")?.trim()?.takeIf { it.isNotEmpty() }
                val id = guid ?: link ?: epTitle
                if (id.isBlank()) continue
                val author = (directChildText(item, "creator") ?: directChildText(item, "author"))
                    ?.trim()?.takeIf { it.isNotEmpty() }
                val pubDate = directChildText(item, "pubDate")?.trim()?.takeIf { it.isNotEmpty() }
                val images = extractItemImages(item, link ?: siteUrl ?: feedUrl)

                add(
                    RssEpisode(
                        id = id,
                        title = epTitle.ifBlank { "Episode ${size + 1}" },
                        link = link,
                        author = author,
                        publishedAt = pubDate,
                        imageUrls = images,
                    ),
                )
            }
        }
        return RssFeedResult(
            title = title,
            siteUrl = siteUrl,
            iconUrl = iconUrl ?: episodes.firstOrNull()?.imageUrls?.firstOrNull(),
            episodes = episodes,
        )
    }

    private fun parseAtom10(feed: Element, feedUrl: String): RssFeedResult {
        val title = directChildText(feed, "title").orEmpty().trim().ifBlank { "Webcomic Feed" }
        val siteUrl = directChildren(feed, "link")
            .firstOrNull { it.attr("rel").ifBlank { "alternate" }.equals("alternate", ignoreCase = true) }
            ?.attr("href")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { PortablePluginParser.resolveRelativeUrl(feedUrl, it) }
        val iconUrl = (directChildText(feed, "icon") ?: directChildText(feed, "logo"))
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { PortablePluginParser.resolveRelativeUrl(siteUrl ?: feedUrl, it) }

        val episodes = buildList {
            for (entry in directChildren(feed, "entry")) {
                val epTitle = directChildText(entry, "title").orEmpty().trim()
                val link = directChildren(entry, "link")
                    .firstOrNull { it.attr("rel").ifBlank { "alternate" }.equals("alternate", ignoreCase = true) }
                    ?.attr("href")?.trim()?.takeIf { it.isNotEmpty() }
                    ?.let { PortablePluginParser.resolveRelativeUrl(siteUrl ?: feedUrl, it) }
                val id = directChildText(entry, "id")?.trim()?.takeIf { it.isNotEmpty() } ?: link ?: epTitle
                if (id.isBlank()) continue
                val author = directChildren(entry, "author")
                    .firstOrNull()
                    ?.let { directChildText(it, "name") }
                    ?.trim()?.takeIf { it.isNotEmpty() }
                val pubDate = (directChildText(entry, "published") ?: directChildText(entry, "updated"))
                    ?.trim()?.takeIf { it.isNotEmpty() }
                val images = extractItemImages(entry, link ?: siteUrl ?: feedUrl)

                add(
                    RssEpisode(
                        id = id,
                        title = epTitle.ifBlank { "Episode ${size + 1}" },
                        link = link,
                        author = author,
                        publishedAt = pubDate,
                        imageUrls = images,
                    ),
                )
            }
        }
        return RssFeedResult(
            title = title,
            siteUrl = siteUrl,
            iconUrl = iconUrl ?: episodes.firstOrNull()?.imageUrls?.firstOrNull(),
            episodes = episodes,
        )
    }

    private fun extractItemImages(item: Element, baseUrl: String): List<String> {
        val urls = LinkedHashSet<String>()

        fun addCandidate(raw: String?) {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty() || clean.startsWith("data:", ignoreCase = true)) return
            val resolved = PortablePluginParser.resolveRelativeUrl(baseUrl, clean)
            if (resolved.startsWith("https://") || resolved.startsWith("http://")) {
                urls.add(resolved)
            }
        }

        // 1. RSS <enclosure type="image/..."> and Atom <link rel="enclosure" type="image/...">
        for (el in item.children()) {
            val lname = localName(el)
            if (lname == "enclosure") {
                val type = el.attr("type").lowercase()
                val url = el.attr("url")
                if (type.startsWith("image/") || isImageFilename(url)) {
                    addCandidate(url)
                }
            } else if (lname == "link" && el.attr("rel").equals("enclosure", ignoreCase = true)) {
                val type = el.attr("type").lowercase()
                val href = el.attr("href")
                if (type.startsWith("image/") || isImageFilename(href)) {
                    addCandidate(href)
                }
            }
        }

        // 2. Media RSS <media:content>
        for (el in item.allElements) {
            if (localName(el) == "content" && el.tagName().contains(':')) {
                val url = el.attr("url")
                val medium = el.attr("medium").lowercase()
                val type = el.attr("type").lowercase()
                if (url.isNotBlank() && (medium == "image" || type.startsWith("image/") || isImageFilename(url))) {
                    addCandidate(url)
                }
            }
        }

        // 3. Embedded HTML <img> inside <content:encoded>, <content>, <description>, <summary>
        for (tag in listOf("encoded", "content", "description", "summary")) {
            for (child in directChildren(item, tag)) {
                if (child.tagName().contains(':') && tag == "content") continue
                val htmlText = child.text()
                if (htmlText.contains("<img", ignoreCase = true)) {
                    val frag = Jsoup.parseBodyFragment(htmlText, baseUrl)
                    for (img in frag.select("img")) {
                        val src = img.attr("data-src").ifBlank { img.attr("src") }
                        addCandidate(src)
                    }
                }
            }
        }

        // 4. Fallback <media:thumbnail> if no full images found
        if (urls.isEmpty()) {
            for (el in item.allElements) {
                if (localName(el) == "thumbnail") {
                    addCandidate(el.attr("url"))
                }
            }
        }

        return urls.toList()
    }

    fun parseWebDavPropfind(xml: String, baseUrl: String): List<WebDavEntry> {
        val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
        val basePath = normalizeDavPath(runCatching { URI(baseUrl).rawPath }.getOrNull().orEmpty())

        return buildList {
            for (resp in doc.allElements) {
                if (localName(resp) != "response") continue
                val rawHref = directChildText(resp, "href")?.trim().orEmpty()
                if (rawHref.isEmpty()) continue
                val resolvedUrl = PortablePluginParser.resolveRelativeUrl(baseUrl, rawHref)
                val entryPath = normalizeDavPath(runCatching { URI(resolvedUrl).rawPath }.getOrNull().orEmpty())
                if (entryPath == basePath) continue

                val isCollection = resp.allElements.any { localName(it) == "collection" }
                val length = resp.allElements.firstOrNull { localName(it) == "getcontentlength" }
                    ?.text()?.trim()?.toLongOrNull() ?: 0L
                val contentType = resp.allElements.firstOrNull { localName(it) == "getcontenttype" }
                    ?.text()?.trim()?.takeIf { it.isNotEmpty() }
                val lastMod = resp.allElements.firstOrNull { localName(it) == "getlastmodified" }
                    ?.text()?.trim()?.takeIf { it.isNotEmpty() }
                val displayName = resp.allElements.firstOrNull { localName(it) == "displayname" }
                    ?.text()?.trim()?.takeIf { it.isNotEmpty() }

                val rawSeg = entryPath.trimEnd('/').substringAfterLast('/')
                val decodedName = displayName ?: runCatching {
                    URLDecoder.decode(rawSeg, Charsets.UTF_8.name())
                }.getOrDefault(rawSeg)
                if (decodedName.isBlank() || decodedName.startsWith(".")) continue

                add(
                    WebDavEntry(
                        href = resolvedUrl,
                        name = decodedName,
                        isCollection = isCollection,
                        contentLength = length,
                        contentType = contentType,
                        lastModified = lastMod,
                    ),
                )
            }
        }.sortedWith(
            compareByDescending<WebDavEntry> { it.isCollection }
                .thenComparator { a, b -> compareNatural(a.name, b.name) },
        )
    }

    /**
     * Random-access ZIP entry lister using [ZipFile] central directory (O(1) memory, zero full-file RAM buffer).
     */
    fun listZipFileImageEntries(zipFile: File): List<String> {
        val names = mutableListOf<String>()
        ZipFile(zipFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (!entry.isDirectory &&
                    !name.startsWith("__MACOSX/") &&
                    !name.contains("..") &&
                    isImageFilename(name)
                ) {
                    names.add(name)
                }
            }
        }
        return names.sortedWith(::compareNatural)
    }

    /**
     * Extracts a single image entry from a disk ZIP/CBZ via random-access [ZipFile] with a 25 MiB safety cap.
     */
    fun extractZipFileEntry(zipFile: File, targetName: String): ByteArray? {
        if (targetName.contains("..") || targetName.startsWith("__MACOSX/")) return null
        ZipFile(zipFile).use { zf ->
            val entry = zf.getEntry(targetName) ?: return null
            if (entry.isDirectory) return null
            if (entry.size > MAX_ZIP_ENTRY_BYTES) {
                throw IllegalStateException("Archive image entry exceeds 25 MiB safety limit")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            zf.getInputStream(entry).use { input ->
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_ZIP_ENTRY_BYTES) {
                        throw IllegalStateException("Archive image entry exceeds 25 MiB safety limit")
                    }
                    out.write(buf, 0, read)
                }
            }
            return out.toByteArray()
        }
    }

    /**
     * Detects when an OPDS root feed contains only top-level navigation folders (e.g., Komga/Kavita
     * "All Series", "Libraries", "New") and picks the best catalog link to auto-descend into.
     */
    fun pickOpdsAutoDescendLink(feed: OpdsFeedResult): String? {
        if (feed.entries.isEmpty()) return null
        val allNavOnly = feed.entries.all {
            !it.subsectionHref.isNullOrBlank() &&
                it.pseHref.isNullOrBlank() &&
                it.acquisitionHref.isNullOrBlank() &&
                it.manifestHref.isNullOrBlank() &&
                it.thumbnailUrl.isNullOrBlank()
        }
        if (!allNavOnly) return null
        val preferred = listOf(
            "all series",
            "series",
            "all books",
            "all comics",
            "all manga",
            "comics",
            "manga",
            "new",
            "latest",
            "recent",
            "all",
        )
        for (kw in preferred) {
            val match = feed.entries.firstOrNull { it.title.trim().equals(kw, ignoreCase = true) }
                ?: feed.entries.firstOrNull { it.title.contains(kw, ignoreCase = true) }
            if (match?.subsectionHref != null) return match.subsectionHref
        }
        return null
    }

    private val NOISE_IMAGE_RE = Regex(
        """(?i)(?:gravatar|avatar|emoji|favicon|sprite|badge|pixel|tracking|1x1|analytics|/icons?/|/logo|share-|social-)""",
    )

    /**
     * Extracts probable comic strip images from an episode HTML page while stripping site chrome
     * (`header`, `footer`, `nav`, `aside`), SVG icons, avatars, logos, and tracking pixels.
     */
    fun extractCleanComicImagesFromHtml(html: String, pageUrl: String): List<String> {
        val doc = Jsoup.parse(html, pageUrl)
        doc.select("header, footer, nav, aside, .sidebar, #sidebar, .comments, #comments").remove()
        val urls = LinkedHashSet<String>()
        for (img in doc.select("img")) {
            val raw = img.attr("data-src").ifBlank { img.attr("src") }.trim()
            if (raw.isEmpty() || raw.startsWith("data:", ignoreCase = true)) continue
            val w = img.attr("width").toIntOrNull()
            val h = img.attr("height").toIntOrNull()
            if ((w != null && w in 1..48) || (h != null && h in 1..48)) continue
            val resolved = PortablePluginParser.resolveRelativeUrl(pageUrl, raw)
            if (!resolved.startsWith("https://") && !resolved.startsWith("http://")) continue
            if (resolved.substringBefore('?').endsWith(".svg", ignoreCase = true)) continue
            if (NOISE_IMAGE_RE.containsMatchIn(resolved)) continue
            urls.add(resolved)
        }
        return urls.toList()
    }

    fun listArchiveImageEntries(zipBytes: ByteArray): List<String> {
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                if (!entry.isDirectory &&
                    !name.startsWith("__MACOSX/") &&
                    !name.contains("..") &&
                    isImageFilename(name)
                ) {
                    names.add(name)
                }
                zis.closeEntry()
            }
        }
        return names.sortedWith(::compareNatural)
    }

    fun extractZipEntry(zipBytes: ByteArray, targetName: String): ByteArray? {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            val buf = ByteArray(8192)
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == targetName && !entry.isDirectory) {
                    val out = ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = zis.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_ZIP_ENTRY_BYTES) {
                            throw IllegalStateException("Archive image entry exceeds 25 MiB safety limit")
                        }
                        out.write(buf, 0, read)
                    }
                    return out.toByteArray()
                }
                zis.closeEntry()
            }
        }
        return null
    }

    fun mimeTypeForImageName(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "bmp" -> "image/bmp"
            else -> "image/jpeg"
        }
    }

    fun compareNatural(a: String, b: String): Int {
        val partsA = NATURAL_PART_RE.findAll(a.lowercase()).map { it.value }.toList()
        val partsB = NATURAL_PART_RE.findAll(b.lowercase()).map { it.value }.toList()
        val len = minOf(partsA.size, partsB.size)
        for (i in 0 until len) {
            val pa = partsA[i]
            val pb = partsB[i]
            if (pa == pb) continue
            val na = pa.toBigIntegerOrNull()
            val nb = pb.toBigIntegerOrNull()
            if (na != null && nb != null) {
                val cmp = na.compareTo(nb)
                if (cmp != 0) return cmp
            }
            return pa.compareTo(pb)
        }
        return partsA.size.compareTo(partsB.size)
    }

    private fun normalizeDavPath(rawPath: String): String {
        val decoded = runCatching { URLDecoder.decode(rawPath, Charsets.UTF_8.name()) }.getOrDefault(rawPath)
        val trimmed = decoded.trimEnd('/')
        return if (trimmed.isEmpty()) "/" else trimmed
    }

    private fun localName(el: Element): String = el.tagName().substringAfter(':').lowercase()

    private fun directChildren(parent: Element, expectedLocalName: String): List<Element> {
        val target = expectedLocalName.lowercase()
        return parent.children().filter { localName(it) == target }
    }

    private fun directChildText(parent: Element, expectedLocalName: String): String? {
        return directChildren(parent, expectedLocalName).firstOrNull()?.text()
    }

    private fun JsonElement?.asStringOrNull(): String? =
        (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun extractLocalizedText(el: JsonElement?): String {
        return when (el) {
            is JsonPrimitive -> el.contentOrNull?.trim().orEmpty()
            is JsonObject -> el.values.firstNotNullOfOrNull { it.asStringOrNull() }.orEmpty()
            else -> ""
        }
    }

    private fun extractRels(el: JsonElement?): List<String> {
        return when (el) {
            is JsonPrimitive -> listOfNotNull(el.contentOrNull?.trim()?.lowercase())
            is JsonArray -> el.mapNotNull { it.asStringOrNull()?.lowercase() }
            else -> emptyList()
        }
    }

    private fun extractAuthor(el: JsonElement?): String? {
        return when (el) {
            is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            is JsonObject -> extractLocalizedText(el["name"]).takeIf { it.isNotEmpty() }
            is JsonArray -> el.mapNotNull { extractAuthor(it) }.joinToString(", ").takeIf { it.isNotEmpty() }
            else -> null
        }
    }
}
