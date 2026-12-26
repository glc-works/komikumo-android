package mihon.sync.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure OkHttp WebDAV backend compatible with GLC Drive (SFTPGo), Nextcloud, Koofr, Box, and rclone.
 */
class WebDavStorage(
    private val httpClient: OkHttpClient,
    baseUrl: String,
    prefix: String,
    username: String,
    password: String,
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
) : SyncRemoteStorage {

    private val normalizedBaseUrl = baseUrl.trimEnd('/')
    private val normalizedPrefix = prefix.trim('/')
    private val authHeader = Credentials.basic(username, password, Charsets.UTF_8)
    private val ensuredDirs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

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
                if (attempt >= maxAttempts || !isTransientIoError(e)) {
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
        val prefixCount = normalizedPrefix.split('/').count { it.isNotBlank() }
        val segments = fullSegments(relativePath)
        if (segments.isEmpty()) return@withContext
        val accumulated = mutableListOf<String>()
        for ((index, segment) in segments.withIndex()) {
            accumulated += segment
            val key = accumulated.joinToString("/")
            if (!ensuredDirs.add(key)) continue
            val url = buildUrl(accumulated, trailingSlash = true)
            executeWithRetry(
                requestFactory = {
                    Request.Builder()
                        .url(url)
                        .header("Authorization", authHeader)
                        .method("MKCOL", ByteArray(0).toRequestBody(null))
                        .build()
                },
            ) { response ->
                // Scoped drive.app tokens deny '/' and parent ancestors; 403 on prefix segments is expected.
                val allowed = if (index < prefixCount) {
                    setOf(200, 201, 204, 301, 302, 403, 405)
                } else {
                    setOf(200, 201, 204, 301, 302, 405)
                }
                if (response.code !in allowed) {
                    val detail = formatErrorSuffix(response)
                    ensuredDirs.remove(key)
                    throw SyncRemoteException(
                        "WebDAV MKCOL failed (${response.code}) for $key$detail",
                        response.code,
                    )
                }
            }
        }
    }

    override suspend fun listDirectories(relativePath: String): List<String> = withContext(Dispatchers.IO) {
        val segments = fullSegments(relativePath)
        val url = buildUrl(segments, trailingSlash = true)
        executeWithRetry(
            requestFactory = {
                Request.Builder()
                    .url(url)
                    .header("Authorization", authHeader)
                    .header("Depth", "1")
                    .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                    .build()
            },
        ) { response ->
            if (response.code == 404 || response.code == 410) return@executeWithRetry emptyList()
            if (response.code != 207 && response.code != 200) {
                val detail = formatErrorSuffix(response)
                throw SyncRemoteException("WebDAV PROPFIND failed (${response.code})$detail", response.code)
            }
            val xml = response.body.string()
            val basePath = URI(url).rawPath.trimEnd('/')
            parseDirectChildDirectories(xml, basePath)
        }
    }

    override suspend fun getBytes(relativePath: String): ByteArray? = withContext(Dispatchers.IO) {
        val url = buildUrl(fullSegments(relativePath), trailingSlash = false)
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
                throw SyncRemoteException(
                    "WebDAV GET failed (${response.code}) for $relativePath$detail",
                    response.code,
                )
            }
            response.body.bytes()
        }
    }

    override suspend fun putBytes(relativePath: String, bytes: ByteArray, contentType: String) =
        withContext(Dispatchers.IO) {
            val segments = fullSegments(relativePath)
            val url = buildUrl(segments, trailingSlash = false)
            val mediaType = contentType.toMediaType()
            val (code, detail) = executeWithRetry(
                requestFactory = {
                    Request.Builder()
                        .url(url)
                        .header("Authorization", authHeader)
                        .put(bytes.toRequestBody(mediaType))
                        .build()
                },
            ) { response ->
                response.code to if (response.code in setOf(200, 201, 204)) "" else formatErrorSuffix(response)
            }
            if (code in setOf(200, 201, 204)) return@withContext

            if (code == 404 || code == 409) {
                val parentRel = relativePath.trim('/').substringBeforeLast('/', "")
                if (parentRel.isNotEmpty()) {
                    ensureDirectory(parentRel)
                    val (retryCode, retryDetail) = executeWithRetry(
                        requestFactory = {
                            Request.Builder()
                                .url(url)
                                .header("Authorization", authHeader)
                                .put(bytes.toRequestBody(mediaType))
                                .build()
                        },
                    ) { response ->
                        response.code to if (response.code in setOf(200, 201, 204)) "" else formatErrorSuffix(response)
                    }
                    if (retryCode in setOf(200, 201, 204)) return@withContext
                    throw SyncRemoteException(
                        "WebDAV PUT failed ($retryCode) for $relativePath$retryDetail",
                        retryCode,
                    )
                }
            }
            throw SyncRemoteException("WebDAV PUT failed ($code) for $relativePath$detail", code)
        }

    override suspend fun delete(relativePath: String) = withContext(Dispatchers.IO) {
        val url = buildUrl(fullSegments(relativePath), trailingSlash = false)
        executeWithRetry(
            requestFactory = {
                Request.Builder()
                    .url(url)
                    .header("Authorization", authHeader)
                    .delete()
                    .build()
            },
        ) { response ->
            if (response.code !in setOf(200, 204, 404)) {
                val detail = formatErrorSuffix(response)
                throw SyncRemoteException(
                    "WebDAV DELETE failed (${response.code}) for $relativePath$detail",
                    response.code,
                )
            }
        }
    }

    private fun formatErrorSuffix(response: Response): String {
        val detail = extractErrorDetail(response) ?: return ""
        return ": $detail"
    }

    private fun extractErrorDetail(response: Response): String? {
        val raw = runCatching { response.peekBody(512L).string() }.getOrNull() ?: return null
        val cleaned = raw
            .replace(HTML_TAG_REGEX, " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return null
        return cleaned.take(120)
    }

    override suspend fun testConnection(): Result<Unit> = runCatching {
        ensureDirectory("devices")
    }

    private fun fullSegments(relativePath: String): List<String> {
        val prefixParts = normalizedPrefix.split('/').filter { it.isNotEmpty() }
        val relParts = relativePath.trim('/').split('/').filter { it.isNotEmpty() }
        return prefixParts + relParts
    }

    private fun buildUrl(segments: List<String>, trailingSlash: Boolean): String {
        if (segments.isEmpty()) return "$normalizedBaseUrl/"
        val encoded = segments.joinToString("/") { segment ->
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        return "$normalizedBaseUrl/$encoded" + if (trailingSlash) "/" else ""
    }

    companion object {
        private val DEFAULT_RETRY_DELAYS_MS = listOf(400L, 1_200L)
        private const val MAX_RETRY_AFTER_MS = 5_000L
        private val TRANSIENT_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524)
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private const val PROPFIND_BODY =
            """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""

        internal fun isTransientIoError(error: Throwable): Boolean =
            error is EOFException ||
                error is SocketTimeoutException ||
                error is InterruptedIOException ||
                error is ProtocolException ||
                error is SocketException ||
                error::class.simpleName.orEmpty().contains("StreamReset", ignoreCase = true)

        private val RESPONSE_REGEX = Regex(
            "<(?:[A-Za-z0-9_-]+:)?response\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?response>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        private val HREF_REGEX = Regex(
            "<(?:[A-Za-z0-9_-]+:)?href\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?href>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        private val COLLECTION_REGEX = Regex(
            "<(?:[A-Za-z0-9_-]+:)?collection\\b",
            RegexOption.IGNORE_CASE,
        )
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal fun parseDirectChildDirectories(xml: String, baseRawPath: String): List<String> {
            val normalizedBase = decodePath(baseRawPath).trimEnd('/')
            val results = linkedSetOf<String>()
            for (match in RESPONSE_REGEX.findAll(xml)) {
                val block = match.groupValues[1]
                if (!COLLECTION_REGEX.containsMatchIn(block)) continue
                val rawHref = HREF_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: continue
                val hrefPath = runCatching {
                    if (rawHref.contains("://")) URI(rawHref).rawPath else rawHref
                }.getOrDefault(rawHref)
                val decoded = decodePath(hrefPath).trimEnd('/')
                if (decoded == normalizedBase) continue
                val prefix = if (normalizedBase.isEmpty()) "/" else "$normalizedBase/"
                if (!decoded.startsWith(prefix)) continue
                val remainder = decoded.removePrefix(prefix)
                if (remainder.isNotEmpty() && '/' !in remainder) {
                    results += remainder
                }
            }
            return results.toList()
        }

        private fun decodePath(raw: String): String {
            return runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
        }
    }
}
