package mihon.sync.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
) : SyncRemoteStorage {

    private val normalizedBaseUrl = baseUrl.trimEnd('/')
    private val normalizedPrefix = prefix.trim('/')
    private val authHeader = Credentials.basic(username, password, Charsets.UTF_8)
    private val ensuredDirs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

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
            val request = Request.Builder()
                .url(url)
                .header("Authorization", authHeader)
                .method("MKCOL", ByteArray(0).toRequestBody(null))
                .build()
            httpClient.newCall(request).execute().use { response ->
                // Scoped drive.app tokens deny '/' and parent ancestors; 403 on prefix segments is expected.
                val allowed = if (index < prefixCount) {
                    setOf(200, 201, 204, 301, 302, 403, 405)
                } else {
                    setOf(200, 201, 204, 301, 302, 405)
                }
                if (response.code !in allowed) {
                    ensuredDirs.remove(key)
                    throw SyncRemoteException(
                        "WebDAV MKCOL failed (${response.code}) for $key",
                        response.code,
                    )
                }
            }
        }
    }

    override suspend fun listDirectories(relativePath: String): List<String> = withContext(Dispatchers.IO) {
        val segments = fullSegments(relativePath)
        val url = buildUrl(segments, trailingSlash = true)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", authHeader)
            .header("Depth", "1")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext emptyList()
            if (response.code != 207 && response.code != 200) {
                throw SyncRemoteException("WebDAV PROPFIND failed (${response.code})", response.code)
            }
            val xml = response.body.string()
            val basePath = URI(url).rawPath.trimEnd('/')
            parseDirectChildDirectories(xml, basePath)
        }
    }

    override suspend fun getBytes(relativePath: String): ByteArray? = withContext(Dispatchers.IO) {
        val url = buildUrl(fullSegments(relativePath), trailingSlash = false)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", authHeader)
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (response.code == 404) return@withContext null
            if (!response.isSuccessful) {
                throw SyncRemoteException("WebDAV GET failed (${response.code}) for $relativePath", response.code)
            }
            response.body.bytes()
        }
    }

    override suspend fun putBytes(relativePath: String, bytes: ByteArray, contentType: String) =
        withContext(Dispatchers.IO) {
            val segments = fullSegments(relativePath)
            val url = buildUrl(segments, trailingSlash = false)
            val mediaType = contentType.toMediaType()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", authHeader)
                .put(bytes.toRequestBody(mediaType))
                .build()
            val code = httpClient.newCall(request).execute().use { it.code }
            if (code in setOf(200, 201, 204)) return@withContext

            if (code == 404 || code == 409) {
                val parentRel = relativePath.trim('/').substringBeforeLast('/', "")
                if (parentRel.isNotEmpty()) {
                    ensureDirectory(parentRel)
                    val retryCode = httpClient.newCall(
                        Request.Builder()
                            .url(url)
                            .header("Authorization", authHeader)
                            .put(bytes.toRequestBody(mediaType))
                            .build(),
                    ).execute().use { it.code }
                    if (retryCode in setOf(200, 201, 204)) return@withContext
                    throw SyncRemoteException("WebDAV PUT failed ($retryCode) for $relativePath", retryCode)
                }
            }
            throw SyncRemoteException("WebDAV PUT failed ($code) for $relativePath", code)
        }

    override suspend fun delete(relativePath: String) = withContext(Dispatchers.IO) {
        val url = buildUrl(fullSegments(relativePath), trailingSlash = false)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", authHeader)
            .delete()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (response.code !in setOf(200, 204, 404)) {
                throw SyncRemoteException("WebDAV DELETE failed (${response.code}) for $relativePath", response.code)
            }
        }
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
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private const val PROPFIND_BODY =
            """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""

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
