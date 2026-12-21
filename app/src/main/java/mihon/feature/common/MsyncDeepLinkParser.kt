package mihon.feature.common

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed interface MsyncDeepLinkAction {
    data class AddRepo(val repoUrl: String) : MsyncDeepLinkAction
    data class SearchTitle(val query: String) : MsyncDeepLinkAction
    data class ImportList(val slug: String) : MsyncDeepLinkAction
    data object OpenExtensionStores : MsyncDeepLinkAction
    data object OpenSyncSettings : MsyncDeepLinkAction
}

/**
 * Parses `komikumo://`, `msync://`, and `https://msync.glcode.id/...` deep links so Web Hub links
 * open directly in Komikumo (catalog search, shared list import, repo install, or sync settings).
 */
object MsyncDeepLinkParser {

    private val CATALOG_HOSTS = setOf(
        "komikumo.com",
        "www.komikumo.com",
        "komikumo.glcode.id",
        "msync.glcode.id",
        "www.msync.glcode.id",
    )
    private val TITLE_SEGMENTS = setOf("title", "titles", "series", "manga", "work", "works")
    private val LIST_SEGMENTS = setOf("l", "list", "lists")
    private val TRAILING_ID_REGEX = Regex("-[0-9a-f]{6,}$", RegexOption.IGNORE_CASE)

    fun parse(rawUri: String?): MsyncDeepLinkAction? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        val queryParams = parseQuery(uri.rawQuery)
        val segments = uri.rawPath
            .orEmpty()
            .split('/')
            .mapNotNull { seg -> decode(seg).trim().takeIf { it.isNotEmpty() } }

        return when (scheme) {
            "msync", "komikumo" -> parseMsyncScheme(host, segments, queryParams)
            "https", "http" -> if (host in CATALOG_HOSTS) {
                parseWebHubPath(segments, queryParams)
            } else {
                null
            }
            else -> null
        }
    }

    private fun parseMsyncScheme(
        host: String,
        segments: List<String>,
        query: Map<String, String>,
    ): MsyncDeepLinkAction? {
        return when (host) {
            "add-repo", "extension-store", "repo" -> {
                val repoUrl = query["url"]?.trim().orEmpty()
                if (repoUrl.isNotEmpty()) {
                    MsyncDeepLinkAction.AddRepo(repoUrl)
                } else {
                    MsyncDeepLinkAction.OpenExtensionStores
                }
            }
            "sync", "account" -> MsyncDeepLinkAction.OpenSyncSettings
            "search" -> {
                val q = (query["q"] ?: query["query"] ?: query["title"] ?: segments.firstOrNull()).orEmpty().trim()
                q.takeIf { it.isNotEmpty() }?.let { MsyncDeepLinkAction.SearchTitle(it) }
            }
            in LIST_SEGMENTS -> {
                val slug = (query["slug"] ?: query["importlist"] ?: segments.firstOrNull()).orEmpty().trim()
                slug.takeIf { it.isNotEmpty() }?.let { MsyncDeepLinkAction.ImportList(it) }
            }
            in TITLE_SEGMENTS -> {
                val explicit = (query["title"] ?: query["q"] ?: query["query"]).orEmpty().trim()
                val title = explicit.ifEmpty { humanizeSlug(segments.lastOrNull().orEmpty()) }
                title.takeIf { it.isNotEmpty() }?.let { MsyncDeepLinkAction.SearchTitle(it) }
            }
            else -> null
        }
    }

    private fun parseWebHubPath(
        segments: List<String>,
        query: Map<String, String>,
    ): MsyncDeepLinkAction? {
        val importParam = query["importlist"]?.trim().orEmpty()
        if (importParam.isNotEmpty()) {
            return MsyncDeepLinkAction.ImportList(importParam)
        }
        val first = segments.firstOrNull()?.lowercase() ?: return null
        return when (first) {
            "add-repo" -> {
                val repoUrl = query["url"]?.trim().orEmpty()
                if (repoUrl.isNotEmpty()) {
                    MsyncDeepLinkAction.AddRepo(repoUrl)
                } else {
                    MsyncDeepLinkAction.OpenExtensionStores
                }
            }
            in LIST_SEGMENTS -> {
                val slug = segments.getOrNull(1).orEmpty().trim()
                slug.takeIf { it.isNotEmpty() }?.let { MsyncDeepLinkAction.ImportList(it) }
            }
            in TITLE_SEGMENTS -> {
                val explicit = (query["title"] ?: query["q"] ?: query["query"]).orEmpty().trim()
                val slug = segments.getOrNull(1).orEmpty()
                val title = explicit.ifEmpty { humanizeSlug(slug) }
                title.takeIf { it.isNotEmpty() }?.let { MsyncDeepLinkAction.SearchTitle(it) }
            }
            else -> null
        }
    }

    internal fun humanizeSlug(slug: String): String {
        val raw = slug.trim()
        if (raw.isEmpty() || OPAQUE_WORK_ID_REGEX.matches(raw) || UUID_REGEX.matches(raw)) return ""
        val cleaned = raw
            .replace(TRAILING_ID_REGEX, "")
            .replace('-', ' ')
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        // Reject raw opaque UUIDs or purely numeric work IDs when no human title was provided.
        if (cleaned.isEmpty() || cleaned.all { it.isDigit() }) return ""
        return cleaned.split(' ').joinToString(" ") { word ->
            word.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
        }
    }

    private val OPAQUE_WORK_ID_REGEX = Regex("^wrk_[0-9a-zA-Z]{8,}$")
    private val UUID_REGEX = Regex(
        "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$",
        RegexOption.IGNORE_CASE,
    )

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            val key = decode(if (idx >= 0) pair.substring(0, idx) else pair).lowercase()
            val value = if (idx >= 0) decode(pair.substring(idx + 1)) else ""
            if (key.isNotEmpty()) result[key] = value
        }
        return result
    }

    private fun decode(raw: String): String = runCatching {
        URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
    }.getOrDefault(raw)
}
