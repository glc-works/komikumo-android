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
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mihon.sync.auth.GlcOidcAuthClient
import mihon.sync.config.SyncCredentialStore
import mihon.sync.config.SyncPreferences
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

        coEvery { engine.syncNow(any(), any()) } throws SyncRemoteException("WebDAV PROPFIND failed (401)", 401)
        val failed = coordinator.syncNow()
        failed.isFailure shouldBe true
        coordinator.status.value.requiresReauth shouldBe true
        coordinator.status.value.lastError.orEmpty() shouldContain "401"

        coEvery { engine.syncNow(any(), any()) } returns
            SyncCycleResult(pushedOps = 3, pulledOps = 1, compacted = false)
        val recovered = coordinator.syncNow()
        recovered.isSuccess shouldBe true
        coordinator.status.value.requiresReauth shouldBe false
        coordinator.status.value.lastError shouldBe null
        coordinator.status.value.lastResultSummary shouldBe "Synced: uploaded 3, downloaded 1"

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
        coEvery { engine.syncNow(any(), any()) } returns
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
        coVerify(exactly = 1) { engine.syncNow(any(), any()) }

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
        coEvery { engine.syncNow(any(), any()) } coAnswers {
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
        coEvery { engine.syncNow(any(), any()) } coAnswers {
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
        coVerify(exactly = 1) { engine.syncNow(any(), any()) }

        syncDb.close()
    }
}
