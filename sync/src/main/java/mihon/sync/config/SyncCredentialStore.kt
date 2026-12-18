package mihon.sync.config

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores sync secrets (WebDAV password, GLC Drive `gld_` token, S3 secret access key, OIDC refresh token)
 * encrypted with an AES-256-GCM key held in AndroidKeyStore. Secrets are never logged or written to sync files.
 */
@Inject
@SingleIn(AppScope::class)
class SyncCredentialStore(
    context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun putSecret(key: String, value: String) {
        if (value.isEmpty()) {
            remove(key)
            return
        }
        val encoded = try {
            encrypt(value, forceRecreateKey = false)
        } catch (_: Throwable) {
            // OEM AndroidKeyStore keys can become invalidated after lockscreen or OS updates; recreate once.
            encrypt(value, forceRecreateKey = true)
        }
        prefs.edit().putString(key, encoded).apply()
    }

    fun getSecret(key: String): String? {
        val encoded = prefs.getString(key, null) ?: return null
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return null
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val ciphertext = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateSecretKey(forceRecreate = false),
                GCMParameterSpec(GCM_TAG_BITS, iv),
            )
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    fun hasSecret(key: String): Boolean = prefs.contains(key)

    fun getProfileE2eDisabledAt(profileId: String): Long? {
        val key = profileE2eDisabledAtKey(profileId)
        return if (prefs.contains(key)) prefs.getLong(key, 0L).takeIf { it > 0L } else null
    }

    fun setProfileE2eDisabledAt(profileId: String, timestampMs: Long?) {
        val key = profileE2eDisabledAtKey(profileId)
        if (timestampMs == null) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putLong(key, timestampMs).apply()
        }
    }

    fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    fun clearBackendSecrets() {
        prefs.edit()
            .remove(KEY_WEBDAV_PASSWORD)
            .remove(KEY_S3_SECRET_KEY)
            .remove(KEY_OIDC_REFRESH_TOKEN)
            .remove(KEY_OIDC_ACCESS_TOKEN)
            .apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    private fun encrypt(value: String, forceRecreateKey: Boolean): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey(forceRecreate = forceRecreateKey))
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ciphertext, Base64.NO_WRAP)
    }

    private fun getOrCreateSecretKey(forceRecreate: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (forceRecreate) {
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
        } else {
            val existing = runCatching { keyStore.getKey(KEY_ALIAS, null) as? SecretKey }.getOrNull()
            if (existing != null) return existing
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "mihon_sync_credentials"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "mihon_sync_aes_gcm_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128

        const val KEY_WEBDAV_PASSWORD = "webdav_password"
        const val KEY_S3_SECRET_KEY = "s3_secret_key"
        const val KEY_OIDC_REFRESH_TOKEN = "oidc_refresh_token"
        const val KEY_OIDC_ACCESS_TOKEN = "oidc_access_token"

        fun profileE2eKey(profileId: String): String = "profile_e2e_$profileId"
        fun profileE2eDisabledAtKey(profileId: String): String = "profile_e2e_disabled_at_$profileId"
    }
}
