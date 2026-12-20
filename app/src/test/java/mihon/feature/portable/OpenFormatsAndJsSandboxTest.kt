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
        assertTrue(
            eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresViewModel
                .looksLikeDirectOpenFormatUrl("http://192.168.1.50:25600/opds/v1.2"),
        )
        assertTrue(
            eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresViewModel
                .looksLikeDirectOpenFormatUrl("webdav://nas.local/comics/"),
        )
    }

    @Test
    fun `validateSelfHostedUrl permits private LAN http but blocks public http and cloud metadata IPs`() {
        assertEquals("192.168.1.50", PortablePluginSecurity.validateSelfHostedUrl("http://192.168.1.50:25600/opds"))
        assertEquals("nas.local", PortablePluginSecurity.validateSelfHostedUrl("http://nas.local/dav/"))
        assertEquals("localhost", PortablePluginSecurity.validateSelfHostedUrl("http://localhost:8080/opds"))
        assertEquals("10.0.0.5", PortablePluginSecurity.validateSelfHostedUrl("http://10.0.0.5/comics/"))
        assertEquals("172.16.4.2", PortablePluginSecurity.validateSelfHostedUrl("http://172.16.4.2/opds"))
        assertEquals(
            "library.example.org",
            PortablePluginSecurity.validateSelfHostedUrl("https://library.example.org/opds"),
        )

        // Public cleartext HTTP is blocked
        assertThrows(PortablePluginException.InsecureScheme::class.java) {
            PortablePluginSecurity.validateSelfHostedUrl("http://public.example.org/opds")
        }
        // Cloud metadata / link-local endpoints are blocked on BOTH http and https
        assertThrows(PortablePluginException.PrivateIpBlocked::class.java) {
            PortablePluginSecurity.validateSelfHostedUrl("http://169.254.169.254/latest/meta-data/")
        }
        assertThrows(PortablePluginException.PrivateIpBlocked::class.java) {
            PortablePluginSecurity.validateSelfHostedUrl("https://169.254.169.254/latest/meta-data/")
        }
        // Untrusted third-party JS/HTML plugins still require strict HTTPS
        assertThrows(PortablePluginException.InsecureScheme::class.java) {
            PortablePluginSecurity.validateSandboxedUrl(
                "http://192.168.1.50/api",
                allowedHosts = listOf("192.168.1.50"),
            )
        }
    }

    @Test
    fun `OpdsHttpSource auto-descends navigation-only root feeds and supports LAN http plus PDF`() = runTest {
        val rootNavXml = """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Komga Root</title>
              <entry>
                <id>nav-all</id>
                <title>All Series</title>
                <link rel="subsection" href="/opds/v1.2/series"
                      type="application/atom+xml;profile=opds-catalog;kind=acquisition"/>
              </entry>
            </feed>
        """.trimIndent()
        val seriesFeedXml = """
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>All Series</title>
              <entry>
                <id>book-pdf</id>
                <title>Field Guide PDF</title>
                <link rel="http://opds-spec.org/acquisition" href="/download/guide.pdf" type="application/pdf"/>
              </entry>
            </feed>
        """.trimIndent()

        val requestedPaths = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                requestedPaths += path
                val body = when (path) {
                    "/opds/v1.2" -> rootNavXml
                    "/opds/v1.2/series" -> seriesFeedXml
                    else -> ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (body.isNotEmpty()) 200 else 404)
                    .message("OK")
                    .body(body.toResponseBody("application/atom+xml".toMediaType()))
                    .build()
            }
            .build()

        val bundle = PluginBundle.OpdsCatalog(
            manifest = SourcePluginManifest(
                pluginId = "opds.lan",
                name = "Komga LAN",
                lang = "en",
                version = "1.0",
                allowedHosts = listOf("192.168.1.50"),
            ),
            feedUrl = "http://192.168.1.50:25600/opds/v1.2",
            title = "Komga LAN",
        )
        val source = OpdsHttpSource(bundle = bundle, customClient = client)
        val popular = source.getPopularManga(1)
        assertEquals(listOf("Field Guide PDF"), popular.mangas.map { it.title })
        assertEquals(listOf("/opds/v1.2", "/opds/v1.2/series"), requestedPaths)

        val update = source.getMangaUpdate(popular.mangas.first(), emptyList(), true, true)
        val chapters = update.chapters()
        assertEquals(1, chapters.size)
        assertTrue(chapters.first().url.startsWith("opds-pdf::http://192.168.1.50:25600/download/guide.pdf"))
    }

    @Test
    fun `Disk ZipFile random access caches CBZ on disk and WebDavEntry recognizes PDF files`() = runTest {
        val tempDir = java.nio.file.Files.createTempDirectory("msync_cbz_test").toFile()
        try {
            val cbzBytes = buildSampleCbz(
                mapOf(
                    "01.jpg" to byteArrayOf(10, 20, 30),
                    "02.jpg" to byteArrayOf(40, 50, 60),
                ),
            )
            val tempCbz = java.io.File(tempDir, "sample.cbz").apply { writeBytes(cbzBytes) }
            val entries = OpenFormatParsers.listZipFileImageEntries(tempCbz)
            assertEquals(listOf("01.jpg", "02.jpg"), entries)
            assertEquals(listOf<Byte>(40, 50, 60), OpenFormatParsers.extractZipFileEntry(tempCbz, "02.jpg")?.toList())

            val davPropfind = """
                <?xml version="1.0" encoding="utf-8"?>
                <d:multistatus xmlns:d="DAV:">
                  <d:response>
                    <d:href>/dav/books/</d:href>
                    <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat>
                  </d:response>
                  <d:response>
                    <d:href>/dav/books/Volume%201.pdf</d:href>
                    <d:propstat><d:prop><d:resourcetype/><d:getcontentlength>4096</d:getcontentlength></d:prop></d:propstat>
                  </d:response>
                </d:multistatus>
            """.trimIndent()
            val davEntries = OpenFormatParsers.parseWebDavPropfind(davPropfind, "http://nas.local/dav/books/")
            assertEquals(1, davEntries.size)
            assertTrue(davEntries.first().isPdf)
            assertFalse(davEntries.first().isComicArchive)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `RssWebcomicHttpSource caches feeds for 60s and strips page chrome from HTML fallback`() = runTest {
        val rssXml = """
            <rss version="2.0">
              <channel>
                <title>Clean Strip</title>
                <link>https://strip.example.org/</link>
                <item>
                  <guid>ep-1</guid>
                  <title>Episode 1</title>
                  <link>https://strip.example.org/ep/1</link>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val episodeHtml = """
            <html><body>
              <header><img src="/assets/site-logo.png" width="200" height="60"/></header>
              <nav><img src="/icons/home.svg"/></nav>
              <main>
                <img src="/uploads/avatar-user.jpg" width="32" height="32"/>
                <img src="/comics/ep1-panel1.png" width="900" height="1200"/>
                <img src="/comics/ep1-panel2.webp" width="900" height="1200"/>
              </main>
              <footer><img src="/tracking/pixel.gif" width="1" height="1"/></footer>
            </body></html>
        """.trimIndent()

        var feedFetches = 0
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if (url.endsWith("/feed.xml")) {
                    feedFetches += 1
                    rssXml
                } else {
                    episodeHtml
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()

        val bundle = PluginBundle.RssWebcomic(
            manifest = SourcePluginManifest(
                pluginId = "rss.clean",
                name = "Clean Strip",
                lang = "en",
                version = "1.0",
                allowedHosts = listOf("strip.example.org"),
            ),
            feedUrl = "https://strip.example.org/feed.xml",
            title = "Clean Strip",
        )
        val source = RssWebcomicHttpSource(bundle = bundle, customClient = client)
        val popular = source.getPopularManga(1)
        val update = source.getMangaUpdate(popular.mangas.first(), emptyList(), true, true)
        val chapters = update.chapters()
        assertEquals(1, feedFetches)
        assertEquals(1, chapters.size)

        val pages = source.getPageList(chapters.first())
        assertEquals(
            listOf(
                "https://strip.example.org/comics/ep1-panel1.png",
                "https://strip.example.org/comics/ep1-panel2.webp",
            ),
            pages.map { it.imageUrl },
        )
    }

    @Test
    fun `JsSandboxPluginRunner rejects forbidden escape tokens and enforces execution timeout`() {
        val baseBundle = PluginBundle.JsSandbox(
            manifest = SourcePluginManifest(
                pluginId = "js.sec",
                name = "Sec Test",
                lang = "en",
                version = "1.0.0",
                allowedHosts = listOf("api.example.org"),
            ),
            baseUrl = "https://api.example.org",
            script = "function buildRequest(ctx) { return { url: ctx.baseUrl }; }",
        )

        for (badScript in listOf(
            "function buildRequest(ctx) { return ({}).constructor.constructor('return this')(); }",
            "function buildRequest(ctx) { const x = {}; x.__proto__.polluted = true; return { url: ctx.baseUrl }; }",
            "function buildRequest(ctx) { return eval('({ url: ctx.baseUrl })'); }",
            "function buildRequest(ctx) { return new Function('return {}')(); }",
        )) {
            assertThrows(PortablePluginException.InvalidManifest::class.java) {
                PortablePluginSecurity.validateBundle(baseBundle.copy(script = badScript))
            }
        }

        // Timeout guard aborts hung script cleanly
        val prevTimeout = JsSandboxPluginRunner.executionTimeoutMs
        try {
            JsSandboxPluginRunner.executionTimeoutMs = 100L
            JsSandboxPluginRunner.evaluator = JsSandboxPluginRunner.JsEvaluator {
                Thread.sleep(1_000L)
                "{}"
            }
            val ex = assertThrows(PortablePluginException.InvalidManifest::class.java) {
                PortablePluginParser.buildSearchRequest(baseBundle, "test", 1)
            }
            assertTrue(ex.message.orEmpty().contains("timed out", ignoreCase = true))
        } finally {
            JsSandboxPluginRunner.executionTimeoutMs = prevTimeout
        }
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
