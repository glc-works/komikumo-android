package mihon.sync.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import mihon.sync.crypto.SyncE2eCipher
import mihon.sync.remote.SyncRemoteStorage
import java.security.GeneralSecurityException

/** What another device needs to recreate a private profile. The PIN never leaves the device it was set on. */
@Serializable
data class PrivateProfileInfo(
    val profileId: String,
    val displayName: String,
    val isNsfwVault: Boolean = false,
    val isHidden: Boolean = false,
)

/**
 * Lets a new device find private profiles by passphrase. Each profile's [PrivateProfileInfo] is stored at
 * `profiles/<profileId>/profile.json.mse2`, encrypted with that profile's own passphrase. The web and desktop
 * apps read and write the same files.
 */
class PrivateProfileDirectory(private val storage: SyncRemoteStorage) {

    suspend fun publish(info: PrivateProfileInfo, passphrase: String) {
        val plain = json.encodeToString(PrivateProfileInfo.serializer(), info).toByteArray(Charsets.UTF_8)
        storage.putBytes(
            infoPath(info.profileId),
            SyncE2eCipher.encrypt(passphrase, plain),
            "application/octet-stream",
        )
    }

    suspend fun remove(profileId: String) = storage.delete(infoPath(profileId))

    /** Profiles that [passphrase] opens. Says nothing about the ones it doesn't open. */
    suspend fun find(passphrase: String): List<PrivateProfileInfo> = withContext(Dispatchers.IO) {
        storage.listDirectories("profiles")
            .filter(PROFILE_ID_REGEX::matches)
            .distinct()
            .mapNotNull { profileId ->
                storage.getBytes(infoPath(profileId))
                    ?.let { decode(it, passphrase) }
                    ?.takeIf { it.profileId == profileId && it.displayName.isNotBlank() }
            }
    }

    private fun decode(bytes: ByteArray, passphrase: String): PrivateProfileInfo? = try {
        json.decodeFromString(
            PrivateProfileInfo.serializer(),
            SyncE2eCipher.decrypt(passphrase, bytes).toString(Charsets.UTF_8),
        )
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: SerializationException) {
        null
    }

    private fun infoPath(profileId: String) = "profiles/$profileId/profile.json.mse2"

    companion object {
        private val PROFILE_ID_REGEX = Regex("[A-Za-z0-9_-]{3,64}")
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
