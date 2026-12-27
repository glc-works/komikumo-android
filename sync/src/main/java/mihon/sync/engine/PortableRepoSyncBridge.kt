package mihon.sync.engine

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import mihon.sync.model.SyncPortableInstalledPlugin

data class SyncedPortableRepo(
    val indexUrl: String,
    val name: String,
    val signingKeyHex: String? = null,
    val installedPlugins: List<SyncPortableInstalledPlugin> = emptyList(),
)

/**
 * Decoupled bridge allowing `:sync` to snapshot and restore profile-scoped Portable & Aidoku
 * plugin repositories without depending directly on `:app`.
 */
interface PortableRepoSyncBridge {
    suspend fun listReposForProfile(profileId: String): List<SyncedPortableRepo>
    suspend fun onRemoteRepoUpserted(profileId: String, repo: SyncedPortableRepo)
    suspend fun onRemoteRepoDeleted(profileId: String, indexUrl: String)
}

@Inject
@SingleIn(AppScope::class)
class PortableRepoSyncBridgeHolder {
    @Volatile
    private var bridge: PortableRepoSyncBridge? = null

    fun register(bridge: PortableRepoSyncBridge) {
        this.bridge = bridge
    }

    fun get(): PortableRepoSyncBridge? = bridge
}
