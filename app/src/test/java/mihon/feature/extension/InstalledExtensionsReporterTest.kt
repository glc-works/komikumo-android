package mihon.feature.extension

import eu.kanade.tachiyomi.extension.model.Extension
import io.kotest.matchers.collections.shouldContainExactly
import mihon.domain.extension.model.ContentWarning
import mihon.feature.profile.ProfileAuthPolicy
import mihon.feature.profile.ProfileConfig
import org.junit.jupiter.api.Test

class InstalledExtensionsReporterTest {

    @Test
    fun `sync report leaves out telling extensions once a private profile exists`() {
        val extensions = listOf(
            loaded("ext.safe", ContentWarning.SAFE),
            loaded("ext.mixed", ContentWarning.MIXED),
            loaded("ext.nsfw", ContentWarning.NSFW),
        )
        fun report(vararg custom: ProfileConfig) = extensions
            .toSyncReport(listOf(ProfileConfig.defaultProfile()) + custom) { it == "encrypted" }
            .map { it.pkgName }

        val everything = listOf("ext.safe", "ext.mixed", "ext.nsfw")
        report() shouldContainExactly everything
        report(ProfileConfig("open", "Open")) shouldContainExactly everything

        val safeOnly = listOf("ext.safe")
        report(ProfileConfig("vault", "Vault", isNsfwVault = true)) shouldContainExactly safeOnly
        report(ProfileConfig("hidden", "Hidden", isHidden = true)) shouldContainExactly safeOnly
        report(ProfileConfig("locked", "Locked", authPolicy = ProfileAuthPolicy.APP_PIN)) shouldContainExactly safeOnly
        report(ProfileConfig("encrypted", "Encrypted")) shouldContainExactly safeOnly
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
