package mihon.sync.auth

import android.content.Context
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
import mihon.sync.model.SyncBackendType
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class GlcOidcAuthClientTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private fun buildClient(
        handler: (url: String) -> Pair<Int, String>,
    ): Triple<GlcOidcAuthClient, SyncPreferences, SyncCredentialStore> {
        val context = mockk<Context> {
            every { packageName } returns "id.glcode.mihonsync"
        }
        val prefs = SyncPreferences(InMemoryPreferenceStore())
        val credStore = mockk<SyncCredentialStore>(relaxed = true)
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    val (code, body) = handler(request.url.toString())
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()
        return Triple(
            GlcOidcAuthClient(context, httpClient, json, prefs, credStore),
            prefs,
            credStore,
        )
    }

    @Test
    fun `pairDriveDevice stores per-device username for WebDAV and clean email for accountLabel`() = runTest {
        val (client, prefs, credStore) = buildClient { _ ->
            201 to """
                {
                  "token": "gld_secret_device_token_1234567890",
                  "username": "reader@glmail.id~0123456789ab",
                  "email": "reader@glmail.id",
                  "webdav_url": "https://drive.glcode.id/dav/",
                  "sub": "sub-123"
                }
            """.trimIndent()
        }

        val result = client.pairDriveDevice(
            accessToken = "oidc-access",
            refreshToken = "oidc-refresh",
            mailbox = null,
            appVersion = "0.21.3-sync.4",
        )

        val connected = result.shouldBeInstanceOf<GlcPairingResult.Connected>()
        connected.username shouldBe "reader@glmail.id"
        prefs.accountLabel.get() shouldBe "reader@glmail.id"
        prefs.webdavUsername.get() shouldBe "reader@glmail.id~0123456789ab"
        prefs.webdavUrl.get() shouldBe "https://drive.glcode.id/dav/"
        prefs.backendType.get() shouldBe SyncBackendType.GLC_DRIVE
        verify { credStore.putSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD, "gld_secret_device_token_1234567890") }
    }

    @Test
    fun `handleCallback surfaces server error_description from failed token exchange`() = runTest {
        val (client, prefs, _) = buildClient { _ ->
            400 to """{"error":"invalid_grant","error_description":"Authorization code expired"}"""
        }
        prefs.pendingOidcState.set("expected-state")
        prefs.pendingOidcVerifier.set("expected-verifier")

        val result = client.handleCallback(
            code = "auth-code",
            state = "expected-state",
            error = null,
            appVersion = "0.21.3-sync.4",
        )

        val err = result.shouldBeInstanceOf<GlcPairingResult.Error>()
        err.message shouldContain "HTTP 400"
        err.message shouldContain "Authorization code expired"
    }

    @Test
    fun `pairDriveDevice surfaces server reason on unexpected 403 or 5xx responses`() = runTest {
        val (client, _, _) = buildClient { _ ->
            503 to """{"error":"service_unavailable","message":"Drive backend maintenance"}"""
        }

        val result = client.pairDriveDevice(
            accessToken = "oidc-access",
            refreshToken = null,
            mailbox = null,
            appVersion = "0.21.3-sync.4",
        )

        val err = result.shouldBeInstanceOf<GlcPairingResult.Error>()
        err.message shouldContain "HTTP 503"
        err.message shouldContain "Drive backend maintenance"
    }

    @Test
    fun `beginAuthorization requests folder-scoped drive app scope`() {
        val (client, _, _) = buildClient { _ -> 200 to "{}" }
        val url = client.beginAuthorization().getOrThrow()
        url shouldContain "drive.app"
    }

    @Test
    fun `pairDriveDevice adopts server scoped_path as WebDAV remotePrefix`() = runTest {
        val (client, prefs, _) = buildClient { _ ->
            201 to """
                {
                  "token": "gld_secret_device_token_scoped_01234",
                  "username": "reader@glmail.id~abcdef012345",
                  "email": "reader@glmail.id",
                  "webdav_url": "https://drive.glcode.id/",
                  "scoped_path": "/apps/my-fork-12345678/",
                  "sub": "sub-scoped"
                }
            """.trimIndent()
        }

        val result = client.pairDriveDevice(
            accessToken = "oidc-access",
            refreshToken = null,
            mailbox = null,
            appVersion = "0.21.3-sync.53",
        )

        result.shouldBeInstanceOf<GlcPairingResult.Connected>()
        prefs.remotePrefix.get() shouldBe "apps/my-fork-12345678"
    }

    @Test
    fun `resolveRemotePrefix falls back to default when scoped_path is null or root`() {
        GlcOidcAuthClient.resolveRemotePrefix(null, "MihonSync") shouldBe "MihonSync"
        GlcOidcAuthClient.resolveRemotePrefix("  /  ", "MihonSync") shouldBe "MihonSync"
        GlcOidcAuthClient.resolveRemotePrefix("/MihonSync/", "Fallback") shouldBe "MihonSync"
    }
}
