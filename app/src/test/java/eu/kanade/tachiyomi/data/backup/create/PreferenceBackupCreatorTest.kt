package eu.kanade.tachiyomi.data.backup.create

import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class PreferenceBackupCreatorTest {

    private val store = mockk<PreferenceStore> {
        every { getAll() } returns mapOf(
            "pref_theme" to "dark",
            Preference.privateKey("pref_mangasync_token") to "token",
            "sync_device_id" to "device",
            "sync_backend_type" to "GLC_DRIVE",
            "msync_profile_registry_v1" to "{}",
        )
    }
    private val creator = PreferenceBackupCreator(mockk(), store)

    @Test
    fun `leaves Cloud Sync settings and profiles out of app settings`() {
        creator.createApp(includePrivatePreferences = true).map { it.key }.toSet() shouldBe
            setOf("pref_theme", Preference.privateKey("pref_mangasync_token"))
    }

    @Test
    fun `leaves sensitive settings out unless asked`() {
        creator.createApp(includePrivatePreferences = false).map { it.key } shouldBe listOf("pref_theme")
    }
}
