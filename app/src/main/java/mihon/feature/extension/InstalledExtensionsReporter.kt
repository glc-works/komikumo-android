package mihon.feature.extension

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import mihon.domain.extension.model.ContentWarning
import mihon.feature.profile.ProfileManager
import mihon.feature.profile.ProfileState
import mihon.sync.engine.InstalledExtensionsProvider
import mihon.sync.model.SyncInstalledExtension

@Inject
@ContributesBinding(AppScope::class)
class InstalledExtensionsReporter(
    private val extensionManager: Lazy<ExtensionManager>,
    private val profileManager: ProfileManager,
) : InstalledExtensionsProvider {

    override suspend fun installedExtensions(): List<SyncInstalledExtension>? {
        if (!BuildConfig.ALLOW_APK_EXTENSIONS) return null
        return extensionManager.value.getLoadedExtensions().toSyncReport(profileManager.state.value)
    }
}

/**
 * Every profile shares the installed extensions, but the report goes out with the default profile's unencrypted data.
 * So once a private profile exists, extensions that would hint at what it holds are left out.
 */
internal fun List<Extension.Loaded>.toSyncReport(profiles: ProfileState): List<SyncInstalledExtension> {
    val hasPrivateProfile = profiles.registry.profiles.any { it.isNsfwVault || it.isHidden }
    return filter { !hasPrivateProfile || it.contentWarning == ContentWarning.SAFE }
        .map { SyncInstalledExtension(pkgName = it.pkgName, name = it.name, signatures = it.signatures) }
}
