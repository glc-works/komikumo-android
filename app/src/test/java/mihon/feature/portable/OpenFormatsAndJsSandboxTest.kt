package mihon.feature.portable

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OpenFormatsAndJsSandboxTest {

    private val defaultEvaluator = JsSandboxPluginRunner.evaluator

    @AfterEach
    fun tearDown() {
        JsSandboxPluginRunner.evaluator = defaultEvaluator
    }

    @Test
    fun `OPDS 1_2 XML parser extracts entries, covers, OpenSearch, and OPDS-PSE streaming links`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom"
                  xmlns:opds="http://opds-spec.org/2010/catalog"
                  xmlns:pse="http://vaemendis.net/opds-pse/ns">
              <title>Self-Hosted Comic Library</title>
              <link rel="search" href="/opds/search?q={searchTerms}" type="application/atom+xml"/>
              <link rel="next" href="/opds/all?page=2"/>
              <entry>
                <id>urn:book:1</id>
                <title>Starlight Chronicles Vol. 1</title>
                <author><name>A. Creator</name></author>
                <summary>Space adventure comic.</summary>
                <link rel="http://opds-spec.org/image/thumbnail" href="/covers/1.jpg" type="image/jpeg"/>
                <link rel="http://vaemendis.net/opds-pse/ns"
                      href="/opds/book/1/page/{pageNumber}"
                      type="image/jpeg"
                      pse:count="3"/>
                <link rel="http://opds-spec.org/acquisition" href="/download/1.cbz" type="application/vnd.comicbook+zip"/>
              </entry>
            </feed>
        """.trimIndent()

        assertTrue(OpenFormatParsers.isOpdsXml(xml))
        val parsed = OpenFormatParsers.parseOpdsFeed(xml, "https://library.example.org/opds/all")
        assertEquals("Self-Hosted Comic Library", parsed.title)
        assertEquals("https://library.example.org/opds/search?q={searchTerms}", parsed.searchTemplate)
        assertEquals("https://library.example.org/opds/all?page=2", parsed.nextHref)
        assertEquals(1, parsed.entries.size)

        val entry = parsed.entries.first()
        assertEquals("Starlight Chronicles Vol. 1", entry.title)
        assertEquals("A. Creator", entry.author)
        assertEquals("https://library.example.org/covers/1.jpg", entry.thumbnailUrl)
        assertEquals("https://library.example.org/opds/book/1/page/{pageNumber}", entry.pseHref)
        assertEquals(3, entry.pseCount)
        assertEquals("https://library.example.org/download/1.cbz", entry.acquisitionHref)
    }

    @Test
    fun `OPDS 2_0 Readium JSON parser extracts publications and readingOrder image pages`() {
        val catalogJson = """
            {
              "metadata": { "title": "OPDS 2.0 Catalog" },
              "links": [
                { "rel": "search", "href": "/opds2/search{?query}", "templated": true }
              ],
              "publications": [
                {
                  "metadata": {
                    "identifier": "pub-42",
                    "title": "Cloud Drift",
                    "author": { "name": "H. Sato" }
                  },
                  "images": [{ "href": "/img/42.webp", "type": "image/webp" }],
                  "links": [
                    { "rel": "self", "href": "/opds2/pub/42/manifest.json", "type": "application/divina+json" }
                  ]
                }
              ]
            }
        """.trimIndent()

        assertTrue(OpenFormatParsers.isOpdsJson(catalogJson))
        val parsed = OpenFormatParsers.parseOpdsFeed(catalogJson, "https://opds.example.org/opds2/feed.json")
        assertEquals("OPDS 2.0 Catalog", parsed.title)
        assertEquals("https://opds.example.org/opds2/search?query={searchTerms}", parsed.searchTemplate)
        assertEquals(1, parsed.entries.size)
        assertEquals("Cloud Drift", parsed.entries[0].title)
        assertEquals("H. Sato", parsed.entries[0].author)
        assertEquals("https://opds.example.org/opds2/pub/42/manifest.json", parsed.entries[0].manifestHref)

        val manifestJson = """
            {
              "metadata": { "title": "Cloud Drift" },
              "readingOrder": [
                { "href": "/pages/001.jpg", "type": "image/jpeg" },
                { "href": "/pages/002.jpg", "type": "image/jpeg" }
              ]
            }
        """.trimIndent()
        val manifest = OpenFormatParsers.parseOpds20Feed(
            manifestJson,
            "https://opds.example.org/opds2/pub/42/manifest.json",
        )
        assertEquals(
            listOf("https://opds.example.org/pages/001.jpg", "https://opds.example.org/pages/002.jpg"),
            manifest.readingOrderImageUrls,
        )
    }

    @Test
    fun `OpdsHttpSource streams OPDS-PSE pages and enforces NSFW vault isolation`() = runTest {
        val opdsXml = """
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:pse="http://vaemendis.net/opds-pse/ns">
              <title>Comic Shelf</title>
              <entry>
                <id>book-1</id>
                <title>Vol 1</title>
                <link rel="http://vaemendis.net/opds-pse/ns" href="/pse/1/{pageNumber}.jpg" pse:count="2"/>
              </entry>
            </feed>
        """.trimIndent()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(opdsXml.toResponseBody("application/atom+xml".toMediaType()))
                    .build()
            }
            .build()

        val bundle = PluginBundle.OpdsCatalog(
            manifest = SourcePluginManifest(
                pluginId = "opds.shelf",
                name = "Comic Shelf",
                lang = "en",
                version = "1.0",
                isNsfw = false,
                allowedHosts = listOf("shelf.example.org"),
            ),
            feedUrl = "https://shelf.example.org/opds",
            title = "Comic Shelf",
        )

        val source = OpdsHttpSource(bundle = bundle, customClient = client)
        val popular = source.getPopularManga(1)
        assertEquals(1, popular.mangas.size)
        val update = source.getMangaUpdate(popular.mangas.first(), emptyList(), true, true)
        val opdsChapters = update.chapters()
        assertEquals(1, opdsChapters.size)
        val pages = source.getPageList(opdsChapters.first())
        assertEquals(
            listOf("https://shelf.example.org/pse/1/0.jpg", "https://shelf.example.org/pse/1/1.jpg"),
            pages.map { it.imageUrl },
        )

        // NSFW vault isolation check
        val nsfwSource = OpdsHttpSource(
            bundle = bundle.copy(manifest = bundle.manifest.copy(isNsfw = true)),
            customClient = client,
            allowNsfwProvider = { false },
        )
        var blocked = false
        try {
            nsfwSource.getPopularManga(1)
        } catch (_: PortablePluginException.NsfwBlocked) {
            blocked = true
        }
        assertTrue(blocked)
    }

    @Test
    fun `RSS 2_0 and Atom 1_0 parser extracts comic strip images from enclosures, media, and HTML`() {
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/" xmlns:media="http://search.yahoo.com/mrss/">
              <channel>
                <title>Daily Pixel Comic</title>
                <link>https://comic.example.org/</link>
                <item>
                  <guid>ep-10</guid>
                  <title>Episode 10: The Return</title>
                  <link>https://comic.example.org/ep/10</link>
                  <enclosure url="https://comic.example.org/img/ep10_1.png" type="image/png" length="1234"/>
                  <media:content url="https://comic.example.org/img/ep10_2.png" medium="image"/>
                  <content:encoded><![CDATA[<p><img src="/img/ep10_3.png"/></p>]]></content:encoded>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        assertTrue(OpenFormatParsers.isRssOrAtomFeed(rssXml))
        val parsed = OpenFormatParsers.parseRssOrAtomFeed(rssXml, "https://comic.example.org/feed.xml")
        assertEquals("Daily Pixel Comic", parsed.title)
        assertEquals(1, parsed.episodes.size)
        assertEquals(
            listOf(
                "https://comic.example.org/img/ep10_1.png",
                "https://comic.example.org/img/ep10_2.png",
                "https://comic.example.org/img/ep10_3.png",
            ),
            parsed.episodes.first().imageUrls,
        )
    }

    @Test
    fun `WebDavArchiveHttpSource parses PROPFIND and streams pages from cached CBZ archive`() = runTest {
        val cbzBytes = buildSampleCbz(
            mapOf(
                "page_10.jpg" to byteArrayOf(1, 2, 3),
                "page_2.jpg" to byteArrayOf(4, 5, 6),
                "__MACOSX/._page_2.jpg" to byteArrayOf(9, 9),
            ),
        )
        val rootPropfind = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/comics/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/comics/My%20Series/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val seriesPropfind = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/comics/My%20Series/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/comics/My%20Series/Chapter%201.cbz</d:href>
                <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>${cbzBytes.size}</d:getcontentlength></d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        assertTrue(OpenFormatParsers.isWebDavMultistatus(rootPropfind))

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url.endsWith("/dav/comics/") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(207).message("Multi-Status")
                        .body(rootPropfind.toResponseBody("application/xml".toMediaType())).build()
                    url.endsWith("/dav/comics/My%20Series/") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(207).message("Multi-Status")
                        .body(seriesPropfind.toResponseBody("application/xml".toMediaType())).build()
                    url.endsWith("Chapter%201.cbz") -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(cbzBytes.toResponseBody("application/zip".toMediaType())).build()
                    else -> Response.Builder()
                        .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body("not found".toResponseBody("text/plain".toMediaType())).build()
                }
            }
            .build()

        val bundle = PluginBundle.WebDavArchive(
            manifest = SourcePluginManifest(
                pluginId = "webdav.drive",
                name = "Cloud Comics",
                lang = "all",
                version = "1.0",
                allowedHosts = listOf("drive.example.org"),
            ),
            baseUrl = "https://drive.example.org/dav/comics/",
        )
        val source = WebDavArchiveHttpSource(bundle = bundle, customClient = mockClient, cacheDir = null)
        val popular = source.getPopularManga(1)
        assertEquals(listOf("My Series"), popular.mangas.map { it.title })

        val update = source.getMangaUpdate(popular.mangas.first(), emptyList(), true, true)
        val davChapters = update.chapters()
        assertEquals(listOf("Chapter 1"), davChapters.map { it.name })

        val pages = source.getPageList(davChapters.first())
        assertEquals(2, pages.size)
        // Natural sort order: page_2.jpg before page_10.jpg, and __MACOSX ignored
        assertTrue(pages[0].imageUrl!!.contains("page_2.jpg"))
        assertTrue(pages[1].imageUrl!!.contains("page_10.jpg"))

        // Streaming page bytes via OpenFormatArchiveInterceptor works directly through source.client
        val imgBytes = source.getImage(pages[0]).use { it.body.bytes() }
        assertEquals(listOf<Byte>(4, 5, 6), imgBytes.toList())

        // Client-side search filtering
        val searchHit = source.getSearchManga(1, "series", FilterList())
        assertEquals(1, searchHit.mangas.size)
        val searchMiss = source.getSearchManga(1, "other", FilterList())
        assertTrue(searchMiss.mangas.isEmpty())
    }

    @Test
    fun `Tier 4 JsSandboxPluginRunner validates scripts, shadows globals, and rejects off-host SSRF URLs`() {
        val validBundle = PluginBundle.JsSandbox(
            manifest = SourcePluginManifest(
                pluginId = "js.demo",
                name = "Demo JS",
                lang = "en",
                version = "1.0.0",
                allowedHosts = listOf("api.example.org"),
            ),
            baseUrl = "https://api.example.org",
            script = "function buildRequest(ctx) { return { url: ctx.baseUrl + '/search?q=' + ctx.query }; }",
            supportsLatest = true,
        )

        // Envelope shadows network/process globals
        val envelope = JsSandboxPluginRunner.buildSandboxedEnvelope(validBundle.script, "buildRequest", "{}")
        assertTrue(envelope.contains("fetch, XMLHttpRequest, WebSocket, importScripts, require, process"))
        assertTrue(envelope.contains("\"use strict\""))

        // Deterministic evaluator for JVM unit test verification
        JsSandboxPluginRunner.evaluator = JsSandboxPluginRunner.JsEvaluator { wrapped ->
            when {
                wrapped.contains("parseSearch") ->
                    """{"hasNextPage":true,"items":[{"id":"m1","url":"/manga/m1",""" +
                        """"title":"JS Manga","thumbnailUrl":"/covers/m1.jpg"}]}"""
                wrapped.contains("parseChapters") ->
                    """[{"id":"c1","url":"/ch/c1","name":"Chapter 1","chapterNumber":1.0}]"""
                wrapped.contains("parsePages") ->
                    """{"chapterId":"c1","pageUrls":""" +
                        """["https://api.example.org/p1.jpg","https://api.example.org/p2.jpg"]}"""
                else -> """{"method":"GET","url":"https://api.example.org/search?q=hero"}"""
            }
        }

        val req = PortablePluginParser.buildSearchRequest(validBundle, "hero", 1)
        assertEquals("https://api.example.org/search?q=hero", req.url)

        val searchPage = PortablePluginParser.parseSearchResponse(validBundle, "{}", req.url, "hero", 1, 200)
        assertTrue(searchPage.hasNextPage)
        assertEquals(1, searchPage.items.size)
        assertEquals("https://api.example.org/covers/m1.jpg", searchPage.items[0].thumbnailUrl)

        val chapters = PortablePluginParser.parseChaptersResponse(validBundle, "{}", req.url, "m1", 200)
        assertEquals(1, chapters.size)
        assertEquals("Chapter 1", chapters[0].name)

        val pages = PortablePluginParser.parsePagesResponse(validBundle, "c1", "{}", req.url, 200)
        assertEquals(2, pages.pageUrls.size)

        // SSRF / off-host rejection
        JsSandboxPluginRunner.evaluator = JsSandboxPluginRunner.JsEvaluator {
            """{"method":"GET","url":"https://evil.attacker.invalid/steal"}"""
        }
        assertThrows(PortablePluginException.HostNotAllowed::class.java) {
            PortablePluginParser.buildSearchRequest(validBundle, "hero", 1)
        }

        // Oversized script rejection
        val hugeBundle = validBundle.copy(script = "a".repeat(JsSandboxPluginRunner.MAX_SCRIPT_BYTES + 1))
        assertThrows(PortablePluginException.InvalidManifest::class.java) {
            PortablePluginSecurity.validateBundle(hugeBundle)
        }
    }

    @Test
    fun `ExtensionStoresViewModel prioritizes portable error for OPDS, RSS, and WebDAV URLs`() {
        assertTrue(
            eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresViewModel
                .looksLikeDirectOpenFormatUrl("https://library.example.org/opds/v1.2"),
        )
        assertTrue(
            eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresViewModel
                .looksLikeDirectOpenFormatUrl("webdavs://drive.example.org/comics/"),
        )
        assertFalse(
            eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresViewModel
                .looksLikeDirectOpenFormatUrl("https://repo.example.org/index.min.json"),
        )
        assertEquals(
            "HTTP 401 while fetching OPDS feed",
            eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresViewModel.chooseCreateRepoError(
                baseUrl = "https://library.example.org/opds",
                apkError = "Invalid APK index.min.json",
                portableError = "HTTP 401 while fetching OPDS feed",
            ),
        )
        assertEquals(
            "Invalid APK index.min.json",
            eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresViewModel.chooseCreateRepoError(
                baseUrl = "https://repo.example.org/index.min.json",
                apkError = "Invalid APK index.min.json",
                portableError = "Not a signed repo",
            ),
        )
    }

    private fun buildSampleCbz(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, data) in files) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
