package mihon.feature.transfer

import android.content.Context
import android.content.Intent
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import mihon.feature.profile.ProfileConfig
import java.io.File
import mihon.i18n.fork.R as ForkR

/** Release channels installed side by side as separate packages, signed with the same key. */
enum class Channel(val packageName: String, val label: Int) {
    STABLE("id.glcode.mihonsync", ForkR.string.channel_stable),
    NIGHTLY("id.glcode.mihonsync.debug", ForkR.string.channel_nightly),
    ;

    companion object {
        fun of(packageName: String?): Channel? = entries.find { it.packageName == packageName }

        /** Null on builds that aren't a channel, like dev. */
        val current: Channel? get() = of(BuildConfig.APPLICATION_ID)
    }
}

object ChannelTransfer {
    const val ACTION_IMPORT = "id.glcode.mihonsync.action.IMPORT_CHANNEL_DATA"
    const val EXTRA_SYNC_SIGNED_IN = "sync_signed_in"
    const val IMPORT_ACTIVITY = "mihon.feature.transfer.ChannelImportActivity"

    /** Everything the backup dialog offers, tracker logins included so the target needn't sign in again. */
    val defaultOptions = BackupOptions(privateSettings = true)

    /** Empty in other profiles: their titles would land in the target's main profile. */
    fun installedTargets(context: Context, profile: ProfileConfig): List<Channel> {
        val current = Channel.current?.takeIf { profile.isDefault } ?: return emptyList()
        return Channel.entries.filter { it != current && context.isInstalled(it.packageName) }
    }

    private fun Context.isInstalled(packageName: String) =
        runCatching { packageManager.getPackageInfo(packageName, 0) }.isSuccess

    /**
     * The channel that sent an import intent, or null if the intent isn't a backup another channel granted us
     * read access to through its own FileProvider.
     */
    fun sender(
        action: String?,
        scheme: String?,
        authority: String?,
        flags: Int,
        callingPackage: String?,
        ownPackage: String,
    ): Channel? {
        val own = Channel.of(ownPackage) ?: return null
        val sender = Channel.of(callingPackage)?.takeIf { it != own } ?: return null
        return sender.takeIf {
            action == ACTION_IMPORT &&
                scheme == "content" &&
                authority == "${sender.packageName}.provider" &&
                flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        }
    }

    fun outgoingFile(context: Context) = File(context.cacheDir, "channel_transfer.tachibk")

    /**
     * A new file for one incoming backup, copied because the sender's read grant ends with the import activity.
     * Every import has its own, so it can't overwrite or delete the one a running restore reads.
     */
    fun newIncomingFile(cacheDir: File): File =
        File.createTempFile("import_", ".tachibk", incomingDir(cacheDir).apply { mkdirs() })

    fun deleteIfIncoming(cacheDir: File, path: String?) {
        val file = path?.let(::File) ?: return
        if (file.parentFile == incomingDir(cacheDir)) file.delete()
    }

    private fun incomingDir(cacheDir: File) = File(cacheDir, "channel_import")
}
