package mihon.sync.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native GL Drive App-Folder REST API backend (`/api/drive/app/v1`).
 * Talks directly to Panel's DriveNodeService using the device Bearer token (`gld_...`),
 * bypassing SFTPGo WebDAV XML/MKCOL/Defender quirks while optionally falling back to
 * [fallback] WebDAV when talking to an older panel deployment without `/api/drive/app/v1`.
 */
class GlDriveApiStorage(
    private val httpClient: OkHttpClient,
    private val json: Json,
    apiBaseUrl: String,
    bearerToken: String,
    private val fallback: SyncRemoteStorage? = null,
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
) : SyncRemoteStorage {

    private val normalizedApiBase = apiBaseUrl.trimEnd('/')
    private val authHeader = "Bearer $bearerToken"
    private val ensuredDirs = ConcurrentHashMap.newKeySet<String>()
    private val useFallback = AtomicBoolean(false)

    private suspend fun <T> executeWithRetry(
        requestFactory: () -> Request,
        onResponse: (Response) -> T,
    ): T {
        val maxAttempts = retryDelaysMs.size + 1
        var attempt = 0
        while (true) {
            attempt++
            try {
                val request = requestFactory()
                httpClient.newCall(request).execute().use { response ->
                    if (attempt < maxAttempts && response.code in TRANSIENT_HTTP_CODES) {
                        val delayMs = computeRetryDelayMs(response.header("Retry-After"), attempt - 1)
                        response.close()
                        delay(delayMs)
                    } else {
                        return onResponse(response)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt >= maxAttempts || !WebDavStorage.isTransientIoError(e)) {
                    throw e
                }
                delay(retryDelaysMs.getOrElse(attempt - 1) { retryDelaysMs.lastOrNull() ?: 500L })
            }
        }
    }

    private fun computeRetryDelayMs(retryAfterHeader: String?, retryIndex: Int): Long {
        val headerSeconds = retryAfterHeader?.trim()?.toLongOrNull()
        if (headerSeconds != null && headerSeconds > 0L) {
            return (headerSeconds * 1_000L).coerceAtMost(MAX_RETRY_AFTER_MS)
        }
        return retryDelaysMs.getOrElse(retryIndex) { retryDelaysMs.lastOrNull() ?: 500L }
    }

    override suspend fun ensureDirectory(relativePath: String) = withContext(Dispatchers.IO) {
        if (useFallback.get() && fallback != null) {
            fallback.ensureDirectory(relativePath)
            return@withContext
        }
        val clean = normalizePath(relativePath)
        if (clean.isEmpty() || !ensuredDirs.add(clean)) return@withContext
        val payload = json.encodeToString(GlDriveMkdirRequest.serializer(), GlDriveMkdirRequest(clean))
        val shouldFallback = executeWithRetry(
            requestFactory = {
                Request.Builder()
                    .url("$normalizedApiBase/mkdir")
                    .header("Authorization", authHeader)
                    .header("Accept", "application/json")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            },
        ) { response ->
            if ((response.code == 404 || response.code == 405) && fallback != null) {
                ensuredDirs.remove(clean)
                true
            } else if (!response.isSuccessful) {
                ensuredDirs.remove(clean)
                val detail = formatErrorSuffix(response)
                throw SyncRemoteException("GL Drive mkdir failed (${response.code}) for $clean$detail", response.code)
            } else {
                false
            }
        }
        if (shouldFallback && fallback != null) {
            useFallback.set(true)
            fallback.ensureDirectory(relativePath)
        }
    }

    override suspend fun listDirectories(relativePath: String): List<String> = withContext(Dispatchers.IO) {
        if (useFallback.get() && fallback != null) {
            return@withContext fallback.listDirectories(relativePath)
        }
        val clean = normalizePath(relativePath)
        val url = buildEndpointUrl("list", clean)
        var triggerFallback = false
        val dirs = executeWithRetry(
            requestFactory = {
                Request.Builder()
                    .url(url)
                    .header("Authorization", authHeader)
                    .header("Accept", "application/json")
                    .get()
                    .build()
            },
        ) { response ->
            if ((response.code == 404 || response.code == 405) && fallback != null) {
                triggerFallback = true
                emptyList()
            } else if (!response.isSuccessful) {
                val detail = formatErrorSuffix(response)
                throw SyncRemoteException("GL Drive list failed (${response.code})$detail", response.code)
            } else {
                val body = response.body.string()
                val parsed = json.decodeFromString(GlDriveListResponse.serializer(), body)
                if (!parsed.exists) emptyList() else parsed.directories
            }
        }
        if (triggerFallback && fallback != null) {
            useFallback.set(true)
            return@withContext fallback.listDirectories(relativePath)
        }
        dirs
    }

    override suspend fun getBytes(relativePath: String): ByteArray? = withContext(Dispatchers.IO) {
        if (useFallback.get() && fallback != null) {
            return@withContext fallback.getBytes(relativePath)
        }
        val clean = normalizePath(relativePath)
        val url = buildEndpointUrl("file", clean)
        executeWithRetry(
            requestFactory = {
                Request.Builder()
                    .url(url)
                    .header("Authorization", authHeader)
                    .get()
                    .build()
            },
        ) { response ->
            if (response.code == 404) return@executeWithRetry null
            if (!response.isSuccessful) {
                val detail = formatErrorSuffix(response)
                throw SyncRemoteException("GL Drive GET failed (${response.code}) for $clean$detail", response.code)
            }
            response.body.bytes()
        }
    }

    override suspend fun putBytes(relativePath: String, bytes: ByteArray, contentType: String) =
        withContext(Dispatchers.IO) {
            if (useFallback.get() && fallback != null) {
                fallback.putBytes(relativePath, bytes, contentType)
                return@withContext
            }
            val clean = normalizePath(relativePath)
            val url = buildEndpointUrl("file", clean)
            val mediaType = contentType.toMediaType()
            val shouldFallback = executeWithRetry(
                requestFactory = {
                    Request.Builder()
                        .url(url)
                        .header("Authorization", authHeader)
                        .header("Accept", "application/json")
                        .put(bytes.toRequestBody(mediaType))
                        .build()
                },
            ) { response ->
                if ((response.code == 404 || response.code == 405) && fallback != null) {
                    true
                } else if (!response.isSuccessful) {
                    val detail = formatErrorSuffix(response)
                    throw SyncRemoteException("GL Drive PUT failed (${response.code}) for $clean$detail", response.code)
                } else {
                    false
                }
            }
            if (shouldFallback && fallback != null) {
                useFallback.set(true)
                fallback.putBytes(relativePath, bytes, contentType)
            }
        }

    override suspend fun delete(relativePath: String) = withContext(Dispatchers.IO) {
        if (useFallback.get() && fallback != null) {
            fallback.delete(relativePath)
            return@withContext
        }
        val clean = normalizePath(relativePath)
        val url = buildEndpointUrl("file", clean)
        val shouldFallback = executeWithRetry(
            requestFactory = {
                Request.Builder()
                    .url(url)
                    .header("Authorization", authHeader)
                    .header("Accept", "application/json")
                    .delete()
                    .build()
            },
        ) { response ->
            if (response.code == 405 && fallback != null) {
                true
            } else if (response.code !in setOf(200, 204, 404)) {
                val detail = formatErrorSuffix(response)
                throw SyncRemoteException("GL Drive DELETE failed (${response.code}) for $clean$detail", response.code)
            } else {
                false
            }
        }
        if (shouldFallback && fallback != null) {
            useFallback.set(true)
            fallback.delete(relativePath)
        }
    }

    override suspend fun testConnection(): Result<Unit> = runCatching {
        ensureDirectory("devices")
    }

    private fun buildEndpointUrl(endpoint: String, cleanPath: String): String {
        val builder = "$normalizedApiBase/$endpoint".toHttpUrl().newBuilder()
        if (cleanPath.isNotEmpty()) {
            builder.addQueryParameter("path", cleanPath)
        }
        return builder.build().toString()
    }

    private fun normalizePath(relativePath: String): String =
        relativePath.trim().trim('/').replace('\\', '/')

    private fun formatErrorSuffix(response: Response): String {
        val raw = runCatching { response.peekBody(512L).string() }.getOrNull() ?: return ""
        val parsed = runCatching {
            json.decodeFromString(GlDriveErrorPayload.serializer(), raw)
        }.getOrNull()
        val detail = listOfNotNull(parsed?.message, parsed?.error)
            .firstOrNull { it.isNotBlank() }
            ?: raw.replace(HTML_TAG_REGEX, " ").replace(WHITESPACE_REGEX, " ").trim()
        if (detail.isEmpty()) return ""
        return ": ${detail.take(120)}"
    }

    @Serializable
    private data class GlDriveMkdirRequest(
        val path: String,
    )

    @Serializable
    private data class GlDriveListResponse(
        val exists: Boolean = true,
        val path: String = "",
        val directories: List<String> = emptyList(),
    )

    @Serializable
    private data class GlDriveErrorPayload(
        val error: String? = null,
        val message: String? = null,
    )

    companion object {
        private val DEFAULT_RETRY_DELAYS_MS = listOf(400L, 1_200L)
        private const val MAX_RETRY_AFTER_MS = 5_000L
        private val TRANSIENT_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524)
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
