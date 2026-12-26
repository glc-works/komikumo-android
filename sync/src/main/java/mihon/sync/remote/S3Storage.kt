package mihon.sync.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * S3-compatible backend (Cloudflare R2, Backblaze B2, MinIO, AWS S3) over OkHttp + [S3SigV4Signer].
 */
class S3Storage(
    private val httpClient: OkHttpClient,
    endpointUrl: String,
    private val bucket: String,
    private val region: String,
    prefix: String,
    private val accessKeyId: String,
    private val secretAccessKey: String,
    private val pathStyle: Boolean = true,
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
) : SyncRemoteStorage {

    private val baseEndpoint = endpointUrl.trimEnd('/')
    private val normalizedPrefix = prefix.trim('/')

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

    override suspend fun ensureDirectory(relativePath: String) {
        // Object stores have flat key namespaces; directories are virtual prefixes.
    }

    override suspend fun listDirectories(relativePath: String): List<String> = withContext(Dispatchers.IO) {
        val fullPrefix = buildKey(relativePath).let { if (it.isEmpty()) "" else "$it/" }
        val dirs = linkedSetOf<String>()
        val seenTokens = hashSetOf<String>()
        var continuationToken: String? = null
        var pages = 0

        while (pages < MAX_LIST_PAGES) {
            pages++
            val tokenForPage = continuationToken
            val xml = executeWithRetry(
                requestFactory = {
                    val urlBuilder = bucketBaseUrl().newBuilder()
                        .addQueryParameter("list-type", "2")
                        .addQueryParameter("delimiter", "/")
                        .apply {
                            if (fullPrefix.isNotEmpty()) addQueryParameter("prefix", fullPrefix)
                            if (tokenForPage != null) addQueryParameter("continuation-token", tokenForPage)
                        }
                    val unsigned = Request.Builder().url(urlBuilder.build()).get().build()
                    S3SigV4Signer.sign(unsigned, ByteArray(0), accessKeyId, secretAccessKey, region)
                },
            ) { response ->
                if (!response.isSuccessful) {
                    throw SyncRemoteException("S3 ListObjectsV2 failed (${response.code})", response.code)
                }
                response.body.string()
            }
            dirs.addAll(parseCommonPrefixes(xml, fullPrefix))
            val nextToken = parseNextContinuationToken(xml)
            if (nextToken == null || !seenTokens.add(nextToken)) {
                break
            }
            continuationToken = nextToken
        }
        dirs.toList()
    }

    override suspend fun getBytes(relativePath: String): ByteArray? = withContext(Dispatchers.IO) {
        val url = objectUrl(buildKey(relativePath))
        executeWithRetry(
            requestFactory = {
                val unsigned = Request.Builder().url(url).get().build()
                S3SigV4Signer.sign(unsigned, ByteArray(0), accessKeyId, secretAccessKey, region)
            },
        ) { response ->
            if (response.code == 404) return@executeWithRetry null
            if (!response.isSuccessful) {
                throw SyncRemoteException("S3 GET failed (${response.code}) for $relativePath", response.code)
            }
            response.body.bytes()
        }
    }

    override suspend fun putBytes(relativePath: String, bytes: ByteArray, contentType: String) =
        withContext(Dispatchers.IO) {
            val url = objectUrl(buildKey(relativePath))
            val mediaType = contentType.toMediaType()
            executeWithRetry(
                requestFactory = {
                    val unsigned = Request.Builder()
                        .url(url)
                        .put(bytes.toRequestBody(mediaType))
                        .build()
                    S3SigV4Signer.sign(unsigned, bytes, accessKeyId, secretAccessKey, region)
                },
            ) { response ->
                if (!response.isSuccessful) {
                    throw SyncRemoteException("S3 PUT failed (${response.code}) for $relativePath", response.code)
                }
            }
        }

    override suspend fun delete(relativePath: String) = withContext(Dispatchers.IO) {
        val url = objectUrl(buildKey(relativePath))
        executeWithRetry(
            requestFactory = {
                val unsigned = Request.Builder().url(url).delete().build()
                S3SigV4Signer.sign(unsigned, ByteArray(0), accessKeyId, secretAccessKey, region)
            },
        ) { response ->
            if (response.code !in setOf(200, 204, 404)) {
                throw SyncRemoteException("S3 DELETE failed (${response.code}) for $relativePath", response.code)
            }
        }
    }

    override suspend fun testConnection(): Result<Unit> = runCatching {
        listDirectories("devices")
    }

    private fun buildKey(relativePath: String): String {
        val clean = relativePath.trim('/')
        return when {
            normalizedPrefix.isEmpty() -> clean
            clean.isEmpty() -> normalizedPrefix
            else -> "$normalizedPrefix/$clean"
        }
    }

    private fun bucketBaseUrl() = if (pathStyle) {
        baseEndpoint.toHttpUrl().newBuilder().addPathSegment(bucket).build()
    } else {
        val parsed = baseEndpoint.toHttpUrl()
        parsed.newBuilder().host("$bucket.${parsed.host}").build()
    }

    private fun objectUrl(key: String) = bucketBaseUrl().newBuilder().apply {
        key.split('/').filter { it.isNotEmpty() }.forEach { addPathSegment(it) }
    }.build()

    companion object {
        private val DEFAULT_RETRY_DELAYS_MS = listOf(400L, 1_200L)
        private const val MAX_RETRY_AFTER_MS = 5_000L
        private const val MAX_LIST_PAGES = 50
        private val TRANSIENT_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504, 520, 521, 522, 523, 524)

        private val COMMON_PREFIX_REGEX = Regex(
            "<CommonPrefixes>\\s*<Prefix>(.*?)</Prefix>\\s*</CommonPrefixes>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        private val IS_TRUNCATED_REGEX = Regex(
            "<IsTruncated>\\s*true\\s*</IsTruncated>",
            RegexOption.IGNORE_CASE,
        )
        private val NEXT_CONTINUATION_TOKEN_REGEX = Regex(
            "<NextContinuationToken>(.*?)</NextContinuationToken>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )

        private fun unescapeXml(value: String): String = value
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")

        internal fun parseCommonPrefixes(xml: String, basePrefix: String): List<String> {
            return COMMON_PREFIX_REGEX.findAll(xml)
                .mapNotNull { match ->
                    val prefix = unescapeXml(match.groupValues[1].trim())
                    val child = prefix.removePrefix(basePrefix).trimEnd('/')
                    child.takeIf { it.isNotEmpty() && '/' !in it }
                }
                .distinct()
                .toList()
        }

        internal fun parseNextContinuationToken(xml: String): String? {
            if (!IS_TRUNCATED_REGEX.containsMatchIn(xml)) return null
            val raw = NEXT_CONTINUATION_TOKEN_REGEX.find(xml)?.groupValues?.get(1)?.trim() ?: return null
            return unescapeXml(raw).takeIf { it.isNotEmpty() }
        }
    }
}
