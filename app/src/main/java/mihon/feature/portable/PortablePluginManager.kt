package mihon.feature.portable

import android.content.Context
import androidx.compose.runtime.Immutable
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mihon.core.metro.AppCoroutineScope
import mihon.feature.profile.ProfileManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.preference.PreferenceStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

@Immutable
data class PortablePluginUiState(
    val activeProfileId: String = "default",
    val activeProfileName: String = "Main",
    val allowNsfw: Boolean = false,
    val repos: List<SavedPortableRepo> = emptyList(),
    val installedPlugins: List<InstalledPortablePlugin> = emptyList(),
    val isBusy: Boolean = false,
    val lastError: String? = null,
)

/**
 * Manages profile-isolated BYOR non-APK plugin repositories (signed `.msync-src.json`, WASM `.aix`,
 * OPDS 1.2/2.0 catalogs, RSS/Atom webcomic feeds, WebDAV archive directories, and Tier 4 sandboxed JS)
 * and installed portable sources.
 */
@Inject
@SingleIn(AppScope::class)
class PortablePluginManager(
    @AppCoroutineScope private val scope: CoroutineScope,
    private val context: Context,
    private val preferenceStore: PreferenceStore,
    private val profileManager: ProfileManager,
    private val networkHelper: NetworkHelper,
    private val portableRepoSyncBridgeHolder: mihon.sync.engine.PortableRepoSyncBridgeHolder,
    private val syncEventRecorder: mihon.sync.engine.SyncEventRecorder,
) {
    private val storeLock = Any()

    private val _state = MutableStateFlow(loadUiStateForActiveProfile())
    val state: StateFlow<PortablePluginUiState> = _state.asStateFlow()

    val sourcesFlow: Flow<List<HttpSource>> = _state.map { ui ->
        ui.installedPlugins
            .filter { ui.allowNsfw || !it.manifest.isNsfw }
            .map { rec ->
                when (val bundle = rec.bundle) {
                    is PluginBundle.AidokuAix -> AidokuHttpSource(
                        bundle = bundle,
                        customClient = networkHelper.client,
                        allowNsfwProvider = { profileManager.activeProfile.isNsfwVault },
                    )
                    is PluginBundle.OpdsCatalog -> OpdsHttpSource(
                        bundle = bundle,
                        customClient = networkHelper.client,
                        cacheDir = context.cacheDir,
                        allowNsfwProvider = { profileManager.activeProfile.isNsfwVault },
                    )
                    is PluginBundle.RssWebcomic -> RssWebcomicHttpSource(
                        bundle = bundle,
                        customClient = networkHelper.client,
                        allowNsfwProvider = { profileManager.activeProfile.isNsfwVault },
                    )
                    is PluginBundle.WebDavArchive -> WebDavArchiveHttpSource(
                        bundle = bundle,
                        customClient = networkHelper.client,
                        cacheDir = context.cacheDir,
                        allowNsfwProvider = { profileManager.activeProfile.isNsfwVault },
                    )
                    else -> PortableHttpSource(
                        bundle = bundle,
                        customClient = networkHelper.client,
                        allowNsfwProvider = { profileManager.activeProfile.isNsfwVault },
                    )
                }
            }
    }

    init {
        portableRepoSyncBridgeHolder.register(
            object : mihon.sync.engine.PortableRepoSyncBridge {
                override suspend fun listReposForProfile(
                    profileId: String,
                ): List<mihon.sync.engine.SyncedPortableRepo> {
                    val store = synchronized(storeLock) { readProfileStore(profileId) }
                    val emittedTombstones = mutableSetOf<String>()
                    return store.repos.mapIndexed { idx, repo ->
                        val isLast = idx == store.repos.lastIndex
                        mihon.sync.engine.SyncedPortableRepo(
                            indexUrl = repo.indexUrl,
                            name = repo.name,
                            signingKeyHex = repo.signingKeyHex.takeIf { it.isNotBlank() },
                            installedPlugins = buildSyncedPluginsForRepo(
                                store = store,
                                repo = repo,
                                emittedTombstones = emittedTombstones,
                                includeRemainingTombstones = isLast,
                            ),
                        )
                    }
                }

                override suspend fun onRemoteRepoUpserted(
                    profileId: String,
                    repo: mihon.sync.engine.SyncedPortableRepo,
                ) {
                    val exists = synchronized(storeLock) {
                        readProfileStore(profileId).repos.any { it.indexUrl == repo.indexUrl }
                    }
                    if (!exists) {
                        addAndVerifyRepo(
                            indexUrl = repo.indexUrl,
                            expectedSigningKeyHex = repo.signingKeyHex,
                            recordSyncEvent = false,
                            profileIdOverride = profileId,
                        )
                    }
                    if (repo.installedPlugins.isNotEmpty()) {
                        reconcileRemoteInstalledPlugins(
                            repoIndexUrl = repo.indexUrl,
                            remotePlugins = repo.installedPlugins,
                            profileIdOverride = profileId,
                        )
                    }
                }

                override suspend fun onRemoteRepoDeleted(profileId: String, indexUrl: String) {
                    removeRepo(
                        indexUrl = indexUrl,
                        recordSyncEvent = false,
                        profileIdOverride = profileId,
                    )
                }
            },
        )
        scope.launch {
            profileManager.state.collectLatest {
                _state.value = loadUiStateForActiveProfile()
            }
        }
    }

    private fun resolveProfileAccess(profileIdOverride: String?): Pair<String, Boolean> {
        val clean = profileIdOverride?.trim().orEmpty()
        if (clean.isEmpty()) {
            val active = profileManager.activeProfile
            return active.profileId to active.isNsfwVault
        }
        val cfg = profileManager.state.value.registry.findById(clean)
        return clean to (cfg?.isNsfwVault ?: false)
    }

    private fun refreshUiStateIfActive(targetProfileId: String) {
        if (targetProfileId == profileManager.activeProfile.profileId) {
            _state.value = loadUiStateForActiveProfile()
        }
    }

    private fun prefKeyForProfile(profileId: String): String = "msync_portable_plugins_v1_$profileId"

    private fun readProfileStore(profileId: String): PortableProfileStore {
        val raw = preferenceStore.getString(prefKeyForProfile(profileId), "").get()
        if (raw.isBlank()) return PortableProfileStore()
        return runCatching {
            PortablePluginSecurity.json.decodeFromString<PortableProfileStore>(raw)
        }.getOrDefault(PortableProfileStore())
    }

    private fun writeProfileStore(profileId: String, store: PortableProfileStore) {
        val encoded = PortablePluginSecurity.json.encodeToString(PortableProfileStore.serializer(), store)
        preferenceStore.getString(prefKeyForProfile(profileId), "").set(encoded)
    }

    private fun loadUiStateForActiveProfile(): PortablePluginUiState {
        val active = profileManager.activeProfile
        val allowNsfw = active.isNsfwVault
        val store = synchronized(storeLock) { readProfileStore(active.profileId) }
        return PortablePluginUiState(
            activeProfileId = active.profileId,
            activeProfileName = active.displayName,
            allowNsfw = allowNsfw,
            repos = store.repos.map { repo ->
                repo.copy(plugins = repo.plugins.filter { allowNsfw || !it.manifest.isNsfw })
            },
            installedPlugins = store.installedPlugins.filter { allowNsfw || !it.manifest.isNsfw },
        )
    }

    fun resolveIconModelForSource(sourceId: Long): Any? {
        val active = profileManager.activeProfile
        val store = synchronized(storeLock) { readProfileStore(active.profileId) }
        val plugin = store.installedPlugins.firstOrNull { rec ->
            (active.isNsfwVault || !rec.manifest.isNsfw) &&
                PortableHttpSource.generateSourceId(rec.manifest.pluginId, rec.manifest.lang, rec.kind) == sourceId
        } ?: return null
        return resolveIconModelForInstalled(active.profileId, plugin)
    }

    fun resolveIconModelForPackage(pkgName: String): Any? {
        if (!PortableExtensionAdapter.isPortablePkg(pkgName)) return null
        val pluginId = PortableExtensionAdapter.pluginIdFromPkg(pkgName)
        val active = profileManager.activeProfile
        val store = synchronized(storeLock) { readProfileStore(active.profileId) }
        val plugin = store.installedPlugins.firstOrNull { rec ->
            (active.isNsfwVault || !rec.manifest.isNsfw) && rec.manifest.pluginId == pluginId
        } ?: return null
        return resolveIconModelForInstalled(active.profileId, plugin)
    }

    private fun resolveIconModelForInstalled(profileId: String, plugin: InstalledPortablePlugin): Any? {
        // Lazily extract Icon.png from already-installed .aix archives if localIconPath was never cached.
        val aixBundle = plugin.bundle as? PluginBundle.AidokuAix
        if (aixBundle != null && plugin.localIconPath.isBlank()) {
            val cachedFile = iconFileFor(profileId, plugin.manifest.pluginId)
            if (cachedFile.exists() && cachedFile.length() > 0L) {
                return cachedFile
            }
            val aixFile = File(aixBundle.aixFilePath)
            if (aixFile.exists() && aixFile.isFile) {
                val pngBytes = runCatching { extractIconPngFromAixFile(aixFile) }.getOrNull()
                if (pngBytes != null && pngBytes.isNotEmpty() && pngBytes.size <= MAX_ICON_BYTES) {
                    val savedPath = writeIconBytesAtomic(profileId, plugin.manifest.pluginId, pngBytes)
                    if (savedPath.isNotEmpty()) {
                        return File(savedPath)
                    }
                }
            }
        }
        return plugin.resolvedIconModel()
    }

    fun clearError() {
        _state.update { it.copy(lastError = null) }
    }

    suspend fun addAndVerifyRepo(
        indexUrl: String,
        expectedSigningKeyHex: String? = null,
        httpClient: OkHttpClient = networkHelper.client,
        recordSyncEvent: Boolean = true,
        profileIdOverride: String? = null,
    ): Result<SavedPortableRepo> {
        val cleanUrl = indexUrl.trim()
        val (targetProfileId, allowNsfw) = resolveProfileAccess(profileIdOverride)
        val isActiveTarget = targetProfileId == profileManager.activeProfile.profileId
        if (isActiveTarget) {
            _state.update { it.copy(isBusy = true, lastError = null) }
        }
        return try {
            val (saved, autoInstalled) = withContext(Dispatchers.IO) {
                withTimeout(NETWORK_TIMEOUT_MS) {
                    resolveRepoAndAutoInstall(
                        httpClient = httpClient,
                        rawUrl = cleanUrl,
                        expectedSigningKeyHex = expectedSigningKeyHex,
                        allowNsfw = allowNsfw,
                    )
                }
            }
            synchronized(storeLock) {
                val current = readProfileStore(targetProfileId)
                val nextRepos = listOf(saved) + current.repos.filterNot { it.indexUrl == saved.indexUrl }
                writeProfileStore(targetProfileId, current.copy(repos = nextRepos))
            }
            if (autoInstalled != null) {
                persistInstalledPlugin(targetProfileId, autoInstalled)
            }
            if (recordSyncEvent) {
                syncEventRecorder.recordPortableRepoUpsert(
                    indexUrl = saved.indexUrl,
                    name = saved.name,
                    signingKeyHex = saved.signingKeyHex.takeIf { it.isNotBlank() },
                )
            }
            refreshUiStateIfActive(targetProfileId)
            Result.success(saved)
        } catch (e: CancellationException) {
            if (isActiveTarget) _state.update { it.copy(isBusy = false) }
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: e::class.simpleName ?: "Unknown error"
            if (isActiveTarget) _state.update { it.copy(isBusy = false, lastError = msg) }
            Result.failure(e)
        }
    }

    suspend fun refreshAllRepos(httpClient: OkHttpClient = networkHelper.client): Result<Int> {
        val active = profileManager.activeProfile
        val currentRepos = synchronized(storeLock) { readProfileStore(active.profileId).repos }
        if (currentRepos.isEmpty()) return Result.success(0)

        _state.update { it.copy(isBusy = true, lastError = null) }
        return try {
            val updated = mutableListOf<SavedPortableRepo>()
            val errors = mutableListOf<String>()
            withContext(Dispatchers.IO) {
                for (repo in currentRepos) {
                    try {
                        withTimeout(NETWORK_TIMEOUT_MS) {
                            val refreshed = when (repo.format) {
                                PortableRepoFormat.WEBDAV_REMOTE -> probeWebDavRepo(httpClient, repo.indexUrl).first
                                PortableRepoFormat.OPDS_FEED -> {
                                    PortablePluginSecurity.validateSelfHostedUrl(repo.indexUrl)
                                    val body = fetchTextAllowing401(httpClient, repo.indexUrl)
                                    if (body == null) {
                                        repo
                                    } else {
                                        parseOpdsRepo(repo.indexUrl, body).first
                                    }
                                }
                                PortableRepoFormat.RSS_FEED -> {
                                    PortablePluginSecurity.extractHttpsHost(repo.indexUrl)
                                    val body = fetchHttpsText(httpClient, repo.indexUrl)
                                    parseRssRepo(repo.indexUrl, body).first
                                }
                                PortableRepoFormat.AIDOKU_INDEX -> {
                                    PortablePluginSecurity.extractHttpsHost(repo.indexUrl)
                                    val body = fetchHttpsText(httpClient, repo.indexUrl)
                                    parseAidokuRepo(
                                        indexUrl = repo.indexUrl,
                                        body = body,
                                        allowNsfw = active.isNsfwVault,
                                    )
                                }
                                PortableRepoFormat.MSYNC_SIGNED -> {
                                    val host = PortablePluginSecurity.extractHttpsHost(repo.indexUrl)
                                    val body = fetchHttpsText(httpClient, repo.indexUrl)
                                    val signed = PortablePluginSecurity.json.decodeFromString<SignedPluginRepoIndex>(
                                        body,
                                    )
                                    val verified = PortablePluginSecurity.verifySignedRepoIndex(
                                        signed = signed,
                                        expectedSigningKeyHex = repo.signingKeyHex,
                                        repoAllowedHosts = listOf(host),
                                        allowNsfw = active.isNsfwVault,
                                    )
                                    SavedPortableRepo(
                                        indexUrl = repo.indexUrl,
                                        repoId = verified.repoId,
                                        name = verified.name,
                                        website = verified.website,
                                        signingKeyHex = verified.signingKeyHex,
                                        updatedAtMs = verified.updatedAtMs,
                                        plugins = verified.plugins,
                                        format = PortableRepoFormat.MSYNC_SIGNED,
                                    )
                                }
                            }
                            updated.add(refreshed)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors.add("${repo.name}: ${e.message ?: e::class.simpleName}")
                        updated.add(repo)
                    }
                }
            }
            synchronized(storeLock) {
                val current = readProfileStore(active.profileId)
                val refreshedByUrl = updated.associateBy { it.indexUrl }
                val mergedRepos = current.repos.map { existing ->
                    refreshedByUrl[existing.indexUrl] ?: existing
                }
                writeProfileStore(active.profileId, current.copy(repos = mergedRepos))
            }
            _state.value = loadUiStateForActiveProfile().copy(
                lastError = errors.takeIf { it.isNotEmpty() }?.joinToString("; "),
            )
            Result.success(updated.size - errors.size)
        } catch (e: CancellationException) {
            _state.update { it.copy(isBusy = false) }
            throw e
        }
    }

    fun removeRepo(
        indexUrl: String,
        recordSyncEvent: Boolean = true,
        profileIdOverride: String? = null,
    ) {
        val (targetProfileId, _) = resolveProfileAccess(profileIdOverride)
        val removedIconPaths = mutableListOf<String>()
        synchronized(storeLock) {
            val current = readProfileStore(targetProfileId)
            val removedRepo = current.repos.firstOrNull { it.indexUrl == indexUrl }
            val isDirectOpenSource = removedRepo != null && (
                removedRepo.format == PortableRepoFormat.OPDS_FEED ||
                    removedRepo.format == PortableRepoFormat.RSS_FEED ||
                    removedRepo.format == PortableRepoFormat.WEBDAV_REMOTE
                )
            val nextInstalled = if (isDirectOpenSource) {
                val removedIds = removedRepo.plugins.map { it.manifest.pluginId }.toSet()
                current.installedPlugins.filterNot {
                    val remove = it.repoIndexUrl == indexUrl || it.manifest.pluginId in removedIds
                    if (remove && it.localIconPath.isNotBlank()) {
                        removedIconPaths += it.localIconPath
                    }
                    remove
                }
            } else {
                current.installedPlugins
            }
            val nowMs = System.currentTimeMillis()
            val nextTombstones = if (isDirectOpenSource) {
                current.installedPluginTombstones.toMutableMap().apply {
                    for (entry in removedRepo.plugins) {
                        put(entry.manifest.pluginId, maxOf(this[entry.manifest.pluginId] ?: 0L, nowMs))
                    }
                }
            } else {
                current.installedPluginTombstones
            }
            writeProfileStore(
                targetProfileId,
                current.copy(
                    repos = current.repos.filterNot { it.indexUrl == indexUrl },
                    installedPlugins = nextInstalled,
                    installedPluginTombstones = nextTombstones,
                ),
            )
        }
        removedIconPaths.forEach { path -> runCatching { File(path).delete() } }
        if (recordSyncEvent) {
            syncEventRecorder.recordPortableRepoDelete(indexUrl)
        }
        refreshUiStateIfActive(targetProfileId)
    }

    suspend fun installFromRepoEntry(
        entry: PluginRepoEntry,
        httpClient: OkHttpClient = networkHelper.client,
        repoIndexUrl: String? = null,
        recordSyncEvent: Boolean = true,
        profileIdOverride: String? = null,
    ): Result<InstalledPortablePlugin> {
        val (targetProfileId, allowNsfw) = resolveProfileAccess(profileIdOverride)
        val isActiveTarget = targetProfileId == profileManager.activeProfile.profileId
        val resolvedRepoUrl = repoIndexUrl ?: findRepoUrlForEntry(targetProfileId, entry)
        if (isActiveTarget) {
            _state.update { it.copy(isBusy = true, lastError = null) }
        }
        return try {
            val installed = withContext(Dispatchers.IO) {
                withTimeout(NETWORK_TIMEOUT_MS) {
                    when (entry.kind) {
                        SourcePluginKind.AIDOKU_AIX -> installAidokuEntry(
                            profileId = targetProfileId,
                            allowNsfw = allowNsfw,
                            entry = entry,
                            httpClient = httpClient,
                        ).copy(
                            repoIndexUrl = resolvedRepoUrl,
                            pluginUrl = entry.pluginUrl,
                        )
                        SourcePluginKind.OPDS_CATALOG -> {
                            PortablePluginSecurity.validateSelfHostedUrl(entry.pluginUrl)
                            val body = fetchTextAllowing401(httpClient, entry.pluginUrl).orEmpty()
                            parseOpdsRepo(entry.pluginUrl, body).second.copy(
                                repoIndexUrl = resolvedRepoUrl,
                                pluginUrl = entry.pluginUrl,
                            )
                        }
                        SourcePluginKind.RSS_WEBCOMIC -> {
                            PortablePluginSecurity.extractHttpsHost(entry.pluginUrl)
                            val body = fetchHttpsText(httpClient, entry.pluginUrl)
                            parseRssRepo(entry.pluginUrl, body).second.copy(
                                repoIndexUrl = resolvedRepoUrl,
                                pluginUrl = entry.pluginUrl,
                            )
                        }
                        SourcePluginKind.WEBDAV_ARCHIVE -> {
                            PortablePluginSecurity.validateSelfHostedUrl(entry.pluginUrl)
                            probeWebDavRepo(httpClient, entry.pluginUrl).second.copy(
                                repoIndexUrl = resolvedRepoUrl,
                                pluginUrl = entry.pluginUrl,
                            )
                        }
                        else -> {
                            PortablePluginSecurity.extractHttpsHost(entry.pluginUrl)
                            val bundleJson = fetchHttpsText(httpClient, entry.pluginUrl)
                            val verified = PortablePluginSecurity.verifyPluginBundleJson(
                                bundleJson = bundleJson,
                                expectedSha256Hex = entry.sha256Hex,
                            )
                            if (verified.manifest.isNsfw && !allowNsfw) {
                                throw PortablePluginException.NsfwBlocked(verified.manifest.pluginId)
                            }
                            val resolvedIconUrl = sanitizePublicHttpsIconUrl(entry.iconUrl)
                                ?: sanitizePublicHttpsIconUrl(verified.manifest.iconUrl)
                                ?: ""
                            InstalledPortablePlugin(
                                manifest = verified.manifest,
                                kind = verified.kind,
                                sha256Hex = verified.sha256Hex,
                                bundle = verified.bundle,
                                installedAtMs = System.currentTimeMillis(),
                                repoIndexUrl = resolvedRepoUrl,
                                pluginUrl = entry.pluginUrl,
                                iconUrl = resolvedIconUrl,
                            )
                        }
                    }
                }
            }
            persistInstalledPlugin(targetProfileId, installed)
            if (recordSyncEvent && resolvedRepoUrl != null) {
                emitRepoSyncUpsert(targetProfileId, resolvedRepoUrl)
            }
            refreshUiStateIfActive(targetProfileId)
            Result.success(installed)
        } catch (e: CancellationException) {
            if (isActiveTarget) _state.update { it.copy(isBusy = false) }
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: e::class.simpleName ?: "Unknown error"
            if (isActiveTarget) _state.update { it.copy(isBusy = false, lastError = msg) }
            Result.failure(e)
        }
    }

    fun importLocalBundleJson(rawJson: String): Result<InstalledPortablePlugin> {
        val active = profileManager.activeProfile
        return try {
            val verified = PortablePluginSecurity.verifyPluginBundleJson(rawJson, expectedSha256Hex = null)
            if (verified.manifest.isNsfw && !active.isNsfwVault) {
                throw PortablePluginException.NsfwBlocked(verified.manifest.pluginId)
            }
            val installed = InstalledPortablePlugin(
                manifest = verified.manifest,
                kind = verified.kind,
                sha256Hex = verified.sha256Hex,
                bundle = verified.bundle,
                installedAtMs = System.currentTimeMillis(),
                iconUrl = sanitizePublicHttpsIconUrl(verified.manifest.iconUrl).orEmpty(),
            )
            persistInstalledPlugin(active.profileId, installed)
            _state.value = loadUiStateForActiveProfile()
            Result.success(installed)
        } catch (e: Exception) {
            val msg = e.message ?: e::class.simpleName ?: "Unknown error"
            _state.update { it.copy(lastError = msg) }
            Result.failure(e)
        }
    }

    fun uninstallPlugin(
        pluginId: String,
        recordSyncEvent: Boolean = true,
        tombstoneAtMs: Long = System.currentTimeMillis(),
        profileIdOverride: String? = null,
    ) {
        val (targetProfileId, _) = resolveProfileAccess(profileIdOverride)
        var removedAixPath: String? = null
        var removedIconPath: String? = null
        var targetRepoUrl: String? = null
        synchronized(storeLock) {
            val current = readProfileStore(targetProfileId)
            val removed = current.installedPlugins.firstOrNull { it.manifest.pluginId == pluginId }
            removedAixPath = (removed?.bundle as? PluginBundle.AidokuAix)?.aixFilePath
            removedIconPath = removed?.localIconPath?.takeIf { it.isNotBlank() }
            targetRepoUrl = removed?.repoIndexUrl
                ?: current.repos.firstOrNull { r -> r.plugins.any { it.manifest.pluginId == pluginId } }?.indexUrl
                ?: current.repos.firstOrNull()?.indexUrl
            val nextTombstones = current.installedPluginTombstones.toMutableMap().apply {
                put(pluginId, maxOf(this[pluginId] ?: 0L, tombstoneAtMs))
            }
            writeProfileStore(
                targetProfileId,
                current.copy(
                    installedPlugins = current.installedPlugins.filterNot { it.manifest.pluginId == pluginId },
                    installedPluginTombstones = nextTombstones,
                ),
            )
        }
        removedAixPath?.let { path ->
            runCatching { File(path).delete() }
        }
        removedIconPath?.let { path ->
            runCatching { File(path).delete() }
        }
        val repoUrl = targetRepoUrl
        if (recordSyncEvent && repoUrl != null) {
            emitRepoSyncUpsert(targetProfileId, repoUrl)
        }
        refreshUiStateIfActive(targetProfileId)
    }

    /**
     * Reconciles remote installed-plugin states against the target profile's verified repository
     * index using LWW timestamps, strict SHA-256 verification, and NSFW vault isolation.
     */
    internal suspend fun reconcileRemoteInstalledPlugins(
        repoIndexUrl: String,
        remotePlugins: List<mihon.sync.model.SyncPortableInstalledPlugin>,
        httpClient: OkHttpClient = networkHelper.client,
        profileIdOverride: String? = null,
    ): Int {
        val (targetProfileId, allowNsfw) = resolveProfileAccess(profileIdOverride)
        var applied = 0
        for (remote in remotePlugins) {
            val pid = remote.pluginId.trim()
            if (pid.isEmpty()) continue
            val remoteTs = maxOf(remote.updatedAtMs, remote.installedAtMs)

            if (remote.deleted) {
                var shouldUninstall = false
                synchronized(storeLock) {
                    val store = readProfileStore(targetProfileId)
                    val localInstalled = store.installedPlugins.firstOrNull { it.manifest.pluginId == pid }
                    val localTombstone = store.installedPluginTombstones[pid] ?: 0L
                    if (remoteTs > localTombstone) {
                        val nextTombstones = store.installedPluginTombstones.toMutableMap().apply {
                            put(pid, remoteTs)
                        }
                        writeProfileStore(targetProfileId, store.copy(installedPluginTombstones = nextTombstones))
                    }
                    if (localInstalled != null && remoteTs >= localInstalled.installedAtMs) {
                        shouldUninstall = true
                    }
                }
                if (shouldUninstall) {
                    uninstallPlugin(
                        pluginId = pid,
                        recordSyncEvent = false,
                        tombstoneAtMs = remoteTs,
                        profileIdOverride = targetProfileId,
                    )
                    applied += 1
                }
                continue
            }

            if (remote.isNsfw && !allowNsfw) continue

            val snapshot = synchronized(storeLock) { readProfileStore(targetProfileId) }
            val localTombstone = snapshot.installedPluginTombstones[pid] ?: 0L
            if (localTombstone > remoteTs) continue

            // Security anchor: only auto-install plugins listed in the locally verified repository index.
            val verifiedRepo = snapshot.repos.firstOrNull { it.indexUrl == repoIndexUrl } ?: continue
            val repoEntry = verifiedRepo.plugins.firstOrNull { it.manifest.pluginId == pid } ?: continue
            if (repoEntry.manifest.isNsfw && !allowNsfw) continue

            val expectedSha = repoEntry.sha256Hex.ifBlank { remote.sha256Hex.orEmpty() }
            val existing = snapshot.installedPlugins.firstOrNull { it.manifest.pluginId == pid }
            val alreadyUpToDate = existing != null && (
                (expectedSha.isNotBlank() && existing.sha256Hex.equals(expectedSha, ignoreCase = true)) ||
                    (expectedSha.isBlank() && existing.installedAtMs >= remoteTs)
                )
            if (alreadyUpToDate) continue

            val result = installFromRepoEntry(
                entry = if (expectedSha.isNotBlank() && repoEntry.sha256Hex.isBlank()) {
                    repoEntry.copy(sha256Hex = expectedSha)
                } else {
                    repoEntry
                },
                httpClient = httpClient,
                repoIndexUrl = repoIndexUrl,
                recordSyncEvent = false,
                profileIdOverride = targetProfileId,
            )
            if (result.isSuccess) {
                applied += 1
            }
        }
        return applied
    }

    private fun findRepoUrlForEntry(profileId: String, entry: PluginRepoEntry): String? {
        val store = synchronized(storeLock) { readProfileStore(profileId) }
        return store.repos.firstOrNull { repo ->
            repo.plugins.any { it.manifest.pluginId == entry.manifest.pluginId }
        }?.indexUrl
    }

    private fun buildSyncedPluginsForRepo(
        store: PortableProfileStore,
        repo: SavedPortableRepo,
        emittedTombstones: MutableSet<String>,
        includeRemainingTombstones: Boolean,
    ): List<mihon.sync.model.SyncPortableInstalledPlugin> {
        val repoEntryById = repo.plugins.associateBy { it.manifest.pluginId }
        val result = mutableListOf<mihon.sync.model.SyncPortableInstalledPlugin>()
        for (installed in store.installedPlugins) {
            val pid = installed.manifest.pluginId
            val belongsHere = installed.repoIndexUrl == repo.indexUrl ||
                (installed.repoIndexUrl == null && repoEntryById.containsKey(pid))
            if (!belongsHere) continue
            val matched = repoEntryById[pid]
            result += mihon.sync.model.SyncPortableInstalledPlugin(
                pluginId = pid,
                name = installed.manifest.name.ifBlank { pid },
                repoIndexUrl = repo.indexUrl,
                pluginUrl = installed.pluginUrl ?: matched?.pluginUrl,
                sha256Hex = installed.sha256Hex.ifBlank { matched?.sha256Hex.orEmpty() }
                    .lowercase()
                    .takeIf { it.isNotBlank() },
                isNsfw = installed.manifest.isNsfw,
                installedAtMs = installed.installedAtMs,
                updatedAtMs = installed.installedAtMs,
                deleted = false,
            )
        }
        for ((pid, deletedAt) in store.installedPluginTombstones) {
            if (pid in emittedTombstones) continue
            if (repoEntryById.containsKey(pid) || includeRemainingTombstones) {
                emittedTombstones += pid
                result += mihon.sync.model.SyncPortableInstalledPlugin(
                    pluginId = pid,
                    repoIndexUrl = repo.indexUrl,
                    updatedAtMs = deletedAt,
                    deleted = true,
                )
            }
        }
        return result
    }

    private fun emitRepoSyncUpsert(profileId: String, repoIndexUrl: String) {
        val store = synchronized(storeLock) { readProfileStore(profileId) }
        val repo = store.repos.firstOrNull { it.indexUrl == repoIndexUrl } ?: return
        val syncedPlugins = buildSyncedPluginsForRepo(
            store = store,
            repo = repo,
            emittedTombstones = mutableSetOf(),
            includeRemainingTombstones = true,
        )
        syncEventRecorder.recordPortableRepoUpsert(
            indexUrl = repo.indexUrl,
            name = repo.name,
            signingKeyHex = repo.signingKeyHex.takeIf { it.isNotBlank() },
            installedPlugins = syncedPlugins,
        )
    }

    private fun installAidokuEntry(
        profileId: String,
        allowNsfw: Boolean,
        entry: PluginRepoEntry,
        httpClient: OkHttpClient,
    ): InstalledPortablePlugin {
        val downloadHost = PortablePluginSecurity.extractHttpsHost(entry.pluginUrl)
        val aixBytes = fetchHttpsBytes(httpClient, entry.pluginUrl, MAX_AIX_BYTES)
        val actualSha256 = PortablePluginSecurity.sha256Hex(aixBytes)
        val expectedSha = entry.sha256Hex.trim().lowercase()
        if (expectedSha.isNotEmpty() && actualSha256 != expectedSha) {
            throw PortablePluginException.SignatureInvalid("SHA-256 mismatch for ${entry.manifest.pluginId}")
        }
        val aixBase64 = Base64.getEncoder().encodeToString(aixBytes)
        val info = RustCoreBridge.inspectAidokuAix(aixBase64)
        val isNsfw = info.isNsfw || entry.manifest.isNsfw
        if (isNsfw && !allowNsfw) {
            throw PortablePluginException.NsfwBlocked(info.id)
        }

        val aixDir = File(context.filesDir, "portable_aix/${safePathSegment(profileId)}").apply {
            mkdirs()
        }
        val targetFile = File(aixDir, "${safePathSegment(info.id)}.aix")
        val tmpFile = File(aixDir, "${safePathSegment(info.id)}.aix.part")
        tmpFile.writeBytes(aixBytes)
        if (!tmpFile.renameTo(targetFile)) {
            targetFile.writeBytes(aixBytes)
            tmpFile.delete()
        }

        val pngBytes = info.iconPngBase64
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() && it.size <= MAX_ICON_BYTES }
            ?: runCatching { extractIconPngFromAixBytes(aixBytes) }.getOrNull()
        val localIconPath = if (pngBytes != null && pngBytes.isNotEmpty() && pngBytes.size <= MAX_ICON_BYTES) {
            writeIconBytesAtomic(profileId, info.id, pngBytes)
        } else {
            ""
        }

        val resolvedBaseUrl = info.baseUrl?.takeIf { it.startsWith("https://") }
            ?: entry.manifest.allowedHosts.firstOrNull()?.let { "https://$it" }
            ?: "https://$downloadHost"
        val allowedHosts = buildList {
            info.baseUrl?.let { raw ->
                runCatching { PortablePluginSecurity.extractHttpsHost(raw) }.getOrNull()?.let(::add)
            }
            addAll(entry.manifest.allowedHosts)
            if (isEmpty()) add(downloadHost)
        }.distinct()

        // Preserve existing installed lang on Aidoku updates so source.id does not shift and orphan library manga.
        val existingLang = synchronized(storeLock) {
            readProfileStore(profileId).installedPlugins
                .firstOrNull { it.manifest.pluginId == info.id }
                ?.manifest
                ?.lang
                ?.takeIf { it.isNotBlank() }
        }
        val lang = existingLang ?: normalizeAidokuLang(info.languages)
        val versionNum = info.version.coerceAtLeast(entry.aidokuVersion).coerceAtLeast(1)
        val safeIconUrl = sanitizePublicHttpsIconUrl(entry.iconUrl).orEmpty()
        val manifest = SourcePluginManifest(
            pluginId = info.id,
            name = info.name.ifBlank { entry.manifest.name },
            lang = lang,
            version = "v$versionNum",
            isNsfw = isNsfw,
            allowedHosts = allowedHosts,
            iconUrl = safeIconUrl.takeIf { it.isNotEmpty() },
        )
        val bundle = PluginBundle.AidokuAix(
            manifest = manifest,
            baseUrl = resolvedBaseUrl,
            aixFilePath = targetFile.absolutePath,
            sourceVersion = versionNum,
            iconUrl = safeIconUrl,
        )
        return InstalledPortablePlugin(
            manifest = manifest,
            kind = SourcePluginKind.AIDOKU_AIX,
            sha256Hex = PortablePluginSecurity.sha256Hex(aixBytes),
            bundle = bundle,
            installedAtMs = System.currentTimeMillis(),
            iconUrl = safeIconUrl,
            localIconPath = localIconPath,
        )
    }

    internal fun resolveRepoAndAutoInstall(
        httpClient: OkHttpClient,
        rawUrl: String,
        expectedSigningKeyHex: String?,
        allowNsfw: Boolean,
    ): Pair<SavedPortableRepo, InstalledPortablePlugin?> {
        val lower = rawUrl.lowercase()
        val isExplicitWebDav = lower.startsWith("webdavs://") ||
            lower.startsWith("davs://") ||
            lower.startsWith("webdav://") ||
            lower.startsWith("dav://")
        val cleanUrl = when {
            lower.startsWith("webdavs://") -> "https://" + rawUrl.substring("webdavs://".length)
            lower.startsWith("davs://") -> "https://" + rawUrl.substring("davs://".length)
            lower.startsWith("webdav://") -> "http://" + rawUrl.substring("webdav://".length)
            lower.startsWith("dav://") -> "http://" + rawUrl.substring("dav://".length)
            else -> rawUrl
        }
        val isHttpLan = cleanUrl.startsWith("http://")
        if (isExplicitWebDav || isHttpLan) {
            PortablePluginSecurity.validateSelfHostedUrl(cleanUrl)
        } else {
            PortablePluginSecurity.extractHttpsHost(cleanUrl)
        }

        if (isExplicitWebDav) {
            return probeWebDavRepo(httpClient, cleanUrl)
        }

        val candidates = if (isHttpLan) listOf(cleanUrl) else buildRepoUrlCandidates(cleanUrl)
        var lastError: Exception? = null
        var saw401OnOpds = false
        for (candidate in candidates) {
            try {
                if (isHttpLan) {
                    PortablePluginSecurity.validateSelfHostedUrl(candidate)
                } else {
                    PortablePluginSecurity.extractHttpsHost(candidate)
                }
                val body = fetchTextAllowing401(httpClient, candidate)
                if (body == null) {
                    // HTTP 401 on an OPDS path -> allow onboarding so user can configure auth in Source Settings
                    if (looksLikeOpdsUrl(candidate)) {
                        saw401OnOpds = true
                        return parseOpdsRepo(candidate, "")
                    }
                    throw IllegalStateException("HTTP 401 while fetching $candidate")
                }
                return parseRepoAuto(
                    resolvedUrl = candidate,
                    body = body,
                    expectedSigningKeyHex = expectedSigningKeyHex,
                    allowNsfw = allowNsfw,
                    isHttpLan = isHttpLan,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }

        // Fallback probe for WebDAV archive directories (Nextcloud, OwnCloud, GLC Drive, LAN NAS, etc.)
        val davAttempt = runCatching { probeWebDavRepo(httpClient, cleanUrl) }
        if (davAttempt.isSuccess) {
            return davAttempt.getOrThrow()
        }

        if (saw401OnOpds) {
            return parseOpdsRepo(cleanUrl, "")
        }

        throw lastError ?: IllegalStateException("Unable to fetch repository or feed from $cleanUrl")
    }

    private fun looksLikeOpdsUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/opds") || lower.endsWith(".opds") || lower.endsWith(".atom")
    }

    private fun buildRepoUrlCandidates(cleanUrl: String): List<String> {
        val lower = cleanUrl.lowercase()
        if (lower.endsWith(".json")) {
            return listOf(cleanUrl)
        }
        val base = cleanUrl.trimEnd('/')
        val looksLikeDirectFeed = lower.endsWith(".xml") ||
            lower.endsWith(".atom") ||
            lower.endsWith(".rss") ||
            lower.endsWith(".opds") ||
            lower.contains("/opds") ||
            lower.contains("/feed") ||
            lower.contains("/rss")
        return if (looksLikeDirectFeed) {
            listOf(cleanUrl, "$base/index.min.json", "$base/index.json")
        } else {
            listOf("$base/index.min.json", "$base/index.json", cleanUrl)
        }
    }

    private fun parseRepoAuto(
        resolvedUrl: String,
        body: String,
        expectedSigningKeyHex: String?,
        allowNsfw: Boolean,
        isHttpLan: Boolean = false,
    ): Pair<SavedPortableRepo, InstalledPortablePlugin?> {
        if (OpenFormatParsers.isOpdsJson(body) || OpenFormatParsers.isOpdsXml(body)) {
            return parseOpdsRepo(resolvedUrl, body)
        }
        if (isHttpLan) {
            throw PortablePluginException.InsecureScheme(resolvedUrl)
        }

        val repoHost = PortablePluginSecurity.extractHttpsHost(resolvedUrl)
        val signedAttempt = runCatching {
            val signed = PortablePluginSecurity.json.decodeFromString<SignedPluginRepoIndex>(body)
            val verified = PortablePluginSecurity.verifySignedRepoIndex(
                signed = signed,
                expectedSigningKeyHex = expectedSigningKeyHex,
                repoAllowedHosts = listOf(repoHost),
                allowNsfw = allowNsfw,
            )
            SavedPortableRepo(
                indexUrl = resolvedUrl,
                repoId = verified.repoId,
                name = verified.name,
                website = verified.website,
                signingKeyHex = verified.signingKeyHex,
                updatedAtMs = verified.updatedAtMs,
                plugins = verified.plugins,
                format = PortableRepoFormat.MSYNC_SIGNED,
            )
        }
        if (signedAttempt.isSuccess) {
            return signedAttempt.getOrThrow() to null
        }

        if (OpenFormatParsers.isRssOrAtomFeed(body)) {
            return parseRssRepo(resolvedUrl, body)
        }

        return parseAidokuRepo(
            indexUrl = resolvedUrl,
            body = body,
            allowNsfw = allowNsfw,
        ) to null
    }

    internal fun parseOpdsRepo(
        feedUrl: String,
        body: String,
    ): Pair<SavedPortableRepo, InstalledPortablePlugin> {
        val host = PortablePluginSecurity.validateSelfHostedUrl(feedUrl)
        val parsed = if (body.isBlank()) {
            OpdsFeedResult(title = host)
        } else {
            OpenFormatParsers.parseOpdsFeed(body, feedUrl)
        }
        val slug = PortablePluginSecurity.sha256Hex(feedUrl.toByteArray(Charsets.UTF_8)).take(12)
        val pluginId = "opds.${safePathSegment(host)}.$slug"
        val title = parsed.title.ifBlank { host }
        val manifest = SourcePluginManifest(
            pluginId = pluginId,
            name = title,
            lang = "all",
            version = "1.0",
            isNsfw = false,
            allowedHosts = listOf(host),
        )
        val bundle = PluginBundle.OpdsCatalog(
            manifest = manifest,
            feedUrl = feedUrl,
            title = title,
            searchTemplate = parsed.searchTemplate,
        )
        val sha = PortablePluginSecurity.sha256Hex(feedUrl.toByteArray(Charsets.UTF_8))
        val entry = PluginRepoEntry(
            manifest = manifest,
            kind = SourcePluginKind.OPDS_CATALOG,
            pluginUrl = feedUrl,
            sha256Hex = sha,
        )
        val repo = SavedPortableRepo(
            indexUrl = feedUrl,
            repoId = "opds:$slug",
            name = "$title (OPDS)",
            website = PortablePluginParser.inferOrigin(feedUrl) ?: feedUrl,
            signingKeyHex = "opds-open",
            updatedAtMs = System.currentTimeMillis(),
            plugins = listOf(entry),
            format = PortableRepoFormat.OPDS_FEED,
        )
        val installed = InstalledPortablePlugin(
            manifest = manifest,
            kind = SourcePluginKind.OPDS_CATALOG,
            sha256Hex = sha,
            bundle = bundle,
            installedAtMs = System.currentTimeMillis(),
            repoIndexUrl = feedUrl,
            pluginUrl = feedUrl,
        )
        return repo to installed
    }

    internal fun parseRssRepo(
        feedUrl: String,
        body: String,
    ): Pair<SavedPortableRepo, InstalledPortablePlugin> {
        val host = PortablePluginSecurity.extractHttpsHost(feedUrl)
        val parsed = OpenFormatParsers.parseRssOrAtomFeed(body, feedUrl)
        val slug = PortablePluginSecurity.sha256Hex(feedUrl.toByteArray(Charsets.UTF_8)).take(12)
        val pluginId = "rss.${safePathSegment(host)}.$slug"
        val title = parsed.title.ifBlank { host }
        val siteHost = parsed.siteUrl?.let { runCatching { PortablePluginSecurity.extractHttpsHost(it) }.getOrNull() }
        val allowedHosts = listOfNotNull(host, siteHost).distinct()
        val safeIconUrl = sanitizePublicHttpsIconUrl(parsed.iconUrl)
        val manifest = SourcePluginManifest(
            pluginId = pluginId,
            name = title,
            lang = "all",
            version = "1.0",
            isNsfw = false,
            allowedHosts = allowedHosts,
            iconUrl = safeIconUrl,
        )
        val bundle = PluginBundle.RssWebcomic(
            manifest = manifest,
            feedUrl = feedUrl,
            title = title,
            siteUrl = parsed.siteUrl,
        )
        val sha = PortablePluginSecurity.sha256Hex(feedUrl.toByteArray(Charsets.UTF_8))
        val entry = PluginRepoEntry(
            manifest = manifest,
            kind = SourcePluginKind.RSS_WEBCOMIC,
            pluginUrl = feedUrl,
            sha256Hex = sha,
            iconUrl = safeIconUrl.orEmpty(),
        )
        val repo = SavedPortableRepo(
            indexUrl = feedUrl,
            repoId = "rss:$slug",
            name = "$title (RSS)",
            website = parsed.siteUrl ?: feedUrl,
            signingKeyHex = "rss-open",
            updatedAtMs = System.currentTimeMillis(),
            plugins = listOf(entry),
            format = PortableRepoFormat.RSS_FEED,
        )
        val installed = InstalledPortablePlugin(
            manifest = manifest,
            kind = SourcePluginKind.RSS_WEBCOMIC,
            sha256Hex = sha,
            bundle = bundle,
            installedAtMs = System.currentTimeMillis(),
            repoIndexUrl = feedUrl,
            pluginUrl = feedUrl,
            iconUrl = safeIconUrl.orEmpty(),
        )
        return repo to installed
    }

    internal fun probeWebDavRepo(
        httpClient: OkHttpClient,
        baseUrl: String,
    ): Pair<SavedPortableRepo, InstalledPortablePlugin> {
        val host = PortablePluginSecurity.validateSelfHostedUrl(baseUrl)
        val cleanUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        val propfindXml = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:displayname/></d:prop></d:propfind>"""
        val req = Request.Builder()
            .url(cleanUrl)
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .method("PROPFIND", propfindXml.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        val body = httpClient.newCall(req).execute().use { resp ->
            // Allow 401 so private WebDAV servers can still be added and configured with credentials in Source Settings
            if (resp.code == 401) {
                ""
            } else if (!resp.isSuccessful && resp.code != 207) {
                throw IllegalStateException("WebDAV PROPFIND failed with HTTP ${resp.code}")
            } else {
                resp.body.string()
            }
        }
        if (body.isNotEmpty() && !OpenFormatParsers.isWebDavMultistatus(body)) {
            throw IllegalStateException("Endpoint did not return a WebDAV multistatus response")
        }
        val slug = PortablePluginSecurity.sha256Hex(cleanUrl.toByteArray(Charsets.UTF_8)).take(12)
        val pluginId = "webdav.${safePathSegment(host)}.$slug"
        val title = cleanUrl.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() && it != host }
            ?.let { "$host / $it" }
            ?: host
        val manifest = SourcePluginManifest(
            pluginId = pluginId,
            name = title,
            lang = "all",
            version = "1.0",
            isNsfw = false,
            allowedHosts = listOf(host),
        )
        val bundle = PluginBundle.WebDavArchive(
            manifest = manifest,
            baseUrl = cleanUrl,
            title = title,
        )
        val sha = PortablePluginSecurity.sha256Hex(cleanUrl.toByteArray(Charsets.UTF_8))
        val entry = PluginRepoEntry(
            manifest = manifest,
            kind = SourcePluginKind.WEBDAV_ARCHIVE,
            pluginUrl = cleanUrl,
            sha256Hex = sha,
        )
        val repo = SavedPortableRepo(
            indexUrl = cleanUrl,
            repoId = "webdav:$slug",
            name = "$title (WebDAV)",
            website = cleanUrl,
            signingKeyHex = "webdav-open",
            updatedAtMs = System.currentTimeMillis(),
            plugins = listOf(entry),
            format = PortableRepoFormat.WEBDAV_REMOTE,
        )
        val installed = InstalledPortablePlugin(
            manifest = manifest,
            kind = SourcePluginKind.WEBDAV_ARCHIVE,
            sha256Hex = sha,
            bundle = bundle,
            installedAtMs = System.currentTimeMillis(),
            repoIndexUrl = cleanUrl,
            pluginUrl = cleanUrl,
        )
        return repo to installed
    }

    private fun parseAidokuRepo(
        indexUrl: String,
        body: String,
        allowNsfw: Boolean,
    ): SavedPortableRepo {
        val summary = RustCoreBridge.parseAidokuRepoIndex(body, indexUrl, allowNsfw)
        val repoHost = PortablePluginSecurity.extractHttpsHost(indexUrl)
        val entries = summary.sources.map { src ->
            val downloadHost = runCatching { PortablePluginSecurity.extractHttpsHost(src.downloadUrl) }
                .getOrDefault(repoHost)
            val baseHost = src.baseUrl?.let { raw ->
                runCatching { PortablePluginSecurity.extractHttpsHost(raw) }.getOrNull()
            }
            val hosts = listOfNotNull(baseHost, downloadHost).distinct()
            val lang = normalizeAidokuLang(src.languages)
            val safeIconUrl = sanitizePublicHttpsIconUrl(src.iconUrl).orEmpty()
            val manifest = SourcePluginManifest(
                pluginId = src.id,
                name = src.name,
                lang = lang,
                version = "v${src.version.coerceAtLeast(1)}",
                isNsfw = src.isNsfw,
                allowedHosts = hosts,
                iconUrl = safeIconUrl.takeIf { it.isNotEmpty() },
            )
            PluginRepoEntry(
                manifest = manifest,
                kind = SourcePluginKind.AIDOKU_AIX,
                pluginUrl = src.downloadUrl,
                sha256Hex = "",
                iconUrl = safeIconUrl,
                aidokuVersion = src.version.coerceAtLeast(1),
            )
        }
        val website = indexUrl.substringBeforeLast('/', missingDelimiterValue = indexUrl)
        return SavedPortableRepo(
            indexUrl = indexUrl,
            repoId = "aidoku:${safePathSegment(repoHost)}",
            name = summary.name.ifBlank { repoHost },
            website = website,
            signingKeyHex = "aidoku-wasm",
            updatedAtMs = System.currentTimeMillis(),
            plugins = entries,
            format = PortableRepoFormat.AIDOKU_INDEX,
        )
    }

    private fun normalizeAidokuLang(languages: List<String>): String {
        val cleaned = languages.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty() || cleaned.size > 1) return "all"
        val only = cleaned.first()
        return if (only == "multi" || only == "all") "all" else only
    }

    private fun safePathSegment(raw: String): String {
        return raw.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }
    }

    private fun iconFileFor(profileId: String, pluginId: String): File {
        val dir = File(context.filesDir, "portable_icons/${safePathSegment(profileId)}")
        return File(dir, "${safePathSegment(pluginId)}.png")
    }

    private fun writeIconBytesAtomic(profileId: String, pluginId: String, bytes: ByteArray): String {
        return runCatching {
            val target = iconFileFor(profileId, pluginId)
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.part")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
            target.absolutePath
        }.getOrDefault("")
    }

    private fun extractIconPngFromAixBytes(aixBytes: ByteArray): ByteArray? {
        java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(aixBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val normalized = entry.name.trimStart('/').replace('\\', '/').lowercase()
                if (!entry.isDirectory && (normalized == "payload/icon.png" || normalized == "icon.png")) {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (true) {
                        val read = zis.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_ICON_BYTES) return null
                        out.write(buf, 0, read)
                    }
                    return out.toByteArray().takeIf { it.isNotEmpty() }
                }
            }
        }
        return null
    }

    private fun extractIconPngFromAixFile(aixFile: File): ByteArray? {
        java.util.zip.ZipFile(aixFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val normalized = entry.name.trimStart('/').replace('\\', '/').lowercase()
                if (!entry.isDirectory && (normalized == "payload/icon.png" || normalized == "icon.png")) {
                    if (entry.size > MAX_ICON_BYTES) return null
                    zip.getInputStream(entry).use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        var total = 0
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_ICON_BYTES) return null
                            out.write(buf, 0, read)
                        }
                        return out.toByteArray().takeIf { it.isNotEmpty() }
                    }
                }
            }
        }
        return null
    }

    private fun persistInstalledPlugin(profileId: String, plugin: InstalledPortablePlugin) {
        synchronized(storeLock) {
            val current = readProfileStore(profileId)
            val next = listOf(plugin) + current.installedPlugins.filterNot {
                it.manifest.pluginId == plugin.manifest.pluginId
            }
            val nextTombstones = current.installedPluginTombstones - plugin.manifest.pluginId
            writeProfileStore(
                profileId,
                current.copy(
                    installedPlugins = next,
                    installedPluginTombstones = nextTombstones,
                ),
            )
        }
    }

    private fun fetchHttpsText(httpClient: OkHttpClient, url: String): String {
        val request = Request.Builder()
            .url(url)
            .header(
                "Accept",
                "application/json, application/opds+json, application/atom+xml, application/rss+xml, application/xml, text/xml, */*",
            )
            .get()
            .build()
        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} while fetching $url")
            }
            return resp.body.string()
        }
    }

    /**
     * Fetches text like [fetchHttpsText], returning `null` on HTTP 401 so password-protected
     * self-hosted OPDS servers can still be onboarded and configured in Source Settings.
     */
    private fun fetchTextAllowing401(httpClient: OkHttpClient, url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header(
                "Accept",
                "application/json, application/opds+json, application/atom+xml, application/rss+xml, application/xml, text/xml, */*",
            )
            .get()
            .build()
        httpClient.newCall(request).execute().use { resp ->
            if (resp.code == 401) return null
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} while fetching $url")
            }
            return resp.body.string()
        }
    }

    private fun fetchHttpsBytes(httpClient: OkHttpClient, url: String, maxBytes: Int): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/octet-stream, application/zip, */*")
            .get()
            .build()
        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} while downloading $url")
            }
            val declaredLen = resp.body.contentLength()
            if (declaredLen > maxBytes) {
                throw PortablePluginException.InvalidManifest(
                    "WASM (.aix) package exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MiB)",
                )
            }
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            resp.body.byteStream().use { input ->
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) {
                        throw PortablePluginException.InvalidManifest(
                            "WASM (.aix) package exceeds maximum allowed size (${maxBytes / (1024 * 1024)} MiB)",
                        )
                    }
                    buffer.write(chunk, 0, read)
                }
            }
            return buffer.toByteArray()
        }
    }

    companion object {
        private const val NETWORK_TIMEOUT_MS = 30_000L
        private const val MAX_AIX_BYTES = 20 * 1024 * 1024
        private const val MAX_ICON_BYTES = 2 * 1024 * 1024
    }
}
