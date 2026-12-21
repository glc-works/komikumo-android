package eu.kanade.presentation.more.onboarding

import eu.kanade.presentation.more.settings.screen.SettingsDataScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import java.io.File
import java.nio.file.Files

class OnboardingStorageHelperTest {

    private class FakeStringPreference(
        private val default: String,
    ) : Preference<String> {
        private val flow = MutableStateFlow(default)
        private var current: String = default
        private var written: Boolean = false

        override fun key(): String = "storage_dir"
        override fun get(): String = current
        override fun set(value: String) {
            current = value
            written = true
            flow.value = value
        }

        override fun isSet(): Boolean = written
        override fun delete() {
            current = default
            written = false
            flow.value = default
        }

        override fun defaultValue(): String = default
        override fun changes(): Flow<String> = flow
        override fun stateIn(scope: CoroutineScope): StateFlow<String> = flow
    }

    @Test
    fun `provisionDefaultAppStorage creates Komikumo folder and keeps legacy MSync compatibility`() {
        val tempRoot = Files.createTempDirectory("komikumo_onboard_test").toFile()
        try {
            val externalDir = File(tempRoot, "ext")
            val internalDir = File(tempRoot, "int")
            val pref = FakeStringPreference("file:///storage/emulated/0/Mihon")

            // 1. Fresh user -> automatically creates externalFilesDir/Komikumo
            val created = OnboardingStorageHelper.provisionDefaultAppStorage(
                externalFilesDir = externalDir,
                internalFilesDir = internalDir,
                storagePref = pref,
                force = false,
            )
            assertNotNull(created)
            assertTrue(created!!.exists() && created.isDirectory)
            assertEquals(File(externalDir, "Komikumo").absolutePath, created.absolutePath)
            assertTrue(pref.isSet())
            assertEquals("file://${created.absolutePath}", pref.get())
            assertTrue(OnboardingStorageHelper.isUsingDefaultAppStorage(pref.get(), externalDir, internalDir))

            // 1b. Legacy MSync default folder URI from existing installs is still recognized as default storage
            val legacyDefaultUri = "file://${File(externalDir, "MSync").absolutePath}"
            assertTrue(OnboardingStorageHelper.isUsingDefaultAppStorage(legacyDefaultUri, externalDir, internalDir))

            // 2. Existing custom SAF folder is preserved when force = false
            val customSafUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FKomikumo"
            pref.set(customSafUri)
            assertFalse(OnboardingStorageHelper.isUsingDefaultAppStorage(pref.get(), externalDir, internalDir))
            val skipped = OnboardingStorageHelper.provisionDefaultAppStorage(
                externalFilesDir = externalDir,
                internalFilesDir = internalDir,
                storagePref = pref,
                force = false,
            )
            assertNull(skipped)
            assertEquals(customSafUri, pref.get())

            // 3. Explicit tap on "Use automatic folder" (force = true) switches back
            val forced = OnboardingStorageHelper.provisionDefaultAppStorage(
                externalFilesDir = externalDir,
                internalFilesDir = internalDir,
                storagePref = pref,
                force = true,
            )
            assertNotNull(forced)
            assertTrue(OnboardingStorageHelper.isUsingDefaultAppStorage(pref.get(), externalDir, internalDir))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `resolveDefaultAppStorageDir falls back to internal files dir when external storage is unavailable`() {
        val tempRoot = Files.createTempDirectory("komikumo_onboard_fallback").toFile()
        try {
            val internalDir = File(tempRoot, "int")
            val resolved = OnboardingStorageHelper.resolveDefaultAppStorageDir(
                externalFilesDir = null,
                internalFilesDir = internalDir,
            )
            assertEquals(File(internalDir, "Komikumo").absolutePath, resolved.absolutePath)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `StorageStep is immediately completable and onboarding help links point to msync glcode id`() {
        assertTrue(StorageStep().isComplete)
        assertEquals("https://msync.glcode.id/docs#guide", GETTING_STARTED_URL)
        assertEquals("https://msync.glcode.id/creators", CREATORS_URL)
        assertEquals("https://msync.glcode.id/docs#migrate", SettingsDataScreen.HELP_URL)
    }

    @Test
    fun `extractSourceUrl parses plain URLs, shared messages, and add-repo deep links safely`() {
        assertEquals(
            "https://example.org/repo/index.json",
            OnboardingStorageHelper.extractSourceUrl("  https://example.org/repo/index.json  "),
        )
        assertEquals(
            "https://comics.example/opds/feed.xml",
            OnboardingStorageHelper.extractSourceUrl("Check this catalog: https://comics.example/opds/feed.xml!"),
        )
        assertEquals(
            "https://example.org/index.min.json",
            OnboardingStorageHelper.extractSourceUrl(
                "tachiyomi://add-repo?url=https%3A%2F%2Fexample.org%2Findex.min.json",
            ),
        )
        assertEquals(
            "https://example.org/feed.xml",
            OnboardingStorageHelper.extractSourceUrl(
                "msync://add-repo?url=https%3A%2F%2Fexample.org%2Ffeed.xml",
            ),
        )
        assertEquals(
            "https://example.org/komikumo-feed.xml",
            OnboardingStorageHelper.extractSourceUrl(
                "komikumo://add-repo?url=https%3A%2F%2Fexample.org%2Fkomikumo-feed.xml",
            ),
        )
        assertNull(OnboardingStorageHelper.extractSourceUrl("javascript:alert(1)"))
        assertNull(OnboardingStorageHelper.extractSourceUrl("not a url"))
        assertNull(OnboardingStorageHelper.extractSourceUrl("   "))
    }

    @Test
    fun `onboarding language options expose all 7 unique supported locales`() {
        val tags = OnboardingStorageHelper.ONBOARDING_LANGUAGE_OPTIONS.map { it.tag }
        assertEquals(listOf("en", "id", "zh-CN", "zh-TW", "ja", "ko", "ar"), tags)
        assertTrue(OnboardingStorageHelper.ONBOARDING_LANGUAGE_OPTIONS.all { it.nativeLabel.isNotBlank() })
    }
}
