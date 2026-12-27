package mihon.sync.remote

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import mihon.sync.auth.PkceHelper
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
import mihon.sync.model.SyncBackendType
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import java.time.Instant

class RemoteStorageTest {

    @Test
    fun `WebDavStorage parses direct child device directories from PROPFIND multistatus XML`() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/MihonSync/devices/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/MihonSync/devices/device-phone-1/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/MihonSync/devices/device-tablet-2/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/MihonSync/devices/readme.txt</D:href>
                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val dirs = WebDavStorage.parseDirectChildDirectories(xml, "/MihonSync/devices")
        dirs shouldContainExactly listOf("device-phone-1", "device-tablet-2")
    }

    @Test
    fun `S3Storage parses CommonPrefixes into direct child device IDs`() {
        val xml = """
            <ListBucketResult>
              <CommonPrefixes><Prefix>MihonSync/devices/dev-1/</Prefix></CommonPrefixes>
              <CommonPrefixes><Prefix>MihonSync/devices/dev-2/</Prefix></CommonPrefixes>
            </ListBucketResult>
        """.trimIndent()

        S3Storage.parseCommonPrefixes(xml, "MihonSync/devices/") shouldContainExactly listOf("dev-1", "dev-2")
    }

    @Test
    fun `S3SigV4Signer attaches deterministic AWS4-HMAC-SHA256 authorization headers`() {
        val req = Request.Builder()
            .url("https://r2.example.com/my-bucket/MihonSync/devices/dev-1/head.json")
            .get()
            .build()
        val signed = S3SigV4Signer.sign(
            request = req,
            payloadBytes = ByteArray(0),
            accessKeyId = "AKIAEXAMPLE",
            secretAccessKey = "secret-key-example",
            region = "auto",
            now = Instant.parse("2026-11-28T12:00:00Z"),
        )

        signed.header("x-amz-date") shouldBe "20261128T120000Z"
        signed.header("x-amz-content-sha256") shouldBe
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        signed.header("Authorization") shouldStartWith
            "AWS4-HMAC-SHA256 Credential=AKIAEXAMPLE/20261128/auto/s3/aws4_request"
    }

    @Test
    fun `PkceHelper computes RFC 7636 S256 challenge and authorize URL with drive scope`() {
        // RFC 7636 Appendix B test vector
        PkceHelper.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") shouldBe
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"

        val session = PkceHelper.generateSession()
        val url = PkceHelper.buildAuthorizeUrl(
            issuerUrl = "https://account.glcode.id",
            clientId = "mihon-client-id",
            redirectUri = "id.glcode.mihonsync:/oauth/callback",
            session = session,
        )
        url shouldStartWith "https://account.glcode.id/oauth/authorize?"
        url shouldContain "code_challenge_method=S256"
        url shouldContain "drive"

        val loginUrl = PkceHelper.buildAuthorizeUrl(
            issuerUrl = "https://account.glcode.id",
            clientId = "mihon-client-id",
            redirectUri = "id.glcode.mihonsync:/oauth/callback",
            session = session,
            prompt = PkceHelper.PROMPT_LOGIN,
        )
        loginUrl shouldContain "prompt=login"

        val signUpUrl = PkceHelper.buildAuthorizeUrl(
            issuerUrl = "https://account.glcode.id",
            clientId = "mihon-client-id",
            redirectUri = "id.glcode.mihonsync:/oauth/callback",
            session = session,
            prompt = PkceHelper.PROMPT_CREATE,
        )
        signUpUrl shouldContain "prompt=create"
    }

    @Test
    fun `SyncStorageFactory falls back to WebDAV scoped_path prefix when GL Drive REST API returns 404`() =
        runTest {
            val paths = mutableListOf<String>()
            val httpClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val req = chain.request()
                        val path = req.url.encodedPath
                        paths += "${req.method} $path"
                        val code = when (path) {
                            "/api/drive/app/v1/mkdir" -> 404
                            "/apps/" -> 403
                            "/apps/mihon-sync-efd3f074/" -> 403
                            else -> 201
                        }
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message("Mock")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    },
                )
                .build()

            val prefs = SyncPreferences(InMemoryPreferenceStore())
            prefs.backendType.set(SyncBackendType.GLC_DRIVE)
            prefs.webdavUrl.set("https://drive.glcode.id/")
            prefs.webdavUsername.set("reader@glmail.id~0123456789ab")
            prefs.remotePrefix.set("apps/mihon-sync-efd3f074")
            val credStore = mockk<SyncCredentialStore> {
                every { getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD) } returns "gld_secret"
            }

            val storage = SyncStorageFactory(prefs, credStore, httpClient).currentStorage()!!
            storage.ensureDirectory("devices/dev-1")

            paths shouldContainExactly listOf(
                "POST /api/drive/app/v1/mkdir",
                "MKCOL /apps/",
                "MKCOL /apps/mihon-sync-efd3f074/",
                "MKCOL /apps/mihon-sync-efd3f074/devices/",
                "MKCOL /apps/mihon-sync-efd3f074/devices/dev-1/",
            )

            val forbiddenInsideClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val code = if (chain.request().url.encodedPath == "/api/drive/app/v1/mkdir") 404 else 403
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message("Forbidden")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    },
                )
                .build()
            val strictStorage = SyncStorageFactory(prefs, credStore, forbiddenInsideClient).currentStorage()!!
            shouldThrow<SyncRemoteException> {
                strictStorage.ensureDirectory("devices/dev-1")
            }
        }

    @Test
    fun `WebDavStorage retries transient PROPFIND 503 and 429 before succeeding and does not retry 401`() =
        kotlinx.coroutines.test.runTest {
            var transientAttempts = 0
            val transientClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        transientAttempts++
                        val code = when (transientAttempts) {
                            1 -> 503
                            2 -> 429
                            else -> 207
                        }
                        val body = if (code == 207) {
                            """
                            <?xml version="1.0" encoding="utf-8"?>
                            <D:multistatus xmlns:D="DAV:">
                              <D:response>
                                <D:href>/dav/apps/mihon-sync/devices/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                              </D:response>
                              <D:response>
                                <D:href>/dav/apps/mihon-sync/devices/peer-alpha/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                              </D:response>
                            </D:multistatus>
                            """.trimIndent()
                        } else {
                            "temporarily unavailable"
                        }
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message("Mock")
                            .body(body.toResponseBody("application/xml".toMediaType()))
                            .build()
                    },
                )
                .build()

            val storage = WebDavStorage(
                httpClient = transientClient,
                baseUrl = "https://drive.glcode.id/dav",
                prefix = "apps/mihon-sync",
                username = "u",
                password = "p",
                retryDelaysMs = listOf(0L, 0L),
            )
            storage.listDirectories("devices") shouldContainExactly listOf("peer-alpha")
            transientAttempts shouldBe 3

            var authAttempts = 0
            val authFailClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        authAttempts++
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(401)
                            .message("Unauthorized")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    },
                )
                .build()
            val authStorage = WebDavStorage(
                httpClient = authFailClient,
                baseUrl = "https://drive.glcode.id/dav",
                prefix = "apps/mihon-sync",
                username = "u",
                password = "p",
                retryDelaysMs = listOf(0L, 0L),
            )
            shouldThrow<SyncRemoteException> {
                authStorage.listDirectories("devices")
            }.httpStatus shouldBe 401
            authAttempts shouldBe 1
        }

    @Test
    fun `WebDavStorage includes concise sanitized server detail on HTTP 403`() = kotlinx.coroutines.test.runTest {
        val bannedClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(403)
                        .message("Forbidden")
                        .body("<p>Your IP is banned</p>\n".toResponseBody("text/html".toMediaType()))
                        .build()
                },
            )
            .build()
        val storage = WebDavStorage(
            httpClient = bannedClient,
            baseUrl = "https://drive.glcode.id",
            prefix = "apps/mihon-sync",
            username = "u",
            password = "p",
            retryDelaysMs = listOf(0L),
        )
        val err = shouldThrow<SyncRemoteException> {
            storage.listDirectories("devices")
        }
        err.httpStatus shouldBe 403
        err.message shouldBe "WebDAV PROPFIND failed (403): Your IP is banned"
    }

    @Test
    fun `GlDriveApiStorage uses native REST API for CRUD and retries transient 503`() = runTest {
        var listCalls = 0
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    req.header("Authorization") shouldBe "Bearer gld_test_token"
                    val ep = req.url.encodedPath
                    val q = req.url.queryParameter("path")
                    requests += "${req.method} $ep${if (q != null) "?path=$q" else ""}"
                    val (code, body, mime) = when {
                        req.method == "GET" && ep == "/api/drive/app/v1/list" -> {
                            listCalls++
                            if (listCalls == 1) {
                                Triple(503, """{"error":"busy"}""", "application/json")
                            } else {
                                Triple(
                                    200,
                                    """{"exists":true,"path":"devices","directories":["peer-1","peer-2"],"files":[]}""",
                                    "application/json",
                                )
                            }
                        }
                        req.method == "POST" && ep == "/api/drive/app/v1/mkdir" ->
                            Triple(200, """{"ok":true,"path":"devices/dev-a"}""", "application/json")
                        req.method == "PUT" && ep == "/api/drive/app/v1/file" ->
                            Triple(
                                200,
                                """{"ok":true,"path":"devices/dev-a/head.json","size":12}""",
                                "application/json",
                            )
                        req.method == "GET" && ep == "/api/drive/app/v1/file" && q == "devices/dev-a/head.json" ->
                            Triple(200, """{"ok":true}""", "application/json")
                        req.method == "GET" && ep == "/api/drive/app/v1/file" ->
                            Triple(404, """{"error":"not_found"}""", "application/json")
                        req.method == "DELETE" && ep == "/api/drive/app/v1/file" ->
                            Triple(200, """{"ok":true,"deleted":true}""", "application/json")
                        else -> Triple(500, "unexpected", "text/plain")
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody(mime.toMediaType()))
                        .build()
                },
            )
            .build()

        val storage = GlDriveApiStorage(
            httpClient = client,
            json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
            apiBaseUrl = "https://panel.glcode.id/api/drive/app/v1",
            bearerToken = "gld_test_token",
            retryDelaysMs = listOf(0L),
        )
        storage.listDirectories("devices") shouldContainExactly listOf("peer-1", "peer-2")
        storage.ensureDirectory("devices/dev-a")
        storage.putBytes("devices/dev-a/head.json", """{"ok":true}""".toByteArray(), "application/json")
        storage.getBytes("devices/dev-a/head.json")?.decodeToString() shouldBe """{"ok":true}"""
        storage.getBytes("devices/dev-a/missing.json") shouldBe null
        storage.delete("devices/dev-a/head.json")
        listCalls shouldBe 2
    }

    @Test
    fun `GlDriveApiStorage retries HTTP 520 and succeeds on retry`() = runTest {
        var attempts = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    attempts++
                    val (code, body) = if (attempts == 1) {
                        520 to "error code: 520"
                    } else {
                        200 to """{"deviceId":"web-49521b1ed003"}"""
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()
        val storage = GlDriveApiStorage(
            httpClient = client,
            json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
            apiBaseUrl = "https://panel.glcode.id/api/drive/app/v1",
            bearerToken = "gld_test_token",
            retryDelaysMs = listOf(0L, 0L),
        )

        storage.getBytes("devices/web-49521b1ed003/head.json")?.decodeToString() shouldBe
            """{"deviceId":"web-49521b1ed003"}"""
        attempts shouldBe 2
    }

    @Test
    fun `GlDriveApiStorage retries Cloudflare 521 through 524 and does not retry 401 or 403`() = runTest {
        for (code in listOf(521, 522, 523, 524)) {
            var attempts = 0
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        attempts++
                        val status = if (attempts == 1) code else 200
                        val body = if (status == 200) """{"ok":true}""" else "cloudflare $code"
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(status)
                            .message("Mock")
                            .body(body.toResponseBody("text/plain".toMediaType()))
                            .build()
                    },
                )
                .build()
            val storage = GlDriveApiStorage(
                httpClient = client,
                json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
                apiBaseUrl = "https://panel.glcode.id/api/drive/app/v1",
                bearerToken = "gld_test_token",
                retryDelaysMs = listOf(0L),
            )
            storage.getBytes("devices/peer/head.json")?.decodeToString() shouldBe """{"ok":true}"""
            attempts shouldBe 2
        }

        for (authCode in listOf(401, 403)) {
            var attempts = 0
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        attempts++
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(authCode)
                            .message("Mock")
                            .body("""{"error":"unauthorized"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    },
                )
                .build()
            val storage = GlDriveApiStorage(
                httpClient = client,
                json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
                apiBaseUrl = "https://panel.glcode.id/api/drive/app/v1",
                bearerToken = "gld_test_token",
                retryDelaysMs = listOf(0L, 0L),
            )
            val err = shouldThrow<SyncRemoteException> {
                storage.getBytes("devices/peer/head.json")
            }
            err.httpStatus shouldBe authCode
            attempts shouldBe 1
        }
    }

    @Test
    fun `GlDriveApiStorage throws after exhausted HTTP 520 retries`() = runTest {
        var attempts = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    attempts++
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(520)
                        .message("Mock")
                        .body("error code: 520".toResponseBody("text/plain".toMediaType()))
                        .build()
                },
            )
            .build()
        val storage = GlDriveApiStorage(
            httpClient = client,
            json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
            apiBaseUrl = "https://panel.glcode.id/api/drive/app/v1",
            bearerToken = "gld_test_token",
            retryDelaysMs = listOf(0L, 0L),
        )

        val err = shouldThrow<SyncRemoteException> {
            storage.getBytes("devices/web-49521b1ed003/head.json")
        }
        err.httpStatus shouldBe 520
        err.message shouldStartWith "GL Drive GET failed (520) for devices/web-49521b1ed003/head.json"
        attempts shouldBe 3
    }

    @Test
    fun `S3Storage paginates ListObjectsV2 via NextContinuationToken and retries transient 503`() = runTest {
        var attempts = 0
        val seenTokens = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    attempts++
                    val token = chain.request().url.queryParameter("continuation-token")
                    seenTokens += token
                    if (attempts == 1) {
                        return@Interceptor Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(503)
                            .message("Slow Down")
                            .body("retry".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                    val xml = if (token == null) {
                        """
                        <ListBucketResult>
                          <IsTruncated>true</IsTruncated>
                          <NextContinuationToken>tok&amp;page2</NextContinuationToken>
                          <CommonPrefixes><Prefix>MihonSync/devices/dev-1/</Prefix></CommonPrefixes>
                        </ListBucketResult>
                        """.trimIndent()
                    } else {
                        """
                        <ListBucketResult>
                          <IsTruncated>false</IsTruncated>
                          <CommonPrefixes><Prefix>MihonSync/devices/dev-2/</Prefix></CommonPrefixes>
                        </ListBucketResult>
                        """.trimIndent()
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(xml.toResponseBody("application/xml".toMediaType()))
                        .build()
                },
            )
            .build()

        val storage = S3Storage(
            httpClient = client,
            endpointUrl = "https://r2.example.com",
            bucket = "sync-bucket",
            region = "auto",
            prefix = "MihonSync",
            accessKeyId = "AKIA",
            secretAccessKey = "SECRET",
            retryDelaysMs = listOf(0L, 0L),
        )

        storage.listDirectories("devices") shouldContainExactly listOf("dev-1", "dev-2")
        attempts shouldBe 3
        seenTokens shouldContainExactly listOf(null, null, "tok&page2")
    }

    @Test
    fun `SyncStorageFactory caches storage instance across calls and invalidates on credential or prefix change`() {
        val prefs = SyncPreferences(InMemoryPreferenceStore())
        prefs.backendType.set(SyncBackendType.GLC_DRIVE)
        prefs.webdavUrl.set("https://drive.glcode.id/")
        prefs.webdavUsername.set("reader@glmail.id~0123")
        prefs.remotePrefix.set("apps/komikumo")

        var activeSecret = "token-v1"
        val credStore = mockk<SyncCredentialStore> {
            every { getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD) } answers { activeSecret }
        }
        val factory = SyncStorageFactory(prefs, credStore, OkHttpClient())

        val first = factory.currentStorage()!!
        val second = factory.currentStorage()!!
        (first === second) shouldBe true

        activeSecret = "token-v2"
        val afterTokenRotation = factory.currentStorage()!!
        (afterTokenRotation === first) shouldBe false

        prefs.remotePrefix.set("apps/komikumo-v2")
        val afterPrefixChange = factory.currentStorage()!!
        (afterPrefixChange === afterTokenRotation) shouldBe false

        prefs.backendType.set(SyncBackendType.NONE)
        factory.currentStorage() shouldBe null
    }

    @Test
    fun `GlDriveApiStorage caches head json via If-None-Match 304 and uses batch-delete with 404 fallback`() = runTest {
        val seenIfNoneMatch = mutableListOf<String?>()
        val batchBodies = mutableListOf<String>()
        val singleDeletes = mutableListOf<String>()
        var batchReturns404 = false

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    val ep = req.url.encodedPath
                    val q = req.url.queryParameter("path")
                    when {
                        req.method == "GET" && ep == "/api/drive/app/v1/file" && q == "devices/peer/head.json" -> {
                            val inm = req.header("If-None-Match")
                            seenIfNoneMatch += inm
                            if (inm == "\"etag-v1\"") {
                                Response.Builder()
                                    .request(req)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(304)
                                    .message("Not Modified")
                                    .header("ETag", "\"etag-v1\"")
                                    .body("".toResponseBody("application/json".toMediaType()))
                                    .build()
                            } else {
                                Response.Builder()
                                    .request(req)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(200)
                                    .message("OK")
                                    .header("ETag", "\"etag-v1\"")
                                    .body("""{"headSeq":5}""".toResponseBody("application/json".toMediaType()))
                                    .build()
                            }
                        }
                        req.method == "POST" && ep == "/api/drive/app/v1/batch-delete" -> {
                            val buf = okio.Buffer()
                            req.body?.writeTo(buf)
                            batchBodies += buf.readUtf8()
                            val code = if (batchReturns404) 404 else 200
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(code)
                                .message("Mock")
                                .body(
                                    """{"ok":true,"deleted":[],"missing":[],"errors":[]}""".toResponseBody(
                                        "application/json".toMediaType(),
                                    ),
                                )
                                .build()
                        }
                        req.method == "DELETE" && ep == "/api/drive/app/v1/file" -> {
                            singleDeletes += q.orEmpty()
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("""{"ok":true,"deleted":true}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                        else -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                },
            )
            .build()

        val storage = GlDriveApiStorage(
            httpClient = client,
            json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
            apiBaseUrl = "https://panel.glcode.id/api/drive/app/v1",
            bearerToken = "gld_test_token",
            retryDelaysMs = listOf(0L),
        )

        // First GET populates ETag cache; second GET sends If-None-Match and receives 304 returning cached bytes.
        storage.getBytes("devices/peer/head.json")?.decodeToString() shouldBe """{"headSeq":5}"""
        storage.getBytes("devices/peer/head.json")?.decodeToString() shouldBe """{"headSeq":5}"""
        seenIfNoneMatch shouldContainExactly listOf(null, "\"etag-v1\"")

        // PUT invalidates cache so next GET does not send stale If-None-Match.
        storage.putBytes("devices/peer/head.json", """{"headSeq":6}""".toByteArray(), "application/json")
        storage.getBytes("devices/peer/head.json")?.decodeToString() shouldBe """{"headSeq":5}"""
        seenIfNoneMatch.last() shouldBe null

        // Native batch-delete deduplicates paths and posts once.
        storage.deleteBatch(
            listOf(
                "devices/dev-a/ops/1.jsonl.gz",
                "devices/dev-a/ops/1.jsonl.gz",
                "devices/dev-a/ops/2.jsonl.gz",
            ),
        )
        batchBodies.size shouldBe 1
        singleDeletes.size shouldBe 0

        // Older panel returning 404 on /batch-delete falls back cleanly to individual DELETEs.
        batchReturns404 = true
        storage.deleteBatch(listOf("devices/dev-a/ops/3.jsonl.gz", "devices/dev-a/ops/4.jsonl.gz"))
        singleDeletes shouldContainExactly listOf("devices/dev-a/ops/3.jsonl.gz", "devices/dev-a/ops/4.jsonl.gz")
    }

    @Test
    fun `GlDriveApiStorage getBytes falls back to WebDAV when REST file endpoint returns 405`() = runTest {
        val seenRequests = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    seenRequests += "${req.method} ${req.url.encodedPath}"
                    val (code, body) = when (req.url.encodedPath) {
                        "/api/drive/app/v1/file" -> 405 to """{"error":"method_not_allowed"}"""
                        else -> 200 to """{"headSeq":9}"""
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val fallback = WebDavStorage(
            httpClient = client,
            baseUrl = "https://drive.glcode.id/dav",
            prefix = "apps/mihon-sync",
            username = "u",
            password = "p",
            retryDelaysMs = listOf(0L),
        )
        val storage = GlDriveApiStorage(
            httpClient = client,
            json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true },
            apiBaseUrl = "https://panel.glcode.id/api/drive/app/v1",
            bearerToken = "gld_test_token",
            fallback = fallback,
            retryDelaysMs = listOf(0L),
        )

        storage.getBytes("devices/peer/head.json")?.decodeToString() shouldBe """{"headSeq":9}"""
        seenRequests shouldContainExactly listOf(
            "GET /api/drive/app/v1/file",
            "GET /dav/apps/mihon-sync/devices/peer/head.json",
        )
    }
}
