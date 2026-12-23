package mihon.sync.engine

import mihon.sync.model.SyncInstalledExtension

/** Lets `:sync` report the extensions loaded on this device without depending on `:app`. */
interface InstalledExtensionsProvider {
    /** Null when this build doesn't use extensions. */
    suspend fun installedExtensions(): List<SyncInstalledExtension>?
}
