package mihon.sync.remote

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.json.Json
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
import mihon.sync.di.SyncHttpClient
import mihon.sync.model.SyncBackendType
import okhttp3.OkHttpClient

/**
 * Minimal object/file storage abstraction for the zero-server per-device delta log protocol.
 * Every device writes exclusively under `devices/<own_device_id>/` and reads peers' `devices/<peer_id>/`.
 */
interface SyncRemoteStorage {
    suspend fun ensureDirectory(relativePath: String)

    /** Lists immediate child directory names under [relativePath] (e.g. device IDs under `devices`). */
    suspend fun listDirectories(relativePath: String): List<String>

    /** Returns raw file bytes, or `null` when the object does not exist (HTTP 404). */
    suspend fun getBytes(relativePath: String): ByteArray?

    suspend fun putBytes(relativePath: String, bytes: ByteArray, contentType: String)

    suspend fun delete(relativePath: String)

    suspend fun testConnection(): Result<Unit>
}

class SyncRemoteException(
    message: String,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

@Inject
@SingleIn(AppScope::class)
class SyncStorageFactory(
    private val preferences: SyncPreferences,
    private val credentialStore: SyncCredentialStore,
    @SyncHttpClient private val httpClient: OkHttpClient,
) {
    fun currentStorage(): SyncRemoteStorage? {
        val backend = preferences.backendType.get()
        val prefix = if (backend == SyncBackendType.GLC_DRIVE) {
            preferences.remotePrefix.get().trim().trim('/').ifEmpty {
                SyncPreferences.DEFAULT_PREFIX.trim().trim('/')
            }
        } else {
            preferences.remotePrefix.get().trim().trim('/')
        }
        return when (backend) {
            SyncBackendType.NONE -> null
            SyncBackendType.GLC_DRIVE -> {
                val token = credentialStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD).orEmpty()
                if (token.isEmpty()) return null
                val url = preferences.webdavUrl.get().trim()
                val username = preferences.webdavUsername.get().trim()
                val webdavFallback = if (url.isNotEmpty() && username.isNotEmpty()) {
                    WebDavStorage(
                        httpClient = httpClient,
                        baseUrl = url,
                        prefix = prefix,
                        username = username,
                        password = token,
                    )
                } else {
                    null
                }
                val appApiUrl = preferences.glcAppApiUrl.get().trim()
                    .ifEmpty { "${SyncPreferences.DEFAULT_GLC_PANEL_URL.trim().trimEnd('/')}/api/drive/app/v1" }
                GlDriveApiStorage(
                    httpClient = httpClient,
                    json = DEFAULT_JSON,
                    apiBaseUrl = appApiUrl,
                    bearerToken = token,
                    fallback = webdavFallback,
                )
            }
            SyncBackendType.CUSTOM_WEBDAV -> {
                val url = preferences.webdavUrl.get().trim()
                val username = preferences.webdavUsername.get().trim()
                val password = credentialStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD).orEmpty()
                if (url.isEmpty() || username.isEmpty() || password.isEmpty()) return null
                WebDavStorage(
                    httpClient = httpClient,
                    baseUrl = url,
                    prefix = prefix,
                    username = username,
                    password = password,
                )
            }
            SyncBackendType.CUSTOM_S3 -> {
                val endpoint = preferences.s3Endpoint.get().trim()
                val bucket = preferences.s3Bucket.get().trim()
                val region = preferences.s3Region.get().trim().ifEmpty { "auto" }
                val accessKey = preferences.s3AccessKeyId.get().trim()
                val secretKey = credentialStore.getSecret(SyncCredentialStore.KEY_S3_SECRET_KEY).orEmpty()
                if (endpoint.isEmpty() || bucket.isEmpty() || accessKey.isEmpty() || secretKey.isEmpty()) return null
                S3Storage(
                    httpClient = httpClient,
                    endpointUrl = endpoint,
                    bucket = bucket,
                    region = region,
                    prefix = prefix,
                    accessKeyId = accessKey,
                    secretAccessKey = secretKey,
                    pathStyle = preferences.s3PathStyle.get(),
                )
            }
        }
    }

    companion object {
        private val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
        }
    }
}
