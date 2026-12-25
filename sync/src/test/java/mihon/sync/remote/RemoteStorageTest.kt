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
    fun `SyncStorageFactory uses stored scoped_path prefix for GLC_DRIVE and skips 403 only on prefix ancestors`() =
        runTest {
            val paths = mutableListOf<String>()
            val httpClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val req = chain.request()
                        val path = req.url.encodedPath
                        paths += "${req.method} $path"
                        val code = when (path) {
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
                "MKCOL /apps/",
                "MKCOL /apps/mihon-sync-efd3f074/",
                "MKCOL /apps/mihon-sync-efd3f074/devices/",
                "MKCOL /apps/mihon-sync-efd3f074/devices/dev-1/",
            )

            val forbiddenInsideClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(403)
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
}
