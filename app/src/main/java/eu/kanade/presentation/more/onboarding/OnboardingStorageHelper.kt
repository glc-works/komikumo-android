package eu.kanade.presentation.more.onboarding

import android.content.Context
import tachiyomi.core.common.preference.Preference
import java.io.File

/**
 * Resolves and provisions a zero-permission default app storage folder so new users can skip the
 * Android SAF folder picker during onboarding while still being able to switch to a custom folder
 * anytime in Settings.
 */
internal object OnboardingStorageHelper {

    private const val APP_STORAGE_DIR_NAME = "MSync"

    fun resolveDefaultAppStorageDir(
        externalFilesDir: File?,
        internalFilesDir: File,
    ): File {
        val parent = externalFilesDir ?: internalFilesDir
        return File(parent, APP_STORAGE_DIR_NAME)
    }

    fun resolveDefaultAppStorageUri(
        externalFilesDir: File?,
        internalFilesDir: File,
    ): String {
        val path = resolveDefaultAppStorageDir(externalFilesDir, internalFilesDir).absolutePath
        return "file://$path"
    }

    fun isUsingDefaultAppStorage(
        currentUri: String,
        externalFilesDir: File?,
        internalFilesDir: File,
    ): Boolean {
        if (currentUri.isBlank()) return false
        val targetPath = resolveDefaultAppStorageDir(externalFilesDir, internalFilesDir).absolutePath
        val normalized = currentUri
            .removePrefix("file://")
            .removePrefix("file:")
            .trimEnd('/')
        return normalized == targetPath.trimEnd('/')
    }

    fun isUsingDefaultAppStorage(context: Context, currentUri: String): Boolean {
        return isUsingDefaultAppStorage(
            currentUri = currentUri,
            externalFilesDir = context.getExternalFilesDir(null),
            internalFilesDir = context.filesDir,
        )
    }

    /**
     * Ensures a writable default app storage folder exists and saves its `file://` URI into
     * [storagePref]. When [force] is `false`, an already-configured custom folder is preserved.
     */
    fun provisionDefaultAppStorage(
        externalFilesDir: File?,
        internalFilesDir: File,
        storagePref: Preference<String>,
        force: Boolean = false,
    ): File? {
        if (!force && storagePref.isSet()) {
            return null
        }
        val dir = resolveDefaultAppStorageDir(externalFilesDir, internalFilesDir)
        if (!dir.exists() && !dir.mkdirs()) {
            return null
        }
        storagePref.set("file://${dir.absolutePath}")
        return dir
    }

    fun provisionDefaultAppStorage(
        context: Context,
        storagePref: Preference<String>,
        force: Boolean = false,
    ): File? {
        return provisionDefaultAppStorage(
            externalFilesDir = context.getExternalFilesDir(null),
            internalFilesDir = context.filesDir,
            storagePref = storagePref,
            force = force,
        )
    }
}
