package mihon.feature.telemetry

import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mihon.feature.profile.ProfileManager
import mihon.sync.config.SyncPreferences
import mihon.sync.di.SyncHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.preference.PreferenceStore
import java.util.Locale

/**
 * Privacy-first, zero-identity Umami analytics reporter (`POST /api/send`).
 *
 * Hard privacy guarantees:
 * 1. Completely no-op unless build-time `UMAMI_ENDPOINT` & `UMAMI_WEBSITE_ID` are set.
 * 2. Strictly respects [PrivacyPreferences.analytics] (off => zero network calls), and waits for
 *    onboarding to finish, since that is where a new user can first turn it off.
 * 3. Strictly blocked while active profile is an encrypted Private Vault (NSFW).
 * 4. Sends ONLY coarse, allowlisted technical metadata (app version, build flavor, Android SDK,
 *    sync backend type) — NEVER user IDs, emails, device IDs, manga titles, or extension names.
 */
@Inject
@SingleIn(AppScope::class)
class UmamiReporter(
    @SyncHttpClient private val httpClient: OkHttpClient,
    private val basePreferences: BasePreferences,
    private val privacyPreferences: PrivacyPreferences,
    private val syncPreferences: SyncPreferences,
    private val profileManager: ProfileManager,
    preferenceStore: PreferenceStore,
) {
    private val lastOpenPingPref = preferenceStore.getLong(PREF_LAST_APP_OPEN_PING_MS, 0L)

    suspend fun reportAppOpenIfEligible(nowMs: Long = System.currentTimeMillis()): Boolean {
        val endpoint = normalizeEndpoint(BuildConfig.UMAMI_ENDPOINT) ?: return false
        val websiteId = BuildConfig.UMAMI_WEBSITE_ID.trim().ifEmpty { return false }
        if (!isCollectionPermitted()) return false

        val lastPing = lastOpenPingPref.get()
        if (nowMs - lastPing < APP_OPEN_THROTTLE_MS) return false

        val payload = buildAnonymousPayload(
            websiteId = websiteId,
            eventName = EVENT_APP_OPEN,
            appVersion = BuildConfig.VERSION_NAME,
            buildVariant = currentBuildVariant(),
            androidSdk = Build.VERSION.SDK_INT,
            syncBackend = syncPreferences.backendType.get().name.lowercase(Locale.ROOT),
            language = Locale.getDefault().toLanguageTag(),
        )
        val sent = sendPayload(endpoint, payload)
        if (sent) {
            lastOpenPingPref.set(nowMs)
        }
        return sent
    }

    internal fun isCollectionPermitted(): Boolean {
        val active = profileManager.state.value.activeProfile
        return permitsCollection(
            onboardingFinished = basePreferences.shownOnboardingFlow.get(),
            analyticsEnabled = privacyPreferences.analytics.get(),
            inPrivateProfile = active.isNsfwVault || active.isHidden,
        )
    }

    private suspend fun sendPayload(endpoint: String, payload: UmamiEnvelope): Boolean {
        return withContext(Dispatchers.IO) {
            runCatching {
                val body = JSON.encodeToString(UmamiEnvelope.serializer(), payload)
                val req = Request.Builder()
                    .url("$endpoint/api/send")
                    .post(body.toRequestBody(JSON_MEDIA_TYPE))
                    .header("User-Agent", "MihonSync/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})")
                    .header("Accept", "application/json")
                    .build()
                httpClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
    }

    companion object {
        internal const val PREF_LAST_APP_OPEN_PING_MS = "umami_last_app_open_ping_ms"
        internal const val APP_OPEN_THROTTLE_MS = 12L * 60L * 60L * 1000L
        internal const val EVENT_APP_OPEN = "app_open"
        private const val SYNTHETIC_HOSTNAME = "app.mihon-sync.local"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val JSON = Json { encodeDefaults = true }

        internal fun permitsCollection(
            onboardingFinished: Boolean,
            analyticsEnabled: Boolean,
            inPrivateProfile: Boolean,
        ): Boolean = onboardingFinished && analyticsEnabled && !inPrivateProfile

        internal fun normalizeEndpoint(raw: String): String? {
            val cleaned = raw.trim().trimEnd('/')
            if (cleaned.isEmpty()) return null
            return cleaned.takeIf {
                it.startsWith("https://") ||
                    it.startsWith("http://127.0.0.1") ||
                    it.startsWith("http://10.0.2.2") ||
                    it.startsWith("http://localhost")
            }
        }

        internal fun currentBuildVariant(): String = when {
            !BuildConfig.ALLOW_APK_EXTENSIONS -> "clean"
            !BuildConfig.TELEMETRY_INCLUDED -> "nogms"
            else -> "standard"
        }

        internal fun buildAnonymousPayload(
            websiteId: String,
            eventName: String,
            appVersion: String,
            buildVariant: String,
            androidSdk: Int,
            syncBackend: String,
            language: String,
        ): UmamiEnvelope {
            val safeBackend = when (syncBackend.lowercase(Locale.ROOT)) {
                "glc", "webdav", "s3" -> syncBackend.lowercase(Locale.ROOT)
                else -> "none"
            }
            return UmamiEnvelope(
                type = "event",
                payload = UmamiPayload(
                    hostname = SYNTHETIC_HOSTNAME,
                    language = language.take(16),
                    url = "/app/$buildVariant",
                    website = websiteId,
                    name = eventName,
                    data = UmamiEventData(
                        appVersion = appVersion.take(32),
                        variant = buildVariant,
                        androidSdk = androidSdk,
                        syncBackend = safeBackend,
                    ),
                ),
            )
        }
    }
}

@Serializable
data class UmamiEnvelope(
    val type: String,
    val payload: UmamiPayload,
)

@Serializable
data class UmamiPayload(
    val hostname: String,
    val language: String,
    val url: String,
    val website: String,
    val name: String,
    val data: UmamiEventData,
)

@Serializable
data class UmamiEventData(
    val appVersion: String,
    val variant: String,
    val androidSdk: Int,
    val syncBackend: String,
)
