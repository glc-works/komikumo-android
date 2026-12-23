package mihon.feature.extension

import eu.kanade.tachiyomi.extension.model.Extension
import io.kotest.matchers.collections.shouldContainExactly
import mihon.domain.extension.model.ContentWarning
import mihon.feature.profile.ProfileConfig
import mihon.feature.profile.ProfileRegistry
import mihon.feature.profile.ProfileState
import org.junit.jupiter.api.Test

class InstalledExtensionsReporterTest {

    @Test
    fun `sync report leaves out telling extensions once a private profile exists`() {
        val extensions = listOf(
            loaded("ext.safe", ContentWarning.SAFE),
            loaded("ext.mixed", ContentWarning.MIXED),
            loaded("ext.nsfw", ContentWarning.NSFW),
        )
        fun report(vararg profiles: ProfileConfig) = extensions
            .toSyncReport(ProfileState(registry = ProfileRegistry(profiles = profiles.toList())))
            .map { it.pkgName }

        val default = ProfileConfig.defaultProfile()
        report(default) shouldContainExactly listOf("ext.safe", "ext.mixed", "ext.nsfw")
        report(default, ProfileConfig("p-1", "Vault", isNsfwVault = true)) shouldContainExactly listOf("ext.safe")
        report(default, ProfileConfig("p-1", "Stealth", isHidden = true)) shouldContainExactly listOf("ext.safe")
    }

    private fun loaded(pkgName: String, contentWarning: ContentWarning) = Extension.Loaded(
        name = pkgName,
        pkgName = pkgName,
        versionName = "1.1",
        versionCode = 1,
        libVersion = 1.5,
        lang = "en",
        contentWarning = contentWarning,
        isShared = true,
        signatures = listOf("key"),
        pkgFactory = null,
        sources = emptyList(),
    )
}
