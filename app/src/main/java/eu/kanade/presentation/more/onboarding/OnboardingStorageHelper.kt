package eu.kanade.presentation.more.onboarding

import android.content.Context
import tachiyomi.core.common.preference.Preference
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

internal data class OnboardingLanguageOption(
    val tag: String,
    val nativeLabel: String,
)

/**
 * Resolves and provisions a zero-permission default app storage folder so new users can skip the
 * Android SAF folder picker during onboarding while still being able to switch to a custom folder
 * anytime in Settings. Also hosts small pure onboarding helpers (language options, clipboard URL
 * extraction) so they can be verified directly by JVM unit tests.
 */
internal object OnboardingStorageHelper {

    private const val APP_STORAGE_DIR_NAME = "Komikumo"
    private const val LEGACY_APP_STORAGE_DIR_NAME = "MSync"
    private val URL_REGEX = Regex(
        pattern = """\b(?:https?|opds|webdav|tachiyomi|msync|komikumo)://[^\s<>"'`]+""",
        option = RegexOption.IGNORE_CASE,
    )
    private val TRAILING_PUNCTUATION = charArrayOf(')', ',', '.', ';', '!', '?')

    val ONBOARDING_LANGUAGE_OPTIONS: List<OnboardingLanguageOption> = listOf(
        OnboardingLanguageOption("en", "English"),
        OnboardingLanguageOption("id", "Indonesia"),
        OnboardingLanguageOption("zh-CN", "简体中文"),
        OnboardingLanguageOption("zh-TW", "繁體中文"),
        OnboardingLanguageOption("ja", "日本語"),
        OnboardingLanguageOption("ko", "한국어"),
        OnboardingLanguageOption("ar", "العربية"),
    )

    /**
     * Extracts a safe reading-source URL from pasted clipboard text (plain URL, URL inside a shared
     * message, or a `tachiyomi://` / `msync://` / `komikumo://` add-repo deep link). Returns `null` if invalid.
     */
    fun extractSourceUrl(rawText: String?): String? {
        val text = rawText?.trim().orEmpty()
        if (text.isEmpty()) return null
        val match = URL_REGEX.find(text)?.value ?: return null
        val candidate = match.trimEnd(*TRAILING_PUNCTUATION)
        val lower = candidate.lowercase()
        if (lower.startsWith("tachiyomi://") ||
            lower.startsWith("msync://") ||
            lower.startsWith("komikumo://")
        ) {
            val query = runCatching { URI(candidate).rawQuery }.getOrNull() ?: return null
            val urlParam = query
                .split('&')
                .firstOrNull { it.startsWith("url=", ignoreCase = true) }
                ?.substringAfter('=')
                ?.let { runCatching { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }.getOrNull() }
                ?.trim()
                ?: return null
            val innerLower = urlParam.lowercase()
            return urlParam.takeIf { innerLower.startsWith("https://") || innerLower.startsWith("http://") }
        }
        return candidate.takeIf {
            lower.startsWith("https://") ||
                lower.startsWith("http://") ||
                lower.startsWith("opds://") ||
                lower.startsWith("webdav://")
        }
    }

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
        val parent = externalFilesDir ?: internalFilesDir
        val currentTargetPath = File(parent, APP_STORAGE_DIR_NAME).absolutePath.trimEnd('/')
        val legacyTargetPath = File(parent, LEGACY_APP_STORAGE_DIR_NAME).absolutePath.trimEnd('/')
        val normalized = currentUri
            .removePrefix("file://")
            .removePrefix("file:")
            .trimEnd('/')
        return normalized == currentTargetPath || normalized == legacyTargetPath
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
