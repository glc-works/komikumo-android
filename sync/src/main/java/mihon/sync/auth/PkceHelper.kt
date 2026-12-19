package mihon.sync.auth

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class PkceSession(
    val state: String,
    val codeVerifier: String,
    val codeChallenge: String,
)

object PkceHelper {
    private val random = SecureRandom()

    fun generateSession(): PkceSession {
        val verifierBytes = ByteArray(48).also { random.nextBytes(it) }
        val stateBytes = ByteArray(24).also { random.nextBytes(it) }
        val verifier = base64Url(verifierBytes)
        val state = base64Url(stateBytes)
        return PkceSession(
            state = state,
            codeVerifier = verifier,
            codeChallenge = challenge(verifier),
        )
    }

    fun challenge(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return base64Url(digest)
    }

    fun buildAuthorizeUrl(
        issuerUrl: String,
        clientId: String,
        redirectUri: String,
        session: PkceSession,
        scopes: List<String> = DEFAULT_SCOPES,
        prompt: String? = null,
    ): String {
        val base = issuerUrl.trimEnd('/')
        return "$base/oauth/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("scope", scopes.joinToString(" "))
            .addQueryParameter("state", session.state)
            .addQueryParameter("code_challenge", session.codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
            .apply {
                if (!prompt.isNullOrBlank()) {
                    addQueryParameter("prompt", prompt.trim())
                }
            }
            .build()
            .toString()
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    const val PROMPT_LOGIN = "login"
    const val PROMPT_CREATE = "create"

    // Requests folder-scoped `drive.app` (preferred by GLC Account) while keeping `drive` as a
    // backward-compatible fallback for older servers; updated servers collapse both to `drive.app`.
    val DEFAULT_SCOPES = listOf("openid", "email", "profile", "offline_access", "drive.app", "drive")
}
