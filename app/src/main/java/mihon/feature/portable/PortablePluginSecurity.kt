package mihon.feature.portable

import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest

sealed class PortablePluginException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {
    class UnsupportedAbi(version: Int) :
        PortablePluginException("Unsupported plugin ABI/schema version $version")

    class InvalidManifest(reason: String) :
        PortablePluginException("Invalid plugin manifest: $reason")

    class SignatureInvalid(reason: String) :
        PortablePluginException("Signature or integrity verification failed: $reason")

    class NsfwBlocked(pluginId: String) :
        PortablePluginException("NSFW source '$pluginId' is blocked by active profile policy")

    class InsecureScheme(url: String) :
        PortablePluginException("URL scheme must be https: $url")

    class PrivateIpBlocked(host: String) :
        PortablePluginException("Blocked private/loopback/link-local host: $host")

    class HostNotAllowed(host: String) :
        PortablePluginException("Host '$host' is not in allowedHosts")

    class RateLimited(pluginId: String) :
        PortablePluginException("Plugin '$pluginId' exceeded rate limit")

    class ChallengeRequired(val host: String) :
        PortablePluginException("Interactive WebView verification required for domain '$host'")
}

object PortablePluginSecurity {

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return bytesToHex(digest)
    }

    fun verifyPluginBundleHash(bundleBytes: ByteArray, expectedSha256Hex: String) {
        val actual = sha256Hex(bundleBytes)
        val expected = expectedSha256Hex.trim().lowercase()
        if (!MessageDigest.isEqual(actual.toByteArray(), expected.toByteArray())) {
            throw PortablePluginException.SignatureInvalid(
                "Plugin SHA-256 mismatch (expected $expected, got $actual)",
            )
        }
    }

    /**
     * Validates an outbound plugin URL against HTTPS-only, SSRF/private-IP (including IPv4-mapped IPv6),
     * and host allowlist rules — matching `msync-sources::validate_sandboxed_url`.
     */
    fun validateSandboxedUrl(url: String, allowedHosts: List<String>): String {
        val trimmed = url.trim()
        if (trimmed.any { it.isISOControl() } || trimmed.contains('\\')) {
            throw PortablePluginException.HostNotAllowed(trimmed)
        }
        if (!trimmed.startsWith("https://")) {
            throw PortablePluginException.InsecureScheme(trimmed)
        }
        val rest = trimmed.removePrefix("https://")
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || authority.contains('@')) {
            throw PortablePluginException.HostNotAllowed(authority)
        }

        val hostRaw = if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end <= 1) throw PortablePluginException.HostNotAllowed(authority)
            authority.substring(1, end)
        } else {
            authority.substringBefore(':')
        }
        val host = hostRaw.trimEnd('.').lowercase()
        if (host.isEmpty()) {
            throw PortablePluginException.HostNotAllowed(host)
        }

        if (host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal")
        ) {
            throw PortablePluginException.PrivateIpBlocked(host)
        }

        // Only parse literal IP strings without triggering DNS lookups
        if (isIpLiteral(host)) {
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
                ?: throw PortablePluginException.PrivateIpBlocked(host)
            if (isPrivateOrSpecialAddress(addr)) {
                throw PortablePluginException.PrivateIpBlocked(host)
            }
        }

        val allowed = allowedHosts.any { pattern ->
            val clean = pattern.trim().trimEnd('.').lowercase()
            clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
        }
        if (!allowed) {
            throw PortablePluginException.HostNotAllowed(host)
        }
        return host
    }

    fun extractHttpsHost(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://")) {
            throw PortablePluginException.InsecureScheme(trimmed)
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: throw PortablePluginException.InvalidManifest("Malformed URL: $trimmed")
        val host = uri.host?.trimEnd('.')?.lowercase().orEmpty()
        if (host.isEmpty()) throw PortablePluginException.InvalidManifest("Missing host: $trimmed")
        validateSandboxedUrl(trimmed, listOf(host))
        return host
    }

    /**
     * Validates a user-configured self-hosted OPDS or WebDAV URL.
     * Public internet servers MUST use `https://`. Plain `http://` is permitted ONLY for local LAN
     * hosts (`10.x`, `172.16-31.x`, `192.168.x`, `localhost`, `*.local`, `*.lan`, `*.home.arpa`),
     * while cloud link-local metadata addresses (`169.254.x.x` / `fe80::`) remain strictly blocked.
     */
    fun validateSelfHostedUrl(url: String, allowedHosts: List<String>? = null): String {
        val trimmed = url.trim()
        if (trimmed.any { it.isISOControl() } || trimmed.contains('\\')) {
            throw PortablePluginException.HostNotAllowed(trimmed)
        }
        val isHttps = trimmed.startsWith("https://")
        val isHttp = trimmed.startsWith("http://")
        if (!isHttps && !isHttp) {
            throw PortablePluginException.InsecureScheme(trimmed)
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: throw PortablePluginException.InvalidManifest("Malformed URL: $trimmed")
        if (!uri.userInfo.isNullOrEmpty()) {
            throw PortablePluginException.HostNotAllowed("Embedded credentials in URL are not allowed")
        }
        val host = uri.host?.trimEnd('.')?.lowercase().orEmpty()
        if (host.isEmpty()) {
            throw PortablePluginException.HostNotAllowed(trimmed)
        }
        // Always block link-local / cloud metadata addresses (e.g., 169.254.169.254, fe80::)
        if (isLinkLocalOrMetadataIp(host)) {
            throw PortablePluginException.PrivateIpBlocked(host)
        }
        if (isHttp && !isLanOrLocalHost(host)) {
            throw PortablePluginException.InsecureScheme(trimmed)
        }
        if (!allowedHosts.isNullOrEmpty()) {
            val allowed = allowedHosts.any { pattern ->
                val clean = pattern.trim().trimEnd('.').lowercase()
                clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
            }
            if (!allowed) {
                throw PortablePluginException.HostNotAllowed(host)
            }
        }
        return host
    }

    internal fun isLanOrLocalHost(host: String): Boolean {
        val clean = host.trim().trimEnd('.').lowercase()
        if (clean == "localhost" ||
            clean.endsWith(".localhost") ||
            clean.endsWith(".local") ||
            clean.endsWith(".lan") ||
            clean.endsWith(".home.arpa")
        ) {
            return true
        }
        if (!isIpLiteral(clean)) return false
        val addr = runCatching { InetAddress.getByName(clean) }.getOrNull() ?: return false
        if (addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isAnyLocalAddress) return false
        return addr.isLoopbackAddress || addr.isSiteLocalAddress || isUniqueLocalIpv6(addr)
    }

    private fun isLinkLocalOrMetadataIp(host: String): Boolean {
        if (!isIpLiteral(host)) return false
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return true
        if (addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) return true
        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 169 && b1 == 254) return true
        }
        return false
    }

    private fun isUniqueLocalIpv6(addr: InetAddress): Boolean {
        if (addr !is Inet6Address || addr.address.size != 16) return false
        val first = addr.address[0].toInt() and 0xFF
        return (first and 0xFE) == 0xFC
    }

    fun detectChallengeResponse(url: String, status: Int, body: String) {
        if (status == 403 || status == 503) {
            val lower = body.lowercase()
            if (lower.contains("cf-challenge") ||
                lower.contains("just a moment") ||
                lower.contains("turnstile") ||
                lower.contains("attention required")
            ) {
                val host = url.trim()
                    .removePrefix("https://")
                    .substringBefore('/')
                    .substringBefore('?')
                    .substringBefore('#')
                    .lowercase()
                throw PortablePluginException.ChallengeRequired(host)
            }
        }
    }

    fun verifySignedRepoIndex(
        signed: SignedPluginRepoIndex,
        expectedSigningKeyHex: String?,
        repoAllowedHosts: List<String>,
        allowNsfw: Boolean,
    ): VerifiedPluginRepo {
        val index = try {
            json.decodeFromString<PluginRepoIndex>(signed.payloadJson)
        } catch (e: Exception) {
            throw PortablePluginException.InvalidManifest("Invalid repo payload JSON: ${e.message}")
        }

        if (index.schemaVersion != PORTABLE_REPO_SCHEMA_VERSION) {
            throw PortablePluginException.UnsupportedAbi(index.schemaVersion)
        }
        if (index.repoId.isBlank() || index.name.isBlank()) {
            throw PortablePluginException.InvalidManifest("repoId and name must be non-empty")
        }

        val pinned = expectedSigningKeyHex?.trim().orEmpty()
        if (pinned.isNotEmpty() && !index.signingKeyHex.trim().equals(pinned, ignoreCase = true)) {
            throw PortablePluginException.SignatureInvalid(
                "Repository signing key does not match pinned trust key",
            )
        }

        val pubBytes = hexToBytes(index.signingKeyHex)
            ?: throw PortablePluginException.SignatureInvalid("Invalid signingKeyHex")
        if (pubBytes.size != 32) {
            throw PortablePluginException.SignatureInvalid("signingKeyHex must be 32 bytes")
        }
        val sigBytes = hexToBytes(signed.signatureHex)
            ?: throw PortablePluginException.SignatureInvalid("Invalid signatureHex")
        if (sigBytes.size != 64) {
            throw PortablePluginException.SignatureInvalid("signatureHex must be 64 bytes")
        }

        if (!Ed25519Verifier.verify(pubBytes, signed.payloadJson.toByteArray(Charsets.UTF_8), sigBytes)) {
            throw PortablePluginException.SignatureInvalid("Ed25519 signature verification failed")
        }

        val filtered = buildList {
            for (entry in index.plugins) {
                if (entry.manifest.abiVersion != PORTABLE_PLUGIN_ABI_VERSION) continue
                if (entry.manifest.pluginId.isBlank() || entry.manifest.allowedHosts.isEmpty()) {
                    throw PortablePluginException.InvalidManifest(
                        "Invalid manifest for plugin '${entry.manifest.pluginId}'",
                    )
                }
                if (entry.sha256Hex.length != 64 || hexToBytes(entry.sha256Hex) == null) {
                    throw PortablePluginException.InvalidManifest(
                        "Invalid sha256Hex for plugin '${entry.manifest.pluginId}'",
                    )
                }
                validateSandboxedUrl(entry.pluginUrl, repoAllowedHosts)
                if (entry.manifest.isNsfw && !allowNsfw) continue
                val safeManifestIcon = entry.manifest.iconUrl
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && runCatching { extractHttpsHost(it) }.isSuccess }
                val safeEntryIcon = entry.iconUrl
                    .trim()
                    .takeIf { it.isNotEmpty() && runCatching { extractHttpsHost(it) }.isSuccess }
                    ?: safeManifestIcon.orEmpty()
                add(
                    entry.copy(
                        manifest = entry.manifest.copy(iconUrl = safeManifestIcon),
                        iconUrl = safeEntryIcon,
                    ),
                )
            }
        }

        return VerifiedPluginRepo(
            repoId = index.repoId,
            name = index.name,
            website = index.website,
            signingKeyHex = index.signingKeyHex.trim().lowercase(),
            updatedAtMs = index.updatedAtMs,
            plugins = filtered,
        )
    }

    fun verifyPluginBundleJson(
        bundleJson: String,
        expectedSha256Hex: String? = null,
    ): VerifiedPluginBundle {
        val rawBytes = bundleJson.toByteArray(Charsets.UTF_8)
        if (!expectedSha256Hex.isNullOrBlank()) {
            verifyPluginBundleHash(rawBytes, expectedSha256Hex)
        }
        val bundle = try {
            json.decodeFromString<PluginBundle>(bundleJson)
        } catch (e: Exception) {
            throw PortablePluginException.InvalidManifest("Malformed plugin bundle JSON: ${e.message}")
        }
        if (bundle is PluginBundle.WasmSandbox) {
            RustCoreBridge.validateWasmBundle(bundleJson, expectedSha256Hex)
        } else {
            validateBundle(bundle)
        }
        val kind = when (bundle) {
            is PluginBundle.DeclarativeJson -> SourcePluginKind.DECLARATIVE_JSON
            is PluginBundle.DeclarativeHtml -> SourcePluginKind.DECLARATIVE_HTML
            is PluginBundle.WasmSandbox -> SourcePluginKind.WASM_SANDBOX
            is PluginBundle.AidokuAix -> SourcePluginKind.AIDOKU_AIX
            is PluginBundle.JsSandbox -> SourcePluginKind.JS_SANDBOX
            is PluginBundle.OpdsCatalog -> SourcePluginKind.OPDS_CATALOG
            is PluginBundle.RssWebcomic -> SourcePluginKind.RSS_WEBCOMIC
            is PluginBundle.WebDavArchive -> SourcePluginKind.WEBDAV_ARCHIVE
        }
        return VerifiedPluginBundle(
            manifest = bundle.manifest,
            kind = kind,
            sha256Hex = sha256Hex(rawBytes),
            bundle = bundle,
        )
    }

    fun validateBundle(bundle: PluginBundle) {
        val m = bundle.manifest
        if (m.abiVersion != PORTABLE_PLUGIN_ABI_VERSION) {
            throw PortablePluginException.UnsupportedAbi(m.abiVersion)
        }
        if (m.pluginId.isBlank() || m.name.isBlank() || m.allowedHosts.isEmpty()) {
            throw PortablePluginException.InvalidManifest("pluginId, name, and allowedHosts must be non-empty")
        }
        when (bundle) {
            is PluginBundle.DeclarativeJson -> {
                PortablePluginParser.buildSearchRequest(bundle, "test", 1)
                PortablePluginParser.buildChaptersRequest(bundle, "test")
                PortablePluginParser.buildPagesRequest(bundle, "test")
            }
            is PluginBundle.WasmSandbox -> {
                val encoded = json.encodeToString(PluginBundle.serializer(), bundle)
                RustCoreBridge.validateWasmBundle(encoded, null)
            }
            is PluginBundle.AidokuAix -> {
                if (bundle.aixFilePath.isBlank()) {
                    throw PortablePluginException.InvalidManifest("WASM (.aix) file path must be non-empty")
                }
                if (bundle.baseUrl.isNotBlank()) {
                    extractHttpsHost(bundle.baseUrl)
                }
            }
            is PluginBundle.JsSandbox -> {
                JsSandboxPluginRunner.validateBundle(bundle)
            }
            is PluginBundle.OpdsCatalog -> {
                validateSelfHostedUrl(bundle.feedUrl, m.allowedHosts)
            }
            is PluginBundle.RssWebcomic -> {
                validateSandboxedUrl(bundle.feedUrl, m.allowedHosts)
            }
            is PluginBundle.WebDavArchive -> {
                validateSelfHostedUrl(bundle.baseUrl, m.allowedHosts)
            }
            is PluginBundle.DeclarativeHtml -> {
                validateSandboxedUrl(bundle.baseUrl, m.allowedHosts)
                PortablePluginParser.buildSearchRequest(bundle, "test", 1)
                PortablePluginParser.buildChaptersRequest(bundle, "test")
                PortablePluginParser.buildPagesRequest(bundle, "test")
                if (bundle.search.item.isBlank() || bundle.search.title.isBlank() || bundle.search.url.isBlank()) {
                    throw PortablePluginException.InvalidManifest("search selectors (item, title, url) required")
                }
                if (bundle.chapters.item.isBlank() || bundle.chapters.name.isBlank() || bundle.chapters.url.isBlank()) {
                    throw PortablePluginException.InvalidManifest("chapters selectors (item, name, url) required")
                }
                if (bundle.pages.image.isBlank()) {
                    throw PortablePluginException.InvalidManifest("pages.image selector required")
                }
            }
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        return host.all { it in '0'..'9' || it == '.' }
    }

    private fun isPrivateOrSpecialAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress ||
            addr.isSiteLocalAddress ||
            addr.isLinkLocalAddress ||
            addr.isAnyLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            return isPrivateIpv4Bytes(bytes, 0)
        }
        if (addr is Inet6Address && bytes.size == 16) {
            val firstByte = bytes[0].toInt() and 0xFF
            // Unique local fc00::/7
            if ((firstByte and 0xFE) == 0xFC) return true
            // IPv4-mapped (::ffff:a.b.c.d) or IPv4-compatible (::a.b.c.d)
            val prefixZero = (0..9).all { bytes[it].toInt() == 0 }
            val isMapped = prefixZero && bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
            val isCompat = prefixZero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0
            if (isMapped || isCompat) {
                return isPrivateIpv4Bytes(bytes, 12)
            }
        }
        return false
    }

    private fun isPrivateIpv4Bytes(bytes: ByteArray, offset: Int): Boolean {
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        return b0 == 127 ||
            b0 == 10 ||
            b0 == 0 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 100 && (b1 and 0xC0) == 64) ||
            (
                b0 == 255 && b1 == 255 && (bytes[offset + 2].toInt() and 0xFF) == 255 &&
                    (bytes[offset + 3].toInt() and 0xFF) == 255
                )
    }

    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length % 2 != 0) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi == -1 || lo == -1) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(chars)
    }
}
