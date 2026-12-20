package mihon.feature.portable

import eu.kanade.tachiyomi.network.JavaScriptEngine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Tier 4 Sans-I/O Sandboxed JavaScript plugin runner (`js_sandbox`).
 *
 * Each plugin invocation executes inside a brand-new isolated QuickJS runtime with zero network,
 * DOM, filesystem, or persistent globals, guarded by a strict wall-clock timeout and static
 * escape-pattern checks. Every URL returned by the plugin script is strictly validated against
 * HTTPS-only, SSRF/private-IP, and `manifest.allowedHosts` rules.
 */
object JsSandboxPluginRunner {

    const val MAX_SCRIPT_BYTES = 256 * 1024
    const val MAX_EXECUTION_TIMEOUT_MS = 2_500L

    private val FORBIDDEN_ESCAPE_RE = Regex(
        """\b(?:__proto__|constructor|eval|Function|importScripts|require|XMLHttpRequest|WebSocket)\b""",
    )

    private val timeoutExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "msync-js-sandbox").apply { isDaemon = true }
    }

    fun interface JsEvaluator {
        fun evaluate(wrappedScript: String): String?
    }

    @Volatile
    internal var evaluator: JsEvaluator = JsEvaluator { script ->
        JavaScriptEngine.evaluateSync(script)?.toString()
    }

    fun validateBundle(bundle: PluginBundle.JsSandbox) {
        val m = bundle.manifest
        if (m.abiVersion != PORTABLE_PLUGIN_ABI_VERSION) {
            throw PortablePluginException.UnsupportedAbi(m.abiVersion)
        }
        if (m.pluginId.isBlank() || m.name.isBlank() || m.allowedHosts.isEmpty()) {
            throw PortablePluginException.InvalidManifest("pluginId, name, and allowedHosts must be non-empty")
        }
        PortablePluginSecurity.validateSandboxedUrl(bundle.baseUrl, m.allowedHosts)
        val scriptBytes = bundle.script.toByteArray(Charsets.UTF_8)
        if (scriptBytes.isEmpty()) {
            throw PortablePluginException.InvalidManifest("Sandboxed JS plugin script must be non-empty")
        }
        if (scriptBytes.size > MAX_SCRIPT_BYTES) {
            throw PortablePluginException.InvalidManifest(
                "Sandboxed JS plugin script exceeds ${MAX_SCRIPT_BYTES / 1024} KiB limit",
            )
        }
        val forbidden = FORBIDDEN_ESCAPE_RE.find(bundle.script)?.value
        if (forbidden != null) {
            throw PortablePluginException.InvalidManifest(
                "Sandboxed JS plugin script contains forbidden token '$forbidden'",
            )
        }
    }

    fun buildRequest(
        bundle: PluginBundle.JsSandbox,
        action: JsonObject,
        allowNsfw: Boolean = true,
    ): PortableHttpRequestSpec {
        if (bundle.manifest.isNsfw && !allowNsfw) {
            throw PortablePluginException.NsfwBlocked(bundle.manifest.pluginId)
        }
        validateBundle(bundle)
        val ctx = buildJsonObject {
            for ((k, v) in action) put(k, v)
            put("baseUrl", bundle.baseUrl.trimEnd('/'))
            put("allowNsfw", allowNsfw)
        }
        val raw = invokeEntrypoint(bundle.script, "buildRequest", ctx)
        val obj = parseJsonObject(raw, "buildRequest")
        val method = obj["method"].asNonBlankString()?.uppercase() ?: "GET"
        if (method != "GET" && method != "POST") {
            throw PortablePluginException.InvalidManifest("Unsupported HTTP method '$method' from JS plugin")
        }
        val rawUrl = obj["url"].asNonBlankString()
            ?: throw PortablePluginException.InvalidManifest("JS plugin buildRequest must return 'url'")
        val resolvedUrl = PortablePluginParser.resolveRelativeUrl(bundle.baseUrl, rawUrl)
        PortablePluginSecurity.validateSandboxedUrl(resolvedUrl, bundle.manifest.allowedHosts)

        val headers = buildMap<String, String> {
            putAll(bundle.headers)
            val returnedHeaders = obj["headers"] as? JsonObject
            if (returnedHeaders != null) {
                for ((k, v) in returnedHeaders) {
                    v.asNonBlankString()?.let { put(k, it) }
                }
            }
        }
        val body = obj["body"].asStringOrNull()
        return PortableHttpRequestSpec(
            method = method,
            url = resolvedUrl,
            headers = headers,
            body = body,
        )
    }

    fun parseSearchResponse(
        bundle: PluginBundle.JsSandbox,
        body: String,
        requestUrl: String,
        query: String,
        page: Int,
        status: Int,
    ): PortableSearchPage {
        validateBundle(bundle)
        val ctx = buildJsonObject {
            put("body", body)
            put("url", requestUrl)
            put("baseUrl", bundle.baseUrl.trimEnd('/'))
            put("query", query)
            put("page", page.coerceAtLeast(1))
            put("status", status)
        }
        val raw = invokeEntrypoint(bundle.script, "parseSearch", ctx)
        val obj = parseJsonObject(raw, "parseSearch")
        val hasNextPage = (obj["hasNextPage"] as? JsonPrimitive)?.booleanOrNull ?: false
        val itemsArr = obj["items"] as? JsonArray ?: JsonArray(emptyList())

        val items = buildList {
            for (el in itemsArr) {
                val item = el as? JsonObject ?: continue
                val title = item["title"].asNonBlankString() ?: continue
                val rawUrl = item["url"].asNonBlankString() ?: item["id"].asNonBlankString() ?: continue
                val resolvedUrl = PortablePluginParser.resolveRelativeUrl(bundle.baseUrl, rawUrl)
                val id = item["id"].asNonBlankString() ?: resolvedUrl
                if (resolvedUrl.startsWith("https://") || resolvedUrl.startsWith("http://")) {
                    if (runCatching {
                            PortablePluginSecurity.validateSandboxedUrl(resolvedUrl, bundle.manifest.allowedHosts)
                        }.isFailure
                    ) {
                        continue
                    }
                }
                val thumb = item["thumbnailUrl"].asNonBlankString()
                    ?.let { PortablePluginParser.resolveRelativeUrl(bundle.baseUrl, it) }
                    ?.takeIf { u ->
                        runCatching {
                            PortablePluginSecurity.validateSandboxedUrl(u, bundle.manifest.allowedHosts)
                        }.isSuccess
                    }
                val tags = (item["canonicalTags"] as? JsonArray)
                    ?.mapNotNull { it.asNonBlankString() }
                    .orEmpty()
                add(
                    PortableSearchItem(
                        id = id,
                        url = resolvedUrl,
                        title = title,
                        author = item["author"].asNonBlankString(),
                        thumbnailUrl = thumb,
                        canonicalTags = tags,
                    ),
                )
            }
        }
        return PortableSearchPage(hasNextPage = hasNextPage, items = items)
    }

    fun parseChaptersResponse(
        bundle: PluginBundle.JsSandbox,
        body: String,
        requestUrl: String,
        mangaId: String,
        status: Int,
    ): List<PortableChapterItem> {
        validateBundle(bundle)
        val ctx = buildJsonObject {
            put("body", body)
            put("url", requestUrl)
            put("baseUrl", bundle.baseUrl.trimEnd('/'))
            put("mangaId", mangaId)
            put("status", status)
        }
        val raw = invokeEntrypoint(bundle.script, "parseChapters", ctx)
        val parsed = PortablePluginSecurity.json.parseToJsonElement(raw)
        val arr = when (parsed) {
            is JsonArray -> parsed
            is JsonObject -> (parsed["chapters"] as? JsonArray) ?: (parsed["items"] as? JsonArray)
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return buildList {
            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                val name = obj["name"].asNonBlankString() ?: continue
                val rawUrl = obj["url"].asNonBlankString() ?: obj["id"].asNonBlankString() ?: continue
                val resolvedUrl = PortablePluginParser.resolveRelativeUrl(bundle.baseUrl, rawUrl)
                val id = obj["id"].asNonBlankString() ?: resolvedUrl
                if (resolvedUrl.startsWith("https://") || resolvedUrl.startsWith("http://")) {
                    if (runCatching {
                            PortablePluginSecurity.validateSandboxedUrl(resolvedUrl, bundle.manifest.allowedHosts)
                        }.isFailure
                    ) {
                        continue
                    }
                }
                val number = (obj["chapterNumber"] as? JsonPrimitive)?.doubleOrNull
                    ?: PortablePluginParser.extractChapterNumber(name)
                add(
                    PortableChapterItem(
                        id = id,
                        url = resolvedUrl,
                        name = name,
                        chapterNumber = number,
                        scanlator = obj["scanlator"].asNonBlankString(),
                    ),
                )
            }
        }
    }

    fun parsePagesResponse(
        bundle: PluginBundle.JsSandbox,
        chapterId: String,
        body: String,
        requestUrl: String,
        status: Int,
    ): PortablePageList {
        validateBundle(bundle)
        val ctx = buildJsonObject {
            put("body", body)
            put("url", requestUrl)
            put("baseUrl", bundle.baseUrl.trimEnd('/'))
            put("chapterId", chapterId)
            put("status", status)
        }
        val raw = invokeEntrypoint(bundle.script, "parsePages", ctx)
        val parsed = PortablePluginSecurity.json.parseToJsonElement(raw)
        val urlsArr = when (parsed) {
            is JsonArray -> parsed
            is JsonObject -> (parsed["pageUrls"] as? JsonArray) ?: (parsed["pages"] as? JsonArray)
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val validatedUrls = buildList {
            for (el in urlsArr) {
                val rawUrl = el.asNonBlankString() ?: continue
                val resolved = PortablePluginParser.resolveRelativeUrl(
                    requestUrl.takeIf { it.startsWith("https://") } ?: bundle.baseUrl,
                    rawUrl,
                )
                PortablePluginSecurity.validateSandboxedUrl(resolved, bundle.manifest.allowedHosts)
                if (resolved !in this) {
                    add(resolved)
                }
            }
        }
        return PortablePageList(chapterId = chapterId, pageUrls = validatedUrls)
    }

    internal fun buildSandboxedEnvelope(script: String, fnName: String, ctxJson: String): String {
        val ctxLiteral = PortablePluginSecurity.json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(ctxJson))
        return """
            (function(fetch, XMLHttpRequest, WebSocket, importScripts, require, process, globalThis, window, self) {
              "use strict";
              var exports = {};
              var module = { exports: exports };
              $script
              var __target = (typeof $fnName === "function")
                ? $fnName
                : (typeof plugin !== "undefined" && plugin && typeof plugin.$fnName === "function")
                  ? plugin.$fnName
                  : (module.exports && typeof module.exports.$fnName === "function")
                    ? module.exports.$fnName
                    : (exports && typeof exports.$fnName === "function")
                      ? exports.$fnName
                      : null;
              if (!__target) {
                throw new Error("Missing sandboxed JS entrypoint: $fnName");
              }
              var __ctx = JSON.parse($ctxLiteral);
              var __res = __target(__ctx);
              return JSON.stringify(__res === undefined ? null : __res);
            })(undefined, undefined, undefined, undefined, undefined, undefined, undefined, undefined, undefined);
        """.trimIndent()
    }

    @Volatile
    internal var executionTimeoutMs: Long = MAX_EXECUTION_TIMEOUT_MS

    private fun invokeEntrypoint(script: String, fnName: String, ctx: JsonObject): String {
        val ctxJson = PortablePluginSecurity.json.encodeToString(JsonObject.serializer(), ctx)
        val wrapped = buildSandboxedEnvelope(script, fnName, ctxJson)
        val activeEval = evaluator
        val future = timeoutExecutor.submit<String?> { activeEval.evaluate(wrapped) }
        val result = try {
            future.get(executionTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw PortablePluginException.InvalidManifest(
                "Sandboxed JS '$fnName' timed out after ${executionTimeoutMs}ms",
            )
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is PortablePluginException) throw cause
            throw PortablePluginException.InvalidManifest(
                "Sandboxed JS '$fnName' failed: ${cause?.message ?: e.message}",
            )
        }
        return result?.takeIf { it.isNotBlank() }
            ?: throw PortablePluginException.InvalidManifest("Sandboxed JS '$fnName' returned empty output")
    }

    private fun parseJsonObject(raw: String, fnName: String): JsonObject {
        return runCatching {
            PortablePluginSecurity.json.parseToJsonElement(raw).jsonObject
        }.getOrElse { e ->
            throw PortablePluginException.InvalidManifest(
                "Sandboxed JS '$fnName' did not return a JSON object: ${e.message}",
            )
        }
    }

    private fun JsonElement?.asStringOrNull(): String? =
        (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.asNonBlankString(): String? =
        (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}
