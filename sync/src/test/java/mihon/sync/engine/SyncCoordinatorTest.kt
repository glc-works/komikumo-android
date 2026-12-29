package mihon.sync.engine

import android.content.Context
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.sync.auth.GlcOidcAuthClient
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
import mihon.sync.crypto.E2ePassphraseRequiredException
import mihon.sync.db.SyncStateDatabase
import mihon.sync.model.SyncBackendType
import mihon.sync.remote.SyncRemoteException
import mihon.sync.remote.SyncStorageFactory
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class SyncCoordinatorTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    @Test
    fun `HTTP 401 sync failure sets requiresReauth and clears it after successful sync`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
            accountLabel.set("reader@glmail.id")
            deviceName.set("Pixel 9")
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val engine = mockk<SyncEngine>()
        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        coEvery { engine.syncNow(any(), any(), any()) } throws SyncRemoteException("WebDAV PROPFIND failed (401)", 401)
        val failed = coordinator.syncNow()
        failed.isFailure shouldBe true
        coordinator.status.value.requiresReauth shouldBe true
        coordinator.status.value.lastError.orEmpty() shouldContain "401"

        coEvery { engine.syncNow(any(), any(), any()) } returns
            SyncCycleResult(pushedOps = 3, pulledOps = 1, compacted = false)
        val recovered = coordinator.syncNow()
        recovered.isSuccess shouldBe true
        coordinator.status.value.requiresReauth shouldBe false
        coordinator.status.value.lastError shouldBe null
        coordinator.status.value.lastResultSummary shouldBe "Synced: uploaded 3, downloaded 1"

        syncDb.close()
    }

    @Test
    fun `incomplete sync shows an error and still announces the progress it applied`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.CUSTOM_WEBDAV)
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val engine = mockk<SyncEngine>()
        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )
        coEvery { engine.syncNow(any(), any(), any()) } throws
            SyncIncompleteException("Couldn't read 1 sync file", setOf(7L))

        val progressed = async(start = CoroutineStart.UNDISPATCHED) { coordinator.pulledProgressedMangaIds.first() }
        coordinator.syncNow().isFailure shouldBe true
        progressed.await() shouldBe setOf(7L)
        coordinator.status.value.lastError shouldBe "Couldn't read 1 sync file"
        coordinator.status.value.requiresReauth shouldBe false

        syncDb.close()
    }

    @Test
    fun `buildDiagnosticsReport includes peer cursors and never leaks credentials`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
            accountLabel.set("reader@glmail.id")
            deviceName.set("Pixel 9")
            remotePrefix.set("MihonSync")
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        syncDb.setPeerCursor(
            "peer-tablet-uuid-1234",
            lastSeq = 42L,
            lastHeadUpdatedAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_001_000L,
        )
        syncDb.setPeerName("peer-tablet-uuid-1234", "Galaxy Tab S9")
        syncDb.setMeta(SyncStateDatabase.META_HEAD_SEQ, "12")

        val credStore = mockk<SyncCredentialStore>(relaxed = true)
        every { credStore.getSecret(any()) } returns "gld_super_secret_token_never_leak"

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = credStore,
            syncDb = syncDb,
            engine = mockk<SyncEngine>(relaxed = true),
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        coordinator.refreshStatus()
        coordinator.status.value.peers shouldHaveSize 1
        coordinator.status.value.peers.first().deviceName shouldBe "Galaxy Tab S9"

        val report = coordinator.buildDiagnosticsReport(appVersion = "0.21.3-sync.7")
        report shouldContain "Komikumo Diagnostics"
        report shouldContain "0.21.3-sync.7"
        report shouldContain "GLC_DRIVE"
        report shouldContain "reader@glmail.id"
        report shouldContain "Galaxy Tab S9"
        report shouldContain "seq=42"
        report shouldNotContain "gld_super_secret_token_never_leak"

        syncDb.close()
    }

    @Test
    fun `forceReseedAndSync reseeds local state before syncing`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val engine = mockk<SyncEngine>(relaxed = true)
        coEvery { engine.syncNow(any(), any(), any()) } returns
            SyncCycleResult(pushedOps = 10, pulledOps = 0, compacted = true)

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        val result = coordinator.forceReseedAndSync()
        result.isSuccess shouldBe true
        coVerify(exactly = 1) { engine.reseedLocalState(any()) }
        coVerify(exactly = 1) { engine.syncNow(any(), any(), any()) }

        syncDb.close()
    }

    @Test
    fun `cancelling an in-flight sync always clears isSyncing and progressMessage`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val started = CompletableDeferred<Unit>()
        val engine = mockk<SyncEngine>(relaxed = true)
        coEvery { engine.syncNow(any(), any(), any()) } coAnswers {
            started.complete(Unit)
            awaitCancellation()
        }

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        val job = launch { coordinator.syncNow() }
        started.await()
        coordinator.status.value.isSyncing shouldBe true

        job.cancel()
        job.join()

        coordinator.status.value.isSyncing shouldBe false
        coordinator.status.value.progressMessage shouldBe null

        syncDb.close()
    }

    @Test
    fun `scheduleDebouncedSync while syncing does not cancel the active sync cycle`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
            autoSyncEnabled.set(false)
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = mockk<SyncEngine>(relaxed = true)
        coEvery { engine.syncNow(any(), any(), any()) } coAnswers {
            started.complete(Unit)
            release.await()
            SyncCycleResult(pushedOps = 1, pulledOps = 0, compacted = false)
        }

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        val job = launch { coordinator.syncNow() }
        started.await()
        coordinator.scheduleDebouncedSync()
        release.complete(Unit)
        job.join()

        coordinator.status.value.isSyncing shouldBe false
        coordinator.status.value.lastResultSummary shouldBe "Synced: uploaded 1, downloaded 0"
        coVerify(exactly = 1) { engine.syncNow(any(), any(), any()) }

        syncDb.close()
    }

    @Test
    fun `disconnect clears only backend secrets and preserves profile E2E passphrases`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
            accountLabel.set("reader@glmail.id")
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val credStore = mockk<SyncCredentialStore>(relaxed = true)
        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = credStore,
            syncDb = syncDb,
            engine = mockk<SyncEngine>(relaxed = true),
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        coordinator.disconnect()

        coVerify(exactly = 1) { credStore.clearBackendSecrets() }
        coVerify(exactly = 0) { credStore.clearAll() }
        syncDb.close()
    }

    @Test
    fun `failed WebDAV credential edit rolls back previous working backend config`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
            webdavUrl.set("https://drive.glcode.id/dav")
            webdavUsername.set("reader@glmail.id")
            accountLabel.set("reader@glmail.id")
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val credStore = mockk<SyncCredentialStore>(relaxed = true)
        every { credStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD) } returns "old_working_token"
        val failingStorage = mockk<mihon.sync.remote.SyncRemoteStorage>()
        coEvery { failingStorage.testConnection() } returns Result.failure(SyncRemoteException("Unauthorized", 401))
        val storageFactory = mockk<SyncStorageFactory>()
        every { storageFactory.currentStorage() } returns failingStorage

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = credStore,
            syncDb = syncDb,
            engine = mockk<SyncEngine>(relaxed = true),
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = storageFactory,
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        val result = coordinator.configureCustomWebDav(
            url = "https://bad.example.com/dav",
            username = "wrong",
            password = "bad_password",
            prefix = "MihonSync",
        )
        result.isFailure shouldBe true
        prefs.backendType.get() shouldBe SyncBackendType.GLC_DRIVE
        prefs.webdavUrl.get() shouldBe "https://drive.glcode.id/dav"
        prefs.accountLabel.get() shouldBe "reader@glmail.id"
        coVerify(atLeast = 1) { credStore.putSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD, "old_working_token") }
        syncDb.close()
    }

    @Test
    fun `S3 HTTP 403 triggers requiresReauth`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.CUSTOM_S3)
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val engine = mockk<SyncEngine>()
        coEvery { engine.syncNow(any(), any(), any()) } throws SyncRemoteException("Forbidden", 403)

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        val result = coordinator.syncNow()
        result.isFailure shouldBe true
        coordinator.status.value.requiresReauth shouldBe true
        syncDb.close()
    }

    @Test
    fun `GLC Drive HTTP 403 triggers silent re-auth and transient 503 formats clearly`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
            accountLabel.set("dexa@glmail.id")
        }
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val engine = mockk<SyncEngine>()
        var calls = 0
        coEvery { engine.syncNow(any(), any(), any()) } answers {
            calls++
            if (calls == 1) {
                throw SyncRemoteException("WebDAV PROPFIND failed (403)", 403)
            }
            SyncCycleResult(pushedOps = 0, pulledOps = 2, compacted = false)
        }
        val credentialStore = mockk<SyncCredentialStore>(relaxed = true)
        var currentWebdavToken = "gld_old_token"
        every { credentialStore.getSecret(SyncCredentialStore.KEY_WEBDAV_PASSWORD) } answers { currentWebdavToken }

        val glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true)
        coEvery { glcAuthClient.obtainFreshAccessToken(forceRefresh = true) } returns "fresh_access"
        coEvery {
            glcAuthClient.pairDriveDevice(
                accessToken = "fresh_access",
                refreshToken = null,
                mailbox = "dexa@glmail.id",
                appVersion = any(),
            )
        } answers {
            currentWebdavToken = "gld_new_token"
            mihon.sync.auth.GlcPairingResult.Connected(
                username = "dexa@glmail.id",
                webdavUrl = "https://drive.glcode.id/dav/dexa",
                sub = "user-sub-1",
            )
        }

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = credentialStore,
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = glcAuthClient,
            scope = backgroundScope,
        )

        val recovered = coordinator.syncNow()
        recovered.isSuccess shouldBe true
        calls shouldBe 2
        coordinator.status.value.lastError shouldBe null
        coordinator.isAutoSyncInCooldown() shouldBe false
        io.mockk.coVerify(exactly = 1) { glcAuthClient.revokeDeviceToken("gld_old_token") }

        coEvery { engine.syncNow(any(), any(), any()) } throws
            SyncRemoteException("WebDAV PROPFIND failed (403): Your IP is banned", 403)
        val bannedFailure = coordinator.syncNow()
        bannedFailure.isFailure shouldBe true
        coordinator.isAutoSyncInCooldown() shouldBe true
        coordinator.status.value.requiresReauth shouldBe false
        coordinator.status.value.lastError shouldContain "blocked this IP"
        io.mockk.coVerify(exactly = 1) { glcAuthClient.obtainFreshAccessToken(forceRefresh = true) }

        coEvery { engine.syncNow(any(), any(), any()) } throws SyncRemoteException("WebDAV PROPFIND failed (503)", 503)
        val transientFailure = coordinator.syncNow()
        transientFailure.isFailure shouldBe true
        coordinator.status.value.requiresReauth shouldBe false
        coordinator.status.value.lastError shouldContain "HTTP 503"
        syncDb.close()
    }

    @Test
    fun `leaving the app syncs the open vault even though it locks right away`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.CUSTOM_WEBDAV)
        }
        val syncDb = mockk<SyncStateDatabase>(relaxed = true)
        coEvery { syncDb.getPendingOutboxCount() } returns 1
        val vault = SyncProfileScope(profileId = "p-vault", displayName = "Vault")
        val synced = CompletableDeferred<SyncProfileScope>()
        var activeScope = vault
        val engine = mockk<SyncEngine>()
        coEvery { engine.syncNow(any(), any(), any()) } coAnswers {
            synced.complete(secondArg())
            throw E2ePassphraseRequiredException("Wrong passphrase for Vault")
        }
        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = syncDb,
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
            profileScopeHolder = SyncProfileScopeHolder().apply { setProvider { activeScope } },
        )

        coordinator.onAppBackground()
        activeScope = SyncProfileScope.DEFAULT

        synced.await() shouldBe vault
        coordinator.status.first { !it.isSyncing }.lastError shouldBe null
    }

    @Test
    fun `opening a private profile syncs it`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.CUSTOM_WEBDAV)
        }
        val synced = CompletableDeferred<Unit>()
        val engine = mockk<SyncEngine>()
        coEvery { engine.syncNow(any(), any(), any()) } coAnswers {
            synced.complete(Unit)
            SyncCycleResult(pushedOps = 0, pulledOps = 1, compacted = false)
        }
        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = mockk<SyncStateDatabase>(relaxed = true),
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        coordinator.onPrivateProfileOpened()

        synced.await()
    }

    @Test
    fun `disconnect rotates deviceId so reconnecting never collides with stale peer cursors`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.GLC_DRIVE)
        }
        val originalDeviceId = prefs.deviceId()
        val syncDb = SyncStateDatabase(BundledSQLiteDriver(), ":memory:", json)
        val credStore = mockk<SyncCredentialStore>(relaxed = true)
        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = credStore,
            syncDb = syncDb,
            engine = mockk<SyncEngine>(relaxed = true),
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
        )

        coordinator.disconnect()
        val rotatedDeviceId = prefs.deviceId()
        (rotatedDeviceId != originalDeviceId) shouldBe true
        prefs.backendType.get() shouldBe SyncBackendType.NONE

        syncDb.close()
    }

    @Test
    fun `background vault sync during active default sync queues and runs after active sync finishes`() = runTest {
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            backendType.set(SyncBackendType.CUSTOM_WEBDAV)
        }
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val vaultSynced = CompletableDeferred<Unit>()
        val syncedProfiles = mutableListOf<String>()
        val vault = SyncProfileScope(profileId = "p-vault", displayName = "Vault")
        var activeScope = SyncProfileScope.DEFAULT
        val engine = mockk<SyncEngine>()
        coEvery { engine.syncNow(any(), any(), any()) } coAnswers {
            val scopeId = secondArg<SyncProfileScope?>()?.profileId ?: SyncProfileScope.DEFAULT_PROFILE_ID
            syncedProfiles += scopeId
            if (scopeId == SyncProfileScope.DEFAULT_PROFILE_ID) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            } else if (scopeId == "p-vault") {
                vaultSynced.complete(Unit)
            }
            SyncCycleResult(pushedOps = 0, pulledOps = 0, compacted = false)
        }

        val coordinator = SyncCoordinator(
            context = mockk<Context>(relaxed = true),
            preferences = prefs,
            credentialStore = mockk<SyncCredentialStore>(relaxed = true),
            syncDb = mockk<SyncStateDatabase>(relaxed = true),
            engine = engine,
            eventRecorder = mockk<SyncEventRecorder>(relaxed = true),
            storageFactory = mockk<SyncStorageFactory>(relaxed = true),
            glcAuthClient = mockk<GlcOidcAuthClient>(relaxed = true),
            scope = backgroundScope,
            profileScopeHolder = SyncProfileScopeHolder().apply { setProvider { activeScope } },
        )

        val firstJob = launch { coordinator.syncNow() }
        firstStarted.await()

        // Switch to vault, trigger background flush while default sync is active, then auto-lock to default
        activeScope = vault
        coordinator.onAppBackground()
        activeScope = SyncProfileScope.DEFAULT
        testScheduler.runCurrent()

        releaseFirst.complete(Unit)
        firstJob.join()
        testScheduler.runCurrent()
        vaultSynced.await()
        syncedProfiles shouldBe listOf(SyncProfileScope.DEFAULT_PROFILE_ID, "p-vault")
    }
}
