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
    fun `provisionDefaultAppStorage creates automatic MSync folder and respects existing custom folder`() {
        val tempRoot = Files.createTempDirectory("msync_onboard_test").toFile()
        try {
            val externalDir = File(tempRoot, "ext")
            val internalDir = File(tempRoot, "int")
            val pref = FakeStringPreference("file:///storage/emulated/0/Mihon")

            // 1. Fresh user -> automatically creates externalFilesDir/MSync
            val created = OnboardingStorageHelper.provisionDefaultAppStorage(
                externalFilesDir = externalDir,
                internalFilesDir = internalDir,
                storagePref = pref,
                force = false,
            )
            assertNotNull(created)
            assertTrue(created!!.exists() && created.isDirectory)
            assertEquals(File(externalDir, "MSync").absolutePath, created.absolutePath)
            assertTrue(pref.isSet())
            assertEquals("file://${created.absolutePath}", pref.get())
            assertTrue(OnboardingStorageHelper.isUsingDefaultAppStorage(pref.get(), externalDir, internalDir))

            // 2. Existing custom SAF folder is preserved when force = false
            val customSafUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FMSync"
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
        val tempRoot = Files.createTempDirectory("msync_onboard_fallback").toFile()
        try {
            val internalDir = File(tempRoot, "int")
            val resolved = OnboardingStorageHelper.resolveDefaultAppStorageDir(
                externalFilesDir = null,
                internalFilesDir = internalDir,
            )
            assertEquals(File(internalDir, "MSync").absolutePath, resolved.absolutePath)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `StorageStep is immediately completable and onboarding help links point to msync glcode id`() {
        assertTrue(StorageStep().isComplete)
        assertEquals("https://msync.glcode.id/docs#guide", GETTING_STARTED_URL)
        assertEquals("https://msync.glcode.id/docs#migrate", SettingsDataScreen.HELP_URL)
    }
}
