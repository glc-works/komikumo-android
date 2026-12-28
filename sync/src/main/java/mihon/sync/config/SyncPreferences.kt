package mihon.sync.config

import android.os.Build
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import mihon.sync.model.SyncBackendType
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import java.util.UUID

@Inject
@SingleIn(AppScope::class)
class SyncPreferences(
    private val preferenceStore: PreferenceStore,
) {
    private val deviceIdPref = preferenceStore.getString("sync_device_id", "")

    fun deviceId(): String {
        val existing = deviceIdPref.get()
        if (existing.isNotBlank()) return existing
        val generated = UUID.randomUUID().toString()
        deviceIdPref.set(generated)
        return generated
    }

    fun rotateDeviceId(): String {
        val generated = UUID.randomUUID().toString()
        deviceIdPref.set(generated)
        return generated
    }

    val deviceName = preferenceStore.getString(
        "sync_device_name",
        "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Device" },
    )

    val backendType = preferenceStore.getEnum("sync_backend_type", SyncBackendType.NONE)

    val autoSyncEnabled = preferenceStore.getBoolean("sync_auto_enabled", true)

    val syncWifiOnly = preferenceStore.getBoolean("sync_wifi_only", false)

    val autoSyncTrackersAfterCloudSync = preferenceStore.getBoolean("sync_auto_trackers_after_cloud", true)

    val autoPullAheadTrackers = preferenceStore.getBoolean("sync_auto_pull_ahead_trackers", false)

    val syncPortableRepos = preferenceStore.getBoolean("sync_portable_repos", true)

    /** Off until the person says yes, either when asked or in settings. */
    val communityCatalogEnabled = preferenceStore.getBoolean(COMMUNITY_CATALOG_CONSENT_KEY, false)

    // Used before the question existed, when the feature was on by default and didn't say it sends titles.
    private val legacyCommunityCatalogEnabled = preferenceStore.getBoolean("sync_community_catalog_enabled", true)

    val msyncCloudBaseUrl = preferenceStore.getString("sync_msync_cloud_base_url", DEFAULT_MSYNC_CLOUD_URL)

    val remotePrefix = preferenceStore.getString("sync_remote_prefix", DEFAULT_PREFIX)

    val accountLabel = preferenceStore.getString("sync_account_label", "")

    val lastSyncAtMs = preferenceStore.getLong("sync_last_sync_at_ms", 0L)

    val huaweiBgTipDismissed = preferenceStore.getBoolean("sync_huawei_bg_tip_dismissed", false)

    val glcSub = preferenceStore.getString("sync_glc_sub", "")
    val glcAppApiUrl = preferenceStore.getString("sync_glc_app_api_url", "")

    // WebDAV settings (used by Custom WebDAV and as GLC Drive fallback)
    val webdavUrl = preferenceStore.getString("sync_webdav_url", "")
    val webdavUsername = preferenceStore.getString("sync_webdav_username", "")

    // Custom S3-compatible settings
    val s3Endpoint = preferenceStore.getString("sync_s3_endpoint", "")
    val s3Bucket = preferenceStore.getString("sync_s3_bucket", "")
    val s3Region = preferenceStore.getString("sync_s3_region", "auto")
    val s3AccessKeyId = preferenceStore.getString("sync_s3_access_key_id", "")
    val s3PathStyle = preferenceStore.getBoolean("sync_s3_path_style", true)

    // Ephemeral OIDC PKCE state (cleared immediately on callback)
    val pendingOidcState = preferenceStore.getString("sync_oidc_pending_state", "")
    val pendingOidcVerifier = preferenceStore.getString("sync_oidc_pending_verifier", "")

    /** An "off" from before the question existed counts as an answer. An "on" doesn't. */
    fun needsCommunityCatalogAnswer(): Boolean =
        !communityCatalogEnabled.isSet() && legacyCommunityCatalogEnabled.get()

    fun dismissedSourceAssistantFingerprint(profileId: String): tachiyomi.core.common.preference.Preference<String> =
        preferenceStore.getString("sync_source_assistant_dismissed_fp_$profileId", "")

    fun dismissedPeerExtensionsFingerprint(profileId: String): tachiyomi.core.common.preference.Preference<String> =
        preferenceStore.getString("sync_peer_extensions_dismissed_fp_$profileId", "")

    companion object {
        const val COMMUNITY_CATALOG_CONSENT_KEY = "sync_community_catalog_consent"
        val DEFAULT_PREFIX: String = mihon.sync.BuildConfig.GLC_REMOTE_PREFIX
        val DEFAULT_GLC_ISSUER: String = mihon.sync.BuildConfig.GLC_OIDC_ISSUER
        val DEFAULT_GLC_PANEL_URL: String = mihon.sync.BuildConfig.GLC_PANEL_URL
        val DEFAULT_GLC_CLIENT_ID: String = mihon.sync.BuildConfig.GLC_OIDC_CLIENT_ID
        val DEFAULT_GLC_REDIRECT_URI: String = mihon.sync.BuildConfig.GLC_OIDC_REDIRECT_URI
        val IS_CUSTOM_GLC_CLIENT: Boolean = mihon.sync.BuildConfig.GLC_OIDC_IS_CUSTOM_CLIENT
        const val DEFAULT_MSYNC_CLOUD_URL: String = "https://api.komikumo.com"
    }
}
