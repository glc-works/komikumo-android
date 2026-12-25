package mihon.sync.auth

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
import mihon.sync.di.SyncHttpClient
import mihon.sync.model.SyncBackendType
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
data class GlcMailboxOption(
    val address: String,
    val tenant: String? = null,
    @SerialName("is_primary") val isPrimary: Boolean = false,
)

sealed interface GlcPairingResult {
    data class Connected(
        val username: String,
        val webdavUrl: String,
        val sub: String,
    ) : GlcPairingResult

    data class SelectMailbox(
        val accessToken: String,
        val refreshToken: String?,
        val mailboxes: List<GlcMailboxOption>,
    ) : GlcPairingResult

    data class Error(val message: String) : GlcPairingResult
}

/**
 * 1-click OIDC PKCE client for GLC Account (`account.glcode.id`) -> GLC Drive Bridge (`panel.glcode.id/api/drive/devices/oidc`).
 */
@Inject
@SingleIn(AppScope::class)
class GlcOidcAuthClient(
    context: Context,
    @SyncHttpClient private val httpClient: OkHttpClient,
    private val json: Json,
    private val preferences: SyncPreferences,
    private val credentialStore: SyncCredentialStore,
) {
    // Supports verified HTTPS App Links (GLC_OIDC_REDIRECT_URI) with reverse-DNS fallback for side-by-side/fork builds.
    private val redirectUri = SyncPreferences.DEFAULT_GLC_REDIRECT_URI.trim()
        .ifBlank { "${context.packageName}:/oauth/callback" }

    fun beginAuthorization(prompt: String? = null): Result<String> {
        val clientId = SyncPreferences.DEFAULT_GLC_CLIENT_ID.trim()
        if (clientId.isEmpty()) {
            return Result.failure(IllegalStateException("GLC OIDC Client ID is not configured"))
        }
        val issuer = SyncPreferences.DEFAULT_GLC_ISSUER.trim()
        val session = PkceHelper.generateSession()
        preferences.pendingOidcState.set(session.state)
        preferences.pendingOidcVerifier.set(session.codeVerifier)
        val url = PkceHelper.buildAuthorizeUrl(
            issuerUrl = issuer,
            clientId = clientId,
            redirectUri = redirectUri,
            session = session,
            prompt = prompt,
        )
        return Result.success(url)
    }

    suspend fun handleCallback(
        code: String?,
        state: String?,
        error: String?,
        appVersion: String,
    ): GlcPairingResult = withContext(Dispatchers.IO) {
        val expectedState = preferences.pendingOidcState.get()
        val verifier = preferences.pendingOidcVerifier.get()
        preferences.pendingOidcState.set("")
        preferences.pendingOidcVerifier.set("")

        if (!error.isNullOrBlank()) {
            return@withContext GlcPairingResult.Error("Authorization declined: $error")
        }
        if (code.isNullOrBlank() || state.isNullOrBlank() || expectedState.isEmpty() || state != expectedState ||
            verifier.isEmpty()
        ) {
            return@withContext GlcPairingResult.Error("Invalid or expired OIDC callback state")
        }

        val issuer = SyncPreferences.DEFAULT_GLC_ISSUER.trim().trimEnd('/')
        val clientId = SyncPreferences.DEFAULT_GLC_CLIENT_ID.trim()
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", clientId)
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", verifier)
            .build()

        val tokenRequest = Request.Builder()
            .url("$issuer/oauth/token")
            .header("Accept", "application/json")
            .post(form)
            .build()

        val tokenResponse = runCatching {
            httpClient.newCall(tokenRequest).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    val detail = extractServerError(body)
                    val suffix = if (detail != null) ": $detail" else ""
                    throw IllegalStateException("Token exchange failed (HTTP ${response.code})$suffix")
                }
                json.decodeFromString(OidcTokenResponse.serializer(), body)
            }
        }.getOrElse { e ->
            return@withContext GlcPairingResult.Error(e.message ?: "OIDC token exchange failed")
        }

        pairDriveDevice(
            accessToken = tokenResponse.accessToken,
            refreshToken = tokenResponse.refreshToken,
            mailbox = null,
            appVersion = appVersion,
        )
    }

    suspend fun pairDriveDevice(
        accessToken: String,
        refreshToken: String?,
        mailbox: String?,
        appVersion: String,
    ): GlcPairingResult = withContext(Dispatchers.IO) {
        val panelUrl = SyncPreferences.DEFAULT_GLC_PANEL_URL.trim().trimEnd('/')
        val payload = json.encodeToString(
            DrivePairRequest.serializer(),
            DrivePairRequest(
                name = preferences.deviceName.get().ifBlank { "Android Device" },
                platform = "android",
                clientVersion = appVersion.take(32),
                mailbox = mailbox,
            ),
        )
        val request = Request.Builder()
            .url("$panelUrl/api/drive/devices/oidc")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                when (response.code) {
                    201 -> {
                        val paired = json.decodeFromString(DrivePairSuccessResponse.serializer(), body)
                        val displayLabel = paired.email?.takeIf { it.isNotBlank() } ?: paired.username
                        val effectivePrefix = resolveRemotePrefix(paired.scopedPath)
                        val effectiveAppApiUrl = paired.appApiUrl
                            ?.trim()
                            ?.takeIf { it.isNotBlank() }
                            ?: "$panelUrl/api/drive/app/v1"
                        preferences.webdavUrl.set(paired.webdavUrl)
                        preferences.webdavUsername.set(paired.username)
                        preferences.remotePrefix.set(effectivePrefix)
                        preferences.glcAppApiUrl.set(effectiveAppApiUrl)
                        preferences.glcSub.set(paired.sub)
                        preferences.accountLabel.set(displayLabel)
                        preferences.backendType.set(SyncBackendType.GLC_DRIVE)
                        credentialStore.putSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD, paired.token)
                        if (accessToken.isNotBlank()) {
                            credentialStore.putSecret(SyncCredentialStore.KEY_OIDC_ACCESS_TOKEN, accessToken)
                        }
                        if (!refreshToken.isNullOrBlank()) {
                            credentialStore.putSecret(SyncCredentialStore.KEY_OIDC_REFRESH_TOKEN, refreshToken)
                        }
                        GlcPairingResult.Connected(
                            username = displayLabel,
                            webdavUrl = paired.webdavUrl,
                            sub = paired.sub,
                        )
                    }
                    409 -> {
                        val conflict = runCatching {
                            json.decodeFromString(DrivePairConflictResponse.serializer(), body)
                        }.getOrNull()
                        if (conflict?.error == "mailbox_required" && conflict.mailboxes.isNotEmpty()) {
                            GlcPairingResult.SelectMailbox(
                                accessToken = accessToken,
                                refreshToken = refreshToken,
                                mailboxes = conflict.mailboxes,
                            )
                        } else {
                            GlcPairingResult.Error(
                                conflict?.error?.ifBlank {
                                    null
                                } ?: "Too many connected Drive devices (409)",
                            )
                        }
                    }
                    403 -> {
                        val detail = extractServerError(body)
                        val msg = if (detail == null || detail == "no_drive_access" || detail == "denied") {
                            "This GLC account does not have an active Drive mailbox"
                        } else {
                            "Drive access denied ($detail)"
                        }
                        GlcPairingResult.Error(msg)
                    }
                    401 -> GlcPairingResult.Error("OIDC session expired or missing drive permission")
                    else -> {
                        val detail = extractServerError(body)
                        val suffix = if (detail != null) ": $detail" else ""
                        GlcPairingResult.Error("Drive pairing failed (HTTP ${response.code})$suffix")
                    }
                }
            }
        }.getOrElse { e ->
            GlcPairingResult.Error(e.message ?: "Could not reach GLC Panel")
        }
    }

    private val tokenRefreshMutex = kotlinx.coroutines.sync.Mutex()

    /**
     * Returns a short-lived GLC OIDC access token suitable for `msync-cloud` Bearer JWT auth.
     * Uses single-flight refresh token rotation when [forceRefresh] is true or no access token is cached.
     */
    suspend fun obtainFreshAccessToken(forceRefresh: Boolean = false): String? = withContext(Dispatchers.IO) {
        val initialCached = credentialStore.getSecret(SyncCredentialStore.KEY_OIDC_ACCESS_TOKEN)
            ?.takeIf { it.isNotBlank() }
        if (!forceRefresh && initialCached != null) {
            return@withContext initialCached
        }

        tokenRefreshMutex.withLock {
            val latestCached = credentialStore.getSecret(SyncCredentialStore.KEY_OIDC_ACCESS_TOKEN)
                ?.takeIf { it.isNotBlank() }
            // Another concurrent caller already rotated the token while we waited for the mutex.
            if (latestCached != null && (!forceRefresh || latestCached != initialCached)) {
                return@withLock latestCached
            }

            val refreshToken = credentialStore.getSecret(SyncCredentialStore.KEY_OIDC_REFRESH_TOKEN)
                ?.takeIf { it.isNotBlank() }
                ?: return@withLock null

            val issuer = SyncPreferences.DEFAULT_GLC_ISSUER.trim().trimEnd('/')
            val clientId = SyncPreferences.DEFAULT_GLC_CLIENT_ID.trim()
            if (issuer.isEmpty() || clientId.isEmpty()) return@withLock null

            val form = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("client_id", clientId)
                .add("refresh_token", refreshToken)
                .build()

            val request = Request.Builder()
                .url("$issuer/oauth/token")
                .header("Accept", "application/json")
                .post(form)
                .build()

            runCatching {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        if (response.code == 400 || response.code == 401) {
                            credentialStore.remove(SyncCredentialStore.KEY_OIDC_ACCESS_TOKEN)
                        }
                        return@runCatching null
                    }
                    val parsed = json.decodeFromString(OidcTokenResponse.serializer(), response.body.string())
                    if (parsed.accessToken.isNotBlank()) {
                        credentialStore.putSecret(SyncCredentialStore.KEY_OIDC_ACCESS_TOKEN, parsed.accessToken)
                    }
                    if (!parsed.refreshToken.isNullOrBlank()) {
                        credentialStore.putSecret(SyncCredentialStore.KEY_OIDC_REFRESH_TOKEN, parsed.refreshToken)
                    }
                    parsed.accessToken.takeIf { it.isNotBlank() }
                }
            }.getOrNull()
        }
    }

    suspend fun revokeDeviceToken(token: String) = withContext(Dispatchers.IO) {
        if (token.isBlank()) return@withContext
        val panelUrl = SyncPreferences.DEFAULT_GLC_PANEL_URL.trim().trimEnd('/')
        val request = Request.Builder()
            .url("$panelUrl/api/drive/devices/current")
            .header("Authorization", "Bearer $token")
            .delete()
            .build()
        runCatching { httpClient.newCall(request).execute().close() }
    }

    suspend fun revokeCurrentDevice() = withContext(Dispatchers.IO) {
        credentialStore.remove(SyncCredentialStore.KEY_OIDC_ACCESS_TOKEN)
        credentialStore.remove(SyncCredentialStore.KEY_OIDC_REFRESH_TOKEN)
        val token = credentialStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD) ?: return@withContext
        revokeDeviceToken(token)
    }

    private fun extractServerError(body: String): String? {
        val parsed = runCatching {
            json.decodeFromString(ServerErrorPayload.serializer(), body)
        }.getOrNull() ?: return null
        return listOfNotNull(parsed.errorDescription, parsed.reason, parsed.message, parsed.error)
            .firstOrNull { it.isNotBlank() }
    }

    @Serializable
    private data class ServerErrorPayload(
        val error: String? = null,
        @SerialName("error_description") val errorDescription: String? = null,
        val reason: String? = null,
        val message: String? = null,
    )

    @Serializable
    private data class OidcTokenResponse(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String? = null,
    )

    @Serializable
    private data class DrivePairRequest(
        val name: String,
        val platform: String,
        @SerialName("client_version") val clientVersion: String? = null,
        val mailbox: String? = null,
    )

    @Serializable
    private data class DrivePairSuccessResponse(
        val token: String,
        val username: String,
        val email: String? = null,
        @SerialName("webdav_url") val webdavUrl: String,
        @SerialName("app_api_url") val appApiUrl: String? = null,
        @SerialName("scoped_path") val scopedPath: String? = null,
        val sub: String,
    )

    @Serializable
    private data class DrivePairConflictResponse(
        val error: String = "",
        val mailboxes: List<GlcMailboxOption> = emptyList(),
    )

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal fun resolveRemotePrefix(
            scopedPath: String?,
            defaultPrefix: String = SyncPreferences.DEFAULT_PREFIX,
        ): String {
            return scopedPath
                ?.trim()
                ?.trim('/')
                ?.takeIf { it.isNotBlank() }
                ?: defaultPrefix
        }
    }
}
