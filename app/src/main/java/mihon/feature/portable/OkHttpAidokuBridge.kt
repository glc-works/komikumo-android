package mihon.feature.portable

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Bridges synchronous outbound HTTPS requests from the Rust `wasmi` Aidoku runtime onto Mihon's
 * [OkHttpClient] so Android TLS, DoH, User-Agent, and WebView Cloudflare cookies work seamlessly.
 */
class OkHttpAidokuBridge(
    private val httpClient: OkHttpClient,
) : uniffi.msync_uniffi.AidokuHttpBridge {

    @Volatile
    private var runningCall: Call? = null

    @Volatile
    private var isCancelled = false

    /**
     * Runs [block], which blocks in native code. Failing its requests is the only way to get it to return early, so
     * without this a site that doesn't answer outlasts every coroutine timeout.
     */
    suspend fun <T> cancellable(block: () -> T): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation {
            isCancelled = true
            runningCall?.cancel()
        }
        continuation.resumeWith(runCatching(block))
    }

    @Serializable
    private data class RequestDto(
        val method: String = "GET",
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val bodyBase64: String? = null,
        val timeoutSecs: Double? = null,
    )

    @Serializable
    private data class ResponseDto(
        val status: Int,
        val finalUrl: String,
        val headers: Map<String, String>,
        val bodyBase64: String,
    )

    @Serializable
    private data class EnvelopeDto(
        val ok: Boolean,
        val data: ResponseDto? = null,
        val error: String? = null,
    )

    override fun execute(requestJson: String): String {
        return try {
            val req = PortablePluginSecurity.json.decodeFromString(RequestDto.serializer(), requestJson)
            PortablePluginSecurity.extractHttpsHost(req.url)

            val builder = Request.Builder().url(req.url)
            for ((k, v) in req.headers) {
                builder.header(k, v)
            }
            val method = req.method.uppercase()
            val bodyBytes = req.bodyBase64?.let { Base64.getDecoder().decode(it) }
            val contentType = req.headers.entries
                .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value
                ?.toMediaTypeOrNull()

            when (method) {
                "GET" -> builder.get()
                "HEAD" -> builder.head()
                "DELETE" -> if (bodyBytes !=
                    null
                ) {
                    builder.delete(bodyBytes.toRequestBody(contentType))
                } else {
                    builder.delete()
                }
                "POST", "PUT", "PATCH" -> builder.method(
                    method,
                    (bodyBytes ?: ByteArray(0)).toRequestBody(contentType),
                )
                else -> builder.get()
            }

            val callClient = req.timeoutSecs?.takeIf { it > 0.0 }?.let { secs ->
                val ms = (secs * 1000.0).toLong().coerceIn(3_000L, 60_000L)
                httpClient.newBuilder()
                    .callTimeout(ms, TimeUnit.MILLISECONDS)
                    .readTimeout(ms, TimeUnit.MILLISECONDS)
                    .build()
            } ?: httpClient

            val call = callClient.newCall(builder.build())
            runningCall = call
            if (isCancelled) call.cancel()

            call.execute().use { resp ->
                val rawBytes = resp.body.bytes()
                val respHeaders = buildMap {
                    for (name in resp.headers.names()) {
                        put(name, resp.headers.values(name).joinToString(", "))
                    }
                }
                val dto = ResponseDto(
                    status = resp.code,
                    finalUrl = resp.request.url.toString(),
                    headers = respHeaders,
                    bodyBase64 = Base64.getEncoder().encodeToString(rawBytes),
                )
                PortablePluginSecurity.json.encodeToString(
                    EnvelopeDto.serializer(),
                    EnvelopeDto(ok = true, data = dto),
                )
            }
        } catch (e: Exception) {
            PortablePluginSecurity.json.encodeToString(
                EnvelopeDto.serializer(),
                EnvelopeDto(ok = false, error = e.message ?: e::class.simpleName ?: "HTTP error"),
            )
        }
    }
}
