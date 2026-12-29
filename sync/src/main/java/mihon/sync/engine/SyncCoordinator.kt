package mihon.sync.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.sync.auth.GlcMailboxOption
import mihon.sync.auth.GlcOidcAuthClient
import mihon.sync.auth.GlcPairingResult
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
import mihon.sync.crypto.E2ePassphraseRequiredException
import mihon.sync.db.MangaCloudSyncSnapshot
import mihon.sync.db.SyncStateDatabase
import mihon.sync.model.SyncBackendType
import mihon.sync.model.SyncPeerDevice
import mihon.sync.model.SyncStatus
import mihon.sync.remote.SyncRemoteException
import mihon.sync.remote.SyncStorageFactory
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import java.util.concurrent.TimeUnit

data class PendingMailboxSelection(
    val accessToken: String,
    val refreshToken: String?,
    val mailboxes: List<GlcMailboxOption>,
)

/**
 * Coordinates automatic debounced pushes after local edits, foreground pulls, periodic WorkManager sync,
 * OIDC pairing callbacks, and live [SyncStatus] updates for the UI.
 */
@Inject
@SingleIn(AppScope::class)
class SyncCoordinator(
    private val context: Context,
    private val preferences: SyncPreferences,
    private val credentialStore: SyncCredentialStore,
    private val syncDb: SyncStateDatabase,
    private val engine: SyncEngine,
    private val eventRecorder: SyncEventRecorder,
    private val storageFactory: SyncStorageFactory,
    private val glcAuthClient: GlcOidcAuthClient,
    @AppCoroutineScope private val scope: CoroutineScope,
    private val profileScopeHolder: SyncProfileScopeHolder = SyncProfileScopeHolder(),
) {
    private val _status = MutableStateFlow(readBaseStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _pendingMailboxSelection = MutableStateFlow<PendingMailboxSelection?>(null)
    val pendingMailboxSelection: StateFlow<PendingMailboxSelection?> = _pendingMailboxSelection.asStateFlow()

    private val _pulledProgressedMangaIds = MutableSharedFlow<Set<Long>>(extraBufferCapacity = 16)
    val pulledProgressedMangaIds: SharedFlow<Set<Long>> = _pulledProgressedMangaIds.asSharedFlow()

    private var started = false
    private var scheduledPushJob: Job? = null
    private var lastForegroundPullMs = 0L

    @Volatile
    private var autoSyncBlockedUntilMs = 0L
    private val syncInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pendingResyncAfterCycle = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pendingQueuedScope = java.util.concurrent.atomic.AtomicReference<SyncProfileScope?>(null)
    private val pendingQueuedReseed = java.util.concurrent.atomic.AtomicBoolean(false)

    fun isAutoSyncInCooldown(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < autoSyncBlockedUntilMs

    fun canRunAutoNetworkWork(): Boolean {
        if (!preferences.syncWifiOnly.get()) return true
        return isOnUnmeteredNetwork()
    }

    fun isOnline(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching true
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    fun isWifiPaused(): Boolean = preferences.syncWifiOnly.get() && isOnline() && !isOnUnmeteredNetwork()

    private fun isOnUnmeteredNetwork(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching true
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(true)

    fun start() {
        if (started) return
        started = true
        scope.launch {
            refreshStatus()
            updatePeriodicSchedule()
            eventRecorder.outboxChanged.collect {
                refreshStatus()
                if (preferences.backendType.get() != SyncBackendType.NONE &&
                    preferences.autoSyncEnabled.get() &&
                    !isAutoSyncInCooldown() &&
                    canRunAutoNetworkWork()
                ) {
                    scheduleDebouncedSync()
                }
            }
        }
    }

    fun onAppForeground() {
        if (preferences.backendType.get() == SyncBackendType.NONE ||
            !preferences.autoSyncEnabled.get() ||
            isAutoSyncInCooldown() ||
            !canRunAutoNetworkWork()
        ) {
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastForegroundPullMs < FOREGROUND_PULL_THROTTLE_MS) return
        lastForegroundPullMs = now
        scope.launch { syncNow() }
    }

    /** Pulls a private profile as soon as it is opened, because only the active profile syncs. */
    fun onPrivateProfileOpened() {
        if (preferences.backendType.get() == SyncBackendType.NONE ||
            !preferences.autoSyncEnabled.get() ||
            !canRunAutoNetworkWork()
        ) {
            return
        }
        scheduleDebouncedSync(delayMs = PROFILE_OPENED_DELAY_MS)
    }

    fun onAppBackground() {
        if (preferences.backendType.get() == SyncBackendType.NONE) return
        // Capture active profile scope synchronously before App.onStop() triggers auto-lock back to Default.
        val capturedScope = profileScopeHolder.currentScope()
        scope.launch {
            runCatching {
                eventRecorder.flushPending(notify = false)
                if (preferences.autoSyncEnabled.get() &&
                    !isAutoSyncInCooldown() &&
                    canRunAutoNetworkWork() &&
                    (
                        !capturedScope.isDefault ||
                            syncDb.getPendingOutboxCount() > 0 ||
                            engine.hasUnpublishedExtensions()
                        )
                ) {
                    runSyncCycle(reseedFirst = false, scopeOverride = capturedScope)
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                logcat(LogPriority.WARN, e) { "Background sync flush failed" }
            }
        }
    }

    fun onBackupRestored() {
        if (preferences.backendType.get() == SyncBackendType.NONE) return
        scope.launch {
            runCatching { engine.reseedLocalState() }
                .onFailure { e -> logcat(LogPriority.WARN, e) { "Failed to reseed sync state after backup restore" } }
            refreshStatus()
            syncNow()
        }
    }

    fun scheduleDebouncedSync(delayMs: Long = PUSH_DEBOUNCE_MS) {
        if (isAutoSyncInCooldown()) return
        if (syncInProgress.get()) {
            pendingResyncAfterCycle.set(true)
            return
        }
        scheduledPushJob?.cancel()
        scheduledPushJob = scope.launch {
            delay(delayMs)
            if (!isAutoSyncInCooldown() && canRunAutoNetworkWork()) {
                // Launch on parent scope so future debounces never cancel an in-flight sync cycle.
                scope.launch { syncNow() }
            }
        }
    }

    suspend fun getMangaCloudSyncStates(
        mangaKeys: Collection<String>,
    ): Map<String, MangaCloudSyncSnapshot> = syncDb.getMangaCloudSyncStates(mangaKeys)

    suspend fun syncSingleMangaNow(
        manga: Manga,
        categoryNames: List<String>,
        chapters: List<Chapter>,
        tracks: List<Track>,
    ): Result<SyncCycleResult> {
        eventRecorder.recordMangaResync(
            manga = manga,
            categoryNames = categoryNames,
            chapters = chapters,
            tracks = tracks,
        )
        return syncNow()
    }

    suspend fun syncNow(): Result<SyncCycleResult> = runSyncCycle(reseedFirst = false)

    suspend fun forceReseedAndSync(): Result<SyncCycleResult> = runSyncCycle(reseedFirst = true)

    private suspend fun trySilentGlcReauth(): Boolean = runCatching {
        if (preferences.backendType.get() != SyncBackendType.GLC_DRIVE) return@runCatching false
        val previousDeviceToken = credentialStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD)
            ?.takeIf { it.isNotBlank() }
        val freshAccessToken = glcAuthClient.obtainFreshAccessToken(forceRefresh = true) ?: return@runCatching false
        val mailbox = preferences.accountLabel.get().takeIf { it.contains('@') }
            ?: preferences.webdavUsername.get().takeIf { it.contains('@') }
        val appVersion = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty().ifBlank { "sync-refresh" }
        when (
            glcAuthClient.pairDriveDevice(
                accessToken = freshAccessToken,
                refreshToken = null,
                mailbox = mailbox,
                appVersion = appVersion,
            )
        ) {
            is GlcPairingResult.Connected -> {
                val replacementToken = credentialStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD)
                    ?.takeIf { it.isNotBlank() }
                if (previousDeviceToken != null && previousDeviceToken != replacementToken) {
                    runCatching { glcAuthClient.revokeDeviceToken(previousDeviceToken) }
                        .onFailure { e ->
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            logcat(LogPriority.WARN, e) { "Failed to revoke superseded GLC device token" }
                        }
                }
                true
            }
            else -> false
        }
    }.onFailure { e ->
        if (e is kotlinx.coroutines.CancellationException) throw e
        logcat(LogPriority.WARN, e) { "Silent GLC re-auth retry failed" }
    }.getOrDefault(false)

    private suspend fun runSyncCycle(
        reseedFirst: Boolean,
        scopeOverride: SyncProfileScope? = null,
    ): Result<SyncCycleResult> {
        if (preferences.backendType.get() == SyncBackendType.NONE) {
            return Result.failure(IllegalStateException("Sync is not configured"))
        }
        if (!syncInProgress.compareAndSet(false, true)) {
            if (scopeOverride != null) {
                pendingQueuedScope.set(scopeOverride)
            }
            if (reseedFirst) {
                pendingQueuedReseed.set(true)
            }
            if (scopeOverride != null || reseedFirst) {
                pendingResyncAfterCycle.set(true)
            }
            return Result.success(SyncCycleResult(pushedOps = 0, pulledOps = 0, compacted = false))
        }
        return withContext(Dispatchers.IO) {
            // A vault that has locked must not show its name in the sync status.
            val hidesProfileName = scopeOverride?.isDefault == false
            try {
                val reportProgress: (String) -> Unit = { msg ->
                    if (!hidesProfileName) {
                        _status.update { current ->
                            if (current.isSyncing) current.copy(progressMessage = msg) else current
                        }
                    }
                }
                _status.update {
                    it.copy(
                        isSyncing = true,
                        progressMessage = if (reseedFirst) "Rescanning local library…" else "Starting sync…",
                        lastError = null,
                    )
                }
                var result = runCatching {
                    kotlinx.coroutines.withTimeout(SYNC_CYCLE_TIMEOUT_MS) {
                        if (reseedFirst) {
                            engine.reseedLocalState(onProgress = reportProgress)
                        }
                        engine.syncNow(scopeOverride = scopeOverride, onProgress = reportProgress)
                    }
                }
                if (result.exceptionOrNull() is kotlinx.coroutines.CancellationException &&
                    result.exceptionOrNull() !is kotlinx.coroutines.TimeoutCancellationException
                ) {
                    throw result.exceptionOrNull()!!
                }
                if (shouldAttemptSilentGlcReauth(result.exceptionOrNull()) && trySilentGlcReauth()) {
                    reportProgress("Refreshed GL ID session, retrying sync…")
                    result = runCatching {
                        kotlinx.coroutines.withTimeout(SYNC_CYCLE_TIMEOUT_MS) {
                            engine.syncNow(scopeOverride = scopeOverride, onProgress = reportProgress)
                        }
                    }
                    if (result.exceptionOrNull() is kotlinx.coroutines.CancellationException &&
                        result.exceptionOrNull() !is kotlinx.coroutines.TimeoutCancellationException
                    ) {
                        throw result.exceptionOrNull()!!
                    }
                }
                result.onFailure { e ->
                    logcat(LogPriority.WARN, e) { "Sync cycle failed" }
                }
                val progressedMangaIds = result.getOrNull()?.progressedMangaIds
                    ?: (result.exceptionOrNull() as? SyncIncompleteException)?.progressedMangaIds
                progressedMangaIds?.takeIf { it.isNotEmpty() }?.let { progressed ->
                    _pulledProgressedMangaIds.tryEmit(progressed)
                }
                val pendingCount = runCatching { syncDb.getPendingOutboxCount() }.getOrDefault(0)
                val peers = loadPeers()
                val failure = result.exceptionOrNull()
                if (failure == null) {
                    autoSyncBlockedUntilMs = 0L
                } else if (isIpBanError(failure)) {
                    autoSyncBlockedUntilMs = System.currentTimeMillis() + IP_BAN_AUTO_SYNC_COOLDOWN_MS
                } else if (isForbiddenError(failure)) {
                    autoSyncBlockedUntilMs = System.currentTimeMillis() + FORBIDDEN_AUTO_SYNC_COOLDOWN_MS
                }
                val needsReauth = isAuthFailure(failure)
                val errorText = failure?.let { e ->
                    if (hidesProfileName && e is E2ePassphraseRequiredException) {
                        // Names the vault, which is locked by now. It shows again when the vault is opened.
                        null
                    } else if (needsReauth) {
                        "Session expired or revoked (HTTP 401). Sign in again to resume syncing."
                    } else {
                        formatFriendlySyncError(e)
                    }
                }
                val resultSummary = result.getOrNull()?.let { cycle ->
                    if (cycle.pushedOps == 0 && cycle.pulledOps == 0) {
                        "Up to date (0 uploaded, 0 downloaded)"
                    } else {
                        "Synced: uploaded ${cycle.pushedOps}, downloaded ${cycle.pulledOps}"
                    }
                }
                _status.update {
                    readBaseStatus().copy(
                        isSyncing = false,
                        progressMessage = null,
                        lastResultSummary = resultSummary,
                        pendingOutboxCount = pendingCount,
                        lastError = errorText,
                        requiresReauth = needsReauth,
                        peers = peers,
                    )
                }
                result
            } finally {
                syncInProgress.set(false)
                _status.update { current ->
                    if (current.isSyncing) {
                        current.copy(isSyncing = false, progressMessage = null)
                    } else {
                        current
                    }
                }
                val queuedScope = pendingQueuedScope.getAndSet(null)
                val queuedReseed = pendingQueuedReseed.getAndSet(false)
                if ((queuedScope != null || queuedReseed) && preferences.backendType.get() != SyncBackendType.NONE) {
                    pendingResyncAfterCycle.set(false)
                    scope.launch {
                        runSyncCycle(reseedFirst = queuedReseed, scopeOverride = queuedScope)
                    }
                } else if (pendingResyncAfterCycle.getAndSet(false) &&
                    preferences.backendType.get() != SyncBackendType.NONE &&
                    preferences.autoSyncEnabled.get() &&
                    !isAutoSyncInCooldown() &&
                    canRunAutoNetworkWork()
                ) {
                    scheduleDebouncedSync()
                }
            }
        }
    }

    fun beginGlcOidcSignIn(prompt: String? = null): Result<String> = glcAuthClient.beginAuthorization(prompt = prompt)

    suspend fun completeGlcOidcCallback(
        code: String?,
        state: String?,
        error: String?,
        appVersion: String,
    ): GlcPairingResult = withContext(Dispatchers.IO) {
        val prevSub = preferences.glcSub.get()
        val prevAccount = preferences.accountLabel.get()
        val result = try {
            glcAuthClient.handleCallback(code, state, error, appVersion)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Unexpected failure completing GLC OIDC callback" }
            GlcPairingResult.Error(e.message ?: "Unexpected login error")
        }
        when (result) {
            is GlcPairingResult.Connected -> {
                val newSub = preferences.glcSub.get()
                val newAccount = preferences.accountLabel.get()
                val switchedAccount = (prevSub.isNotBlank() && newSub.isNotBlank() && prevSub != newSub) ||
                    (prevAccount.isNotBlank() && newAccount.isNotBlank() && prevAccount != newAccount)
                if (switchedAccount) {
                    runCatching { syncDb.clearAllState() }
                        .onFailure { e -> logcat(LogPriority.WARN, e) { "Failed clearing syncDb on account switch" } }
                    preferences.rotateDeviceId()
                }
                autoSyncBlockedUntilMs = 0L
                _pendingMailboxSelection.value = null
                _status.update { it.copy(requiresReauth = false, lastError = null) }
                refreshStatus()
                updatePeriodicSchedule()
                scope.launch { syncNow() }
            }
            is GlcPairingResult.SelectMailbox -> {
                _pendingMailboxSelection.value = PendingMailboxSelection(
                    accessToken = result.accessToken,
                    refreshToken = result.refreshToken,
                    mailboxes = result.mailboxes,
                )
            }
            is GlcPairingResult.Error -> {
                _status.update { it.copy(lastError = result.message) }
            }
        }
        result
    }

    suspend fun completeMailboxSelection(mailboxAddress: String, appVersion: String): GlcPairingResult =
        withContext(Dispatchers.IO) {
            val prevAccount = preferences.accountLabel.get()
            val pending = _pendingMailboxSelection.value
                ?: return@withContext GlcPairingResult.Error("No pending mailbox selection")
            val result = runCatching {
                glcAuthClient.pairDriveDevice(
                    accessToken = pending.accessToken,
                    refreshToken = pending.refreshToken,
                    mailbox = mailboxAddress,
                    appVersion = appVersion,
                )
            }.getOrElse { e ->
                logcat(LogPriority.ERROR, e) { "Unexpected failure pairing GLC Drive mailbox" }
                GlcPairingResult.Error(e.message ?: "Unexpected pairing error")
            }
            if (result is GlcPairingResult.Connected) {
                val newAccount = preferences.accountLabel.get()
                if (prevAccount.isNotBlank() && newAccount.isNotBlank() && prevAccount != newAccount) {
                    runCatching { syncDb.clearAllState() }
                        .onFailure { e -> logcat(LogPriority.WARN, e) { "Failed clearing syncDb on mailbox switch" } }
                    preferences.rotateDeviceId()
                }
                _pendingMailboxSelection.value = null
                _status.update { it.copy(requiresReauth = false, lastError = null) }
                refreshStatus()
                updatePeriodicSchedule()
                scope.launch { syncNow() }
            } else if (result is GlcPairingResult.Error) {
                _status.update { it.copy(lastError = result.message) }
            }
            result
        }

    fun dismissMailboxSelection() {
        _pendingMailboxSelection.value = null
    }

    suspend fun configureCustomWebDav(
        url: String,
        username: String,
        password: String,
        prefix: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val prevBackend = preferences.backendType.get()
        val prevUrl = preferences.webdavUrl.get()
        val prevUsername = preferences.webdavUsername.get()
        val prevPrefix = preferences.remotePrefix.get()
        val prevAccountLabel = preferences.accountLabel.get()
        val prevPassword = credentialStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD)

        val cleanUrl = url.trim()
        val cleanUsername = username.trim()
        val cleanPrefix = prefix.trim().ifEmpty { SyncPreferences.DEFAULT_PREFIX }
        val switchingRemote = prevBackend != SyncBackendType.CUSTOM_WEBDAV ||
            prevUrl != cleanUrl ||
            prevUsername != cleanUsername ||
            prevPrefix != cleanPrefix

        runCatching {
            preferences.webdavUrl.set(cleanUrl)
            preferences.webdavUsername.set(cleanUsername)
            preferences.remotePrefix.set(cleanPrefix)
            preferences.accountLabel.set(cleanUsername)
            preferences.backendType.set(SyncBackendType.CUSTOM_WEBDAV)
            credentialStore.putSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD, password)

            val storage = storageFactory.currentStorage()
                ?: throw IllegalArgumentException("WebDAV configuration is incomplete")
            storage.testConnection().getOrThrow()
            if (switchingRemote && prevBackend != SyncBackendType.NONE) {
                runCatching { syncDb.clearAllState() }
            }
            _status.update { it.copy(requiresReauth = false, lastError = null) }
            refreshStatus()
            updatePeriodicSchedule()
            scope.launch { syncNow() }
            Unit
        }.onFailure { e ->
            preferences.backendType.set(prevBackend)
            preferences.webdavUrl.set(prevUrl)
            preferences.webdavUsername.set(prevUsername)
            preferences.remotePrefix.set(prevPrefix)
            preferences.accountLabel.set(prevAccountLabel)
            if (prevPassword != null) {
                credentialStore.putSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD, prevPassword)
            } else {
                credentialStore.remove(SyncCredentialStore.KEY_WEBDAV_PASSWORD)
            }
            _status.update { readBaseStatus().copy(lastError = e.message) }
        }
    }

    suspend fun configureCustomS3(
        endpoint: String,
        bucket: String,
        region: String,
        accessKeyId: String,
        secretAccessKey: String,
        prefix: String,
        pathStyle: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val prevBackend = preferences.backendType.get()
        val prevEndpoint = preferences.s3Endpoint.get()
        val prevBucket = preferences.s3Bucket.get()
        val prevRegion = preferences.s3Region.get()
        val prevAccessKey = preferences.s3AccessKeyId.get()
        val prevPathStyle = preferences.s3PathStyle.get()
        val prevPrefix = preferences.remotePrefix.get()
        val prevAccountLabel = preferences.accountLabel.get()
        val prevSecret = credentialStore.getSecret(SyncCredentialStore.KEY_S3_SECRET_KEY)

        val cleanEndpoint = endpoint.trim()
        val cleanBucket = bucket.trim()
        val cleanRegion = region.trim().ifEmpty { "auto" }
        val cleanAccessKey = accessKeyId.trim()
        val cleanPrefix = prefix.trim().ifEmpty { SyncPreferences.DEFAULT_PREFIX }
        val switchingRemote = prevBackend != SyncBackendType.CUSTOM_S3 ||
            prevEndpoint != cleanEndpoint ||
            prevBucket != cleanBucket ||
            prevPrefix != cleanPrefix

        runCatching {
            preferences.s3Endpoint.set(cleanEndpoint)
            preferences.s3Bucket.set(cleanBucket)
            preferences.s3Region.set(cleanRegion)
            preferences.s3AccessKeyId.set(cleanAccessKey)
            preferences.s3PathStyle.set(pathStyle)
            preferences.remotePrefix.set(cleanPrefix)
            preferences.accountLabel.set("$cleanBucket ($cleanRegion)")
            preferences.backendType.set(SyncBackendType.CUSTOM_S3)
            credentialStore.putSecret(SyncCredentialStore.KEY_S3_SECRET_KEY, secretAccessKey)

            val storage = storageFactory.currentStorage()
                ?: throw IllegalArgumentException("S3 configuration is incomplete")
            storage.testConnection().getOrThrow()
            if (switchingRemote && prevBackend != SyncBackendType.NONE) {
                runCatching { syncDb.clearAllState() }
            }
            _status.update { it.copy(requiresReauth = false, lastError = null) }
            refreshStatus()
            updatePeriodicSchedule()
            scope.launch { syncNow() }
            Unit
        }.onFailure { e ->
            preferences.backendType.set(prevBackend)
            preferences.s3Endpoint.set(prevEndpoint)
            preferences.s3Bucket.set(prevBucket)
            preferences.s3Region.set(prevRegion)
            preferences.s3AccessKeyId.set(prevAccessKey)
            preferences.s3PathStyle.set(prevPathStyle)
            preferences.remotePrefix.set(prevPrefix)
            preferences.accountLabel.set(prevAccountLabel)
            if (prevSecret != null) {
                credentialStore.putSecret(SyncCredentialStore.KEY_S3_SECRET_KEY, prevSecret)
            } else {
                credentialStore.remove(SyncCredentialStore.KEY_S3_SECRET_KEY)
            }
            _status.update { readBaseStatus().copy(lastError = e.message) }
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        scheduledPushJob?.cancel()
        autoSyncBlockedUntilMs = 0L
        if (preferences.backendType.get() == SyncBackendType.GLC_DRIVE) {
            glcAuthClient.revokeCurrentDevice()
        }
        preferences.backendType.set(SyncBackendType.NONE)
        preferences.accountLabel.set("")
        preferences.lastSyncAtMs.set(0L)
        preferences.glcSub.set("")
        preferences.glcAppApiUrl.set("")
        // Preserve custom profile E2E passphrases so reconnecting never uploads private profiles in plaintext.
        credentialStore.clearBackendSecrets()
        runCatching { syncDb.clearAllState() }
            .onFailure { e -> logcat(LogPriority.WARN, e) { "Failed to clear sync state DB on disconnect" } }
        // Rotate deviceId after clearing local seq counters so peers with cached cursors never skip new pushes.
        preferences.rotateDeviceId()
        updatePeriodicSchedule()
        _status.value = readBaseStatus()
    }

    fun updatePeriodicSchedule() {
        runCatching {
            val workManager = WorkManager.getInstance(context)
            if (preferences.backendType.get() != SyncBackendType.NONE && preferences.autoSyncEnabled.get()) {
                val networkType = if (preferences.syncWifiOnly.get()) {
                    NetworkType.UNMETERED
                } else {
                    NetworkType.CONNECTED
                }
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build()
                val request = PeriodicWorkRequestBuilder<SyncWorker>(30, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build()
                workManager.enqueueUniquePeriodicWork(
                    SyncWorker.WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            } else {
                workManager.cancelUniqueWork(SyncWorker.WORK_NAME)
            }
        }.onFailure { e ->
            logcat(LogPriority.WARN, e) { "Failed to update periodic sync WorkManager schedule" }
        }
    }

    suspend fun refreshStatus() = withContext(Dispatchers.IO) {
        val pending = runCatching { syncDb.getPendingOutboxCount() }.getOrDefault(0)
        val peers = loadPeers()
        _status.update { current ->
            readBaseStatus().copy(
                isSyncing = current.isSyncing,
                progressMessage = current.progressMessage,
                lastResultSummary = current.lastResultSummary,
                pendingOutboxCount = pending,
                lastError = current.lastError,
                requiresReauth = current.requiresReauth,
                peers = peers,
            )
        }
    }

    /**
     * Builds a plain-text diagnostics summary for troubleshooting without including any credentials,
     * tokens, passwords, or secret keys.
     */
    suspend fun buildDiagnosticsReport(appVersion: String): String = withContext(Dispatchers.IO) {
        val current = _status.value
        val pending = runCatching { syncDb.getPendingOutboxCount() }.getOrDefault(0)
        val headSeq = runCatching { syncDb.getMeta(SyncStateDatabase.META_HEAD_SEQ) }.getOrNull() ?: "0"
        val snapshotSeq = runCatching { syncDb.getMeta(SyncStateDatabase.META_SNAPSHOT_SEQ) }.getOrNull() ?: "0"
        val bootstrapped = runCatching { syncDb.getMeta(SyncStateDatabase.META_BOOTSTRAPPED) }.getOrNull() == "1"
        val peers = loadPeers()
        val shortDeviceId = preferences.deviceId().take(8)

        buildString {
            appendLine("Komikumo Diagnostics")
            appendLine("App version: $appVersion")
            appendLine("Backend: ${current.backend.name}")
            if (current.accountLabel.isNotBlank()) {
                appendLine("Account: ${current.accountLabel}")
            }
            appendLine("Device: ${preferences.deviceName.get()} ($shortDeviceId)")
            appendLine("Prefix: /${preferences.remotePrefix.get()}")
            appendLine(
                "Auto sync: ${preferences.autoSyncEnabled.get()} (Wi-Fi only: ${preferences.syncWifiOnly.get()})",
            )
            appendLine("Bootstrapped: $bootstrapped")
            appendLine("Local headSeq: $headSeq, snapshotSeq: $snapshotSeq")
            appendLine("Pending outbox: $pending")
            appendLine("Last sync (epoch ms): ${current.lastSyncAtMs}")
            appendLine("Requires re-auth: ${current.requiresReauth}")
            current.lastResultSummary?.let { appendLine("Last result: $it") }
            current.lastError?.let { appendLine("Last error: $it") }
            if (peers.isEmpty()) {
                appendLine("Peers: none")
            } else {
                appendLine("Peers (${peers.size}):")
                peers.forEach { peer ->
                    appendLine(
                        "  - ${peer.deviceName} (${peer.deviceId.take(
                            8,
                        )}): seq=${peer.lastSeq}, seenMs=${peer.lastSeenAtMs}",
                    )
                }
            }
        }.trimEnd()
    }

    private suspend fun loadPeers(): List<SyncPeerDevice> {
        val cursors = runCatching { syncDb.getAllPeerCursors() }.getOrDefault(emptyList())
        if (cursors.isEmpty()) return emptyList()
        val names = runCatching { syncDb.getPeerNames() }.getOrDefault(emptyMap())
        return cursors.map { cursor ->
            SyncPeerDevice(
                deviceId = cursor.deviceId,
                deviceName = names[cursor.deviceId]?.takeIf { it.isNotBlank() } ?: "Device ${cursor.deviceId.take(8)}",
                lastSeq = cursor.lastSeq,
                lastSeenAtMs = cursor.updatedAt,
            )
        }
    }

    private fun isAuthFailure(error: Throwable?): Boolean {
        val isS3 = preferences.backendType.get() == SyncBackendType.CUSTOM_S3
        var current = error
        while (current != null) {
            if (current is SyncRemoteException &&
                (current.httpStatus == 401 || (isS3 && current.httpStatus == 403))
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun shouldAttemptSilentGlcReauth(error: Throwable?): Boolean {
        if (preferences.backendType.get() != SyncBackendType.GLC_DRIVE) return isAuthFailure(error)
        if (isIpBanError(error)) return false
        var current = error
        while (current != null) {
            if (current is SyncRemoteException && (current.httpStatus == 401 || current.httpStatus == 403)) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun isIpBanError(error: Throwable?): Boolean {
        var current = error
        while (current != null) {
            if (current is SyncRemoteException && current.httpStatus == 403) {
                val msg = current.message.orEmpty()
                if (msg.contains("banned", ignoreCase = true) ||
                    msg.contains("blocked", ignoreCase = true) ||
                    msg.contains("too many", ignoreCase = true)
                ) {
                    return true
                }
            }
            current = current.cause
        }
        return false
    }

    private fun isForbiddenError(error: Throwable?): Boolean {
        var current = error
        while (current != null) {
            if (current is SyncRemoteException && current.httpStatus == 403) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun formatFriendlySyncError(error: Throwable): String {
        if (isIpBanError(error)) {
            return "Cloud Drive temporarily blocked this IP (HTTP 403). " +
                "Auto-sync paused 35 min; switch Wi-Fi/mobile data or wait, then tap Sync."
        }
        var current: Throwable? = error
        while (current != null) {
            if (current is SyncRemoteException) {
                return when (current.httpStatus) {
                    429 -> "Cloud Drive rate-limited (HTTP 429). Will retry automatically."
                    408, 500, 502, 503, 504, 520, 521, 522, 523, 524 ->
                        "Cloud Drive temporarily unavailable (HTTP ${current.httpStatus}). Tap Sync to retry."
                    else -> current.message?.takeIf { it.isNotBlank() } ?: "Sync failed (HTTP ${current.httpStatus})"
                }
            }
            current = current.cause
        }
        return error.message?.takeIf { it.isNotBlank() }
            ?: error::class.simpleName?.let { "$it (no details)" }
            ?: "Sync failed"
    }

    private fun readBaseStatus(): SyncStatus = SyncStatus(
        backend = preferences.backendType.get(),
        accountLabel = preferences.accountLabel.get(),
        lastSyncAtMs = preferences.lastSyncAtMs.get(),
    )

    companion object {
        private const val PUSH_DEBOUNCE_MS = 10_000L
        private const val PROFILE_OPENED_DELAY_MS = 1_000L
        private const val FOREGROUND_PULL_THROTTLE_MS = 120_000L
        private const val SYNC_CYCLE_TIMEOUT_MS = 180_000L
        private const val IP_BAN_AUTO_SYNC_COOLDOWN_MS = 35L * 60L * 1_000L
        private const val FORBIDDEN_AUTO_SYNC_COOLDOWN_MS = 15L * 60L * 1_000L
    }
}
