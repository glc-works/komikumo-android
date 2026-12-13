package mihon.feature.sync

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import mihon.sync.config.SyncPreferences
import java.security.MessageDigest

data class ForkBuildAssessment(
    val isOfficialSignedBuild: Boolean,
    val usesDefaultOfficialClient: Boolean,
    val needsOwnOidcRegistration: Boolean,
)

/**
 * Runtime guardrail for open-source forks and self-signed builds.
 *
 * Official GLC Works releases are signed with [OFFICIAL_CERTIFICATE_SHA256] under
 * [OFFICIAL_PACKAGES], which matches `/.well-known/assetlinks.json` on `msync.glcode.id`.
 * When someone forks or self-signs this repo without registering their own OIDC client at
 * [DEVELOPER_PORTAL_URL], [assess] flags [ForkBuildAssessment.needsOwnOidcRegistration] so the UI
 * can show clear setup instructions instead of letting OAuth redirect verification fail silently.
 */
object GlcForkBuildGuard {

    const val DEVELOPER_PORTAL_URL = "https://account.glcode.id/developer"

    internal val OFFICIAL_PACKAGES = setOf(
        "id.glcode.mihonsync",
        "id.glcode.mihonsync.debug",
    )

    internal const val OFFICIAL_CERTIFICATE_SHA256 =
        "50:16:5A:84:66:F6:FF:B3:69:71:C7:A7:51:1D:E8:6E:64:BE:3D:1F:AC:4B:85:B6:1F:F5:2B:D7:A9:48:E6:55"

    fun assess(
        context: Context,
        isCustomOidcClient: Boolean = SyncPreferences.IS_CUSTOM_GLC_CLIENT,
    ): ForkBuildAssessment {
        val fingerprints = readCertificateFingerprints(context)
        return evaluate(
            packageName = context.packageName,
            certFingerprints = fingerprints,
            isCustomOidcClient = isCustomOidcClient,
        )
    }

    internal fun evaluate(
        packageName: String,
        certFingerprints: List<String>,
        isCustomOidcClient: Boolean,
    ): ForkBuildAssessment {
        val isOfficialSigned = packageName in OFFICIAL_PACKAGES &&
            certFingerprints.any { it.equals(OFFICIAL_CERTIFICATE_SHA256, ignoreCase = true) }
        val usesDefaultOfficialClient = !isCustomOidcClient
        return ForkBuildAssessment(
            isOfficialSignedBuild = isOfficialSigned,
            usesDefaultOfficialClient = usesDefaultOfficialClient,
            needsOwnOidcRegistration = usesDefaultOfficialClient && !isOfficialSigned,
        )
    }

    private fun readCertificateFingerprints(context: Context): List<String> {
        return runCatching {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, flags)
            pkgInfo.extractSha256Fingerprints()
        }.getOrDefault(emptyList())
    }

    private fun PackageInfo.extractSha256Fingerprints(): List<String> {
        val signers: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            signingInfo?.let { info ->
                if (info.hasMultipleSigners()) {
                    info.apkContentsSigners
                } else {
                    info.signingCertificateHistory
                }
            }
        } else {
            @Suppress("DEPRECATION")
            signatures
        }
        return signers?.map(::sha256ColonHex).orEmpty()
    }

    private fun sha256ColonHex(signature: Signature): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
        return digest.joinToString(":") { byte -> "%02X".format(byte.toInt() and 0xFF) }
    }
}
